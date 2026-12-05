# Database Schema & Timestamp Persistence (`:core:database`)

## 1. Architecture & Encryption Principles

Per `SPEC.md` Section 5.1 and Section 6:
1. **System Telephony provider is the source of truth for raw SMS/MMS messages** (`content://sms`, `content://mms`, `content://mms/#/part`, and `content://mms/#/addr`) so switching default SMS apps never loses user history.
2. **App database (`PrivateSmsDatabase`, `Room` + `SQLCipher`, `net.zetetic:sqlcipher-android`)** stores derived intelligence, MMS transfer retry states, SIM subscription mappings, part MIME/size summaries, user rules, reminders, finance records, and private app state encrypted at rest with a random 256-bit key wrapped by an Android Keystore `AES-256-GCM` master key (never bound to biometric enrollment to prevent `KeyPermanentlyInvalidatedException` data loss).
3. **Plaintext message body minimization:** Metadata tables (`MessageMeta` / `mms_message_meta` and `AttachmentMeta` / `mms_attachment_meta`) never duplicate raw media blobs or plaintext SMS/MMS bodies; message text is accessed from the Telephony provider or indexed only where explicitly required (encrypted FTS virtual table and locked private conversations).
4. **Explicit migrations only:** Every schema version change ships a tested Room `Migration(startVersion, endVersion)`; `fallbackToDestructiveMigration` is forbidden in release builds.

---

## 2. Entity-Relationship Diagrams

### 2.1 Full Domain Entity-Relationship Diagram

```mermaid
erDiagram
    Conversation ||--o{ MessageMeta : "contains"
    Sender ||--o{ MessageMeta : "sent_by"
    MessageMeta ||--o{ AttachmentMeta : "has_parts"
    MessageMeta ||--o| ClassificationResult : "classified_as"
    MessageMeta ||--o{ MessageLabel : "tagged_with"
    Label ||--o{ MessageLabel : "applies"
    MessageMeta ||--o| OtpRecord : "extracts_otp"
    MessageMeta ||--o| SpamRecord : "flagged_in"
    MessageMeta ||--o{ Reminder : "triggers"
    MessageMeta ||--o{ FinancialTransaction : "sources"

    Conversation {
        long id PK
        long systemThreadId UK
        long primarySenderId FK
        long lastMessageAt "EpochMillis (INTEGER ms)"
        boolean isPinned
        boolean isArchived
        boolean isMuted
        boolean isPrivate
        long createdAt "EpochMillis (INTEGER ms)"
        long updatedAt "EpochMillis (INTEGER ms)"
    }

    Sender {
        long id PK
        string normalizedAddress UK "E.164, short code, or TRAI header"
        string rawDisplayAddress
        string traiSuffix "P, S, T, G, or nullable"
        long contactRefId FK
        long createdAt "EpochMillis (INTEGER ms)"
        long updatedAt "EpochMillis (INTEGER ms)"
    }

    MessageMeta {
        long id PK
        string protocol "SMS or MMS"
        long providerMessageId "Telephony _ID in content://sms or content://mms"
        long conversationId FK
        long senderId FK
        int subscriptionId "SIM slot / sub_id"
        int messageBox "Inbox, Sent, Outbox, Failed, Draft"
        long receivedAt "EpochMillis (INTEGER ms, normalized)"
        long sentAt "EpochMillis (INTEGER ms, 0L if absent)"
        boolean isRead
        boolean isStarred
        string restoreFingerprint "64-hex SHA-256 RestoreFingerprint"
        long deletedToRecycleBinAt "EpochMillis (0L if active)"
        long createdAt "EpochMillis (INTEGER ms)"
        long updatedAt "EpochMillis (INTEGER ms)"
    }

    AttachmentMeta {
        long id PK
        long messageMetaId FK
        long providerPartId "Telephony.Mms.Part._ID"
        int seqOrder "Telephony.Mms.Part.SEQ"
        string contentType "Normalized lowercase MIME"
        string payloadSha256 "64-hex SHA-256 of streamed part"
        long byteSize
        long createdAt "EpochMillis (INTEGER ms)"
    }

    ClassificationResult {
        long messageMetaId PK, FK
        string category "Personal, Transactions, Promotions, Spam, Unknown"
        float confidence
        string ruleId
        int rulePackVersion
        long classifiedAt "EpochMillis (INTEGER ms)"
    }

    OtpRecord {
        long id PK
        long messageMetaId UK, FK
        string serviceName
        long expiresAt "EpochMillis (INTEGER ms)"
        long autoDeleteAfterAt "EpochMillis (0L if off)"
        long createdAt "EpochMillis (INTEGER ms)"
    }

    SpamRecord {
        long id PK
        long messageMetaId UK, FK
        string detectionReason
        long retentionExpiresAt "EpochMillis (0L if cleanup off)"
        long createdAt "EpochMillis (INTEGER ms)"
    }

    Label {
        long id PK
        string code UK
        string displayName
    }

    MessageLabel {
        long messageMetaId PK, FK
        long labelId PK, FK
    }

    Reminder {
        long id PK
        long sourceMessageMetaId FK
        string reminderType
        long dueAt "EpochMillis (INTEGER ms)"
        string status
        long createdAt "EpochMillis (INTEGER ms)"
        long updatedAt "EpochMillis (INTEGER ms)"
    }

    FinancialTransaction {
        long id PK
        long sourceMessageMetaId FK
        string institution
        string direction "CREDIT or DEBIT"
        long amountMinorUnits
        string currencyCode
        long occurredAt "EpochMillis (INTEGER ms)"
        long createdAt "EpochMillis (INTEGER ms)"
    }
```

