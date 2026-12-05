# Database Schema (`docs/DATABASE_SCHEMA.md`)

## Storage Architecture
- **Source of Truth for SMS**: Android Telephony provider; `sms_message_meta` retains stable `smsId` links so every message remains reachable in `All Messages`.
- **Encryption at Rest**: Room + SQLCipher (`net.zetetic:sqlcipher-android`) encrypted with a CSPRNG 256-bit key wrapped by an Android Keystore AES-256-GCM key (`setUserAuthenticationRequired(false)`).
- **Masking Invariant**: `FinancialAccountEntity`, `FinancialTransactionEntity`, and `SmartReminderEntity` validate `last4` (`^\d{4}$`) on construction; full PANs or bank account numbers are never stored.
- **Migrations**: Explicit Room migrations (`MIGRATION_1_2`); `fallbackToDestructiveMigration` is prohibited.

## Entity-Relationship Diagram

```mermaid
erDiagram
    SMS_MESSAGE_META ||--o{ FINANCIAL_TRANSACTION : "sourceSmsId"
    FINANCIAL_ACCOUNT ||--o{ FINANCIAL_TRANSACTION : "accountId"
    FINANCIAL_TRANSACTION ||--o| USER_TRANSACTION_OVERRIDE : "transactionId"
    FINANCIAL_TRANSACTION ||--o| SMART_REMINDER : "linkedTransactionId"

    SMS_MESSAGE_META {
        string smsId PK
        string senderAddress
        string previewBody
        long timestampEpochMillis
        int simSlot
        string category
    }

    FINANCIAL_ACCOUNT {
        string accountId PK
        string institution
        string displayName
        string accountKind "BANK_ACCOUNT | RUPAY_CREDIT_CARD | WALLET"
        string last4 "Strictly 4 digits"
        long reportedBalancePaise
        long availableCreditLimitPaise
        long cycleUpiSpendPaise
        long lastSmsTimestampMillis
        string lastSmsId
    }

    FINANCIAL_TRANSACTION {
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
        long scheduledDebitEpochMillis
        long occurredAtEpochMillis
        boolean userOverridden
    }

    USER_TRANSACTION_OVERRIDE {
        string transactionId PK
        string overriddenState
        string overriddenMerchantName
        long updatedAtEpochMillis
    }

    SMART_REMINDER {
        string reminderId PK
        string sourceSmsId
        string linkedTransactionId FK
        string title
        string provider
        long amountPaise
        long dueAtEpochMillis
        string umnOrMandateRef
        string accountLast4
        string state "ACTIVE | COMPLETED | EXPIRED | DISMISSED"
    }
```
