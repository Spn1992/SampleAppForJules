# Architecture Overview

## 1. Module Graph

```mermaid
graph TD
    APP[":app (standard / offline)"] --> TELEPHONY[":core:telephony"]
    APP --> DB[":core:database"]
    APP --> BACKUP[":feature:backup"]
    APP --> SECURITY[":core:security"]
    APP --> LOGGING[":core:logging"]
    APP --> MODEL[":core:model"]
    TELEPHONY --> DB
    TELEPHONY --> SECURITY
    TELEPHONY --> LOGGING
    TELEPHONY --> COMMON[":core:common"]
    TELEPHONY --> MODEL
    DB --> SECURITY
    DB --> LOGGING
    DB --> COMMON
    DB --> MODEL
```

- **Network Boundary:** Only `:feature:backup` (in the `standard` flavor) may declare `INTERNET` / `ACCESS_NETWORK_STATE`. Every other module is verified free of HTTP client libraries and classes by `:lint-checks` (`ForbiddenHttpClientDetector`) and `./gradlew verifyHttpClientIsolation`.

## 2. MMS End-to-End Data Flow

### Outbound MMS (`PlatformMmsClient.sendMultimediaMessage`)
1. `SubscriptionSmsManagerFactory` binds `SmsManager` to the user-selected SIM (`createForSubscriptionId` on API 31+ or `getSmsManagerForSubscriptionId` on API 26–30).
2. `MmsCarrierConfigReader` queries `SmsManager.getCarrierConfigValues()` (`KEY_MMS_MAX_MESSAGE_SIZE_INT`, image dimensions, recipient limit).
3. `MmsPduPayloadBuilder` compresses raster images to fit the carrier byte/dimension budget, attaches audio/vCard/UTF-8 text + SMIL (`SmilBuilder`), and encodes binary `M-Send.req` bytes via adapted AOSP `PduComposer`.
4. `MmsPersistenceCoordinator` writes the `SendReq` to `Telephony.Mms.Outbox` (source of truth) and syncs metadata to encrypted `PrivateSmsDatabase`.
5. `MmsStagingFileManager` writes `send_<id>.pdu` into private `cacheDir/mms_pdu_staging/` and grants a narrow single-file read URI via `MmsFileProvider`.
6. `SmsManager.sendMultimediaMessage` sends the PDU over the OS radio's cellular MMS APN.
7. `MmsTransferResultReceiver` verifies the explicit `PendingIntent` auth token, wipes/deletes the staged cache file via `SecureFileDeleter`, maps `MMS_ERROR_*` via `MmsErrorMapper`, and moves the message to `Telephony.Mms.Sent` (or records retryable/permanent error state).

### Inbound MMS (`WapPushDeliverReceiver` -> `WapPushProcessor`)
1. `WapPushDeliverReceiver` (`BROADCAST_WAP_PUSH`) validates intent action, MIME type (`application/vnd.wap.mms-message`), and payload size bounds.
2. `SubscriptionSmsManagerFactory.extractSubscriptionIdFromIntent` resolves the exact receiving SIM (`subId`) on dual-SIM phones.
3. Hardened AOSP `PduParser` decodes `M-Notification.ind` (or `M-Delivery.ind` / `M-Read-Orig.ind`) without crashing on malformed/truncated bytes and without logging PII.
4. `MmsPersistenceCoordinator` persists `NotificationInd` to `Telephony.Mms.Inbox` and syncs encrypted metadata.
5. `PlatformMmsClient.downloadMultimediaMessage` creates a target file in `cacheDir/mms_pdu_staging/`, grants single-file write/read URI permission via `MmsFileProvider`, and delegates download to `SmsManager.downloadMultimediaMessage` on the receiving SIM.
6. Upon `PendingIntent` completion, `PlatformMmsClient.handleTransferCallback` reads `RetrieveConf`, immediately wipes the staged file, persists full parts/addresses to `Telephony.Mms.Inbox`, removes the superseded `NotificationInd`, and updates `PrivateSmsDatabase`.
7. `StalePduCleanupWorker` runs every 6 hours via `WorkManager` to sweep any orphaned `.pdu` files older than 30 minutes.
