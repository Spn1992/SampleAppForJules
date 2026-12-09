# Database Schema & Data Model (`docs/DATABASE_SCHEMA.md`)

## 1. Source-of-Truth & Encryption Boundary

1. **System SMS/MMS Store (Source of Truth for Standard Messages)**:
   - Android's `Telephony.Sms` / `Telephony.Mms` / `Telephony.MmsSms` `ContentProvider` (`content://sms` and `content://mms`) remains the canonical store for standard SMS and MMS messages so switching default SMS apps never strands or loses messages (`SPEC.md` Section 4.1 & Section 6).
2. **App-Managed Encrypted Databases (`privatesms_encrypted.db` & `SmsAppDatabase` in `:core:database`)**:
   - Powered by **Room 2.7.1 + SQLCipher (`net.zetetic:sqlcipher-android` 4.17.0)** encrypted with a 256-bit `SecureRandom` key wrapped by Android Keystore AES-256-GCM (`userAuthenticationRequired = false` to prevent `KeyPermanentlyInvalidatedException` data loss).
   - Stored **strictly inside credential-encrypted storage** (`context.noBackupFilesDir/sqlcipher_master_key.enc` and `context.getDatabasePath("privatesms_encrypted.db")`), guarded against pre-unlock access via `UserManager.isUserUnlocked` and `!context.isDeviceProtectedStorage`.
   - For pre-unlock Direct Boot (`LOCKED_BOOT_COMPLETED`), a separate Tink `AES256_GCM`-encrypted trigger index (`direct_boot_trigger_index.tink` in `createDeviceProtectedStorageContext().noBackupFilesDir`) stores **only** canonical RFC 4122 schedule UUIDs, trigger timestamps, and `DirectBootItemType` enums — **never** message bodies, phone numbers, PNRs, amounts, or PII (`SECURITY.md:L64`).
   - Stores derived metadata, classification audit records, scoped user `Move to` rules (with SHA-256 normalized template hashes), smart cards (OTPs, reminders, multi-state Passbook financial transactions & local overrides, offers), scheduled messages, per-segment SMS radio ledger rows (`scheduled_message_parts`), search history, and private vault records.
3. **Strict `last4` Masking Invariant**:
   - `FinancialAccountEntity`, `FinancialTransactionEntity`, `SmartReminderEntity`, and `PassbookEntryEntity` validate `last4` (`^\d{4}$` / `length <= 4`) on construction; full 12–16 digit PANs or bank account numbers are never stored.
4. **Plaintext Message Body Minimisation Audit (`SPEC.md` Section 6)**:
   - Standard `message_meta`, `scoped_move_rules`, and `classification_audit_records` rows reference Telephony provider/message IDs + canonical `SHA-256` `restore_fingerprint` / `normalizedTemplateHash` **without** duplicating raw message bodies across audit or analytics tables.
   - Plaintext message text exists inside the **SQLCipher-encrypted** database only where explicitly justified (`message_fts` `@Fts4` index for sub-50ms offline search, source-SMS preview reference in `sms_message_meta`, unsent `scheduled_messages.body_text` drafts, and Phase 6 `private_messages` vault).
5. **Migration Safety Invariant**:
   - `exportSchema = true` exports versioned JSON schemas into `core/database/schemas/`.
   - `fallbackToDestructiveMigration` is **strictly forbidden** (`DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION = false`). Every schema version bump ships an explicit `Migration(n, n+1)` (such as `MIGRATION_1_2` adding `pairedSourceSmsId`) verified by unit/migration tests.

---

## 2. Implemented & Target Schema Overview
- **Implemented in `:core:database`**:
  - `PrivateSmsDatabase` (`version = 2`, migrated explicitly via `DatabaseMigrations.MIGRATION_1_2` without `fallbackToDestructiveMigration`): `app_metadata` (`AppMetadataEntity`), `reminders` (`ReminderEntity`), `reminder_schedules` (`ReminderScheduleEntity`), `scheduled_messages` (`ScheduledMessageEntity`), and `scheduled_message_parts` (`ScheduledMessagePartEntity`) backing Direct Boot hydration, exact-alarm fallback reconciliation, and per-segment SMS radio tracking.
  - `SmsAppDatabase` (`version = 1`): `scoped_move_rules`, `single_message_overrides`, `classification_audit_records`, and `passbook_entries` backing deterministic TRAI + intent classification, scoped `Move to` rules, and Passbook ledger gating.
