# Test Plan & Real-Device Verification Checklist

## 1. Automated Verification Suite

1. **HTTP Isolation & License Gates:**
   - `./gradlew checkArchitectureGates`
   - `./gradlew :lint-checks:test :core:telephony:lintDebug :app:lintOfflineDebug :app:lintStandardDebug`
2. **Unit & Robolectric Tests:**
   - **PDU Composition & Parsing (`AospPduCodecTest`):** `SendReq` (JPEG image, AMR audio, UTF-8 vCard, Hindi/Unicode text, SMIL, group MMS `TO` headers), `NotificationInd`, `RetrieveConf`, `SendConf`, `DeliveryInd`, `AcknowledgeInd`, `NotifyRespInd`.
   - **Malformed `WAP_PUSH_DELIVER` & Zero-PII Logs (`WapPushAndPrivacyLogTest`):** Null intent, wrong MIME type, empty/truncated/corrupt `"data"` byte arrays, oversized length headers, invalid `file://` contentLocation; verifies zero crashes and scans logs to confirm zero phone numbers, attachment names, or message text appear.
   - **Scoped `FileProvider` & Cleanup (`StagingAndCleanupTest`):** Single-file URI generation under `cacheDir/mms_pdu_staging/`, immediate callback wipe/deletion, and periodic `WorkManager` `StalePduCleanupWorker` sweep of stale `.pdu` files.
   - **Dual-SIM Routing (`DualSimRoutingTest`):** API 31+ `SmsManager.createForSubscriptionId` and API 26–30 `getSmsManagerForSubscriptionId` fallback, plus Jio/Airtel dual-SIM `WAP_PUSH_DELIVER` subscription extraction.
   - **Carrier Config, Compression & `MMS_ERROR_*` Mapping (`CarrierCompressionAndErrorMapperTest`):** Downscales & JPEG-compresses oversized images to carrier byte/pixel bounds; maps all `MMS_ERROR_*` codes to retry states.
   - **Provider Persistence & Encrypted DB Sync (`MmsPersistenceAndSyncTest`):** `Outbox` -> `Sent` transition, `NotificationInd` -> `RetrieveConf` replacement in `Inbox`, `DeliveryInd` status update, and Room metadata sync.

## 2. Step-by-Step Real-Phone Testing (`offline` APK on Android 8.0 – 14/15)

1. Build and install the `offline` APK:
   ```bash
   ./gradlew assembleOfflineDebug
   adb install -r app/build/outputs/apk/offline/debug/app-offline-debug.apk
   ```
2. Verify zero `INTERNET` permission on device:
   ```bash
   adb shell dumpsys package com.mysmsapp.privatesms.offline | grep -E "INTERNET|FOREGROUND_SERVICE|CHANGE_NETWORK_STATE"
   # Expected output: empty (zero matches)
   ```
3. Launch **MySMSApp Offline** and tap **Set as Default SMS App**, granting `ROLE_SMS`.
4. **Outbound Media & Group MMS:** Send a high-resolution photo (> 3 MB), a `.vcf` vCard, and a multi-recipient group MMS over your chosen SIM (e.g., Airtel or Jio) with Wi-Fi off / mobile data enabled. Confirm compression under carrier limit and transition from `Outbox` to `Sent`.
5. **Inbound Dual-SIM MMS:** Send an MMS from another phone to SIM 2 on a dual-SIM phone. Confirm `WAP_PUSH_DELIVER` parses the header, downloads the attachment on SIM 2, removes the staged `.pdu` file from `cache/mms_pdu_staging/`, and displays actionable APN/data guidance if mobile data is toggled off.
