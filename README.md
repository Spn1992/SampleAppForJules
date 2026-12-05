# MySMSApp — Privacy-First Offline-Capable Smart SMS & MMS App for Android

**MySMSApp** (`com.MySMSApp.privatesms`) is an offline-first, privacy-first Android default SMS/MMS replacement engineered with Kotlin, Jetpack Compose (Material 3), Hilt, Clean Architecture, Room + SQLCipher + Tink `StreamingAead` encryption, and platform `SmsManager` IPC paired with an adapted Apache-2.0 AOSP binary PDU codec.

## Key Highlights

- **Guided Android 13–15 Sideload Onboarding (`:feature:onboarding`):** Automatically detects `PACKAGE_SOURCE_LOCAL_FILE` and `PACKAGE_SOURCE_DOWNLOADED_FILE` via `PackageManager.getInstallSourceInfo()`, triggers an initial `RoleManager.ROLE_SMS` prompt to unlock Android's hidden `Allow restricted settings` option (`ECM_STATE_GUARDED_AND_ACKNOWLEDGED`), deep-links to `Settings.ACTION_APPLICATION_DETAILS_SETTINGS` with visual instructions for Pixel, Samsung, Xiaomi, OnePlus, and Vivo, and auto-resumes via `LifecycleResumeEffect`.
- **Lost Default SMS Recovery (`:feature:settings`):** Immediately pauses SMS reading/sorting if `RoleManager.ROLE_SMS` is lost (`TelephonyAccessGuard`), surfaces `LostDefaultSmsBanner` on the Inbox home screen, and reuses the guided restricted-settings unlock checklist in Settings.
- **Zero App-Process MMSC Sockets (`:core:telephony`):** Outbound and inbound MMS transfers delegate network transport to Android's OS radio/telephony process via `SmsManager.sendMultimediaMessage` and `SmsManager.downloadMultimediaMessage` using single-file `FileProvider` cache staging and adapted Apache-2.0 AOSP PDU classes (`NOTICE`).
- **Dual Flavors (`standard` & `offline`):** The `offline` APK completely omits `android.permission.INTERNET` and `android.permission.ACCESS_NETWORK_STATE` while supporting full single-recipient, media, vCard, audio, and group MMS over dual SIMs alongside local SAF Tink `StreamingAead` + Argon2id encrypted backups.
- **Automated Build Guardrails:** Custom Android Lint checks (`:lint-checks`), HTTP client isolation (`verifyHttpClientIsolation`), license verification (`verifyLicenseCompliance`), 16 KB ELF native alignment (`verifyNative16KbAlignment`), and merged manifest permission checks (`verifyMergedManifestPermissions`) run in CI.

## Module Structure

- `:app` — Application entry point, `standard`/`offline` flavors, default-SMS/MMS manifest components, navigation across Onboarding, Inbox, Settings, and MMS Diagnostics.
- `:lint-checks` — Custom Android Lint rule (`ForbiddenHttpClientDetector`) blocking HTTP clients and legacy MMS sockets outside `:feature:backup`.
- `:core:model` — Install-source classification (`InstallSourceClassification`), OEM skin guides (`OemSkin`), inbox sorting states, and MMS domain models.
- `:core:common` & `:core:logging` — Coroutine dispatchers, clock abstractions, and PII-scrubbing `PrivacySafeLogger`.
- `:core:designsystem` — Material 3 Stitch theme & shared `RestrictedSettingsUnlockScreen` / `RestrictedSettingsUnlockChecklistContent`.
- `:core:security` — Android Keystore SQLCipher key wrapper, `SecureFileDeleter`, and Tink `StreamingAead` + Argon2id dual-slot backup envelope cryptography.
- `:core:database` — Encrypted Room + SQLCipher (`net.zetetic:sqlcipher-android`) metadata store.
- `:core:telephony` — Adapted Apache-2.0 AOSP PDU codec, `PlatformMmsClient`, `SubscriptionSmsManagerFactory`, `MmsStagingFileManager`, `InstallSourceDetector`, `SmsRoleController`, `OnboardingStateStore`, `TelephonyAccessGuard`, `BackgroundInboxSorter`, and default-SMS/MMS receivers/services.
- `:feature:onboarding` — Guided SMS onboarding state machine (`Explanation -> RoleTrigger -> AppInfoUnlock -> FinalGrant -> Notifications -> Completed`).
- `:feature:settings` — Default SMS status, lost-role recovery banner, and reused restricted-settings unlock flow.
- `:feature:backup` — Constant-memory Tink `StreamingAead` backup/restore engine with canonical restore deduplication.

## Build & Verify Commands

```bash
# Run architecture, HTTP isolation, license, permission doc, and 16 KB ELF alignment gates
./gradlew checkArchitectureGates

# Run custom lint detector, JVM unit, security/backup, and Robolectric Compose UI tests
./gradlew :lint-checks:test :core:model:test :core:common:testDebugUnitTest :core:logging:testDebugUnitTest :core:security:testDebugUnitTest :core:database:testDebugUnitTest :core:telephony:testDebugUnitTest :feature:onboarding:testDebugUnitTest :feature:settings:testDebugUnitTest :feature:backup:testOfflineDebugUnitTest :feature:backup:testStandardDebugUnitTest :app:testOfflineDebugUnitTest :app:testStandardDebugUnitTest

# Run Android Lint & assemble both flavors + verify merged manifests
./gradlew :core:designsystem:lintDebug :core:telephony:lintDebug :feature:onboarding:lintDebug :feature:settings:lintDebug :app:lintOfflineDebug :app:lintStandardDebug assembleOfflineDebug assembleStandardDebug verifyMergedManifestPermissions

# Verify CI restricted-settings script (both plain adb install and adb install --package-source 4)
./scripts/ci/verify_restricted_onboarding.sh --self-test
```

## Documentation Index

- [`NOTICE`](NOTICE) — Apache-2.0 AOSP Messaging PDU attribution
- [`SECURITY.md`](SECURITY.md) — Security architecture & threat model
- [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) — Multi-module MMS, Onboarding & Clean Architecture design
- [`docs/DEPENDENCIES.md`](docs/DEPENDENCIES.md) — Dependency inventory, licenses, 16 KB alignment, and rejected MMS libraries
- [`docs/PERMISSIONS.md`](docs/PERMISSIONS.md) — Role-first onboarding policy & flavor-specific permissions matrix (`standard` vs `offline`)
- [`docs/COMPATIBILITY.md`](docs/COMPATIBILITY.md) — Android 8.0–15, OEM `Allow restricted settings` guides, and Indian/global carrier MMS notes
- [`docs/DATABASE_SCHEMA.md`](docs/DATABASE_SCHEMA.md) — `Telephony.Mms` + encrypted SQLCipher Room ER schema
- [`docs/DEVELOPMENT_STATUS.md`](docs/DEVELOPMENT_STATUS.md) — Feature implementation & verification tracker
- [`docs/TEST_PLAN.md`](docs/TEST_PLAN.md) — Automated & real-device test checklists
