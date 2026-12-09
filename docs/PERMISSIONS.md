# Android Permissions & Default SMS Role Policy (`docs/PERMISSIONS.md`)

Per `SPEC.md` Section 4.1 and Section 7, `MySMSApp` (`com.mysmsapp.privatesms`) follows strict least-privilege permission hygiene and role-first onboarding. **No additional permission may be added to any manifest without explicit owner approval.**

---

## 1. Role-First Onboarding & Network Isolation Policy

1. **Explanation before any prompt:** Onboarding explains offline processing and why default SMS ownership is required before triggering any OS dialog.
2. **`RoleManager.ROLE_SMS` before runtime SMS permissions:** On Android 10+ (API 29+), granting `RoleManager.ROLE_SMS` confers the default SMS role without separate runtime SMS permission popups. `MySMSApp` never prompts for `READ_SMS` or `RECEIVE_SMS` before requesting `RoleManager.ROLE_SMS`.
3. **Android 13+ Restricted Settings (`Allow restricted settings`):**
   - Detected strictly via public `PackageManager.getInstallSourceInfo(packageName).packageSource` (`PACKAGE_SOURCE_LOCAL_FILE = 3` or `PACKAGE_SOURCE_DOWNLOADED_FILE = 4` on API 33+).
   - Never accesses `@SystemApi` `EnhancedConfirmationManager` or `MANAGE_ENHANCED_CONFIRMATION_STATES`.
   - Triggers `RoleManager.createRequestRoleIntent(RoleManager.ROLE_SMS)` first so Android records `ECM_STATE_GUARDED_AND_ACKNOWLEDGED`, then guides the user through `Settings.ACTION_APPLICATION_DETAILS_SETTINGS` and resumes via `LifecycleResumeEffect`.
4. **Decoupled Inbound Custody vs Historical Provider Reads:** Once `RoleManager.ROLE_SMS` is granted (e.g., on Step 4 of onboarding), Android disables OS provider auto-writes; `TelephonyAccessGuard.canAcceptInboundCustody()` therefore requires `RoleManager.ROLE_SMS` so Step 5 or cold-start incoming SMS/MMS are never lost, while `TelephonyAccessGuard.canReadHistoricalTelephony()` blocks reading historical system Telephony provider rows for background sorting until `OnboardingCompletionState.Completed` **and** `RoleManager.ROLE_SMS` is held.
5. **Flavor-Level Network Isolation:**
   - **`offline` flavor (`com.mysmsapp.privatesms.offline`):** Contains **zero** `INTERNET` or `ACCESS_NETWORK_STATE` permissions in merged manifests (`verifyOfflineManifestNoInternet` + `SecurityAndManifestGuardrailsTest`).
   - **`standard` flavor (`com.mysmsapp.privatesms`):** `INTERNET` and `ACCESS_NETWORK_STATE` are contributed **exclusively** by `:feature:backup/src/standard/AndroidManifest.xml` for optional E2E-encrypted Google Drive `appDataFolder` sync (`verifyNetworkIsolation`).

---

## 2. Allowed Permission Matrix (`SPEC.md` Section 7)

