package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.intelligence.extractors.IndianFinancialSmsExtractor
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Explicit user-confirmed link between a refund/reversal credit and an original debit
 * (SMS-derived or manual cash expense), persisted locally in encrypted `AppMetadataDao`.
 */
data class RefundLink(
    val refundTransactionId: String,
    val debitTransactionId: String,
    val appliedAmountPaise: Long,
    val updatedAtEpochMillis: Long = 0L,
)

enum class RefundMatchReason {
    EXACT_RRN,
    SAME_ACCOUNT_LAST4,
    MERCHANT_MATCH,
    WITHIN_DATE_WINDOW,
    AMOUNT_MATCH,
    AMOUNT_WITHIN_REMAINING,
}

data class RefundMatchCandidate(
    val transaction: FinancialTransaction,
    val score: Int,
    val suggestedApplyAmountPaise: Long,
    val remainingDebitPaise: Long,
    val reasons: Set<RefundMatchReason>,
    val daysApart: Long,
)

/**
 * Per-transaction refund display metadata used by settled activity rows and badges.
 */
data class TransactionRefundDisplayInfo(
    val linkedDebitId: String? = null,
    val linkedDebitMerchant: String? = null,
    val appliedRefundPaise: Long = 0L,
    val isFullyAppliedRefundCredit: Boolean = false,
    val isUnlinkedRefundCredit: Boolean = false,
    val linkedRefundCount: Int = 0,
    val cappedRefundedPaise: Long = 0L,
    val netDebitSpendPaise: Long? = null,
)

/**
 * Pure on-device deterministic match ranker and helper utilities for linking refund credits
 * to original debits (and vice versa).
 *
 * Security guardrail: compares accounts strictly by masked `last4` values and never logs
 * merchant names, amounts, or SMS text.
 */
@Suppress("TooManyFunctions")
object PassbookRefundMatchRanker {
    const val REFUND_WINDOW_MAX_DAYS: Long = 45L
    const val MILLIS_PER_DAY: Long = 86_400_000L
    const val REFUND_WINDOW_MAX_MILLIS: Long = REFUND_WINDOW_MAX_DAYS * MILLIS_PER_DAY
    const val DEFAULT_MAX_SUGGESTIONS: Int = 3

    private const val SCORE_EXACT_RRN = 1000
    private const val SCORE_EXACT_MERCHANT = 300
    private const val SCORE_SUBSTRING_MERCHANT = 220
    private const val SCORE_MAX_TOKEN_MERCHANT = 200
    private const val SCORE_SAME_LAST4 = 200
    private const val SCORE_EXACT_AMOUNT = 180
    private const val SCORE_PARTIAL_AMOUNT = 100
    private const val SCORE_WINDOW_BASE = 150
    private const val SCORE_WINDOW_MAX_DECAY = 90
    private const val MIN_RRN_LENGTH = 6
    private const val MIN_SUBSTRING_LENGTH = 3

    private val NON_ALNUM_REGEX = Regex("[^a-z0-9\\s]+")
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val STOP_WORDS =
        setOf(
            "refund",
            "refunded",
            "reversal",
            "reversed",
            "rev",
            "chargeback",
            "cashback",
            "reimbursement",
            "reimbursed",
            "credit",
            "credited",
            "debit",
            "debited",
            "from",
            "to",
            "by",
            "for",
            "at",
            "on",
            "of",
            "in",
            "as",
            "the",
            "upi",
            "imps",
            "neft",
            "rtgs",
            "pos",
            "txn",
            "order",
            "payment",
            "payments",
            "pay",
            "pvt",
            "ltd",
            "private",
            "limited",
            "india",
        )

    fun hasMatchingCurrency(
        first: FinancialTransaction,
        second: FinancialTransaction,
    ): Boolean =
        InrCurrencyFormatter.normalizeCurrencyCode(first.currencyCode) ==
            InrCurrencyFormatter.normalizeCurrencyCode(second.currencyCode)

    fun isEligibleRefundDebit(txn: FinancialTransaction): Boolean = txn.countsTowardMonthlySpend && txn.amountPaise > 0L