- **Designed Schema for All 25 Domain Entities (`SPEC.md` Section 6)**: Defined below with primary keys, foreign keys, indexes, normalized `EpochMillis` timestamps, validation constraints, and retention policies.

---

## 3. Entity-Relationship Diagrams (Mermaid)

### 3.1 Core Messaging, Telephony Sync & Derived Intelligence Entities

```mermaid
erDiagram
    SENDER ||--o{ CONVERSATION : "primary_sender"
    CONTACT_REF ||--o{ SENDER : "resolves_to"
    FOLDER ||--o{ CONVERSATION : "organises"
    CONVERSATION ||--o{ MESSAGE_META : "contains"
    SENDER ||--o{ MESSAGE_META : "sent_by"
    MESSAGE_META ||--o{ ATTACHMENT_META : "has_parts"
    CATEGORY ||--o{ CLASSIFICATION_RESULT : "assigns"
    MESSAGE_META ||--o| CLASSIFICATION_RESULT : "classified_as"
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
    FINANCIAL_TRANSACTION ||--o| USER_TRANSACTION_OVERRIDE : "overridden_by"
    FINANCIAL_TRANSACTION ||--o| REMINDER : "autopay_synced"
    MESSAGE_META ||--o| OFFER : "extracts_offer"
    CONVERSATION ||--o{ SCHEDULED_MESSAGE : "queues"
    SCHEDULED_MESSAGE ||--|{ SCHEDULED_MESSAGE_PART : "tracks_segments"

    CONVERSATION {
        long conversation_id PK
        long system_thread_id UK
        long primary_sender_id FK
        long last_message_at "EpochMillis (INTEGER ms)"
        boolean is_pinned
        boolean is_archived
        boolean is_muted
        boolean is_private
        long created_at_epoch_millis "EpochMillis (INTEGER ms)"
        long updated_at_epoch_millis "EpochMillis (INTEGER ms)"
    }

    MESSAGE_META {
        long message_id PK
        string protocol "SMS, MMS, or PRIVATE"
        long provider_message_id "Telephony _ID in content://sms or content://mms"
        long conversation_id FK
        long sender_id FK
        int sub_id "SIM slot / sub_id"
        long received_at "EpochMillis (INTEGER ms, normalized)"
        long sent_at "EpochMillis (INTEGER ms, 0L if absent)"
        boolean is_read
        boolean is_starred
        string restore_fingerprint "64-hex SHA-256 RestoreFingerprint"
        long deleted_at_epoch_millis "EpochMillis (0L if active)"
        long created_at_epoch_millis "EpochMillis (INTEGER ms)"
        long updated_at_epoch_millis "EpochMillis (INTEGER ms)"
    }

    ATTACHMENT_META {
        long attachment_id PK
        long message_id FK
        long provider_part_id "Telephony.Mms.Part._ID"
        int seq_order "Telephony.Mms.Part.SEQ"
        string mime_type "Normalized lowercase MIME"
        string payload_sha256 "64-hex SHA-256 of streamed part"
        long byte_size
        long created_at_epoch_millis "EpochMillis (INTEGER ms)"
    }

    FINANCIAL_ACCOUNT_REF {
        string account_id PK
        string institution
        string display_name
        string account_kind "BANK_ACCOUNT | RUPAY_CREDIT_CARD | WALLET"
        string last4 "Strictly 4 digits"
        long reported_balance_paise
        long available_credit_limit_paise
        long cycle_upi_spend_paise
        long last_sms_timestamp_millis "EpochMillis (INTEGER ms)"
        string last_sms_id
    }

    FINANCIAL_TRANSACTION {
        string id PK
        string source_sms_id FK
        string paired_source_sms_id
        string account_id FK
        string last4 "Strictly 4 digits"
        string state "POSTED_EXPENSE | UPCOMING_MANDATE | MANDATE_REGISTRATION | CREDIT_CARD_UPI_SPEND | INTERNAL_TRANSFER"
        string mandate_status "NONE | OPEN | SUPERSEDED | EXPIRED"
        string superseded_by_transaction_id
        string matched_mandate_id
        string umn_or_mandate_ref
        string rrn "12-digit UPI RRN"
        string merchant_normalized
        long amount_paise
        long max_mandate_cap_paise
        long scheduled_debit_epoch_millis "EpochMillis (INTEGER ms)"
        long occurred_at_epoch_millis "EpochMillis (INTEGER ms)"
        boolean user_overridden
    }

    USER_TRANSACTION_OVERRIDE {
        string transaction_id PK, FK
        string overridden_state
        string overridden_merchant_name
        long updated_at_epoch_millis "EpochMillis (INTEGER ms)"
    }
```

