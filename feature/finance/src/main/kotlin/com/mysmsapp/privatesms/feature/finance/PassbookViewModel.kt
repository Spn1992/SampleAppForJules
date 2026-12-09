package com.mysmsapp.privatesms.feature.finance

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.UserTransactionOverride
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PassbookUiState(
    val messages: List<PassbookSmsRecord>,
    val summary: MonthlyPassbookSummary,
    val hideBalances: Boolean = false,
    val isFinanceLocked: Boolean = false,
    val selectedTransactionId: String? = null,
    val highlightedSmsId: String? = null,
    val referenceTimeMillis: Long = System.currentTimeMillis(),
    val userOverrides: Map<String, UserTransactionOverride> = emptyMap(),
) {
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
class PassbookViewModel @Inject constructor(
    private val repository: OfflinePassbookRepository,
    private val engine: PassbookLedgerEngine,
) : ViewModel() {

    private data class LedgerInputs(
        val messages: List<PassbookSmsRecord>,
        val overrides: Map<String, UserTransactionOverride>,
        val referenceTimeMillis: Long,
        val monthLabelOverride: String?,
    )

    private val referenceTimeFlow = MutableStateFlow(System.currentTimeMillis())
    private val monthLabelOverrideFlow = MutableStateFlow<String?>(null)

    private val _uiState: MutableStateFlow<PassbookUiState> = MutableStateFlow(
        PassbookUiState.empty(referenceTimeMillis = referenceTimeFlow.value),
    )
    val uiState: StateFlow<PassbookUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            combine(
                repository.observeAllMessages(),
                repository.observeUserOverrides(),
                referenceTimeFlow,
                monthLabelOverrideFlow,
            ) { messages, overrides, refTime, monthOverride ->
                LedgerInputs(messages, overrides, refTime, monthOverride)
            }.collect { inputs ->
                val summary = engine.processCorpus(
                    messages = inputs.messages,
                    userOverrides = inputs.overrides,
                    referenceTimeEpochMillis = inputs.referenceTimeMillis,
                    monthLabelOverride = inputs.monthLabelOverride,
                )
                _uiState.update { current ->
                    current.copy(
                        messages = inputs.messages,
                        summary = summary,
                        referenceTimeMillis = inputs.referenceTimeMillis,
                        userOverrides = inputs.overrides,
                    )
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
        referenceTimeFlow.value = epochMillis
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
        referenceTimeMillis: Long = referenceTimeFlow.value,
        monthLabelOverride: String? = monthLabelOverrideFlow.value,
    ) {
        referenceTimeFlow.value = referenceTimeMillis
        monthLabelOverrideFlow.value = monthLabelOverride
        val overrides = _uiState.value.userOverrides
        val summary = engine.processCorpus(
            messages = messages,
            userOverrides = overrides,
            referenceTimeEpochMillis = referenceTimeMillis,
            monthLabelOverride = monthLabelOverride,
        )
        repository.persistComputedLedger(messages, summary, referenceTimeMillis)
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

        viewModelScope.launch {
            repository.saveUserOverride(transactionId, newState, newMerchantName, now)
            repository.persistComputedLedger(_uiState.value.messages, nextSummary, now)
        }
    }
}
