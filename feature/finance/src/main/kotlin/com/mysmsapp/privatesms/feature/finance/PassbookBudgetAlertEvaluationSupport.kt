package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.PassbookCategoryOverrideDao
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetDao
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import java.time.YearMonth
import java.time.ZoneId

data class PassbookBudgetEvaluationDaos(
    val budgetDao: PassbookMonthlyBudgetDao,
    val categoryOverrideDao: PassbookCategoryOverrideDao,
    val appMetadataDao: AppMetadataDao,
)

/**
 * Offline evaluator that computes monthly overall and per-category budget summaries directly from
 * SQLCipher Passbook stores (budgets, category overrides, custom categories, merchant rules, and
 * spend annotations/refund links) using [PassbookExpenseCategorizer] and
 * [PassbookBudgetCalculator.computeSummaryByCategoryKey].
 */
@Suppress("TooManyFunctions")
object PassbookBudgetAlertEvaluationSupport {
    suspend fun readFinancialMonthStartDay(appMetadataDao: AppMetadataDao): Int =
        PassbookLocalMetadataCodec.readFinancialMonthStartDay(appMetadataDao)

    fun yearMonthOf(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
    ): YearMonth =
        SmsDateFormatter.financialCycleYearMonthOf(
            epochMillis = epochMillis,
            startDay = financialMonthStartDay,
            zoneId = zoneId,
        )

    fun monthEpochBounds(
        yearMonth: YearMonth,
        zoneId: ZoneId = ZoneId.systemDefault(),
        financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
    ): Pair<Long, Long> =
        SmsDateFormatter.financialCycleEpochBounds(
            cycleYearMonth = yearMonth,
            startDay = financialMonthStartDay,
            zoneId = zoneId,
        )

    private val BUDGET_EVALUATION_BASE_METADATA_KEYS: List<String> =
        listOf(
            PassbookCustomCategoryCodec.METADATA_KEY_CUSTOM_CATEGORIES,
            PassbookCustomCategoryCodec.METADATA_KEY_MERCHANT_CATEGORY_RULES,
            RoomPassbookLocalMetadataStore.METADATA_KEY_MANUAL_EXPENSES,
            RoomPassbookLocalMetadataStore.METADATA_KEY_ANNOTATIONS,
            RoomPassbookLocalMetadataStore.METADATA_KEY_HIDDEN_ACCOUNTS,
            RoomPassbookLocalMetadataStore.METADATA_KEY_REFUND_LINKS,
            RoomPassbookLocalMetadataStore.METADATA_KEY_OFFLINE_FX_RATES,
            RoomPassbookLocalMetadataStore.METADATA_KEY_MERGED_DUPLICATE_LINKS,
            PassbookBudgetAlertKeys.WARNING_THRESHOLDS_BY_SCOPE,
        )

    private val BUDGET_EVALUATION_METADATA_KEYS_WITH_CYCLE_START: List<String> =
        BUDGET_EVALUATION_BASE_METADATA_KEYS + RoomPassbookLocalMetadataStore.METADATA_KEY_FINANCIAL_MONTH_START_DAY

