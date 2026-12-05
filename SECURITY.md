# Security Architecture & Threat Model (`SECURITY.md`)

Every SMS and MMS message handled by MySMSApp (OTPs, banking alerts, UPI transactions, travel bookings, personal photos, and private conversations) is treated as high-sensitivity data. No system is "100% secure" or "unhackable"; this document specifies concrete cryptographic controls, platform boundaries, residual risks, and automated verification tests.

---

## 1. Cryptographic & Key Management Summary

| Asset | Protection Mechanism | Biometric Binding | Notes |
|---|---|---|---|
| App Database (`privatesms_encrypted.db`) | Room + SQLCipher (`net.zetetic:sqlcipher-android:4.6.1`) with 256-bit random key wrapped by Android Keystore AES-256-GCM (`StrongBox` preferred when available) | `userAuthenticationRequired = false` | Prevents `KeyPermanentlyInvalidatedException` when user adds/removes fingerprints |
| Vault & Trash MMS Attachments (`filesDir/vault_attachments/*.tink`) | Google Tink `StreamingAead` (`AES256_GCM_HKDF_1MB`) with per-part AAD (`mmsPart:<metaId>:<seq>:<ct>`), flushed via `fd.sync()` and verified via SHA-256 read-back | `userAuthenticationRequired = false` | Supports multi-megabyte video/image parts without loading full media into heap |
| Vault Session Gate | AndroidX Biometric + salted PBKDF2-HMAC-SHA256 (210,000 iterations) PIN hash with exponential throttling (`VaultAuthSessionManager`) | UI/session gate only | Decoupled from storage encryption keys so credential updates never destroy data |
| Streaming SAF & Drive Backups (`.psmsbak`) | Tink `StreamingAead` (`AES256_GCM_HKDF_1MB`) random 256-bit DEK wrapped in dual slots: Slot 1 Argon2id v1.3 (`m=64 MiB, t=3, p=2`, fallback PBKDF2 600k) passphrase KEK + Slot 2 HKDF-SHA256 256-bit Crockford Base32 recovery key KEK + `HMAC_SHA256_256BITTAG` header key commitment | N/A (user passphrase + printable recovery key) | Streamed in bounded `1 MiB` buffers (`<= 256 MiB` heap) with post-backup & pre-restore SHA-256 verification |

---

## 2. Streaming Backup & Vault Cryptographic Architecture

### 2.1 Streaming AEAD (`AES256_GCM_HKDF_1MB`) vs. Single-Shot AEAD
- `:core:security` registers `StreamingAeadConfig.register()` and uses `PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB` both for app-private Vault/Trash MMS `.tink` files (`TinkStreamingAttachmentCrypto`) and for multi-hundred-megabyte backup archives (`StreamingBackupEngine`), bounding heap buffers to `1 MiB` and zeroizing temporary buffers in `finally`.

### 2.2 Dual-Slot Key Wrapping, Argon2id & Header Key Commitment (`HMAC_SHA256_256BITTAG`)
- **Slot 1 (User Passphrase KEK)**: `com.lambdapioneer.argon2kt:argon2kt:1.6.0` (`Argon2Mode.ARGON2_ID`, `m = 65,536 KiB`, `t = 3`, `p = 2`), with automatic RFC 9106-identical pure-JVM fallback (`org.bouncycastle.crypto.generators.Argon2BytesGenerator`) and last-resort `PBKDF2WithHmacSHA256` (`600,000` iterations), guarded against KDF parameter downgrade attacks.
- **Slot 2 (256-bit Printable Recovery Key KEK)**: `52`-character Crockford Base32 recovery key (`RecoveryKey.generate()`) stretched with HKDF-SHA256 and an independent `16`-byte salt.
- **Header Key Commitment**: `DualSlotEnvelopeManager` computes a `PredefinedMacParameters.HMAC_SHA256_256BITTAG` tag over the canonical dual-slot header prefix using a DEK-derived MAC key and binds the entire header as `StreamingAead` `associatedData`, preventing cross-slot tampering and split-view envelopes.

### 2.3 Write-Ahead Vault/Trash State Machine & Suppression Tombstones
- Transitioning an SMS or Group MMS to `VAULT_OWNED` or `TRASH_OWNED` snapshots full SMS/MMS `pdu`/`addr`/`part` rows into SQLCipher, streams & `fd.sync()`s each binary part into `.tink` ciphertext with decrypt SHA-256 read-back, and commits `SuppressionTombstoneEntity` atomically **before** deleting cleartext rows from `TelephonyProvider`. Any I/O or DB error aborts prior to touching `TelephonyProvider`.

### 2.4 Android 15+ 16 KB Page-Size Native Hardening
- Native dependencies (`net.zetetic:sqlcipher-android:4.6.1`, `com.lambdapioneer.argon2kt:argon2kt:1.6.0`, and `com.google.ai.edge.litert:litert:2.4.1`) are audited by `./gradlew verifyNative16KbAlignment` to enforce `0x4000` (`16,384`-byte) ELF `PT_LOAD` alignment across `arm64-v8a` and `x86_64`.

---

## 3. Threat Model (`SPEC.md` Section 5.4)