    fun isEligibleRefundCredit(txn: FinancialTransaction): Boolean =
        txn.direction == TransactionDirection.CREDIT &&
            txn.state.countsTowardNetSpend &&
            txn.amountPaise > 0L

    fun isLikelyRefundCredit(
        txn: FinancialTransaction,
        excludedIncomeSmsIds: Set<String> = emptySet(),
    ): Boolean =
        isEligibleRefundCredit(txn) &&
            !countsTowardPassbookIncome(txn, excludedIncomeSmsIds)

    private data class DebitLinkLookup(
        val totalsByDebitId: Map<String, Long>,
        val alreadyLinkedDebitId: String?,
    )

    private data class NormalizedMerchantProfile(
        val tokens: List<String>,
        val joined: String,
        val tokenSet: Set<String>,
    ) {
        val isEmpty: Boolean
            get() = tokens.isEmpty()
    }

    private val EMPTY_MERCHANT_PROFILE =
        NormalizedMerchantProfile(
            tokens = emptyList(),
            joined = "",
            tokenSet = emptySet(),
        )

    fun linkedRefundTotalsByDebitId(refundLinks: List<RefundLink>): Map<String, Long> =
        linkedRefundTotalsByDebitId(refundLinks = refundLinks, excludingRefundId = null)

    internal fun linkedRefundTotalsByDebitId(
        refundLinks: List<RefundLink>,
        excludingRefundId: String?,
    ): Map<String, Long> = buildDebitLinkLookup(refundLinks, excludingRefundId).totalsByDebitId

    private fun buildDebitLinkLookup(
        refundLinks: List<RefundLink>,
        excludingRefundId: String?,
    ): DebitLinkLookup {
        if (refundLinks.isEmpty()) return DebitLinkLookup(emptyMap(), null)
        val totals = LinkedHashMap<String, Long>()
        var alreadyLinkedDebitId: String? = null
        refundLinks.forEach { link ->
            if (alreadyLinkedDebitId == null &&
                excludingRefundId != null &&
                link.refundTransactionId == excludingRefundId
            ) {
                alreadyLinkedDebitId = link.debitTransactionId
            }
            if (link.debitTransactionId.isNotBlank() &&
                link.refundTransactionId != excludingRefundId &&
                link.appliedAmountPaise > 0L
            ) {
                totals[link.debitTransactionId] =
                    (totals[link.debitTransactionId] ?: 0L) + link.appliedAmountPaise
            }
        }
        return DebitLinkLookup(
            totalsByDebitId = totals,
            alreadyLinkedDebitId = alreadyLinkedDebitId,
        )
    }

    private fun remainingUnrefundedPaise(
        debit: FinancialTransaction,
        linkedRefundTotalsByDebitId: Map<String, Long>,
    ): Long {
        if (debit.amountPaise <= 0L) return 0L
        val applied = linkedRefundTotalsByDebitId[debit.id] ?: 0L
        return (debit.amountPaise - applied).coerceAtLeast(0L)
    }

    fun linkedRefundCreditIds(refundLinks: List<RefundLink>): Set<String> {
        if (refundLinks.isEmpty()) return emptySet()
        return refundLinks.mapNotNullTo(LinkedHashSet()) { link ->
            link.refundTransactionId.takeIf { it.isNotBlank() && link.appliedAmountPaise > 0L }
        }
    }

    fun remainingUnrefundedPaise(
        debit: FinancialTransaction,
        refundLinks: List<RefundLink>,
        excludingRefundId: String? = null,
    ): Long {
        if (debit.amountPaise <= 0L) return 0L
        var applied = 0L
        for (link in refundLinks) {
            if (link.debitTransactionId == debit.id &&
                link.refundTransactionId != excludingRefundId &&
                link.appliedAmountPaise > 0L
            ) {
                applied += link.appliedAmountPaise
            }
        }
        return (debit.amountPaise - applied).coerceAtLeast(0L)
    }

    fun rankCandidateDebitsForRefund(
        refund: FinancialTransaction,
        allTransactions: List<FinancialTransaction>,
        existingLinks: List<RefundLink>,
        maxSuggestions: Int = DEFAULT_MAX_SUGGESTIONS,
    ): List<RefundMatchCandidate> {
        if (!isEligibleRefundCredit(refund)) return emptyList()
        val linkLookup = buildDebitLinkLookup(existingLinks, excludingRefundId = refund.id)
        return rankCandidateDebitsForRefund(
            refund = refund,
            allTransactions = allTransactions,
            linkLookup = linkLookup,
            maxSuggestions = maxSuggestions,
        )
    }

