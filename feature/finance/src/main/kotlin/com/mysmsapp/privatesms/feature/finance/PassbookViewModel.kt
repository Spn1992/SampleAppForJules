package com.mysmsapp.privatesms.feature.finance

import androidx.lifecycle.ViewModel
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.UserTransactionOverride
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import com.mysmsapp.privatesms.intelligence.extractors.SamplePassbookCorpus
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PassbookUiState(
    val messages: List<PassbookSmsRecord>,
    val summary: MonthlyPassbookSummary,
    val hideBalances: Boolean = false,
    val isFinanceLocked: Boolean = false,
    val selectedTransactionId: String? = null,
    val highlightedSmsId: String? = null,
    val referenceTimeMillis: Long = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
    val userOverrides: Map<String, UserTransactionOverride> = emptyMap()
) {
    val selectedTransaction: FinancialTransaction?
        get() = summary.allTransactions.firstOrNull { it.id == selectedTransactionId }

    val selectedSourceSms: PassbookSmsRecord?
        get() {
            val txn = selectedTransaction ?: return null
            return messages.firstOrNull { it.smsId == txn.sourceSmsId }
        }
}

@HiltViewModel
class PassbookViewModel private constructor(
    initialMessages: List<PassbookSmsRecord>,
    initialReferenceTimeMillis: Long,
    private val engine: PassbookLedgerEngine,
    private val repository: OfflinePassbookRepository?,
) : ViewModel() {

    @Inject
    constructor(
        engine: PassbookLedgerEngine,
        repository: OfflinePassbookRepository,
    ) : this(
        initialMessages = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus(),
        initialReferenceTimeMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
        engine = engine,
        repository = repository,
    )

    companion object {
        fun createForTest(
            initialMessages: List<PassbookSmsRecord> = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus(),
            initialReferenceTimeMillis: Long = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
            engine: PassbookLedgerEngine = PassbookLedgerEngine(),
            repository: OfflinePassbookRepository? = null,
        ): PassbookViewModel = PassbookViewModel(
            initialMessages = initialMessages,
            initialReferenceTimeMillis = initialReferenceTimeMillis,
            engine = engine,
            repository = repository,
        )
    }

    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _uiState: MutableStateFlow<PassbookUiState> = MutableStateFlow(
        PassbookUiState(
            messages = initialMessages,
            summary = engine.processCorpus(
                messages = initialMessages,
                userOverrides = emptyMap(),
                referenceTimeEpochMillis = initialReferenceTimeMillis,
                monthLabelOverride = "Nov 2026"
            ),
            referenceTimeMillis = initialReferenceTimeMillis
        )
    )
    val uiState: StateFlow<PassbookUiState> = _uiState.asStateFlow()

    init {
        persistSnapshotAsync(_uiState.value)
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
                monthLabelOverride = "Nov 2026"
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
                monthLabelOverride = "Nov 2026"
            )
            current.copy(
                userOverrides = nextOverrides,
                summary = nextSummary
            )
        }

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
