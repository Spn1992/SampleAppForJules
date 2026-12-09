package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.PassbookEntry
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.model.VerifiedAnchorType
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import java.math.BigDecimal
import java.math.RoundingMode
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

/**
 * Extracts verified financial ledger entries for Passbook.
 *
 * Requirement 7: Strictly gates Passbook ingestion on BOTH:
 * 1. `Transactions` placement (`decision.category == SmsCategory.TRANSACTIONS` and `decision.passbookEligible`)
 * 2. A verified completed `DEBIT`, `CREDIT`, or `REFUND` anchor (`decision.verifiedAnchor`)
 * rather than account digits and rupee amounts alone.
 */
@Deprecated("Use PassbookIngestionPort instead")
class PassbookExtractor(
    scorer: JointSmsScorer = JointSmsScorer(),
    private val port: PassbookIngestionPort = PassbookIngestionPort(scorer = scorer),
) {

    fun evaluateAndExtract(sms: IncomingSms): PassbookEntry? =
        port.evaluateAndExtract(sms)

    fun extract(sms: IncomingSms, decision: ClassificationDecision): PassbookEntry? =
        port.extract(sms, decision)

    fun extractBatchDeduplicated(
        items: List<Pair<IncomingSms, ClassificationDecision>>
    ): List<PassbookEntry> = port.extractBatchDeduplicated(items)
}
