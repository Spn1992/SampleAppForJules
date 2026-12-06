package com.mysmsapp.privatesms.core.database

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.PassbookEntry
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.ScopedMoveRule
import com.mysmsapp.privatesms.core.model.SingleMessageOverride
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.intelligence.rules.SmsTemplateNormalizer

/**
 * Replaces whole-sender overrides with scoped user Move rules (`SIMILAR_MESSAGES` or `ALL_NON_OTP`).
 * Stores only normalized sender headers, rule IDs, and SHA-256 normalized template hashes —
 * never raw SMS bodies, OTPs, or rupee amounts.
 */
@Entity(
    tableName = "scoped_move_rules",
    indices = [
        Index(value = ["normalizedSender"]),
        Index(value = ["normalizedSender", "scope", "scopedCompositeKey"], unique = true)
    ]
)
data class ScopedMoveRuleEntity(
    @PrimaryKey
    val ruleId: String,
    val normalizedSender: String,
    val displaySender: String,
    val scope: String,
    val targetCategory: String,
    val customFolderName: String?,
    val normalizedTemplateHash: String,
    val scopedCompositeKey: String,
    val intentLabelsCsv: String,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long
) {
    fun toModel(): ScopedMoveRule {
        val parsedScope = RuleScope.valueOf(scope)
        val parsedLabels = if (intentLabelsCsv.isBlank()) {
            emptySet()
        } else {
            intentLabelsCsv.split(",")
                .mapNotNull { token -> runCatching { MessageLabel.valueOf(token.trim()) }.getOrNull() }
                .toSet()
        }
        return ScopedMoveRule(
            ruleId = ruleId,
            normalizedSender = normalizedSender,
            displaySender = displaySender,
            scope = parsedScope,
            targetCategory = SmsCategory.valueOf(targetCategory),
            customFolderName = customFolderName,
            normalizedTemplateHash = normalizedTemplateHash,
            intentLabels = parsedLabels,
            createdAtEpochMs = createdAtEpochMs,
            updatedAtEpochMs = updatedAtEpochMs
        )
    }

    companion object {
        fun fromModel(rule: ScopedMoveRule): ScopedMoveRuleEntity {
            require(rule.scope == RuleScope.SIMILAR_MESSAGES || rule.scope == RuleScope.ALL_NON_OTP) {
                "Whole-sender rules are prohibited; only SIMILAR_MESSAGES and ALL_NON_OTP are persisted."
            }
            val canonicalLabelsCsv = rule.intentLabels
                .map { it.name }
                .sorted()
                .joinToString(",")
            val compositeKey = when (rule.scope) {
                RuleScope.SIMILAR_MESSAGES -> SmsTemplateNormalizer.computeScopedSimilarKey(
                    normalizedSender = rule.normalizedSender,
                    normalizedTemplateHash = rule.normalizedTemplateHash,
                    intentLabels = rule.intentLabels
                )
                RuleScope.ALL_NON_OTP -> "ALL_NON_OTP:${rule.normalizedSender}"
                RuleScope.JUST_THIS_MESSAGE -> error("Unreachable")
            }
            return ScopedMoveRuleEntity(
                ruleId = rule.ruleId,
                normalizedSender = rule.normalizedSender,
                displaySender = rule.displaySender,
                scope = rule.scope.name,
                targetCategory = rule.targetCategory.name,
                customFolderName = rule.customFolderName,
                normalizedTemplateHash = rule.normalizedTemplateHash,
                scopedCompositeKey = compositeKey,
                intentLabelsCsv = canonicalLabelsCsv,
                createdAtEpochMs = rule.createdAtEpochMs,
                updatedAtEpochMs = rule.updatedAtEpochMs
            )
        }
    }
}

@Entity(tableName = "single_message_overrides")
data class SingleMessageOverrideEntity(
    @PrimaryKey
    val messageId: String,
    val targetCategory: String,
    val customFolderName: String?,
    val updatedAtEpochMs: Long
) {
    fun toModel(): SingleMessageOverride = SingleMessageOverride(
        messageId = messageId,
        targetCategory = SmsCategory.valueOf(targetCategory),
        customFolderName = customFolderName,
        updatedAtEpochMs = updatedAtEpochMs
    )

    companion object {
        fun fromModel(override: SingleMessageOverride): SingleMessageOverrideEntity =
            SingleMessageOverrideEntity(
                messageId = override.messageId,
                targetCategory = override.targetCategory.name,
                customFolderName = override.customFolderName,
                updatedAtEpochMs = override.updatedAtEpochMs
            )
    }
}

