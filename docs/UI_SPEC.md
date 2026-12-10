# UI Specification & Navigation Graph (`docs/UI_SPEC.md`)

## 1. UX & Design System Principles (`SPEC.md` Section 4.16)
- **Theme Engine (`:core:designsystem`)**: Material 3 (`PrivateSmsTheme`) with **System**, **Light**, **Dark**, and **AMOLED** (pure `#000000` background/surface) modes, optional Android 12+ **Dynamic Colour**, configurable font scale, and Stitch privacy palette tokens:
  - **Surface Palette**: Warm ivory neutral surface (`#FAF9F5`) with subtle card containers (`#F4F3EF` / `#FFFFFF`) and hairline borders (`#BEC9C6`).
  - **Primary Brand Accent**: Deep privacy teal (`#005C55` / `#0F766E`) with soft mint fixed containers (`#9CF2E8`).
  - **Offboarding Caution Palette**: Warm amber (`#9B4500` on `#FFF3EC` / `#FFDBCA`) used exclusively for default-SMS role loss and pre-switch restoration guidance.
- **Accessibility**: Minimum `48dp × 48dp` interactive touch targets, complete TalkBack `contentDescription` / semantic merge trees, non-color-only badges, font scaling up to `200%` without clipped labels, RTL layout safety, and 100% string-resource externalisation (`English` baseline, `Hindi` i18n-ready).
- **Zero Clutter & Zero Dead Controls**: Bottom navigation exposes four primary hubs; **no placeholder screens and no dead buttons** may ship in any build (`SPEC.md` Section 4.16).
- **Currently Implemented Foundation Screens (Phases 1–6)**:
  - **`MainActivity` (`MmsArchitectureDashboardScreen`)**: Displays bootstrap branding/module metadata, active build flavor (`offline` vs `standard`), `RoleManager.ROLE_SMS` default handler status and request trigger, active dual-SIM slot/subscription list, live per-SIM carrier MMS limits (`maxMessageSizeBytes`, image bounds, group MMS support), and manual staged PDU cache sweep action.
  - **`OnboardingScreen` (`:feature:onboarding`) + `RestrictedSettingsUnlockGuide` (`:core:designsystem`)**: Guided Default SMS role onboarding state machine with OEM-aware Android 13–15 Restricted Settings unlock instructions.
  - **`SettingsScreen` & `VaultAndRecycleBinRoute` (`:feature:settings`)**: Default SMS role recovery card, Private Vault (`FLAG_SECURE`), 30-day Recycle Bin, and guided offboarding restoration screen.
  - **`ComposeSmsEntryActivity` (`:feature:compose`)**: Handles system `ACTION_SEND` / `ACTION_SENDTO` for `sms:`, `smsto:`, `mms:`, and `mmsto:` URIs required for Default SMS handler eligibility.

---

## 2. Information Architecture & Top-Level Chrome

- **Bottom Navigation Bar (4 destinations)**:
  1. **Messages** (`:feature:inbox`) — Primary tabs: `Personal` | `Transactions` | `Promotions` | `Starred` (default tab configurable) + Filter chips/drawer: `All Messages` (chronological safety net), `OTP`, `Spam`, `Blocked`, `Archived`, `Recycle Bin`, and user-created `Custom Folders` + optional `Recent OTPs` strip.
  2. **Reminders** (`:feature:reminders`) — Upcoming travel, bills, deliveries, appointments, suggested cards awaiting user confirmation, Smart Assist actions, and reminder history.
  3. **Finance** (`:feature:finance`) — Passbook dashboard (per-account balance clearly labelled *"as per last SMS on `<date>`"*, hide-balance toggle, optional Finance biometric/PIN gate), transaction ledger, filters, and monthly spend charts.
  4. **Search** (`:feature:search`) — Offline SQLCipher FTS search (`PROVIDER_BACKED` isolated) with category/date/amount/SIM/attachment filters and encrypted deletable recent queries.
- **Top App Bar Entry Points**:
  - **Offers** (`:feature:offers`) — Reachable from Messages Promotions header and Finance toolbar (coupon codes mined strictly from local promotional SMS).
  - **Settings** (`:feature:settings`) — Reachable from top-right action icon across primary tabs, hosting **Vault & Recycle Bin** (`VaultAndRecycleBinRoute`) and role recovery controls.
  - **Unread-only toggle** & **Multi-select contextual toolbar** on Inbox.

---

## 3. Navigation Graph (Mermaid)

