# MySMSApp (`com.mysmsapp.privatesms`)

Privacy-first, offline-first Smart SMS & MMS Android application designed as a long-term replacement for Microsoft SMS Organizer.

## Highlights
- **27-Module Clean Architecture + Custom Lint Gate (`standard` vs `offline`):** Built with Kotlin `2.1.20`, Jetpack Compose (Material 3), Hilt, Room + SQLCipher (`net.zetetic:sqlcipher-android` `4.21.0`, 16 KB ELF aligned), and Tink `StreamingAead` + Argon2id E2E backup cryptography.
- **Zero App-Process MMSC Sockets (`:core:telephony`):** Outbound and inbound MMS transfers delegate network transport to Android's OS radio/telephony process via `SmsManager.sendMultimediaMessage` and `SmsManager.downloadMultimediaMessage` using single-file `MmsFileProvider` cache staging and adapted Apache-2.0 AOSP PDU classes ([`NOTICE`](NOTICE)).
- **Guided Android 13–15 Sideload Onboarding (`:feature:onboarding`):** Automatically detects `PACKAGE_SOURCE_LOCAL_FILE` and `PACKAGE_SOURCE_DOWNLOADED_FILE` via `PackageManager.getInstallSourceInfo()`, triggers an initial `RoleManager.ROLE_SMS` prompt to unlock Android's hidden `Allow restricted settings` option (`ECM_STATE_GUARDED_AND_ACKNOWLEDGED`), deep-links to `Settings.ACTION_APPLICATION_DETAILS_SETTINGS` with visual instructions for Pixel, Samsung, Xiaomi, OnePlus, and Vivo, and auto-resumes via `LifecycleResumeEffect`.
- **Explicit Storage Ownership State Machine (`:core:model`, `:core:database`, `:core:telephony`):**
  - `PROVIDER_BACKED`: Active inbox messages whose source of truth remains Android's `TelephonyProvider` (`content://sms` and `content://mms`).
  - `VAULT_OWNED`: Private Conversations removed from `TelephonyProvider`, stored exclusively inside SQLCipher + Tink `StreamingAead` (`AES256_GCM_HKDF_1MB`) encrypted attachment files in `filesDir/vault_attachments/`.
  - `TRASH_OWNED`: 30-day Recycle Bin items removed from `TelephonyProvider`, stored exclusively inside SQLCipher + Tink `StreamingAead`, and automatically purged after 30 days via `WorkManager` (`TrashPurgeWorker`).
- **Write-Ahead Crash Safety & Biometric-Independent Key Management (`:core:security`):**
  - Snapshots complete SMS columns and MMS `pdu`, group `addr` (`FROM`/`TO`/`CC`/`BCC`), and SMIL/text/media `part` rows, streams each `_data` attachment through Tink `StreamingAead` with `FileDescriptor.sync()` and SHA-256 decrypt read-back, and commits `SuppressionTombstoneEntity` before deleting cleartext provider rows.
  - SQLCipher 256-bit passphrase and Tink `StreamingAead` master keysets use Android Keystore AES-256-GCM keys with `setUserAuthenticationRequired(false)` so fingerprint changes never trigger `KeyPermanentlyInvalidatedException`; biometric/PIN acts as a UI session gate (`VaultAuthSessionManager`) paired with `FLAG_SECURE`.
- **Vault & Recycle Bin Hub, Lost-Role Recovery & E2E Streaming Backups (`:feature:settings`, `:feature:backup`):**
  - Material 3 `Vault & Recycle Bin` hub, biometric-gated `Private Vault`, `Recycle Bin`, `LostDefaultSmsBanner`, `DefaultSmsRoleBanner`, guided *"Restore hidden messages before switching default SMS app"* offboarding flow, and Argon2id + Tink `StreamingAead` E2E backups including `VAULT_OWNED` and `TRASH_OWNED` envelopes.

## Legacy `.NET 8` Baseline Archive
Following repository owner sign-off recorded per [`SPEC.md`](SPEC.md) Section 12, the original `.NET 8` Minimal API calculator (`CalculatorApp.slnx`, `Calculator.Api`, `Calculator.Tests` — all 12 files with passing `dotnet test` history at commit `0f87f2869deb1eb6961e539f46e6e9107a020acd`) is preserved on branch `legacy/dotnet-calculator` (tag `legacy/dotnet-calculator-v1`). See [`scripts/archive-legacy-dotnet.sh`](scripts/archive-legacy-dotnet.sh) to publish or verify the remote archive ref.

## Single-Source Branding & Identity Coordinates
All branding and SDK coordinates are centralized in [`gradle.properties`](gradle.properties) and [`gradle/libs.versions.toml`](gradle/libs.versions.toml) and propagated via `build-logic/` convention plugins:
- `appName=MySMSApp` (injected as `@string/app_name`, `BuildConfig.APP_NAME`, and `BuildConfig.BRAND_APP_NAME`)
- `applicationId=com.mysmsapp.privatesms` (lowercase permanent Android application ID — **never change after initial release**)
- `compileSdk = 35`, `targetSdk = 35`, `minSdk = 26`

## Product Flavors & Network Isolation
| Flavor | Application ID (Release) | Network Permissions | SMS/MMS & Backup Transports |
|---|---|---|---|
| `standard` | `com.mysmsapp.privatesms` | `INTERNET` + `ACCESS_NETWORK_STATE` (contributed **exclusively** by `:feature:backup`) | Full SMS/MMS via OS `SmsManager` IPC + Local SAF + optional E2E-encrypted Google Drive `appDataFolder` |
| `offline` | `com.mysmsapp.privatesms.offline` | **Zero** (`INTERNET` & `ACCESS_NETWORK_STATE` stripped via manifest merger and verified statically) | Full SMS/MMS via OS `SmsManager` IPC + Local SAF file backup only |

