package com.mysmsapp.privatesms.feature.blocking

import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.model.TraiDltHeaderParser
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.core.telephony.UnknownSenderQuarantineInput
import com.mysmsapp.privatesms.core.telephony.UnknownSenderQuarantinePolicy
import com.mysmsapp.privatesms.core.telephony.custody.OfflineUrlDetector
import com.mysmsapp.privatesms.core.telephony.custody.UnknownSenderQuarantineMode

enum class BlockingRuleSimulationVerdict {
    ALLOWED,
    BLOCKED_BY_RULE,
    QUARANTINED_UNKNOWN_SENDER,
}

enum class BlockingRuleBodyExemptionReason {
    NONE,
    SAVED_CONTACT,
    TRAI_TRANSACTIONAL,
    TRAI_SERVICE,
    TRAI_GOVERNMENT,
    TRAI_160_SERVICE_SERIES,
}

data class BlockingRuleSimulationSampleSms(
    val smsId: String,
    val senderAddress: String,
    val body: String,
    val timestampEpochMillis: Long,
    val storedCategory: String? = null,
)

data class BlockingRuleSimulationResult(
    val senderAddress: String,
    val messageBody: String,
    val verdict: BlockingRuleSimulationVerdict,
    val isTrustedSender: Boolean,
    val matchedTrustedSenderEntry: String?,
    val primaryMatchedRule: BlockRuleItem?,
    val additionalMatchedActiveRules: List<BlockRuleItem>,
    val matchingPausedRules: List<BlockRuleItem>,
    val bodyExemptionReason: BlockingRuleBodyExemptionReason,
    val unknownSenderMode: UnknownSenderQuarantineMode,
    val hasReadContactsPermission: Boolean,
    val isPhoneLookupCandidate: Boolean,
    val isSavedContact: Boolean,
    val hasOutboundParticipation: Boolean,
    val containsUrl: Boolean,
    val wouldQuarantineAsUnknownSender: Boolean,
    val storedSmsCategory: String? = null,
)

internal data class BlockingRuleSimulationInput(
    val senderAddress: String,
    val messageBody: String,
    val visibleRules: List<BlockRuleEntity>,
    val visibleTrustedSenders: List<String>,
    val unknownSenderMode: UnknownSenderQuarantineMode,
    val hasReadContactsPermission: Boolean,
    val isSavedContact: Boolean,
    val hasOutboundParticipation: Boolean,
    val storedSmsCategory: String? = null,
)

internal object BlockingRuleSimulatorEvaluator {
    private data class RuleMatchEvaluation(
        val primaryMatchedRule: BlockRuleItem?,
        val additionalMatchedActiveRules: List<BlockRuleItem>,
        val matchingPausedRules: List<BlockRuleItem>,
    )

    fun evaluate(input: BlockingRuleSimulationInput): BlockingRuleSimulationResult {
        val trimmedSender = input.senderAddress.trim()
        val trimmedBody = input.messageBody.trim()

        val compiledTrusted = TrustedSenderMatcher.compile(input.visibleTrustedSenders)
        val isTrusted = compiledTrusted.isTrusted(trimmedSender)
        val matchedTrustedEntry =
            if (isTrusted) {
                findMatchingTrustedSenderDisplay(trimmedSender, input.visibleTrustedSenders)
            } else {
                null
            }

        val bodyExemptionReason = resolveBodyExemptionReason(trimmedSender, input.isSavedContact)
        val ruleEvaluation = evaluateRuleMatches(input.visibleRules, trimmedSender, trimmedBody, input.isSavedContact)
        val isPhoneCandidate = UnknownSenderQuarantinePolicy.isPhoneLookupCandidate(trimmedSender)
        val containsUrl = OfflineUrlDetector.containsUrl(trimmedBody)
        val wouldQuarantineUnknown = evaluateUnknownSenderQuarantine(input, trimmedSender, trimmedBody, isTrusted)

        val verdict =
            when {
                isTrusted -> BlockingRuleSimulationVerdict.ALLOWED
                ruleEvaluation.primaryMatchedRule != null -> BlockingRuleSimulationVerdict.BLOCKED_BY_RULE
                wouldQuarantineUnknown -> BlockingRuleSimulationVerdict.QUARANTINED_UNKNOWN_SENDER
                else -> BlockingRuleSimulationVerdict.ALLOWED
            }

        return BlockingRuleSimulationResult(
            senderAddress = trimmedSender,
            messageBody = trimmedBody,
            verdict = verdict,
            isTrustedSender = isTrusted,
            matchedTrustedSenderEntry = matchedTrustedEntry,
            primaryMatchedRule = ruleEvaluation.primaryMatchedRule,
            additionalMatchedActiveRules = ruleEvaluation.additionalMatchedActiveRules,
            matchingPausedRules = ruleEvaluation.matchingPausedRules,
            bodyExemptionReason = bodyExemptionReason,
            unknownSenderMode = input.unknownSenderMode,
            hasReadContactsPermission = input.hasReadContactsPermission,
            isPhoneLookupCandidate = isPhoneCandidate,
            isSavedContact = input.isSavedContact,
            hasOutboundParticipation = input.hasOutboundParticipation,
            containsUrl = containsUrl,
            wouldQuarantineAsUnknownSender = wouldQuarantineUnknown,
            storedSmsCategory = input.storedSmsCategory,
        )
    }

