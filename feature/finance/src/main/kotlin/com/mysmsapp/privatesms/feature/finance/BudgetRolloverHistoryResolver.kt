package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import java.time.YearMonth
import java.time.ZoneId

/**
 * Explicit lookback window contract required to evaluate budget rollovers without synthesizing
 * phantom `0L` spend surpluses for unloaded cycles.
 */
sealed interface RolloverWindowRequirement {
    /** No rollover budget is active and no rollover preview is requested. */
    data object None : RolloverWindowRequirement

    /** All active rollover budgets specify explicit start months; [startYearMonth] is the earliest. */
    data class ExplicitStart(
        val startYearMonth: YearMonth,
    ) : RolloverWindowRequirement

    /**
     * At least one active rollover budget has no explicit start month (or an unbounded preview is
     * requested), requiring the full [PassbookBudgetCalculator.MAX_ROLLOVER_LOOKBACK_CYCLES] window.
     */
    data object FullLookback : RolloverWindowRequirement
}

/**
 * Typed historical spend output returned by [BudgetRolloverHistoryResolver], pairing per-cycle
 * unfiltered spend snapshots with the exact set of prior cycles that were actually loaded.
 */
data class RolloverHistoryResult(
    val snapshotsByYearMonth: Map<String, PassbookMonthlySpendSnapshot> = emptyMap(),
    val loadedLookbackMonths: Set<YearMonth> = emptySet(),
) {
    companion object {
        val EMPTY: RolloverHistoryResult = RolloverHistoryResult()
    }
}

/**
 * Inputs for resolving unfiltered all-accounts historical spend snapshots across rollover lookback
 * cycles. Intentionally omits any `selectedAccountId` parameter so account-filtered UI views can
 * never distort global budget rollover carryovers.
 */
data class RolloverHistoryResolutionInput(
    val lookbackMonths: List<YearMonth>,
    val transactions: List<FinancialTransaction>,
    val manualCashExpenses: List<ManualCashExpense> = emptyList(),
    val hiddenAccountIds: Set<String> = emptySet(),
    val categoryKeyOverrides: Map<String, PassbookCategoryKey> = emptyMap(),
    val merchantCategoryRules: Map<String, PassbookCategoryKey> = emptyMap(),
    val customCategories: List<PassbookCustomCategory> = emptyList(),
    val transactionAnnotations: Map<String, TransactionAnnotation> = emptyMap(),
    val refundLinks: List<RefundLink> = emptyList(),
    val financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
    val zoneId: ZoneId = ZoneId.systemDefault(),
    val loadedWindowBounds: Pair<Long, Long>? = null,
)

/**
 * Pure, framework-independent domain resolver for Passbook budget rollover lookback bounds and
 * unfiltered all-accounts historical spend snapshots.
 *
 * Shared by both [PassbookViewModel] (UI + editor previews) and
 * [PassbookBudgetAlertEvaluationSupport] (offline background alerts) so all surfaces evaluate
 * identical rollover windows and carryovers.
 */
@Suppress("TooManyFunctions")
object BudgetRolloverHistoryResolver {
    fun resolveWindowRequirement(
        budgets: List<PassbookBudgetConfig>,
        activeYearMonth: YearMonth? = null,
        includeEditorPreview: Boolean = false,
        previewStartYearMonth: YearMonth? = null,
    ): RolloverWindowRequirement {
        val recurringByScope =
            budgets
                .filter { it.yearMonth.isBlank() && it.limitPaise > 0L }
                .associateBy { it.scopeKey }

        val candidateConfigs =
            if (activeYearMonth != null) {
                resolveEffectiveBudgets(activeYearMonth.toString(), budgets).values
            } else {
                budgets.filter { it.limitPaise > 0L }
            }

        var requirement: RolloverWindowRequirement = RolloverWindowRequirement.None
        for (config in candidateConfigs) {
            if (!config.rolloverPolicy.isEnabled) continue
            val parsedStart =
                resolveConfigStartYearMonth(config, recurringByScope)
                    ?: return RolloverWindowRequirement.FullLookback
            if (activeYearMonth != null && !parsedStart.isBefore(activeYearMonth)) continue
            requirement = mergeExplicitStart(requirement, parsedStart)
        }

        return applyPreviewRequirement(
            current = requirement,
            activeYearMonth = activeYearMonth,
            includeEditorPreview = includeEditorPreview,
            previewStartYearMonth = previewStartYearMonth,
        )
    }

