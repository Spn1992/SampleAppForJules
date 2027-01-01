package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.common.MerchantNormalizer
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.AccountMaskValidator
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.TransactionDirection
import java.util.Locale

/**
 * Snapshot of an open bill reminder evaluated during Passbook reconciliation.
 */
data class OpenBillReminderCandidate(
    val reminderId: String,
    val reminderType: ReminderType = ReminderType.BILL,
    val status: ReminderStatus,
    val title: String,
    val providerName: String? = null,
    val referenceCode: String? = null,
    val amountPaise: Long?,
    val eventEpochMillis: Long,
    val billSmsTimestampEpochMillis: Long,
    val userModifiedAtEpochMillis: Long? = null,
    val isVaultOrTrashOwned: Boolean = false,
    val lastReconciledPaymentEpochMillis: Long? = null,
    val lastReconciledTransactionId: String? = null,
    val paidAmountPaise: Long = 0L,
    val reconciledTransactionIds: Set<String> = emptySet(),
) {
    val remainingAmountPaise: Long?
        get() = amountPaise?.let { total -> (total - paidAmountPaise.coerceAtLeast(0L)).coerceAtLeast(0L) }
}

enum class BillReconciliationMatchReason {
    CARD_LAST4_AND_AMOUNT,
    PROVIDER_AND_AMOUNT,
}

data class BillReminderReconciliationMatch(
    val reminderId: String,
    val matchedTransactionId: String,
    val matchedPaymentEpochMillis: Long,
    val matchReason: BillReconciliationMatchReason,
    val matchedAmountPaise: Long = 0L,
    val isPartialPayment: Boolean = false,
)

/**
 * Deterministic, strictly offline bill reminder reconciler matching open [ReminderType.BILL]
 * reminders (`ACTIVE` and `SUGGESTED`) against settled Passbook payments ([FinancialTransactionState.POSTED_EXPENSE]
 * debits, [FinancialTransactionState.CREDIT_CARD_UPI_SPEND] debits, and
 * [FinancialTransactionState.INTERNAL_TRANSFER] credit card bill settlements).
 *
 * Guardrails:
 * - Excludes `VAULT_OWNED` and `TRASH_OWNED` candidates.
 * - Matches settled payments with `0 < amountPaise <= remainingAmountPaise` (skipping missing amounts).
 * - Prevents duplicate credits for already reconciled transaction IDs and prior-cycle watermarks.
 * - Requires payment timestamp >= bill SMS timestamp and within the bill due window.
 * - Requires either validated masked card `last4` match ([AccountMaskValidator]) or normalized provider identity match.
 * - Prefers a unique exact-remaining-balance match over partial-balance candidates, and skips
 *   auto-reconciliation whenever a payment ties across multiple exact-balance bills or (with no exact match)
 *   multiple partial-balance bills.
 * - Honors manual user overrides by refusing to match any reminder whose `userModifiedAtEpochMillis`
 *   is newer than the matched payment timestamp.
 */
