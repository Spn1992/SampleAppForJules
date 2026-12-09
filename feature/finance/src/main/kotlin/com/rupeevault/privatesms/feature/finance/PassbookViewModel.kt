package com.rupeevault.privatesms.feature.finance

import androidx.lifecycle.ViewModel
import com.rupeevault.privatesms.core.database.OfflinePassbookRepository
import com.rupeevault.privatesms.core.model.FinancialTransaction
import com.rupeevault.privatesms.core.model.FinancialTransactionState
import com.rupeevault.privatesms.core.model.MonthlyPassbookSummary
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
    val hideBalances: Boolean = false,
    val isFinanceLocked: Boolean = false,
    val selectedTransactionId: String? = null,
    val highlightedSmsId: String? = null,
    val referenceTimeMillis: Long = System.currentTimeMillis(),
    val userOverrides: Map<String, UserTransactionOverride> = emptyMap(),
) {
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
    private val repository: OfflinePassbookRepository? = null,
    private val onOverridePersisted: ((UserTransactionOverride) -> Unit)? = null,
) : ViewModel() {

    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _uiState: MutableStateFlow<PassbookUiState> = MutableStateFlow(
        PassbookUiState(
            messages = initialMessages,
            summary = engine.processCorpus(
                messages = initialMessages,
                userOverrides = emptyMap(),
                referenceTimeEpochMillis = initialReferenceTimeMillis,
                monthLabelOverride = monthLabelOverride,
            ),
            referenceTimeMillis = initialReferenceTimeMillis,
        ),
    )
    val uiState: StateFlow<PassbookUiState> = _uiState.asStateFlow()

    init {
        if (initialMessages.isNotEmpty()) {
            persistSnapshotAsync(_uiState.value)
        }
    }

    fun updateLiveCorpus(
        messages: List<SmsMessageRecord>,
        persistedOverrides: Map<String, UserTransactionOverride> = emptyMap(),
        referenceTimeMillis: Long = System.currentTimeMillis(),
    ) {
        _uiState.update { current ->
            val mergedOverrides = persistedOverrides + current.userOverrides
            val recomputed = engine.processCorpus(
                messages = messages,
                userOverrides = mergedOverrides,
                referenceTimeEpochMillis = referenceTimeMillis,
                monthLabelOverride = monthLabelOverride,
            )
            current.copy(
                messages = messages,
                summary = recomputed,
                referenceTimeMillis = referenceTimeMillis,
                userOverrides = mergedOverrides,
            )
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
        val now = _uiState.value.referenceTimeMillis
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

        onOverridePersisted?.invoke(override)

        repository?.let { repo ->
            bgScope.launch {
                repo.saveUserOverride(transactionId, newState, newMerchantName, now)
                repo.persistComputedLedger(_uiState.value.messages, _uiState.value.summary, now)
            }
        }
    }

    private fun persistSnapshotAsync(state: PassbookUiState) {
        repository?.let { repo ->
            bgScope.launch {
                repo.persistComputedLedger(state.messages, state.summary, state.referenceTimeMillis)
            }
        }
    }
}
