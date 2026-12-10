# Changelog

All notable changes to this project are documented in this file.
Format follows Keep a Changelog and Semantic Versioning.

## Unreleased — `0.1.0` (Phase 1–3 Bootstrap, Guided Onboarding, E2E Streaming Backup, Vault/Trash State Machine & Carrier MMS Transport)

### Added
- **Specification & Project Memory**:
  - Committed `SPEC.md` at repository root with all Section 0 project setting placeholders resolved to validated defaults.
  - Added `AGENTS.md` and `CLAUDE.md` recording repository owner sign-off per `SPEC.md` Section 12 and engineering guardrails.
- **Multi-Module Android Build System (`build-logic` + 27 Planned Modules + `:lint-checks`)**:
  - Added Gradle `8.11.1` wrapper with SHA-256 distribution checksum verification.
  - Centralized `appName=MySMSApp`, permanent lowercase `applicationId=com.mysmsapp.privatesms`, `compileSdk = 35`, `targetSdk = 35`, and `minSdk = 26` across `gradle.properties`, `gradle/libs.versions.toml`, and `build-logic` convention plugins.
  - Configured `standard` and `offline` product flavors enforcing zero `android.permission.INTERNET` in `offline` merged manifests and restricting `INTERNET` + `OkHttp` exclusively to `:feature:backup` (`standard` flavor).
  - Scaffolded all 27 planned modules (`:app`, `:domain`, 8 `:core:*`, 4 `:intelligence:*`, 13 `:feature:*`) plus custom Android Lint gate `:lint-checks` (`ForbiddenHttpClientDetector`).
  - Added verification Gradle tasks `checkArchitectureGates`, `verifyHttpClientIsolation`, `verifyNetworkIsolation`, `verifyLicenseCompliance`, `verifyPermissionsDoc`, `verifyNative16KbAlignment`, `verifyOfflineManifestNoInternet`, and `:app:verifyMergedManifestPermissions` plus `.github/workflows/ci.yml`.
- **Guided Restricted-Settings Onboarding & Role Recovery (`:feature:onboarding`, `:feature:settings`)**:
  - Implemented Android 13–15 sideload detection (`PackageManager.getInstallSourceInfo()`), initial `RoleManager.ROLE_SMS` trigger (`ECM_STATE_GUARDED_AND_ACKNOWLEDGED`), OEM-specific `Allow restricted settings` instructions (`RestrictedSettingsUnlockGuide`), `TelephonyAccessGuard`, `LostDefaultSmsBanner`, and `scripts/ci/verify_restricted_onboarding.sh`.
- **Platform `SmsManager` MMS Transport & Apache-2.0 AOSP Binary PDU Codec (`:core:telephony`, `:core:database`)**:
  - Adapted Apache-2.0 binary MMS PDU codec (`PduComposer`, `PduParser`, `PduPersister`, `PduCache`, `SqliteWrapper`, `ContentType`) from AOSP `packages/apps/Messaging` with root `NOTICE` attribution, malformed-input hardening, and PII-free logging.
  - Implemented `PlatformMmsClient` delegating outbound uploads to `sendMultimediaMessage` and inbound downloads to `downloadMultimediaMessage` with dual-SIM routing (`SubscriptionSmsManagerFactory`), carrier config limit reader (`MmsCarrierConfigReader`), raster image compression & SMIL builder (`MmsPduPayloadBuilder`), and `MMS_ERROR_*` actionable retry mapper (`MmsErrorMapper`).
  - Added scoped `MmsFileProvider` (`cacheDir/mms_pdu_staging`), immediate `PendingIntent` callback zero-wipe (`SecureFileDeleter`), periodic `WorkManager` sweep (`StalePduCleanupWorker`), `Telephony.Mms` persistence (`MmsPersistenceCoordinator`), normalized `EpochMillis` timestamps (`MmsTimestampMapper`), and encrypted Room + SQLCipher metadata synchronization (`PrivateSmsDatabase`).
- **Vault & Recycle Bin Ownership State Machine & Cryptography (`:core:database`, `:core:security`, `:core:telephony`, `:feature:settings`)**:
  - Explicit `PROVIDER_BACKED`, `VAULT_OWNED`, and `TRASH_OWNED` message ownership state machine (`VaultTrashStateMachine`) supporting all 8 transitions across SMS and Group MMS (`pdu`, `addr`, SMIL `part`, and `_data` media).
  - Google Tink `StreamingAead` (`AES256_GCM_HKDF_1MB`) MMS attachment encryption with `FileDescriptor.sync()` disk flush and SHA-256 read-back verification before provider deletion.
  - Biometric-independent Android Keystore key wrapping (`userAuthenticationRequired = false`) for SQLCipher (`net.zetetic:sqlcipher-android`) and Tink keysets, paired with PBKDF2-HMAC-SHA256 PIN + biometric session locking and `FLAG_SECURE` protection.
  - `SuppressionTombstoneEntity` and `TelephonySyncReconciler` preventing `ContentObserver` or periodic sync from pruning vaulted or trashed items, plus 30-day automatic Recycle Bin purge via `TrashPurgeWorker` (`WorkManager`).
  - Jetpack Compose `Vault & Recycle Bin` hub, `Private Vault`, `Recycle Bin`, `DefaultSmsRoleBanner`, and guided *"Restore hidden messages before switching default SMS app"* offboarding flow.
- **Streaming E2E Backup Cryptography (`:core:security`, `:feature:backup`)**:
  - Implemented constant-memory Google Tink `StreamingAead` (`AES256_GCM_HKDF_1MB`) backup/restore engine with Argon2id + 256-bit Crockford Base32 recovery-key dual-slot wrapping, `HMAC_SHA256_256BITTAG` header key commitment, protocol-aware SMS/MMS `RestoreFingerprinter`, and full `VAULT_OWNED` / `TRASH_OWNED` envelope & media support.
- **Phase 1 Documentation Suite (18 files)**:
  - Authored `README.md`, `SECURITY.md`, `CHANGELOG.md`, and all 15 `docs/*.md` architecture, schema, privacy, permissions, parity, roadmap, status, testing, compatibility, backup, dependency, UI, release, and troubleshooting specifications.

### Changed
- Replaced legacy Visual Studio `.gitignore` with clean Android/Kotlin/Gradle ignore rules including `sms_samples/private/` and keystore/secret exclusions.

### Archived
- Preserved legacy `.NET 8` Minimal API calculator (`CalculatorApp.slnx`, `Calculator.Api/`, `Calculator.Tests/` — 12 files, 7 passing xUnit tests from commit `0f87f2869deb1eb6961e539f46e6e9107a020acd`) onto `legacy/dotnet-calculator` (`legacy/dotnet-calculator-v1`) and removed `.NET` files from the Android root branch.
