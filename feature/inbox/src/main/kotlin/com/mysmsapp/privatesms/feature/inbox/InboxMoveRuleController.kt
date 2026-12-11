package com.mysmsapp.privatesms.feature.inbox

import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * UDF state holder coordinating conversation messages, scoped Move rule creation/editing,
 * single-message moves, and the `Why is this here?` sheet.
 */
class InboxMoveRuleController(
    private val repository: ScopedInboxRepository,
    senderHeader: String,
    initialMessages: List<IncomingSms>,
    initialSelectedMessageId: String? = initialMessages.lastOrNull()?.messageId,
    initialSheetMode: ActiveSheetMode = ActiveSheetMode.MOVE_AND_SET_RULE,
) {
    private var rawMessages: List<IncomingSms> = initialMessages

    private val _uiState =
        MutableStateFlow(
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse(senderHeader),
                messages = emptyList(),
                selectedMessageId = initialSelectedMessageId,
                activeSheetMode = initialSheetMode,
                selectedDestination = SmsCategory.PROMOTIONS,
                selectedScope = RuleScope.SIMILAR_MESSAGES,
            ),
        )
    val uiState: StateFlow<ConversationMoveUiState> = _uiState.asStateFlow()

    suspend fun refresh() {
        val evaluated: List<EvaluatedSmsMessage> = repository.evaluateAndPersistBatch(rawMessages)
        _uiState.update { current ->
            val selected =
                evaluated.firstOrNull { it.sms.messageId == current.selectedMessageId }
                    ?: evaluated.lastOrNull()
            current.copy(
                messages = evaluated,
                selectedMessageId = selected?.sms?.messageId,
                selectedDestination = selected?.decision?.category ?: current.selectedDestination,
            )
        }
    }

    fun selectMessageForMove(messageId: String) {
        _uiState.update { current ->
            val targetItem = current.messages.firstOrNull { it.sms.messageId == messageId }
            val existingScope =
                targetItem
                    ?.decision
                    ?.whyIsThisHere
                    ?.appliedScopedRule
                    ?.scope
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
        require(scope == RuleScope.SIMILAR_MESSAGES || scope == RuleScope.ALL_NON_OTP) {
            "Selectable radio cards only allow SIMILAR_MESSAGES or ALL_NON_OTP."
        }
        _uiState.update { it.copy(selectedScope = scope) }
    }

    fun openWhyIsThisHere() {
        _uiState.update { it.copy(activeSheetMode = ActiveSheetMode.WHY_IS_THIS_HERE) }
    }

    fun openEditRuleSheet() {
        _uiState.update { current ->
            val existingRule =
                current.selectedItem
                    ?.decision
                    ?.whyIsThisHere
                    ?.appliedScopedRule
            current.copy(
                selectedDestination =
                    existingRule?.targetCategory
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

    suspend fun applyScopedMove() {
        val current = _uiState.value
        val anchor = current.selectedItem ?: return
        val existingRuleId =
            anchor.decision.whyIsThisHere.appliedScopedRule
                ?.ruleId
        repository.applyMoveDecision(
            anchorSms = anchor.sms,
            targetCategory = current.selectedDestination,
            scope = current.selectedScope,
            customFolderName = if (current.selectedDestination == SmsCategory.CUSTOM_FOLDER) "Saved" else null,
            existingRuleIdToUpdate = existingRuleId,
        )
        val evaluated = repository.evaluateAndPersistBatch(rawMessages)
        _uiState.update {
            it.copy(
                messages = evaluated,
                activeSheetMode = ActiveSheetMode.NONE,
            )
        }
    }

    suspend fun applyJustThisMessageMove() {
        val current = _uiState.value
        val anchor = current.selectedItem ?: return
        repository.applyMoveDecision(
            anchorSms = anchor.sms,
            targetCategory = current.selectedDestination,
            scope = RuleScope.JUST_THIS_MESSAGE,
            customFolderName = if (current.selectedDestination == SmsCategory.CUSTOM_FOLDER) "Saved" else null,
        )
        val evaluated = repository.evaluateAndPersistBatch(rawMessages)
        _uiState.update {
            it.copy(
                messages = evaluated,
                activeSheetMode = ActiveSheetMode.NONE,
            )
        }
    }

    suspend fun removeRule(ruleId: String) {
        repository.deleteScopedRule(ruleId)
        val evaluated = repository.evaluateAndPersistBatch(rawMessages)
        _uiState.update {
            it.copy(
                messages = evaluated,
                activeSheetMode = ActiveSheetMode.WHY_IS_THIS_HERE,
            )
        }
    }

    suspend fun receiveNewSms(sms: IncomingSms) {
        rawMessages = rawMessages + sms
        val evaluated = repository.evaluateAndPersistBatch(rawMessages)
        _uiState.update { it.copy(messages = evaluated) }
    }
}
