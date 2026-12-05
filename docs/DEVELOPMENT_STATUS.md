# Development Status

| Feature / Deliverable | Status | Modules / Files | Verification |
|---|---|---|---|
| Multi-module Gradle & `standard` / `offline` flavors | **Tested** | `settings.gradle.kts`, `build.gradle.kts`, `app/build.gradle.kts`, `gradle/libs.versions.toml` | `assembleOfflineDebug`, `assembleStandardDebug`, `verifyMergedManifestPermissions` |
| HTTP Client Isolation Gate (Lint + Gradle) | **Tested** | `:lint-checks` (`ForbiddenHttpClientDetector`), root `verifyHttpClientIsolation` | `ForbiddenHttpClientDetectorTest`, `ArchitectureGatesTest`, `./gradlew lint` |
| Apache-2.0 AOSP Binary PDU Codec Adaptation & `NOTICE` | **Tested** | `:core:telephony` (`com.android.messaging.mmslib.pdu.*`), `NOTICE`, `docs/DEPENDENCIES.md` | `verifyLicenseCompliance`, `AospPduCodecTest` |
| Platform `SmsManager` Outbound & Inbound MMS IPC | **Tested** | `PlatformMmsClient`, `MmsTransferResultReceiver` | `PlatformMmsClientTest` |
| Dual-SIM `SmsManager` Routing (API 26–30 & API 31+) | **Tested** | `SubscriptionSmsManagerFactory` | `DualSimRoutingTest` (`@Config(sdk = [26, 30, 31, 34])`) |
| Scoped `FileProvider` Staging & `WorkManager` Cleanup | **Tested** | `MmsFileProvider`, `MmsStagingFileManager`, `StalePduCleanupWorker`, `SecureFileDeleter` | `StagingAndCleanupTest` |
| Carrier Config Limits, Image Compression & `MMS_ERROR_*` Mapping | **Tested** | `MmsCarrierConfigReader`, `MmsPduPayloadBuilder`, `SmilBuilder`, `MmsErrorMapper` | `CarrierCompressionAndErrorMapperTest` |
| `WAP_PUSH_DELIVER` Malformed-Input Guard & PII-Free Logging | **Tested** | `WapPushDeliverReceiver`, `WapPushProcessor`, `PrivacySafeLogger` | `WapPushAndPrivacyLogTest` |
| System `Telephony.Mms` Persistence & Encrypted DB Sync | **Tested** | `MmsPersistenceCoordinator`, `PduPersister`, `PrivateSmsDatabase`, `RoomMmsMetadataSyncRepository` | `MmsPersistenceAndSyncTest` |
| Real-Phone End-to-End Sideload Verification (`offline` APK) | **Implemented** (awaiting physical SIM test) | `app-offline-debug.apk` | Step-by-step checklist in `docs/TEST_PLAN.md` |