| Permission / Role | Flavor Scope | Module | Why Needed | When Requested / Active | Behaviour if Denied / Revoked |
|---|---|---|---|---|---|
| `RoleManager.ROLE_SMS` (role) | Both *(Implemented)* | `:core:telephony` / `:feature:onboarding` / `:feature:settings` | Required by Android to act as the default SMS/MMS app and receive `SMS_DELIVER` / `WAP_PUSH_DELIVER` broadcasts. | Step 4 of onboarding (`RoleTrigger` / `FinalGrant`), and in `:feature:settings` if lost. | App immediately stops reading/sorting SMS (`PausedDefaultSmsRoleLost`), displays `LostDefaultSmsBanner`, and offers guided recovery in Settings. |
| `android.permission.READ_SMS` | Both *(Declared in `:app`)* | `:app` / `:core:telephony` | Required for `ROLE_SMS` candidate eligibility and post-onboarding read-only local inbox sync. | Granted automatically via `ROLE_SMS`; **never** requested before `ROLE_SMS`. | Inbox sorting and history sync remain blocked by `TelephonyAccessGuard`. |
| `android.permission.SEND_SMS` | Both *(Declared in `:app`)* | `:app` / `:core:telephony` | Required for `ROLE_SMS` eligibility and user-initiated SMS / confirmed 1909 spam reports. | Active only while holding `ROLE_SMS`. | Outgoing SMS disabled with clear UI state until default SMS role is restored. |
| `android.permission.RECEIVE_SMS` | Both *(Declared in `:app`)* | `:app` / `:core:telephony` | Required for `ROLE_SMS` eligibility to receive `SMS_DELIVER` broadcasts. | Active only while holding `ROLE_SMS`. | Incoming SMS routed to whichever app holds `ROLE_SMS`. |
| `android.permission.RECEIVE_MMS` | Both *(Declared in `:app`)* | `:app` / `:core:telephony` | Required for `ROLE_SMS` eligibility to receive MMS messages. | Active only while holding `ROLE_SMS`. | MMS reception handled by active Default SMS App. |
| `android.permission.RECEIVE_WAP_PUSH` | Both *(Declared in `:app`)* | `:app` / `:core:telephony` | Required for `ROLE_SMS` eligibility to receive `WAP_PUSH_DELIVER` (`application/vnd.wap.mms-message`) broadcasts. | Active only while holding `ROLE_SMS`. | MMS push notifications paused until `ROLE_SMS` is held. |
| `android.permission.POST_NOTIFICATIONS` | Both *(Declared in `:app`, API 33+)* | `:app` / `:feature:onboarding` / `:core:notifications` | Alerts the user to incoming personal chats, OTP copy actions, reminders, and scheduled-send alerts on Android 13+. | Step 5 of onboarding (after `ROLE_SMS` is granted); skippable. | App continues organizing SMS offline in degraded silent mode; can be enabled anytime in Settings / App Info. |
| `android.permission.READ_CONTACTS` | Both *(Phase 3, Optional)* | `:core:telephony` / `:feature:inbox` | Resolve sender phone numbers to saved contact names, photos, and Personal-category heuristics. | Optional onboarding/Contacts step **after** an explanation card. | **App remains 100% functional**; raw phone numbers / sender IDs are shown instead of contact names. |
| `android.permission.READ_PHONE_STATE` *(+ `READ_PHONE_NUMBERS` only if needed)* | Both *(Phase 3)* | `:core:telephony` | Enumerate active dual-SIM `SubscriptionInfo` slots, show SIM badges, and select outgoing SIM. | Requested on dual-SIM setup or first SIM selector interaction with explanation. | Falls back to system default outgoing `SmsManager` subscription without per-SIM labels. |
| `android.permission.SCHEDULE_EXACT_ALARM` | Both *(Implemented, API 31+)* | `:app` / `:core:telephony` / `:feature:reminders` / `:feature:scheduler` | Fire time-critical travel/appointment reminders and scheduled SMS at exact user-chosen minute (`setExactAndAllowWhileIdle`). | Declared in `:app`; reconciled via `AlarmManager.canScheduleExactAlarms()` on startup, foreground resume, and `AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED`. User-initiated settings navigation uses `Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM` (`package:com.mysmsapp.privatesms`). | Automatic **inexact alarm (`setAndAllowWhileIdle`) + `WorkManager` (`NetworkType.NOT_REQUIRED`) fallback** with inline `Exact timing paused` banner (`Allow Exact Timing` CTA) warning of OS windowing delay. |
| `android.permission.RECEIVE_BOOT_COMPLETED` | Both *(Implemented)* | `:app` / `:core:telephony` / `:feature:reminders` / `:feature:scheduler` | Re-arm Tink-encrypted Direct Boot trigger index on `LOCKED_BOOT_COMPLETED` (pre-unlock redacted notifications), hydrate cards & queued sends on `ACTION_USER_UNLOCKED`, and reconcile reminders / stuck scheduled SMS segments (`NEEDS_ATTENTION`) on `BOOT_COMPLETED`, `MY_PACKAGE_REPLACED`, `TIME_SET`, and `TIMEZONE_CHANGED`. | Install-time normal permission; handled by non-exported (`android:exported="false"`) Direct Boot-aware receivers. | Reminders/scheduled SMS reconcile upon next app launch or foreground resume. |
| `android.permission.VIBRATE` | Both *(Phase 3)* | `:core:notifications` | Haptic feedback and per-category notification vibration patterns. | Install-time normal permission. | Silent/audio-only notifications without vibration. |
| `android.permission.USE_BIOMETRIC` | Both *(Phase 6)* | `:feature:applock` / `:feature:finance` | Authenticate App Lock, Finance Passbook lock, and Private Conversations via `BiometricPrompt`. | Install-time normal permission; prompt shown only if user enables lock. | Falls back to app PIN or device lock-screen credential. |
| `android.permission.INTERNET` | **`standard` ONLY** *(Implemented)* | `:feature:backup` | Upload/download E2E AES-256-GCM encrypted backup archives to Google Drive `appDataFolder`. | Install-time (`standard` flavor only); **completely absent in `offline` flavor**. | In `offline` flavor (or airplane mode), local SAF file backup/restore remains fully operational. |
| `android.permission.ACCESS_NETWORK_STATE` | **`standard` ONLY** *(Implemented)* | `:feature:backup` | Check Wi-Fi / unmetered connectivity before running scheduled Drive backups. | Install-time (`standard` flavor only); **completely absent in `offline` flavor**. | Scheduled Drive backup skipped or deferred until manual trigger. |
| `android.permission.FOREGROUND_SERVICE` *(+ appropriate service type)* | Both *(Phase 3, Conditional)* | `:core:telephony` | Used **only if** long-running carrier MMS multimedia transfer requires a short foreground job on restricted OEMs; no persistent foreground service allowed. | Evaluated in Phase 3 MMS testing; omitted unless strictly required. | Standard `SmsManager` system multimedia transfer API handles transfer in background. |

---

## 3. Strictly Forbidden Permissions
`MySMSApp` **never** declares or requests:
- `ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION` / `ACCESS_BACKGROUND_LOCATION`
- `CAMERA`
- `RECORD_AUDIO` (voice typing uses system keyboard / speech intent without app microphone permission)
- `READ_CALL_LOG` / `WRITE_CALL_LOG` / `PROCESS_OUTGOING_CALLS`
- `READ_EXTERNAL_STORAGE` / `WRITE_EXTERNAL_STORAGE` / `MANAGE_EXTERNAL_STORAGE` (all file imports/exports use Android Storage Access Framework `Intent.ACTION_OPEN_DOCUMENT` / `Intent.ACTION_CREATE_DOCUMENT`)
- `SYSTEM_ALERT_WINDOW` / `BIND_ACCESSIBILITY_SERVICE` / `MANAGE_ENHANCED_CONFIRMATION_STATES`
- `android.permission.USE_EXACT_ALARM` (Google Play restricts `USE_EXACT_ALARM` exclusively to system alarm clock / calendar apps; `MySMSApp` strictly uses user-revocable `SCHEDULE_EXACT_ALARM` paired with `Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM`, `AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED`, and automatic `setAndAllowWhileIdle` + `WorkManager` fallback)
