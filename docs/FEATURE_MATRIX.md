# Feature Matrix & SMS Organizer Parity (`docs/FEATURE_MATRIX.md`)

> **Accuracy Rule (`SPEC.md` Section 13)**: The **Current Status** column reflects what actually exists in the repository right now (Phase 1 Discovery + Phase 2 Root Module Bootstrap), never conflating planned Phase 3–8 work with completed features.

## 1. SMS Organizer Parity & Improvements Table

| Capability | Microsoft SMS Organizer (Legacy) | `MySMSApp` (`com.mysmsapp.privatesms`) Design | Key Advantage in `MySMSApp` | Current Status | Target Phase |
|---|---|---|---|---|---|
| **Default SMS & MMS Handler** | SMS, MMS, dual SIM, delivery status | Full `RoleManager.ROLE_SMS` handler, multipart Unicode (Indian scripts), truthful carrier delivery reports, dual-SIM per-thread defaults, 30-day Recycle Bin | Truthful delivery state + 30-day Recycle Bin with undo | Contract scaffolded (`:core:telephony`) | Phase 3 |
| **Smart Inbox Tabs & Chips** | Personal, Transactions, Promotions, Starred, Blocked | Primary tabs (Personal, Transactions, Promotions, Starred) + chips/drawer (All Messages, OTP, Spam, Blocked, Archived, Recycle Bin, Custom Folders) | Chronological **All Messages** safety net guarantees zero hidden/lost messages | Models scaffolded (`:core:model`, `:feature:inbox`) | Phase 4 |
| **TRAI Sender Suffixes (`-P/-S/-T/-G`)** | Legacy 6-char headers only (abandoned Sept 2024 before May 2025 TRAI mandate) | First-class TRAI `-P` (Promotional), `-S` (Service), `-T` (Transactional), `-G` (Government) suffix parser + versioned JSON rule packs | Native compliance with India's mandatory TRAI DLT header suffixes | Suffix model tested (`:core:model`) | Phase 4 |
| **Explainable Classification & Rules** | Opaque ML sorting; limited Move-To overrides | 5-layer deterministic pipeline + "Why is this here?" sheet + editable/exportable sender/keyword rules | Explainable rule trace + portable rules in backups | Boundary scaffolded (`:intelligence:*`) | Phase 4 |
| **OTP Manager** | Notification Copy + auto-delete | 4–8 char numeric/alphanumeric OTP extraction, Copy & Copy+Delete, `EXTRA_IS_SENSITIVE` clipboard protection, lock-screen code hiding, never auto-copied | Sensitive clipboard protection + zero OTP leakage in exports/logs | Redactor implemented (`:core:logging`) | Phase 4 |
| **Scam & Phishing Protection** | Basic spam folder; no phishing heuristics | Red scam warning banner + "Why" for 10-digit bank/KYC impersonation, `-P` header mismatch, shortened/IP/punycode/`http://`/`.apk` URLs, urgency threats, 1909 reporting | Proactive anti-smishing protection tailored to Indian KYC/electricity/UPI scams | Boundary scaffolded (`:intelligence:scam`) | Phase 4 |
| **Smart Reminders & Smart Assist** | Trains (PNR), flights, bills, movies, Smart Assist links, bill delegation | 20+ reminder categories, high-confidence auto-cards vs uncertain user-confirmed suggestions, multi-alert offsets, official web Smart Assist (no scraping), plain SMS bill sharing | Uncertain extractions ask confirmation instead of creating noisy false alarms | Boundary scaffolded (`:feature:reminders`) | Phase 5 |
| **Finance ("Passbook")** | Bank/card/wallet balances & expense lists, fingerprint lock | UPI/IMPS/NEFT/RTGS/card/wallet extraction, amount vs balance vs limit disambiguation, failed/refund/duplicate handling, last-4-only storage, "as per last SMS on `<date>`" disclosure, separate biometric lock | Deduplicates twin Bank + UPI app SMS alerts; strict last-4 digit storage constraint | Boundary scaffolded (`:feature:finance`) | Phase 5 |
| **Offers Hub** | Offline promo coupon mining + web offers in some builds | Purely offline coupon/discount/expiry extraction from user's own Promotional SMS; **zero web offers or affiliate links** | Zero affiliate tracking or promotional bloat | Boundary scaffolded (`:feature:offers`) | Phase 5 |
| **Message Scheduler** | Basic scheduled SMS | Persistent UUID state machine (`Scheduled → Sending → Sent / Failed / Needs attention`) written before `SmsManager` call | **Strict idempotency**: never sends a duplicate SMS after crash or reboot | Boundary scaffolded (`:feature:scheduler`) | Phase 5 |
| **Cloud & Local Backups** | Google Drive backup **without** user E2E passphrase; categories/reminders trapped | Client-side **AES-256-GCM E2E encryption** (Argon2id/PBKDF2 + recovery key) to **both** Local SAF files and Google Drive `appDataFolder`, plus SMS Backup & Restore XML import & portable metadata | Full E2E zero-knowledge encryption + works completely without Google accounts | Flavor transport split implemented (`:feature:backup`) | Phase 6 |
| **Verifiable Offline Edition** | Single Play Store APK with `INTERNET` permission | Dedicated **`offline` build flavor** with **zero `INTERNET` permission** in merged manifest and zero HTTP client code | Cryptographically & OS-sandbox verifiable air-gapped SMS app | **Implemented & Tested** (`offline` flavor) | Phase 1/2 |
| **App Lock & Private Conversations** | Finance lock only | App-wide biometric/PIN lock + separate Finance lock + separate Private Conversations vault + `FLAG_SECURE` | Granular three-tier local privacy locks without risking DB master key invalidation | Key policy implemented (`:core:security`) | Phase 6 |

---

## 2. Core Platform Infrastructure Matrix

| Platform Component | Module(s) | Current Status | Notes |
|---|---|---|---|
| Centralized Branding & SDK (`android-35`, `minSdk 26`) | `gradle.properties`, `libs.versions.toml`, `build-logic` | **Tested** | Single-source `appName=MySMSApp`, `applicationId=com.mysmsapp.privatesms`. |
| SQLCipher Encrypted Room Database | `:core:database`, `:core:security` | **Tested** | `net.zetetic:sqlcipher-android` 4.9.0 + Keystore AES-256-GCM (`userAuthenticationRequired = false`). |
| Privacy-Safe Redacting Logger | `:core:logging` | **Tested** | Scrubs OTPs, phone numbers, amounts, and emails; R8 strips debug logs in release. |
| Material 3 Adaptive Theme (Light/Dark/AMOLED/Dynamic) | `:core:designsystem` | **Implemented** | Compose Material 3 theme ready for Phase 3+ screens. |
| Static Network & Manifest Isolation Checks | Root `build.gradle.kts`, `:app` tests | **Tested** | `verifyNetworkIsolation` + `verifyOfflineManifestNoInternet` pass on CI. |
