# MySMSApp — Privacy-First Offline Smart SMS App for Android

**MySMSApp** (`com.MySMSApp.privatesms`) is an offline-first, privacy-first Android default SMS app built with Kotlin, Jetpack Compose (Material 3), Hilt, and Clean Architecture.

## Highlights
- **Guided Android 13–15 Sideload Onboarding (`:feature:onboarding`):** Automatically detects `PACKAGE_SOURCE_LOCAL_FILE` and `PACKAGE_SOURCE_DOWNLOADED_FILE` via `PackageManager.getInstallSourceInfo()`, triggers an initial `RoleManager.ROLE_SMS` prompt to unlock Android's hidden `Allow restricted settings` option (`ECM_STATE_GUARDED_AND_ACKNOWLEDGED`), deep-links to `Settings.ACTION_APPLICATION_DETAILS_SETTINGS` with visual instructions for Pixel, Samsung, Xiaomi, OnePlus, and Vivo, and auto-resumes via `LifecycleResumeEffect`.
- **Fast Single-Step Flow When Not Guarded:** Devices on Android 8–12L (API 26–32) and non-guarded store/developer installs skip App Info and advance directly when `RoleManager.ROLE_SMS` is granted.
- **Lost Default SMS Recovery (`:feature:settings`):** Immediately pauses SMS reading/sorting if `RoleManager.ROLE_SMS` is lost, surfaces `LostDefaultSmsBanner` on the Inbox home screen, and reuses the guided restricted-settings unlock checklist in Settings.
- **Strictly Offline & Safe:** Zero network permissions (`INTERNET` / `ACCESS_NETWORK_STATE` absent), zero analytics SDKs, zero `@SystemApi` or reflection, and strict `TelephonyAccessGuard` preventing any Telephony provider reads/writes while onboarding is incomplete.

## Module Structure
- `:app` — Application entry point, default-SMS manifest components, navigation between Onboarding, Inbox, and Settings.
- `:core:model` — Install-source classification (`InstallSourceClassification`), OEM skin instructions (`OemSkin`), inbox sorting states.
- `:core:designsystem` — Material 3 Stitch theme & shared `RestrictedSettingsUnlockScreen` / `RestrictedSettingsUnlockChecklistContent`.
- `:core:telephony` — `InstallSourceDetector`, `SmsRoleController`, `OnboardingStateStore`, `TelephonyAccessGuard`, `BackgroundInboxSorter`, and default-SMS receivers/services.
- `:feature:onboarding` — Guided SMS onboarding state machine (`Explanation -> RoleTrigger -> AppInfoUnlock -> FinalGrant -> Notifications -> Completed`).
- `:feature:settings` — Default SMS status, lost-role recovery banner, and reused restricted-settings unlock flow.

## Building & Testing

```bash
# Run Android Lint, unit tests, multi-API Robolectric Compose UI tests, and build APKs
./gradlew lintDebug testDebugUnitTest assembleDebug assembleDebugAndroidTest

# Verify CI restricted-settings script (both plain adb install and adb install --package-source 4)
./scripts/ci/verify_restricted_onboarding.sh --self-test

# Run against a connected Android 13/14/15 device or emulator
./scripts/ci/verify_restricted_onboarding.sh --mode both
```

See [`docs/COMPATIBILITY.md`](docs/COMPATIBILITY.md) for OEM-specific steps and [`docs/PERMISSIONS.md`](docs/PERMISSIONS.md) for permission details.
