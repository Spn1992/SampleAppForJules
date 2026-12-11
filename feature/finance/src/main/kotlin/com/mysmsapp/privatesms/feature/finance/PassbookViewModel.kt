package com.mysmsapp.privatesms.feature.finance

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.ReminderConfirmationStatus
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import com.mysmsapp.privatesms.core.model.UserTransactionOverride
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import com.mysmsapp.privatesms.intelligence.extractors.SmartReminderExtractor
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
    val extractedReminders: List<SmartReminderItem> = emptyList(),
    val hideBalances: Boolean = false,
    val isFinanceLocked: Boolean = false,
    val selectedTransactionId: String? = null,
    val highlightedSmsId: String? = null,
    val referenceTimeMillis: Long = System.currentTimeMillis(),
    val userOverrides: Map<String, UserTransactionOverride> = emptyMap(),
) {
    val allReminders: List<SmartReminderItem>
        get() = (summary.syncedReminders + extractedReminders)
            .distinctBy { it.reminderId }
            .filter {
                it.confirmationStatus != ReminderConfirmationStatus.DISMISSED &&
                    it.state != ReminderLifecycleState.DISMISSED
            }
            .sortedBy { it.dueAtEpochMillis }

    val selectedTransaction: FinancialTransaction?
        get() = summary.allTransactions.firstOrNull { it.id == selectedTransactionId }

    val selectedSourceSms: PassbookSmsRecord?
        get() {
            val txn = selectedTransaction ?: return null
            return messages.firstOrNull { it.smsId == txn.sourceSmsId }
        }

    companion object {
        fun empty(referenceTimeMillis: Long = System.currentTimeMillis()): PassbookUiState =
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
                referenceTimeMillis = referenceTimeMillis,
            )
    }
}

