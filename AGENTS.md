# AGENTS.md — Project Memory, Engineering Rules & Architectural Guardrails

## 1. Baseline Transition & Owner Sign-Off Record (Spec Section 12)
- **Approved Transition**: Repository owner signed off on archiving the legacy `.NET 8` calculator (`CalculatorApp.slnx`, `Calculator.Api/`, `Calculator.Tests/`) from commit `0f87f2869deb1eb6961e539f46e6e9107a020acd` (7/7 passing `dotnet test` assertions) onto branch `legacy/dotnet-calculator` (tag `legacy/dotnet-calculator-v1`) and bootstrapping the privacy-first Android SMS replacement at the repository root.
- **Note on Remote Archive Branch**: Commit `0f87f2869deb1eb6961e539f46e6e9107a020acd` is preserved in Git history and locally on `legacy/dotnet-calculator` (`legacy/dotnet-calculator-v1`). Because automated bot credentials are branch-scoped, run `./scripts/archive-legacy-dotnet.sh` (or trigger `.github/workflows/archive-legacy-dotnet.yml`) with repository maintainer permissions if `origin/legacy/dotnet-calculator` has not yet been published.

## 2. Single-Source Identity & SDK Coordinates
- **Branding Source of Truth**: `gradle.properties` (`appName=MySMSApp`, `applicationId=com.mysmsapp.privatesms`, `companyName=MySMSApp`), mirrored as centralized defaults in `gradle/libs.versions.toml` and `AppBrandConfig`, and wired through `build-logic` convention plugins (`resValue` + `BuildConfig`). Never hardcode divergent package IDs across modules.
- **Immutability Rule**: `applicationId` (`com.mysmsapp.privatesms`) is strictly lowercase and MUST NEVER change after the first signed APK or Play release.
- **SDK Levels**: `compileSdk = 35`, `targetSdk = 35`, `minSdk = 26`.

## 3. Non-Negotiable Security, Privacy, MMS, Restricted-Settings & Licensing Guardrails
1. **Database Master Key**: `:core:database` uses Room + SQLCipher (`net.zetetic:sqlcipher-android`) encrypted with a 256-bit random key wrapped by Android Keystore AES-256-GCM in `:core:security`. **NEVER** bind the SQLCipher master key to biometric enrollment or user authentication (`setUserAuthenticationRequired(false)` is mandatory to prevent `KeyPermanentlyInvalidatedException` data loss). Never enable `fallbackToDestructiveMigration` in release builds.
2. **Network & Flavor Isolation**:
   - `offline` product flavor MUST contain **zero** `android.permission.INTERNET` or `ACCESS_NETWORK_STATE` entries in merged manifests.
   - `standard` product flavor restricts `INTERNET`, `ACCESS_NETWORK_STATE`, and HTTP client libraries exclusively to `:feature:backup` (for optional E2E-encrypted Google Drive sync). Never add OkHttp, Retrofit, Ktor client, `HttpURLConnection`, or `org.apache.http.legacy` to `:app`, `:core:telephony`, `:feature:onboarding`, `:feature:finance`, or `:feature:settings`.
   - Never add `CHANGE_NETWORK_STATE` or `FOREGROUND_SERVICE` to any manifest or allowed permission rows in `docs/PERMISSIONS.md`.
   - Enforced by `:lint-checks` (`ForbiddenHttpClientDetector`), `./gradlew checkArchitectureGates verifyNetworkIsolation verifyOfflineManifestNoInternet :app:verifyMergedManifestPermissions`, and `SecurityAndManifestGuardrailsTest`.
3. **MMS Architecture (`:core:telephony`)**:
   - All outbound MMSC uploads and inbound downloads MUST go through `android.telephony.SmsManager` (`sendMultimediaMessage` / `downloadMultimediaMessage`) paired with the adapted Apache-2.0 AOSP binary PDU codec (`com.android.messaging.mmslib.pdu`).
   - Never introduce `MmsHttpClient`, `MmsNetworkManager`, `HttpUtils`, or `TransactionService`.
