# MySMSApp — Privacy-First Offline-Capable Default SMS & MMS App

`MySMSApp` is an offline-first, privacy-first Android default SMS/MMS replacement engineered with Clean Architecture, Jetpack Compose, Room + SQLCipher encryption, and platform `SmsManager` IPC paired with an adapted Apache-2.0 AOSP binary PDU codec.

## Key Highlights

- **Zero App-Process MMSC Sockets:** Outbound and inbound MMS transfers delegate network transport to Android's OS radio/telephony process via `SmsManager.sendMultimediaMessage` and `SmsManager.downloadMultimediaMessage` using single-file `FileProvider` cache staging.
- **Dual Flavors (`standard` & `offline`):** The `offline` APK completely omits `android.permission.INTERNET` and `android.permission.ACCESS_NETWORK_STATE` while supporting full single-recipient, media, vCard, audio, and group MMS over dual SIMs.
- **Permissive Licensing Only:** Binary PDU encoding, decoding, and `Telephony.Mms` persistence adapt Apache-2.0 classes from AOSP `packages/apps/Messaging` (attributed in [`NOTICE`](NOTICE) and [`docs/DEPENDENCIES.md`](docs/DEPENDENCIES.md)), avoiding archived `klinker41/android-smsmms` and GPL-3.0 forks.
- **Automated Build Guardrails:** Custom Android Lint checks (`:lint-checks`), HTTP client isolation (`verifyHttpClientIsolation`), license verification (`verifyLicenseCompliance`), and merged manifest permission checks (`verifyMergedManifestPermissions`) run in CI.

## Build & Verify Commands

```bash
# Run architecture, HTTP isolation, license, and permission doc gates
./gradlew checkArchitectureGates

# Run custom lint detector tests + unit and Robolectric test suites
./gradlew :lint-checks:test :core:logging:testDebugUnitTest :core:security:testDebugUnitTest :core:database:testDebugUnitTest :core:telephony:testDebugUnitTest :app:testOfflineDebugUnitTest :app:testStandardDebugUnitTest

# Run Android Lint & assemble both flavors
./gradlew :core:telephony:lintDebug :app:lintOfflineDebug :app:lintStandardDebug assembleOfflineDebug assembleStandardDebug verifyMergedManifestPermissions
```

## Documentation Index

- [`NOTICE`](NOTICE) — Apache-2.0 AOSP Messaging PDU attribution
- [`SECURITY.md`](SECURITY.md) — Security architecture & threat model
- [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) — Multi-module MMS & Clean Architecture design
- [`docs/DEPENDENCIES.md`](docs/DEPENDENCIES.md) — Dependency inventory, licenses, and rejected MMS libraries
- [`docs/PERMISSIONS.md`](docs/PERMISSIONS.md) — Flavor-specific permissions matrix (`standard` vs `offline`)
- [`docs/COMPATIBILITY.md`](docs/COMPATIBILITY.md) — Android 8.0–15, OEM, and Indian/global carrier MMS notes
- [`docs/DATABASE_SCHEMA.md`](docs/DATABASE_SCHEMA.md) — `Telephony.Mms` + encrypted SQLCipher Room ER schema
- [`docs/DEVELOPMENT_STATUS.md`](docs/DEVELOPMENT_STATUS.md) — Feature implementation & verification tracker
- [`docs/TEST_PLAN.md`](docs/TEST_PLAN.md) — Automated & real-device test checklists
