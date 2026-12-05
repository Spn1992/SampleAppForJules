# Database Schema & Timestamp Persistence (`docs/DATABASE_SCHEMA.md`)

`PrivateSmsDatabase` (Room schema version `2`, encrypted via SQLCipher 4 `SupportOpenHelperFactory`) stores message ownership metadata, archived Private Vault and Recycle Bin envelopes, provider suppression tombstones, vaulted-thread rules, and the FTS4 search index.

## 1. Architecture, Encryption & Plaintext Body Minimization Audit (`SPEC.md` Sections 5.1 & 6)

Per our data minimization policy, **Android's `TelephonyProvider` (`content://sms` and `content://mms`) is the source of truth for active `PROVIDER_BACKED` messages**, while `PrivateSmsDatabase` (encrypted at rest with a random 256-bit SQLCipher key wrapped by a biometric-independent Android Keystore `AES-256-GCM` master key) stores message bodies only in three explicitly justified encrypted tables:

1. **`message_meta.preview_text`**: Single-line snippet (truncated preview) for conversation list rendering without N+1 provider queries. Encrypted at rest by SQLCipher.
2. **`archived_sms_envelope.body` & `archived_mms_part.text_content`**: Full message text/SMIL layout stored **only** for `VAULT_OWNED` and `TRASH_OWNED` items because their cleartext counterparts have been deleted from `TelephonyProvider` and must be byte-for-byte re-materializable upon unvault/restore. Deleted immediately when transitioning back to `PROVIDER_BACKED` or when purged.
3. **`message_search_fts.body`**: FTS4 full-text index populated **exclusively** for `PROVIDER_BACKED` inbox messages to power fast offline search. Rows are deleted atomically whenever a message transitions to `VAULT_OWNED` or `TRASH_OWNED`.

Binary MMS media (`image/*`, `video/*`, `audio/*`, `text/x-vcard`, etc.) for `VAULT_OWNED` and `TRASH_OWNED` messages is never stored unencrypted on disk; it is stored as Tink `StreamingAead` (`AES256_GCM_HKDF_1MB`) ciphertext files in `filesDir/vault_attachments/<uuid>.tink` and referenced by `archived_mms_part.encrypted_file_relative_path`.

---

## 2. Entity-Relationship Diagram (Mermaid)

```mermaid
erDiagram
    MESSAGE_META ||--o| ARCHIVED_SMS_ENVELOPE : "1:0..1 (VAULT_OWNED | TRASH_OWNED SMS)"
    MESSAGE_META ||--o| ARCHIVED_MMS_PDU : "1:0..1 (VAULT_OWNED | TRASH_OWNED MMS)"
    MESSAGE_META ||--o{ ARCHIVED_MMS_ADDR : "1:N group MMS participants"
    MESSAGE_META ||--o{ ARCHIVED_MMS_PART : "1:N SMIL + text + Tink media parts"
    MESSAGE_META ||--o{ SUPPRESSION_TOMBSTONE : "prevents sync pruning after provider delete"
    MESSAGE_META ||--o| MESSAGE_SEARCH_FTS : "1:0..1 (PROVIDER_BACKED only)"
    VAULTED_THREAD_RULE ||--o{ MESSAGE_META : "thread_id auto-vaults incoming SMS/MMS"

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
        string preview_text
        int attachment_count
        int mms_photo_count
        long trashed_at_millis "nullable"
        long purge_eligible_at_millis "nullable (trashed_at + 30d)"
        long created_at_millis
        long updated_at_millis
    }

    ARCHIVED_SMS_ENVELOPE {
        long message_meta_id PK, FK
        long original_provider_sms_id
        long thread_id
        string address
        int person
        long date_millis
        long date_sent_millis
        int sms_protocol
        boolean read
        int status
        int type
        boolean reply_path_present
        string subject
        string body
        string service_center
        boolean locked
        int sub_id
        int error_code
        string creator
        boolean seen
        long archived_at_millis
    }

    ARCHIVED_MMS_PDU {
        long message_meta_id PK, FK
        long original_provider_pdu_id
        long thread_id
        long date_seconds
        long date_sent_seconds
        int msg_box
        boolean read
        string message_id
        string subject
        int subject_charset
        string content_type
        string content_location
        long expiry
        string message_class
        int message_type
        int mms_version
        long message_size
        int priority
        int read_report
        int report_allowed
        int response_status
        int status
        string transaction_id
        int delivery_report
        boolean locked
        int sub_id
        boolean seen
        string creator
        string text_only_flag
        long archived_at_millis
    }

    ARCHIVED_MMS_ADDR {
        long id PK
        long message_meta_id FK
        int order_index
        string address
        int type "137=FROM, 151=TO, 130=CC, 129=BCC"
        int charset
    }

    ARCHIVED_MMS_PART {
        long id PK
        long message_meta_id FK
        int part_index
        int seq
        string content_type
        string name
        int charset
        string content_disposition
        string filename
        string content_id
        string content_location
        int ctt_s
        string ctt_t
        string text_content "SMIL or text/plain"
        boolean has_binary_media
        string encrypted_file_relative_path "vault_attachments/<uuid>.tink"
        string plaintext_sha256
        string ciphertext_sha256
        long plaintext_byte_size
        string associated_data
    }

    SUPPRESSION_TOMBSTONE {
        long tombstone_id PK
        long message_meta_id
        string protocol "SMS | MMS"
        long suppressed_provider_id
        string suppressed_provider_uri "UNIQUE(protocol, suppressed_provider_uri)"
        string envelope_fingerprint
        string ownership_state "VAULT_OWNED | TRASH_OWNED"
        long created_at_millis
    }

    VAULTED_THREAD_RULE {
        long thread_id PK
        string display_title
        string primary_address
        long created_at_millis
        long updated_at_millis
    }

    MESSAGE_SEARCH_FTS {
        long rowid PK "matches message_meta_id"
        string address
        string display_title
        string body
    }
```

