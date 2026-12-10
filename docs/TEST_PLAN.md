# Test Plan & Manual Device Verification (`docs/TEST_PLAN.md`)

**Core QA Principle (`SPEC.md` Section 9)**: *Never mark a feature done because it compiles.*

## 1. Automated Test Pyramid

### 1.1 Architecture, Lint, Unit, Robolectric & Compose Tests — `./gradlew test`
- **Active & Passing Across All 27 Modules + `:lint-checks`**:
  - **`:app` (`ArchitectureBootstrapVerificationTest`, `SecurityAndManifestGuardrailsTest`, `PrivacySearchNotificationAndArchitectureTest`)**:
    - Verifies `SPEC.md` zero-bracket Section 0, lowercase `applicationId = com.mysmsapp.privatesms`, all 27 modules, all 18 Phase 1 docs, non-backup HTTP-client/permission isolation, `offline` merged manifest zero-`INTERNET` guarantee, Default SMS manifest receivers/services, and exclusion of `VAULT_OWNED` / `TRASH_OWNED` items from FTS search and notifications.
  - **`:lint-checks` (`ForbiddenHttpClientDetectorTest`)**:
    - Verifies custom Android Lint rule blocks `okhttp3`, `retrofit2`, `io.ktor.client`, `HttpURLConnection`, and `AndroidHttpClient` outside `:feature:backup`.
  - **`:core:security` (`KeystoreKeyPolicyTest`, `SecurityKeyPolicyAndCryptoTest`, `SecureFileDeleterTest`, `BackupEnvelopeSecurityTest`)**:
    - Verifies Android Keystore `KeyGenParameterSpec` enforces `userAuthenticationRequired = false` and `invalidatedByBiometricEnrollment = false`.
    - Verifies Tink `StreamingAead` (`AES256_GCM_HKDF_1MB`) streaming encrypt/decrypt round-trip, tampered-byte detection, AAD mismatch rejection, `IOException` cleanup when `FileDescriptor.sync()` fails, and secure file overwrite/deletion.
    - Verifies `VaultAuthSessionManager` PBKDF2-HMAC-SHA256 PIN verification, exponential lockout backoff, and dual-slot Argon2id/recovery-key backup envelope wrapping.
  - **`:core:database` (`DatabaseBootstrapTest`, `DatabaseMigrationTest`, `EncryptedMmsDatabaseTest`)**:
    - Verifies `ALLOW_DESTRUCTIVE_MIGRATION == false`, validates Room `MIGRATION_1_2` / `MIGRATION_2_3` non-destructive schema upgrades, and tests encrypted Room MMS metadata CRUD.
  - **`:core:telephony` (`AospPduCodecTest`, `WapPushAndPrivacyLogTest`, `StagingAndCleanupTest`, `DualSimRoutingTest`, `CarrierCompressionAndErrorMapperTest`, `MmsPersistenceAndSyncTest`, `VaultTrashStateMachineIntegrationTest`, `TelephonyGuardAndInstallSourceTest`, `EpochMillisAndRetentionTest`, `MmsTimestampProviderRobolectricTest`, `MmsPduCodecGoldenTest`, `MmsPduCodecFuzzTest`, `MmsStagingAndLifecycleRobolectricTest`, `MmsTransportAndProviderRobolectricTest`)**:
    - Verifies adapted AOSP PDU round-trips, clean-room `WAP-209`/`WAP-230` golden fixtures (Jio/Airtel/Vi/BSNL, UTF-8/UTF-16 Indian scripts, SMIL XML, 1,000+ malformed/length-bomb fuzz vectors), malformed `WAP_PUSH_DELIVER` zero-crash & zero-PII log guarantees, scoped single-file `FileProvider` staging & `StalePduCleanupWorker` cleanup, API 26–35 dual-SIM `SmsManager` routing, carrier image compression & `MMS_ERROR_*` mapping, and `Telephony.Mms` + encrypted Room sync.
    - Simulates AOSP `TelephonyProvider` (`sms`, `pdu`, `addr`, `part`, `_data`) including `MmsProvider` cascade deletes on `pdu` removal across all 8 Vault/Trash state transitions (`PROVIDER_BACKED <-> VAULT_OWNED`, `PROVIDER_BACKED <-> TRASH_OWNED`, `VAULT_OWNED <-> TRASH_OWNED`, `TRASH_OWNED -> PURGED`, `VAULT_OWNED -> PURGED`), mid-encryption `IOException` rollback safety, `SuppressionTombstoneEntity` sync reconciliation, and 30-day `TrashPurgeWorker` expiry.
  - **`:feature:onboarding` (`OnboardingViewModelTest`, `OnboardingComposeUiAndScreenshotTest`, `RestrictedSettingsInstrumentationTest` + `verify_restricted_onboarding.sh --self-test`)**:
    - Verifies restricted-settings unlock state machine, 48dp touch targets, and TalkBack semantics across standard and sideloaded flows.
  - **`:feature:backup` (`StreamingBackupIntegrationTest`, `StreamingBackupEngineTest`, `EncryptedBackupVaultTrashTest`, `MmsRestoreFingerprintRobolectricTest`, `BackupTransportPolicyTest`)**:
    - Verifies constant-heap streaming encryption (260 MiB under `-Xmx256m`), canonical SMS/MMS restore deduplication, and SAF + HTTPS Google Drive (`appDataFolder`) E2EE backup/restore round-trip of `VAULT_OWNED` and `TRASH_OWNED` SMS + Group MMS attachments without writing cleartext to `TelephonyProvider`.
  - **`:feature:settings` (`VaultAndRecycleBinComposeUiAndScreenshotTest`, `SettingsRecoveryTest`)**:
    - Interactive Compose UI + Roborazzi tests for `Vault & Recycle Bin`, `Private Vault` (`FLAG_SECURE` verified), `Recycle Bin`, `DefaultSmsRoleBanner`, lost-role Settings recovery, and guided *"Restore hidden messages before switching default SMS app"* offboarding flow.
  - **`:core:logging` (`SensitiveDataRedactorTest`, `PrivacySafeLoggerTest`)** & remaining `:core:*`, `:domain`, `:intelligence:*`, and `:feature:*` contract tests.
