# Android Version, Restricted Settings, OEM & Carrier Compatibility (`docs/COMPATIBILITY.md`)

This document details how **MySMSApp** (`com.mysmsapp.privatesms`) handles Android OS versions (API 26–35), Android 13+ Enhanced Confirmation Mode (`Allow restricted settings`), OEM skins, and Indian telecom carriers.

---

## 1. Supported Android API Matrix (`minSdk = 26` to `targetSdk = 35`)

| Android Version | API | Default SMS & Restricted Settings (`ECM`) | Platform Differences & Compliant Handling in `MySMSApp` |
|---|---|---|---|
| **Android 8.0 / 8.1 (Oreo)** | 26–27 | `Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT`; no ECM | Single-step default SMS prompt; notification channels (`NotificationChannelsContract`); Keystore uses hardware TEE. |
| **Android 9 (Pie)** | 28 | `ACTION_CHANGE_DEFAULT`; no ECM | StrongBox Keystore (`FEATURE_STRONGBOX_KEYSTORE`) probed when wrapping SQLCipher master key, falling back cleanly to TEE. |
| **Android 10 (Q)** | 29 | `RoleManager.ROLE_SMS`; no ECM | Mandatory transition to `RoleManager.ROLE_SMS` **before** any runtime SMS permission prompt; Scoped Storage enforced (SAF for local backups). |
| **Android 11 (R)** | 30 | `RoleManager.ROLE_SMS`; no ECM | Package visibility restrictions (`<queries>`); Smart Assist uses standard `ACTION_VIEW` HTTPS intents without broad package enumeration. |
| **Android 12 / 12L (S)** | 31–32 | `RoleManager.ROLE_SMS`; no ECM | Material You Dynamic Colour; `SCHEDULE_EXACT_ALARM` introduced; explicit `PendingIntent.FLAG_IMMUTABLE` (`FLAG_MUTABLE` strictly for inline `RemoteInput`). |
| **Android 13 (Tiramisu)** | 33 | `RoleManager.ROLE_SMS` + ECM active for `PACKAGE_SOURCE_LOCAL_FILE` (`3`) & `PACKAGE_SOURCE_DOWNLOADED_FILE` (`4`) | Guided 3-step unlock flow (`RoleTrigger` → `AppInfoUnlock` → `LifecycleResumeEffect` → `FinalGrant`) + runtime `POST_NOTIFICATIONS` + `ClipDescription.EXTRA_IS_SENSITIVE`. |
| **Android 14 (Upside Down Cake)** *(Primary Test OS)* | 34 | `RoleManager.ROLE_SMS` + ECM active for local & downloaded APKs | Guided 3-step unlock flow + `POST_NOTIFICATIONS`; `SCHEDULE_EXACT_ALARM` denied by default on fresh installs (automatic inexact alarm + WorkManager fallback). |
| **Android 15 (Vanilla Ice Cream)** *(Target SDK)* | 35 | `RoleManager.ROLE_SMS` (`EnhancedConfirmationService` guards `ROLE_SMS` + SMS permissions) | Guided 3-step unlock flow; `enableEdgeToEdge()`; 16 KB (`0x4000`) ELF page-size compatibility verified across `sqlcipher-android` `4.17.0`, `argon2kt` `1.6.0`, and `litert` `2.4.1`. |

### Why MySMSApp Triggers `RoleManager.ROLE_SMS` Before Opening App Info
On Android 13+, AOSP `EnhancedConfirmationService` keeps the **Allow restricted settings** menu item hidden until a guarded permission or role request is attempted and blocked (`ECM_STATE_GUARDED_AND_ACKNOWLEDGED`). Therefore:
1. `:feature:onboarding` (and `:feature:settings` during role recovery) **always** launches `RoleManager.createRequestRoleIntent(RoleManager.ROLE_SMS)` first.
2. Only after control returns with `RoleManager.isRoleHeld(RoleManager.ROLE_SMS) == false` on a guarded install source (`PACKAGE_SOURCE_LOCAL_FILE` or `PACKAGE_SOURCE_DOWNLOADED_FILE`) does the app deep-link to `Settings.ACTION_APPLICATION_DETAILS_SETTINGS` (`package:com.mysmsapp.privatesms`).
3. No hidden `@SystemApi` (`EnhancedConfirmationManager`) or reflection is ever called.

---

## 2. OEM Skin Instructions for `Allow restricted settings` (Android 13 – 15)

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

## 3. OEM Background & Power Management Matrix (India Market)

Many Android OEMs ship non-standard background killers that can delay reminders or scheduled SMS even when an app holds `ROLE_SMS`. Per `SPEC.md` Section 4.5, `MySMSApp` detects restricted battery states, shows a **one-time setup guide**, and never promises exact-second delivery where OEM firmware blocks alarms.

