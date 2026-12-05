# Android Permissions Matrix (`docs/PERMISSIONS.md`)

Per `SPEC.md` Section 7, `MySMSApp` follows strict least-privilege permission hygiene. **No additional permission may be added to any manifest without explicit owner approval.**

## 1. Current Bootstrap Manifest State vs Phased Rollout
- **Phase 1/2 Bootstrap (Current)**:
  - `:app` (`offline` flavor): **Zero permissions** in merged `AndroidManifest.xml`.
  - `:app` (`standard` flavor): Only `INTERNET` and `ACCESS_NETWORK_STATE` contributed by `:feature:backup/src/standard/AndroidManifest.xml`.
- **Phases 3–6**: Telephony, notifications, contacts, exact alarms, boot receiver, and biometric permissions are added strictly alongside their respective functional components.

---

## 2. Allowed Permission Matrix (`SPEC.md` Section 7)

| Permission | Flavor Scope | Module | Why Needed | When Requested | Behaviour if Denied / Revoked |
|---|---|---|---|---|---|
| `android.permission.READ_SMS` | Both *(Phase 3)* | `:core:telephony` | Read existing SMS/MMS threads from Android's Telephony provider and reconcile changes. | **Only after** `RoleManager.ROLE_SMS` is granted following onboarding explanation. | App cannot display system SMS store; shows clear banner explaining how to restore Default SMS role. |
| `android.permission.SEND_SMS` | Both *(Phase 3)* | `:core:telephony` | Send single/multipart SMS and user-confirmed 1909 spam reports via `SmsManager`. | Granted via Default SMS Role (`ROLE_SMS`) or explained prior to first send. | Outgoing compose and scheduled sends fail gracefully with visible state and permission prompt explanation. |
| `android.permission.RECEIVE_SMS` | Both *(Phase 3)* | `:core:telephony` | Receive incoming `SMS_DELIVER` broadcasts as the Default SMS handler. | Automatically granted when user selects `MySMSApp` as Default SMS App. | Incoming SMS routed to whichever app holds `ROLE_SMS`; `MySMSApp` pauses background SMS processing immediately. |
| `android.permission.RECEIVE_MMS` | Both *(Phase 3)* | `:core:telephony` | Receive incoming MMS messages as Default SMS handler. | Granted with `ROLE_SMS`. | MMS reception handled by active Default SMS App. |
| `android.permission.RECEIVE_WAP_PUSH` | Both *(Phase 3)* | `:core:telephony` | Receive `WAP_PUSH_DELIVER` (`application/vnd.wap.mms-message`) notifications for MMS downloads. | Granted with `ROLE_SMS`. | MMS push notifications cannot be received until Default SMS Role is held. |
| `android.permission.READ_CONTACTS` | Both *(Phase 3, Optional)* | `:core:telephony` / `:feature:inbox` | Resolve sender phone numbers to saved contact names, photos, and Personal-category heuristics. | Optional onboarding step or on-demand in Contacts/Compose **after** an explanation card. | **App remains 100% functional**; raw phone numbers / sender IDs are shown instead of contact names. |
| `android.permission.READ_PHONE_STATE` *(+ `READ_PHONE_NUMBERS` only if carrier/OS requires for SIM labels)* | Both *(Phase 3)* | `:core:telephony` | Enumerate active dual-SIM `SubscriptionInfo` slots, show SIM badges, and select outgoing SIM. | Requested on dual-SIM setup or first SIM selector interaction with explanation. | Falls back to system default outgoing `SmsManager` subscription without per-SIM labels. |
| `android.permission.POST_NOTIFICATIONS` | Both *(Phase 3, API 33+)* | `:core:notifications` | Display incoming SMS, OTP copy actions, bill reminders, and scheduled-send alerts on Android 13+. | Dedicated onboarding step with explanation (never bundled with unrelated permissions). | App continues receiving/storing messages and reminders in-app; displays non-intrusive status banner in Settings. |
| `android.permission.SCHEDULE_EXACT_ALARM` | Both *(Phase 5, API 31+)* | `:feature:reminders` / `:feature:scheduler` | Fire time-critical travel/appointment reminders and scheduled SMS at exact user-chosen minute. | Only when user creates a time-exact reminder or scheduled SMS on Android 12+. | Automatic **inexact alarm + WorkManager fallback** with clear UI indicator warning of OS windowing delay. |
| `android.permission.RECEIVE_BOOT_COMPLETED` | Both *(Phase 5)* | `:feature:reminders` / `:feature:scheduler` | Reschedule active reminders and recover stuck scheduled SMS (`NEEDS_ATTENTION`) after device reboot. | Install-time normal permission. | Reminders/scheduled SMS reconcile upon next app launch. |
| `android.permission.VIBRATE` | Both *(Phase 3)* | `:core:notifications` | Haptic feedback and per-category notification vibration patterns. | Install-time normal permission. | Silent/audio-only notifications without vibration. |
| `android.permission.USE_BIOMETRIC` | Both *(Phase 6)* | `:feature:applock` / `:feature:finance` | Authenticate App Lock, Finance Passbook lock, and Private Conversations via `BiometricPrompt`. | Install-time normal permission; biometric prompt shown only if user enables lock. | Falls back to app PIN or device lock-screen credential. |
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
- `READ_EXTERNAL_STORAGE` / `WRITE_EXTERNAL_STORAGE` / `MANAGE_EXTERNAL_STORAGE` (all file imports/exports use Android Storage Access Framework `Intent.ACTION_OPEN_DOCUMENT` / `ACTION_CREATE_DOCUMENT`)
- `SYSTEM_ALERT_WINDOW` / `BIND_ACCESSIBILITY_SERVICE`
