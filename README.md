# MySMSApp (`com.MySMSApp.privatesms`)

Privacy-first, offline-first Android default SMS/MMS application built with Kotlin, Jetpack Compose (Material 3), Hilt, SQLCipher, and Google Tink `StreamingAead`.

> Note: This repository also preserves the baseline `.NET` Calculator solution (`CalculatorApp.slnx`) alongside the multi-module Android Gradle project.

## Highlights Implemented

- **Guided Android 13–15 Sideload Onboarding (`:feature:onboarding`, `:core:designsystem`, `:core:telephony`)**:
  - Automatically detects `PACKAGE_SOURCE_LOCAL_FILE` and `PACKAGE_SOURCE_DOWNLOADED_FILE` via `PackageManager.getInstallSourceInfo()`, triggers an initial `RoleManager.ROLE_SMS` prompt to unlock Android's hidden `Allow restricted settings` option (`ECM_STATE_GUARDED_AND_ACKNOWLEDGED`), deep-links to `Settings.ACTION_APPLICATION_DETAILS_SETTINGS` with visual instructions for Pixel, Samsung, Xiaomi, OnePlus, and Vivo, and auto-resumes via `LifecycleResumeEffect`.
  - Enforces strict `TelephonyAccessGuard` so zero Telephony provider reads/writes occur while onboarding is incomplete, and pauses background sorting immediately if `ROLE_SMS` is lost (`LostDefaultSmsBanner`).
- **Explicit Storage Ownership State Machine (`:core:model`, `:core:database`, `:core:telephony`)**:
  - `PROVIDER_BACKED`: Active inbox messages whose source of truth remains Android's `TelephonyProvider` (`content://sms` and `content://mms`).
  - `VAULT_OWNED`: Private Conversations removed from `TelephonyProvider`, stored exclusively inside SQLCipher + Tink `StreamingAead` (`AES256_GCM_HKDF_1MB`) encrypted attachment files in `filesDir/vault_attachments/`.
  - `TRASH_OWNED`: 30-day Recycle Bin items removed from `TelephonyProvider`, stored exclusively inside SQLCipher + Tink `StreamingAead`, and automatically purged after 30 days via `WorkManager` (`TrashPurgeWorker`).
- **Write-Ahead Crash & Data-Loss Safety**:
  - Snapshots complete SMS columns and MMS `pdu`, group `addr` (`FROM`/`TO`/`CC`/`BCC`), and SMIL/text/media `part` rows before touching `TelephonyProvider`.
  - Streams each MMS `_data` attachment through Tink `StreamingAead`, forces `FileDescriptor.sync()`, and verifies SHA-256 checksums via decrypt read-back before committing SQLCipher state + `SuppressionTombstone` and deleting cleartext provider rows.
- **Biometric-Independent Key Management (`:core:security`)**:
  - SQLCipher 256-bit passphrase and Tink `StreamingAead` master keysets are wrapped by Android Keystore AES-256-GCM keys with `setUserAuthenticationRequired(false)` so new fingerprint enrollments never trigger `KeyPermanentlyInvalidatedException`.
  - Biometric / PBKDF2-HMAC-SHA256 PIN verification operates as an application-layer session gate (`VaultAuthSessionManager`), paired with `FLAG_SECURE` on Private Vault screens.
- **End-to-End Encrypted Backups (`:feature:backup`)**:
  - Streaming Tink `StreamingAead` + Argon2id / PBKDF2-HMAC-SHA256 E2EE backups for SAF local files and Google Drive `appDataFolder`, packaging `PROVIDER_BACKED`, `VAULT_OWNED`, and `TRASH_OWNED` envelopes and MMS media with post-backup decrypt + SHA-256 verification and protocol-aware deduplication (`RestoreFingerprinter`).
- **Jetpack Compose `Vault & Recycle Bin` Hub, Settings Recovery & Guided Offboarding (`:feature:settings`, `:feature:inbox`)**:
  - Material 3 Settings & recovery flow, `Vault & Recycle Bin` management hub, biometric-gated `Private Vault`, `Recycle Bin`, `DefaultSmsRoleBanner`, and guided *"Restore hidden messages before switching default SMS app"* offboarding flow.
- **Zero-Network `offline` Flavor & 16 KB Native Page Alignment**:
  - `standard` flavor scopes `INTERNET` strictly to `:feature:backup`; `offline` flavor omits `INTERNET` and `ACCESS_NETWORK_STATE` completely. All native AARs (`sqlcipher-android`, `argon2kt`, `litert`) are verified for `0x4000` (16 KB) ELF alignment via `./gradlew verifyNative16KbAlignment`.

