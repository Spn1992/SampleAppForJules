#!/usr/bin/env bash
set -euo pipefail

# Parses Gradle JUnit XML reports across active modules and build-logic using
# Python 3 stdlib xml.etree.ElementTree and writes a concise Markdown summary
# (total tests, hard failures, and flaky tests that passed after retry) to
# $GITHUB_STEP_SUMMARY (or stdout when unset).
#
# Usage:
#   ./scripts/ci/publish_junit_summary.sh [--root <dir>] [--output <file>] [--title <title>]
#   ./scripts/ci/publish_junit_summary.sh --self-test

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
DEFAULT_REPO_ROOT="$(cd "${SCRIPT_DIR}/../.." && pwd)"

usage() {
  cat >&2 <<EOF
Usage:
  $0 [--root <dir>] [--output <file>] [--title <title>]
  $0 --self-test
EOF
}

render_summary() {
  local root_dir="$1"
  local output_file="$2"
  local title="$3"

  python3 - "$root_dir" "$output_file" "$title" <<'PY'
import os
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

MAX_MESSAGE_LEN = 180
MAX_ROWS = 50


def sanitize_md(text: str, max_len: int = MAX_MESSAGE_LEN) -> str:
    collapsed = " ".join((text or "").split())
    if len(collapsed) > max_len:
        collapsed = collapsed[: max_len - 3].rstrip() + "..."
    return collapsed.replace("|", "\\|").replace("`", "'")


def extract_error_message(el: ET.Element | None) -> str:
    if el is None:
        return ""
    msg = (el.attrib.get("message") or "").strip()
    err_type = (el.attrib.get("type") or "").strip()
    body_first_line = ""
    if el.text:
        for line in el.text.splitlines():
            stripped = line.strip()
            if stripped:
                body_first_line = stripped
                break
    if msg and err_type and err_type not in msg:
        raw = f"{err_type}: {msg}"
    else:
        raw = msg or body_first_line or err_type or "Test failed"
    return sanitize_md(raw)


def find_test_result_files(root: Path) -> tuple[list[Path], list[Path]]:
    xml_found: set[Path] = set()
    watchdog_found: set[Path] = set()
    # Match **/build/test-results/**/*.{xml,WATCHDOG-TIMEOUT-*.txt}
    # including build-logic/convention/build/test-results/**
    for dirpath, dirnames, filenames in os.walk(root):
        # Prune .git and .gradle directories for speed
        dirnames[:] = [d for d in dirnames if d not in {".git", ".gradle", ".kotlin"}]
        p = Path(dirpath)
        parts = p.parts
        in_test_results = False
        for idx in range(len(parts) - 1):
            if parts[idx] == "build" and parts[idx + 1] == "test-results":
                in_test_results = True
                break
        if not in_test_results:
            continue
        for fname in filenames:
            if fname.endswith(".xml"):
                xml_found.add((p / fname).resolve())
            elif fname.startswith("WATCHDOG-TIMEOUT-") and fname.endswith(".txt"):
                watchdog_found.add((p / fname).resolve())
    return sorted(xml_found), sorted(watchdog_found)


def parse_watchdog_file(root: Path, watchdog_path: Path) -> dict:
    try:
        rel = str(watchdog_path.relative_to(root.resolve()))
    except ValueError:
        rel = str(watchdog_path)

    meta: dict[str, str] = {}
    stack_frames: list[str] = []
    fallback_line = ""
    in_test_stack = False

    try:
        text = watchdog_path.read_text(encoding="utf-8", errors="replace")
    except OSError as exc:
        return {
            "test_class": "(unreadable)",
            "test_method": watchdog_path.name,
            "timeout_ms": "",
            "elapsed_ms": "",
            "thread_name": "",
            "detail": sanitize_md(f"{rel}: {exc}"),
        }

    for raw_line in text.splitlines():
        line = raw_line.strip()
        if not line:
            continue
        if not fallback_line and line != "UNIT_TEST_WATCHDOG_TIMEOUT":
            fallback_line = line
        if line == "--- Test Thread Stack Trace ---":
            in_test_stack = True
            continue
        if line.startswith("--- ") and line.endswith(" ---"):
            in_test_stack = False
            continue
        if in_test_stack:
            if len(stack_frames) < 2:
                stack_frames.append(line)
            continue
        if "=" in line and not line.startswith("at "):
            key, val = line.split("=", 1)
            meta[key.strip()] = val.strip()

    test_class = meta.get("test_class") or "(unknown)"
    test_method = meta.get("test_method") or meta.get("display_name") or watchdog_path.name
    timeout_ms = meta.get("timeout_ms") or ""
    elapsed_ms = meta.get("elapsed_ms") or ""
    thread_name = meta.get("thread_name") or "(unknown)"
    stack_excerpt = " ; ".join(stack_frames) if stack_frames else fallback_line or "Watchdog timeout"
    return {
        "test_class": test_class,
        "test_method": test_method,
        "timeout_ms": f"{timeout_ms}ms" if timeout_ms else "n/a",
        "elapsed_ms": f"{elapsed_ms}ms" if elapsed_ms else "n/a",
        "thread_name": thread_name,
        "detail": sanitize_md(f"{stack_excerpt} ({rel})"),
    }


def collect_results(root: Path):
    xml_files, watchdog_files = find_test_result_files(root)
    passed_clean = 0
    skipped = 0
    flaky_tests = []
    failed_tests = []
    parse_errors = []
    watchdog_timeouts = [parse_watchdog_file(root, wf) for wf in watchdog_files]

    for xml_path in xml_files:
        try:
            tree = ET.parse(xml_path)
            xml_root = tree.getroot()
        except (ET.ParseError, OSError) as exc:
            try:
                rel = str(xml_path.relative_to(root.resolve()))
            except ValueError:
                rel = str(xml_path)
            parse_errors.append((rel, sanitize_md(str(exc))))
            continue

        grouped: dict[tuple[str, str], list[ET.Element]] = {}
        for tc in xml_root.iter("testcase"):
            classname = tc.attrib.get("classname") or "(unknown)"
            name = tc.attrib.get("name") or "(unknown)"
            grouped.setdefault((classname, name), []).append(tc)

        for (classname, name), attempts in grouped.items():
            failed_msgs = []
            flaky_msgs = []
            passed_count = 0
            skipped_count = 0

            for tc in attempts:
                failure_el = tc.find("failure")
                error_el = tc.find("error")
                skipped_el = tc.find("skipped")
                flaky_el = tc.find("flakyFailure")
                if flaky_el is None:
                    flaky_el = tc.find("flakyError")

                if failure_el is not None or error_el is not None:
                    failed_msgs.append(extract_error_message(failure_el if failure_el is not None else error_el))
                elif skipped_el is not None:
                    skipped_count += 1
                else:
                    passed_count += 1
                    if flaky_el is not None:
                        flaky_msgs.append(extract_error_message(flaky_el))

            total_attempts = len(attempts)
            if passed_count > 0 and (failed_msgs or flaky_msgs):
                initial_err = (failed_msgs or flaky_msgs)[0]
                flaky_tests.append((classname, name, total_attempts, initial_err))
            elif failed_msgs:
                failed_tests.append((classname, name, total_attempts, failed_msgs[-1]))
            elif skipped_count == total_attempts:
                skipped += 1
            else:
                passed_clean += 1

    total = passed_clean + len(flaky_tests) + len(failed_tests) + skipped
    return {
        "xml_count": len(xml_files),
        "total": total,
        "passed_clean": passed_clean,
        "flaky": flaky_tests,
        "failed": failed_tests,
        "skipped": skipped,
        "parse_errors": parse_errors,
        "watchdog_timeouts": watchdog_timeouts,
    }


def render_watchdog_section(lines: list[str], watchdog_timeouts: list[dict]) -> None:
    if not watchdog_timeouts:
        return
    lines.append(f"### Watchdog Timeouts ({len(watchdog_timeouts)})")
    lines.append("")
    lines.append("| Class | Test | Timeout | Elapsed | Thread | Diagnostic |")
    lines.append("| --- | --- | ---: | ---: | --- | --- |")
    for item in watchdog_timeouts[:MAX_ROWS]:
        lines.append(
            f"| `{sanitize_md(item['test_class'])}` | `{sanitize_md(item['test_method'])}` | "
            f"{sanitize_md(item['timeout_ms'])} | {sanitize_md(item['elapsed_ms'])} | "
            f"`{sanitize_md(item['thread_name'])}` | {item['detail']} |"
        )
    if len(watchdog_timeouts) > MAX_ROWS:
        lines.append(f"\n_... and {len(watchdog_timeouts) - MAX_ROWS} more watchdog timeout(s)._")
    lines.append("")


def build_markdown(title: str, stats: dict) -> str:
    lines = [f"## {title}", ""]
    if stats["xml_count"] == 0 and not stats["watchdog_timeouts"]:
        lines.append("No JUnit XML test result files found.")
        lines.append("")
        return "\n".join(lines)

    if stats["xml_count"] == 0:
        lines.append("No JUnit XML test result files found (watchdog timeout diagnostics captured below).")
        lines.append("")
        render_watchdog_section(lines, stats["watchdog_timeouts"])
        return "\n".join(lines)

    lines.append("| Total | Passed | Flaky (Passed After Retry) | Failed | Skipped | XML Files |")
    lines.append("| ---: | ---: | ---: | ---: | ---: | ---: |")
    lines.append(
        f"| {stats['total']} | {stats['passed_clean']} | {len(stats['flaky'])} | "
        f"{len(stats['failed'])} | {stats['skipped']} | {stats['xml_count']} |"
    )
    lines.append("")

    if stats["failed"]:
        lines.append(f"### Failed Tests ({len(stats['failed'])})")
        lines.append("")
        lines.append("| Class | Test | Attempts | Error |")
        lines.append("| --- | --- | ---: | --- |")
        for cls, name, attempts, err in stats["failed"][:MAX_ROWS]:
            lines.append(f"| `{sanitize_md(cls)}` | `{sanitize_md(name)}` | {attempts} | {err} |")
        if len(stats["failed"]) > MAX_ROWS:
            lines.append(f"\n_... and {len(stats['failed']) - MAX_ROWS} more failed test(s)._")
        lines.append("")

    render_watchdog_section(lines, stats["watchdog_timeouts"])

    if stats["flaky"]:
        lines.append(f"### Flaky Tests (Passed After Retry) ({len(stats['flaky'])})")
        lines.append("")
        lines.append("| Class | Test | Attempts | Initial Error |")
        lines.append("| --- | --- | ---: | --- |")
        for cls, name, attempts, err in stats["flaky"][:MAX_ROWS]:
            lines.append(f"| `{sanitize_md(cls)}` | `{sanitize_md(name)}` | {attempts} | {err} |")
        if len(stats["flaky"]) > MAX_ROWS:
            lines.append(f"\n_... and {len(stats['flaky']) - MAX_ROWS} more flaky test(s)._")
        lines.append("")

    if not stats["failed"] and not stats["flaky"] and not stats["watchdog_timeouts"]:
        lines.append("All executed tests passed without retries.")
        lines.append("")

    if stats["parse_errors"]:
        lines.append(f"### Unreadable JUnit XML Files ({len(stats['parse_errors'])})")
        lines.append("")
        for rel, err in stats["parse_errors"][:MAX_ROWS]:
            lines.append(f"- `{sanitize_md(rel)}`: {err}")
        lines.append("")

    return "\n".join(lines)


def main() -> int:
    root_dir = Path(sys.argv[1])
    output_file = sys.argv[2]
    title = sys.argv[3]

    stats = collect_results(root_dir)
    markdown = build_markdown(title, stats)

    if output_file:
        out_path = Path(output_file)
        out_path.parent.mkdir(parents=True, exist_ok=True)
        prefix = "\n" if out_path.exists() and out_path.stat().st_size > 0 else ""
        with out_path.open("a", encoding="utf-8") as fh:
            fh.write(prefix + markdown)
    else:
        sys.stdout.write(markdown)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
PY
}

