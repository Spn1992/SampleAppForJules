# Database Schema & Timestamp Persistence (`docs/DATABASE_SCHEMA.md`)

## 1. Source-of-Truth, Encryption Boundary & Plaintext Body Minimization Audit (`SPEC.md` Sections 5.1 & 6)

1. **System SMS/MMS Store (Source of Truth for Active `PROVIDER_BACKED` Messages)**:
   - Android's `TelephonyProvider` (`content://sms` and `content://mms`) remains the canonical store for active inbox SMS and MMS messages so switching default SMS apps never strands or loses standard messages.
2. **App-Managed Encrypted Database (`privatesms_encrypted.db` in `:core:database`, Room Schema `version = 2`)**:
   - Powered by **Room `2.7.1` + SQLCipher (`net.zetetic:sqlcipher-android` `4.17.0`)** encrypted with a 256-bit `SecureRandom` key wrapped by Android Keystore AES-256-GCM (`userAuthenticationRequired = false` to prevent `KeyPermanentlyInvalidatedException` data loss).
   - Stores bootstrap metadata (`app_metadata`), message ownership metadata (`message_meta`), archived Private Vault and Recycle Bin SMS/MMS envelopes (`archived_sms_envelope`, `archived_mms_pdu`, `archived_mms_addr`, `archived_mms_part`), provider suppression tombstones (`suppression_tombstone`), vaulted-thread rules (`vaulted_thread_rule`), and the FTS4 search index (`message_search_fts`).
3. **Plaintext Message Body Minimisation Audit (`SPEC.md` Section 6)**:
   - Inside the **SQLCipher-encrypted** database, message text exists in **only three explicitly justified locations**:
     1. `message_meta.preview_summary`: Truncated snippet for conversation list rendering without N+1 provider queries.
     2. `archived_sms_envelope.body` & `archived_mms_part.text_content`: Full text/SMIL layout stored **only** while an item is `VAULT_OWNED` or `TRASH_OWNED` (removed from `TelephonyProvider`) so it can be byte-for-byte re-materialized on unvault/restore; deleted immediately when transitioning back to `PROVIDER_BACKED` or purged.
     3. `message_search_fts.searchable_body` (Room `@Fts4` index): Populated **exclusively** for `PROVIDER_BACKED` inbox messages; atomically deleted whenever a message transitions to `VAULT_OWNED` or `TRASH_OWNED`.
   - Binary MMS media (`image/*`, `video/*`, `audio/*`, `text/x-vcard`) for `VAULT_OWNED` and `TRASH_OWNED` items is stored as Tink `StreamingAead` (`AES256_GCM_HKDF_1MB`) ciphertext files in `filesDir/vault_attachments/<uuid>.tink`.
4. **Migration Safety Invariant**:
   - `exportSchema = true` exports versioned JSON schemas into `core/database/schemas/`.
   - `fallbackToDestructiveMigration` is **strictly forbidden** (`DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION = false`). `PrivateSmsDatabase.MIGRATION_1_2` upgrades v1 databases non-destructively (verified by `DatabaseMigrationTest` and `DatabaseBootstrapTest`).

---

## 2. Implemented Room v2 Entity-Relationship Diagram (Mermaid)

