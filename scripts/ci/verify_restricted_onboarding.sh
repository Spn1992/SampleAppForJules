#!/usr/bin/env bash
set -euo pipefail

# Verifies MySMSApp onboarding across both:
#   1) Default developer install (`adb install`) — whitelisted by AOSP PackageManagerShellCommand
#   2) Sideload restricted install (`adb install --package-source 4`) — exercises Android 13+
#      Enhanced Confirmation Mode (`PACKAGE_SOURCE_DOWNLOADED_FILE` = 4)
#
# Usage:
#   ./scripts/ci/verify_restricted_onboarding.sh [--flavor offline|standard] [--mode both|default|sideload] [--app-apk PATH] [--test-apk PATH] [--diagnostics-dir PATH]
#   ./scripts/ci/verify_restricted_onboarding.sh --self-test

SCRIPT_PATH="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/$(basename "${BASH_SOURCE[0]}")"

OFFLINE_APP_APK="app/build/outputs/apk/offline/debug/app-offline-debug.apk"
OFFLINE_TEST_APK="app/build/outputs/apk/androidTest/offline/debug/app-offline-debug-androidTest.apk"
STANDARD_APP_APK="app/build/outputs/apk/standard/debug/app-standard-debug.apk"
STANDARD_TEST_APK="app/build/outputs/apk/androidTest/standard/debug/app-standard-debug-androidTest.apk"

PACKAGE_ID=""
TEST_PACKAGE_ID=""
TEST_RUNNER=""
APP_ASSEMBLE_TASK=""
TEST_ASSEMBLE_TASK=""
TEST_CLASS="com.mysmsapp.privatesms.RestrictedSettingsInstrumentationTest"

FLAVOR=""
RESOLVED_FLAVOR=""
MODE="both"
APP_APK=""
TEST_APK=""
DIAGNOSTICS_DIR=""
SELF_TEST=false
ADB_WAIT_TIMEOUT_SECONDS="${ADB_WAIT_TIMEOUT_SECONDS:-180}"
INSTRUMENT_TIMEOUT_SECONDS="${INSTRUMENT_TIMEOUT_SECONDS:-300}"
LOGCAT_TIMEOUT_SECONDS="${LOGCAT_TIMEOUT_SECONDS:-15}"
DIALOG_CLEANUP_TIMEOUT_SECONDS="${DIALOG_CLEANUP_TIMEOUT_SECONDS:-15}"
FLOW_DIAGNOSTICS_CAPTURED=false

usage() {
  cat <<'EOF'
Usage:
  ./scripts/ci/verify_restricted_onboarding.sh [--flavor offline|standard] [--mode both|default|sideload] [--app-apk PATH] [--test-apk PATH] [--diagnostics-dir PATH]
  ./scripts/ci/verify_restricted_onboarding.sh --self-test

Options:
  --flavor offline|standard  Explicitly select the debug flavor and package ID:
                               offline  -> com.mysmsapp.privatesms.offline.debug
                               standard -> com.mysmsapp.privatesms.debug
                             When omitted, defaults to offline and falls back to
                             standard if only standardDebug APKs are present.
  --mode both|default|sideload
                             Install modes to verify (default: both).
  --app-apk PATH             Override path to the app debug APK.
  --test-apk PATH            Override path to the androidTest debug APK.
  --diagnostics-dir PATH     Directory to save instrumentation logs and adb logcat dumps.
  --self-test                Run mocked adb verification tests without an emulator.
  -h, --help                 Show this help message.
EOF
}

resolve_flavor_coordinates() {
  local flavor="$1"
  case "$flavor" in
    offline)
      PACKAGE_ID="com.mysmsapp.privatesms.offline.debug"
      APP_ASSEMBLE_TASK=":app:assembleOfflineDebug"
      TEST_ASSEMBLE_TASK=":app:assembleOfflineDebugAndroidTest"
      ;;
    standard)
      PACKAGE_ID="com.mysmsapp.privatesms.debug"
      APP_ASSEMBLE_TASK=":app:assembleStandardDebug"
      TEST_ASSEMBLE_TASK=":app:assembleStandardDebugAndroidTest"
      ;;
    *)
      echo "Invalid --flavor '${flavor}' (expected offline or standard)" >&2
      exit 2
      ;;
  esac
  RESOLVED_FLAVOR="$flavor"
  TEST_PACKAGE_ID="${PACKAGE_ID}.test"
  TEST_RUNNER="${TEST_PACKAGE_ID}/androidx.test.runner.AndroidJUnitRunner"
}

