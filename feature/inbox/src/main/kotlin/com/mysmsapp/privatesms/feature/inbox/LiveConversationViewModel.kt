package com.mysmsapp.privatesms.feature.inbox

import android.net.Uri
import android.telephony.SubscriptionManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.OutboundDeliveryState
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.SubscriptionIdExtractor
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Live conversation ViewModel wired to [TelephonyThreadRepository], [OutboundSmsCustodyHandler],
 * [ActiveSimProvider], [ScopedInboxRepository], and [OfflinePassbookRepository].
 *
 * Loads inbound + outbound messages by `threadId` in chronological order, marks unread inbound
 * rows as `Telephony.Sms.READ = 1` on open, supports in-thread SMS replies with dual-SIM selection,
 * and retries failed outbound messages.
 */
@HiltViewModel
class LiveConversationViewModel(
    private val scopedInboxRepository: ScopedInboxRepository,
    private val offlinePassbookRepository: OfflinePassbookRepository,
    private val telephonyThreadRepository: TelephonyThreadRepository,
    private val outboundSmsCustodyHandler: OutboundSmsCustodyHandler,
    private val activeSimProvider: ActiveSimProvider = EmptyActiveSimProvider,
    private val smsRoleController: SmsRoleController? = null,
    private val backgroundInboxSorter: BackgroundInboxSorter? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    @Inject
    constructor(
        scopedInboxRepository: ScopedInboxRepository,
        offlinePassbookRepository: OfflinePassbookRepository,
        telephonyThreadRepository: TelephonyThreadRepository,
        outboundSmsCustodyHandler: OutboundSmsCustodyHandler,
        activeSimProvider: ActiveSimProvider,
        smsRoleController: SmsRoleController,
        backgroundInboxSorter: BackgroundInboxSorter,
    ) : this(
        scopedInboxRepository = scopedInboxRepository,
        offlinePassbookRepository = offlinePassbookRepository,
        telephonyThreadRepository = telephonyThreadRepository,
        outboundSmsCustodyHandler = outboundSmsCustodyHandler,
        activeSimProvider = activeSimProvider,
        smsRoleController = smsRoleController,
        backgroundInboxSorter = backgroundInboxSorter,
        ioDispatcher = Dispatchers.IO,
    )

    private var observeJob: Job? = null
    private var smsChangesJob: Job? = null
    private var currentIncomingMessages: List<IncomingSms> = emptyList()
    private var boundSenderAddress: String? = null
    private var boundThreadId: Long = -1L

    private val _uiState = MutableStateFlow(buildInitialUiState())
    val uiState: StateFlow<ConversationMoveUiState> = _uiState.asStateFlow()

    private fun buildInitialUiState(): ConversationMoveUiState {
        return ConversationMoveUiState(
            threadHeader = TraiHeaderParser.parse(""),
            messages = emptyList(),
            selectedMessageId = null,
            activeSheetMode = ActiveSheetMode.NONE,
            selectedDestination = SmsCategory.PROMOTIONS,
            selectedScope = RuleScope.SIMILAR_MESSAGES,
            availableSims = emptyList(),
            selectedSubscriptionId = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
            hasReadPhoneStatePermission = false,
            isSmsRoleHeld = true,
        )
    }

    fun bindConversation(senderAddress: String, threadId: Long = -1L) {
        val normalized = senderAddress.trim()
        if (boundSenderAddress == normalized && boundThreadId == threadId && observeJob?.isActive == true) {
            return
        }
        boundSenderAddress = normalized
        boundThreadId = threadId
        observeJob?.cancel()
        smsChangesJob?.cancel()

        val initialHeaderDisplay = normalized.ifBlank { "Unknown sender" }
        _uiState.update { current ->
            current.copy(
                threadHeader = TraiHeaderParser.parse(initialHeaderDisplay),
                activeSheetMode = ActiveSheetMode.NONE,
            )
        }

        refreshSimAndRoleState()

        observeJob = viewModelScope.launch {
            val resolvedThreadId = if (threadId > 0L) {
                threadId
            } else {
                telephonyThreadRepository.resolveThreadId(normalized) ?: -1L
            }
            boundThreadId = resolvedThreadId

            // Load and display messages first so conversation opens immediately
            val loadedFromTelephony = refreshThreadFromTelephony(
                senderAddress = normalized,
                threadId = resolvedThreadId,
            )

            // Mark unread inbound rows as READ = 1 concurrently without stalling thread rendering
            launch(ioDispatcher) {
                telephonyThreadRepository.markThreadAsRead(
                    threadId = resolvedThreadId,
                    fallbackAddress = normalized,
                )
            }

            // Observe TelephonyProvider updates so Sending -> Sent / Failed updates live
            smsChangesJob = viewModelScope.launch {
                telephonyThreadRepository.observeSmsChanges().collect {
                    refreshThreadFromTelephony(
                        senderAddress = boundSenderAddress.orEmpty(),
                        threadId = boundThreadId,
                    )
                }
            }

            // Fallback to SQLCipher passbook cache when TelephonyProvider has no rows (e.g. demo/offline preview)
            if (!loadedFromTelephony && normalized.isNotEmpty()) {
                offlinePassbookRepository.observeMessagesBySender(normalized).collect { records ->
                    if (records.isEmpty()) return@collect
                    val evaluated = withContext(ioDispatcher) {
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
                        scopedInboxRepository.evaluateAndPersistBatch(incoming)
                    }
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
                            outboundMetaByMessageId = emptyMap(),
                            selectedMessageId = selected?.sms?.messageId,
                            selectedDestination = selected?.decision?.category ?: current.selectedDestination,
                        )
                    }
                }
            }
        }
    }

    private suspend fun refreshThreadFromTelephony(
        senderAddress: String,
        threadId: Long,
    ): Boolean {
        val threadRecords = telephonyThreadRepository.loadMessagesForThread(
            threadId = threadId,
            fallbackAddress = senderAddress,
        )
        if (threadRecords.isEmpty()) return false

        val resolvedSender = senderAddress
            .takeIf { it.isNotBlank() && !it.equals("Unknown sender", ignoreCase = true) }
            ?: threadRecords.firstOrNull { it.address.isNotBlank() }?.address
            ?: senderAddress.ifBlank { "Unknown sender" }
        if (boundSenderAddress.isNullOrBlank() && resolvedSender.isNotBlank()) {
            boundSenderAddress = resolvedSender
        }

        val evaluated = withContext(ioDispatcher) {
            val incomingModels = threadRecords.map { rec ->
                IncomingSms(
                    messageId = rec.stableMessageId,
                    sender = rec.address.ifBlank { resolvedSender },
                    body = rec.body,
                    timestampEpochMs = rec.timestampEpochMs,
                    formattedTime = formatBubbleTime(rec.timestampEpochMs),
                )
            }
            currentIncomingMessages = incomingModels
            scopedInboxRepository.evaluateAndPersistBatch(incomingModels)
        }
        val outboundMeta = buildOutboundMetaMap(threadRecords)
        val latestDateLabel = threadRecords.lastOrNull()?.let {
            SmsDateFormatter.formatDayMonth(it.timestampEpochMs)
        } ?: "Today"

        _uiState.update { current ->
            val selected = evaluated.firstOrNull { it.sms.messageId == current.selectedMessageId }
                ?: evaluated.lastOrNull()
            current.copy(
                threadHeader = TraiHeaderParser.parse(resolvedSender),
                dateLabel = latestDateLabel,
                messages = evaluated,
                outboundMetaByMessageId = outboundMeta,
                selectedMessageId = selected?.sms?.messageId,
                selectedDestination = selected?.decision?.category ?: current.selectedDestination,
            )
        }
        return true
    }

    private fun buildOutboundMetaMap(records: List<ThreadSmsRecord>): Map<String, OutboundMessageMeta> {
        val result = LinkedHashMap<String, OutboundMessageMeta>()
        val activeSims = _uiState.value.availableSims
        for (rec in records) {
            val state = rec.outboundState ?: continue
            val uiStatus = when (state) {
                OutboundDeliveryState.SENDING -> OutboundMessageStatus.SENDING
                OutboundDeliveryState.SENT -> OutboundMessageStatus.SENT
                OutboundDeliveryState.FAILED -> OutboundMessageStatus.FAILED
            }
            val simLabel = activeSims.firstOrNull { it.subscriptionId == rec.subId }
                ?.let { "SIM ${it.slotNumber}" }
                ?: SubscriptionIdExtractor.formatSimBadgeLabel(rec.subId)
            result[rec.stableMessageId] = OutboundMessageMeta(
                providerUri = rec.providerUri.toString(),
                status = uiStatus,
                simLabel = simLabel,
                subscriptionId = rec.subId,
            )
        }
        return result
    }

    fun refreshSimAndRoleState() {
        viewModelScope.launch {
            val (hasPerm, sims, roleHeld) = withContext(ioDispatcher) {
                val perm = activeSimProvider.hasReadPhoneStatePermission()
                val activeSims = if (perm) activeSimProvider.getActiveSims() else emptyList()
                val held = smsRoleController?.isSmsRoleHeld() ?: true
                Triple(perm, activeSims, held)
            }
            _uiState.update { current ->
                val retainedSubId = if (sims.any { it.subscriptionId == current.selectedSubscriptionId }) {
                    current.selectedSubscriptionId
                } else {
                    sims.firstOrNull { it.isDefaultSms }?.subscriptionId
                        ?: sims.firstOrNull()?.subscriptionId
                        ?: SubscriptionManager.INVALID_SUBSCRIPTION_ID
                }
                current.copy(
                    hasReadPhoneStatePermission = hasPerm,
                    availableSims = sims,
                    selectedSubscriptionId = retainedSubId,
                    isSmsRoleHeld = roleHeld,
                )
            }
        }
    }

    fun onReplyDraftChanged(next: String) {
        _uiState.update { it.copy(replyDraft = next) }
    }

    fun onSelectSim(subscriptionId: Int) {
        _uiState.update { it.copy(selectedSubscriptionId = subscriptionId) }
    }

    fun onRequestSimPermissionRationale() {
        _uiState.update { it.copy(showSimPermissionRationale = true) }
    }

    fun dismissSimPermissionRationale() {
        _uiState.update { it.copy(showSimPermissionRationale = false) }
    }

    fun onSimPermissionResult(granted: Boolean) {
        _uiState.update { it.copy(showSimPermissionRationale = false) }
        if (granted) {
            refreshSimAndRoleState()
        } else {
            _uiState.update {
                it.copy(
                    hasReadPhoneStatePermission = false,
                    availableSims = emptyList(),
                    selectedSubscriptionId = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
                )
            }
        }
    }

    fun onSendReply() {
        val recipient = boundSenderAddress?.trim().orEmpty()
        val snapshot = _uiState.value
        val draft = snapshot.replyDraft
        if (recipient.isEmpty() || draft.isBlank() || snapshot.isSendingReply || !snapshot.isSmsRoleHeld) {
            return
        }

        _uiState.update { it.copy(isSendingReply = true, replyDraft = "") }
        viewModelScope.launch {
            withContext(ioDispatcher) {
                outboundSmsCustodyHandler.sendAndPersistSms(
                    recipients = listOf(recipient),
                    body = draft,
                    subId = snapshot.selectedSubscriptionId,
                )
            }
            val resolvedTid = if (boundThreadId > 0L) {
                boundThreadId
            } else {
                telephonyThreadRepository.resolveThreadId(recipient) ?: -1L
            }
            boundThreadId = resolvedTid
            refreshThreadFromTelephony(recipient, resolvedTid)
            _uiState.update { it.copy(isSendingReply = false) }
        }
    }

    fun onRetryFailedMessage(providerUriString: String) {
        val uri = runCatching { Uri.parse(providerUriString) }.getOrNull() ?: return
        val selectedSubId = _uiState.value.selectedSubscriptionId
        val recipient = boundSenderAddress?.trim().orEmpty()

        viewModelScope.launch {
            withContext(ioDispatcher) {
                outboundSmsCustodyHandler.retryFailedSms(
                    smsUri = uri,
                    subIdOverride = selectedSubId.takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID && it >= 0 },
                )
            }
            if (recipient.isNotEmpty()) {
                refreshThreadFromTelephony(recipient, boundThreadId)
            }
            backgroundInboxSorter?.refreshInboxIfAuthorized()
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

    fun openPhishingWhy() {
        _uiState.update { it.copy(activeSheetMode = ActiveSheetMode.PHISHING_WHY) }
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
            val evaluated = withContext(ioDispatcher) {
                scopedInboxRepository.applyMoveDecision(
                    anchorSms = anchor.sms,
                    targetCategory = current.selectedDestination,
                    scope = current.selectedScope,
                    customFolderName = if (current.selectedDestination == SmsCategory.CUSTOM_FOLDER) "Saved" else null,
                    existingRuleIdToUpdate = existingRuleId,
                )
                scopedInboxRepository.evaluateAndPersistBatch(currentIncomingMessages)
            }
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
            val evaluated = withContext(ioDispatcher) {
                scopedInboxRepository.applyMoveDecision(
                    anchorSms = anchor.sms,
                    targetCategory = current.selectedDestination,
                    scope = RuleScope.JUST_THIS_MESSAGE,
                    customFolderName = if (current.selectedDestination == SmsCategory.CUSTOM_FOLDER) "Saved" else null,
                )
                scopedInboxRepository.evaluateAndPersistBatch(currentIncomingMessages)
            }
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
            val evaluated = withContext(ioDispatcher) {
                scopedInboxRepository.deleteScopedRule(ruleId)
                scopedInboxRepository.evaluateAndPersistBatch(currentIncomingMessages)
            }
            _uiState.update {
                it.copy(
                    messages = evaluated,
                    activeSheetMode = ActiveSheetMode.WHY_IS_THIS_HERE,
                )
            }
            onRulesUpdated()
        }
    }

    companion object {
        private val BUBBLE_TIME_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("h:mm a", Locale.US)

        private fun formatBubbleTime(timestampEpochMs: Long): String {
            if (timestampEpochMs <= 0L) return ""
            return runCatching {
                Instant.ofEpochMilli(timestampEpochMs)
                    .atZone(ZoneId.systemDefault())
                    .format(BUBBLE_TIME_FORMATTER)
            }.getOrDefault("")
        }
    }
}
