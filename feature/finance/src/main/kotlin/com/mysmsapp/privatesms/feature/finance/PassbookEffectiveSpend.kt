package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.model.FinancialTransaction

/**
 * Single pure effective-spend helper for Passbook totals, categories, budgets, and analytics.
 *
 * - Returns `0L` when [transaction] does not count toward monthly spend, has a non-positive
 *   amount, or is explicitly excluded via [TransactionAnnotation.excludedFromSpend].
 * - Returns [TransactionAnnotation.personalSharePaise] clamped to `1L..transaction.amountPaise`
 *   when a positive personal split share is set.
 * - Otherwise returns [FinancialTransaction.amountPaise].
 */
fun effectiveSpendPaise(
    transaction: FinancialTransaction,
    annotation: TransactionAnnotation?,
): Long {
    if (!transaction.countsTowardMonthlySpend || transaction.amountPaise <= 0L) return 0L
    if (annotation?.excludedFromSpend == true) return 0L
    val personalShare = annotation?.personalSharePaise
    return if (personalShare != null && personalShare > 0L) {
        personalShare.coerceIn(1L, transaction.amountPaise)
    } else {
        transaction.amountPaise
    }
}

private val REFUND_OR_REVERSAL_SMS_REGEX =
    Regex("\\b(refund|refunded|reversal|reversed|chargeback|cashback\\s+reversal|reimburs\\w*)\\b", RegexOption.IGNORE_CASE)

/**
 * Returns true if [sourceSmsBody] contains refund/reversal wording so credit refunds
 * are excluded from Passbook income even when the upstream extractor stripped the cue
 * from `merchantRaw`.
 */
internal fun isRefundOrReversalSmsBody(sourceSmsBody: String?): Boolean =
    !sourceSmsBody.isNullOrBlank() && REFUND_OR_REVERSAL_SMS_REGEX.containsMatchIn(sourceSmsBody)

/**
 * Qualified income check combining [FinancialTransaction.countsTowardMonthlyIncome] with
 * optional raw SMS body refund/reversal detection.
 */
internal fun countsTowardPassbookIncome(
    transaction: FinancialTransaction,
    excludedIncomeSmsIds: Set<String> = emptySet(),
): Boolean =
    transaction.countsTowardMonthlyIncome &&
        transaction.sourceSmsId !in excludedIncomeSmsIds
