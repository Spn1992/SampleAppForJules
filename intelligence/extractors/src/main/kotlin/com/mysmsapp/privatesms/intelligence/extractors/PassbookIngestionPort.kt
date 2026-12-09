package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.PassbookEntry
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.model.VerifiedAnchorType
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import com.rupeevault.privatesms.core.model.MonthlyPassbookSummary
import com.rupeevault.privatesms.core.model.SmsMessageRecord
import com.rupeevault.privatesms.core.model.UserTransactionOverride
import com.rupeevault.privatesms.intelligence.extractors.IndianFinancialSmsExtractor
import com.rupeevault.privatesms.intelligence.extractors.PassbookLedgerEngine
import java.math.BigDecimal
import java.math.RoundingMode
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Single Passbook ingestion facade backed by [PassbookLedgerEngine] and [JointSmsScorer].
 *
 * Unifies multi-state Passbook ledger computation with deterministic TRAI/anchor gating
 * so loan offers, credit-limit upgrades, and promotional alerts never pollute Passbook.
 */
@Singleton
class PassbookIngestionPort(
    private val scorer: JointSmsScorer,
    private val extractor: IndianFinancialSmsExtractor,
    private val ledgerEngine: PassbookLedgerEngine,
) {

    @Inject
    constructor() : this(
        scorer = JointSmsScorer(),
        extractor = IndianFinancialSmsExtractor(),
        ledgerEngine = PassbookLedgerEngine(),
    )

    constructor(scorer: JointSmsScorer) : this(
        scorer = scorer,
        extractor = IndianFinancialSmsExtractor(),
        ledgerEngine = PassbookLedgerEngine(),
    )

    constructor(ledgerEngine: PassbookLedgerEngine) : this(
        scorer = JointSmsScorer(),
        extractor = IndianFinancialSmsExtractor(),
        ledgerEngine = ledgerEngine,
    )

    fun processCorpus(
        messages: List<SmsMessageRecord>,
        userOverrides: Map<String, UserTransactionOverride> = emptyMap(),
        referenceTimeEpochMillis: Long? = null,
        monthLabelOverride: String? = null,
    ): MonthlyPassbookSummary = ledgerEngine.processCorpus(
        messages = messages,
        userOverrides = userOverrides,
        referenceTimeEpochMillis = referenceTimeEpochMillis,
        monthLabelOverride = monthLabelOverride,
    )

    fun evaluateAndExtract(sms: IncomingSms): PassbookEntry? {
        val decision = scorer.classify(sms)
        return extract(sms, decision)
    }

    fun extract(sms: IncomingSms, decision: ClassificationDecision): PassbookEntry? {
        if (decision.category != SmsCategory.TRANSACTIONS) return null
        if (!decision.passbookEligible) return null
        if (decision.phishingBanner != null) return null

        val direction = when (decision.verifiedAnchor) {
            VerifiedAnchorType.DEBIT -> TransactionDirection.DEBIT
            VerifiedAnchorType.CREDIT -> TransactionDirection.CREDIT
            VerifiedAnchorType.REFUND -> TransactionDirection.REFUND
            else -> return null
        }

        if (FAILED_TXN_REGEX.containsMatchIn(sms.body)) {
            return null
        }

        val ledgerTxn = extractor.extract(
            SmsMessageRecord(
                smsId = sms.messageId,
                senderAddress = sms.sender,
                body = sms.body,
                timestampEpochMillis = sms.timestampEpochMs,
            ),
        )

        val amountPaise = extractPrimaryTransactionAmountPaise(sms.body)
            ?: ledgerTxn?.amountPaise?.takeIf { it > 0L }
            ?: return null
        if (amountPaise <= 0L) return null

        val last4 = extractMaskedLast4(sms.body) ?: ledgerTxn?.last4
        val availableBalancePaise = extractAvailableBalancePaise(sms.body)
            ?: ledgerTxn?.reportedBalanceAfterPaise
        val referenceId = extractReferenceId(sms.body) ?: ledgerTxn?.rrn
        val merchant = extractMerchantOrPayee(sms.body, direction)
            ?: ledgerTxn?.merchantDisplayName?.takeIf { it.isNotBlank() }

        val bucketTenMin = sms.timestampEpochMs / 600_000L
        val dedupSeed = if (referenceId != null) {
            "ref|$direction|$amountPaise|${referenceId.uppercase(Locale.ROOT)}"
        } else {
            "msg|${sms.messageId}|${last4 ?: "none"}|$direction|$amountPaise|$bucketTenMin"
        }
        val dedupKey = sha256Short(dedupSeed)

        return PassbookEntry(
            entryId = "pb_${sms.messageId}",
            sourceMessageId = sms.messageId,
            senderHeader = decision.traiHeader.normalizedSender,
            direction = direction,
            amountPaise = amountPaise,
            amountFormatted = formatInrFromPaise(amountPaise),
            currency = "INR",
            accountOrCardLast4 = last4,
            merchantOrPayee = merchant,
            availableBalancePaise = availableBalancePaise,
            referenceId = referenceId,
            deduplicationKey = dedupKey,
            ruleId = decision.winningRuleId,
            timestampEpochMs = sms.timestampEpochMs,
        )
    }

    fun extractBatchDeduplicated(
        items: List<Pair<IncomingSms, ClassificationDecision>>,
    ): List<PassbookEntry> {
        val seenMessageIds = HashSet<String>()
        val seenDedupKeys = HashSet<String>()
        val result = ArrayList<PassbookEntry>()

        for ((sms, decision) in items) {
            if (!seenMessageIds.add(sms.messageId)) continue
            val entry = extract(sms, decision) ?: continue
            if (seenDedupKeys.add(entry.deduplicationKey)) {
                result.add(entry)
            }
        }
        return result
    }

    private fun extractPrimaryTransactionAmountPaise(body: String): Long? {
        for (regex in ANCHORED_AMOUNT_REGEXES) {
            val match = regex.find(body)
            if (match != null) {
                val parsed = parseRupeesToPaise(match.groupValues[1])
                if (parsed != null && parsed > 0L) {
                    return parsed
                }
            }
        }
        return null
    }

    private fun extractAvailableBalancePaise(body: String): Long? {
        val match = AVAILABLE_BALANCE_REGEX.find(body) ?: return null
        return parseRupeesToPaise(match.groupValues[1])
    }

    private fun extractMaskedLast4(body: String): String? {
        ACCOUNT_OR_CARD_LAST4_REGEX.find(body)?.let { return it.groupValues[1] }
        GENERIC_MASKED_LAST4_REGEX.find(body)?.let { return it.groupValues[1] }
        return null
    }

    private fun extractReferenceId(body: String): String? =
        REFERENCE_ID_REGEX.find(body)?.groupValues?.get(1)

    private fun extractMerchantOrPayee(body: String, direction: TransactionDirection): String? {
        val regex = when (direction) {
            TransactionDirection.DEBIT -> MERCHANT_DEBIT_REGEX
            TransactionDirection.CREDIT, TransactionDirection.REFUND -> MERCHANT_CREDIT_REGEX
        }
        val raw = regex.find(body)?.groupValues?.get(1)?.trim()?.trimEnd('.', ',', ';', '-')
        if (raw.isNullOrBlank()) return null
        return raw.take(40)
    }

    private fun parseRupeesToPaise(amountStr: String): Long? {
        val cleaned = amountStr.replace(",", "").trim()
        return try {
            BigDecimal(cleaned)
                .multiply(BigDecimal(100))
                .setScale(0, RoundingMode.HALF_UP)
                .longValueExact()
        } catch (_: NumberFormatException) {
            null
        } catch (_: ArithmeticException) {
            null
        }
    }

    private fun formatInrFromPaise(paise: Long): String {
        val rupees = BigDecimal.valueOf(paise, 2)
        return "INR ${rupees.toPlainString()}"
    }

    private fun sha256Short(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(StandardCharsets.UTF_8))
        return digest.take(16).joinToString("") { String.format(Locale.ROOT, "%02x", it) }
    }

    companion object {
        private val REGEX_OPTS = setOf(RegexOption.IGNORE_CASE)

        private val FAILED_TXN_REGEX = Regex(
            "\\b(?:failed|declined|unsuccessful|could\\s+not\\s+be\\s+processed|not\\s+processed|rejected)\\b",
            REGEX_OPTS,
        )

        private val ANCHORED_AMOUNT_REGEXES = listOf(
            Regex("\\bused\\s+for\\s+(?:rs\\.?|inr|₹)\\s*([\\d,]+(?:\\.\\d{1,2})?)", REGEX_OPTS),
            Regex("(?:rs\\.?|inr|₹)\\s*([\\d,]+(?:\\.\\d{1,2})?)\\s+(?:has\\s+been\\s+|is\\s+)?(?:debited|credited|withdrawn|deducted|spent|deposited|refunded|received\\s+in)\\b", REGEX_OPTS),
            Regex("\\b(?:debited|credited|withdrawn|deducted|deposited|refunded)\\s+(?:by|with|for|of)?\\s*(?:rs\\.?|inr|₹)\\s*([\\d,]+(?:\\.\\d{1,2})?)", REGEX_OPTS),
            Regex("\\b(?:refund|reversal|txn|transaction|purchase)\\s+of\\s+(?:rs\\.?|inr|₹)\\s*([\\d,]+(?:\\.\\d{1,2})?)", REGEX_OPTS),
            Regex("\\b(?:sent|paid)\\s+(?:rs\\.?|inr|₹)\\s*([\\d,]+(?:\\.\\d{1,2})?)", REGEX_OPTS),
        )

        private val AVAILABLE_BALANCE_REGEX = Regex(
            "\\b(?:available\\s+balance|avl\\.?\\s*bal(?:ance)?|clear\\s+bal(?:ance)?|updated\\s+bal(?:ance)?)[:\\s-]*(?:rs\\.?|inr|₹)\\s*([\\d,]+(?:\\.\\d{1,2})?)",
            REGEX_OPTS,
        )

        private val ACCOUNT_OR_CARD_LAST4_REGEX = Regex(
            "\\b(?:card|a/c|ac|acct|account)\\s*(?:no\\.?|ending(?:\\s+with)?|#)?\\s*[x*]*\\d*(\\d{4})\\b",
            REGEX_OPTS,
        )

        private val GENERIC_MASKED_LAST4_REGEX = Regex(
            "\\b[x*]{2,8}(\\d{4})\\b",
            REGEX_OPTS,
        )

        private val REFERENCE_ID_REGEX = Regex(
            "\\b(?:upi\\s*ref(?:\\s*no\\.?)?|utr|rrn|ref(?:\\s*no\\.?)?)[:\\s#-]+([A-Za-z0-9]{6,22})\\b",
            REGEX_OPTS,
        )

        private val MERCHANT_DEBIT_REGEX = Regex(
            "\\b(?:at|to)\\s+([A-Za-z0-9@_.\\s&-]{2,32}?)(?=\\s+(?:on\\b|via\\b|ref\\b|utr\\b|upi\\b|avl\\b|bal\\b|to\\s+check\\b|convert\\b|not\\s+you\\b|if\\s+not\\b|\\*t&c|t&c)|[.;]|$)",
            REGEX_OPTS,
        )

        private val MERCHANT_CREDIT_REGEX = Regex(
            "\\b(?:from|by)\\s+([A-Za-z0-9@_.\\s&-]{2,32}?)(?=\\s+(?:on\\b|via\\b|ref\\b|utr\\b|upi\\b|avl\\b|bal\\b|\\*t&c|t&c)|[.;]|$)",
            REGEX_OPTS,
        )
    }
}
