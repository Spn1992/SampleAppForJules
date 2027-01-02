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
#   ./scripts/ci/verify_gradle_gates.sh [--stage build|release-build|release-assemble|test|roborazzi|static|all] [--build-track isolation|debug|standard-release|offline-release] [--static-track lint|lint-standard|lint-offline|quality-and-sbom] [--pr|--full] [--skip-roborazzi] [--shard SHARD_NAME] [GRADLE_ARGS...]
#
# Examples:
#   ./scripts/ci/verify_gradle_gates.sh
#   ./scripts/ci/verify_gradle_gates.sh --stage build --max-workers=2
#   ./scripts/ci/verify_gradle_gates.sh --stage build --pr --max-workers=2
#   ./scripts/ci/verify_gradle_gates.sh --stage build --build-track isolation --max-workers=2
#   ./scripts/ci/verify_gradle_gates.sh --stage build --build-track debug --max-workers=2
#   ./scripts/ci/verify_gradle_gates.sh --stage build --build-track standard-release --max-workers=2
#   ./scripts/ci/verify_gradle_gates.sh --stage build --build-track offline-release --max-workers=2
#   ./scripts/ci/verify_gradle_gates.sh --stage release-build --max-workers=2
#   ./scripts/ci/verify_gradle_gates.sh --stage release-assemble --max-workers=2
#   ./scripts/ci/verify_gradle_gates.sh --stage test --max-workers=2
#   ./scripts/ci/verify_gradle_gates.sh --stage test --pr --skip-roborazzi --max-workers=2
#   ./scripts/ci/verify_gradle_gates.sh --stage test --shard app-standard --pr --skip-roborazzi --max-workers=2
#   ./scripts/ci/verify_gradle_gates.sh --stage roborazzi --max-workers=2
#   ./scripts/ci/verify_gradle_gates.sh --stage static --max-workers=2
#   ./scripts/ci/verify_gradle_gates.sh --stage static --static-track lint --max-workers=2
#   ./scripts/ci/verify_gradle_gates.sh --stage static --static-track lint-standard --max-workers=2
#   ./scripts/ci/verify_gradle_gates.sh --stage static --static-track lint-offline --max-workers=2
#   ./scripts/ci/verify_gradle_gates.sh --stage static --static-track quality-and-sbom --max-workers=2
#   ./scripts/ci/verify_gradle_gates.sh --dry-run

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../.." && pwd)"

STAGE="all"
# .github/workflows/ci.yml relies on GITHUB_EVENT_NAME=pull_request auto-detection, BUILD_TRACK, STATIC_TRACK, SKIP_ROBORAZZI=true, and UNIT_TEST_SHARD
# so the exact `./scripts/ci/verify_gradle_gates.sh --stage {build,test,static} --max-workers=2` invocations asserted by ReleaseGatesAndFlavorScopingVerificationTest remain intact.
PR_MODE="false"
if [[ "${GITHUB_EVENT_NAME:-}" == "pull_request" ]]; then
  PR_MODE="true"
fi
BUILD_TRACK="${BUILD_TRACK:-}"
STATIC_TRACK="${STATIC_TRACK:-}"
SKIP_ROBORAZZI="${SKIP_ROBORAZZI:-false}"
UNIT_TEST_SHARD="${UNIT_TEST_SHARD:-}"
GRADLE_ARGS=()

