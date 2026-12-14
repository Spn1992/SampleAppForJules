package com.mysmsapp.privatesms.feature.inbox

import android.net.Uri
import android.telephony.SubscriptionManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendPreset
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendTimeCalculator
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.core.telephony.OutboundDeliveryState
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.SubscriptionIdExtractor
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftBudgetEstimator
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftBudgetState
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorMapper
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsUiErrorState
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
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
 * [MmsTransportCoordinator], [MmsAttachmentUriLoader], [ActiveSimProvider],
 * [ScopedInboxRepository], and [OfflinePassbookRepository].
 *
 * Loads inbound + outbound SMS and MMS messages by `threadId` in chronological order, marks unread
 * inbound SMS and MMS rows as `READ = 1` on open, supports in-thread SMS/MMS replies with dual-SIM
 * selection and local attachments, and retries failed outbound messages and inbound MMS downloads.
 */
@HiltViewModel
@Suppress("LongParameterList")
class LiveConversationViewModel(
    private val scopedInboxRepository: ScopedInboxRepository,
    private val offlinePassbookRepository: OfflinePassbookRepository,
    private val telephonyThreadRepository: TelephonyThreadRepository,
    private val outboundSmsCustodyHandler: OutboundSmsCustodyHandler,
    private val activeSimProvider: ActiveSimProvider = EmptyActiveSimProvider,
    private val smsRoleController: SmsRoleController? = null,
    private val backgroundInboxSorter: BackgroundInboxSorter? = null,
    private val mmsTransportCoordinator: MmsTransportCoordinator? = null,
    private val mmsAttachmentUriLoader: MmsAttachmentUriLoader? = null,
    private val mmsCarrierConfigResolver: MmsCarrierConfigResolver? = null,
    private val mmsAttachmentPreparer: MmsAttachmentPreparer = MmsAttachmentPreparer(),
    private val scheduledSmsRadioDispatcher: ScheduledSmsRadioDispatcher? = null,
    private val exactAlarmCapability: ExactAlarmCapability? = null,
    private val contactsResolver: ContactsResolver = EmptyContactsResolver,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    @Inject
    @Suppress("LongParameterList")
    constructor(
        scopedInboxRepository: ScopedInboxRepository,
        offlinePassbookRepository: OfflinePassbookRepository,
        telephonyThreadRepository: TelephonyThreadRepository,
        outboundSmsCustodyHandler: OutboundSmsCustodyHandler,
        activeSimProvider: ActiveSimProvider,
        smsRoleController: SmsRoleController,
        backgroundInboxSorter: BackgroundInboxSorter,
        mmsTransportCoordinator: MmsTransportCoordinator,
        mmsAttachmentUriLoader: MmsAttachmentUriLoader,
        mmsCarrierConfigResolver: MmsCarrierConfigResolver,
        mmsAttachmentPreparer: MmsAttachmentPreparer,
        scheduledSmsRadioDispatcher: ScheduledSmsRadioDispatcher,
        exactAlarmCapability: ExactAlarmCapability,
        contactsResolver: ContactsResolver,
    ) : this(
        scopedInboxRepository = scopedInboxRepository,
        offlinePassbookRepository = offlinePassbookRepository,
        telephonyThreadRepository = telephonyThreadRepository,
        outboundSmsCustodyHandler = outboundSmsCustodyHandler,
        activeSimProvider = activeSimProvider,
        smsRoleController = smsRoleController,
        backgroundInboxSorter = backgroundInboxSorter,
        mmsTransportCoordinator = mmsTransportCoordinator,
        mmsAttachmentUriLoader = mmsAttachmentUriLoader,
        mmsCarrierConfigResolver = mmsCarrierConfigResolver,
        mmsAttachmentPreparer = mmsAttachmentPreparer,
        scheduledSmsRadioDispatcher = scheduledSmsRadioDispatcher,
        exactAlarmCapability = exactAlarmCapability,
        contactsResolver = contactsResolver,
        ioDispatcher = Dispatchers.IO,
    )

    private var observeJob: Job? = null
    private var smsChangesJob: Job? = null
    private var mmsTransferJob: Job? = null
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

    @Suppress("CyclomaticComplexMethod", "LongMethod")
    fun bindConversation(senderAddress: String, threadId: Long = -1L) {
        val normalized = senderAddress.trim()
        if (boundSenderAddress == normalized && boundThreadId == threadId && observeJob?.isActive == true) {
            return
        }
        boundSenderAddress = normalized
        boundThreadId = threadId
        observeJob?.cancel()
        smsChangesJob?.cancel()
        mmsTransferJob?.cancel()

        val initialHeaderDisplay = normalized.ifBlank { "Unknown sender" }
        _uiState.update { current ->
            current.copy(
                threadHeader = TraiHeaderParser.parse(initialHeaderDisplay),
                contactDisplayName = null,
                contactPhotoUri = null,
                activeSheetMode = ActiveSheetMode.NONE,
            )
        }

        refreshSimAndRoleState()

        observeJob = viewModelScope.launch {
            if (normalized.isNotEmpty()) {
                launch {
                    resolveAndApplyContactHeader(normalized)
                }
            }
            val resolvedThreadId = if (threadId > 0L) {
                threadId
            } else {
                telephonyThreadRepository.resolveThreadId(normalized) ?: -1L
            }
            boundThreadId = resolvedThreadId

            // Load and display SMS + MMS messages first so conversation opens immediately
            val loadedFromTelephony = refreshThreadFromTelephony(
                senderAddress = normalized,
                threadId = resolvedThreadId,
            )

            // Mark unread inbound SMS + MMS rows as READ = 1 concurrently without stalling thread rendering
            launch(ioDispatcher) {
                telephonyThreadRepository.markThreadAsRead(
                    threadId = resolvedThreadId,
                    fallbackAddress = normalized,
                )
            }

            // Observe TelephonyProvider SMS + MMS updates so Sending -> Sent / Failed / Downloaded updates live
            smsChangesJob = viewModelScope.launch {
                telephonyThreadRepository.observeSmsChanges().collect {
                    refreshThreadFromTelephony(
                        senderAddress = boundSenderAddress.orEmpty(),
                        threadId = boundThreadId,
                    )
                }
            }

            mmsTransportCoordinator?.let { coordinator ->
                mmsTransferJob = viewModelScope.launch {
                    coordinator.transferStates.collect { states ->
                        applyLiveMmsTransferStates(states, normalized)
                    }
                }
            }

            // Fallback to SQLCipher passbook cache when TelephonyProvider has no rows (e.g. demo/offline preview)
            if (!loadedFromTelephony && normalized.isNotEmpty()) {
                observeFallbackPassbookMessages(normalized)
            }
        }
    }

    private suspend fun observeFallbackPassbookMessages(normalized: String) {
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
                    mmsMetaByMessageId = emptyMap(),
                    selectedMessageId = selected?.sms?.messageId,
                    selectedDestination = selected?.decision?.category ?: current.selectedDestination,
                )
            }
        }
    }

    private data class MmsTransferBatchUpdate(
        val sendingIds: Set<Long>,
        val sentIds: Set<Long>,
        val downloadingIds: Set<Long>,
        val failedErrorsByMmsId: Map<Long, MmsUiErrorState>,
        val shouldRefresh: Boolean,
    ) {
        val hasMetaUpdates: Boolean
            get() = sendingIds.isNotEmpty() || sentIds.isNotEmpty() ||
                downloadingIds.isNotEmpty() || failedErrorsByMmsId.isNotEmpty()
    }

    private fun collectMmsTransferUpdates(states: Map<String, MmsTransferState>): MmsTransferBatchUpdate {
        var shouldRefresh = false
        val sendingIds = HashSet<Long>()
        val sentIds = HashSet<Long>()
        val downloadingIds = HashSet<Long>()
        val failedErrorsByMmsId = HashMap<Long, MmsUiErrorState>()
        for (state in states.values) {
            when (state) {
                is MmsTransferState.Sending -> sendingIds += state.mmsId
                is MmsTransferState.Downloading -> downloadingIds += state.mmsId
                is MmsTransferState.Sent -> {
                    sentIds += state.mmsId
                    shouldRefresh = true
                }
                is MmsTransferState.Downloaded -> shouldRefresh = true
                is MmsTransferState.Failed -> state.mmsId?.let { failedErrorsByMmsId[it] = state.error }
            }
        }
        return MmsTransferBatchUpdate(
            sendingIds = sendingIds,
            sentIds = sentIds,
            downloadingIds = downloadingIds,
            failedErrorsByMmsId = failedErrorsByMmsId,
            shouldRefresh = shouldRefresh,
        )
    }

    private fun applyMmsTransferUpdateToState(
        current: ConversationMoveUiState,
        update: MmsTransferBatchUpdate,
    ): ConversationMoveUiState {
        val updatedMmsMeta = current.mmsMetaByMessageId.mapValues { (_, meta) ->
            val failedError = update.failedErrorsByMmsId[meta.mmsId]
            when {
                meta.mmsId in update.downloadingIds -> meta.copy(
                    downloadState = MmsDownloadState.DOWNLOADING,
                    errorState = null,
                )
                failedError != null -> {
                    val nextState = if (meta.downloadState == MmsDownloadState.DOWNLOADING ||
                        meta.downloadState == MmsDownloadState.RETRYABLE_FAILURE
                    ) {
                        MmsDownloadState.RETRYABLE_FAILURE
                    } else {
                        meta.downloadState
                    }
                    meta.copy(downloadState = nextState, errorState = failedError)
                }
                else -> meta
            }
        }
        val updatedOutboundMeta = current.outboundMetaByMessageId.mapValues { (msgId, outMeta) ->
            val mmsId = msgId.removePrefix("mms:").toLongOrNull()
            when {
                mmsId == null -> outMeta
                mmsId in update.sendingIds -> outMeta.copy(status = OutboundMessageStatus.SENDING)
                mmsId in update.sentIds -> outMeta.copy(status = OutboundMessageStatus.SENT)
                mmsId in update.failedErrorsByMmsId -> outMeta.copy(status = OutboundMessageStatus.FAILED)
                else -> outMeta
            }
        }
        return current.copy(
            mmsMetaByMessageId = updatedMmsMeta,
            outboundMetaByMessageId = updatedOutboundMeta,
        )
    }

    private suspend fun applyLiveMmsTransferStates(
        states: Map<String, MmsTransferState>,
        senderAddress: String,
    ) {
        if (states.isEmpty()) return
        val update = collectMmsTransferUpdates(states)
        if (update.hasMetaUpdates) {
            _uiState.update { current -> applyMmsTransferUpdateToState(current, update) }
        }
        if (update.shouldRefresh && boundSenderAddress == senderAddress) {
            refreshThreadFromTelephony(senderAddress, boundThreadId)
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
        val resolvedContact = withContext(ioDispatcher) {
            contactsResolver.lookupByPhoneNumber(resolvedSender)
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
        val mmsMeta = buildMmsMetaMap(threadRecords)
        val latestDateLabel = threadRecords.lastOrNull()?.let {
            SmsDateFormatter.formatDayMonth(it.timestampEpochMs)
        } ?: "Today"

        _uiState.update { current ->
            val selected = evaluated.firstOrNull { it.sms.messageId == current.selectedMessageId }
                ?: evaluated.lastOrNull()
            current.copy(
                threadHeader = TraiHeaderParser.parse(resolvedSender),
                contactDisplayName = resolvedContact?.displayName,
                contactPhotoUri = resolvedContact?.photoThumbnailUri,
                dateLabel = latestDateLabel,
                messages = evaluated,
                outboundMetaByMessageId = outboundMeta,
                mmsMetaByMessageId = mmsMeta,
                selectedMessageId = selected?.sms?.messageId,
                selectedDestination = selected?.decision?.category ?: current.selectedDestination,
            )
        }
        return true
    }

    private suspend fun resolveAndApplyContactHeader(senderAddress: String) {
        val contact = withContext(ioDispatcher) {
            contactsResolver.lookupByPhoneNumber(senderAddress)
        } ?: return
        _uiState.update { current ->
            if (boundSenderAddress != senderAddress) {
                current
            } else {
                current.copy(
                    contactDisplayName = contact.displayName,
                    contactPhotoUri = contact.photoThumbnailUri,
                )
            }
        }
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

    private fun buildMmsMetaMap(records: List<ThreadSmsRecord>): Map<String, MmsMessageMeta> {
        val transferStates = mmsTransportCoordinator?.transferStates?.value?.values.orEmpty()
        val activeDownloadingIds = transferStates
            .filterIsInstance<MmsTransferState.Downloading>()
            .map { it.mmsId }
            .toSet()
        val failedErrorsByMmsId = transferStates
            .filterIsInstance<MmsTransferState.Failed>()
            .mapNotNull { state -> state.mmsId?.let { it to state.error } }
            .toMap()
        val result = LinkedHashMap<String, MmsMessageMeta>()
        for (rec in records) {
            if (!rec.isMms) continue
            val effectiveDownloadState = if (rec.providerId in activeDownloadingIds) {
                MmsDownloadState.DOWNLOADING
            } else {
                rec.mmsDownloadState
            }
            result[rec.stableMessageId] = MmsMessageMeta(
                mmsId = rec.providerId,
                parts = rec.mmsParts,
                downloadState = effectiveDownloadState,
                contentLocation = rec.mmsContentLocation,
                transactionId = rec.mmsTransactionId,
                messageSizeBytes = rec.mmsMessageSizeBytes,
                subscriptionId = rec.subId,
                errorState = failedErrorsByMmsId[rec.providerId],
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
        _uiState.update { current ->
            current.copy(
                replyDraft = next,
                mmsBudget = current.mmsBudget?.withTextBody(next),
                mmsStatusMessage = null,
                scheduleConfirmationMessage = null,
            )
        }
    }

    fun onOpenScheduleSheet(nowEpochMillis: Long = System.currentTimeMillis()) {
        val snapshot = _uiState.value
        if (!snapshot.canScheduleReply) return
        val canExact = exactAlarmCapability?.canScheduleExactAlarms() ?: true
        val defaultCustom = snapshot.customScheduledEpochMillis
            ?: ScheduleSendTimeCalculator.computePresetEpochMillis(
                preset = ScheduleSendPreset.CUSTOM,
                nowEpochMillis = nowEpochMillis,
            )
        _uiState.update {
            it.copy(
                showScheduleSheet = true,
                canScheduleExactAlarms = canExact,
                customScheduledEpochMillis = defaultCustom,
                scheduleValidationError = null,
                scheduleConfirmationMessage = null,
            )
        }
    }

    fun onDismissScheduleSheet() {
        _uiState.update {
            it.copy(
                showScheduleSheet = false,
                scheduleValidationError = null,
            )
        }
    }

    fun onSelectSchedulePreset(
        preset: ScheduleSendPreset,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        _uiState.update { current ->
            val customMillis = if (
                preset == ScheduleSendPreset.CUSTOM && current.customScheduledEpochMillis == null
            ) {
                ScheduleSendTimeCalculator.computePresetEpochMillis(
                    preset = ScheduleSendPreset.CUSTOM,
                    nowEpochMillis = nowEpochMillis,
                )
            } else {
                current.customScheduledEpochMillis
            }
            val targetMillis = ScheduleSendTimeCalculator.computePresetEpochMillis(
                preset = preset,
                nowEpochMillis = nowEpochMillis,
                customEpochMillis = customMillis,
            )
            val error = if (ScheduleSendTimeCalculator.isFutureTimestamp(targetMillis, nowEpochMillis)) {
                null
            } else {
                "Choose a future date and time"
            }
            current.copy(
                selectedSchedulePreset = preset,
                customScheduledEpochMillis = customMillis,
                scheduleValidationError = error,
            )
        }
    }

    fun onAdjustCustomSchedule(
        deltaDays: Long = 0L,
        deltaMinutes: Long = 0L,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        _uiState.update { current ->
            val baseMillis = current.customScheduledEpochMillis
                ?: ScheduleSendTimeCalculator.computePresetEpochMillis(
                    preset = ScheduleSendPreset.CUSTOM,
                    nowEpochMillis = nowEpochMillis,
                )
            val adjusted = ScheduleSendTimeCalculator.adjustCustomEpochMillis(
                baseEpochMillis = baseMillis,
                deltaDays = deltaDays,
                deltaMinutes = deltaMinutes,
            )
            val error = if (ScheduleSendTimeCalculator.isFutureTimestamp(adjusted, nowEpochMillis)) {
                null
            } else {
                "Choose a future date and time"
            }
            current.copy(
                selectedSchedulePreset = ScheduleSendPreset.CUSTOM,
                customScheduledEpochMillis = adjusted,
                scheduleValidationError = error,
            )
        }
    }

    @Suppress("LongMethod", "ComplexCondition")
    fun onConfirmScheduleReply(nowEpochMillis: Long = System.currentTimeMillis()) {
        val recipient = boundSenderAddress?.trim().orEmpty()
        val snapshot = _uiState.value
        val draft = snapshot.replyDraft.trim()
        if (recipient.isEmpty() || draft.isEmpty() || snapshot.isSendingReply || !snapshot.isSmsRoleHeld) {
            return
        }
        val dispatcher = scheduledSmsRadioDispatcher
        if (dispatcher == null) {
            _uiState.update {
                it.copy(
                    showScheduleSheet = false,
                    mmsStatusMessage = "Scheduler is unavailable in this configuration.",
                )
            }
            return
        }
        val targetEpochMillis = ScheduleSendTimeCalculator.computePresetEpochMillis(
            preset = snapshot.selectedSchedulePreset,
            nowEpochMillis = nowEpochMillis,
            customEpochMillis = snapshot.customScheduledEpochMillis,
        )
        if (!ScheduleSendTimeCalculator.isFutureTimestamp(targetEpochMillis, nowEpochMillis)) {
            _uiState.update {
                it.copy(scheduleValidationError = "Choose a future date and time")
            }
            return
        }
        val effectiveSubId = snapshot.selectedSubscriptionId
            .takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID && it >= 0 }
        val simLabel = snapshot.selectedSim?.chipLabel
        val conversationId = boundThreadId.coerceAtLeast(0L)

        _uiState.update {
            it.copy(
                isSendingReply = true,
                showScheduleSheet = false,
                scheduleValidationError = null,
            )
        }
        viewModelScope.launch {
            val outcome = runCatching {
                withContext(ioDispatcher) {
                    dispatcher.scheduleMessage(
                        conversationId = conversationId,
                        recipientAddress = recipient,
                        recipientDisplayName = recipient,
                        bodyText = draft,
                        subId = effectiveSubId,
                        simLabel = simLabel,
                        scheduledForEpochMillis = targetEpochMillis,
                        nowEpochMillis = nowEpochMillis,
                    )
                }
            }
            if (outcome.isSuccess) {
                val formatted = ScheduleSendTimeCalculator.formatDateTime(targetEpochMillis)
                _uiState.update {
                    it.copy(
                        isSendingReply = false,
                        replyDraft = "",
                        scheduleConfirmationMessage = "Scheduled SMS for $formatted.",
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        isSendingReply = false,
                        mmsStatusMessage = "Unable to schedule SMS. Please try again.",
                    )
                }
            }
        }
    }

    fun onDismissScheduleConfirmation() {
        _uiState.update { it.copy(scheduleConfirmationMessage = null) }
    }

    fun onAddAttachment(uri: Uri) {
        val loader = mmsAttachmentUriLoader
        viewModelScope.launch {
            val attachment = withContext(ioDispatcher) {
                loader?.inspectUri(uri) ?: DraftMmsAttachment(
                    uri = uri.toString(),
                    contentType = "image/jpeg",
                    displayName = uri.lastPathSegment?.substringAfterLast('/').orEmpty().ifBlank { "attachment" },
                )
            }
            var added = false
            _uiState.update { current ->
                if (current.pendingAttachments.any { it.uri == attachment.uri }) {
                    current
                } else {
                    added = true
                    current.copy(
                        pendingAttachments = current.pendingAttachments + attachment,
                        mmsStatusMessage = null,
                    )
                }
            }
            if (added) {
                recalculateMmsBudget()
            }
        }
    }

    fun onRemoveAttachment(uriString: String) {
        _uiState.update { current ->
            val remaining = current.pendingAttachments.filterNot { it.uri == uriString }
            current.copy(
                pendingAttachments = remaining,
                mmsBudget = if (remaining.isEmpty()) null else current.mmsBudget,
                mmsStatusMessage = null,
            )
        }
        if (_uiState.value.pendingAttachments.isNotEmpty()) {
            recalculateMmsBudget()
        }
    }

    fun onDismissMmsStatus() {
        _uiState.update { it.copy(mmsStatusMessage = null) }
    }

    fun onSelectSim(subscriptionId: Int) {
        _uiState.update { it.copy(selectedSubscriptionId = subscriptionId) }
        recalculateMmsBudget()
    }

    private fun recalculateMmsBudget() {
        val snapshot = _uiState.value
        val attachments = snapshot.pendingAttachments
        if (attachments.isEmpty()) {
            _uiState.update { it.copy(mmsBudget = null) }
            return
        }
        val draft = snapshot.replyDraft
        val subId = snapshot.selectedSubscriptionId
        viewModelScope.launch {
            val budget = withContext(ioDispatcher) {
                val resolver = mmsCarrierConfigResolver
                val loader = mmsAttachmentUriLoader
                if (resolver != null && loader != null) {
                    MmsDraftBudgetEstimator(
                        attachmentPreparer = mmsAttachmentPreparer,
                        carrierConfigResolver = resolver,
                        attachmentUriLoader = loader,
                    ).estimateBudget(
                        attachments = attachments,
                        textBody = draft,
                        subscriptionId = subId,
                    )
                } else {
                    val maxBytes = resolver?.let { r ->
                        val effectiveSubId = if (subId >= 0) subId else SubscriptionManager.DEFAULT_SUBSCRIPTION_ID
                        runCatching { r.resolveForSubscription(effectiveSubId).maxMessageSizeBytes }.getOrNull()
                    } ?: MmsCarrierConfig.DEFAULT_MAX_MESSAGE_SIZE_BYTES
                    MmsDraftBudgetState.fromFallbackSizes(
                        attachments = attachments,
                        textBody = draft,
                        maxMessageSizeBytes = maxBytes,
                    )
                }
            }
            _uiState.update { current ->
                if (current.pendingAttachments == attachments) {
                    current.copy(mmsBudget = budget.withTextBody(current.replyDraft))
                } else {
                    current
                }
            }
        }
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
        val attachments = snapshot.pendingAttachments
        if (recipient.isEmpty() ||
            (draft.isBlank() && attachments.isEmpty()) ||
            snapshot.isSendingReply ||
            !snapshot.isSmsRoleHeld
        ) {
            return
        }

        if (attachments.isNotEmpty()) {
            sendMmsReply(recipient = recipient, draft = draft, attachments = attachments, subId = snapshot.selectedSubscriptionId)
            return
        }

        _uiState.update { it.copy(isSendingReply = true, replyDraft = "", mmsStatusMessage = null) }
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

    private fun sendMmsReply(
        recipient: String,
        draft: String,
        attachments: List<DraftMmsAttachment>,
        subId: Int,
    ) {
        val roleHeld = smsRoleController?.isSmsRoleHeld() ?: true
        if (!roleHeld) {
            _uiState.update {
                it.copy(
                    isSmsRoleHeld = false,
                    mmsStatusMessage = MmsErrorMapper.defaultSmsRoleRequired().userMessage,
                )
            }
            return
        }
        val coordinator = mmsTransportCoordinator
        val loader = mmsAttachmentUriLoader
        if (coordinator == null || loader == null) {
            _uiState.update {
                it.copy(mmsStatusMessage = "MMS sending is not available on this screen.")
            }
            return
        }

        _uiState.update { it.copy(isSendingReply = true, mmsStatusMessage = null) }
        viewModelScope.launch {
            val result = withContext(ioDispatcher) {
                val inputs = attachments.mapNotNull { att ->
                    runCatching { Uri.parse(att.uri) }.getOrNull()?.let { loader.readAttachmentInput(it) }
                }
                if (inputs.isEmpty()) {
                    return@withContext null
                }
                val effectiveSubId = if (subId >= 0) subId else SubscriptionManager.DEFAULT_SUBSCRIPTION_ID
                coordinator.sendMultimediaMessage(
                    OutboundMmsRequest(
                        recipients = listOf(recipient),
                        textBody = draft.takeIf { it.isNotBlank() },
                        attachments = inputs,
                        subscriptionId = effectiveSubId,
                    ),
                )
            }

            when (result) {
                null -> {
                    _uiState.update {
                        it.copy(
                            isSendingReply = false,
                            mmsStatusMessage = "Could not read selected attachment. Please pick the file again.",
                        )
                    }
                }
                is MmsSubmissionResult.InFlight -> {
                    _uiState.update {
                        it.copy(
                            replyDraft = "",
                            pendingAttachments = emptyList(),
                            mmsBudget = null,
                            isSendingReply = false,
                            mmsStatusMessage = null,
                        )
                    }
                    val resolvedTid = if (boundThreadId > 0L) {
                        boundThreadId
                    } else {
                        telephonyThreadRepository.resolveThreadId(recipient) ?: -1L
                    }
                    boundThreadId = resolvedTid
                    refreshThreadFromTelephony(recipient, resolvedTid)
                    backgroundInboxSorter?.refreshInboxIfAuthorized()
                }
                is MmsSubmissionResult.Rejected -> {
                    _uiState.update {
                        it.copy(
                            isSendingReply = false,
                            mmsStatusMessage = result.error.userMessage,
                        )
                    }
                }
            }
        }
    }

    fun onRetryMmsDownload(mmsId: Long) {
        val roleHeld = smsRoleController?.isSmsRoleHeld() ?: true
        if (!roleHeld) {
            _uiState.update {
                it.copy(
                    isSmsRoleHeld = false,
                    mmsStatusMessage = MmsErrorMapper.defaultSmsRoleRequired().userMessage,
                )
            }
            return
        }
        val coordinator = mmsTransportCoordinator ?: return
        val messageKey = "mms:$mmsId"
        val meta = _uiState.value.mmsMetaByMessageId[messageKey] ?: return
        val contentLocation = meta.contentLocation?.takeIf { it.isNotBlank() } ?: return
        val transactionId = meta.transactionId.orEmpty()
        val effectiveSubId = when {
            meta.subscriptionId >= 0 -> meta.subscriptionId
            _uiState.value.selectedSubscriptionId >= 0 -> _uiState.value.selectedSubscriptionId
            else -> SubscriptionManager.DEFAULT_SUBSCRIPTION_ID
        }

        _uiState.update { current ->
            val updated = current.mmsMetaByMessageId.toMutableMap()
            updated[messageKey] = meta.copy(
                downloadState = MmsDownloadState.DOWNLOADING,
                errorState = null,
            )
            current.copy(mmsMetaByMessageId = updated, mmsStatusMessage = null)
        }

        viewModelScope.launch {
            val result = withContext(ioDispatcher) {
                coordinator.retryDownloadNotification(
                    notificationMmsId = mmsId,
                    contentLocation = contentLocation,
                    transactionId = transactionId,
                    subscriptionId = effectiveSubId,
                )
            }
            if (result is MmsSubmissionResult.Rejected) {
                _uiState.update { current ->
                    val updated = current.mmsMetaByMessageId.toMutableMap()
                    updated[messageKey] = meta.copy(
                        downloadState = MmsDownloadState.RETRYABLE_FAILURE,
                        errorState = result.error,
                    )
                    current.copy(
                        mmsMetaByMessageId = updated,
                        mmsStatusMessage = result.error.userMessage,
                    )
                }
            } else {
                backgroundInboxSorter?.refreshInboxIfAuthorized()
            }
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
