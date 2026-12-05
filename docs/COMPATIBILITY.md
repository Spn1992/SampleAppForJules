# Android Version, OEM & Carrier Compatibility (`docs/COMPATIBILITY.md`)

## 1. Supported Android API Matrix (`minSdk = 26` to `targetSdk = 35`)

| Android Version | API | Key Platform Differences & Compliant Handling in `MySMSApp` |
|---|---|---|
| **Android 8.0 / 8.1 (Oreo)** | 26–27 | Default SMS request uses `Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT`; notification channels required (`NotificationChannelsContract`); Keystore uses hardware TEE (StrongBox introduced in API 28). |
| **Android 9 (Pie)** | 28 | StrongBox Keystore (`FEATURE_STRONGBOX_KEYSTORE`) probed when wrapping SQLCipher master key, falling back cleanly to TEE if unavailable or throwing `StrongBoxUnavailableException`. |
| **Android 10 (Q)** | 29 | Mandatory transition to `RoleManager.ROLE_SMS` (`RoleManager.createRequestRoleIntent`) **before** any runtime SMS permission request; Scoped Storage enforced (all file backups/exports use SAF). |
| **Android 11 (R)** | 30 | Package visibility restrictions (`<queries>`); Smart Assist uses standard `ACTION_VIEW` HTTPS intents without broad package enumeration. |
| **Android 12 / 12L (S)** | 31–32 | Material You Dynamic Colour (`dynamicDarkColorScheme`/`dynamicLightColorScheme`); `SCHEDULE_EXACT_ALARM` introduced; explicit `PendingIntent.FLAG_IMMUTABLE` (or `FLAG_MUTABLE` strictly for inline notification `RemoteInput` reply). |
| **Android 13 (Tiramisu)** | 33 | Runtime `POST_NOTIFICATIONS` permission requested with dedicated explanation screen (app degrades gracefully if denied); `ClipDescription.EXTRA_IS_SENSITIVE` hides copied OTP previews; per-app language preferences supported. |
| **Android 14 (Upside Down Cake)** *(Primary Test OS)* | 34 | `SCHEDULE_EXACT_ALARM` denied by default on fresh installs — reminders & scheduled SMS verify `AlarmManager.canScheduleExactAlarms()` and fall back to inexact alarms + WorkManager with clear UI badge; foreground service types strictly enforced. |
| **Android 15 (Vanilla Ice Cream)** *(Target SDK)* | 35 | Edge-to-edge window insets (`enableEdgeToEdge()`); 16 KB memory page-size compatibility satisfied via `net.zetetic:sqlcipher-android` `4.9.0`. |

---

## 2. OEM Background & Power Management Matrix (India Market)

Many Android OEMs ship non-standard background killers that can delay reminders or scheduled SMS even when an app holds `ROLE_SMS`. Per `SPEC.md` Section 4.5, `MySMSApp` detects restricted battery states, shows a **one-time setup guide**, and never promises exact-second delivery where OEM firmware blocks alarms.

| OEM / Skin | Known Quirks | Recommended User Whitelist Setting (Surfaced in One-Time Guide) |
|---|---|---|
| **Xiaomi / Redmi / POCO** (HyperOS / MIUI) | Separate "Autostart" toggle + MIUI "Service SMS" interception toggle + aggressive background freeze. | Enable **Autostart**; set Battery Saver to **No restrictions**; disable MIUI's "Opt-out of third-party SMS access / Service SMS" block in Security app if OTP broadcasts are withheld. |
| **Samsung** (One UI) | "Deep sleeping apps" list suppresses `WorkManager` and alarms after multi-day inactivity; Auto Blocker may warn on sideloaded APKs. | App Info → Battery → **Unrestricted**; remove from *Sleeping / Deep sleeping apps*. |
| **Realme / Oppo / OnePlus** (ColorOS / OxygenOS) | App Quick Freeze & "Allow background activity" off by default; strict OTP notification masking on some builds. | App Info → Battery usage → enable **Allow background activity** & **Allow auto-launch**. |
| **Vivo / iQOO** (FuntouchOS / OriginOS) | Background high-power consumption block stops `BOOT_COMPLETED` and exact alarms unless whitelisted. | Battery → Background power consumption management → **Don't restrict background power usage** + Autostart. |
| **Motorola** (Hello UI / MyUX) | Near-stock AOSP behaviour; Adaptive Battery rarely interferes with active `ROLE_SMS` handler. | Optional: App Info → App battery usage → **Unrestricted** for exact scheduled SMS. |
| **Google Pixel** (Stock Android) | Reference `RoleManager`, `AlarmManager`, and StrongBox behaviour; Extreme Battery Saver pauses non-essential background work unless app is essential. | Add `MySMSApp` to **Essential apps** inside Extreme Battery Saver settings. |

---

## 3. Indian Telecom Carrier Compatibility (`Jio`, `Airtel`, `Vi`, `BSNL`)

| Carrier | TRAI DLT Headers (`-P/-S/-T/-G`) | Multipart / Unicode SMS | Delivery Reports | MMS Behaviour & Caveats |
|---|---|---|---|---|
| **Airtel** *(Primary Test Carrier)* | Full `XX-XXXXXX-T/S/P/G` support (e.g., `AD-AIRTEL-S`, `AX-HDFCBK-T`). | GSM-7 (160/153 chars) & UCS-2 Hindi/regional (70/67 chars) verified. | Reliable `SMS_RECEIVED` delivery status PDU when enabled. | Carrier MMS diminishing in India; requires active mobile data on the receiving Airtel SIM + valid MMSC APN (`airtelmms.com`). |
| **Reliance Jio** | Full TRAI DLT suffix support (`JX-JIOINF-S`, `JM-...-T`). | VoLTE/IMS SMS transport; fast multipart assembly. | Supported via IMS SMS status report. | Jio MMS support varies by circle/plan; clear UI fallback error shown if MMSC rejects payload. |
| **Vi (Vodafone Idea)** | Full TRAI DLT suffix support (`VM-...`, `VD-...`, `VK-...`). | Standard GSM/IMS multipart. | Supported; occasional delay on roaming circles. | Requires cellular data enabled on the Vi SIM slot during MMS download. |
| **BSNL** | Legacy 6-char + newer `-G/-T/-S/-P` DLT headers (`BP-...`, `BS-...`). | Standard GSM-7 / UCS-2; higher latency on 2G/3G fallback cells. | Carrier delivery report may be delayed or unsupported on legacy circles (**never** fake "Delivered"). | MMSC frequently unconfigured by default; surface actionable APN check message. |

---

## 4. Platform-Enforced Limitations (Documented Alternatives)
- **RCS / Jibe Chat**: Google/GSMA provide **no public Android API** for third-party default SMS apps to send/receive RCS messages. Users switching from Google Messages should **turn off RCS chats** in Google Messages before switching so contacts automatically fall back to standard SMS/MMS (`docs/TROUBLESHOOTING.md`).
- **Clipboard Auto-Clear on Android 13+**: Android 13+ automatically clears clipboard after ~1 hour and restricts background clipboard modification; our opt-in timer clears clipboard while foregrounded and relies on `EXTRA_IS_SENSITIVE` + OS auto-expiry in background.
