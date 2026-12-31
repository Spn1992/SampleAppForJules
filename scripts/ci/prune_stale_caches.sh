#!/usr/bin/env bash
set -euo pipefail

# Prunes stale GitHub Actions caches for this repository:
#   - Lingering AVD snapshot caches (avd-*-google_apis-x86_64)
#   - Non-writer and non-default-branch gradle-home-v2|* caches
#   - Older default-branch android-lint gradle-home-v2|* commit generations (retains 2 newest)
#   - Non-default-branch setup-gradle split caches (gradle-<bucket>-vN-<32hex>)
#   - Older default-branch setup-gradle split caches per bucket (retains 2 newest by last_accessed_at/created_at)
#   - Duplicate PR security-scanners-* caches already present on the default branch
#
# Usage:
#   ./scripts/ci/prune_stale_caches.sh [--repo <owner/repo>] [--default-branch <branch>]
#   ./scripts/ci/prune_stale_caches.sh --plan <json-file> --default-branch <branch>
#   ./scripts/ci/prune_stale_caches.sh --self-test

usage() {
  cat >&2 <<EOF
Usage:
  $0 [--repo <owner/repo>] [--default-branch <branch>]
  $0 --plan <json-file> --default-branch <branch>
  $0 --self-test
EOF
}

plan_deletions() {
  local default_branch="$1"
  local caches_file="$2"

  if [[ ! -s "$caches_file" ]] || ! grep -q '[^[:space:]]' "$caches_file"; then
    return 0
  fi

  python3 - "$default_branch" "$caches_file" <<'PY'
import json
import re
import sys

default_branch = sys.argv[1]
caches_path = sys.argv[2]
default_ref = f"refs/heads/{default_branch}"

with open(caches_path, "r", encoding="utf-8") as fh:
    raw = fh.read().strip()

if not raw:
    sys.exit(0)

try:
    payload = json.loads(raw)
except json.JSONDecodeError as exc:
    print(f"Warning: Unable to parse Actions caches JSON ({exc}); skipping cache pruning.", file=sys.stderr)
    sys.exit(0)

if isinstance(payload, dict):
    pages = [payload]
elif isinstance(payload, list):
    pages = [page for page in payload if isinstance(page, dict)]
else:
    print(
        f"Warning: Unexpected Actions caches JSON payload type ({type(payload).__name__}); skipping cache pruning.",
        file=sys.stderr,
    )
    sys.exit(0)

caches = [
    c
    for page in pages
    for c in (page.get("actions_caches") or [])
    if isinstance(c, dict) and "id" in c
]

writer_re = re.compile(r"^gradle-home-v2\|[^|]+\|android-lint(?:\[|-|$)")
sha_re = re.compile(r"-([0-9a-f]{40})$")
avd_re = re.compile(r"^avd-.*-google_apis-x86_64$")
split_gradle_re = re.compile(
    r"^(gradle-(?:transforms|dependencies|build-cache|wrapper-zips|generated-gradle-jars|kotlin-dsl|groovy-dsl|instrumented-jars)-v\d+)-[0-9a-f]{32}$"
)

default_scanner_keys = {
    c["key"]
    for c in caches
    if c.get("ref") == default_ref and c.get("key", "").startswith("security-scanners-")
}

writer_default_generations = {}
split_default_buckets = {}
to_delete = {}

for cache in caches:
    cid = cache["id"]
    key = cache.get("key") or ""
    ref = cache.get("ref") or ""

    if avd_re.match(key):
        to_delete[cid] = (key, ref, "lingering-avd")
    elif key.startswith("gradle-home-v2|"):
        if not writer_re.match(key):
            to_delete[cid] = (key, ref, "non-writer-gradle")
        elif ref != default_ref:
            to_delete[cid] = (key, ref, "non-default-writer-gradle")
        else:
            sha_match = sha_re.search(key)
            gen_key = sha_match.group(1) if sha_match else key
            writer_default_generations.setdefault(gen_key, []).append(cache)
    else:
        split_match = split_gradle_re.match(key)
        if split_match:
            if ref != default_ref:
                to_delete[cid] = (key, ref, "non-default-split-gradle")
            else:
                bucket = split_match.group(1)
                split_default_buckets.setdefault(bucket, []).append(cache)
        elif key.startswith("security-scanners-") and ref.startswith("refs/pull/") and key in default_scanner_keys:
            to_delete[cid] = (key, ref, "duplicate-pr-scanner")

sorted_gens = sorted(
    writer_default_generations.items(),
    key=lambda item: max((c.get("created_at") or "") for c in item[1]),
    reverse=True,
)
for _, gen_caches in sorted_gens[2:]:
    for cache in gen_caches:
        to_delete[cache["id"]] = (cache.get("key") or "", cache.get("ref") or "", "old-gradle-generation")

for _, bucket_caches in split_default_buckets.items():
    sorted_bucket = sorted(
        bucket_caches,
        key=lambda c: (
            c.get("last_accessed_at") or c.get("created_at") or "",
            c.get("created_at") or "",
        ),
        reverse=True,
    )
    for cache in sorted_bucket[2:]:
        to_delete[cache["id"]] = (cache.get("key") or "", cache.get("ref") or "", "old-split-gradle")

for cid, (key, ref, reason) in sorted(to_delete.items()):
    print(f"{cid}\t{reason}\t{ref}\t{key}")
PY
}

