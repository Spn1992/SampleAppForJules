# Permissions Matrix

`MySMSApp` follows strict least-privilege rules (Spec Section 7 & Guardrail 3):
- Role request (`RoleManager.ROLE_SMS` on API 29+ / `Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT` on API 26–28) is presented **before** any runtime SMS permission prompt.
- The `offline` flavor **completely omits** `android.permission.INTERNET` and `android.permission.ACCESS_NETWORK_STATE`. MMS sending and downloading work without app-level `INTERNET` permission because transfers are delegated via binder IPC to Android's privileged OS telephony/radio process (`SmsManager.sendMultimediaMessage` / `downloadMultimediaMessage`).
- Transitive manifest permissions from AndroidX libraries that are not permitted by our architecture are explicitly stripped via `tools:node="remove"`.

## Allowed Permissions

| Permission | `standard` Flavor | `offline` Flavor | Why Needed | When Requested | Behavior If Denied |
|---|---|---|---|---|---|
| `android.permission.READ_SMS` | Yes | Yes | Read existing SMS/MMS conversations from the system `Telephony` provider (source of truth). | After default SMS role explanation & grant. | Cannot read SMS/MMS history; onboarding explains how to grant default SMS role. |
| `android.permission.SEND_SMS` | Yes | Yes | Send outbound SMS and delegate outbound MMS (`SmsManager.sendMultimediaMessage`). | With default SMS role. | Outbound SMS/MMS sending disabled with clear banner. |
| `android.permission.RECEIVE_SMS` | Yes | Yes | Receive inbound `SMS_DELIVER` broadcasts as the default SMS app. | With default SMS role. | Inbound SMS cannot be received by the app. |
| `android.permission.RECEIVE_MMS` | Yes | Yes | Receive inbound MMS messages and download payloads via `SmsManager.downloadMultimediaMessage`. | With default SMS role. | Inbound MMS notifications and auto-download disabled. |
| `android.permission.RECEIVE_WAP_PUSH` | Yes | Yes | Receive `WAP_PUSH_DELIVER` (`application/vnd.wap.mms-message`) push headers. | With default SMS role. | Inbound MMS notifications will not arrive. |
| `android.permission.READ_PHONE_STATE` | Yes | Yes | Enumerate active SIM slots and carrier names for dual-SIM selection (`SubscriptionManager`). | On demand when configuring dual-SIM preferences. | Falls back to system default SMS subscription (`getDefaultSmsSubscriptionId`). |
| `android.permission.READ_CONTACTS` | Optional (Phase 3+) | Optional (Phase 3+) | Resolve sender display names and avatars locally on-device. | On demand after explicit explanation. | App works normally displaying raw phone numbers / sender IDs. |
| `android.permission.POST_NOTIFICATIONS` | Yes | Yes | Post incoming message, OTP, reminder, and failed-transfer notifications on Android 13+ (API 33+). | During onboarding with explanation. | Messages still arrive and persist in Inbox; in-app banner warns notifications are muted. |
| `android.permission.SCHEDULE_EXACT_ALARM` | Optional (Phase 5) | Optional (Phase 5) | Trigger user-scheduled SMS and time-critical bill/travel reminders. | Only when user schedules first reminder/message. | Falls back to inexact `AlarmManager` / `WorkManager` window with disclosure. |
| `android.permission.RECEIVE_BOOT_COMPLETED` | Yes | Yes | Reconcile scheduled tasks and periodic maintenance after device reboot. | Install-time (normal permission). | Background maintenance resumes on next app launch. |
| `android.permission.VIBRATE` | Yes | Yes | Haptic feedback and per-category notification vibration patterns. | Install-time (normal permission). | Silent/audio-only notifications without vibration. |
| `android.permission.USE_BIOMETRIC` | Yes | Yes | Optional App Lock and Finance Passbook lock via `AndroidX Biometric`. | Install-time (normal permission); only invoked if user enables lock. | Falls back to salted app PIN. |
| `android.permission.INTERNET` | **Yes (`:feature:backup` only)** | **No (Stripped)** | Upload/download E2E-encrypted backup archives to Google Drive `appDataFolder`. | Install-time in `standard` APK only. | `offline` flavor uses local Storage Access Framework (SAF) backups exclusively; SMS and MMS work identically offline. |
| `android.permission.ACCESS_NETWORK_STATE` | **Yes (`:feature:backup` only)** | **No (Stripped)** | Check Wi-Fi / metered state before scheduled Drive backups in `standard` flavor. | Install-time in `standard` APK only. | Not present in `offline` APK. |

## Excluded Capabilities

Location, camera, microphone, call log, broad external storage, network-state mutation, and persistent foreground-service capabilities are intentionally excluded from the manifest and stripped during manifest merging (`tools:node="remove"`).