- **Planned Unit Suites (Phases 4–5)**:
  - TRAI `-P/-S/-T/-G` header parser & 5-layer classification determinism.
  - OTP extraction precision (positive 4–8 char codes vs negative amounts, dates, mobile numbers, account digits, 10-digit PNRs).
  - Financial extraction disambiguation (transaction amount vs available balance vs credit limit vs minimum due; failed/pending/refund states; twin Bank + UPI deduplication).

### 1.2 Synthetic Golden-File Corpus (`SPEC.md` Section 9)
- Stored in `src/test/resources/sms_samples/*.json` (**100% synthetic data only** — modelled on HDFC, ICICI, SBI, Axis, Kotak, PhonePe, GPay, Paytm, IRCTC, IndiGo, Air India, Amazon, Flipkart, Swiggy, BESCOM/MSEDCL electricity boards, Jio, Airtel, Vi, plus adversarial scam/negative samples).
- **Quality Target**: `≥ 95%` precision on OTPs and financial transactions; `0%` false-positive auto-deletion.
- **Private Samples Rule**: Owner's personal anonymised test samples belong **exclusively** under `sms_samples/private/` (gitignored via `.gitignore`). **Never commit real SMS messages.**

### 1.3 Static Security, 16 KB ELF & Build Isolation Checks (CI)
```bash
./gradlew \
  checkArchitectureGates \
  verifyNetworkIsolation \
  verifyNative16KbAlignment \
  :app:assembleStandardDebug \
  :app:assembleOfflineDebug \
  verifyOfflineManifestNoInternet \
  :app:verifyMergedManifestPermissions \
  :lint-checks:test \
  :domain:test \
  :core:model:test \
  testStandardDebugUnitTest \
  testOfflineDebugUnitTest \
  lintStandardDebug \
  lintOfflineDebug
./scripts/ci/verify_restricted_onboarding.sh --self-test
```
- `checkArchitectureGates` / `verifyNetworkIsolation`: Fails build if any module outside `:feature:backup` (`standard` flavor) imports HTTP/socket clients or declares `INTERNET`, or if any module adds analytics/ad/cloud-AI dependencies.
- `verifyNative16KbAlignment`: Verifies every bundled `.so` ELF `PT_LOAD` segment meets Android 15 16 KB alignment (`>= 0x4000`).
- `verifyOfflineManifestNoInternet` / `:app:verifyMergedManifestPermissions`: Inspects merged `offline` manifests to prove zero `android.permission.INTERNET`, `CHANGE_NETWORK_STATE`, or `FOREGROUND_SERVICE` entries exist.

---

## 2. Step-by-Step Manual Phone Verification Checklist (`Android 8.0 – 15`, Dual-SIM `Jio + Airtel`)

### 2.1 Build, Flavor, Permission & MMS Check
1. **Build & Install Side-by-Side Debug Flavors**:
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

### 2.2 Vault, Recycle Bin & Guided Offboarding Check
1. Open **Vault & Recycle Bin** and confirm the zero-cleartext assurance card, Private Vault card, Recycle Bin card, and amber default-SMS offboarding card render cleanly.
2. Lock a conversation containing both SMS and photo MMS into **Private Vault**:
   - Confirm the thread disappears from main Inbox and Search.
   - Unlock **Private Vault** and verify screenshot capture is blocked (`FLAG_SECURE`).
3. Tap **Restore or backup before switching** on the offboarding card:
   - Verify hidden Vault and Recycle Bin thread/MMS counts match.
   - Restore selected threads and confirm they reappear in Android's system SMS store before switching the default SMS app.