```mermaid
graph TD
    LAUNCH["App Launch (MainActivity)"] --> APPLOCK{"App Lock Enabled?\n(:feature:applock)"}
    APPLOCK -- "Locked" --> LOCK_SCREEN["App Lock Gate (PIN / Biometric)"]
    LOCK_SCREEN -- "Authenticated" --> ROLE_CHECK
    APPLOCK -- "Unlocked / Disabled" --> ROLE_CHECK{"First Run / Onboarding?\n(:feature:onboarding)"}

    ROLE_CHECK -- "First Run" --> ONBOARD["Onboarding Flow\nExplanation -> RoleTrigger -> Restricted Settings Unlock -> FinalGrant -> Notifications"]
    ONBOARD --> INBOX

    ROLE_CHECK -- "Completed" --> INBOX["Bottom Nav 1: Messages\n(:feature:inbox)"]
    INBOX <--> REMINDERS["Bottom Nav 2: Reminders\n(:feature:reminders)"]
    INBOX <--> FINANCE_GATE{"Finance Lock?\n(:feature:finance)"}
    FINANCE_GATE --> FINANCE["Bottom Nav 3: Finance Passbook\n(:feature:finance)"]
    INBOX <--> SEARCH["Bottom Nav 4: Search\n(:feature:search)"]

    INBOX --> CONVERSATION["Conversation Thread\n(:feature:conversation)\nMessages, OTP Card, Scam Banner, Why-is-this-here Sheet"]
    INBOX --> COMPOSE["New Message / Share Target\n(:feature:compose)"]
    CONVERSATION --> SCHEDULER["Schedule Message Sheet/List\n(:feature:scheduler)"]
    CONVERSATION --> BLOCKING["Block / Report 1909 / Sender Rule\n(:feature:blocking)"]

    INBOX --> OFFERS["Offers Hub\n(:feature:offers)"]
    FINANCE --> OFFERS

    INBOX --> SETTINGS["Settings Hub\n(:feature:settings)\nRole Recovery, Rules, OTP, Cleanup, Privacy, Security, Diagnostics"]
    SETTINGS --> BACKUP["Backup, Restore & Export\n(:feature:backup)\nLocal SAF + Standard-only Drive E2E"]
    SETTINGS --> HUB["Vault & Recycle Bin Hub\n(settings/vault_recycle_bin)"]

    HUB -->|"Manage vault"| VAULT["Private Vault Screen\n(settings/private_vault) — Biometric/PIN + FLAG_SECURE"]
    HUB -->|"Review"| TRASH["Recycle Bin Screen\n(settings/recycle_bin) — 30-day retention"]
    HUB -->|"Restore or backup before switching"| OFFBOARD["Guided Offboarding Screen\n(settings/offboarding_restore)"]
    OFFBOARD -->|"Restore selected & switch SMS app"| PICKER["Android System Default SMS Picker\n(RoleManager.ROLE_SMS)"]
```

---

## 4. Screen Inventory & Required States

Every screen models explicit **Loading**, **Empty (with helpful explanation)**, **Populated**, and **Recoverable Error** states in its immutable `UiState`:

| Module | Route Coordinate | Primary Screens & Sheets | Security / Privacy UI Controls |
|---|---|---|---|
| `:feature:onboarding` | `onboarding` | Explanation, `RoleTrigger`, `RestrictedSettingsUnlockGuide`, `FinalGrant`, Notification permission explainer, Skippable Contacts/AppLock/Backup steps | Never bundles permissions; skippable optional steps; `>= 48dp` touch targets; zero `@SystemApi` usage. |
| `:feature:inbox` | `messages/inbox` | Tabbed Inbox, Chip Filter Bar, Recent OTPs Strip, Move-To / Sender-Rule Sheet, `DefaultSmsRoleBanner` | Banner appears immediately if app loses `ROLE_SMS`. |
| `:feature:conversation` | `messages/conversation` | Message Timeline, MMS Media Attachments, SIM Selector, Multipart Segment Counter, Scam Warning Banner + "Why", Unknown-Sender URL Confirmation Dialog, "Why is this here?" Classification Sheet | `FLAG_SECURE` when viewing Private Conversations or OTP strip; link previews off by default. |
| `:feature:compose` | `messages/compose` | Recipient Picker, SMS/MMS Composer, Attachment Compression Indicator, Quick Replies/Signature, System Voice Typing trigger | Handles `sms:`/`smsto:`/`mms:`/`mmsto:` external intents with strict URI validation. |
| `:feature:reminders` | `reminders` | Upcoming & Suggested Cards, Create/Edit Reminder, Multi-Alert Schedule, Smart Assist Official Links, Share Bill | OEM battery-restriction warning card with one-tap settings deep link. |
| `:feature:finance` | `finance` | Account Cards, Transaction History & Filters, Spend Charts, Edit/Override Transaction Sheet, CSV Export | Mandatory *"as per last SMS on `<date>`"* label, Hide Balances toggle, `FLAG_SECURE`, optional separate Biometric/PIN gate. |
| `:feature:offers` | `offers` | Active Coupons Grid, Expiring Soon Filter, One-Tap Copy Code | Zero web offers or external tracking links. |
| `:feature:search` | `search` | Instant FTS Results, Category/Date/Amount/SIM Filters, Encrypted Recent Searches | `VAULT_OWNED` and `TRASH_OWNED` strictly excluded; one-tap Clear Search History. |
| `:feature:scheduler` | `messages/scheduler` | Scheduled Queue (`Scheduled`, `Sending`, `Sent`, `Failed`, `Needs attention`) | Post-reboot `Needs attention` confirmation prevents duplicate sends. |
| `:feature:blocking` | `blocking` | Blocked Numbers/Headers/Keywords/Prefixes, Spam Folder, Confirm 1909 Report Dialog | Honest copy noting carrier-level messages may still arrive silently into Blocked. |
| `:feature:backup` | `backup` *(via Settings)* | Passphrase & Strength Meter, Printable Recovery Key Sheet, Local SAF / Drive Schedule, Restore & Merge Wizard, Export Dialog | `offline` flavor hides Google Drive UI cleanly rather than showing broken cloud buttons. |
| `:feature:settings` | `settings` & `settings/vault_recycle_bin` | Role Recovery, `Vault & Recycle Bin` Hub, `Private Vault` (`FLAG_SECURE`), `Recycle Bin` (30-day retention), `DefaultSmsOffboardingScreen`, Privacy & Diagnostics | Honest system SMS provider disclosure + zero-cleartext Vault/Trash assurance card + guided offboarding before switching SMS apps. |
| `:feature:applock` | `security/applock` | App-Wide PIN Setup (Argon2/PBKDF2 hash + backoff throttling) & Biometric Gate | `FLAG_SECURE` + blanked Recents thumbnail when backgrounded. |
