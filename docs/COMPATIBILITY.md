# Android Version, Restricted Settings, OEM & Carrier Compatibility (`docs/COMPATIBILITY.md`)

This document details how **MySMSApp** (`com.mysmsapp.privatesms`) handles Android OS versions (API 26–35), Android 13+ Enhanced Confirmation Mode (`Allow restricted settings`), Vault/Trash default-SMS write semantics, OEM skins, and Indian & global telecom carriers across both `standard` and `offline` product flavors.

---

## 1. Supported Android API Matrix (`minSdk = 26` to `targetSdk = 35`)

| Android Version | API | Default SMS & Restricted Settings (`ECM`) | Dual-SIM `SmsManager` & Platform Handling in `MySMSApp` |
|---|---|---|---|
| **Android 8.0 / 8.1 (Oreo)** | 26–27 | `Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT`; no ECM | Single-step default SMS prompt; `SmsManager.getSmsManagerForSubscriptionId(subId)`; `MmsFileProvider` `cache-path` URI grant to `com.android.mms.service` / `com.android.phone`; notification channels (`NotificationChannelSpec`); Keystore TEE. |
| **Android 9 (Pie)** | 28 | `ACTION_CHANGE_DEFAULT`; no ECM | StrongBox Keystore (`FEATURE_STRONGBOX_KEYSTORE`) probed when wrapping SQLCipher/Tink master keys, falling back cleanly to TEE. |
| **Android 10 (Q)** | 29 | `RoleManager.ROLE_SMS`; no ECM | Mandatory transition to `RoleManager.ROLE_SMS` **before** any runtime SMS permission prompt; Scoped Storage enforced (`Context.filesDir/vault_attachments/` & SAF backups); `MMS_ERROR_INVALID_SUBSCRIPTION_ID` / `MMS_ERROR_INACTIVE_SUBSCRIPTION`. |
| **Android 11 (R)** | 30 | `RoleManager.ROLE_SMS`; no ECM | Package visibility independent via OS `SmsManager` binder IPC; Smart Assist uses standard `ACTION_VIEW` HTTPS intents without broad package enumeration. |
| **Android 12 / 12L (S)** | 31–32 | `RoleManager.ROLE_SMS`; no ECM | Material You Dynamic Colour; `context.getSystemService(SmsManager::class.java).createForSubscriptionId(subId)`; `MMS_ERROR_MMS_DISABLED_BY_CARRIER`; `SCHEDULE_EXACT_ALARM` introduced; explicit `PendingIntent.FLAG_IMMUTABLE` (`FLAG_MUTABLE` strictly for inline `RemoteInput` & explicit MMS result intents). |
| **Android 13 (Tiramisu)** | 33 | `RoleManager.ROLE_SMS` + ECM active for `PACKAGE_SOURCE_LOCAL_FILE` (`3`) & `PACKAGE_SOURCE_DOWNLOADED_FILE` (`4`) | Guided 3-step unlock flow (`RoleTrigger` → `AppInfoUnlock` → `LifecycleResumeEffect` → `FinalGrant`) + runtime `POST_NOTIFICATIONS` + `ClipDescription.EXTRA_IS_SENSITIVE` + `MMS_ERROR_TOO_LARGE_FOR_TRANSPORT`. |
| **Android 14 (Upside Down Cake)** *(Primary Test OS)* | 34 | `RoleManager.ROLE_SMS` + ECM active for local & downloaded APKs | Guided 3-step unlock flow; strict `FLAG_MUTABLE` validation satisfied via explicit component `Intent(context, MmsTransferResultReceiver::class.java)`; automatic inexact alarm + WorkManager fallback when `SCHEDULE_EXACT_ALARM` is denied. |
| **Android 15 (Vanilla Ice Cream)** *(Target SDK)* | 35 | `RoleManager.ROLE_SMS` (`EnhancedConfirmationService` guards `ROLE_SMS` + SMS permissions) | Guided 3-step unlock flow; `enableEdgeToEdge()`; 16 KB (`0x4000`) ELF page-size compatibility verified across `sqlcipher-android` `4.21.0`, `argon2kt` `1.6.0`, and `litert` `2.4.1`. |