| Threat | Description & Attack Surface | Impact | Mitigation | Residual Risk | Verification Test |
|---|---|---|---|---|---|
| **Cleartext Exposure of Vault/Trash in `TelephonyProvider`** | Shared `content://sms` and `content://mms` readable by new default SMS apps or role holders if messages are only hidden via a flag. | High — hidden or deleted chats exposed when switching SMS apps. | `VaultTrashStateMachine` archives envelopes in SQLCipher + Tink `.tink` files, writes `SuppressionTombstoneEntity`, and deletes cleartext from `TelephonyProvider`. | Active `PROVIDER_BACKED` inbox messages remain in `TelephonyProvider` per Android default-SMS contracts (protected by OS FBE). | `VaultTrashStateMachineIntegrationTest` |
| **Silent Data Loss on AOSP MMS Cascade Delete / Mid-Write Crash** | Deleting a `pdu` row triggers `part_cleanup`/`addr_cleanup` and unlinks `_data` files; `ENOSPC` mid-vault could lose media. | Critical — permanent data loss. | Strict write-ahead sequence (`fd.sync()` + SHA-256 decrypt read-back + SQLCipher `@Transaction` before provider delete). | Simultaneous hardware failure of system and app storage. | `VaultTrashStateMachineIntegrationTest` |
| **Permanent Vault Loss on Biometric Enrollment Changes** | Keystore keys bound to biometric enrollment throw `KeyPermanentlyInvalidatedException` when fingerprints change. | Critical — permanent loss of SQLCipher DB & Tink files. | `KeystoreMasterKeyPolicy` enforces `userAuthenticationRequired = false` and `invalidatedByBiometricEnrollment = false`; biometric/PIN enforced at session layer (`VaultAuthSessionManager`). | Rooted device runtime memory inspection (see below). | `SecurityKeyPolicyAndCryptoTest` |
| **Hidden Chat Abandonment When Switching Default SMS App** | `VAULT_OWNED` / `TRASH_OWNED` items are absent from `TelephonyProvider` and invisible to other SMS apps. | High — user thinks hidden messages vanished. | `DefaultSmsRoleBanner` + guided `DefaultSmsOffboardingScreen` re-materializes selected chats to `TelephonyProvider` (or exports SAF backup) before launching system role picker. | Force-uninstall from OS Settings without running offboarding or backup deletes app storage. | `VaultAndRecycleBinComposeUiAndScreenshotTest` |
| **Backup Theft (Local SAF File)** | Attacker obtains exported `.psmsbak` file from external storage. | High if plaintext; Low with Argon2id + Tink E2EE. | Tink `AES256_GCM_HKDF_1MB` + Argon2id (`64 MiB`) Slot 1 + 256-bit Recovery Key Slot 2 + `HMAC_SHA256_256BITTAG` header commitment; `allowBackup="false"`. | Weak user passphrase overriding strength guidance (mitigated by Argon2id memory-hard cost). | `DualSlotEnvelopeAndKdfTest`, `StreamingBackupEngineTest`, `EncryptedBackupVaultTrashTest` |
| **Cloud Credential Compromise (Google Account)** | Compromised Google account accessing Drive `appDataFolder` or uploading truncated/corrupted archive. | Read/tamper with cloud backups. | On-device E2EE (`drive.appdata` scope only); pre-verified atomic restore rejects truncated/tampered streams before any DB write; `offline` flavor omits `INTERNET`. | Attacker with Drive access can delete cloud files (mitigated by local SAF backups). | `StreamingBackupEngineTest`, `EncryptedBackupVaultTrashTest` |
| **Notification, Search, Screenshot & Logging Leakage** | Vault/Trash content leaking to notifications, FTS search, Recents thumbnails, or `logcat`. | Medium–High — shoulder-surfing or unintended disclosure. | `MessageNotificationPrivacyFilter` & `MessageSearchRepository` exclude `VAULT_OWNED`/`TRASH_OWNED`; `FlagSecureScreenEffect` sets `FLAG_SECURE`; `RecoveryKey.toString()` redacts secret. | Physical camera pointed at unlocked screen. | `PrivacySearchNotificationAndArchitectureTest`, `VaultAndRecycleBinComposeUiAndScreenshotTest` |
| **Unintended Network Exfiltration & Native Binary Misalignment** | Analytics/HTTP SDKs outside `:feature:backup` or 4 KB misaligned JNI `.so` libraries on Android 15+. | Critical privacy violation or crash on 16 KB page-size kernels. | Architecture test bans HTTP/socket clients outside `:feature:backup`; `offline` flavor strips `INTERNET`; `verifyNative16KbAlignment` audits all native AARs. | Upstream zero-day prior to patch release. | `PrivacySearchNotificationAndArchitectureTest`, `verifyNative16KbAlignment` |
| **Rooted Devices & Hostile Intents** | Rooted OS inspecting `/data/data` or crafted `SMS_DELIVER` / `SENDTO` intents. | High on rooted devices. | Exported default-SMS components require `BROADCAST_SMS`, `BROADCAST_WAP_PUSH`, `SEND_RESPOND_VIA_MESSAGE`; `SecretMemory.zeroize` wipes transient key buffers. | Root adversary has kernel access to live RAM; app never claims root immunity. | `DualSlotEnvelopeAndKdfTest`, Android Lint |
