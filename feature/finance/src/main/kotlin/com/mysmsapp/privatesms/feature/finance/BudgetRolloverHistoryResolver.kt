package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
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
    val merchantPatternRules: List<PassbookMerchantPatternRule> = emptyList(),
    val exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions> = emptyMap(),
    val customCategories: List<PassbookCustomCategory> = emptyList(),
    val transactionAnnotations: Map<String, TransactionAnnotation> = emptyMap(),
    val refundLinks: List<RefundLink> = emptyList(),
    val financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
    val zoneId: ZoneId = ZoneId.systemDefault(),
    val loadedWindowBounds: Pair<Long, Long>? = null,
    val offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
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
                .associateBy { PassbookMonthlyBudgetEntity.canonicalizeScopeKey(it.scopeKey) }

        val candidateConfigs =
            if (activeYearMonth != null) {
                PassbookBudgetCalculator.resolveEffectiveBudgets(activeYearMonth.toString(), budgets).values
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
        val canonicalScopeKey = PassbookMonthlyBudgetEntity.canonicalizeScopeKey(config.scopeKey)
        val rawStart =
            config.rolloverStartYearMonth?.trim()?.takeIf { it.isNotEmpty() }
                ?: recurringByScope[canonicalScopeKey]?.rolloverStartYearMonth?.trim()?.takeIf { it.isNotEmpty() }
        return PassbookBudgetCalculator.parseYearMonthOrNull(rawStart)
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
        if (eligibleTransactions.isEmpty()) {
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
        val compiledRuleIndex = compileMerchantRuleIndex(input)
        val effectiveAnnotations =
            resolveEffectiveAnnotationsForRollover(
                transactions = eligibleTransactions,
                manualAnnotations = input.transactionAnnotations,
                compiledRuleIndex = compiledRuleIndex,
            )
        val snapshots =
            PassbookAnalyticsCalculator.computeHistoricalMonthlySpend(
                settledActivity = eligibleTransactions,
                lookbackMonths = input.lookbackMonths.filter { it in loadedLookbackMonths },
                selectedAccountId = null,
                categorizer = buildAllAccountsCategorizer(input, manualCategories, compiledRuleIndex),
                annotations = effectiveAnnotations,
                refundTotalsByDebitId = refundTotalsByDebitId,
                customCategories = input.customCategories,
                financialMonthStartDay = normalizedStartDay,
                zoneId = input.zoneId,
                includeZeroSpendMonths = false,
                offlineFxRates = input.offlineFxRates,
            )

        return RolloverHistoryResult(
            snapshotsByYearMonth = snapshots,
            loadedLookbackMonths = loadedLookbackMonths,
        )
    }

    private fun compileMerchantRuleIndex(input: RolloverHistoryResolutionInput): CompiledMerchantRuleIndex =
        CompiledMerchantRuleIndex.compile(
            exactRules = input.merchantCategoryRules,
            patternRules = input.merchantPatternRules,
            exactRuleActions = input.exactMerchantRuleActions,
        )

    private fun resolveEffectiveAnnotationsForRollover(
        transactions: List<FinancialTransaction>,
        manualAnnotations: Map<String, TransactionAnnotation>,
        compiledRuleIndex: CompiledMerchantRuleIndex,
    ): Map<String, TransactionAnnotation> {
        if (compiledRuleIndex.isEmpty()) return manualAnnotations
        var updated: MutableMap<String, TransactionAnnotation>? = null
        for (txn in transactions) {
            val ruleActions = compiledRuleIndex.resolveActions(txn) ?: continue
            if (!ruleActions.excludeFromSpend) continue
            val manual = manualAnnotations[txn.id]
            val effective =
                resolveEffectiveTransactionOverlay(
                    transaction = txn,
                    annotation = manual,
                    ruleActions = ruleActions,
                ).toEffectiveAnnotation(txn.id, manual)
            if (effective != null && effective != manual) {
                val target = updated ?: LinkedHashMap(manualAnnotations).also { updated = it }
                target[txn.id] = effective
            }
        }
        return updated ?: manualAnnotations
    }

    private fun buildAllAccountsCategorizer(
        input: RolloverHistoryResolutionInput,
        manualCategories: Map<String, PassbookExpenseCategory>,
        compiledRuleIndex: CompiledMerchantRuleIndex,
    ): (FinancialTransaction) -> PassbookResolvedCategory {
        val customCategoriesById =
            if (input.customCategories.isEmpty()) emptyMap() else input.customCategories.associateBy { it.id }
        val validCustomIds = customCategoriesById.keys
        return { txn ->
            val overrideKey =
                input.categoryKeyOverrides[txn.id]
                    ?: manualCategories[txn.id]?.let(PassbookCategoryKey::of)
            val resolvedKey =
                PassbookExpenseCategorizer.categorizeKey(
                    txn = txn,
                    categoryOverrideKey = overrideKey,
                    compiledRuleIndex = compiledRuleIndex,
                    validCustomCategoryIds = validCustomIds,
                )
            resolvePassbookCategory(resolvedKey, customCategoriesById)
        }
    }

    private fun collectAllAccountsEligibleTransactions(
        transactions: List<FinancialTransaction>,
        manualCashExpenses: List<ManualCashExpense>,
        hiddenAccountIds: Set<String>,
    ): List<FinancialTransaction> {
        val seenIds = HashSet<String>(transactions.size + manualCashExpenses.size)
        return buildList(transactions.size + manualCashExpenses.size) {
            for (txn in transactions) {
                if (txn.accountId !in hiddenAccountIds && seenIds.add(txn.id)) {
                    add(txn)
                }
            }
            for (expense in manualCashExpenses) {
                if (seenIds.add(expense.id)) {
                    val txn = expense.toFinancialTransaction()
                    if (txn.accountId !in hiddenAccountIds) {
                        add(txn)
                    }
                }
            }
        }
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
}