    private fun rankCandidateDebitsForRefund(
        refund: FinancialTransaction,
        allTransactions: List<FinancialTransaction>,
        linkLookup: DebitLinkLookup,
        maxSuggestions: Int,
    ): List<RefundMatchCandidate> {
        val alreadyLinkedDebitId = linkLookup.alreadyLinkedDebitId
        val linkedTotalsByDebitId = linkLookup.totalsByDebitId
        val refundMerchantProfile = buildMerchantProfile(refund)
        val candidates =
            allTransactions.mapNotNull { debit ->
                if (!isEligibleRefundDebit(debit) || debit.id == refund.id || debit.id == alreadyLinkedDebitId) {
                    return@mapNotNull null
                }
                if (!hasMatchingCurrency(debit, refund)) return@mapNotNull null
                val remaining = remainingUnrefundedPaise(debit, linkedTotalsByDebitId)
                if (remaining <= 0L) return@mapNotNull null
                scorePair(
                    debit = debit,
                    refund = refund,
                    candidateTransaction = debit,
                    remainingDebitPaise = remaining,
                    refundMerchantProfile = refundMerchantProfile,
                )
            }
        return candidates
            .sortedWith(CANDIDATE_COMPARATOR)
            .take(maxSuggestions.coerceAtLeast(1))
    }

    fun rankCandidateRefundsForDebit(
        debit: FinancialTransaction,
        allTransactions: List<FinancialTransaction>,
        existingLinks: List<RefundLink>,
        maxSuggestions: Int = DEFAULT_MAX_SUGGESTIONS,
    ): List<RefundMatchCandidate> {
        if (!isEligibleRefundDebit(debit)) return emptyList()
        val remaining = remainingUnrefundedPaise(debit, existingLinks)
        if (remaining <= 0L) return emptyList()
        val linkedRefundIds = linkedRefundCreditIds(existingLinks)
        val debitMerchantProfile = buildMerchantProfile(debit)
        val candidates =
            allTransactions.mapNotNull { credit ->
                if (!isEligibleRefundCredit(credit) || credit.id == debit.id || credit.id in linkedRefundIds) {
                    return@mapNotNull null
                }
                if (!hasMatchingCurrency(debit, credit)) return@mapNotNull null
                scorePair(
                    debit = debit,
                    refund = credit,
                    candidateTransaction = credit,
                    remainingDebitPaise = remaining,
                    debitMerchantProfile = debitMerchantProfile,
                )
            }
        return candidates
            .sortedWith(CANDIDATE_COMPARATOR)
            .take(maxSuggestions.coerceAtLeast(1))
    }

    fun eligibleManualPickerCandidates(
        target: FinancialTransaction,
        allTransactions: List<FinancialTransaction>,
        existingLinks: List<RefundLink>,
    ): List<RefundMatchCandidate> =
        if (isEligibleRefundCredit(target)) {
            buildManualDebitCandidates(target, allTransactions, existingLinks)
        } else if (isEligibleRefundDebit(target)) {
            buildManualRefundCandidates(target, allTransactions, existingLinks)
        } else {
            emptyList()
        }

    fun buildDisplayInfoMap(
        transactions: List<FinancialTransaction>,
        refundLinks: List<RefundLink>,
        annotations: Map<String, TransactionAnnotation> = emptyMap(),
        excludedIncomeSmsIds: Set<String> = emptySet(),
    ): Map<String, TransactionRefundDisplayInfo> {
        if (transactions.isEmpty()) return emptyMap()
        val txnsById = transactions.associateBy { it.id }
        val linkByRefundId = refundLinks.associateBy { it.refundTransactionId }
        val linksByDebitId = refundLinks.groupBy { it.debitTransactionId }
        val result = LinkedHashMap<String, TransactionRefundDisplayInfo>()
        transactions.forEach { txn ->
            val info =
                computeDisplayInfoForTransaction(
                    txn = txn,
                    txnsById = txnsById,
                    linkByRefundId = linkByRefundId,
                    linksByDebitId = linksByDebitId,
                    annotation = annotations[txn.id],
                    excludedIncomeSmsIds = excludedIncomeSmsIds,
                )
            if (info != null) {
                result[txn.id] = info
            }
        }
        return result
    }

