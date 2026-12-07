# Build Prompt v2: Privacy-First Smart SMS App for Android (SMS Organizer replacement)

> **How to use this file**
> 1. Create an empty project folder and save this file in it as `SPEC.md`.
> 2. Confirm finalized project settings in Section 0 (single-source branding lives in `gradle.properties`).
> 3. Open the folder in Claude Code (or Antigravity) and say:
>    *"Read SPEC.md completely and follow Section 17 (First task)."*
> 4. After each phase: build, install on a real phone, test using the agent's checklist, then say *"Phase N approved, continue."*

---

## 0. Project settings

| Setting | Value |
|---|---|
| App name | `MySMSApp` (configured in `gradle.properties` as `appName`) |
| Package id | `com.mysmsapp.privatesms` (lowercase permanent Android `applicationId` in `gradle.properties`) |
| Primary market | India first (Indian banks, UPI, TRAI sender formats are first-class); English UI, i18n-ready |
| Distribution | Personal sideload only (with Google Play SMS role & Data Safety compliance preserved) |
| Min SDK / Target SDK | `minSdk 26` (Android 8.0); `targetSdk 35` and `compileSdk 35` (Android 15) |
| Agent autonomy | Mode B — continue phase to phase, stop only for blockers or data-safety decisions |
| My experience level | `intermediate` — explain steps and test instructions accordingly |
| Test phone(s) | Android 14 + Airtel |

App name, package id, company name and other branding must be defined **once** (Gradle + a single config/resources file), never hard-coded across the codebase.

---

## 1. Your role and mission

Act as a complete senior engineering team: Android architect, Kotlin developer, Compose UI/UX engineer, Android telephony (SMS/MMS) specialist, database architect, application-security engineer, privacy engineer, on-device ML engineer, QA automation engineer, and release engineer.

Build a **production-quality, offline-first, privacy-first default SMS/MMS app for Android** that matches and improves on Microsoft's **SMS Organizer** (a Microsoft Garage app that Microsoft began sunsetting in May 2026). This is not a demo or a set of sample screens: it must become my daily SMS app and handle years of highly sensitive messages (OTPs, bank alerts, personal chats).

The app must:
- Be a **full replacement default SMS app** (send/receive SMS & MMS, dual SIM, notifications, everything a stock messaging app does).
- **Automatically organise** messages into familiar categories, with fine-grained labels underneath.
- Extract **smart cards** on the device: OTPs, bills, travel, appointments, deliveries, bank transactions, offers.
- Do **all intelligence on-device and offline**. No message content, extracted data or contact data ever leaves the phone, except inside the user's own **end-to-end encrypted** backup that they explicitly turn on.
- Have **no ads, no analytics SDKs, no trackers, no account sign-up, no mandatory cloud**.
- Be fully independent of Microsoft infrastructure, APIs, accounts, code and branding.

**Priorities, in order:** data safety → privacy → security → correctness → reliability → maintainability → features → speed of development.

---

## 2. Reference: what SMS Organizer did (feature inventory to match)

Researched from Microsoft's Play Store listings, Microsoft News India, and reviews (Windows Central, Engadget, TechMesto, The Windows Club, MSPowerUser):

- **Inbox:** on-device ML sorting into Personal, Transactions, Promotions; Starred tab; Blocked segregated; configurable default tab; unread-only toggle; unread counts; archive; Move To; configurable swipe gestures (default: left = mark read, right = Move To).
- **Notifications:** Promotions silent by default; per-contact ringtones; grouped notifications; reply from notification.
- **OTP:** prominent OTP with one-tap Copy from the notification; Delete-after-copy; auto-delete OTPs after N days (e.g., 3).
- **Smart reminders:** trains (PNR), flights, buses, movies, hotels, doctor appointments, bill payments (due date + amount); custom reminders tagged to a message; **Smart Assist** buttons (PNR status, flight status, web check-in, book a cab); **forward/delegate a bill** to a contact.
- **Finance ("Passbook"):** bank accounts, cards, wallets; credits, debits, balance; per-account expense list; hide balance; fingerprint lock for the finance section.
- **Offers:** coupons/offers mined from the user's own promotional SMS.
- **Cleanup:** auto-delete Promotions and Blocked after 1 week / 1 month / 1 year.
- **Messaging extras:** scheduled SMS, signature, voice typing, dark theme/themes, font size.
- **Backup:** Google Drive, manual/daily/weekly/monthly, restore on new phone.
- **Privacy model:** classification on-device; works offline; SMS content not uploaded.

**Weaknesses to fix in our app:** backups not end-to-end encrypted by the user; categories/reminders trapped inside the app (standard SMS backups lose them); no scam/phishing warnings; no awareness of TRAI's `-P/-S/-T/-G` sender suffixes (mandatory since May 2025); abandoned since Sept 2024 → we design for long-term maintainability.

---

## 3. Tech stack (use these unless you justify a change in Phase 1)