    private fun resolveConfigStartYearMonth(
        config: PassbookBudgetConfig,
        recurringByScope: Map<String, PassbookBudgetConfig>,
    ): YearMonth? {
        val rawStart =
            config.rolloverStartYearMonth?.trim()?.takeIf { it.isNotEmpty() }
                ?: recurringByScope[config.scopeKey]?.rolloverStartYearMonth?.trim()?.takeIf { it.isNotEmpty() }
        return parseYearMonthOrNull(rawStart)
    }

    private fun applyPreviewRequirement(
        current: RolloverWindowRequirement,
        activeYearMonth: YearMonth?,
        includeEditorPreview: Boolean,
        previewStartYearMonth: YearMonth?,
    ): RolloverWindowRequirement {
        if (!includeEditorPreview) return current
        if (previewStartYearMonth == null) return RolloverWindowRequirement.FullLookback
        return if (activeYearMonth == null || previewStartYearMonth.isBefore(activeYearMonth)) {
            mergeExplicitStart(current, previewStartYearMonth)
        } else {
            current
        }
    }

    fun resolveLookbackYearMonths(
        activeYearMonth: YearMonth,
        requirement: RolloverWindowRequirement,
    ): List<YearMonth> {
        val minAllowedStart = activeYearMonth.minusMonths(PassbookBudgetCalculator.MAX_ROLLOVER_LOOKBACK_CYCLES)
        val start =
            when (requirement) {
                RolloverWindowRequirement.None -> return emptyList()
                RolloverWindowRequirement.FullLookback -> minAllowedStart
                is RolloverWindowRequirement.ExplicitStart -> {
                    if (!requirement.startYearMonth.isBefore(activeYearMonth)) return emptyList()
                    if (requirement.startYearMonth.isBefore(minAllowedStart)) {
                        minAllowedStart
                    } else {
                        requirement.startYearMonth
                    }
                }
            }
        return buildList {
            var cursor = start
            while (cursor.isBefore(activeYearMonth)) {
                add(cursor)
                cursor = cursor.plusMonths(1)
            }
        }
    }

    fun resolveWindowStartMonth(
        activeMonth: YearMonth,
        baseStartMonth: YearMonth,
        requirement: RolloverWindowRequirement,
    ): YearMonth {
        val earliestRolloverMonth =
            resolveLookbackYearMonths(
                activeYearMonth = activeMonth,
                requirement = requirement,
            ).firstOrNull() ?: return baseStartMonth
        return minOf(baseStartMonth, earliestRolloverMonth)
    }