infer_flavor_from_path() {
  local apk_path="$1"
  case "$apk_path" in
    *standard/debug*|*app-standard-debug*)
      echo "standard"
      ;;
    *offline/debug*|*app-offline-debug*)
      echo "offline"
      ;;
    *)
      echo ""
      ;;
  esac
}

run_with_timeout() {
  local timeout_seconds="$1"
  local description="$2"
  shift 2

  local timeout_bin=""
  if command -v timeout >/dev/null 2>&1; then
    timeout_bin="timeout"
  elif command -v gtimeout >/dev/null 2>&1; then
    timeout_bin="gtimeout"
  fi

  local status=0
  if [[ -n "$timeout_bin" ]]; then
    "$timeout_bin" "$timeout_seconds" "$@" || status=$?
  else
    echo "Warning: neither 'timeout' nor 'gtimeout' found on PATH; running ${description} without timeout." >&2
    "$@" || status=$?
  fi

  if [[ "$status" -eq 124 ]]; then
    echo "ERROR: Timed out after ${timeout_seconds}s while running ${description} ($*)." >&2
  fi
  return "$status"
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --mode)
      if [[ $# -lt 2 ]]; then
        echo "Missing value for --mode (expected default, sideload, or both)" >&2
        exit 2
      fi
      MODE="$2"
      shift 2
      ;;
    --mode=*)
      MODE="${1#*=}"
      shift
      ;;
    --flavor)
      if [[ $# -lt 2 ]]; then
        echo "Missing value for --flavor (expected offline or standard)" >&2
        exit 2
      fi
      FLAVOR="$2"
      shift 2
      ;;
    --flavor=*)
      FLAVOR="${1#*=}"
      shift
      ;;
    --app-apk)
      if [[ $# -lt 2 ]]; then
        echo "Missing value for --app-apk" >&2
        exit 2
      fi
      APP_APK="$2"
      shift 2
      ;;
    --app-apk=*)
      APP_APK="${1#*=}"
      shift
      ;;
    --test-apk)
      if [[ $# -lt 2 ]]; then
        echo "Missing value for --test-apk" >&2
        exit 2
      fi
      TEST_APK="$2"
      shift 2
      ;;
    --test-apk=*)
      TEST_APK="${1#*=}"
      shift
      ;;
    --diagnostics-dir)
      if [[ $# -lt 2 ]]; then
        echo "Missing value for --diagnostics-dir" >&2
        exit 2
      fi
      DIAGNOSTICS_DIR="$2"
      shift 2
      ;;
    --diagnostics-dir=*)
      DIAGNOSTICS_DIR="${1#*=}"
      shift
      ;;
    --self-test)
      SELF_TEST=true
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "Unknown argument: $1" >&2
      exit 2
      ;;
  esac
done

