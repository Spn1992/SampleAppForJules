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

    suspend fun evaluateCurrentMonthSummary(
        yearMonth: YearMonth,
        monthTransactions: List<FinancialTransaction>,
        daos: PassbookBudgetEvaluationDaos,
        monthBounds: Pair<Long, Long>? = null,
    ): PassbookBudgetSummary {
        val activeYearMonth = yearMonth.toString()
        val budgets = loadBudgetConfigs(daos.budgetDao, activeYearMonth)
        if (budgets.isEmpty()) {
            return PassbookBudgetSummary(activeYearMonth = activeYearMonth)
        }
        val includeFinancialMonthStartDay = monthBounds == null
        val (customMeta, localMeta) =
            readEvaluationMetadata(
                appMetadataDao = daos.appMetadataDao,
                includeFinancialMonthStartDay = includeFinancialMonthStartDay,
            )
        val effectiveBounds =
            monthBounds
                ?: monthEpochBounds(
                    yearMonth = yearMonth,
                    financialMonthStartDay = localMeta.financialMonthStartDay,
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
        val categoryKeyOverrides =
            loadCategoryKeyOverrides(
                categoryOverrideDao = daos.categoryOverrideDao,
                transactionIds = eligibleTransactions.map { it.id },
                validCustomIds = validCustomIds,
            )
        val (netSpendPaise, categoryTotalsByKeyPaise) =
            aggregateMonthlySpend(
                eligibleTransactions = eligibleTransactions,
                customMeta = customMeta,
                localMeta = localMeta,
                categoryKeyOverrides = categoryKeyOverrides,
                validCustomIds = validCustomIds,
            )

        return PassbookBudgetCalculator.computeSummaryByCategoryKey(
            activeYearMonth = activeYearMonth,
            netSpendPaise = netSpendPaise,
            categoryTotalsByKeyPaise = categoryTotalsByKeyPaise,
            budgets = budgets,
            customCategories = customMeta.customCategories,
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
    ): List<PassbookBudgetConfig> =
        budgetDao.getForYearMonthAndRecurring(activeYearMonth).map { entity ->
            PassbookBudgetConfig(
                scopeKey = entity.scopeKey,
                yearMonth = entity.yearMonth,
                limitPaise = entity.limitPaise,
                dismissedAlertLevel = BudgetAlertLevel.fromPersistedNameOrNull(entity.dismissedAlertLevel),
                dismissedYearMonth = entity.dismissedYearMonth?.trim()?.takeIf { it.isNotEmpty() },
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

    private fun aggregateMonthlySpend(
        eligibleTransactions: List<FinancialTransaction>,
        customMeta: PersistedPassbookCustomCategoryMetadata,
        localMeta: PersistedPassbookLocalMetadata,
        categoryKeyOverrides: Map<String, PassbookCategoryKey>,
        validCustomIds: Set<String>,
    ): Pair<Long, Map<PassbookCategoryKey, Long>> {
        val manualCategories =
            localMeta.expenses
                .mapNotNull { exp -> exp.category?.let { exp.id to it } }
                .toMap()
        val refundTotalsByDebitId = PassbookRefundMatchRanker.linkedRefundTotalsByDebitId(localMeta.refundLinks)
        val customCategoriesById = customMeta.customCategories.associateBy { it.id }

        var netSpendPaise = 0L
        val categoryTotalsByKeyPaise = LinkedHashMap<PassbookCategoryKey, Long>()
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
            for (allocation in allocations) {
                netSpendPaise += allocation.amountPaise
                categoryTotalsByKeyPaise[allocation.categoryKey] =
                    (categoryTotalsByKeyPaise[allocation.categoryKey] ?: 0L) + allocation.amountPaise
            }
        }
        return netSpendPaise to categoryTotalsByKeyPaise
    }
}
