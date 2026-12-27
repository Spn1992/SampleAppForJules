package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.model.FinancialTransaction
import java.math.BigInteger

/**
 * Resolved per-category spend allocation for a single Passbook transaction.
 */
data class PassbookCategoryAllocation(
    val categoryKey: PassbookCategoryKey,
    val resolvedCategory: PassbookResolvedCategory,
    val amountPaise: Long,
    val note: String = "",
)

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

/**
 * Pure effective-spend helper in deterministic integer INR paise.
 *
 * - For native INR transactions, delegates directly to [effectiveSpendPaise] with zero overhead.
 * - For non-INR transactions, resolves the transaction's INR value via [PassbookOfflineFxResolver]
 *   (per-transaction override first, then configured currency table rate, else `0L` unconverted).
 * - Scales personal share and linked refund deductions proportionally against the resolved INR
 *   amount using exact integer [BigInteger] arithmetic.
 */
fun effectiveSpendInrPaise(
    transaction: FinancialTransaction,
    annotation: TransactionAnnotation?,
    linkedRefundPaise: Long = 0L,
    offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
): Long {
    val rawEffectiveSpend = effectiveSpendPaise(transaction, annotation, linkedRefundPaise)
    if (rawEffectiveSpend <= 0L) return 0L
    if (transaction.isInr) return rawEffectiveSpend
    val resolvedInrPaise =
        PassbookOfflineFxResolver.resolveInrPaise(
            transaction = transaction,
            annotation = annotation,
            offlineFxRates = offlineFxRates,
        ) ?: return 0L
    return PassbookOfflineFxResolver.scaleForeignPortionToInrPaise(
        portionMinorUnits = rawEffectiveSpend,
        totalMinorUnits = transaction.amountPaise,
        resolvedInrPaise = resolvedInrPaise,
    )
}

/**
 * Resolves exact integer paise category allocations for [transaction], guaranteeing that the sum
 * of returned [PassbookCategoryAllocation.amountPaise] values always equals [effectiveSpendPaise].
 *
 * - Returns an empty list when [effectiveSpendPaise] is `0L`.
 * - Falls back to allocating 100% of [effectiveSpendPaise] to [fallbackCategory] when no positive
 *   [TransactionAnnotation.categorySplits] exist.
 * - Remaps any deleted custom category leg gracefully to [PassbookExpenseCategory.OTHER].
 * - When a linked refund, personal share, or amount override causes the raw split sum to differ
 *   from [effectiveSpendPaise], scales split legs proportionally using exact integer arithmetic
 *   with deterministic largest-remainder tie-breaking (remainder descending, then index ascending).
 * - Merges legs that resolve to the same [PassbookCategoryKey] in insertion order without losing
 *   any paise.
 */
fun resolveCategoryAllocationsPaise(
    transaction: FinancialTransaction,
    annotation: TransactionAnnotation?,
    fallbackCategory: PassbookResolvedCategory,
    customCategoriesById: Map<String, PassbookCustomCategory> = emptyMap(),
    linkedRefundPaise: Long = 0L,
): List<PassbookCategoryAllocation> =
    allocateCategorySplitsToTargetPaise(
        targetPaise = effectiveSpendPaise(transaction, annotation, linkedRefundPaise),
        annotation = annotation,
        fallbackCategory = fallbackCategory,
        customCategoriesById = customCategoriesById,
    )

/**
 * Resolves exact integer INR paise category allocations for [transaction] using
 * [effectiveSpendInrPaise], guaranteeing exact paise conservation across all category split legs
 * for both INR and converted non-INR transactions.
 */
@Suppress("LongParameterList")
fun resolveCategoryAllocationsInrPaise(
    transaction: FinancialTransaction,
    annotation: TransactionAnnotation?,
    fallbackCategory: PassbookResolvedCategory,
    customCategoriesById: Map<String, PassbookCustomCategory> = emptyMap(),
    linkedRefundPaise: Long = 0L,
    offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
): List<PassbookCategoryAllocation> =
    allocateCategorySplitsToTargetPaise(
        targetPaise = effectiveSpendInrPaise(transaction, annotation, linkedRefundPaise, offlineFxRates),
        annotation = annotation,
        fallbackCategory = fallbackCategory,
        customCategoriesById = customCategoriesById,
    )

private fun allocateCategorySplitsToTargetPaise(
    targetPaise: Long,
    annotation: TransactionAnnotation?,
    fallbackCategory: PassbookResolvedCategory,
    customCategoriesById: Map<String, PassbookCustomCategory>,
): List<PassbookCategoryAllocation> {
    if (targetPaise <= 0L) return emptyList()
    val rawSplits = annotation?.categorySplits.orEmpty().filter { it.amountPaise > 0L }
    if (rawSplits.isEmpty()) {
        return listOf(
            PassbookCategoryAllocation(
                categoryKey = fallbackCategory.key,
                resolvedCategory = fallbackCategory,
                amountPaise = targetPaise,
            ),
        )
    }

    val scaledAmounts = scaleSplitAmountsExactPaise(rawSplits, targetPaise)
    val merged = LinkedHashMap<PassbookCategoryKey, PassbookCategoryAllocation>(rawSplits.size)
    rawSplits.forEachIndexed { index, split ->
        val allocated = scaledAmounts[index]
        if (allocated <= 0L) return@forEachIndexed
        val resolved = resolvePassbookCategory(split.categoryKey, customCategoriesById)
        val trimmedNote = split.note.trim()
        val existing = merged[resolved.key]
        if (existing == null) {
            merged[resolved.key] =
                PassbookCategoryAllocation(
                    categoryKey = resolved.key,
                    resolvedCategory = resolved,
                    amountPaise = allocated,
                    note = trimmedNote,
                )
        } else {
            val combinedNote =
                when {
                    existing.note.isEmpty() -> trimmedNote
                    trimmedNote.isEmpty() -> existing.note
                    else -> "${existing.note}; $trimmedNote"
                }
            merged[resolved.key] =
                existing.copy(
                    amountPaise = existing.amountPaise + allocated,
                    note = combinedNote,
                )
        }
    }
    return merged.values.toList()
}

private fun scaleSplitAmountsExactPaise(
    splits: List<TransactionCategorySplit>,
    targetPaise: Long,
): LongArray {
    val result = LongArray(splits.size)
    var rawTotal = BigInteger.ZERO
    for (split in splits) {
        rawTotal = rawTotal.add(BigInteger.valueOf(split.amountPaise))
    }
    val targetBig = BigInteger.valueOf(targetPaise)
    if (rawTotal == targetBig) {
        for (i in splits.indices) {
            result[i] = splits[i].amountPaise
        }
        return result
    }
    val remainders = arrayOfNulls<BigInteger>(splits.size)
    var allocatedSum = 0L
    for (i in splits.indices) {
        val numerator = BigInteger.valueOf(splits[i].amountPaise).multiply(targetBig)
        val divAndRem = numerator.divideAndRemainder(rawTotal)
        val floorShare = divAndRem[0].toLong()
        result[i] = floorShare
        remainders[i] = divAndRem[1]
        allocatedSum += floorShare
    }
    val leftover = (targetPaise - allocatedSum).toInt()
    if (leftover > 0) {
        val sortedIndices =
            splits.indices.sortedWith(
                compareByDescending<Int> { remainders[it]!! }
                    .thenBy { it },
            )
        for (k in 0 until leftover) {
            result[sortedIndices[k]] += 1L
        }
    }
    return result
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
