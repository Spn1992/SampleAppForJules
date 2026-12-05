# AGENTS.md — Engineering Rules & Architectural Guardrails

All changes in this repository must follow these rules:

## 1. Single-Source Branding & Restricted Settings Guardrails
- **Single-Source Branding**: App name (`MySMSApp`) and application ID (`com.MySMSApp.privatesms`) are defined in `gradle.properties` and exposed via Gradle `resValue`/`BuildConfig`. Never hardcode divergent package IDs across modules.
- **Restricted Settings Guardrail (Android 13–15)**: Never call `@SystemApi` `EnhancedConfirmationManager`, `MANAGE_ENHANCED_CONFIRMATION_STATES`, or reflection. Always detect sideloaded installs on API 33+ via `PackageManager.getInstallSourceInfo().packageSource` (`PACKAGE_SOURCE_LOCAL_FILE = 3` or `PACKAGE_SOURCE_DOWNLOADED_FILE = 4`) and trigger `RoleManager.createRequestRoleIntent(RoleManager.ROLE_SMS)` **before** opening `Settings.ACTION_APPLICATION_DETAILS_SETTINGS`.
- **Zero Provider Access Until Authorized**: Never read, modify, or delete Telephony provider rows while onboarding is incomplete or when `RoleManager.ROLE_SMS` is not held (`TelephonyAccessGuard`).

## 2. Data Safety & Ownership Invariants
- **Golden Rule**: Never silently lose, corrupt, or leak an SMS or MMS message, group MMS recipient (`addr`), SMIL layout (`part`), or binary media stream (`_data`).
- **Explicit Ownership States**:
  - `PROVIDER_BACKED`: Active inbox messages live in Android's `TelephonyProvider` (`content://sms`, `content://mms`); SQLCipher stores metadata and FTS entries only.
  - `VAULT_OWNED` and `TRASH_OWNED`: Zero cleartext rows or media files may remain in `TelephonyProvider`. Full SMS/MMS envelopes reside in SQLCipher and media bytes reside in Tink `StreamingAead` (`AES256_GCM_HKDF_1MB`) files under `filesDir/vault_attachments/`.
- **Write-Ahead Order Before Provider Delete**:
  1. Snapshot full SMS or MMS (`pdu` + `addr` + `part`) envelope from `TelephonyProvider`.
  2. Stream-encrypt every MMS `_data` part via Tink `StreamingAead`, invoke `FileDescriptor.sync()`, and decrypt-verify SHA-256 + byte length.
  3. Commit SQLCipher `@Transaction` writing archived envelope tables, `SuppressionTombstoneEntity`, `MessageMetaEntity` state change, and FTS removal.
  4. Delete cleartext rows from `TelephonyProvider`. If steps 1–3 fail, abort without modifying `TelephonyProvider` and clean up staged `.tink` files.

## 3. Cryptographic, Accessibility & Privacy Guardrails
- **Never bind encryption keys to biometric enrollment**: Android Keystore keys wrapping the SQLCipher passphrase or Tink keyset MUST set `setUserAuthenticationRequired(false)` so enrolling a new fingerprint never causes `KeyPermanentlyInvalidatedException` and catastrophic vault loss.
- **No custom cryptography**: Use SQLCipher (`net.zetetic:sqlcipher-android`), Google Tink (`com.google.crypto.tink:tink-android`), Argon2id (`com.lambdapioneer.argon2kt:argon2kt`), and standard PBKDF2-HMAC-SHA256 (≥ 600,000 iterations) + AES-256-GCM.
- **Screen & Search Isolation**:
  - Always apply `FLAG_SECURE` (`FlagSecureEffect`) on Private Vault / Private Conversation screens.
  - Exclude `VAULT_OWNED` and `TRASH_OWNED` items from `MessageSearchFtsEntity`, inbox queries, and notifications (`MessageNotificationPrivacyFilter`).
  - Never log message bodies, phone numbers, addresses, or OTPs.
- **Strict Network Isolation**:
  - Only `:feature:backup` may perform network calls (HTTPS to Google Drive `appDataFolder` for end-to-end encrypted backups in the `standard` flavor).
  - Keep `PrivacySearchNotificationAndArchitectureTest` and `SecurityAndManifestGuardrailsTest` green: no other module may reference HTTP clients, and the `offline` product flavor must never request `android.permission.INTERNET` or `ACCESS_NETWORK_STATE`.
- **Accessibility**: All interactive Compose elements must maintain at least `48.dp` touch target height/size, heading semantics, and polite live-region announcements for state transitions.

## 4. Database, Native Alignment & Dependency Hygiene
- Every Room schema change in `:core:database` requires an explicit, tested `Migration` in `PrivateSmsDatabase` (never enable `fallbackToDestructiveMigration` in production) and an update to `docs/DATABASE_SCHEMA.md`.
- Record any dependency additions or upgrades in `docs/DEPENDENCIES.md` (Apache 2.0 / BSD / MIT / EPL-compatible licenses only; never copy GPL/AGPL code) and keep `./gradlew verifyNative16KbAlignment` green (`0x4000` ELF alignment).

## 5. Verification Before Commit
- Always run baseline `.NET` tests, Android unit/Robolectric/Compose UI tests, Lint, dual-flavor APK builds, and CI script self-tests before pushing:
  ```bash
  dotnet test CalculatorApp.slnx
  ./gradlew verifyNative16KbAlignment :core:model:test testDebugUnitTest lintDebug :app:lintStandardDebug :app:lintOfflineDebug :feature:backup:lintStandardDebug :feature:backup:lintOfflineDebug :feature:settings:lintStandardDebug :feature:settings:lintOfflineDebug assembleStandardDebug assembleOfflineDebug assembleStandardDebugAndroidTest
  ./scripts/ci/verify_restricted_onboarding.sh --self-test
  ```
- Never commit secrets, keystores, real SMS samples, or mockup reference files from `/tmp/stitch/design`.
