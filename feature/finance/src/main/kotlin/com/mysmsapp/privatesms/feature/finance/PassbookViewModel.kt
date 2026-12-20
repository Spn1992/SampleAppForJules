@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.finance

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import com.mysmsapp.privatesms.core.model.SpendBreakdownBucket
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.model.UserTransactionOverride
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.OutputStream
import java.time.YearMonth
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

/**
 * Thread-safe memoization cache carried across [PassbookUiState.copy] calls so unrelated UI state
 * transitions (e.g. toggling balances, selecting a transaction, opening/closing export dialogs)
 * reuse previously computed month metadata, expense categorizations, filtered transaction lists,
 * category totals, and budget summaries without recomputing from scratch.
 *
 * Structural equality is intentionally transparent so [PassbookUiState] data-class equality
 * depends solely on its visible state properties.
 */
class PassbookDerivedCache {
    internal data class MonthMetadata(
        val selectedYearMonth: YearMonth?,
        val availableYearMonths: List<YearMonth>,
        val availableMonths: List<String>,
        val selectedMonthIndex: Int,
    )

    private data class CategoryCacheEntry(
        val summary: MonthlyPassbookSummary,
        val keyOverrides: Map<String, PassbookCategoryKey>,
        val manualCategories: Map<String, PassbookExpenseCategory>,
        val merchantRules: Map<String, PassbookCategoryKey>,
        val customCategories: List<PassbookCustomCategory>,
        val categoriesByTxnId: ConcurrentHashMap<String, PassbookResolvedCategory> = ConcurrentHashMap(),
    )

    private data class FilterKey(
        val summary: MonthlyPassbookSummary,
        val selectedAccountId: String?,
        val searchQuery: String,
        val directionFilter: PassbookDirectionFilter,
        val selectedCategoryKey: PassbookCategoryKey?,
        val categoryKeyOverrides: Map<String, PassbookCategoryKey>,
        val manualCategories: Map<String, PassbookExpenseCategory>,
        val merchantCategoryRules: Map<String, PassbookCategoryKey>,
        val customCategories: List<PassbookCustomCategory>,
        val transactionAnnotations: Map<String, TransactionAnnotation>,
    )

    private data class FilteredResult(
        val key: FilterKey,
        val settled: List<FinancialTransaction>,
        val mandateCaps: List<FinancialTransaction>,
    )

    internal data class CategoryTotalsKey(
        val summary: MonthlyPassbookSummary,
        val selectedAccountId: String?,
        val categoryKeyOverrides: Map<String, PassbookCategoryKey>,
        val manualCategories: Map<String, PassbookExpenseCategory>,
        val merchantCategoryRules: Map<String, PassbookCategoryKey>,
        val customCategories: List<PassbookCustomCategory>,
    )

    private data class CategoryTotalsResult(
        val key: CategoryTotalsKey,
        val totalsByKey: Map<PassbookCategoryKey, Long>,
        val totalsBuiltIn: Map<PassbookExpenseCategory, Long>,
    )

    private data class BudgetSummaryKey(
        val summary: MonthlyPassbookSummary,
        val selectedAccountId: String?,
        val categoryKeyOverrides: Map<String, PassbookCategoryKey>,
        val manualCategories: Map<String, PassbookExpenseCategory>,
        val merchantCategoryRules: Map<String, PassbookCategoryKey>,
        val customCategories: List<PassbookCustomCategory>,
        val budgetConfigs: List<PassbookBudgetConfig>,
    )

    private data class BudgetSummaryResult(
        val key: BudgetSummaryKey,
        val budgetSummary: PassbookBudgetSummary,
    )

    internal data class AnalyticsResult(
        val key: CategoryTotalsKey,
        val categorySpendBreakdown: List<PassbookCategorySpendBreakdownItem>,
        val topMerchantSpends: List<PassbookTopMerchantSpendItem>,
        val spendTrendComparison: PassbookSpendTrendComparison,
        val recurringBillsSummary: PassbookRecurringBillsSummary,
    )

    internal val monthMetadataComputeCount = AtomicInteger(0)
    internal val categoryCacheRebuildCount = AtomicInteger(0)

    @Volatile
    private var cachedMonthSummary: MonthlyPassbookSummary? = null

    @Volatile
    private var cachedMonthMetadata: MonthMetadata? = null

    @Volatile
    private var cachedCategoryEntry: CategoryCacheEntry? = null

    @Volatile
    private var cachedFilteredResult: FilteredResult? = null

    @Volatile
    private var cachedCategoryTotals: CategoryTotalsResult? = null

    @Volatile
    private var cachedBudgetSummary: BudgetSummaryResult? = null

    @Volatile
    private var cachedAnalytics: AnalyticsResult? = null

    internal fun monthMetadata(summary: MonthlyPassbookSummary): MonthMetadata {
        if (cachedMonthSummary === summary) {
            cachedMonthMetadata?.let { return it }
        }
        monthMetadataComputeCount.incrementAndGet()
        val selectedYearMonth =
            summary.monthLabel
                .takeIf { it.isNotBlank() }
                ?.let(PassbookDateFormatters::parseMonthYearOrNull)
        val availableYearMonths =
            summary.allTransactions
                .asSequence()
                .map { SmsDateFormatter.yearMonthOf(it.occurredAtEpochMillis) }
                .distinct()
                .sorted()
                .toList()
        val availableMonths =
            availableYearMonths.map { ym ->
                PassbookDateFormatters.formatMonthYear(SmsDateFormatter.monthEpochBounds(ym).first)
            }
        val selectedMonthIndex =
            if (selectedYearMonth == null) -1 else availableYearMonths.indexOf(selectedYearMonth)
        return MonthMetadata(
            selectedYearMonth = selectedYearMonth,
            availableYearMonths = availableYearMonths,
            availableMonths = availableMonths,
            selectedMonthIndex = selectedMonthIndex,
        ).also { computed ->
            cachedMonthMetadata = computed
            cachedMonthSummary = summary
        }
    }

    internal fun categorize(
        summary: MonthlyPassbookSummary,
        categoryOverrides: Map<String, PassbookExpenseCategory>,
        manualCategories: Map<String, PassbookExpenseCategory>,
        txn: FinancialTransaction,
    ): PassbookExpenseCategory =
        categorizeResolved(
            summary = summary,
            categoryKeyOverrides = categoryOverrides.mapValues { (_, cat) -> PassbookCategoryKey.of(cat) },
            manualCategories = manualCategories,
            merchantCategoryRules = emptyMap(),
            customCategories = emptyList(),
            txn = txn,
        ).builtIn ?: PassbookExpenseCategory.OTHER

    @Suppress("LongParameterList")
    internal fun categorizeResolved(
        summary: MonthlyPassbookSummary,
        categoryKeyOverrides: Map<String, PassbookCategoryKey>,
        manualCategories: Map<String, PassbookExpenseCategory>,
        merchantCategoryRules: Map<String, PassbookCategoryKey>,
        customCategories: List<PassbookCustomCategory>,
        txn: FinancialTransaction,
    ): PassbookResolvedCategory {
        val current = cachedCategoryEntry
        val isSameInput =
            current != null &&
                current.summary === summary &&
                current.keyOverrides == categoryKeyOverrides &&
                current.manualCategories == manualCategories &&
                current.merchantRules == merchantCategoryRules &&
                current.customCategories == customCategories
        val entry =
            if (isSameInput) {
                current!!
            } else {
                categoryCacheRebuildCount.incrementAndGet()
                CategoryCacheEntry(
                    summary = summary,
                    keyOverrides = categoryKeyOverrides,
                    manualCategories = manualCategories,
                    merchantRules = merchantCategoryRules,
                    customCategories = customCategories,
                ).also {
                    cachedCategoryEntry = it
                }
            }
        return entry.categoriesByTxnId.computeIfAbsent(txn.id) {
            val effectiveOverrideKey =
                categoryKeyOverrides[txn.id] ?: manualCategories[txn.id]?.let(PassbookCategoryKey::of)
            val resolvedKey =
                PassbookExpenseCategorizer.categorizeKey(
                    txn = txn,
                    categoryOverrideKey = effectiveOverrideKey,
                    merchantRules = merchantCategoryRules,
                    validCustomCategoryIds = customCategories.mapTo(hashSetOf()) { it.id },
                )
            resolvePassbookCategory(resolvedKey, customCategories)
        }
    }

    private fun filteredResult(state: PassbookUiState): FilteredResult {
        val manualCategories = state.manualCashCategories
        val effectiveCategoryKey = state.effectiveSelectedCategoryKey
        val effectiveKeyOverrides = state.effectiveCategoryKeyOverrides
        val key =
            FilterKey(
                summary = state.summary,
                selectedAccountId = state.selectedAccountId,
                searchQuery = state.searchQuery,
                directionFilter = state.directionFilter,
                selectedCategoryKey = effectiveCategoryKey,
                categoryKeyOverrides = effectiveKeyOverrides,
                manualCategories = manualCategories,
                merchantCategoryRules = state.merchantCategoryRules,
                customCategories = state.customCategories,
                transactionAnnotations = state.transactionAnnotations,
            )
        cachedFilteredResult?.takeIf { it.key == key }?.let { return it }
        val meta = monthMetadata(state.summary)
        val activeMonth = meta.selectedYearMonth?.takeIf { meta.selectedMonthIndex >= 0 }
        val monthBounds = activeMonth?.let(SmsDateFormatter::monthEpochBounds)
        val trimmedQuery = state.searchQuery.trim()
        val settled =
            filterList(
                source = state.summary.settledActivity,
                summary = state.summary,
                monthBounds = monthBounds,
                selectedAccountId = state.selectedAccountId,
                directionFilter = state.directionFilter,
                selectedCategoryKey = effectiveCategoryKey,
                trimmedQuery = trimmedQuery,
                categoryKeyOverrides = effectiveKeyOverrides,
                manualCategories = manualCategories,
                merchantCategoryRules = state.merchantCategoryRules,
                customCategories = state.customCategories,
                transactionAnnotations = state.transactionAnnotations,
            )
        val mandateCaps =
            filterList(
                source = state.summary.mandateRegistrations,
                summary = state.summary,
                monthBounds = monthBounds,
                selectedAccountId = state.selectedAccountId,
                directionFilter = state.directionFilter,
                selectedCategoryKey = effectiveCategoryKey,
                trimmedQuery = trimmedQuery,
                categoryKeyOverrides = effectiveKeyOverrides,
                manualCategories = manualCategories,
                merchantCategoryRules = state.merchantCategoryRules,
                customCategories = state.customCategories,
                transactionAnnotations = state.transactionAnnotations,
            )
        return FilteredResult(key = key, settled = settled, mandateCaps = mandateCaps).also {
            cachedFilteredResult = it
        }
    }

