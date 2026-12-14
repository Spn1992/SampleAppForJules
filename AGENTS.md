# AGENTS.md — Project Memory, Engineering Rules & Architectural Guardrails

All changes in this repository must follow these rules:

## 1. Baseline Transition & Owner Sign-Off Record (`SPEC.md` Section 12)
- **Approved Transition**: Repository owner signed off on archiving the legacy `.NET 8` calculator (`CalculatorApp.slnx`, `Calculator.Api/`, `Calculator.Tests/`) from commit `0f87f2869deb1eb6961e539f46e6e9107a020acd` (7/7 passing `dotnet test` assertions) onto branch `legacy/dotnet-calculator` (tag `legacy/dotnet-calculator-v1`) and bootstrapping the privacy-first Android SMS replacement at the repository root.
- **Note on Remote Archive Branch**: Commit `0f87f2869deb1eb6961e539f46e6e9107a020acd` is preserved in Git history and locally on `legacy/dotnet-calculator` (`legacy/dotnet-calculator-v1`). Run `./scripts/archive-legacy-dotnet.sh` (or trigger `.github/workflows/archive-legacy-dotnet.yml`) with repository maintainer permissions if `origin/legacy/dotnet-calculator` has not yet been published.

## 2. Single-Source Identity, SDK Coordinates & Restricted Settings Guardrails
- **Branding Source of Truth**: `gradle.properties` (`appName=MySMSApp`, `applicationId=com.mysmsapp.privatesms`, `companyName=MySMSApp`), mirrored as centralized defaults in `gradle/libs.versions.toml` and `AppBrandConfig`, and wired through `build-logic` convention plugins (`resValue` + `BuildConfig`). Never hardcode divergent package IDs across modules.
- **Immutability Rule**: `applicationId` (`com.mysmsapp.privatesms`) is strictly lowercase and MUST NEVER change after the first signed APK or Play release.
- **SDK Levels**: `compileSdk = 35`, `targetSdk = 35`, `minSdk = 26`.
- **Restricted Settings Guardrail (Android 13–15)**: Never call `@SystemApi` `EnhancedConfirmationManager`, `MANAGE_ENHANCED_CONFIRMATION_STATES`, or reflection. Always detect sideloaded installs on API 33+ via public `PackageManager.getInstallSourceInfo().packageSource` (`PACKAGE_SOURCE_LOCAL_FILE = 3` or `PACKAGE_SOURCE_DOWNLOADED_FILE = 4`) and trigger `RoleManager.createRequestRoleIntent(RoleManager.ROLE_SMS)` **before** opening `Settings.ACTION_APPLICATION_DETAILS_SETTINGS`.
- **Zero Provider Access Until Authorized**: Never read, modify, or delete Telephony provider rows while onboarding is incomplete or when `RoleManager.ROLE_SMS` is not held (`TelephonyAccessGuard`).

## 3. Data Safety & Ownership Invariants
- **Golden Rule**: Never silently lose, corrupt, or leak an SMS or MMS message, group MMS recipient (`addr`), SMIL layout (`part`), or binary media stream (`_data`).
- **Explicit Ownership States**:
  - `PROVIDER_BACKED`: Active inbox messages live in Android's `TelephonyProvider` (`content://sms`, `content://mms`); SQLCipher stores metadata and FTS entries only.
  - `VAULT_OWNED` and `TRASH_OWNED`: Zero cleartext rows or media files may remain in `TelephonyProvider`. Full SMS/MMS envelopes reside in SQLCipher and media bytes reside in Tink `StreamingAead` (`AES256_GCM_HKDF_1MB`) files under `filesDir/vault_attachments/`.