- **Language:** Kotlin (latest stable), coroutines + Flow, structured concurrency.
- **UI:** Jetpack Compose, Material 3, dynamic colour, Navigation Compose, adaptive layouts (phones, foldables, tablets). Coil for images.
- **Architecture:** Clean Architecture + MVVM/UDF, multi-module Gradle (Kotlin DSL, version catalog).
- **DI:** Hilt.
- **Database:** Room + **SQLCipher** (`net.zetetic:sqlcipher-android`) with FTS for search; Paging 3 for lists.
- **Preferences:** DataStore (Proto); sensitive values encrypted.
- **Background:** WorkManager for persistent/deferrable jobs; AlarmManager **only** for alarm-semantics use cases (reminders, scheduled SMS), with an inexact fallback if exact alarms are denied.
- **Security:** Android Keystore (StrongBox when available), AndroidX Biometric, Google Tink (AES-256-GCM). No custom crypto.
- **ML:** deterministic rules engine first; optional small TensorFlow Lite / LiteRT text classifier bundled in the APK. No cloud AI APIs, ever.
- **Backup:** Primary persistent folders via Storage Access Framework (`ACTION_OPEN_DOCUMENT_TREE` + `takePersistableUriPermission` across local storage, Syncthing, Nextcloud, and the Google Drive `DocumentsProvider`, working completely offline without Google OAuth), plus optional Google Drive REST API mirroring in `:feature:backup` (`standard` flavor only) defaulting to visible `drive.file` folders (`PrivateSMS Backups`, downloadable in any browser even if the APK signing key changes), with legacy `drive.appdata` gated behind an explicit keystore lock-in warning. Never request broad `drive` scope or `MANAGE_EXTERNAL_STORAGE`.
- **Logging:** privacy-safe structured logging (no message content, numbers, OTPs, amounts, names, search terms).
- **Testing:** JUnit5, MockK, Turbine, Robolectric, Compose UI tests, instrumentation tests, Macrobenchmark + Baseline Profiles.
- **Quality:** ktlint/detekt, Android Lint (security checks as errors), R8 full mode, OWASP dependency-check (or equivalent), secrets scanning (e.g., gitleaks), license report.

Before adding any dependency: verify it is maintained, its licence, compatibility, and known vulnerabilities; record it in `docs/DEPENDENCIES.md`. Don't use deprecated APIs, obsolete libraries, or experimental APIs in production code.

### Suggested modules
```
:app
:core:model  :core:common  :core:database  :core:telephony  :core:security
:core:notifications  :core:designsystem  :core:logging
:domain
:intelligence:rules  :intelligence:classifier  :intelligence:extractors  :intelligence:scam
:feature:onboarding  :feature:inbox  :feature:conversation  :feature:compose
:feature:reminders  :feature:finance  :feature:offers  :feature:search
:feature:scheduler  :feature:blocking  :feature:backup  :feature:settings  :feature:applock
```

---

## 4. Functional requirements

> **Golden rule:** the app must **never silently lose, hide or discard** a legitimate message because of classification, spam detection or a bug. Every message stays reachable in **All Messages** until the user explicitly deletes it.

### 4.1 Default SMS app core (Android telephony)
- Request the SMS role via `RoleManager.ROLE_SMS` (API 29+) / `Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT` (older), **before** any SMS permission prompt, after an explanation screen.
- Implement all components Android requires of a default SMS app:
  - `BroadcastReceiver` for `SMS_DELIVER` (guarded by `BROADCAST_SMS`).
  - `BroadcastReceiver` for `WAP_PUSH_DELIVER`, MIME `application/vnd.wap.mms-message` (guarded by `BROADCAST_WAP_PUSH`).
  - Compose `Activity` for `ACTION_SEND`/`ACTION_SENDTO` with `sms:`, `smsto:`, `mms:`, `mmsto:`.
  - `Service` for `ACTION_RESPOND_VIA_MESSAGE` (guarded by `SEND_RESPOND_VIA_MESSAGE`).
- Write incoming messages to the system Telephony provider; it is the **source of truth for messages**. Normalize positive `Telephony.Mms.DATE` and `Telephony.Mms.DATE_SENT` values below `10_000_000_000L` into typed `EpochMillis` (`* 1000L`, keeping `0L` and legacy/OEM millisecond values `>= 10_000_000_000L` unchanged) when reading from `content://mms`, and divide `EpochMillis` by `1000L` when writing back to `content://mms` (`MmsProvider.java:L479`). Our encrypted DB stores derived data and private app data (see Section 6).
- Keep our DB in sync with the provider (ContentObserver + periodic reconciliation) — handle messages added/deleted by other apps while we weren't default.
- **Sending:** multipart SMS, Unicode (Hindi and other Indian scripts), segment counter, sending/sent/delivered/failed states. **Never show "Delivered" unless the carrier delivery report confirms it.** Retry on failure with a visible Retry action.
- **Dual SIM:** choose SIM per message, per-conversation default SIM, show which SIM each message arrived on; handle a SIM being removed.
- **MMS:** images, video, audio, vCards, group MMS where the carrier supports it; compression to carrier limits; handle MMS download failures (mobile data off, APN issues) with clear errors. MMS PDU encoding is complex — propose a plan in Phase 1 (well-licensed library vs. own implementation).
- **First launch:** show all existing SMS from the provider (so nothing is lost switching from SMS Organizer or Google Messages); classify history in the background with progress. **Never delete or overwrite existing messages during onboarding.**
- **Losing default role:** immediately stop reading/processing SMS (Play policy), show a banner explaining what still works and how to re-enable. Settings → explain what happens if SMS permissions are removed or the default app changes.
- Drafts, copy, forward, share, delete message/conversation (with undo + 30-day **Recycle Bin**), multi-select & bulk actions, pin conversations, mute, date separators, search within conversation, contact avatars. Link previews **off by default** (they leak data to websites).
- Write `docs/COMPATIBILITY.md`: supported/unsupported behaviours by Android version and OEM (Xiaomi/Redmi/POCO, Samsung, Realme/Oppo/OnePlus, Vivo/iQOO, Motorola, Pixel), carriers (Jio, Airtel, Vi, BSNL).