    internal fun filteredSettledActivity(state: PassbookUiState): List<FinancialTransaction> = filteredResult(state).settled

    internal fun filteredMandateCaps(state: PassbookUiState): List<FinancialTransaction> = filteredResult(state).mandateCaps

    private fun computeCategoryTotals(state: PassbookUiState): CategoryTotalsResult {
        val manualCategories = state.manualCashCategories
        val effectiveKeyOverrides = state.effectiveCategoryKeyOverrides
        val key =
            CategoryTotalsKey(
                summary = state.summary,
                selectedAccountId = state.selectedAccountId,
                categoryKeyOverrides = effectiveKeyOverrides,
                manualCategories = manualCategories,
                merchantCategoryRules = state.merchantCategoryRules,
                customCategories = state.customCategories,
            )
        cachedCategoryTotals?.takeIf { it.key == key }?.let { return it }
        val meta = monthMetadata(state.summary)
        val activeMonth = meta.selectedYearMonth?.takeIf { meta.selectedMonthIndex >= 0 }
        val monthBounds = activeMonth?.let(SmsDateFormatter::monthEpochBounds)
        val totalsByKey = LinkedHashMap<PassbookCategoryKey, Long>()
        val totalsBuiltIn = LinkedHashMap<PassbookExpenseCategory, Long>()
        state.summary.settledActivity.forEach { txn ->
            val inMonth =
                monthBounds == null ||
                    txn.occurredAtEpochMillis in monthBounds.first until monthBounds.second
            if (!inMonth) return@forEach
            val matchesAccount = state.selectedAccountId == null || txn.accountId == state.selectedAccountId
            if (!matchesAccount || !txn.countsTowardMonthlySpend) return@forEach
            val resolved =
                categorizeResolved(
                    summary = state.summary,
                    categoryKeyOverrides = effectiveKeyOverrides,
                    manualCategories = manualCategories,
                    merchantCategoryRules = state.merchantCategoryRules,
                    customCategories = state.customCategories,
                    txn = txn,
                )
            totalsByKey[resolved.key] = (totalsByKey[resolved.key] ?: 0L) + txn.amountPaise
            val builtIn = resolved.builtIn ?: PassbookExpenseCategory.OTHER
            totalsBuiltIn[builtIn] = (totalsBuiltIn[builtIn] ?: 0L) + txn.amountPaise
        }
        return CategoryTotalsResult(
            key = key,
            totalsByKey = totalsByKey,
            totalsBuiltIn = totalsBuiltIn,
        ).also { cachedCategoryTotals = it }
    }

    internal fun categoryTotalsPaise(state: PassbookUiState): Map<PassbookExpenseCategory, Long> =
        computeCategoryTotals(state).totalsBuiltIn

    internal fun categoryTotalsByKeyPaise(state: PassbookUiState): Map<PassbookCategoryKey, Long> = computeCategoryTotals(state).totalsByKey

    internal fun budgetSummary(state: PassbookUiState): PassbookBudgetSummary {
        val manualCategories = state.manualCashCategories
        val effectiveKeyOverrides = state.effectiveCategoryKeyOverrides
        val key =
            BudgetSummaryKey(
                summary = state.summary,
                selectedAccountId = state.selectedAccountId,
                categoryKeyOverrides = effectiveKeyOverrides,
                manualCategories = manualCategories,
                merchantCategoryRules = state.merchantCategoryRules,
                customCategories = state.customCategories,
                budgetConfigs = state.budgetConfigs,
            )
        cachedBudgetSummary?.takeIf { it.key == key }?.let { return it.budgetSummary }
        val computed =
            PassbookBudgetCalculator.computeSummaryByCategoryKey(
                activeYearMonth = monthMetadata(state.summary).selectedYearMonth?.toString().orEmpty(),
                netSpendPaise = state.summary.netSpendPaise,
                categoryTotalsByKeyPaise = categoryTotalsByKeyPaise(state),
                budgets = state.budgetConfigs,
                customCategories = state.customCategories,
            )
        cachedBudgetSummary = BudgetSummaryResult(key = key, budgetSummary = computed)
        return computed
    }

    internal fun analytics(state: PassbookUiState): AnalyticsResult {
        val manualCategories = state.manualCashCategories
        val effectiveKeyOverrides = state.effectiveCategoryKeyOverrides
        val key =
            CategoryTotalsKey(
                summary = state.summary,
                selectedAccountId = state.selectedAccountId,
                categoryKeyOverrides = effectiveKeyOverrides,
                manualCategories = manualCategories,
                merchantCategoryRules = state.merchantCategoryRules,
                customCategories = state.customCategories,
            )
        cachedAnalytics?.takeIf { it.key == key }?.let { return it }
        val meta = monthMetadata(state.summary)
        val activeMonth = meta.selectedYearMonth?.takeIf { meta.selectedMonthIndex >= 0 }
        val monthBounds = activeMonth?.let(SmsDateFormatter::monthEpochBounds)
        val resolvedCategorizer: (FinancialTransaction) -> PassbookResolvedCategory = { txn ->
            categorizeResolved(
                summary = state.summary,
                categoryKeyOverrides = effectiveKeyOverrides,
                manualCategories = manualCategories,
                merchantCategoryRules = state.merchantCategoryRules,
                customCategories = state.customCategories,
                txn = txn,
            )
        }
        val computed =
            AnalyticsResult(
                key = key,
                categorySpendBreakdown =
                    PassbookAnalyticsCalculator.computeCategoryBreakdownByKey(
                        settledActivity = state.summary.settledActivity,
                        monthBounds = monthBounds,
                        selectedAccountId = state.selectedAccountId,
                        categorizer = resolvedCategorizer,
                    ),
                topMerchantSpends =
                    PassbookAnalyticsCalculator.computeTopMerchants(
                        settledActivity = state.summary.settledActivity,
                        monthBounds = monthBounds,
                        selectedAccountId = state.selectedAccountId,
                    ),
                spendTrendComparison =
                    PassbookAnalyticsCalculator.computeSpendTrend(
                        settledActivity = state.summary.settledActivity,
                        selectedYearMonth = meta.selectedYearMonth,
                        selectedAccountId = state.selectedAccountId,
                    ),
                recurringBillsSummary =
                    PassbookAnalyticsCalculator.computeRecurringBillsSummaryByKey(
                        summary = state.summary,
                        monthBounds = monthBounds,
                        selectedAccountId = state.selectedAccountId,
                        categorizer = resolvedCategorizer,
                    ),
            )
        cachedAnalytics = computed
        return computed
    }

    @Suppress("LongParameterList", "ReturnCount")
    private fun filterList(
        source: List<FinancialTransaction>,
        summary: MonthlyPassbookSummary,
        monthBounds: Pair<Long, Long>?,
        selectedAccountId: String?,
        directionFilter: PassbookDirectionFilter,
        selectedCategoryKey: PassbookCategoryKey?,
        trimmedQuery: String,
        categoryKeyOverrides: Map<String, PassbookCategoryKey>,
        manualCategories: Map<String, PassbookExpenseCategory>,
        merchantCategoryRules: Map<String, PassbookCategoryKey>,
        customCategories: List<PassbookCustomCategory>,
        transactionAnnotations: Map<String, TransactionAnnotation>,
    ): List<FinancialTransaction> =
        source.filter { txn ->
            if (!matchesCheapTransactionFilters(txn, monthBounds, selectedAccountId, directionFilter)) {
                return@filter false
            }
            if (selectedCategoryKey == null && trimmedQuery.isEmpty()) {
                return@filter true
            }
            val cachedResolved =
                if (selectedCategoryKey != null) {
                    categorizeResolved(
                        summary = summary,
                        categoryKeyOverrides = categoryKeyOverrides,
                        manualCategories = manualCategories,
                        merchantCategoryRules = merchantCategoryRules,
                        customCategories = customCategories,
                        txn = txn,
                    ).also { resolved ->
                        if (resolved.key != selectedCategoryKey) return@filter false
                    }
                } else {
                    null
                }
            if (trimmedQuery.isEmpty() || matchesCheapSearchFields(txn, trimmedQuery, transactionAnnotations[txn.id])) {
                return@filter true
            }
            val effectiveResolved =
                cachedResolved ?: categorizeResolved(
                    summary = summary,
                    categoryKeyOverrides = categoryKeyOverrides,
                    manualCategories = manualCategories,
                    merchantCategoryRules = merchantCategoryRules,
                    customCategories = customCategories,
                    txn = txn,
                )
            effectiveResolved.label.contains(trimmedQuery, ignoreCase = true)
        }

    override fun equals(other: Any?): Boolean = other is PassbookDerivedCache

    override fun hashCode(): Int = 0
}

private fun matchesCheapTransactionFilters(
    txn: FinancialTransaction,
    monthBounds: Pair<Long, Long>?,
    selectedAccountId: String?,
    directionFilter: PassbookDirectionFilter,
): Boolean {
    if (monthBounds != null && txn.occurredAtEpochMillis !in monthBounds.first until monthBounds.second) {
        return false
    }
    if (selectedAccountId != null && txn.accountId != selectedAccountId) {
        return false
    }
    return when (directionFilter) {
        PassbookDirectionFilter.ALL -> true
        PassbookDirectionFilter.DEBIT -> txn.direction == TransactionDirection.DEBIT
        PassbookDirectionFilter.CREDIT -> txn.direction == TransactionDirection.CREDIT
    }
}

private fun matchesCheapSearchFields(
    txn: FinancialTransaction,
    query: String,
    annotation: TransactionAnnotation?,
): Boolean =
    txn.merchantDisplayName.contains(query, ignoreCase = true) ||
        txn.merchantRaw.contains(query, ignoreCase = true) ||
        txn.institution.contains(query, ignoreCase = true) ||
        txn.last4.contains(query, ignoreCase = true) ||
        txn.rrn?.contains(query, ignoreCase = true) == true ||
        annotation?.note?.contains(query, ignoreCase = true) == true ||
        annotation?.tags?.any { it.contains(query, ignoreCase = true) } == true

sealed interface PassbookCsvExportFeedback {
    data class Success(
        val exportedCount: Int,
        val scope: PassbookCsvExportScope,
    ) : PassbookCsvExportFeedback

    data object OpenFileError : PassbookCsvExportFeedback

    data object Failed : PassbookCsvExportFeedback
}

