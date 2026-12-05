# Encrypted Database Schema (`:core:database`)

`SmsAppDatabase` runs on Room + **SQLCipher** (`net.zetetic:sqlcipher-android`) using `SupportOpenHelperFactory`. The Android Telephony provider remains the source of truth for raw SMS messages; our encrypted database stores only derived classification metadata, scoped user rules (with SHA-256 normalized template hashes), and masked Passbook ledger entries.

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

## Privacy & Safety Invariants
1. **No Raw SMS Text in Audit or Rule Tables**: `scoped_move_rules` and `classification_audit_records` persist only rule IDs, numeric scores, intent label enums, and 64-character SHA-256 `normalizedTemplateHash` digests.
2. **No Whole-Sender Blanket Overrides**: `scoped_move_rules.scope` only accepts `SIMILAR_MESSAGES` or `ALL_NON_OTP`, both enforced with a non-overridable transactional safety guard in `:intelligence:rules`.
3. **Last-4 Account/Card Masking**: `passbook_entries.accountOrCardLast4` enforces `length <= 4`.
4. **All Messages Reachability**: `visibleInAllMessages` remains `true` across all category scoring and scoped `Move to` rules.
