package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import com.mysmsapp.privatesms.core.model.TransactionDirection
import java.time.ZoneId

/**
 * Aggregated Cash Wallet spend for a single financial billing cycle.
 */
data class CashWalletCycleSpendSummary(
    val totalSpendInrPaise: Long,
    val qualifyingEntryCount: Int,
    val unconvertedForeignEntryCount: Int = 0,
    val cycleStartInclusiveEpochMillis: Long = 0L,
    val cycleEndExclusiveEpochMillis: Long = 0L,
)

/**
 * Per-transaction effective spend resolution shared between [CashWalletCycleSpendCalculator]
 * and [PassbookViewModel] period totals aggregation.
 */
internal data class EffectiveCycleTransactionSpend(
    val effectiveRawSpendMinorUnits: Long,
    val effectiveInrSpendPaise: Long,
    val isUnconvertedForeign: Boolean,
)

/**
 * Single pure Cash Wallet billing-cycle spend calculator shared by Passbook and home-screen
 * widgets.
 *
 * Applies the canonical Passbook spend rules offline with exact integer paise arithmetic:
 * - Financial cycle bounds via [SmsDateFormatter.financialCycleYearMonthOf] /
 *   [SmsDateFormatter.financialCycleEpochBounds] (`financialMonthStartDay`)
 * - Merged duplicate exclusion via [PassbookDuplicateMatcher.droppedTransactionIds]
 * - Per-debit linked refund deductions via [PassbookRefundMatchRanker.linkedRefundTotalsByDebitId]
 * - Merchant-rule exclusions honoring [TransactionAnnotation.excludeFromSpendOverride]
 * - Effective spend, personal split shares, and proportional offline FX scaling via
 *   [effectiveSpendPaise] and [effectiveSpendInrPaise]
 */
