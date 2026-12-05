# Troubleshooting (`docs/TROUBLESHOOTING.md`)

## 1. Hidden Messages Not Visible After Switching Default SMS App
- **Cause**: `Private Vault` (`VAULT_OWNED`) and `Recycle Bin` (`TRASH_OWNED`) items are deliberately removed from Android's shared `TelephonyProvider` so other apps cannot read them in cleartext.
- **Resolution**: Set MySMSApp back as your Default SMS app temporarily, open **Settings → Vault & Recycle Bin → Restore or backup before switching**, select the conversations you want visible in other SMS apps, and tap **Restore selected & switch SMS app**.

## 2. Cannot Move Inbox Message to Vault or Recycle Bin
- **Cause**: Android restricts `DELETE` and `INSERT` operations on `content://sms` and `content://mms` exclusively to the active Default SMS role holder.
- **Resolution**: Tap the **Default SMS role inactive** banner (or **Check default SMS status** in **Vault & Recycle Bin**) to grant `RoleManager.ROLE_SMS`.

## 3. Forgot Private Vault PIN
- **Cause**: Vault PIN is stored only as an irreversible salted PBKDF2-HMAC-SHA256 hash.
- **Resolution**: Use Android's `BiometricPrompt` (fingerprint / face / device lock-screen credential fallback) to unlock the Private Vault session and set a new PIN. Because SQLCipher and Tink keys are wrapped without biometric-enrollment invalidation, updating system biometrics will never corrupt your encrypted vault.
