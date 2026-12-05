# Android, OEM & Carrier Compatibility Guide

`MySMSApp` targets **Android 8.0 (API 26) through Android 15 (API 35)** across both `standard` and `offline` product flavors.

## 1. Scope Boundaries (RCS Out of Scope)

- **Standard SMS & MMS Only:** `MySMSApp` implements GSM/3GPP SMS (including multipart UTF-16 Unicode for Hindi and regional Indian scripts) and OMA MMS v1.2/v1.3 (`M-Send.req`, `M-Send.conf`, `M-Notification.ind`, `M-Retrieve.conf`, `M-Delivery.ind`, `M-Read-Orig.ind`).
- **RCS Chat Out of Scope:** Google / GSMA Universal Profile RCS (`Chat features`) has **no public third-party Android SDK/API**. Users switching from Google Messages or Samsung Messages should disable RCS Chat in their previous app (or via Google's web deregistration portal) before setting `MySMSApp` as the default SMS app so contacts' devices fall back immediately to SMS/MMS instead of attempting RCS delivery.

## 2. Android Platform Version Matrix (API 26 – API 35)

| Android Version | API Level | Default SMS Role API | Dual-SIM `SmsManager` Binding | Scoped PDU Staging & `PendingIntent` |
|---|---|---|---|---|
| Android 8.0 / 8.1 | 26 – 27 | `Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT` | `SmsManager.getSmsManagerForSubscriptionId(subId)` | `FileProvider` `cache-path` URI grant to `com.android.mms.service` / `com.android.phone` |
| Android 9 – 10 | 28 – 29 | `RoleManager.ROLE_SMS` (API 29+) | `SmsManager.getSmsManagerForSubscriptionId(subId)` | Scoped storage enforced; `Telephony.Mms` provider handles part file descriptors |
| Android 11 | 30 | `RoleManager.ROLE_SMS` | `SmsManager.getSmsManagerForSubscriptionId(subId)` + `MMS_ERROR_INVALID_SUBSCRIPTION_ID` / `MMS_ERROR_INACTIVE_SUBSCRIPTION` | Package visibility independent via OS `SmsManager` binder IPC |
| Android 12 / 12L | 31 – 32 | `RoleManager.ROLE_SMS` | `context.getSystemService(SmsManager::class.java).createForSubscriptionId(subId)` + `MMS_ERROR_MMS_DISABLED_BY_CARRIER` | Explicit component `PendingIntent` with `FLAG_MUTABLE` + internal auth token |
| Android 13 | 33 | `RoleManager.ROLE_SMS` | `createForSubscriptionId(subId)` + `MMS_ERROR_TOO_LARGE_FOR_TRANSPORT` | `POST_NOTIFICATIONS` runtime permission; `EXTRA_IS_SENSITIVE` clipboard |
| Android 14 – 15 | 34 – 35 | `RoleManager.ROLE_SMS` | `createForSubscriptionId(subId)` | Strict `FLAG_MUTABLE` validation requires explicit `Intent` component (`MmsTransferResultReceiver`); 16 KB page-size compatible SQLCipher 4.6.1 |

## 3. Indian & Global Carrier MMS Limits & Quirks

`MmsCarrierConfigReader` queries `SmsManager.getCarrierConfigValues()` per SIM before compressing attachments, falling back to **300 KiB (`307,200` bytes)** and **640×480 px** if a carrier omits config keys.

| Carrier | Typical Max MMS Size | Dual-SIM & APN Behavior | Known Limitations & User Guidance |
|---|---|---|---|
| **Reliance Jio (India)** | 300 KiB – 1 MiB (plan/circle dependent) | Pure VoLTE/IP network (`jionet` + IMS/MMS APN). Requires VoLTE & mobile data active on the Jio SIM for MMS transport unless carrier IMS-over-Wi-Fi supports MMSC. | Some prepaid Jio circles disable legacy MMSC (`MMS_ERROR_MMS_DISABLED_BY_CARRIER` or `MMS_ERROR_HTTP_FAILURE`); `MmsErrorMapper` surfaces clear carrier-plan guidance instead of infinite retries. |
| **Bharti Airtel (India)** | 300 KiB (`307,200` B) | Separate `airtelmms` / `airtelgprs.com` MMSC (`http://100.1.201.171:8002` in many circles). | On dual-SIM phones where SIM 1 is Jio (default data) and SIM 2 is Airtel, Android's radio automatically brings up the sub-specific `TYPE_MMS` PDN on SIM 2 during `SmsManager.sendMultimediaMessage` / `downloadMultimediaMessage` **only if cellular data is permitted by OEM settings** (e.g., "Allow MMS when mobile data is on other SIM"). |
| **Vi — Vodafone Idea (India)** | 300 KiB | `portalnmms` / `www` APN. | Missing MMSC proxy/port after manual APN edits triggers `MMS_ERROR_INVALID_APN`; user is prompted to "Reset APN to default". |
| **BSNL (India)** | 300 KiB | `bsnlmms` APN (2G/3G/4G circles vary). | High latency on 2G/EDGE cells may return `MMS_ERROR_IO_ERROR` or `MMS_ERROR_RETRY`; manual retry succeeds once PDP context attaches. |
| **US / EU Carriers (T-Mobile, AT&T, Verizon, Vodafone EU)** | 600 KiB – 1.2 MiB | Full group MMS (`MMS_MULTIPART_RELATED` with multiple `TO`/`CC` headers) widely supported. | Video attachments > 1 MiB must be trimmed or shared externally; images are automatically downscaled and JPEG-compressed to fit `KEY_MMS_MAX_MESSAGE_SIZE_INT`. |

## 4. OEM Behaviour & Power / Dual-SIM Restrictions

| OEM / OS Skin | Known MMS & Telephony Quirk | Mitigation in `MySMSApp` |
|---|---|---|
| **Xiaomi / Redmi / POCO (MIUI & HyperOS)** | 1. Separate hidden **"Service SMS"** / **"MMS while data on secondary SIM"** toggle in SIM settings.<br>2. Aggressive background process killing ("Autostart" off by default). | `WapPushDeliverReceiver` uses bounded `goAsync()` and immediately hands off the download to the OS `com.android.mms.service` process via `SmsManager`, so MIUI killing the app process mid-download does not abort the radio transfer; `StalePduCleanupWorker` cleans orphaned cache files later. One-time onboarding guide explains Xiaomi Autostart & SIM MMS toggle. |
| **Samsung (One UI)** | Dual-SIM "Data switching and backup calling" may block non-default-data SIM MMS if "Allow MMS messages" on secondary SIM is disabled. | `SubscriptionSmsManagerFactory` checks both standard `EXTRA_SUBSCRIPTION_INDEX` and slot extras; `MmsErrorMapper` guides users to check secondary SIM data/MMS toggle on `MMS_ERROR_NO_DATA_NETWORK`. |
| **Realme / Oppo / OnePlus (ColorOS / OxygenOS)** | Strips URI permissions quickly if `FileProvider` grant is not explicitly targeted; aggressive App Battery Management. | `MmsStagingFileManager` explicitly grants temporary read/write URI permissions to both `com.android.mms.service` and `com.android.phone` before invoking `SmsManager` and revokes them only after the `PendingIntent` callback arrives. |
| **Vivo / iQOO (FuntouchOS / OriginOS)** | Some MediaTek dual-SIM builds populate `slot` or `sub_id` instead of `android.telephony.extra.SUBSCRIPTION_INDEX` on `WAP_PUSH_DELIVER`. | `SubscriptionSmsManagerFactory.extractSubscriptionIdFromIntent` inspects `EXTRA_SUBSCRIPTION_INDEX`, `subscription`, `sub_id`, and `slot` -> `SubscriptionManager` lookup. |
| **Motorola & Google Pixel (Stock Android)** | Reference AOSP `MmsService` behavior; strict Android 14+ enforcement against implicit `FLAG_MUTABLE` `PendingIntent`s. | `PlatformMmsClient` constructs an explicit component `Intent(context, MmsTransferResultReceiver::class.java)` with package restriction and cryptographic callback token. |

## 5. VPN & Firewall Interaction

App-layer VPNs that route all traffic sometimes interfere with carrier MMS on devices whose OEM telephony stack fails to exempt `NET_CAPABILITY_MMS`. Because `MySMSApp` delegates all MMSC traffic to the OS radio/telephony process (`com.android.mms.service`) over the dedicated cellular `NET_CAPABILITY_MMS` network—and the `offline` APK holds zero `INTERNET` permission—app-level firewalls blocking `MySMSApp` do **not** break MMS. If a system-wide VPN blocks `com.android.mms.service`, `MMS_ERROR_UNABLE_CONNECT_MMS` surfaces actionable VPN/APN guidance.
