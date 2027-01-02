#!/usr/bin/env bash
set -euo pipefail

# Downloads and installs CI security and lint tools (gitleaks, osv-scanner, and/or actionlint)
# after verifying downloaded artifacts against pinned official SHA-256 digests with sha256sum -c.
#
# Usage:
#   ./scripts/ci/install_security_scanners.sh [--only gitleaks|osv-scanner|actionlint|all] [--cache-dir <dir>] <dest-dir>
#   ./scripts/ci/install_security_scanners.sh <dest-dir> [--only gitleaks|osv-scanner|actionlint|all] [--cache-dir <dir>]
#   ./scripts/ci/install_security_scanners.sh --self-test
#
# Optional environment variables:
#   SECURITY_SCANNER_CACHE_DIR  Cache directory for verified release artifacts (overridden by --cache-dir)
#   GITHUB_TOKEN                Bearer token sent via curl -K - only for https://github.com/ downloads
#
# When upgrading gitleaks, osv-scanner, or actionlint, update both the version constant and
# its corresponding pinned SHA-256 digest from the official release checksum manifest.

readonly GITLEAKS_VERSION="8.24.2"
readonly GITLEAKS_ARCHIVE="gitleaks_${GITLEAKS_VERSION}_linux_x64.tar.gz"
readonly GITLEAKS_URL="https://github.com/gitleaks/gitleaks/releases/download/v${GITLEAKS_VERSION}/${GITLEAKS_ARCHIVE}"
readonly GITLEAKS_SHA256="fa0500f6b7e41d28791ebc680f5dd9899cd42b58629218a5f041efa899151a8e"

readonly OSV_SCANNER_VERSION="2.0.2"
readonly OSV_SCANNER_ASSET="osv-scanner_linux_amd64"
readonly OSV_SCANNER_URL="https://github.com/google/osv-scanner/releases/download/v${OSV_SCANNER_VERSION}/${OSV_SCANNER_ASSET}"
readonly OSV_SCANNER_SHA256="3abcfd7126c453a00421487e721b296e0cb68085bd431d6cef60872774170fc8"

readonly ACTIONLINT_VERSION="1.7.12"
readonly ACTIONLINT_ARCHIVE="actionlint_${ACTIONLINT_VERSION}_linux_amd64.tar.gz"
readonly ACTIONLINT_URL="https://github.com/rhysd/actionlint/releases/download/v${ACTIONLINT_VERSION}/${ACTIONLINT_ARCHIVE}"
readonly ACTIONLINT_SHA256="8aca8db96f1b94770f1b0d72b6dddcb1ebb8123cb3712530b08cc387b349a3d8"

readonly -a CURL_FLAGS=(
  -fsSL
  --retry 5
  --retry-max-time 60
  --retry-all-errors
  --connect-timeout 15
  --max-time 60
)

usage() {
  cat >&2 <<EOF
Usage:
  $0 [--only gitleaks|osv-scanner|actionlint|all] [--cache-dir <dir>] <dest-dir>
  $0 <dest-dir> [--only gitleaks|osv-scanner|actionlint|all] [--cache-dir <dir>]
  $0 --self-test
EOF
}

is_valid_scanner_selection() {
  case "$1" in
    all|gitleaks|osv-scanner|actionlint) return 0 ;;
    *) return 1 ;;
  esac
}

