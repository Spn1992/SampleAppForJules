# Database Schema & Timestamp Persistence (`:core:database`)

## 1. Architecture & Encryption Principles

Per `SPEC.md` Section 5.1 and Section 6:
1. **System Telephony provider is the source of truth for raw SMS/MMS messages** (`content://sms` and `content://mms`); `sms_message_meta` retains stable `smsId` links so every message remains reachable in `All Messages`.
2. **App database (`Room` + `SQLCipher`, `net.zetetic:sqlcipher-android`)** stores derived intelligence, metadata, user rules, reminders, multi-state Passbook finance records, and private app state encrypted at rest with a CSPRNG 256-bit key wrapped by an Android Keystore `AES-256-GCM` master key (`setUserAuthenticationRequired(false)` — never bound to biometric enrollment to prevent `KeyPermanentlyInvalidatedException` data loss).
3. **Strict `last4` masking invariant:** `FinancialAccountEntity`, `FinancialTransactionEntity`, and `SmartReminderEntity` validate `last4` (`^\d{4}$`) on construction; full PANs or bank account numbers are never stored.
4. **Plaintext message body minimization:** `MessageMeta` avoids duplicating plaintext SMS/MMS bodies across general analytics or logs; message text is accessed from the Telephony provider or indexed only where explicitly required (encrypted FTS virtual table, source SMS preview reference, and locked private conversations).
5. **Explicit migrations only:** Every schema version change ships a tested Room `Migration(startVersion, endVersion)` (e.g., `MIGRATION_1_2`); `fallbackToDestructiveMigration` is forbidden in release builds.

---

## 2. Entity-Relationship Diagram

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
    MessageMeta ||--o{ SmartReminder : "triggers"
    MessageMeta ||--o{ FinancialTransaction : "sources"
    FinancialAccount ||--o{ FinancialTransaction : "accountId"
    FinancialTransaction ||--o| UserTransactionOverride : "transactionId"
    FinancialTransaction ||--o| SmartReminder : "linkedTransactionId"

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
        string smsId UK "Stable SMS/MMS identifier"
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

    FinancialAccount {
        string accountId PK
        string institution
        string displayName
        string accountKind "BANK_ACCOUNT | RUPAY_CREDIT_CARD | WALLET"
        string last4 "Strictly 4 digits"
        long reportedBalancePaise
        long availableCreditLimitPaise
        long cycleUpiSpendPaise
        long lastSmsTimestampMillis "EpochMillis (INTEGER ms)"
        string lastSmsId
    }

    FinancialTransaction {
        string id PK
        string sourceSmsId FK
        string pairedSourceSmsId
        string accountId FK
        string counterpartyAccountId
        string last4 "Strictly 4 digits"
        string counterpartyLast4 "Strictly 4 digits"
        string state "POSTED_EXPENSE | UPCOMING_MANDATE | MANDATE_REGISTRATION | CREDIT_CARD_UPI_SPEND | INTERNAL_TRANSFER"
        string mandateStatus "NONE | OPEN | SUPERSEDED | EXPIRED"
        string supersededByTransactionId
        string matchedMandateId
        string umnOrMandateRef
        string rrn "12-digit UPI RRN"
        string merchantNormalized
        long amountPaise
        long maxMandateCapPaise
        long scheduledDebitEpochMillis "EpochMillis (INTEGER ms)"
        long occurredAtEpochMillis "EpochMillis (INTEGER ms)"
        boolean userOverridden
    }

    UserTransactionOverride {
        string transactionId PK, FK
        string overriddenState
        string overriddenMerchantName
        long updatedAtEpochMillis "EpochMillis (INTEGER ms)"
    }

    SmartReminder {
        string reminderId PK
        string sourceSmsId FK
        string linkedTransactionId FK
        string title
        string provider
        long amountPaise
        long dueAtEpochMillis "EpochMillis (INTEGER ms)"
        string umnOrMandateRef
        string accountLast4 "Strictly 4 digits"
        string state "ACTIVE | COMPLETED | EXPIRED | DISMISSED"
    }
```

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

---

## 4. Multi-State Passbook Ledger Persistence (`:core:database`)

- **`FinancialAccountEntity` (`financial_accounts`)**: Separates `BANK_ACCOUNT`, `RUPAY_CREDIT_CARD` (liability with `availableCreditLimitPaise` and `cycleUpiSpendPaise`), and `WALLET`, storing strictly masked `last4` digits and `lastSmsTimestampMillis` for `"as per last SMS on <date>"` disclosures.
- **`FinancialTransactionEntity` (`financial_transactions`)**: Persists the 5-state `FinancialTransactionState` (`POSTED_EXPENSE`, `UPCOMING_MANDATE`, `MANDATE_REGISTRATION`, `CREDIT_CARD_UPI_SPEND`, `INTERNAL_TRANSFER`), `MandateLifecycleStatus` (`NONE`, `OPEN`, `SUPERSEDED`, `EXPIRED`), `supersededByTransactionId`, `matchedMandateId`, `umnOrMandateRef`, 12-digit `rrn`, `merchantNormalized`, and `sourceSmsId` foreign key to `sms_message_meta`.
- **`UserTransactionOverrideEntity` (`user_transaction_overrides`)**: Stores local state reclassifications and merchant display overrides without mutating the underlying extracted SMS record.
- **`SmartReminderEntity` (`smart_reminders`)**: Syncs open 24-hour RBI AutoPay `UPCOMING_MANDATE` alerts into `:feature:reminders` and transitions them to `COMPLETED` or `EXPIRED`.
