#!/usr/bin/env bash
set -euo pipefail

# Deterministically refreshes SHA-256 checksums in gradle/verification-metadata.xml
# across all Gradle configurations used in CI (build, test, Roborazzi, static, and
# the build-logic included build).
#
# Usage:
#   ./scripts/ci/refresh_verification_metadata.sh [GRADLE_ARGS...]
#
# Examples:
#   ./scripts/ci/refresh_verification_metadata.sh --max-workers=2
#   ./scripts/ci/refresh_verification_metadata.sh --dry-run

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../.." && pwd)"

GRADLE_ARGS=()

usage() {
  cat <<'EOF'
Usage: ./scripts/ci/refresh_verification_metadata.sh [GRADLE_ARGS...]

Refreshes SHA-256 checksums in gradle/verification-metadata.xml across all CI
Gradle configurations (build-logic, build, test, Roborazzi, and static stages).

Any additional arguments (such as --max-workers=2 or --dry-run) are forwarded
to every ./gradlew invocation.
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    -h|--help)
      usage
      exit 0
      ;;
    --)
      shift
      GRADLE_ARGS+=("$@")
      break
      ;;
    *)
      GRADLE_ARGS+=("$1")
      shift
      ;;
  esac
done

cd "${REPO_ROOT}"

run_refresh() {
  ./gradlew --refresh-dependencies --write-verification-metadata sha256 "$@" ${GRADLE_ARGS[@]+"${GRADLE_ARGS[@]}"}
}

# 1. Included build-logic + build & isolation configurations
run_refresh \
  help \
  verifyArchitectureBoundaries \
  verifyResolvedDependencies \
  verifyBytecodeIsolation \
  :app:assembleStandardDebug \
  :app:assembleOfflineDebug \
  :app:assembleOfflineDebugAndroidTest \
  :app:assembleStandardDebugAndroidTest

# 2. Release build configurations (serialized for 7 GB runner heap safety)
run_refresh :app:assembleStandardRelease
run_refresh :app:assembleOfflineRelease verifyNative16KbAlignment

# 3. Unit test and Roborazzi configurations
run_refresh :build-logic:convention:check
run_refresh \
  test \
  :feature:inbox:verifyRoborazziDebug \
  :feature:finance:verifyRoborazziDebug \
  :feature:settings:verifyRoborazziStandardDebug

# 4. Static analysis, Lint, Detekt, Spotless, Licensee, and SBOM configurations
run_refresh \
  lintRelease \
  lintStandardRelease \
  lintOfflineRelease \
  detekt \
  spotlessCheck \
  :app:licensee \
  generateReleaseCycloneDxSbom

echo "Refreshed gradle/verification-metadata.xml across all CI Gradle configurations."
