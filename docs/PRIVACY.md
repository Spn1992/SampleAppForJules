# Technical Privacy Architecture (`docs/PRIVACY.md`)

## 1. Core Privacy Guarantees
1. **100% On-Device Processing & Intelligence**: All MMS PDU encoding/decoding, attachment compression, metadata persistence, message classification, TRAI sender parsing, OTP extraction, reminder scheduling, passbook accounting, offer mining, scam heuristics, and full-text search execute locally on the phone. Zero cloud AI/LLM APIs exist anywhere in the codebase.
2. **Zero Ads, Trackers, or Telemetry SDKs**: No Firebase Analytics, Crashlytics, Google Ads, Facebook SDK, Amplitude, Mixpanel, or third-party tracking libraries are permitted in `gradle/libs.versions.toml`.
3. **Verifiable Network Isolation**:
   - **`offline` product flavor**: Assembled with **zero `android.permission.INTERNET`**, **zero `android.permission.ACCESS_NETWORK_STATE`**, **zero `CHANGE_NETWORK_STATE`**, and **zero `FOREGROUND_SERVICE`** in the merged APK manifest, enforced by Android's OS kernel sandbox. MMS transfers still succeed because `SmsManager` communicates via binder IPC with Android's privileged telephony radio service over the carrier MMS APN.
   - **`standard` product flavor**: Network permissions and `OkHttp` exist **solely** in `:feature:backup` (`standardImplementation`) for optional user-enabled Google Drive (`drive.appdata`) encrypted backups. Custom Android Lint rule `ForbiddenHttpClientOutsideBackup` (`:lint-checks`) and Gradle tasks `./gradlew verifyNetworkIsolation` and `./gradlew verifyHttpClientIsolation` fail the build if any other module adds an HTTP client or network permission.

---

## 2. Honest Storage & System SMS Provider Disclosure (`SPEC.md` Section 5.1.4)
Android requires every Default SMS App to read and write standard SMS/MMS messages to the operating system's shared **Android Telephony Provider** (`content://sms`, `content://mms`, `content://mms-sms`) so users do not lose their message history if they switch messaging apps.

- **What `MySMSApp` encrypts directly**: Our private Room database (`privatesms_encrypted.db` — derived MMS/SMS metadata, categories, labels, rules, OTP metadata, reminders, financial transactions, search history, and Private Vault conversations) is encrypted at rest with **256-bit SQLCipher 4** wrapped by Android Keystore AES-256-GCM (`setUserAuthenticationRequired(false)`).
- **What `MySMSApp` cannot encrypt**: **The Android system Telephony SMS/MMS provider is managed by Android OS and is NOT encrypted by our SQLCipher key.** On modern devices (Android 8.0+), the system Telephony database relies on Android's OS-level File-Based Encryption (FBE) and UID sandboxing. Any other app to which you explicitly grant `READ_SMS` can read standard messages from Android's Telephony store. This disclosure is surfaced both here and on the in-app Privacy screen.

---

## 3. Data Minimisation & Leakage Prevention Controls

| Vector | Control |
|---|---|
| **MMS PDU Staging Files** | Staged exclusively in private `cacheDir/mms_pdu_staging/` via single-file `FileProvider` grants (`FLAG_GRANT_READ_URI_PERMISSION` / `FLAG_GRANT_WRITE_URI_PERMISSION`), overwritten/deleted immediately upon transfer callback, and swept periodically by `StalePduCleanupWorker`. |
| **Link Previews** | **Off by default** — automatic URL unfurling leaks sender links and client IP addresses to external servers. |
| **Unknown-Sender URLs** | Never auto-opened or auto-clickable; tapping shows the full unshortened target domain and requires explicit user confirmation. |
| **OTP Clipboard** | Never auto-copied on SMS arrival; copied only on explicit user tap; flagged with `ClipDescription.EXTRA_IS_SENSITIVE` (Android 13+) with optional timed clear. |
| **Lock-Screen Notifications** | Default `VISIBILITY_PRIVATE` with redacted public version; OTP codes hidden on lock screen by default; Private Conversations suppress previews completely. |
| **Diagnostic Logs & Crash Reports** | `:core:logging` (`PrivacySafeLogger` & `SensitiveDataRedactor`) and scrubbed AOSP PDU classes redact/omit OTPs, phone numbers, attachment filenames, content URIs, amounts, emails, and message bodies; release R8 strips `Log.d`/`Log.v`. |
| **OS Cloud Auto-Backup** | Disabled (`android:allowBackup="false"` + `dataExtractionRules` + `backupRules`); backups occur only via our E2E AES-256-GCM encrypted backup engine when configured by the user. |
| **Unencrypted Exports** | Exporting a conversation to plaintext PDF/TXT/CSV/JSON requires explicit warning confirmation and automatically redacts OTP codes as `••••••`. |
