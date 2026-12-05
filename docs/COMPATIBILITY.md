# Android & OEM Compatibility Guide (`docs/COMPATIBILITY.md`)

This document details how **MySMSApp** (`com.MySMSApp.privatesms`) handles Android OS versions (API 26–35), OEM skins during sideloaded default-SMS onboarding, and Vault/Trash storage ownership across carriers and devices.

---

## 1. Android SDK Version Matrix (API 26 – 35)

| Android Version | API Level | Default SMS Mechanism | Restricted Settings (`ECM`) | Onboarding & Storage Behavior |
|---|---|---|---|---|
| Android 8.0 – 9.0 | API 26 – 28 | `Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT` | Not present | Single-step default SMS prompt; hardware-backed TEE AES-256-GCM Keystore wrapping |
| Android 10 – 12L | API 29 – 32 | `RoleManager.ROLE_SMS` | Not present | Single-step `RoleManager.ROLE_SMS` prompt + skips App Info unlock; scoped storage compatible (`Context.filesDir/vault_attachments/`) |
| Android 13 | API 33 | `RoleManager.ROLE_SMS` | Active for `PACKAGE_SOURCE_LOCAL_FILE` (3) & `PACKAGE_SOURCE_DOWNLOADED_FILE` (4) | Guided 3-step unlock flow (`RoleTrigger` → `AppInfoUnlock` → `LifecycleResumeEffect` → `FinalGrant`) + `POST_NOTIFICATIONS` + `ClipDescription.EXTRA_IS_SENSITIVE` |
| Android 14 – 15 | API 34 – 35 | `RoleManager.ROLE_SMS` (`EnhancedConfirmationService` guards `ROLE_SMS` + SMS permissions) | Active for local & downloaded APKs | Guided 3-step unlock flow + `POST_NOTIFICATIONS`; `StrongBox` Keystore preferred with automatic TEE fallback; 16 KB (`0x4000`) ELF page-aligned native libraries |

### Why MySMSApp Triggers `RoleManager.ROLE_SMS` Before Opening App Info
On Android 13+, AOSP `EnhancedConfirmationService` keeps the **Allow restricted settings** menu item hidden until a guarded permission or role request is attempted and blocked (`ECM_STATE_GUARDED_AND_ACKNOWLEDGED`). Therefore:
1. `:feature:onboarding` (and `:feature:settings` during role recovery) **always** launches `RoleManager.createRequestRoleIntent(RoleManager.ROLE_SMS)` first.
2. Only after control returns with `RoleManager.isRoleHeld(RoleManager.ROLE_SMS) == false` on a guarded install source (`PACKAGE_SOURCE_LOCAL_FILE` or `PACKAGE_SOURCE_DOWNLOADED_FILE`) does the app deep-link to `Settings.ACTION_APPLICATION_DETAILS_SETTINGS` (`package:com.MySMSApp.privatesms`).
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

## 4. Developer & CI Reproduction (`adb install --package-source 4`)

```bash
# Exercises both plain adb install and sideloaded PACKAGE_SOURCE_DOWNLOADED_FILE (4):
./scripts/ci/verify_restricted_onboarding.sh --mode both
```