    @Suppress("LongMethod", "LongParameterList")
    suspend fun evaluateCurrentMonthSummary(
        yearMonth: YearMonth,
        monthTransactions: List<FinancialTransaction>,
        daos: PassbookBudgetEvaluationDaos,
        monthBounds: Pair<Long, Long>? = null,
        zoneId: ZoneId = ZoneId.systemDefault(),
        financialMonthStartDay: Int? = null,
        loadHistoricalTransactions: (suspend (Long, Long) -> List<FinancialTransaction>)? = null,
    ): PassbookBudgetSummary {
        val activeYearMonth = yearMonth.toString()
        val initialBudgets = loadBudgetConfigs(daos.budgetDao, activeYearMonth)
        if (initialBudgets.isEmpty()) {
            return PassbookBudgetSummary(activeYearMonth = activeYearMonth)
        }
        val includeFinancialMonthStartDay = monthBounds == null && financialMonthStartDay == null
        val evaluationMeta =
            readEvaluationMetadata(
                appMetadataDao = daos.appMetadataDao,
                includeFinancialMonthStartDay = includeFinancialMonthStartDay,
            )
        val customMeta = evaluationMeta.customMeta
        val localMeta = evaluationMeta.localMeta
        val warningThresholdsByScope = evaluationMeta.warningThresholdsByScope
        val resolvedStartDay =
            financialMonthStartDay?.let(SmsDateFormatter::normalizeFinancialMonthStartDay)
                ?: localMeta.financialMonthStartDay
        val effectiveBounds =
            monthBounds
                ?: monthEpochBounds(
                    yearMonth = yearMonth,
                    zoneId = zoneId,
                    financialMonthStartDay = resolvedStartDay,
                )
        val window = effectiveBounds.first until effectiveBounds.second
        val eligibleTransactions =
            collectEligibleTransactions(
                monthTransactions = monthTransactions,
                localMeta = localMeta,
                window = window,
            )
        val validCustomIds = customMeta.customCategories.mapTo(HashSet(customMeta.customCategories.size)) { it.id }

        val rolloverRequirement =
            BudgetRolloverHistoryResolver.resolveWindowRequirement(
                budgets = initialBudgets,
                activeYearMonth = yearMonth,
            )
        val lookbackMonths =
            BudgetRolloverHistoryResolver.resolveLookbackYearMonths(
                activeYearMonth = yearMonth,
                requirement = rolloverRequirement,
            )
        val allBudgets: List<PassbookBudgetConfig>
        val rolloverHistory: RolloverHistoryResult
        val categoryKeyOverrides: Map<String, PassbookCategoryKey>

        if (lookbackMonths.isEmpty()) {
            allBudgets = initialBudgets
            rolloverHistory = RolloverHistoryResult.EMPTY
            categoryKeyOverrides =
                loadCategoryKeyOverrides(
                    categoryOverrideDao = daos.categoryOverrideDao,
                    transactionIds = eligibleTransactions.map { it.id },
                    validCustomIds = validCustomIds,
                )
        } else {
            val lookbackYearMonthStrings = lookbackMonths.map { it.toString() }
            allBudgets =
                daos.budgetDao
                    .getForYearMonthsAndRecurring(lookbackYearMonthStrings + activeYearMonth)
                    .toCanonicalBudgetConfigs()
            val earliestBounds =
                monthEpochBounds(
                    yearMonth = lookbackMonths.first(),
                    zoneId = zoneId,
                    financialMonthStartDay = resolvedStartDay,
                )
            val hasHistoricalLoader = loadHistoricalTransactions != null
            val rawHistoricalTxns =
                if (loadHistoricalTransactions != null) {
                    loadHistoricalTransactions(earliestBounds.first, effectiveBounds.first)
                } else {
                    emptyList()
                }
            val historicalWindow = earliestBounds.first until effectiveBounds.first
            val eligibleHistoricalTxns =
                if (hasHistoricalLoader) {
                    collectEligibleTransactions(
                        monthTransactions = rawHistoricalTxns,
                        localMeta = localMeta,
                        window = historicalWindow,
                    )
                } else {
                    emptyList()
                }
            val allTxnIds =
                buildList(eligibleTransactions.size + eligibleHistoricalTxns.size) {
                    eligibleTransactions.forEach { add(it.id) }
                    eligibleHistoricalTxns.forEach { add(it.id) }
                }.distinct()
            categoryKeyOverrides =
                loadCategoryKeyOverrides(
                    categoryOverrideDao = daos.categoryOverrideDao,
                    transactionIds = allTxnIds,
                    validCustomIds = validCustomIds,
                )
            rolloverHistory =
                if (hasHistoricalLoader) {
                    val droppedIds = PassbookDuplicateMatcher.droppedTransactionIds(localMeta.mergedDuplicateLinks)
                    val eligibleManualExpenses =
                        if (droppedIds.isEmpty()) {
                            localMeta.expenses
                        } else {
                            localMeta.expenses.filterNot { it.id in droppedIds }
                        }
                    BudgetRolloverHistoryResolver.resolveHistoricalSpend(
                        RolloverHistoryResolutionInput(
                            lookbackMonths = lookbackMonths,
                            transactions = eligibleHistoricalTxns,
                            manualCashExpenses = eligibleManualExpenses,
                            hiddenAccountIds = localMeta.hiddenAccountIds,
                            categoryKeyOverrides = categoryKeyOverrides,
                            merchantCategoryRules = customMeta.merchantRules,
                            merchantPatternRules = customMeta.merchantPatternRules,
                            exactMerchantRuleActions = customMeta.exactMerchantRuleActions,
                            customCategories = customMeta.customCategories,
                            transactionAnnotations = localMeta.annotations,
                            refundLinks = localMeta.refundLinks,
                            financialMonthStartDay = resolvedStartDay,
                            zoneId = zoneId,
                            loadedWindowBounds = earliestBounds.first to effectiveBounds.first,
                            offlineFxRates = localMeta.offlineFxRates,
                        ),
                    )
                } else {
                    RolloverHistoryResult.EMPTY
                }
        }

        val aggregatedSpend =
            aggregateMonthlySpend(
                eligibleTransactions = eligibleTransactions,
                customMeta = customMeta,
                localMeta = localMeta,
                categoryKeyOverrides = categoryKeyOverrides,
                validCustomIds = validCustomIds,
            )

        return PassbookBudgetCalculator.computeSummaryByCategoryKey(
            activeYearMonth = activeYearMonth,
            netSpendPaise = aggregatedSpend.netSpendPaise,
            categoryTotalsByKeyPaise = aggregatedSpend.categoryTotalsByKeyPaise,
            budgets = allBudgets,
            customCategories = customMeta.customCategories,
            historicalSpendByYearMonth = rolloverHistory.snapshotsByYearMonth,
            loadedLookbackMonths = rolloverHistory.loadedLookbackMonths,
            merchantTotalsByKeyPaise = aggregatedSpend.merchantTotalsByKeyPaise,
            merchantDisplayNamesByKey = aggregatedSpend.merchantDisplayNamesByKey,
            warningThresholdsByScope = warningThresholdsByScope,
        )
    }