- **Write-Ahead Order Before Provider Delete**:
  1. Snapshot full SMS or MMS (`pdu` + `addr` + `part`) envelope from `TelephonyProvider`.
  2. Stream-encrypt every MMS `_data` part via Tink `StreamingAead`, invoke `FileDescriptor.sync()`, and decrypt-verify SHA-256 + byte length.
  3. Commit SQLCipher `@Transaction` writing archived envelope tables, `SuppressionTombstoneEntity`, `MessageMetaEntity` state change, and FTS removal.
  4. Delete cleartext rows from `TelephonyProvider`. If steps 1–3 fail, abort without modifying `TelephonyProvider` and clean up staged `.tink` files.

## 4. Cryptographic, Network, Privacy & Licensing Guardrails
1. **Never bind encryption keys to biometric enrollment**: `:core:database` uses Room + SQLCipher (`net.zetetic:sqlcipher-android`) and `:core:security` uses Tink `StreamingAead`, both wrapped by Android Keystore AES-256-GCM keys with `setUserAuthenticationRequired(false)` mandatory to prevent `KeyPermanentlyInvalidatedException` data loss.
2. **No custom cryptography**: Use SQLCipher (`net.zetetic:sqlcipher-android`), Google Tink (`com.google.crypto.tink:tink-android`), Argon2id (`com.lambdapioneer.argon2kt:argon2kt`), and standard PBKDF2-HMAC-SHA256 + AES-256-GCM.
3. **Network & Flavor Isolation**:
   - `offline` product flavor MUST contain **zero** `android.permission.INTERNET` or `ACCESS_NETWORK_STATE` entries in merged manifests.
   - `standard` product flavor restricts `INTERNET`, `ACCESS_NETWORK_STATE`, and HTTP client libraries (`okhttp`) exclusively to `:feature:backup` (for optional E2E-encrypted Google Drive sync). Never add network permissions to `:app`, `:core:telephony`, `:feature:onboarding`, `:feature:finance`, or `:feature:settings`.
   - `./gradlew verifyNetworkIsolation verifyOfflineManifestNoInternet`, `PrivacySearchNotificationAndArchitectureTest`, and `SecurityAndManifestGuardrailsTest` enforce this on every build/check.
4. **Screen, Search & Logging Isolation**:
   - Always apply `FLAG_SECURE` (`FlagSecureEffect` / `window.addFlags`) on Private Vault / Private Conversation screens and the Finance Passbook tab.
   - Exclude `VAULT_OWNED` and `TRASH_OWNED` items from `MessageSearchFtsEntity`, inbox queries, and notifications (`MessageNotificationPrivacyFilter`).
   - Never log SMS/MMS bodies, OTPs, phone numbers, sender names, financial amounts, account digits, or search queries (`:core:logging` and `SafeLogger` enforce redaction).
5. **Database, Native Alignment & Dependency Hygiene**:
   - Every Room schema change in `:core:database` requires an explicit, tested `Migration` in `PrivateSmsDatabase` (`fallbackToDestructiveMigration` is strictly forbidden) and an update to `docs/DATABASE_SCHEMA.md`.
   - Never add analytics SDKs, ad libraries, crash-reporting trackers, cloud AI clients, or GPL-3.0 / AGPL-3.0 code to any module. Record dependency updates in `docs/DEPENDENCIES.md` and keep `./gradlew verifyNative16KbAlignment` green (`0x4000` ELF alignment).
6. **Accessibility & Golden Message Safety**: All interactive Compose elements must maintain at least `48.dp` touch target height/size, heading semantics, and polite live-region announcements for state transitions. Never silently drop, hide, or auto-delete messages due to classification or spam heuristics.