usage() {
  cat <<'EOF'
Usage: ./scripts/ci/verify_gradle_gates.sh [--stage build|release-build|release-assemble|test|roborazzi|static|all] [--build-track isolation|debug|standard-release|offline-release] [--static-track lint|lint-standard|lint-offline|quality-and-sbom] [--pr|--full] [--skip-roborazzi] [--shard SHARD_NAME] [GRADLE_ARGS...]

Stages:
  build             Run architecture, dependency, bytecode, manifest, and network isolation
                    gates, assemble debug/AndroidTest/release APKs, and verify 16 KB alignment.
                    In --pr mode, skips androidTest APKs and offlineRelease R8 assembly, and
                    runs verifyStandardNative16KbAlignment alongside standardRelease
                    (preserving standardDebug, offlineDebug, and standardRelease).
                    When --build-track / BUILD_TRACK is set, runs only that scoped build track
                    (isolation, debug, standard-release, or offline-release) for parallel CI jobs.
  release-build     Run architecture, dependency, bytecode, manifest, and network isolation
                    gates, assemble serialized release APKs, and verify 16 KB alignment
                    (without debug or AndroidTest APKs).
  release-assemble  Assemble serialized release APKs and verify 16 KB alignment without
                    repeating isolation checks (used by release.yml sign-and-package after
                    Phase 1 verify-isolation-gates succeeds).
  test           Run `:build-logic:convention:check`, unit tests across all 25 active Gradle
                 modules (debug unit tests across both `standard` and `offline` flavors plus
                 `:app:testStandardReleaseUnitTest` in --pr mode, full root `test` otherwise),
                 and verify committed Roborazzi golden screenshots (unless --skip-roborazzi is
                 passed). When --shard / UNIT_TEST_SHARD is set, runs only that shard's module
                 test tasks (and `:build-logic:convention:check` only on `app-standard`).
  roborazzi      Verify committed Roborazzi golden screenshots only (scoped with -ProborazziOnly=true).
  static         Run release Android Lint (:app:lintStandardRelease in --pr mode;
                 :app:lintStandardRelease and :app:lintOfflineRelease otherwise, with
                 checkDependencies = true covering all 25 active modules), Detekt, Spotless,
                 Licensee, and CycloneDX SBOM generation. When --static-track / STATIC_TRACK
                 is set, runs only that scoped static track (lint, lint-standard, lint-offline,
                 or quality-and-sbom) for parallel CI/release jobs.
  all            Run build, test, and static stages in order (default).

Options:
  --build-track TRACK
                    Run only the named build track during --stage build (can also be set
                    via BUILD_TRACK). Valid tracks: isolation, debug, standard-release,
                    offline-release.
  --static-track TRACK
                    Run only the named static track during --stage static (can also be set
                    via STATIC_TRACK). Valid tracks: lint, lint-standard, lint-offline,
                    quality-and-sbom.
  --pr              Enable pull_request CI optimizations (auto-enabled when
                    GITHUB_EVENT_NAME=pull_request).
  --full            Force full verification even if GITHUB_EVENT_NAME=pull_request.
  --skip-roborazzi  Skip Roborazzi verification during --stage test (for parallel CI jobs;
                    can also be enabled via SKIP_ROBORAZZI=true).
  --shard NAME      Run only the named unit-test shard during --stage test (can also be set
                    via UNIT_TEST_SHARD). Valid shards: app-standard,
                    app-offline-and-features, backup-standard-debug,
                    backup-standard-release, backup-offline-debug,
                    backup-offline-release, settings-standard, settings-offline,
                    finance-and-design, telephony, inbox.

Any additional arguments (such as --max-workers=2 or --dry-run) are forwarded
to every ./gradlew invocation.
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --stage)
      if [[ $# -lt 2 ]]; then
        echo "Missing value for --stage (expected build, release-build, release-assemble, test, roborazzi, static, or all)" >&2
        exit 2
      fi
      STAGE="$2"
      shift 2
      ;;
    --stage=*)
      STAGE="${1#*=}"
      shift
      ;;
    --build-track)
      if [[ $# -lt 2 ]]; then
        echo "Missing value for --build-track (expected isolation, debug, standard-release, or offline-release)" >&2
        exit 2
      fi
      BUILD_TRACK="$2"
      shift 2
      ;;
    --build-track=*)
      BUILD_TRACK="${1#*=}"
      shift
      ;;
    --static-track)
      if [[ $# -lt 2 ]]; then
        echo "Missing value for --static-track (expected lint, lint-standard, lint-offline, or quality-and-sbom)" >&2
        exit 2
      fi
      STATIC_TRACK="$2"
      shift 2
      ;;
    --static-track=*)
      STATIC_TRACK="${1#*=}"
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
    --shard)
      if [[ $# -lt 2 ]]; then
        echo "Missing value for --shard (expected app-standard, app-offline-and-features, backup-standard-debug, backup-standard-release, backup-offline-debug, backup-offline-release, settings-standard, settings-offline, finance-and-design, telephony, or inbox)" >&2
        exit 2
      fi
      UNIT_TEST_SHARD="$2"
      shift 2
      ;;
    --shard=*)
      UNIT_TEST_SHARD="${1#*=}"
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
  # never run R8 concurrently inside the 2560m Gradle daemon heap on 16 GB CI runners.
  run_gradle \
    :app:assembleStandardRelease

  run_gradle \
    :app:assembleOfflineRelease \
    verifyNative16KbAlignment
}