    private data class EvaluationMetadata(
        val customMeta: PersistedPassbookCustomCategoryMetadata,
        val localMeta: PersistedPassbookLocalMetadata,
        val warningThresholdsByScope: Map<String, Int>,
    )

    private suspend fun readEvaluationMetadata(
        appMetadataDao: AppMetadataDao,
        includeFinancialMonthStartDay: Boolean,
    ): EvaluationMetadata {
        val keys =
            if (includeFinancialMonthStartDay) {
                BUDGET_EVALUATION_METADATA_KEYS_WITH_CYCLE_START
            } else {
                BUDGET_EVALUATION_BASE_METADATA_KEYS
            }
        val valuesByKey =
            appMetadataDao
                .getByKeys(keys)
                .associate { it.metadataKey to it.metadataValue }
        val customMeta = PassbookCustomCategoryCodec.decodeFromValues(valuesByKey)
        val localMeta =
            PassbookLocalMetadataCodec.decodeForBudgetEvaluation(
                valuesByKey = valuesByKey,
                includeFinancialMonthStartDay = includeFinancialMonthStartDay,
            )
        val warningThresholdsByScope =
            PassbookBudgetAlertKeys.decodeWarningThresholds(
                valuesByKey[PassbookBudgetAlertKeys.WARNING_THRESHOLDS_BY_SCOPE],
            )
        return EvaluationMetadata(
            customMeta = customMeta,
            localMeta = localMeta,
            warningThresholdsByScope = warningThresholdsByScope,
        )
    }

