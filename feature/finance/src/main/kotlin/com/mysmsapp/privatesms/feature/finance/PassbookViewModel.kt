package com.mysmsapp.privatesms.feature.finance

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
import java.io.IOException
import java.io.OutputStream
import java.time.YearMonth
import javax.inject.Inject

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
    val loadedSelectedSourceSms: PassbookSmsRecord? = null,
    val searchQuery: String = "",
    val directionFilter: PassbookDirectionFilter = PassbookDirectionFilter.ALL,
    val selectedCategory: PassbookExpenseCategory? = null,
    val showExportCsvDialog: Boolean = false,
    val isExportingCsv: Boolean = false,
    val csvExportFeedbackMessage: String? = null,
    val isLoading: Boolean = false,
    val loadErrorMessage: String? = null,
) {
    val selectedAccount: FinancialAccountRef? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        selectedAccountId?.let { targetId ->
            summary.accounts.firstOrNull { it.accountId == targetId }
        }
    }

    val selectedYearMonth: YearMonth? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        summary.monthLabel
            .takeIf { it.isNotBlank() }
            ?.let(SmsDateFormatter::parseMonthYearOrNull)
    }

    val availableYearMonths: List<YearMonth> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        summary.allTransactions
            .asSequence()
            .map { SmsDateFormatter.yearMonthOf(it.occurredAtEpochMillis) }
            .distinct()
            .sorted()
            .toList()
    }

    val availableMonths: List<String> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        availableYearMonths.map { ym ->
            SmsDateFormatter.formatMonthYear(SmsDateFormatter.monthEpochBounds(ym).first)
        }
    }

    val selectedMonthIndex: Int by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val target = selectedYearMonth ?: return@lazy -1
        availableYearMonths.indexOf(target)
    }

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

    val filteredSettledActivity: List<FinancialTransaction> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        filterTransactions(summary.settledActivity)
    }

    val filteredMandateCaps: List<FinancialTransaction> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        filterTransactions(summary.mandateRegistrations)
    }

    val categoryTotalsPaise: Map<PassbookExpenseCategory, Long> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val activeMonth = selectedYearMonth?.takeIf { selectedMonthIndex >= 0 }
        val monthBounds = activeMonth?.let(SmsDateFormatter::monthEpochBounds)
        val totals = LinkedHashMap<PassbookExpenseCategory, Long>()
        summary.settledActivity.forEach { txn ->
            val inMonth =
                monthBounds == null ||
                    txn.occurredAtEpochMillis in monthBounds.first until monthBounds.second
            val matchesAccount = selectedAccountId == null || txn.accountId == selectedAccountId
            if (inMonth && matchesAccount && txn.countsTowardMonthlySpend) {
                val category = PassbookExpenseCategorizer.categorize(txn, categoryOverrides[txn.id])
                totals[category] = (totals[category] ?: 0L) + txn.amountPaise
            }
        }
        totals
    }

    val budgetSummary: PassbookBudgetSummary by lazy(LazyThreadSafetyMode.PUBLICATION) {
        PassbookBudgetCalculator.computeSummary(
            activeYearMonth = selectedYearMonth?.toString().orEmpty(),
            netSpendPaise = summary.netSpendPaise,
            categoryTotalsPaise = categoryTotalsPaise,
            budgets = budgetConfigs,
        )
    }

    private fun filterTransactions(source: List<FinancialTransaction>): List<FinancialTransaction> {
        val activeMonth = selectedYearMonth?.takeIf { selectedMonthIndex >= 0 }
        val monthBounds = activeMonth?.let(SmsDateFormatter::monthEpochBounds)
        val trimmedQuery = searchQuery.trim()
        return source.filter { txn ->
            val inMonth =
                monthBounds == null ||
                    txn.occurredAtEpochMillis in monthBounds.first until monthBounds.second
            val matchesAccount = selectedAccountId == null || txn.accountId == selectedAccountId
            val matchesDirection =
                when (directionFilter) {
                    PassbookDirectionFilter.ALL -> true
                    PassbookDirectionFilter.DEBIT -> txn.direction == TransactionDirection.DEBIT
                    PassbookDirectionFilter.CREDIT -> txn.direction == TransactionDirection.CREDIT
                }
            val effectiveCategory = PassbookExpenseCategorizer.categorize(txn, categoryOverrides[txn.id])
            val matchesCategory = selectedCategory == null || effectiveCategory == selectedCategory
            val matchesQuery =
                trimmedQuery.isEmpty() || matchesSearchQuery(txn, effectiveCategory, trimmedQuery)
            inMonth && matchesAccount && matchesDirection && matchesCategory && matchesQuery
        }
    }

    private fun matchesSearchQuery(
        txn: FinancialTransaction,
        effectiveCategory: PassbookExpenseCategory,
        query: String,
    ): Boolean =
        txn.merchantDisplayName.contains(query, ignoreCase = true) ||
            txn.merchantRaw.contains(query, ignoreCase = true) ||
            txn.institution.contains(query, ignoreCase = true) ||
            txn.last4.contains(query, ignoreCase = true) ||
            txn.rrn?.contains(query, ignoreCase = true) == true ||
            effectiveCategory.label.contains(query, ignoreCase = true)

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
) : ViewModel() {
    @Inject
    constructor(
        repository: OfflinePassbookRepository,
        engine: PassbookLedgerEngine,
        financeAuthSessionManager: FinanceAuthSessionManager,
        categoryOverrideStore: PassbookCategoryOverrideStore,
        budgetStore: PassbookBudgetStore,
    ) : this(
        initialReferenceTimeMillis = null,
        engine = engine,
        repository = repository,
        financeAuthSessionManager = financeAuthSessionManager,
        defaultDispatcher = Dispatchers.Default,
        ioDispatcher = Dispatchers.IO,
        categoryOverrideStore = categoryOverrideStore,
        budgetStore = budgetStore,
    )

    private data class ComputedLedgerUpdate(
        val summary: MonthlyPassbookSummary,
        val referenceTimeMillis: Long,
        val overrides: Map<String, UserTransactionOverride>,
    )

    private val pinnedReferenceTimeFlow = MutableStateFlow(initialReferenceTimeMillis)
    private val monthLabelOverrideFlow = MutableStateFlow<String?>(null)

    @Volatile
    private var latestPersistedSnapshot: PersistedLedgerSnapshot? = null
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
                PassbookUiState
                    .empty(
                        referenceTimeMillis = effectiveRefTime,
                        isFinanceLockEnabled = initialLockEnabled,
                        isFinanceLocked = initialLocked,
                        isLoading = repository != null,
                    ).copy(
                        categoryOverrides = categoryOverrideStore.overrides.value,
                        budgetConfigs = budgetStore.budgets.value,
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

        if (repository != null) {
            startObservingLedger()
        }
    }

    private fun startObservingLedger() {
        val repo = repository ?: return
        ledgerLoadJob?.cancel()
        _uiState.update { it.copy(isLoading = true, loadErrorMessage = null) }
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
                        _uiState.update { current ->
                            current.copy(
                                isLoading = false,
                                loadErrorMessage =
                                    err.message?.takeIf { it.isNotBlank() } ?: LOAD_ERROR_MESSAGE,
                            )
                        }
                    }.collectLatest { update ->
                        _uiState.update { current ->
                            val stillValidAccountId =
                                current.selectedAccountId?.takeIf { selectedId ->
                                    update.summary.accounts.any { it.accountId == selectedId }
                                }
                            current.copy(
                                summary = update.summary,
                                selectedAccountId = stillValidAccountId,
                                referenceTimeMillis = update.referenceTimeMillis,
                                userOverrides = update.overrides,
                                isLoading = false,
                                loadErrorMessage = null,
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
            summary = summary,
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

    fun setMonthlyBudget(
        category: PassbookExpenseCategory?,
        limitPaise: Long,
        monthSpecific: Boolean = false,
    ) {
        if (limitPaise <= 0L) return
        val scopeKey =
            category?.let { PassbookMonthlyBudgetEntity.categoryScopeKey(it.name) }
                ?: PassbookMonthlyBudgetEntity.SCOPE_OVERALL
        val yearMonth =
            if (monthSpecific) {
                _uiState.value.selectedYearMonth
                    ?.toString()
                    .orEmpty()
            } else {
                PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH
            }
        budgetStore.setBudget(scopeKey = scopeKey, yearMonth = yearMonth, limitPaise = limitPaise)
        val latest = budgetStore.budgets.value
        _uiState.update { current ->
            if (current.budgetConfigs == latest) current else current.copy(budgetConfigs = latest)
        }
    }

    fun clearMonthlyBudget(
        category: PassbookExpenseCategory?,
        monthSpecific: Boolean = false,
    ) {
        val scopeKey =
            category?.let { PassbookMonthlyBudgetEntity.categoryScopeKey(it.name) }
                ?: PassbookMonthlyBudgetEntity.SCOPE_OVERALL
        val yearMonth =
            if (monthSpecific) {
                _uiState.value.selectedYearMonth
                    ?.toString()
                    .orEmpty()
            } else {
                PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH
            }
        budgetStore.clearBudget(scopeKey = scopeKey, yearMonth = yearMonth)
        val latest = budgetStore.budgets.value
        _uiState.update { current ->
            if (current.budgetConfigs == latest) current else current.copy(budgetConfigs = latest)
        }
    }

    fun dismissBudgetAlert(
        scopeKey: String,
        yearMonth: String,
        level: BudgetAlertLevel,
    ) {
        budgetStore.dismissAlert(scopeKey = scopeKey, yearMonth = yearMonth, level = level)
        val latest = budgetStore.budgets.value
        _uiState.update { current ->
            if (current.budgetConfigs == latest) current else current.copy(budgetConfigs = latest)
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

    fun selectMonth(monthLabel: String) {
        val target = SmsDateFormatter.parseMonthYearOrNull(monthLabel) ?: return
        selectYearMonth(target)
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
        if (txn != null && repo != null && _uiState.value.loadedSelectedSourceSms == null) {
            sourceSmsLookupJob =
                viewModelScope.launch {
                    val loaded =
                        withContext(ioDispatcher) {
                            repo.getSmsById(txn.sourceSmsId)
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
                _uiState.update { state ->
                    state.copy(
                        referenceTimeMillis = epochMillis,
                        summary = recomputed,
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
        _uiState.update { current ->
            current.copy(
                messages = if (repository == null || current.highlightedSmsId != null) messages else current.messages,
                summary = summary,
                referenceTimeMillis = referenceTimeMillis,
                userOverrides = overrides,
                isLoading = false,
                loadErrorMessage = null,
            )
        }
    }

    fun openExportCsvDialog() {
        if (_uiState.value.isFinanceLocked) return
        _uiState.update { it.copy(showExportCsvDialog = true, csvExportFeedbackMessage = null) }
    }

    fun dismissExportCsvDialog() {
        _uiState.update { it.copy(showExportCsvDialog = false) }
    }

    fun dismissCsvExportFeedback() {
        _uiState.update { it.copy(csvExportFeedbackMessage = null) }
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
            )
        }
        viewModelScope.launch {
            try {
                val exportedCount =
                    withContext(ioDispatcher) {
                        val output = openOutputStream() ?: throw IOException("Could not open CSV export file")
                        output.use { stream ->
                            PassbookCsvExporter.writeTransactionsToStream(
                                transactions = transactions,
                                outputStream = stream,
                                categoryOverrides = categoryOverrides,
                            )
                        }
                    }
                _uiState.update {
                    it.copy(
                        isExportingCsv = false,
                        csvExportFeedbackMessage =
                            "Exported $exportedCount settled transaction(s) to unencrypted CSV (${scope.label}).",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isExportingCsv = false,
                        csvExportFeedbackMessage = e.message ?: "CSV export failed",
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
        viewModelScope.launch(defaultDispatcher) {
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
            val nextSummary =
                computeOverriddenSummary(
                    repo = repo,
                    engine = engine,
                    ioDispatcher = ioDispatcher,
                    snapshot =
                        latestPersistedSnapshot?.takeIf {
                            it.transactions.isNotEmpty() || current.summary.allTransactions.isEmpty()
                        },
                    current = current,
                    nextOverrides = nextOverrides,
                    now = now,
                    monthLabelOverride = monthLabelOverrideFlow.value,
                )
            if (repo != null) {
                latestPersistedSnapshot =
                    PersistedLedgerSnapshot(
                        transactions = nextSummary.allTransactions,
                        accounts = nextSummary.accounts,
                        reminders = nextSummary.syncedReminders,
                        overrides = nextOverrides,
                    )
            }
            _uiState.update { state ->
                state.copy(
                    userOverrides = nextOverrides,
                    summary = nextSummary,
                )
            }

            if (repo != null) {
                withContext(ioDispatcher) {
                    repo.saveUserOverride(transactionId, newState, newMerchantName, now)
                    if (nextSummary.allTransactions.isNotEmpty()) {
                        repo.persistDerivedLedgerOnly(
                            summary = nextSummary,
                            nowMillis = now,
                            clearExistingDerived = true,
                        )
                    }
                }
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
): MonthlyPassbookSummary {
    if (repo == null) {
        return engine.processCorpus(
            messages = current.messages,
            userOverrides = nextOverrides,
            referenceTimeEpochMillis = now,
            monthLabelOverride = monthLabelOverride,
        )
    }
    val sourceTransactions =
        snapshot?.transactions?.takeIf { it.isNotEmpty() }
            ?: current.summary.allTransactions.takeIf { it.isNotEmpty() }
            ?: withContext(ioDispatcher) { repo.getTransactionsSnapshot() }
    val sourceAccounts =
        snapshot?.accounts?.takeIf { it.isNotEmpty() }
            ?: current.summary.accounts
    val sourceReminders =
        snapshot?.reminders?.takeIf { it.isNotEmpty() }
            ?: current.summary.syncedReminders
    return engine.buildSummaryFromPersistedRows(
        transactions = sourceTransactions,
        accounts = sourceAccounts,
        reminders = sourceReminders,
        userOverrides = nextOverrides,
        referenceTimeEpochMillis = now,
        monthLabelOverride = monthLabelOverride,
    )
}