run_self_test() {
  local tmp_dir
  tmp_dir="$(mktemp -d)"
  trap 'rm -rf "$tmp_dir"' RETURN

  local offline_log="${tmp_dir}/adb_offline.log"
  local fake_offline_app="${tmp_dir}/app-offline-debug.apk"
  local fake_offline_test="${tmp_dir}/app-offline-debug-androidTest.apk"
  touch "$fake_offline_app" "$fake_offline_test"

  mkdir -p "${tmp_dir}/bin"
  cat > "${tmp_dir}/bin/adb" <<EOF
#!/usr/bin/env bash
echo "\$*" >> "${offline_log}"
if [[ "\$*" == "shell getprop ro.build.version.sdk" ]]; then
  echo "35"
elif [[ "\$*" == *"am instrument"* ]]; then
  echo "OK (1 test)"
fi
exit 0
EOF
  chmod +x "${tmp_dir}/bin/adb"

  # 1. Verify offlineDebug package ID, runner, plain install, and API 35 --package-source 4
  PATH="${tmp_dir}/bin:${PATH}" "$SCRIPT_PATH" --flavor offline --mode both --app-apk "$fake_offline_app" --test-apk "$fake_offline_test"

  grep -Fq "uninstall com.mysmsapp.privatesms.offline.debug" "$offline_log"
  grep -Fq "uninstall com.mysmsapp.privatesms.offline.debug.test" "$offline_log"
  grep -Fq "install -r ${fake_offline_app}" "$offline_log"
  grep -Fq "installMode default_adb" "$offline_log"
  grep -Fq "install --package-source 4 ${fake_offline_app}" "$offline_log"
  grep -Fq "installMode sideload_restricted" "$offline_log"
  grep -Fq "packageSourceFlagSupported true" "$offline_log"
  grep -Fq "com.mysmsapp.privatesms.offline.debug.test/androidx.test.runner.AndroidJUnitRunner" "$offline_log"
  local offline_close_dialogs_count
  offline_close_dialogs_count="$(grep -Fc "shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS" "$offline_log")"
  if [[ "$offline_close_dialogs_count" -lt 2 ]]; then
    echo "Expected CLOSE_SYSTEM_DIALOGS broadcast before both flows, got ${offline_close_dialogs_count}" >&2
    return 1
  fi

  # 2. Verify explicit --flavor standard resolves com.mysmsapp.privatesms.debug
  local standard_log="${tmp_dir}/adb_standard.log"
  local fake_standard_app="${tmp_dir}/app-standard-debug.apk"
  local fake_standard_test="${tmp_dir}/app-standard-debug-androidTest.apk"
  touch "$fake_standard_app" "$fake_standard_test"

  cat > "${tmp_dir}/bin/adb" <<EOF
#!/usr/bin/env bash
echo "\$*" >> "${standard_log}"
if [[ "\$*" == "shell getprop ro.build.version.sdk" ]]; then
  echo "35"
elif [[ "\$*" == *"am instrument"* ]]; then
  echo "OK (1 test)"
fi
exit 0
EOF
  chmod +x "${tmp_dir}/bin/adb"

  PATH="${tmp_dir}/bin:${PATH}" "$SCRIPT_PATH" --flavor standard --mode both --app-apk "$fake_standard_app" --test-apk "$fake_standard_test"

  grep -Fq "uninstall com.mysmsapp.privatesms.debug" "$standard_log"
  grep -Fq "uninstall com.mysmsapp.privatesms.debug.test" "$standard_log"
  grep -Fq "install -r ${fake_standard_app}" "$standard_log"
  grep -Fq "install --package-source 4 ${fake_standard_app}" "$standard_log"
  grep -Fq "com.mysmsapp.privatesms.debug.test/androidx.test.runner.AndroidJUnitRunner" "$standard_log"
  if grep -Fq "com.mysmsapp.privatesms.offline.debug" "$standard_log"; then
    echo "Unexpected offline package ID found during standard flavor self-test" >&2
    return 1
  fi

  # 3. Verify auto-fallback to standardDebug when only standardDebug APKs exist in workspace
  local fallback_ws="${tmp_dir}/standard-workspace"
  local fallback_ws_log="${tmp_dir}/adb_standard_autofallback.log"
  mkdir -p "${fallback_ws}/app/build/outputs/apk/standard/debug" \
           "${fallback_ws}/app/build/outputs/apk/androidTest/standard/debug"
  touch "${fallback_ws}/${STANDARD_APP_APK}" "${fallback_ws}/${STANDARD_TEST_APK}"

  cat > "${tmp_dir}/bin/adb" <<EOF
#!/usr/bin/env bash
echo "\$*" >> "${fallback_ws_log}"
if [[ "\$*" == "shell getprop ro.build.version.sdk" ]]; then
  echo "35"
elif [[ "\$*" == *"am instrument"* ]]; then
  echo "OK (1 test)"
fi
exit 0
EOF
  chmod +x "${tmp_dir}/bin/adb"

  (cd "$fallback_ws" && PATH="${tmp_dir}/bin:${PATH}" "$SCRIPT_PATH" --mode both)

  grep -Fq "uninstall com.mysmsapp.privatesms.debug" "$fallback_ws_log"
  grep -Fq "install -r ${STANDARD_APP_APK}" "$fallback_ws_log"
  grep -Fq "install --package-source 4 ${STANDARD_APP_APK}" "$fallback_ws_log"
  grep -Fq "com.mysmsapp.privatesms.debug.test/androidx.test.runner.AndroidJUnitRunner" "$fallback_ws_log"
  if grep -Fq "com.mysmsapp.privatesms.offline.debug" "$fallback_ws_log"; then
    echo "Unexpected offline package ID found during standardDebug auto-fallback self-test" >&2
    return 1
  fi

  # 4. Verify missing-APK error messages align with the selected flavor
  local empty_ws="${tmp_dir}/empty-workspace"
  mkdir -p "$empty_ws"
  local missing_offline_err="${tmp_dir}/missing_offline.err"
  local missing_standard_err="${tmp_dir}/missing_standard.err"

  if (cd "$empty_ws" && "$SCRIPT_PATH" --flavor offline --mode default >/dev/null 2>"$missing_offline_err"); then
    echo "Expected failure when offlineDebug APK is missing" >&2
    return 1
  fi
  grep -Fq "./gradlew :app:assembleOfflineDebug" "$missing_offline_err"

  if (cd "$empty_ws" && "$SCRIPT_PATH" --flavor standard --mode default >/dev/null 2>"$missing_standard_err"); then
    echo "Expected failure when standardDebug APK is missing" >&2
    return 1
  fi
  grep -Fq "./gradlew :app:assembleStandardDebug" "$missing_standard_err"

  # 5. Verify API 33/34 fallback where AOSP pm install predates --package-source (offline + standard)
  local fallback_offline_log="${tmp_dir}/adb_fallback_offline.log"
  cat > "${tmp_dir}/bin/adb" <<EOF
#!/usr/bin/env bash
echo "\$*" >> "${fallback_offline_log}"
if [[ "\$*" == "shell getprop ro.build.version.sdk" ]]; then
  echo "34"
elif [[ "\$*" == *"--package-source"* ]]; then
  echo "Error: Unknown option: --package-source" >&2
  exit 1
elif [[ "\$*" == *"am instrument"* ]]; then
  echo "OK (1 test)"
fi
exit 0
EOF
  chmod +x "${tmp_dir}/bin/adb"

  PATH="${tmp_dir}/bin:${PATH}" "$SCRIPT_PATH" --flavor offline --mode sideload --app-apk "$fake_offline_app" --test-apk "$fake_offline_test"
  grep -Fq "appops set com.mysmsapp.privatesms.offline.debug ACCESS_RESTRICTED_SETTINGS deny" "$fallback_offline_log"
  grep -Fq "packageSourceFlagSupported false" "$fallback_offline_log"

  local fallback_standard_log="${tmp_dir}/adb_fallback_standard.log"
  cat > "${tmp_dir}/bin/adb" <<EOF
#!/usr/bin/env bash
echo "\$*" >> "${fallback_standard_log}"
if [[ "\$*" == "shell getprop ro.build.version.sdk" ]]; then
  echo "33"
elif [[ "\$*" == *"--package-source"* ]]; then
  echo "Error: Unknown option: --package-source" >&2
  exit 1
elif [[ "\$*" == *"am instrument"* ]]; then
  echo "OK (1 test)"
fi
exit 0
EOF
  chmod +x "${tmp_dir}/bin/adb"

  PATH="${tmp_dir}/bin:${PATH}" "$SCRIPT_PATH" --flavor standard --mode sideload --app-apk "$fake_standard_app" --test-apk "$fake_standard_test"
  grep -Fq "appops set com.mysmsapp.privatesms.debug ACCESS_RESTRICTED_SETTINGS deny" "$fallback_standard_log"
  grep -Fq "packageSourceFlagSupported false" "$fallback_standard_log"

  # 6. Verify timeout guardrails fail fast with exit 124 when adb hangs
  if command -v timeout >/dev/null 2>&1 || command -v gtimeout >/dev/null 2>&1; then
    local wait_err="${tmp_dir}/adb_wait_timeout.err"
    cat > "${tmp_dir}/bin/adb" <<EOF
#!/usr/bin/env bash
if [[ "\$*" == "wait-for-device" ]]; then
  sleep 5
fi
exit 0
EOF
    chmod +x "${tmp_dir}/bin/adb"

    local wait_status=0
    ADB_WAIT_TIMEOUT_SECONDS=1 PATH="${tmp_dir}/bin:${PATH}" "$SCRIPT_PATH" --flavor offline --mode default --app-apk "$fake_offline_app" --test-apk "$fake_offline_test" >/dev/null 2>"$wait_err" || wait_status=$?
    if [[ "$wait_status" -ne 124 ]]; then
      echo "Expected exit code 124 for hung adb wait-for-device, got ${wait_status}" >&2
      return 1
    fi
    grep -Fq "Timed out after 1s while running adb wait-for-device" "$wait_err"

    local instrument_err="${tmp_dir}/adb_instrument_timeout.err"
    cat > "${tmp_dir}/bin/adb" <<EOF
#!/usr/bin/env bash
if [[ "\$*" == "shell getprop ro.build.version.sdk" ]]; then
  echo "35"
elif [[ "\$*" == *"am instrument"* ]]; then
  sleep 5
fi
exit 0
EOF
    chmod +x "${tmp_dir}/bin/adb"

    local instrument_status=0
    INSTRUMENT_TIMEOUT_SECONDS=1 PATH="${tmp_dir}/bin:${PATH}" "$SCRIPT_PATH" --flavor offline --mode default --app-apk "$fake_offline_app" --test-apk "$fake_offline_test" >/dev/null 2>"$instrument_err" || instrument_status=$?
    if [[ "$instrument_status" -ne 124 ]]; then
      echo "Expected exit code 124 for hung adb shell am instrument, got ${instrument_status}" >&2
      return 1
    fi
    grep -Fq "Timed out after 1s while running adb shell am instrument (default_adb)" "$instrument_err"

    # 7. Verify timeout with partial output prints/saves output and captures logcat
    local timeout_diag_dir="${tmp_dir}/diag-timeout"
    local timeout_stdout="${tmp_dir}/adb_instrument_timeout_partial.out"
    local timeout_stderr="${tmp_dir}/adb_instrument_timeout_partial.err"
    cat > "${tmp_dir}/bin/adb" <<EOF
#!/usr/bin/env bash
if [[ "\$*" == "shell getprop ro.build.version.sdk" ]]; then
  echo "35"
elif [[ "\$*" == "logcat -d" ]]; then
  echo "LOGCAT_TIMEOUT_LINE"
elif [[ "\$*" == *"am instrument"* ]]; then
  echo "PARTIAL_TIMEOUT_INSTRUMENT_OUTPUT"
  sleep 5
fi
exit 0
EOF
    chmod +x "${tmp_dir}/bin/adb"

    local partial_timeout_status=0
    INSTRUMENT_TIMEOUT_SECONDS=1 PATH="${tmp_dir}/bin:${PATH}" "$SCRIPT_PATH" \
      --flavor offline --mode default \
      --app-apk "$fake_offline_app" --test-apk "$fake_offline_test" \
      --diagnostics-dir "$timeout_diag_dir" \
      >"$timeout_stdout" 2>"$timeout_stderr" || partial_timeout_status=$?
    if [[ "$partial_timeout_status" -ne 124 ]]; then
      echo "Expected exit code 124 for timeout with partial output, got ${partial_timeout_status}" >&2
      return 1
    fi
    grep -Fq "PARTIAL_TIMEOUT_INSTRUMENT_OUTPUT" "$timeout_stdout"
    grep -Fq "PARTIAL_TIMEOUT_INSTRUMENT_OUTPUT" "${timeout_diag_dir}/default_adb-instrument.log"
    grep -Fq "LOGCAT_TIMEOUT_LINE" "${timeout_diag_dir}/default_adb-logcat.txt"
  fi

  # 8. Verify non-zero am instrument exit prints/saves partial output, captures logcat, and preserves exit code
  local fail_diag_dir="${tmp_dir}/diag-fail"
  local fail_stdout="${tmp_dir}/adb_instrument_fail.out"
  cat > "${tmp_dir}/bin/adb" <<EOF
#!/usr/bin/env bash
if [[ "\$*" == "shell getprop ro.build.version.sdk" ]]; then
  echo "35"
elif [[ "\$*" == "logcat -d" ]]; then
  echo "LOGCAT_FAILURE_LINE"
elif [[ "\$*" == *"am instrument"* ]]; then
  echo "PARTIAL_FAILURE_INSTRUMENT_OUTPUT"
  exit 42
fi
exit 0
EOF
  chmod +x "${tmp_dir}/bin/adb"

  local fail_status=0
  PATH="${tmp_dir}/bin:${PATH}" "$SCRIPT_PATH" \
    --flavor offline --mode default \
    --app-apk "$fake_offline_app" --test-apk "$fake_offline_test" \
    --diagnostics-dir "$fail_diag_dir" \
    >"$fail_stdout" 2>/dev/null || fail_status=$?
  if [[ "$fail_status" -ne 42 ]]; then
    echo "Expected exit code 42 for failing am instrument, got ${fail_status}" >&2
    return 1
  fi
  grep -Fq "PARTIAL_FAILURE_INSTRUMENT_OUTPUT" "$fail_stdout"
  grep -Fq "PARTIAL_FAILURE_INSTRUMENT_OUTPUT" "${fail_diag_dir}/default_adb-instrument.log"
  grep -Fq "LOGCAT_FAILURE_LINE" "${fail_diag_dir}/default_adb-logcat.txt"

  # 9. Verify failing adb logcat never masks original instrumentation exit code
  local bad_logcat_diag_dir="${tmp_dir}/diag-bad-logcat"
  cat > "${tmp_dir}/bin/adb" <<EOF
#!/usr/bin/env bash
if [[ "\$*" == "shell getprop ro.build.version.sdk" ]]; then
  echo "35"
elif [[ "\$*" == "logcat -c" || "\$*" == "logcat -d" ]]; then
  echo "logcat offline error" >&2
  exit 99
elif [[ "\$*" == *"am instrument"* ]]; then
  echo "INSTRUMENT_FAILED_WITH_OFFLINE_LOGCAT"
  exit 17
fi
exit 0
EOF
  chmod +x "${tmp_dir}/bin/adb"

  local bad_logcat_status=0
  PATH="${tmp_dir}/bin:${PATH}" "$SCRIPT_PATH" \
    --flavor offline --mode default \
    --app-apk "$fake_offline_app" --test-apk "$fake_offline_test" \
    --diagnostics-dir "$bad_logcat_diag_dir" \
    >/dev/null 2>&1 || bad_logcat_status=$?
  if [[ "$bad_logcat_status" -ne 17 ]]; then
    echo "Expected original exit code 17 when adb logcat fails, got ${bad_logcat_status}" >&2
    return 1
  fi
  grep -Fq "INSTRUMENT_FAILED_WITH_OFFLINE_LOGCAT" "${bad_logcat_diag_dir}/default_adb-instrument.log"

  # 10. Verify failing CLOSE_SYSTEM_DIALOGS cleanup runs and never masks instrumentation exit code
  local bad_cleanup_log="${tmp_dir}/adb_bad_cleanup.log"
  cat > "${tmp_dir}/bin/adb" <<EOF
#!/usr/bin/env bash
echo "\$*" >> "${bad_cleanup_log}"
if [[ "\$*" == "shell getprop ro.build.version.sdk" ]]; then
  echo "35"
elif [[ "\$*" == "shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS" ]]; then
  echo "SecurityException: Permission Denial: broadcasting CLOSE_SYSTEM_DIALOGS" >&2
  exit 88
elif [[ "\$*" == *"am instrument"* ]]; then
  echo "INSTRUMENT_FAILED_AFTER_CLEANUP_ERROR"
  exit 23
fi
exit 0
EOF
  chmod +x "${tmp_dir}/bin/adb"

  local bad_cleanup_status=0
  PATH="${tmp_dir}/bin:${PATH}" "$SCRIPT_PATH" \
    --flavor offline --mode sideload \
    --app-apk "$fake_offline_app" --test-apk "$fake_offline_test" \
    >/dev/null 2>&1 || bad_cleanup_status=$?
  if [[ "$bad_cleanup_status" -ne 23 ]]; then
    echo "Expected original exit code 23 when CLOSE_SYSTEM_DIALOGS fails, got ${bad_cleanup_status}" >&2
    return 1
  fi
  grep -Fq "shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS" "$bad_cleanup_log"

  echo "Self-test passed: verified offlineDebug & standardDebug flavor resolution (including auto-fallback), plain 'adb install', API 35+ 'adb install --package-source 4', API 33-34 appops fallback, pre-launch system dialog cleanup, adb timeout guardrails, partial output capture, and diagnostics/logcat collection."
}