parse_args() {
  PARSED_MODE="install"
  PARSED_DEST_DIR=""
  PARSED_ONLY="all"
  PARSED_CACHE_DIR="${SECURITY_SCANNER_CACHE_DIR:-}"

  if [[ $# -eq 1 && "$1" == "--self-test" ]]; then
    PARSED_MODE="self-test"
    return 0
  fi

  local only_seen=0
  local cache_dir_seen=0
  while [[ $# -gt 0 ]]; do
    case "$1" in
      --self-test)
        usage
        return 2
        ;;
      --only)
        if [[ "$only_seen" -ne 0 || $# -lt 2 ]]; then
          usage
          return 2
        fi
        if ! is_valid_scanner_selection "$2"; then
          usage
          return 2
        fi
        PARSED_ONLY="$2"
        only_seen=1
        shift 2
        ;;
      --only=*)
        if [[ "$only_seen" -ne 0 ]]; then
          usage
          return 2
        fi
        local value="${1#--only=}"
        if ! is_valid_scanner_selection "$value"; then
          usage
          return 2
        fi
        PARSED_ONLY="$value"
        only_seen=1
        shift
        ;;
      --cache-dir)
        if [[ "$cache_dir_seen" -ne 0 || $# -lt 2 || -z "$2" || "$2" == -* ]]; then
          usage
          return 2
        fi
        PARSED_CACHE_DIR="$2"
        cache_dir_seen=1
        shift 2
        ;;
      --cache-dir=*)
        if [[ "$cache_dir_seen" -ne 0 ]]; then
          usage
          return 2
        fi
        local cache_value="${1#--cache-dir=}"
        if [[ -z "$cache_value" || "$cache_value" == -* ]]; then
          usage
          return 2
        fi
        PARSED_CACHE_DIR="$cache_value"
        cache_dir_seen=1
        shift
        ;;
      -*)
        usage
        return 2
        ;;
      *)
        if [[ -n "$PARSED_DEST_DIR" || -z "$1" ]]; then
          usage
          return 2
        fi
        PARSED_DEST_DIR="$1"
        shift
        ;;
    esac
  done

  if [[ -z "$PARSED_DEST_DIR" ]]; then
    usage
    return 2
  fi
}

download_artifact() {
  local dest_path="$1"
  local url="$2"
  if [[ -n "${GITHUB_TOKEN:-}" && "$url" == https://github.com/* ]]; then
    local escaped_token="${GITHUB_TOKEN//\\/\\\\}"
    escaped_token="${escaped_token//\"/\\\"}"
    printf 'header = "Authorization: Bearer %s"\n' "$escaped_token" | \
      curl "${CURL_FLAGS[@]}" -K - -o "$dest_path" "$url"
  else
    curl "${CURL_FLAGS[@]}" -o "$dest_path" "$url"
  fi
}

fetch_verified_artifact() {
  local artifact_name="$1"
  local url="$2"
  local expected_sha256="$3"
  local work_path="$4"
  local cache_dir="${5:-}"
  local cache_path=""

  if [[ -n "$cache_dir" ]]; then
    cache_path="${cache_dir}/${artifact_name}"
    if [[ -f "$cache_path" ]]; then
      if printf '%s  %s\n' "$expected_sha256" "$cache_path" | sha256sum -c - >/dev/null 2>&1; then
        cp "$cache_path" "$work_path" || return 1
        return 0
      fi
      echo "Cached artifact '${cache_path}' failed SHA-256 verification; removing and re-downloading." >&2
      rm -f "$cache_path"
    fi
  fi

  download_artifact "$work_path" "$url" || return 1
  printf '%s  %s\n' "$expected_sha256" "$work_path" | sha256sum -c - || return 1

  if [[ -n "$cache_dir" ]]; then
    mkdir -p "$cache_dir" || return 1
    local tmp_cache_path
    tmp_cache_path="$(mktemp "${cache_dir}/.${artifact_name}.XXXXXX")" || return 1
    if ! cp "$work_path" "$tmp_cache_path" || ! mv -f "$tmp_cache_path" "$cache_path"; then
      rm -f "$tmp_cache_path"
      return 1
    fi
  fi
}

install_verified_scanners() {
  local dest_dir="$1"
  local gitleaks_url="$2"
  local gitleaks_sha256="$3"
  local osv_url="$4"
  local osv_sha256="$5"
  local actionlint_url="$6"
  local actionlint_sha256="$7"
  local selection="${8:-all}"
  local cache_dir="${9:-${SECURITY_SCANNER_CACHE_DIR:-}}"

  if ! is_valid_scanner_selection "$selection"; then
    usage
    return 2
  fi

  local install_gitleaks=0
  local install_osv=0
  local install_actionlint=0
  case "$selection" in
    all)
      install_gitleaks=1
      install_osv=1
      install_actionlint=1
      ;;
    gitleaks)
      install_gitleaks=1
      ;;
    osv-scanner)
      install_osv=1
      ;;
    actionlint)
      install_actionlint=1
      ;;
  esac

  (
    local staging_base="${RUNNER_TEMP:-${TMPDIR:-/tmp}}"
    mkdir -p "$staging_base"
    local work_dir
    work_dir="$(mktemp -d "${staging_base}/security-scanners.XXXXXX")"
    trap 'rm -rf "$work_dir"' EXIT

    local gitleaks_archive_path="${work_dir}/${GITLEAKS_ARCHIVE}"
    local osv_binary_path="${work_dir}/${OSV_SCANNER_ASSET}"
    local actionlint_archive_path="${work_dir}/${ACTIONLINT_ARCHIVE}"
    local checksum_manifest=""

    if [[ "$install_gitleaks" -eq 1 ]]; then
      fetch_verified_artifact "$GITLEAKS_ARCHIVE" "$gitleaks_url" "$gitleaks_sha256" "$gitleaks_archive_path" "$cache_dir" || exit 1
      checksum_manifest+="${gitleaks_sha256}  ${gitleaks_archive_path}"$'\n'
    fi

    if [[ "$install_osv" -eq 1 ]]; then
      fetch_verified_artifact "$OSV_SCANNER_ASSET" "$osv_url" "$osv_sha256" "$osv_binary_path" "$cache_dir" || exit 1
      checksum_manifest+="${osv_sha256}  ${osv_binary_path}"$'\n'
    fi

    if [[ "$install_actionlint" -eq 1 ]]; then
      fetch_verified_artifact "$ACTIONLINT_ARCHIVE" "$actionlint_url" "$actionlint_sha256" "$actionlint_archive_path" "$cache_dir" || exit 1
      checksum_manifest+="${actionlint_sha256}  ${actionlint_archive_path}"$'\n'
    fi

    printf '%s' "$checksum_manifest" | sha256sum -c - || exit 1

    mkdir -p "$dest_dir" || exit 1
    local -a installed_bins=()
    if [[ "$install_gitleaks" -eq 1 ]]; then
      tar -xzf "$gitleaks_archive_path" -C "$dest_dir" gitleaks || exit 1
      installed_bins+=("${dest_dir}/gitleaks")
    fi
    if [[ "$install_osv" -eq 1 ]]; then
      cp "$osv_binary_path" "${dest_dir}/osv-scanner" || exit 1
      installed_bins+=("${dest_dir}/osv-scanner")
    fi
    if [[ "$install_actionlint" -eq 1 ]]; then
      tar -xzf "$actionlint_archive_path" -C "$dest_dir" actionlint || exit 1
      installed_bins+=("${dest_dir}/actionlint")
    fi
    chmod +x "${installed_bins[@]}" || exit 1
  )
}

assert_curl_flags_present() {
  local curl_log_file="$1"
  local expected_count="$2"
  local actual_count
  actual_count="$(wc -l < "$curl_log_file" | tr -d '[:space:]')"
  if [[ "$actual_count" -ne "$expected_count" ]]; then
    echo "Expected ${expected_count} curl invocation(s), got ${actual_count}:" >&2
    cat "$curl_log_file" >&2
    exit 1
  fi
  local line
  while IFS= read -r line; do
    for flag in "-fsSL" "--retry 5" "--retry-max-time 60" "--retry-all-errors" "--connect-timeout 15" "--max-time 60"; do
      if [[ "$line" != *"$flag"* ]]; then
        echo "Expected curl invocation to contain '${flag}', got: ${line}" >&2
        exit 1
      fi
    done
    for forbidden_flag in "--retry-delay" "--location-trusted"; do
      if [[ "$line" == *"$forbidden_flag"* ]]; then
        echo "Expected curl invocation NOT to contain '${forbidden_flag}', got: ${line}" >&2
        exit 1
      fi
    done
  done < "$curl_log_file"
}

