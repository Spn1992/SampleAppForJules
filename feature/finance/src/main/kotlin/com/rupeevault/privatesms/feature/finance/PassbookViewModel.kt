package com.rupeevault.privatesms.feature.finance

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.intelligence.extractors.PassbookIngestionPort
import com.rupeevault.privatesms.core.database.OfflinePassbookRepository
import com.rupeevault.privatesms.core.model.FinancialTransaction
import com.rupeevault.privatesms.core.model.FinancialTransactionState
import com.rupeevault.privatesms.core.model.MonthlyPassbookSummary
import com.rupeevault.privatesms.core.model.SmsMessageRecord
import com.rupeevault.privatesms.core.model.UserTransactionOverride
import com.rupeevault.privatesms.intelligence.extractors.PassbookLedgerEngine
import com.rupeevault.privatesms.intelligence.extractors.SamplePassbookCorpus
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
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

@HiltViewModel
class PassbookViewModel private constructor(
    initialMessages: List<SmsMessageRecord>,
    initialReferenceTimeMillis: Long,
    private val ingestionPort: PassbookIngestionPort,
    private val repository: OfflinePassbookRepository?,
    private val monthLabelOverride: String?,
    observeRepository: Boolean,
) : ViewModel() {

    @Inject
    constructor(
        repository: OfflinePassbookRepository,
        ingestionPort: PassbookIngestionPort,
    ) : this(
        initialMessages = emptyList(),
        initialReferenceTimeMillis = System.currentTimeMillis(),
        ingestionPort = ingestionPort,
        repository = repository,
        monthLabelOverride = null,
        observeRepository = true,
    )

    constructor(
        initialMessages: List<SmsMessageRecord> = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus(),
        initialReferenceTimeMillis: Long = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
        engine: PassbookLedgerEngine = PassbookLedgerEngine(),
        repository: OfflinePassbookRepository? = null,
    ) : this(
        initialMessages = initialMessages,
        initialReferenceTimeMillis = initialReferenceTimeMillis,
        ingestionPort = PassbookIngestionPort(ledgerEngine = engine),
        repository = repository,
        monthLabelOverride = "Nov 2026",
        observeRepository = false,
    )

    private val _uiState: MutableStateFlow<PassbookUiState> = MutableStateFlow(
        PassbookUiState(
            messages = initialMessages,
            summary = ingestionPort.processCorpus(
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
        if (observeRepository && repository != null) {
            viewModelScope.launch {
                combine(
                    repository.observeAllMessages(),
                    repository.observeUserOverrides(),
                ) { messages, overrides -> messages to overrides }
                    .collect { (messages, overrides) ->
                        _uiState.update { current ->
                            val refTime = messages.maxOfOrNull { it.timestampEpochMillis }
                                ?: current.referenceTimeMillis
                            current.copy(
                                messages = messages,
                                userOverrides = overrides,
                                referenceTimeMillis = refTime,
                                summary = ingestionPort.processCorpus(
                                    messages = messages,
                                    userOverrides = overrides,
                                    referenceTimeEpochMillis = refTime,
                                    monthLabelOverride = monthLabelOverride,
                                ),
                            )
                        }
                    }
            }
        } else {
            persistSnapshotAsync(_uiState.value)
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
            val recomputed = ingestionPort.processCorpus(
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
            val nextSummary = ingestionPort.processCorpus(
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
                repo.persistComputedLedger(_uiState.value.messages, _uiState.value.summary, now)
            }
        }
    }

    private fun persistSnapshotAsync(state: PassbookUiState) {
        repository?.let { repo ->
            viewModelScope.launch {
                repo.persistComputedLedger(state.messages, state.summary, state.referenceTimeMillis)
            }
        }
    }
}
