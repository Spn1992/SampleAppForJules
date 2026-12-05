# Privacy Policy — MySMSApp

**Effective Date:** December 5, 2026

`MySMSApp` is an offline-first default SMS and MMS application for Android.

## Data Processing & Storage
- **Messages & Attachments:** All SMS and MMS messages remain on your device in Android's system `Telephony` provider (protected by Android File-Based Encryption) and, for derived app metadata, in an encrypted local SQLCipher database (`PrivateSmsDatabase`).
- **MMS Carrier Transport:** Sending or downloading MMS messages transmits multimedia payloads exclusively through your mobile carrier's MMSC via Android's built-in `SmsManager` telephony service.
- **No Telemetry or Third-Party Sharing:** `MySMSApp` contains no advertisements, analytics trackers, crash-reporting servers, or mandatory cloud accounts. We never collect, sell, or transmit your messages, phone numbers, or contacts to any server operated by us.
- **Optional Backups:** In the `standard` build flavor, optional cloud backups to your personal Google Drive `appDataFolder` are end-to-end encrypted on your device prior to upload. The `offline` build flavor omits the `INTERNET` permission altogether and supports local Storage Access Framework (SAF) backups only.
