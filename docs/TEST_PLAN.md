# Test Plan & Manual Device Verification (`docs/TEST_PLAN.md`)

**Core QA Principle (`SPEC.md` Section 9)**: *Never mark a feature done because it compiles.*

## 1. Automated Test Pyramid

### 1.1 Architecture, Lint, Unit, Robolectric & Compose Tests
- **Bootstrap & Architecture Gates**:
  - `ArchitectureBootstrapVerificationTest` & `SecurityAndManifestGuardrailsTest` (`:app`): Verifies `SPEC.md` zero-bracket Section 0, lowercase `applicationId = com.mysmsapp.privatesms`, all 27 modules, all 18 Phase 1 docs, HTTP-client/permission isolation, `offline` merged manifest zero-`INTERNET` guarantee, Default SMS components, and backup exclusion rules.
  - `ForbiddenHttpClientDetectorTest` (`:lint-checks`): Verifies custom Android Lint rule blocks `okhttp3`, `retrofit2`, `io.ktor.client`, `HttpURLConnection`, and `AndroidHttpClient` outside `:feature:backup`.
- **Security, Database & Logging Suites**:
  - `KeystoreKeyPolicyTest` & `SecureFileDeleterTest` (`:core:security`): Verifies `userAuthenticationRequired == false`, rejects auth-bound SQLCipher master keys, validates AES-256-GCM wrap/unwrap + tamper detection, and verifies secure file overwrite/deletion.
  - `DatabaseBootstrapTest` & `EncryptedMmsDatabaseTest` (`:core:database`): Verifies `ALLOW_DESTRUCTIVE_MIGRATION == false` and encrypted Room metadata CRUD.
  - `SensitiveDataRedactorTest` & `PrivacySafeLoggerTest` (`:core:logging`): Verifies OTPs, phone numbers, currency amounts, emails, and URIs are scrubbed before logging.
- **MMS PDU Codec, Platform `SmsManager` IPC & Onboarding Suites**:
  - **PDU Composition & Parsing (`AospPduCodecTest`, `MmsPduCodecGoldenTest`, `MmsPduCodecFuzzTest`):** Adapted AOSP PDU round-trips and clean-room `WAP-209`/`WAP-230` golden fixtures (Jio/Airtel/Vi/BSNL, UTF-8/UTF-16 Indian scripts, SMIL XML, and 1,000+ malformed/length-bomb fuzz vectors).
  - **Malformed `WAP_PUSH_DELIVER` & Zero-PII Logs (`WapPushAndPrivacyLogTest`):** Null intent, wrong MIME type, empty/truncated/corrupt `"data"` byte arrays, oversized length headers, invalid `file://` contentLocation; verifies zero crashes and scans logs to confirm zero phone numbers, attachment names, or message text appear.
  - **Scoped `FileProvider` & Cleanup (`StagingAndCleanupTest`, `MmsStagingAndLifecycleRobolectricTest`):** Single-file URI generation under `cacheDir/mms_pdu_staging/`, immediate callback wipe/deletion, and periodic `WorkManager` `StalePduCleanupWorker` / `MmsStagedFilePruneWorker` sweep of stale `.pdu` files.
  - **Dual-SIM Routing (`DualSimRoutingTest`, `MmsTransportAndProviderRobolectricTest`):** API 31+ `SmsManager.createForSubscriptionId` and API 26–30 `getSmsManagerForSubscriptionId` fallback, plus Jio/Airtel dual-SIM `WAP_PUSH_DELIVER` subscription extraction.
  - **Carrier Config, Compression & `MMS_ERROR_*` Mapping (`CarrierCompressionAndErrorMapperTest`):** Downscales & JPEG-compresses oversized images to carrier byte/pixel bounds; maps all `MMS_ERROR_*` codes to retry states.
  - **Provider Persistence, Timestamps & Encrypted DB Sync (`MmsPersistenceAndSyncTest`, `EpochMillisAndRetentionTest`, `MmsTimestampProviderRobolectricTest`):** `Outbox` -> `Sent` transition, `NotificationInd` -> `RetrieveConf` replacement in `Inbox`, `DeliveryInd` status update, MMS seconds-to-millis normalization, and Room metadata sync.
  - **Guided Onboarding & Lost-Role Recovery (`InstallSourceAndOemSkinTest`, `TelephonyGuardAndInstallSourceTest`, `OnboardingViewModelTest`, `OnboardingComposeUiAndScreenshotTest`, `SettingsRecoveryTest`):** Sideload Restricted Settings unlock guidance, `RoleManager.ROLE_SMS` gating, and immediate cessation of Telephony reads on lost role.
- **Streaming Backup Cryptographic Suites**:
  - `BackupEnvelopeSecurityTest`, `DualSlotEnvelopeAndKdfTest`, `StreamingBackupIntegrationTest`, `StreamingBackupEngineTest`, `MmsRestoreFingerprintRobolectricTest`, and `BackupTransportPolicyTest`.
