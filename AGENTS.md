# AGENTS.md — Project Memory, Engineering Rules & Architectural Guardrails

All changes in this repository must follow these rules:

## 1. Baseline Transition & Owner Sign-Off Record (`SPEC.md` Section 12)
- **Approved Transition**: Repository owner signed off on archiving the legacy `.NET 8` calculator (`CalculatorApp.slnx`, `Calculator.Api/`, `Calculator.Tests/`) from commit `0f87f2869deb1eb6961e539f46e6e9107a020acd` (7/7 passing `dotnet test` assertions) onto branch `legacy/dotnet-calculator` (tag `legacy/dotnet-calculator-v1`) and bootstrapping the privacy-first Android SMS replacement at the repository root.
- **Note on Remote Archive Branch**: Commit `0f87f2869deb1eb6961e539f46e6e9107a020acd` is preserved in Git history and already published on `origin/legacy/dotnet-calculator` and tag `legacy/dotnet-calculator-v1`.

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
- **Authoritative CI Gate**: `.github/workflows/ci.yml` (`Android CI`) is the sole automated CI workflow for pull requests (`types: [opened, synchronize, reopened, closed]`), pushes to `main`, `master`, and `feat/calculator-spa-10429529913694183197`, daily nightly `schedule` runs (`17 3 * * *` UTC), and manual `workflow_dispatch` events. Workflow concurrency (`cancel-in-progress: ${{ github.event_name == 'pull_request' }}`) cancels active PR runs natively on `pull_request` `closed` events with zero runner usage because every PR-runnable job (and `build-and-verify`) guards on `github.event.action != 'closed'` while workflow-level permissions remain `contents: read`. Isolation verification and APK builds run in parallel across `verify-isolation-gates`, `build-debug-apks`, `build-standard-release-apk`, and (on non-PR events) `build-offline-release-apk`, with `build-and-verify` aggregating all parallel job statuses—including `instrumented-sideload-matrix` on non-PR runs while allowing it (and `build-offline-release-apk`) to skip on `pull_request` events—and merging per-job checksum artifacts into `sha256sums-ci-ephemeral`. Pull requests run `build-and-verify` without waiting on emulators; tracked-branch pushes, nightly schedule runs, and `workflow_dispatch` automatically run `instrumented-sideload-matrix` across API levels 33, 34, and 35 as soon as `quick-checks` and `build-debug-apks` succeed, reusing prebuilt `apk-offline-debug` and `apk-offline-debug-androidTest` artifacts from `build-debug-apks` without running `./gradlew` on emulator runners (local runs still assemble APKs via `./gradlew`).
- **CI Cache Policy & Automated Pruning**:
  - **Single-Writer Gradle Cache**: `.github/actions/setup-android-gradle/action.yml` defaults `cache-read-only` to `'true'`, passes `cache-cleanup: on-success` to SHA-pinned `gradle/actions/setup-gradle`, and keeps `gradle-home-cache-strict-match` at its default `false` so read-only jobs restore from the shared default-branch cache. Across all workflows, only `ci.yml:android-lint` overrides `cache-read-only` on the default branch; all other Gradle jobs (including `android-lint-offline`, `static-analysis-and-sbom`, `verify-isolation-gates`, and all eleven `unit-tests` shards) remain read-only.
  - **No AVD Snapshot Caching**: `instrumented-sideload-matrix` runs SHA-pinned `reactivecircus/android-emulator-runner` directly on API levels 33, 34, and 35 with `target: google_apis`, `-no-snapshot`, and `-no-metrics` instead of caching multi-GB AVD snapshots.
  - **Post-CI Cache Pruning**: `prune-stale-caches` runs after `build-and-verify` on both passing and failing default-branch `push`, `schedule`, and `workflow_dispatch` runs unless cancelled (never on `pull_request`) with job-scoped `permissions: { contents: read, actions: write }` while workflow-level permissions remain `contents: read`. It uses the preinstalled `gh` CLI and GitHub Actions Cache REST API (handling HTTP 404 races gracefully) to delete stale non-writer `gradle-home-v2` caches, older commit-SHA Gradle generations beyond the newest two, lingering `avd-*-google_apis-x86_64` caches, and duplicate PR-ref `security-scanners-*` caches when a default-branch entry exists.
- **Gradle Configuration Cache**: `org.gradle.configuration-cache=true` is enabled by default in `gradle.properties`. Every new custom Gradle task MUST be implemented as a typed `DefaultTask` subclass with annotated input/output properties (`@InputFiles`, `@InputFile`, `@InputDirectory`, `@OutputFile`, `@Internal`) and injected `ExecOperations` rather than capturing `Project`/`subprojects`/`file(...)`/`projectDir` or invoking `ProcessBuilder` inside `doLast`.
- Format and verify Kotlin (`.kt`) and Gradle Kotlin DSL (`.kts`) code style across all modules (enforced via `.editorconfig`, Spotless, and ktlint):
  ```bash
  ./gradlew spotlessApply
  ./gradlew --dependency-verification=strict spotlessCheck
  ```
