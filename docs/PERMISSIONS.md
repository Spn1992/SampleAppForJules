# Android Permissions & Default SMS Role Policy (`docs/PERMISSIONS.md`)

Per `SPEC.md` Section 4.1 and Section 7, `MySMSApp` (`com.mysmsapp.privatesms`) follows strict least-privilege permission hygiene and role-first onboarding. **No additional permission may be added to any manifest without explicit owner approval.**

---

## 1. Role-First Onboarding & Network Isolation Policy

1. **Explanation before any prompt:** Onboarding explains offline processing and why default SMS/MMS ownership is required before triggering any OS dialog.
2. **`RoleManager.ROLE_SMS` before runtime SMS permissions:** On Android 10+ (API 29+), granting `RoleManager.ROLE_SMS` confers the default SMS role without separate runtime SMS permission popups (`Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT` is used on API 26–28). `MySMSApp` never prompts for `READ_SMS` or `RECEIVE_SMS` before requesting `RoleManager.ROLE_SMS`.
3. **Android 13+ Restricted Settings (`Allow restricted settings`):**
   - Detected strictly via public `PackageManager.getInstallSourceInfo(packageName).packageSource` (`PACKAGE_SOURCE_LOCAL_FILE = 3` or `PACKAGE_SOURCE_DOWNLOADED_FILE = 4` on API 33+).
   - Triggers `RoleManager.createRequestRoleIntent(RoleManager.ROLE_SMS)` first so Android records `ECM_STATE_GUARDED_AND_ACKNOWLEDGED`, then guides the user through `Settings.ACTION_APPLICATION_DETAILS_SETTINGS` and resumes via `LifecycleResumeEffect`.
4. **Decoupled Inbound Custody vs Historical Provider Reads:** Once `RoleManager.ROLE_SMS` is granted (e.g., on Step 4 of onboarding), Android disables OS provider auto-writes; `TelephonyAccessGuard.canAcceptInboundCustody()` therefore requires `RoleManager.ROLE_SMS` so Step 5 or cold-start incoming SMS/MMS are never lost, while `TelephonyAccessGuard.canReadHistoricalTelephony()` blocks reading historical system Telephony provider rows for background sorting until `OnboardingCompletionState.Completed` **and** `RoleManager.ROLE_SMS` is held.
5. **Flavor-Level Network Isolation:**
   - **`offline` flavor (`com.mysmsapp.privatesms.offline`):** Contains **zero** `INTERNET` or `ACCESS_NETWORK_STATE` permissions in merged manifests (`verifyOfflineManifestNoInternet`, `:app:verifyMergedManifestPermissions`, and `SecurityAndManifestGuardrailsTest`). MMS sending and downloading still work offline because transfers are delegated via binder IPC to Android's privileged OS telephony/radio process (`SmsManager.sendMultimediaMessage` / `downloadMultimediaMessage`).
   - **`standard` flavor (`com.mysmsapp.privatesms`):** `INTERNET` and `ACCESS_NETWORK_STATE` are contributed **exclusively** by `:feature:backup/src/standard/AndroidManifest.xml` for optional E2E-encrypted Google Drive `appDataFolder` sync (`verifyNetworkIsolation`).

---

## 2. Allowed Permission Matrix (`SPEC.md` Section 7)

