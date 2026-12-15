package com.mysmsapp.privatesms.feature.blocking

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.database.BlockRuleType
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

sealed interface BlockingContentState {
    data object Loading : BlockingContentState

    data object Empty : BlockingContentState

    data class Populated(
        val rules: List<BlockRuleItem>,
    ) : BlockingContentState

    data class Error(
        val message: String,
    ) : BlockingContentState
}

data class Report1909Draft(
    val senderAddress: String,
    val messageExcerpt: String,
) {
    fun buildComplaintPayload(): String {
        val cleanExcerpt = messageExcerpt.trim().take(120)
        val cleanSender = senderAddress.trim()
        return buildString {
            append(cleanExcerpt.ifEmpty { "Unsolicited commercial communication" })
            if (cleanSender.isNotEmpty()) {
                append(", ")
                append(cleanSender)
            }
        }
    }
}

data class BlockingUiState(
    val contentState: BlockingContentState = BlockingContentState.Loading,
    val selectedFilter: BlockRuleType? = null,
    val showAddRuleOverlay: Boolean = false,
    val draftRuleType: BlockRuleType = BlockRuleType.SENDER,
    val draftPattern: String = "",
    val draftError: String? = null,
    val report1909Draft: Report1909Draft? = null,
    val isSubmittingReport: Boolean = false,
    val statusBannerMessage: String? = null,
)

