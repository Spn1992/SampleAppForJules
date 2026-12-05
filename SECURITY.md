# Security Architecture & Threat Model (`SECURITY.md`)

Every SMS and MMS message (OTPs, banking alerts, personal photos, private conversations) is treated as high-sensitivity user data. This document describes our cryptographic controls and threat model, including residual platform limitations.

## 1. Cryptographic & Key Management Summary

| Asset | Protection Mechanism | Biometric Binding | Notes |
|---|---|---|---|
| App Database (`private_sms_vault.db`) | Room + SQLCipher 4 (`net.zetetic:sqlcipher-android`) with 256-bit random key wrapped by Android Keystore AES-256-GCM (`StrongBox` preferred when available) | `userAuthenticationRequired = false` | Prevents `KeyPermanentlyInvalidatedException` when user adds/removes fingerprints |
| Vault & Trash MMS Attachments (`filesDir/vault_attachments/*.tink`) | Google Tink `StreamingAead` (`AES256_GCM_HKDF_1MB`) with per-part AAD (`mmsPart:<metaId>:<seq>:<ct>`), flushed via `fd.sync()` and verified via SHA-256 read-back | `userAuthenticationRequired = false` | Supports multi-megabyte video/image parts without loading full media into heap |
| Vault Session Gate | AndroidX Biometric + salted PBKDF2-HMAC-SHA256 (210,000 iterations) PIN hash with exponential throttling (`VaultAuthSessionManager`) | UI/session gate only | Decoupled from storage encryption keys so credential updates never destroy data |
| SAF & Drive Backups (`.psmsbak`) | User passphrase → PBKDF2-HMAC-SHA256 (600,000 iterations, 32-byte random salt) → AES-256-GCM (12-byte random IV) + post-write decrypt & SHA-256 verification | N/A (user passphrase + printable recovery key) | Encrypted on-device before writing to SAF or HTTPS Drive `appDataFolder` |

---

## 2. Threat Model

### T1. Cleartext Exposure of Private or Deleted Messages in `TelephonyProvider`
- **Description**: Android's shared `content://sms` and `content://mms` database is readable by any default SMS app, role holder (`CompanionDeviceManager`, OEM backup/transfer tools), or ADB backup if messages are only "hidden" via an app-local boolean flag.
- **Impact**: High — hidden Private Vault chats and deleted Recycle Bin messages remain visible in plain text to other apps when switching default SMS handlers.
- **Attack Surface**: `TelephonyProvider` SQLite tables (`sms`, `pdu`, `addr`, `part`) and `/data/user_de/0/com.android.providers.telephony/app_parts/` media files.
- **Mitigation**: `VaultTrashStateMachine` snapshots envelopes into SQLCipher, stream-encrypts media with Tink `StreamingAead`, writes a `SuppressionTombstoneEntity`, and deletes the cleartext rows from `TelephonyProvider`. Active `PROVIDER_BACKED` inbox messages remain in `TelephonyProvider` as required by Android default-SMS contracts.
- **Residual Risk**: Active `PROVIDER_BACKED` messages in the normal inbox are intentionally stored unencrypted by our app in Android's `TelephonyProvider` (protected by OS File-Based Encryption and UID sandboxing). Flash wear-leveling prevents guaranteed physical sector erasure after provider SQLite `DELETE`.
- **Verification Test**: `VaultTrashStateMachineIntegrationTest.smsAndGroupMms_allEightTransitions_preserveByteIdenticalEnvelopesAndZeroProviderCleartext`.

