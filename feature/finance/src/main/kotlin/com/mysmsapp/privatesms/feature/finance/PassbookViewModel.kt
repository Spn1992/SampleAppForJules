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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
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
}

@HiltViewModel
class PassbookViewModel(
    initialMessages: List<PassbookSmsRecord> = emptyList(),
    initialReferenceTimeMillis: Long = initialMessages.maxOfOrNull { it.timestampEpochMillis }
        ?: System.currentTimeMillis(),
    private val engine: PassbookLedgerEngine = PassbookLedgerEngine(),
    private val repository: OfflinePassbookRepository? = null,
) : ViewModel() {

    @Inject
    constructor(
        engine: PassbookLedgerEngine,
        repository: OfflinePassbookRepository,
    ) : this(
        initialMessages = emptyList(),
        initialReferenceTimeMillis = System.currentTimeMillis(),
        engine = engine,
        repository = repository,
    )

    companion object {
        fun createForTest(
            initialMessages: List<PassbookSmsRecord> = emptyList(),
            initialReferenceTimeMillis: Long = initialMessages.maxOfOrNull { it.timestampEpochMillis }
                ?: System.currentTimeMillis(),
            engine: PassbookLedgerEngine = PassbookLedgerEngine(),
            repository: OfflinePassbookRepository? = null,
        ): PassbookViewModel = PassbookViewModel(
            initialMessages = initialMessages,
            initialReferenceTimeMillis = initialReferenceTimeMillis,
            engine = engine,
            repository = repository,
        )
    }

    private val _uiState: MutableStateFlow<PassbookUiState> = MutableStateFlow(
        PassbookUiState(
            messages = initialMessages,
            summary = engine.processCorpus(
                messages = initialMessages,
                userOverrides = emptyMap(),
                referenceTimeEpochMillis = initialReferenceTimeMillis,
            ),
            referenceTimeMillis = initialReferenceTimeMillis,
        ),
    )
    val uiState: StateFlow<PassbookUiState> = _uiState.asStateFlow()

    init {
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
                    val summary = engine.processCorpus(
                        messages = messages,
                        userOverrides = overrides,
                        referenceTimeEpochMillis = effectiveRefTime,
                    )
                    _uiState.update { current ->
                        current.copy(
                            messages = messages,
                            summary = summary,
                            referenceTimeMillis = effectiveRefTime,
                            userOverrides = overrides,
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

    fun setReferenceTime(epochMillis: Long) {
        _uiState.update { current ->
            val recomputed = engine.processCorpus(
                messages = current.messages,
                userOverrides = current.userOverrides,
                referenceTimeEpochMillis = epochMillis,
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
}
