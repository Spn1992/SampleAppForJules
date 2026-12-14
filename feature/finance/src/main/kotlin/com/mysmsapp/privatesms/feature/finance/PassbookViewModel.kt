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
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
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
    val selectedTransactionId: String? = null,
    val highlightedSmsId: String? = null,
    val referenceTimeMillis: Long = System.currentTimeMillis(),
    val userOverrides: Map<String, UserTransactionOverride> = emptyMap(),
    val loadedSelectedSourceSms: PassbookSmsRecord? = null,
) {
    val selectedTransaction: FinancialTransaction?
        get() = summary.allTransactions.firstOrNull { it.id == selectedTransactionId }

    val selectedSourceSms: PassbookSmsRecord?
        get() {
            val txn = selectedTransaction ?: return null
            return loadedSelectedSourceSms?.takeIf { it.smsId == txn.sourceSmsId }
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
class PassbookViewModel(
    initialMessages: List<PassbookSmsRecord> = emptyList(),
    initialReferenceTimeMillis: Long? = null,
    private val engine: PassbookLedgerEngine = PassbookLedgerEngine(),
    private val repository: OfflinePassbookRepository? = null,
    private val vaultAuthSessionManager: VaultAuthSessionManager = VaultAuthSessionManager(),
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    @Inject
    constructor(
        repository: OfflinePassbookRepository,
        engine: PassbookLedgerEngine,
        vaultAuthSessionManager: VaultAuthSessionManager,
    ) : this(
        initialMessages = emptyList(),
        initialReferenceTimeMillis = null,
        engine = engine,
        repository = repository,
        vaultAuthSessionManager = vaultAuthSessionManager,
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
                val initialLockEnabled = vaultAuthSessionManager.isFinanceLockEnabled.value
                val initialLocked = initialLockEnabled && !vaultAuthSessionManager.isFinanceUnlocked.value
                val effectiveRefTime =
                    initialReferenceTimeMillis
                        ?: initialMessages.maxOfOrNull { it.timestampEpochMillis }
                        ?: System.currentTimeMillis()
                if (initialMessages.isEmpty()) {
                    PassbookUiState.empty(
                        referenceTimeMillis = effectiveRefTime,
                        isFinanceLockEnabled = initialLockEnabled,
                        isFinanceLocked = initialLocked,
                    )
                } else {
                    PassbookUiState(
                        messages = initialMessages,
                        summary =
                            engine.processCorpus(
                                messages = initialMessages,
                                userOverrides = emptyMap(),
                                referenceTimeEpochMillis = effectiveRefTime,
                            ),
                        isFinanceLockEnabled = initialLockEnabled,
                        isFinanceLocked = initialLocked,
                        referenceTimeMillis = effectiveRefTime,
                    )
                }
            },
        )
    val uiState: StateFlow<PassbookUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            combine(
                vaultAuthSessionManager.isFinanceLockEnabled,
                vaultAuthSessionManager.isFinanceUnlocked,
            ) { lockEnabled, unlocked ->
                lockEnabled to (lockEnabled && !unlocked)
            }.collect { (lockEnabled, locked) ->
                _uiState.update { current ->
                    current.copy(
                        isFinanceLockEnabled = lockEnabled,
                        isFinanceLocked = locked,
                        selectedTransactionId = if (locked) null else current.selectedTransactionId,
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
                            current.copy(
                                summary = update.summary,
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

    fun enableFinanceLock() {
        vaultAuthSessionManager.setFinanceLockEnabled(true)
    }

    fun disableFinanceLockAfterAuth() {
        vaultAuthSessionManager.setFinanceLockEnabled(false)
    }

    fun lockFinanceIfEnabled() {
        vaultAuthSessionManager.lockFinanceSession()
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
                        if (current.selectedTransactionId == transactionId) {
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
                        if (current.highlightedSmsId == smsId) {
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
                    snapshot = latestPersistedSnapshot,
                    current = current,
                    nextOverrides = nextOverrides,
                    now = now,
                    monthLabelOverride = monthLabelOverrideFlow.value,
                )
            if (repo != null && nextSummary.allTransactions.isNotEmpty()) {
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