4. **Restricted Settings & Telephony Provider Isolation**:
   - Never call `@SystemApi` `EnhancedConfirmationManager`, `MANAGE_ENHANCED_CONFIRMATION_STATES`, or reflection. Always detect sideloaded installs on API 33+ via public `PackageManager.getInstallSourceInfo().packageSource` (`PACKAGE_SOURCE_LOCAL_FILE = 3` or `PACKAGE_SOURCE_DOWNLOADED_FILE = 4`) and trigger `RoleManager.createRequestRoleIntent(RoleManager.ROLE_SMS)` **before** opening `Settings.ACTION_APPLICATION_DETAILS_SETTINGS`.
   - Never read, modify, or delete Telephony provider rows while onboarding is incomplete or when `RoleManager.ROLE_SMS` is not held (`TelephonyAccessGuard`).
5. **Legal & Zero-Telemetry Compliance**:
   - Never add analytics SDKs, ad libraries, crash-reporting trackers, cloud AI clients, or GPL-3.0 / AGPL-3.0 code (e.g., QKSMS, Fossify Messages, or unlicensed `FossifyOrg/mmslib`). Every dependency addition requires licence, 16 KB ELF alignment, and CVE verification in `docs/DEPENDENCIES.md` plus `NOTICE` accuracy (`./gradlew verifyLicenseCompliance`).
6. **Privacy-Safe Logging & Hostile Intents**:
   - Validate all `WAP_PUSH_DELIVER` and `SMS_DELIVER` extras defensively without crashing. Never log SMS/MMS bodies, OTPs, phone numbers, sender names, attachment names, content URIs, financial amounts, account digits, or search queries (`:core:logging` and `SafeLogger` enforce redaction via `PrivacySafeLogger` and `SensitiveDataRedactor`).
7. **Accessibility & Golden Message Safety**:
   - All interactive Compose elements must maintain at least `48.dp` touch target height/size, heading semantics, and polite live-region announcements for state transitions. Never silently drop, hide, or auto-delete messages due to classification or spam heuristics; `fallbackToDestructiveMigration` is strictly forbidden.

## 4. Multi-State Passbook Ledger Rules (`:core:model`, `:intelligence:extractors`, `:feature:finance`)
1. `FinancialTransactionState` models five explicit states:
   - `POSTED_EXPENSE`: Settled bank or prepaid wallet debits counted in net spend.
   - `UPCOMING_MANDATE`: Future-tense 24h RBI pre-debit alerts (`"will be debited"`), surfaced in `"Upcoming AutoPay"` and synced to `:feature:reminders` (`OPEN` -> `SUPERSEDED` within 48h when a 12-digit `RRN` debit matches `(last4, normalizedMerchant, amount)`, or `EXPIRED` 48h after scheduled debit date).
   - `MANDATE_REGISTRATION`: `UMN` / `Mandate Ref` alerts with `"mandate registered"` or `"max amount"` (including the `15,000 INR` AFA cap), adding `0 INR` to spend and bank debits.
   - `CREDIT_CARD_UPI_SPEND`: UPI alerts referencing `"RuPay Credit Card"` or `"Avl Limit"`, tracked under card liability (`Available Limit`) without changing bank balances.
   - `INTERNAL_TRANSFER`: Credit card bill settlements (issuer VPAs or paired `RRN` receipts) and bank-to-wallet loads, updating account balances/card limits while excluded from net spend totals.
2. **Passbook Privacy & Source-SMS Invariants**:
   - Store strictly masked `last4` digits (`AccountMaskValidator`); never store full card/account numbers.
   - Every Passbook row preserves `sourceSmsId` linking back to `All Messages`.

## 5. Build & Verification Commands
- Run architecture gates, assemble both flavors, build AndroidTest APKs, and run all unit/Compose/Lint checks:
  ```bash
  ./gradlew checkArchitectureGates verifyNetworkIsolation verifyNative16KbAlignment :app:assembleStandardDebug :app:assembleOfflineDebug :app:assembleOfflineDebugAndroidTest verifyOfflineManifestNoInternet :app:verifyMergedManifestPermissions :lint-checks:test :domain:test :core:model:test testStandardDebugUnitTest testOfflineDebugUnitTest lintStandardDebug lintOfflineDebug
  ```
- Verify CI restricted-settings orchestration script:
  ```bash
  ./scripts/ci/verify_restricted_onboarding.sh --self-test
  ```
