# Technical Privacy Architecture (`docs/PRIVACY.md`)

## 1. Core Privacy Guarantees
1. **100% On-Device Intelligence**: Message classification, TRAI sender parsing, OTP extraction, reminder scheduling, multi-state Passbook accounting (RBI AutoPay lifecycle matching, RuPay Credit Card liability tracking, and internal transfer pairing), offer mining, scam heuristics, Vault/Trash state transitions, attachment encryption, and full-text search execute locally on the phone. Zero cloud AI/LLM APIs exist anywhere in the codebase.
2. **Zero Ads, Trackers, or Telemetry SDKs**: No Firebase Analytics, Crashlytics, Google Ads, Facebook SDK, Amplitude, Mixpanel, or third-party tracking libraries are permitted in `gradle/libs.versions.toml`.
3. **Verifiable Network Isolation**:
   - **`offline` product flavor**: Assembled with **zero `android.permission.INTERNET`** and **zero `android.permission.ACCESS_NETWORK_STATE`** in the merged APK manifest, enforced by Android's OS kernel sandbox.
   - **`standard` product flavor**: Network permissions and `OkHttp` exist **solely** in `:feature:backup` (`standardImplementation`) for optional user-enabled Google Drive (`drive.appdata`) encrypted backups. Automated task `./gradlew verifyNetworkIsolation` fails the build if any other module adds an HTTP client or network permission.
4. **Honest Passbook Balance Disclosure**: Every bank balance and RuPay credit limit is explicitly labeled `"as per last SMS on <date>"` — `MySMSApp` never polls live bank APIs, Account Aggregator feeds, or NPCI endpoints.

---

## 2. Honest Storage & System SMS Provider Disclosure (`SPEC.md` Section 5.1.4)
Android requires every Default SMS App to read and write standard active inbox SMS/MMS messages (`PROVIDER_BACKED`) to the operating system's shared **Android Telephony Provider** (`content://sms`, `content://mms`, `content://mms-sms`) so users do not lose their message history if they switch messaging apps.

- **Active Inbox (`PROVIDER_BACKED` — Android Telephony Provider)**: The system Telephony SMS/MMS provider is managed by Android OS and is **NOT** encrypted by our SQLCipher key. On modern devices (Android 8.0+), the system Telephony database relies on Android's OS-level File-Based Encryption (FBE) and UID sandboxing. Any other app to which you explicitly grant Default SMS role or `READ_SMS` can read `PROVIDER_BACKED` messages from Android's Telephony store. This disclosure is surfaced both here and in-app.
- **Private Vault (`VAULT_OWNED`), Recycle Bin (`TRASH_OWNED`) & Derived Intelligence (`SQLCipher` + `Tink`)**: Conversations locked in **Private Vault** or moved to **Recycle Bin** are removed from `TelephonyProvider` (including MMS `pdu`, `addr`, SMIL `part`, and `_data` attachment files) after durable encryption into our app-private **256-bit SQLCipher** database (`privatesms_encrypted.db`, Keystore AES-256-GCM wrapped with `setUserAuthenticationRequired(false)`) and **Google Tink `StreamingAead` (`AES256_GCM_HKDF_1MB`)** attachment store. Derived categories, scoped rules, reminders, search history, and multi-state Passbook financial transactions (retaining strictly masked `last4` account/card digits) are likewise encrypted at rest with SQLCipher. Other SMS apps cannot see `VAULT_OWNED` or `TRASH_OWNED` items unless you explicitly restore them via **Vault & Recycle Bin**.

### 2.1 Dual-Mode Custody: 30-Day Recycle Bin vs. Private Conversations Vault (`SPEC.md` Sections 4.1 & 5.1)
- **Recycle Bin (Soft-Delete Tombstone in `message_meta`)**:
  - Soft-deleted threads set `is_trashed = true`, `trashed_at`, and `purge_after` (`+30 days`) in SQLCipher so they are filtered out of inbox tabs and search immediately while **retaining their rows in Android's `TelephonyProvider`** during the 30-day recovery window.
  - **Truthful Disclosure**: The Recycle Bin displays a persistent disclosure banner explaining that trashed items remain in Android system storage for 30 days (so switching default SMS apps does not strand deleted messages) and therefore remain readable by OS backups or other apps granted `READ_SMS` until permanently deleted via **Delete permanently now** / **Empty now** or purged after 30 days by `ExpiredTrashPurgeWorker` while `MySMSApp` holds `ROLE_SMS`.
  - Restoring a soft-deleted item within 30 days flips `is_trashed = false` locally in SQLCipher with zero `TelephonyProvider` rewrites.
- **Private Conversations Vault (Full Encrypted Custody)**:
  - Moving a thread to Private Conversations requires explicit confirmation via the **Move to Private Vault?** sheet explaining that vaulted messages are removed from Android system storage and will not appear in other SMS apps unless unvaulted.
  - Before deleting any `content://sms` or `content://mms` rows, `MySMSApp` snapshots SMS fields and MMS `pdu`, `addr`, SMIL `part`, and Tink `AES256_GCM_HKDF_1MB`-encrypted `_data` blobs (`fd.sync()` flushed in `noBackupFilesDir/vault_media`), commits and verifies the SQLCipher envelope, and only then removes rows and `_data` files from `TelephonyProvider`.
  - Vaulted threads are exempt from `ContentObserver` pruning, protected by `FLAG_SECURE`, included in end-to-end encrypted `.psmsbak` SAF and Google Drive backups, and re-materialized back into `TelephonyProvider` when unvaulted.

---

## 3. Data Minimisation & Leakage Prevention Controls

| Vector | Control |
|---|---|
| **Hidden & Trashed Content Isolation** | `VAULT_OWNED` and `TRASH_OWNED` messages are strictly excluded from inbox FTS search (`MessageSearchRepository`) and status-bar notifications (`MessageNotificationPrivacyFilter`); `PrivateVaultScreen` enforces `WindowManager.LayoutParams.FLAG_SECURE`. |
| **Link Previews** | **Off by default** — automatic URL unfurling leaks sender links and client IP addresses to external servers. |
| **Unknown-Sender URLs** | Never auto-opened or auto-clickable; tapping shows the full unshortened target domain and requires explicit user confirmation. |
| **OTP Clipboard** | Never auto-copied on SMS arrival; copied only on explicit user tap; flagged with `ClipDescription.EXTRA_IS_SENSITIVE` (Android 13+) with optional timed clear. |
| **Lock-Screen Notifications** | Default `VISIBILITY_PRIVATE` with redacted public version; OTP codes hidden on lock screen by default; Private Conversations suppress previews completely. |
| **Passbook Balances & PANs** | One-tap `Hide balances` (`₹•••••`), `FLAG_SECURE` on Finance tab, and strict `last4` masking (`AccountMaskValidator`). |
| **Diagnostic Logs & Crash Reports** | `:core:logging` and `SafeLogger` redact OTPs, phone numbers, amounts, full account/PAN digits, and emails; release R8 strips `Log.d`/`Log.v`; crash/diagnostic export is strictly local and user-initiated with automatic redaction. |
| **OS Cloud Auto-Backup** | Disabled (`android:allowBackup="false"` + `dataExtractionRules` + `fullBackupContent`); backups occur only via our E2E AES-256-GCM encrypted backup engine when configured by the user. |
| **Unencrypted Exports** | Exporting a conversation to plaintext PDF/TXT/CSV/JSON requires explicit warning confirmation and automatically redacts OTP codes as `••••••`. |
