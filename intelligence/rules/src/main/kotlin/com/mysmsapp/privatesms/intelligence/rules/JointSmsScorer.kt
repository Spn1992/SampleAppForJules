package com.mysmsapp.privatesms.intelligence.rules

import com.mysmsapp.privatesms.core.common.OtpCodeExtractor
import com.mysmsapp.privatesms.core.logging.DiagnosticLogger
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.PhishingBanner
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.ScopedMoveRule
import com.mysmsapp.privatesms.core.model.SenderKind
import com.mysmsapp.privatesms.core.model.SingleMessageOverride
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TraiHeaderInfo
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.core.model.VerifiedAnchorType
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import java.util.Locale
import kotlin.math.abs

/**
 * Deterministic on-device joint scorer combining TRAI header suffix priors,
 * positive transactional anchors (with anchor locking against trailing EMI/T&C footers),
 * BFSI solicitation intent detection, -P phishing protection, and scoped user Move rules.
 */
@Suppress("TooManyFunctions")
class JointSmsScorer(
    private val rulePack: CompiledRulePack = RulePackLoader.loadDefault(),
    private val diagnosticLogger: DiagnosticLogger? = null,
) {
    private data class AnchorEvaluation(
        val verifiedAnchor: VerifiedAnchorType? = null,
        val anchorLocked: Boolean = false,
        val txScoreDelta: Double = 0.0,
        val winningRuleId: String? = null,
        val winningSummary: String? = null,
    )

    private data class UserOverrideEvaluation(
        val category: SmsCategory,
        val customFolderName: String? = null,
        val winningRuleId: String,
        val winningSummary: String,
        val appliedScopedRule: ScopedMoveRule? = null,
        val appliedKeywordRuleId: String? = null,
        val safetyGuardTriggered: Boolean = false,
        val safetyGuardSource: String = "sender rule",
        val hasUserRule: Boolean = false,
    )

    @Suppress("LongParameterList")
    private class ScoringState(
        val sms: IncomingSms,
        val header: TraiHeaderInfo,
        val priorRule: SuffixPriorRule,
        val isPromotionalCapped: Boolean,
        val phishingBanner: PhishingBanner?,
        val anchorEval: AnchorEvaluation,
        val clampedTxScore: Double,
        val clampedPromoScore: Double,
        val winningContentRuleId: String,
        val winningContentSummary: String,
        val baselineCategory: SmsCategory,
        val contentIntentLabels: Set<MessageLabel>,
    ) {
        fun buildWhyInfo(
            overrideEval: UserOverrideEvaluation,
            passbookEligible: Boolean,
            compactSummary: String,
        ): WhyIsThisHereInfo {
            val passbookNote =
                when {
                    phishingBanner != null -> "Blocked from Passbook (-P phishing guard)"
                    passbookEligible -> "Eligible for Passbook (verified ${anchorEval.verifiedAnchor?.displayName} anchor)"
                    overrideEval.category != SmsCategory.TRANSACTIONS -> "not added to Passbook"
                    else -> "Not added to Passbook (no debit/credit/refund anchor)"
                }
            val winningSignalSummary =
                if (overrideEval.safetyGuardTriggered) {
                    "${overrideEval.winningSummary} — protected from ${overrideEval.safetyGuardSource}"
                } else {
                    overrideEval.winningSummary
                }
            return WhyIsThisHereInfo(
                traiSuffix = header.suffix,
                traiSignalSummary = priorRule.signalDescription,
                traiPriorWeight = priorRule.transactionPrior,
                winningRuleId = overrideEval.winningRuleId,
                winningSignalSummary = winningSignalSummary,
                compactCardSummary = compactSummary,
                passbookNote = passbookNote,
                appliedScopedRule = overrideEval.appliedScopedRule,
                safetyGuardTriggered = overrideEval.safetyGuardTriggered,
                canEditRule = true,
            )
        }
    }

    init {
        TraiHeaderParser.parse("AX-WARMUP-S")
        SmsTemplateNormalizer.computeTemplateHash("warmup 1234 Rs. 10.00")
        OtpCodeExtractor.isOtpMessage("warmup")
        FailedTransactionGuardPolicy.evaluateLower("warmup", rulePack)
        SmsCategory.entries
        MessageLabel.entries
        VerifiedAnchorType.entries
        RuleScope.entries
        PhishingBanner(ruleId = "init", title = "", description = "")
    }

    fun classify(
        sms: IncomingSms,
        scopedRules: List<ScopedMoveRule> = emptyList(),
        singleMessageOverrides: Map<String, SingleMessageOverride> = emptyMap(),
        includeTemplateHash: Boolean = true,
        keywordRules: List<KeywordRuleMatchSpec> = emptyList(),
    ): ClassificationDecision {
        val scopedRulesBySender =
            if (scopedRules.isEmpty()) {
                emptyMap()
            } else {
                scopedRules.groupBy { it.normalizedSender.uppercase(Locale.ROOT) }
            }
        val compiledKeywordRules = KeywordSortingRuleMatcher.compile(keywordRules)
        return classifyInternal(
            sms = sms,
            scopedRulesBySender = scopedRulesBySender,
            singleMessageOverrides = singleMessageOverrides,
            compiledKeywordRules = compiledKeywordRules,
            includeTemplateHash = includeTemplateHash,
            logger = diagnosticLogger,
        )
    }

    fun classifyBatch(
        messages: List<IncomingSms>,
        scopedRules: List<ScopedMoveRule> = emptyList(),
        singleMessageOverrides: Map<String, SingleMessageOverride> = emptyMap(),
        includeTemplateHash: Boolean = true,
        keywordRules: List<KeywordRuleMatchSpec> = emptyList(),
    ): List<ClassificationDecision> {
        if (messages.isEmpty()) return emptyList()
        val logger = diagnosticLogger
        val startNanos = if (logger != null) System.nanoTime() else 0L
        val scopedRulesBySender =
            if (scopedRules.isEmpty()) {
                emptyMap()
            } else {
                scopedRules.groupBy { it.normalizedSender.uppercase(Locale.ROOT) }
            }
        val compiledKeywordRules = KeywordSortingRuleMatcher.compile(keywordRules)
        val decisions =
            messages.map { sms ->
                classifyInternal(
                    sms = sms,
                    scopedRulesBySender = scopedRulesBySender,
                    singleMessageOverrides = singleMessageOverrides,
                    compiledKeywordRules = compiledKeywordRules,
                    includeTemplateHash = includeTemplateHash,
                    logger = null,
                )
            }
        if (logger != null) {
            val perItemMicros = (System.nanoTime() - startNanos) / 1_000L / decisions.size
            val tailStart = (decisions.size - logger.maxClassificationEntries).coerceAtLeast(0)
            val tailDecisions = if (tailStart == 0) decisions else decisions.subList(tailStart, decisions.size)
            logger.recordClassificationBatch(tailDecisions, perItemMicros)
        }
        return decisions
    }

    val hasDiagnosticLogger: Boolean
        get() = diagnosticLogger != null

    /**
     * Lightweight Passbook gate checking whether [sms] should be excluded from Passbook extraction
     * (categorized as `PROMOTIONS` or `SPAM`, or flagged with a phishing banner) without computing
     * template hashes, label sets, user overrides, or `WhyIsThisHereInfo`.
     */
    fun shouldExcludeFromPassbook(sms: IncomingSms): Boolean {
        if (diagnosticLogger != null) {
            val decision = classify(sms, includeTemplateHash = false)
            return decision.category == SmsCategory.PROMOTIONS ||
                decision.category == SmsCategory.SPAM ||
                decision.phishingBanner != null
        }
        val header = TraiHeaderParser.parse(sms.sender)
        val priorRule = rulePack.config.suffixPriors[header.suffix] ?: DEFAULT_PRIOR_RULE
        if (priorRule.hardCapCategory == SmsCategory.PROMOTIONS) return true

        val lowerBody = sms.body.lowercase(Locale.ROOT)
        return shouldExcludeWithPreNormalizedContext(
            rawBody = sms.body,
            isSavedContact = sms.isSavedContact,
            header = header,
            priorRule = priorRule,
            lowerBody = lowerBody,
        )
    }

    /**
     * Overload of [shouldExcludeFromPassbook] reusing a caller-supplied pre-parsed [header] and
     * pre-lowercased [lowerBody] to avoid duplicate TRAI parsing and body lowercasing across
     * gating and extraction.
     */
    fun shouldExcludeFromPassbook(
        sms: IncomingSms,
        header: TraiHeaderInfo,
        lowerBody: String,
    ): Boolean {
        if (diagnosticLogger != null) {
            val decision = classify(sms, includeTemplateHash = false)
            return decision.category == SmsCategory.PROMOTIONS ||
                decision.category == SmsCategory.SPAM ||
                decision.phishingBanner != null
        }
        val priorRule = rulePack.config.suffixPriors[header.suffix] ?: DEFAULT_PRIOR_RULE
        if (priorRule.hardCapCategory == SmsCategory.PROMOTIONS) return true

        return shouldExcludeWithPreNormalizedContext(
            rawBody = sms.body,
            isSavedContact = sms.isSavedContact,
            header = header,
            priorRule = priorRule,
            lowerBody = lowerBody,
        )
    }

    /**
     * Allocation-free overload of [shouldExcludeFromPassbook] avoiding per-SMS [IncomingSms]
     * wrapper creation on the Passbook hot loop when no diagnostic logger is attached.
     */
    fun shouldExcludeFromPassbook(
        rawBody: String,
        header: TraiHeaderInfo,
        lowerBody: String,
        isSavedContact: Boolean = false,
    ): Boolean {
        if (diagnosticLogger != null) {
            return shouldExcludeFromPassbook(
                IncomingSms(
                    messageId = "",
                    sender = header.rawSender,
                    body = rawBody,
                    timestampEpochMs = 0L,
                    isSavedContact = isSavedContact,
                ),
                header = header,
                lowerBody = lowerBody,
            )
        }
        val priorRule = rulePack.config.suffixPriors[header.suffix] ?: DEFAULT_PRIOR_RULE
        if (priorRule.hardCapCategory == SmsCategory.PROMOTIONS) return true

        return shouldExcludeWithPreNormalizedContext(
            rawBody = rawBody,
            isSavedContact = isSavedContact,
            header = header,
            priorRule = priorRule,
            lowerBody = lowerBody,
        )
    }

    private fun shouldExcludeWithPreNormalizedContext(
        rawBody: String,
        isSavedContact: Boolean,
        header: TraiHeaderInfo,
        priorRule: SuffixPriorRule,
        lowerBody: String,
    ): Boolean {
        if (hasAnyPositiveAnchorMatch(rulePack, rawBody, lowerBody)) return false

        val promoDeltas =
            accumulatePromoScoreDeltas(rulePack.compiledBfsiRules, lowerBody)
                ?: accumulatePromoScoreDeltas(rulePack.compiledGeneralPromoRules, lowerBody)
        var txDelta = promoDeltas?.txDelta ?: 0.0
        val promoDelta = promoDeltas?.promoDelta ?: 0.0
        if (promoDeltas == null) {
            if (priorRule.promotionPrior.coerceIn(0.0, 1.0) < rulePack.config.promotionThreshold) {
                return false
            }
            txDelta = findFirstServiceWeight(rulePack.compiledServiceRules, lowerBody)
        }
        val clampedTxScore = (priorRule.transactionPrior + txDelta).coerceIn(0.0, 1.0)
        val clampedPromoScore = (priorRule.promotionPrior + promoDelta).coerceIn(0.0, 1.0)
        val baselineCategory = resolveBaselineCategory(isSavedContact, header, clampedTxScore, clampedPromoScore)
        return baselineCategory == SmsCategory.PROMOTIONS || baselineCategory == SmsCategory.SPAM
    }

    @Suppress("LongParameterList")
    private fun classifyInternal(
        sms: IncomingSms,
        scopedRulesBySender: Map<String, List<ScopedMoveRule>>,
        singleMessageOverrides: Map<String, SingleMessageOverride>,
        compiledKeywordRules: CompiledKeywordRuleMatcher,
        includeTemplateHash: Boolean,
        logger: DiagnosticLogger?,
    ): ClassificationDecision {
        val startNanos = if (logger != null) System.nanoTime() else 0L
        val header = TraiHeaderParser.parse(sms.sender)
        val priorRule = rulePack.config.suffixPriors[header.suffix] ?: DEFAULT_PRIOR_RULE
        var cachedTemplateHash: String? = null
        val getTemplateHash: () -> String = {
            cachedTemplateHash ?: SmsTemplateNormalizer.computeTemplateHash(sms.body).also { cachedTemplateHash = it }
        }

        val lowerBody = sms.body.lowercase(Locale.ROOT)
        val detectedLabels = LinkedHashSet<MessageLabel>(priorRule.autoLabels)
        val isPromotionalCapped = priorRule.hardCapCategory == SmsCategory.PROMOTIONS
        val phishingBanner =
            rulePack.compiledPhishingRules
                .takeIf { isPromotionalCapped }
                ?.firstOrNull { it.matcher.matchesLower(lowerBody) }
                ?.let { PhishingBanner(it.rule.id, it.rule.bannerTitle, it.rule.bannerDescription) }

        val anchorEval = evaluatePositiveAnchor(sms.body, lowerBody, isPromotionalCapped, detectedLabels)
        val contentEval =
            evaluateNonAnchoredContent(rulePack, lowerBody, anchorEval.anchorLocked, isPromotionalCapped, detectedLabels)

        val clampedTxScore = (priorRule.transactionPrior + anchorEval.txScoreDelta + contentEval.txScoreDelta).coerceIn(0.0, 1.0)
        val clampedPromoScore = (priorRule.promotionPrior + contentEval.promoScoreDelta).coerceIn(0.0, 1.0)
        val winningContentRuleId = contentEval.winningRuleId ?: anchorEval.winningRuleId ?: "prior.trai.${header.suffix.name.lowercase()}"
        val winningContentSummary = contentEval.winningSummary ?: anchorEval.winningSummary ?: priorRule.signalDescription
        val baselineCategory =
            when {
                isPromotionalCapped -> SmsCategory.PROMOTIONS
                anchorEval.anchorLocked -> SmsCategory.TRANSACTIONS
                else -> resolveBaselineCategory(sms.isSavedContact, header, clampedTxScore, clampedPromoScore)
            }
        val state =
            ScoringState(
                sms,
                header,
                priorRule,
                isPromotionalCapped,
                phishingBanner,
                anchorEval,
                clampedTxScore,
                clampedPromoScore,
                winningContentRuleId,
                winningContentSummary,
                baselineCategory,
                detectedLabels.toSet(),
            )
        val overrideEval =
            applyUserOverrides(
                state = state,
                lowerBody = lowerBody,
                scopedRulesBySender = scopedRulesBySender,
                singleMessageOverrides = singleMessageOverrides,
                compiledKeywordRules = compiledKeywordRules,
                getTemplateHash = getTemplateHash,
            )
        val finalTemplateHash =
            if (includeTemplateHash) getTemplateHash() else cachedTemplateHash.orEmpty()
        val decision = buildDecision(state, overrideEval, finalTemplateHash, lowerBody)
        logger?.recordClassification(decision, (System.nanoTime() - startNanos) / 1_000L)
        return decision
    }

    private fun buildDecision(
        state: ScoringState,
        overrideEval: UserOverrideEvaluation,
        finalTemplateHash: String,
        lowerBody: String,
    ): ClassificationDecision {
        val anchorEval = state.anchorEval
        val passbookEligible =
            !state.isPromotionalCapped &&
                state.phishingBanner == null &&
                overrideEval.category == SmsCategory.TRANSACTIONS &&
                anchorEval.verifiedAnchor?.isPassbookLedgerAnchor == true
        val compactSummary =
            buildCompactWhySummary(
                state = state,
                overrideEval = overrideEval,
                passbookEligible = passbookEligible,
                lowerBody = lowerBody,
            )
        val confidence =
            computeConfidence(
                overrideEval.category,
                state.clampedTxScore,
                state.clampedPromoScore,
                anchorEval.anchorLocked,
                state.isPromotionalCapped,
                overrideEval.hasUserRule,
            )
        val why = state.buildWhyInfo(overrideEval, passbookEligible, compactSummary)
        return ClassificationDecision(
            messageId = state.sms.messageId,
            category = overrideEval.category,
            customFolderName = overrideEval.customFolderName,
            labels = state.contentIntentLabels,
            transactionScore = state.clampedTxScore,
            promotionScore = state.clampedPromoScore,
            confidence = confidence,
            traiHeader = state.header,
            verifiedAnchor = anchorEval.verifiedAnchor,
            anchorLocked = anchorEval.anchorLocked,
            phishingBanner = state.phishingBanner,
            passbookEligible = passbookEligible,
            normalizedTemplateHash = finalTemplateHash,
            winningRuleId = overrideEval.winningRuleId,
            rulePackVersion = rulePack.config.version,
            whyIsThisHere = why,
            visibleInAllMessages = true,
        )
    }

    private fun evaluatePositiveAnchor(
        rawBody: String,
        lowerBody: String,
        isPromotionalCapped: Boolean,
        detectedLabels: MutableSet<MessageLabel>?,
    ): AnchorEvaluation {
        if (isPromotionalCapped) return AnchorEvaluation()
        val isConditionalOffer = rulePack.conditionalOfferExclusionMatcher.matchesLower(lowerBody)
        val matchedOtpAnchor =
            rulePack.compiledPositiveAnchors.firstOrNull { candidate ->
                candidate.rule.anchorType == VerifiedAnchorType.OTP &&
                    matchesPositiveAnchor(candidate, rawBody, lowerBody, isConditionalOffer)
            }
        val hasVerifiedOtpAnchor = matchedOtpAnchor != null
        val matchedAnchor =
            rulePack.compiledPositiveAnchors.firstOrNull { candidate ->
                candidate.rule.anchorType.isPassbookLedgerAnchor &&
                    matchesPositiveAnchor(candidate, rawBody, lowerBody, isConditionalOffer, hasVerifiedOtpAnchor)
            } ?: matchedOtpAnchor ?: rulePack.compiledPositiveAnchors.firstOrNull { candidate ->
                !candidate.rule.anchorType.isPassbookLedgerAnchor &&
                    candidate.rule.anchorType != VerifiedAnchorType.OTP &&
                    matchesPositiveAnchor(candidate, rawBody, lowerBody, isConditionalOffer, hasVerifiedOtpAnchor)
            } ?: return AnchorEvaluation()

        val failedGuardVerdict =
            if (matchedAnchor.rule.anchorType.isPassbookLedgerAnchor) {
                FailedTransactionGuardPolicy.evaluateLower(lowerBody, rulePack)
            } else {
                FailedTransactionGuardVerdict.NO_FAILURE_SIGNAL
            }
        return if (failedGuardVerdict.shouldBlockAsFailed) {
            detectedLabels?.add(MessageLabel.BANKING)
            detectedLabels?.add(MessageLabel.SECURITY_ALERT)
            AnchorEvaluation(
                verifiedAnchor = VerifiedAnchorType.SECURITY_ALERT,
                anchorLocked = true,
                txScoreDelta = matchedAnchor.rule.transactionWeight,
                winningRuleId = "${matchedAnchor.rule.id}.failed_alert",
                winningSummary = "Declined/Failed transaction alert (locked)",
            )
        } else {
            val effectiveAnchor =
                if (failedGuardVerdict.isReversalAfterFailure &&
                    matchedAnchor.rule.anchorType == VerifiedAnchorType.DEBIT
                ) {
                    findReversalCreditAnchor(rawBody, lowerBody, isConditionalOffer) ?: matchedAnchor
                } else {
                    matchedAnchor
                }
            detectedLabels?.addAll(effectiveAnchor.rule.labels)
            AnchorEvaluation(
                verifiedAnchor = effectiveAnchor.rule.anchorType,
                anchorLocked = true,
                txScoreDelta = effectiveAnchor.rule.transactionWeight,
                winningRuleId = effectiveAnchor.rule.id,
                winningSummary = "${effectiveAnchor.rule.summary} (locked)",
            )
        }
    }

    private fun findReversalCreditAnchor(
        rawBody: String,
        lowerBody: String,
        isConditionalOffer: Boolean,
    ): CompiledRulePack.CompiledPositiveAnchor? =
        rulePack.compiledPositiveAnchors.firstOrNull { candidate ->
            val type = candidate.rule.anchorType
            (type == VerifiedAnchorType.REFUND || type == VerifiedAnchorType.CREDIT) &&
                matchesPositiveAnchor(candidate, rawBody, lowerBody, isConditionalOffer)
        }

    private fun matchesPositiveAnchor(
        candidate: CompiledRulePack.CompiledPositiveAnchor,
        rawBody: String,
        lowerBody: String,
        isConditionalOffer: Boolean,
        hasVerifiedOtpAnchor: Boolean = false,
    ): Boolean {
        val anchorType = candidate.rule.anchorType
        if (hasVerifiedOtpAnchor && anchorType.isPassbookLedgerAnchor) return false
        val isFinancial = anchorType == VerifiedAnchorType.DEBIT || anchorType == VerifiedAnchorType.CREDIT
        if (isConditionalOffer && isFinancial) return false
        if (!candidate.matcher.matchesLower(lowerBody)) return false
        return anchorType != VerifiedAnchorType.OTP || OtpCodeExtractor.isOtpMessage(rawBody)
    }

    private fun resolveBaselineCategory(
        isSavedContact: Boolean,
        header: TraiHeaderInfo,
        clampedTxScore: Double,
        clampedPromoScore: Double,
    ): SmsCategory {
        val txThreshold = rulePack.config.transactionThreshold
        val promoThreshold = rulePack.config.promotionThreshold
        val isPersonalCandidate = isSavedContact || header.senderKind == SenderKind.PERSONAL_NUMBER
        val belowThresholds = clampedPromoScore < promoThreshold && clampedTxScore < txThreshold
        return when {
            header.suffix == TraiSuffix.G && clampedTxScore >= txThreshold -> SmsCategory.TRANSACTIONS
            isPersonalCandidate && belowThresholds -> SmsCategory.PERSONAL
            clampedPromoScore >= promoThreshold && clampedPromoScore > clampedTxScore -> SmsCategory.PROMOTIONS
            clampedTxScore >= txThreshold -> SmsCategory.TRANSACTIONS
            header.suffix == TraiSuffix.T || (header.suffix == TraiSuffix.S && clampedPromoScore < 0.30) -> SmsCategory.TRANSACTIONS
            else -> SmsCategory.GENERAL
        }
    }

    @Suppress("LongParameterList")
    private fun applyUserOverrides(
        state: ScoringState,
        lowerBody: String,
        scopedRulesBySender: Map<String, List<ScopedMoveRule>>,
        singleMessageOverrides: Map<String, SingleMessageOverride>,
        compiledKeywordRules: CompiledKeywordRuleMatcher,
        getTemplateHash: () -> String,
    ): UserOverrideEvaluation {
        val defaultEval =
            UserOverrideEvaluation(
                category = state.baselineCategory,
                winningRuleId = state.winningContentRuleId,
                winningSummary = state.winningContentSummary,
            )
        if (state.isPromotionalCapped) return defaultEval

        val singleOverride = singleMessageOverrides[state.sms.messageId]
        if (singleOverride != null) {
            return UserOverrideEvaluation(
                category = singleOverride.targetCategory,
                customFolderName = singleOverride.customFolderName,
                winningRuleId = "user.single_message_override",
                winningSummary = "Moved individually (Just this message)",
                hasUserRule = true,
            )
        }

        val senderRules = scopedRulesBySender[state.header.normalizedSender.uppercase(Locale.ROOT)].orEmpty()
        val scopedResult = evaluateScopedRules(state, senderRules, getTemplateHash)
        if (scopedResult != null) return scopedResult

        return evaluateKeywordRules(state, lowerBody, compiledKeywordRules) ?: defaultEval
    }

    private fun evaluateScopedRules(
        state: ScoringState,
        senderRules: List<ScopedMoveRule>,
        getTemplateHash: () -> String,
    ): UserOverrideEvaluation? {
        if (senderRules.isEmpty()) return null

        // Evaluate specific SIMILAR_MESSAGES rules before broader ALL_NON_OTP rules
        val matchingSimilarRule =
            senderRules.firstOrNull { rule ->
                rule.scope == RuleScope.SIMILAR_MESSAGES &&
                    rule.intentLabels == state.contentIntentLabels &&
                    rule.normalizedTemplateHash == getTemplateHash()
            }
        val candidateRule =
            matchingSimilarRule
                ?: senderRules.firstOrNull { it.scope == RuleScope.ALL_NON_OTP }
                ?: return null

        val wouldDemoteProtectedAnchor =
            candidateRule.targetCategory != SmsCategory.TRANSACTIONS &&
                state.anchorEval.verifiedAnchor?.isProtectedFromScopedDemotion == true
        if (wouldDemoteProtectedAnchor) {
            // Requirement 10: Non-overridable safety guard keeps critical alerts in Transactions
            return UserOverrideEvaluation(
                category = SmsCategory.TRANSACTIONS,
                winningRuleId = "${state.winningContentRuleId}.safety_guard",
                winningSummary = state.winningContentSummary,
                safetyGuardTriggered = true,
                safetyGuardSource = "sender rule",
            )
        }

        val ruleSummary =
            when (candidateRule.scope) {
                RuleScope.SIMILAR_MESSAGES ->
                    "Scoped rule: Only similar messages from ${candidateRule.displaySender}"
                RuleScope.ALL_NON_OTP ->
                    "Scoped rule: All non-OTP messages from ${candidateRule.displaySender}"
                RuleScope.JUST_THIS_MESSAGE ->
                    "Just this message"
            }
        return UserOverrideEvaluation(
            category = candidateRule.targetCategory,
            customFolderName = candidateRule.customFolderName,
            winningRuleId = candidateRule.ruleId,
            winningSummary = ruleSummary,
            appliedScopedRule = candidateRule,
            hasUserRule = true,
        )
    }

    private fun evaluateKeywordRules(
        state: ScoringState,
        lowerBody: String,
        compiledKeywordRules: CompiledKeywordRuleMatcher,
    ): UserOverrideEvaluation? {
        val matchedRule = compiledKeywordRules.findFirstMatchLower(lowerBody) ?: return null
        val wouldDemoteProtectedAnchor =
            matchedRule.targetCategory != SmsCategory.TRANSACTIONS &&
                state.anchorEval.verifiedAnchor?.isProtectedFromScopedDemotion == true
        if (wouldDemoteProtectedAnchor) {
            return UserOverrideEvaluation(
                category = SmsCategory.TRANSACTIONS,
                winningRuleId = "${state.winningContentRuleId}.safety_guard",
                winningSummary = state.winningContentSummary,
                safetyGuardTriggered = true,
                safetyGuardSource = "keyword rule",
            )
        }
        val targetLabel =
            matchedRule.customFolderName?.trim()?.takeIf { it.isNotEmpty() }
                ?: matchedRule.targetCategory.displayName
        return UserOverrideEvaluation(
            category = matchedRule.targetCategory,
            customFolderName = matchedRule.customFolderName,
            winningRuleId = matchedRule.ruleId,
            winningSummary = "Keyword sorting rule ($targetLabel)",
            appliedKeywordRuleId = matchedRule.ruleId,
            hasUserRule = true,
        )
    }

    private fun computeConfidence(
        category: SmsCategory,
        txScore: Double,
        promoScore: Double,
        anchorLocked: Boolean,
        isPromotionalCapped: Boolean,
        hasUserRule: Boolean,
    ): Double {
        if (hasUserRule) return 0.99
        if (isPromotionalCapped) return 0.98
        if (anchorLocked) return 0.96
        val margin = abs(txScore - promoScore)
        val base =
            when (category) {
                SmsCategory.TRANSACTIONS -> txScore
                SmsCategory.PROMOTIONS -> promoScore
                else -> 0.70
            }
        return ((base * 0.7) + (margin * 0.3)).coerceIn(0.50, 0.98)
    }

    private fun buildCompactWhySummary(
        state: ScoringState,
        overrideEval: UserOverrideEvaluation,
        passbookEligible: Boolean,
        lowerBody: String,
    ): String {
        val headerSuffix = state.header.suffix
        val headerPhrase =
            if (headerSuffix != TraiSuffix.NONE) {
                "Matched TRAI ${headerSuffix.suffixToken} header"
            } else {
                "Standard sender header"
            }
        val verifiedAnchor = state.anchorEval.verifiedAnchor
        val appliedScopedRule = overrideEval.appliedScopedRule
        return when {
            state.phishingBanner != null ->
                "$headerPhrase, capped to Promotions with phishing warning (not added to Passbook)"
            appliedScopedRule != null ->
                "$headerPhrase, moved by scoped rule: ${formatScopeSummary(appliedScopedRule)}"
            overrideEval.appliedKeywordRuleId != null ->
                "$headerPhrase, moved by ${overrideEval.winningSummary}"
            overrideEval.safetyGuardTriggered && verifiedAnchor != null ->
                "$headerPhrase, kept in Transactions by ${verifiedAnchor.displayName} safety guard"
            state.anchorEval.anchorLocked && verifiedAnchor != null ->
                formatAnchorSummary(headerPhrase, verifiedAnchor, lowerBody)
            overrideEval.category == SmsCategory.PROMOTIONS && headerSuffix == TraiSuffix.S ->
                "$headerPhrase, overridden by ${overrideEval.winningSummary} (not added to Passbook)"
            headerSuffix == TraiSuffix.G && overrideEval.category == SmsCategory.TRANSACTIONS ->
                "$headerPhrase, boosted to Transactions with Government label"
            else -> formatDefaultSummary(headerPhrase, overrideEval, passbookEligible)
        }
    }

    private fun formatDefaultSummary(
        headerPhrase: String,
        overrideEval: UserOverrideEvaluation,
        passbookEligible: Boolean,
    ): String {
        val passbookSuffix =
            if (!passbookEligible && overrideEval.category == SmsCategory.PROMOTIONS) {
                " (not added to Passbook)"
            } else {
                ""
            }
        return "$headerPhrase, ${overrideEval.winningSummary}$passbookSuffix"
    }

    private fun formatScopeSummary(rule: ScopedMoveRule): String =
        when (rule.scope) {
            RuleScope.SIMILAR_MESSAGES -> "Only similar messages from ${rule.displaySender}"
            RuleScope.ALL_NON_OTP -> "All non-OTP messages from ${rule.displaySender}"
            RuleScope.JUST_THIS_MESSAGE -> "Just this message"
        }

    private fun formatAnchorSummary(
        headerPhrase: String,
        verifiedAnchor: VerifiedAnchorType,
        lowerBody: String,
    ): String =
        if (rulePack.hasGeneralPromoMatch(lowerBody)) {
            "$headerPhrase, locked by ${verifiedAnchor.displayName} anchor (EMI/T&C footer ignored)"
        } else {
            "$headerPhrase, verified by ${verifiedAnchor.displayName} anchor"
        }

    companion object {
        private val DEFAULT_PRIOR_RULE =
            SuffixPriorRule(
                transactionPrior = 0.05,
                promotionPrior = 0.05,
                signalDescription = "No TRAI suffix (+0.05)",
            )
    }
}