    @Suppress("LongParameterList")
    private fun computeDisplayInfoForTransaction(
        txn: FinancialTransaction,
        txnsById: Map<String, FinancialTransaction>,
        linkByRefundId: Map<String, RefundLink>,
        linksByDebitId: Map<String, List<RefundLink>>,
        annotation: TransactionAnnotation?,
        excludedIncomeSmsIds: Set<String>,
    ): TransactionRefundDisplayInfo? {
        if (isEligibleRefundCredit(txn)) {
            val link = linkByRefundId[txn.id]
            if (link != null) {
                val pairedDebit = txnsById[link.debitTransactionId]
                val fullyApplied = link.appliedAmountPaise >= txn.amountPaise
                return TransactionRefundDisplayInfo(
                    linkedDebitId = link.debitTransactionId,
                    linkedDebitMerchant = pairedDebit?.merchantDisplayName,
                    appliedRefundPaise = link.appliedAmountPaise,
                    isFullyAppliedRefundCredit = fullyApplied,
                    isUnlinkedRefundCredit = false,
                )
            }
            if (isLikelyRefundCredit(txn, excludedIncomeSmsIds)) {
                return TransactionRefundDisplayInfo(isUnlinkedRefundCredit = true)
            }
            return null
        }
        val debitLinks = linksByDebitId[txn.id].orEmpty()
        if (debitLinks.isEmpty()) return null
        val rawRefundTotal = debitLinks.sumOf { it.appliedAmountPaise.coerceAtLeast(0L) }
        val cappedRefund = rawRefundTotal.coerceIn(0L, txn.amountPaise.coerceAtLeast(0L))
        val netSpend = effectiveSpendPaise(txn, annotation, rawRefundTotal)
        return TransactionRefundDisplayInfo(
            linkedRefundCount = debitLinks.size,
            cappedRefundedPaise = cappedRefund,
            netDebitSpendPaise = netSpend,
        )
    }

    private fun buildManualDebitCandidates(
        refund: FinancialTransaction,
        allTransactions: List<FinancialTransaction>,
        existingLinks: List<RefundLink>,
    ): List<RefundMatchCandidate> {
        val linkLookup = buildDebitLinkLookup(existingLinks, excludingRefundId = refund.id)
        val ranked =
            rankCandidateDebitsForRefund(
                refund = refund,
                allTransactions = allTransactions,
                linkLookup = linkLookup,
                maxSuggestions = Int.MAX_VALUE,
            )
        val rankedIds = ranked.mapTo(HashSet()) { it.transaction.id }
        val alreadyLinkedDebitId = linkLookup.alreadyLinkedDebitId
        val linkedTotalsByDebitId = linkLookup.totalsByDebitId
        val remainder =
            allTransactions
                .asSequence()
                .filter { debit ->
                    isEligibleRefundDebit(debit) &&
                        debit.id != refund.id &&
                        debit.id != alreadyLinkedDebitId &&
                        debit.id !in rankedIds &&
                        hasMatchingCurrency(debit, refund)
                }.mapNotNull { debit ->
                    val remaining = remainingUnrefundedPaise(debit, linkedTotalsByDebitId)
                    if (remaining <= 0L) return@mapNotNull null
                    val daysApart = (refund.occurredAtEpochMillis - debit.occurredAtEpochMillis) / MILLIS_PER_DAY
                    RefundMatchCandidate(
                        transaction = debit,
                        score = 0,
                        suggestedApplyAmountPaise = minOf(refund.amountPaise, remaining),
                        remainingDebitPaise = remaining,
                        reasons = emptySet(),
                        daysApart = daysApart,
                    )
                }.sortedWith(MANUAL_REMAINDER_COMPARATOR)
                .toList()
        return ranked + remainder
    }

