package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.model.FinancialTransaction

/**
 * Single pure effective-spend helper for Passbook totals, categories, budgets, and analytics.
 *
 * - Returns `0L` when [transaction] does not count toward monthly spend, has a non-positive
 *   amount, or is explicitly excluded via [TransactionAnnotation.excludedFromSpend].
 * - Uses [TransactionAnnotation.personalSharePaise] clamped to `1L..transaction.amountPaise`
 *   when a positive personal split share is set, otherwise [FinancialTransaction.amountPaise].
 * - Subtracts [linkedRefundPaise] (capped at the transaction's base spend) and floors the
 *   resulting net spend at `0L`.
 */
fun effectiveSpendPaise(
    transaction: FinancialTransaction,
    annotation: TransactionAnnotation?,
    linkedRefundPaise: Long = 0L,
): Long {
    if (!transaction.countsTowardMonthlySpend || transaction.amountPaise <= 0L) return 0L
    if (annotation?.excludedFromSpend == true) return 0L
    val personalShare = annotation?.personalSharePaise
    val baseSpend =
        if (personalShare != null && personalShare > 0L) {
            personalShare.coerceIn(1L, transaction.amountPaise)
        } else {
            transaction.amountPaise
        }
    val cappedRefund = linkedRefundPaise.coerceIn(0L, baseSpend)
    return (baseSpend - cappedRefund).coerceAtLeast(0L)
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
 * optional raw SMS body refund/reversal detection and linked refund credit exclusions.
 */
internal fun countsTowardPassbookIncome(
    transaction: FinancialTransaction,
    excludedIncomeSmsIds: Set<String> = emptySet(),
    linkedRefundTransactionIds: Set<String> = emptySet(),
): Boolean =
    transaction.countsTowardMonthlyIncome &&
        transaction.sourceSmsId !in excludedIncomeSmsIds &&
        transaction.id !in linkedRefundTransactionIds
