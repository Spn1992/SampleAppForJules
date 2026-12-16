#!/usr/bin/env bash
set -euo pipefail

# Verifies MySMSApp onboarding across both:
#   1) Default developer install (`adb install`) — whitelisted by AOSP PackageManagerShellCommand
#   2) Sideload restricted install (`adb install --package-source 4`) — exercises Android 13+
#      Enhanced Confirmation Mode (`PACKAGE_SOURCE_DOWNLOADED_FILE` = 4)
#
# Usage:
#   ./scripts/ci/verify_restricted_onboarding.sh [--mode both|default|sideload] [--app-apk PATH] [--test-apk PATH]
#   ./scripts/ci/verify_restricted_onboarding.sh --self-test

PACKAGE_ID="com.mysmsapp.privatesms.offline.debug"
TEST_PACKAGE_ID="${PACKAGE_ID}.test"
TEST_RUNNER="${TEST_PACKAGE_ID}/androidx.test.runner.AndroidJUnitRunner"
TEST_CLASS="com.mysmsapp.privatesms.RestrictedSettingsInstrumentationTest"

MODE="both"
APP_APK="app/build/outputs/apk/offline/debug/app-offline-debug.apk"
TEST_APK="app/build/outputs/apk/androidTest/offline/debug/app-offline-debug-androidTest.apk"
SELF_TEST=false
ADB_WAIT_TIMEOUT_SECONDS="${ADB_WAIT_TIMEOUT_SECONDS:-180}"
INSTRUMENT_TIMEOUT_SECONDS="${INSTRUMENT_TIMEOUT_SECONDS:-300}"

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
      MODE="$2"
      shift 2
      ;;
    --app-apk)
      APP_APK="$2"
      shift 2
      ;;
    --test-apk)
      TEST_APK="$2"
      shift 2
      ;;
    --self-test)
      SELF_TEST=true
      shift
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

  local log_file="${tmp_dir}/adb_calls.log"
  local fake_app="${tmp_dir}/app-debug.apk"
  local fake_test="${tmp_dir}/app-debug-androidTest.apk"
  touch "$fake_app" "$fake_test"

  mkdir -p "${tmp_dir}/bin"
  cat > "${tmp_dir}/bin/adb" <<EOF
#!/usr/bin/env bash
echo "\$*" >> "${log_file}"
if [[ "\$*" == "shell getprop ro.build.version.sdk" ]]; then
  echo "35"
elif [[ "\$*" == *"am instrument"* ]]; then
  echo "OK (1 test)"
fi
exit 0
EOF
  chmod +x "${tmp_dir}/bin/adb"

  PATH="${tmp_dir}/bin:${PATH}" "$0" --mode both --app-apk "$fake_app" --test-apk "$fake_test"

  grep -Fq "install -r ${fake_app}" "$log_file"
  grep -Fq "installMode default_adb" "$log_file"
  grep -Fq "install --package-source 4 ${fake_app}" "$log_file"
  grep -Fq "installMode sideload_restricted" "$log_file"
  grep -Fq "packageSourceFlagSupported true" "$log_file"

  # Also verify API 33/34 fallback where AOSP pm install predates --package-source
  local fallback_log="${tmp_dir}/adb_fallback.log"
  cat > "${tmp_dir}/bin/adb" <<EOF
#!/usr/bin/env bash
echo "\$*" >> "${fallback_log}"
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

  PATH="${tmp_dir}/bin:${PATH}" "$0" --mode sideload --app-apk "$fake_app" --test-apk "$fake_test"
  grep -Fq "appops set ${PACKAGE_ID} ACCESS_RESTRICTED_SETTINGS deny" "$fallback_log"
  grep -Fq "packageSourceFlagSupported false" "$fallback_log"

  # Verify timeout guardrails fail fast with exit 124 when adb hangs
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
    ADB_WAIT_TIMEOUT_SECONDS=1 PATH="${tmp_dir}/bin:${PATH}" "$0" --mode default --app-apk "$fake_app" --test-apk "$fake_test" >/dev/null 2>"$wait_err" || wait_status=$?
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
    INSTRUMENT_TIMEOUT_SECONDS=1 PATH="${tmp_dir}/bin:${PATH}" "$0" --mode default --app-apk "$fake_app" --test-apk "$fake_test" >/dev/null 2>"$instrument_err" || instrument_status=$?
    if [[ "$instrument_status" -ne 124 ]]; then
      echo "Expected exit code 124 for hung adb shell am instrument, got ${instrument_status}" >&2
      return 1
    fi
    grep -Fq "Timed out after 1s while running adb shell am instrument (default_adb)" "$instrument_err"
  fi

  echo "Self-test passed: verified plain 'adb install', API 35+ 'adb install --package-source 4', API 33-34 appops fallback, and adb timeout guardrails."
}

if [[ "$SELF_TEST" == "true" ]]; then
  run_self_test
  exit 0
fi

if [[ ! -f "$APP_APK" && -f "app/build/outputs/apk/standard/debug/app-standard-debug.apk" ]]; then
  APP_APK="app/build/outputs/apk/standard/debug/app-standard-debug.apk"
fi

if [[ ! -f "$TEST_APK" && -f "app/build/outputs/apk/androidTest/standard/debug/app-standard-debug-androidTest.apk" ]]; then
  TEST_APK="app/build/outputs/apk/androidTest/standard/debug/app-standard-debug-androidTest.apk"
fi

if [[ ! -f "$APP_APK" ]]; then
  echo "Missing app APK at $APP_APK. Run ./gradlew :app:assembleStandardDebug first." >&2
  exit 1
fi

if [[ ! -f "$TEST_APK" ]]; then
  echo "Missing androidTest APK at $TEST_APK. Run ./gradlew :app:assembleStandardDebugAndroidTest first." >&2
  exit 1
fi

run_with_timeout "$ADB_WAIT_TIMEOUT_SECONDS" "adb wait-for-device" adb wait-for-device
DEVICE_SDK="$(adb shell getprop ro.build.version.sdk | tr -d '\r\n')"
echo "Connected Android device SDK: ${DEVICE_SDK}"

run_default_adb_flow() {
  echo "=== [1/2] Testing standard developer install (plain adb install) ==="
  adb uninstall "$PACKAGE_ID" >/dev/null 2>&1 || true
  adb uninstall "$TEST_PACKAGE_ID" >/dev/null 2>&1 || true

  adb install -r "$APP_APK"
  adb install -r "$TEST_APK"

  local output
  output="$(run_with_timeout "$INSTRUMENT_TIMEOUT_SECONDS" "adb shell am instrument (default_adb)" \
    adb shell am instrument -w \
    -e class "$TEST_CLASS" \
    -e installMode default_adb \
    "$TEST_RUNNER")"
  echo "$output"
  if [[ "$output" != *"OK ("* ]]; then
    echo "Instrumentation failed for default_adb install mode" >&2
    exit 1
  fi
}

run_sideload_restricted_flow() {
  echo "=== [2/2] Testing sideloaded restricted settings flow (adb install --package-source 4) ==="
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

  local output
  output="$(run_with_timeout "$INSTRUMENT_TIMEOUT_SECONDS" "adb shell am instrument (sideload_restricted)" \
    adb shell am instrument -w \
    -e class "$TEST_CLASS" \
    -e installMode sideload_restricted \
    -e packageSourceFlagSupported "$package_source_flag_supported" \
    "$TEST_RUNNER")"
  echo "$output"
  if [[ "$output" != *"OK ("* ]]; then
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