if [[ "$SELF_TEST" == "true" ]]; then
  run_self_test
  exit 0
fi

if [[ -n "$FLAVOR" ]]; then
  resolve_flavor_coordinates "$FLAVOR"
else
  inferred_flavor=""
  if [[ -n "$APP_APK" ]]; then
    inferred_flavor="$(infer_flavor_from_path "$APP_APK")"
  fi
  if [[ -z "$inferred_flavor" && -n "$TEST_APK" ]]; then
    inferred_flavor="$(infer_flavor_from_path "$TEST_APK")"
  fi

  if [[ -n "$inferred_flavor" ]]; then
    resolve_flavor_coordinates "$inferred_flavor"
  elif [[ -z "$APP_APK" && -z "$TEST_APK" && ! -f "$OFFLINE_APP_APK" && ( -f "$STANDARD_APP_APK" || ( ! -f "$OFFLINE_TEST_APK" && -f "$STANDARD_TEST_APK" ) ) ]]; then
    resolve_flavor_coordinates "standard"
  else
    resolve_flavor_coordinates "offline"
  fi
fi

if [[ -z "$APP_APK" ]]; then
  if [[ "$RESOLVED_FLAVOR" == "standard" ]]; then
    APP_APK="$STANDARD_APP_APK"
  else
    APP_APK="$OFFLINE_APP_APK"
  fi