    private fun evaluateRuleMatches(
        visibleRules: List<BlockRuleEntity>,
        trimmedSender: String,
        trimmedBody: String,
        isSavedContact: Boolean,
    ): RuleMatchEvaluation {
        val (enabledEntities, pausedEntities) = visibleRules.partition { it.isEnabled }
        val compiledEnabled = BlockRuleMatcher.compileRules(enabledEntities)
        val primaryMatchedEntity =
            BlockRuleMatcher.findMatchingRule(
                compiledRules = compiledEnabled,
                senderAddress = trimmedSender,
                messageBody = trimmedBody,
                isSavedContact = isSavedContact,
            )
        val additionalActive =
            enabledEntities
                .asSequence()
                .filter { entity -> entity.ruleId != primaryMatchedEntity?.ruleId }
                .filter { entity -> matchesSingleRule(entity, trimmedSender, trimmedBody, isSavedContact) }
                .mapNotNull { it.toDomainRuleOrNull() }
                .toList()
        val matchingPaused =
            pausedEntities
                .asSequence()
                .filter { entity ->
                    matchesSingleRule(entity.copy(isEnabled = true), trimmedSender, trimmedBody, isSavedContact)
                }.mapNotNull { it.toDomainRuleOrNull() }
                .toList()
        return RuleMatchEvaluation(
            primaryMatchedRule = primaryMatchedEntity?.toDomainRuleOrNull(),
            additionalMatchedActiveRules = additionalActive,
            matchingPausedRules = matchingPaused,
        )
    }

    private fun evaluateUnknownSenderQuarantine(
        input: BlockingRuleSimulationInput,
        trimmedSender: String,
        trimmedBody: String,
        isTrusted: Boolean,
    ): Boolean =
        UnknownSenderQuarantinePolicy.shouldQuarantine(
            UnknownSenderQuarantineInput(
                senderAddress = trimmedSender,
                quarantineUnknownSendersEnabled = input.unknownSenderMode.isEnabled,
                quarantineMode = input.unknownSenderMode,
                messageBody = trimmedBody,
                hasReadContactsPermission = input.hasReadContactsPermission,
                hasOutboundParticipation = input.hasOutboundParticipation,
                hasRestoredOverride = false,
                isVaultSuppressed = false,
                isTrustedSender = isTrusted,
                isSavedContact = input.isSavedContact,
            ),
        )

    private fun matchesSingleRule(
        entity: BlockRuleEntity,
        senderAddress: String,
        messageBody: String,
        isSavedContact: Boolean,
    ): Boolean {
        val singleCompiled = BlockRuleMatcher.compileRules(listOf(entity))
        return BlockRuleMatcher.findMatchingRule(
            compiledRules = singleCompiled,
            senderAddress = senderAddress,
            messageBody = messageBody,
            isSavedContact = isSavedContact,
        ) != null
    }

    private fun findMatchingTrustedSenderDisplay(
        senderAddress: String,
        trustedSenders: List<String>,
    ): String? =
        trustedSenders.firstOrNull { entry ->
            TrustedSenderMatcher.compile(listOf(entry)).isTrusted(senderAddress)
        }

    private val service160Regex = Regex("^(?:\\+?91[-\\s]?)?(160\\d{7})$")
    private val phoneStripRegex = Regex("[\\s()-]")

    private fun resolveBodyExemptionReason(
        senderAddress: String,
        isSavedContact: Boolean,
    ): BlockingRuleBodyExemptionReason {
        if (isSavedContact) return BlockingRuleBodyExemptionReason.SAVED_CONTACT
        if (senderAddress.isEmpty()) return BlockingRuleBodyExemptionReason.NONE
        val dltWithSuffix = TraiDltHeaderParser.parseDltWithSuffix(senderAddress)
        if (dltWithSuffix != null) {
            return when (dltWithSuffix.suffix) {
                TraiSuffix.T -> BlockingRuleBodyExemptionReason.TRAI_TRANSACTIONAL
                TraiSuffix.S -> BlockingRuleBodyExemptionReason.TRAI_SERVICE
                TraiSuffix.G -> BlockingRuleBodyExemptionReason.TRAI_GOVERNMENT
                else -> BlockingRuleBodyExemptionReason.NONE
            }
        }
        val compactPhone = senderAddress.replace(phoneStripRegex, "")
        if (service160Regex.matches(compactPhone)) {
            return BlockingRuleBodyExemptionReason.TRAI_160_SERVICE_SERIES
        }
        return BlockingRuleBodyExemptionReason.NONE
    }

    private fun BlockRuleEntity.toDomainRuleOrNull(): BlockRuleItem? {
        val parsedKind = BlockingRuleKind.fromStorageType(ruleType) ?: return null
        return BlockRuleItem(
            ruleId = ruleId,
            type = parsedKind.legacyType,
            pattern = pattern,
            createdAtEpochMillis = createdAtEpochMillis,
            kind = parsedKind,
            isEnabled = isEnabled,
        )
    }
}
