# Database Schema & Data Model (`docs/DATABASE_SCHEMA.md`)

## 1. Source-of-Truth & Encryption Boundary

1. **System SMS/MMS Store (Source of Truth for Standard Messages)**:
   - Android's `Telephony.Sms` / `Telephony.Mms` / `Telephony.MmsSms` `ContentProvider` remains the canonical store for standard SMS and MMS messages so switching default SMS apps never strands or loses messages (`SPEC.md` Section 4.1 & Section 6).
2. **App-Managed Encrypted Database (`privatesms_encrypted.db` in `:core:database`)**:
   - Powered by **Room 2.7.1 + SQLCipher (`net.zetetic:sqlcipher-android` 4.9.0)** encrypted with a 256-bit `SecureRandom` key wrapped by Android Keystore AES-256-GCM (`userAuthenticationRequired = false`).
   - Stores derived metadata, classification results, user rules, smart cards (OTPs, reminders, financial transactions, offers), scheduled messages, search history, and private vault records.
3. **Plaintext Message Body Minimisation Audit (`SPEC.md` Section 6)**:
   - Standard `message_meta` rows reference Telephony provider URIs (`provider_message_id`, `provider_type`) + SHA-256 content fingerprint **without** duplicating raw message bodies.
   - Plaintext message text exists inside the **SQLCipher-encrypted** database in **only two explicitly justified tables**:
     1. `message_fts` (Room `@Fts4` index): Required for sub-50ms offline full-text search across 100k messages (`SPEC.md` Section 4.10); cleared/rebuilt on user request and excluded for locked Private Conversations.
     2. `private_messages` (Phase 6 Private Conversations vault): Required when a user moves a thread into the hidden Private Vault removed from the public system Telephony store (`SPEC.md` Section 4.15).
4. **Migration Safety Invariant**:
   - `exportSchema = true` exports versioned JSON schemas into `core/database/schemas/`.
   - `fallbackToDestructiveMigration` is **strictly forbidden** (`DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION = false`). Every schema version bump in Phases 2–8 requires an explicit `Migration(n, n+1)` verified by `MigrationTestHelper`.

---

## 2. Bootstrap Status vs Target Phase 2–6 Schema
- **Currently Implemented in Bootstrap (`version = 1`)**: `app_metadata` (`AppMetadataEntity`, `AppMetadataDao`) verifying end-to-end Room + KSP + SQLCipher wiring.
- **Designed Schema for Phases 2–6 (`version = 2+`)**: All 25 domain entities specified in `SPEC.md` Section 6 are defined below with primary keys, foreign keys, indexes, timestamps (`created_at_epoch_millis`, `updated_at_epoch_millis`), validation constraints, and retention policies.

---

## 3. Entity-Relationship Diagram (Mermaid)

```mermaid
erDiagram
    SENDER ||--o{ CONVERSATION : "primary_sender"
    CONTACT_REF ||--o{ SENDER : "resolves_to"
    FOLDER ||--o{ CONVERSATION : "organises"
    CONVERSATION ||--o{ MESSAGE_META : "contains"
    MESSAGE_META ||--o{ ATTACHMENT_META : "has"
    CATEGORY ||--o{ CLASSIFICATION_RESULT : "assigns"
    MESSAGE_META ||--|| CLASSIFICATION_RESULT : "classified_as"
    MESSAGE_META ||--o{ MESSAGE_LABEL : "tagged_with"
    LABEL ||--o{ MESSAGE_LABEL : "defines"
    MESSAGE_META ||--o{ USER_CORRECTION : "corrected_by"
    SENDER ||--o{ SENDER_RULE : "governed_by"
    CONVERSATION ||--o| FAVORITE : "pinned_or_starred"
    SENDER ||--o| BLOCKED_SENDER : "blocked_by"
    MESSAGE_META ||--o| SPAM_RECORD : "flagged_in"
    MESSAGE_META ||--o| OTP_RECORD : "extracts_otp"
    MESSAGE_META ||--o{ REMINDER : "triggers"
    REMINDER ||--o{ REMINDER_SCHEDULE : "fires_at"
    FINANCIAL_ACCOUNT_REF ||--o{ FINANCIAL_TRANSACTION : "records"
    MESSAGE_META ||--o| FINANCIAL_TRANSACTION : "extracts_txn"
    MESSAGE_META ||--o| OFFER : "extracts_offer"
    CONVERSATION ||--o{ SCHEDULED_MESSAGE : "queues"
```