### Why MySMSApp Triggers `RoleManager.ROLE_SMS` Before Opening App Info
On Android 13+, AOSP `EnhancedConfirmationService` keeps the **Allow restricted settings** menu item hidden until a guarded permission or role request is attempted and blocked (`ECM_STATE_GUARDED_AND_ACKNOWLEDGED`). Therefore:
1. `:feature:onboarding` (and `:feature:settings` during role recovery) **always** launches `RoleManager.createRequestRoleIntent(RoleManager.ROLE_SMS)` first.
2. Only after control returns with `RoleManager.isRoleHeld(RoleManager.ROLE_SMS) == false` on a guarded install source (`PACKAGE_SOURCE_LOCAL_FILE` or `PACKAGE_SOURCE_DOWNLOADED_FILE`) does the app deep-link to `Settings.ACTION_APPLICATION_DETAILS_SETTINGS` (`package:com.mysmsapp.privatesms`).
3. No hidden `@SystemApi` (`EnhancedConfirmationManager`) or reflection is ever called.

---

## 2. Default SMS Write Access & Vault/Trash Offboarding

- On all Android versions (API 26+), **only the current Default SMS app has write/delete permission on `TelephonyProvider` (`content://sms` and `content://mms`)**.
- Moving `PROVIDER_BACKED` messages into `Private Vault` (`VAULT_OWNED`) or `Recycle Bin` (`TRASH_OWNED`) deletes cleartext rows from `TelephonyProvider` after committing encrypted SQLCipher + Tink `StreamingAead` copies, and therefore requires holding `RoleManager.ROLE_SMS`.
- Re-materializing `VAULT_OWNED` or `TRASH_OWNED` messages back into `TelephonyProvider` (`UNVAULT_TO_INBOX`, `RESTORE_TRASH_TO_INBOX`, or guided offboarding) must be performed **before** switching the Default SMS role to another app.
- If the user switches Default SMS apps externally while hidden items remain in Vault/Trash, `LostDefaultSmsBanner` and `DefaultSmsRoleBanner` alert the user and offer guided role recovery or encrypted SAF backup export.

---

## 3. OEM Skin Instructions for `Allow restricted settings` & Background Operation

When MySMSApp opens **App Info** via `Settings.ACTION_APPLICATION_DETAILS_SETTINGS`, the exact placement of **Allow restricted settings** varies by OEM skin. Both `:feature:onboarding` and `:feature:settings` detect `Build.MANUFACTURER` automatically and allow switching skins inline:

### Google Pixel (Stock Android 13, 14, 15)
1. Tap **Open App Info** in MySMSApp.
2. Tap the **3-dot overflow menu (`⋮`)** in the top-right corner of the **App info** screen.
3. Tap **Allow restricted settings**, authenticate with fingerprint/face/PIN, and press **Back** to return to MySMSApp.

### Samsung (One UI 5, 6, 7 — Android 13–15)
1. Tap **Open App Info** in MySMSApp, then tap the **3-dot menu (`⋮`)** in the top-right corner.
2. Tap **Allow restricted settings** and verify your PIN, pattern, or biometrics.
3. **One UI 6+ Auto Blocker note:** Ensure **Settings → Security and privacy → Auto Blocker → Maximum restrictions** is turned off while granting default SMS access.
4. **Group MMS note:** Group MMS (`pdu` + multiple `addr` rows + SMIL `application/smil` `part`) uses `ContentResolver` streams exclusively without touching private `/data/user_de/0/com.android.providers.telephony/` paths.

