package com.rupeevault.privatesms.feature.finance

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rupeevault.privatesms.core.database.OfflinePassbookRepository
import com.rupeevault.privatesms.core.model.FinancialTransaction
import com.rupeevault.privatesms.core.model.FinancialTransactionState
import com.rupeevault.privatesms.core.model.MonthlyPassbookSummary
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
class PassbookViewModel(
    initialMessages: List<SmsMessageRecord> = emptyList(),
    initialReferenceTimeMillis: Long = initialMessages.maxOfOrNull { it.timestampEpochMillis }
        ?: System.currentTimeMillis(),
    private val monthLabelOverride: String? = null,
    private val engine: PassbookLedgerEngine = PassbookLedgerEngine(),
    private val repository: OfflinePassbookRepository? = null,
    private val onOverridePersisted: ((UserTransactionOverride) -> Unit)? = null,
) : ViewModel() {

    @Inject
    constructor(
        repository: OfflinePassbookRepository,
    ) : this(
        initialMessages = emptyList(),
        initialReferenceTimeMillis = System.currentTimeMillis(),
        engine = PassbookLedgerEngine(),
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
                        monthLabelOverride = monthLabelOverride,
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

    fun updateLiveCorpus(
        messages: List<SmsMessageRecord>,
        persistedOverrides: Map<String, UserTransactionOverride> = emptyMap(),
        referenceTimeMillis: Long = messages.maxOfOrNull { it.timestampEpochMillis }
            ?: System.currentTimeMillis(),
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

        onOverridePersisted?.invoke(override)

        repository?.let { repo ->
            viewModelScope.launch {
                repo.saveUserOverride(transactionId, newState, newMerchantName, now)
                repo.persistComputedLedger(_uiState.value.messages, _uiState.value.summary, now)
            }
        }
    }
}