- Run all strict CI Gradle gates (architecture boundaries, dependency verification, bytecode/manifest/network isolation, debug/AndroidTest/release assembly, 16 KB native alignment, unit/Robolectric/Compose tests across all 25 active modules, Roborazzi golden screenshot verification, release Android Lint, Detekt, Detekt baseline verification (`verifyDetektBaseline`), Spotless, Licensee, and CycloneDX SBOM generation):
  ```bash
  ./scripts/ci/verify_gradle_gates.sh
  ```
  - Use `--stage build|release-build|release-assemble|test|roborazzi|static` to run an individual stage (`--stage build` supports optional `--build-track isolation|debug|standard-release|offline-release` or `BUILD_TRACK=<track>` to reproduce a single parallel CI/release isolation verification (`verify-isolation-gates`) or APK build job while keeping default `--stage build` unchanged; `--stage test` runs `:build-logic:convention:check`, root `test` across all 25 active modules, and Roborazzi golden screenshot verification unless `SKIP_ROBORAZZI=true`; `--stage roborazzi` runs Roborazzi golden screenshot verification independently with `-ProborazziOnly=true`; `--stage static` supports optional `--static-track lint|lint-standard|lint-offline|quality-and-sbom` or `STATIC_TRACK=<track>` to reproduce the parallel CI/release `android-lint` / `verify-android-lint` (`lint-standard`), `android-lint-offline` / `verify-android-lint-offline` (`lint-offline`), combined local Android Lint (`lint`), or `static-analysis-and-sbom` / `verify-static-and-sbom` (`quality-and-sbom`) jobs while keeping default `--stage static` unchanged for full local Lint, Detekt, Spotless, Licensee, and CycloneDX SBOM verification; `--stage release-build` runs isolation checks, serialized release APK assembly, and 16 KB alignment without debug or AndroidTest APKs for full local release verification; `--stage release-assemble` runs serialized release APK assembly and 16 KB alignment without repeating isolation checks, matching `.github/workflows/release.yml` `sign-and-package` after Phase 1 `verify-isolation-gates` passes); any extra flags (such as `--max-workers=2` or `--dry-run`) are forwarded to `./gradlew`.
  - Use `--shard <name>` (or `UNIT_TEST_SHARD=<name>`) with `--stage test` to run a single balanced module shard (`app-standard`, `app-offline-and-features`, `backup-standard-debug`, `backup-standard-release`, `backup-offline-debug`, `backup-offline-release`, `settings-standard`, `settings-offline`, `finance-and-design`, `telephony`, or `inbox`), matching the parallel CI/release matrix (`:build-logic:convention:check` runs on `app-standard` only). Shard module grouping: `app-standard` (`:app` standard flavor, `:core:common`, `:core:logging`, `:core:model`, `:domain`, `:core:notifications`), `app-offline-and-features` (`:app` offline flavor, `:feature:blocking`, `:feature:offers`), `backup-standard-debug` (`:feature:backup` standardDebug, `:feature:reminders`), `backup-standard-release` (`:feature:backup` standardRelease on full runs, `:core:database`, `:intelligence:extractors`, `:intelligence:rules`, `:intelligence:scam`), `backup-offline-debug` (`:feature:backup` offlineDebug, `:feature:search`), `backup-offline-release` (`:feature:backup` offlineRelease on full runs, `:core:security`, `:feature:scheduler`), `settings-standard` (`:feature:settings` standard flavor, `:feature:onboarding`), `settings-offline` (`:feature:settings` offline flavor, `:feature:applock`), `finance-and-design` (`:feature:finance`, `:core:designsystem`, `:feature:compose`), `telephony` (`:core:telephony`), and `inbox` (`:feature:inbox`). Setting `SKIP_ROBORAZZI=true` (or `-PskipRoborazzi=true`, when `ROBORAZZI_ONLY` / `-ProborazziOnly=true` is not enabled) both skips `run_roborazzi_stage` and excludes the 9 configured screenshot test classes from the exact debug tasks already verified by `roborazzi-tests` (`:feature:inbox:testDebugUnitTest`, `:feature:finance:testDebugUnitTest`, `:feature:settings:testStandardDebugUnitTest`), while keeping them enabled on release/offline variants and unflagged local runs.
  - `:feature:backup` preserves `maxHeapSize = "256m"` and uses bounded unit-test fork batching (`forkEvery = 5` by default, capped to `1..5` via configuration-cache-safe `-Pprivatesms.backup.unitTest.forkEvery=<1..5>`, e.g., `-Pprivatesms.backup.unitTest.forkEvery=1` for single-class isolation debugging). Each of the four `:feature:backup` shards (`backup-standard-debug`, `backup-standard-release`, `backup-offline-debug`, and `backup-offline-release`) executes at most one `:feature:backup` variant in a single `./gradlew` invocation on both `--pr` and `--full` runs (with no sequential double Gradle invocation); in `--pr` mode, `backup-standard-release` and `backup-offline-release` run their assigned sibling modules and skip `:feature:backup` release tests.
  - Bounded CI unit-test retries (`org.gradle.test-retry`) are configured across all 25 active modules via convention plugins: retries default to `0` locally and `2` when `CI=true`, with `maxFailures = 10` and `failOnPassedAfterRetry = false`. Pass `-Pprivatesms.unitTest.maxRetries=<N>` to override locally (for example, `-Pprivatesms.unitTest.maxRetries=2`).
  - Bounded unit-test timeouts and a zero-dependency JUnit Platform watchdog (`build-logic:test-watchdog`) are configured across all 25 active modules and `:build-logic:convention`: Gradle `Test.timeout` defaults to `20` minutes per task (well below the 45-minute CI job limit), and per-test timeouts default to `120` seconds (configured via both JUnit Jupiter `junit.jupiter.execution.timeout.default` and the JUnit Platform `UnitTestTimeoutWatchdogListener` covering JUnit 4 / Robolectric and JUnit 5 tests). On overrun, the watchdog writes a `WATCHDOG-TIMEOUT-*.txt` diagnostic report with the hung test identifier and thread dump under `build/test-results/<taskName>/` (surfaced by `scripts/ci/publish_junit_summary.sh` under `if: always()`) and interrupts the test thread. Override locally with configuration-cache-safe Gradle properties `-Pprivatesms.unitTest.taskTimeoutMinutes=<N>` and `-Pprivatesms.unitTest.perTestTimeoutSeconds=<N>` (for example, when attaching a debugger).
  - Additional CI/release security and signing tools (`gitleaks`, `apksigner`, and `osv-scanner`) run in `.github/workflows/ci.yml` and `.github/workflows/release.yml`.
