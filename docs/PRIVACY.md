# Privacy Architecture (`docs/PRIVACY.md`)

## 1. Core Privacy Guarantees

1. **100% On-Device Processing**: All message indexing, state transitions, and attachment encryption run locally on the phone. There are zero analytics SDKs, crash-reporting clouds, ad networks, or cloud AI APIs.
2. **Honest Storage Disclosure**:
   - **Active Inbox (`PROVIDER_BACKED`)**: Stored in Android's shared `TelephonyProvider` (`content://sms`, `content://mms`) as required of every Android default SMS app. Android protects `TelephonyProvider` via OS File-Based Encryption (FBE) and app sandboxing, **not** app-specific encryption. Any app you subsequently grant Default SMS role or SMS read permissions can read `PROVIDER_BACKED` messages.
   - **Private Vault (`VAULT_OWNED`) & Recycle Bin (`TRASH_OWNED`)**: Removed from `TelephonyProvider` (including MMS `pdu`, `addr`, SMIL `part`, and `_data` attachment files) and stored exclusively in our app-private SQLCipher database + Google Tink `StreamingAead` (`AES256_GCM_HKDF_1MB`) encrypted files. Other SMS apps cannot see them unless you explicitly restore them via **Vault & Recycle Bin**.
3. **Strict Isolation of Hidden Content**:
   - `VAULT_OWNED` and `TRASH_OWNED` messages are excluded from inbox FTS search (`MessageSearchRepository`), status-bar notifications (`MessageNotificationPrivacyFilter`), and Android OS cloud/device-transfer backups (`allowBackup="false"`, `data_extraction_rules.xml`).
   - `PrivateVaultScreen` enforces `WindowManager.LayoutParams.FLAG_SECURE` to block screenshots and hide content from the Android Recents switcher.
4. **Verifiable Offline Flavor**:
   - In the `standard` flavor, `INTERNET` is restricted by automated build tests exclusively to `:feature:backup` (HTTPS Google Drive `appDataFolder` for user-encrypted `.psmsbak` archives).
   - The `offline` flavor omits `android.permission.INTERNET` from the APK manifest altogether so the Android OS kernel enforces zero network access.
5. **Zero Sensitive Logging**:
   - Message bodies, sender phone numbers, contact names, search queries, and OTPs are never written to `Logcat` or diagnostic exports.