```mermaid
erDiagram
    MESSAGE_META ||--o| ARCHIVED_SMS_ENVELOPE : "1:0..1 (VAULT_OWNED | TRASH_OWNED SMS)"
    MESSAGE_META ||--o| ARCHIVED_MMS_PDU : "1:0..1 (VAULT_OWNED | TRASH_OWNED MMS)"
    ARCHIVED_MMS_PDU ||--o{ ARCHIVED_MMS_ADDR : "1:N group MMS participants"
    ARCHIVED_MMS_PDU ||--o{ ARCHIVED_MMS_PART : "1:N SMIL + text + Tink media parts"
    MESSAGE_META ||--o| SUPPRESSION_TOMBSTONE : "prevents sync pruning after provider delete"
    MESSAGE_META ||--o| MESSAGE_SEARCH_FTS : "1:0..1 (PROVIDER_BACKED only)"
    VAULTED_THREAD_RULE ||--o{ MESSAGE_META : "thread_id auto-vaults incoming SMS/MMS"

    APP_METADATA {
        string metadata_key PK
        string metadata_value
        long created_at_epoch_millis
        long updated_at_epoch_millis
    }

    MESSAGE_META {
        long message_meta_id PK
        long thread_id
        string address
        string protocol "SMS | MMS"
        long provider_message_id "nullable when VAULT_OWNED or TRASH_OWNED"
        string storage_state "PROVIDER_BACKED | VAULT_OWNED | TRASH_OWNED"
        string origin_before_trash "nullable: PROVIDER_BACKED | VAULT_OWNED"
        long timestamp_millis "EpochMillis (INTEGER ms, normalized)"
        boolean is_read
        string display_title
        string preview_summary
        int attachment_count
        int mms_photo_count
        long trashed_at_millis "nullable"
        long purge_eligible_at_millis "nullable (trashed_at + 30d)"
        long created_at_millis
        long updated_at_millis
    }

    ARCHIVED_SMS_ENVELOPE {
        long message_meta_id PK, FK
        long original_provider_id
        long original_thread_id
        string address
        string body
        long date_millis
        long date_sent_millis
        int sms_type
        boolean read
        boolean seen
        int status
        string subject
        string service_center
        int protocol_id
        boolean reply_path_present
        boolean locked
        int sub_id
        int error_code
        string creator
        int person
    }

    ARCHIVED_MMS_PDU {
        long message_meta_id PK, FK
        long original_pdu_id
        long original_thread_id
        int msg_box
        long date_seconds
        long date_sent_seconds
        boolean read
        boolean seen
        string m_id
        string sub
        string ct_t
        int m_type
        int v
        int pri
        string tr_id
        boolean locked
        int sub_id
        boolean text_only
    }

    ARCHIVED_MMS_ADDR {
        long archived_addr_id PK
        long message_meta_id FK
        int seq_order
        string address
        int addr_type "137=FROM, 151=TO, 130=CC, 129=BCC"
        int charset
    }

    ARCHIVED_MMS_PART {
        long archived_part_id PK
        long message_meta_id FK
        int seq_order
        int seq
        string ct
        string text_content "SMIL or text/plain"
        string encrypted_file_relative_path "vault_attachments/<uuid>.tink"
        string plaintext_sha256
        string ciphertext_sha256
        long plaintext_byte_size
        string associated_data
    }

    SUPPRESSION_TOMBSTONE {
        long tombstone_id PK
        long message_meta_id FK
        string protocol "SMS | MMS"
        long suppressed_provider_id
        string suppressed_provider_uri
        string envelope_fingerprint
        string ownership_state "VAULT_OWNED | TRASH_OWNED"
        long created_at_millis
    }

    VAULTED_THREAD_RULE {
        long thread_id PK
        string normalized_address_key
        long locked_at_millis
    }

    MESSAGE_SEARCH_FTS {
        long rowid PK "matches message_meta_id"
        string sender_address
        string display_title
        string searchable_body
    }
```

---

## 3. `EpochMillis` Timestamp Normalization Contract (`:core:telephony`)

Android's `SmsProvider` and `MmsProvider` use different units for `DATE` and `DATE_SENT`. All app-level timestamps (`timestamp_millis`, `trashed_at_millis`, `purge_eligible_at_millis`, `created_at_millis`, `updated_at_millis`) are typed via `@JvmInline value class EpochMillis(val value: Long)` and stored in SQLite/SQLCipher as `INTEGER NOT NULL` in **Unix epoch milliseconds**:

| Provider Source | Raw Column Units | Ingress Conversion Rule (`:core:telephony`) | Persisted `MessageMeta` Value |
|---|---|---|---|
| `content://sms` (`Sms.DATE`, `Sms.DATE_SENT`) | Milliseconds (`SmsProvider.java:L783`) | `EpochMillis.fromSmsProvider(raw)` (unmodified `Long`) | Exact epoch milliseconds |
| `content://mms` (`Mms.DATE`, `Mms.DATE_SENT`) with `1 <= raw < 10_000_000_000L` | Whole seconds (`MmsProvider.java:L479`) | `EpochMillis.fromMmsProvider(raw)` $\rightarrow$ `raw * 1000L` | Second-aligned epoch milliseconds |
| `content://mms` with `raw == 0L` (e.g., absent `DATE_SENT`) | Sentinel `0` | `EpochMillis.fromMmsProvider(0L)` $\rightarrow$ `EpochMillis.ZERO` (`0L`) | `0` |
| `content://mms` with `raw >= 10_000_000_000L` (legacy/OEM ms row) | Milliseconds | Guard skips `* 1000L` $\rightarrow$ `EpochMillis(raw)` | Exact epoch milliseconds (no overflow) |

### Egress Conversion (`MessageMeta` $\rightarrow$ `Telephony`)
When inserting or restoring messages into the system Telephony provider:
- **`content://sms`:** Persist `dateMillis` and `dateSentMillis` directly in milliseconds (`ContentValues.putSmsTimestamps`).
- **`content://mms`:** Store `Mms.DATE` and `Mms.DATE_SENT` in whole epoch seconds via `EpochMillis.toMmsProviderSeconds()` (`ContentValues.putMmsDate` / `putMmsDateSent`), preserving exact `archived_mms_pdu.date_seconds` on Vault/Trash re-materialization.

---

## 4. Implemented Indexes, Foreign Keys & Retention Policies (`version = 2`)

- **`app_metadata`**: Indexed on `updated_at_epoch_millis`.
- **`message_meta`**:
  - Indexes: `storage_state`, `(thread_id, storage_state)`, `(protocol, provider_message_id)`, `purge_eligible_at_millis`.
  - Retention: `PROVIDER_BACKED` and `VAULT_OWNED` kept indefinitely until user action; `TRASH_OWNED` purged automatically when `purge_eligible_at_millis <= nowMillis` (`trashed_at_millis + 30 days`) via `TrashPurgeWorker`. Retention cutoffs for OTP/Promotions/Spam cleanup follow `RetentionPolicy.computeCutoff(now, windowMillis)`.
- **`archived_sms_envelope`, `archived_mms_pdu`, `archived_mms_addr`, `archived_mms_part`**:
  - Foreign key `message_meta_id -> message_meta(message_meta_id)` (and `archived_mms_pdu`) with `ON DELETE CASCADE`.
  - Retention: Exists strictly while parent `message_meta.storage_state` is `VAULT_OWNED` or `TRASH_OWNED`.
- **`suppression_tombstone`**:
  - Unique index on `message_meta_id` plus indexes on `(protocol, suppressed_provider_id)`, `suppressed_provider_uri`, and `envelope_fingerprint`.
  - Retention: Created atomically before `TelephonyProvider` deletion; deleted when the message is re-materialized to `PROVIDER_BACKED` or permanently purged from Vault/Trash.
- **`vaulted_thread_rule`**:
  - Primary key `thread_id`. Marks threads whose newly arriving `SMS_DELIVER` / `WAP_PUSH_DELIVER` messages are automatically transitioned into `VAULT_OWNED`.

---

## 5. Planned Phase 3–6 Domain Entities (`SPEC.md` Section 6 Roadmap)

Subsequent explicit Room migrations (`MIGRATION_2_3+`) extend `PrivateSmsDatabase` with the remaining smart-inbox entities (`conversations`, `senders`, `contact_refs`, `attachment_meta`, `categories`, `labels`, `message_labels`, `classification_results`, `user_corrections`, `sender_rules`, `folders`, `favorites`, `blocked_senders`, `spam_records`, `otp_records`, `reminders`, `reminder_schedules`, `financial_account_refs` enforcing `CHECK(length(last4_digits) <= 4)`, `financial_transactions`, `offers`, `scheduled_messages` with idempotent `SENDING`/`NEEDS_ATTENTION` state tracking, `backup_records`, `search_history`, and `user_settings`).