data class PassbookUiState(
    val messages: List<PassbookSmsRecord>,
    val summary: MonthlyPassbookSummary,
    val hideBalances: Boolean = false,
    val isFinanceLockEnabled: Boolean = false,
    val isFinanceLocked: Boolean = false,
    val selectedAccountId: String? = null,
    val selectedTransactionId: String? = null,
    val highlightedSmsId: String? = null,
    val referenceTimeMillis: Long = System.currentTimeMillis(),
    val userOverrides: Map<String, UserTransactionOverride> = emptyMap(),
    val categoryOverrides: Map<String, PassbookExpenseCategory> = emptyMap(),
    val categoryKeyOverrides: Map<String, PassbookCategoryKey> = emptyMap(),
    val customCategories: List<PassbookCustomCategory> = emptyList(),
    val merchantCategoryRules: Map<String, PassbookCategoryKey> = emptyMap(),
    val budgetConfigs: List<PassbookBudgetConfig> = emptyList(),
    val manualCashExpenses: List<ManualCashExpense> = emptyList(),
    val transactionAnnotations: Map<String, TransactionAnnotation> = emptyMap(),
    val hiddenAccountIds: Set<String> = emptySet(),
    val hiddenAccounts: List<FinancialAccountRef> = emptyList(),
    val accountNicknames: Map<String, String> = emptyMap(),
    val loadedSelectedSourceSms: PassbookSmsRecord? = null,
    val searchQuery: String = "",
    val directionFilter: PassbookDirectionFilter = PassbookDirectionFilter.ALL,
    val selectedCategory: PassbookExpenseCategory? = null,
    val selectedCategoryKey: PassbookCategoryKey? = null,
    val showExportCsvDialog: Boolean = false,
    val isExportingCsv: Boolean = false,
    val csvExportFeedbackMessage: String? = null,
    val csvExportFeedback: PassbookCsvExportFeedback? = null,
    val isLoading: Boolean = false,
    val loadErrorMessage: String? = null,
    @StringRes val loadErrorMessageRes: Int? = null,
    internal val derivedCache: PassbookDerivedCache = PassbookDerivedCache(),
) {
    internal val manualCashCategories: Map<String, PassbookExpenseCategory> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        manualCashExpenses.mapNotNull { exp -> exp.category?.let { exp.id to it } }.toMap()
    }
    internal val effectiveSelectedCategoryKey: PassbookCategoryKey?
        get() = selectedCategoryKey ?: selectedCategory?.let(PassbookCategoryKey::of)

    internal val effectiveCategoryKeyOverrides: Map<String, PassbookCategoryKey> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (categoryKeyOverrides.isNotEmpty() || categoryOverrides.isEmpty()) {
            categoryKeyOverrides
        } else {
            categoryOverrides.mapValues { (_, cat) -> PassbookCategoryKey.of(cat) }
        }
    }
    val selectedAccount: FinancialAccountRef? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        selectedAccountId?.let { targetId ->
            summary.accounts.firstOrNull { it.accountId == targetId }
        }
    }

    val selectedYearMonth: YearMonth?
        get() = derivedCache.monthMetadata(summary).selectedYearMonth

    val availableYearMonths: List<YearMonth>
        get() = derivedCache.monthMetadata(summary).availableYearMonths

    val availableMonths: List<String>
        get() = derivedCache.monthMetadata(summary).availableMonths

    val selectedMonthIndex: Int
        get() = derivedCache.monthMetadata(summary).selectedMonthIndex

    val canNavigatePreviousMonth: Boolean
        get() = selectedMonthIndex > 0

    val canNavigateNextMonth: Boolean
        get() = selectedMonthIndex in 0 until availableYearMonths.lastIndex

    val hasActiveActivityFilters: Boolean
        get() =
            selectedAccountId != null ||
                searchQuery.isNotBlank() ||
                directionFilter != PassbookDirectionFilter.ALL ||
                effectiveSelectedCategoryKey != null

    val filteredSettledActivity: List<FinancialTransaction>
        get() = derivedCache.filteredSettledActivity(this)

    val filteredMandateCaps: List<FinancialTransaction>
        get() = derivedCache.filteredMandateCaps(this)

    val categoryTotalsPaise: Map<PassbookExpenseCategory, Long>
        get() = derivedCache.categoryTotalsPaise(this)

    val categoryTotalsByKeyPaise: Map<PassbookCategoryKey, Long>
        get() = derivedCache.categoryTotalsByKeyPaise(this)

    val budgetSummary: PassbookBudgetSummary
        get() = derivedCache.budgetSummary(this)

    val categorySpendBreakdown: List<PassbookCategorySpendBreakdownItem>
        get() = derivedCache.analytics(this).categorySpendBreakdown

    val topMerchantSpends: List<PassbookTopMerchantSpendItem>
        get() = derivedCache.analytics(this).topMerchantSpends

    val spendTrendComparison: PassbookSpendTrendComparison
        get() = derivedCache.analytics(this).spendTrendComparison

    val recurringBillsSummary: PassbookRecurringBillsSummary
        get() = derivedCache.analytics(this).recurringBillsSummary

    val selectedTransaction: FinancialTransaction? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        selectedTransactionId?.let { targetId ->
            summary.allTransactions.firstOrNull { it.id == targetId }
        }
    }

    val selectedSourceSms: PassbookSmsRecord? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val txn = selectedTransaction ?: return@lazy null
        loadedSelectedSourceSms?.takeIf { it.smsId == txn.sourceSmsId }
            ?: messages.firstOrNull { it.smsId == txn.sourceSmsId }
    }

    companion object {
        fun empty(
            referenceTimeMillis: Long = System.currentTimeMillis(),
            isFinanceLockEnabled: Boolean = false,
            isFinanceLocked: Boolean = false,
            isLoading: Boolean = false,
            loadErrorMessage: String? = null,
        ): PassbookUiState =
            PassbookUiState(
                messages = emptyList(),
                summary =
                    MonthlyPassbookSummary(
                        monthLabel = "",
                        netSpendPaise = 0L,
                        settledExpenseCount = 0,
                        excludedInternalTransferPaise = 0L,
                        excludedMandateCapPaise = 0L,
                        expiredOptOutMandatePaise = 0L,
                        supersededNoticeCount = 0,
                        expiredNoticeCount = 0,
                        accounts = emptyList(),
                        openUpcomingMandates = emptyList(),
                        expiredMandates = emptyList(),
                        mandateRegistrations = emptyList(),
                        settledActivity = emptyList(),
                        allTransactions = emptyList(),
                        syncedReminders = emptyList(),
                        spendChartBuckets = emptyList(),
                    ),
                isFinanceLockEnabled = isFinanceLockEnabled,
                isFinanceLocked = isFinanceLocked,
                referenceTimeMillis = referenceTimeMillis,
                isLoading = isLoading,
                loadErrorMessage = loadErrorMessage,
            )
    }
}