## 5. Multi-State Passbook Ledger Rules (`:core:model`, `:intelligence:extractors`, `:feature:finance`)
1. `FinancialTransactionState` models five explicit states:
   - `POSTED_EXPENSE`: Settled bank or prepaid wallet debits counted in net spend.
   - `UPCOMING_MANDATE`: Future-tense 24h RBI pre-debit alerts (`"will be debited"`), surfaced in `"Upcoming AutoPay"` and synced to `:feature:reminders` (`OPEN` -> `SUPERSEDED` within 48h when a 12-digit `RRN` debit matches `(last4, normalizedMerchant, amount)`, or `EXPIRED` 48h after scheduled debit date).
   - `MANDATE_REGISTRATION`: `UMN` / `Mandate Ref` alerts with `"mandate registered"` or `"max amount"` (including the `15,000 INR` AFA cap), adding `0 INR` to spend and bank debits.
   - `CREDIT_CARD_UPI_SPEND`: UPI alerts referencing `"RuPay Credit Card"` or `"Avl Limit"`, tracked under card liability (`Available Limit`) without changing bank balances.
   - `INTERNAL_TRANSFER`: Credit card bill settlements (issuer VPAs or paired `RRN` receipts) and bank-to-wallet loads, updating account balances/card limits while excluded from net spend totals.
2. **Passbook Privacy & Source-SMS Invariants**:
   - Store strictly masked `last4` digits (`AccountMaskValidator`); never store full card/account numbers.
   - Every Passbook row preserves `sourceSmsId` linking back to `All Messages`.

## 6. Build & Verification Commands
- **Authoritative CI Gate**: `.github/workflows/ci.yml` (`Android CI`) is the sole automated CI workflow for pull requests and pushes (`main`, `master`, `feat/**`, `stitch/**`).
- Install and enable the repository-tracked Git pre-commit hooks (run once after cloning):
  ```bash
  ./gradlew installGitHooks
  ```
  - Configures `git config core.hooksPath .githooks` and ensures `.githooks/pre-commit` is executable.
  - Requires the `gitleaks` CLI (`v8.24.2`, matching `.github/workflows/ci.yml`) on `PATH`; commits fail closed if `gitleaks` is missing.
  - Developers and coding agents can invoke the pre-commit guardrails directly against staged files at any time:
    ```bash
    ./.githooks/pre-commit
    ```
- Run architecture, dependency, bytecode, manifest, and network guardrails, assemble both flavors and AndroidTest APKs, and verify 16 KB alignment (matching `.github/workflows/ci.yml` with strict dependency verification):
  ```bash
  ./gradlew --dependency-verification=strict verifyArchitectureBoundaries verifyResolvedDependencies verifyBytecodeIsolation :app:processOfflineDebugManifest :app:processOfflineReleaseManifest :app:processStandardDebugManifest :app:processStandardReleaseManifest verifyManifestPermissionsAndIsolation verifyNetworkIsolation :app:assembleStandardDebug :app:assembleOfflineDebug :app:assembleOfflineDebugAndroidTest :app:assembleStandardDebugAndroidTest verifyOfflineManifestNoInternet --max-workers=2
  ./gradlew --dependency-verification=strict :app:assembleStandardRelease --max-workers=2
  ./gradlew --dependency-verification=strict :app:assembleOfflineRelease verifyNative16KbAlignment --max-workers=2
  ```
- Run the full unit, Robolectric, and Compose UI test suite across all 27 modules, plus release Lint, Detekt, Licensee, and SBOM generation:
  ```bash
  ./gradlew --dependency-verification=strict test --max-workers=2
  ./gradlew --dependency-verification=strict lintRelease lintStandardRelease lintOfflineRelease detekt :app:licensee generateReleaseCycloneDxSbom --max-workers=2
  ```
- Run Detekt static analysis across all Kotlin sources (do not regenerate `config/detekt/baseline.xml` to hide new issues):
  ```bash
  ./gradlew detekt
  ```
- Verify CI helper scripts (security scanner SHA-256 installer and restricted-settings orchestration):
  ```bash
  ./scripts/ci/install_security_scanners.sh --self-test
  ./scripts/ci/verify_restricted_onboarding.sh --self-test
  ```
- Never commit secrets, keystores, real SMS samples, or mockup reference files from `/tmp/stitch/design`.