---

## 4. Entity Specifications (All 25 Section 6 Entities + Bootstrap Metadata)

Every table includes `created_at_epoch_millis INTEGER NOT NULL` and `updated_at_epoch_millis INTEGER NOT NULL`.

| # | Table (`Entity`) | Primary Key | Key Columns & Foreign Keys | Indexes | Validation & Retention Policy |
|---|---|---|---|---|---|
| 0 | `app_metadata` (`AppMetadataEntity`) *(Implemented)* | `metadata_key TEXT` | `metadata_value TEXT` | `idx_app_metadata_updated` | Non-sensitive schema/sync watermarks; retained until app reset. |
| 1 | `conversations` (`Conversation`) | `conversation_id INTEGER` | `system_thread_id INTEGER`, `primary_sender_id FK`, `folder_id FK?`, `default_sub_id INTEGER?`, `is_pinned`, `is_archived`, `is_muted`, `is_private`, `deleted_at_epoch_millis?` | `UNIQUE(system_thread_id)`, `idx_conv_archived_pinned`, `idx_conv_deleted` | Recycle Bin rows (`deleted_at != null`) purged after 30 days; starred threads exempt from auto-cleanup. |
| 2 | `senders` (`Sender`) | `sender_id INTEGER` | `normalized_address TEXT`, `trai_prefix TEXT?`, `trai_principal TEXT?`, `trai_suffix CHAR(1)?`, `contact_ref_id FK?`, `is_favorite` | `UNIQUE(normalized_address)`, `idx_sender_trai_principal` | Non-empty normalized E.164 or alphanumeric sender ID; retained while referenced. |
| 3 | `contact_refs` (`ContactRef`) | `contact_ref_id INTEGER` | `system_lookup_key TEXT`, `display_name TEXT`, `photo_uri TEXT?` | `UNIQUE(system_lookup_key)` | Cached only when `READ_CONTACTS` granted; wiped immediately if permission revoked or user clears cache. |
| 4 | `message_meta` (`MessageMeta`) | `message_id INTEGER` | `provider_type TEXT` (`SMS`/`MMS`/`PRIVATE`), `provider_id INTEGER?`, `conversation_id FK`, `sender_id FK`, `sub_id INTEGER?`, `timestamp_millis`, `delivery_state TEXT`, `is_read`, `is_starred`, `dedup_hash BLOB`, `deleted_at_epoch_millis?` | `UNIQUE(provider_type, provider_id)`, `idx_msg_conv_time`, `idx_msg_dedup_hash`, `idx_msg_starred` | `delivery_state` = `DELIVERED` only upon carrier delivery report; Recycle Bin 30-day retention; starred never auto-deleted. |
| 5 | `attachment_meta` (`AttachmentMeta`) | `attachment_id INTEGER` | `message_id FK` (`ON DELETE CASCADE`), `provider_part_id INTEGER?`, `mime_type TEXT`, `byte_size INTEGER`, `transfer_state TEXT` | `idx_att_message` | Validates MIME type & carrier size cap; temp staging files deleted immediately after provider write. |
| 6 | `categories` (`Category`) | `category_code TEXT` | `PERSONAL`, `TRANSACTIONS`, `PROMOTIONS`, `SPAM`, `GENERAL`, `sort_order INTEGER` | PK | Seeded immutable enum lookup table. |
| 7 | `labels` (`Label`) | `label_code TEXT` | `Banking`, `Financial Transaction`, `OTP`, `Bill`, `Travel`, `Shopping`, `Delivery`, `Appointment`, `Government`, `Education`, `Healthcare`, `Utility`, `Telecom`, `Insurance`, `Loan`, `Marketing`, `Offer` | PK | Seeded multi-valued label taxonomy (`SPEC.md` Section 4.3). |
| 8 | `message_labels` (`MessageLabel`) | `(message_id, label_code)` | `message_id FK` (`CASCADE`), `label_code FK`, `confidence REAL` | `idx_msg_label_code` | `confidence` in `0.0..1.0`; cascades with `message_meta`. |
| 9 | `classification_results` (`ClassificationResult`) | `message_id FK` | `category_code FK`, `confidence REAL`, `winning_layer TEXT`, `rule_id TEXT`, `rule_pack_version INTEGER` | `idx_cls_category` | Below confidence threshold maps to `GENERAL`, **never** `SPAM`. |
| 10 | `user_corrections` (`UserCorrection`) | `correction_id INTEGER` | `message_id FK`, `previous_category TEXT`, `new_category TEXT`, `apply_to_sender INTEGER` | `idx_corr_message` | Retained until deleted by user; exported in E2E backups. |
| 11 | `sender_rules` (`SenderRule`) | `rule_id TEXT` (UUID) | `match_type TEXT` (`EXACT_SENDER`, `TRAI_PRINCIPAL`, `KEYWORD`), `pattern TEXT`, `target_category FK`, `target_folder_id FK?`, `priority INTEGER` | `idx_rule_priority`, `idx_rule_pattern` | User rules always take Pipeline Layer 1 precedence; user-editable/deletable. |
| 12 | `folders` (`Folder`) | `folder_id TEXT` (UUID) | `display_name TEXT`, `icon_key TEXT`, `show_chip INTEGER` | `UNIQUE(display_name)` | Custom user folders; deleting a folder unassigns threads without deleting messages. |
| 13 | `favorites` (`Favorite`) | `favorite_id INTEGER` | `target_type TEXT` (`CONVERSATION`/`SENDER`/`MESSAGE`), `target_ref_id INTEGER` | `UNIQUE(target_type, target_ref_id)` | Exempts target messages from OTP/Promotions/Blocked auto-cleanup. |
| 14 | `blocked_senders` (`BlockedSender`) | `block_id TEXT` (UUID) | `block_type TEXT` (`NUMBER`, `HEADER`, `KEYWORD`, `PREFIX`), `pattern TEXT` | `UNIQUE(block_type, pattern)` | Segregates incoming messages silently; never auto-deletes unless cleanup rule enabled. |
| 15 | `spam_records` (`SpamRecord`) | `message_id FK` | `scam_flags_mask INTEGER`, `reason_codes_json TEXT`, `user_verdict TEXT?` (`SPAM`/`NOT_SPAM`) | `idx_spam_verdict` | Optional cleanup after off / 7d / 30d / 365d (starred exempt). |
| 16 | `otp_records` (`OtpRecord`) | `message_id FK` | `otp_ciphertext BLOB` (or masked after expiry), `service_name TEXT`, `expires_at_epoch_millis`, `copied_at_epoch_millis?` | `idx_otp_expires` | Redacted as `••••••` in unencrypted exports; optional auto-delete off / 1 / 3 / 7 / 30 days (starred exempt). |
| 17 | `reminders` (`Reminder`) | `reminder_id TEXT` (UUID) | `source_message_id FK?`, `reminder_type TEXT`, `title TEXT`, `provider_name TEXT?`, `event_epoch_millis`, `amount_paise INTEGER?`, `reference_code TEXT?`, `status TEXT` (`SUGGESTED`/`ACTIVE`/`COMPLETED`/`DISMISSED`), `recurrence_rule TEXT?` | `idx_rem_status_time`, `idx_rem_source_msg` | Uncertain extractions stay `SUGGESTED` until user confirms; retained in reminder history until user deletes. |
| 18 | `reminder_schedules` (`ReminderSchedule`) | `schedule_id TEXT` (UUID) | `reminder_id FK` (`CASCADE`), `trigger_epoch_millis`, `exact_alarm_granted INTEGER`, `fired_at_epoch_millis?`, `snoozed_until_millis?` | `idx_rem_sched_trigger` | Reconciled on `BOOT_COMPLETED`, `TIME_SET`, and `TIMEZONE_CHANGED`. |
| 19 | `financial_account_refs` (`FinancialAccountRef`) | `account_id TEXT` (UUID) | `institution_name TEXT`, `account_kind TEXT` (`BANK`/`CARD`/`WALLET`/`UPI`), `last4_digits TEXT?`, `last_reported_balance_paise INTEGER?`, `balance_sms_epoch_millis?`, `is_hidden INTEGER` | `UNIQUE(institution_name, account_kind, last4_digits)` | **Strict rule**: `last4_digits` max length = 4 (`CHECK(length(last4_digits) <= 4)`); full card/account numbers NEVER stored. |
| 20 | `financial_transactions` (`FinancialTransaction`) | `txn_id TEXT` (UUID) | `source_message_id FK`, `account_id FK`, `txn_type TEXT` (`UPI`/`IMPS`/`NEFT`/`RTGS`/`CARD`/`ATM`/`NACH`/`WALLET`), `direction TEXT` (`CREDIT`/`DEBIT`), `status TEXT` (`SUCCESS`/`FAILED`/`PENDING`/`REFUND`), `amount_paise INTEGER`, `currency TEXT`, `merchant_or_payee TEXT?`, `upi_or_bank_ref TEXT?`, `dedup_signature TEXT`, `confidence REAL`, `user_overridden INTEGER` | `UNIQUE(dedup_signature)`, `idx_txn_account_time`, `idx_txn_status` | Failed/declined/pending excluded from spend totals; deduplicates bank + UPI twin alerts. |
| 21 | `offers` (`Offer`) | `offer_id TEXT` (UUID) | `source_message_id FK` (`CASCADE`), `merchant_name TEXT`, `coupon_code TEXT?`, `discount_summary TEXT`, `expires_at_epoch_millis?` | `idx_offer_expires` | Auto-hidden in UI once expired; cascades when promotional SMS is cleaned up. |
| 22 | `scheduled_messages` (`ScheduledMessage`) | `schedule_uuid TEXT` (UUID) | `conversation_id FK`, `recipient_addresses_json TEXT`, `body_text TEXT`, `sub_id INTEGER?`, `scheduled_for_epoch_millis`, `state TEXT` (`SCHEDULED`/`SENDING`/`SENT`/`FAILED`/`NEEDS_ATTENTION`), `attempt_count INTEGER` | `idx_sched_state_time` | **Idempotency rule**: state transitions to `SENDING` on disk **before** calling `SmsManager`; stuck `SENDING` after reboot transitions to `NEEDS_ATTENTION` so a message is **never sent twice**. |
| 23 | `backup_records` (`BackupRecord`) | `backup_id TEXT` (UUID) | `destination TEXT` (`LOCAL_SAF`/`GOOGLE_DRIVE`), `archive_uri_or_file_id TEXT`, `byte_size INTEGER`, `sha256_checksum TEXT`, `kdf_algorithm TEXT`, `verified INTEGER`, `status TEXT` | `idx_backup_created` | Stores verification audit trail; never stores backup passphrase or recovery key. |
| 24 | `search_history` (`SearchHistory`) | `query_hash TEXT` | `query_text TEXT`, `last_used_epoch_millis` | `idx_search_last_used` | Stored only inside encrypted SQLCipher DB when enabled; user can clear or disable completely; never written to logs. |
| 25 | `user_settings` (`UserSetting`) | `setting_key TEXT` | `setting_value_json TEXT`, `sensitivity_tier TEXT` | PK | Complements Proto DataStore for transactional settings included in E2E backups. |
