# Changelog

All notable changes to this project are documented in this file.
Format follows Keep a Changelog and Semantic Versioning.

## Unreleased — `0.1.0` (Phase 1 Discovery & Root Android Bootstrap)

### Added
- **Specification & Project Memory**:
  - Committed `SPEC.md` at repository root with all Section 0 project setting placeholders resolved to validated defaults.
  - Added `AGENTS.md` and `CLAUDE.md` recording repository owner sign-off per `SPEC.md` Section 12 and engineering guardrails.
- **Multi-Module Android Build System**:
  - Added Gradle `8.11.1` wrapper with SHA-256 distribution checksum verification.
  - Centralized `appName=MySMSApp`, permanent lowercase `applicationId=com.mysmsapp.privatesms`, `compileSdk = 35`, `targetSdk = 35`, and `minSdk = 26` across `gradle.properties`, `gradle/libs.versions.toml`, and `build-logic` convention plugins.
  - Configured `standard` and `offline` product flavors enforcing zero `android.permission.INTERNET` in `offline` merged manifests and restricting `INTERNET` + `OkHttp` exclusively to `:feature:backup` (`standard` flavor).
  - Added static verification Gradle tasks `verifyNetworkIsolation` and `verifyOfflineManifestNoInternet` plus `.github/workflows/ci.yml`.
- **27 Gradle Modules Scaffolded**:
  - `:app`, `:domain`
  - `:core:model`, `:core:common`, `:core:database` (Room + SQLCipher `net.zetetic:sqlcipher-android`), `:core:telephony`, `:core:security` (Keystore AES-256-GCM wrapping with `setUserAuthenticationRequired(false)`), `:core:notifications`, `:core:designsystem`, `:core:logging`
  - `:intelligence:rules`, `:intelligence:classifier`, `:intelligence:extractors`, `:intelligence:scam`
  - `:feature:onboarding`, `:feature:inbox`, `:feature:conversation`, `:feature:compose`, `:feature:reminders`, `:feature:finance`, `:feature:offers`, `:feature:search`, `:feature:scheduler`, `:feature:blocking`, `:feature:backup`, `:feature:settings`, `:feature:applock`
- **Phase 1 Documentation Suite (18 files)**:
  - Authored `README.md`, `SECURITY.md`, `CHANGELOG.md`, and all 15 `docs/*.md` architecture, schema, privacy, permissions, parity, roadmap, status, testing, compatibility, backup, dependency, UI, release, and troubleshooting specifications.
- **Dual-Mode Storage for 30-Day Recycle Bin & Encrypted Private Vault**:
  - Added `MessageMetaEntity` soft-delete tombstones (`is_trashed`, `trashed_at`, `purge_after`) and Private Vault custody tables (`vault_sms_envelopes`, `vault_mms_pdu`, `vault_mms_addr`, `vault_mms_parts`) in `PrivateSmsDatabase` v2 with `DatabaseMigrations.MIGRATION_1_2` and inbox/search filtering (`ScopedInboxRepository`).
  - Added `VaultMediaCryptoEngine` & `KeystoreVaultMediaKeyManager` (`userAuthenticationRequired = false`) using Tink `AES256_GCM_HKDF_1MB` streaming encryption with `fd.sync()` durability and zero-wipe deletion in `noBackupFilesDir/vault_media`.
  - Added `DualModeCustodyRepository`, `TelephonySyncContentObserver` (exempting vaulted records from provider pruning), and `ExpiredTrashPurgeWorker` (`WorkManager` 30-day cleanup that pauses automatically if `ROLE_SMS` is lost).
  - Built `RecycleBinScreen` (truthful system-storage disclosure banner, 0-provider-write `Restore`, `Delete permanently now`, and `Empty now`), `MoveToPrivateVaultSheetOverlay` explicit user confirmation sheet, `PrivateVaultScreen` (`FLAG_SECURE` + SMS/MMS `TelephonyProvider` re-materialization on unvault), and E2E encrypted `.psmsbak` SAF/Drive vaulted chat backup & restore.

### Changed
- Replaced legacy Visual Studio `.gitignore` (which ignored `[Dd]ebug/`, `[Rr]elease/`, and `[Ll]og/` directories) with clean Android/Kotlin/Gradle ignore rules including `sms_samples/private/` and keystore/secret exclusions.

### Archived
- Preserved legacy `.NET 8` Minimal API calculator (`CalculatorApp.slnx`, `Calculator.Api/`, `Calculator.Tests/` — 12 files, 7 passing xUnit tests from commit `0f87f2869deb1eb6961e539f46e6e9107a020acd`) onto `legacy/dotnet-calculator` (`legacy/dotnet-calculator-v1`) and removed `.NET` files from the Android root branch.
