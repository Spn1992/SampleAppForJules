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

PACKAGE_ID="com.MySMSApp.privatesms"
TEST_PACKAGE_ID="com.MySMSApp.privatesms.test"
TEST_RUNNER="${TEST_PACKAGE_ID}/androidx.test.runner.AndroidJUnitRunner"
TEST_CLASS="com.mysmsapp.privatesms.RestrictedSettingsInstrumentationTest"

MODE="both"
APP_APK="app/build/outputs/apk/debug/app-debug.apk"
TEST_APK="app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
SELF_TEST=false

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
  echo "34"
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
  echo "Self-test passed: verified both plain 'adb install' and 'adb install --package-source 4' orchestration."
}

if [[ "$SELF_TEST" == "true" ]]; then
  run_self_test
  exit 0
fi

if [[ ! -f "$APP_APK" ]]; then
  echo "Missing app APK at $APP_APK. Run ./gradlew :app:assembleDebug first." >&2
  exit 1
fi

if [[ ! -f "$TEST_APK" ]]; then
  echo "Missing androidTest APK at $TEST_APK. Run ./gradlew :app:assembleDebugAndroidTest first." >&2
  exit 1
fi

adb wait-for-device
DEVICE_SDK="$(adb shell getprop ro.build.version.sdk | tr -d '\r\n')"
echo "Connected Android device SDK: ${DEVICE_SDK}"

run_default_adb_flow() {
  echo "=== [1/2] Testing standard developer install (plain adb install) ==="
  adb uninstall "$PACKAGE_ID" >/dev/null 2>&1 || true
  adb uninstall "$TEST_PACKAGE_ID" >/dev/null 2>&1 || true

  adb install -r "$APP_APK"
  adb install -r "$TEST_APK"

  local output
  output="$(adb shell am instrument -w \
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

  if [[ "$DEVICE_SDK" -ge 33 ]]; then
    # PACKAGE_SOURCE_DOWNLOADED_FILE = 4 triggers EnhancedConfirmationService guarding on API 33+
    adb install --package-source 4 "$APP_APK"
  else
    adb install -r "$APP_APK"
  fi
  adb install -r "$TEST_APK"

  local output
  output="$(adb shell am instrument -w \
    -e class "$TEST_CLASS" \
    -e installMode sideload_restricted \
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