### Xiaomi / Redmi / POCO (MIUI 14 & HyperOS — Android 13–15)
1. Tap **Open App Info** in MySMSApp, scroll near the bottom of **App info** (or tap **More (`⋯`)**), and tap **Allow restricted settings**.
2. Complete Xiaomi's **10-second security warning countdown** and confirm your lock-screen PIN/biometric.
3. **Service SMS & Battery note:** Under **App info → Other permissions**, verify **Service SMS** (`Notify for service SMS`) is allowed for OTP/bank SMS delivery. Aggressive battery management may delay `TrashPurgeWorker`, which catches up idempotently via `purge_eligible_at_millis <= nowMillis`.

### OnePlus / OPPO / Realme (OxygenOS 13–15 & ColorOS 13–15) & Vivo / iQOO (Funtouch OS / OriginOS)
1. Tap **Open App Info**, tap the **3-dot overflow icon (`⋮`)** in the top-right corner, select **Allow restricted settings**, and authenticate.
2. Return to MySMSApp; `LifecycleResumeEffect` automatically prompts to finalize `RoleManager.ROLE_SMS`.

### Indian Carriers (Jio, Airtel, Vi, BSNL)
- Dual-SIM `sub_id` values on both SMS and MMS `pdu` rows are preserved verbatim inside `ArchivedSmsEnvelopeEntity.subId` and `ArchivedMmsPduEntity.subId` across Vault/Trash round-trips.

---

## 4. OEM Background, URI Grant & Dual-SIM Mitigations (India Market)

| OEM / Skin | Known Telephony & Background Quirks | Mitigation in `MySMSApp` & Recommended User Setting |
|---|---|---|
| **Xiaomi / Redmi / POCO** (HyperOS / MIUI) | Separate "Autostart" toggle + MIUI "Service SMS" interception + aggressive background freeze. | `WapPushDeliverReceiver` uses bounded `goAsync()` and immediately hands off MMS download to OS `com.android.mms.service`; `StalePduCleanupWorker` sweeps orphaned cache files. User guide recommends **Autostart** + **Service SMS**. |
| **Samsung** (One UI) | "Deep sleeping apps" list suppresses alarms; secondary-SIM MMS requires "Allow MMS messages" / data switching enabled. | `SubscriptionSmsManagerFactory` checks `EXTRA_SUBSCRIPTION_INDEX` and slot extras; `MmsErrorMapper` guides users on `MMS_ERROR_NO_DATA_NETWORK`. Recommend **Battery → Unrestricted**. |
| **Realme / Oppo / OnePlus** (ColorOS / OxygenOS) | App Quick Freeze & aggressive URI permission revocation. | `MmsStagingFileManager` grants temporary read/write URI permissions to both `com.android.mms.service` and `com.android.phone` and revokes them only after the `PendingIntent` callback arrives. |
| **Vivo / iQOO** (FuntouchOS / OriginOS) | MediaTek dual-SIM builds may populate `slot` or `sub_id` instead of `EXTRA_SUBSCRIPTION_INDEX`; background power block stops `BOOT_COMPLETED`. | `SubscriptionSmsManagerFactory.extractSubscriptionIdFromIntent` inspects `EXTRA_SUBSCRIPTION_INDEX`, `subscription`, `sub_id`, and `slot`. |
| **Motorola & Google Pixel** (Stock Android) | Reference AOSP `MmsService`, `RoleManager`, and StrongBox behaviour; strict Android 14+ check against implicit `FLAG_MUTABLE` `PendingIntent`s. | `PlatformMmsClient` constructs an explicit component `Intent(context, MmsTransferResultReceiver::class.java)` with cryptographic callback token. |

---

## 5. Indian & Global Telecom Carrier Compatibility (`Jio`, `Airtel`, `Vi`, `BSNL`)

`MmsCarrierConfigReader` queries `SmsManager.getCarrierConfigValues()` per SIM before compressing attachments, falling back to **300 KiB (`307,200` bytes)** and **640×480 px** if a carrier omits config keys.

