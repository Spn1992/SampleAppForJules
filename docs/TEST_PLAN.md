# Test Plan & Manual Device Verification (`docs/TEST_PLAN.md`)

**Core QA Principle (`SPEC.md` Section 9)**: *Never mark a feature done because it compiles.*

## 1. Automated Test Pyramid

### 1.1 Unit & Architecture Tests (JUnit 5 + MockK + Turbine) — `./gradlew test`
- **Currently Active in Bootstrap**:
  - `ArchitectureBootstrapVerificationTest` (`:app`): Verifies `SPEC.md` zero-bracket Section 0, lowercase `applicationId = com.mysmsapp.privatesms`, all 27 modules, all 18 Phase 1 docs, non-backup HTTP-client/permission isolation, and `offline` merged manifest zero-`INTERNET` guarantee.
  - `KeystoreKeyPolicyTest` (`:core:security`): Verifies `userAuthenticationRequired == false`, rejects auth-bound SQLCipher master keys, and validates AES-256-GCM wrap/unwrap + 1-bit ciphertext tamper detection (`AEADBadTagException`).
  - `SensitiveDataRedactorTest` (`:core:logging`): Verifies OTPs, phone numbers, currency amounts, and emails are scrubbed before logging.
  - `DatabaseBootstrapTest` (`:core:database`): Verifies `ALLOW_DESTRUCTIVE_MIGRATION == false`.
  - `CoreModelsTest`, `AppResultTest`, `NotificationChannelSpecTest`, `GetBootstrapMetadataUseCaseTest`, `BackupTransportPolicyTest`, and intelligence/feature contract tests across all 27 modules.
  - `MmsPduCodecGoldenTest` & `MmsPduCodecFuzzTest` (`:core:telephony`): Verifies clean-room `WAP-209` (`Send.req`, `Send.conf`, `Notification.ind`, `NotifyResp.ind`, `Retrieve.conf`, `Acknowledge.ind`, `Delivery.ind`) and `WAP-230` WSP round-trips, UTF-8/UTF-16 Indian scripts, SMIL XML generation, Jio/Airtel/Vi/BSNL gateway fixtures, and 1,000+ malformed/length-bomb fuzz inputs with strict memory bounds.
  - `MmsStagingAndLifecycleRobolectricTest` & `MmsTransportAndProviderRobolectricTest` (`:core:telephony`): Verifies single-file `FileProvider` staging & immediate `PendingIntent` deletion, `WorkManager` orphan pruning, dual-SIM `SmsManager` routing, `Telephony.Mms` (`/addr`, `/part`) persistence, carrier size-cap enforcement, `MMS_ERROR_*` actionable error states, and zero PII in logs.
- **Planned Unit Suites (Phases 3–6)**:
  - TRAI `-P/-S/-T/-G` header parser & 5-layer classification determinism.
  - OTP extraction precision (positive 4–8 char codes vs negative amounts, dates, mobile numbers, account digits, 10-digit PNRs).
  - Financial extraction disambiguation (transaction amount vs available balance vs credit limit vs minimum due; failed/pending/refund states; twin Bank + UPI deduplication).
  - E2E Backup cryptography (Argon2id/PBKDF2 key derivation, AES-256-GCM round-trip, wrong passphrase rejection, truncated/tampered header detection).
  - Room `MigrationTestHelper` verification across every schema version upgrade.

### 1.2 Synthetic Golden-File Corpus (`SPEC.md` Section 9)
- Stored in `src/test/resources/sms_samples/*.json` (**100% synthetic data only** — modelled on HDFC, ICICI, SBI, Axis, Kotak, PhonePe, GPay, Paytm, IRCTC, IndiGo, Air India, Amazon, Flipkart, Swiggy, BESCOM/MSEDCL electricity boards, Jio, Airtel, Vi, plus adversarial scam/negative samples).
- **Quality Target**: `≥ 95%` precision on OTPs and financial transactions; `0%` false-positive auto-deletion.
- **Private Samples Rule**: Owner's personal anonymised test samples belong **exclusively** under `sms_samples/private/` (gitignored via `.gitignore`). **Never commit real SMS messages.**

### 1.3 Static Security & Build Isolation Checks (CI)
```bash
./gradlew verifyNetworkIsolation assembleStandardDebug assembleOfflineDebug verifyOfflineManifestNoInternet test lintStandardDebug
```
- `verifyNetworkIsolation`: Fails build if any module outside `:feature:backup` (`standard` flavor) imports HTTP/socket clients or declares `INTERNET`, or if any module adds analytics/ad/cloud-AI dependencies.
- `verifyOfflineManifestNoInternet`: Inspects merged `offline` manifests to prove zero `android.permission.INTERNET` entries exist.

### 1.4 Instrumented, UI & Security Tests (Phases 3–8)
- `adb emu sms send <sender> "<text>"` end-to-end delivery → Telephony provider write → SQLCipher metadata sync → notification action (`Copy OTP`, `Reply`, `Mark Read`).
- SQLCipher at-rest encryption test: open `privatesms_encrypted.db` with standard unencrypted `SQLiteDatabase.openDatabase` and assert `SQLiteException` (`file is not a database`).
- Automated `logcat` scanner during test runs asserting zero synthetic OTP codes or message bodies appear in logs.
- Scheduled message reboot recovery test confirming stuck `SENDING` messages transition to `NEEDS_ATTENTION` and are never transmitted twice.

---

## 2. Step-by-Step Manual Phone Verification Checklist (`Android 14 + Airtel`)

### Phase 1 / Phase 2 Bootstrap Checklist (Current Milestone)
1. **Verify Build & Flavors on Developer Machine**:
   ```bash
   ./gradlew assembleStandardDebug assembleOfflineDebug test
   ```
   Confirm `BUILD SUCCESSFUL` and inspect APKs under:
   - `app/build/outputs/apk/standard/debug/app-standard-debug.apk`
   - `app/build/outputs/apk/offline/debug/app-offline-debug.apk`
2. **Verify `offline` APK Has Zero Internet Permission**:
   ```bash
   $ANDROID_HOME/build-tools/35.0.0/aapt2 dump permissions app/build/outputs/apk/offline/debug/app-offline-debug.apk
   ```
   Confirm `android.permission.INTERNET` is **absent** from the output.
3. **Install Both Debug Flavors Side-by-Side on Android 14 Phone**:
   ```bash
   adb install -r app/build/outputs/apk/standard/debug/app-standard-debug.apk
   adb install -r app/build/outputs/apk/offline/debug/app-offline-debug.apk
   ```
   *(Because `offline` uses `.offline` suffix and `debug` uses `.debug`, both `com.mysmsapp.privatesms.debug` and `com.mysmsapp.privatesms.offline.debug` coexist cleanly without touching your current Default SMS App!)*
4. **Verify System App Info Permissions on Phone**:
   - Long-press **MySMSApp (Offline)** → **App info → Permissions** → verify Android reports *No permissions requested* and zero network capability.
   - Launch both apps and confirm clean Material 3 rendering with zero crashes.

### Phase 3+ Preview Checklists (Executed in Upcoming Phases)
- **Phase 3 (SMS Core)**: Switch Default SMS App to `MySMSApp` → confirm all existing Airtel SMS threads appear intact → send/receive multipart Hindi + English SMS on SIM 1 & SIM 2 → switch Default SMS App back and verify zero lost messages.
- **Phase 4–6**: Verify TRAI `-T/-P/-S/-G` sorting, OTP sensitive clipboard copy, Passbook twin-SMS deduplication, reboot survival of reminders, and E2E backup/restore to a second phone.
