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
        val (customMeta, localMeta) =
            readEvaluationMetadata(
                appMetadataDao = daos.appMetadataDao,
                includeFinancialMonthStartDay = includeFinancialMonthStartDay,
            )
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
                manualExpenses = localMeta.expenses,
                hiddenAccountIds = localMeta.hiddenAccountIds,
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
                    .map(::toBudgetConfig)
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
                        manualExpenses = localMeta.expenses,
                        hiddenAccountIds = localMeta.hiddenAccountIds,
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
                    BudgetRolloverHistoryResolver.resolveHistoricalSpend(
                        RolloverHistoryResolutionInput(
                            lookbackMonths = lookbackMonths,
                            transactions = eligibleHistoricalTxns,
                            manualCashExpenses = localMeta.expenses,
                            hiddenAccountIds = localMeta.hiddenAccountIds,
                            categoryKeyOverrides = categoryKeyOverrides,
                            merchantCategoryRules = customMeta.merchantRules,
                            customCategories = customMeta.customCategories,
                            transactionAnnotations = localMeta.annotations,
                            refundLinks = localMeta.refundLinks,
                            financialMonthStartDay = resolvedStartDay,
                            zoneId = zoneId,
                            loadedWindowBounds = earliestBounds.first to effectiveBounds.first,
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
        )
    }

    private suspend fun readEvaluationMetadata(
        appMetadataDao: AppMetadataDao,
        includeFinancialMonthStartDay: Boolean,
    ): Pair<PersistedPassbookCustomCategoryMetadata, PersistedPassbookLocalMetadata> {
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
        return customMeta to localMeta
    }

    private suspend fun loadBudgetConfigs(
        budgetDao: PassbookMonthlyBudgetDao,
        activeYearMonth: String,
    ): List<PassbookBudgetConfig> = budgetDao.getForYearMonthAndRecurring(activeYearMonth).map(::toBudgetConfig)

    private fun toBudgetConfig(entity: com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity): PassbookBudgetConfig {
        val policy = BudgetRolloverPolicy.fromPersistedNameOrDefault(entity.rolloverPolicy)
        return PassbookBudgetConfig(
            scopeKey = entity.scopeKey,
            yearMonth = entity.yearMonth,
            limitPaise = entity.limitPaise,
            dismissedAlertLevel = BudgetAlertLevel.fromPersistedNameOrNull(entity.dismissedAlertLevel),
            dismissedYearMonth = entity.dismissedYearMonth?.trim()?.takeIf { it.isNotEmpty() },
            rolloverPolicy = policy,
            rolloverStartYearMonth =
                if (policy.isEnabled) {
                    entity.rolloverStartYearMonth?.trim()?.takeIf { it.isNotEmpty() }
                } else {
                    null
                },
        )
    }

    private fun collectEligibleTransactions(
        monthTransactions: List<FinancialTransaction>,
        manualExpenses: List<ManualCashExpense>,
        hiddenAccountIds: Set<String>,
        window: LongRange,
    ): List<FinancialTransaction> =
        buildList {
            for (txn in monthTransactions) {
                if (txn.isInr && txn.occurredAtEpochMillis in window && txn.accountId !in hiddenAccountIds) {
                    add(txn)
                }
            }
            if (MANUAL_CASH_ACCOUNT_ID !in hiddenAccountIds) {
                for (expense in manualExpenses) {
                    if (expense.occurredAtEpochMillis in window) {
                        val txn = expense.toFinancialTransaction()
                        if (txn.isInr && txn.accountId !in hiddenAccountIds) {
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

        var netSpendPaise = 0L
        val categoryTotalsByKeyPaise = LinkedHashMap<PassbookCategoryKey, Long>()
        val merchantTotalsByKeyPaise = LinkedHashMap<String, Long>()
        val merchantDisplayNamesByKey = LinkedHashMap<String, String>()
        for (txn in eligibleTransactions) {
            val overrideKey = categoryKeyOverrides[txn.id] ?: manualCategories[txn.id]?.let(PassbookCategoryKey::of)
            val resolvedKey =
                PassbookExpenseCategorizer.categorizeKey(
                    txn = txn,
                    categoryOverrideKey = overrideKey,
                    merchantRules = customMeta.merchantRules,
                    validCustomCategoryIds = validCustomIds,
                )
            val fallbackCategory = resolvePassbookCategory(resolvedKey, customCategoriesById)
            val allocations =
                resolveCategoryAllocationsPaise(
                    transaction = txn,
                    annotation = localMeta.annotations[txn.id],
                    fallbackCategory = fallbackCategory,
                    customCategoriesById = customCategoriesById,
                    linkedRefundPaise = refundTotalsByDebitId[txn.id] ?: 0L,
                )
            var txnEffectiveSpend = 0L
            for (allocation in allocations) {
                netSpendPaise += allocation.amountPaise
                txnEffectiveSpend += allocation.amountPaise
                categoryTotalsByKeyPaise[allocation.categoryKey] =
                    (categoryTotalsByKeyPaise[allocation.categoryKey] ?: 0L) + allocation.amountPaise
            }
            if (txnEffectiveSpend > 0L) {
                recordMerchantSpend(
                    txn = txn,
                    effectiveSpendPaise = txnEffectiveSpend,
                    merchantTotalsByKeyPaise = merchantTotalsByKeyPaise,
                    merchantDisplayNamesByKey = merchantDisplayNamesByKey,
                )
            }
        }
        return AggregatedMonthlySpend(
            netSpendPaise = netSpendPaise,
            categoryTotalsByKeyPaise = categoryTotalsByKeyPaise,
            merchantTotalsByKeyPaise = merchantTotalsByKeyPaise,
            merchantDisplayNamesByKey = merchantDisplayNamesByKey,
        )
    }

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