### T2. Silent Data Loss from AOSP `MmsProvider` Cascade Deletes or Mid-Write I/O Crash
- **Description**: Deleting a `pdu` row in AOSP `MmsProvider` triggers `part_cleanup` and `addr_cleanup` SQLite triggers and unlinks `_data` attachment files. A crash or `ENOSPC` mid-vault could destroy MMS photos or group recipients if provider rows are deleted too early.
- **Impact**: Critical — permanent loss of irreplaceable personal messages or attachments.
- **Attack Surface**: `ContentResolver.delete(content://mms/<id>)`, disk I/O during attachment encryption, asynchronous `ContentObserver` sync races.
- **Mitigation**: Strict write-ahead sequence: (1) full `pdu`/`addr`/`part` read, (2) Tink `StreamingAead` write + `FileDescriptor.sync()` + full decrypt SHA-256 read-back, (3) atomic SQLCipher `@Transaction` inserting envelope + `SuppressionTombstoneEntity`, (4) `TelephonyProvider` delete. Failures at steps 1–3 leave `TelephonyProvider` untouched and unlink temporary `.tink` files.
- **Residual Risk**: Hardware storage corruption affecting both app storage and system storage simultaneously.
- **Verification Test**: `VaultTrashStateMachineIntegrationTest.injectedIoFailureDuringTinkFlush_abortsProviderDeleteLeavingOriginalGroupMmsIntact` and `contentObserverAndReconciler_neverPruneVaultOrTrashItems_whilePruningExternallyDeletedInboxItems`.

### T3. Permanent Vault Loss on Biometric Enrollment Changes
- **Description**: Android Keystore keys created with `setUserAuthenticationRequired(true)` and `setInvalidatedByBiometricEnrollment(true)` become permanently unusable (`KeyPermanentlyInvalidatedException`) when a user enrolls a new fingerprint or resets lock-screen credentials.
- **Impact**: Critical — permanent cryptographic loss of the entire SQLCipher database and Tink attachment store.
- **Attack Surface**: `KeyGenParameterSpec` configuration in `:core:security`.
- **Mitigation**: `KeystoreMasterKeyPolicy.buildBiometricIndependentAesGcmSpec` explicitly enforces `userAuthenticationRequired = false` and `invalidatedByBiometricEnrollment = false`. Biometric/PIN lock is enforced in `VaultAuthSessionManager` at the session layer.
- **Residual Risk**: An attacker with root access on an unlocked device can extract Keystore-wrapped session keys from process memory (see T9).
- **Verification Test**: `SecurityKeyPolicyAndCryptoTest.keystoreSpec_ explicitlyDisablesUserAuthAndBiometricInvalidation`.

### T4. Hidden Vault/Trash Abandonment When Switching Default SMS App
- **Description**: Because `VAULT_OWNED` and `TRASH_OWNED` messages do not exist in `TelephonyProvider`, switching default SMS apps leaves those hidden messages invisible in the new SMS app.
- **Impact**: High — user believes hidden chats were lost after switching to another SMS app.
- **Attack Surface**: Default SMS role transitions (`RoleManager.ROLE_SMS`).
- **Mitigation**: Persistent `DefaultSmsRoleBanner` in Inbox whenever hidden items exist after role loss, plus the guided *"Restore hidden messages before switching default SMS app"* flow (`DefaultSmsOffboardingScreen`) that displays hidden thread/MMS counts and re-materializes selected chats into `TelephonyProvider` (or exports an E2E SAF backup) before launching the system picker.
- **Residual Risk**: If the user force-uninstalls the app via Android Settings without running offboarding or creating a backup, Android deletes `filesDir` and `databases`.
- **Verification Test**: `VaultAndRecycleBinComposeUiAndScreenshotTest.guidedOffboardingFlow_displaysHiddenCounts_restoresSelectedChatsBeforeLaunchingRolePicker`.

### T5. Backup Theft or Cloud Credential Compromise
- **Description**: Stolen local backup file or compromised Google account with access to Drive `appDataFolder`.
- **Impact**: High if plaintext; Low with strong passphrase E2EE.
- **Attack Surface**: `.psmsbak` files in SAF storage or Google Drive `appDataFolder`, Android Auto Backup / cloud extraction.
- **Mitigation**: `android:allowBackup="false"` and `data_extraction_rules.xml` exclude SQLCipher DB and Tink files from OS cloud/device-transfer backups. Explicit backups in `EncryptedBackupService` derive a 256-bit key via PBKDF2-HMAC-SHA256 (600,000 iterations, random 32-byte salt) and encrypt with AES-256-GCM (random 12-byte IV). Restoring `VAULT_OWNED` and `TRASH_OWNED` items writes directly to SQLCipher + Tink without inserting cleartext into `TelephonyProvider`.
- **Residual Risk**: Weak user-chosen passphrase below minimum strength recommendations.
- **Verification Test**: `EncryptedBackupVaultTrashTest.safAndDriveEncryptedBackup_roundTripsVaultAndTrashWithAttachments_withoutTouchingTelephonyProvider` and `wrongPassphraseOrTamperedCiphertext_failsIntegrityCheck`.