run_build_track_stage() {
  local track="$1"
  case "$track" in
    isolation)
      run_isolation_checks
      ;;
    debug)
      if [[ "$PR_MODE" == "true" ]]; then
        run_gradle \
          :app:assembleStandardDebug \
          :app:assembleOfflineDebug
      else
        run_gradle \
          :app:assembleStandardDebug \
          :app:assembleOfflineDebug \
          :app:assembleOfflineDebugAndroidTest \
          :app:assembleStandardDebugAndroidTest
      fi
      ;;
    standard-release)
      run_gradle \
        :app:assembleStandardRelease \
        verifyStandardNative16KbAlignment
      ;;
    offline-release)
      run_gradle \
        :app:assembleOfflineRelease \
        verifyOfflineNative16KbAlignment
      ;;
    *)
      echo "Invalid --build-track / BUILD_TRACK '$track' (expected isolation, debug, standard-release, or offline-release)" >&2
      exit 2
      ;;
  esac
}

run_build_stage() {
  if [[ -n "$BUILD_TRACK" ]]; then
    run_build_track_stage "$BUILD_TRACK"
    return
  fi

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

run_release_assemble_stage() {
  run_serialized_release_assembly
}

PR_UNIT_TEST_TASKS=(
  testDebugUnitTest
  testStandardDebugUnitTest
  testOfflineDebugUnitTest
  :app:testStandardReleaseUnitTest
  :core:model:test
  :domain:test
)

# Balanced deterministic unit-test shards partitioning all 25 active modules from settings.gradle.kts.
# Heavy modules (:app and :feature:settings split across standard/offline flavor shards,
# :feature:backup split across single-variant flavor/build-type shards, :feature:finance,
# :core:telephony, :feature:inbox) are isolated on distinct runners, and :core:database runs on
# backup-standard-release (off PR-active :feature:backup debug shards); :build-logic:convention:check
# runs only on app-standard.
UNIT_TEST_SHARD_NAMES=(
  app-standard
  app-offline-and-features
  backup-standard-debug
  backup-standard-release
  backup-offline-debug
  backup-offline-release
  settings-standard
  settings-offline
  finance-and-design
  telephony
  inbox
)

UNIT_TEST_SHARD_APP_STANDARD_MODULES=(
  :app
  :core:common
  :core:logging
  :core:model
  :domain
  :core:notifications
)

UNIT_TEST_SHARD_APP_OFFLINE_AND_FEATURES_MODULES=(
  :app
  :feature:blocking
  :feature:offers
)

UNIT_TEST_SHARD_BACKUP_STANDARD_DEBUG_MODULES=(
  :feature:backup
  :feature:reminders
)

UNIT_TEST_SHARD_BACKUP_STANDARD_RELEASE_MODULES=(
  :feature:backup
  :core:database
  :intelligence:extractors
  :intelligence:rules
  :intelligence:scam
)

UNIT_TEST_SHARD_BACKUP_OFFLINE_DEBUG_MODULES=(
  :feature:backup
  :feature:search
)

UNIT_TEST_SHARD_BACKUP_OFFLINE_RELEASE_MODULES=(
  :feature:backup
  :core:security
  :feature:scheduler
)

UNIT_TEST_SHARD_SETTINGS_STANDARD_MODULES=(
  :feature:settings
  :feature:onboarding
)

UNIT_TEST_SHARD_SETTINGS_OFFLINE_MODULES=(
  :feature:settings
  :feature:applock
)

UNIT_TEST_SHARD_FINANCE_AND_DESIGN_MODULES=(
  :feature:finance
  :core:designsystem
  :feature:compose
)

UNIT_TEST_SHARD_TELEPHONY_MODULES=(
  :core:telephony
)

UNIT_TEST_SHARD_INBOX_MODULES=(
  :feature:inbox
)

ROBORAZZI_VERIFY_TASKS=(
  :feature:inbox:verifyRoborazziDebug
  :feature:finance:verifyRoborazziDebug
  :feature:settings:verifyRoborazziStandardDebug
)

run_roborazzi_stage() {
  # Run Roborazzi screenshot verification in a separate Gradle invocation to keep
  # peak JVM heap within the 2560m limit on 16 GB CI runners.
  run_gradle \
    -ProborazziOnly=true \
    "${ROBORAZZI_VERIFY_TASKS[@]}"
}

resolve_shard_unit_test_tasks() {
  local shard="$1"
  local -a modules=()

  case "$shard" in
    app-standard)
      modules=("${UNIT_TEST_SHARD_APP_STANDARD_MODULES[@]}")
      ;;
    app-offline-and-features)
      modules=("${UNIT_TEST_SHARD_APP_OFFLINE_AND_FEATURES_MODULES[@]}")
      ;;
    backup-standard-debug)
      modules=("${UNIT_TEST_SHARD_BACKUP_STANDARD_DEBUG_MODULES[@]}")
      ;;
    backup-standard-release)
      modules=("${UNIT_TEST_SHARD_BACKUP_STANDARD_RELEASE_MODULES[@]}")
      ;;
    backup-offline-debug)
      modules=("${UNIT_TEST_SHARD_BACKUP_OFFLINE_DEBUG_MODULES[@]}")
      ;;
    backup-offline-release)
      modules=("${UNIT_TEST_SHARD_BACKUP_OFFLINE_RELEASE_MODULES[@]}")
      ;;
    settings-standard)
      modules=("${UNIT_TEST_SHARD_SETTINGS_STANDARD_MODULES[@]}")
      ;;
    settings-offline)
      modules=("${UNIT_TEST_SHARD_SETTINGS_OFFLINE_MODULES[@]}")
      ;;
    finance-and-design)
      modules=("${UNIT_TEST_SHARD_FINANCE_AND_DESIGN_MODULES[@]}")
      ;;
    telephony)
      modules=("${UNIT_TEST_SHARD_TELEPHONY_MODULES[@]}")
      ;;
    inbox)
      modules=("${UNIT_TEST_SHARD_INBOX_MODULES[@]}")
      ;;
    *)
      echo "Invalid --shard / UNIT_TEST_SHARD '$shard' (expected one of: ${UNIT_TEST_SHARD_NAMES[*]})" >&2
      exit 2
      ;;
  esac

  SHARD_UNIT_TEST_TASKS=()
  local module
  for module in "${modules[@]}"; do
    if [[ "$module" == ":app" ]]; then
      case "$shard" in
        app-standard)
          SHARD_UNIT_TEST_TASKS+=(
            ":app:testStandardDebugUnitTest"
            ":app:testStandardReleaseUnitTest"
          )
          ;;
        app-offline-and-features)
          if [[ "$PR_MODE" == "true" ]]; then
            SHARD_UNIT_TEST_TASKS+=(":app:testOfflineDebugUnitTest")
          else
            SHARD_UNIT_TEST_TASKS+=(
              ":app:testOfflineDebugUnitTest"
              ":app:testOfflineReleaseUnitTest"
            )
          fi
          ;;
        *)
          echo "Unexpected shard '$shard' for module ':app'" >&2
          exit 2
          ;;
      esac
      continue
    fi

    if [[ "$module" == ":feature:backup" ]]; then
      case "$shard" in
        backup-standard-debug)
          SHARD_UNIT_TEST_TASKS+=(":feature:backup:testStandardDebugUnitTest")
          ;;
        backup-standard-release)
          if [[ "$PR_MODE" != "true" ]]; then
            SHARD_UNIT_TEST_TASKS+=(":feature:backup:testStandardReleaseUnitTest")
          fi
          ;;
        backup-offline-debug)
          SHARD_UNIT_TEST_TASKS+=(":feature:backup:testOfflineDebugUnitTest")
          ;;
        backup-offline-release)
          if [[ "$PR_MODE" != "true" ]]; then
            SHARD_UNIT_TEST_TASKS+=(":feature:backup:testOfflineReleaseUnitTest")
          fi
          ;;
        *)
          echo "Unexpected shard '$shard' for module ':feature:backup'" >&2
          exit 2
          ;;
      esac
      continue
    fi

    if [[ "$module" == ":feature:settings" ]]; then
      case "$shard" in
        settings-standard)
          if [[ "$PR_MODE" == "true" ]]; then
            SHARD_UNIT_TEST_TASKS+=(":feature:settings:testStandardDebugUnitTest")
          else
            SHARD_UNIT_TEST_TASKS+=(
              ":feature:settings:testStandardDebugUnitTest"
              ":feature:settings:testStandardReleaseUnitTest"
            )
          fi
          ;;
        settings-offline)
          if [[ "$PR_MODE" == "true" ]]; then
            SHARD_UNIT_TEST_TASKS+=(":feature:settings:testOfflineDebugUnitTest")
          else
            SHARD_UNIT_TEST_TASKS+=(
              ":feature:settings:testOfflineDebugUnitTest"
              ":feature:settings:testOfflineReleaseUnitTest"
            )
          fi
          ;;
        *)
          echo "Unexpected shard '$shard' for module ':feature:settings'" >&2
          exit 2
          ;;
      esac
      continue
    fi

    if [[ "$PR_MODE" == "true" ]]; then
      case "$module" in
        :core:model|:domain)
          SHARD_UNIT_TEST_TASKS+=("${module}:test")
          ;;
        *)
          SHARD_UNIT_TEST_TASKS+=("${module}:testDebugUnitTest")
          ;;
      esac
    else
      SHARD_UNIT_TEST_TASKS+=("${module}:test")
    fi
  done
}

