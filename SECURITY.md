# Security Architecture & Threat Model

`MySMSApp` treats every SMS and MMS payload as sensitive personal/financial data. No system is "unhackable"; below are our concrete security controls, threat model, residual risks, and automated verification tests (Spec Section 5).

## 1. Core Security Controls

- **Encrypted App Database:** `PrivateSmsDatabase` uses SQLCipher 4 (`net.zetetic:sqlcipher-android`) encrypted with a random 256-bit key wrapped by an Android Keystore AES-256-GCM master key (`KeystoreDatabaseKeyProvider`). The Keystore key is **not** bound to biometric enrollment (`setUserAuthenticationRequired(false)`) to prevent `KeyPermanentlyInvalidatedException` data loss.
- **Honest System Provider Disclosure:** Android's system `Telephony.Mms` / `Telephony.Sms` provider is not encrypted by third-party default SMS apps; it relies on Android OS File-Based Encryption (FBE) and UID sandboxing.
- **Scoped Temporary Staging & Wipe:** Staged PDU files reside strictly in `cacheDir/mms_pdu_staging/`, exposed only via single-file `FileProvider` grants (`exported="false"`), overwritten with zeros + `fsync` (`SecureFileDeleter`) upon `PendingIntent` completion, and swept periodically by `StalePduCleanupWorker`.
- **Zero App-Process MMSC Network Surface:** `:core:telephony` contains zero HTTP sockets; the `offline` APK holds zero `INTERNET` permission.

## 2. Threat Model

| Threat | Impact | Attack Surface | Mitigation | Residual Risk | Verification Test |
|---|---|---|---|---|---|
| **Malformed / Hostile `WAP_PUSH_DELIVER` Payload** | Crash loop (DoS), OOM, or parser memory corruption | `WapPushDeliverReceiver`, `PduParser` | Strict 64 KiB push cap, `dataLength <= available()` check, part count cap (`<= 128`), `RuntimeException`/`AssertionError` boundary catch, MMSC scheme/host validation | Carrier MMSC returning syntactically valid spam MMS | `WapPushAndPduCodecTest` malformed/truncated/hostile fuzz tests |
| **Forged MMS Result Broadcasts** | Spoofing Sent/Downloaded state or deleting active staging files | `MmsTransferResultReceiver` | `android:exported="false"`, explicit component `PendingIntent`, 192-bit `SecureRandom` per-process `EXTRA_CALLBACK_TOKEN` verification | Privileged root process on rooted device | `PlatformMmsClientTest` unauthenticated callback rejection test |
| **Cross-App Reading of Staged PDU Files** | Exposure of outbound/inbound media or vCard in cache | `MmsFileProvider` | `<cache-path path="mms_pdu_staging/" />` only, `exported="false"`, single-file URI grant revoked immediately on callback + 30-min `WorkManager` sweep | OS radio process (`com.android.mms.service`) inherently reads PDU | `StagingAndCleanupTest` immediate + `WorkManager` sweep tests |
| **Diagnostic Log Leakage (PII / OTPs / Numbers)** | Exposure via `adb logcat` or bug reports | `PrivacySafeLogger`, adapted AOSP `mmslib` | `PrivacySafeLogger` redacts phone patterns, filenames, URIs, and prohibited keys; AOSP `Log.*` statements scrubbed; R8 strips `Log.v`/`Log.d` in release | Crash outside app boundary in OS framework | `PrivacySafeLoggerTest` & `WapPushAndPduCodecTest` log scan assertions |
| **Unauthorized Network Exfiltration** | Silent upload of SMS/MMS data | Third-party SDKs / HTTP clients | Zero analytics/ad SDKs; `:lint-checks` + `verifyHttpClientIsolation` block HTTP clients outside `:feature:backup`; `offline` APK strips `INTERNET` | User-installed spyware with Accessibility/root | `ForbiddenHttpClientDetectorTest`, `verifyMergedManifestPermissions` |
| **Lost / Stolen Unlocked Device & Backup Theft** | Unauthorized reading of messages or backups | Local storage, cloud Drive | `allowBackup="false"`, `dataExtractionRules` excluding DB/prefs, SQLCipher DB encryption, planned Argon2id/AES-256-GCM E2E backups & App Lock | System `Telephony` provider readable by other SMS-permissioned apps | Manifest & encryption key unit tests |
