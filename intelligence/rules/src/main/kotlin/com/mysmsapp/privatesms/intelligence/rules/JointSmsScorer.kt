package com.mysmsapp.privatesms.intelligence.rules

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
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.core.model.VerifiedAnchorType
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import kotlin.math.abs

/**
 * Deterministic on-device joint scorer combining TRAI header suffix priors,
 * positive transactional anchors (with anchor locking against trailing EMI/T&C footers),
 * BFSI solicitation intent detection, -P phishing protection, and scoped user Move rules.
 */
class JointSmsScorer(
    private val rulePack: CompiledRulePack = RulePackLoader.loadDefault(),
    private val diagnosticLogger: DiagnosticLogger? = null,
) {
    init {
        TraiHeaderParser.parse("AX-WARMUP-S")
        SmsTemplateNormalizer.computeTemplateHash("warmup 1234 Rs. 10.00")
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
    ): ClassificationDecision {
        val startNanos = System.nanoTime()

        val header = TraiHeaderParser.parse(sms.sender)
        val templateHash = SmsTemplateNormalizer.computeTemplateHash(sms.body)
        val priorRule =
            rulePack.config.suffixPriors[header.suffix]
                ?: SuffixPriorRule(
                    transactionPrior = 0.05,
                    promotionPrior = 0.05,
                    signalDescription = "No TRAI suffix (+0.05)",
                )

        val detectedLabels = LinkedHashSet<MessageLabel>()
        detectedLabels.addAll(priorRule.autoLabels)

        var txScore = priorRule.transactionPrior
        var promoScore = priorRule.promotionPrior

        // 1. Check -P header hard cap & phishing mismatch FIRST (Requirement 2)
        val isPromotionalCapped = priorRule.hardCapCategory == SmsCategory.PROMOTIONS
        var phishingBanner: PhishingBanner? = null
        if (isPromotionalCapped) {
            val matchedPhishing =
                rulePack.compiledPhishingRules.firstOrNull {
                    it.regex.containsMatchIn(sms.body)
                }
            if (matchedPhishing != null) {
                phishingBanner =
                    PhishingBanner(
                        ruleId = matchedPhishing.rule.id,
                        title = matchedPhishing.rule.bannerTitle,
                        description = matchedPhishing.rule.bannerDescription,
                    )
            }
        }

        // 2. Evaluate positive transactional anchors BEFORE promotional tokens (Requirement 4 & 5)
        var verifiedAnchor: VerifiedAnchorType? = null
        var anchorLocked = false
        var winningContentRuleId = "prior.trai.${header.suffix.name.lowercase()}"
        var winningContentSummary = priorRule.signalDescription

        if (!isPromotionalCapped) {
            val isConditionalOffer = rulePack.conditionalOfferExclusionRegex.containsMatchIn(sms.body)
            val matchedAnchor =
                rulePack.compiledPositiveAnchors.firstOrNull { candidate ->
                    val skipFinancialFalsePositive =
                        isConditionalOffer &&
                            (
                                candidate.rule.anchorType == VerifiedAnchorType.DEBIT ||
                                    candidate.rule.anchorType == VerifiedAnchorType.CREDIT
                            )
                    !skipFinancialFalsePositive && candidate.regex.containsMatchIn(sms.body)
                }

            if (matchedAnchor != null) {
                val isFailedTxn =
                    rulePack.failedTxnRegex.containsMatchIn(sms.body) &&
                        matchedAnchor.rule.anchorType.isPassbookLedgerAnchor
                if (isFailedTxn) {
                    verifiedAnchor = VerifiedAnchorType.SECURITY_ALERT
                    detectedLabels.add(MessageLabel.BANKING)
                    detectedLabels.add(MessageLabel.SECURITY_ALERT)
                    txScore += matchedAnchor.rule.transactionWeight
                    anchorLocked = true
                    winningContentRuleId = "${matchedAnchor.rule.id}.failed_alert"
                    winningContentSummary = "Declined/Failed transaction alert (locked)"
                } else {
                    verifiedAnchor = matchedAnchor.rule.anchorType
                    detectedLabels.addAll(matchedAnchor.rule.labels)
                    txScore += matchedAnchor.rule.transactionWeight
                    anchorLocked = true
                    winningContentRuleId = matchedAnchor.rule.id
                    winningContentSummary = "${matchedAnchor.rule.summary} (locked)"
                }
            }
        }

        // 3. If NOT anchor-locked, evaluate service notices, BFSI solicitations, and promo rules (Requirement 5 & 6)
        if (!anchorLocked) {
            val matchedBfsi = rulePack.compiledBfsiRules.filter { it.regex.containsMatchIn(sms.body) }
            val matchedGeneralPromo =
                rulePack.compiledGeneralPromoRules.filter {
                    it.regex.containsMatchIn(sms.body)
                }

            if (matchedBfsi.isNotEmpty()) {
                for (m in matchedBfsi) {
                    promoScore += m.rule.promotionWeight
                    txScore += m.rule.transactionPenalty
                    detectedLabels.addAll(m.rule.labels)
                }
                val primary = matchedBfsi.first().rule
                winningContentRuleId = primary.id
                winningContentSummary = primary.summary
            } else if (matchedGeneralPromo.isNotEmpty()) {
                for (m in matchedGeneralPromo) {
                    promoScore += m.rule.promotionWeight
                    txScore += m.rule.transactionPenalty
                    detectedLabels.addAll(m.rule.labels)
                }
                val primary = matchedGeneralPromo.first().rule
                winningContentRuleId = primary.id
                winningContentSummary = primary.summary
            } else if (!isPromotionalCapped) {
                val matchedService =
                    rulePack.compiledServiceRules.firstOrNull {
                        it.regex.containsMatchIn(sms.body)
                    }
                if (matchedService != null) {
                    txScore += matchedService.rule.transactionWeight
                    detectedLabels.addAll(matchedService.rule.labels)
                    winningContentRuleId = matchedService.rule.id
                    winningContentSummary = matchedService.rule.summary
                }
            }
        }

        // 4. Determine baseline category from joint scores before user overrides
        val clampedTxScore = txScore.coerceIn(0.0, 1.0)
        val clampedPromoScore = promoScore.coerceIn(0.0, 1.0)

        var category: SmsCategory =
            when {
                isPromotionalCapped -> SmsCategory.PROMOTIONS
                anchorLocked -> SmsCategory.TRANSACTIONS
                header.suffix == TraiSuffix.G && clampedTxScore >= rulePack.config.transactionThreshold ->
                    SmsCategory.TRANSACTIONS
                (sms.isSavedContact || header.senderKind == SenderKind.PERSONAL_NUMBER) &&
                    clampedPromoScore < rulePack.config.promotionThreshold &&
                    clampedTxScore < rulePack.config.transactionThreshold ->
                    SmsCategory.PERSONAL
                clampedPromoScore >= rulePack.config.promotionThreshold && clampedPromoScore > clampedTxScore ->
                    SmsCategory.PROMOTIONS
                clampedTxScore >= rulePack.config.transactionThreshold ->
                    SmsCategory.TRANSACTIONS
                header.suffix == TraiSuffix.T ->
                    SmsCategory.TRANSACTIONS
                header.suffix == TraiSuffix.S && clampedPromoScore < 0.30 ->
                    SmsCategory.TRANSACTIONS
                else -> SmsCategory.GENERAL
            }

        var customFolderName: String? = null
        var winningRuleId = winningContentRuleId
        var appliedScopedRule: ScopedMoveRule? = null
        var safetyGuardTriggered = false

        // Intent labels derived strictly from content/header before user rule application (Requirement 9)
        val contentIntentLabels = detectedLabels.toSet()

        // 5. Evaluate single-message override ("Just this message") and scoped Move rules (Requirement 8, 9, 10)
        val singleOverride = singleMessageOverrides[sms.messageId]
        if (singleOverride != null && !isPromotionalCapped) {
            category = singleOverride.targetCategory
            customFolderName = singleOverride.customFolderName
            winningRuleId = "user.single_message_override"
            winningContentSummary = "Moved individually (Just this message)"
        } else if (!isPromotionalCapped) {
            val senderRules =
                scopedRules.filter {
                    it.normalizedSender.equals(header.normalizedSender, ignoreCase = true)
                }

            // Evaluate specific SIMILAR_MESSAGES rules before broader ALL_NON_OTP rules
            val matchingSimilarRule =
                senderRules
                    .filter { it.scope == RuleScope.SIMILAR_MESSAGES }
                    .firstOrNull { rule ->
                        matchesSimilarRule(rule, templateHash, contentIntentLabels)
                    }

            val candidateRule =
                matchingSimilarRule
                    ?: senderRules.firstOrNull { it.scope == RuleScope.ALL_NON_OTP }

            if (candidateRule != null) {
                val wouldDemoteProtectedAnchor =
                    candidateRule.targetCategory != SmsCategory.TRANSACTIONS &&
                        verifiedAnchor?.isProtectedFromScopedDemotion == true

                if (wouldDemoteProtectedAnchor) {
                    // Requirement 10: Non-overridable safety guard keeps critical alerts in Transactions
                    safetyGuardTriggered = true
                    category = SmsCategory.TRANSACTIONS
                    winningRuleId = "$winningContentRuleId.safety_guard"
                } else {
                    category = candidateRule.targetCategory
                    customFolderName = candidateRule.customFolderName
                    appliedScopedRule = candidateRule
                    winningRuleId = candidateRule.ruleId
                    winningContentSummary =
                        when (candidateRule.scope) {
                            RuleScope.SIMILAR_MESSAGES ->
                                "Scoped rule: Only similar messages from ${candidateRule.displaySender}"
                            RuleScope.ALL_NON_OTP ->
                                "Scoped rule: All non-OTP messages from ${candidateRule.displaySender}"
                            RuleScope.JUST_THIS_MESSAGE ->
                                "Just this message"
                        }
                }
            }
        }

        // 6. Passbook eligibility requires BOTH Transactions placement AND verified debit/credit/refund anchor (Requirement 7)
        val passbookEligible =
            !isPromotionalCapped &&
                phishingBanner == null &&
                category == SmsCategory.TRANSACTIONS &&
                verifiedAnchor?.isPassbookLedgerAnchor == true

        val passbookNote =
            when {
                phishingBanner != null -> "Blocked from Passbook (-P phishing guard)"
                passbookEligible -> "Eligible for Passbook (verified ${verifiedAnchor?.displayName} anchor)"
                category != SmsCategory.TRANSACTIONS -> "not added to Passbook"
                else -> "Not added to Passbook (no debit/credit/refund anchor)"
            }

        val compactSummary =
            buildCompactWhySummary(
                headerSuffix = header.suffix,
                category = category,
                verifiedAnchor = verifiedAnchor,
                anchorLocked = anchorLocked,
                phishingBanner = phishingBanner,
                appliedScopedRule = appliedScopedRule,
                safetyGuardTriggered = safetyGuardTriggered,
                winningContentSummary = winningContentSummary,
                passbookEligible = passbookEligible,
                body = sms.body,
            )

        val confidence =
            computeConfidence(
                category = category,
                txScore = clampedTxScore,
                promoScore = clampedPromoScore,
                anchorLocked = anchorLocked,
                isPromotionalCapped = isPromotionalCapped,
                hasUserRule = appliedScopedRule != null || singleOverride != null,
            )

        val decision =
            ClassificationDecision(
                messageId = sms.messageId,
                category = category,
                customFolderName = customFolderName,
                labels = detectedLabels.toSet(),
                transactionScore = clampedTxScore,
                promotionScore = clampedPromoScore,
                confidence = confidence,
                traiHeader = header,
                verifiedAnchor = verifiedAnchor,
                anchorLocked = anchorLocked,
                phishingBanner = phishingBanner,
                passbookEligible = passbookEligible,
                normalizedTemplateHash = templateHash,
                winningRuleId = winningRuleId,
                rulePackVersion = rulePack.config.version,
                whyIsThisHere =
                    WhyIsThisHereInfo(
                        traiSuffix = header.suffix,
                        traiSignalSummary = priorRule.signalDescription,
                        traiPriorWeight = priorRule.transactionPrior,
                        winningRuleId = winningRuleId,
                        winningSignalSummary =
                            if (safetyGuardTriggered) {
                                "$winningContentSummary — protected from sender rule"
                            } else {
                                winningContentSummary
                            },
                        compactCardSummary = compactSummary,
                        passbookNote = passbookNote,
                        appliedScopedRule = appliedScopedRule,
                        safetyGuardTriggered = safetyGuardTriggered,
                        canEditRule = true,
                    ),
                visibleInAllMessages = true,
            )

        val elapsedMicros = (System.nanoTime() - startNanos) / 1_000L
        diagnosticLogger?.recordClassification(decision, elapsedMicros)
        return decision
    }

    private fun matchesSimilarRule(
        rule: ScopedMoveRule,
        incomingTemplateHash: String,
        incomingLabels: Set<MessageLabel>,
    ): Boolean =
        rule.normalizedTemplateHash == incomingTemplateHash &&
            rule.intentLabels == incomingLabels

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
        headerSuffix: TraiSuffix,
        category: SmsCategory,
        verifiedAnchor: VerifiedAnchorType?,
        anchorLocked: Boolean,
        phishingBanner: PhishingBanner?,
        appliedScopedRule: ScopedMoveRule?,
        safetyGuardTriggered: Boolean,
        winningContentSummary: String,
        passbookEligible: Boolean,
        body: String,
    ): String {
        val headerPhrase =
            if (headerSuffix != TraiSuffix.NONE) {
                "Matched TRAI ${headerSuffix.suffixToken} header"
            } else {
                "Standard sender header"
            }

        if (phishingBanner != null) {
            return "$headerPhrase, capped to Promotions with phishing warning (not added to Passbook)"
        }

        if (appliedScopedRule != null) {
            val scopeText =
                when (appliedScopedRule.scope) {
                    RuleScope.SIMILAR_MESSAGES -> "Only similar messages from ${appliedScopedRule.displaySender}"
                    RuleScope.ALL_NON_OTP -> "All non-OTP messages from ${appliedScopedRule.displaySender}"
                    RuleScope.JUST_THIS_MESSAGE -> "Just this message"
                }
            return "$headerPhrase, moved by scoped rule: $scopeText"
        }

        if (safetyGuardTriggered && verifiedAnchor != null) {
            return "$headerPhrase, kept in Transactions by ${verifiedAnchor.displayName} safety guard"
        }

        if (anchorLocked && verifiedAnchor != null) {
            val hasFooterTerms = rulePack.compiledGeneralPromoRules.any { it.regex.containsMatchIn(body) }
            return if (hasFooterTerms) {
                "$headerPhrase, locked by ${verifiedAnchor.displayName} anchor (EMI/T&C footer ignored)"
            } else {
                "$headerPhrase, verified by ${verifiedAnchor.displayName} anchor"
            }
        }

        if (category == SmsCategory.PROMOTIONS && headerSuffix == TraiSuffix.S) {
            return "$headerPhrase, overridden by $winningContentSummary (not added to Passbook)"
        }

        if (headerSuffix == TraiSuffix.G && category == SmsCategory.TRANSACTIONS) {
            return "$headerPhrase, boosted to Transactions with Government label"
        }

        val passbookSuffix =
            if (!passbookEligible && category == SmsCategory.PROMOTIONS) {
                " (not added to Passbook)"
            } else {
                ""
            }
        return "$headerPhrase, $winningContentSummary$passbookSuffix"
    }
}
