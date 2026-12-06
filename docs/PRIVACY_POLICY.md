# Privacy Policy (`docs/PRIVACY_POLICY.md`)

**Effective Date**: December 5, 2026  
**Application**: `MySMSApp` (`com.mysmsapp.privatesms` / `com.mysmsapp.privatesms.offline`)

## 1. Summary
`MySMSApp` is an offline-first Default SMS/MMS application for Android. **We do not operate any backend servers, user accounts, analytics pipelines, advertising networks, or cloud AI services.** Your SMS/MMS messages, attachments, contacts, OTPs, reminders, and financial summaries remain on your device unless you explicitly export them or turn on end-to-end encrypted cloud backup to your own Google Drive account.

## 2. Information Processed on Your Device
When you grant permissions and set `MySMSApp` as your Default SMS App, the app processes the following data **exclusively on your phone**:
- **SMS & MMS Messages**: Read, sent, received, categorised (Personal, Transactions, Promotions, Spam), and indexed locally to display conversations, multimedia attachments, OTPs, bill/travel reminders, passbook summaries, and offers.
- **MMS Carrier Transport**: Sending or downloading MMS messages transmits multimedia payloads exclusively through your mobile carrier's MMSC via Android's built-in `SmsManager` telephony service over your carrier APN.
- **Contacts (Optional)**: If you grant `READ_CONTACTS`, contact names and avatars are matched locally against phone numbers. Contacts are never uploaded or shared. If denied, phone numbers are displayed normally.
- **Phone / SIM State**: Used locally to display active SIM slots on dual-SIM devices, query carrier MMS size limits, and route outgoing SMS/MMS via your chosen SIM.
- **Biometrics (Optional)**: Handled exclusively by Android's `BiometricPrompt` / Keystore APIs to unlock App Lock, Finance Passbook, or Private Conversations. Biometric templates are never accessible to the app.

## 3. Network Access & End-to-End Encrypted Backups
- **`offline` Edition (`com.mysmsapp.privatesms.offline`)**: Requests **zero internet permissions** from Android and cannot make any network connections. Backups are written only to user-chosen local files via Android's Storage Access Framework (SAF).
- **`standard` Edition (`com.mysmsapp.privatesms`)**: Connects to the network **only** when you explicitly enable Google Drive Backup.
  - Uses Google Drive's restricted `drive.appdata` (`appDataFolder`) scope, which cannot view or modify any other files in your Google Drive.
  - All backup archives are **end-to-end encrypted on your device using AES-256-GCM** with a key derived from your private passphrase / recovery key (Argon2id / PBKDF2-HMAC-SHA256) **before** upload. Neither Google nor the app developers possess your encryption key.

## 4. Data Sharing, Selling & Advertising
- **Zero Data Shared or Sold**: We never sell, rent, transmit, or share personal data, message contents, financial records, or metadata with third parties or advertisers.
- **External Intents Initiated by You**: Actions such as "Smart Assist" (opening an airline/IRCTC webpage), "Add to Calendar", "Share Bill", or "Report Spam to 1909" launch standard Android intents only when you explicitly tap them.

## 5. System SMS Store Notice
Standard SMS and MMS messages reside in Android's built-in Telephony provider (`Telephony.Sms` / `Telephony.Mms`) so your messages remain intact if you change default messaging apps. While `MySMSApp`'s private metadata database (`PrivateSmsDatabase`) is encrypted with SQLCipher (AES-256), Android's shared Telephony store is governed by Android OS File-Based Encryption (FBE) and app permissions.

## 6. Retention & User Data Controls
From **Settings → Data Management**, you can at any time:
- Export conversations or app data (encrypted `.psmsbkp` or confirmed redacted exports).
- Delete search history, classification rules, extracted finance/reminder data, or cloud backups.
- Execute **Delete All App-Managed Data**, which cryptographically shreds `MySMSApp`'s encrypted database and keys without deleting messages from Android's system SMS store unless explicitly requested.

## 7. Google Play Data Safety & SMS Policy Compliance
- **SMS/MMS Role**: `MySMSApp` requests `RoleManager.ROLE_SMS` prior to any SMS runtime permissions and immediately ceases background SMS reading/processing if the user switches to another Default SMS App.
- **Play Data Safety Summary**:
  - Data collected by developer servers: **None**.
  - Data shared with third parties: **None**.
  - Encryption in transit & E2E encryption: **Yes** (AES-256-GCM client-side encryption + TLS 1.2/1.3 for optional user-owned Google Drive `appDataFolder` backup).