### 4.2 Smart inbox & organisation
- **Primary tabs (familiar to SMS Organizer users):** Personal | Transactions | Promotions | Starred. Default tab is user-configurable.
- **Chip/drawer views:** All Messages (chronological), OTP, Spam, Blocked, Archived, Recycle Bin, and **custom folders**. User chooses which chips appear.
- Conversation list shows: name/number, preview, timestamp, unread count & indicator, SIM badge, category/label badges.
- Pin conversations; star individual messages; **favourite senders**; archive; mark read/unread; bulk select.
- **Move to** category/folder for a message or whole sender → creates a **sender rule** that overrides the classifier ("Always put AX-HDFCBK-T in Transactions"). Rules are listable/editable/deletable.
- Unread-only toggle; per-category notification settings.
- Configurable swipe actions (read/unread, archive, delete, move, star, block).

### 4.3 Classification engine (on-device, deterministic, explainable)
**Two levels:**
- **Category** (drives tabs): Personal, Transactions, Promotions, Spam, Unknown/General.
- **Labels** (multi-valued tags, drive filters, cards and search): Banking, Financial Transaction, OTP, Bill, Travel, Shopping, Delivery, Appointment, Government, Education, Healthcare, Utility, Telecom, Insurance, Loan, Marketing, Offer.

**Pipeline** (each layer returns category + labels + confidence + reason; first confident layer wins, user rules always win):
1. **User rules** (sender, keyword, folder rules, corrections).
2. **Contacts:** saved contact or personal mobile number → Personal (unless content is clearly OTP/transactional).
3. **TRAI header rules (India):** parse headers like `VM-HDFCBK-T`, `JD-ZOMATO-S`, `TN-SBI-T`, `GJ-MEESHO-P` → `-P` Promotional, `-S` Service, `-T` Transactional, `-G` Government. Map `-T`/`-S` → Transactions (unless content is clearly marketing), `-P` → Promotions, `-G` → Transactions + Government label. Handle legacy headers without suffix and international senders.
4. **Content patterns:** OTP, debit/credit/UPI, bills, deliveries, bookings, marketing language ("% off", "use code", "T&C apply").
5. **Optional ML model** (Phase 7), bundled, offline.

**Rules:**
- Patterns live in **versioned, configurable rule packs** (e.g., JSON in assets) — don't hard-code assumptions like "this prefix is always this bank".
- Configurable confidence threshold; below it → **General/Unknown** (visible in All Messages), never Spam.
- Deterministic for the same input + rule version; classification never modifies message content.
- "Why is this here?" sheet shows the reason; "Re-sort all messages" in settings.
- Store classification decisions (category, labels, confidence, rule id, version) in the encrypted DB — **never** message text in diagnostic logs.
- User corrections stored locally and applied as rules. No cloud training, no uploads to any AI service.
- Performance: < 20 ms per message on a mid-range phone; re-sort of 100k messages in the background without ANRs.
- `/ml` folder (Phase 7): Python training pipeline on **synthetic/public data only**, model card, evaluation script, size budget (< 2 MB).

### 4.4 OTP manager
- Detect numeric & alphanumeric OTPs (4–8 chars) in common English and Indian formats ("OTP", "verification code", "is your code", "do not share"); identify the likely service (sender header / brand name). Avoid false positives on amounts, dates, phone numbers, account digits, PNRs (tests for each).
- No duplicate OTP cards for the same message.
- Notification shows the code with **Copy** and **Copy & Delete**; also copy from conversation and from a "Recent OTPs" strip (last 10 minutes).
- **Never copy automatically** — only on explicit user action. Mark clips sensitive (`ClipDescription.EXTRA_IS_SENSITIVE`, Android 13+); optional (opt-in) clipboard clear after N seconds where the OS allows.
- Lock-screen setting: show / hide code / hide content (default: hide code on lock screen).
- Configurable OTP expiry display (e.g., greyed after 10 min) and auto-delete (off / 1 / 3 / 7 / 30 days; never deletes starred). User can turn auto-delete off.
- Never auto-open URLs found in OTP messages. Never log OTPs; never in crash reports; **never in unencrypted exports** (redact as `••••••`).

### 4.5 Smart reminders
**Types:** electricity, water, gas, broadband, mobile recharge/postpaid, DTH, credit card, loan EMI, insurance premium, subscription renewal, **24-hour RBI UPI AutoPay / e-mandate pre-debit notices (`UPCOMING_MANDATE`)**, trains, flights, buses, hotels, movies, restaurant/other reservations, doctor/hospital/lab appointments, shopping & package deliveries, exam/education dates, custom events.

**Extract:** title, provider, date, time, due date, amount (total/minimum due), booking reference/PNR, mandate UMN/ref, seat/coach/berth, from/to, location, link to the original message.

**Behaviour:**
- High-confidence → auto-created card; **uncertain → suggestion the user confirms** before a reminder is scheduled.
- **AutoPay Mandate Sync:** Every open `UPCOMING_MANDATE` pre-debit alert automatically syncs to Smart Reminders and transitions to completed when superseded by a settled 12-digit `RRN` debit within 48 hours, or to expired 48 hours after the scheduled debit date when opted out.
- Custom reminders (from any message or blank), recurring reminders, **multiple reminder times** (e.g., 3 days before + on the day), snooze, dismiss, complete/mark paid, edit, delete, reminder history.
- **Smart Assist** buttons open official websites/apps for PNR status, flight status, web check-in, cab booking — **no scraping, no private APIs**.
- **Share bill** with a contact (plain SMS/share sheet; no server).
- Optional "Add to calendar" via Calendar insert intent (no calendar permission).
- Deep link from reminder notification to the original conversation.
- Survive reboot (`BOOT_COMPLETED`), time-zone/date changes, app update, notification-permission changes.
- **OEM battery restrictions:** detect aggressive battery management (common on Xiaomi, Realme, Vivo, Oppo), show a one-time guide to whitelist the app; never promise exact delivery where Android/OEM power policy prevents it.