class BillReminderReconciler(
    private val preDueWindowMillis: Long = DEFAULT_PRE_DUE_WINDOW_MILLIS,
    private val postDueGraceWindowMillis: Long = DEFAULT_POST_DUE_GRACE_WINDOW_MILLIS,
) {
    fun reconcile(
        openReminders: List<OpenBillReminderCandidate>,
        transactions: List<FinancialTransaction>,
    ): List<BillReminderReconciliationMatch> {
        if (openReminders.isEmpty() || transactions.isEmpty()) return emptyList()

        val normalizedProviderCache = HashMap<String, String?>()
        val preparedBills = prepareEligibleBills(openReminders, normalizedProviderCache)
        if (preparedBills.isEmpty()) return emptyList()

        val settledPayments = filterAndSortEligiblePayments(transactions, preparedBills)
        if (settledPayments.isEmpty()) return emptyList()

        val index = ReconciliationIndex(preparedBills, normalizedProviderCache)
        val matches = mutableListOf<BillReminderReconciliationMatch>()
        var openBillCount = preparedBills.size

        for (payment in settledPayments) {
            val (matchedPrepared, reason) = index.findUniqueMatch(payment) ?: continue
            if (isBlockedByUserOverride(matchedPrepared.bill, payment.occurredAtEpochMillis)) {
                continue
            }
            val isPartial = payment.amountPaise < matchedPrepared.remainingPaise
            matchedPrepared.remainingPaise = (matchedPrepared.remainingPaise - payment.amountPaise).coerceAtLeast(0L)
            matchedPrepared.seenTransactionIds.add(payment.id)
            matches +=
                BillReminderReconciliationMatch(
                    reminderId = matchedPrepared.bill.reminderId,
                    matchedTransactionId = payment.id,
                    matchedPaymentEpochMillis = payment.occurredAtEpochMillis,
                    matchReason = reason,
                    matchedAmountPaise = payment.amountPaise,
                    isPartialPayment = isPartial,
                )
            if (matchedPrepared.remainingPaise == 0L) {
                openBillCount -= 1
                if (openBillCount == 0) break
            }
        }
        return matches
    }

    private fun filterAndSortEligiblePayments(
        transactions: List<FinancialTransaction>,
        preparedBills: List<PreparedBill>,
    ): List<FinancialTransaction> {
        val maxRemainingPaise = preparedBills.maxOf { it.remainingPaise }
        val minBillStartMillis = preparedBills.minOf { it.dueWindow.first }
        val maxBillEndMillis = preparedBills.maxOf { it.dueWindow.last }
        return transactions
            .filter { transaction ->
                isEligibleSettledPayment(transaction) &&
                    transaction.amountPaise <= maxRemainingPaise &&
                    transaction.occurredAtEpochMillis in minBillStartMillis..maxBillEndMillis
            }.sortedWith(compareBy<FinancialTransaction> { it.occurredAtEpochMillis }.thenBy { it.id })
    }

    private fun prepareEligibleBills(
        openReminders: List<OpenBillReminderCandidate>,
        normalizedProviderCache: HashMap<String, String?>,
    ): List<PreparedBill> {
        val prepared = mutableListOf<PreparedBill>()
        for (bill in openReminders) {
            if (!isEligibleOpenBill(bill)) continue
            val remainingPaise = bill.remainingAmountPaise ?: continue
            if (remainingPaise <= 0L) continue
            val dueWindow =
                maxOf(
                    bill.billSmsTimestampEpochMillis,
                    bill.eventEpochMillis - preDueWindowMillis,
                )..(bill.eventEpochMillis + postDueGraceWindowMillis)
            if (dueWindow.isEmpty()) continue
            val cardLast4 = extractValidatedCardLast4(bill.referenceCode)
            val normalizedProvider = normalizeProviderIdentityCached(bill.providerName, normalizedProviderCache)
            if (cardLast4 == null && normalizedProvider == null) continue
            val seenIds = LinkedHashSet<String>(bill.reconciledTransactionIds.size + 1)
            seenIds.addAll(bill.reconciledTransactionIds)
            bill.lastReconciledTransactionId?.takeIf { it.isNotBlank() }?.let(seenIds::add)
            prepared +=
                PreparedBill(
                    bill = bill,
                    cardLast4 = cardLast4,
                    normalizedProvider = normalizedProvider,
                    dueWindow = dueWindow,
                    remainingPaise = remainingPaise,
                    seenTransactionIds = seenIds,
                )
        }
        return prepared
    }

    private fun isCandidateEligibleForPayment(
        preparedBill: PreparedBill,
        payment: FinancialTransaction,
    ): Boolean =
        preparedBill.remainingPaise > 0L &&
            payment.amountPaise <= preparedBill.remainingPaise &&
            payment.id !in preparedBill.seenTransactionIds &&
            !isRejectedByReconciledWatermark(preparedBill.bill, payment)

    private fun isEligibleOpenBill(bill: OpenBillReminderCandidate): Boolean {
        if (bill.isVaultOrTrashOwned) return false
        if (bill.reminderType != ReminderType.BILL) return false
        if (bill.status != ReminderStatus.ACTIVE && bill.status != ReminderStatus.SUGGESTED) return false
        val amount = bill.amountPaise ?: return false
        return amount > 0L && (bill.remainingAmountPaise ?: 0L) > 0L
    }

    private fun isEligibleSettledPayment(transaction: FinancialTransaction): Boolean {
        if (transaction.amountPaise <= 0L) return false
        if (!isInrCurrency(transaction.currencyCode)) return false
        return when (transaction.state) {
            FinancialTransactionState.POSTED_EXPENSE,
            FinancialTransactionState.CREDIT_CARD_UPI_SPEND,
            -> transaction.direction == TransactionDirection.DEBIT
            FinancialTransactionState.INTERNAL_TRANSFER ->
                transaction.paymentRail != PaymentRail.WALLET &&
                    transaction.accountKind != AccountKind.WALLET
            FinancialTransactionState.UPCOMING_MANDATE,
            FinancialTransactionState.MANDATE_REGISTRATION,
            -> false
        }
    }

    private fun isWithinBillDueWindow(
        preparedBill: PreparedBill,
        paymentEpochMillis: Long,
    ): Boolean = paymentEpochMillis in preparedBill.dueWindow

    private fun isBlockedByUserOverride(
        bill: OpenBillReminderCandidate,
        paymentEpochMillis: Long,
    ): Boolean {
        val modifiedAt = bill.userModifiedAtEpochMillis ?: return false
        return modifiedAt > paymentEpochMillis
    }

    private fun isRejectedByReconciledWatermark(
        bill: OpenBillReminderCandidate,
        payment: FinancialTransaction,
    ): Boolean {
        val watermarkTransactionId = bill.lastReconciledTransactionId
        if (!watermarkTransactionId.isNullOrBlank() && payment.id == watermarkTransactionId) {
            return true
        }
        val watermarkEpochMillis = bill.lastReconciledPaymentEpochMillis
        if (watermarkEpochMillis != null && payment.occurredAtEpochMillis <= watermarkEpochMillis) {
            return true
        }
        return false
    }

    private class PreparedBill(
        val bill: OpenBillReminderCandidate,
        val cardLast4: String?,
        val normalizedProvider: String?,
        val dueWindow: LongRange,
        var remainingPaise: Long,
        val seenTransactionIds: MutableSet<String>,
    )

    private class MatchAccumulator {
        private var exactMatch: PreparedBill? = null
        private var exactReason: BillReconciliationMatchReason? = null
        private var partialMatch: PreparedBill? = null
        private var partialReason: BillReconciliationMatchReason? = null
        private var hasMultiplePartialMatches: Boolean = false

        fun record(
            candidate: PreparedBill,
            paymentAmountPaise: Long,
            reason: BillReconciliationMatchReason,
        ): Boolean {
            if (paymentAmountPaise == candidate.remainingPaise) {
                val existingExact = exactMatch
                if (existingExact != null && existingExact !== candidate) return false
                if (existingExact == null) {
                    exactMatch = candidate
                    exactReason = reason
                }
            } else {
                val existingPartial = partialMatch
                if (existingPartial == null) {
                    partialMatch = candidate
                    partialReason = reason
                } else if (existingPartial !== candidate) {
                    hasMultiplePartialMatches = true
                }
            }
            return true
        }

        fun resolveUniqueMatch(): Pair<PreparedBill, BillReconciliationMatchReason>? {
            val uniqueExact = exactMatch
            return when {
                uniqueExact != null -> uniqueExact to requireNotNull(exactReason)
                hasMultiplePartialMatches -> null
                else -> partialMatch?.let { it to requireNotNull(partialReason) }
            }
        }
    }

    private inner class ReconciliationIndex(
        preparedBills: List<PreparedBill>,
        private val normalizedProviderCache: HashMap<String, String?>,
    ) {
        private val billsByCardLast4: Map<String, List<PreparedBill>> =
            preparedBills.filter { it.cardLast4 != null }.groupBy { requireNotNull(it.cardLast4) }
        private val billsByProvider: Map<String, List<PreparedBill>> =
            preparedBills.filter { it.normalizedProvider != null }.groupBy { requireNotNull(it.normalizedProvider) }
        private val providerCandidatesCache = HashMap<String, List<PreparedBill>>()

        fun findUniqueMatch(payment: FinancialTransaction): Pair<PreparedBill, BillReconciliationMatchReason>? {
            val accumulator = MatchAccumulator()
            if (!scanCardCandidates(payment, accumulator)) return null
            if (billsByProvider.isNotEmpty() && !scanProviderCandidates(payment, accumulator)) return null
            return accumulator.resolveUniqueMatch()
        }

        private fun scanCardCandidates(
            payment: FinancialTransaction,
            accumulator: MatchAccumulator,
        ): Boolean {
            val counterpartyLast4 = payment.counterpartyLast4?.let(::safeValidateLast4)
            val creditCardAccountLast4 = extractCreditCardAccountLast4(payment)

            for (candidate in counterpartyLast4?.let(billsByCardLast4::get).orEmpty()) {
                if (!isEligibleAndInWindow(candidate, payment)) continue
                if (!accumulator.record(candidate, payment.amountPaise, BillReconciliationMatchReason.CARD_LAST4_AND_AMOUNT)) {
                    return false
                }
            }
            if (creditCardAccountLast4 != null && creditCardAccountLast4 != counterpartyLast4) {
                for (candidate in billsByCardLast4[creditCardAccountLast4].orEmpty()) {
                    if (!isEligibleAndInWindow(candidate, payment)) continue
                    if (!accumulator.record(candidate, payment.amountPaise, BillReconciliationMatchReason.CARD_LAST4_AND_AMOUNT)) {
                        return false
                    }
                }
            }
            return true
        }

        private fun scanProviderCandidates(
            payment: FinancialTransaction,
            accumulator: MatchAccumulator,
        ): Boolean {
            val providerKeys = collectPaymentProviderKeys(payment, normalizedProviderCache)
            for (paymentKey in providerKeys) {
                for (candidate in resolveBillsForProviderKey(paymentKey)) {
                    if (!isEligibleAndInWindow(candidate, payment)) continue
                    if (!accumulator.record(candidate, payment.amountPaise, BillReconciliationMatchReason.PROVIDER_AND_AMOUNT)) {
                        return false
                    }
                }
            }
            return true
        }

        private fun resolveBillsForProviderKey(paymentKey: String): List<PreparedBill> =
            providerCandidatesCache.getOrPut(paymentKey) {
                buildList {
                    for ((billProvider, candidates) in billsByProvider) {
                        if (areProviderIdentitiesEquivalent(billProvider, paymentKey)) {
                            addAll(candidates)
                        }
                    }
                }
            }

        private fun isEligibleAndInWindow(
            preparedBill: PreparedBill,
            payment: FinancialTransaction,
        ): Boolean =
            isCandidateEligibleForPayment(preparedBill, payment) &&
                isWithinBillDueWindow(preparedBill, payment.occurredAtEpochMillis)
    }

    companion object {
        private const val MILLIS_PER_DAY: Long = 24L * 60L * 60L * 1000L
        const val DEFAULT_PRE_DUE_WINDOW_MILLIS: Long = 45L * MILLIS_PER_DAY
        const val DEFAULT_POST_DUE_GRACE_WINDOW_MILLIS: Long = 14L * MILLIS_PER_DAY
    }
}

