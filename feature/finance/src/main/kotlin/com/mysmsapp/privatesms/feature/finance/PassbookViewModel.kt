package com.mysmsapp.privatesms.feature.finance

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import com.mysmsapp.privatesms.core.model.UserTransactionOverride
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    val loadedSelectedSourceSms: PassbookSmsRecord? = null,
) {
    val selectedAccount: FinancialAccountRef? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        selectedAccountId?.let { targetId ->
            summary.accounts.firstOrNull { it.accountId == targetId }
        }
    }

    val filteredSettledActivity: List<FinancialTransaction> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (selectedAccountId == null) {
            summary.settledActivity
        } else {
            summary.settledActivity.filter { it.accountId == selectedAccountId }
        }
    }

    val filteredMandateCaps: List<FinancialTransaction> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (selectedAccountId == null) {
            summary.mandateRegistrations
        } else {
            summary.mandateRegistrations.filter { it.accountId == selectedAccountId }
        }
    }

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
            )
    }
}

@HiltViewModel
@Suppress("LongParameterList")
class PassbookViewModel(
    initialReferenceTimeMillis: Long? = null,
    private val engine: PassbookLedgerEngine = PassbookLedgerEngine(),
    private val repository: OfflinePassbookRepository? = null,
    private val financeAuthSessionManager: FinanceAuthSessionManager = FinanceAuthSessionManager(),
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    @Inject
    constructor(
        repository: OfflinePassbookRepository,
        engine: PassbookLedgerEngine,
        financeAuthSessionManager: FinanceAuthSessionManager,
    ) : this(
        initialReferenceTimeMillis = null,
        engine = engine,
        repository = repository,
        financeAuthSessionManager = financeAuthSessionManager,
        defaultDispatcher = Dispatchers.Default,
        ioDispatcher = Dispatchers.IO,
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
                PassbookUiState.empty(
                    referenceTimeMillis = effectiveRefTime,
                    isFinanceLockEnabled = initialLockEnabled,
                    isFinanceLocked = initialLocked,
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

        repository?.let { repo ->
            viewModelScope.launch {
                val persistedFlow =
                    combine(
                        repo.observeTransactions(),
                        repo.observeAccounts(),
                        repo.observeReminders(),
                        repo.observeUserOverrides(),
                    ) { transactions, accounts, reminders, overrides ->
                        PersistedLedgerSnapshot(
                            transactions = transactions,
                            accounts = accounts,
                            reminders = reminders,
                            overrides = overrides,
                        )
                    }
                val timeConfigFlow =
                    combine(
                        pinnedReferenceTimeFlow,
                        monthLabelOverrideFlow,
                    ) { pinnedRefTime, monthOverride ->
                        pinnedRefTime to monthOverride
                    }
                combine(persistedFlow, timeConfigFlow) { persisted, (pinnedRefTime, monthOverride) ->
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
                    ComputedLedgerUpdate(
                        summary = summary,
                        referenceTimeMillis = effectiveRefTime,
                        overrides = persisted.overrides,
                    )
                }.flowOn(defaultDispatcher)
                    .collectLatest { update ->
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
                            )
                        }
                    }
            }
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
        _uiState.update { current ->
            current.copy(
                highlightedSmsId = smsId,
                selectedTransactionId = null,
                messages = if (smsId == null && repository != null) emptyList() else current.messages,
            )
        }
        val repo = repository
        if (smsId != null && repo != null) {
            allMessagesLoadJob =
                viewModelScope.launch {
                    val snapshot =
                        withContext(ioDispatcher) {
                            repo.getAllMessagesSnapshot()
                        }
                    _uiState.update { current ->
                        if (!current.isFinanceLocked && current.highlightedSmsId == smsId) {
                            current.copy(messages = snapshot)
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
            )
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