run_sharded_test_stage() {
  local shard="$1"
  resolve_shard_unit_test_tasks "$shard"

  if [[ "$shard" == "app-standard" ]]; then
    run_gradle \
      :build-logic:convention:check
  fi

  run_gradle \
    "${SHARD_UNIT_TEST_TASKS[@]}"
}

run_test_stage() {
  if [[ -n "$UNIT_TEST_SHARD" ]]; then
    run_sharded_test_stage "$UNIT_TEST_SHARD"
    if [[ "$SKIP_ROBORAZZI" != "true" ]]; then
      run_roborazzi_stage
    fi
    return
  fi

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

run_static_lint_tasks() {
  if [[ "$PR_MODE" == "true" ]]; then
    run_gradle \
      :app:lintStandardRelease
  else
    run_gradle \
      :app:lintStandardRelease \
      :app:lintOfflineRelease
  fi
}

run_static_quality_and_sbom_phases() {
  local -a code_quality_tasks=("$@")
  local -a supply_chain_tasks=(
    :app:licensee
    generateReleaseCycloneDxSbom
  )

  local quality_rc=0
  run_gradle "${code_quality_tasks[@]}" || quality_rc=$?
  if [[ "$quality_rc" -ne 0 ]]; then
    echo "Static code-quality phase failed (exit ${quality_rc}); continuing with supply-chain phase (Licensee + CycloneDX SBOM)." >&2
  fi

  local supply_chain_rc=0
  run_gradle "${supply_chain_tasks[@]}" || supply_chain_rc=$?

  if [[ "$quality_rc" -ne 0 || "$supply_chain_rc" -ne 0 ]]; then
    echo "Static stage failed (code-quality exit=${quality_rc}, supply-chain exit=${supply_chain_rc})." >&2
    if [[ "$quality_rc" -ne 0 ]]; then
      return "$quality_rc"
    fi
    return "$supply_chain_rc"
  fi
}

run_static_track_stage() {
  local track="$1"
  case "$track" in
    lint)
      run_static_lint_tasks
      ;;
    lint-standard)
      run_gradle \
        :app:lintStandardRelease
      ;;
    lint-offline)
      run_gradle \
        :app:lintOfflineRelease
      ;;
    quality-and-sbom)
      run_static_quality_and_sbom_phases \
        detekt \
        verifyDetektBaseline \
        spotlessCheck
      ;;
    *)
      echo "Invalid --static-track / STATIC_TRACK '$track' (expected lint, lint-standard, lint-offline, or quality-and-sbom)" >&2
      exit 2
      ;;
  esac
}

run_static_stage() {
  if [[ -n "$STATIC_TRACK" ]]; then
    run_static_track_stage "$STATIC_TRACK"
    return
  fi

  local -a code_quality_tasks
  if [[ "$PR_MODE" == "true" ]]; then
    code_quality_tasks=(
      :app:lintStandardRelease
      detekt
      verifyDetektBaseline
      spotlessCheck
    )
  else
    code_quality_tasks=(
      :app:lintStandardRelease
      :app:lintOfflineRelease
      detekt
      verifyDetektBaseline
      spotlessCheck
    )
  fi

  run_static_quality_and_sbom_phases "${code_quality_tasks[@]}"
}

case "$STAGE" in
  build)
    run_build_stage
    ;;
  release-build)
    run_release_build_stage
    ;;
  release-assemble)
    run_release_assemble_stage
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
    echo "Invalid --stage '$STAGE' (expected build, release-build, release-assemble, test, roborazzi, static, or all)" >&2
    exit 2
    ;;
esac