prune_live() {
  local repo="$1"
  local default_branch="$2"

  gh api "repos/${repo}/actions/cache/usage" || true

  local caches_file api_err_file
  caches_file="$(mktemp)"
  api_err_file="$(mktemp)"
  trap 'rm -f "${caches_file:-}" "${api_err_file:-}"' RETURN

  if ! gh api --paginate --slurp "repos/${repo}/actions/caches?per_page=100" >"$caches_file" 2>"$api_err_file"; then
    local api_err
    api_err="$(cat "$api_err_file" 2>/dev/null || true)"
    echo "Warning: Failed to list Actions caches via gh api; skipping cache pruning. ${api_err}" >&2
    return 0
  fi

  if [[ ! -s "$caches_file" ]] || ! grep -q '[^[:space:]]' "$caches_file"; then
    echo "No Actions caches returned (empty response); skipping cache pruning."
    return 0
  fi

  local delete_targets
  delete_targets="$(plan_deletions "$default_branch" "$caches_file")"

  if [[ -z "$delete_targets" ]]; then
    echo "No stale caches to prune."
    return 0
  fi

  local cache_id reason cache_ref cache_key output
  while IFS=$'\t' read -r cache_id reason cache_ref cache_key; do
    [[ -z "$cache_id" ]] && continue
    if output="$(gh api -X DELETE "repos/${repo}/actions/caches/${cache_id}" 2>&1)"; then
      echo "Deleted cache ${cache_id} [${reason}] (${cache_ref}: ${cache_key})"
    elif printf '%s' "$output" | grep -Eq "HTTP 404|404 Not Found"; then
      echo "Cache ${cache_id} already deleted (HTTP 404); skipping."
    else
      echo "Failed to delete cache ${cache_id}: ${output}" >&2
      return 1
    fi
  done <<< "$delete_targets"

  gh api "repos/${repo}/actions/cache/usage" || true
}