| Carrier | TRAI DLT Headers (`-P/-S/-T/-G`) | Multipart / Unicode SMS | Typical Max MMS Size & APN Behaviour | Known Limitations & Guidance |
|---|---|---|---|---|
| **Bharti Airtel** *(Primary Test Carrier)* | Full `XX-XXXXXX-T/S/P/G` support (`AD-AIRTEL-S`, `AX-HDFCBK-T`). | GSM-7 (160/153 chars) & UCS-2 Hindi/regional (70/67 chars). | 300 KiB (`307,200` B); `airtelmms` / `airtelgprs.com` MMSC. | Requires active mobile data / secondary-SIM MMS data switching on the Airtel SIM. |
| **Reliance Jio** | Full TRAI DLT suffix support (`JX-JIOINF-S`, `JM-...-T`). | VoLTE/IMS SMS transport; fast multipart assembly. | 300 KiB – 1 MiB (plan/circle dependent); pure VoLTE/IP network (`jionet` + IMS/MMS APN). | Some prepaid circles disable MMSC (`MMS_ERROR_MMS_DISABLED_BY_CARRIER`); `MmsErrorMapper` surfaces clear carrier-plan guidance instead of infinite retries. |
| **Vi (Vodafone Idea)** | Full TRAI DLT suffix support (`VM-...`, `VD-...`, `VK-...`). | Standard GSM/IMS multipart. | 300 KiB; `portalnmms` / `www` APN. | Missing MMSC proxy/port after manual APN edits triggers `MMS_ERROR_INVALID_APN` ("Reset APN to default"). |
| **BSNL** | Legacy 6-char + newer `-G/-T/-S/-P` DLT headers (`BP-...`, `BS-...`). | Standard GSM-7 / UCS-2; higher latency on 2G/3G fallback cells. | 300 KiB; `bsnlmms` APN. | Never fake "Delivered" when delivery reports lag; high latency on 2G/EDGE returns retryable `MMS_ERROR_IO_ERROR` / `MMS_ERROR_RETRY`. |
| **US / EU Carriers** (T-Mobile, AT&T, Verizon, Vodafone EU) | Standard short codes & E.164 numbers. | Full GSM-7 / UCS-2 multipart. | 600 KiB – 1.2 MiB; full group MMS (`MMS_MULTIPART_RELATED` with multiple `TO`/`CC` headers). | Images are automatically downscaled and JPEG-compressed to fit `KEY_MMS_MAX_MESSAGE_SIZE_INT`. |

### 5.1 Indian Carrier MMSC Gateway WSP & `WAP-209` PDU Quirks (`:core:telephony`)
`MySMSApp` encodes and decodes MMS PDUs in clean-room Kotlin (`MmsPduCodec`) atop `SmsManager.sendMultimediaMessage` / `downloadMultimediaMessage` with temporary single-file `FileProvider` cache URIs (`cacheDir/mms_pdu_staging/`), accommodating observed Indian MMSC quirks without app-process HTTP sockets:

- **Airtel (`airtelmms.com`)**:
  - Emits `WAP-230` well-known short-integer media types (`0x9E` for `image/jpeg`, `0x83` for `text/plain`) alongside textual `X-Mms-*` / `X-Nokia-*` application headers in `M-Retrieve.conf`. `MmsPduCodec` decodes both binary short-integer and string MIME forms and skips unknown self-framing WSP extension headers without breaking byte alignment.
  - Rejects MMSC socket routing when cellular data is disabled on the Airtel SIM slot while Wi-Fi is connected (`MMS_ERROR_NO_DATA_NETWORK` / `MMS_ERROR_DATA_DISABLED`), mapped by `MmsErrorMapper` to an actionable `"Enable SIM Mobile Data & Retry"` state.