private const val SHORT_BRAND_MIN_LENGTH = 3

private val CARD_LAST4_REFERENCE_REGEX =
    Regex("(?i)(?:\\bcard\\s+)?(?:xx|x{2,4}|\\*{2,4}|ending(?:\\s+in)?)\\s*(\\d{4})\\b")
private val NON_ALPHANUM_REGEX = Regex("[^a-z0-9 ]")
private val WHITESPACE_REGEX = Regex("\\s+")

private val BILL_PROVIDER_STOPWORDS =
    setOf(
        "bank",
        "card",
        "credit",
        "rupay",
        "bill",
        "bills",
        "settlement",
        "repayment",
        "payment",
        "payments",
        "emi",
        "loan",
        "premium",
        "renewal",
        "policy",
        "insurance",
        "electricity",
        "broadband",
        "postpaid",
        "prepaid",
        "water",
        "gas",
        "dth",
        "recharge",
        "utility",
        "finance",
        "finserv",
        "india",
        "ltd",
        "limited",
        "pvt",
        "private",
    )

private val GENERIC_PROVIDER_TOKENS =
    setOf(
        "bank",
        "card",
        "creditcard",
        "utility",
        "insurance",
        "loan",
        "emi",
        "bill",
        "unknown",
    )

private fun collectPaymentProviderKeys(
    payment: FinancialTransaction,
    normalizedProviderCache: HashMap<String, String?>,
): List<String> =
    buildList {
        normalizeProviderIdentityCached(payment.merchantNormalized, normalizedProviderCache)?.let(::add)
        normalizeProviderIdentityCached(payment.merchantDisplayName, normalizedProviderCache)?.let(::add)
        normalizeProviderIdentityCached(payment.merchantRaw, normalizedProviderCache)?.let(::add)
        if (
            payment.state == FinancialTransactionState.INTERNAL_TRANSFER &&
            payment.accountKind.isCreditCard
        ) {
            normalizeProviderIdentityCached(payment.institution, normalizedProviderCache)?.let(::add)
        }
    }.distinct()