@HiltViewModel
@Suppress("LongParameterList", "TooManyFunctions", "LargeClass")
class PassbookViewModel(
    initialReferenceTimeMillis: Long? = null,
    private val engine: PassbookLedgerEngine = PassbookLedgerEngine(),
    private val repository: OfflinePassbookRepository? = null,
    private val financeAuthSessionManager: FinanceAuthSessionManager = FinanceAuthSessionManager(),
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val categoryOverrideStore: PassbookCategoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
    private val budgetStore: PassbookBudgetStore = InMemoryPassbookBudgetStore(),
    private val localMetadataStore: PassbookLocalMetadataStore = InMemoryPassbookLocalMetadataStore(),
    private val customCategoryStore: PassbookCustomCategoryStore = InMemoryPassbookCustomCategoryStore(),
) : ViewModel() {
    @Inject
    constructor(
        repository: OfflinePassbookRepository,
        engine: PassbookLedgerEngine,
        financeAuthSessionManager: FinanceAuthSessionManager,
        categoryOverrideStore: PassbookCategoryOverrideStore,
        budgetStore: PassbookBudgetStore,
        localMetadataStore: PassbookLocalMetadataStore,
        customCategoryStore: PassbookCustomCategoryStore,
    ) : this(
        initialReferenceTimeMillis = null,
        engine = engine,
        repository = repository,
        financeAuthSessionManager = financeAuthSessionManager,
        defaultDispatcher = Dispatchers.Default,
        ioDispatcher = Dispatchers.IO,
        categoryOverrideStore = categoryOverrideStore,
        budgetStore = budgetStore,
        localMetadataStore = localMetadataStore,
        customCategoryStore = customCategoryStore,
    )

    private data class LedgerTimeConfig(
        val pinnedReferenceTimeMillis: Long? = null,
        val monthLabelOverride: String? = null,
    )

    private data class BaseLedgerState(
        val generation: Long,
        val summary: MonthlyPassbookSummary,
        val referenceTimeMillis: Long,
        val monthLabelOverride: String?,
        val overrides: Map<String, UserTransactionOverride>,
        val isHydrated: Boolean,
    )

    private data class LocalSummaryAdjustments(
        val manualExpenses: List<ManualCashExpense>,
        val hiddenAccountIds: Set<String>,
    )

    private data class AdjustedLedgerProjection(
        val base: BaseLedgerState,
        val local: LocalSummaryAdjustments,
        val summary: MonthlyPassbookSummary,
        val hiddenAccounts: List<FinancialAccountRef>,
    )

    internal var localAdjustmentRunner: (
        MonthlyPassbookSummary,
        List<ManualCashExpense>,
        Set<String>,
        Long,
        String?,
    ) -> Pair<MonthlyPassbookSummary, List<FinancialAccountRef>> = ::applyLocalAdjustmentsToSummary

    private val timeConfigFlow = MutableStateFlow(LedgerTimeConfig(pinnedReferenceTimeMillis = initialReferenceTimeMillis))

    @Volatile
    private var latestPersistedSnapshot: PersistedLedgerSnapshot? = null

    private val baseSummaryGeneration = AtomicLong(0L)
    private val initialEmptyBaseSummary = PassbookUiState.empty().summary
    private val initialEffectiveRefTime = initialReferenceTimeMillis ?: System.currentTimeMillis()
    private val baseSummaryFlow =
        MutableStateFlow(
            BaseLedgerState(
                generation = 0L,
                summary = initialEmptyBaseSummary,
                referenceTimeMillis = initialEffectiveRefTime,
                monthLabelOverride = null,
                overrides = emptyMap(),
                isHydrated = repository == null,
            ),
        )

    @Volatile
    private var lastAppliedAdjustmentKey: Pair<Long, LocalSummaryAdjustments>? = null

    private var ledgerLoadJob: Job? = null
    private var sourceSmsLookupJob: Job? = null
    private var allMessagesLoadJob: Job? = null

    private val _uiState: MutableStateFlow<PassbookUiState> =
        MutableStateFlow(
            run {
                val initialHydrated = financeAuthSessionManager.isAuthStateHydrated.value
                val initialHasReadError = financeAuthSessionManager.hasPinStorageReadError.value
                val initialLockEnabled = financeAuthSessionManager.isFinanceLockEnabled.value || initialHasReadError
                val initialLocked =
                    !initialHydrated || (initialLockEnabled && !financeAuthSessionManager.isFinanceUnlocked.value)
                val baseEmpty =
                    PassbookUiState.empty(
                        referenceTimeMillis = initialEffectiveRefTime,
                        isFinanceLockEnabled = initialLockEnabled,
                        isFinanceLocked = initialLocked,
                        isLoading = repository != null,
                    )
                val initialManualExpenses = localMetadataStore.manualCashExpenses.value
                val initialHiddenAccountIds = localMetadataStore.hiddenAccountIds.value
                val (mergedSummary, hiddenAccounts) =
                    localAdjustmentRunner(
                        baseEmpty.summary,
                        initialManualExpenses,
                        initialHiddenAccountIds,
                        initialEffectiveRefTime,
                        null,
                    )
                lastAppliedAdjustmentKey =
                    0L to LocalSummaryAdjustments(initialManualExpenses, initialHiddenAccountIds)
                baseEmpty.copy(
                    summary = mergedSummary,
                    categoryOverrides = categoryOverrideStore.overrides.value,
                    categoryKeyOverrides = categoryOverrideStore.keyOverrides.value,
                    customCategories = customCategoryStore.customCategories.value,
                    merchantCategoryRules = customCategoryStore.merchantRules.value,
                    budgetConfigs = budgetStore.budgets.value,
                    manualCashExpenses = initialManualExpenses,
                    transactionAnnotations = localMetadataStore.annotations.value,
                    hiddenAccountIds = initialHiddenAccountIds,
                    hiddenAccounts = hiddenAccounts,
                    accountNicknames = localMetadataStore.accountNicknames.value,
                )
            },
        )
    val uiState: StateFlow<PassbookUiState> = _uiState.asStateFlow()

    init {
        observeAuthState()
        observeAuxiliaryStores()
        observeLocalSummaryAdjustments()
        if (repository != null) {
            startObservingLedger()
        }
    }

    private fun observeAuthState() {
        viewModelScope.launch {
            combine(
                financeAuthSessionManager.isAuthStateHydrated,
                financeAuthSessionManager.isFinanceLockEnabled,
                financeAuthSessionManager.isFinanceUnlocked,
                financeAuthSessionManager.hasPinStorageReadError,
            ) { hydrated, lockEnabled, unlocked, hasReadError ->
                val effectiveLockEnabled = lockEnabled || hasReadError
                effectiveLockEnabled to (!hydrated || (effectiveLockEnabled && !unlocked))
            }.collect { (lockEnabled, locked) ->
                if (locked) {
                    allMessagesLoadJob?.cancel()
                    sourceSmsLookupJob?.cancel()
                }
                _uiState.update { current ->
                    current.copy(
                        isFinanceLockEnabled = lockEnabled,
                        isFinanceLocked = locked,
                        selectedTransactionId = if (locked) null else current.selectedTransactionId,
                        loadedSelectedSourceSms = if (locked) null else current.loadedSelectedSourceSms,
                        highlightedSmsId = if (locked) null else current.highlightedSmsId,
                        messages = if (locked) emptyList() else current.messages,
                    )
                }
            }
        }
    }

    @Suppress("LongMethod")
    private fun observeAuxiliaryStores() {
        viewModelScope.launch {
            categoryOverrideStore.overrides.collect { overrides ->
                _uiState.update { current ->
                    if (current.categoryOverrides == overrides) current else current.copy(categoryOverrides = overrides)
                }
            }
        }
        viewModelScope.launch {
            categoryOverrideStore.keyOverrides.collect { keyOverrides ->
                _uiState.update { current ->
                    if (current.categoryKeyOverrides == keyOverrides) {
                        current
                    } else {
                        current.copy(categoryKeyOverrides = keyOverrides)
                    }
                }
            }
        }
        viewModelScope.launch {
            customCategoryStore.customCategories.collect { customCategories ->
                _uiState.update { current ->
                    if (current.customCategories == customCategories) {
                        current
                    } else {
                        current.copy(customCategories = customCategories)
                    }
                }
            }
        }
        viewModelScope.launch {
            customCategoryStore.merchantRules.collect { merchantRules ->
                _uiState.update { current ->
                    if (current.merchantCategoryRules == merchantRules) {
                        current
                    } else {
                        current.copy(merchantCategoryRules = merchantRules)
                    }
                }
            }
        }
        viewModelScope.launch {
            budgetStore.budgets.collect { budgets ->
                _uiState.update { current ->
                    if (current.budgetConfigs == budgets) current else current.copy(budgetConfigs = budgets)
                }
            }
        }
        viewModelScope.launch {
            localMetadataStore.annotations.collect { annotations ->
                _uiState.update { current ->
                    if (current.transactionAnnotations == annotations) {
                        current
                    } else {
                        current.copy(transactionAnnotations = annotations)
                    }
                }
            }
        }
        viewModelScope.launch {
            localMetadataStore.accountNicknames.collect { nicknames ->
                _uiState.update { current ->
                    if (current.accountNicknames == nicknames) current else current.copy(accountNicknames = nicknames)
                }
            }
        }
    }

    private fun observeLocalSummaryAdjustments() {
        viewModelScope.launch(defaultDispatcher) {
            val localAdjustmentsFlow =
                combine(
                    localMetadataStore.manualCashExpenses,
                    localMetadataStore.hiddenAccountIds,
                ) { manualExpenses, hiddenAccountIds ->
                    LocalSummaryAdjustments(manualExpenses, hiddenAccountIds)
                }.distinctUntilChanged()

            combine(baseSummaryFlow, localAdjustmentsFlow) { base, local ->
                base to local
            }.collectLatest { (base, local) ->
                val applied = lastAppliedAdjustmentKey
                val key = base.generation to local
                if (applied != null && (base.generation < applied.first || applied == key)) {
                    return@collectLatest
                }
                val (adjustedSummary, hiddenAccounts) =
                    localAdjustmentRunner(
                        base.summary,
                        local.manualExpenses,
                        local.hiddenAccountIds,
                        base.referenceTimeMillis,
                        base.monthLabelOverride,
                    )
                applyAdjustedLedgerProjection(
                    AdjustedLedgerProjection(
                        base = base,
                        local = local,
                        summary = adjustedSummary,
                        hiddenAccounts = hiddenAccounts,
                    ),
                )
            }
        }
    }

    private fun applyAdjustedLedgerProjection(projection: AdjustedLedgerProjection) {
        val applied = lastAppliedAdjustmentKey
        val nextKey = projection.base.generation to projection.local
        if (applied != null && (projection.base.generation < applied.first || applied == nextKey)) {
            return
        }
        lastAppliedAdjustmentKey = nextKey
        _uiState.update { current ->
            val nextSelectedAccountId =
                current.selectedAccountId?.takeIf { selectedId ->
                    selectedId !in projection.local.hiddenAccountIds &&
                        (!projection.base.isHydrated || projection.summary.accounts.any { it.accountId == selectedId })
                }
            val nextSelectedTransactionId =
                current.selectedTransactionId?.takeIf { txnId ->
                    !isManualCashTransactionId(txnId) || projection.summary.allTransactions.any { it.id == txnId }
                }
            current.copy(
                summary = projection.summary,
                manualCashExpenses = projection.local.manualExpenses,
                hiddenAccountIds = projection.local.hiddenAccountIds,
                hiddenAccounts = projection.hiddenAccounts,
                selectedAccountId = nextSelectedAccountId,
                selectedTransactionId = nextSelectedTransactionId,
                referenceTimeMillis =
                    if (projection.base.isHydrated) projection.base.referenceTimeMillis else current.referenceTimeMillis,
                userOverrides =
                    if (projection.base.isHydrated) projection.base.overrides else current.userOverrides,
                isLoading = if (projection.base.isHydrated) false else current.isLoading,
                loadErrorMessage = if (projection.base.isHydrated) null else current.loadErrorMessage,
                loadErrorMessageRes = if (projection.base.isHydrated) null else current.loadErrorMessageRes,
            )
        }
    }

    private fun startObservingLedger(showLoading: Boolean = true) {
        val repo = repository ?: return
        ledgerLoadJob?.cancel()
        if (showLoading) {
            _uiState.update { it.copy(isLoading = true, loadErrorMessage = null, loadErrorMessageRes = null) }
        }
        ledgerLoadJob =
            viewModelScope.launch(defaultDispatcher) {
                val persistedFlow =
                    combine(
                        repo.observeTransactions(),
                        repo.observeAccounts(),
                        repo.observeReminders(),
                        repo.observeUserOverrides(),
                    ) { transactions, accounts, reminders, overrides ->
                        PersistedLedgerSnapshot(transactions, accounts, reminders, overrides)
                    }
                combine(persistedFlow, timeConfigFlow) { persisted, timeConfig ->
                    val startedGeneration = baseSummaryGeneration.get()
                    startedGeneration to computeBaseLedgerState(persisted = persisted, timeConfig = timeConfig)
                }.catch { err ->
                    if (err is CancellationException) throw err
                    _uiState.update { current ->
                        current.copy(
                            isLoading = false,
                            loadErrorMessage = LOAD_ERROR_MESSAGE,
                            loadErrorMessageRes = R.string.passbook_error_load,
                        )
                    }
                }.collectLatest { (startedGeneration, baseState) ->
                    if (startedGeneration == baseSummaryGeneration.get()) {
                        val currentBase = baseSummaryFlow.value
                        val isEquivalent =
                            currentBase.isHydrated &&
                                currentBase.summary == baseState.summary &&
                                currentBase.referenceTimeMillis == baseState.referenceTimeMillis &&
                                currentBase.monthLabelOverride == baseState.monthLabelOverride &&
                                currentBase.overrides == baseState.overrides
                        if (!isEquivalent) {
                            baseSummaryFlow.value = baseState.copy(generation = baseSummaryGeneration.incrementAndGet())
                        }
                    }
                }
            }
    }

    private fun computeBaseLedgerState(
        persisted: PersistedLedgerSnapshot,
        timeConfig: LedgerTimeConfig,
    ): BaseLedgerState {
        latestPersistedSnapshot = persisted
        val effectiveRefTime =
            timeConfig.pinnedReferenceTimeMillis
                ?: persisted.transactions.maxOfOrNull { it.occurredAtEpochMillis }
                ?: System.currentTimeMillis()
        val summary =
            engine.buildSummaryFromPersistedRows(
                transactions = persisted.transactions,
                accounts = persisted.accounts,
                reminders = persisted.reminders,
                userOverrides = persisted.overrides,
                referenceTimeEpochMillis = effectiveRefTime,
                monthLabelOverride = timeConfig.monthLabelOverride,
            )
        return BaseLedgerState(
            generation = 0L,
            summary = summary,
            referenceTimeMillis = effectiveRefTime,
            monthLabelOverride = timeConfig.monthLabelOverride,
            overrides = persisted.overrides,
            isHydrated = true,
        )
    }

    fun retryLoad() {
        if (repository != null) {
            startObservingLedger()
        } else {
            _uiState.update { it.copy(isLoading = false, loadErrorMessage = null) }
        }
    }

    fun searchMessages(query: String): Flow<List<PassbookSmsRecord>> {
        val repo = repository
        if (repo != null) {
            return repo.searchMessages(query)
        }
        val trimmed = query.trim()
        return _uiState.map { state ->
            if (trimmed.isEmpty()) {
                state.messages
            } else {
                state.messages.filter {
                    it.body.contains(trimmed, ignoreCase = true) ||
                        it.senderAddress.contains(trimmed, ignoreCase = true) ||
                        it.smsId.contains(trimmed, ignoreCase = true)
                }
            }
        }
    }

    fun toggleHideBalances() {
        _uiState.update { it.copy(hideBalances = !it.hideBalances) }
    }

    fun toggleAccountFilter(accountId: String) {
        _uiState.update { current ->
            val next = if (current.selectedAccountId == accountId) null else accountId
            current.copy(selectedAccountId = next)
        }
    }

    fun setSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun setDirectionFilter(filter: PassbookDirectionFilter) {
        _uiState.update { it.copy(directionFilter = filter) }
    }

    fun toggleCategoryFilter(category: PassbookExpenseCategory) {
        toggleCategoryKeyFilter(PassbookCategoryKey.of(category))
    }

    fun toggleCategoryKeyFilter(categoryKey: PassbookCategoryKey) {
        _uiState.update { current ->
            val nextKey = if (current.effectiveSelectedCategoryKey == categoryKey) null else categoryKey
            current.copy(
                selectedCategory = nextKey?.builtInOrNull,
                selectedCategoryKey = nextKey,
            )
        }
    }

    fun setCategoryOverride(
        transactionId: String,
        category: PassbookExpenseCategory?,
    ) {
        setCategoryKeyOverride(transactionId, category?.let(PassbookCategoryKey::of))
    }

    fun setCategoryKeyOverride(
        transactionId: String,
        categoryKey: PassbookCategoryKey?,
    ) {
        if (isManualCashTransactionId(transactionId)) {
            val existing =
                localMetadataStore.manualCashExpenses.value.firstOrNull { it.id == transactionId }
            if (categoryKey != null && categoryKey.isCustom) {
                if (existing != null) {
                    localMetadataStore.upsertManualCashExpense(existing.copy(category = null))
                }
                categoryOverrideStore.setCategoryKeyOverride(transactionId, categoryKey)
            } else {
                categoryOverrideStore.setCategoryKeyOverride(transactionId, null)
                if (existing != null) {
                    localMetadataStore.upsertManualCashExpense(existing.copy(category = categoryKey?.builtInOrNull))
                }
            }
        } else {
            categoryOverrideStore.setCategoryKeyOverride(transactionId, categoryKey)
        }
        val latestOverrides = categoryOverrideStore.overrides.value
        val latestKeyOverrides = categoryOverrideStore.keyOverrides.value
        _uiState.update { current ->
            if (current.categoryOverrides == latestOverrides && current.categoryKeyOverrides == latestKeyOverrides) {
                current
            } else {
                current.copy(
                    categoryOverrides = latestOverrides,
                    categoryKeyOverrides = latestKeyOverrides,
                )
            }
        }
    }

    fun clearCategoryOverride(transactionId: String) {
        setCategoryKeyOverride(transactionId, null)
    }

    fun setMerchantCategoryRule(
        merchantNormalized: String,
        categoryKey: PassbookCategoryKey?,
    ) {
        customCategoryStore.setMerchantCategoryRule(merchantNormalized, categoryKey)
        val latestRules = customCategoryStore.merchantRules.value
        _uiState.update { current ->
            if (current.merchantCategoryRules == latestRules) {
                current
            } else {
                current.copy(merchantCategoryRules = latestRules)
            }
        }
    }

    fun clearMerchantCategoryRule(merchantNormalized: String) {
        setMerchantCategoryRule(merchantNormalized, null)
    }

    fun addCustomCategory(label: String): PassbookCustomCategoryCreateResult {
        val result = customCategoryStore.addCustomCategory(label)
        val latestCategories = customCategoryStore.customCategories.value
        _uiState.update { current ->
            if (current.customCategories == latestCategories) {
                current
            } else {
                current.copy(customCategories = latestCategories)
            }
        }
        return result
    }

    fun deleteCustomCategory(categoryId: String) {
        val deletedKey = PassbookCategoryKey.custom(categoryId)
        customCategoryStore.deleteCustomCategory(categoryId)
        categoryOverrideStore.clearCategoryKeyOverridesForCategory(deletedKey)
        budgetStore.clearBudgetsForScope(PassbookMonthlyBudgetEntity.categoryScopeKey(deletedKey.rawKey))
        val latestCategories = customCategoryStore.customCategories.value
        val latestRules = customCategoryStore.merchantRules.value
        val latestOverrides = categoryOverrideStore.overrides.value
        val latestKeyOverrides = categoryOverrideStore.keyOverrides.value
        val latestBudgets = budgetStore.budgets.value
        _uiState.update { current ->
            val clearSelected = current.effectiveSelectedCategoryKey == deletedKey
            current.copy(
                customCategories = latestCategories,
                merchantCategoryRules = latestRules,
                categoryOverrides = latestOverrides,
                categoryKeyOverrides = latestKeyOverrides,
                budgetConfigs = latestBudgets,
                selectedCategory = if (clearSelected) null else current.selectedCategory,
                selectedCategoryKey = if (clearSelected) null else current.selectedCategoryKey,
            )
        }
    }

    fun setBudgetForCategoryKey(
        categoryKey: PassbookCategoryKey?,
        limitPaise: Long,
        monthOnly: Boolean,
    ) {
        val scopeKey =
            categoryKey?.let { PassbookMonthlyBudgetEntity.categoryScopeKey(it.rawKey) }
                ?: PassbookMonthlyBudgetEntity.SCOPE_OVERALL
        val ym =
            if (monthOnly) {
                _uiState.value.selectedYearMonth
                    ?.toString()
                    .orEmpty()
            } else {
                PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH
            }
        budgetStore.setBudget(scopeKey = scopeKey, yearMonth = ym, limitPaise = limitPaise)
        val latestBudgets = budgetStore.budgets.value
        _uiState.update { current ->
            if (current.budgetConfigs == latestBudgets) current else current.copy(budgetConfigs = latestBudgets)
        }
    }

    fun clearBudgetForCategoryKey(
        categoryKey: PassbookCategoryKey?,
        monthOnly: Boolean,
    ) {
        val scopeKey =
            categoryKey?.let { PassbookMonthlyBudgetEntity.categoryScopeKey(it.rawKey) }
                ?: PassbookMonthlyBudgetEntity.SCOPE_OVERALL
        val ym =
            if (monthOnly) {
                _uiState.value.selectedYearMonth
                    ?.toString()
                    .orEmpty()
            } else {
                PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH
            }
        budgetStore.clearBudget(scopeKey = scopeKey, yearMonth = ym)
        val latestBudgets = budgetStore.budgets.value
        _uiState.update { current ->
            if (current.budgetConfigs == latestBudgets) current else current.copy(budgetConfigs = latestBudgets)
        }
    }

    fun upsertManualCashExpense(expense: ManualCashExpense) {
        categoryOverrideStore.setCategoryKeyOverride(expense.id, null)
        localMetadataStore.upsertManualCashExpense(expense)
    }

    fun upsertManualCashExpenseWithCategoryKey(
        expense: ManualCashExpense,
        categoryKey: PassbookCategoryKey?,
    ) {
        val normalizedId =
            expense.id.trim().let { rawId ->
                when {
                    rawId.isEmpty() -> "$MANUAL_CASH_ID_PREFIX${java.util.UUID.randomUUID()}"
                    rawId.startsWith(MANUAL_CASH_ID_PREFIX) -> rawId
                    else -> "$MANUAL_CASH_ID_PREFIX$rawId"
                }
            }
        val normalizedExpense = expense.copy(id = normalizedId)
        if (categoryKey != null && categoryKey.isCustom) {
            localMetadataStore.upsertManualCashExpense(normalizedExpense.copy(category = null))
            categoryOverrideStore.setCategoryKeyOverride(normalizedId, categoryKey)
        } else {
            categoryOverrideStore.setCategoryKeyOverride(normalizedId, null)
            localMetadataStore.upsertManualCashExpense(
                normalizedExpense.copy(category = categoryKey?.builtInOrNull),
            )
        }
        val latestOverrides = categoryOverrideStore.overrides.value
        val latestKeyOverrides = categoryOverrideStore.keyOverrides.value
        _uiState.update { current ->
            if (current.categoryOverrides == latestOverrides && current.categoryKeyOverrides == latestKeyOverrides) {
                current
            } else {
                current.copy(
                    categoryOverrides = latestOverrides,
                    categoryKeyOverrides = latestKeyOverrides,
                )
            }
        }
    }

    fun deleteManualCashExpense(expenseId: String) {
        categoryOverrideStore.setCategoryKeyOverride(expenseId, null)
        localMetadataStore.deleteManualCashExpense(expenseId)
    }

    fun setTransactionAnnotation(
        transactionId: String,
        note: String,
        tags: List<String>,
    ) {
        localMetadataStore.setAnnotation(transactionId = transactionId, note = note, tags = tags)
    }

    fun setAccountHidden(
        accountId: String,
        hidden: Boolean,
    ) {
        localMetadataStore.setAccountHidden(accountId = accountId, hidden = hidden)
    }

    fun restoreAllHiddenAccounts() {
        localMetadataStore.restoreAllHiddenAccounts()
    }

    fun setAccountNickname(
        accountId: String,
        nickname: String,
    ) {
        localMetadataStore.setAccountNickname(accountId = accountId, nickname = nickname)
    }

    fun clearActivityFilters() {
        _uiState.update { current ->
            current.copy(
                selectedAccountId = null,
                searchQuery = "",
                directionFilter = PassbookDirectionFilter.ALL,
                selectedCategory = null,
                selectedCategoryKey = null,
            )
        }
    }

    fun previousMonth() {
        val state = _uiState.value
        val idx = state.selectedMonthIndex
        if (idx <= 0) return
        selectYearMonth(state.availableYearMonths[idx - 1])
    }

    fun nextMonth() {
        val state = _uiState.value
        val idx = state.selectedMonthIndex
        if (idx < 0 || idx >= state.availableYearMonths.lastIndex) return
        selectYearMonth(state.availableYearMonths[idx + 1])
    }

    private fun selectYearMonth(target: YearMonth) {
        val (startInclusive, endExclusive) = SmsDateFormatter.monthEpochBounds(target)
        val txnsInMonth =
            _uiState.value.summary.allTransactions
                .filter { it.occurredAtEpochMillis in startInclusive until endExclusive }
        val anchorMillis =
            txnsInMonth.maxOfOrNull { it.occurredAtEpochMillis }
                ?: (endExclusive - 1L)
        val formattedLabel = PassbookDateFormatters.formatMonthYear(startInclusive)
        setReferenceTime(
            epochMillis = anchorMillis,
            monthLabelOverride = formattedLabel,
        )
    }

    fun setFinanceLockEnabled(
        enabled: Boolean,
        unlockCurrentSession: Boolean = false,
    ) {
        financeAuthSessionManager.setFinanceLockEnabled(
            enabled = enabled,
            unlockCurrentSession = unlockCurrentSession,
        )
    }

    fun selectTransaction(transactionId: String?) {
        sourceSmsLookupJob?.cancel()
        val txn =
            transactionId?.let { id ->
                _uiState.value.summary.allTransactions
                    .firstOrNull { it.id == id }
            }
        _uiState.update { current ->
            val cached =
                txn?.let { t ->
                    current.loadedSelectedSourceSms?.takeIf { it.smsId == t.sourceSmsId }
                        ?: current.messages.firstOrNull { it.smsId == t.sourceSmsId }
                }
            current.copy(
                selectedTransactionId = transactionId,
                loadedSelectedSourceSms = cached,
            )
        }
        val repo = repository
        val isSmsTxn = txn != null && !isManualCashTransaction(txn)
        val needsLookup = isSmsTxn && repo != null && _uiState.value.loadedSelectedSourceSms == null
        if (needsLookup) {
            val smsId = txn!!.sourceSmsId
            sourceSmsLookupJob =
                viewModelScope.launch {
                    val loaded =
                        withContext(ioDispatcher) {
                            repo!!.getSmsById(smsId)
                        }
                    _uiState.update { current ->
                        if (!current.isFinanceLocked && current.selectedTransactionId == transactionId) {
                            current.copy(loadedSelectedSourceSms = loaded)
                        } else {
                            current
                        }
                    }
                }
        }
    }

    fun highlightSourceSms(smsId: String?) {
        allMessagesLoadJob?.cancel()
        if (_uiState.value.isFinanceLocked) {
            _uiState.update { current ->
                current.copy(
                    highlightedSmsId = null,
                    selectedTransactionId = null,
                    messages = emptyList(),
                )
            }
            return
        }
        val cachedRecord =
            smsId?.let { targetId ->
                _uiState.value.loadedSelectedSourceSms?.takeIf { it.smsId == targetId }
                    ?: _uiState.value.messages.firstOrNull { it.smsId == targetId }
            }
        _uiState.update { current ->
            current.copy(
                highlightedSmsId = smsId,
                selectedTransactionId = null,
                messages =
                    when {
                        repository == null -> current.messages
                        smsId == null -> emptyList()
                        cachedRecord != null -> listOf(cachedRecord)
                        else -> emptyList()
                    },
            )
        }
        val repo = repository
        if (smsId != null && repo != null && cachedRecord == null) {
            allMessagesLoadJob =
                viewModelScope.launch {
                    val record =
                        withContext(ioDispatcher) {
                            repo.getSmsById(smsId)
                        }
                    _uiState.update { current ->
                        if (!current.isFinanceLocked && current.highlightedSmsId == smsId) {
                            current.copy(messages = listOfNotNull(record))
                        } else {
                            current
                        }
                    }
                }
        }
    }

    fun setReferenceTime(
        epochMillis: Long,
        monthLabelOverride: String? = timeConfigFlow.value.monthLabelOverride,
    ) {
        timeConfigFlow.value =
            LedgerTimeConfig(
                pinnedReferenceTimeMillis = epochMillis,
                monthLabelOverride = monthLabelOverride,
            )
        if (repository == null) {
            viewModelScope.launch(defaultDispatcher) {
                val current = _uiState.value
                val recomputed =
                    engine.processCorpus(
                        messages = current.messages,
                        userOverrides = current.userOverrides,
                        referenceTimeEpochMillis = epochMillis,
                        monthLabelOverride = monthLabelOverride,
                    )
                baseSummaryFlow.value =
                    BaseLedgerState(
                        generation = baseSummaryGeneration.incrementAndGet(),
                        summary = recomputed,
                        referenceTimeMillis = epochMillis,
                        monthLabelOverride = monthLabelOverride,
                        overrides = current.userOverrides,
                        isHydrated = true,
                    )
            }
        }
    }

    suspend fun ingestMessages(
        messages: List<PassbookSmsRecord>,
        referenceTimeMillis: Long = timeConfigFlow.value.pinnedReferenceTimeMillis ?: System.currentTimeMillis(),
        monthLabelOverride: String? = timeConfigFlow.value.monthLabelOverride,
    ) {
        val nextTimeConfig =
            LedgerTimeConfig(
                pinnedReferenceTimeMillis = referenceTimeMillis,
                monthLabelOverride = monthLabelOverride,
            )
        val overrides = _uiState.value.userOverrides
        val summary =
            withContext(defaultDispatcher) {
                engine.processCorpus(
                    messages = messages,
                    userOverrides = overrides,
                    referenceTimeEpochMillis = referenceTimeMillis,
                    monthLabelOverride = monthLabelOverride,
                )
            }
        repository?.let { repo ->
            // Cancel any in-flight pre-ingest Room queries so stale empty snapshots cannot
            // race ahead of or overwrite the freshly persisted ledger after ingestMessages returns.
            ledgerLoadJob?.cancel()
            withContext(ioDispatcher) {
                repo.persistComputedLedger(
                    messages = messages,
                    summary = summary,
                    nowMillis = referenceTimeMillis,
                    clearExistingDerived = true,
                )
            }
            latestPersistedSnapshot =
                PersistedLedgerSnapshot(
                    transactions = summary.allTransactions,
                    accounts = summary.accounts,
                    reminders = summary.syncedReminders,
                    overrides = overrides,
                )
        }
        timeConfigFlow.value = nextTimeConfig
        publishBaseSummaryWithLocalAdjustments(
            baseSummary = summary,
            referenceTimeMillis = referenceTimeMillis,
            monthLabelOverride = monthLabelOverride,
            overrides = overrides,
            ingestedMessages = messages,
        )
        if (repository != null) {
            startObservingLedger(showLoading = false)
        }
    }

    private suspend fun publishBaseSummaryWithLocalAdjustments(
        baseSummary: MonthlyPassbookSummary,
        referenceTimeMillis: Long,
        monthLabelOverride: String?,
        overrides: Map<String, UserTransactionOverride>,
        ingestedMessages: List<PassbookSmsRecord>? = null,
    ) {
        val nextGeneration = baseSummaryGeneration.incrementAndGet()
        val nextBase =
            BaseLedgerState(
                generation = nextGeneration,
                summary = baseSummary,
                referenceTimeMillis = referenceTimeMillis,
                monthLabelOverride = monthLabelOverride,
                overrides = overrides,
                isHydrated = true,
            )
        val local =
            LocalSummaryAdjustments(
                manualExpenses = localMetadataStore.manualCashExpenses.value,
                hiddenAccountIds = localMetadataStore.hiddenAccountIds.value,
            )
        val (mergedSummary, hiddenAccounts) =
            withContext(defaultDispatcher) {
                localAdjustmentRunner(
                    baseSummary,
                    local.manualExpenses,
                    local.hiddenAccountIds,
                    referenceTimeMillis,
                    monthLabelOverride,
                )
            }
        lastAppliedAdjustmentKey = nextGeneration to local
        baseSummaryFlow.value = nextBase
        _uiState.update { current ->
            current.copy(
                messages =
                    if (ingestedMessages != null && (repository == null || current.highlightedSmsId != null)) {
                        ingestedMessages
                    } else {
                        current.messages
                    },
                summary = mergedSummary,
                manualCashExpenses = local.manualExpenses,
                hiddenAccountIds = local.hiddenAccountIds,
                hiddenAccounts = hiddenAccounts,
                referenceTimeMillis = referenceTimeMillis,
                userOverrides = overrides,
                isLoading = if (ingestedMessages != null) false else current.isLoading,
                loadErrorMessage = if (ingestedMessages != null) null else current.loadErrorMessage,
                loadErrorMessageRes = if (ingestedMessages != null) null else current.loadErrorMessageRes,
            )
        }
    }

    fun openExportCsvDialog() {
        if (_uiState.value.isFinanceLocked) return
        _uiState.update {
            it.copy(
                showExportCsvDialog = true,
                csvExportFeedbackMessage = null,
                csvExportFeedback = null,
            )
        }
    }

    fun dismissExportCsvDialog() {
        _uiState.update { it.copy(showExportCsvDialog = false) }
    }

    fun dismissCsvExportFeedback() {
        _uiState.update { it.copy(csvExportFeedbackMessage = null, csvExportFeedback = null) }
    }

    fun transactionsForCsvExport(scope: PassbookCsvExportScope): List<FinancialTransaction> {
        val state = _uiState.value
        return when (scope) {
            PassbookCsvExportScope.ACTIVE_FILTERED -> state.filteredSettledActivity
            PassbookCsvExportScope.FULL_SETTLED -> state.summary.settledActivity
        }
    }

    @Suppress("TooGenericExceptionCaught", "LongMethod")
    fun exportCsvToStream(
        scope: PassbookCsvExportScope,
        openOutputStream: () -> OutputStream?,
    ) {
        if (_uiState.value.isFinanceLocked || _uiState.value.isExportingCsv) return
        val transactions = transactionsForCsvExport(scope)
        val snapshot = _uiState.value
        val categoryOverrides = snapshot.categoryOverrides
        val categoryKeyOverrides = snapshot.effectiveCategoryKeyOverrides
        val merchantCategoryRules = snapshot.merchantCategoryRules
        val customCategories = snapshot.customCategories
        _uiState.update {
            it.copy(
                showExportCsvDialog = false,
                isExportingCsv = true,
                csvExportFeedbackMessage = null,
                csvExportFeedback = null,
            )
        }
        viewModelScope.launch {
            try {
                val exportedCount =
                    withContext(ioDispatcher) {
                        val output = openOutputStream()
                        if (output == null) {
                            return@withContext null
                        }
                        output.use { stream ->
                            PassbookCsvExporter.writeTransactionsToStream(
                                transactions = transactions,
                                outputStream = stream,
                                categoryOverrides = categoryOverrides,
                                categoryKeyOverrides = categoryKeyOverrides,
                                merchantCategoryRules = merchantCategoryRules,
                                customCategories = customCategories,
                            )
                        }
                    }
                if (exportedCount == null) {
                    _uiState.update {
                        it.copy(
                            isExportingCsv = false,
                            csvExportFeedbackMessage = "Could not open CSV export file",
                            csvExportFeedback = PassbookCsvExportFeedback.OpenFileError,
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            isExportingCsv = false,
                            csvExportFeedbackMessage =
                                "Exported $exportedCount settled transaction(s) to unencrypted CSV (${scope.label}).",
                            csvExportFeedback = PassbookCsvExportFeedback.Success(exportedCount, scope),
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update {
                    it.copy(
                        isExportingCsv = false,
                        csvExportFeedbackMessage = "CSV export failed",
                        csvExportFeedback = PassbookCsvExportFeedback.Failed,
                    )
                }
            }
        }
    }

    fun applyTransactionOverride(
        transactionId: String,
        newState: FinancialTransactionState,
        newMerchantName: String?,
    ) {
        if (isManualCashTransactionId(transactionId)) {
            applyManualCashOverride(transactionId, newState, newMerchantName)
            return
        }
        viewModelScope.launch(defaultDispatcher) {
            applySmsTransactionOverride(transactionId, newState, newMerchantName)
        }
    }

    private fun applyManualCashOverride(
        transactionId: String,
        newState: FinancialTransactionState,
        newMerchantName: String?,
    ) {
        val existing =
            localMetadataStore.manualCashExpenses.value.firstOrNull { it.id == transactionId }
                ?: return
        val trimmedMerchant = newMerchantName?.trim()?.takeIf { it.isNotEmpty() } ?: existing.merchantName
        upsertManualCashExpense(
            existing.copy(
                merchantName = trimmedMerchant,
                state = newState,
            ),
        )
    }

    private suspend fun applySmsTransactionOverride(
        transactionId: String,
        newState: FinancialTransactionState,
        newMerchantName: String?,
    ) {
        val current = _uiState.value
        val now = current.referenceTimeMillis
        val override =
            UserTransactionOverride(
                transactionId = transactionId,
                overriddenState = newState,
                overriddenMerchantName = newMerchantName?.trim()?.takeIf { it.isNotEmpty() },
                updatedAtEpochMillis = now,
            )
        val nextOverrides = current.userOverrides + (transactionId to override)
        val repo = repository
        val validSnapshot = latestPersistedSnapshot?.takeIf { it.transactions.isNotEmpty() || current.summary.allTransactions.isEmpty() }
        val overrideResult =
            computeOverriddenSummary(
                repo = repo,
                engine = engine,
                ioDispatcher = ioDispatcher,
                snapshot = validSnapshot,
                current = current,
                nextOverrides = nextOverrides,
                now = now,
                monthLabelOverride = timeConfigFlow.value.monthLabelOverride,
            )
        val nextBaseSummary = overrideResult.summary
        if (repo != null) {
            latestPersistedSnapshot =
                PersistedLedgerSnapshot(
                    transactions = nextBaseSummary.allTransactions,
                    accounts = nextBaseSummary.accounts,
                    reminders = nextBaseSummary.syncedReminders,
                    overrides = nextOverrides,
                )
        }
        publishBaseSummaryWithLocalAdjustments(
            baseSummary = nextBaseSummary,
            referenceTimeMillis = current.referenceTimeMillis,
            monthLabelOverride = timeConfigFlow.value.monthLabelOverride,
            overrides = nextOverrides,
        )
        persistSmsOverrideIfNeeded(repo, transactionId, newState, newMerchantName, now, overrideResult, nextBaseSummary)
    }

    private suspend fun persistSmsOverrideIfNeeded(
        repo: OfflinePassbookRepository?,
        transactionId: String,
        newState: FinancialTransactionState,
        newMerchantName: String?,
        now: Long,
        overrideResult: OverriddenSummaryResult,
        nextBaseSummary: MonthlyPassbookSummary,
    ) {
        if (repo == null) return
        withContext(ioDispatcher) {
            repo.saveUserOverride(transactionId, newState, newMerchantName, now)
            if (nextBaseSummary.allTransactions.isNotEmpty()) {
                persistOverrideDelta(
                    repo = repo,
                    previous = overrideResult.previousSnapshot,
                    nextSummary = nextBaseSummary,
                    nowMillis = now,
                )
            }
        }
    }

    companion object {
        const val LOAD_ERROR_MESSAGE = "Could not load passbook transactions. Tap Retry to try again."
    }
}

private data class PersistedLedgerSnapshot(
    val transactions: List<FinancialTransaction>,
    val accounts: List<FinancialAccountRef>,
    val reminders: List<SmartReminderItem>,
    val overrides: Map<String, UserTransactionOverride>,
)

private data class OverriddenSummaryResult(
    val summary: MonthlyPassbookSummary,
    val previousSnapshot: PersistedLedgerSnapshot?,
)

private suspend fun persistOverrideDelta(
    repo: OfflinePassbookRepository,
    previous: PersistedLedgerSnapshot?,
    nextSummary: MonthlyPassbookSummary,
    nowMillis: Long,
) {
    if (previous == null) {
        repo.persistDerivedLedgerOnly(
            summary = nextSummary,
            nowMillis = nowMillis,
            clearExistingDerived = true,
        )
        return
    }
    val prevTxnsById = previous.transactions.associateBy { it.id }
    val prevAccountsById = previous.accounts.associateBy { it.accountId }
    val prevRemindersById = previous.reminders.associateBy { it.reminderId }
    val nextReminderIds = nextSummary.syncedReminders.mapTo(HashSet()) { it.reminderId }

    val changedTransactions =
        nextSummary.allTransactions.filter { txn -> prevTxnsById[txn.id] != txn }
    val changedAccounts =
        nextSummary.accounts.filter { account -> prevAccountsById[account.accountId] != account }
    val changedReminders =
        nextSummary.syncedReminders.filter { reminder -> prevRemindersById[reminder.reminderId] != reminder }
    val removedReminderIds =
        previous.reminders.mapNotNull { reminder ->
            reminder.reminderId.takeIf { it !in nextReminderIds }
        }
    val hasDelta =
        listOf(changedTransactions, changedAccounts, changedReminders, removedReminderIds)
            .any { it.isNotEmpty() }
    if (!hasDelta) {
        return
    }
    repo.persistDerivedLedgerDelta(
        accounts = changedAccounts,
        transactions = changedTransactions,
        reminders = changedReminders,
        deletedReminderIds = removedReminderIds,
        nowMillis = nowMillis,
        pruneHiddenSuppressed = false,
    )
}

@Suppress("LongParameterList")
private suspend fun computeOverriddenSummary(
    repo: OfflinePassbookRepository?,
    engine: PassbookLedgerEngine,
    ioDispatcher: CoroutineDispatcher,
    snapshot: PersistedLedgerSnapshot?,
    current: PassbookUiState,
    nextOverrides: Map<String, UserTransactionOverride>,
    now: Long,
    monthLabelOverride: String?,
): OverriddenSummaryResult {
    if (repo == null) {
        return OverriddenSummaryResult(
            summary =
                engine.processCorpus(
                    messages = current.messages,
                    userOverrides = nextOverrides,
                    referenceTimeEpochMillis = now,
                    monthLabelOverride = monthLabelOverride,
                ),
            previousSnapshot = null,
        )
    }
    val sourceTransactions =
        snapshot?.transactions?.takeIf { it.isNotEmpty() }
            ?: current.summary.allTransactions
                .filterNot(::isManualCashTransaction)
                .takeIf { it.isNotEmpty() }
            ?: withContext(ioDispatcher) { repo.getTransactionsSnapshot() }
    val sourceAccounts =
        snapshot?.accounts?.takeIf { it.isNotEmpty() }
            ?: current.summary.accounts
    val sourceReminders =
        snapshot?.reminders?.takeIf { it.isNotEmpty() }
            ?: current.summary.syncedReminders
    val summary =
        engine.buildSummaryFromPersistedRows(
            transactions = sourceTransactions,
            accounts = sourceAccounts,
            reminders = sourceReminders,
            userOverrides = nextOverrides,
            referenceTimeEpochMillis = now,
            monthLabelOverride = monthLabelOverride,
        )
    return OverriddenSummaryResult(
        summary = summary,
        previousSnapshot =
            PersistedLedgerSnapshot(
                transactions = sourceTransactions,
                accounts = sourceAccounts,
                reminders = sourceReminders,
                overrides = current.userOverrides,
            ),
    )
}

internal fun applyLocalAdjustmentsToSummary(
    baseSummary: MonthlyPassbookSummary,
    manualExpenses: List<ManualCashExpense>,
    hiddenAccountIds: Set<String>,
    referenceTimeMillis: Long,
    monthLabelOverride: String?,
): Pair<MonthlyPassbookSummary, List<FinancialAccountRef>> {
    val (filteredSummary, hiddenAccounts) =
        if (hiddenAccountIds.isEmpty()) {
            baseSummary to emptyList()
        } else {
            excludeHiddenAccountsFromSummary(
                baseSummary = baseSummary,
                hiddenAccountIds = hiddenAccountIds,
                referenceTimeMillis = referenceTimeMillis,
                monthLabelOverride = monthLabelOverride,
            )
        }
    val mergedSummary =
        mergeManualCashIntoSummary(
            baseSummary = filteredSummary,
            manualExpenses = manualExpenses,
            referenceTimeMillis = referenceTimeMillis,
            monthLabelOverride = monthLabelOverride,
        )
    return mergedSummary to hiddenAccounts
}

private fun excludeHiddenAccountsFromSummary(
    baseSummary: MonthlyPassbookSummary,
    hiddenAccountIds: Set<String>,
    referenceTimeMillis: Long,
    monthLabelOverride: String?,
): Pair<MonthlyPassbookSummary, List<FinancialAccountRef>> {
    val (hiddenAccounts, visibleAccounts) =
        baseSummary.accounts.partition { it.accountId in hiddenAccountIds }
    val visibleAll = baseSummary.allTransactions.filterNot { it.accountId in hiddenAccountIds }
    val visibleSettled = baseSummary.settledActivity.filterNot { it.accountId in hiddenAccountIds }
    val visibleMandates = baseSummary.mandateRegistrations.filterNot { it.accountId in hiddenAccountIds }
    val visibleOpenUpcoming = baseSummary.openUpcomingMandates.filterNot { it.accountId in hiddenAccountIds }
    val visibleExpired = baseSummary.expiredMandates.filterNot { it.accountId in hiddenAccountIds }

    val effectiveMonthLabel =
        monthLabelOverride?.takeIf { it.isNotBlank() }
            ?: baseSummary.monthLabel.takeIf { it.isNotBlank() }
            ?: PassbookDateFormatters.formatMonthYear(referenceTimeMillis)
    val targetYearMonth =
        PassbookDateFormatters.parseMonthYearOrNull(effectiveMonthLabel)
            ?: SmsDateFormatter.yearMonthOf(referenceTimeMillis)
    val (monthStart, monthEnd) = SmsDateFormatter.monthEpochBounds(targetYearMonth)

    val totals = aggregateVisibleMonthTotals(visibleSettled, visibleMandates, monthStart, monthEnd)
    val filteredSummary =
        baseSummary.copy(
            accounts = visibleAccounts,
            allTransactions = visibleAll,
            settledActivity = visibleSettled,
            mandateRegistrations = visibleMandates,
            openUpcomingMandates = visibleOpenUpcoming,
            expiredMandates = visibleExpired,
            netSpendPaise = totals.netSpendPaise,
            settledExpenseCount = totals.settledExpenseCount,
            excludedInternalTransferPaise = totals.excludedTransferPaise,
            excludedMandateCapPaise = totals.excludedMandateCapPaise,
            spendChartBuckets = totals.buckets,
        )
    return filteredSummary to hiddenAccounts
}

private data class VisibleMonthTotals(
    val netSpendPaise: Long,
    val settledExpenseCount: Int,
    val excludedTransferPaise: Long,
    val excludedMandateCapPaise: Long,
    val buckets: List<SpendBreakdownBucket>,
)

private fun aggregateVisibleMonthTotals(
    visibleSettled: List<FinancialTransaction>,
    visibleMandates: List<FinancialTransaction>,
    monthStart: Long,
    monthEnd: Long,
): VisibleMonthTotals {
    var netSpend = 0L
    var expenseCount = 0
    var excludedTransfers = 0L
    var autoPayPaise = 0L
    var ruPayPaise = 0L
    var directPaise = 0L
    for (txn in visibleSettled) {
        if (txn.occurredAtEpochMillis !in monthStart until monthEnd) continue
        if (txn.state == FinancialTransactionState.INTERNAL_TRANSFER) {
            excludedTransfers += txn.amountPaise
        } else if (txn.countsTowardMonthlySpend) {
            netSpend += txn.amountPaise
            expenseCount += 1
            when {
                txn.isAutoPayMatched -> autoPayPaise += txn.amountPaise
                txn.state == FinancialTransactionState.CREDIT_CARD_UPI_SPEND -> ruPayPaise += txn.amountPaise
                else -> directPaise += txn.amountPaise
            }
        }
    }
    var excludedCaps = 0L
    for (mandate in visibleMandates) {
        if (mandate.occurredAtEpochMillis in monthStart until monthEnd) {
            excludedCaps += mandate.maxMandateCapPaise ?: mandate.amountPaise
        }
    }
    val buckets = buildVisibleSpendBuckets(netSpend, autoPayPaise, ruPayPaise, directPaise)
    return VisibleMonthTotals(
        netSpendPaise = netSpend,
        settledExpenseCount = expenseCount,
        excludedTransferPaise = excludedTransfers,
        excludedMandateCapPaise = excludedCaps,
        buckets = buckets,
    )
}

private fun buildVisibleSpendBuckets(
    netSpend: Long,
    autoPayPaise: Long,
    ruPayPaise: Long,
    directPaise: Long,
): List<SpendBreakdownBucket> {
    if (netSpend <= 0L) return emptyList()
    val total = netSpend.toFloat()
    return buildList {
        if (autoPayPaise > 0L) {
            add(SpendBreakdownBucket("autopay_settled", "AutoPay Settled", autoPayPaise, autoPayPaise / total))
        }
        if (ruPayPaise > 0L) {
            add(SpendBreakdownBucket("rupay_credit_upi", "RuPay Credit UPI", ruPayPaise, ruPayPaise / total))
        }
        if (directPaise > 0L) {
            add(SpendBreakdownBucket("direct_spend", "Direct Spend", directPaise, directPaise / total))
        }
    }
}

internal fun mergeManualCashIntoSummary(
    baseSummary: MonthlyPassbookSummary,
    manualExpenses: List<ManualCashExpense>,
    referenceTimeMillis: Long,
    monthLabelOverride: String?,
): MonthlyPassbookSummary {
    if (manualExpenses.isEmpty()) return baseSummary
    val manualTxns = manualExpenses.map { it.toFinancialTransaction() }
    val effectiveMonthLabel =
        monthLabelOverride?.takeIf { it.isNotBlank() }
            ?: baseSummary.monthLabel.takeIf { it.isNotBlank() }
            ?: PassbookDateFormatters.formatMonthYear(
                manualExpenses.maxOfOrNull { it.occurredAtEpochMillis } ?: referenceTimeMillis,
            )
    val targetYearMonth =
        PassbookDateFormatters.parseMonthYearOrNull(effectiveMonthLabel)
            ?: SmsDateFormatter.yearMonthOf(referenceTimeMillis)
    val (monthStartInclusive, nextMonthStartExclusive) = SmsDateFormatter.monthEpochBounds(targetYearMonth)

    var inMonthManualSpendPaise = 0L
    var inMonthManualCount = 0
    var inMonthManualTransferPaise = 0L
    var inMonthManualMandateCapPaise = 0L
    for (txn in manualTxns) {
        val inMonth = txn.occurredAtEpochMillis in monthStartInclusive until nextMonthStartExclusive
        if (!inMonth) continue
        when {
            txn.countsTowardMonthlySpend -> {
                inMonthManualSpendPaise += txn.amountPaise
                inMonthManualCount += 1
            }
            txn.state == FinancialTransactionState.INTERNAL_TRANSFER -> {
                inMonthManualTransferPaise += txn.amountPaise
            }
            txn.state == FinancialTransactionState.MANDATE_REGISTRATION -> {
                inMonthManualMandateCapPaise += txn.maxMandateCapPaise ?: txn.amountPaise
            }
        }
    }
    val nextNetSpendPaise = baseSummary.netSpendPaise + inMonthManualSpendPaise
    val nextSettledExpenseCount = baseSummary.settledExpenseCount + inMonthManualCount
    val sortedManualTxns = ensureDescendingByTimestamp(manualTxns)
    val mergedAll = mergeDescendingByTimestamp(baseSummary.allTransactions, sortedManualTxns)
    val mergedSettled = mergeDescendingByTimestamp(baseSummary.settledActivity, sortedManualTxns)
    val updatedBuckets =
        buildMergedSpendBuckets(
            baseBuckets = baseSummary.spendChartBuckets,
            inMonthManualSpendPaise = inMonthManualSpendPaise,
            nextNetSpendPaise = nextNetSpendPaise,
        )
    return baseSummary.copy(
        monthLabel = effectiveMonthLabel,
        netSpendPaise = nextNetSpendPaise,
        settledExpenseCount = nextSettledExpenseCount,
        excludedInternalTransferPaise = baseSummary.excludedInternalTransferPaise + inMonthManualTransferPaise,
        excludedMandateCapPaise = baseSummary.excludedMandateCapPaise + inMonthManualMandateCapPaise,
        settledActivity = mergedSettled,
        allTransactions = mergedAll,
        spendChartBuckets = updatedBuckets,
    )
}

private fun ensureDescendingByTimestamp(txns: List<FinancialTransaction>): List<FinancialTransaction> {
    if (txns.size <= 1) return txns
    for (i in 1 until txns.size) {
        if (txns[i - 1].occurredAtEpochMillis < txns[i].occurredAtEpochMillis) {
            return txns.sortedByDescending { it.occurredAtEpochMillis }
        }
    }
    return txns
}

internal fun mergeDescendingByTimestamp(
    baseList: List<FinancialTransaction>,
    sortedAdditions: List<FinancialTransaction>,
): List<FinancialTransaction> {
    if (sortedAdditions.isEmpty()) return baseList
    if (baseList.isEmpty()) return sortedAdditions
    val sortedBase = ensureDescendingByTimestamp(baseList)
    val merged = ArrayList<FinancialTransaction>(sortedBase.size + sortedAdditions.size)
    var i = 0
    var j = 0
    while (i < sortedBase.size && j < sortedAdditions.size) {
        if (sortedBase[i].occurredAtEpochMillis >= sortedAdditions[j].occurredAtEpochMillis) {
            merged.add(sortedBase[i++])
        } else {
            merged.add(sortedAdditions[j++])
        }
    }
    while (i < sortedBase.size) merged.add(sortedBase[i++])
    while (j < sortedAdditions.size) merged.add(sortedAdditions[j++])
    return merged
}

private fun buildMergedSpendBuckets(
    baseBuckets: List<SpendBreakdownBucket>,
    inMonthManualSpendPaise: Long,
    nextNetSpendPaise: Long,
): List<SpendBreakdownBucket> {
    if (nextNetSpendPaise <= 0L) return emptyList()
    val rescaled =
        baseBuckets
            .filter { it.key != "manual_cash" && it.amountPaise > 0L }
            .map { bucket ->
                bucket.copy(shareFraction = bucket.amountPaise.toFloat() / nextNetSpendPaise.toFloat())
            }
    return if (inMonthManualSpendPaise > 0L) {
        rescaled +
            SpendBreakdownBucket(
                key = "manual_cash",
                label = "Cash",
                amountPaise = inMonthManualSpendPaise,
                shareFraction = inMonthManualSpendPaise.toFloat() / nextNetSpendPaise.toFloat(),
            )
    } else {
        rescaled
    }
}