@HiltViewModel
@Suppress("TooManyFunctions")
class BlockingViewModel(
    private val repository: BlockingRepository,
    private val report1909Dispatcher: Report1909Dispatcher,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    @Inject
    constructor(
        repository: BlockingRepository,
        report1909Dispatcher: Report1909Dispatcher,
    ) : this(
        repository = repository,
        report1909Dispatcher = report1909Dispatcher,
        ioDispatcher = Dispatchers.IO,
    )

    private val _uiState = MutableStateFlow(BlockingUiState())
    val uiState: StateFlow<BlockingUiState> = _uiState.asStateFlow()

    private var observeJob: Job? = null
    private var allRules: List<BlockRuleItem> = emptyList()

    init {
        startObservingRules()
    }

    fun applyInitialContext(
        sender: String?,
        reportBody: String?,
        openReport: Boolean,
    ) {
        val cleanSender = sender?.trim().orEmpty()
        val cleanBody = reportBody?.trim().orEmpty()
        if (openReport && (cleanSender.isNotEmpty() || cleanBody.isNotEmpty())) {
            _uiState.update {
                it.copy(
                    report1909Draft =
                        Report1909Draft(
                            senderAddress = cleanSender,
                            messageExcerpt = cleanBody,
                        ),
                )
            }
        } else if (cleanSender.isNotEmpty()) {
            val inferredType =
                if (cleanSender.contains("-") && cleanSender.any { it.isLetter() }) {
                    BlockRuleType.HEADER
                } else {
                    BlockRuleType.SENDER
                }
            _uiState.update {
                it.copy(
                    showAddRuleOverlay = true,
                    draftRuleType = inferredType,
                    draftPattern = cleanSender,
                    draftError = null,
                )
            }
        }
    }

    fun retryLoad() {
        _uiState.update { it.copy(contentState = BlockingContentState.Loading) }
        startObservingRules()
    }

    private fun startObservingRules() {
        observeJob?.cancel()
        observeJob =
            viewModelScope.launch {
                repository
                    .observeRules()
                    .catch {
                        _uiState.update { current ->
                            current.copy(
                                contentState =
                                    BlockingContentState.Error(
                                        "Could not load your local block rules. Tap Retry to try again.",
                                    ),
                            )
                        }
                    }.collect { rules ->
                        allRules = rules
                        publishFilteredRules()
                    }
            }
    }

    fun selectFilter(type: BlockRuleType?) {
        _uiState.update { it.copy(selectedFilter = type) }
        publishFilteredRules()
    }

    fun openAddRuleOverlay(
        initialType: BlockRuleType = BlockRuleType.SENDER,
        initialPattern: String = "",
    ) {
        _uiState.update {
            it.copy(
                showAddRuleOverlay = true,
                draftRuleType = initialType,
                draftPattern = initialPattern,
                draftError = null,
            )
        }
    }

    fun dismissAddRuleOverlay() {
        _uiState.update {
            it.copy(
                showAddRuleOverlay = false,
                draftError = null,
            )
        }
    }

    fun onDraftRuleTypeSelected(type: BlockRuleType) {
        _uiState.update { it.copy(draftRuleType = type, draftError = null) }
    }

    fun onDraftPatternChanged(pattern: String) {
        _uiState.update { it.copy(draftPattern = pattern, draftError = null) }
    }

    fun saveDraftRule() {
        val current = _uiState.value
        val trimmed = current.draftPattern.trim()
        if (trimmed.isEmpty()) {
            _uiState.update { it.copy(draftError = "Enter a value to block.") }
            return
        }
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    repository.addRule(type = current.draftRuleType, rawPattern = trimmed)
                }
            }.onSuccess {
                _uiState.update {
                    it.copy(
                        showAddRuleOverlay = false,
                        draftPattern = "",
                        draftError = null,
                        statusBannerMessage = "Rule saved on this device.",
                    )
                }
            }.onFailure {
                _uiState.update {
                    it.copy(draftError = "Could not save rule. Please try again.")
                }
            }
        }
    }

    fun removeRule(ruleId: String) {
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    repository.removeRule(ruleId)
                }
            }.onSuccess {
                _uiState.update { it.copy(statusBannerMessage = "Block rule removed.") }
            }.onFailure {
                _uiState.update {
                    it.copy(statusBannerMessage = "Could not remove rule. Please try again.")
                }
            }
        }
    }

    fun openReport1909Dialog(
        senderAddress: String = "",
        messageExcerpt: String = "",
    ) {
        _uiState.update {
            it.copy(
                report1909Draft =
                    Report1909Draft(
                        senderAddress = senderAddress,
                        messageExcerpt = messageExcerpt,
                    ),
            )
        }
    }

    fun updateReport1909Sender(senderAddress: String) {
        _uiState.update { current ->
            val draft = current.report1909Draft ?: return@update current
            current.copy(report1909Draft = draft.copy(senderAddress = senderAddress))
        }
    }

    fun updateReport1909Excerpt(excerpt: String) {
        _uiState.update { current ->
            val draft = current.report1909Draft ?: return@update current
            current.copy(report1909Draft = draft.copy(messageExcerpt = excerpt))
        }
    }

    fun dismissReport1909Dialog() {
        _uiState.update { it.copy(report1909Draft = null, isSubmittingReport = false) }
    }

    fun confirmSendReport1909() {
        val draft = _uiState.value.report1909Draft ?: return
        val payload = draft.buildComplaintPayload()
        _uiState.update { it.copy(isSubmittingReport = true) }
        viewModelScope.launch {
            val result =
                withContext(ioDispatcher) {
                    report1909Dispatcher.queueReportSms(payload)
                }
            when (result) {
                Report1909DispatchResult.Queued -> {
                    _uiState.update {
                        it.copy(
                            report1909Draft = null,
                            isSubmittingReport = false,
                            statusBannerMessage = "Spam report SMS queued to 1909.",
                        )
                    }
                }

                is Report1909DispatchResult.Failed -> {
                    _uiState.update {
                        it.copy(
                            isSubmittingReport = false,
                            statusBannerMessage = "Could not queue 1909 report: ${result.reason}",
                        )
                    }
                }
            }
        }
    }

    fun dismissStatusBanner() {
        _uiState.update { it.copy(statusBannerMessage = null) }
    }

    private fun publishFilteredRules() {
        val filter = _uiState.value.selectedFilter
        val filtered =
            if (filter == null) {
                allRules
            } else {
                allRules.filter { it.type == filter }
            }
        val nextContent =
            if (filtered.isEmpty()) {
                BlockingContentState.Empty
            } else {
                BlockingContentState.Populated(filtered)
            }
        _uiState.update { it.copy(contentState = nextContent) }
    }
}
