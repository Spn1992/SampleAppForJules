# Android & OEM Compatibility Guide

This document details how **MySMSApp** (`com.MySMSApp.privatesms`) handles Android OS versions (API 26–35) and OEM skins during sideloaded default-SMS onboarding and day-to-day operation.

---

## 1. Android Version Matrix (API 26 – 35)

| Android Version | API Level | Default SMS Mechanism | Restricted Settings (`ECM`) | Onboarding Path |
|---|---|---|---|---|
| Android 8.0 – 9.0 | API 26 – 28 | `Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT` | Not present | Single-step default SMS prompt |
| Android 10 – 12L | API 29 – 32 | `RoleManager.ROLE_SMS` | Not present | Single-step `RoleManager.ROLE_SMS` prompt + skips App Info unlock |
| Android 13 | API 33 | `RoleManager.ROLE_SMS` | Active for `PACKAGE_SOURCE_LOCAL_FILE` (3) & `PACKAGE_SOURCE_DOWNLOADED_FILE` (4) | Guided 3-step unlock flow (`RoleTrigger` → `AppInfoUnlock` → `LifecycleResumeEffect` → `FinalGrant`) + `POST_NOTIFICATIONS` |
| Android 14 | API 34 | `RoleManager.ROLE_SMS` | Active for local & downloaded APKs | Guided 3-step unlock flow + `POST_NOTIFICATIONS` |
| Android 15 | API 35 | `RoleManager.ROLE_SMS` (`EnhancedConfirmationService` guards `ROLE_SMS` + SMS permissions) | Active for local & downloaded APKs | Guided 3-step unlock flow + `POST_NOTIFICATIONS` |

### Why MySMSApp Triggers `RoleManager.ROLE_SMS` Before Opening App Info
On Android 13+, AOSP `EnhancedConfirmationService` keeps the **Allow restricted settings** menu item hidden until a guarded permission or role request is attempted and blocked (`ECM_STATE_GUARDED_AND_ACKNOWLEDGED`). Therefore:
1. `:feature:onboarding` (and `:feature:settings` during role recovery) **always** launches `RoleManager.createRequestRoleIntent(RoleManager.ROLE_SMS)` first.
2. Only after control returns with `RoleManager.isRoleHeld(RoleManager.ROLE_SMS) == false` on a guarded install source (`PACKAGE_SOURCE_LOCAL_FILE` or `PACKAGE_SOURCE_DOWNLOADED_FILE`) does the app deep-link to `Settings.ACTION_APPLICATION_DETAILS_SETTINGS` (`package:com.MySMSApp.privatesms`).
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

## 3. Developer & CI Reproduction (`adb install --package-source 4`)

Plain `adb install app-debug.apk` whitelists restricted permissions in AOSP `PackageManagerShellCommand`, bypassing Enhanced Confirmation Mode. On Android 15+ (API 35+), `adb install --package-source 4` natively sets `PACKAGE_SOURCE_DOWNLOADED_FILE` (`4`); on Android 13–14 (API 33–34) where AOSP `pm install` predates `--package-source`, the verification script automatically falls back to guarding `ACCESS_RESTRICTED_SETTINGS` via `appops`:

```bash
# Exercises both plain adb install and sideloaded PACKAGE_SOURCE_DOWNLOADED_FILE (4):
./scripts/ci/verify_restricted_onboarding.sh --mode both
```
