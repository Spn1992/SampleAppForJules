# Changelog

## [0.1.0] - 2026-12-05

### Added
- Multi-module Android project (`:app`, `:core:model`, `:core:security`, `:core:database`, `:core:telephony`, `:core:notifications`, `:core:designsystem`, `:feature:backup`, `:feature:inbox`, `:feature:search`, `:feature:settings`) with `standard` and `offline` product flavors.
- Explicit `PROVIDER_BACKED`, `VAULT_OWNED`, and `TRASH_OWNED` message ownership state machine (`VaultTrashStateMachine`) supporting all 8 transitions across SMS and Group MMS (`pdu`, `addr`, SMIL `part`, and `_data` media).
- Google Tink `StreamingAead` (`AES256_GCM_HKDF_1MB`) MMS attachment encryption with `FileDescriptor.sync()` disk flush and SHA-256 read-back verification before provider deletion.
- Biometric-independent Android Keystore key wrapping (`userAuthenticationRequired = false`) for SQLCipher 4 and Tink keysets, paired with PBKDF2-HMAC-SHA256 PIN + biometric session locking and `FLAG_SECURE` protection.
- `SuppressionTombstoneEntity` and `TelephonySyncReconciler` preventing `ContentObserver` or periodic sync from pruning vaulted or trashed items.
- 30-day automatic Recycle Bin purge via `TrashPurgeWorker` (`WorkManager`).
- End-to-end encrypted SAF & Google Drive (`appDataFolder`) backup and restore (`EncryptedBackupService`) including `VAULT_OWNED` and `TRASH_OWNED` envelopes and attachments.
- Jetpack Compose `Vault & Recycle Bin` hub, `Private Vault`, `Recycle Bin`, `DefaultSmsRoleBanner`, and guided *"Restore hidden messages before switching default SMS app"* offboarding flow.
