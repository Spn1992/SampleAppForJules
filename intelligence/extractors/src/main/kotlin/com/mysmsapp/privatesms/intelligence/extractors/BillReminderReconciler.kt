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
)

enum class BillReconciliationMatchReason {
    CARD_LAST4_AND_AMOUNT,
    PROVIDER_AND_AMOUNT,
}

data class BillReminderReconciliationMatch(
    val reminderId: String,
    val matchedTransactionId: String,
    val matchedPaymentEpochMillis: Long,
    val matchReason: BillReconciliationMatchReason,
)

/**
 * Deterministic, strictly offline bill reminder reconciler matching open [ReminderType.BILL]
 * reminders (`ACTIVE` and `SUGGESTED`) against settled Passbook payments ([FinancialTransactionState.POSTED_EXPENSE]
 * debits, [FinancialTransactionState.CREDIT_CARD_UPI_SPEND] debits, and
 * [FinancialTransactionState.INTERNAL_TRANSFER] credit card bill settlements).
 *
 * Guardrails:
 * - Excludes `VAULT_OWNED` and `TRASH_OWNED` candidates.
 * - Requires exact `amountPaise` equality (skips missing amounts and partial payments).
 * - Requires payment timestamp >= bill SMS timestamp and within the bill due window.
 * - Requires either validated masked card `last4` match ([AccountMaskValidator]) or normalized provider identity match.
 * - Skips auto-completion whenever a single payment matches more than one open bill (ambiguous tie).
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

        val billsByAmount = indexEligibleBillsByAmount(openReminders)
        if (billsByAmount.isEmpty()) return emptyList()

        val settledPayments =
            transactions
                .filter { transaction ->
                    isEligibleSettledPayment(transaction) && transaction.amountPaise in billsByAmount
                }.sortedWith(compareBy<FinancialTransaction> { it.occurredAtEpochMillis }.thenBy { it.id })
        if (settledPayments.isEmpty()) return emptyList()

        val matches = mutableListOf<BillReminderReconciliationMatch>()
        val matchedReminderIds = HashSet<String>()

        for (payment in settledPayments) {
            val bucket = billsByAmount[payment.amountPaise] ?: continue
            val (matchedBill, reason) = findUniqueMatch(bucket, payment, matchedReminderIds) ?: continue
            if (isBlockedByUserOverride(matchedBill, payment.occurredAtEpochMillis)) {
                continue
            }
            matchedReminderIds.add(matchedBill.reminderId)
            matches +=
                BillReminderReconciliationMatch(
                    reminderId = matchedBill.reminderId,
                    matchedTransactionId = payment.id,
                    matchedPaymentEpochMillis = payment.occurredAtEpochMillis,
                    matchReason = reason,
                )
        }
        return matches
    }

    private fun indexEligibleBillsByAmount(openReminders: List<OpenBillReminderCandidate>): HashMap<Long, List<PreparedBill>> {
        val buckets = HashMap<Long, MutableList<PreparedBill>>()
        for (bill in openReminders) {
            if (!isEligibleOpenBill(bill)) continue
            val amountPaise = bill.amountPaise ?: continue
            val prepared =
                PreparedBill(
                    bill = bill,
                    cardLast4 = extractValidatedCardLast4(bill.referenceCode),
                    normalizedProvider = normalizeProviderIdentity(bill.providerName),
                )
            buckets.getOrPut(amountPaise) { mutableListOf() }.add(prepared)
        }
        return HashMap<Long, List<PreparedBill>>(buckets)
    }

    private fun findUniqueMatch(
        bucket: List<PreparedBill>,
        payment: FinancialTransaction,
        matchedReminderIds: Set<String>,
    ): Pair<OpenBillReminderCandidate, BillReconciliationMatchReason>? {
        val paymentKeys = PreparedPaymentKeys(payment)
        var matchedBill: OpenBillReminderCandidate? = null
        var matchedReason: BillReconciliationMatchReason? = null

        for (preparedBill in bucket) {
            val bill = preparedBill.bill
            if (bill.reminderId in matchedReminderIds) continue
            if (isRejectedByReconciledWatermark(bill, payment)) continue
            val reason = evaluateMatchReason(preparedBill, payment.occurredAtEpochMillis, paymentKeys) ?: continue
            if (matchedBill != null) {
                // Skip ambiguous multi-bill ties with early exit.
                return null
            }
            matchedBill = bill
            matchedReason = reason
        }

        val uniqueBill = matchedBill ?: return null
        val uniqueReason = matchedReason ?: return null
        return uniqueBill to uniqueReason
    }

    private fun isEligibleOpenBill(bill: OpenBillReminderCandidate): Boolean {
        if (bill.isVaultOrTrashOwned) return false
        if (bill.reminderType != ReminderType.BILL) return false
        if (bill.status != ReminderStatus.ACTIVE && bill.status != ReminderStatus.SUGGESTED) return false
        val amount = bill.amountPaise ?: return false
        return amount > 0L
    }

    private fun isEligibleSettledPayment(transaction: FinancialTransaction): Boolean {
        if (transaction.amountPaise <= 0L) return false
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

    private fun evaluateMatchReason(
        preparedBill: PreparedBill,
        paymentEpochMillis: Long,
        paymentKeys: PreparedPaymentKeys,
    ): BillReconciliationMatchReason? {
        if (!isWithinBillDueWindow(preparedBill.bill, paymentEpochMillis)) return null

        if (paymentKeys.matchesCardLast4(preparedBill.cardLast4)) {
            return BillReconciliationMatchReason.CARD_LAST4_AND_AMOUNT
        }
        if (paymentKeys.matchesNormalizedProvider(preparedBill.normalizedProvider)) {
            return BillReconciliationMatchReason.PROVIDER_AND_AMOUNT
        }
        return null
    }

    private fun isWithinBillDueWindow(
        bill: OpenBillReminderCandidate,
        paymentEpochMillis: Long,
    ): Boolean {
        if (paymentEpochMillis < bill.billSmsTimestampEpochMillis) return false
        val earliestAllowed = bill.eventEpochMillis - preDueWindowMillis
        val latestAllowed = bill.eventEpochMillis + postDueGraceWindowMillis
        return paymentEpochMillis in earliestAllowed..latestAllowed
    }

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
    )

    private class PreparedPaymentKeys(
        private val payment: FinancialTransaction,
    ) {
        private var cardLast4Computed = false
        private var validatedCounterpartyLast4: String? = null
        private var validatedCreditCardAccountLast4: String? = null
        private var providerKeys: List<String>? = null

        fun matchesCardLast4(billCardLast4: String?): Boolean {
            if (billCardLast4 == null) return false
            ensureCardLast4Computed()
            return validatedCounterpartyLast4 == billCardLast4 || validatedCreditCardAccountLast4 == billCardLast4
        }

        fun matchesNormalizedProvider(billProviderKey: String?): Boolean {
            if (billProviderKey == null) return false
            val keys = providerKeys ?: collectPaymentProviderKeys(payment).also { providerKeys = it }
            return keys.any { paymentKey -> areProviderIdentitiesEquivalent(billProviderKey, paymentKey) }
        }

        private fun ensureCardLast4Computed() {
            if (cardLast4Computed) return
            cardLast4Computed = true
            validatedCounterpartyLast4 = payment.counterpartyLast4?.let(::safeValidateLast4)
            validatedCreditCardAccountLast4 =
                if (
                    payment.state == FinancialTransactionState.INTERNAL_TRANSFER &&
                    payment.accountKind.isCreditCard
                ) {
                    safeValidateLast4(payment.last4)
                } else {
                    null
                }
        }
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

private fun collectPaymentProviderKeys(payment: FinancialTransaction): List<String> =
    buildList {
        normalizeProviderIdentity(payment.merchantNormalized)?.let(::add)
        normalizeProviderIdentity(payment.merchantDisplayName)?.let(::add)
        normalizeProviderIdentity(payment.merchantRaw)?.let(::add)
        if (
            payment.state == FinancialTransactionState.INTERNAL_TRANSFER &&
            payment.accountKind.isCreditCard
        ) {
            normalizeProviderIdentity(payment.institution)?.let(::add)
        }
    }.distinct()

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
