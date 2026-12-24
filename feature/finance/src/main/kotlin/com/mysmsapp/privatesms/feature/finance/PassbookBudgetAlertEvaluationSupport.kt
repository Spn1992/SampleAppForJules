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

    suspend fun evaluateCurrentMonthSummary(
        yearMonth: YearMonth,
        monthTransactions: List<FinancialTransaction>,
        daos: PassbookBudgetEvaluationDaos,
        monthBounds: Pair<Long, Long>? = null,
    ): PassbookBudgetSummary {
        val budgets = loadBudgetConfigs(daos.budgetDao)
        if (budgets.isEmpty()) {
            return PassbookBudgetSummary(activeYearMonth = yearMonth.toString())
        }
        val customMeta = PassbookCustomCategoryCodec.readSnapshot(daos.appMetadataDao)
        val localMeta = PassbookLocalMetadataCodec.readSnapshot(daos.appMetadataDao)
        val effectiveBounds =
            monthBounds
                ?: monthEpochBounds(
                    yearMonth = yearMonth,
                    financialMonthStartDay = localMeta.financialMonthStartDay,
                )
        val validCustomIds = customMeta.customCategories.mapTo(HashSet(customMeta.customCategories.size)) { it.id }
        val categoryKeyOverrides = loadCategoryKeyOverrides(daos.categoryOverrideDao, validCustomIds)
        val (netSpendPaise, categoryTotalsByKeyPaise) =
            aggregateMonthlySpend(
                monthTransactions = monthTransactions,
                monthBounds = effectiveBounds,
                customMeta = customMeta,
                localMeta = localMeta,
                categoryKeyOverrides = categoryKeyOverrides,
                validCustomIds = validCustomIds,
            )

        return PassbookBudgetCalculator.computeSummaryByCategoryKey(
            activeYearMonth = yearMonth.toString(),
            netSpendPaise = netSpendPaise,
            categoryTotalsByKeyPaise = categoryTotalsByKeyPaise,
            budgets = budgets,
            customCategories = customMeta.customCategories,
        )
    }

    private suspend fun loadBudgetConfigs(budgetDao: PassbookMonthlyBudgetDao): List<PassbookBudgetConfig> =
        budgetDao.getAllSnapshot().map { entity ->
            PassbookBudgetConfig(
                scopeKey = entity.scopeKey,
                yearMonth = entity.yearMonth,
                limitPaise = entity.limitPaise,
                dismissedAlertLevel = BudgetAlertLevel.fromPersistedNameOrNull(entity.dismissedAlertLevel),
            )
        }

    private suspend fun loadCategoryKeyOverrides(
        categoryOverrideDao: PassbookCategoryOverrideDao,
        validCustomIds: Set<String>,
    ): Map<String, PassbookCategoryKey> =
        categoryOverrideDao
            .getAllSnapshot()
            .mapNotNull { entity ->
                val key = PassbookCategoryKey.fromPersistedOrNull(entity.categoryName) ?: return@mapNotNull null
                if (key.isCustom && key.customIdOrNull !in validCustomIds) return@mapNotNull null
                entity.transactionId to key
            }.toMap()

    @Suppress("LongParameterList")
    private fun aggregateMonthlySpend(
        monthTransactions: List<FinancialTransaction>,
        monthBounds: Pair<Long, Long>,
        customMeta: PersistedPassbookCustomCategoryMetadata,
        localMeta: PersistedPassbookLocalMetadata,
        categoryKeyOverrides: Map<String, PassbookCategoryKey>,
        validCustomIds: Set<String>,
    ): Pair<Long, Map<PassbookCategoryKey, Long>> {
        val window = monthBounds.first until monthBounds.second
        val manualMonthTransactions =
            localMeta.expenses
                .asSequence()
                .filter { it.occurredAtEpochMillis in window }
                .map { it.toFinancialTransaction() }
                .toList()
        val manualCategories =
            localMeta.expenses
                .mapNotNull { exp -> exp.category?.let { exp.id to it } }
                .toMap()
        val refundTotalsByDebitId = PassbookRefundMatchRanker.linkedRefundTotalsByDebitId(localMeta.refundLinks)
        val customCategoriesById = customMeta.customCategories.associateBy { it.id }

        var netSpendPaise = 0L
        val categoryTotalsByKeyPaise = LinkedHashMap<PassbookCategoryKey, Long>()
        for (txn in monthTransactions + manualMonthTransactions) {
            if (!txn.isInr || txn.occurredAtEpochMillis !in window || txn.accountId in localMeta.hiddenAccountIds) {
                continue
            }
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