private fun extractCreditCardAccountLast4(payment: FinancialTransaction): String? =
    if (
        payment.state == FinancialTransactionState.INTERNAL_TRANSFER &&
        payment.accountKind.isCreditCard
    ) {
        safeValidateLast4(payment.last4)
    } else {
        null
    }

private fun normalizeProviderIdentityCached(
    raw: String?,
    cache: HashMap<String, String?>,
): String? {
    if (raw.isNullOrBlank()) return null
    if (cache.containsKey(raw)) return cache[raw]
    val normalized = normalizeProviderIdentity(raw)
    cache[raw] = normalized
    return normalized
}

private fun areProviderIdentitiesEquivalent(
    billProvider: String,
    paymentProvider: String,
): Boolean {
    if (billProvider == paymentProvider) return true
    if (MerchantNormalizer.areNormalizedEquivalent(billProvider, paymentProvider)) return true
    val minLen = minOf(billProvider.length, paymentProvider.length)
    if (
        minLen >= SHORT_BRAND_MIN_LENGTH &&
        (billProvider.startsWith(paymentProvider) || paymentProvider.startsWith(billProvider))
    ) {
        return true
    }
    return false
}

private fun isInrCurrency(currencyCode: String): Boolean {
    val normalized = currencyCode.trim()
    return normalized.isEmpty() ||
        normalized.equals(FinancialTransaction.DEFAULT_CURRENCY_CODE, ignoreCase = true)
}

private fun extractValidatedCardLast4(referenceCode: String?): String? {
    if (referenceCode.isNullOrBlank()) return null
    val digits = CARD_LAST4_REFERENCE_REGEX.find(referenceCode)?.groupValues?.getOrNull(1) ?: return null
    return safeValidateLast4(digits)
}

private fun safeValidateLast4(candidate: String): String? = runCatching { AccountMaskValidator.requireMaskedLast4(candidate) }.getOrNull()

private fun normalizeProviderIdentity(raw: String?): String? {
    if (raw.isNullOrBlank()) return null
    val cleaned =
        NON_ALPHANUM_REGEX
            .replace(raw.trim().lowercase(Locale.ENGLISH).substringBefore("@"), " ")
            .trim()
    if (cleaned.isEmpty()) return null
    val tokens =
        cleaned
            .split(WHITESPACE_REGEX)
            .filter { token -> token.isNotBlank() && token !in BILL_PROVIDER_STOPWORDS }
    if (tokens.isEmpty()) return null
    val normalized = MerchantNormalizer.normalize(tokens.joinToString(" "))
    if (normalized == "unknown" || normalized in GENERIC_PROVIDER_TOKENS) return null
    return normalized
}