run_self_test() {
  local tmp_root
  tmp_root="$(mktemp -d)"
  trap 'rm -rf "${tmp_root:-}"' RETURN

  # 1. Empty, whitespace, empty-list, and malformed JSON payloads must succeed with no deletions
  local empty_file="${tmp_root}/empty.json"
  local ws_file="${tmp_root}/whitespace.json"
  local empty_arr_file="${tmp_root}/empty-array.json"
  local empty_page_file="${tmp_root}/empty-page.json"
  local bad_json_file="${tmp_root}/malformed.json"

  : > "$empty_file"
  printf '   \n\t  \n' > "$ws_file"
  printf '[]\n' > "$empty_arr_file"
  printf '[{"total_count": 0, "actions_caches": []}]\n' > "$empty_page_file"
  printf '<html>502 Bad Gateway</html>\n' > "$bad_json_file"

  local out
  for f in "$empty_file" "$ws_file" "$empty_arr_file" "$empty_page_file"; do
    out="$(plan_deletions "main" "$f")"
    if [[ -n "$out" ]]; then
      echo "SELF-TEST FAILED: expected empty plan for ${f}, got: ${out}" >&2
      return 1
    fi
  done

  local bad_err="${tmp_root}/malformed.err"
  out="$(plan_deletions "main" "$bad_json_file" 2>"$bad_err")"
  if [[ -n "$out" ]] || ! grep -Fq "Unable to parse Actions caches JSON" "$bad_err"; then
    echo "SELF-TEST FAILED: expected malformed JSON warning and empty output" >&2
    return 1
  fi

  # 2. Comprehensive classification fixture
  local fixture="${tmp_root}/caches.json"
  cat > "$fixture" <<'JSON'
[
  {
    "total_count": 20,
    "actions_caches": [
      {
        "id": 1,
        "key": "avd-34-google_apis-x86_64",
        "ref": "refs/heads/main",
        "created_at": "2026-12-20T01:00:00Z",
        "last_accessed_at": "2026-12-20T01:00:00Z"
      },
      {
        "id": 2,
        "key": "gradle-home-v2|Linux-X64|unit-tests-1111111111111111111111111111111111111111",
        "ref": "refs/heads/main",
        "created_at": "2026-12-20T02:00:00Z",
        "last_accessed_at": "2026-12-20T02:00:00Z"
      },
      {
        "id": 3,
        "key": "gradle-home-v2|Linux-X64|android-lint-2222222222222222222222222222222222222222",
        "ref": "refs/pull/42/merge",
        "created_at": "2026-12-20T03:00:00Z",
        "last_accessed_at": "2026-12-20T03:00:00Z"
      },
      {
        "id": 4,
        "key": "gradle-home-v2|Linux-X64|android-lint-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
        "ref": "refs/heads/main",
        "created_at": "2026-12-22T03:00:00Z",
        "last_accessed_at": "2026-12-22T03:00:00Z"
      },
      {
        "id": 5,
        "key": "gradle-home-v2|Linux-X64|android-lint-bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
        "ref": "refs/heads/main",
        "created_at": "2026-12-21T03:00:00Z",
        "last_accessed_at": "2026-12-21T03:00:00Z"
      },
      {
        "id": 6,
        "key": "gradle-home-v2|Linux-X64|android-lint-cccccccccccccccccccccccccccccccccccccccc",
        "ref": "refs/heads/main",
        "created_at": "2026-12-19T03:00:00Z",
        "last_accessed_at": "2026-12-19T03:00:00Z"
      },
      {
        "id": 7,
        "key": "gradle-transforms-v1-00000000000000000000000000000001",
        "ref": "refs/pull/42/merge",
        "created_at": "2026-12-22T05:00:00Z",
        "last_accessed_at": "2026-12-22T05:00:00Z"
      },
      {
        "id": 8,
        "key": "gradle-dependencies-v1-00000000000000000000000000000002",
        "ref": "refs/heads/feature-branch",
        "created_at": "2026-12-22T05:00:00Z",
        "last_accessed_at": "2026-12-22T05:00:00Z"
      },
      {
        "id": 9,
        "key": "gradle-transforms-v1-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
        "ref": "refs/heads/main",
        "created_at": "2026-12-18T01:00:00Z",
        "last_accessed_at": "2026-12-22T10:00:00Z"
      },
      {
        "id": 10,
        "key": "gradle-transforms-v1-bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
        "ref": "refs/heads/main",
        "created_at": "2026-12-21T10:00:00Z",
        "last_accessed_at": null
      },
      {
        "id": 11,
        "key": "gradle-transforms-v1-cccccccccccccccccccccccccccccccc",
        "ref": "refs/heads/main",
        "created_at": "2026-12-20T10:00:00Z",
        "last_accessed_at": "2026-12-20T12:00:00Z"
      },
      {
        "id": 12,
        "key": "gradle-transforms-v1-dddddddddddddddddddddddddddddddd",
        "ref": "refs/heads/main",
        "created_at": "2026-12-19T10:00:00Z",
        "last_accessed_at": "2026-12-19T12:00:00Z"
      }
    ]
  },
  {
    "total_count": 20,
    "actions_caches": [
      {
        "id": 13,
        "key": "gradle-build-cache-v2-11111111111111111111111111111111",
        "ref": "refs/heads/main",
        "created_at": "2026-12-22T01:00:00Z",
        "last_accessed_at": "2026-12-22T01:00:00Z"
      },
      {
        "id": 14,
        "key": "gradle-build-cache-v2-22222222222222222222222222222222",
        "ref": "refs/heads/main",
        "created_at": "2026-12-21T01:00:00Z",
        "last_accessed_at": "2026-12-21T01:00:00Z"
      },
      {
        "id": 15,
        "key": "gradle-kotlin-dsl-v1-33333333333333333333333333333333",
        "ref": "refs/heads/main",
        "created_at": "2026-12-19T01:00:00Z",
        "last_accessed_at": "2026-12-19T01:00:00Z"
      },
      {
        "id": 16,
        "key": "security-scanners-gitleaks-Linux-X64-hash1",
        "ref": "refs/heads/main",
        "created_at": "2026-12-20T01:00:00Z",
        "last_accessed_at": "2026-12-22T01:00:00Z"
      },
      {
        "id": 17,
        "key": "security-scanners-gitleaks-Linux-X64-hash1",
        "ref": "refs/pull/42/merge",
        "created_at": "2026-12-22T01:00:00Z",
        "last_accessed_at": "2026-12-22T01:00:00Z"
      },
      {
        "id": 18,
        "key": "security-scanners-gitleaks-Linux-X64-hash2",
        "ref": "refs/pull/42/merge",
        "created_at": "2026-12-22T01:00:00Z",
        "last_accessed_at": "2026-12-22T01:00:00Z"
      },
      {
        "id": 19,
        "key": "third-party-custom-cache-v1-abcdef",
        "ref": "refs/pull/42/merge",
        "created_at": "2026-12-18T01:00:00Z",
        "last_accessed_at": "2026-12-18T01:00:00Z"
      },
      {
        "id": 20,
        "key": "gradle-home-v2|Linux-X64|static-analysis-and-sbom-dddddddddddddddddddddddddddddddddddddddd",
        "ref": "refs/heads/main",
        "created_at": "2026-12-22T04:00:00Z",
        "last_accessed_at": "2026-12-22T04:00:00Z"
      }
    ]
  }
]
JSON

  local plan_out
  plan_out="$(plan_deletions "main" "$fixture")"

  local expected_ids="1 2 3 6 7 8 11 12 17 20"
  local actual_ids
  actual_ids="$(printf '%s\n' "$plan_out" | awk -F'\t' '{print $1}' | xargs)"
  if [[ "$actual_ids" != "$expected_ids" ]]; then
    echo "SELF-TEST FAILED: expected delete IDs '${expected_ids}', got '${actual_ids}'" >&2
    printf '%s\n' "$plan_out" >&2
    return 1
  fi

  printf '%s\n' "$plan_out" | grep -Fq $'1\tlingering-avd\trefs/heads/main\tavd-34-google_apis-x86_64' || { echo "SELF-TEST FAILED: missing lingering-avd" >&2; return 1; }
  printf '%s\n' "$plan_out" | grep -Fq $'2\tnon-writer-gradle\t' || { echo "SELF-TEST FAILED: missing non-writer-gradle" >&2; return 1; }
  printf '%s\n' "$plan_out" | grep -Fq $'3\tnon-default-writer-gradle\t' || { echo "SELF-TEST FAILED: missing non-default-writer-gradle" >&2; return 1; }
  printf '%s\n' "$plan_out" | grep -Fq $'6\told-gradle-generation\t' || { echo "SELF-TEST FAILED: missing old-gradle-generation" >&2; return 1; }
  printf '%s\n' "$plan_out" | grep -Fq $'7\tnon-default-split-gradle\t' || { echo "SELF-TEST FAILED: missing non-default-split-gradle (PR)" >&2; return 1; }
  printf '%s\n' "$plan_out" | grep -Fq $'8\tnon-default-split-gradle\t' || { echo "SELF-TEST FAILED: missing non-default-split-gradle (branch)" >&2; return 1; }
  printf '%s\n' "$plan_out" | grep -Fq $'11\told-split-gradle\t' || { echo "SELF-TEST FAILED: missing old-split-gradle (11)" >&2; return 1; }
  printf '%s\n' "$plan_out" | grep -Fq $'12\told-split-gradle\t' || { echo "SELF-TEST FAILED: missing old-split-gradle (12)" >&2; return 1; }
  printf '%s\n' "$plan_out" | grep -Fq $'17\tduplicate-pr-scanner\t' || { echo "SELF-TEST FAILED: missing duplicate-pr-scanner" >&2; return 1; }
  printf '%s\n' "$plan_out" | grep -Fq $'20\tnon-writer-gradle\trefs/heads/main\tgradle-home-v2|Linux-X64|static-analysis-and-sbom-dddddddddddddddddddddddddddddddddddddddd' || { echo "SELF-TEST FAILED: missing legacy static-analysis-and-sbom non-writer-gradle" >&2; return 1; }

  # 3. Live-mode mocked gh tests: HTTP 404 delete race tolerance, gh api list failure, and empty response
  local mock_bin="${tmp_root}/bin"
  local deleted_log="${tmp_root}/deleted.log"
  mkdir -p "$mock_bin"

  cat > "${mock_bin}/gh" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
mode="${MOCK_GH_MODE:-normal}"
if [[ "${1:-}" != "api" ]]; then
  exit 1
fi
shift
if [[ "${1:-}" == "-X" && "${2:-}" == "DELETE" ]]; then
  endpoint="${3:-}"
  cid="${endpoint##*/}"
  if [[ "$cid" == "2" ]]; then
    echo "gh: Cache not found (HTTP 404)" >&2
    exit 1
  fi
  echo "$cid" >> "$MOCK_DELETED_LOG"
  exit 0
fi
if [[ "${1:-}" == "--paginate" ]]; then
  case "$mode" in
    normal)
      cat "$MOCK_FIXTURE"
      exit 0
      ;;
    empty)
      exit 0
      ;;
    fail)
      echo "gh: HTTP 503 Service Unavailable" >&2
      exit 1
      ;;
  esac
