#!/usr/bin/env bash
set -euo pipefail

# Downloads and installs CI security scanners (gitleaks and/or osv-scanner) after
# verifying downloaded artifacts against pinned official SHA-256 digests with sha256sum -c.
#
# Usage:
#   ./scripts/ci/install_security_scanners.sh [--only gitleaks|osv-scanner|all] <dest-dir>
#   ./scripts/ci/install_security_scanners.sh <dest-dir> [--only gitleaks|osv-scanner|all]
#   ./scripts/ci/install_security_scanners.sh --self-test
#
# When upgrading gitleaks or osv-scanner, update both the version constant and
# its corresponding pinned SHA-256 digest from the official release checksum manifest.

readonly GITLEAKS_VERSION="8.24.2"
readonly GITLEAKS_ARCHIVE="gitleaks_${GITLEAKS_VERSION}_linux_x64.tar.gz"
readonly GITLEAKS_URL="https://github.com/gitleaks/gitleaks/releases/download/v${GITLEAKS_VERSION}/${GITLEAKS_ARCHIVE}"
readonly GITLEAKS_SHA256="fa0500f6b7e41d28791ebc680f5dd9899cd42b58629218a5f041efa899151a8e"

readonly OSV_SCANNER_VERSION="2.0.2"
readonly OSV_SCANNER_ASSET="osv-scanner_linux_amd64"
readonly OSV_SCANNER_URL="https://github.com/google/osv-scanner/releases/download/v${OSV_SCANNER_VERSION}/${OSV_SCANNER_ASSET}"
readonly OSV_SCANNER_SHA256="3abcfd7126c453a00421487e721b296e0cb68085bd431d6cef60872774170fc8"

readonly -a CURL_FLAGS=(
  -fsSL
  --retry 3
  --retry-delay 2
  --retry-all-errors
  --connect-timeout 15
  --max-time 60
)

usage() {
  cat >&2 <<EOF
Usage:
  $0 [--only gitleaks|osv-scanner|all] <dest-dir>
  $0 <dest-dir> [--only gitleaks|osv-scanner|all]
  $0 --self-test
EOF
}

is_valid_scanner_selection() {
  case "$1" in
    all|gitleaks|osv-scanner) return 0 ;;
    *) return 1 ;;
  esac
}

