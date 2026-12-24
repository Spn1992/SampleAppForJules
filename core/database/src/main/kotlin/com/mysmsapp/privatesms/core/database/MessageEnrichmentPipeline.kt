package com.mysmsapp.privatesms.core.database

import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.PhishingBanner
import com.mysmsapp.privatesms.core.model.VerifiedAnchorType
import com.mysmsapp.privatesms.intelligence.extractors.DeterministicOtpExtractor
import com.mysmsapp.privatesms.intelligence.extractors.OtpExtractorBoundary
import com.mysmsapp.privatesms.intelligence.scam.DeterministicScamDetector
import com.mysmsapp.privatesms.intelligence.scam.ScamEvaluationInput
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalBoundary

/**
 * Canonical on-device enrichment and artifact-persistence pipeline for SMS classification
 * decisions.
 *
 * Applies local scam/phishing detection, enforces the Passbook phishing guard, attaches
 * [MessageLabel.OTP] only when no phishing banner or locked non-OTP verified anchor is present,
 * sanitizes outbound messages, and persists enriched audit records while pruning scam-flagged
 * offers and Passbook rows.
 */
class MessageEnrichmentPipeline(
    private val classificationAuditDao: ClassificationAuditDao,
    private val extractedOfferDao: ExtractedOfferDao,
    private val passbookRepository: OfflinePassbookRepository,
    private val scamDetector: ScamSignalBoundary = DeterministicScamDetector(),
    private val otpExtractor: OtpExtractorBoundary = DeterministicOtpExtractor(),
) {
    fun sanitizeOutboundDecision(decision: ClassificationDecision): ClassificationDecision {
        val hasPhishing = decision.phishingBanner != null
        val hasOtp = MessageLabel.OTP in decision.labels
        return if (!hasPhishing && !hasOtp) {
            decision
        } else {
            decision.copy(
                phishingBanner = null,
                labels = decision.labels - MessageLabel.OTP,
            )
        }
    }

    fun enrichDecision(
        sms: IncomingSms,
        decision: ClassificationDecision,
    ): ClassificationDecision {
        var updated = decision
        if (updated.phishingBanner == null) {
            val scamResult =
                scamDetector.evaluate(
                    ScamEvaluationInput(
                        sender = sms.sender,
                        body = sms.body,
                    ),
                )
            if (scamResult.isSuspicious) {
                updated =
                    updated.copy(
                        phishingBanner =
                            PhishingBanner(
                                ruleId =
                                    scamResult.signals
                                        .firstOrNull()
                                        ?.type
                                        ?.name
                                        ?: SCAM_FALLBACK_RULE_ID,
                                title = SCAM_BANNER_TITLE,
                                description =
                                    scamResult.summaryReason
                                        ?: SCAM_BANNER_FALLBACK_DESCRIPTION,
                            ),
                        passbookEligible = false,
                        whyIsThisHere =
                            updated.whyIsThisHere.copy(
                                passbookNote = PASSBOOK_BLOCKED_PHISHING_NOTE,
                            ),
                    )
            }
        } else if (updated.passbookEligible) {
            updated =
                updated.copy(
                    passbookEligible = false,
                    whyIsThisHere =
                        updated.whyIsThisHere.copy(
                            passbookNote = PASSBOOK_BLOCKED_PHISHING_NOTE,
                        ),
                )
        }
        if (shouldAttachOtpLabel(updated, sms.body)) {
            updated = updated.copy(labels = updated.labels + MessageLabel.OTP)
        }
        return updated
    }

    private fun shouldAttachOtpLabel(
        decision: ClassificationDecision,
        body: String,
    ): Boolean {
        if (decision.phishingBanner != null || MessageLabel.OTP in decision.labels) return false
        val hasLockedNonOtpAnchor =
            decision.anchorLocked && decision.verifiedAnchor in NON_OTP_LOCKED_ANCHORS
        if (hasLockedNonOtpAnchor) return false
        return otpExtractor.extract(body) != null
    }

    suspend fun persistEnrichedEvaluationArtifacts(
        enrichedDecisions: List<ClassificationDecision>,
        scamFlaggedIds: List<String>,
        nowEpochMs: Long,
    ) {
        if (enrichedDecisions.isNotEmpty()) {
            classificationAuditDao.upsertAll(
                enrichedDecisions.map { decision ->
                    ClassificationAuditEntity.fromDecision(
                        decision = decision,
                        evaluatedAtEpochMs = nowEpochMs,
                    )
                },
            )
        }
        if (scamFlaggedIds.isNotEmpty()) {
            extractedOfferDao.syncExtractedOffersBatch(
                ineligibleSourceSmsIds = scamFlaggedIds,
                newOffers = emptyList(),
            )
            passbookRepository.deleteTransactionsBySourceSmsIds(scamFlaggedIds)
        }
    }

    companion object {
        const val SCAM_FALLBACK_RULE_ID = "SCAM_HEURISTIC_V1"
        const val SCAM_BANNER_TITLE = "Potential scam or phishing SMS"
        const val SCAM_BANNER_FALLBACK_DESCRIPTION =
            "Suspicious message detected. Verify sender before clicking links."
        const val PASSBOOK_BLOCKED_PHISHING_NOTE =
            "Blocked from Passbook (phishing guard)"

        private val NON_OTP_LOCKED_ANCHORS =
            setOf(
                VerifiedAnchorType.SECURITY_ALERT,
                VerifiedAnchorType.MANDATE,
                VerifiedAnchorType.BALANCE_UPDATE,
                VerifiedAnchorType.DELIVERY,
                VerifiedAnchorType.PNR_TRAVEL,
                VerifiedAnchorType.DEBIT,
                VerifiedAnchorType.CREDIT,
                VerifiedAnchorType.REFUND,
            )
    }
}
