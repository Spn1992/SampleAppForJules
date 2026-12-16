#!/usr/bin/env bash
set -euo pipefail

# Verifies that every external GitHub Actions `uses:` reference in
# `.github/workflows/` and `.github/actions/` is pinned to a full 40-character
# lowercase hexadecimal commit SHA (with optional trailing version comment).
#
# Local composite action references (`./...`) and digest-pinned container
# references (`docker://...@sha256:<64-hex>`) are permitted.
#
# Usage:
#   ./scripts/ci/verify_action_pins.sh [repo-root]
#   ./scripts/ci/verify_action_pins.sh --self-test

readonly EXTERNAL_SHA_REGEX='^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+(/[A-Za-z0-9_./-]+)?@[0-9a-f]{40}([[:space:]]+#.*)?$'
readonly LOCAL_ACTION_REGEX='^\./[^[:space:]#]+([[:space:]]+#.*)?$'
readonly DOCKER_DIGEST_REGEX='^docker://[^[:space:]#]+@sha256:[0-9a-f]{64}([[:space:]]+#.*)?$'

usage() {
  cat >&2 <<EOF
Usage:
  $0 [repo-root]
  $0 --self-test
EOF
}

verify_action_pins_in_root() {
  local root_dir="$1"
  local workflows_dir="${root_dir}/.github/workflows"
  local actions_dir="${root_dir}/.github/actions"

  local search_dirs=()
  [[ -d "$workflows_dir" ]] && search_dirs+=("$workflows_dir")
  [[ -d "$actions_dir" ]] && search_dirs+=("$actions_dir")

  if [[ "${#search_dirs[@]}" -eq 0 ]]; then
    echo "ERROR: Neither .github/workflows nor .github/actions exists under '${root_dir}'." >&2
    return 1
  fi

  local yaml_files=()
  while IFS= read -r -d '' file; do
    yaml_files+=("$file")
  done < <(find "${search_dirs[@]}" -type f \( -name '*.yml' -o -name '*.yaml' \) -print0 | sort -z)

  if [[ "${#yaml_files[@]}" -eq 0 ]]; then
    echo "ERROR: No workflow or action YAML files found under '${root_dir}/.github/'." >&2
    return 1
  fi

  local violations=0
  local checked_uses=0
  local file line_no raw_line trimmed value ref_part comment_part

  for file in "${yaml_files[@]}"; do
    line_no=0
    while IFS= read -r raw_line || [[ -n "$raw_line" ]]; do
      line_no=$((line_no + 1))
      # Strip trailing CR if present
      raw_line="${raw_line%$'\r'}"
      # Skip blank or comment-only lines
      if [[ "$raw_line" =~ ^[[:space:]]*(#|$) ]]; then
        continue
      fi
      # Match YAML `uses:` or `- uses:` keys
      if [[ "$raw_line" =~ ^[[:space:]]*(-[[:space:]]+)?uses:[[:space:]]*(.*)$ ]]; then
        value="${BASH_REMATCH[2]}"
        # Trim leading/trailing whitespace
        trimmed="$(printf '%s' "$value" | sed -e 's/^[[:space:]]*//' -e 's/[[:space:]]*$//')"

        # Handle quoted uses values such as `uses: "actions/checkout@<sha>" # v7`
        if [[ "$trimmed" =~ ^\"([^\"]+)\"([[:space:]]+#.*)?$ ]]; then
          ref_part="${BASH_REMATCH[1]}"
          comment_part="${BASH_REMATCH[2]:-}"
          trimmed="${ref_part}${comment_part}"
        elif [[ "$trimmed" =~ ^\'([^\']+)\'([[:space:]]+#.*)?$ ]]; then
          ref_part="${BASH_REMATCH[1]}"
          comment_part="${BASH_REMATCH[2]:-}"
          trimmed="${ref_part}${comment_part}"
        fi

        checked_uses=$((checked_uses + 1))

        if [[ "$trimmed" =~ $LOCAL_ACTION_REGEX ]]; then
          continue
        fi
        if [[ "$trimmed" =~ $DOCKER_DIGEST_REGEX ]]; then
          continue
        fi
        if [[ "$trimmed" =~ $EXTERNAL_SHA_REGEX ]]; then
          continue
        fi

        echo "Unpinned GitHub Action reference at ${file}:${line_no}: ${raw_line}" >&2
        violations=$((violations + 1))
      fi
    done < "$file"
  done

  if [[ "$violations" -gt 0 ]]; then
    echo "ERROR: Found ${violations} unpinned GitHub Action reference(s). Pin every external action to a 40-character lowercase commit SHA." >&2
    return 1
  fi

  echo "Verified ${checked_uses} GitHub Action reference(s) across ${#yaml_files[@]} YAML file(s): all external actions are pinned to 40-character commit SHAs."
  return 0
}

run_self_test() {
  local tmp_dir
  tmp_dir="$(mktemp -d)"
  trap 'rm -rf "$tmp_dir"' RETURN

  # 1) Valid fixture: pinned external action, subpath action, local composite action, digest-pinned docker image
  local valid_root="${tmp_dir}/valid"
  mkdir -p "${valid_root}/.github/workflows" "${valid_root}/.github/actions/setup"
  cat > "${valid_root}/.github/workflows/ci.yml" <<'EOF'
name: Valid CI
on: [push]
jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1 # v7.0.1
      - uses: ./.github/actions/setup
      - uses: "actions/upload-artifact@ea165f8d65b6e75b540449e92b4886f43607fa02" # v4.6.2
      - uses: docker://alpine@sha256:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef # alpine
      # uses: actions/checkout@v4 (commented out, must be ignored)
EOF
  cat > "${valid_root}/.github/actions/setup/action.yml" <<'EOF'
name: Setup
runs:
  using: composite
  steps:
    - uses: gradle/actions/setup-gradle@ed408507eac070d1f99cc633dbcf757c94c7933a # v4.4.3
EOF
  if ! verify_action_pins_in_root "$valid_root" >/dev/null; then
    echo "Self-test failed: expected valid SHA-pinned fixture to pass" >&2
    exit 1
  fi

  # 2) Mutable tag in workflow must fail
  local tag_root="${tmp_dir}/mutable_tag"
  mkdir -p "${tag_root}/.github/workflows"
  cat > "${tag_root}/.github/workflows/ci.yml" <<'EOF'
jobs:
  build:
    steps:
      - uses: actions/checkout@v7
EOF
  if verify_action_pins_in_root "$tag_root" >/dev/null 2>&1; then
    echo "Self-test failed: expected mutable tag @v7 to be rejected" >&2
    exit 1
  fi

  # 3) Branch reference must fail
  local branch_root="${tmp_dir}/branch_ref"
  mkdir -p "${branch_root}/.github/workflows"
  cat > "${branch_root}/.github/workflows/ci.yml" <<'EOF'
jobs:
  build:
    steps:
      - uses: actions/checkout@main
EOF
  if verify_action_pins_in_root "$branch_root" >/dev/null 2>&1; then
    echo "Self-test failed: expected branch ref @main to be rejected" >&2
    exit 1
  fi

  # 4) Short SHA must fail
  local short_sha_root="${tmp_dir}/short_sha"
  mkdir -p "${short_sha_root}/.github/workflows"
  cat > "${short_sha_root}/.github/workflows/ci.yml" <<'EOF'
jobs:
  build:
    steps:
      - uses: actions/checkout@3d3c42e
EOF
  if verify_action_pins_in_root "$short_sha_root" >/dev/null 2>&1; then
    echo "Self-test failed: expected short SHA to be rejected" >&2
    exit 1
  fi

  # 5) Uppercase hex SHA must fail
  local upper_sha_root="${tmp_dir}/upper_sha"
  mkdir -p "${upper_sha_root}/.github/workflows"
  cat > "${upper_sha_root}/.github/workflows/ci.yml" <<'EOF'
jobs:
  build:
    steps:
      - uses: actions/checkout@3D3C42E5AAC5BA805825DA76410C181273BA90B1
EOF
  if verify_action_pins_in_root "$upper_sha_root" >/dev/null 2>&1; then
    echo "Self-test failed: expected uppercase hex SHA to be rejected" >&2
    exit 1
  fi

  # 6) Unpinned docker:// image must fail
  local docker_root="${tmp_dir}/unpinned_docker"
  mkdir -p "${docker_root}/.github/workflows"
  cat > "${docker_root}/.github/workflows/ci.yml" <<'EOF'
jobs:
  build:
    steps:
      - uses: docker://alpine:3.20
EOF
  if verify_action_pins_in_root "$docker_root" >/dev/null 2>&1; then
    echo "Self-test failed: expected unpinned docker:// image to be rejected" >&2
    exit 1
  fi

  # 7) Unpinned action inside composite action under .github/actions/ must fail
  local composite_root="${tmp_dir}/unpinned_composite"
  mkdir -p "${composite_root}/.github/actions/bad"
  cat > "${composite_root}/.github/actions/bad/action.yml" <<'EOF'
runs:
  using: composite
  steps:
    - uses: android-actions/setup-android@v4
EOF
  if verify_action_pins_in_root "$composite_root" >/dev/null 2>&1; then
    echo "Self-test failed: expected unpinned composite action to be rejected" >&2
    exit 1
  fi

  echo "Self-test passed: verified valid SHA-pinned workflows/actions and rejection of mutable tags, branches, short/uppercase SHAs, unpinned docker images, and unpinned composite actions."
}

if [[ $# -eq 1 && "$1" == "--self-test" ]]; then
  run_self_test
  exit 0
fi

if [[ $# -gt 1 || ( $# -eq 1 && "$1" == -* ) ]]; then
  usage
  exit 2
fi

if [[ $# -eq 1 ]]; then
  target_root="$1"
else
  script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
  target_root="$(cd "${script_dir}/../.." && pwd)"
fi

verify_action_pins_in_root "$target_root"
