# Android & OEM Compatibility (`docs/COMPATIBILITY.md`)

## 1. Android SDK Version Matrix

| Android Version | API Level | Default SMS & Storage Behavior |
|---|---|---|
| Android 8.0 – 9.0 | API 26–28 | Default SMS role requested via `Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT`; AES-256-GCM Keystore wrapping uses hardware-backed TEE |
| Android 10 – 12L | API 29–32 | Default SMS role requested via `RoleManager.ROLE_SMS`; scoped storage compatible (all Tink ciphertext stored in app-private `Context.filesDir/vault_attachments/`) |
| Android 13 | API 33 | Runtime `POST_NOTIFICATIONS` support; sensitive clipboard flag `ClipDescription.EXTRA_IS_SENSITIVE` |
| Android 14 – 15+ | API 34–35+ | `StrongBox` Keystore preferred with automatic TEE fallback when `StrongBoxUnavailableException` occurs; compliant with foreground service & background WorkManager constraints |

## 2. Default SMS Write Access Requirement

- On all Android versions (API 26+), **only the current Default SMS app has write/delete permission on `TelephonyProvider` (`content://sms` and `content://mms`)**.
- Consequently:
  - Moving `PROVIDER_BACKED` messages into `Private Vault` or `Recycle Bin` (which deletes cleartext rows from `TelephonyProvider`) requires MySMSApp to hold the Default SMS role.
  - Re-materializing `VAULT_OWNED` or `TRASH_OWNED` messages back into `TelephonyProvider` (`UNVAULT_TO_INBOX`, `RESTORE_TRASH_TO_INBOX`, or guided offboarding) must be performed **before** switching the Default SMS role to another app.
  - If the user already switched Default SMS apps via system settings while hidden items remained in Vault/Trash, `DefaultSmsRoleBanner` alerts the user and offers a one-tap role re-acquisition or encrypted SAF backup export.

## 3. OEM & Carrier Notes (India & Global)

- **Xiaomi (MIUI / HyperOS), Vivo/iQOO, Oppo/Realme/OnePlus**: Aggressive background battery killers can delay `WorkManager` periodic jobs (`TrashPurgeWorker`). Because `TrashPurgeWorker` queries `purge_eligible_at_millis <= nowMillis` idempotently, delayed execution safely catches up on next scheduled window or app launch without data loss.
- **Samsung (One UI) & Google Pixel**: Group MMS (`pdu` + multiple `addr` rows + SMIL `application/smil` `part`) uses `Telephony.Mms.Part._DATA` content streams via `ContentResolver.openInputStream` / `openOutputStream`; direct filesystem paths to `/data/user_de/0/com.android.providers.telephony/` are never accessed directly.
- **Jio, Airtel, Vi, BSNL**: Dual-SIM `sub_id` values on both SMS and MMS `pdu` rows are preserved verbatim inside `ArchivedSmsEnvelopeEntity.subId` and `ArchivedMmsPduEntity.subId` across Vault/Trash round-trips.