fi

if [[ -z "$TEST_APK" ]]; then
  if [[ "$RESOLVED_FLAVOR" == "standard" ]]; then
    TEST_APK="$STANDARD_TEST_APK"
  else
    TEST_APK="$OFFLINE_TEST_APK"
  fi
fi

if [[ ! -f "$APP_APK" ]]; then
  echo "Missing ${RESOLVED_FLAVOR} app APK at $APP_APK. Run ./gradlew ${APP_ASSEMBLE_TASK} first." >&2
  exit 1
fi

if [[ ! -f "$TEST_APK" ]]; then
  echo "Missing ${RESOLVED_FLAVOR} androidTest APK at $TEST_APK. Run ./gradlew ${TEST_ASSEMBLE_TASK} first." >&2
  exit 1
fi

clear_logcat() {
  run_with_timeout "$LOGCAT_TIMEOUT_SECONDS" "adb logcat -c" adb logcat -c >/dev/null 2>&1 || true
}

dismiss_system_dialogs() {
  run_with_timeout "$DIALOG_CLEANUP_TIMEOUT_SECONDS" "adb shell am broadcast CLOSE_SYSTEM_DIALOGS" \
    adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null 2>&1 || true
}

dump_logcat() {
  local mode_label="$1"
  if [[ -z "$DIAGNOSTICS_DIR" ]]; then
    return 0
  fi
  mkdir -p "$DIAGNOSTICS_DIR"
  run_with_timeout "$LOGCAT_TIMEOUT_SECONDS" "adb logcat -d (${mode_label})" \
    adb logcat -d > "${DIAGNOSTICS_DIR}/${mode_label}-logcat.txt" 2>&1 || true
}