private data class ContentEvaluation(
    val txScoreDelta: Double = 0.0,
    val promoScoreDelta: Double = 0.0,
    val winningRuleId: String? = null,
    val winningSummary: String? = null,
)

private val EMPTY_CONTENT_EVALUATION = ContentEvaluation()

private fun evaluateNonAnchoredContent(
    rulePack: CompiledRulePack,
    lowerBody: String,
    anchorLocked: Boolean,
    isPromotionalCapped: Boolean,
    detectedLabels: MutableSet<MessageLabel>?,
): ContentEvaluation {
    if (anchorLocked) return EMPTY_CONTENT_EVALUATION

    accumulateMatchingPromoRules(rulePack.compiledBfsiRules, lowerBody, detectedLabels)?.let { return it }
    accumulateMatchingPromoRules(rulePack.compiledGeneralPromoRules, lowerBody, detectedLabels)?.let { return it }

    if (!isPromotionalCapped) {
        val serviceRules = rulePack.compiledServiceRules
        for (i in 0 until serviceRules.size) {
            val matchedService = serviceRules[i]
            if (matchedService.matcher.matchesLower(lowerBody)) {
                detectedLabels?.addAll(matchedService.rule.labels)
                return ContentEvaluation(
                    txScoreDelta = matchedService.rule.transactionWeight,
                    winningRuleId = matchedService.rule.id,
                    winningSummary = matchedService.rule.summary,
                )
            }
        }
    }
    return EMPTY_CONTENT_EVALUATION
}