parse_args() {
  PARSED_MODE="install"
  PARSED_DEST_DIR=""
  PARSED_ONLY="all"

  if [[ $# -eq 1 && "$1" == "--self-test" ]]; then
    PARSED_MODE="self-test"
    return 0
  fi

  local only_seen=0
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
  curl "${CURL_FLAGS[@]}" -o "$dest_path" "$url"
}

install_verified_scanners() {
  local dest_dir="$1"
  local gitleaks_url="$2"
  local gitleaks_sha256="$3"
  local osv_url="$4"
  local osv_sha256="$5"
  local selection="${6:-all}"

  if ! is_valid_scanner_selection "$selection"; then
    usage
    return 2
  fi

  local install_gitleaks=0
  local install_osv=0
  case "$selection" in
    all)
      install_gitleaks=1
      install_osv=1
      ;;
    gitleaks)
      install_gitleaks=1
      ;;
    osv-scanner)
      install_osv=1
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
    local checksum_manifest=""

    if [[ "$install_gitleaks" -eq 1 ]]; then
      download_artifact "$gitleaks_archive_path" "$gitleaks_url" || exit 1
      checksum_manifest+="${gitleaks_sha256}  ${gitleaks_archive_path}"$'\n'
    fi

    if [[ "$install_osv" -eq 1 ]]; then
      download_artifact "$osv_binary_path" "$osv_url" || exit 1
      checksum_manifest+="${osv_sha256}  ${osv_binary_path}"$'\n'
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
    for flag in "-fsSL" "--retry 3" "--retry-delay 2" "--retry-all-errors" "--connect-timeout 15" "--max-time 60"; do
      if [[ "$line" != *"$flag"* ]]; then
        echo "Expected curl invocation to contain '${flag}', got: ${line}" >&2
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

  local fixtures_dir="${tmp_dir}/fixtures"
  local bin_dir="${tmp_dir}/bin"
  local runner_temp="${tmp_dir}/runner_temp"
  local spy_log="${tmp_dir}/spy_calls.log"
  local curl_log="${tmp_dir}/curl_calls.log"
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

  # Build tampered fixture artifacts
  printf 'tampered-gitleaks-payload\n' > "${fixtures_dir}/${GITLEAKS_ARCHIVE}.tampered"
  printf 'tampered-osv-payload\n' > "${fixtures_dir}/${OSV_SCANNER_ASSET}.tampered"

  local valid_gitleaks_sha256
  valid_gitleaks_sha256="$(sha256sum "${fixtures_dir}/${GITLEAKS_ARCHIVE}" | awk '{print $1}')"
  local valid_osv_sha256
  valid_osv_sha256="$(sha256sum "${fixtures_dir}/${OSV_SCANNER_ASSET}" | awk '{print $1}')"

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
    -o|--retry|--retry-delay|--connect-timeout|--max-time)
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

  # 1) Default (both scanners) succeeds, passes retry/timeout flags, and installs both binaries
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
      "$valid_osv_sha256"

  test -x "${valid_dest}/gitleaks"
  test -x "${valid_dest}/osv-scanner"
  assert_curl_flags_present "$curl_log" 2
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
      "gitleaks"

  test -x "${gitleaks_only_dest}/gitleaks"
  test ! -e "${gitleaks_only_dest}/osv-scanner"
  assert_curl_flags_present "$curl_log" 1
  grep -Fq "${GITLEAKS_ARCHIVE}" "$curl_log"
  if grep -Fq "${OSV_SCANNER_ASSET}" "$curl_log"; then
    echo "osv-scanner must not be downloaded when --only gitleaks is selected" >&2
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
      "osv-scanner"

  test -x "${osv_only_dest}/osv-scanner"
  test ! -e "${osv_only_dest}/gitleaks"
  assert_curl_flags_present "$curl_log" 1
  grep -Fq "${OSV_SCANNER_ASSET}" "$curl_log"
  if grep -Fq "${GITLEAKS_ARCHIVE}" "$curl_log"; then
    echo "gitleaks must not be downloaded when --only osv-scanner is selected" >&2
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

  # 4) CLI parser accepts --only before or after <dest-dir>, --only=<scanner>, and omitted --only
  parse_args "/tmp/bin"
  test "$PARSED_MODE" = "install" && test "$PARSED_DEST_DIR" = "/tmp/bin" && test "$PARSED_ONLY" = "all"
  parse_args --only gitleaks "/tmp/bin"
  test "$PARSED_MODE" = "install" && test "$PARSED_DEST_DIR" = "/tmp/bin" && test "$PARSED_ONLY" = "gitleaks"
  parse_args "/tmp/bin" --only osv-scanner
  test "$PARSED_MODE" = "install" && test "$PARSED_DEST_DIR" = "/tmp/bin" && test "$PARSED_ONLY" = "osv-scanner"
  parse_args --only=all "/tmp/bin"
  test "$PARSED_MODE" = "install" && test "$PARSED_DEST_DIR" = "/tmp/bin" && test "$PARSED_ONLY" = "all"

  # 5) Invalid CLI arguments exit with status 2
  assert_cli_exit_2
  assert_cli_exit_2 --only
  assert_cli_exit_2 --only invalid "/tmp/bin"
  assert_cli_exit_2 --only=invalid "/tmp/bin"
  assert_cli_exit_2 --only= "/tmp/bin"
  assert_cli_exit_2 "/tmp/bin" --only
  assert_cli_exit_2 --only gitleaks --only osv-scanner "/tmp/bin"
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
      "$valid_osv_sha256" >/dev/null 2>&1; then
    echo "Expected tampered gitleaks archive to fail checksum verification" >&2
    exit 1
  fi
  if [[ -s "$spy_log" ]]; then
    echo "tar or chmod was invoked despite gitleaks checksum mismatch:" >&2
    cat "$spy_log" >&2
    exit 1
  fi
  if [[ -e "${bad_gitleaks_dest}/gitleaks" || -e "${bad_gitleaks_dest}/osv-scanner" ]]; then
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
      "$valid_osv_sha256" >/dev/null 2>&1; then
    echo "Expected tampered osv-scanner binary to fail checksum verification" >&2
    exit 1
  fi
  if [[ -s "$spy_log" ]]; then
    echo "tar or chmod was invoked despite osv-scanner checksum mismatch:" >&2
    cat "$spy_log" >&2
    exit 1
  fi
  if [[ -e "${bad_osv_dest}/gitleaks" || -e "${bad_osv_dest}/osv-scanner" ]]; then
    echo "Binaries must not be installed when osv-scanner checksum fails" >&2
    exit 1
  fi
  if [[ -n "$(ls -A "$runner_temp")" ]]; then
    echo "Expected temporary staging directories to be cleaned up after osv-scanner failure" >&2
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
      "osv-scanner" >/dev/null 2>&1; then
    echo "Expected tampered osv-scanner binary to fail checksum verification in selective mode" >&2
    exit 1
  fi
  if [[ -s "$spy_log" || -e "${bad_selective_osv_dest}/osv-scanner" || -n "$(ls -A "$runner_temp")" ]]; then
    echo "Selective osv-scanner checksum failure must reject before install and clean temp dir" >&2
    exit 1
  fi

  echo "Self-test passed: verified curl retry/timeout flags, selective installation, CLI validation, SHA-256 enforcement, and temp cleanup."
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
  "$PARSED_ONLY"
