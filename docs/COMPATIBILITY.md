# Android, OEM & Carrier Compatibility Guide

**MySMSApp** (`com.MySMSApp.privatesms`) targets **Android 8.0 (API 26) through Android 15 (API 35)** across both `standard` and `offline` product flavors, covering sideloaded default-SMS onboarding (`Allow restricted settings`) and carrier SMS/MMS transport.

---

## 1. Scope Boundaries (RCS Out of Scope)

- **Standard SMS & MMS Only:** `MySMSApp` implements GSM/3GPP SMS (including multipart UTF-16 Unicode for Hindi and regional Indian scripts) and OMA MMS v1.2/v1.3 (`M-Send.req`, `M-Send.conf`, `M-Notification.ind`, `M-Retrieve.conf`, `M-Delivery.ind`, `M-Read-Orig.ind`).
- **RCS Chat Out of Scope:** Google / GSMA Universal Profile RCS (`Chat features`) has **no public third-party Android SDK/API**. Users switching from Google Messages or Samsung Messages should disable RCS Chat in their previous app (or via Google's web deregistration portal) before setting `MySMSApp` as the default SMS app so contacts' devices fall back immediately to SMS/MMS instead of attempting RCS delivery.

---

## 2. Android Platform Version Matrix (API 26 – API 35)

| Android Version | API Level | Default SMS Mechanism & Restricted Settings (`ECM`) | Dual-SIM `SmsManager` Binding | Scoped PDU Staging & `PendingIntent` |
|---|---|---|---|---|
| Android 8.0 – 9.0 | 26 – 28 | `Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT` (no ECM; single-step prompt) | `SmsManager.getSmsManagerForSubscriptionId(subId)` | `FileProvider` `cache-path` URI grant to `com.android.mms.service` / `com.android.phone` |
| Android 10 – 11 | 29 – 30 | `RoleManager.ROLE_SMS` (no ECM; skips App Info unlock) | `SmsManager.getSmsManagerForSubscriptionId(subId)` + `MMS_ERROR_INVALID_SUBSCRIPTION_ID` / `MMS_ERROR_INACTIVE_SUBSCRIPTION` | Scoped storage enforced; package-visibility independent via OS `SmsManager` binder IPC |
| Android 12 / 12L | 31 – 32 | `RoleManager.ROLE_SMS` (no ECM; skips App Info unlock) | `context.getSystemService(SmsManager::class.java).createForSubscriptionId(subId)` + `MMS_ERROR_MMS_DISABLED_BY_CARRIER` | Explicit component `PendingIntent` with `FLAG_MUTABLE` + internal auth token |
| Android 13 | 33 | `RoleManager.ROLE_SMS`; ECM active for `PACKAGE_SOURCE_LOCAL_FILE` (3) & `PACKAGE_SOURCE_DOWNLOADED_FILE` (4) → guided 3-step unlock flow + `POST_NOTIFICATIONS` | `createForSubscriptionId(subId)` + `MMS_ERROR_TOO_LARGE_FOR_TRANSPORT` | `POST_NOTIFICATIONS` runtime permission; `EXTRA_IS_SENSITIVE` clipboard |
| Android 14 – 15 | 34 – 35 | `RoleManager.ROLE_SMS`; `EnhancedConfirmationService` guards `ROLE_SMS` + SMS permissions for local & downloaded APKs → guided 3-step unlock flow | `createForSubscriptionId(subId)` | Strict `FLAG_MUTABLE` validation requires explicit `Intent` component (`MmsTransferResultReceiver`); 16 KB page-size compatible SQLCipher 4.21.0, Argon2kt 1.6.0, LiteRT 2.4.1 |

### Why MySMSApp Triggers `RoleManager.ROLE_SMS` Before Opening App Info
On Android 13+, AOSP `EnhancedConfirmationService` keeps the **Allow restricted settings** menu item hidden until a guarded permission or role request is attempted and blocked (`ECM_STATE_GUARDED_AND_ACKNOWLEDGED`). Therefore:
1. `:feature:onboarding` (and `:feature:settings` during role recovery) **always** launches `RoleManager.createRequestRoleIntent(RoleManager.ROLE_SMS)` first.
2. Only after control returns with `RoleManager.isRoleHeld(RoleManager.ROLE_SMS) == false` on a guarded install source (`PACKAGE_SOURCE_LOCAL_FILE` or `PACKAGE_SOURCE_DOWNLOADED_FILE`) does the app deep-link to `Settings.ACTION_APPLICATION_DETAILS_SETTINGS` (`package:com.MySMSApp.privatesms`).
3. No hidden `@SystemApi` (`EnhancedConfirmationManager`) or reflection is ever called.

---

## 3. OEM Skin Instructions for `Allow restricted settings` (Android 13 – 15)

When MySMSApp opens **App Info** via `Settings.ACTION_APPLICATION_DETAILS_SETTINGS`, the exact placement of **Allow restricted settings** varies by OEM skin. Both `:feature:onboarding` and `:feature:settings` detect `Build.MANUFACTURER` automatically and allow switching skins inline:

### Google Pixel (Stock Android 13, 14, 15)
1. Tap **Open App Info** in MySMSApp.
2. Tap the **3-dot overflow menu (`⋮`)** in the top-right corner of the **App info** screen.
3. Tap **Allow restricted settings**.
4. Authenticate with your fingerprint, face unlock, or screen PIN, then press **Back** to return to MySMSApp.

### Samsung (One UI 5, 6, 7 — Android 13–15)
1. Tap **Open App Info** in MySMSApp.
2. In One UI **App info**, tap the **3-dot menu (`⋮`)** in the top-right corner.
3. Tap **Allow restricted settings** and verify your PIN, pattern, or biometrics.
4. **One UI 6+ Auto Blocker note:** If **Allow restricted settings** remains greyed out or APK sideloading is blocked, open **Settings → Security and privacy → Auto Blocker** and ensure **Maximum restrictions** is turned off while granting default SMS access.

### Xiaomi / Redmi / POCO (MIUI 14 & HyperOS — Android 13–15)
1. Tap **Open App Info** in MySMSApp.
2. Scroll near the bottom of the **App info** page (or tap **More (`⋯`)** in the bottom action bar).
3. Tap **Allow restricted settings**.
4. Complete Xiaomi's **10-second security warning countdown** and confirm your lock-screen PIN/biometric.
5. **Service SMS note (India / OTP & Bank SMS):** Under **App info → Other permissions**, also verify **Service SMS** (`Notify for service SMS`) is allowed so MIUI/HyperOS delivers transactional and OTP messages to third-party default SMS apps.

### OnePlus / OPPO / Realme (OxygenOS 13–15 & ColorOS 13–15)
1. Tap **Open App Info** in MySMSApp.
2. Tap the **3-dot overflow icon (`⋮`)** in the top-right corner of **App info**.
3. Tap **Allow restricted settings** and confirm your lock-screen passcode or fingerprint.
4. Return to MySMSApp; `LifecycleResumeEffect` automatically prompts to finalize `RoleManager.ROLE_SMS`.

### Vivo / iQOO (Funtouch OS 13–15 & OriginOS)
1. Tap **Open App Info** in MySMSApp.
2. Tap the **3-dot menu (`⋮`)** in the top-right corner of **App info**.
3. Select **Allow restricted settings** and authenticate with your screen lock or fingerprint.
4. Press **Back** to return to MySMSApp and confirm the default SMS prompt.

---

## 4. Indian & Global Carrier MMS Limits & Quirks

`MmsCarrierConfigReader` queries `SmsManager.getCarrierConfigValues()` per SIM before compressing attachments, falling back to **300 KiB (`307,200` bytes)** and **640×480 px** if a carrier omits config keys.

| Carrier | Typical Max MMS Size | Dual-SIM & APN Behavior | Known Limitations & User Guidance |
|---|---|---|---|
| **Reliance Jio (India)** | 300 KiB – 1 MiB (plan/circle dependent) | Pure VoLTE/IP network (`jionet` + IMS/MMS APN). Requires VoLTE & mobile data active on the Jio SIM for MMS transport unless carrier IMS-over-Wi-Fi supports MMSC. | Some prepaid Jio circles disable legacy MMSC (`MMS_ERROR_MMS_DISABLED_BY_CARRIER` or `MMS_ERROR_HTTP_FAILURE`); `MmsErrorMapper` surfaces clear carrier-plan guidance instead of infinite retries. |
| **Bharti Airtel (India)** | 300 KiB (`307,200` B) | Separate `airtelmms` / `airtelgprs.com` MMSC (`http://100.1.201.171:8002` in many circles). | On dual-SIM phones where SIM 1 is Jio (default data) and SIM 2 is Airtel, Android's radio automatically brings up the sub-specific `TYPE_MMS` PDN on SIM 2 during `SmsManager.sendMultimediaMessage` / `downloadMultimediaMessage` **only if cellular data is permitted by OEM settings** (e.g., "Allow MMS when mobile data is on other SIM"). |
| **Vi — Vodafone Idea (India)** | 300 KiB | `portalnmms` / `www` APN. | Missing MMSC proxy/port after manual APN edits triggers `MMS_ERROR_INVALID_APN`; user is prompted to "Reset APN to default". |
| **BSNL (India)** | 300 KiB | `bsnlmms` APN (2G/3G/4G circles vary). | High latency on 2G/EDGE cells may return `MMS_ERROR_IO_ERROR` or `MMS_ERROR_RETRY`; manual retry succeeds once PDP context attaches. |
| **US / EU Carriers (T-Mobile, AT&T, Verizon, Vodafone EU)** | 600 KiB – 1.2 MiB | Full group MMS (`MMS_MULTIPART_RELATED` with multiple `TO`/`CC` headers) widely supported. | Video attachments > 1 MiB must be trimmed or shared externally; images are automatically downscaled and JPEG-compressed to fit `KEY_MMS_MAX_MESSAGE_SIZE_INT`. |

---

## 5. OEM Power, URI Grant & Dual-SIM MMS Mitigations

| OEM / OS Skin | Known MMS & Telephony Quirk | Mitigation in `MySMSApp` |
|---|---|---|
| **Xiaomi / Redmi / POCO (MIUI & HyperOS)** | Separate hidden **"Service SMS"** / **"MMS while data on secondary SIM"** toggle in SIM settings; aggressive background process killing ("Autostart" off by default). | `WapPushDeliverReceiver` uses bounded `goAsync()` and immediately hands off the download to the OS `com.android.mms.service` process via `SmsManager`, so MIUI killing the app process mid-download does not abort the radio transfer; `StalePduCleanupWorker` cleans orphaned cache files later. |
| **Samsung (One UI)** | Dual-SIM "Data switching and backup calling" may block non-default-data SIM MMS if "Allow MMS messages" on secondary SIM is disabled. | `SubscriptionSmsManagerFactory` checks both standard `EXTRA_SUBSCRIPTION_INDEX` and slot extras; `MmsErrorMapper` guides users to check secondary SIM data/MMS toggle on `MMS_ERROR_NO_DATA_NETWORK`. |
| **Realme / Oppo / OnePlus (ColorOS / OxygenOS)** | Strips URI permissions quickly if `FileProvider` grant is not explicitly targeted; aggressive App Battery Management. | `MmsStagingFileManager` explicitly grants temporary read/write URI permissions to both `com.android.mms.service` and `com.android.phone` before invoking `SmsManager` and revokes them only after the `PendingIntent` callback arrives. |
| **Vivo / iQOO (FuntouchOS / OriginOS)** | Some MediaTek dual-SIM builds populate `slot` or `sub_id` instead of `android.telephony.extra.SUBSCRIPTION_INDEX` on `WAP_PUSH_DELIVER`. | `SubscriptionSmsManagerFactory.extractSubscriptionIdFromIntent` inspects `EXTRA_SUBSCRIPTION_INDEX`, `subscription`, `sub_id`, and `slot` -> `SubscriptionManager` lookup. |
| **Motorola & Google Pixel (Stock Android)** | Reference AOSP `MmsService` behavior; strict Android 14+ enforcement against implicit `FLAG_MUTABLE` `PendingIntent`s. | `PlatformMmsClient` constructs an explicit component `Intent(context, MmsTransferResultReceiver::class.java)` with package restriction and cryptographic callback token. |

---

## 6. VPN, Firewall & CI Sideload Reproduction (`adb install --package-source 4`)

- **VPN & App-Firewall Isolation:** Because `MySMSApp` delegates all MMSC traffic to the OS radio/telephony process (`com.android.mms.service`) over the dedicated cellular `NET_CAPABILITY_MMS` network—and the `offline` APK holds zero `INTERNET` permission—app-level firewalls blocking `MySMSApp` do **not** break MMS. If a system-wide VPN blocks `com.android.mms.service`, `MMS_ERROR_UNABLE_CONNECT_MMS` surfaces actionable VPN/APN guidance.
- **Developer & CI Sideload Reproduction:** Plain `adb install` whitelists restricted permissions in AOSP `PackageManagerShellCommand`, bypassing Enhanced Confirmation Mode. On Android 15+ (API 35+), `adb install --package-source 4` natively sets `PACKAGE_SOURCE_DOWNLOADED_FILE` (`4`); on Android 13–14 (API 33–34) where AOSP `pm install` predates `--package-source`, the verification script automatically falls back to guarding `ACCESS_RESTRICTED_SETTINGS` via `appops`:

```bash
# Exercises both plain adb install and sideloaded PACKAGE_SOURCE_DOWNLOADED_FILE (4):
./scripts/ci/verify_restricted_onboarding.sh --mode both
```
