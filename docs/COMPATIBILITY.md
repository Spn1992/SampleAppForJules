# Android Version, Restricted Settings, OEM & Carrier Compatibility (`docs/COMPATIBILITY.md`)

This document details how **MySMSApp** (`com.mysmsapp.privatesms`) handles Android OS versions (API 26–35), Android 13+ Enhanced Confirmation Mode (`Allow restricted settings`), Vault/Trash default-SMS write semantics, OEM skins, and Indian telecom carriers.

---

## 1. Supported Android API Matrix (`minSdk = 26` to `targetSdk = 35`)

| Android Version | API | Default SMS & Restricted Settings (`ECM`) | Platform Differences & Compliant Handling in `MySMSApp` |
|---|---|---|---|
| **Android 8.0 / 8.1 (Oreo)** | 26–27 | `Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT`; no ECM | Single-step default SMS prompt; notification channels (`NotificationChannelSpec`); Keystore uses hardware TEE. |
| **Android 9 (Pie)** | 28 | `ACTION_CHANGE_DEFAULT`; no ECM | StrongBox Keystore (`FEATURE_STRONGBOX_KEYSTORE`) probed when wrapping SQLCipher/Tink master keys, falling back cleanly to TEE. |
| **Android 10 (Q)** | 29 | `RoleManager.ROLE_SMS`; no ECM | Mandatory transition to `RoleManager.ROLE_SMS` **before** any runtime SMS permission prompt; Scoped Storage enforced (`Context.filesDir/vault_attachments/` & SAF backups). |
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

## 4. OEM Background & Power Management Matrix (India Market)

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

## 5. Indian Telecom Carrier Compatibility (`Jio`, `Airtel`, `Vi`, `BSNL`)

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

## 6. Developer & CI Sideload Reproduction (`adb install --package-source 4`) & Platform Limits

Plain `adb install app-offline-debug.apk` whitelists restricted permissions in AOSP `PackageManagerShellCommand`, bypassing Enhanced Confirmation Mode. On Android 15+ (API 35+), `adb install --package-source 4` natively sets `PACKAGE_SOURCE_DOWNLOADED_FILE` (`4`); on Android 13–14 (API 33–34) where AOSP `pm install` predates `--package-source`, the verification script automatically falls back to guarding `ACCESS_RESTRICTED_SETTINGS` via `appops`:

```bash
# Exercises both plain adb install and sideloaded PACKAGE_SOURCE_DOWNLOADED_FILE (4):
./scripts/ci/verify_restricted_onboarding.sh --mode both
```

- **RCS / Jibe Chat**: Google/GSMA provide **no public Android API** for third-party default SMS apps to send/receive RCS messages. Users switching from Google Messages should **turn off RCS chats** in Google Messages before switching so contacts fall back to standard SMS/MMS (`docs/TROUBLESHOOTING.md`).
- **Clipboard Auto-Clear on Android 13+**: Android 13+ automatically clears clipboard after ~1 hour and restricts background clipboard modification; our opt-in timer clears clipboard while foregrounded and relies on `EXTRA_IS_SENSITIVE` + OS auto-expiry in background.

---

## 7. App Icon Disguise (`<activity-alias>`) & OEM Launcher Refresh Behavior

MySMSApp provides an **App Icon Disguise** selector in **Private Vault → Stealth & Decoy** (with a quick shortcut in **App Lock**) backed by four manifest `<activity-alias>` entries targeting `.MainActivity` (`Default`, `Calculator`, `Notes`, and `Weather`).

### Platform Guarantees
- `MainActivity` remains `android:enabled="true"` at all times so notifications, conversation bubbles (`BubbleConversationActivity`), pinned shortcuts, and internal intents always resolve cleanly.
- All four `RoleManager.ROLE_SMS` components (`ComposeSmsEntryActivity`, `SmsDeliverReceiver`, `WapPushDeliverReceiver`, `HeadlessSmsSendService`) remain untouched and always enabled, so switching icons never drops the Default SMS role or interrupts SMS/MMS delivery.
- `LauncherAliasManager` always enables the target `<activity-alias>` **before** disabling all other aliases using `PackageManager.DONT_KILL_APP`, guaranteeing Android never observes zero enabled launcher entries.
- The selected preset key is persisted in encrypted preferences (`KeystoreLauncherAliasPreferencesStore`) and reconciled on app startup if an OEM restore or package update left multiple aliases enabled or none enabled.

### Observed OEM Launcher Quirks
| OEM / Launcher | Expected Refresh Behavior | User Guidance |
|---|---|---|
| **Google Pixel (Pixel Launcher)** | The app drawer updates within 1–3 seconds. Existing pinned home-screen shortcuts pointing to the previous alias are automatically removed by the launcher. | Re-drag the newly labeled icon from the app drawer to your home screen if desired. |
| **Samsung (One UI Home)** | Launcher may briefly flicker or reload widgets when component state changes; icon cache updates can take 3–10 seconds, and older home-screen shortcuts may disappear or require re-pinning. | Wait a few seconds for One UI Home to refresh; re-add the icon from the Apps screen if removed. |
| **Xiaomi / Redmi / POCO (MIUI / HyperOS Launcher)** | Aggressive launcher icon caching may show the previous icon or label for several seconds (or until returning to the home screen); pinned shortcuts for the disabled alias are pruned. | Return to the home screen to trigger a launcher redraw, and re-pin the new icon from the app drawer if needed. |

