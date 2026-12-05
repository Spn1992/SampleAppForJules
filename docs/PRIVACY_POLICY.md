# Privacy Policy (`docs/PRIVACY_POLICY.md`)

**Effective Date:** December 2026  
**Application:** MySMSApp (`com.MySMSApp.privatesms`)

## Summary

MySMSApp processes all SMS, MMS, and contact information **exclusively on your device**. We do not operate backend servers, collect telemetry, display advertisements, or sell or share personal data.

## Data Accessed on Your Device

- **SMS & MMS Messages**: Used locally to display, send, receive, search, and manage your conversations, Private Vault, and 30-day Recycle Bin when you set MySMSApp as your Default SMS app.
- **Contacts (Optional)**: Used locally to display contact names and photos next to phone numbers. Never uploaded or shared.
- **Biometrics**: Processed exclusively by Android's system `BiometricPrompt` hardware/OS service to unlock your Private Vault session; biometric templates are never accessible to the app.

## Backups

- Backups are **off by default**.
- If you enable local (Storage Access Framework) or Google Drive (`drive.appdata` application-private folder) backups, your backup archive is encrypted on your device using a key derived from your passphrase (`PBKDF2-HMAC-SHA256`, 600,000 iterations + `AES-256-GCM`) before leaving the app. Without your passphrase or recovery key, backup files cannot be decrypted by anyone.

## Data Retention & Deletion

- Items moved to the **Recycle Bin** are permanently deleted from the encrypted app database and encrypted attachment storage after **30 days** (or immediately when you tap **Empty bin**).
- You can permanently delete Private Vault data, Recycle Bin data, or all app-managed data at any time from **Settings → Vault & Recycle Bin**.
