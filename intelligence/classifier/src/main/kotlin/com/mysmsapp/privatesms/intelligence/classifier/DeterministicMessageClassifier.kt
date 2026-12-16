package com.mysmsapp.privatesms.intelligence.classifier

import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.PhishingBanner
import com.mysmsapp.privatesms.core.model.ScopedMoveRule
import com.mysmsapp.privatesms.core.model.SingleMessageOverride
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import com.mysmsapp.privatesms.intelligence.scam.DeterministicScamDetector
import com.mysmsapp.privatesms.intelligence.scam.ScamEvaluationInput
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalBoundary
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Concrete deterministic offline classifier combining [JointSmsScorer] with
 * [ScamSignalBoundary] multi-signal scam heuristics.
 *
 * Upholds the Golden Rule (`SPEC.md` Section 4): always preserves `visibleInAllMessages = true`
 * and never drops or hides messages.
 */
@Singleton
class DeterministicMessageClassifier
    @Inject
    constructor(
        private val scorer: JointSmsScorer,
        private val scamDetector: ScamSignalBoundary,
    ) : MessageClassifierBoundary {
        constructor() : this(
            scorer = JointSmsScorer(),
            scamDetector = DeterministicScamDetector(),
        )

        override val moduleStatus: ClassificationStage = ClassificationStage.DETERMINISTIC_RULES_V1

        override fun classify(
            sms: IncomingSms,
            scopedRules: List<ScopedMoveRule>,
            singleMessageOverrides: Map<String, SingleMessageOverride>,
        ): ClassificationDecision {
            val baseDecision =
                scorer.classify(
                    sms = sms,
                    scopedRules = scopedRules,
                    singleMessageOverrides = singleMessageOverrides,
                )
            val scamResult =
                scamDetector.evaluate(
                    ScamEvaluationInput(
                        sender = sms.sender,
                        body = sms.body,
                    ),
                )
            if (!scamResult.isSuspicious || baseDecision.phishingBanner != null) {
                return baseDecision
            }
            return baseDecision.copy(
                phishingBanner =
                    PhishingBanner(
                        ruleId =
                            scamResult.signals
                                .firstOrNull()
                                ?.type
                                ?.name
                                ?: "SCAM_HEURISTIC_V1",
                        title = "Potential scam or phishing SMS",
                        description =
                            scamResult.summaryReason
                                ?: "Suspicious message detected. Verify sender before clicking links.",
                    ),
                passbookEligible = false,
            )
        }
    }