private fun accumulateMatchingPromoRules(
    rules: List<CompiledRulePack.CompiledPromoRule>,
    lowerBody: String,
    detectedLabels: MutableSet<MessageLabel>?,
): ContentEvaluation? {
    var primary: WeightedPromoRule? = null
    var txDelta = 0.0
    var promoDelta = 0.0
    for (i in 0 until rules.size) {
        val candidate = rules[i]
        if (candidate.matcher.matchesLower(lowerBody)) {
            val rule = candidate.rule
            if (primary == null) primary = rule
            promoDelta += rule.promotionWeight
            txDelta += rule.transactionPenalty
            detectedLabels?.addAll(rule.labels)
        }
    }
    val winning = primary ?: return null
    return ContentEvaluation(
        txScoreDelta = txDelta,
        promoScoreDelta = promoDelta,
        winningRuleId = winning.id,
        winningSummary = winning.summary,
    )
}

private class PromoScoreDeltas(
    val txDelta: Double,
    val promoDelta: Double,
)

private fun accumulatePromoScoreDeltas(
    rules: List<CompiledRulePack.CompiledPromoRule>,
    lowerBody: String,
): PromoScoreDeltas? {
    var matched = false
    var txDelta = 0.0
    var promoDelta = 0.0
    for (i in 0 until rules.size) {
        val candidate = rules[i]
        if (candidate.matcher.matchesLower(lowerBody)) {
            matched = true
            promoDelta += candidate.rule.promotionWeight
            txDelta += candidate.rule.transactionPenalty
        }
    }
    return if (matched) PromoScoreDeltas(txDelta = txDelta, promoDelta = promoDelta) else null
}

