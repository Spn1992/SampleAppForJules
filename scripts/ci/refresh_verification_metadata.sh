#!/usr/bin/env bash
set -euo pipefail

# Deterministically refreshes SHA-256 checksums in gradle/verification-metadata.xml
# using resolution-only Gradle tasks across the root project, all 25 active modules,
# the build-logic included build, nativeAlignmentAudit, androidAapt2VerificationAudit,
# kspVerificationAudit, Roborazzi, Detekt, Spotless ktlint, Android Lint, and
# :app:licensee, followed by a strict verification pass.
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

Refreshes SHA-256 checksums in gradle/verification-metadata.xml using
resolution-only Gradle tasks (without running unit tests, Roborazzi golden
diffs, R8 release minification, or Lint/Detekt/Spotless failure gates), then
verifies the resulting metadata with --dependency-verification=strict.

Stages:
  build          Resolve build-logic and all 25 modules' build/debug/androidTest configurations.
  release-build  Resolve release build and nativeAlignmentAudit configurations (no R8).
  test           Resolve build-logic and all 25 modules' unit-test classpaths (no JUnit/Robolectric execution).
  roborazzi      Resolve Roborazzi module test/tool classpaths (no screenshot diffs).
  static         Resolve Detekt, Spotless ktlint, Android Lint, nativeAlignmentAudit, and :app:licensee.
  all            Run one consolidated resolution pass across all stages + trailing strict verification (default).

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

run_strict_verify() {
  ./gradlew --dependency-verification=strict "$@" ${GRADLE_ARGS[@]+"${GRADLE_ARGS[@]}"}
}

ALL_RESOLUTION_TASKS=(
  :build-logic:convention:resolveVerificationDependencies
  resolveVerificationDependencies
  :spotlessInternalRegisterDependencies
  :app:licensee
)

ROBORAZZI_RESOLUTION_TASKS=(
  :feature:inbox:resolveVerificationDependencies
  :feature:finance:resolveVerificationDependencies
  :feature:settings:resolveVerificationDependencies
)

STATIC_RESOLUTION_TASKS=(
  :resolveVerificationDependencies
  :spotlessInternalRegisterDependencies
  :app:licensee
)

run_build_refresh() {
  run_refresh \
    :build-logic:convention:resolveVerificationDependencies \
    resolveVerificationDependencies
  run_strict_verify \
    :build-logic:convention:resolveVerificationDependencies \
    resolveVerificationDependencies
}

run_release_build_refresh() {
  run_refresh \
    :resolveVerificationDependencies \
    :app:resolveVerificationDependencies
  run_strict_verify \
    :resolveVerificationDependencies \
    :app:resolveVerificationDependencies
}

run_test_refresh() {
  run_refresh \
    :build-logic:convention:resolveVerificationDependencies \
    resolveVerificationDependencies
  run_strict_verify \
    :build-logic:convention:resolveVerificationDependencies \
    resolveVerificationDependencies
}

run_roborazzi_refresh() {
  run_refresh "${ROBORAZZI_RESOLUTION_TASKS[@]}"
  run_strict_verify "${ROBORAZZI_RESOLUTION_TASKS[@]}"
}

run_static_refresh() {
  run_refresh "${STATIC_RESOLUTION_TASKS[@]}"
  run_strict_verify "${STATIC_RESOLUTION_TASKS[@]}"
}

run_all_refresh() {
  run_refresh "${ALL_RESOLUTION_TASKS[@]}"
  run_strict_verify "${ALL_RESOLUTION_TASKS[@]}"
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
    run_all_refresh
    ;;
  *)
    echo "Invalid --stage '$STAGE' (expected build, release-build, test, roborazzi, static, or all)" >&2
    exit 2
    ;;
esac

echo "Refreshed and strictly verified gradle/verification-metadata.xml for stage '${STAGE}'."
