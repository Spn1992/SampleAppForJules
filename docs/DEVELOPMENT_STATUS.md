# Development Status

| Feature / Deliverable | Status | Modules / Files | Verification |
|---|---|---|---|
| Multi-module Gradle, Hilt DI & `standard` / `offline` flavors | **Tested** | `settings.gradle.kts`, `build.gradle.kts`, `app/build.gradle.kts`, `gradle/libs.versions.toml` | `assembleOfflineDebug`, `assembleStandardDebug`, `verifyMergedManifestPermissions`, `SecurityAndManifestGuardrailsTest` |
| Install-source & OEM skin detection (`:core:model`, `:core:telephony`) | **Tested** | `InstallSourceClassification.kt`, `OemSkin.kt`, `InstallSourceDetector.kt` | `InstallSourceAndOemSkinTest`, `TelephonyGuardAndInstallSourceTest` |
| Reusable Restricted Settings Unlock UI (`:core:designsystem`) | **Tested** | `Theme.kt`, `RestrictedSettingsUnlockGuide.kt` | `OnboardingComposeUiAndScreenshotTest`, `SettingsRecoveryTest` |
| Guided SMS Onboarding State Machine (`:feature:onboarding`) | **Tested** | `OnboardingState.kt`, `OnboardingViewModel.kt`, `OnboardingScreen.kt` | `OnboardingViewModelTest`, `OnboardingComposeUiAndScreenshotTest`, `RestrictedSettingsInstrumentationTest` |
| Telephony Provider Isolation & Lost `ROLE_SMS` Recovery (`:core:telephony`, `:feature:settings`) | **Tested** | `BackgroundInboxSorter.kt`, `DefaultSmsManifestComponents.kt`, `SettingsViewModel.kt`, `SettingsScreen.kt` | `TelephonyGuardAndInstallSourceTest`, `SettingsRecoveryTest`, `verify_restricted_onboarding.sh --self-test` |
| HTTP Client Isolation Gate (Lint + Gradle) | **Tested** | `:lint-checks` (`ForbiddenHttpClientDetector`), root `verifyHttpClientIsolation` | `ForbiddenHttpClientDetectorTest`, `./gradlew checkArchitectureGates`, `./gradlew lint` |
| Apache-2.0 AOSP Binary PDU Codec Adaptation & `NOTICE` | **Tested** | `:core:telephony` (`com.android.messaging.mmslib.pdu.*`), `NOTICE`, `docs/DEPENDENCIES.md` | `verifyLicenseCompliance`, `AospPduCodecTest` |
| Platform `SmsManager` Outbound & Inbound MMS IPC | **Tested** | `PlatformMmsClient`, `MmsTransferResultReceiver` | `StagingAndCleanupTest`, `MmsPersistenceAndSyncTest` |
| Dual-SIM `SmsManager` Routing (API 26–30 & API 31+) | **Tested** | `SubscriptionSmsManagerFactory` | `DualSimRoutingTest` (`@Config(sdk = [26, 30, 31, 34])`) |
| Scoped `FileProvider` Staging & `WorkManager` Cleanup | **Tested** | `MmsFileProvider`, `MmsStagingFileManager`, `StalePduCleanupWorker`, `SecureFileDeleter` | `StagingAndCleanupTest`, `SecureFileDeleterTest` |
| Carrier Config Limits, Image Compression & `MMS_ERROR_*` Mapping | **Tested** | `MmsCarrierConfigReader`, `MmsPduPayloadBuilder`, `MmsErrorMapper` | `CarrierCompressionAndErrorMapperTest` |
| `WAP_PUSH_DELIVER` Malformed-Input Guard & PII-Free Logging | **Tested** | `WapPushDeliverReceiver`, `WapPushProcessor`, `PrivacySafeLogger` | `WapPushAndPrivacyLogTest`, `PrivacySafeLoggerTest` |
| System `Telephony.Mms` Persistence, Timestamp Normalization & Encrypted DB Sync | **Tested** | `MmsPersistenceCoordinator`, `PduPersister`, `MmsTimestampMapper`, `PrivateSmsDatabase` | `MmsPersistenceAndSyncTest`, `EpochMillisAndRetentionTest`, `MmsTimestampProviderRobolectricTest`, `EncryptedMmsDatabaseTest` |
| Streaming Backup Envelope (`StreamingAead` + Argon2id + 16 KB ELF Alignment) | **Tested** | `:core:security`, `:feature:backup` (`StreamingBackupEngine`, `DualSlotEnvelopeManager`) | `DualSlotEnvelopeAndKdfTest`, `StreamingBackupEngineTest`, `verifyNative16KbAlignment` |
| Real-Phone End-to-End Sideload Verification (`offline` APK) | **Implemented** (awaiting physical SIM test) | `app-offline-debug.apk` | Step-by-step checklist in `docs/TEST_PLAN.md` & `scripts/ci/verify_restricted_onboarding.sh` |