handle_failure_exit() {
  local exit_code=$?
  if [[ "$exit_code" -ne 0 && "$FLOW_DIAGNOSTICS_CAPTURED" != "true" ]]; then
    dump_logcat "early_failure"
  fi
}

run_with_timeout "$ADB_WAIT_TIMEOUT_SECONDS" "adb wait-for-device" adb wait-for-device
trap handle_failure_exit EXIT
DEVICE_SDK="$(adb shell getprop ro.build.version.sdk | tr -d '\r\n')"
echo "Connected Android device SDK: ${DEVICE_SDK}"

run_default_adb_flow() {
  echo "=== [1/2] Testing standard developer install (plain adb install) ==="
  FLOW_DIAGNOSTICS_CAPTURED=false
  clear_logcat
  adb uninstall "$PACKAGE_ID" >/dev/null 2>&1 || true
  adb uninstall "$TEST_PACKAGE_ID" >/dev/null 2>&1 || true

  adb install -r "$APP_APK"
  adb install -r "$TEST_APK"
  dismiss_system_dialogs

  local output=""
  local status=0
  output="$(run_with_timeout "$INSTRUMENT_TIMEOUT_SECONDS" "adb shell am instrument (default_adb)" \
    adb shell am instrument -w \
    -e class "$TEST_CLASS" \
    -e installMode default_adb \
    "$TEST_RUNNER")" || status=$?
  if [[ -n "$output" ]]; then
    printf '%s\n' "$output"
  fi
  if [[ -n "$DIAGNOSTICS_DIR" ]]; then
    mkdir -p "$DIAGNOSTICS_DIR"
    printf '%s\n' "$output" > "${DIAGNOSTICS_DIR}/default_adb-instrument.log"
  fi
  if [[ "$status" -ne 0 ]]; then
    dump_logcat "default_adb"
    FLOW_DIAGNOSTICS_CAPTURED=true
    echo "Instrumentation exited with status ${status} for default_adb install mode" >&2
    exit "$status"
  fi
  if [[ "$output" != *"OK ("* ]]; then
    dump_logcat "default_adb"
    FLOW_DIAGNOSTICS_CAPTURED=true
    echo "Instrumentation failed for default_adb install mode" >&2
    exit 1
  fi
}