| OEM / Skin | Known Quirks | Recommended User Whitelist Setting (Surfaced in One-Time Guide) |
|---|---|---|
| **Xiaomi / Redmi / POCO** (HyperOS / MIUI) | Separate "Autostart" toggle + MIUI "Service SMS" interception toggle + aggressive background freeze. | Enable **Autostart**; set Battery Saver to **No restrictions**; allow **Service SMS** in Security / App info. |
| **Samsung** (One UI) | "Deep sleeping apps" list suppresses `WorkManager` and alarms after multi-day inactivity. | App Info → Battery → **Unrestricted**; remove from *Sleeping / Deep sleeping apps*. |
| **Realme / Oppo / OnePlus** (ColorOS / OxygenOS) | App Quick Freeze & "Allow background activity" off by default. | App Info → Battery usage → enable **Allow background activity** & **Allow auto-launch**. |
| **Vivo / iQOO** (FuntouchOS / OriginOS) | Background high-power consumption block stops `BOOT_COMPLETED` and exact alarms unless whitelisted. | Battery → Background power consumption management → **Don't restrict background power usage** + Autostart. |
| **Motorola** (Hello UI / MyUX) | Near-stock AOSP behaviour; Adaptive Battery rarely interferes with active `ROLE_SMS` handler. | Optional: App Info → App battery usage → **Unrestricted** for exact scheduled SMS. |
| **Google Pixel** (Stock Android) | Reference `RoleManager`, `AlarmManager`, and StrongBox behaviour; Extreme Battery Saver pauses non-essential background work. | Add `MySMSApp` to **Essential apps** inside Extreme Battery Saver settings. |

---

## 4. Indian Telecom Carrier Compatibility (`Jio`, `Airtel`, `Vi`, `BSNL`)

| Carrier | TRAI DLT Headers (`-P/-S/-T/-G`) | Multipart / Unicode SMS | Delivery Reports | MMS Behaviour & Caveats |
|---|---|---|---|---|
| **Airtel** *(Primary Test Carrier)* | Full `XX-XXXXXX-T/S/P/G` support (e.g., `AD-AIRTEL-S`, `AX-HDFCBK-T`). | GSM-7 (160/153 chars) & UCS-2 Hindi/regional (70/67 chars) verified. | Reliable `SMS_RECEIVED` delivery status PDU when enabled. | Carrier MMS diminishing in India; requires active mobile data on the receiving Airtel SIM + valid MMSC APN (`airtelmms.com`). |
| **Reliance Jio** | Full TRAI DLT suffix support (`JX-JIOINF-S`, `JM-...-T`). | VoLTE/IMS SMS transport; fast multipart assembly. | Supported via IMS SMS status report. | Jio MMS support varies by circle/plan; clear UI fallback error shown if MMSC rejects payload. |
| **Vi (Vodafone Idea)** | Full TRAI DLT suffix support (`VM-...`, `VD-...`, `VK-...`). | Standard GSM/IMS multipart. | Supported; occasional delay on roaming circles. | Requires cellular data enabled on the Vi SIM slot during MMS download. |
| **BSNL** | Legacy 6-char + newer `-G/-T/-S/-P` DLT headers (`BP-...`, `BS-...`). | Standard GSM-7 / UCS-2; higher latency on 2G/3G fallback cells. | Carrier delivery report may be delayed or unsupported on legacy circles (**never** fake "Delivered"). | MMSC frequently unconfigured by default; surface actionable APN check message. |

### 4.1 Indian Carrier MMSC Gateway WSP & `WAP-209` PDU Quirks (`:core:telephony`)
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

## 5. Developer & CI Sideload Reproduction (`adb install --package-source 4`) & Platform Limits

Plain `adb install app-offline-debug.apk` whitelists restricted permissions in AOSP `PackageManagerShellCommand`, bypassing Enhanced Confirmation Mode. On Android 15+ (API 35+), `adb install --package-source 4` natively sets `PACKAGE_SOURCE_DOWNLOADED_FILE` (`4`); on Android 13–14 (API 33–34) where AOSP `pm install` predates `--package-source`, the verification script automatically falls back to guarding `ACCESS_RESTRICTED_SETTINGS` via `appops`:

```bash
# Exercises both plain adb install and sideloaded PACKAGE_SOURCE_DOWNLOADED_FILE (4):
./scripts/ci/verify_restricted_onboarding.sh --mode both
```

- **RCS / Jibe Chat**: Google/GSMA provide **no public Android API** for third-party default SMS apps to send/receive RCS messages. Users switching from Google Messages should **turn off RCS chats** in Google Messages before switching so contacts fall back to standard SMS/MMS (`docs/TROUBLESHOOTING.md`).
- **Clipboard Auto-Clear on Android 13+**: Android 13+ automatically clears clipboard after ~1 hour and restricts background clipboard modification; our opt-in timer clears clipboard while foregrounded and relies on `EXTRA_IS_SENSITIVE` + OS auto-expiry in background.
