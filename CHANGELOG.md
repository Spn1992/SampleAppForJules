# Changelog

## [0.1.0] - 2026-12-05

### Added
- Multi-module Android Gradle architecture (`:app`, `:lint-checks`, `:core:model`, `:core:common`, `:core:logging`, `:core:security`, `:core:database`, `:core:telephony`, `:feature:backup`) with `standard` and `offline` product flavors.
- Adapted Apache-2.0 binary MMS PDU codec (`PduComposer`, `PduParser`, `PduPersister`, `PduCache`, `SqliteWrapper`, `ContentType`) from AOSP `packages/apps/Messaging` with `NOTICE` attribution, malformed-input hardening, and PII-free logging.
- Platform `SmsManager` IPC transport (`PlatformMmsClient`) delegating outbound uploads to `sendMultimediaMessage` and inbound downloads to `downloadMultimediaMessage` with dual-SIM routing (`createForSubscriptionId` on API 31+ and subscription lookup on API 26–30).
- Scoped `MmsFileProvider` (`cacheDir/mms_pdu_staging`), immediate `PendingIntent` callback wipe/cleanup (`SecureFileDeleter`), and periodic `WorkManager` sweep (`StalePduCleanupWorker`).
- Carrier config limit reader (`MmsCarrierConfigReader`), raster image compressor & SMIL builder (`MmsPduPayloadBuilder`), and `MMS_ERROR_*` actionable retry mapper (`MmsErrorMapper`).
- System `Telephony.Mms` persistence coordinator (`MmsPersistenceCoordinator`) paired with encrypted Room + SQLCipher metadata synchronization (`PrivateSmsDatabase`).
- Custom Android Lint gate (`ForbiddenHttpClientDetector`), Gradle HTTP isolation gate (`verifyHttpClientIsolation`), license compliance gate (`verifyLicenseCompliance`), and merged manifest permission verifier (`verifyMergedManifestPermissions`).
