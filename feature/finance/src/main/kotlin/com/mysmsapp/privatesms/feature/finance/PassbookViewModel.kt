package com.mysmsapp.privatesms.feature.finance

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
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
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.OutputStream
import java.time.YearMonth
import java.util.concurrent.ConcurrentHashMap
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
        val overrides: Map<String, PassbookExpenseCategory>,
        val manualCategories: Map<String, PassbookExpenseCategory>,
        val categoriesByTxnId: ConcurrentHashMap<String, PassbookExpenseCategory> = ConcurrentHashMap(),
    )

    private data class FilterKey(
        val summary: MonthlyPassbookSummary,
        val selectedAccountId: String?,
        val searchQuery: String,
        val directionFilter: PassbookDirectionFilter,
        val selectedCategory: PassbookExpenseCategory?,
        val categoryOverrides: Map<String, PassbookExpenseCategory>,
        val manualCategories: Map<String, PassbookExpenseCategory>,
        val transactionAnnotations: Map<String, TransactionAnnotation>,
    )

    private data class FilteredResult(
        val key: FilterKey,
        val settled: List<FinancialTransaction>,
        val mandateCaps: List<FinancialTransaction>,
    )

    private data class CategoryTotalsKey(
        val summary: MonthlyPassbookSummary,
        val selectedAccountId: String?,
        val categoryOverrides: Map<String, PassbookExpenseCategory>,
        val manualCategories: Map<String, PassbookExpenseCategory>,
    )

    private data class CategoryTotalsResult(
        val key: CategoryTotalsKey,
        val totals: Map<PassbookExpenseCategory, Long>,
    )

    private data class BudgetSummaryKey(
        val summary: MonthlyPassbookSummary,
        val selectedAccountId: String?,
        val categoryOverrides: Map<String, PassbookExpenseCategory>,
        val manualCategories: Map<String, PassbookExpenseCategory>,
        val budgetConfigs: List<PassbookBudgetConfig>,
    )

    private data class BudgetSummaryResult(
        val key: BudgetSummaryKey,
        val budgetSummary: PassbookBudgetSummary,
    )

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

    internal fun monthMetadata(summary: MonthlyPassbookSummary): MonthMetadata {
        if (cachedMonthSummary === summary) {
            cachedMonthMetadata?.let { return it }
        }
        val selectedYearMonth =
            summary.monthLabel
                .takeIf { it.isNotBlank() }
                ?.let(SmsDateFormatter::parseMonthYearOrNull)
        val availableYearMonths =
            summary.allTransactions
                .asSequence()
                .map { SmsDateFormatter.yearMonthOf(it.occurredAtEpochMillis) }
                .distinct()
                .sorted()
                .toList()
        val availableMonths =
            availableYearMonths.map { ym ->
                SmsDateFormatter.formatMonthYear(SmsDateFormatter.monthEpochBounds(ym).first)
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
    ): PassbookExpenseCategory {
        val current = cachedCategoryEntry
        val isSameInput =
            current != null &&
                current.summary === summary &&
                current.overrides == categoryOverrides
        val entry =
            if (isSameInput && current!!.manualCategories == manualCategories) {
                current
            } else {
                CategoryCacheEntry(
                    summary = summary,
                    overrides = categoryOverrides,
                    manualCategories = manualCategories,
                ).also {
                    cachedCategoryEntry = it
                }
            }
        return entry.categoriesByTxnId.computeIfAbsent(txn.id) {
            val effectiveOverride = categoryOverrides[txn.id] ?: manualCategories[txn.id]
            PassbookExpenseCategorizer.categorize(txn, effectiveOverride)
        }
    }

    private fun filteredResult(state: PassbookUiState): FilteredResult {
        val manualCategories = state.manualCashCategories
        val key =
            FilterKey(
                summary = state.summary,
                selectedAccountId = state.selectedAccountId,
                searchQuery = state.searchQuery,
                directionFilter = state.directionFilter,
                selectedCategory = state.selectedCategory,
                categoryOverrides = state.categoryOverrides,
                manualCategories = manualCategories,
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
                selectedCategory = state.selectedCategory,
                trimmedQuery = trimmedQuery,
                categoryOverrides = state.categoryOverrides,
                manualCategories = manualCategories,
                transactionAnnotations = state.transactionAnnotations,
            )
        val mandateCaps =
            filterList(
                source = state.summary.mandateRegistrations,
                summary = state.summary,
                monthBounds = monthBounds,
                selectedAccountId = state.selectedAccountId,
                directionFilter = state.directionFilter,
                selectedCategory = state.selectedCategory,
                trimmedQuery = trimmedQuery,
                categoryOverrides = state.categoryOverrides,
                manualCategories = manualCategories,
                transactionAnnotations = state.transactionAnnotations,
            )
        return FilteredResult(key = key, settled = settled, mandateCaps = mandateCaps).also {
            cachedFilteredResult = it
        }
    }

    internal fun filteredSettledActivity(state: PassbookUiState): List<FinancialTransaction> = filteredResult(state).settled

    internal fun filteredMandateCaps(state: PassbookUiState): List<FinancialTransaction> = filteredResult(state).mandateCaps

    internal fun categoryTotalsPaise(state: PassbookUiState): Map<PassbookExpenseCategory, Long> {
        val manualCategories = state.manualCashCategories
        val key =
            CategoryTotalsKey(
                summary = state.summary,
                selectedAccountId = state.selectedAccountId,
                categoryOverrides = state.categoryOverrides,
                manualCategories = manualCategories,
            )
        cachedCategoryTotals?.takeIf { it.key == key }?.let { return it.totals }
        val meta = monthMetadata(state.summary)
        val activeMonth = meta.selectedYearMonth?.takeIf { meta.selectedMonthIndex >= 0 }
        val monthBounds = activeMonth?.let(SmsDateFormatter::monthEpochBounds)
        val totals = LinkedHashMap<PassbookExpenseCategory, Long>()
        state.summary.settledActivity.forEach { txn ->
            val inMonth =
                monthBounds == null ||
                    txn.occurredAtEpochMillis in monthBounds.first until monthBounds.second
            if (!inMonth) return@forEach
            val matchesAccount = state.selectedAccountId == null || txn.accountId == state.selectedAccountId
            if (!matchesAccount || !txn.countsTowardMonthlySpend) return@forEach
            val category = categorize(state.summary, state.categoryOverrides, manualCategories, txn)
            totals[category] = (totals[category] ?: 0L) + txn.amountPaise
        }
        cachedCategoryTotals = CategoryTotalsResult(key = key, totals = totals)
        return totals
    }

    internal fun budgetSummary(state: PassbookUiState): PassbookBudgetSummary {
        val manualCategories = state.manualCashCategories
        val key =
            BudgetSummaryKey(
                summary = state.summary,
                selectedAccountId = state.selectedAccountId,
                categoryOverrides = state.categoryOverrides,
                manualCategories = manualCategories,
                budgetConfigs = state.budgetConfigs,
            )
        cachedBudgetSummary?.takeIf { it.key == key }?.let { return it.budgetSummary }
        val computed =
            PassbookBudgetCalculator.computeSummary(
                activeYearMonth = monthMetadata(state.summary).selectedYearMonth?.toString().orEmpty(),
                netSpendPaise = state.summary.netSpendPaise,
                categoryTotalsPaise = categoryTotalsPaise(state),
                budgets = state.budgetConfigs,
            )
        cachedBudgetSummary = BudgetSummaryResult(key = key, budgetSummary = computed)
        return computed
    }

    @Suppress("LongParameterList", "ReturnCount")
    private fun filterList(
        source: List<FinancialTransaction>,
        summary: MonthlyPassbookSummary,
        monthBounds: Pair<Long, Long>?,
        selectedAccountId: String?,
        directionFilter: PassbookDirectionFilter,
        selectedCategory: PassbookExpenseCategory?,
        trimmedQuery: String,
        categoryOverrides: Map<String, PassbookExpenseCategory>,
        manualCategories: Map<String, PassbookExpenseCategory>,
        transactionAnnotations: Map<String, TransactionAnnotation>,
    ): List<FinancialTransaction> =
        source.filter { txn ->
            if (!matchesCheapTransactionFilters(txn, monthBounds, selectedAccountId, directionFilter)) {
                return@filter false
            }
            if (selectedCategory == null && trimmedQuery.isEmpty()) {
                return@filter true
            }
            val cachedCategory =
                if (selectedCategory != null) {
                    categorize(summary, categoryOverrides, manualCategories, txn).also { resolved ->
                        if (resolved != selectedCategory) return@filter false
                    }
                } else {
                    null
                }
            if (trimmedQuery.isEmpty() || matchesCheapSearchFields(txn, trimmedQuery, transactionAnnotations[txn.id])) {
                return@filter true
            }
            val effectiveCategory = cachedCategory ?: categorize(summary, categoryOverrides, manualCategories, txn)
            effectiveCategory.label.contains(trimmedQuery, ignoreCase = true)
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
    val budgetConfigs: List<PassbookBudgetConfig> = emptyList(),
    val manualCashExpenses: List<ManualCashExpense> = emptyList(),
    val transactionAnnotations: Map<String, TransactionAnnotation> = emptyMap(),
    val loadedSelectedSourceSms: PassbookSmsRecord? = null,
    val searchQuery: String = "",
    val directionFilter: PassbookDirectionFilter = PassbookDirectionFilter.ALL,
    val selectedCategory: PassbookExpenseCategory? = null,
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
        manualCashExpenses.associate { it.id to it.category }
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
                selectedCategory != null

    val filteredSettledActivity: List<FinancialTransaction>
        get() = derivedCache.filteredSettledActivity(this)

    val filteredMandateCaps: List<FinancialTransaction>
        get() = derivedCache.filteredMandateCaps(this)

    val categoryTotalsPaise: Map<PassbookExpenseCategory, Long>
        get() = derivedCache.categoryTotalsPaise(this)

    val budgetSummary: PassbookBudgetSummary
        get() = derivedCache.budgetSummary(this)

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
) : ViewModel() {
    @Inject
    constructor(
        repository: OfflinePassbookRepository,
        engine: PassbookLedgerEngine,
        financeAuthSessionManager: FinanceAuthSessionManager,
        categoryOverrideStore: PassbookCategoryOverrideStore,
        budgetStore: PassbookBudgetStore,
        localMetadataStore: PassbookLocalMetadataStore,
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
    )

    private data class ComputedLedgerUpdate(
        val baseSummary: MonthlyPassbookSummary,
        val referenceTimeMillis: Long,
        val overrides: Map<String, UserTransactionOverride>,
    )

    private val pinnedReferenceTimeFlow = MutableStateFlow(initialReferenceTimeMillis)
    private val monthLabelOverrideFlow = MutableStateFlow<String?>(null)

    @Volatile
    private var latestPersistedSnapshot: PersistedLedgerSnapshot? = null

    @Volatile
    private var latestBaseSummary: MonthlyPassbookSummary = PassbookUiState.empty().summary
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
                val effectiveRefTime = initialReferenceTimeMillis ?: System.currentTimeMillis()
                val baseEmpty =
                    PassbookUiState.empty(
                        referenceTimeMillis = effectiveRefTime,
                        isFinanceLockEnabled = initialLockEnabled,
                        isFinanceLocked = initialLocked,
                        isLoading = repository != null,
                    )
                val initialManualExpenses = localMetadataStore.manualCashExpenses.value
                val mergedSummary =
                    mergeManualCashIntoSummary(
                        baseSummary = baseEmpty.summary,
                        manualExpenses = initialManualExpenses,
                        referenceTimeMillis = effectiveRefTime,
                        monthLabelOverride = null,
                    )
                baseEmpty.copy(
                    summary = mergedSummary,
                    categoryOverrides = categoryOverrideStore.overrides.value,
                    budgetConfigs = budgetStore.budgets.value,
                    manualCashExpenses = initialManualExpenses,
                    transactionAnnotations = localMetadataStore.annotations.value,
                )
            },
        )
    val uiState: StateFlow<PassbookUiState> = _uiState.asStateFlow()

    init {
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

        viewModelScope.launch {
            categoryOverrideStore.overrides.collect { overrides ->
                _uiState.update { current ->
                    if (current.categoryOverrides == overrides) {
                        current
                    } else {
                        current.copy(categoryOverrides = overrides)
                    }
                }
            }
        }

        viewModelScope.launch {
            budgetStore.budgets.collect { budgets ->
                _uiState.update { current ->
                    if (current.budgetConfigs == budgets) {
                        current
                    } else {
                        current.copy(budgetConfigs = budgets)
                    }
                }
            }
        }

        viewModelScope.launch {
            localMetadataStore.manualCashExpenses.collect { expenses ->
                _uiState.update { current ->
                    val mergedSummary =
                        mergeManualCashIntoSummary(
                            baseSummary = latestBaseSummary,
                            manualExpenses = expenses,
                            referenceTimeMillis = current.referenceTimeMillis,
                            monthLabelOverride = monthLabelOverrideFlow.value,
                        )
                    if (current.manualCashExpenses == expenses && current.summary == mergedSummary) {
                        current
                    } else {
                        current.copy(
                            manualCashExpenses = expenses,
                            summary = mergedSummary,
                        )
                    }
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

        if (repository != null) {
            startObservingLedger()
        }
    }

    private fun startObservingLedger() {
        val repo = repository ?: return
        ledgerLoadJob?.cancel()
        _uiState.update { it.copy(isLoading = true, loadErrorMessage = null, loadErrorMessageRes = null) }
        ledgerLoadJob =
            viewModelScope.launch {
                val persistedFlow =
                    combine(
                        repo.observeTransactions(),
                        repo.observeAccounts(),
                        repo.observeReminders(),
                        repo.observeUserOverrides(),
                    ) { transactions, accounts, reminders, overrides ->
                        PersistedLedgerSnapshot(transactions, accounts, reminders, overrides)
                    }
                val timeConfigFlow =
                    combine(pinnedReferenceTimeFlow, monthLabelOverrideFlow) { pinnedRefTime, monthOverride ->
                        pinnedRefTime to monthOverride
                    }
                combine(persistedFlow, timeConfigFlow) { persisted, (pinnedRefTime, monthOverride) ->
                    computeLedgerUpdate(persisted, pinnedRefTime, monthOverride)
                }.flowOn(defaultDispatcher)
                    .catch { err ->
                        if (err is CancellationException) throw err
                        _uiState.update { current ->
                            current.copy(
                                isLoading = false,
                                loadErrorMessage = LOAD_ERROR_MESSAGE,
                                loadErrorMessageRes = R.string.passbook_error_load,
                            )
                        }
                    }.collectLatest { update ->
                        latestBaseSummary = update.baseSummary
                        _uiState.update { current ->
                            val mergedSummary =
                                mergeManualCashIntoSummary(
                                    baseSummary = update.baseSummary,
                                    manualExpenses = current.manualCashExpenses,
                                    referenceTimeMillis = update.referenceTimeMillis,
                                    monthLabelOverride = monthLabelOverrideFlow.value,
                                )
                            val stillValidAccountId =
                                current.selectedAccountId?.takeIf { selectedId ->
                                    mergedSummary.accounts.any { it.accountId == selectedId }
                                }
                            current.copy(
                                summary = mergedSummary,
                                selectedAccountId = stillValidAccountId,
                                referenceTimeMillis = update.referenceTimeMillis,
                                userOverrides = update.overrides,
                                isLoading = false,
                                loadErrorMessage = null,
                                loadErrorMessageRes = null,
                            )
                        }
                    }
            }
    }

    private fun computeLedgerUpdate(
        persisted: PersistedLedgerSnapshot,
        pinnedRefTime: Long?,
        monthOverride: String?,
    ): ComputedLedgerUpdate {
        latestPersistedSnapshot = persisted
        val effectiveRefTime =
            pinnedRefTime
                ?: persisted.transactions.maxOfOrNull { it.occurredAtEpochMillis }
                ?: System.currentTimeMillis()
        val summary =
            engine.buildSummaryFromPersistedRows(
                transactions = persisted.transactions,
                accounts = persisted.accounts,
                reminders = persisted.reminders,
                userOverrides = persisted.overrides,
                referenceTimeEpochMillis = effectiveRefTime,
                monthLabelOverride = monthOverride,
            )
        return ComputedLedgerUpdate(
            baseSummary = summary,
            referenceTimeMillis = effectiveRefTime,
            overrides = persisted.overrides,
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
        _uiState.update { current ->
            val next = if (current.selectedCategory == category) null else category
            current.copy(selectedCategory = next)
        }
    }

    fun setCategoryOverride(
        transactionId: String,
        category: PassbookExpenseCategory?,
    ) {
        categoryOverrideStore.setCategoryOverride(transactionId, category)
        val latestOverrides = categoryOverrideStore.overrides.value
        _uiState.update { current ->
            if (current.categoryOverrides == latestOverrides) {
                current
            } else {
                current.copy(categoryOverrides = latestOverrides)
            }
        }
    }

    fun clearCategoryOverride(transactionId: String) {
        setCategoryOverride(transactionId, null)
    }

    fun upsertManualCashExpense(expense: ManualCashExpense) {
        localMetadataStore.upsertManualCashExpense(expense)
        syncLocalMetadataState()
    }

    fun deleteManualCashExpense(expenseId: String) {
        localMetadataStore.deleteManualCashExpense(expenseId)
        syncLocalMetadataState(deletedManualId = expenseId)
    }

    fun setTransactionAnnotation(
        transactionId: String,
        note: String,
        tags: List<String>,
    ) {
        localMetadataStore.setAnnotation(transactionId = transactionId, note = note, tags = tags)
        syncLocalMetadataState()
    }

    private fun syncLocalMetadataState(deletedManualId: String? = null) {
        val latestExpenses = localMetadataStore.manualCashExpenses.value
        val latestAnnotations = localMetadataStore.annotations.value
        _uiState.update { current ->
            val mergedSummary =
                mergeManualCashIntoSummary(
                    baseSummary = latestBaseSummary,
                    manualExpenses = latestExpenses,
                    referenceTimeMillis = current.referenceTimeMillis,
                    monthLabelOverride = monthLabelOverrideFlow.value,
                )
            current.copy(
                summary = mergedSummary,
                manualCashExpenses = latestExpenses,
                transactionAnnotations = latestAnnotations,
                selectedTransactionId =
                    if (deletedManualId != null && current.selectedTransactionId == deletedManualId) {
                        null
                    } else {
                        current.selectedTransactionId
                    },
            )
        }
    }

    fun clearActivityFilters() {
        _uiState.update { current ->
            current.copy(
                selectedAccountId = null,
                searchQuery = "",
                directionFilter = PassbookDirectionFilter.ALL,
                selectedCategory = null,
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
        val formattedLabel = SmsDateFormatter.formatMonthYear(startInclusive)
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
        monthLabelOverride: String? = monthLabelOverrideFlow.value,
    ) {
        pinnedReferenceTimeFlow.value = epochMillis
        monthLabelOverrideFlow.value = monthLabelOverride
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
                latestBaseSummary = recomputed
                _uiState.update { state ->
                    val mergedSummary =
                        mergeManualCashIntoSummary(
                            baseSummary = recomputed,
                            manualExpenses = state.manualCashExpenses,
                            referenceTimeMillis = epochMillis,
                            monthLabelOverride = monthLabelOverride,
                        )
                    state.copy(
                        referenceTimeMillis = epochMillis,
                        summary = mergedSummary,
                    )
                }
            }
        }
    }

    suspend fun ingestMessages(
        messages: List<PassbookSmsRecord>,
        referenceTimeMillis: Long = pinnedReferenceTimeFlow.value ?: System.currentTimeMillis(),
        monthLabelOverride: String? = monthLabelOverrideFlow.value,
    ) {
        pinnedReferenceTimeFlow.value = referenceTimeMillis
        monthLabelOverrideFlow.value = monthLabelOverride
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
        latestBaseSummary = summary
        _uiState.update { current ->
            val mergedSummary =
                mergeManualCashIntoSummary(
                    baseSummary = summary,
                    manualExpenses = current.manualCashExpenses,
                    referenceTimeMillis = referenceTimeMillis,
                    monthLabelOverride = monthLabelOverride,
                )
            current.copy(
                messages = if (repository == null || current.highlightedSmsId != null) messages else current.messages,
                summary = mergedSummary,
                referenceTimeMillis = referenceTimeMillis,
                userOverrides = overrides,
                isLoading = false,
                loadErrorMessage = null,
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

    @Suppress("TooGenericExceptionCaught")
    fun exportCsvToStream(
        scope: PassbookCsvExportScope,
        openOutputStream: () -> OutputStream?,
    ) {
        if (_uiState.value.isFinanceLocked || _uiState.value.isExportingCsv) return
        val transactions = transactionsForCsvExport(scope)
        val categoryOverrides = _uiState.value.categoryOverrides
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
            applyManualCashMerchantRename(transactionId, newMerchantName)
            return
        }
        viewModelScope.launch(defaultDispatcher) {
            applySmsTransactionOverride(transactionId, newState, newMerchantName)
        }
    }

    private fun applyManualCashMerchantRename(
        transactionId: String,
        newMerchantName: String?,
    ) {
        val existing =
            localMetadataStore.manualCashExpenses.value.firstOrNull { it.id == transactionId }
                ?: return
        val trimmedMerchant = newMerchantName?.trim()?.takeIf { it.isNotEmpty() } ?: existing.merchantName
        upsertManualCashExpense(existing.copy(merchantName = trimmedMerchant))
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
                monthLabelOverride = monthLabelOverrideFlow.value,
            )
        val nextBaseSummary = overrideResult.summary
        latestBaseSummary = nextBaseSummary
        if (repo != null) {
            latestPersistedSnapshot =
                PersistedLedgerSnapshot(
                    transactions = nextBaseSummary.allTransactions,
                    accounts = nextBaseSummary.accounts,
                    reminders = nextBaseSummary.syncedReminders,
                    overrides = nextOverrides,
                )
        }
        _uiState.update { state ->
            val mergedSummary =
                mergeManualCashIntoSummary(
                    baseSummary = nextBaseSummary,
                    manualExpenses = state.manualCashExpenses,
                    referenceTimeMillis = state.referenceTimeMillis,
                    monthLabelOverride = monthLabelOverrideFlow.value,
                )
            state.copy(userOverrides = nextOverrides, summary = mergedSummary)
        }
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
            ?: SmsDateFormatter.formatMonthYear(
                manualExpenses.maxOfOrNull { it.occurredAtEpochMillis } ?: referenceTimeMillis,
            )
    val targetYearMonth =
        SmsDateFormatter.parseMonthYearOrNull(effectiveMonthLabel)
            ?: SmsDateFormatter.yearMonthOf(referenceTimeMillis)
    val (monthStartInclusive, nextMonthStartExclusive) = SmsDateFormatter.monthEpochBounds(targetYearMonth)

    var inMonthManualSpendPaise = 0L
    var inMonthManualCount = 0
    for (txn in manualTxns) {
        val inMonth = txn.occurredAtEpochMillis in monthStartInclusive until nextMonthStartExclusive
        if (inMonth && txn.countsTowardMonthlySpend) {
            inMonthManualSpendPaise += txn.amountPaise
            inMonthManualCount += 1
        }
    }
    val nextNetSpendPaise = baseSummary.netSpendPaise + inMonthManualSpendPaise
    val nextSettledExpenseCount = baseSummary.settledExpenseCount + inMonthManualCount
    val mergedAll = (baseSummary.allTransactions + manualTxns).sortedByDescending { it.occurredAtEpochMillis }
    val mergedSettled = (baseSummary.settledActivity + manualTxns).sortedByDescending { it.occurredAtEpochMillis }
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
        settledActivity = mergedSettled,
        allTransactions = mergedAll,
        spendChartBuckets = updatedBuckets,
    )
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