assert_cli_exit_2() {
  local rc=0
  "$0" "$@" >/dev/null 2>&1 || rc=$?
  if [[ "$rc" -ne 2 ]]; then
    echo "Expected exit status 2 for args '$*', got ${rc}" >&2
    exit 1
  fi
}

run_self_test() {
  local tmp_dir
  tmp_dir="$(mktemp -d)"
  trap 'rm -rf "$tmp_dir"' RETURN

  unset SECURITY_SCANNER_CACHE_DIR GITHUB_TOKEN

  local fixtures_dir="${tmp_dir}/fixtures"
  local bin_dir="${tmp_dir}/bin"
  local runner_temp="${tmp_dir}/runner_temp"
  local spy_log="${tmp_dir}/spy_calls.log"
  local curl_log="${tmp_dir}/curl_calls.log"
  local curl_config_log="${tmp_dir}/curl_configs.log"
  mkdir -p "$fixtures_dir" "$bin_dir" "$runner_temp"

  # Build valid fixture artifacts
  mkdir -p "${fixtures_dir}/gitleaks_src"
  cat > "${fixtures_dir}/gitleaks_src/gitleaks" <<'EOF'
#!/usr/bin/env bash
echo "fake-gitleaks 8.24.2"
EOF
  tar -czf "${fixtures_dir}/${GITLEAKS_ARCHIVE}" -C "${fixtures_dir}/gitleaks_src" gitleaks

  cat > "${fixtures_dir}/${OSV_SCANNER_ASSET}" <<'EOF'
#!/usr/bin/env bash
echo "fake-osv-scanner 2.0.2"
EOF

  mkdir -p "${fixtures_dir}/actionlint_src"
  cat > "${fixtures_dir}/actionlint_src/actionlint" <<'EOF'
#!/usr/bin/env bash
echo "fake-actionlint 1.7.12"
EOF
  tar -czf "${fixtures_dir}/${ACTIONLINT_ARCHIVE}" -C "${fixtures_dir}/actionlint_src" actionlint

  # Build tampered fixture artifacts
  printf 'tampered-gitleaks-payload\n' > "${fixtures_dir}/${GITLEAKS_ARCHIVE}.tampered"
  printf 'tampered-osv-payload\n' > "${fixtures_dir}/${OSV_SCANNER_ASSET}.tampered"
  printf 'tampered-actionlint-payload\n' > "${fixtures_dir}/${ACTIONLINT_ARCHIVE}.tampered"

  local valid_gitleaks_sha256
  valid_gitleaks_sha256="$(sha256sum "${fixtures_dir}/${GITLEAKS_ARCHIVE}" | awk '{print $1}')"
  local valid_osv_sha256
  valid_osv_sha256="$(sha256sum "${fixtures_dir}/${OSV_SCANNER_ASSET}" | awk '{print $1}')"
  local valid_actionlint_sha256
  valid_actionlint_sha256="$(sha256sum "${fixtures_dir}/${ACTIONLINT_ARCHIVE}" | awk '{print $1}')"

  local real_tar real_chmod
  real_tar="$(command -v tar)"
  real_chmod="$(command -v chmod)"

  cat > "${bin_dir}/curl" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
if [[ -n "${MOCK_CURL_LOG:-}" ]]; then
  echo "curl $*" >> "$MOCK_CURL_LOG"
fi
out=""
url=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    -K)
      if [[ "$2" == "-" ]]; then
        config_content="$(cat)"
        if [[ -n "${MOCK_CURL_CONFIG_LOG:-}" ]]; then
          printf '%s\n' "$config_content" >> "$MOCK_CURL_CONFIG_LOG"
        fi
      fi
      shift 2
      ;;
    -o|--retry|--retry-delay|--retry-max-time|--connect-timeout|--max-time)
      if [[ "$1" == "-o" ]]; then
        out="$2"
      fi
      shift 2
      ;;
    -*)
      shift
      ;;
    *)
      url="$1"
      shift
      ;;
  esac
done
cp "${MOCK_CURL_SOURCE_DIR}/${url##*/}" "$out"
EOF
  "$real_chmod" +x "${bin_dir}/curl"

  cat > "${bin_dir}/tar" <<EOF
#!/usr/bin/env bash
echo "tar \$*" >> "${spy_log}"
exec "${real_tar}" "\$@"
EOF
  "$real_chmod" +x "${bin_dir}/tar"

  cat > "${bin_dir}/chmod" <<EOF
