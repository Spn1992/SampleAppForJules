# Privacy Architecture

1. **100% On-Device Processing:** All MMS PDU encoding/decoding, attachment compression, and metadata persistence execute locally on the phone.
2. **Network Isolation:** Zero analytics SDKs, ad SDKs, or cloud AI endpoints exist. Custom lint rule `ForbiddenHttpClientOutsideBackup` and `./gradlew verifyHttpClientIsolation` fail the build if any HTTP client enters `:core:telephony` or any module outside `:feature:backup`.
3. **Offline Build Flavor:** The `offline` APK removes `android.permission.INTERNET` and `android.permission.ACCESS_NETWORK_STATE`. MMS transfers still succeed because `SmsManager` communicates via binder IPC with Android's privileged telephony radio service over the carrier MMS APN.
4. **System Provider Honesty:** Android's system `Telephony.Mms` / `Telephony.Sms` store is not encrypted by `MySMSApp`; it is protected by Android OS File-Based Encryption (FBE) and UID sandboxing. Derived app metadata in `PrivateSmsDatabase` is encrypted at rest using SQLCipher 4.
5. **Log Redaction:** `PrivacySafeLogger` and scrubbed AOSP PDU classes omit phone numbers, attachment filenames, content URIs, OTPs, and message bodies from diagnostic logs.
