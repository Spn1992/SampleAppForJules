# Permissions & Default SMS Role Policy

MySMSApp is an **offline-first, privacy-first** default SMS replacement (`com.MySMSApp.privatesms`). It requests the minimum permissions required by Android's Default SMS Handler contract and **never** requests `INTERNET` or `ACCESS_NETWORK_STATE`.

---

## 1. Role-First Onboarding Sequence (`SPEC.md` Section 4.1)

1. **Explanation before any prompt:** Onboarding explains offline processing and why default SMS ownership is required before triggering any OS dialog.
2. **`RoleManager.ROLE_SMS` before runtime SMS permissions:** On Android 10+ (API 29+), granting `RoleManager.ROLE_SMS` confers the default SMS role without separate runtime SMS permission popups. MySMSApp never prompts for `READ_SMS`/`RECEIVE_SMS` before requesting `RoleManager.ROLE_SMS`.
3. **Android 13+ Restricted Settings (`Allow restricted settings`):**
   - Detected strictly via public `PackageManager.getInstallSourceInfo(packageName).packageSource` (`PACKAGE_SOURCE_LOCAL_FILE = 3` or `PACKAGE_SOURCE_DOWNLOADED_FILE = 4` on API 33+).
   - Never accesses `@SystemApi` `EnhancedConfirmationManager` or `MANAGE_ENHANCED_CONFIRMATION_STATES`.
   - Triggers `RoleManager.createRequestRoleIntent(RoleManager.ROLE_SMS)` first so Android records `ECM_STATE_GUARDED_AND_ACKNOWLEDGED`, then guides the user through `Settings.ACTION_APPLICATION_DETAILS_SETTINGS` and resumes via `LifecycleResumeEffect`.
4. **Zero Telephony Provider Access While Incomplete:** `TelephonyAccessGuard` blocks reading, modifying, or deleting any system Telephony provider rows until onboarding completes **and** `RoleManager.ROLE_SMS` is held.

---

## 2. Declared Manifest Permissions

| Permission | Why Needed | When Requested / Active | What Happens If Denied / Revoked |
|---|---|---|---|
| `RoleManager.ROLE_SMS` (role) | Required by Android to act as the default SMS/MMS app and receive `SMS_DELIVER` / `WAP_PUSH_DELIVER` broadcasts. | Step 4 of onboarding (`RoleTrigger` / `FinalGrant`), and in `:feature:settings` if lost. | App immediately stops reading/sorting SMS (`PausedDefaultSmsRoleLost`), displays `LostDefaultSmsBanner`, and offers guided recovery in Settings. |
| `android.permission.READ_SMS` | Required by Android's `ROLE_SMS` candidate eligibility check and used post-onboarding for read-only local inbox sync. | Granted automatically by Android when `ROLE_SMS` is held; never requested via standalone runtime prompt prior to `ROLE_SMS`. | Inbox sorting and history sync remain blocked by `TelephonyAccessGuard`. |
| `android.permission.SEND_SMS` | Required by `ROLE_SMS` eligibility and user-initiated SMS sending. | Active only while holding `ROLE_SMS`. | Outgoing SMS disabled until default SMS role is restored. |
| `android.permission.RECEIVE_SMS` | Required by `ROLE_SMS` eligibility to receive incoming SMS broadcasts. | Active only while holding `ROLE_SMS`. | Incoming `SMS_DELIVER` broadcasts are not delivered by the OS. |
| `android.permission.RECEIVE_MMS` | Required by `ROLE_SMS` eligibility for MMS handling. | Active only while holding `ROLE_SMS`. | MMS delivery handled by current default SMS app instead. |
| `android.permission.RECEIVE_WAP_PUSH` | Required by `ROLE_SMS` eligibility for `WAP_PUSH_DELIVER` MMS notifications. | Active only while holding `ROLE_SMS`. | MMS push notifications paused. |
| `android.permission.POST_NOTIFICATIONS` | Alerts the user to incoming personal chats and one-tap OTP cards on Android 13+ (API 33+). | Step 5 of onboarding (after `ROLE_SMS` is granted); skippable. | App continues organizing SMS offline in degraded silent mode; can be enabled anytime in Settings / App Info. |

---

## 3. Explicitly Forbidden Permissions
- `android.permission.INTERNET` & `android.permission.ACCESS_NETWORK_STATE`: **Absent** — enforced by automated `SecurityAndManifestGuardrailsTest`.
- Location, Camera, Microphone, Call Log, Broad External Storage, and `MANAGE_ENHANCED_CONFIRMATION_STATES`: **Never declared or used**.
