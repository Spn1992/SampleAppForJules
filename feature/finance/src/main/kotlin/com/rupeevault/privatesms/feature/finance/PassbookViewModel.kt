package com.rupeevault.privatesms.feature.finance

import androidx.lifecycle.ViewModel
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    val userOverrides: Map<String, UserTransactionOverride> = emptyMap()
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

class PassbookViewModel(
    initialMessages: List<SmsMessageRecord> = emptyList(),
    initialReferenceTimeMillis: Long = System.currentTimeMillis(),
    private val monthLabelOverride: String? = null,
    private val engine: PassbookLedgerEngine = PassbookLedgerEngine(),
    private val reminderExtractor: SmartReminderExtractor = SmartReminderExtractor(),
    private val repository: OfflinePassbookRepository? = null
) : ViewModel() {

    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _uiState: MutableStateFlow<PassbookUiState> = MutableStateFlow(
        PassbookUiState(
            messages = initialMessages,
            summary = engine.processCorpus(
                messages = initialMessages,
                userOverrides = emptyMap(),
                referenceTimeEpochMillis = initialReferenceTimeMillis,
                monthLabelOverride = monthLabelOverride
            ),
            extractedReminders = reminderExtractor.extractAll(initialMessages),
            referenceTimeMillis = initialReferenceTimeMillis
        )
    )
    val uiState: StateFlow<PassbookUiState> = _uiState.asStateFlow()

    init {
        if (initialMessages.isNotEmpty()) {
            persistSnapshotAsync(_uiState.value)
        }
        repository?.let { repo ->
            bgScope.launch {
                val savedOverrides = repo.getUserOverridesSnapshot()
                if (savedOverrides.isNotEmpty()) {
                    _uiState.update { current ->
                        val mergedOverrides = savedOverrides + current.userOverrides
                        current.copy(
                            userOverrides = mergedOverrides,
                            summary = engine.processCorpus(
                                messages = current.messages,
                                userOverrides = mergedOverrides,
                                referenceTimeEpochMillis = current.referenceTimeMillis,
                                monthLabelOverride = monthLabelOverride
                            )
                        )
                    }
                }
            }
        }
    }

    fun updateLiveMessages(
        messages: List<SmsMessageRecord>,
        referenceTimeMillis: Long = System.currentTimeMillis()
    ) {
        val extracted = reminderExtractor.extractAll(messages)
        _uiState.update { current ->
            val preservedStatuses = current.extractedReminders.associateBy { it.reminderId }
            val mergedReminders = extracted.map { item ->
                val prev = preservedStatuses[item.reminderId]
                if (prev != null && prev.confirmationStatus != ReminderConfirmationStatus.NEEDS_CONFIRMATION) {
                    item.copy(
                        confirmationStatus = prev.confirmationStatus,
                        state = prev.state
                    )
                } else {
                    item
                }
            }
            val nextSummary = engine.processCorpus(
                messages = messages,
                userOverrides = current.userOverrides,
                referenceTimeEpochMillis = referenceTimeMillis,
                monthLabelOverride = monthLabelOverride
            )
            current.copy(
                messages = messages,
                summary = nextSummary,
                extractedReminders = mergedReminders,
                referenceTimeMillis = referenceTimeMillis
            )
        }
        persistSnapshotAsync(_uiState.value)
    }

    fun confirmReminder(reminderId: String) {
        _uiState.update { current ->
            current.copy(
                extractedReminders = current.extractedReminders.map { item ->
                    if (item.reminderId == reminderId) {
                        item.copy(
                            confirmationStatus = ReminderConfirmationStatus.CONFIRMED,
                            state = ReminderLifecycleState.ACTIVE
                        )
                    } else {
                        item
                    }
                }
            )
        }
        repository?.let { repo ->
            bgScope.launch {
                repo.updateReminderConfirmation(
                    reminderId = reminderId,
                    confirmationStatus = ReminderConfirmationStatus.CONFIRMED,
                    state = ReminderLifecycleState.ACTIVE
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
                            state = ReminderLifecycleState.DISMISSED
                        )
                    } else {
                        item
                    }
                }
            )
        }
        repository?.let { repo ->
            bgScope.launch {
                repo.updateReminderConfirmation(
                    reminderId = reminderId,
                    confirmationStatus = ReminderConfirmationStatus.DISMISSED,
                    state = ReminderLifecycleState.DISMISSED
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
                monthLabelOverride = monthLabelOverride
            )
            current.copy(
                referenceTimeMillis = epochMillis,
                summary = recomputed
            )
        }
    }

    fun applyTransactionOverride(
        transactionId: String,
        newState: FinancialTransactionState,
        newMerchantName: String?
    ) {
        val now = _uiState.value.referenceTimeMillis
        val override = UserTransactionOverride(
            transactionId = transactionId,
            overriddenState = newState,
            overriddenMerchantName = newMerchantName?.trim()?.takeIf { it.isNotEmpty() },
            updatedAtEpochMillis = now
        )
        _uiState.update { current ->
            val nextOverrides = current.userOverrides + (transactionId to override)
            val nextSummary = engine.processCorpus(
                messages = current.messages,
                userOverrides = nextOverrides,
                referenceTimeEpochMillis = current.referenceTimeMillis,
                monthLabelOverride = monthLabelOverride
            )
            current.copy(
                userOverrides = nextOverrides,
                summary = nextSummary
            )
        }

        repository?.let { repo ->
            bgScope.launch {
                repo.saveUserOverride(transactionId, newState, newMerchantName, now)
                repo.persistComputedLedger(
                    messages = _uiState.value.messages,
                    summary = _uiState.value.summary,
                    nowMillis = now,
                    extraReminders = _uiState.value.extractedReminders
                )
            }
        }
    }

    private fun persistSnapshotAsync(state: PassbookUiState) {
        repository?.let { repo ->
            bgScope.launch {
                repo.persistComputedLedger(
                    messages = state.messages,
                    summary = state.summary,
                    nowMillis = state.referenceTimeMillis,
                    extraReminders = state.extractedReminders
                )
            }
        }
    }
}
