# Permissions Matrix (`docs/PERMISSIONS.md`)

MySMSApp requests strictly the minimum permissions required to operate as an Android Default SMS/MMS handler with biometric vault locking and optional Google Drive backup. No location, camera, microphone, call log, or broad external storage permissions exist.

| Permission | Flavor | Why Needed | When Requested | Behavior If Denied / Revoked |
|---|---|---|---|---|
| `android.permission.READ_SMS` | Both | Read `PROVIDER_BACKED` SMS/MMS rows from `TelephonyProvider` and snapshot envelopes into SQLCipher during Vault/Trash moves | After Default SMS Role (`RoleManager.ROLE_SMS`) prompt | Cannot read or sync system SMS inbox; existing `Private Vault` items in SQLCipher remain viewable |
| `android.permission.SEND_SMS` | Both | Send outgoing SMS messages and `RESPOND_VIA_MESSAGE` quick replies | With Default SMS Role | Outgoing SMS sending disabled |
| `android.permission.RECEIVE_SMS` | Both | Receive incoming `SMS_DELIVER` broadcasts as default SMS handler | With Default SMS Role | OS routes incoming SMS to current default SMS app |
| `android.permission.RECEIVE_MMS` | Both | Receive incoming MMS notifications | With Default SMS Role | Incoming MMS unavailable |
| `android.permission.RECEIVE_WAP_PUSH` | Both | Receive `WAP_PUSH_DELIVER` (`application/vnd.wap.mms-message`) PDUs | With Default SMS Role | Incoming MMS PDUs unavailable |
| `android.permission.READ_CONTACTS` | Both | Resolve contact display names and avatars locally (optional) | On-demand after explanation | App works normally showing raw phone numbers / sender IDs |
| `android.permission.READ_PHONE_STATE` | Both | Dual-SIM subscription discovery and per-SIM badges | On-demand when selecting SIM | Falls back to system default subscription ID |
| `android.permission.POST_NOTIFICATIONS` | Both | Display incoming message notifications (API 33+) | Onboarding / Settings with explanation | App works silently without status-bar notifications |
| `android.permission.RECEIVE_BOOT_COMPLETED` | Both | Reschedule periodic maintenance and recovery jobs after device reboot | Install-time normal permission | WorkManager jobs run on next app launch |
| `android.permission.VIBRATE` | Both | Notification and biometric feedback | Install-time normal permission | Silent haptics |
| `android.permission.USE_BIOMETRIC` | Both | Unlock `Private Vault` via `BiometricPrompt` | Install-time normal permission | Falls back to salted PBKDF2 Vault PIN |
| `android.permission.INTERNET` | `standard` only | Upload/download E2E-encrypted `.psmsbak` archives to Google Drive `appDataFolder` inside `:feature:backup` | Install-time (`standard` flavor only; absent in `offline` flavor) | Local SAF `.psmsbak` file backups work completely offline |
| `android.permission.ACCESS_NETWORK_STATE` | `standard` only | Check Wi-Fi / unmetered connectivity before scheduled Drive backup | Install-time (`standard` flavor only; absent in `offline` flavor) | Local SAF backups unaffected |
