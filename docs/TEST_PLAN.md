# Test Plan & Manual Device Verification (`docs/TEST_PLAN.md`)

**Core QA Principle (`SPEC.md` Section 9)**: *Never mark a feature done because it compiles.*

## 1. Automated Test Pyramid

### 1.1 Unit, Robolectric, Compose UI & Architecture Tests — `./gradlew test`
- **Active & Passing Across All 25 Active Modules**:
  - **`:app` (`ArchitectureBootstrapVerificationTest`, `SecurityAndManifestGuardrailsTest`, `PrivacySearchNotificationAndArchitectureTest`)**:
    - Verifies `SPEC.md` zero-bracket Section 0, lowercase `applicationId = com.mysmsapp.privatesms`, all 25 active modules, all 18 Phase 1 docs, non-backup HTTP-client/permission isolation, `offline` merged manifest zero-`INTERNET` guarantee, Default SMS manifest receivers/services, and exclusion of `VAULT_OWNED` / `TRASH_OWNED` items from FTS search and notifications.
  - **`:core:security` (`KeystoreKeyPolicyTest`, `SecurityKeyPolicyAndCryptoTest`, `BackupEnvelopeSecurityTest`)**:
    - Verifies Android Keystore `KeyGenParameterSpec` enforces `userAuthenticationRequired = false` and `invalidatedByBiometricEnrollment = false`.
    - Verifies Tink `StreamingAead` (`AES256_GCM_HKDF_1MB`) streaming encrypt/decrypt round-trip, tampered-byte detection, AAD mismatch rejection, and `IOException` cleanup when `FileDescriptor.sync()` fails.
    - Verifies `VaultAuthSessionManager` PBKDF2-HMAC-SHA256 PIN verification, exponential lockout backoff, and dual-slot Argon2id/recovery-key backup envelope wrapping.
  - **`:core:database` (`DatabaseBootstrapTest`, `DatabaseMigrationTest`)**:
    - Verifies `ALLOW_DESTRUCTIVE_MIGRATION == false` and validates Room `MIGRATION_1_2` upgrading schema v1 to v2 while preserving existing rows.
  - **`:core:telephony` (`VaultTrashStateMachineIntegrationTest`, `TelephonyGuardAndInstallSourceTest`, `EpochMillisAndRetentionTest`, `MmsTimestampProviderRobolectricTest`, `MmsPduCodecGoldenTest`, `MmsPduCodecFuzzTest`, `MmsStagingAndLifecycleRobolectricTest`, `MmsTransportAndProviderRobolectricTest`)**:
    - Simulates AOSP `TelephonyProvider` (`sms`, `pdu`, `addr`, `part`, `_data`) including `MmsProvider` cascade deletes on `pdu` removal.
    - Exercises all 8 state transitions (`PROVIDER_BACKED <-> VAULT_OWNED`, `PROVIDER_BACKED <-> TRASH_OWNED`, `VAULT_OWNED <-> TRASH_OWNED`, `TRASH_OWNED -> PURGED`, `VAULT_OWNED -> PURGED`) for both SMS and Group MMS with SMIL + multiple binary attachments, verifying byte-for-byte restoration and zero cleartext left in `TelephonyProvider`.
    - Injects `IOException` mid-attachment encryption and asserts `TelephonyProvider` rows and media remain 100% untouched.
    - Triggers `TelephonyContentObserver` + `TelephonySyncReconciler` and asserts `SuppressionTombstoneEntity` prevents pruning of `VAULT_OWNED` and `TRASH_OWNED` items while pruning externally deleted `PROVIDER_BACKED` rows.
    - Runs `TrashPurgeWorker` at `+30 days` and asserts expired `TRASH_OWNED` rows and `.tink` files are purged without touching `TelephonyProvider`.
    - Verifies clean-room `WAP-209`/`WAP-230` MMS PDU round-trips, UTF-8/UTF-16 Indian scripts, SMIL XML generation, Jio/Airtel/Vi/BSNL gateway fixtures, 1,000+ malformed/length-bomb fuzz vectors, single-file `FileProvider` staging & immediate `PendingIntent` deletion, `WorkManager` orphan pruning, dual-SIM `SmsManager` routing, `Telephony.Mms` (`/addr`, `/part`) persistence, and carrier size-cap enforcement.
  - **`:feature:onboarding` (`OnboardingViewModelTest`, `OnboardingComposeUiAndScreenshotTest`, `RestrictedSettingsInstrumentationTest` + `verify_restricted_onboarding.sh`)**:
    - Verifies restricted-settings unlock state machine, 48dp touch targets, and TalkBack semantics across standard and sideloaded flows.
    - Runs `RestrictedSettingsInstrumentationTest` automatically in `.github/workflows/ci.yml` (`instrumented-sideload-matrix`, API levels 33, 34, and 35 with AVD snapshot caching and `--dependency-verification=strict`) on tracked-branch pushes, daily nightly `schedule` runs (`17 3 * * *` UTC), and manual `workflow_dispatch` (while keeping `pull_request` runs fast via `build-and-verify`).
    - Local verification commands:
      ```bash
      # Mocked self-test (no emulator required; verifies offlineDebug & standardDebug package resolution)
      ./scripts/ci/verify_restricted_onboarding.sh --self-test

      # Local emulator/device run (select --flavor offline or --flavor standard)
      ./gradlew --dependency-verification=strict :app:assembleOfflineDebug :app:assembleOfflineDebugAndroidTest
      ./scripts/ci/verify_restricted_onboarding.sh --flavor offline --mode both

      ./gradlew --dependency-verification=strict :app:assembleStandardDebug :app:assembleStandardDebugAndroidTest
      ./scripts/ci/verify_restricted_onboarding.sh --flavor standard --mode both
      ```
  - **`:feature:backup` (`StreamingBackupEngineTest`, `SidecarBlobStreamingAcceptanceTest`, `InPlaceIndexedRestoreAcceptanceTest`, `MmsRestoreFingerprintRobolectricTest`, `BackupTransportPolicyTest`)**:
    - Verifies constant-heap streaming encryption (260 MiB under `-Xmx256m`), canonical SMS/MMS restore deduplication, and SAF + HTTPS Google Drive (`appDataFolder`) E2EE backup/restore round-trip of `VAULT_OWNED` and `TRASH_OWNED` SMS + Group MMS attachments without writing cleartext to `TelephonyProvider`.
  - **`:feature:settings` (`VaultAndRecycleBinComposeUiAndScreenshotTest`, `VaultPinGateAndRecoveryUiTest`, `SettingsRecoveryTest`)**:
    - Interactive Compose UI + Roborazzi golden screenshot tests for `Vault & Recycle Bin`, `Private Vault` (`FLAG_SECURE` verified), `Recycle Bin`, `DefaultSmsRoleBanner`, lost-role Settings recovery, and guided *"Restore hidden messages before switching default SMS app"* offboarding flow.
  - **Roborazzi Golden Screenshot Regression Gates (`:feature:inbox`, `:feature:finance`, `:feature:settings`)**:
    - Committed golden PNG baselines live under `feature/{inbox,finance,settings}/src/test/screenshots/` and are verified strictly in CI without mutating files during plain `./gradlew test`.
    - Verify baselines locally (matches CI):
      ```bash
      ./gradlew --dependency-verification=strict :feature:inbox:verifyRoborazziDebug :feature:finance:verifyRoborazziDebug :feature:settings:verifyRoborazziStandardDebug --max-workers=2
      ```
    - Record updated baselines after an intentional Compose UI change:
      ```bash
      ./gradlew --dependency-verification=strict :feature:inbox:recordRoborazziDebug :feature:finance:recordRoborazziDebug :feature:settings:recordRoborazziStandardDebug --max-workers=2
      ```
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
  verifyNetworkIsolation \
  verifyNative16KbAlignment \
  :app:assembleStandardDebug \
  :app:assembleOfflineDebug \
  verifyOfflineManifestNoInternet \
  testStandardDebugUnitTest \
  testOfflineDebugUnitTest \
  lintStandardDebug \
  lintOfflineDebug
