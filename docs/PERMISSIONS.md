# Permissions & Default SMS Role Policy (`docs/PERMISSIONS.md`)

MySMSApp (`com.MySMSApp.privatesms`) requests strictly the minimum permissions required to operate as an Android Default SMS/MMS handler with biometric vault locking and optional end-to-end encrypted Google Drive backup (`standard` flavor only). No location, camera, microphone, call log, broad external storage, or `@SystemApi` `MANAGE_ENHANCED_CONFIRMATION_STATES` permissions exist.

---

## 1. Role-First Onboarding Sequence (`SPEC.md` Section 4.1)

1. **Explanation before any prompt:** Onboarding explains offline processing and why default SMS ownership is required before triggering any OS dialog.
2. **`RoleManager.ROLE_SMS` before runtime SMS permissions:** On Android 10+ (API 29+), granting `RoleManager.ROLE_SMS` confers the default SMS role without separate runtime SMS permission popups. MySMSApp never prompts for `READ_SMS`/`RECEIVE_SMS` before requesting `RoleManager.ROLE_SMS`.
3. **Android 13+ Restricted Settings (`Allow restricted settings`):**
   - Detected strictly via public `PackageManager.getInstallSourceInfo(packageName).packageSource` (`PACKAGE_SOURCE_LOCAL_FILE = 3` or `PACKAGE_SOURCE_DOWNLOADED_FILE = 4` on API 33+).
   - Triggers `RoleManager.createRequestRoleIntent(RoleManager.ROLE_SMS)` first so Android records `ECM_STATE_GUARDED_AND_ACKNOWLEDGED`, then guides the user through `Settings.ACTION_APPLICATION_DETAILS_SETTINGS` and resumes via `LifecycleResumeEffect`.
4. **Zero Telephony Provider Access While Incomplete:** `TelephonyAccessGuard` blocks reading, modifying, or deleting any system Telephony provider rows until onboarding completes **and** `RoleManager.ROLE_SMS` is held.

---

## 2. Declared Manifest Permissions Matrix

| Permission / Role | Flavor | Why Needed | When Requested | Behavior If Denied / Revoked |
|---|---|---|---|---|
| `RoleManager.ROLE_SMS` (role) | Both | Required by Android to act as the default SMS/MMS handler and write/delete `TelephonyProvider` rows during Vault/Trash moves | Step 4 of onboarding (`RoleTrigger` / `FinalGrant`), and in `:feature:settings` if lost | App stops reading/sorting SMS (`PausedDefaultSmsRoleLost`), shows `LostDefaultSmsBanner` / `DefaultSmsRoleBanner`, and offers guided recovery |
| `android.permission.READ_SMS` | Both | Read `PROVIDER_BACKED` SMS/MMS rows from `TelephonyProvider` and snapshot envelopes into SQLCipher during Vault/Trash moves | Conferred with `RoleManager.ROLE_SMS` | Inbox sorting & sync blocked by `TelephonyAccessGuard`; existing `Private Vault` items in SQLCipher remain viewable |
| `android.permission.SEND_SMS` | Both | Send outgoing SMS messages and `RESPOND_VIA_MESSAGE` quick replies | Conferred with `RoleManager.ROLE_SMS` | Outgoing SMS sending disabled |
| `android.permission.RECEIVE_SMS` | Both | Receive incoming `SMS_DELIVER` broadcasts as default SMS handler | Conferred with `RoleManager.ROLE_SMS` | OS routes incoming SMS to current default SMS app |
| `android.permission.RECEIVE_MMS` | Both | Receive incoming MMS notifications | Conferred with `RoleManager.ROLE_SMS` | Incoming MMS unavailable |
| `android.permission.RECEIVE_WAP_PUSH` | Both | Receive `WAP_PUSH_DELIVER` (`application/vnd.wap.mms-message`) PDUs | Conferred with `RoleManager.ROLE_SMS` | Incoming MMS PDUs unavailable |
| `android.permission.READ_CONTACTS` | Both | Resolve contact display names and avatars locally (optional) | On-demand after explanation | App works normally showing raw phone numbers / sender IDs |
| `android.permission.READ_PHONE_STATE` | Both | Dual-SIM subscription discovery and per-SIM badges | On-demand when selecting SIM | Falls back to system default subscription ID |
| `android.permission.POST_NOTIFICATIONS` | Both | Display incoming message notifications (API 33+) | Step 5 of onboarding (after `ROLE_SMS` is granted); skippable | App works silently without status-bar notifications |
| `android.permission.SCHEDULE_EXACT_ALARM` | Both | Exact delivery for user-scheduled SMS and time-critical reminders | On-demand with inexact fallback | Falls back to inexact scheduling with warning |
| `android.permission.RECEIVE_BOOT_COMPLETED` | Both | Reschedule periodic maintenance and recovery jobs after device reboot | Install-time normal permission | WorkManager jobs run on next app launch |
| `android.permission.VIBRATE` | Both | Notification and biometric feedback | Install-time normal permission | Silent haptics |
| `android.permission.USE_BIOMETRIC` | Both | Unlock `Private Vault` via `BiometricPrompt` | Install-time normal permission | Falls back to salted PBKDF2 Vault PIN |
| `android.permission.INTERNET` | `standard` only | Upload/download E2E-encrypted `.psmsbak` archives to Google Drive `appDataFolder` inside `:feature:backup` | Install-time (`standard` flavor only; strictly absent in `offline` flavor) | Local SAF `.psmsbak` file backups work completely offline |
| `android.permission.ACCESS_NETWORK_STATE` | `standard` only | Check Wi-Fi / unmetered connectivity before scheduled Drive backup | Install-time (`standard` flavor only; strictly absent in `offline` flavor) | Local SAF backups unaffected |