### 2.2 Scoped Move Rules, Classification Audit & Passbook Ledger Tables (`SmsAppDatabase`)

```mermaid
erDiagram
    SCOPED_MOVE_RULES {
        string ruleId PK
        string normalizedSender
        string displaySender
        string scope
        string targetCategory
        string customFolderName
        string normalizedTemplateHash
        string scopedCompositeKey UK
        string intentLabelsCsv
        long createdAtEpochMs
        long updatedAtEpochMs
    }

    SINGLE_MESSAGE_OVERRIDES {
        string messageId PK
        string targetCategory
        string customFolderName
        long updatedAtEpochMs
    }

    CLASSIFICATION_AUDIT_RECORDS {
        string messageId PK
        string category
        string customFolderName
        string labelsCsv
        double transactionScore
        double promotionScore
        double confidence
        string traiSuffix
        double traiPriorWeight
        string winningRuleId
        string rulePackVersion
        string normalizedTemplateHash
        boolean phishingFlagged
        boolean passbookEligible
        boolean visibleInAllMessages
        long evaluatedAtEpochMs
    }

    PASSBOOK_ENTRIES {
        string entryId PK
        string sourceMessageId UK
        string deduplicationKey UK
        string senderHeader
        string direction
        long amountPaise
        string amountFormatted
        string currency
        string accountOrCardLast4
        string merchantOrPayee
        long availableBalancePaise
        string referenceId
        string ruleId
        long timestampEpochMs
    }
```

### 2.4 Per-Segment Scheduled SMS Radio Ledger (`scheduled_message_parts` in `PrivateSmsDatabase` v2)

```mermaid
erDiagram
    SCHEDULED_MESSAGES ||--|{ SCHEDULED_MESSAGE_PARTS : "splits_into"

    SCHEDULED_MESSAGES {
        string schedule_uuid PK
        long conversation_id
        string recipient_address
        string recipient_display_name
        string body_text
        int sub_id
        string sim_label
        long scheduled_for_epoch_millis
        boolean exact_alarm_granted
        string state "SCHEDULED | SENDING | SENT | FAILED | NEEDS_ATTENTION"
        int attempt_count
        long created_at_epoch_millis
        long updated_at_epoch_millis
    }

    SCHEDULED_MESSAGE_PARTS {
        string schedule_uuid PK,FK
        int part_index PK
        int total_parts
        int char_start_offset
        int char_end_offset
        string state "QUEUED | DISPATCHED_TO_RADIO | SENT | FAILED"
        int request_code "Deterministic SHA-256 31-bit PendingIntent code"
        int attempt_count
        long dispatched_at_epoch_millis
        long completed_at_epoch_millis
        int radio_result_code
        string failure_reason
        long created_at_epoch_millis
        long updated_at_epoch_millis
    }
```

### 2.3 Privacy & Safety Invariants (`SmsAppDatabase`)
1. **No Raw SMS Text in Audit or Rule Tables**: `scoped_move_rules` and `classification_audit_records` persist only rule IDs, numeric scores, intent label enums, and 64-character SHA-256 `normalizedTemplateHash` digests.
2. **No Whole-Sender Blanket Overrides**: `scoped_move_rules.scope` only accepts `SIMILAR_MESSAGES` or `ALL_NON_OTP`, both enforced with a non-overridable transactional safety guard in `:intelligence:rules`.
3. **Last-4 Account/Card Masking**: `passbook_entries.accountOrCardLast4` enforces `length <= 4`.
4. **All Messages Reachability**: `visibleInAllMessages` remains `true` across all category scoring and scoped `Move to` rules.

---