    private fun buildManualRefundCandidates(
        debit: FinancialTransaction,
        allTransactions: List<FinancialTransaction>,
        existingLinks: List<RefundLink>,
    ): List<RefundMatchCandidate> {
        val remaining = remainingUnrefundedPaise(debit, existingLinks)
        if (remaining <= 0L) return emptyList()
        val ranked =
            rankCandidateRefundsForDebit(
                debit = debit,
                allTransactions = allTransactions,
                existingLinks = existingLinks,
                maxSuggestions = Int.MAX_VALUE,
            )
        val rankedIds = ranked.mapTo(HashSet()) { it.transaction.id }
        val linkedRefundIds = linkedRefundCreditIds(existingLinks)
        val remainder =
            allTransactions
                .asSequence()
                .filter { credit ->
                    isEligibleRefundCredit(credit) &&
                        credit.id != debit.id &&
                        credit.id !in linkedRefundIds &&
                        credit.id !in rankedIds &&
                        hasMatchingCurrency(debit, credit)
                }.map { credit ->
                    val daysApart = (credit.occurredAtEpochMillis - debit.occurredAtEpochMillis) / MILLIS_PER_DAY
                    RefundMatchCandidate(
                        transaction = credit,
                        score = 0,
                        suggestedApplyAmountPaise = minOf(credit.amountPaise, remaining),
                        remainingDebitPaise = remaining,
                        reasons = emptySet(),
                        daysApart = daysApart,
                    )
                }.sortedWith(MANUAL_REMAINDER_COMPARATOR)
                .toList()
        return ranked + remainder
    }

    @Suppress("ReturnCount", "LongParameterList")
    private fun scorePair(
        debit: FinancialTransaction,
        refund: FinancialTransaction,
        candidateTransaction: FinancialTransaction,
        remainingDebitPaise: Long,
        debitMerchantProfile: NormalizedMerchantProfile? = null,
        refundMerchantProfile: NormalizedMerchantProfile? = null,
    ): RefundMatchCandidate? {
        if (!hasMatchingCurrency(debit, refund)) return null
        val reasons = LinkedHashSet<RefundMatchReason>()
        var score = 0

        val exactRrn = hasExactRrnMatch(debit, refund)
        if (exactRrn) {
            score += SCORE_EXACT_RRN
            reasons.add(RefundMatchReason.EXACT_RRN)
        }

        val deltaMillis = refund.occurredAtEpochMillis - debit.occurredAtEpochMillis
        val withinWindow = deltaMillis in 0L..REFUND_WINDOW_MAX_MILLIS
        val daysApart = deltaMillis / MILLIS_PER_DAY
        if (withinWindow) {
            score += SCORE_WINDOW_BASE - (daysApart * 2L).toInt().coerceAtMost(SCORE_WINDOW_MAX_DECAY)
            reasons.add(RefundMatchReason.WITHIN_DATE_WINDOW)
        } else if (!exactRrn) {
            return null
        }

        if (refund.amountPaise > remainingDebitPaise && !exactRrn) {
            return null
        }
        when {
            refund.amountPaise == remainingDebitPaise -> {
                score += SCORE_EXACT_AMOUNT
                reasons.add(RefundMatchReason.AMOUNT_MATCH)
            }
            refund.amountPaise < remainingDebitPaise -> {
                score += SCORE_PARTIAL_AMOUNT
                reasons.add(RefundMatchReason.AMOUNT_WITHIN_REMAINING)
            }
        }

        if (hasMatchingMaskedLast4(debit, refund)) {
            score += SCORE_SAME_LAST4
            reasons.add(RefundMatchReason.SAME_ACCOUNT_LAST4)
        }

        val merchantScore =
            computeMerchantSimilarityScore(debit, refund, debitMerchantProfile, refundMerchantProfile)
        if (merchantScore > 0) {
            score += merchantScore
            reasons.add(RefundMatchReason.MERCHANT_MATCH)
        }

        if (!hasStrongMatchSignal(exactRrn, reasons)) return null

        return RefundMatchCandidate(
            transaction = candidateTransaction,
            score = score,
            suggestedApplyAmountPaise = minOf(refund.amountPaise, remainingDebitPaise),
            remainingDebitPaise = remainingDebitPaise,
            reasons = reasons,
            daysApart = daysApart,
        )
    }