run_sideload_restricted_flow() {
  echo "=== [2/2] Testing sideloaded restricted settings flow (adb install --package-source 4) ==="
  FLOW_DIAGNOSTICS_CAPTURED=false
  clear_logcat
  adb uninstall "$PACKAGE_ID" >/dev/null 2>&1 || true
  adb uninstall "$TEST_PACKAGE_ID" >/dev/null 2>&1 || true

  local package_source_flag_supported="false"
  if [[ "$DEVICE_SDK" -ge 35 ]]; then
    # AOSP PackageManagerShellCommand added --package-source in Android 15 (API 35)
    adb install --package-source 4 "$APP_APK"
    package_source_flag_supported="true"
  elif [[ "$DEVICE_SDK" -ge 33 ]]; then
    if adb install --package-source 4 "$APP_APK" 2>/dev/null; then
      package_source_flag_supported="true"
    else
      echo "Note: API ${DEVICE_SDK} pm install lacks --package-source; installing APK and guarding ACCESS_RESTRICTED_SETTINGS via appops."
      adb install -r "$APP_APK"
      adb shell appops set "$PACKAGE_ID" ACCESS_RESTRICTED_SETTINGS deny || true
    fi
  else
    adb install -r "$APP_APK"
  fi
  adb install -r "$TEST_APK"
  dismiss_system_dialogs

  local output=""
  local status=0
  output="$(run_with_timeout "$INSTRUMENT_TIMEOUT_SECONDS" "adb shell am instrument (sideload_restricted)" \
    adb shell am instrument -w \
    -e class "$TEST_CLASS" \
    -e installMode sideload_restricted \
    -e packageSourceFlagSupported "$package_source_flag_supported" \
    "$TEST_RUNNER")" || status=$?
  if [[ -n "$output" ]]; then
    printf '%s\n' "$output"
  fi
  if [[ -n "$DIAGNOSTICS_DIR" ]]; then
    mkdir -p "$DIAGNOSTICS_DIR"
    printf '%s\n' "$output" > "${DIAGNOSTICS_DIR}/sideload_restricted-instrument.log"
  fi
  if [[ "$status" -ne 0 ]]; then
    dump_logcat "sideload_restricted"
    FLOW_DIAGNOSTICS_CAPTURED=true
    echo "Instrumentation exited with status ${status} for sideload_restricted install mode" >&2
    exit "$status"
  fi
  if [[ "$output" != *"OK ("* ]]; then
    dump_logcat "sideload_restricted"
    FLOW_DIAGNOSTICS_CAPTURED=true
    echo "Instrumentation failed for sideload_restricted install mode" >&2
    exit 1
  fi
}

case "$MODE" in
  default)
    run_default_adb_flow
    ;;
  sideload)
    run_sideload_restricted_flow
    ;;
  both)
    run_default_adb_flow
    run_sideload_restricted_flow
    ;;
  *)
    echo "Invalid --mode '$MODE' (expected default, sideload, or both)" >&2
    exit 2
    ;;
esac

echo "All requested onboarding install-source checks succeeded."