## 4. `EpochMillis` Persistence Contract on `MessageMeta`

### 4.1 Column Representation & Room Type Conversion
All timestamps on `MessageMeta` (`received_at`, `sent_at`, `deleted_at_epoch_millis`, `created_at_epoch_millis`, `updated_at_epoch_millis`) are typed in Kotlin as `@JvmInline value class EpochMillis(val value: Long)` (from `:core:telephony`) and stored in SQLite/SQLCipher as `INTEGER NOT NULL` in **Unix epoch milliseconds**:

```kotlin
object EpochMillisConverters {
    @TypeConverter
    fun fromEpochMillis(timestamp: EpochMillis): Long = timestamp.value

    @TypeConverter
    fun toEpochMillis(rawMillis: Long): EpochMillis = EpochMillis(rawMillis)
}
```

> **Note on Room + Kotlin `@JvmInline value class`:** Room persists `EpochMillis` directly as a non-null `INTEGER` column via its underlying `Long` representation or explicit `@TypeConverter` functions without boxing overhead on hot query paths.

### 4.2 Ingress Normalization (`Telephony` $\rightarrow$ `MessageMeta`)
Android's `SmsProvider` and `MmsProvider` use different units for `DATE` and `DATE_SENT`:

| Provider Source | Raw Column Units | Ingress Conversion Rule (`:core:telephony`) | Persisted `MessageMeta` Value |
|---|---|---|---|
| `content://sms` (`Sms.DATE`, `Sms.DATE_SENT`) | Milliseconds (`SmsProvider.java:L783`) | `EpochMillis.fromSmsProvider(raw)` (unmodified `Long`) | Exact epoch milliseconds |
| `content://mms` (`Mms.DATE`, `Mms.DATE_SENT`) with `1 <= raw < 10_000_000_000L` | Whole seconds (`MmsProvider.java:L479`) | `EpochMillis.fromMmsProvider(raw)` $\rightarrow$ `raw * 1000L` | Second-aligned epoch milliseconds (matches `MmsSmsProvider.java:L1004-L1007` `normalized_date`) |
| `content://mms` with `raw == 0L` (e.g., absent `DATE_SENT`) | Sentinel `0` | `EpochMillis.fromMmsProvider(0L)` $\rightarrow$ `EpochMillis.ZERO` (`0L`) | `0` (`INTEGER NOT NULL DEFAULT 0`) |
| `content://mms` with `raw >= 10_000_000_000L` (legacy/OEM ms row) | Milliseconds | Guard skips `* 1000L` $\rightarrow$ `EpochMillis(raw)` | Exact epoch milliseconds (no overflow or $1000\times$ inflation) |

### 4.3 Egress Conversion (`MessageMeta` $\rightarrow$ `Telephony`)
When inserting or restoring messages into the system Telephony provider:
- **`content://sms`:** Persist `receivedAt.value` and `sentAt.value` directly in milliseconds (`ContentValues.putSmsTimestamps`).
- **`content://mms`:** Divide `EpochMillis` by `1000L` via `EpochMillis.toMmsProviderSeconds()` (`ContentValues.putMmsDate` / `putMmsDateSent`) so `Mms.DATE` and `Mms.DATE_SENT` are stored in whole epoch seconds matching `MmsProvider.java:L479`. `EpochMillis.ZERO` (`0L`) writes `0L`.

### 4.4 Required Indexes, Constraints, Sorting & Retention Queries on `MessageMeta`
1. **Unique provider mapping:**
   `UNIQUE INDEX index_message_meta_protocol_provider_id ON message_meta(protocol, provider_message_id)` ensures a 1-to-1 sync row per `("SMS", sms._id)` and `("MMS", mms._id)`.
2. **Unified chronological sorting (`SPEC.md` Section 4.2):**
   - `INDEX index_message_meta_conversation_received_at ON message_meta(conversation_id, received_at DESC)`
   - `INDEX index_message_meta_received_at ON message_meta(received_at DESC)`
   Because MMS dates are normalized to `EpochMillis` before insertion, `ORDER BY received_at DESC` interleaves SMS and MMS messages accurately without pushing MMS rows back to January 1970.