fi
# cache/usage endpoint
echo '{"active_caches_count": 0, "active_caches_size_in_bytes": 0}'
MOCK
  chmod +x "${mock_bin}/gh"

  local live_out
  : > "$deleted_log"
  live_out="$(PATH="${mock_bin}:${PATH}" MOCK_GH_MODE=normal MOCK_FIXTURE="$fixture" MOCK_DELETED_LOG="$deleted_log" prune_live "owner/repo" "main")"
  printf '%s\n' "$live_out" | grep -Fq "Cache 2 already deleted (HTTP 404); skipping." || { echo "SELF-TEST FAILED: HTTP 404 tolerance failed" >&2; return 1; }
  printf '%s\n' "$live_out" | grep -Fq "Deleted cache 1 [lingering-avd]" || { echo "SELF-TEST FAILED: expected cache 1 deletion log" >&2; return 1; }
  local logged_deletes
  logged_deletes="$(xargs < "$deleted_log")"
  if [[ "$logged_deletes" != "1 3 6 7 8 11 12 17 20" ]]; then
    echo "SELF-TEST FAILED: unexpected mocked delete IDs '${logged_deletes}'" >&2
    return 1
  fi

  local empty_live_out
  empty_live_out="$(PATH="${mock_bin}:${PATH}" MOCK_GH_MODE=empty MOCK_FIXTURE="$fixture" MOCK_DELETED_LOG="$deleted_log" prune_live "owner/repo" "main")"
  printf '%s\n' "$empty_live_out" | grep -Fq "No Actions caches returned (empty response); skipping cache pruning." || { echo "SELF-TEST FAILED: empty gh api stdout handling failed" >&2; return 1; }

  local fail_live_err="${tmp_root}/fail-live.err"
  PATH="${mock_bin}:${PATH}" MOCK_GH_MODE=fail MOCK_FIXTURE="$fixture" MOCK_DELETED_LOG="$deleted_log" prune_live "owner/repo" "main" >/dev/null 2>"$fail_live_err"
  grep -Fq "Failed to list Actions caches via gh api; skipping cache pruning." "$fail_live_err" || { echo "SELF-TEST FAILED: gh api failure handling failed" >&2; return 1; }

  echo "prune_stale_caches.sh self-test passed."
}