@HiltViewModel
class PassbookViewModel(
    initialMessages: List<PassbookSmsRecord> = emptyList(),
    initialReferenceTimeMillis: Long? = null,
    private val engine: PassbookLedgerEngine = PassbookLedgerEngine(),
    private val reminderExtractor: SmartReminderExtractor = SmartReminderExtractor(),
    private val repository: OfflinePassbookRepository? = null,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

    @Inject
    constructor(
        repository: OfflinePassbookRepository,
        engine: PassbookLedgerEngine,
    ) : this(
        initialMessages = emptyList(),
        initialReferenceTimeMillis = null,
        engine = engine,
        reminderExtractor = SmartReminderExtractor(),
        repository = repository,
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
            val effectiveRefTime = initialReferenceTimeMillis
                ?: initialMessages.maxOfOrNull { it.timestampEpochMillis }
                ?: System.currentTimeMillis()
            if (initialMessages.isEmpty()) {
                PassbookUiState.empty(referenceTimeMillis = effectiveRefTime)
            } else {
                PassbookUiState(
                    messages = initialMessages,
                    summary = engine.processCorpus(
                        messages = initialMessages,
                        userOverrides = emptyMap(),
                        referenceTimeEpochMillis = effectiveRefTime,
                    ),
                    extractedReminders = reminderExtractor.extractAll(initialMessages),
                    referenceTimeMillis = effectiveRefTime,
                )
            }
        },
    )
    val uiState: StateFlow<PassbookUiState> = _uiState.asStateFlow()

    init {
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
                    val summary = engine.processCorpus(
                        messages = inputs.messages,
                        userOverrides = inputs.overrides,
                        referenceTimeEpochMillis = effectiveRefTime,
                        monthLabelOverride = inputs.monthLabelOverride,
                    )
                    val extracted = reminderExtractor.extractAll(inputs.messages)
                    _uiState.update { current ->
                        current.copy(
                            messages = inputs.messages,
                            summary = summary,
                            extractedReminders = mergeExtractedReminders(current.extractedReminders, extracted),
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

    fun toggleFinanceLock() {
        _uiState.update { it.copy(isFinanceLocked = !it.isFinanceLocked) }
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

    fun updateLiveMessages(
        messages: List<PassbookSmsRecord>,
        referenceTimeMillis: Long = pinnedReferenceTimeFlow.value
            ?: messages.maxOfOrNull { it.timestampEpochMillis }
            ?: System.currentTimeMillis(),
    ) {
        val extracted = reminderExtractor.extractAll(messages)
        _uiState.update { current ->
            val mergedReminders = mergeExtractedReminders(current.extractedReminders, extracted)
            val nextSummary = engine.processCorpus(
                messages = messages,
                userOverrides = current.userOverrides,
                referenceTimeEpochMillis = referenceTimeMillis,
                monthLabelOverride = monthLabelOverrideFlow.value,
            )
            current.copy(
                messages = messages,
                summary = nextSummary,
                extractedReminders = mergedReminders,
                referenceTimeMillis = referenceTimeMillis,
            )
        }
        val snapshot = _uiState.value
        repository?.let { repo ->
            viewModelScope.launch {
                repo.persistComputedLedger(
                    messages = snapshot.messages,
                    summary = snapshot.summary,
                    nowMillis = snapshot.referenceTimeMillis,
                    extraReminders = snapshot.extractedReminders,
                )
            }
        }
    }

    fun confirmReminder(reminderId: String) {
        _uiState.update { current ->
            current.copy(
                extractedReminders = current.extractedReminders.map { item ->
                    if (item.reminderId == reminderId) {
                        item.copy(
                            confirmationStatus = ReminderConfirmationStatus.CONFIRMED,
                            state = ReminderLifecycleState.ACTIVE,
                        )
                    } else {
                        item
                    }
                },
            )
        }
        repository?.let { repo ->
            viewModelScope.launch {
                repo.updateReminderConfirmation(
                    reminderId = reminderId,
                    confirmationStatus = ReminderConfirmationStatus.CONFIRMED,
                    state = ReminderLifecycleState.ACTIVE,
                )
            }
        }
    }

    fun dismissReminder(reminderId: String) {
        _uiState.update { current ->
            current.copy(
                extractedReminders = current.extractedReminders.map { item ->
                    if (item.reminderId == reminderId) {
                        item.copy(
                            confirmationStatus = ReminderConfirmationStatus.DISMISSED,
                            state = ReminderLifecycleState.DISMISSED,
                        )
                    } else {
                        item
                    }
                },
            )
        }
        repository?.let { repo ->
            viewModelScope.launch {
                repo.updateReminderConfirmation(
                    reminderId = reminderId,
                    confirmationStatus = ReminderConfirmationStatus.DISMISSED,
                    state = ReminderLifecycleState.DISMISSED,
                )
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
        val extracted = reminderExtractor.extractAll(messages)
        val mergedReminders = mergeExtractedReminders(_uiState.value.extractedReminders, extracted)
        val summary = engine.processCorpus(
            messages = messages,
            userOverrides = overrides,
            referenceTimeEpochMillis = referenceTimeMillis,
            monthLabelOverride = monthLabelOverride,
        )
        repository?.persistComputedLedger(
            messages = messages,
            summary = summary,
            nowMillis = referenceTimeMillis,
            extraReminders = mergedReminders,
        )
        _uiState.update { current ->
            current.copy(
                messages = messages,
                summary = summary,
                extractedReminders = mergedReminders,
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
                repo.persistComputedLedger(
                    messages = _uiState.value.messages,
                    summary = nextSummary,
                    nowMillis = now,
                    extraReminders = _uiState.value.extractedReminders,
                )
            }
        }
    }

    private fun mergeExtractedReminders(
        existing: List<SmartReminderItem>,
        extracted: List<SmartReminderItem>,
    ): List<SmartReminderItem> {
        val preservedStatuses = existing.associateBy { it.reminderId }
        return extracted.map { item ->
            val prev = preservedStatuses[item.reminderId]
            if (prev != null && prev.confirmationStatus != ReminderConfirmationStatus.NEEDS_CONFIRMATION) {
                item.copy(
                    confirmationStatus = prev.confirmationStatus,
                    state = prev.state,
                )
            } else {
                item
            }
        }
    }

    companion object {
        private const val BACKGROUND_COMPUTE_THRESHOLD = 32
    }
}