#!/usr/bin/env bash
echo "chmod \$*" >> "${spy_log}"
exec "${real_chmod}" "\$@"
EOF
  "$real_chmod" +x "${bin_dir}/chmod"

  # 1) Default (all tools) succeeds, passes retry/timeout flags, and installs all three binaries
  local valid_dest="${tmp_dir}/dest_valid"
  : > "$spy_log"
  : > "$curl_log"
  PATH="${bin_dir}:${PATH}" \
    RUNNER_TEMP="$runner_temp" \
    MOCK_CURL_SOURCE_DIR="$fixtures_dir" \
    MOCK_CURL_LOG="$curl_log" \
    install_verified_scanners \
      "$valid_dest" \
      "https://example.invalid/${GITLEAKS_ARCHIVE}" \
      "$valid_gitleaks_sha256" \
      "https://example.invalid/${OSV_SCANNER_ASSET}" \
      "$valid_osv_sha256" \
      "https://example.invalid/${ACTIONLINT_ARCHIVE}" \
      "$valid_actionlint_sha256"

  test -x "${valid_dest}/gitleaks"
  test -x "${valid_dest}/osv-scanner"
  test -x "${valid_dest}/actionlint"
  assert_curl_flags_present "$curl_log" 3
  grep -Fq "tar -xzf" "$spy_log"
  grep -Fq "chmod +x" "$spy_log"
  if [[ -n "$(ls -A "$runner_temp")" ]]; then
    echo "Expected temporary staging directories to be cleaned up after valid install" >&2
    exit 1
  fi

  # 2) Selective gitleaks install downloads and installs only gitleaks
  local gitleaks_only_dest="${tmp_dir}/dest_gitleaks_only"
  : > "$spy_log"
  : > "$curl_log"
  PATH="${bin_dir}:${PATH}" \
    RUNNER_TEMP="$runner_temp" \
    MOCK_CURL_SOURCE_DIR="$fixtures_dir" \
    MOCK_CURL_LOG="$curl_log" \
    install_verified_scanners \
      "$gitleaks_only_dest" \
      "https://example.invalid/${GITLEAKS_ARCHIVE}" \
      "$valid_gitleaks_sha256" \
      "https://example.invalid/${OSV_SCANNER_ASSET}" \
      "$valid_osv_sha256" \
      "https://example.invalid/${ACTIONLINT_ARCHIVE}" \
      "$valid_actionlint_sha256" \
      "gitleaks"

  test -x "${gitleaks_only_dest}/gitleaks"
  test ! -e "${gitleaks_only_dest}/osv-scanner"
  test ! -e "${gitleaks_only_dest}/actionlint"
  assert_curl_flags_present "$curl_log" 1
  grep -Fq "${GITLEAKS_ARCHIVE}" "$curl_log"
  if grep -Fq "${OSV_SCANNER_ASSET}" "$curl_log" || grep -Fq "${ACTIONLINT_ARCHIVE}" "$curl_log"; then
    echo "osv-scanner and actionlint must not be downloaded when --only gitleaks is selected" >&2
    exit 1
  fi
  if [[ -n "$(ls -A "$runner_temp")" ]]; then
    echo "Expected temporary staging directories to be cleaned up after gitleaks-only install" >&2
    exit 1
  fi

  # 3) Selective osv-scanner install downloads and installs only osv-scanner
  local osv_only_dest="${tmp_dir}/dest_osv_only"
  : > "$spy_log"
  : > "$curl_log"
  PATH="${bin_dir}:${PATH}" \
    RUNNER_TEMP="$runner_temp" \
    MOCK_CURL_SOURCE_DIR="$fixtures_dir" \
    MOCK_CURL_LOG="$curl_log" \
    install_verified_scanners \
      "$osv_only_dest" \
      "https://example.invalid/${GITLEAKS_ARCHIVE}" \
      "$valid_gitleaks_sha256" \
      "https://example.invalid/${OSV_SCANNER_ASSET}" \
      "$valid_osv_sha256" \
      "https://example.invalid/${ACTIONLINT_ARCHIVE}" \
      "$valid_actionlint_sha256" \
      "osv-scanner"

  test -x "${osv_only_dest}/osv-scanner"
  test ! -e "${osv_only_dest}/gitleaks"
  test ! -e "${osv_only_dest}/actionlint"
  assert_curl_flags_present "$curl_log" 1
  grep -Fq "${OSV_SCANNER_ASSET}" "$curl_log"
  if grep -Fq "${GITLEAKS_ARCHIVE}" "$curl_log" || grep -Fq "${ACTIONLINT_ARCHIVE}" "$curl_log"; then
    echo "gitleaks and actionlint must not be downloaded when --only osv-scanner is selected" >&2
    exit 1
  fi
  if grep -Fq "tar -xzf" "$spy_log"; then
    echo "tar must not be invoked when --only osv-scanner is selected" >&2
    exit 1
  fi
  if [[ -n "$(ls -A "$runner_temp")" ]]; then
    echo "Expected temporary staging directories to be cleaned up after osv-scanner-only install" >&2
    exit 1
  fi

  # 3b) Selective actionlint install downloads and installs only actionlint
  local actionlint_only_dest="${tmp_dir}/dest_actionlint_only"
  : > "$spy_log"
  : > "$curl_log"
  PATH="${bin_dir}:${PATH}" \
    RUNNER_TEMP="$runner_temp" \
    MOCK_CURL_SOURCE_DIR="$fixtures_dir" \
    MOCK_CURL_LOG="$curl_log" \
    install_verified_scanners \
      "$actionlint_only_dest" \
      "https://example.invalid/${GITLEAKS_ARCHIVE}" \
      "$valid_gitleaks_sha256" \
      "https://example.invalid/${OSV_SCANNER_ASSET}" \
      "$valid_osv_sha256" \
      "https://example.invalid/${ACTIONLINT_ARCHIVE}" \
      "$valid_actionlint_sha256" \
      "actionlint"

  test -x "${actionlint_only_dest}/actionlint"
  test ! -e "${actionlint_only_dest}/gitleaks"
  test ! -e "${actionlint_only_dest}/osv-scanner"
  assert_curl_flags_present "$curl_log" 1
  grep -Fq "${ACTIONLINT_ARCHIVE}" "$curl_log"
  if grep -Fq "${GITLEAKS_ARCHIVE}" "$curl_log" || grep -Fq "${OSV_SCANNER_ASSET}" "$curl_log"; then
    echo "gitleaks and osv-scanner must not be downloaded when --only actionlint is selected" >&2
    exit 1
  fi
  grep -Fq "tar -xzf" "$spy_log"
  if [[ -n "$(ls -A "$runner_temp")" ]]; then
    echo "Expected temporary staging directories to be cleaned up after actionlint-only install" >&2
    exit 1
  fi

  # 4) CLI parser accepts --only and --cache-dir in any position, plus SECURITY_SCANNER_CACHE_DIR fallback
  parse_args "/tmp/bin"
  test "$PARSED_MODE" = "install" && test "$PARSED_DEST_DIR" = "/tmp/bin" && test "$PARSED_ONLY" = "all" && test -z "$PARSED_CACHE_DIR"
  parse_args --only gitleaks "/tmp/bin"
  test "$PARSED_MODE" = "install" && test "$PARSED_DEST_DIR" = "/tmp/bin" && test "$PARSED_ONLY" = "gitleaks"
  parse_args "/tmp/bin" --only osv-scanner
  test "$PARSED_MODE" = "install" && test "$PARSED_DEST_DIR" = "/tmp/bin" && test "$PARSED_ONLY" = "osv-scanner"
  parse_args --only actionlint "/tmp/bin"
  test "$PARSED_MODE" = "install" && test "$PARSED_DEST_DIR" = "/tmp/bin" && test "$PARSED_ONLY" = "actionlint"
  parse_args "/tmp/bin" --only=actionlint
  test "$PARSED_MODE" = "install" && test "$PARSED_DEST_DIR" = "/tmp/bin" && test "$PARSED_ONLY" = "actionlint"
  parse_args --only=all "/tmp/bin"
  test "$PARSED_MODE" = "install" && test "$PARSED_DEST_DIR" = "/tmp/bin" && test "$PARSED_ONLY" = "all"
  parse_args --cache-dir "/tmp/cache" "/tmp/bin"
  test "$PARSED_MODE" = "install" && test "$PARSED_DEST_DIR" = "/tmp/bin" && test "$PARSED_CACHE_DIR" = "/tmp/cache"
  parse_args "/tmp/bin" --cache-dir "/tmp/cache" --only gitleaks
  test "$PARSED_MODE" = "install" && test "$PARSED_DEST_DIR" = "/tmp/bin" && test "$PARSED_ONLY" = "gitleaks" && test "$PARSED_CACHE_DIR" = "/tmp/cache"
  parse_args --cache-dir=/tmp/cache-eq "/tmp/bin"
  test "$PARSED_MODE" = "install" && test "$PARSED_DEST_DIR" = "/tmp/bin" && test "$PARSED_CACHE_DIR" = "/tmp/cache-eq"
  SECURITY_SCANNER_CACHE_DIR="/tmp/env-cache" parse_args "/tmp/bin"
  test "$PARSED_CACHE_DIR" = "/tmp/env-cache"
  SECURITY_SCANNER_CACHE_DIR="/tmp/env-cache" parse_args --cache-dir "/tmp/cli-cache" "/tmp/bin"
  test "$PARSED_CACHE_DIR" = "/tmp/cli-cache"

  # 5) Invalid CLI arguments exit with status 2
  assert_cli_exit_2
  assert_cli_exit_2 --only
  assert_cli_exit_2 --only invalid "/tmp/bin"
  assert_cli_exit_2 --only=invalid "/tmp/bin"
  assert_cli_exit_2 --only= "/tmp/bin"
  assert_cli_exit_2 "/tmp/bin" --only
  assert_cli_exit_2 --only gitleaks --only osv-scanner "/tmp/bin"
  assert_cli_exit_2 --cache-dir
  assert_cli_exit_2 --cache-dir= "/tmp/bin"
  assert_cli_exit_2 --cache-dir "" "/tmp/bin"
  assert_cli_exit_2 "/tmp/bin" --cache-dir
  assert_cli_exit_2 --cache-dir /tmp/a --cache-dir /tmp/b "/tmp/bin"
  assert_cli_exit_2 --cache-dir --only gitleaks "/tmp/bin"
  assert_cli_exit_2 --unknown-flag "/tmp/bin"
  assert_cli_exit_2 "/tmp/bin" "/tmp/extra"
  assert_cli_exit_2 --self-test "/tmp/bin"

  # 6) Tampered gitleaks archive is rejected before tar or chmod (all mode)
  local bad_gitleaks_dest="${tmp_dir}/dest_bad_gitleaks"
  : > "$spy_log"
  if PATH="${bin_dir}:${PATH}" \
    RUNNER_TEMP="$runner_temp" \
    MOCK_CURL_SOURCE_DIR="$fixtures_dir" \
    install_verified_scanners \
      "$bad_gitleaks_dest" \
      "https://example.invalid/${GITLEAKS_ARCHIVE}.tampered" \
      "$valid_gitleaks_sha256" \
      "https://example.invalid/${OSV_SCANNER_ASSET}" \
      "$valid_osv_sha256" \
      "https://example.invalid/${ACTIONLINT_ARCHIVE}" \
      "$valid_actionlint_sha256" >/dev/null 2>&1; then
    echo "Expected tampered gitleaks archive to fail checksum verification" >&2
    exit 1
  fi
  if [[ -s "$spy_log" ]]; then
    echo "tar or chmod was invoked despite gitleaks checksum mismatch:" >&2
    cat "$spy_log" >&2
    exit 1
  fi
  if [[ -e "${bad_gitleaks_dest}/gitleaks" || -e "${bad_gitleaks_dest}/osv-scanner" || -e "${bad_gitleaks_dest}/actionlint" ]]; then
    echo "Binaries must not be installed when gitleaks checksum fails" >&2
    exit 1
  fi
  if [[ -n "$(ls -A "$runner_temp")" ]]; then
    echo "Expected temporary staging directories to be cleaned up after gitleaks failure" >&2
    exit 1
  fi

  # 7) Tampered osv-scanner binary is rejected before tar or chmod (all mode)
  local bad_osv_dest="${tmp_dir}/dest_bad_osv"
  : > "$spy_log"
  if PATH="${bin_dir}:${PATH}" \
    RUNNER_TEMP="$runner_temp" \
    MOCK_CURL_SOURCE_DIR="$fixtures_dir" \
    install_verified_scanners \
      "$bad_osv_dest" \
      "https://example.invalid/${GITLEAKS_ARCHIVE}" \
      "$valid_gitleaks_sha256" \
      "https://example.invalid/${OSV_SCANNER_ASSET}.tampered" \
      "$valid_osv_sha256" \
      "https://example.invalid/${ACTIONLINT_ARCHIVE}" \
      "$valid_actionlint_sha256" >/dev/null 2>&1; then
    echo "Expected tampered osv-scanner binary to fail checksum verification" >&2
    exit 1
  fi
  if [[ -s "$spy_log" ]]; then
    echo "tar or chmod was invoked despite osv-scanner checksum mismatch:" >&2
    cat "$spy_log" >&2
    exit 1
  fi
  if [[ -e "${bad_osv_dest}/gitleaks" || -e "${bad_osv_dest}/osv-scanner" || -e "${bad_osv_dest}/actionlint" ]]; then
    echo "Binaries must not be installed when osv-scanner checksum fails" >&2
    exit 1
  fi
  if [[ -n "$(ls -A "$runner_temp")" ]]; then
    echo "Expected temporary staging directories to be cleaned up after osv-scanner failure" >&2
    exit 1
  fi

  # 7b) Tampered actionlint archive is rejected before tar or chmod (all mode)
  local bad_actionlint_dest="${tmp_dir}/dest_bad_actionlint"
  : > "$spy_log"
  if PATH="${bin_dir}:${PATH}" \
    RUNNER_TEMP="$runner_temp" \
    MOCK_CURL_SOURCE_DIR="$fixtures_dir" \
    install_verified_scanners \
      "$bad_actionlint_dest" \
      "https://example.invalid/${GITLEAKS_ARCHIVE}" \
      "$valid_gitleaks_sha256" \
      "https://example.invalid/${OSV_SCANNER_ASSET}" \
      "$valid_osv_sha256" \
      "https://example.invalid/${ACTIONLINT_ARCHIVE}.tampered" \
      "$valid_actionlint_sha256" >/dev/null 2>&1; then
    echo "Expected tampered actionlint archive to fail checksum verification" >&2
    exit 1
  fi
  if [[ -s "$spy_log" || -e "${bad_actionlint_dest}/gitleaks" || -e "${bad_actionlint_dest}/osv-scanner" || -e "${bad_actionlint_dest}/actionlint" || -n "$(ls -A "$runner_temp")" ]]; then
    echo "Tampered actionlint archive must reject before install and clean temp dir" >&2
    exit 1
  fi

  # 8) Tampered artifacts are rejected before tar or chmod in selective modes
  local bad_selective_gitleaks_dest="${tmp_dir}/dest_bad_selective_gitleaks"
  : > "$spy_log"
  if PATH="${bin_dir}:${PATH}" \
    RUNNER_TEMP="$runner_temp" \
    MOCK_CURL_SOURCE_DIR="$fixtures_dir" \
    install_verified_scanners \
      "$bad_selective_gitleaks_dest" \
      "https://example.invalid/${GITLEAKS_ARCHIVE}.tampered" \
      "$valid_gitleaks_sha256" \
      "https://example.invalid/${OSV_SCANNER_ASSET}" \
      "$valid_osv_sha256" \
      "https://example.invalid/${ACTIONLINT_ARCHIVE}" \
      "$valid_actionlint_sha256" \
      "gitleaks" >/dev/null 2>&1; then
    echo "Expected tampered gitleaks archive to fail checksum verification in selective mode" >&2
    exit 1
  fi
  if [[ -s "$spy_log" || -e "${bad_selective_gitleaks_dest}/gitleaks" || -n "$(ls -A "$runner_temp")" ]]; then
    echo "Selective gitleaks checksum failure must reject before install and clean temp dir" >&2
    exit 1
  fi

  local bad_selective_osv_dest="${tmp_dir}/dest_bad_selective_osv"
  : > "$spy_log"
  if PATH="${bin_dir}:${PATH}" \
    RUNNER_TEMP="$runner_temp" \
    MOCK_CURL_SOURCE_DIR="$fixtures_dir" \
    install_verified_scanners \
      "$bad_selective_osv_dest" \
      "https://example.invalid/${GITLEAKS_ARCHIVE}" \
      "$valid_gitleaks_sha256" \
      "https://example.invalid/${OSV_SCANNER_ASSET}.tampered" \
      "$valid_osv_sha256" \
      "https://example.invalid/${ACTIONLINT_ARCHIVE}" \
      "$valid_actionlint_sha256" \
      "osv-scanner" >/dev/null 2>&1; then
    echo "Expected tampered osv-scanner binary to fail checksum verification in selective mode" >&2
    exit 1
  fi
  if [[ -s "$spy_log" || -e "${bad_selective_osv_dest}/osv-scanner" || -n "$(ls -A "$runner_temp")" ]]; then
    echo "Selective osv-scanner checksum failure must reject before install and clean temp dir" >&2
    exit 1
  fi

  local bad_selective_actionlint_dest="${tmp_dir}/dest_bad_selective_actionlint"
  : > "$spy_log"
  if PATH="${bin_dir}:${PATH}" \
    RUNNER_TEMP="$runner_temp" \
    MOCK_CURL_SOURCE_DIR="$fixtures_dir" \
    install_verified_scanners \
      "$bad_selective_actionlint_dest" \
      "https://example.invalid/${GITLEAKS_ARCHIVE}" \
      "$valid_gitleaks_sha256" \
      "https://example.invalid/${OSV_SCANNER_ASSET}" \
      "$valid_osv_sha256" \
      "https://example.invalid/${ACTIONLINT_ARCHIVE}.tampered" \
      "$valid_actionlint_sha256" \
      "actionlint" >/dev/null 2>&1; then
    echo "Expected tampered actionlint archive to fail checksum verification in selective mode" >&2
    exit 1
  fi
  if [[ -s "$spy_log" || -e "${bad_selective_actionlint_dest}/actionlint" || -n "$(ls -A "$runner_temp")" ]]; then
    echo "Selective actionlint checksum failure must reject before install and clean temp dir" >&2
    exit 1
  fi

  # 9) Warm cache hit installs verified binaries with zero curl invocations
  local cache_dir="${tmp_dir}/scanner_cache"
  local cache_cold_dest="${tmp_dir}/dest_cache_cold"
  local cache_warm_dest="${tmp_dir}/dest_cache_warm"
  : > "$spy_log"
  : > "$curl_log"
  PATH="${bin_dir}:${PATH}" \
    RUNNER_TEMP="$runner_temp" \
    MOCK_CURL_SOURCE_DIR="$fixtures_dir" \
    MOCK_CURL_LOG="$curl_log" \
    install_verified_scanners \
      "$cache_cold_dest" \
      "https://example.invalid/${GITLEAKS_ARCHIVE}" \
      "$valid_gitleaks_sha256" \
      "https://example.invalid/${OSV_SCANNER_ASSET}" \
      "$valid_osv_sha256" \
      "https://example.invalid/${ACTIONLINT_ARCHIVE}" \
      "$valid_actionlint_sha256" \
      "all" \
      "$cache_dir"

  test -x "${cache_cold_dest}/gitleaks"
  test -x "${cache_cold_dest}/osv-scanner"
  test -x "${cache_cold_dest}/actionlint"
  test -f "${cache_dir}/${GITLEAKS_ARCHIVE}"
  test -f "${cache_dir}/${OSV_SCANNER_ASSET}"
  test -f "${cache_dir}/${ACTIONLINT_ARCHIVE}"
  assert_curl_flags_present "$curl_log" 3

  : > "$spy_log"
  : > "$curl_log"
  PATH="${bin_dir}:${PATH}" \
    RUNNER_TEMP="$runner_temp" \
    SECURITY_SCANNER_CACHE_DIR="$cache_dir" \
    MOCK_CURL_SOURCE_DIR="$fixtures_dir" \
    MOCK_CURL_LOG="$curl_log" \
    install_verified_scanners \
      "$cache_warm_dest" \
      "https://example.invalid/${GITLEAKS_ARCHIVE}" \
      "$valid_gitleaks_sha256" \
      "https://example.invalid/${OSV_SCANNER_ASSET}" \
      "$valid_osv_sha256" \
      "https://example.invalid/${ACTIONLINT_ARCHIVE}" \
      "$valid_actionlint_sha256" \
      "all"

  test -x "${cache_warm_dest}/gitleaks"
  test -x "${cache_warm_dest}/osv-scanner"
  test -x "${cache_warm_dest}/actionlint"
  assert_curl_flags_present "$curl_log" 0
  grep -Fq "tar -xzf" "$spy_log"
  grep -Fq "chmod +x" "$spy_log"
  if [[ -n "$(ls -A "$runner_temp")" ]]; then
    echo "Expected temporary staging directories to be cleaned up after warm cache install" >&2
    exit 1
  fi

  # 10) Tampered cache entry is rejected, removed, re-downloaded, and replaced with verified artifact
  local cache_recover_dest="${tmp_dir}/dest_cache_recover"
  printf 'corrupt-cached-gitleaks\n' > "${cache_dir}/${GITLEAKS_ARCHIVE}"
  : > "$spy_log"
  : > "$curl_log"
  PATH="${bin_dir}:${PATH}" \
    RUNNER_TEMP="$runner_temp" \
    MOCK_CURL_SOURCE_DIR="$fixtures_dir" \
    MOCK_CURL_LOG="$curl_log" \
    install_verified_scanners \
      "$cache_recover_dest" \
      "https://example.invalid/${GITLEAKS_ARCHIVE}" \
      "$valid_gitleaks_sha256" \
      "https://example.invalid/${OSV_SCANNER_ASSET}" \
      "$valid_osv_sha256" \
      "https://example.invalid/${ACTIONLINT_ARCHIVE}" \
      "$valid_actionlint_sha256" \
      "gitleaks" \
      "$cache_dir" 2>/dev/null

  test -x "${cache_recover_dest}/gitleaks"
  assert_curl_flags_present "$curl_log" 1
  printf '%s  %s\n' "$valid_gitleaks_sha256" "${cache_dir}/${GITLEAKS_ARCHIVE}" | sha256sum -c - >/dev/null

  # Tampered cache + tampered remote fails closed before tar/chmod and leaves corrupt cache file removed
  local cache_fail_dest="${tmp_dir}/dest_cache_fail"
  printf 'corrupt-cached-osv\n' > "${cache_dir}/${OSV_SCANNER_ASSET}"
  : > "$spy_log"
  : > "$curl_log"
  if PATH="${bin_dir}:${PATH}" \
    RUNNER_TEMP="$runner_temp" \
    MOCK_CURL_SOURCE_DIR="$fixtures_dir" \
    MOCK_CURL_LOG="$curl_log" \
    install_verified_scanners \
      "$cache_fail_dest" \
      "https://example.invalid/${GITLEAKS_ARCHIVE}" \
      "$valid_gitleaks_sha256" \
      "https://example.invalid/${OSV_SCANNER_ASSET}.tampered" \
      "$valid_osv_sha256" \
      "https://example.invalid/${ACTIONLINT_ARCHIVE}" \
      "$valid_actionlint_sha256" \
      "osv-scanner" \
      "$cache_dir" >/dev/null 2>&1; then
    echo "Expected tampered cache + tampered remote to fail checksum verification" >&2
    exit 1
  fi
  if [[ -s "$spy_log" || -e "${cache_fail_dest}/osv-scanner" || -e "${cache_dir}/${OSV_SCANNER_ASSET}" || -n "$(ls -A "$runner_temp")" ]]; then
    echo "Tampered cache failure must remove corrupt cache file, avoid tar/chmod, and clean temp dir" >&2
    exit 1
  fi

  # 11) Conditional GITHUB_TOKEN auth via curl -K - only on https://github.com/ without --location-trusted
  local auth_github_dest="${tmp_dir}/dest_auth_github"
  : > "$curl_log"
  : > "$curl_config_log"
  PATH="${bin_dir}:${PATH}" \
    RUNNER_TEMP="$runner_temp" \
    GITHUB_TOKEN="ghs_test_secret_token_123" \
    MOCK_CURL_SOURCE_DIR="$fixtures_dir" \
    MOCK_CURL_LOG="$curl_log" \
    MOCK_CURL_CONFIG_LOG="$curl_config_log" \
    install_verified_scanners \
      "$auth_github_dest" \
      "https://github.com/gitleaks/gitleaks/releases/download/v${GITLEAKS_VERSION}/${GITLEAKS_ARCHIVE}" \
      "$valid_gitleaks_sha256" \
      "https://github.com/google/osv-scanner/releases/download/v${OSV_SCANNER_VERSION}/${OSV_SCANNER_ASSET}" \
      "$valid_osv_sha256" \
      "https://github.com/rhysd/actionlint/releases/download/v${ACTIONLINT_VERSION}/${ACTIONLINT_ARCHIVE}" \
      "$valid_actionlint_sha256" \
      "gitleaks"

  assert_curl_flags_present "$curl_log" 1
  grep -Fq -- "-K -" "$curl_log"
  if grep -Fq "ghs_test_secret_token_123" "$curl_log"; then
    echo "GITHUB_TOKEN must not appear in curl argv" >&2
    exit 1
  fi
  grep -Fq 'header = "Authorization: Bearer ghs_test_secret_token_123"' "$curl_config_log"

  # Non-github.com URL must not receive GITHUB_TOKEN even when GITHUB_TOKEN is set
  local auth_other_dest="${tmp_dir}/dest_auth_other"
  : > "$curl_log"
  : > "$curl_config_log"
  PATH="${bin_dir}:${PATH}" \
    RUNNER_TEMP="$runner_temp" \
    GITHUB_TOKEN="ghs_test_secret_token_123" \
    MOCK_CURL_SOURCE_DIR="$fixtures_dir" \
    MOCK_CURL_LOG="$curl_log" \
    MOCK_CURL_CONFIG_LOG="$curl_config_log" \
    install_verified_scanners \
      "$auth_other_dest" \
      "https://example.invalid/${GITLEAKS_ARCHIVE}" \
      "$valid_gitleaks_sha256" \
      "https://example.invalid/${OSV_SCANNER_ASSET}" \
      "$valid_osv_sha256" \
      "https://example.invalid/${ACTIONLINT_ARCHIVE}" \
      "$valid_actionlint_sha256" \
      "gitleaks"

  assert_curl_flags_present "$curl_log" 1
  if grep -Fq -- "-K -" "$curl_log" || [[ -s "$curl_config_log" ]]; then
    echo "GITHUB_TOKEN must not be sent to non-github.com URLs" >&2
    exit 1
  fi

  # Empty GITHUB_TOKEN must not pass -K - even for https://github.com/ URLs
  local no_auth_github_dest="${tmp_dir}/dest_no_auth_github"
  : > "$curl_log"
  : > "$curl_config_log"
  PATH="${bin_dir}:${PATH}" \
    RUNNER_TEMP="$runner_temp" \
    GITHUB_TOKEN="" \
    MOCK_CURL_SOURCE_DIR="$fixtures_dir" \
    MOCK_CURL_LOG="$curl_log" \
    MOCK_CURL_CONFIG_LOG="$curl_config_log" \
    install_verified_scanners \
      "$no_auth_github_dest" \
      "https://github.com/gitleaks/gitleaks/releases/download/v${GITLEAKS_VERSION}/${GITLEAKS_ARCHIVE}" \
      "$valid_gitleaks_sha256" \
      "https://github.com/google/osv-scanner/releases/download/v${OSV_SCANNER_VERSION}/${OSV_SCANNER_ASSET}" \
      "$valid_osv_sha256" \
      "https://github.com/rhysd/actionlint/releases/download/v${ACTIONLINT_VERSION}/${ACTIONLINT_ARCHIVE}" \
      "$valid_actionlint_sha256" \
      "gitleaks"

  assert_curl_flags_present "$curl_log" 1
  if grep -Fq -- "-K -" "$curl_log" || [[ -s "$curl_config_log" ]]; then
    echo "curl -K - must not be used when GITHUB_TOKEN is empty" >&2
    exit 1
  fi

  echo "Self-test passed: verified curl exponential backoff, verified cache reuse and recovery, conditional GITHUB_TOKEN auth, selective installation (gitleaks, osv-scanner, actionlint), CLI validation, SHA-256 enforcement, and temp cleanup."
}

parse_args "$@" || exit $?

if [[ "$PARSED_MODE" == "self-test" ]]; then
  run_self_test
  exit 0
fi

install_verified_scanners \
  "$PARSED_DEST_DIR" \
  "$GITLEAKS_URL" \
  "$GITLEAKS_SHA256" \
  "$OSV_SCANNER_URL" \
  "$OSV_SCANNER_SHA256" \
  "$ACTIONLINT_URL" \
  "$ACTIONLINT_SHA256" \
  "$PARSED_ONLY" \
  "$PARSED_CACHE_DIR"