---

## 3. `EpochMillis` Timestamp Normalization Contract (`:core:telephony`)

Android's `SmsProvider` and `MmsProvider` use different units for `DATE` and `DATE_SENT`. All app-level timestamps (`timestamp_millis`, `trashed_at_millis`, `purge_eligible_at_millis`, `created_at_millis`, `updated_at_millis`) are stored in **Unix epoch milliseconds** (`EpochMillis`):

| Provider Source | Raw Column Units | Ingress Conversion Rule (`:core:telephony`) | Persisted `MessageMeta` Value |
|---|---|---|---|
| `content://sms` (`Sms.DATE`, `Sms.DATE_SENT`) | Milliseconds (`SmsProvider.java:L783`) | `EpochMillis.fromSmsProvider(raw)` (unmodified `Long`) | Exact epoch milliseconds |
| `content://mms` (`Mms.DATE`, `Mms.DATE_SENT`) with `1 <= raw < 10_000_000_000L` | Whole seconds (`MmsProvider.java:L479`) | `EpochMillis.fromMmsProvider(raw)` $\rightarrow$ `raw * 1000L` | Second-aligned epoch milliseconds |
| `content://mms` with `raw == 0L` (e.g., absent `DATE_SENT`) | Sentinel `0` | `EpochMillis.fromMmsProvider(0L)` $\rightarrow$ `EpochMillis.ZERO` (`0L`) | `0` |
| `content://mms` with `raw >= 10_000_000_000L` (legacy/OEM ms row) | Milliseconds | Guard skips `* 1000L` $\rightarrow$ `EpochMillis(raw)` | Exact epoch milliseconds (no overflow) |

When inserting or restoring messages into the system Telephony provider:
- **`content://sms`:** Persist `dateMillis` and `dateSentMillis` directly in milliseconds (`ContentValues.putSmsTimestamps`).
- **`content://mms`:** Store `Mms.DATE` and `Mms.DATE_SENT` in whole epoch seconds via `EpochMillis.toMmsProviderSeconds()` (`ContentValues.putMmsDate` / `putMmsDateSent`), preserving exact `archived_mms_pdu.date_seconds` on Vault/Trash re-materialization.

---

## 4. Indexes, Foreign Keys & Retention Policies

- **`message_meta`**:
  - Indexes: `storage_state`, `thread_id`, `(protocol, provider_message_id)`, `purge_eligible_at_millis`.
  - Retention: `PROVIDER_BACKED` and `VAULT_OWNED` kept indefinitely until user action; `TRASH_OWNED` purged automatically when `purge_eligible_at_millis <= nowMillis` (`trashed_at_millis + 30 days`) via `TrashPurgeWorker`. Retention cutoffs for OTP/Promotions/Spam cleanup follow `RetentionPolicy.computeCutoff(now, windowMillis)`.
- **`archived_sms_envelope`, `archived_mms_pdu`, `archived_mms_addr`, `archived_mms_part`**:
  - Foreign key `message_meta_id -> message_meta(message_meta_id)` with `ON DELETE CASCADE`.
  - Retention: Exists strictly while parent `message_meta.storage_state` is `VAULT_OWNED` or `TRASH_OWNED`.
- **`suppression_tombstone`**:
  - Unique index on `(protocol, suppressed_provider_uri)` and index on `message_meta_id`.
  - Retention: Created atomically before `TelephonyProvider` deletion; deleted when the message is re-materialized to `PROVIDER_BACKED` or permanently purged from Vault/Trash.
- **`vaulted_thread_rule`**:
  - Primary key `thread_id`. Marks threads whose newly arriving `SMS_DELIVER` / `WAP_PUSH_DELIVER` messages are automatically transitioned into `VAULT_OWNED`.

---

## 5. Explicit Room Migrations

Destructive migrations (`fallbackToDestructiveMigration`) are strictly prohibited. `PrivateSmsDatabase.MIGRATION_1_2` upgrades version `1` databases to version `2` by adding `archived_sms_envelope`, `archived_mms_pdu`, `archived_mms_addr`, `archived_mms_part`, `suppression_tombstone`, and `vaulted_thread_rule` alongside all indexes while preserving existing `message_meta` rows intact (verified by `DatabaseMigrationTest`).