- Run Detekt static analysis and baseline verification across all Kotlin sources (do not regenerate `config/detekt/baseline.xml` to hide new issues):
  ```bash
  ./gradlew detekt verifyDetektBaseline
  ```
- Verify and update committed Roborazzi golden screenshots (`feature/{inbox,finance,settings}/src/test/screenshots/`):
  ```bash
  # Verify committed golden baselines (scoped via -ProborazziOnly=true; also included in --stage test)
  ./scripts/ci/verify_gradle_gates.sh --stage roborazzi --max-workers=2

  # Re-record golden baselines after an intentional Compose UI change (pass -ProborazziOnly=true or ROBORAZZI_ONLY=true to scope to screenshot test classes)
  ./gradlew --dependency-verification=strict -ProborazziOnly=true :feature:inbox:recordRoborazziDebug :feature:finance:recordRoborazziDebug :feature:settings:recordRoborazziStandardDebug --max-workers=2
  ```
- Verify CI helper scripts (security scanner / `actionlint` SHA-256 installer, restricted-settings orchestration, GitHub Actions commit-SHA pin verification, shell/hook/YAML syntax and static linting via `shellcheck` + `actionlint`, default-branch protection ruleset manifest & live drift auditing, JUnit XML step summary publisher, and CI cache pruning):
  ```bash
  ./scripts/ci/install_security_scanners.sh --self-test
  ./scripts/ci/verify_restricted_onboarding.sh --self-test
  ./scripts/ci/verify_action_pins.sh
  ./scripts/ci/verify_action_pins.sh --self-test
  ./scripts/ci/verify_ci_syntax.sh
  ./scripts/ci/verify_ci_syntax.sh --self-test
  ./scripts/ci/verify_branch_protection.sh
  ./scripts/ci/verify_branch_protection.sh --self-test
  ./scripts/ci/publish_junit_summary.sh --self-test
  ./scripts/ci/prune_stale_caches.sh --self-test
  ```
  - `./scripts/ci/verify_ci_syntax.sh` requires `shellcheck` (`sudo apt-get install shellcheck` or `brew install shellcheck`) and `actionlint` (on Linux, install with pinned SHA-256 verification via `./scripts/ci/install_security_scanners.sh /usr/local/bin --only actionlint`, or on macOS via `brew install actionlint`).
  - **Default-Branch Protection Ruleset & Live Drift Audit**: `.github/rulesets/default-branch-protection.json` is the versioned source of truth for the `~DEFAULT_BRANCH` (`feat/calculator-spa-10429529913694183197`) GitHub repository ruleset requiring the GitHub Actions `build-and-verify` gate (`integration_id: 15368`) with `strict_required_status_checks_policy: true`, blocking direct commits (`pull_request`), branch deletion (`deletion`), and force-pushes (`non_fast_forward`), while leaving PR-skipped jobs (`instrumented-sideload-matrix`, `build-offline-release-apk`, `android-lint-offline`) unrequired. Maintainers can audit live GitHub settings for drift (fail-closed) or apply the tracked policy with:
    ```bash
    # Audit live repository rulesets and allow_auto_merge against the tracked manifest (requires gh auth)
    ./scripts/ci/verify_branch_protection.sh --live --repo Spn1992/SampleAppForJules

    # Apply ruleset and enable auto-merge (requires repository admin permissions)
    gh api --method POST repos/Spn1992/SampleAppForJules/rulesets --input .github/rulesets/default-branch-protection.json
    gh api --method PATCH repos/Spn1992/SampleAppForJules -F allow_auto_merge=true
    ```
