# MySMSApp (`com.MySMSApp.privatesms`)

Privacy-first, offline-first Android SMS/MMS application architecture focused on zero-cleartext **Private Conversations (Vault)** and a **30-day Recycle Bin (Trash)** backed by SQLCipher and Google Tink `StreamingAead`.

> Note: This repository also preserves the baseline `.NET` Calculator solution (`CalculatorApp.slnx`) alongside the multi-module Android Gradle project.

## Highlights Implemented

- **Explicit Storage Ownership State Machine (`:core:model`, `:core:database`, `:core:telephony`)**:
  - `PROVIDER_BACKED`: Active inbox messages whose source of truth remains Android's `TelephonyProvider` (`content://sms` and `content://mms`).
  - `VAULT_OWNED`: Private Conversations removed from `TelephonyProvider`, stored exclusively inside SQLCipher + Tink `StreamingAead` (`AES256_GCM_HKDF_1MB`) encrypted attachment files in `filesDir/vault_attachments/`.
  - `TRASH_OWNED`: 30-day Recycle Bin items removed from `TelephonyProvider`, stored exclusively inside SQLCipher + Tink `StreamingAead`, and automatically purged after 30 days via `WorkManager` (`TrashPurgeWorker`).
- **Write-Ahead Crash & Data-Loss Safety**:
  - Snapshots complete SMS columns and MMS `pdu`, group `addr` (`FROM`/`TO`/`CC`/`BCC`), and SMIL/text/media `part` rows before touching `TelephonyProvider`.
  - Streams each MMS `_data` attachment through Tink `StreamingAead`, forces `FileDescriptor.sync()`, and verifies SHA-256 checksums via decrypt read-back before committing SQLCipher state + `SuppressionTombstone` and deleting cleartext provider rows.
  - Any disk I/O or database failure aborts before deleting from `TelephonyProvider`, leaving original SMS/MMS data intact.
- **Tombstone-Aware Sync & Reconciliation**:
  - `SuppressionTombstoneEntity` rows prevent `TelephonyContentObserver` and `TelephonySyncReconciler` from misinterpreting intentional provider deletes as external deletions.
- **Biometric-Independent Key Management (`:core:security`)**:
  - SQLCipher 256-bit passphrase and Tink `StreamingAead` master keysets are wrapped by Android Keystore AES-256-GCM keys with `setUserAuthenticationRequired(false)` so new fingerprint enrollments never trigger `KeyPermanentlyInvalidatedException`.
  - Biometric / PBKDF2-HMAC-SHA256 PIN verification operates as an application-layer session gate (`VaultAuthSessionManager`), paired with `FLAG_SECURE` on Private Vault screens.
- **End-to-End Encrypted Backups (`:feature:backup`)**:
  - Exports `PROVIDER_BACKED`, `VAULT_OWNED`, and `TRASH_OWNED` envelopes and media attachments encrypted with PBKDF2-HMAC-SHA256 (600,000 iterations) + AES-256-GCM to local SAF files or Google Drive `appDataFolder`, with post-backup decrypt + SHA-256 verification and cleartext-free restoration of vaulted/trashed items.
- **Jetpack Compose `Vault & Recycle Bin` Hub & Guided Offboarding (`:feature:settings`, `:feature:inbox`)**:
  - Material 3 `Vault & Recycle Bin` management hub, biometric-gated `Private Vault`, `Recycle Bin`, `DefaultSmsRoleBanner`, and guided *"Restore hidden messages before switching default SMS app"* offboarding flow.
- **Zero-Network Offline Flavor**:
  - `standard` flavor scopes `INTERNET` strictly to `:feature:backup`; `offline` flavor omits `INTERNET` completely.

## Module Structure

| Module | Responsibility |
|---|---|
| `:app` | Default SMS app components (`SMS_DELIVER`, `WAP_PUSH_DELIVER`, `RESPOND_VIA_MESSAGE`, `SENDTO`), `standard` & `offline` flavors, navigation host |
| `:core:model` | `MessageStorageState`, `VaultTrashTransition` (8 transitions), `SmsEnvelope`, `MmsEnvelope`, inventory models |
| `:core:security` | Biometric-independent Keystore key wrapping, `SqlCipherPassphraseManager`, `TinkStreamingAttachmentCrypto`, `VaultAuthSessionManager`, `FlagSecureEffect` |
| `:core:database` | SQLCipher Room database (`PrivateSmsDatabase`), `MessageMetaEntity`, archived SMS/MMS tables, `SuppressionTombstoneEntity`, `MessageSearchFtsEntity`, migrations |
| `:core:telephony` | `TelephonyProviderGateway`, `VaultTrashStateMachine`, `TelephonySyncReconciler`, `TrashPurgeWorker`, `DefaultSmsRoleController` |
| `:core:notifications` | `MessageNotificationPrivacyFilter` excluding `VAULT_OWNED` and `TRASH_OWNED` items from notifications |
| `:core:designsystem` | Material 3 theme and color tokens (`PrivateSmsTheme`) |
| `:feature:backup` | End-to-end encrypted SAF & Google Drive (`appDataFolder`) backup and restore |
| `:feature:inbox` | `InboxMessagesRepository` (`PROVIDER_BACKED` only) and `DefaultSmsRoleBanner` |
| `:feature:search` | Offline FTS4 search (`MessageSearchRepository`) strictly scoped to `PROVIDER_BACKED` messages |
| `:feature:settings` | `VaultAndRecycleBinScreen`, `PrivateVaultScreen`, `RecycleBinScreen`, `DefaultSmsOffboardingScreen` |

## Building & Running Tests

```bash
# Run Android unit, Robolectric, Compose UI tests, Android Lint, and build both flavors
./gradlew test lintDebug :app:lintStandardDebug :app:lintOfflineDebug assembleStandardDebug assembleOfflineDebug

# Run baseline .NET tests
dotnet test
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