object CashWalletCycleSpendCalculator {
    fun resolveCycleBounds(
        targetEpochMillis: Long,
        financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Pair<Long, Long> {
        val cycleYearMonth =
            SmsDateFormatter.financialCycleYearMonthOf(
                epochMillis = targetEpochMillis,
                startDay = financialMonthStartDay,
                zoneId = zoneId,
            )
        return SmsDateFormatter.financialCycleEpochBounds(
            cycleYearMonth = cycleYearMonth,
            startDay = financialMonthStartDay,
            zoneId = zoneId,
        )
    }

    fun isQualifyingCashWalletDebit(expense: ManualCashExpense): Boolean {
        if (expense.isTransfer) return false
        if (expense.state != FinancialTransactionState.POSTED_EXPENSE) return false
        if (expense.direction != TransactionDirection.DEBIT) return false
        if (expense.amountPaise <= 0L) return false
        val resolvedAccountId = PassbookLocalMetadataJsonCodec.normalizeManualAccountId(expense.accountId)
        return resolvedAccountId == MANUAL_CASH_ACCOUNT_ID
    }

    fun isCashWalletDebitTransaction(transaction: FinancialTransaction): Boolean =
        transaction.accountId == MANUAL_CASH_ACCOUNT_ID &&
            transaction.state == FinancialTransactionState.POSTED_EXPENSE &&
            transaction.direction == TransactionDirection.DEBIT &&
            transaction.amountPaise > 0L

    internal fun evaluateTransactionSpend(
        transaction: FinancialTransaction,
        annotation: TransactionAnnotation?,
        linkedRefundPaise: Long = 0L,
        offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
        ruleExcludedFromSpend: Boolean = false,
    ): EffectiveCycleTransactionSpend {
        val rawEffectiveSpend =
            effectiveSpendPaise(
                transaction = transaction,
                annotation = annotation,
                linkedRefundPaise = linkedRefundPaise,
                ruleExcludedFromSpend = ruleExcludedFromSpend,
            )
        if (rawEffectiveSpend <= 0L) {
            return EffectiveCycleTransactionSpend(
                effectiveRawSpendMinorUnits = 0L,
                effectiveInrSpendPaise = 0L,
                isUnconvertedForeign = false,
            )
        }
        if (transaction.isInr) {
            return EffectiveCycleTransactionSpend(
                effectiveRawSpendMinorUnits = rawEffectiveSpend,
                effectiveInrSpendPaise = rawEffectiveSpend,
                isUnconvertedForeign = false,
            )
        }
        val effectiveInrSpend =
            effectiveSpendInrPaise(
                transaction = transaction,
                annotation = annotation,
                linkedRefundPaise = linkedRefundPaise,
                offlineFxRates = offlineFxRates,
                ruleExcludedFromSpend = ruleExcludedFromSpend,
            )
        return if (effectiveInrSpend <= 0L) {
            EffectiveCycleTransactionSpend(
                effectiveRawSpendMinorUnits = rawEffectiveSpend,
                effectiveInrSpendPaise = 0L,
                isUnconvertedForeign = true,
            )
        } else {
            EffectiveCycleTransactionSpend(
                effectiveRawSpendMinorUnits = rawEffectiveSpend,
                effectiveInrSpendPaise = effectiveInrSpend,
                isUnconvertedForeign = false,
            )
        }
    }

    @Suppress("LongParameterList")
    fun calculate(
        manualCashExpenses: List<ManualCashExpense>,
        targetEpochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        annotations: Map<String, TransactionAnnotation> = emptyMap(),
        offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
        financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
        mergedDuplicateLinks: List<PassbookDuplicateMergeLink> = emptyList(),
        refundLinks: List<RefundLink> = emptyList(),
        merchantCategoryRules: Map<String, PassbookCategoryKey> = emptyMap(),
        merchantPatternRules: List<PassbookMerchantPatternRule> = emptyList(),
        exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions> = emptyMap(),
    ): CashWalletCycleSpendSummary {
        val (cycleStartInclusive, cycleEndExclusive) =
            resolveCycleBounds(
                targetEpochMillis = targetEpochMillis,
                financialMonthStartDay = financialMonthStartDay,
                zoneId = zoneId,
            )
        if (manualCashExpenses.isEmpty()) {
            return CashWalletCycleSpendSummary(
                totalSpendInrPaise = 0L,
                qualifyingEntryCount = 0,
                unconvertedForeignEntryCount = 0,
                cycleStartInclusiveEpochMillis = cycleStartInclusive,
                cycleEndExclusiveEpochMillis = cycleEndExclusive,
            )
        }
        val droppedIds = PassbookDuplicateMatcher.droppedTransactionIds(mergedDuplicateLinks)
        val refundTotalsByDebitId = PassbookRefundMatchRanker.linkedRefundTotalsByDebitId(refundLinks)
        val ruleIndex =
            compileSpendExclusionRuleIndex(
                merchantCategoryRules = merchantCategoryRules,
                merchantPatternRules = merchantPatternRules,
                exactMerchantRuleActions = exactMerchantRuleActions,
            )
        return aggregateCycleExpenses(
            manualCashExpenses = manualCashExpenses,
            cycleStartInclusive = cycleStartInclusive,
            cycleEndExclusive = cycleEndExclusive,
            droppedIds = droppedIds,
            refundTotalsByDebitId = refundTotalsByDebitId,
            annotations = annotations,
            offlineFxRates = offlineFxRates,
            ruleIndex = ruleIndex,
        )
    }

    private fun compileSpendExclusionRuleIndex(
        merchantCategoryRules: Map<String, PassbookCategoryKey>,
        merchantPatternRules: List<PassbookMerchantPatternRule>,
        exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions>,
    ): CompiledMerchantRuleIndex {
        val hasSpendExcludingRules =
            exactMerchantRuleActions.values.any { it.excludeFromSpend } ||
                merchantPatternRules.any { it.excludeFromSpend }
        return if (hasSpendExcludingRules) {
            CompiledMerchantRuleIndex.compile(
                exactRules = merchantCategoryRules,
                patternRules = merchantPatternRules,
                exactRuleActions = exactMerchantRuleActions,
            )
        } else {
            CompiledMerchantRuleIndex.EMPTY
        }
    }

    @Suppress("LongParameterList")
    private fun aggregateCycleExpenses(
        manualCashExpenses: List<ManualCashExpense>,
        cycleStartInclusive: Long,
        cycleEndExclusive: Long,
        droppedIds: Set<String>,
        refundTotalsByDebitId: Map<String, Long>,
        annotations: Map<String, TransactionAnnotation>,
        offlineFxRates: Map<String, OfflineFxRate>,
        ruleIndex: CompiledMerchantRuleIndex,
    ): CashWalletCycleSpendSummary {
        var totalSpendInrPaise = 0L
        var qualifyingEntryCount = 0
        var unconvertedForeignEntryCount = 0
        val checkRules = !ruleIndex.isEmpty()
        for (expense in manualCashExpenses) {
            if (expense.id in droppedIds || !isQualifyingCashWalletDebit(expense)) continue
            if (expense.occurredAtEpochMillis !in cycleStartInclusive until cycleEndExclusive) continue
            val txn = expense.toFinancialTransaction()
            val ruleExcluded = checkRules && ruleIndex.resolveActions(txn)?.excludeFromSpend == true
            val evaluated =
                evaluateTransactionSpend(
                    transaction = txn,
                    annotation = annotations[expense.id],
                    linkedRefundPaise = refundTotalsByDebitId[expense.id] ?: 0L,
                    offlineFxRates = offlineFxRates,
                    ruleExcludedFromSpend = ruleExcluded,
                )
            if (evaluated.effectiveInrSpendPaise > 0L) {
                totalSpendInrPaise += evaluated.effectiveInrSpendPaise
                qualifyingEntryCount++
            } else if (evaluated.isUnconvertedForeign) {
                unconvertedForeignEntryCount++
            }
        }
        return CashWalletCycleSpendSummary(
            totalSpendInrPaise = totalSpendInrPaise,
            qualifyingEntryCount = qualifyingEntryCount,
            unconvertedForeignEntryCount = unconvertedForeignEntryCount,
            cycleStartInclusiveEpochMillis = cycleStartInclusive,
            cycleEndExclusiveEpochMillis = cycleEndExclusive,
        )
    }
}

/**
 * Spend-relevant projection of a [ManualCashExpense] for change detection.
 */
data class CashWalletManualExpenseSignature(
    val id: String,
    val merchantName: String,
    val amountPaise: Long,
    val occurredAtEpochMillis: Long,
    val state: String,
    val direction: String,
    val accountId: String,
    val currencyCode: String,
)

/**
 * Spend-relevant projection of a [TransactionAnnotation] for change detection.
 */
data class CashWalletAnnotationSpendSignature(
    val transactionId: String,
    val excludedFromSpend: Boolean,
    val excludeFromSpendOverride: Boolean?,
    val personalSharePaise: Long?,
    val billedInrOverridePaise: Long?,
)

/**
 * Deterministic refresh signature covering every input that can change [CashWalletCycleSpendSummary].
 */
data class CashWalletCycleRefreshSignature(
    val manualCashExpenses: List<CashWalletManualExpenseSignature>,
    val spendAnnotations: List<CashWalletAnnotationSpendSignature>,
    val offlineFxRates: List<Pair<String, Long>>,
    val financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
    val mergedDroppedManualIds: List<String> = emptyList(),
    val linkedRefundTotalsByDebitId: List<Pair<String, Long>> = emptyList(),
    val excludingExactMerchantKeys: List<String> = emptyList(),
    val excludingPatternMerchantKeys: List<String> = emptyList(),
    val shadowingExactMerchantKeys: List<String> = emptyList(),
    val isCashWalletHidden: Boolean = false,
)

fun projectCashWalletManualExpenseSignature(expenses: List<ManualCashExpense>): List<CashWalletManualExpenseSignature> =
    expenses.map { expense ->
        CashWalletManualExpenseSignature(
            id = expense.id,
            merchantName = expense.merchantName.trim(),
            amountPaise = expense.amountPaise,
            occurredAtEpochMillis = expense.occurredAtEpochMillis,
            state = expense.state.name,
            direction = expense.direction.name,
            accountId = PassbookLocalMetadataJsonCodec.normalizeManualAccountId(expense.accountId),
            currencyCode = PassbookLocalMetadataJsonCodec.normalizeCurrencyCode(expense.currencyCode),
        )
    }

@Suppress("LongParameterList")
fun projectCashWalletCycleRefreshSignature(
    expenses: List<ManualCashExpense>,
    annotations: Map<String, TransactionAnnotation> = emptyMap(),
    offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
    financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
    mergedDuplicateLinks: List<PassbookDuplicateMergeLink> = emptyList(),
    refundLinks: List<RefundLink> = emptyList(),
    merchantCategoryRules: Map<String, PassbookCategoryKey> = emptyMap(),
    merchantPatternRules: List<PassbookMerchantPatternRule> = emptyList(),
    exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions> = emptyMap(),
    hiddenAccountIds: Set<String> = emptySet(),
): CashWalletCycleRefreshSignature {
    val manualSignatures = projectCashWalletManualExpenseSignature(expenses)
    val manualIds = manualSignatures.mapTo(HashSet(manualSignatures.size)) { it.id }
    val excludingPatternKeys = projectExcludingPatternKeys(merchantPatternRules)
    return CashWalletCycleRefreshSignature(
        manualCashExpenses = manualSignatures,
        spendAnnotations = projectSpendAnnotations(annotations, manualIds),
        offlineFxRates = projectOfflineFxRates(offlineFxRates),
        financialMonthStartDay = SmsDateFormatter.normalizeFinancialMonthStartDay(financialMonthStartDay),
        mergedDroppedManualIds = projectMergedDroppedManualIds(mergedDuplicateLinks, manualIds),
        linkedRefundTotalsByDebitId = projectLinkedRefundTotals(refundLinks, manualIds),
        excludingExactMerchantKeys = projectExcludingExactKeys(exactMerchantRuleActions),
        excludingPatternMerchantKeys = excludingPatternKeys,
        shadowingExactMerchantKeys =
            if (excludingPatternKeys.isEmpty()) {
                emptyList()
            } else {
                projectShadowingExactMerchantKeys(
                    merchantCategoryRules = merchantCategoryRules,
                    exactMerchantRuleActions = exactMerchantRuleActions,
                )
            },
        isCashWalletHidden = MANUAL_CASH_ACCOUNT_ID in hiddenAccountIds,
    )
}

private fun projectMergedDroppedManualIds(
    mergedDuplicateLinks: List<PassbookDuplicateMergeLink>,
    manualIds: Set<String>,
): List<String> =
    PassbookDuplicateMatcher
        .droppedTransactionIds(mergedDuplicateLinks)
        .asSequence()
        .filter { it in manualIds }
        .sorted()
        .toList()

private fun projectLinkedRefundTotals(
    refundLinks: List<RefundLink>,
    manualIds: Set<String>,
): List<Pair<String, Long>> =
    PassbookRefundMatchRanker
        .linkedRefundTotalsByDebitId(refundLinks)
        .asSequence()
        .filter { (debitId, totalPaise) -> debitId in manualIds && totalPaise > 0L }
        .map { (debitId, totalPaise) -> debitId to totalPaise }
        .sortedBy { it.first }
        .toList()

private fun projectExcludingExactKeys(exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions>): List<String> =
    exactMerchantRuleActions
        .asSequence()
        .filter { (_, actions) -> actions.excludeFromSpend }
        .map { (key, _) -> normalizeMerchantRuleKey(key) }
        .filter { it.isNotEmpty() }
        .distinct()
        .sorted()
        .toList()

private fun projectExcludingPatternKeys(merchantPatternRules: List<PassbookMerchantPatternRule>): List<String> =
    merchantPatternRules
        .asSequence()
        .filter { it.excludeFromSpend }
        .map { normalizeMerchantRuleKey(it.pattern) }
        .filter { it.isNotEmpty() }
        .distinct()
        .sorted()
        .toList()

private fun projectSpendAnnotations(
    annotations: Map<String, TransactionAnnotation>,
    manualIds: Set<String>,
): List<CashWalletAnnotationSpendSignature> =
    annotations
        .asSequence()
        .filter { (txId, _) -> txId in manualIds }
        .mapNotNull { (txId, annotation) ->
            val personalShare = annotation.personalSharePaise?.takeIf { it > 0L }
            val billedOverride = annotation.billedInrOverridePaise?.takeIf { it > 0L }
            val hasSpendRelevantField =
                annotation.excludedFromSpend ||
                    annotation.excludeFromSpendOverride != null ||
                    personalShare != null ||
                    billedOverride != null
            if (!hasSpendRelevantField) {
                null
            } else {
                CashWalletAnnotationSpendSignature(
                    transactionId = txId,
                    excludedFromSpend = annotation.excludedFromSpend,
                    excludeFromSpendOverride = annotation.excludeFromSpendOverride,
                    personalSharePaise = personalShare,
                    billedInrOverridePaise = billedOverride,
                )
            }
        }.sortedBy { it.transactionId }
        .toList()

private fun projectOfflineFxRates(offlineFxRates: Map<String, OfflineFxRate>): List<Pair<String, Long>> =
    offlineFxRates
        .values
        .asSequence()
        .filter { it.rateMicroInrPerUnit > 0L }
        .map { rate ->
            InrCurrencyFormatter.normalizeCurrencyCode(rate.currencyCode) to rate.rateMicroInrPerUnit
        }.sortedBy { it.first }
        .toList()

private fun projectShadowingExactMerchantKeys(
    merchantCategoryRules: Map<String, PassbookCategoryKey>,
    exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions>,
): List<String> =
    buildSet {
        for ((key, categoryKey) in merchantCategoryRules) {
            if (categoryKey.targetOrNull != null) {
                normalizeMerchantRuleKey(key).takeIf { it.isNotEmpty() }?.let(::add)
            }
        }
        for ((key, actions) in exactMerchantRuleActions) {
            val normalized = actions.normalized()
            if (normalized.hasAnyAction && !normalized.excludeFromSpend) {
                normalizeMerchantRuleKey(key).takeIf { it.isNotEmpty() }?.let(::add)
            }
        }
    }.sorted()
