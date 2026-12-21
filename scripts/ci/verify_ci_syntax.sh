#!/usr/bin/env bash
set -euo pipefail

# Validates repository shell hooks, CI scripts, and GitHub YAML files for syntax
# errors (fail-closed):
#   - POSIX sh + bash syntax check on .githooks/pre-commit
#   - bash syntax check on scripts/ci/*.sh
#   - YAML parse validation on .github/**/*.yml and .github/**/*.yaml
#
# Usage:
#   ./scripts/ci/verify_ci_syntax.sh [repo-root]
#   ./scripts/ci/verify_ci_syntax.sh --self-test

usage() {
  cat >&2 <<EOF
Usage:
  $0 [repo-root]
  $0 --self-test
EOF
}

validate_yaml_file() {
  local yaml_file="$1"
  if command -v python3 >/dev/null 2>&1 && python3 -c 'import yaml' >/dev/null 2>&1; then
    python3 -c 'import sys, yaml; yaml.safe_load(open(sys.argv[1], "r", encoding="utf-8"))' "$yaml_file"
  elif command -v ruby >/dev/null 2>&1 && ruby -ryaml -e 'exit 0' >/dev/null 2>&1; then
    ruby -ryaml -e 'YAML.safe_load(File.read(ARGV[0]), aliases: true)' "$yaml_file"
  else
    echo "ERROR: Cannot validate YAML '${yaml_file}': neither python3 (with PyYAML) nor ruby (with stdlib yaml) is available." >&2
    return 1
  fi
}

verify_syntax_in_root() {
  local root_dir="$1"
  local pre_commit_hook="${root_dir}/.githooks/pre-commit"
  local ci_scripts_dir="${root_dir}/scripts/ci"
  local github_dir="${root_dir}/.github"

  if [[ ! -f "$pre_commit_hook" ]]; then
    echo "ERROR: Missing git hook '${pre_commit_hook}'." >&2
    return 1
  fi

  sh -n "$pre_commit_hook" || return 1
  bash -n "$pre_commit_hook" || return 1

  if [[ ! -d "$ci_scripts_dir" ]]; then
    echo "ERROR: Missing CI scripts directory '${ci_scripts_dir}'." >&2
    return 1
  fi

  local sh_files=()
  while IFS= read -r -d '' file; do
    sh_files+=("$file")
  done < <(find "$ci_scripts_dir" -maxdepth 1 -type f -name '*.sh' -print0 | sort -z)

  if [[ "${#sh_files[@]}" -eq 0 ]]; then
    echo "ERROR: No CI shell scripts found under '${ci_scripts_dir}'." >&2
    return 1
  fi

  local file
  for file in "${sh_files[@]}"; do
    bash -n "$file" || return 1
  done

  if [[ ! -d "$github_dir" ]]; then
    echo "ERROR: Missing GitHub config directory '${github_dir}'." >&2
    return 1
  fi

  local yaml_files=()
  while IFS= read -r -d '' file; do
    yaml_files+=("$file")
  done < <(find "$github_dir" -type f \( -name '*.yml' -o -name '*.yaml' \) -print0 | sort -z)

  if [[ "${#yaml_files[@]}" -eq 0 ]]; then
    echo "ERROR: No YAML files found under '${github_dir}'." >&2
    return 1
  fi

  for file in "${yaml_files[@]}"; do
    validate_yaml_file "$file" || return 1
  done

  echo "Verified syntax for 1 git hook, ${#sh_files[@]} CI shell script(s), and ${#yaml_files[@]} GitHub YAML file(s)."
}

run_self_test() {
  local tmp_root
  tmp_root="$(mktemp -d)"
  trap 'rm -rf "${tmp_root:-}"' RETURN

  mkdir -p "${tmp_root}/.githooks" "${tmp_root}/scripts/ci" "${tmp_root}/.github/workflows"

  cat > "${tmp_root}/.githooks/pre-commit" <<'EOF'
#!/usr/bin/env sh
set -eu
echo "ok"
EOF

  cat > "${tmp_root}/scripts/ci/sample.sh" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
echo "ok"
EOF

  cat > "${tmp_root}/.github/workflows/sample.yml" <<'EOF'
name: Sample
on: [push]
jobs:
  check:
    runs-on: ubuntu-latest
    steps:
      - run: echo ok
EOF

  verify_syntax_in_root "$tmp_root" >/dev/null

  # Broken YAML must fail
  cat > "${tmp_root}/.github/workflows/broken.yml" <<'EOF'
name: Broken
on: [push
jobs:
EOF
  if verify_syntax_in_root "$tmp_root" >/dev/null 2>&1; then
    echo "SELF-TEST FAILED: expected invalid YAML to fail syntax verification" >&2
    return 1
  fi
  rm -f "${tmp_root}/.github/workflows/broken.yml"

  # Broken bash script must fail
  cat > "${tmp_root}/scripts/ci/broken.sh" <<'EOF'
#!/usr/bin/env bash
if true; then
  echo "missing fi"
EOF
  if verify_syntax_in_root "$tmp_root" >/dev/null 2>&1; then
    echo "SELF-TEST FAILED: expected invalid bash script to fail syntax verification" >&2
    return 1
  fi
  rm -f "${tmp_root}/scripts/ci/broken.sh"

  # Broken POSIX hook must fail
  cat > "${tmp_root}/.githooks/pre-commit" <<'EOF'
#!/usr/bin/env sh
if [ 1 -eq 1 ]; then
  echo "missing fi"
EOF
  if verify_syntax_in_root "$tmp_root" >/dev/null 2>&1; then
    echo "SELF-TEST FAILED: expected invalid pre-commit hook to fail syntax verification" >&2
    return 1
  fi

  echo "verify_ci_syntax.sh self-test passed."
}

case "${1:-}" in
  -h|--help)
    usage
    exit 0
    ;;
  --self-test)
    run_self_test
    exit 0
    ;;
  "")
    SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
    REPO_ROOT="$(cd "${SCRIPT_DIR}/../.." && pwd)"
    verify_syntax_in_root "$REPO_ROOT"
    ;;
  *)
    if [[ $# -gt 1 ]]; then
      usage
      exit 2
    fi
    verify_syntax_in_root "$1"
    ;;
esac