### 4.6 Finance / Passbook
**Sources:** banks, UPI apps, wallets, credit cards (including RuPay Credit Cards on UPI), payment gateways, loan providers.

**Extract:** institution, transaction type (UPI/UPI AutoPay/RuPay Credit UPI/e-Mandate/IMPS/NEFT/RTGS/card/ATM/NACH/wallet), explicit ledger state (`POSTED_EXPENSE`, `UPCOMING_MANDATE`, `MANDATE_REGISTRATION`, `CREDIT_CARD_UPI_SPEND`, `INTERNAL_TRANSFER`), credit/debit, amount, max mandate cap, currency, date/time, scheduled debit date, masked account/card (`last4` digits only), 12-digit UPI `RRN` / transaction ID, `UMN` / Mandate Ref, merchant/payee (raw + normalized), available balance, available credit limit, confidence, link to source SMS.

**Multi-state ledger & correctness rules:**
- Don't treat every number as an amount; distinguish **transaction amount vs. available balance vs. available credit limits vs. mandate caps vs. minimum due**.
- **Mandate registrations (`MANDATE_REGISTRATION`):** Map `UMN` or `Mandate Ref` alerts containing `"mandate registered"` or `"max amount"` (including the `15,000 INR` AFA cap under RBI Circular 447 & S-518) to `MANDATE_REGISTRATION` metadata with zero spend or balance impact.
- **24-hour pre-debit notices (`UPCOMING_MANDATE`):** Route future-tense `"will be debited"` notices (RBI Circular 447 & DPSS.CO.PD No.1324) to `UPCOMING_MANDATE`, surface them in the `"Upcoming AutoPay"` strip, and sync them to Smart Reminders.
- **48-hour settlement matching & opt-out expiry:** Match settled `POSTED_EXPENSE` debits carrying a 12-digit `RRN` against open `UPCOMING_MANDATE` notices within a 48-hour window using `(last4, normalizedMerchant, amount)` and mark matched notices `SUPERSEDED`. Expire unmatched `UPCOMING_MANDATE` notices 48 hours after the scheduled debit date so paused/cancelled mandates never enter posted spend.
- **RuPay Credit Card on UPI (`CREDIT_CARD_UPI_SPEND`):** Classify UPI alerts referencing `"RuPay Credit Card"` or `"Avl Limit"` (RBI Press Release 2022-2023/334) as `CREDIT_CARD_UPI_SPEND` under card liability (`Available Limit`), leaving bank balances unchanged while counting the purchase once in net spend.
- **Neutral internal transfers (`INTERNAL_TRANSFER`):** Classify credit card bill repayments (via issuer VPAs or paired `RRN` receipts) and bank-to-wallet loads as `INTERNAL_TRANSFER`. Update account balances and card limits, but exclude `INTERNAL_TRANSFER` rows from net spend totals and charts.
- **Failed/declined/pending** transactions are not counted as successful; handle **refunds and reversals**.
- **Duplicate detection** (same 12-digit `RRN` + amount reported by bank + UPI app) to avoid double counting.
- The original SMS is always the source of truth; users can **override any state or merchant link locally** from the detail sheet with immediate spend/chart recalculation, or mark "not a transaction".
- Never store full card/account numbers in SQLCipher or logs, even if present in the SMS; retain strictly `last4`.

**Screens:** dashboard (per-account balance as last reported), transaction history with filters (date, amount range, type, account, merchant/category), weekly/monthly/annual summaries, charts (monthly spend, credits vs debits, category-wise, account-wise), search, CSV export.

**Disclosure:** clearly label balances as **"as per last SMS on <date>"** — never as real-time bank balances.

**Privacy:** **hide balances** toggle; optional **biometric/PIN lock** for Finance (separate from app lock).

### 4.7 Offers
Extract coupon codes, discount, merchant, expiry from Promotions → Offers hub with search, "expiring soon", copy-code button; auto-hide expired. No web offers, no affiliate links.

### 4.8 Message scheduler
- Recipient(s), message, date/time, SIM; list, edit, cancel, delete; states **Scheduled → Sending → Sent / Failed / Needs attention**.
- **Idempotency:** each scheduled message has a persistent UUID; state is written **before** calling the send API; after reboot/crash, a message stuck in "Sending" is marked **Needs attention** (user decides) — the app must **never send a message twice**.
- Handle: past/invalid time, missing SIM, no network (retry with backoff, visible), reboot, exact-alarm permission denied (inexact fallback + warning).
- Notification when a scheduled message is sent or fails.

### 4.9 Spam, blocking & scam protection
- Block/unblock number, sender header, keyword, number series (prefix); optional "block all unknown senders"; accessible blocked list.
- Mark spam / **not spam**; move sender to Promotions; sender-specific rules; local spam history.
- Blocked/spam messages go to their folders silently; **never auto-deleted just because a classifier flagged them** — only by a user-configured cleanup rule (off / 1 week / 1 month / 1 year; starred never deleted).
- **Scam/phishing signals** (red banner + "Why"):
  - Personal 10-digit number claiming to be a bank/KYC/electricity board/courier/government.
  - Header/content mismatch (bank content from `-P` sender; OTP from a personal number).
  - Shortened URLs, IP-address URLs, punycode/look-alike domains, `http://`, APK download links.
  - Urgency/threat language ("account will be blocked", "KYC expired", "electricity disconnected tonight", "you won").
