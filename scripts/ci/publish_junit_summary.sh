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


def find_junit_xml_files(root: Path) -> list[Path]:
    found: set[Path] = set()
    # Match **/build/test-results/**/*.xml and build-logic/convention/build/test-results/**/*.xml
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
                found.add((p / fname).resolve())
    return sorted(found)


def collect_results(root: Path):
    xml_files = find_junit_xml_files(root)
    passed_clean = 0
    skipped = 0
    flaky_tests = []
    failed_tests = []
    parse_errors = []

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
    }


def build_markdown(title: str, stats: dict) -> str:
    lines = [f"## {title}", ""]
    if stats["xml_count"] == 0:
        lines.append("No JUnit XML test result files found.")
        lines.append("")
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

    if not stats["failed"] and not stats["flaky"]:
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