### T6. Notification, Search, Screenshot, Recents & Logging Leakage
- **Description**: Private Vault or Recycle Bin content leaking via status-bar notifications, lock-screen previews, FTS search results, Android Recents thumbnails, screenshots, or `Logcat`.
- **Impact**: Medium–High — shoulder-surfing or unintended exposure of private conversations.
- **Attack Surface**: `NotificationManager`, FTS4 table, Activity window flags, clipboard, debug logs.
- **Mitigation**:
  - `MessageNotificationPrivacyFilter` drops `VAULT_OWNED`, `TRASH_OWNED`, and vaulted-thread messages before notification construction.
  - `MessageSearchFtsEntity` and `MessageSearchRepository` index and return `PROVIDER_BACKED` rows exclusively.
  - `FlagSecureEffect` sets `WindowManager.LayoutParams.FLAG_SECURE` on `PrivateVaultScreen` (blocking screenshots and Recents thumbnails).
  - R8 strips debug logs in release builds, and structured code never logs message bodies or phone numbers.
- **Residual Risk**: Physical camera pointed at an unlocked screen while viewing Private Vault.
- **Verification Test**: `PrivacySearchNotificationAndArchitectureTest` and `VaultAndRecycleBinComposeUiAndScreenshotTest.privateVaultScreen_setsFlagSecureOnHostActivityWindow`.

### T7. Unintended Network Exfiltration & Malicious Dependencies
- **Description**: Third-party analytics/HTTP libraries exfiltrating SMS data over the internet.
- **Impact**: Critical — privacy violation.
- **Attack Surface**: Gradle dependencies and `android.permission.INTERNET`.
- **Mitigation**: Zero analytics/ad SDKs; architecture test scans all modules outside `:feature:backup` and fails the build if `HttpURLConnection`, `OkHttp`, `Retrofit`, `Ktor`, or `java.net.Socket` appear; `offline` product flavor removes `INTERNET` and `ACCESS_NETWORK_STATE` from the merged APK manifest completely.
- **Residual Risk**: Supply-chain compromise of core build toolchains (mitigated via pinned version catalog and license audit in `docs/DEPENDENCIES.md`).
- **Verification Test**: `PrivacySearchNotificationAndArchitectureTest.noNetworkClientImportsExistOutsideBackupModule` and `offlineFlavorManifest_omitsInternetPermission`.

### T8. Lost/Stolen Unrooted Device & Unauthorized Physical Access
- **Description**: Thief obtains unlocked or locked phone.
- **Impact**: High if phone and Vault are unlocked.
- **Attack Surface**: Lock screen, Private Vault UI, lock-screen notifications.
- **Mitigation**: Android File-Based Encryption protects data at rest before first unlock; `VaultAuthSessionManager` requires biometric or PIN authentication with exponential backoff (`5` failed attempts → increasing cooldown) and auto-locks on background/timeout.
- **Residual Risk**: Coerced biometric/PIN unlock.
- **Verification Test**: `SecurityKeyPolicyAndCryptoTest.vaultPinAndSessionGate_enforcesSaltedPbkdf2AndExponentialBackoff`.

### T9. Rooted Devices, App Tampering & Hostile Intents
- **Description**: Rooted OS process reading `/data/data/com.MySMSApp.privatesms/` or malicious app sending crafted `SMS_DELIVER` / `SENDTO` intents.
- **Impact**: High on rooted devices; Medium for malformed intents.
- **Attack Surface**: Exported default-SMS components (`SmsDeliverReceiver`, `MmsWapPushDeliverReceiver`, `HeadlessSmsSendService`, `MainActivity`).
- **Mitigation**: Every exported receiver/service enforces platform signature/privileged permissions (`BROADCAST_SMS`, `BROADCAST_WAP_PUSH`, `SEND_RESPOND_VIA_MESSAGE`) and validates intent actions/schemes safely.
- **Residual Risk**: On a rooted device, a root-privileged attacker can hook runtime memory while the database is open; we never claim protection against an active root adversary.
- **Verification Test**: Android Lint security checks (`lintStandardDebug`, `lintOfflineDebug`).
