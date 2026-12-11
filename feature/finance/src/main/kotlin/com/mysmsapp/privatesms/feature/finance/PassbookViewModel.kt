package com.mysmsapp.privatesms.feature.finance

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.UserTransactionOverride
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
) {
    val selectedAccount: FinancialAccountRef?
        get() = summary.accounts.firstOrNull { it.accountId == selectedAccountId }

    val filteredSettledActivity: List<FinancialTransaction>
        get() = if (selectedAccountId == null) {
            summary.settledActivity
        } else {
            summary.settledActivity.filter { it.accountId == selectedAccountId }
        }

    val filteredMandateCaps: List<FinancialTransaction>
        get() = if (selectedAccountId == null) {
            summary.mandateRegistrations
        } else {
            summary.mandateRegistrations.filter { it.accountId == selectedAccountId }
        }

    val selectedTransaction: FinancialTransaction?
        get() = summary.allTransactions.firstOrNull { it.id == selectedTransactionId }

    val selectedSourceSms: PassbookSmsRecord?
        get() {
            val txn = selectedTransaction ?: return null
            return messages.firstOrNull { it.smsId == txn.sourceSmsId }
        }

    companion object {
        fun empty(
            referenceTimeMillis: Long = System.currentTimeMillis(),
            isFinanceLockEnabled: Boolean = false,
            isFinanceLocked: Boolean = false,
        ): PassbookUiState =
            PassbookUiState(
                messages = emptyList(),
                summary = MonthlyPassbookSummary(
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
    private val financeAuthSessionManager: FinanceAuthSessionManager = FinanceAuthSessionManager(),
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

    @Inject
    constructor(
        repository: OfflinePassbookRepository,
        engine: PassbookLedgerEngine,
        financeAuthSessionManager: FinanceAuthSessionManager,
    ) : this(
        initialMessages = emptyList(),
        initialReferenceTimeMillis = null,
        engine = engine,
        repository = repository,
        financeAuthSessionManager = financeAuthSessionManager,
        defaultDispatcher = Dispatchers.Default,
    )

    private data class LedgerInputs(
        val messages: List<PassbookSmsRecord>,
        val overrides: Map<String, UserTransactionOverride>,
        val pinnedReferenceTimeMillis: Long?,
        val monthLabelOverride: String?,
    )

    private val pinnedReferenceTimeFlow = MutableStateFlow(initialReferenceTimeMillis)
    private val monthLabelOverrideFlow = MutableStateFlow<String?>(null)

    private val _uiState: MutableStateFlow<PassbookUiState> = MutableStateFlow(
        run {
            val initialLockEnabled = financeAuthSessionManager.isFinanceLockEnabled.value
            val initialLocked = initialLockEnabled && !financeAuthSessionManager.isFinanceUnlocked.value
            val effectiveRefTime = initialReferenceTimeMillis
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
                    summary = engine.processCorpus(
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
                financeAuthSessionManager.isFinanceLockEnabled,
                financeAuthSessionManager.isFinanceUnlocked,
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
                combine(
                    repo.observeAllMessages(),
                    repo.observeUserOverrides(),
                    pinnedReferenceTimeFlow,
                    monthLabelOverrideFlow,
                ) { messages, overrides, pinnedRefTime, monthOverride ->
                    LedgerInputs(messages, overrides, pinnedRefTime, monthOverride)
                }.collectLatest { inputs ->
                    val effectiveRefTime = inputs.pinnedReferenceTimeMillis
                        ?: inputs.messages.maxOfOrNull { it.timestampEpochMillis }
                        ?: System.currentTimeMillis()
                    val summary = if (inputs.messages.size > BACKGROUND_COMPUTE_THRESHOLD) {
                        withContext(defaultDispatcher) {
                            engine.processCorpus(
                                messages = inputs.messages,
                                userOverrides = inputs.overrides,
                                referenceTimeEpochMillis = effectiveRefTime,
                                monthLabelOverride = inputs.monthLabelOverride,
                            )
                        }
                    } else {
                        engine.processCorpus(
                            messages = inputs.messages,
                            userOverrides = inputs.overrides,
                            referenceTimeEpochMillis = effectiveRefTime,
                            monthLabelOverride = inputs.monthLabelOverride,
                        )
                    }
                    _uiState.update { current ->
                        val stillValidAccountId = current.selectedAccountId?.takeIf { selectedId ->
                            summary.accounts.any { it.accountId == selectedId }
                        }
                        current.copy(
                            messages = inputs.messages,
                            summary = summary,
                            selectedAccountId = stillValidAccountId,
                            referenceTimeMillis = effectiveRefTime,
                            userOverrides = inputs.overrides,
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

    fun enableFinanceLock() {
        financeAuthSessionManager.setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
    }

    fun enableFinanceLockAfterAuth() {
        financeAuthSessionManager.setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
    }

    fun disableFinanceLockAfterAuth() {
        financeAuthSessionManager.setFinanceLockEnabled(enabled = false)
    }

    fun lockFinanceIfEnabled() {
        if (financeAuthSessionManager.isFinanceLockEnabled.value) {
            financeAuthSessionManager.lockSession()
        }
    }

    fun selectTransaction(transactionId: String?) {
        _uiState.update { it.copy(selectedTransactionId = transactionId) }
    }

    fun highlightSourceSms(smsId: String?) {
        _uiState.update { it.copy(highlightedSmsId = smsId, selectedTransactionId = null) }
    }

    fun setReferenceTime(epochMillis: Long, monthLabelOverride: String? = monthLabelOverrideFlow.value) {
        pinnedReferenceTimeFlow.value = epochMillis
        monthLabelOverrideFlow.value = monthLabelOverride
        _uiState.update { current ->
            val recomputed = engine.processCorpus(
                messages = current.messages,
                userOverrides = current.userOverrides,
                referenceTimeEpochMillis = epochMillis,
                monthLabelOverride = monthLabelOverride,
            )
            current.copy(
                referenceTimeMillis = epochMillis,
                summary = recomputed,
            )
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
        val summary = engine.processCorpus(
            messages = messages,
            userOverrides = overrides,
            referenceTimeEpochMillis = referenceTimeMillis,
            monthLabelOverride = monthLabelOverride,
        )
        repository?.persistComputedLedger(messages, summary, referenceTimeMillis)
        _uiState.update { current ->
            current.copy(
                messages = messages,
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
        val now = _uiState.value.referenceTimeMillis
        val override = UserTransactionOverride(
            transactionId = transactionId,
            overriddenState = newState,
            overriddenMerchantName = newMerchantName?.trim()?.takeIf { it.isNotEmpty() },
            updatedAtEpochMillis = now,
        )
        val nextOverrides = _uiState.value.userOverrides + (transactionId to override)
        val nextSummary = engine.processCorpus(
            messages = _uiState.value.messages,
            userOverrides = nextOverrides,
            referenceTimeEpochMillis = now,
            monthLabelOverride = monthLabelOverrideFlow.value,
        )
        _uiState.update { current ->
            current.copy(
                userOverrides = nextOverrides,
                summary = nextSummary,
            )
        }

        repository?.let { repo ->
            viewModelScope.launch {
                repo.saveUserOverride(transactionId, newState, newMerchantName, now)
                repo.persistComputedLedger(_uiState.value.messages, nextSummary, now)
            }
        }
    }

    companion object {
        private const val BACKGROUND_COMPUTE_THRESHOLD = 32
    }
}
