# Development Status Tracker (`docs/DEVELOPMENT_STATUS.md`)

> Status vocabulary (`SPEC.md` Section 12): **Not Started** | **In Progress** | **Implemented** | **Tested** | **Verified** *(confirmed on physical device or instrumented emulator)* | **Blocked**

## 1. Repository Owner Sign-Off Record
- **Architecture & Root Transition Approval**: Signed off per `SPEC.md` Section 12 prior to removing `.NET 8` files.
- **Legacy Baseline**: All 12 original `.NET 8` calculator files (`CalculatorApp.slnx`, `Calculator.Api/*`, `Calculator.Tests/*`) preserved at commit `0f87f2869deb1eb6961e539f46e6e9107a020acd` (7/7 passing `dotnet test` assertions) on `legacy/dotnet-calculator` (`legacy/dotnet-calculator-v1`).

---

## 2. Per-Feature & Subsystem Status Matrix

| Subsystem / Feature | Phase | Status | Files Created / Modified | Tests Added / Passed | Known Issues / Remaining Work |
|---|---|---|---|---|---|
| **Legacy `.NET 8` Calculator Archival & Android `.gitignore`** | Phase 1 | **Tested** | `.gitignore`, `scripts/archive-legacy-dotnet.sh`, `.github/workflows/archive-legacy-dotnet.yml`, `AGENTS.md`, `CLAUDE.md` | `git check-ignore` checks + `ArchitectureBootstrapVerificationTest` | Publish `origin/legacy/dotnet-calculator` via script/workflow on merge (bot token is scoped to `stitch/*` branches). |
| **Finalized `SPEC.md` & Single-Source Branding** | Phase 1 | **Tested** | `SPEC.md`, `gradle.properties`, `gradle/libs.versions.toml`, `build-logic/convention/*` | `ArchitectureBootstrapVerificationTest` (`SPEC` zero-placeholder & `applicationId` checks) | Owner may customize `appName` / `companyName` in `gradle.properties` before first signed APK. |
| **Phase 1 Documentation Suite (18 Docs)** | Phase 1 | **Tested** | `README.md`, `SECURITY.md`, `CHANGELOG.md`, `docs/*.md` (15 files) | `ArchitectureBootstrapVerificationTest` (`all 18 required Phase 1 documents exist`) | Keep updated at every Phase 2–8 milestone. |
| **27-Module Gradle Scaffold (`standard` & `offline` flavors)** | Phase 2 | **Tested** | `settings.gradle.kts`, `build.gradle.kts`, `:app`, `:domain`, 8 `:core:*`, 4 `:intelligence:*`, 13 `:feature:*`, `.github/workflows/ci.yml` | `./gradlew assembleStandardDebug assembleOfflineDebug test` + `verifyNetworkIsolation` + `verifyOfflineManifestNoInternet` | Expand bootstrap contracts into full Phase 2 repositories & navigation host. |
| **Keystore AES-256-GCM Wrapping (`userAuthenticationRequired = false`)** | Phase 2 | **Tested** | `core/security/.../KeystoreDatabaseKeyManager.kt` | `KeystoreKeyPolicyTest` (3 JUnit 5 tests: policy invariant, auth-binding rejection, AES-GCM tamper check) | Add instrumented Keystore StrongBox test on API 28–35 emulator in Phase 2/6. |
| **Encrypted Room + SQLCipher Bootstrap (`:core:database`)** | Phase 2 | **Tested** | `core/database/.../PrivateSmsDatabase.kt`, `core/database/schemas/*` | `DatabaseBootstrapTest` + KSP Room schema generation | Add remaining 25 domain entities & `MigrationTestHelper` suite in Phase 2–5. |
| **Privacy-Safe Redacting Logger (`:core:logging`)** | Phase 2 | **Tested** | `core/logging/.../PrivacySafeLogger.kt` | `SensitiveDataRedactorTest` | Add CI `logcat` scan during instrumented tests in Phase 3. |
| **Default SMS Role, Telephony Sync, Dual SIM & MMS** | Phase 3 | **Not Started** | Boundary in `core/telephony/.../SmsRoleStatusContract.kt` | `SmsRoleStatusContractTest` | Implement `RoleManager.ROLE_SMS`, receivers, services, provider sync, and MMS PDU codec in Phase 3. |
| **Onboarding, Inbox, Conversation & Compose UI** | Phase 3 | **Not Started** | Route descriptors in `:feature:onboarding`, `:feature:inbox`, `:feature:conversation`, `:feature:compose` | Destination route unit tests | Build full Compose screens & accessibility flows in Phase 3. |
| **Deterministic Classifier, TRAI `-P/-S/-T/-G` Rules & Labels** | Phase 4 | **Not Started** | `core/model/.../CoreModels.kt`, `:intelligence:rules`, `:intelligence:classifier` | `CoreModelsTest`, boundary tests | Implement JSON rule packs, 5-layer pipeline, and golden Indian SMS tests in Phase 4. |
| **OTP Manager, Spam/Blocking, Scam Banner & FTS Search** | Phase 4 | **Not Started** | `:intelligence:extractors`, `:intelligence:scam`, `:feature:blocking`, `:feature:search` | Boundary & route unit tests | Implement OTP extractor, sensitive clipboard actions, scam detector, and Room `@Fts4` search in Phase 4. |
| **Smart Reminders, Finance Passbook, Offers & Scheduler** | Phase 5 | **Not Started** | `:feature:reminders`, `:feature:finance`, `:feature:offers`, `:feature:scheduler` | Route unit tests | Implement extractors, twin-SMS deduplication, Smart Assist intents, and UUID-idempotent scheduler in Phase 5. |
| **App Lock, Private Vault & E2E Backup (`SAF` + `Drive`)** | Phase 6 | **In Progress** *(flavor split tested)* | `:feature:backup` (`src/standard` + `src/offline`), `:feature:applock`, `:feature:settings` | `BackupTransportPolicyTest` + `verifyOfflineManifestNoInternet` | Implement Argon2id/PBKDF2 + Tink AES-256-GCM archive writer, SAF/Drive sync, and Biometric locks in Phase 6. |
| **100k-Message Benchmarks, Baseline Profiles & Optional LiteRT** | Phase 7 | **Not Started** | — | — | Build `/ml` synthetic pipeline, Macrobenchmark module, and Baseline Profiles in Phase 7. |
| **Release Audit, Signed APK/AAB & 2-Week Daily Burn-In** | Phase 8 | **Not Started** | `docs/RELEASE_GUIDE.md` | — | Complete end-to-end device verification & release signing in Phase 8. |