    private suspend fun loadBudgetConfigs(
        budgetDao: PassbookMonthlyBudgetDao,
        activeYearMonth: String,
    ): List<PassbookBudgetConfig> = budgetDao.getForYearMonthAndRecurring(activeYearMonth).toCanonicalBudgetConfigs()

    private fun collectEligibleTransactions(
        monthTransactions: List<FinancialTransaction>,
        localMeta: PersistedPassbookLocalMetadata,
        window: LongRange,
    ): List<FinancialTransaction> {
        val visibleTransactions =
            PassbookTransactionVisibilityFilter.filterVisibleTransactions(
                transactions = monthTransactions,
                mergedDuplicateLinks = localMeta.mergedDuplicateLinks,
                hiddenAccountIds = localMeta.hiddenAccountIds,
            )
        val droppedIds = PassbookDuplicateMatcher.droppedTransactionIds(localMeta.mergedDuplicateLinks)
        return buildList {
            for (txn in visibleTransactions) {
                val hasInrAmount =
                    txn.isInr ||
                        PassbookOfflineFxResolver.resolveInrPaise(
                            transaction = txn,
                            annotation = localMeta.annotations[txn.id],
                            offlineFxRates = localMeta.offlineFxRates,
                        ) != null
                if (txn.occurredAtEpochMillis in window && hasInrAmount) {
                    add(txn)
                }
            }
            for (expense in localMeta.expenses) {
                if (expense.occurredAtEpochMillis in window && expense.id !in droppedIds) {
                    val txn = expense.toFinancialTransaction()
                    val hasInrAmount =
                        txn.isInr ||
                            PassbookOfflineFxResolver.resolveInrPaise(
                                transaction = txn,
                                annotation = localMeta.annotations[txn.id],
                                offlineFxRates = localMeta.offlineFxRates,
                            ) != null
                    if (
                        PassbookTransactionVisibilityFilter.isAccountVisible(
                            txn.accountId,
                            localMeta.hiddenAccountIds,
                        ) &&
                        hasInrAmount
                    ) {
                        add(txn)
                    }
                }
            }
        }
    }

    private suspend fun loadCategoryKeyOverrides(
        categoryOverrideDao: PassbookCategoryOverrideDao,
        transactionIds: List<String>,
        validCustomIds: Set<String>,
    ): Map<String, PassbookCategoryKey> {
        if (transactionIds.isEmpty()) return emptyMap()
        return categoryOverrideDao
            .getByTransactionIds(transactionIds)
            .mapNotNull { entity ->
                val key = PassbookCategoryKey.fromPersistedOrNull(entity.categoryName) ?: return@mapNotNull null
                if (key.isCustom && key.customIdOrNull !in validCustomIds) return@mapNotNull null
                entity.transactionId to key
            }.toMap()
    }

    private data class AggregatedMonthlySpend(
        val netSpendPaise: Long,
        val categoryTotalsByKeyPaise: Map<PassbookCategoryKey, Long>,
        val merchantTotalsByKeyPaise: Map<String, Long>,
        val merchantDisplayNamesByKey: Map<String, String>,
    )

