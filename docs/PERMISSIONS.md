# Permissions & Default SMS Role Policy

**MySMSApp** (`com.MySMSApp.privatesms`) follows strict least-privilege rules (`SPEC.md` Section 4.1 & Section 7):

---

## 1. Role-First Onboarding Sequence (`SPEC.md` Section 4.1)

1. **Explanation before any prompt:** Onboarding explains offline processing and why default SMS/MMS ownership is required before triggering any OS dialog.
2. **`RoleManager.ROLE_SMS` before runtime SMS permissions:** Role request (`RoleManager.ROLE_SMS` on API 29+ / `Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT` on API 26–28) is presented **before** any runtime SMS permission prompt. MySMSApp never prompts for `READ_SMS`/`RECEIVE_SMS` prior to requesting `RoleManager.ROLE_SMS`.
3. **Android 13+ Restricted Settings (`Allow restricted settings`):**
   - Detected strictly via public `PackageManager.getInstallSourceInfo(packageName).packageSource` (`PACKAGE_SOURCE_LOCAL_FILE = 3` or `PACKAGE_SOURCE_DOWNLOADED_FILE = 4` on API 33+).
   - Never accesses `@SystemApi` `EnhancedConfirmationManager` or `MANAGE_ENHANCED_CONFIRMATION_STATES`.
   - Triggers `RoleManager.createRequestRoleIntent(RoleManager.ROLE_SMS)` first so Android records `ECM_STATE_GUARDED_AND_ACKNOWLEDGED`, then guides the user through `Settings.ACTION_APPLICATION_DETAILS_SETTINGS` and resumes via `LifecycleResumeEffect`.
4. **Zero Telephony Provider Access While Incomplete:** `TelephonyAccessGuard` blocks reading, modifying, or deleting any system Telephony provider rows until onboarding completes **and** `RoleManager.ROLE_SMS` is held.
5. **Offline Flavor Zero-Network Guarantee:** The `offline` flavor **completely omits** `android.permission.INTERNET` and `android.permission.ACCESS_NETWORK_STATE`. MMS sending and downloading work without app-level `INTERNET` permission because transfers are delegated via binder IPC to Android's privileged OS telephony/radio process (`SmsManager.sendMultimediaMessage` / `downloadMultimediaMessage`).

---

## 2. Allowed Permissions Matrix

| Permission | `standard` Flavor | `offline` Flavor | Why Needed | When Requested / Active | Behavior If Denied / Revoked |
|---|---|---|---|---|---|
| `RoleManager.ROLE_SMS` (role) | Yes | Yes | Required by Android to act as the default SMS/MMS app and receive `SMS_DELIVER` / `WAP_PUSH_DELIVER` broadcasts. | Step 4 of onboarding (`RoleTrigger` / `FinalGrant`), and in `:feature:settings` if lost. | App immediately stops reading/sorting SMS (`PausedDefaultSmsRoleLost`), displays `LostDefaultSmsBanner`, and offers guided recovery in Settings. |
| `android.permission.READ_SMS` | Yes | Yes | Read existing SMS/MMS conversations from the system `Telephony` provider (source of truth). | Granted automatically when `ROLE_SMS` is held; never requested standalone before `ROLE_SMS`. | Inbox sorting and history sync remain blocked by `TelephonyAccessGuard`. |
| `android.permission.SEND_SMS` | Yes | Yes | Send outbound SMS and delegate outbound MMS (`SmsManager.sendMultimediaMessage`). | Active while holding `ROLE_SMS`. | Outbound SMS/MMS sending disabled with clear banner. |
| `android.permission.RECEIVE_SMS` | Yes | Yes | Receive inbound `SMS_DELIVER` broadcasts as the default SMS app. | Active while holding `ROLE_SMS`. | Inbound `SMS_DELIVER` broadcasts are not delivered by the OS. |
| `android.permission.RECEIVE_MMS` | Yes | Yes | Receive inbound MMS messages and download payloads via `SmsManager.downloadMultimediaMessage`. | Active while holding `ROLE_SMS`. | Inbound MMS notifications and auto-download handled by current default SMS app. |
| `android.permission.RECEIVE_WAP_PUSH` | Yes | Yes | Receive `WAP_PUSH_DELIVER` (`application/vnd.wap.mms-message`) push headers. | Active while holding `ROLE_SMS`. | Inbound MMS push notifications paused. |
| `android.permission.READ_PHONE_STATE` | Yes | Yes | Enumerate active SIM slots and carrier names for dual-SIM selection (`SubscriptionManager`). | On demand when configuring dual-SIM preferences. | Falls back to system default SMS subscription (`getDefaultSmsSubscriptionId`). |
| `android.permission.READ_CONTACTS` | Optional (Phase 3+) | Optional (Phase 3+) | Resolve sender display names and avatars locally on-device. | On demand after explicit explanation. | App works normally displaying raw phone numbers / sender IDs. |
| `android.permission.POST_NOTIFICATIONS` | Yes | Yes | Post incoming personal chat, OTP, reminder, and failed-transfer notifications on Android 13+ (API 33+). | Step 5 of onboarding (after `ROLE_SMS` is granted); skippable. | Messages still arrive and organize offline in silent mode; can be enabled anytime in Settings / App Info. |
| `android.permission.SCHEDULE_EXACT_ALARM` | Optional (Phase 5) | Optional (Phase 5) | Trigger user-scheduled SMS and time-critical bill/travel reminders. | Only when user schedules first reminder/message. | Falls back to inexact `AlarmManager` / `WorkManager` window with disclosure. |
| `android.permission.RECEIVE_BOOT_COMPLETED` | Yes | Yes | Reconcile scheduled tasks and periodic maintenance after device reboot. | Install-time (normal permission). | Background maintenance resumes on next app launch. |
| `android.permission.VIBRATE` | Yes | Yes | Haptic feedback and per-category notification vibration patterns. | Install-time (normal permission). | Silent/audio-only notifications without vibration. |
| `android.permission.USE_BIOMETRIC` | Yes | Yes | Optional App Lock and Finance Passbook lock via `AndroidX Biometric`. | Install-time (normal permission); only invoked if user enables lock. | Falls back to salted app PIN. |
| `android.permission.INTERNET` | **Yes (`:feature:backup` only)** | **No (Stripped)** | Upload/download E2E-encrypted backup archives to Google Drive `appDataFolder`. | Install-time in `standard` APK only. | `offline` flavor uses local Storage Access Framework (SAF) backups exclusively; SMS and MMS work identically offline. |
| `android.permission.ACCESS_NETWORK_STATE` | **Yes (`:feature:backup` only)** | **No (Stripped)** | Check Wi-Fi / metered state before scheduled Drive backups in `standard` flavor. | Install-time in `standard` APK only. | Absent from `offline` APK — enforced by `verifyMergedManifestPermissions` and `SecurityAndManifestGuardrailsTest`. |

---

## 3. Excluded Capabilities

Location, camera, microphone, call log, broad external storage, `MANAGE_ENHANCED_CONFIRMATION_STATES`, network-state mutation, and persistent foreground-service capabilities are intentionally excluded from the manifest and stripped during manifest merging (`tools:node="remove"`).