| Permission / Role | Flavor Scope | Module | Why Needed | When Requested / Active | Behaviour if Denied / Revoked |
|---|---|---|---|---|---|
| `RoleManager.ROLE_SMS` (role) | Both *(Implemented)* | `:core:telephony` / `:feature:onboarding` / `:feature:settings` | Required by Android to act as the default SMS/MMS app, receive `SMS_DELIVER` / `WAP_PUSH_DELIVER` broadcasts, and write/delete `TelephonyProvider` rows during Vault/Trash transitions. | Step 4 of onboarding (`RoleTrigger` / `FinalGrant`), and in `:feature:settings` if lost. | App immediately stops reading/sorting/mutating `TelephonyProvider` (`PausedDefaultSmsRoleLost`), displays `LostDefaultSmsBanner` / `DefaultSmsRoleBanner`, and offers guided recovery in Settings. |
| `android.permission.READ_SMS` | Both *(Declared in `:app`)* | `:app` / `:core:telephony` | Required for `ROLE_SMS` candidate eligibility, post-onboarding local inbox sync, and snapshotting `PROVIDER_BACKED` rows during Vault/Trash moves. | Granted automatically via `ROLE_SMS`; **never** requested before `ROLE_SMS`. | Inbox sorting and history sync remain blocked by `TelephonyAccessGuard`; existing `Private Vault` items in SQLCipher remain viewable. |
| `android.permission.SEND_SMS` | Both *(Declared in `:app`)* | `:app` / `:core:telephony` | Required for `ROLE_SMS` eligibility, user-initiated SMS/MMS via `SmsManager` IPC (with temporary single-file `FileProvider` cache URIs), `RESPOND_VIA_MESSAGE`, and confirmed 1909 spam reports. | Active only while holding `ROLE_SMS`. | Outgoing SMS/MMS disabled with clear UI state until default SMS role is restored. |
| `android.permission.RECEIVE_SMS` | Both *(Declared in `:app`)* | `:app` / `:core:telephony` | Required for `ROLE_SMS` eligibility to receive `SMS_DELIVER` broadcasts. | Active only while holding `ROLE_SMS`. | Incoming SMS routed to whichever app holds `ROLE_SMS`. |
| `android.permission.RECEIVE_MMS` | Both *(Declared in `:app`)* | `:app` / `:core:telephony` | Required for `ROLE_SMS` eligibility to receive MMS messages and download payloads via `SmsManager.downloadMultimediaMessage`. | Active only while holding `ROLE_SMS`. | MMS reception handled by active Default SMS App. |
| `android.permission.RECEIVE_WAP_PUSH` | Both *(Declared in `:app`)* | `:app` / `:core:telephony` | Required for `ROLE_SMS` eligibility to receive `WAP_PUSH_DELIVER` (`application/vnd.wap.mms-message`) broadcasts (`Notification.ind` & `Delivery.ind`). | Active only while holding `ROLE_SMS`. | MMS push notifications paused until `ROLE_SMS` is held. |
| `android.permission.POST_NOTIFICATIONS` | Both *(Declared in `:app`, API 33+)* | `:app` / `:feature:onboarding` / `:core:notifications` | Alerts the user to incoming personal chats, OTP copy actions, reminders, failed-transfer alerts, and scheduled-send alerts on Android 13+. | Step 5 of onboarding (after `ROLE_SMS` is granted); skippable. | App continues organizing SMS offline in degraded silent mode; can be enabled anytime in Settings / App Info. |
| `android.permission.READ_CONTACTS` | Both *(Declared in `:app`, Optional)* | `:core:telephony` / `:feature:inbox` | Resolve sender phone numbers to saved contact names, photos, and Personal-category heuristics. | Optional onboarding/Contacts step **after** an explanation card. | **App remains 100% functional**; raw phone numbers / sender IDs are shown instead of contact names. |
| `android.permission.READ_PHONE_STATE` *(+ `READ_PHONE_NUMBERS` only if needed)* | Both *(Declared in `:app`)* | `:app` / `:core:telephony` | Enumerate active dual-SIM `SubscriptionInfo` slots, show SIM badges, and select outgoing SIM. | Requested on dual-SIM setup or first SIM selector interaction with explanation. | Falls back to system default outgoing `SmsManager` subscription (`getDefaultSmsSubscriptionId`) without per-SIM labels. |
| `android.permission.SCHEDULE_EXACT_ALARM` | Both *(Declared in `:app`, API 31+)* | `:feature:reminders` / `:feature:scheduler` | Fire time-critical travel/appointment reminders and scheduled SMS at exact user-chosen minute. | Only when user creates a time-exact reminder or scheduled SMS on Android 12+. | Automatic **inexact alarm + WorkManager fallback** with clear UI indicator warning of OS windowing delay. |
| `android.permission.RECEIVE_BOOT_COMPLETED` | Both *(Declared in `:app`)* | `:app` / `:feature:reminders` / `:feature:scheduler` | Reschedule active reminders and recover stuck scheduled SMS (`NEEDS_ATTENTION`) after device reboot. | Install-time normal permission. | Reminders/scheduled SMS reconcile upon next app launch. |
| `android.permission.VIBRATE` | Both *(Declared in `:app`)* | `:app` / `:core:notifications` | Haptic feedback and per-category notification vibration patterns. | Install-time normal permission. | Silent/audio-only notifications without vibration. |
| `android.permission.USE_BIOMETRIC` | Both *(Declared in `:app`)* | `:app` / `:core:security` / `:feature:settings` / `:feature:applock` / `:feature:finance` | Authenticate Private Vault (`BiometricPrompt`), App Lock, and Finance Passbook lock. | Install-time normal permission; prompt shown only if user enables lock. | Falls back to salted PBKDF2 Vault/App PIN or device lock-screen credential. |
| `android.permission.INTERNET` | **`standard` ONLY** *(Implemented)* | `:feature:backup` | Upload/download E2E AES-256-GCM encrypted `.psmsbak` backup archives to Google Drive `appDataFolder`. | Install-time (`standard` flavor only); **completely absent in `offline` flavor**. | In `offline` flavor (or airplane mode), local SAF file backup/restore and OS `SmsManager` SMS/MMS transfers remain fully operational. |
| `android.permission.ACCESS_NETWORK_STATE` | **`standard` ONLY** *(Implemented)* | `:feature:backup` | Check Wi-Fi / unmetered connectivity before running scheduled Drive backups. | Install-time (`standard` flavor only); **completely absent in `offline` flavor**. | Scheduled Drive backup skipped or deferred until manual trigger. |

---

## 3. Excluded & Strictly Prohibited Permissions
`MySMSApp` **never** declares or requests (and strips via `tools:node="remove"` if contributed transitively by AARs):
- `ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION` / `ACCESS_BACKGROUND_LOCATION`
- `CAMERA`
- `RECORD_AUDIO` (voice typing uses system keyboard / speech intent without app microphone permission)
- `READ_CALL_LOG` / `WRITE_CALL_LOG` / `PROCESS_OUTGOING_CALLS`
- `READ_EXTERNAL_STORAGE` / `WRITE_EXTERNAL_STORAGE` / `MANAGE_EXTERNAL_STORAGE` (all file imports/exports use Android Storage Access Framework `Intent.ACTION_OPEN_DOCUMENT` / `Intent.ACTION_CREATE_DOCUMENT`)
- `SYSTEM_ALERT_WINDOW` / `BIND_ACCESSIBILITY_SERVICE` / `MANAGE_ENHANCED_CONFIRMATION_STATES`
- Network-state mutation (`CHANGE_NETWORK_STATE` — Excluded/Prohibited via `tools:node="remove"`; OS `SmsManager` manages MMS APN routing internally)
- Persistent foreground services (`FOREGROUND_SERVICE` — Excluded/Prohibited via `tools:node="remove"`; `SmsManager` system multimedia transfer API handles MMS in the OS radio process without an app foreground service)
