package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import java.time.ZoneId

/**
 * Aggregated current-cycle Passbook spend across both SMS-derived transactions and manual entries.
 */
data class PassbookUnifiedCycleSpendSummary(
    val totalSpendInrPaise: Long,
    val smsSpendInrPaise: Long,
    val smsEntryCount: Int,
    val manualCashSpendInrPaise: Long,
    val manualCashEntryCount: Int,
    val unconvertedForeignEntryCount: Int = 0,
    val cycleStartInclusiveEpochMillis: Long = 0L,
    val cycleEndExclusiveEpochMillis: Long = 0L,
)

/**
 * Pure offline calculator that aggregates unified current-cycle Passbook spend across visible SMS
 * transactions and manual entries using the same canonical rules as [CashWalletCycleSpendCalculator]
 * and [PassbookBudgetAlertEvaluationSupport]:
 * - Active cycle bounds via [SmsDateFormatter.financialCycleYearMonthOf] /
 *   [SmsDateFormatter.financialCycleEpochBounds] (`financialMonthStartDay`)
 * - Hidden account and merged duplicate filtering via [PassbookTransactionVisibilityFilter]
 * - Per-debit linked refund deductions via [PassbookRefundMatchRanker.linkedRefundTotalsByDebitId]
 * - Merchant-rule exclusions honoring [TransactionAnnotation.excludeFromSpendOverride]
 * - Personal split shares, internal transfer/non-debit exclusions, and proportional offline FX
 *   scaling via [CashWalletCycleSpendCalculator.evaluateTransactionSpend]
 */
object PassbookUnifiedCycleSpendCalculator {
    @Suppress("LongParameterList")
    fun calculate(
        smsTransactions: List<FinancialTransaction>,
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
        hiddenAccountIds: Set<String> = emptySet(),
    ): PassbookUnifiedCycleSpendSummary {
        val (cycleStartInclusive, cycleEndExclusive) =
            CashWalletCycleSpendCalculator.resolveCycleBounds(
                targetEpochMillis = targetEpochMillis,
                financialMonthStartDay = financialMonthStartDay,
                zoneId = zoneId,
            )
        if (smsTransactions.isEmpty() && manualCashExpenses.isEmpty()) {
            return PassbookUnifiedCycleSpendSummary(
                totalSpendInrPaise = 0L,
                smsSpendInrPaise = 0L,
                smsEntryCount = 0,
                manualCashSpendInrPaise = 0L,
                manualCashEntryCount = 0,
                unconvertedForeignEntryCount = 0,
                cycleStartInclusiveEpochMillis = cycleStartInclusive,
                cycleEndExclusiveEpochMillis = cycleEndExclusive,
            )
        }
        val window = cycleStartInclusive until cycleEndExclusive
        val droppedIds = PassbookDuplicateMatcher.droppedTransactionIds(mergedDuplicateLinks)
        val refundTotalsByDebitId = PassbookRefundMatchRanker.linkedRefundTotalsByDebitId(refundLinks)
        val ruleIndex =
            compileSpendExclusionRuleIndex(
                merchantCategoryRules = merchantCategoryRules,
                merchantPatternRules = merchantPatternRules,
                exactMerchantRuleActions = exactMerchantRuleActions,
            )
        val visibleSms =
            PassbookTransactionVisibilityFilter.filterVisibleTransactions(
                transactions = smsTransactions,
                mergedDuplicateLinks = mergedDuplicateLinks,
                hiddenAccountIds = hiddenAccountIds,
            )

        val context =
            EvaluationContext(
                window = window,
                annotations = annotations,
                refundTotalsByDebitId = refundTotalsByDebitId,
                offlineFxRates = offlineFxRates,
                ruleIndex = ruleIndex,
                checkRules = !ruleIndex.isEmpty(),
            )
        val accumulator = SpendAccumulator()
        accumulateSmsTransactions(visibleSms, context, accumulator)
        accumulateManualExpenses(manualCashExpenses, droppedIds, hiddenAccountIds, context, accumulator)

        return PassbookUnifiedCycleSpendSummary(
            totalSpendInrPaise = accumulator.smsSpendPaise + accumulator.manualCashSpendPaise,
            smsSpendInrPaise = accumulator.smsSpendPaise,
            smsEntryCount = accumulator.smsEntryCount,
            manualCashSpendInrPaise = accumulator.manualCashSpendPaise,
            manualCashEntryCount = accumulator.manualCashEntryCount,
            unconvertedForeignEntryCount = accumulator.unconvertedForeignCount,
            cycleStartInclusiveEpochMillis = cycleStartInclusive,
            cycleEndExclusiveEpochMillis = cycleEndExclusive,
        )
    }

    private data class EvaluationContext(
        val window: LongRange,
        val annotations: Map<String, TransactionAnnotation>,
        val refundTotalsByDebitId: Map<String, Long>,
        val offlineFxRates: Map<String, OfflineFxRate>,
        val ruleIndex: CompiledMerchantRuleIndex,
        val checkRules: Boolean,
    )

    private class SpendAccumulator {
        var smsSpendPaise: Long = 0L
        var smsEntryCount: Int = 0
        var manualCashSpendPaise: Long = 0L
        var manualCashEntryCount: Int = 0
        var unconvertedForeignCount: Int = 0

        fun record(
            evaluated: EffectiveCycleTransactionSpend,
            isManualCashWallet: Boolean,
        ) {
            if (evaluated.effectiveInrSpendPaise > 0L) {
                if (isManualCashWallet) {
                    manualCashSpendPaise += evaluated.effectiveInrSpendPaise
                    manualCashEntryCount++
                } else {
                    smsSpendPaise += evaluated.effectiveInrSpendPaise
                    smsEntryCount++
                }
            } else if (evaluated.isUnconvertedForeign) {
                unconvertedForeignCount++
            }
        }
    }

    private fun accumulateSmsTransactions(
        visibleSms: List<FinancialTransaction>,
        context: EvaluationContext,
        accumulator: SpendAccumulator,
    ) {
        for (txn in visibleSms) {
            if (txn.occurredAtEpochMillis !in context.window) continue
            accumulator.record(evaluateTransaction(txn, context), isManualCashWallet = false)
        }
    }

    private fun accumulateManualExpenses(
        manualCashExpenses: List<ManualCashExpense>,
        droppedIds: Set<String>,
        hiddenAccountIds: Set<String>,
        context: EvaluationContext,
        accumulator: SpendAccumulator,
    ) {
        for (expense in manualCashExpenses) {
            if (expense.id in droppedIds || expense.occurredAtEpochMillis !in context.window) continue
            val txn = expense.toFinancialTransaction()
            if (!PassbookTransactionVisibilityFilter.isAccountVisible(txn.accountId, hiddenAccountIds)) continue
            accumulator.record(
                evaluated = evaluateTransaction(txn, context),
                isManualCashWallet = txn.accountId == MANUAL_CASH_ACCOUNT_ID,
            )
        }
    }

    private fun evaluateTransaction(
        txn: FinancialTransaction,
        context: EvaluationContext,
    ): EffectiveCycleTransactionSpend {
        val ruleExcluded = context.checkRules && context.ruleIndex.resolveActions(txn)?.excludeFromSpend == true
        return CashWalletCycleSpendCalculator.evaluateTransactionSpend(
            transaction = txn,
            annotation = context.annotations[txn.id],
            linkedRefundPaise = context.refundTotalsByDebitId[txn.id] ?: 0L,
            offlineFxRates = context.offlineFxRates,
            ruleExcludedFromSpend = ruleExcluded,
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
}