/**
 * Privacy-safe classification decision record stored in SQLCipher.
 * Constraint 4: Records only rule IDs, scores, and normalized template hashes — never raw SMS text.
 */
@Entity(
    tableName = "classification_audit_records",
    indices = [
        Index(value = ["category"]),
        Index(value = ["normalizedTemplateHash"])
    ]
)
data class ClassificationAuditEntity(
    @PrimaryKey
    val messageId: String,
    val category: String,
    val customFolderName: String?,
    val labelsCsv: String,
    val transactionScore: Double,
    val promotionScore: Double,
    val confidence: Double,
    val traiSuffix: String,
    val traiPriorWeight: Double,
    val winningRuleId: String,
    val rulePackVersion: String,
    val normalizedTemplateHash: String,
    val phishingFlagged: Boolean,
    val passbookEligible: Boolean,
    val visibleInAllMessages: Boolean,
    val evaluatedAtEpochMs: Long
) {
    companion object {
        fun fromDecision(
            decision: ClassificationDecision,
            evaluatedAtEpochMs: Long
        ): ClassificationAuditEntity = ClassificationAuditEntity(
            messageId = decision.messageId,
            category = decision.category.name,
            customFolderName = decision.customFolderName,
            labelsCsv = decision.labels.map { it.name }.sorted().joinToString(","),
            transactionScore = decision.transactionScore,
            promotionScore = decision.promotionScore,
            confidence = decision.confidence,
            traiSuffix = decision.traiHeader.suffix.name,
            traiPriorWeight = decision.whyIsThisHere.traiPriorWeight,
            winningRuleId = decision.winningRuleId,
            rulePackVersion = decision.rulePackVersion,
            normalizedTemplateHash = decision.normalizedTemplateHash,
            phishingFlagged = decision.phishingBanner != null,
            passbookEligible = decision.passbookEligible,
            visibleInAllMessages = true,
            evaluatedAtEpochMs = evaluatedAtEpochMs
        )
    }
}

@Entity(
    tableName = "passbook_entries",
    indices = [
        Index(value = ["sourceMessageId"], unique = true),
        Index(value = ["deduplicationKey"], unique = true)
    ]
)
data class PassbookEntryEntity(
    @PrimaryKey
    val entryId: String,
    val sourceMessageId: String,
    val deduplicationKey: String,
    val senderHeader: String,
    val direction: String,
    val amountPaise: Long,
    val amountFormatted: String,
    val currency: String,
    val accountOrCardLast4: String?,
    val merchantOrPayee: String?,
    val availableBalancePaise: Long?,
    val referenceId: String?,
    val ruleId: String,
    val timestampEpochMs: Long
) {
    fun toModel(): PassbookEntry = PassbookEntry(
        entryId = entryId,
        sourceMessageId = sourceMessageId,
        senderHeader = senderHeader,
        direction = TransactionDirection.valueOf(direction),
        amountPaise = amountPaise,
        amountFormatted = amountFormatted,
        currency = currency,
        accountOrCardLast4 = accountOrCardLast4,
        merchantOrPayee = merchantOrPayee,
        availableBalancePaise = availableBalancePaise,
        referenceId = referenceId,
        deduplicationKey = deduplicationKey,
        ruleId = ruleId,
        timestampEpochMs = timestampEpochMs
    )

    companion object {
        fun fromModel(entry: PassbookEntry): PassbookEntryEntity {
            require(entry.accountOrCardLast4 == null || entry.accountOrCardLast4!!.length <= 4) {
                "Never store full card or account numbers in Passbook."
            }
            return PassbookEntryEntity(
                entryId = entry.entryId,
                sourceMessageId = entry.sourceMessageId,
                deduplicationKey = entry.deduplicationKey,
                senderHeader = entry.senderHeader,
                direction = entry.direction.name,
                amountPaise = entry.amountPaise,
                amountFormatted = entry.amountFormatted,
                currency = entry.currency,
                accountOrCardLast4 = entry.accountOrCardLast4,
                merchantOrPayee = entry.merchantOrPayee,
                availableBalancePaise = entry.availableBalancePaise,
                referenceId = entry.referenceId,
                ruleId = entry.ruleId,
                timestampEpochMs = entry.timestampEpochMs
            )
        }
    }
}