PLAN_FILE=""
DEFAULT_BRANCH_ARG="${DEFAULT_BRANCH:-}"
REPO_ARG="${GITHUB_REPOSITORY:-}"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --self-test)
      run_self_test
      exit 0
      ;;
    --plan)
      if [[ $# -lt 2 ]]; then
        usage
        exit 2
      fi
      PLAN_FILE="$2"
      shift 2
      ;;
    --default-branch)
      if [[ $# -lt 2 ]]; then
        usage
        exit 2
      fi
      DEFAULT_BRANCH_ARG="$2"
      shift 2
      ;;
    --repo)
      if [[ $# -lt 2 ]]; then
        usage
        exit 2
      fi
      REPO_ARG="$2"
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

if [[ -n "$PLAN_FILE" ]]; then
  if [[ ! -f "$PLAN_FILE" ]]; then
    echo "Error: Plan JSON file not found: ${PLAN_FILE}" >&2
    exit 2
  fi
  if [[ -z "$DEFAULT_BRANCH_ARG" ]]; then
    echo "Error: --default-branch (or DEFAULT_BRANCH) is required with --plan." >&2
    usage
    exit 2
  fi
  plan_deletions "$DEFAULT_BRANCH_ARG" "$PLAN_FILE"
  exit 0
fi

if [[ -z "$REPO_ARG" || -z "$DEFAULT_BRANCH_ARG" ]]; then
  echo "Error: GITHUB_REPOSITORY (or --repo) and DEFAULT_BRANCH (or --default-branch) are required." >&2
  usage
  exit 2
fi

prune_live "$REPO_ARG" "$DEFAULT_BRANCH_ARG"