- **Reliance Jio (IMS / VoLTE MMSC)**:
  - Frequently tags Hindi/Devanagari and regional Unicode subjects or text parts with `UTF-8` (`MIBenum 106` / `0xEA` short-int) or `UTF-16` (`MIBenum 1015` / `0x02 0x03 0xF7` long-int) and returns `MMS_ERROR_MMS_DISABLED_BY_CARRIER` (`12`) or `M-Send.conf` `ERR_SERVICE_DENIED` (`0x82` / `0xE1`) on plans/circles without MMSC provisioning.
  - `MmsCharset` handles both short-int `UTF-8` and BOM-aware `UTF-16`/`UTF-16BE`/`UTF-16LE` tags, and `MmsErrorMapper` disables futile retries when the carrier plan explicitly blocks MMS.
- **Vi — Vodafone Idea**:
  - Legacy gateway clusters occasionally omit `0x80` (`Address-present-token`) inside the `From` (`0x89`) `Value-length` window, omit double quotes on WSP `Content-ID` (`0xC0`) part headers, and enforce `300 KB` (`307,200` byte) payload ceilings.
  - `MmsPduCodec` tolerates unquoted `Content-ID` tokens and raw `From` encoded strings (recording `NON_STANDARD_FROM_TOKEN`), while `MmsCarrierConfigResolver` defaults to a conservative `300 KB` cap and `MmsAttachmentPreparer` downscales/compresses oversized JPEG/PNG/WebP images before staging.
- **BSNL**:
  - Default SIM profiles often ship without a valid MMSC URL (`MMS_ERROR_CONFIGURATION_ERROR` / `MMS_ERROR_INVALID_APN`), sometimes return single-part non-multipart `text/plain` error bodies in `M-Retrieve.conf`, and rarely deliver `M-Delivery.ind` (`0x86`) on 2G/3G fallback cells.
  - `MmsPduCodec` safely wraps non-multipart `Retrieve.conf` bodies, `MmsProviderPersistenceAdapter` marks outbound MMS delivered **only** upon receiving an authentic `M-Delivery.ind` (`status = Retrieved 0x81`), and `MmsErrorMapper` directs users to verify SIM APN settings.

---

## 6. VPN, Firewall, CI Sideload Reproduction (`adb install --package-source 4`) & Platform Limits

- **VPN & App-Firewall Isolation:** Because `MySMSApp` delegates all MMSC traffic to the OS radio/telephony process (`com.android.mms.service`) over the dedicated cellular `NET_CAPABILITY_MMS` network—and the `offline` APK holds zero `INTERNET` permission—app-level firewalls blocking `MySMSApp` do **not** break MMS.
- **Developer & CI Sideload Reproduction:** Plain `adb install app-offline-debug.apk` whitelists restricted permissions in AOSP `PackageManagerShellCommand`, bypassing Enhanced Confirmation Mode. On Android 15+ (API 35+), `adb install --package-source 4` natively sets `PACKAGE_SOURCE_DOWNLOADED_FILE` (`4`); on Android 13–14 (API 33–34) where AOSP `pm install` predates `--package-source`, the verification script automatically falls back to guarding `ACCESS_RESTRICTED_SETTINGS` via `appops`:

```bash
# Exercises both plain adb install and sideloaded PACKAGE_SOURCE_DOWNLOADED_FILE (4):
./scripts/ci/verify_restricted_onboarding.sh --mode both
```

- **RCS / Jibe Chat Out of Scope:** Google/GSMA provide **no public Android API** for third-party default SMS apps to send/receive RCS messages. Users switching from Google Messages should **turn off RCS chats** in Google Messages before switching so contacts fall back to standard SMS/MMS (`docs/TROUBLESHOOTING.md`).
- **Clipboard Auto-Clear on Android 13+:** Android 13+ automatically clears clipboard after ~1 hour and restricts background clipboard modification; our opt-in timer clears clipboard while foregrounded and relies on `EXTRA_IS_SENSITIVE` + OS auto-expiry in background.