./scripts/ci/verify_restricted_onboarding.sh --self-test
```
- `verifyNetworkIsolation`: Fails build if any module outside `:feature:backup` (`standard` flavor) imports HTTP/socket clients or declares `INTERNET`, or if any module adds analytics/ad/cloud-AI dependencies.
- `verifyNative16KbAlignment`: Verifies every bundled `.so` ELF `PT_LOAD` segment meets Android 15 16 KB alignment (`>= 0x4000`).
- `verifyOfflineManifestNoInternet`: Inspects merged `offline` manifests to prove zero `android.permission.INTERNET` entries exist.

---

## 2. Step-by-Step Manual Phone Verification Checklist (`Android 14 + Airtel`)

### 2.1 Build, Flavor & Permission Check
1. **Build & Install Side-by-Side Debug Flavors**:
   ```bash
   ./gradlew assembleStandardDebug assembleOfflineDebug
   adb install -r app/build/outputs/apk/standard/debug/app-standard-debug.apk
   adb install -r app/build/outputs/apk/offline/debug/app-offline-debug.apk
   ```
   *(Both `com.mysmsapp.privatesms.debug` and `com.mysmsapp.privatesms.offline.debug` coexist cleanly.)*
2. **Verify `offline` APK Has Zero Internet Permission**:
   ```bash
   $ANDROID_HOME/build-tools/35.0.0/aapt2 dump permissions app/build/outputs/apk/offline/debug/app-offline-debug.apk
   ```
   Confirm `android.permission.INTERNET` is **absent** from the output.

### 2.2 Vault, Recycle Bin & Guided Offboarding Check
1. Open **Vault & Recycle Bin** and confirm the zero-cleartext assurance card, Private Vault card, Recycle Bin card, and amber default-SMS offboarding card render cleanly.
2. Lock a conversation containing both SMS and photo MMS into **Private Vault**:
   - Confirm the thread disappears from main Inbox and Search.
   - Unlock **Private Vault** and verify screenshot capture is blocked (`FLAG_SECURE`).
3. Tap **Restore or backup before switching** on the offboarding card:
   - Verify hidden Vault and Recycle Bin thread/MMS counts match.
   - Restore selected threads and confirm they reappear in Android's system SMS store before switching the default SMS app.