## Module Structure

| Module | Responsibility |
|---|---|
| `:app` | Default SMS app components (`SMS_DELIVER`, `WAP_PUSH_DELIVER`, `RESPOND_VIA_MESSAGE`, `SENDTO`), Hilt `@HiltAndroidApp`, `standard` & `offline` flavors, navigation host (`Onboarding`, `Inbox`, `Settings`, `Vault & Recycle Bin`) |
| `:core:model` | `InstallSourceClassification`, `OemSkin`, `InboxSortingState`, `MessageStorageState`, `VaultTrashTransition` (8 transitions), `SmsEnvelope`, `MmsEnvelope`, inventory models |
| `:core:security` | Biometric-independent Keystore key wrapping, `SqlCipherPassphraseManager`, `TinkStreamingAttachmentCrypto`, Argon2id `DualSlotEnvelopeManager` / `RecoveryKey`, `VaultAuthSessionManager`, `FlagSecureEffect` |
| `:core:database` | SQLCipher Room database (`PrivateSmsDatabase`), `MessageMetaEntity`, archived SMS/MMS tables, `SuppressionTombstoneEntity`, `MessageSearchFtsEntity`, migrations |
| `:core:telephony` | `InstallSourceDetector`, `SmsRoleController`, `OnboardingStateStore`, `TelephonyAccessGuard`, `BackgroundInboxSorter`, `EpochMillis` MMS normalization, `TelephonyProviderGateway`, `VaultTrashStateMachine`, `TelephonySyncReconciler`, `TrashPurgeWorker` |
| `:core:notifications` | `MessageNotificationPrivacyFilter` excluding `VAULT_OWNED` and `TRASH_OWNED` items from notifications |
| `:core:designsystem` | Material 3 themes (`MySmsTheme`, `PrivateSmsTheme`) and reusable `RestrictedSettingsUnlockGuide` |
| `:feature:onboarding` | Guided SMS onboarding state machine (`Explanation -> RoleTrigger -> AppInfoUnlock -> FinalGrant -> Notifications -> Completed`) |
| `:feature:backup` | End-to-end encrypted SAF & Google Drive (`appDataFolder`) streaming backup, verification, and canonical deduplicating restore |
| `:feature:inbox` | `InboxMessagesRepository` (`PROVIDER_BACKED` only) and `DefaultSmsRoleBanner` |
| `:feature:search` | Offline FTS4 search (`MessageSearchRepository`) strictly scoped to `PROVIDER_BACKED` messages |
| `:feature:settings` | Default SMS status & lost-role recovery (`SettingsScreen`), `VaultAndRecycleBinScreen`, `PrivateVaultScreen`, `RecycleBinScreen`, `DefaultSmsOffboardingScreen` |

## Building & Running Tests

```bash
# Run Android unit, Robolectric, Compose UI tests, 16 KB ELF alignment, Android Lint, and build both flavors
./gradlew verifyNative16KbAlignment :core:model:test testDebugUnitTest lintDebug :app:lintStandardDebug :app:lintOfflineDebug :feature:backup:lintStandardDebug :feature:backup:lintOfflineDebug :feature:settings:lintStandardDebug :feature:settings:lintOfflineDebug assembleStandardDebug assembleOfflineDebug assembleStandardDebugAndroidTest

# Self-test CI restricted-settings adb orchestration script
./scripts/ci/verify_restricted_onboarding.sh --self-test

# Run baseline .NET tests
dotnet test CalculatorApp.slnx
```

## Documentation Index

- [Architecture](docs/ARCHITECTURE.md)
- [Database Schema & Mermaid ER Diagram](docs/DATABASE_SCHEMA.md)
- [Security & Threat Model](SECURITY.md)
- [Privacy Architecture](docs/PRIVACY.md) & [Privacy Policy](docs/PRIVACY_POLICY.md)
- [Permissions Matrix](docs/PERMISSIONS.md)
- [Backup & Restore Specification](docs/BACKUP_AND_RESTORE.md)
- [Dependencies & Licenses](docs/DEPENDENCIES.md)
- [Compatibility Notes](docs/COMPATIBILITY.md)
- [Development Status](docs/DEVELOPMENT_STATUS.md) & [Roadmap](docs/DEVELOPMENT_ROADMAP.md)
- [Feature Matrix](docs/FEATURE_MATRIX.md), [UI Spec](docs/UI_SPEC.md), [Test Plan](docs/TEST_PLAN.md), [Release Guide](docs/RELEASE_GUIDE.md), [Troubleshooting](docs/TROUBLESHOOTING.md)