- Refresh `gradle/verification-metadata.xml` SHA-256 checksums after updating dependencies in `gradle/libs.versions.toml` (or trigger `.github/workflows/refresh-gradle-verification.yml` via `workflow_dispatch` with the Dependabot `pr_number`):
  ```bash
  ./scripts/ci/refresh_verification_metadata.sh --max-workers=2
  ```
  - Runs resolution-only, configuration-cache-safe Gradle tasks (`:build-logic:convention:resolveVerificationDependencies`, root/subproject `resolveVerificationDependencies` across all 25 active modules, `nativeAlignmentAudit`, `androidLintVerificationAudit`, `spotlessKtlintVerificationAudit`, `androidAapt2VerificationAudit`, `kspVerificationAudit`, Detekt, and `:app:licensee`) with `--refresh-dependencies --write-verification-metadata sha256`, without executing JUnit/Robolectric tests, Roborazzi golden diffs, R8 release minification, or Lint/Detekt/Spotless failure gates.
  - Supports `--stage build|release-build|test|roborazzi|static|all` (default: `all`) and forwards extra Gradle flags (such as `--max-workers=2` or `--dry-run`). Every stage concludes with a trailing `--dependency-verification=strict` resolution check so missing checksums fail immediately before commit.
  - After committing updated checksums, run `./scripts/ci/verify_gradle_gates.sh` locally (or let `.github/workflows/ci.yml` run its parallel build, sharded unit-test, Roborazzi, and static gates under `--dependency-verification=strict`) to evaluate any code, test, or lint regressions.
- Run restricted-settings sideload onboarding instrumentation locally against an Android 13–15 emulator or device (`--flavor offline` targets `com.mysmsapp.privatesms.offline.debug`, `--flavor standard` targets `com.mysmsapp.privatesms.debug`; omitting `--flavor` defaults to `offline` and auto-falls back to `standard` when only `standardDebug` APKs exist):
  ```bash
  # Offline flavor (default, matches CI instrumented-sideload-matrix)
  ./gradlew --dependency-verification=strict :app:assembleOfflineDebug :app:assembleOfflineDebugAndroidTest
  ./scripts/ci/verify_restricted_onboarding.sh --flavor offline --mode both

  # Standard flavor
  ./gradlew --dependency-verification=strict :app:assembleStandardDebug :app:assembleStandardDebugAndroidTest
  ./scripts/ci/verify_restricted_onboarding.sh --flavor standard --mode both
  ```
- Install and run the tracked local pre-commit hook (configures `git config core.hooksPath .githooks` and runs `gitleaks`, `.github/` YAML, `actionlint` workflow semantics on staged `.github/workflows/*.{yml,yaml}`, `.github/rulesets/*.json` JSON, commit-SHA pin, and `verify_branch_protection.sh` branch-protection ruleset validation on staged snapshots, staged shell script syntax + `shellcheck` and `--self-test` suites, and fast strict Gradle static guardrails including Detekt, Detekt baseline verification (`verifyDetektBaseline`), and Spotless for Kotlin/Java/Gradle/Detekt/EditorConfig/version-catalog/verification-metadata/gradle.properties changes):
  ```bash
  ./gradlew installGitHooks
  ./.githooks/pre-commit
  ```
  - Fails closed before invoking `./gradlew` when any Gradle-checked file (Kotlin, Java, Gradle, Detekt, `.editorconfig`, version catalog, verification metadata, or `gradle.properties`) has unstaged working-tree edits or untracked files; stage them with `git add` or stash them with `git stash` before committing.
  - On Linux, install `gitleaks`, `osv-scanner`, and `actionlint` with pinned SHA-256 verification via `./scripts/ci/install_security_scanners.sh /usr/local/bin` (or selectively via `--only gitleaks` / `--only actionlint` into another writable directory on `PATH`), and install `shellcheck` via your package manager (`sudo apt-get install shellcheck` or `brew install shellcheck`).
- Never commit secrets, keystores, real SMS samples, or mockup reference files from `/tmp/stitch/design`.