## Module Layout (27 Planned Modules + `:lint-checks`)
- **Application**: `:app`
- **Custom Lint Gate**: `:lint-checks` (`ForbiddenHttpClientDetector`)
- **Domain**: `:domain`
- **Core (8)**: `:core:model`, `:core:common`, `:core:database` (Room + SQLCipher), `:core:telephony` (Apache-2.0 AOSP PDU codec, `PlatformMmsClient`, `SubscriptionSmsManagerFactory`, `MmsStagingFileManager`, `InstallSourceDetector`, `SmsRoleController`, `TelephonyAccessGuard`, `MmsTimestampMapper`), `:core:security` (Keystore AES-256-GCM wrapping, non-biometric master key, `SecureFileDeleter`, Tink + Argon2id backup envelope), `:core:notifications`, `:core:designsystem` (`MySmsTheme`, `PrivateSmsTheme`, `RestrictedSettingsUnlockGuide`), `:core:logging`
- **Intelligence (4)**: `:intelligence:rules`, `:intelligence:classifier`, `:intelligence:extractors`, `:intelligence:scam`
- **Feature (13)**: `:feature:onboarding`, `:feature:inbox`, `:feature:conversation`, `:feature:compose`, `:feature:reminders`, `:feature:finance`, `:feature:offers`, `:feature:search`, `:feature:scheduler`, `:feature:blocking`, `:feature:backup`, `:feature:settings`, `:feature:applock`

## Build & Verification Commands
```bash
# Run architecture, HTTP isolation, license, permission doc, and 16 KB ELF alignment gates
./gradlew checkArchitectureGates verifyNetworkIsolation

# Assemble both flavors and verify merged manifests omit forbidden permissions
./gradlew assembleStandardDebug assembleOfflineDebug assembleOfflineDebugAndroidTest assembleStandardDebugAndroidTest verifyOfflineManifestNoInternet :app:verifyMergedManifestPermissions

# Run custom lint detector, JVM unit, Robolectric Compose UI, Vault/Trash state machine, MMS PDU/IPC, and streaming backup tests
./gradlew :lint-checks:test :domain:test :core:model:test testStandardDebugUnitTest testOfflineDebugUnitTest lintStandardDebug lintOfflineDebug

# Verify CI restricted-settings script (plain adb install + adb install --package-source 4 + API 33-34 appops fallback)
./scripts/ci/verify_restricted_onboarding.sh --self-test
```

## Documentation Index (Section 13)
- [`SPEC.md`](SPEC.md) — Finalized Product & Engineering Specification
- [`NOTICE`](NOTICE) — Apache-2.0 AOSP Messaging PDU Attribution
- [`SECURITY.md`](SECURITY.md) — Security Architecture & 14-Threat Model
- [`CHANGELOG.md`](CHANGELOG.md) — Release & Bootstrap History
- [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) — Multi-Module Clean Architecture, MMS Data Flow, Vault/Trash State Machine & ADRs
- [`docs/DATABASE_SCHEMA.md`](docs/DATABASE_SCHEMA.md) — SQLCipher Room Schema, MMS Metadata Tables & Mermaid ER Diagrams
- [`docs/PRIVACY.md`](docs/PRIVACY.md) — Technical Privacy Guarantees & System SMS Provider Disclosure
- [`docs/PRIVACY_POLICY.md`](docs/PRIVACY_POLICY.md) — User-Facing & Play-Compliant Privacy Policy
- [`docs/PERMISSIONS.md`](docs/PERMISSIONS.md) — Android Permission Matrix & Role-First Onboarding Policy
- [`docs/FEATURE_MATRIX.md`](docs/FEATURE_MATRIX.md) — Feature Status & SMS Organizer Parity Table
- [`docs/DEVELOPMENT_ROADMAP.md`](docs/DEVELOPMENT_ROADMAP.md) — Phase 1–8 Delivery Plan, Risks & Official Android Findings
- [`docs/DEVELOPMENT_STATUS.md`](docs/DEVELOPMENT_STATUS.md) — Per-Feature Implementation & Verification Tracker
- [`docs/TEST_PLAN.md`](docs/TEST_PLAN.md) — Automated, Golden-File, Security & Manual Device Test Checklists
- [`docs/COMPATIBILITY.md`](docs/COMPATIBILITY.md) — Android API 26–35, Restricted Settings, OEM Battery & Indian Carrier Matrix
- [`docs/BACKUP_AND_RESTORE.md`](docs/BACKUP_AND_RESTORE.md) — E2E Encrypted Backup Format, Canonical Fingerprints & New-Phone Recovery Guide
- [`docs/DEPENDENCIES.md`](docs/DEPENDENCIES.md) — Audited Dependency, Licence, Rejected MMS Libraries & 16 KB ELF Alignment Inventory
- [`docs/UI_SPEC.md`](docs/UI_SPEC.md) — Material 3 Screen Inventory & Mermaid Navigation Graph
- [`docs/RELEASE_GUIDE.md`](docs/RELEASE_GUIDE.md) — Signing, R8 Hardening, Checksums & Play/Sideload Release Guide
- [`docs/TROUBLESHOOTING.md`](docs/TROUBLESHOOTING.md) — Build, Role, MMS Carrier, OEM Power & SQLCipher Diagnostics Guide
