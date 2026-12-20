#!/usr/bin/env bash
set -euo pipefail

# Deterministically refreshes SHA-256 checksums in gradle/verification-metadata.xml
# across all Gradle configurations used in CI (build, test, Roborazzi, static, and
# the build-logic included build).
#
# Usage:
#   ./scripts/ci/refresh_verification_metadata.sh [--stage build|release-build|test|roborazzi|static|all] [GRADLE_ARGS...]
#
# Examples:
#   ./scripts/ci/refresh_verification_metadata.sh --max-workers=2
#   ./scripts/ci/refresh_verification_metadata.sh --stage roborazzi --max-workers=2
#   ./scripts/ci/refresh_verification_metadata.sh --dry-run

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../.." && pwd)"

STAGE="all"
GRADLE_ARGS=()

usage() {
  cat <<'EOF'
Usage: ./scripts/ci/refresh_verification_metadata.sh [--stage build|release-build|test|roborazzi|static|all] [GRADLE_ARGS...]

Refreshes SHA-256 checksums in gradle/verification-metadata.xml across all CI
Gradle configurations (build-logic, build, release-build, test, Roborazzi, and
static stages).

Stages:
  build          Refresh build-logic, isolation, and debug/androidTest configurations.
  release-build  Refresh serialized release assembly and 16 KB alignment configurations.
  test           Refresh :build-logic:convention:check and root unit tests (-PskipRoborazzi=true).
  roborazzi      Refresh Roborazzi golden screenshot verification (-ProborazziOnly=true).
  static         Refresh Lint, Detekt, Spotless, Licensee, and CycloneDX SBOM configurations.
  all            Run all stages in order (default).

Any additional arguments (such as --max-workers=2 or --dry-run) are forwarded
to every ./gradlew invocation.
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --stage)
      if [[ $# -lt 2 ]]; then
        echo "Missing value for --stage (expected build, release-build, test, roborazzi, static, or all)" >&2
        exit 2
      fi
      STAGE="$2"
      shift 2
      ;;
    --stage=*)
      STAGE="${1#*=}"
      shift
      ;;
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

run_build_refresh() {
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
}

run_release_build_refresh() {
  # 2. Release build configurations (serialized for 7 GB runner heap safety)
  run_refresh :app:assembleStandardRelease
  run_refresh :app:assembleOfflineRelease verifyNative16KbAlignment
}

run_test_refresh() {
  # 3. Build-logic and unit test configurations (separated from Roborazzi for 2560m CI heap safety)
  run_refresh :build-logic:convention:check
  run_refresh -PskipRoborazzi=true test
}

run_roborazzi_refresh() {
  # 4. Roborazzi golden screenshot verification (isolated with -ProborazziOnly=true for 2560m CI heap safety)
  run_refresh \
    -ProborazziOnly=true \
    :feature:inbox:verifyRoborazziDebug \
    :feature:finance:verifyRoborazziDebug \
    :feature:settings:verifyRoborazziStandardDebug
}

run_static_refresh() {
  # 5. Static analysis, Lint, Detekt, Spotless, Licensee, and SBOM configurations
  run_refresh \
    lintRelease \
    lintStandardRelease \
    lintOfflineRelease \
    detekt \
    spotlessCheck \
    :app:licensee \
    generateReleaseCycloneDxSbom
}

case "$STAGE" in
  build)
    run_build_refresh
    ;;
  release-build)
    run_release_build_refresh
    ;;
  test)
    run_test_refresh
    ;;
  roborazzi)
    run_roborazzi_refresh
    ;;
  static)
    run_static_refresh
    ;;
  all)
    run_build_refresh
    run_release_build_refresh
    run_test_refresh
    run_roborazzi_refresh
    run_static_refresh
    ;;
  *)
    echo "Invalid --stage '$STAGE' (expected build, release-build, test, roborazzi, static, or all)" >&2
    exit 2
    ;;
esac

echo "Refreshed gradle/verification-metadata.xml for stage '${STAGE}'."
