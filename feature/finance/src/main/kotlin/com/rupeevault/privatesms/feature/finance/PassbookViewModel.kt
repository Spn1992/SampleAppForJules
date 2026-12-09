package com.rupeevault.privatesms.feature.finance

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.intelligence.extractors.SmartReminderExtractor
import com.rupeevault.privatesms.core.database.OfflinePassbookRepository
import com.rupeevault.privatesms.core.model.FinancialTransaction
import com.rupeevault.privatesms.core.model.FinancialTransactionState
import com.rupeevault.privatesms.core.model.MonthlyPassbookSummary
import com.rupeevault.privatesms.core.model.ReminderConfirmationStatus
import com.rupeevault.privatesms.core.model.ReminderLifecycleState
import com.rupeevault.privatesms.core.model.SmartReminderItem
import com.rupeevault.privatesms.core.model.SmsMessageRecord
import com.rupeevault.privatesms.core.model.UserTransactionOverride
import com.rupeevault.privatesms.intelligence.extractors.PassbookLedgerEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PassbookUiState(
    val messages: List<SmsMessageRecord>,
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
            .filter { it.confirmationStatus != ReminderConfirmationStatus.DISMISSED && it.state != ReminderLifecycleState.DISMISSED }
            .sortedBy { it.dueAtEpochMillis }

    val selectedTransaction: FinancialTransaction?
        get() = summary.allTransactions.firstOrNull { it.id == selectedTransactionId }

    val selectedSourceSms: SmsMessageRecord?
        get() {
            val txn = selectedTransaction ?: return null
            return messages.firstOrNull { it.smsId == txn.sourceSmsId }
        }
}

@HiltViewModel
class PassbookViewModel(
    initialMessages: List<SmsMessageRecord> = emptyList(),
    initialReferenceTimeMillis: Long = initialMessages.maxOfOrNull { it.timestampEpochMillis }
        ?: System.currentTimeMillis(),
    private val monthLabelOverride: String? = null,
    private val engine: PassbookLedgerEngine = PassbookLedgerEngine(),
    private val reminderExtractor: SmartReminderExtractor = SmartReminderExtractor(),
    private val repository: OfflinePassbookRepository? = null,
) : ViewModel() {

    @Inject
    constructor(
        repository: OfflinePassbookRepository,
    ) : this(
        initialMessages = emptyList(),
        initialReferenceTimeMillis = System.currentTimeMillis(),
        monthLabelOverride = null,
        engine = PassbookLedgerEngine(),
        reminderExtractor = SmartReminderExtractor(),
        repository = repository,
    )

    private val _uiState: MutableStateFlow<PassbookUiState> = MutableStateFlow(
        PassbookUiState(
            messages = initialMessages,
            summary = engine.processCorpus(
                messages = initialMessages,
                userOverrides = emptyMap(),
                referenceTimeEpochMillis = initialReferenceTimeMillis,
                monthLabelOverride = monthLabelOverride,
            ),
            extractedReminders = reminderExtractor.extractAll(initialMessages),
            referenceTimeMillis = initialReferenceTimeMillis,
        ),
    )
    val uiState: StateFlow<PassbookUiState> = _uiState.asStateFlow()

    init {
        if (initialMessages.isNotEmpty()) {
            persistSnapshotAsync(_uiState.value)
        }
        repository?.let { repo ->
            viewModelScope.launch {
                combine(
                    repo.observeAllMessages(),
                    repo.observeUserOverrides(),
                ) { messages, overrides ->
                    messages to overrides
                }.collect { (messages, overrides) ->
                    val effectiveRefTime = messages.maxOfOrNull { it.timestampEpochMillis }
                        ?: System.currentTimeMillis()
                    val extracted = reminderExtractor.extractAll(messages)
                    val summary = engine.processCorpus(
                        messages = messages,
                        userOverrides = overrides,
                        referenceTimeEpochMillis = effectiveRefTime,
                        monthLabelOverride = monthLabelOverride,
                    )
                    _uiState.update { current ->
                        val mergedReminders = mergeExtractedReminders(current.extractedReminders, extracted)
                        current.copy(
                            messages = messages,
                            summary = summary,
                            extractedReminders = mergedReminders,
                            referenceTimeMillis = effectiveRefTime,
                            userOverrides = overrides,
                        )
                    }
                }
            }
        }
    }

    fun updateLiveMessages(
        messages: List<SmsMessageRecord>,
        referenceTimeMillis: Long = messages.maxOfOrNull { it.timestampEpochMillis }
            ?: System.currentTimeMillis(),
    ) {
        val extracted = reminderExtractor.extractAll(messages)
        _uiState.update { current ->
            val mergedReminders = mergeExtractedReminders(current.extractedReminders, extracted)
            val nextSummary = engine.processCorpus(
                messages = messages,
                userOverrides = current.userOverrides,
                referenceTimeEpochMillis = referenceTimeMillis,
                monthLabelOverride = monthLabelOverride,
            )
            current.copy(
                messages = messages,
                summary = nextSummary,
                extractedReminders = mergedReminders,
                referenceTimeMillis = referenceTimeMillis,
            )
        }
        persistSnapshotAsync(_uiState.value)
    }

    fun searchMessages(query: String): Flow<List<SmsMessageRecord>> {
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

    fun setReferenceTime(epochMillis: Long) {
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

    fun applyTransactionOverride(
        transactionId: String,
        newState: FinancialTransactionState,
        newMerchantName: String?,
    ) {
        val now = System.currentTimeMillis()
        val override = UserTransactionOverride(
            transactionId = transactionId,
            overriddenState = newState,
            overriddenMerchantName = newMerchantName?.trim()?.takeIf { it.isNotEmpty() },
            updatedAtEpochMillis = now,
        )
        _uiState.update { current ->
            val nextOverrides = current.userOverrides + (transactionId to override)
            val nextSummary = engine.processCorpus(
                messages = current.messages,
                userOverrides = nextOverrides,
                referenceTimeEpochMillis = current.referenceTimeMillis,
                monthLabelOverride = monthLabelOverride,
            )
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
                    summary = _uiState.value.summary,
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

    private fun persistSnapshotAsync(state: PassbookUiState) {
        repository?.let { repo ->
            viewModelScope.launch {
                repo.persistComputedLedger(
                    messages = state.messages,
                    summary = state.summary,
                    nowMillis = state.referenceTimeMillis,
                    extraReminders = state.extractedReminders,
                )
            }
        }
    }
}
