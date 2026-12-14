#!/usr/bin/env bash
set -euo pipefail

# Runs the staged Gradle verification gates shared between local verification
# (AGENTS.md) and GitHub Actions (.github/workflows/ci.yml).
#
# Every Gradle invocation enforces --dependency-verification=strict using
# gradle/verification-metadata.xml.
#
# Usage:
#   ./scripts/ci/verify_gradle_gates.sh [--stage build|test|static|all] [GRADLE_ARGS...]
#
# Examples:
#   ./scripts/ci/verify_gradle_gates.sh
#   ./scripts/ci/verify_gradle_gates.sh --stage build --max-workers=2
#   ./scripts/ci/verify_gradle_gates.sh --stage test --max-workers=2
#   ./scripts/ci/verify_gradle_gates.sh --stage static --max-workers=2
#   ./scripts/ci/verify_gradle_gates.sh --dry-run

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../.." && pwd)"

STAGE="all"
GRADLE_ARGS=()

usage() {
  cat <<'EOF'
Usage: ./scripts/ci/verify_gradle_gates.sh [--stage build|test|static|all] [GRADLE_ARGS...]

Stages:
  build   Run architecture, dependency, bytecode, manifest, and network isolation
          gates, assemble debug/AndroidTest/release APKs, and verify 16 KB alignment.
  test    Run root `test` across all 27 Gradle modules.
  static  Run release Android Lint, Detekt, Spotless, Licensee, and CycloneDX SBOM generation.
  all     Run build, test, and static stages in order (default).

Any additional arguments (such as --max-workers=2 or --dry-run) are forwarded
to every ./gradlew invocation.
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --stage)
      if [[ $# -lt 2 ]]; then
        echo "Missing value for --stage (expected build, test, static, or all)" >&2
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

run_gradle() {
  ./gradlew --dependency-verification=strict "$@" ${GRADLE_ARGS[@]+"${GRADLE_ARGS[@]}"}
}

run_build_stage() {
  run_gradle \
    verifyArchitectureBoundaries \
    verifyResolvedDependencies \
    verifyBytecodeIsolation \
    :app:processOfflineDebugManifest \
    :app:processOfflineReleaseManifest \
    :app:processStandardDebugManifest \
    :app:processStandardReleaseManifest \
    verifyManifestPermissionsAndIsolation \
    verifyNetworkIsolation \
    :app:assembleStandardDebug \
    :app:assembleOfflineDebug \
    :app:assembleOfflineDebugAndroidTest \
    :app:assembleStandardDebugAndroidTest \
    verifyOfflineManifestNoInternet

  # Serialize release R8 minification tasks so standardRelease and offlineRelease
  # never run R8 concurrently inside the 2560m Gradle daemon heap on 7 GB CI runners.
  run_gradle \
    :app:assembleStandardRelease

  run_gradle \
    :app:assembleOfflineRelease \
    verifyNative16KbAlignment
}

run_test_stage() {
  run_gradle \
    test
}

run_static_stage() {
  run_gradle \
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
    run_build_stage
    ;;
  test)
    run_test_stage
    ;;
  static)
    run_static_stage
    ;;
  all)
    run_build_stage
    run_test_stage
    run_static_stage
    ;;
  *)
    echo "Invalid --stage '$STAGE' (expected build, test, static, or all)" >&2
    exit 2
    ;;
esac
