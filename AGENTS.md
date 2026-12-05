# AGENTS.md — Project Memory & Engineering Conventions

## 1. Baseline Transition & Owner Sign-Off Record (Spec Section 12)
- **Approved Transition**: Repository owner signed off on archiving the legacy `.NET 8` calculator (`CalculatorApp.slnx`, `Calculator.Api/`, `Calculator.Tests/`) from commit `0f87f2869deb1eb6961e539f46e6e9107a020acd` (7/7 passing `dotnet test` assertions) onto branch `legacy/dotnet-calculator` (tag `legacy/dotnet-calculator-v1`) and bootstrapping the privacy-first Android SMS replacement at the repository root.
- **Note on Remote Archive Branch**: Commit `0f87f2869deb1eb6961e539f46e6e9107a020acd` is preserved in Git history and locally on `legacy/dotnet-calculator` (`legacy/dotnet-calculator-v1`). Because automated bot credentials are branch-scoped, run `./scripts/archive-legacy-dotnet.sh` (or trigger `.github/workflows/archive-legacy-dotnet.yml`) with repository maintainer permissions if `origin/legacy/dotnet-calculator` has not yet been published.

## 2. Single-Source Identity & SDK Coordinates
- **Branding Source of Truth**: `gradle.properties` (`appName=MySMSApp`, `applicationId=com.mysmsapp.privatesms`, `companyName=MySMSApp`), mirrored as centralized defaults in `gradle/libs.versions.toml` and wired through `build-logic` convention plugins.
- **Immutability Rule**: `applicationId` (`com.mysmsapp.privatesms`) is strictly lowercase and MUST NEVER change after the first signed APK or Play release.
- **SDK Levels**: `compileSdk = 35`, `targetSdk = 35`, `minSdk = 26`.

## 3. Non-Negotiable Security, Privacy & Licensing Guardrails
1. **Database Master Key**: `:core:database` uses Room + SQLCipher (`net.zetetic:sqlcipher-android`) encrypted with a 256-bit random key wrapped by Android Keystore AES-256-GCM in `:core:security`. **NEVER** bind the SQLCipher master key to biometric enrollment or user authentication (`setUserAuthenticationRequired(false)` is mandatory to prevent `KeyPermanentlyInvalidatedException` data loss).
2. **Network & Flavor Isolation**:
   - `offline` product flavor MUST contain **zero** `android.permission.INTERNET` entries in merged manifests.
   - `standard` product flavor restricts `INTERNET`, `ACCESS_NETWORK_STATE`, and HTTP client libraries exclusively to `:feature:backup` (for optional E2E-encrypted Google Drive `appDataFolder` sync).
   - `./gradlew verifyNetworkIsolation verifyOfflineManifestNoInternet` enforces this on every build/check.
3. **Zero Telemetry / Forbidden Libraries**: Never add analytics SDKs, ad libraries, crash-reporting trackers, cloud AI clients, or GPL-3.0 / AGPL-3.0 code to any module. Every dependency addition requires licence and CVE verification in `docs/DEPENDENCIES.md`.
4. **Privacy-Safe Logging**: Never log SMS/MMS bodies, OTPs, phone numbers, sender names, financial amounts, account digits, or search queries (`:core:logging` enforces redaction).
5. **Golden Message Safety Rule**: Never silently drop, hide, or auto-delete messages due to classification or spam heuristics; `fallbackToDestructiveMigration` is strictly forbidden.

## 4. Build & Verification Commands
- Assemble both flavors and run all unit/architecture tests:
  ```bash
  ./gradlew assembleStandardDebug assembleOfflineDebug test
  ```
- Run static network/manifest isolation and lint checks:
  ```bash
  ./gradlew verifyNetworkIsolation verifyOfflineManifestNoInternet lintStandardDebug
  ```