    private fun hasStrongMatchSignal(
        exactRrn: Boolean,
        reasons: Set<RefundMatchReason>,
    ): Boolean =
        exactRrn ||
            RefundMatchReason.MERCHANT_MATCH in reasons ||
            RefundMatchReason.SAME_ACCOUNT_LAST4 in reasons ||
            RefundMatchReason.AMOUNT_MATCH in reasons

    private fun hasExactRrnMatch(
        debit: FinancialTransaction,
        refund: FinancialTransaction,
    ): Boolean {
        val debitRrn = debit.rrn?.trim().orEmpty()
        val refundRrn = refund.rrn?.trim().orEmpty()
        return debitRrn.length >= MIN_RRN_LENGTH && debitRrn.equals(refundRrn, ignoreCase = true)
    }

    private fun hasMatchingMaskedLast4(
        debit: FinancialTransaction,
        refund: FinancialTransaction,
    ): Boolean =
        debit.last4 == refund.last4 &&
            debit.last4 != IndianFinancialSmsExtractor.UNKNOWN_LAST4

    internal fun normalizeMerchantTokens(txn: FinancialTransaction): List<String> {
        val raw =
            txn.merchantNormalized
                .ifBlank { txn.merchantDisplayName }
                .ifBlank { txn.merchantRaw }
                .lowercase(Locale.ROOT)
        val cleaned = NON_ALNUM_REGEX.replace(raw, " ").trim()
        if (cleaned.isEmpty()) return emptyList()
        return cleaned
            .split(WHITESPACE_REGEX)
            .filter { token -> token.length >= 2 && token !in STOP_WORDS }
            .distinct()
    }

    private fun buildMerchantProfile(txn: FinancialTransaction): NormalizedMerchantProfile {
        val tokens = normalizeMerchantTokens(txn)
        if (tokens.isEmpty()) return EMPTY_MERCHANT_PROFILE
        return NormalizedMerchantProfile(
            tokens = tokens,
            joined = tokens.joinToString(" "),
            tokenSet = tokens.toSet(),
        )
    }

    private fun computeMerchantSimilarityScore(
        debit: FinancialTransaction,
        refund: FinancialTransaction,
        debitProfile: NormalizedMerchantProfile? = null,
        refundProfile: NormalizedMerchantProfile? = null,
    ): Int {
        if (debitProfile != null && debitProfile.isEmpty) return 0
        if (refundProfile != null && refundProfile.isEmpty) return 0
        val resolvedDebit = debitProfile ?: buildMerchantProfile(debit)
        if (resolvedDebit.isEmpty) return 0
        val resolvedRefund = refundProfile ?: buildMerchantProfile(refund)
        if (resolvedRefund.isEmpty) return 0

        if (resolvedDebit.joined == resolvedRefund.joined) return SCORE_EXACT_MERCHANT

        val shorterLen = minOf(resolvedDebit.joined.length, resolvedRefund.joined.length)
        if (shorterLen >= MIN_SUBSTRING_LENGTH &&
            (resolvedDebit.joined.contains(resolvedRefund.joined) || resolvedRefund.joined.contains(resolvedDebit.joined))
        ) {
            return SCORE_SUBSTRING_MERCHANT
        }

        val debitSet = resolvedDebit.tokenSet
        val refundSet = resolvedRefund.tokenSet
        val intersection = debitSet.count { it in refundSet }
        if (intersection == 0) return 0
        val union = debitSet.size + refundSet.size - intersection
        return ((intersection.toDouble() / union.toDouble()) * SCORE_MAX_TOKEN_MERCHANT).roundToInt()
    }

    private val CANDIDATE_COMPARATOR: Comparator<RefundMatchCandidate> =
        compareByDescending<RefundMatchCandidate> { RefundMatchReason.EXACT_RRN in it.reasons }
            .thenByDescending { it.score }
            .thenBy { abs(it.daysApart) }
            .thenByDescending { it.transaction.occurredAtEpochMillis }
            .thenBy { it.transaction.id }

    private val MANUAL_REMAINDER_COMPARATOR: Comparator<RefundMatchCandidate> =
        compareByDescending<RefundMatchCandidate> { it.transaction.occurredAtEpochMillis }
            .thenBy { it.transaction.id }
}