### 2.2 MMS Transfer & Attachment Sync Tables (`mms_message_meta` & `mms_attachment_meta`)

```mermaid
erDiagram
    MMS_MESSAGE_META ||--o{ MMS_ATTACHMENT_META : "has parts"

    MMS_MESSAGE_META {
        long id PK
        long provider_mms_id UK "References Telephony.Mms._ID"
        long thread_id "Indexed"
        int subscription_id "SIM subId"
        string direction "INBOUND | OUTBOUND"
        string transfer_state "QUEUED | STAGED_IN_FLIGHT | SENT | DELIVERED | DOWNLOADED | FAILED_RETRYABLE | FAILED_PERMANENT"
        string failure_reason "Mapped from SmsManager.MMS_ERROR_*"
        int raw_error_code
        long message_size_bytes
        int part_count
        boolean is_group_mms
        string transaction_id "Indexed"
        long created_at_millis
        long updated_at_millis
    }

    MMS_ATTACHMENT_META {
        long id PK
        long provider_mms_id FK "ON DELETE CASCADE"
        long provider_part_id UK "References Telephony.Mms.Part._ID"
        string mime_type "e.g., image/jpeg, text/x-vCard, audio/amr"
        long size_bytes
    }
```

Deleting or superseding an MMS (such as replacing an inbound `M-Notification.ind` row with the downloaded `M-Retrieve.conf` row) cascades cleanly to `mms_attachment_meta`.

---

## 3. `EpochMillis` Persistence Contract on `MessageMeta`

### 3.1 Column Representation & Room Type Conversion
All timestamps on `MessageMeta` (`receivedAt`, `sentAt`, `deletedToRecycleBinAt`, `createdAt`, `updatedAt`) are typed in Kotlin as `@JvmInline value class EpochMillis(val value: Long)` (from `:core:telephony`) and stored in SQLite/SQLCipher as `INTEGER NOT NULL` in **Unix epoch milliseconds**:

```kotlin
object EpochMillisConverters {
    @TypeConverter
    fun fromEpochMillis(timestamp: EpochMillis): Long = timestamp.value

    @TypeConverter
    fun toEpochMillis(rawMillis: Long): EpochMillis = EpochMillis(rawMillis)
}
```

> **Note on Room + Kotlin `@JvmInline value class`:** Room persists `EpochMillis` directly as a non-null `INTEGER` column via its underlying `Long` representation or explicit `@TypeConverter` functions without boxing overhead on hot query paths.

### 3.2 Ingress Normalization (`Telephony` $\rightarrow$ `MessageMeta`)
Android's `SmsProvider` and `MmsProvider` use different units for `DATE` and `DATE_SENT`:

| Provider Source | Raw Column Units | Ingress Conversion Rule (`:core:telephony`) | Persisted `MessageMeta` Value |
|---|---|---|---|
| `content://sms` (`Sms.DATE`, `Sms.DATE_SENT`) | Milliseconds (`SmsProvider.java:L783`) | `EpochMillis.fromSmsProvider(raw)` (unmodified `Long`) | Exact epoch milliseconds |
| `content://mms` (`Mms.DATE`, `Mms.DATE_SENT`) with `1 <= raw < 10_000_000_000L` | Whole seconds (`MmsProvider.java:L479`) | `EpochMillis.fromMmsProvider(raw)` $\rightarrow$ `raw * 1000L` | Second-aligned epoch milliseconds (matches `MmsSmsProvider.java:L1004-L1007` `normalized_date`) |
| `content://mms` with `raw == 0L` (e.g., absent `DATE_SENT`) | Sentinel `0` | `EpochMillis.fromMmsProvider(0L)` $\rightarrow$ `EpochMillis.ZERO` (`0L`) | `0` (`INTEGER NOT NULL DEFAULT 0`) |
| `content://mms` with `raw >= 10_000_000_000L` (legacy/OEM ms row) | Milliseconds | Guard skips `* 1000L` $\rightarrow$ `EpochMillis(raw)` | Exact epoch milliseconds (no overflow or $1000\times$ inflation) |

### 3.3 Egress Conversion (`MessageMeta` $\rightarrow$ `Telephony`)
When inserting or restoring messages into the system Telephony provider:
- **`content://sms`:** Persist `receivedAt.value` and `sentAt.value` directly in milliseconds (`ContentValues.putSmsTimestamps`).
- **`content://mms`:** Divide `EpochMillis` by `1000L` via `EpochMillis.toMmsProviderSeconds()` (`ContentValues.putMmsDate` / `putMmsDateSent`) so `Mms.DATE` and `Mms.DATE_SENT` are stored in whole epoch seconds matching `MmsProvider.java:L479`. `EpochMillis.ZERO` (`0L`) writes `0L`.

### 3.4 Required Indexes, Constraints, Sorting & Retention Queries on `MessageMeta`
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
   - `INDEX index_message_meta_restore_fingerprint ON message_meta(restore_fingerprint)` indexes cached canonical `RestoreFingerprint` values (`restore-fingerprint:v1:sms` and `restore-fingerprint:v1:mms`) to accelerate 100k-message restore merges.
