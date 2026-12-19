#!/usr/bin/env bash
set -euo pipefail

# Runs the staged Gradle verification gates shared between local verification
# (AGENTS.md), pull request CI (.github/workflows/ci.yml), and production
# releases (.github/workflows/release.yml).
#
# Every Gradle invocation enforces --dependency-verification=strict using
# gradle/verification-metadata.xml.
#
# Usage:
#   ./scripts/ci/verify_gradle_gates.sh [--stage build|release-build|test|roborazzi|static|all] [--pr|--full] [--skip-roborazzi] [GRADLE_ARGS...]
#
# Examples:
#   ./scripts/ci/verify_gradle_gates.sh
#   ./scripts/ci/verify_gradle_gates.sh --stage build --max-workers=2
#   ./scripts/ci/verify_gradle_gates.sh --stage build --pr --max-workers=2
#   ./scripts/ci/verify_gradle_gates.sh --stage release-build --max-workers=2
#   ./scripts/ci/verify_gradle_gates.sh --stage test --max-workers=2
#   ./scripts/ci/verify_gradle_gates.sh --stage test --pr --skip-roborazzi --max-workers=2
#   ./scripts/ci/verify_gradle_gates.sh --stage roborazzi --max-workers=2
#   ./scripts/ci/verify_gradle_gates.sh --stage static --max-workers=2
#   ./scripts/ci/verify_gradle_gates.sh --dry-run

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../.." && pwd)"

STAGE="all"
# .github/workflows/ci.yml relies on GITHUB_EVENT_NAME=pull_request auto-detection and SKIP_ROBORAZZI=true
# so the exact `./scripts/ci/verify_gradle_gates.sh --stage {build,test,static} --max-workers=2` invocations asserted by ReleaseGatesAndFlavorScopingVerificationTest remain intact.
PR_MODE="false"
if [[ "${GITHUB_EVENT_NAME:-}" == "pull_request" ]]; then
  PR_MODE="true"
fi
SKIP_ROBORAZZI="${SKIP_ROBORAZZI:-false}"
GRADLE_ARGS=()

usage() {
  cat <<'EOF'
Usage: ./scripts/ci/verify_gradle_gates.sh [--stage build|release-build|test|roborazzi|static|all] [--pr|--full] [--skip-roborazzi] [GRADLE_ARGS...]

Stages:
  build          Run architecture, dependency, bytecode, manifest, and network isolation
                 gates, assemble debug/AndroidTest/release APKs, and verify 16 KB alignment.
                 In --pr mode, skips androidTest APKs and offlineRelease R8 assembly, and
                 runs verifyStandardNative16KbAlignment alongside standardRelease
                 (preserving standardDebug, offlineDebug, and standardRelease).
  release-build  Run architecture, dependency, bytecode, manifest, and network isolation
                 gates, assemble serialized release APKs, and verify 16 KB alignment
                 (without debug or AndroidTest APKs).
  test           Run `:build-logic:convention:check`, unit tests across all 25 active Gradle
                 modules (debug-only across both `standard` and `offline` flavors in --pr
                 mode, full root `test` otherwise), and verify committed Roborazzi golden
                 screenshots (unless --skip-roborazzi is passed).
  roborazzi      Verify committed Roborazzi golden screenshots only.
  static         Run release Android Lint (lintRelease and lintStandardRelease in --pr mode;
                 all 3 lint tasks otherwise), Detekt, Spotless, Licensee, and CycloneDX SBOM
                 generation.
  all            Run build, test, and static stages in order (default).

Options:
  --pr              Enable pull_request CI optimizations (auto-enabled when
                    GITHUB_EVENT_NAME=pull_request).
  --full            Force full verification even if GITHUB_EVENT_NAME=pull_request.
  --skip-roborazzi  Skip Roborazzi verification during --stage test (for parallel CI jobs;
                    can also be enabled via SKIP_ROBORAZZI=true).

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
    --pr)
      PR_MODE="true"
      shift
      ;;
    --full)
      PR_MODE="false"
      shift
      ;;
    --skip-roborazzi)
      SKIP_ROBORAZZI="true"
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

ISOLATION_TASKS=(
  verifyArchitectureBoundaries
  verifyResolvedDependencies
  verifyBytecodeIsolation
  :app:processOfflineDebugManifest
  :app:processOfflineReleaseManifest
  :app:processStandardDebugManifest
  :app:processStandardReleaseManifest
  verifyManifestPermissionsAndIsolation
  verifyNetworkIsolation
  verifyOfflineManifestNoInternet
)

run_isolation_checks() {
  run_gradle \
    "${ISOLATION_TASKS[@]}" \
    ${1+"$@"}
}

run_serialized_release_assembly() {
  # Serialize release R8 minification tasks so standardRelease and offlineRelease
  # never run R8 concurrently inside the 2560m Gradle daemon heap on 7 GB CI runners.
  run_gradle \
    :app:assembleStandardRelease

  run_gradle \
    :app:assembleOfflineRelease \
    verifyNative16KbAlignment
}

run_build_stage() {
  if [[ "$PR_MODE" == "true" ]]; then
    run_isolation_checks \
      :app:assembleStandardDebug \
      :app:assembleOfflineDebug

    run_gradle \
      :app:assembleStandardRelease \
      verifyStandardNative16KbAlignment
  else
    run_isolation_checks \
      :app:assembleStandardDebug \
      :app:assembleOfflineDebug \
      :app:assembleOfflineDebugAndroidTest \
      :app:assembleStandardDebugAndroidTest

    run_serialized_release_assembly
  fi
}

run_release_build_stage() {
  run_isolation_checks
  run_serialized_release_assembly
}

PR_UNIT_TEST_TASKS=(
  testDebugUnitTest
  testStandardDebugUnitTest
  testOfflineDebugUnitTest
  :core:model:test
  :domain:test
)

ROBORAZZI_VERIFY_TASKS=(
  :feature:inbox:verifyRoborazziDebug
  :feature:finance:verifyRoborazziDebug
  :feature:settings:verifyRoborazziStandardDebug
)

run_roborazzi_stage() {
  # Run Roborazzi screenshot verification in a separate Gradle invocation to keep
  # peak JVM heap within the 2560m limit on 7 GB CI runners.
  run_gradle \
    "${ROBORAZZI_VERIFY_TASKS[@]}"
}

run_test_stage() {
  run_gradle \
    :build-logic:convention:check

  if [[ "$PR_MODE" == "true" ]]; then
    run_gradle \
      "${PR_UNIT_TEST_TASKS[@]}"
  else
    run_gradle \
      test
  fi

  if [[ "$SKIP_ROBORAZZI" != "true" ]]; then
    run_roborazzi_stage
  fi
}

run_static_stage() {
  if [[ "$PR_MODE" == "true" ]]; then
    run_gradle \
      lintRelease \
      lintStandardRelease \
      detekt \
      spotlessCheck \
      :app:licensee \
      generateReleaseCycloneDxSbom
  else
    run_gradle \
      lintRelease \
      lintStandardRelease \
      lintOfflineRelease \
      detekt \
      spotlessCheck \
      :app:licensee \
      generateReleaseCycloneDxSbom
  fi
}

case "$STAGE" in
  build)
    run_build_stage
    ;;
  release-build)
    run_release_build_stage
    ;;
  test)
    run_test_stage
    ;;
  roborazzi)
    run_roborazzi_stage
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
    echo "Invalid --stage '$STAGE' (expected build, release-build, test, roborazzi, static, or all)" >&2
    exit 2
    ;;
esac