- **Planned Unit Suites (Phases 4–6)**:
  - TRAI `-P/-S/-T/-G` header parser & 5-layer classification determinism.
  - OTP extraction precision (positive 4–8 char codes vs negative amounts, dates, mobile numbers, account digits, 10-digit PNRs).
  - Financial extraction disambiguation (amount vs balance vs credit limit vs minimum due; failed/pending/refund states; twin Bank + UPI deduplication).
  - Room `MigrationTestHelper` verification across every schema version upgrade.

### 1.2 Synthetic Golden-File Corpus (`SPEC.md` Section 9)
- Stored in `src/test/resources/sms_samples/*.json` (**100% synthetic data only** — modelled on HDFC, ICICI, SBI, Axis, Kotak, PhonePe, GPay, Paytm, IRCTC, IndiGo, Air India, Amazon, Flipkart, Swiggy, BESCOM/MSEDCL electricity boards, Jio, Airtel, Vi, plus adversarial scam/negative samples).
- **Quality Target**: `≥ 95%` precision on OTPs and financial transactions; `0%` false-positive auto-deletion.
- **Private Samples Rule**: Owner's personal anonymised test samples belong **exclusively** under `sms_samples/private/` (gitignored via `.gitignore`). **Never commit real SMS messages.**

### 1.3 Static Security & Build Isolation Checks (CI)
```bash
./gradlew checkArchitectureGates verifyNetworkIsolation assembleStandardDebug assembleOfflineDebug verifyOfflineManifestNoInternet :app:verifyMergedManifestPermissions :lint-checks:test :domain:test :core:model:test testStandardDebugUnitTest testOfflineDebugUnitTest lintStandardDebug lintOfflineDebug
```

### 1.4 Instrumented, UI & Security Tests (Phases 3–8)
- `adb emu sms send <sender> "<text>"` end-to-end delivery → Telephony provider write → SQLCipher metadata sync → notification action (`Copy OTP`, `Reply`, `Mark Read`).
- SQLCipher at-rest encryption test: open `privatesms_encrypted.db` with standard unencrypted `SQLiteDatabase.openDatabase` and assert `SQLiteException` (`file is not a database`).
- Automated `logcat` scanner during test runs asserting zero synthetic OTP codes or message bodies appear in logs.
- Scheduled message reboot recovery test confirming stuck `SENDING` messages transition to `NEEDS_ATTENTION` and are never transmitted twice.

---

## 2. Step-by-Step Manual Phone Verification Checklist (`Android 8.0 – 15`, Dual-SIM `Jio + Airtel`)

1. **Build and Install Both Debug Flavors (or `offline` APK)**:
   ```bash
   ./gradlew assembleStandardDebug assembleOfflineDebug
   adb install -r app/build/outputs/apk/standard/debug/app-standard-debug.apk
   adb install -r app/build/outputs/apk/offline/debug/app-offline-debug.apk
   ```
   *(Because `offline` uses `.offline` suffix and `debug` uses `.debug`, both `com.mysmsapp.privatesms.debug` and `com.mysmsapp.privatesms.offline.debug` coexist cleanly.)*
2. **Verify Zero `INTERNET` & Zero Forbidden Permissions on Device**:
   ```bash
   adb shell dumpsys package com.mysmsapp.privatesms.offline.debug | grep -E "INTERNET|FOREGROUND_SERVICE|CHANGE_NETWORK_STATE"
   # Expected output: empty (zero matches)
   ```
3. **Verify Guided Onboarding & Default SMS Role**:
   - Launch **MySMSApp (Offline)**, complete onboarding (unlocking Restricted Settings if sideloaded via browser/file manager on Android 13–15), and tap **Set as Default SMS App**, granting `ROLE_SMS`.
4. **Outbound Media & Group MMS**:
   - Send a high-resolution photo (> 3 MB), a `.vcf` vCard, and a multi-recipient group MMS over your chosen SIM (e.g., Airtel or Jio) with Wi-Fi off / mobile data enabled. Confirm compression under carrier limit and transition from `Outbox` to `Sent`.
5. **Inbound Dual-SIM MMS**:
   - Send an MMS from another phone to SIM 2 on a dual-SIM phone. Confirm `WAP_PUSH_DELIVER` parses the header, downloads the attachment on SIM 2, removes the staged `.pdu` file from `cache/mms_pdu_staging/`, and displays actionable APN/data guidance if mobile data is toggled off.
6. **Upcoming Phase 3–6 Verifications**:
   - Multipart Hindi + English SMS threads, TRAI `-T/-P/-S/-G` sorting, OTP sensitive clipboard copy, Passbook twin-SMS deduplication, reboot survival of reminders, and E2E backup/restore to a second phone.