3. **Retention & Recycle Bin cleanup (`SPEC.md` Sections 4.1, 4.4, and 4.9):**
   - `INDEX index_message_meta_retention ON message_meta(is_starred, received_at)`
   - OTP auto-delete (`1 / 3 / 7 / 30` days) and Promotions/Blocked/Spam cleanup (`7 / 30 / 365` days) compute `cutoffMillis = RetentionPolicy.computeCutoff(now, windowMillis).value` and enforce `WHERE is_starred = 0 AND received_at > 0 AND received_at <= :cutoffMillis`.
   - When also deleting expired MMS rows from `content://mms`, selection arguments use `RetentionPolicy.computeMmsProviderCutoffSeconds(now, windowMillis)` (`cutoffMillis / 1000L`).
4. **Restore deduplication lookup (`SPEC.md` Section 4.11):**
   - `INDEX index_message_meta_restore_fingerprint ON message_meta(restore_fingerprint)` indexes cached canonical `RestoreFingerprint` values (`restore-fingerprint:v2:sms` and `restore-fingerprint:v2:mms`) to accelerate 100k-message restore merges.

---

## 5. Multi-State Passbook Ledger Persistence (`:core:database`)

- **`FinancialAccountEntity` (`financial_accounts`)**: Separates `BANK_ACCOUNT`, `RUPAY_CREDIT_CARD` (liability with `availableCreditLimitPaise` and `cycleUpiSpendPaise`), and `WALLET`, storing strictly masked `last4` digits and `lastSmsTimestampMillis` for `"as per last SMS on <date>"` disclosures.
- **`FinancialTransactionEntity` (`financial_transactions`)**: Persists the 5-state `FinancialTransactionState` (`POSTED_EXPENSE`, `UPCOMING_MANDATE`, `MANDATE_REGISTRATION`, `CREDIT_CARD_UPI_SPEND`, `INTERNAL_TRANSFER`), `MandateLifecycleStatus` (`NONE`, `OPEN`, `SUPERSEDED`, `EXPIRED`), `supersededByTransactionId`, `matchedMandateId`, `umnOrMandateRef`, 12-digit `rrn`, `merchantNormalized`, `pairedSourceSmsId`, and `sourceSmsId` foreign key to `sms_message_meta`.
- **`UserTransactionOverrideEntity` (`user_transaction_overrides`)**: Stores local state reclassifications and merchant display overrides without mutating the underlying extracted SMS record.
- **`SmartReminderEntity` (`smart_reminders`)**: Syncs open 24-hour RBI AutoPay `UPCOMING_MANDATE` alerts into `:feature:reminders` and transitions them to `COMPLETED` or `EXPIRED`.

---

## 6. Entity Specifications (All 25 Section 6 Entities + Bootstrap Metadata)

Every table includes `created_at_epoch_millis INTEGER NOT NULL` and `updated_at_epoch_millis INTEGER NOT NULL`.