run_self_test() {
  local tmp_root
  tmp_root="$(mktemp -d)"
  trap 'rm -rf "${tmp_root:-}"' RETURN

  # 1. Empty / no-XML run must succeed gracefully
  local empty_dir="${tmp_root}/empty"
  local empty_out="${tmp_root}/empty-summary.md"
  mkdir -p "$empty_dir"
  render_summary "$empty_dir" "$empty_out" "Empty Run"
  grep -Fq "## Empty Run" "$empty_out" || { echo "SELF-TEST FAILED: missing heading in empty run" >&2; return 1; }
  grep -Fq "No JUnit XML test result files found." "$empty_out" || { echo "SELF-TEST FAILED: missing empty notice" >&2; return 1; }

  # 2. Clean run
  local clean_dir="${tmp_root}/clean"
  local clean_out="${tmp_root}/clean-summary.md"
  mkdir -p "${clean_dir}/app/build/test-results/testStandardDebugUnitTest"
  cat > "${clean_dir}/app/build/test-results/testStandardDebugUnitTest/TEST-CleanTest.xml" <<'EOF'
<?xml version="1.0" encoding="UTF-8"?>
<testsuite name="com.example.CleanTest" tests="2" skipped="1" failures="0" errors="0">
  <testcase classname="com.example.CleanTest" name="passesCleanly()" time="0.12"/>
  <testcase classname="com.example.CleanTest" name="skippedCase()" time="0.00">
    <skipped/>
  </testcase>
</testsuite>
EOF
  render_summary "$clean_dir" "$clean_out" "Clean Run"
  grep -Fq "| 2 | 1 | 0 | 0 | 1 | 1 |" "$clean_out" || { echo "SELF-TEST FAILED: unexpected clean run counts" >&2; cat "$clean_out" >&2; return 1; }
  grep -Fq "All executed tests passed without retries." "$clean_out" || { echo "SELF-TEST FAILED: missing clean run banner" >&2; return 1; }

  # 3. Flaky pass-after-retry run (Gradle duplicate testcase + build-logic path + flakyFailure tag)
  local flaky_dir="${tmp_root}/flaky"
  local flaky_out="${tmp_root}/flaky-summary.md"
  mkdir -p "${flaky_dir}/feature/inbox/build/test-results/testDebugUnitTest"
  mkdir -p "${flaky_dir}/build-logic/convention/build/test-results/test"
  cat > "${flaky_dir}/feature/inbox/build/test-results/testDebugUnitTest/TEST-FlakyTest.xml" <<'EOF'
<?xml version="1.0" encoding="UTF-8"?>
<testsuite name="com.example.FlakyTest" tests="3" skipped="0" failures="1" errors="0">
  <testcase classname="com.example.FlakyTest" name="recoversOnRetry()" time="0.45">
    <failure message="ComposeTimeoutException: Condition still not satisfied after 30000 ms" type="androidx.compose.ui.test.ComposeTimeoutException">stacktrace</failure>
  </testcase>
  <testcase classname="com.example.FlakyTest" name="recoversOnRetry()" time="0.31"/>
  <testcase classname="com.example.FlakyTest" name="steadyTest()" time="0.05"/>
</testsuite>
EOF
  cat > "${flaky_dir}/build-logic/convention/build/test-results/test/TEST-ConventionTest.xml" <<'EOF'
<?xml version="1.0" encoding="UTF-8"?>
<testsuite name="com.example.ConventionTest" tests="1" skipped="0" failures="0" errors="0">
  <testcase classname="com.example.ConventionTest" name="flakyTagTest()" time="0.10">
    <flakyFailure message="Transient IO glitch" type="java.io.IOException"/>
  </testcase>
</testsuite>
EOF
  render_summary "$flaky_dir" "$flaky_out" "Flaky Run"
  grep -Fq "| 3 | 1 | 2 | 0 | 0 | 2 |" "$flaky_out" || { echo "SELF-TEST FAILED: unexpected flaky run counts" >&2; cat "$flaky_out" >&2; return 1; }
  grep -Fq "### Flaky Tests (Passed After Retry) (2)" "$flaky_out" || { echo "SELF-TEST FAILED: missing flaky section" >&2; return 1; }
  grep -Fq "recoversOnRetry()" "$flaky_out" || { echo "SELF-TEST FAILED: missing retried flaky test name" >&2; return 1; }
  grep -Fq "flakyTagTest()" "$flaky_out" || { echo "SELF-TEST FAILED: missing build-logic flaky test name" >&2; return 1; }
  if grep -Fq "### Failed Tests" "$flaky_out"; then
    echo "SELF-TEST FAILED: flaky-only run must not report hard failures" >&2
    return 1
  fi

  # 4. Hard failure run (exhausted retries + truncated long error message)
  local fail_dir="${tmp_root}/fail"
  local fail_out="${tmp_root}/fail-summary.md"
  mkdir -p "${fail_dir}/app/build/test-results/testStandardDebugUnitTest"
  local long_msg
  long_msg="$(python3 -c 'print("AssertionError: " + "x" * 240)')"
  cat > "${fail_dir}/app/build/test-results/testStandardDebugUnitTest/TEST-HardFailTest.xml" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<testsuite name="com.example.HardFailTest" tests="3" skipped="0" failures="2" errors="0">
  <testcase classname="com.example.HardFailTest" name="alwaysBroken()" time="0.20">
    <failure message="First failure" type="org.opentest4j.AssertionFailedError"/>
  </testcase>
  <testcase classname="com.example.HardFailTest" name="alwaysBroken()" time="0.21">
    <failure message="${long_msg}" type="org.opentest4j.AssertionFailedError"/>
  </testcase>
  <testcase classname="com.example.HardFailTest" name="healthyTest()" time="0.02"/>
</testsuite>
EOF
  render_summary "$fail_dir" "$fail_out" "Hard Failure Run"
  grep -Fq "| 2 | 1 | 0 | 1 | 0 | 1 |" "$fail_out" || { echo "SELF-TEST FAILED: unexpected hard failure counts" >&2; cat "$fail_out" >&2; return 1; }
  grep -Fq "### Failed Tests (1)" "$fail_out" || { echo "SELF-TEST FAILED: missing Failed Tests section" >&2; return 1; }
  grep -Fq "alwaysBroken()" "$fail_out" || { echo "SELF-TEST FAILED: missing failed test name" >&2; return 1; }
  grep -Fq "..." "$fail_out" || { echo "SELF-TEST FAILED: expected long error message to be truncated" >&2; return 1; }
  if grep -Fq "### Flaky Tests" "$fail_out"; then
    echo "SELF-TEST FAILED: exhausted retry failure must not be reported as flaky" >&2
    return 1
  fi

  # 5. Watchdog timeout diagnostic file alongside flushed JUnit XML
  local wd_xml_dir="${tmp_root}/watchdog_with_xml"
  local wd_xml_out="${tmp_root}/watchdog_with_xml.md"
  mkdir -p "${wd_xml_dir}/core/telephony/build/test-results/testDebugUnitTest"
  cat > "${wd_xml_dir}/core/telephony/build/test-results/testDebugUnitTest/TEST-PassingTest.xml" <<'EOF'
<?xml version="1.0" encoding="UTF-8"?>
<testsuite name="com.example.PassingTest" tests="1" skipped="0" failures="0" errors="0">
  <testcase classname="com.example.PassingTest" name="fastTest()" time="0.03"/>
</testsuite>
EOF
  cat > "${wd_xml_dir}/core/telephony/build/test-results/testDebugUnitTest/WATCHDOG-TIMEOUT-HungTest-deadlock-1700000000000.txt" <<'EOF'
UNIT_TEST_WATCHDOG_TIMEOUT
test_class=com.example.HungTest
test_method=deadlockTest
display_name=deadlockTest
unique_id=[engine:junit-vintage]/[runner:com.example.HungTest]/[test:deadlockTest(com.example.HungTest)]
timeout_ms=120000
elapsed_ms=120015
thread_name=Test worker
timestamp_utc=2026-12-28T10:00:00Z

--- Test Thread Stack Trace ---
    at java.base/java.lang.Thread.sleep(Native Method)
    at com.example.HungTest.deadlockTest(HungTest.kt:42)
EOF
  render_summary "$wd_xml_dir" "$wd_xml_out" "Watchdog With XML Run"
  grep -Fq "| 1 | 1 | 0 | 0 | 0 | 1 |" "$wd_xml_out" || { echo "SELF-TEST FAILED: unexpected XML counts in watchdog+XML run" >&2; cat "$wd_xml_out" >&2; return 1; }
  grep -Fq "### Watchdog Timeouts (1)" "$wd_xml_out" || { echo "SELF-TEST FAILED: missing Watchdog Timeouts section" >&2; cat "$wd_xml_out" >&2; return 1; }
  grep -Fq "com.example.HungTest" "$wd_xml_out" || { echo "SELF-TEST FAILED: missing hung test class in watchdog summary" >&2; return 1; }
  grep -Fq "deadlockTest" "$wd_xml_out" || { echo "SELF-TEST FAILED: missing hung test method in watchdog summary" >&2; return 1; }
  grep -Fq "120000ms" "$wd_xml_out" || { echo "SELF-TEST FAILED: missing timeout value in watchdog summary" >&2; return 1; }
  if grep -Fq "All executed tests passed without retries." "$wd_xml_out"; then
    echo "SELF-TEST FAILED: run with watchdog timeout must not print all-passed banner" >&2
    return 1
  fi

  # 6. Watchdog timeout diagnostic file with zero flushed JUnit XML files
  local wd_only_dir="${tmp_root}/watchdog_only"
  local wd_only_out="${tmp_root}/watchdog_only.md"
  mkdir -p "${wd_only_dir}/feature/inbox/build/test-results/testDebugUnitTest"
  cat > "${wd_only_dir}/feature/inbox/build/test-results/testDebugUnitTest/WATCHDOG-TIMEOUT-StalledTest-stuck-1700000000001.txt" <<'EOF'
UNIT_TEST_WATCHDOG_TIMEOUT
test_class=com.example.StalledTest
test_method=stuckInNativeWait
display_name=stuckInNativeWait
timeout_ms=120000
elapsed_ms=120042
thread_name=Test worker

--- Test Thread Stack Trace ---
    at com.example.StalledTest.stuckInNativeWait(StalledTest.kt:19)
EOF
  render_summary "$wd_only_dir" "$wd_only_out" "Watchdog Only Run"
  grep -Fq "No JUnit XML test result files found (watchdog timeout diagnostics captured below)." "$wd_only_out" || { echo "SELF-TEST FAILED: missing watchdog-only notice" >&2; cat "$wd_only_out" >&2; return 1; }
  grep -Fq "### Watchdog Timeouts (1)" "$wd_only_out" || { echo "SELF-TEST FAILED: missing Watchdog Timeouts section in zero-XML run" >&2; cat "$wd_only_out" >&2; return 1; }
  grep -Fq "com.example.StalledTest" "$wd_only_out" || { echo "SELF-TEST FAILED: missing stalled test class in zero-XML run" >&2; return 1; }
  grep -Fq "stuckInNativeWait" "$wd_only_out" || { echo "SELF-TEST FAILED: missing stalled test method in zero-XML run" >&2; return 1; }

  echo "publish_junit_summary.sh self-test passed."
}

ROOT_DIR="$DEFAULT_REPO_ROOT"
OUTPUT_FILE="${GITHUB_STEP_SUMMARY:-}"
TITLE="JUnit Test Summary"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --self-test)
      run_self_test
      exit 0
      ;;
    --root)
      if [[ $# -lt 2 ]]; then
        usage
        exit 2
      fi
      ROOT_DIR="$2"
      shift 2
      ;;
    --output)
      if [[ $# -lt 2 ]]; then
        usage
        exit 2
      fi
      OUTPUT_FILE="$2"
      shift 2
      ;;
    --title)
      if [[ $# -lt 2 ]]; then
        usage
        exit 2
      fi
      TITLE="$2"
      shift 2
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "Unknown argument: $1" >&2
      usage
      exit 2
      ;;
  esac
done

render_summary "$ROOT_DIR" "$OUTPUT_FILE" "$TITLE"