    private fun aggregateMonthlySpend(
        eligibleTransactions: List<FinancialTransaction>,
        customMeta: PersistedPassbookCustomCategoryMetadata,
        localMeta: PersistedPassbookLocalMetadata,
        categoryKeyOverrides: Map<String, PassbookCategoryKey>,
        validCustomIds: Set<String>,
    ): AggregatedMonthlySpend {
        val manualCategories =
            localMeta.expenses
                .mapNotNull { exp -> exp.category?.let { exp.id to it } }
                .toMap()
        val refundTotalsByDebitId = PassbookRefundMatchRanker.linkedRefundTotalsByDebitId(localMeta.refundLinks)
        val customCategoriesById = customMeta.customCategories.associateBy { it.id }
        val compiledRuleIndex = compileAlertRuleIndex(customMeta)
        val projection =
            effectiveMerchantBudgetTransactions(
                transactions = eligibleTransactions,
                manualAnnotations = localMeta.annotations,
                compiledRuleIndex = compiledRuleIndex,
            )
        var netSpendPaise = 0L
        val categoryTotalsByKeyPaise = LinkedHashMap<PassbookCategoryKey, Long>()
        val merchantTotalsByKeyPaise = LinkedHashMap<String, Long>()
        val merchantDisplayNamesByKey = LinkedHashMap<String, String>()
        for (index in eligibleTransactions.indices) {
            val rawTxn = eligibleTransactions[index]
            val projectedTxn = projection.projectedTransactions[index]
            val overrideKey =
                categoryKeyOverrides[rawTxn.id] ?: manualCategories[rawTxn.id]?.let(PassbookCategoryKey::of)
            val resolvedKey =
                PassbookExpenseCategorizer.categorizeKey(rawTxn, overrideKey, compiledRuleIndex, validCustomIds)
            val allocations =
                resolveCategoryAllocationsInrPaise(
                    transaction = rawTxn,
                    annotation = projection.effectiveAnnotations[rawTxn.id],
                    fallbackCategory = resolvePassbookCategory(resolvedKey, customCategoriesById),
                    customCategoriesById = customCategoriesById,
                    linkedRefundPaise = refundTotalsByDebitId[rawTxn.id] ?: 0L,
                    offlineFxRates = localMeta.offlineFxRates,
                )
            var txnEffectiveSpend = 0L
            for (allocation in allocations) {
                netSpendPaise += allocation.amountPaise
                txnEffectiveSpend += allocation.amountPaise
                categoryTotalsByKeyPaise[allocation.categoryKey] =
                    (categoryTotalsByKeyPaise[allocation.categoryKey] ?: 0L) + allocation.amountPaise
            }
            if (txnEffectiveSpend > 0L) {
                recordMerchantSpend(projectedTxn, txnEffectiveSpend, merchantTotalsByKeyPaise, merchantDisplayNamesByKey)
            }
        }
        return AggregatedMonthlySpend(
            netSpendPaise = netSpendPaise,
            categoryTotalsByKeyPaise = categoryTotalsByKeyPaise,
            merchantTotalsByKeyPaise = merchantTotalsByKeyPaise,
            merchantDisplayNamesByKey = merchantDisplayNamesByKey,
        )
    }

    private fun compileAlertRuleIndex(customMeta: PersistedPassbookCustomCategoryMetadata): CompiledMerchantRuleIndex =
        CompiledMerchantRuleIndex.compile(
            exactRules = customMeta.merchantRules,
            patternRules = customMeta.merchantPatternRules,
            exactRuleActions = customMeta.exactMerchantRuleActions,
        )

    private fun recordMerchantSpend(
        txn: FinancialTransaction,
        effectiveSpendPaise: Long,
        merchantTotalsByKeyPaise: MutableMap<String, Long>,
        merchantDisplayNamesByKey: MutableMap<String, String>,
    ) {
        val merchantKey = PassbookAnalyticsCalculator.resolveTransactionMerchantKey(txn)
        if (merchantKey.isEmpty()) return
        merchantTotalsByKeyPaise[merchantKey] =
            (merchantTotalsByKeyPaise[merchantKey] ?: 0L) + effectiveSpendPaise
        val display = PassbookAnalyticsCalculator.resolveTransactionMerchantDisplay(txn)
        if (display.isNotEmpty() && !merchantDisplayNamesByKey.containsKey(merchantKey)) {
            merchantDisplayNamesByKey[merchantKey] = display
        }
    }
}
