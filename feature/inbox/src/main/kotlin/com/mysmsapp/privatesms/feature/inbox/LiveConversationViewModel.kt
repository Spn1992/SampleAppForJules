package com.mysmsapp.privatesms.feature.inbox

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import com.rupeevault.privatesms.core.common.SmsDateFormatter
import com.rupeevault.privatesms.core.database.OfflinePassbookRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Live SQLCipher-backed conversation ViewModel wired to [ScopedInboxRepository] and
 * [OfflinePassbookRepository]. Supports real-time TRAI `-P` phishing warnings,
 * scoped `Move to` rules, single-message moves, and the `Why is this here?` sheet.
 */
@HiltViewModel
class LiveConversationViewModel @Inject constructor(
    private val scopedInboxRepository: ScopedInboxRepository,
    private val offlinePassbookRepository: OfflinePassbookRepository,
) : ViewModel() {

    private var observeJob: Job? = null
    private var currentIncomingMessages: List<IncomingSms> = emptyList()
    private var boundSenderAddress: String? = null

    private val _uiState = MutableStateFlow(
        ConversationMoveUiState(
            threadHeader = TraiHeaderParser.parse(""),
            messages = emptyList(),
            selectedMessageId = null,
            activeSheetMode = ActiveSheetMode.NONE,
            selectedDestination = SmsCategory.PROMOTIONS,
            selectedScope = RuleScope.SIMILAR_MESSAGES,
        ),
    )
    val uiState: StateFlow<ConversationMoveUiState> = _uiState.asStateFlow()

    fun bindConversation(senderAddress: String) {
        val normalized = senderAddress.trim()
        if (boundSenderAddress == normalized && observeJob?.isActive == true) return
        boundSenderAddress = normalized
        observeJob?.cancel()

        _uiState.update { current ->
            current.copy(
                threadHeader = TraiHeaderParser.parse(normalized),
                activeSheetMode = ActiveSheetMode.NONE,
            )
        }

        observeJob = viewModelScope.launch {
            offlinePassbookRepository.observeMessagesBySender(normalized).collect { records ->
                val incoming = records.map { rec ->
                    IncomingSms(
                        messageId = rec.smsId,
                        sender = rec.senderAddress,
                        body = rec.body,
                        timestampEpochMs = rec.timestampEpochMillis,
                        formattedTime = SmsDateFormatter.formatDayMonth(rec.timestampEpochMillis),
                    )
                }
                currentIncomingMessages = incoming
                val evaluated = scopedInboxRepository.evaluateAndPersistBatch(incoming)
                val latestDateLabel = records.lastOrNull()?.let {
                    SmsDateFormatter.formatDayMonth(it.timestampEpochMillis)
                } ?: "Today"
                _uiState.update { current ->
                    val selected = evaluated.firstOrNull { it.sms.messageId == current.selectedMessageId }
                        ?: evaluated.lastOrNull()
                    current.copy(
                        threadHeader = TraiHeaderParser.parse(normalized),
                        dateLabel = latestDateLabel,
                        messages = evaluated,
                        selectedMessageId = selected?.sms?.messageId,
                        selectedDestination = selected?.decision?.category ?: current.selectedDestination,
                    )
                }
            }
        }
    }

    fun selectMessageForMove(messageId: String) {
        _uiState.update { current ->
            val targetItem = current.messages.firstOrNull { it.sms.messageId == messageId }
            val existingScope = targetItem?.decision?.whyIsThisHere?.appliedScopedRule?.scope
                ?: RuleScope.SIMILAR_MESSAGES
            current.copy(
                selectedMessageId = messageId,
                selectedDestination = targetItem?.decision?.category ?: SmsCategory.PROMOTIONS,
                selectedScope = existingScope,
                activeSheetMode = ActiveSheetMode.MOVE_AND_SET_RULE,
            )
        }
    }

    fun selectDestination(category: SmsCategory) {
        _uiState.update { it.copy(selectedDestination = category) }
    }

    fun selectScope(scope: RuleScope) {
        if (scope != RuleScope.SIMILAR_MESSAGES && scope != RuleScope.ALL_NON_OTP) return
        _uiState.update { it.copy(selectedScope = scope) }
    }

    fun openWhyIsThisHere() {
        _uiState.update { it.copy(activeSheetMode = ActiveSheetMode.WHY_IS_THIS_HERE) }
    }

    fun openEditRuleSheet() {
        _uiState.update { current ->
            val existingRule = current.selectedItem?.decision?.whyIsThisHere?.appliedScopedRule
            current.copy(
                selectedDestination = existingRule?.targetCategory
                    ?: current.selectedItem?.decision?.category
                    ?: SmsCategory.PROMOTIONS,
                selectedScope = existingRule?.scope ?: RuleScope.SIMILAR_MESSAGES,
                activeSheetMode = ActiveSheetMode.MOVE_AND_SET_RULE,
            )
        }
    }

    fun dismissSheet() {
        _uiState.update { it.copy(activeSheetMode = ActiveSheetMode.NONE) }
    }

    fun applyScopedMove(onRulesUpdated: () -> Unit = {}) {
        val current = _uiState.value
        val anchor = current.selectedItem ?: return
        val existingRuleId = anchor.decision.whyIsThisHere.appliedScopedRule?.ruleId
        viewModelScope.launch {
            scopedInboxRepository.applyMoveDecision(
                anchorSms = anchor.sms,
                targetCategory = current.selectedDestination,
                scope = current.selectedScope,
                customFolderName = if (current.selectedDestination == SmsCategory.CUSTOM_FOLDER) "Saved" else null,
                existingRuleIdToUpdate = existingRuleId,
            )
            val evaluated = scopedInboxRepository.evaluateAndPersistBatch(currentIncomingMessages)
            _uiState.update {
                it.copy(
                    messages = evaluated,
                    activeSheetMode = ActiveSheetMode.NONE,
                )
            }
            onRulesUpdated()
        }
    }

    fun applyJustThisMessageMove(onRulesUpdated: () -> Unit = {}) {
        val current = _uiState.value
        val anchor = current.selectedItem ?: return
        viewModelScope.launch {
            scopedInboxRepository.applyMoveDecision(
                anchorSms = anchor.sms,
                targetCategory = current.selectedDestination,
                scope = RuleScope.JUST_THIS_MESSAGE,
                customFolderName = if (current.selectedDestination == SmsCategory.CUSTOM_FOLDER) "Saved" else null,
            )
            val evaluated = scopedInboxRepository.evaluateAndPersistBatch(currentIncomingMessages)
            _uiState.update {
                it.copy(
                    messages = evaluated,
                    activeSheetMode = ActiveSheetMode.NONE,
                )
            }
            onRulesUpdated()
        }
    }

    fun removeRule(ruleId: String, onRulesUpdated: () -> Unit = {}) {
        viewModelScope.launch {
            scopedInboxRepository.deleteScopedRule(ruleId)
            val evaluated = scopedInboxRepository.evaluateAndPersistBatch(currentIncomingMessages)
            _uiState.update {
                it.copy(
                    messages = evaluated,
                    activeSheetMode = ActiveSheetMode.WHY_IS_THIS_HERE,
                )
            }
            onRulesUpdated()
        }
    }
}