private fun findFirstServiceWeight(
    rules: List<CompiledRulePack.CompiledServiceRule>,
    lowerBody: String,
): Double {
    for (i in 0 until rules.size) {
        val candidate = rules[i]
        if (candidate.matcher.matchesLower(lowerBody)) {
            return candidate.rule.transactionWeight
        }
    }
    return 0.0
}

private fun hasAnyPositiveAnchorMatch(
    rulePack: CompiledRulePack,
    rawBody: String,
    lowerBody: String,
): Boolean {
    var conditionalOfferState = -1
    val anchors = rulePack.compiledPositiveAnchors
    for (i in 0 until anchors.size) {
        val candidate = anchors[i]
        val anchorType = candidate.rule.anchorType
        val isFinancial = anchorType == VerifiedAnchorType.DEBIT || anchorType == VerifiedAnchorType.CREDIT
        if (isFinancial && conditionalOfferState == 1) continue
        if (!candidate.matcher.matchesLower(lowerBody)) continue
        if (isFinancial) {
            conditionalOfferState = resolveConditionalOfferState(rulePack, lowerBody, conditionalOfferState)
            if (conditionalOfferState == 1) continue
        }
        if (anchorType != VerifiedAnchorType.OTP || OtpCodeExtractor.isOtpMessage(rawBody)) {
            return true
        }
    }
    return false
}

private fun resolveConditionalOfferState(
    rulePack: CompiledRulePack,
    lowerBody: String,
    currentState: Int,
): Int {
    if (currentState >= 0) return currentState
    return if (rulePack.conditionalOfferExclusionMatcher.matchesLower(lowerBody)) 1 else 0
}
