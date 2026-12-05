# Test Plan (`docs/TEST_PLAN.md`)

## 1. Automated Verification Suite

Run locally and in CI via:

```bash
dotnet test
./gradlew test lintDebug :app:lintStandardDebug :app:lintOfflineDebug assembleStandardDebug assembleOfflineDebug
```

### Automated Test Coverage Summary
- **`:core:security` (`SecurityKeyPolicyAndCryptoTest`)**:
  - Verifies Android Keystore `KeyGenParameterSpec` enforces `userAuthenticationRequired = false` and `invalidatedByBiometricEnrollment = false`.
  - Verifies Tink `StreamingAead` (`AES256_GCM_HKDF_1MB`) streaming encrypt/decrypt round-trip, tampered-byte detection, AAD mismatch rejection, and `IOException` cleanup when `FileDescriptor.sync()` fails.
  - Verifies `VaultAuthSessionManager` PBKDF2-HMAC-SHA256 PIN verification and exponential lockout backoff.
- **`:core:database` (`DatabaseMigrationTest`)**:
  - Verifies Room `MIGRATION_1_2` upgrades schema v1 to v2 while preserving existing `message_meta` rows.
- **`:core:telephony` (`VaultTrashStateMachineIntegrationTest`)**:
  - Simulates AOSP `TelephonyProvider` (`sms`, `pdu`, `addr`, `part`, `_data`) including `MmsProvider` cascade deletes on `pdu` removal.
  - Exercises all 8 state transitions (`PROVIDER_BACKED <-> VAULT_OWNED`, `PROVIDER_BACKED <-> TRASH_OWNED`, `VAULT_OWNED <-> TRASH_OWNED`, `TRASH_OWNED -> PURGED`, `VAULT_OWNED -> PURGED`) for both SMS and Group MMS with SMIL + multiple binary attachments, verifying byte-for-byte restoration and zero cleartext left in `TelephonyProvider`.
  - Injects `IOException` mid-attachment encryption and asserts `TelephonyProvider` rows and media remain 100% untouched.
  - Triggers `TelephonyContentObserver` + `TelephonySyncReconciler` and asserts `SuppressionTombstoneEntity` prevents pruning of `VAULT_OWNED` and `TRASH_OWNED` items while pruning externally deleted `PROVIDER_BACKED` rows.
  - Runs `TrashPurgeWorker` at `+30 days` and asserts expired `TRASH_OWNED` rows and `.tink` files are purged without touching `TelephonyProvider`.
- **`:feature:backup` (`EncryptedBackupVaultTrashTest`)**:
  - Verifies SAF and HTTPS Google Drive (`appDataFolder`) E2EE backup/restore round-trip of `VAULT_OWNED` and `TRASH_OWNED` SMS + Group MMS attachments without writing cleartext to `TelephonyProvider`, plus tamper/wrong-passphrase rejection.
- **`:feature:settings` (`VaultAndRecycleBinComposeUiAndScreenshotTest`)**:
  - Interactive Compose UI + Roborazzi tests for `Vault & Recycle Bin`, `Private Vault` (`FLAG_SECURE` verified), `Recycle Bin`, `DefaultSmsRoleBanner`, and guided *"Restore hidden messages before switching default SMS app"* offboarding flow.
- **`:app` (`PrivacySearchNotificationAndArchitectureTest`)**:
  - Verifies `VAULT_OWNED` and `TRASH_OWNED` items are excluded from FTS search and notifications, zero HTTP client imports exist outside `:feature:backup`, and the `offline` APK manifest omits `android.permission.INTERNET`.

## 2. Manual On-Device Test Checklist (Real Android Phone)

1. Install `app-standard-debug.apk` (`adb install app/build/outputs/apk/standard/debug/app-standard-debug.apk`).
2. Open **Vault & Recycle Bin** and confirm the zero-cleartext assurance card, Private Vault card, Recycle Bin card, and amber default-SMS offboarding card render cleanly.
3. Lock a conversation containing both SMS and photo MMS into **Private Vault**:
   - Confirm the thread disappears from main Inbox and Search.
   - Unlock **Private Vault** and verify screenshot capture is blocked (`FLAG_SECURE`).
4. Tap **Restore or backup before switching** on the offboarding card:
   - Verify hidden Vault and Recycle Bin thread/MMS counts match.
   - Restore selected threads and confirm they reappear in Android's system SMS store before switching the default SMS app.
