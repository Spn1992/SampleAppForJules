#!/usr/bin/env bash
set -euo pipefail

# Downloads and installs CI security scanners (gitleaks and osv-scanner) after
# verifying both artifacts against pinned official SHA-256 digests with sha256sum -c.
#
# Usage:
#   ./scripts/ci/install_security_scanners.sh <dest-dir>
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

usage() {
  cat >&2 <<EOF
Usage:
  $0 <dest-dir>
  $0 --self-test
EOF
}

install_verified_scanners() {
  local dest_dir="$1"
  local gitleaks_url="$2"
  local gitleaks_sha256="$3"
  local osv_url="$4"
  local osv_sha256="$5"

  (
    local staging_base="${RUNNER_TEMP:-${TMPDIR:-/tmp}}"
    mkdir -p "$staging_base"
    local work_dir
    work_dir="$(mktemp -d "${staging_base}/security-scanners.XXXXXX")"
    trap 'rm -rf "$work_dir"' EXIT

    local gitleaks_archive_path="${work_dir}/${GITLEAKS_ARCHIVE}"
    local osv_binary_path="${work_dir}/${OSV_SCANNER_ASSET}"

    curl -fsSL -o "$gitleaks_archive_path" "$gitleaks_url" || exit 1
    curl -fsSL -o "$osv_binary_path" "$osv_url" || exit 1

    printf '%s  %s\n%s  %s\n' \
      "$gitleaks_sha256" "$gitleaks_archive_path" \
      "$osv_sha256" "$osv_binary_path" \
      | sha256sum -c - || exit 1

    mkdir -p "$dest_dir" || exit 1
    tar -xzf "$gitleaks_archive_path" -C "$dest_dir" gitleaks || exit 1
    cp "$osv_binary_path" "${dest_dir}/osv-scanner" || exit 1
    chmod +x "${dest_dir}/gitleaks" "${dest_dir}/osv-scanner" || exit 1
  )
}

run_self_test() {
  local tmp_dir
  tmp_dir="$(mktemp -d)"
  trap 'rm -rf "$tmp_dir"' RETURN

  local fixtures_dir="${tmp_dir}/fixtures"
  local bin_dir="${tmp_dir}/bin"
  local runner_temp="${tmp_dir}/runner_temp"
  local spy_log="${tmp_dir}/spy_calls.log"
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
out=""
url=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    -o)
      out="$2"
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

  # 1) Valid checksums succeed and install executable binaries
  local valid_dest="${tmp_dir}/dest_valid"
  : > "$spy_log"
  PATH="${bin_dir}:${PATH}" \
    RUNNER_TEMP="$runner_temp" \
    MOCK_CURL_SOURCE_DIR="$fixtures_dir" \
    install_verified_scanners \
      "$valid_dest" \
      "https://example.invalid/${GITLEAKS_ARCHIVE}" \
      "$valid_gitleaks_sha256" \
      "https://example.invalid/${OSV_SCANNER_ASSET}" \
      "$valid_osv_sha256"

  test -x "${valid_dest}/gitleaks"
  test -x "${valid_dest}/osv-scanner"
  grep -Fq "tar -xzf" "$spy_log"
  grep -Fq "chmod +x" "$spy_log"
  if [[ -n "$(ls -A "$runner_temp")" ]]; then
    echo "Expected temporary staging directories to be cleaned up after valid install" >&2
    exit 1
  fi

  # 2) Tampered gitleaks archive is rejected before tar or chmod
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

  # 3) Tampered osv-scanner binary is rejected before tar or chmod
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

  echo "Self-test passed: verified SHA-256 validation, pre-extract/chmod rejection of tampered artifacts, and temp cleanup."
}

if [[ $# -eq 1 && "$1" == "--self-test" ]]; then
  run_self_test
  exit 0
fi

if [[ $# -ne 1 || "$1" == -* ]]; then
  usage
  exit 2
fi

install_verified_scanners \
  "$1" \
  "$GITLEAKS_URL" \
  "$GITLEAKS_SHA256" \
  "$OSV_SCANNER_URL" \
  "$OSV_SCANNER_SHA256"
