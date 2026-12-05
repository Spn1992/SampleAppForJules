# Feature Matrix & SMS Organizer Parity

| Area | SMS Organizer Reference | MySMSApp Target & Improvement | Current Phase Status |
|---|---|---|---|
| Default SMS & MMS Engine | SMS + carrier MMS | Platform `SmsManager` IPC + Apache-2.0 AOSP PDU codec; works in `offline` APK without `INTERNET` permission | **Implemented & Tested (`:core:telephony`)** |
| Dual-SIM Support | Per-SIM send & badge | API 31+ `createForSubscriptionId` + API 26–30 compat + dual-SIM `WAP_PUSH_DELIVER` routing | **Implemented & Tested** |
| Carrier MMS Compression & Errors | Basic MMS send | Per-SIM `getCarrierConfigValues` image compression + SMIL + actionable `MMS_ERROR_*` retry guidance | **Implemented & Tested** |
| Encrypted Derived DB | Local unencrypted metadata | SQLCipher 4 + Keystore AES-256-GCM key wrapping (non-biometric bound) | **Implemented & Tested (`:core:database`)** |
| Smart Inbox, TRAI `-P/-S/-T/-G`, OTP, Reminders, Finance Passbook, E2E Backup | Core SMS Organizer features (lacked E2E backup & TRAI May 2025 suffixes) | Full offline rule + ML pipeline, scam warnings, E2E encrypted SAF/Drive backups | **Scheduled Phases 4–6** |