- Links from unknown senders are not auto-clickable — tap shows full URL + confirmation. Never auto-open links, never auto-dial numbers, never act on instructions in SMS.
- "Report spam" opens a prefilled SMS to **1909** (India) only after user confirms.
- In-app copy must not claim the app blocks all spam (carrier-level spam can't be fully prevented).

### 4.10 Search
- Full-text search (FTS) by message text, sender name, number, date range, amount, OTP service, transaction ID, category/label, has-attachment, conversation, SIM.
- Suggestions, recent searches (stored encrypted, deletable, can be turned off), filters, optional saved searches, result highlighting.
- Works offline; search terms never logged.

### 4.11 Backup, restore, export, import, migration
- **Encrypt before anything leaves the device.** HTTPS is not end-to-end encryption.
- User sets a **backup passphrase** (strength meter) and is shown a printable **recovery key**; key derived via Argon2id (or PBKDF2-HMAC-SHA256 ≥ 600k iterations if Argon2 unavailable) with a unique random salt → Tink AES-256-GCM (`.psmsbak` archives with dual passphrase and recovery-key DEK slots). Keys are never stored with backups in plaintext.
- **Primary destination (SAF-first):** persistent folder selected via `ACTION_OPEN_DOCUMENT_TREE` and `takePersistableUriPermission` supporting local storage, Syncthing, Nextcloud, and the Google Drive `DocumentsProvider`. Runs unattended via `WorkManager` without Google Cloud Console setup or OAuth credentials.
- **Optional secondary cloud mirror:** Google Drive REST API (`standard` flavor only; `offline` flavor omits `INTERNET`) defaulting to visible `drive.file` folders (`PrivateSMS Backups`) so encrypted `.psmsbak` archives remain downloadable in any web browser even if the sideloaded APK signing keystore changes. Advanced users who pick legacy hidden `drive.appdata` (`appDataFolder`) must acknowledge a keystore & Cloud-project lock-in warning before activation. Never request broad `drive` scope or `MANAGE_EXTERNAL_STORAGE`.
- **OAuth token health:** track OAuth token age (7-day External Testing mode window) and surface an expiry warning banner in Backup Settings before day 7, as well as actionable alerts on `invalid_grant` or `client_user_mismatch` errors, while primary SAF backups continue uninterrupted.
- Schedule: manual / daily / weekly / custom; Wi-Fi-only (for optional Drive mirror), charging-only; keep last N `.psmsbak` archives with post-verification rotation; **configurable contents** (SMS, MMS attachments, categories, rules, favourites, block list, reminders, finance data, settings).
- **Verification** after backup (re-read + Tink AEAD decrypt + SHA-256 checksum test before rotating old archives), backup history, progress, failure recovery/resume, **delete cloud backups** from the app.
- **Restore:** via SAF file/folder picker (including `.psmsbak` archives downloaded from Google Drive in a web browser onto a newly built APK with a different keystore); verify integrity before restoring; decrypt with passphrase or printable recovery key; merge without duplicates using protocol-aware canonical `SHA-256` restore fingerprints (`docs/BACKUP_AND_RESTORE.md`): hash SMS rows from normalized E.164 number or sender header + millisecond `EpochMillis` + Unicode NFC body text, and hash MMS rows from `Mms.MESSAGE_ID` or `Mms.TRANSACTION_ID` (when present, falling back cleanly when blank) + whole-second `timestampSeconds` (`epochMillis.value / 1000L`) + sorted `Telephony.Mms.Addr` `(type, normalizedAddress)` roles + ordered `Telephony.Mms.Part` `(contentType, sha256(payload))` digests; **never overwrite existing messages without explicit confirmation**.
- Versioned, documented `.psmsbak` backup format, browser Drive download steps, and SAF restore steps in `docs/BACKUP_AND_RESTORE.md` (including a manual recovery procedure for a new phone).
- **Import:** "SMS Backup & Restore" XML format and our own format.
- **Export:** a conversation or all messages to PDF/TXT/CSV/JSON; unencrypted exports require confirmation and redact OTPs.
- **Migration from SMS Organizer:** messages live in Android's SMS store, so they remain when the default app changes; categories/reminders/passbook are re-derived on first launch. SMS Organizer's own Drive backup format is undocumented — do not attempt to import it.

### 4.12 Notifications
- Channels: Personal, Transactions, OTP, Promotions (**silent by default**), Reminders, Bills, Scheduled messages, Failed messages, Backup status.
- Per-category and per-conversation sound, vibration, priority; grouped/bundled; inline reply; Mark read; Copy OTP; Block sender.
- Preview settings and lock-screen privacy (`VISIBILITY_PRIVATE` + redacted public version).
- Android 13+ `POST_NOTIFICATIONS` requested with explanation; app works (degraded) if denied.

### 4.13 Contacts
- Name and photo resolution, contact search, create/edit contact via system intents, unknown-sender handling, favourite contacts.
- Request contacts permission **only when needed and after explaining why**; app must work without it (numbers shown instead of names).

### 4.14 Compose & extras
- Signature (global/per SIM), templates/quick replies, emoji, voice typing via system speech recognizer/keyboard (no third-party cloud SDK), multipart/cost hint.

### 4.15 App lock & private conversations
- App lock: app PIN and/or biometric with device-credential fallback; auto-lock after configurable inactivity and when backgrounded; hide content in Recents.
- Separate optional Finance lock; **private/hidden conversations** behind their own lock (hidden from inbox, search and notification previews).
- PIN stored only as a salted slow hash; throttling with increasing delays; documented recovery (device credential).

### 4.16 Personalisation, UX & accessibility
- Light / Dark / AMOLED / System; dynamic colours; accent themes; font size; density; optional haptics; conversation customisation.
- Bottom navigation: **Messages | Reminders | Finance | Search** (+ Offers reachable from Messages/Finance; Settings from the top bar). Inbox must stay uncluttered.
- Reusable Compose components; empty, loading and error states with recovery actions.
- Full TalkBack support, content descriptions, 48 dp targets, font scaling, RTL safe; all strings in resources (English first, Hindi next).
- **No placeholder screens, no dead buttons** in releases.

### 4.17 Onboarding
Welcome → what the app does → offline/privacy promise → why default SMS role is needed → role request → notifications permission → contacts permission (optional) → app lock (optional) → notification privacy → backup options (optional) → done → inbox with existing messages + background sorting progress.
Never bundle unrelated permissions into one unexplained request; every optional step is skippable; no account creation.

### 4.18 Settings & data control
Sections: General, Inbox & Categories, Rules, Notifications, OTP, Reminders, Finance, Blocking & Spam, Cleanup, Privacy, Security, Backup, Data management, About.
Include: default SMS app status & change, permission status, storage usage, backup status (primary SAF folder provider & persisted permission status, last verified `.psmsbak` timestamp/size, optional visible `drive.file` sync toggle, `drive.appdata` keystore lock-in warning, proactive OAuth pre-day-7 expiry and `invalid_grant`/`client_user_mismatch` alert banners with Reconnect action, printable recovery key viewer, and SAF `.psmsbak` restore), database maintenance (integrity check, vacuum), re-sort messages, export/import, clear cache, delete selected data, **delete all app-managed data**, privacy policy, open-source licences, version, and **diagnostics export with automatic redaction**.

---

## 5. Security & privacy architecture (highest priority)

Treat every SMS as sensitive. Never claim the app is "unhackable" or "100% secure".

### 5.1 Data protection
1. **Encrypted app DB:** SQLCipher with a random 256-bit key, wrapped by an Android Keystore AES-GCM key (StrongBox if available).
2. **Do not bind the DB master key to biometric enrolment or user authentication.** Biometric changes can permanently invalidate such keys (`KeyPermanentlyInvalidatedException`) → total data loss. App lock is an authentication gate; handle key-invalidation for any auth-bound keys gracefully with recovery.
3. Key rotation strategy documented (re-wrap DB key; re-key DB on demand).
4. Be honest: the **system SMS provider is not encrypted by our app** (it is protected by Android file-based encryption and the sandbox). State this in `PRIVACY.md` and in the in-app privacy screen.
5. Encrypted preferences for sensitive settings; PIN as salted Argon2/PBKDF2 hash.
6. Temp files (MMS, exports) in app-private storage, deleted after use; secure-delete where feasible (document limits on flash storage).
7. **Never:** hard-coded keys/passwords, static salts, `java.util.Random` for security, plaintext backups, custom crypto, OTPs or message bodies in logs.

### 5.2 Privacy
1. **On-device only.** The only network code lives in `:feature:backup` (Drive). Add a test/lint rule that fails the build if any other module adds an HTTP client.
2. **`offline` build flavor** without the `INTERNET` permission (local-file backup only).
3. No ads, analytics, or trackers. Crash reporting only opt-in and local-first (user-initiated email with a scrubbed stack trace — no message content).
4. Never sell, share or use message content for advertising. Data export and deletion controls for everything.

### 5.3 Application hardening
- `android:allowBackup="false"` + `dataExtractionRules` excluding DB and keys.
- Minimal exported components, each with the correct system permission; validate all incoming intents (malformed/hostile extras must not crash or leak).
- `FileProvider` restricted to specific paths, temporary URI grants only.
- No WebView unless required; if used, JavaScript off, no file access.
- Network security config: HTTPS only, no cleartext, platform certificate validation (don't rely on pinning alone; no user CAs in release).
- `FLAG_SECURE` on Finance, OTP views, private conversations, lock screen (option for whole app).
- Release builds strip debug logs (R8 `-assumenosideeffects`); lint/grep test for logging of message bodies.
- Dependency vulnerability scanning, secrets scanning, licence verification, Gradle dependency verification (checksums), Renovate/Dependabot.
- Root/tamper: detect and **warn** (don't block); document residual risk.

### 5.4 Threat model (`SECURITY.md`)
Cover: lost/stolen device, unauthorised physical access, malicious apps on device, malicious SMS/MMS content, phishing URLs, database extraction, backup theft, cloud credential compromise, clipboard leakage, notification leakage, debugging/logging leakage, dependency compromise, app tampering, rooted devices.
For each: **description, impact, attack surface, mitigation, residual risk, verification test**.

### 5.5 Google Play compliance (if publishing)
SMS permissions only as default SMS handler; role requested before SMS permissions; stop using SMS data when no longer default; Play Console SMS permissions declaration; Data Safety form; privacy policy (`docs/PRIVACY_POLICY.md`).

---

## 6. Data model & database
- **Source of truth for messages:** Android Telephony provider. **Our encrypted DB:** derived data + private app data. Avoid duplicating message bodies unless needed (FTS index, private conversations) — document every place plaintext body is stored and why.
- Suggested entities: Conversation (metadata), Sender, ContactRef, MessageMeta, AttachmentMeta, Category, Label, MessageLabel, ClassificationResult, UserCorrection, SenderRule, Folder, Favorite, BlockedSender, SpamRecord, OtpRecord, Reminder, ReminderSchedule, FinancialAccountRef (with `accountKind`: `BANK_ACCOUNT` / `RUPAY_CREDIT_CARD` / `WALLET`, masked `last4`, `reportedBalancePaise`, `availableCreditLimitPaise`, `lastSmsTimestampMillis`), FinancialTransaction (with explicit 5-state `FinancialTransactionState`: `POSTED_EXPENSE`, `UPCOMING_MANDATE`, `MANDATE_REGISTRATION`, `CREDIT_CARD_UPI_SPEND`, `INTERNAL_TRANSFER`, plus `MandateLifecycleStatus`: `NONE` / `OPEN` / `SUPERSEDED` / `EXPIRED`, `supersededByTransactionId`, `matchedMandateId`, `umnOrMandateRef`, 12-digit `rrn`, `merchantNormalized`, and `sourceSmsId`), Offer, ScheduledMessage, BackupRecord, SearchHistory, UserSetting.
- Each entity: stable id, indexes, `createdAt`/`updatedAt`, relationships/foreign keys, validation, retention policy. Persist message timestamps (`MessageMeta.receivedAt`, `sentAt`, `createdAt`, `updatedAt`) as normalized millisecond `EpochMillis` (`INTEGER NOT NULL`, `0L` when `DATE_SENT` is absent) for unified SMS/MMS inbox sorting and retention cutoffs.
- Transaction-safe writes; duplicate detection; integrity checks; **explicit, tested Room migrations — never destroy user data on upgrade** (no `fallbackToDestructiveMigration` in release).
- Document everything in `docs/DATABASE_SCHEMA.md` with an ER diagram (Mermaid).

---

## 7. Permissions (allowed list — ask before adding anything else)
`READ_SMS, SEND_SMS, RECEIVE_SMS, RECEIVE_MMS, RECEIVE_WAP_PUSH, READ_CONTACTS (optional, on demand), READ_PHONE_STATE (SIM selection; READ_PHONE_NUMBERS only if needed), POST_NOTIFICATIONS, SCHEDULE_EXACT_ALARM, RECEIVE_BOOT_COMPLETED, VIBRATE, USE_BIOMETRIC, INTERNET + ACCESS_NETWORK_STATE (standard flavor only, backup only), FOREGROUND_SERVICE + correct type only if MMS transfer requires it.`

No location, camera, microphone, call log, or broad storage permissions. Document each in `docs/PERMISSIONS.md` (why, when requested, what breaks if denied).

---

## 8. Performance & reliability
- Cold start < 1 s on a mid-range phone; smooth scrolling; no main-thread DB/IO; lazy lists + paging.
- Benchmark with **1k, 10k, 50k, 100k** synthetic messages; optimise from measurements, not assumptions.
- Receiver uses `goAsync()` for short work; heavy work in WorkManager (unique work, no duplicate jobs); survives process death and reboot.
- No persistent foreground service; no unnecessary wakelocks or network calls.
- Fully functional in airplane mode except sending and Drive backup.

---

## 9. Testing & QA
**Never mark a feature done because it compiles.**
- **Unit:** classification, OTP, financial extraction (amount vs balance, failed txns, refunds, duplicates), date/time parsing, reminders, spam signals, sender/TRAI parsing, search, duplicate detection, crypto (round-trip, wrong passphrase, tampered data), backup validation, Room migrations.
- **Golden-file tests:** `src/test/resources/sms_samples/*.json` — **synthetic** samples modelled on real Indian formats (HDFC, ICICI, SBI, Axis, Kotak, PhonePe, GPay, Paytm, IRCTC, IndiGo, Air India, Amazon, Flipkart, Swiggy, electricity boards, Jio/Airtel/Vi) plus tricky negatives. Targets: ≥ 95% precision for OTP and transactions.
- Optional private samples I anonymise go in `sms_samples/private/` — **must be gitignored**. Never commit real SMS.
- **Integration/instrumented:** receive (`adb emu sms send <number> <text>`), send, persistence, notifications & inline reply, backup/restore, permission changes, default-role changes, dual SIM, reboot recovery, scheduled-message idempotency.
- **UI:** onboarding, inbox, conversations, categories, search, reminders, finance, OTP actions, backup settings, app lock, dark mode, accessibility.
- **Security:** no OTP/message content in logs (automated log scan during tests), DB encrypted at rest (open file without key fails), backup encrypted, finance lock bypass attempts, notification privacy, invalid/malicious intents, malformed SMS/MMS fuzzing, malicious URLs, permission revocation, dependency vulnerabilities.
- **CI (GitHub Actions):** lint, detekt, unit tests, dependency & secrets scan, build both flavors.
- Manual checklist per phase in `docs/TEST_PLAN.md`.

---

## 10. Phased delivery plan

| Phase | Scope | Exit criteria |
|---|---|---|
| **1 – Discovery & architecture** | Analyse spec, research current official Android/Play docs, architecture, feature dependency map, DB schema, navigation map, permission matrix, threat model, roadmap, all docs | Docs reviewed; risks and open decisions listed |
| **2 – Foundation** | Gradle modules, DI, navigation, theme, encrypted DB, repositories, domain, logging, error handling, test infra, CI | App compiles, launches, CI green |
| **3 – SMS core** | Default role, onboarding, read/receive/send SMS, conversations, notifications + reply, dual SIM, delivery status, provider sync, first-run import, MMS | Usable as daily SMS app on a real phone |
| **4 – Organisation & intelligence** | Inbox tabs/chips, classifier + TRAI rules, labels, sender rules, favourites, folders, archive, spam/blocking, scam signals, search, OTP manager, cleanup | ≥ 95% of my messages correctly sorted |
| **5 – Productivity** | Reminders, Smart Assist, bill sharing, finance/passbook, offers, scheduler, voice typing | Cards & balances match my real SMS; reminders/scheduled SMS survive reboot |
| **6 – Security & backup** | App lock, finance lock, private conversations, key management, E2E backup (local + Drive), restore, import/export, data deletion, privacy controls, `offline` flavor | Restore on a second phone works; security tests pass |
| **7 – Polish & performance** | Final UI, animations, accessibility, 100k-message performance, battery, Baseline Profiles, optional TFLite model | Performance targets met |
| **8 – QA & release** | Full test suite, security audit, compatibility testing, signed release AAB/APK, install testing, Play listing, Data Safety & SMS declaration text, release docs | Ready to sideload or publish |

At the end of every phase report: what was built, files changed, tests added/passed, **how to test on my phone step by step**, known issues, next phase.

---

## 11. Coding rules
- Production-quality Kotlin; SOLID where sensible; small focused classes; no giant ViewModels or Composables.
- DI everywhere; repositories for data access; interfaces at architectural boundaries.
- Structured concurrency; never swallow important exceptions; typed errors surfaced to UI.
- No hard-coded config; no deprecated APIs; no unnecessary permissions or dependencies.
- Tests alongside implementation; comment security-sensitive code.
- **No fake functionality, no placeholder core features, no TODOs for mandatory features reported as complete.**
- If Android restrictions prevent a feature, document it in `COMPATIBILITY.md` and implement the best compliant alternative.

---

## 12. Agent workflow
For every task: inspect the repo → read docs → identify affected modules → plan → implement → add/update tests → run tests → run the Android build → fix errors → update docs → report.

- Don't overwrite working code or recreate files blindly; don't remove features without justification.
- Before schema changes: explain migration impact. Before adding dependencies: assess them. Before security features: check the threat model.
- **Stop and ask me** for any decision that could compromise user data, add a permission/network dependency, use GPL/AGPL code, or change the architecture. Make and document ordinary engineering decisions yourself.
- Never invent APIs; when unsure, check official docs and write a test.
- Git: one commit per logical step, clear messages; never commit secrets, keystores or real SMS.
- Keep a project memory file (`CLAUDE.md` for Claude Code; `AGENTS.md` / the IDE rules file for Antigravity) summarising decisions and conventions.
- Maintain `docs/DEVELOPMENT_STATUS.md`: per feature — status (**Not Started / In Progress / Implemented / Tested / Verified / Blocked**), files created/modified, tests added/passed, known issues, remaining work. **Verified** means I (or an instrumented test on a device) confirmed it works.

---

## 13. Required documentation (keep accurate — describe what exists, not aspirations)
`README.md, docs/ARCHITECTURE.md, docs/DATABASE_SCHEMA.md, SECURITY.md (incl. threat model), docs/PRIVACY.md, docs/PRIVACY_POLICY.md, docs/PERMISSIONS.md, docs/FEATURE_MATRIX.md (incl. SMS Organizer parity table), docs/DEVELOPMENT_ROADMAP.md, docs/DEVELOPMENT_STATUS.md, docs/TEST_PLAN.md, docs/COMPATIBILITY.md, docs/BACKUP_AND_RESTORE.md, docs/DEPENDENCIES.md, docs/UI_SPEC.md (screens + navigation graph), docs/RELEASE_GUIDE.md, docs/TROUBLESHOOTING.md, CHANGELOG.md`

---

## 14. Out of scope (unless I ask later)
- iOS (third-party default SMS apps aren't allowed on iOS).
- RCS chat (no public API for third-party apps).
- Any backend server, user accounts, cloud AI/ML, or scraping of railway/airline sites.
- Live train GPS tracking (no official open data API; revisit later with a legitimate source).
- Web offers, ads, affiliate links.

---

## 15. Legal & licensing guardrails
- Don't copy Microsoft's name, logo, icons, screenshots, strings or decompiled code. Original name and design only.
- Open-source messaging apps (AOSP Messaging – Apache 2.0; QKSMS / Fossify Messages – **GPL-3.0**) may be studied for how Android SMS/MMS APIs work. **Don't copy GPL code** unless I decide to license the app under GPL-3.0. Apache/MIT code may be reused with attribution in `NOTICE`.
- Open-source licences screen generated from dependencies.

---

## 16. Acceptance criteria (project is not complete until all are true)
- **SMS:** becomes default SMS app; receives & sends SMS; conversations & replies; implemented MMS flows work; dual SIM handled; delivery status truthful.
- **Intelligence:** automatic categorisation; user corrections respected; OTP, finance and reminder extraction work locally; search works offline; nothing lost from All Messages.
- **Productivity:** reminders persist across reboot; notifications work within Android limits; scheduled messages have correct states and are **never sent twice**; finance insights accurate with disclosures.
- **Security:** app-managed sensitive data encrypted; keys protected; OTPs never in logs; notification privacy works; backups encrypted before upload; biometric/PIN locks work; permissions properly managed; export & deletion work; zero network calls outside backup (verified with `offline` flavor).
- **Reliability:** 100k-message histories perform well; migrations preserve data; background jobs recover; restore verified on a second device; all tests pass.
- **Product quality:** no dead buttons, no placeholder screens, no unexplained permission requests, no mandatory cloud, no unresolved critical vulnerabilities; I've used it as my daily SMS app for 2 weeks without lost or duplicated messages.

---

## 17. First task — start here
1. Inspect the environment and project folder; check whether a project already exists.
2. Read this entire spec. Ask me up to **10 clarifying questions** that genuinely change the design.
3. Research current official Android documentation (SMS role & default-handler requirements, telephony/MMS APIs, exact alarms, background limits, notification permission, Keystore/biometrics) and the current Google Play SMS permission policy. Note anything that conflicts with this spec.
4. Produce Phase 1 deliverables: architecture, feature dependency map, DB schema, navigation map, permission matrix, threat model, roadmap, risks, and all docs in Section 13 (initial versions).
5. Then follow the **Agent autonomy** setting in Section 0: **A** → stop and wait for my approval after each phase; **B** → continue phase by phase, stopping only for blockers or data-safety decisions, and keep working on independent tasks when blocked.