| # | Table (`Entity`) | Primary Key | Key Columns & Foreign Keys | Indexes | Validation & Retention Policy |
|---|---|---|---|---|---|
| 0 | `app_metadata` (`AppMetadataEntity`) *(Implemented)* | `metadata_key TEXT` | `metadata_value TEXT` | `idx_app_metadata_updated` | Non-sensitive schema/sync watermarks; retained until app reset. |
| 1 | `conversations` (`Conversation`) | `conversation_id INTEGER` | `system_thread_id INTEGER`, `primary_sender_id FK`, `folder_id FK?`, `default_sub_id INTEGER?`, `last_message_at INTEGER`, `is_pinned`, `is_archived`, `is_muted`, `is_private`, `deleted_at_epoch_millis?` | `UNIQUE(system_thread_id)`, `idx_conv_archived_pinned`, `idx_conv_deleted` | Recycle Bin rows (`deleted_at != null`) purged after 30 days; starred threads exempt from auto-cleanup. |
| 2 | `senders` (`Sender`) | `sender_id INTEGER` | `normalized_address TEXT`, `trai_prefix TEXT?`, `trai_principal TEXT?`, `trai_suffix CHAR(1)?`, `contact_ref_id FK?`, `is_favorite` | `UNIQUE(normalized_address)`, `idx_sender_trai_principal` | Non-empty normalized ITU-T E.164 (`+91...`, including `1800`/`1860` toll-free), verbatim short code (`<= 6` digits or `7`–`8`-digit Indian `5`-series), or uppercase alphanumeric TRAI sender ID; retained while referenced. |
| 3 | `contact_refs` (`ContactRef`) | `contact_ref_id INTEGER` | `system_lookup_key TEXT`, `display_name TEXT`, `photo_uri TEXT?` | `UNIQUE(system_lookup_key)` | Cached only when `READ_CONTACTS` granted; wiped immediately if permission revoked or user clears cache. |
| 4 | `message_meta` (`MessageMeta`) | `message_id INTEGER` | `protocol TEXT` (`SMS`/`MMS`/`PRIVATE`), `provider_message_id INTEGER?`, `conversation_id FK`, `sender_id FK`, `sub_id INTEGER?`, `received_at INTEGER`, `sent_at INTEGER`, `delivery_state TEXT`, `is_read`, `is_starred`, `restore_fingerprint TEXT`, `deleted_at_epoch_millis INTEGER` | `UNIQUE(protocol, provider_message_id)`, `index_message_meta_conversation_received_at`, `index_message_meta_received_at`, `index_message_meta_retention`, `index_message_meta_restore_fingerprint` | `delivery_state` = `DELIVERED` only upon carrier delivery report; normalized millisecond `EpochMillis`; Recycle Bin 30-day retention; starred never auto-deleted. |
| 5 | `attachment_meta` (`AttachmentMeta`) | `attachment_id INTEGER` | `message_id FK` (`ON DELETE CASCADE`), `provider_part_id INTEGER?`, `seq_order INTEGER`, `mime_type TEXT`, `payload_sha256 TEXT`, `byte_size INTEGER`, `transfer_state TEXT` | `idx_att_message` | Validates normalized lowercase MIME type, streamed SHA-256 digest & carrier size cap; temp staging files deleted immediately after provider write. |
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
| 17 | `reminders` / `smart_reminders` (`ReminderEntity` / `SmartReminderEntity`) *(Implemented)* | `reminder_id TEXT` (UUID) | `source_message_id` / `source_sms_id FK?`, `linked_transaction_id FK?`, `reminder_type TEXT`, `title TEXT`, `provider_name TEXT?`, `event_epoch_millis` / `due_at_epoch_millis`, `amount_paise INTEGER?`, `reference_code` / `umn_or_mandate_ref TEXT?`, `account_last4 TEXT?`, `status` / `state TEXT` (`SUGGESTED`/`ACTIVE`/`COMPLETED`/`EXPIRED`/`DISMISSED`), `recurrence_rule TEXT?` | `idx_rem_status_time`, `idx_rem_source_msg` | Uncertain extractions stay `SUGGESTED` until confirmed; AutoPay `UPCOMING_MANDATE` alerts sync automatically (`ACTIVE` -> `COMPLETED` or `EXPIRED`); stored strictly in credential-encrypted SQLCipher DB and hydrated on `ACTION_USER_UNLOCKED`. |
| 18 | `reminder_schedules` (`ReminderScheduleEntity`) *(Implemented)* | `schedule_id TEXT` (UUID) | `reminder_id FK` (`CASCADE`), `trigger_epoch_millis`, `exact_alarm_granted INTEGER`, `fired_at_epoch_millis?`, `fired_in_direct_boot INTEGER`, `snoozed_until_millis?` | `idx_rem_sched_reminder`, `idx_rem_sched_trigger` | Reconciled on app startup, foreground resume, `LOCKED_BOOT_COMPLETED`, `BOOT_COMPLETED`, `ACTION_USER_UNLOCKED`, `MY_PACKAGE_REPLACED`, `TIME_SET`, `TIMEZONE_CHANGED`, and `ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED`. |
| 19 | `financial_accounts` (`FinancialAccountEntity`) *(Implemented)* | `account_id TEXT` | `institution TEXT`, `account_kind TEXT` (`BANK_ACCOUNT`/`RUPAY_CREDIT_CARD`/`WALLET`), `last4 TEXT`, `reported_balance_paise INTEGER?`, `available_credit_limit_paise INTEGER?`, `cycle_upi_spend_paise INTEGER`, `last_sms_timestamp_millis` | `UNIQUE(institution, account_kind, last4)` | **Strict rule**: `last4` strictly 4 digits (`^\d{4}$`); full card/account numbers NEVER stored. |
| 20 | `financial_transactions` (`FinancialTransactionEntity`) *(Implemented)* | `id TEXT` | `source_sms_id FK`, `paired_source_sms_id?`, `account_id FK`, `state TEXT` (`POSTED_EXPENSE`/`UPCOMING_MANDATE`/`MANDATE_REGISTRATION`/`CREDIT_CARD_UPI_SPEND`/`INTERNAL_TRANSFER`), `mandate_status TEXT` (`NONE`/`OPEN`/`SUPERSEDED`/`EXPIRED`), `rrn TEXT?`, `umn_or_mandate_ref TEXT?`, `merchant_normalized TEXT`, `amount_paise INTEGER` | `idx_txn_account_time`, `idx_txn_status` | 48h 12-digit `RRN` mandate matching & opt-out expiry; paired internal transfers; `user_transaction_overrides` stores local overrides. |
| 21 | `offers` (`Offer`) | `offer_id TEXT` (UUID) | `source_message_id FK` (`CASCADE`), `merchant_name TEXT`, `coupon_code TEXT?`, `discount_summary TEXT`, `expires_at_epoch_millis?` | `idx_offer_expires` | Auto-hidden in UI once expired; cascades when promotional SMS is cleaned up. |
| 22 | `scheduled_messages` (`ScheduledMessageEntity`) *(Implemented)* | `schedule_uuid TEXT` (UUID) | `conversation_id INTEGER`, `recipient_address TEXT`, `recipient_display_name TEXT`, `body_text TEXT`, `sub_id INTEGER?`, `sim_label TEXT?`, `scheduled_for_epoch_millis`, `exact_alarm_granted INTEGER`, `state TEXT` (`SCHEDULED`/`SENDING`/`SENT`/`FAILED`/`NEEDS_ATTENTION`), `attempt_count INTEGER` | `idx_sched_state_time` | **Idempotency rule**: state transitions to `SENDING` on disk **before** calling `SmsManager`; stuck `SENDING` after reboot or partial segment failure transitions to `NEEDS_ATTENTION` so completed parts are **never sent twice**. |
| 22b | `scheduled_message_parts` (`ScheduledMessagePartEntity`) *(Implemented)* | `(schedule_uuid TEXT, part_index INTEGER)` | `schedule_uuid FK` (`ON DELETE CASCADE`), `total_parts INTEGER`, `char_start_offset INTEGER`, `char_end_offset INTEGER`, `state TEXT` (`QUEUED`/`DISPATCHED_TO_RADIO`/`SENT`/`FAILED`), `request_code INTEGER`, `attempt_count INTEGER`, `dispatched_at_epoch_millis?`, `completed_at_epoch_millis?`, `radio_result_code?`, `failure_reason?` | `idx_sched_parts_uuid`, `idx_sched_parts_state`, `idx_sched_parts_req_code` | Tracks every SMS segment independently across `QUEUED` -> `DISPATCHED_TO_RADIO` -> `SENT`/`FAILED`. Deterministic `request_code` per `(schedule_uuid, part_index)` survives process death; `Retry Failed Parts` transmits **only** `FAILED` segments via `sendTextMessage` without resending `SENT` parts. |
| 23 | `backup_records` (`BackupRecord`) | `backup_id TEXT` (UUID) | `destination TEXT` (`LOCAL_SAF`/`GOOGLE_DRIVE`), `archive_uri_or_file_id TEXT`, `byte_size INTEGER`, `sha256_checksum TEXT`, `kdf_algorithm TEXT`, `verified INTEGER`, `status TEXT` | `idx_backup_created` | Stores verification audit trail; never stores backup passphrase or recovery key. |
| 24 | `search_history` (`SearchHistory`) | `query_hash TEXT` | `query_text TEXT`, `last_used_epoch_millis` | `idx_search_last_used` | Stored only inside encrypted SQLCipher DB when enabled; user can clear or disable completely; never written to logs. |
| 25 | `user_settings` (`UserSetting`) | `setting_key TEXT` | `setting_value_json TEXT`, `sensitivity_tier TEXT` | PK | Complements Proto DataStore for transactional settings included in E2E backups. |
