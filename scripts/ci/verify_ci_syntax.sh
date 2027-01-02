#!/usr/bin/env bash
set -euo pipefail

# Validates repository shell hooks, CI scripts, and GitHub YAML files for syntax
# and static semantic errors (fail-closed):
#   - POSIX sh + bash syntax check and shellcheck --shell=sh on .githooks/pre-commit
#   - bash syntax check and shellcheck --shell=bash on scripts/ci/*.sh
#   - YAML parse validation on .github/**/*.yml and .github/**/*.yaml
#   - actionlint workflow semantic/expression/shellcheck linting on .github/workflows/*.{yml,yaml}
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

require_linter() {
  local tool="$1"
  if ! command -v "$tool" >/dev/null 2>&1; then
    echo "ERROR: Required linter '${tool}' is not installed or not on PATH." >&2
    if [[ "$tool" == "actionlint" ]]; then
      echo "Install SHA-256-verified actionlint via: ./scripts/ci/install_security_scanners.sh /usr/local/bin --only actionlint" >&2
    elif [[ "$tool" == "shellcheck" ]]; then
      echo "Install shellcheck via your package manager (e.g. 'sudo apt-get install shellcheck' or 'brew install shellcheck')." >&2
    fi
    return 1
  fi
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
  local workflows_dir="${github_dir}/workflows"

  require_linter "shellcheck" || return 1
  require_linter "actionlint" || return 1

  if [[ ! -f "$pre_commit_hook" ]]; then
    echo "ERROR: Missing git hook '${pre_commit_hook}'." >&2
    return 1
  fi

  sh -n "$pre_commit_hook" || return 1
  bash -n "$pre_commit_hook" || return 1
  shellcheck --shell=sh "$pre_commit_hook" || return 1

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
    shellcheck --shell=bash "$file" || return 1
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

  if [[ ! -d "$workflows_dir" ]]; then
    echo "ERROR: Missing GitHub workflows directory '${workflows_dir}'." >&2
    return 1
  fi

  local workflow_files=()
  while IFS= read -r -d '' file; do
    workflow_files+=("$file")
  done < <(find "$workflows_dir" -maxdepth 1 -type f \( -name '*.yml' -o -name '*.yaml' \) -print0 | sort -z)

  if [[ "${#workflow_files[@]}" -eq 0 ]]; then
    echo "ERROR: No workflow files found under '${workflows_dir}'." >&2
    return 1
  fi

  actionlint "${workflow_files[@]}" || return 1

  echo "Verified syntax and static lint (shellcheck + actionlint) for 1 git hook, ${#sh_files[@]} CI shell script(s), ${#yaml_files[@]} GitHub YAML file(s), and ${#workflow_files[@]} workflow(s)."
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

  # Invalid GitHub Actions expression must fail actionlint
  cat > "${tmp_root}/.github/workflows/invalid_expr.yml" <<'EOF'
name: InvalidExpr
on: [push]
jobs:
  check:
    runs-on: ubuntu-latest
    steps:
      - run: echo "${{ needs.missing_job.outputs.value }}"
EOF
  if verify_syntax_in_root "$tmp_root" >/dev/null 2>&1; then
    echo "SELF-TEST FAILED: expected invalid workflow expression to fail actionlint" >&2
    return 1
  fi
  rm -f "${tmp_root}/.github/workflows/invalid_expr.yml"

  # Workflow embedded SC2155 masked return code must fail actionlint + shellcheck
  cat > "${tmp_root}/.github/workflows/masked_rc.yml" <<'EOF'
name: MaskedRc
on: [push]
jobs:
  check:
    runs-on: ubuntu-latest
    steps:
      - run: |
          export SOURCE_DATE_EPOCH="$(date +%s)"
          echo "$SOURCE_DATE_EPOCH"
EOF
  if verify_syntax_in_root "$tmp_root" >/dev/null 2>&1; then
    echo "SELF-TEST FAILED: expected workflow SC2155 masked return code to fail actionlint" >&2
    return 1
  fi
  rm -f "${tmp_root}/.github/workflows/masked_rc.yml"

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

  # Semantic shell error (SC2155) in bash script must fail shellcheck
  cat > "${tmp_root}/scripts/ci/semantic_error.sh" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
export FOO="$(echo bar)"
echo "$FOO"
EOF
  if verify_syntax_in_root "$tmp_root" >/dev/null 2>&1; then
    echo "SELF-TEST FAILED: expected SC2155 semantic shell error in bash script to fail shellcheck" >&2
    return 1
  fi
  rm -f "${tmp_root}/scripts/ci/semantic_error.sh"

  # Semantic shell error (SC2155) in POSIX pre-commit hook must fail shellcheck
  cat > "${tmp_root}/.githooks/pre-commit" <<'EOF'
#!/usr/bin/env sh
set -eu
export FOO="$(echo bar)"
echo "$FOO"
EOF
  if verify_syntax_in_root "$tmp_root" >/dev/null 2>&1; then
    echo "SELF-TEST FAILED: expected SC2155 semantic shell error in pre-commit hook to fail shellcheck" >&2
    return 1
  fi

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