    fun resolveLoadedLookbackMonths(
        lookbackMonths: List<YearMonth>,
        loadedWindowBounds: Pair<Long, Long>?,
        financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Set<YearMonth> {
        if (lookbackMonths.isEmpty()) return emptySet()
        if (loadedWindowBounds == null) return lookbackMonths.toSet()
        val normalizedStartDay = SmsDateFormatter.normalizeFinancialMonthStartDay(financialMonthStartDay)
        val (loadedStartInclusive, loadedEndExclusive) = loadedWindowBounds
        return lookbackMonths
            .asSequence()
            .filter { ym ->
                val (cycleStart, cycleEnd) =
                    SmsDateFormatter.financialCycleEpochBounds(
                        cycleYearMonth = ym,
                        startDay = normalizedStartDay,
                        zoneId = zoneId,
                    )
                cycleStart >= loadedStartInclusive && cycleEnd <= loadedEndExclusive
            }.toSet()
    }

    fun resolveHistoricalSpend(input: RolloverHistoryResolutionInput): RolloverHistoryResult {
        if (input.lookbackMonths.isEmpty()) return RolloverHistoryResult.EMPTY
        val normalizedStartDay = SmsDateFormatter.normalizeFinancialMonthStartDay(input.financialMonthStartDay)
        val loadedLookbackMonths =
            resolveLoadedLookbackMonths(
                lookbackMonths = input.lookbackMonths,
                loadedWindowBounds = input.loadedWindowBounds,
                financialMonthStartDay = normalizedStartDay,
                zoneId = input.zoneId,
            )
        if (loadedLookbackMonths.isEmpty()) return RolloverHistoryResult.EMPTY

        val eligibleTransactions =
            collectAllAccountsEligibleTransactions(
                transactions = input.transactions,
                manualCashExpenses = input.manualCashExpenses,
                hiddenAccountIds = input.hiddenAccountIds,
            )
        val txnsByYearMonth =
            groupTransactionsByLoadedCycle(
                eligibleTransactions = eligibleTransactions,
                loadedLookbackMonths = loadedLookbackMonths,
                financialMonthStartDay = normalizedStartDay,
                zoneId = input.zoneId,
            )
        if (txnsByYearMonth.isEmpty()) {
            return RolloverHistoryResult(
                snapshotsByYearMonth = emptyMap(),
                loadedLookbackMonths = loadedLookbackMonths,
            )
        }

        val manualCategories =
            input.manualCashExpenses
                .mapNotNull { exp -> exp.category?.let { exp.id to it } }
                .toMap()
        val refundTotalsByDebitId = PassbookRefundMatchRanker.linkedRefundTotalsByDebitId(input.refundLinks)
        val customCategoriesById = input.customCategories.associateBy { it.id }
        val validCustomIds = customCategoriesById.keys

        val snapshots = LinkedHashMap<String, PassbookMonthlySpendSnapshot>(txnsByYearMonth.size)
        for ((ymKey, cycleTxns) in txnsByYearMonth) {
            snapshots[ymKey] =
                aggregateCycleSnapshot(
                    cycleTransactions = cycleTxns,
                    categoryKeyOverrides = input.categoryKeyOverrides,
                    manualCategories = manualCategories,
                    merchantCategoryRules = input.merchantCategoryRules,
                    customCategoriesById = customCategoriesById,
                    validCustomIds = validCustomIds,
                    transactionAnnotations = input.transactionAnnotations,
                    refundTotalsByDebitId = refundTotalsByDebitId,
                )
        }

        return RolloverHistoryResult(
            snapshotsByYearMonth = snapshots,
            loadedLookbackMonths = loadedLookbackMonths,
        )
    }

    private fun groupTransactionsByLoadedCycle(
        eligibleTransactions: List<FinancialTransaction>,
        loadedLookbackMonths: Set<YearMonth>,
        financialMonthStartDay: Int,
        zoneId: ZoneId,
    ): Map<String, List<FinancialTransaction>> {
        if (eligibleTransactions.isEmpty()) return emptyMap()
        val txnsByYearMonth = LinkedHashMap<String, MutableList<FinancialTransaction>>()
        for (txn in eligibleTransactions) {
            val cycleYm =
                SmsDateFormatter.financialCycleYearMonthOf(
                    epochMillis = txn.occurredAtEpochMillis,
                    startDay = financialMonthStartDay,
                    zoneId = zoneId,
                )
            if (cycleYm in loadedLookbackMonths) {
                txnsByYearMonth.getOrPut(cycleYm.toString()) { mutableListOf() }.add(txn)
            }
        }
        return txnsByYearMonth
    }

    private fun collectAllAccountsEligibleTransactions(
        transactions: List<FinancialTransaction>,
        manualCashExpenses: List<ManualCashExpense>,
        hiddenAccountIds: Set<String>,
    ): List<FinancialTransaction> {
        val seenIds = HashSet<String>(transactions.size + manualCashExpenses.size)
        return buildList(transactions.size + manualCashExpenses.size) {
            for (txn in transactions) {
                if (txn.isInr && txn.accountId !in hiddenAccountIds && seenIds.add(txn.id)) {
                    add(txn)
                }
            }
            if (MANUAL_CASH_ACCOUNT_ID !in hiddenAccountIds) {
                for (expense in manualCashExpenses) {
                    if (seenIds.add(expense.id)) {
                        val txn = expense.toFinancialTransaction()
                        if (txn.isInr && txn.accountId !in hiddenAccountIds) {
                            add(txn)
                        }
                    }
                }
            }
        }
    }

    @Suppress("LongParameterList")
    private fun aggregateCycleSnapshot(
        cycleTransactions: List<FinancialTransaction>,
        categoryKeyOverrides: Map<String, PassbookCategoryKey>,
        manualCategories: Map<String, PassbookExpenseCategory>,
        merchantCategoryRules: Map<String, PassbookCategoryKey>,
        customCategoriesById: Map<String, PassbookCustomCategory>,
        validCustomIds: Set<String>,
        transactionAnnotations: Map<String, TransactionAnnotation>,
        refundTotalsByDebitId: Map<String, Long>,
    ): PassbookMonthlySpendSnapshot {
        var netSpendPaise = 0L
        val categoryTotalsByKeyPaise = LinkedHashMap<PassbookCategoryKey, Long>()
        for (txn in cycleTransactions) {
            val overrideKey = categoryKeyOverrides[txn.id] ?: manualCategories[txn.id]?.let(PassbookCategoryKey::of)
            val resolvedKey =
                PassbookExpenseCategorizer.categorizeKey(
                    txn = txn,
                    categoryOverrideKey = overrideKey,
                    merchantRules = merchantCategoryRules,
                    validCustomCategoryIds = validCustomIds,
                )
            val fallbackCategory = resolvePassbookCategory(resolvedKey, customCategoriesById)
            val allocations =
                resolveCategoryAllocationsPaise(
                    transaction = txn,
                    annotation = transactionAnnotations[txn.id],
                    fallbackCategory = fallbackCategory,
                    customCategoriesById = customCategoriesById,
                    linkedRefundPaise = refundTotalsByDebitId[txn.id] ?: 0L,
                )
            for (allocation in allocations) {
                netSpendPaise += allocation.amountPaise
                categoryTotalsByKeyPaise[allocation.categoryKey] =
                    (categoryTotalsByKeyPaise[allocation.categoryKey] ?: 0L) + allocation.amountPaise
            }
        }
        return PassbookMonthlySpendSnapshot(
            netSpendPaise = netSpendPaise,
            categoryTotalsByKeyPaise = categoryTotalsByKeyPaise,
        )
    }

    private fun mergeExplicitStart(
        current: RolloverWindowRequirement,
        candidate: YearMonth,
    ): RolloverWindowRequirement =
        when (current) {
            RolloverWindowRequirement.FullLookback -> RolloverWindowRequirement.FullLookback
            RolloverWindowRequirement.None -> RolloverWindowRequirement.ExplicitStart(candidate)
            is RolloverWindowRequirement.ExplicitStart ->
                RolloverWindowRequirement.ExplicitStart(minOf(current.startYearMonth, candidate))
        }

    private fun resolveEffectiveBudgets(
        activeYearMonth: String,
        budgets: List<PassbookBudgetConfig>,
    ): Map<String, PassbookBudgetConfig> {
        val recurring = LinkedHashMap<String, PassbookBudgetConfig>()
        val monthSpecific = LinkedHashMap<String, PassbookBudgetConfig>()
        for (budget in budgets) {
            if (budget.limitPaise <= 0L) continue
            if (budget.yearMonth.isBlank()) {
                recurring[budget.scopeKey] = budget
            } else if (activeYearMonth.isNotBlank() && budget.yearMonth == activeYearMonth) {
                monthSpecific[budget.scopeKey] = budget
            }
        }
        val merged = LinkedHashMap<String, PassbookBudgetConfig>(recurring)
        merged.putAll(monthSpecific)
        return merged
    }

    private fun parseYearMonthOrNull(raw: String?): YearMonth? =
        raw?.trim()?.takeIf { it.isNotEmpty() }?.let { value ->
            runCatching { YearMonth.parse(value) }.getOrNull()
        }
}
