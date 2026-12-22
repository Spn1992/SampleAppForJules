package com.mysmsapp.privatesms.feature.scheduler

import android.content.Context
import android.content.Intent
import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.common.DefaultDispatcherProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageVaultMatcher
import com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.designsystem.component.NeedsAttentionMessageCardMapper
import com.mysmsapp.privatesms.core.designsystem.component.NeedsAttentionMessageCardUiModel
import com.mysmsapp.privatesms.core.designsystem.component.NeedsAttentionMessageInput
import com.mysmsapp.privatesms.core.designsystem.component.ScheduledMessagePartStatusInput
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.ContactDisplayNameCache
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.core.telephony.TelephonyTimeFormatters
import com.mysmsapp.privatesms.core.telephony.resolveDisplayNameCached
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.ReconcileReason
import com.mysmsapp.privatesms.core.telephony.schedule.ReminderRecurrenceCalculator
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.core.telephony.schedule.SmsSegmentSplitter
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
@Suppress("TooManyFunctions", "LongParameterList")
class SchedulerViewModel(
    private val ledgerDao: ScheduledMessageLedgerDao,
    private val coordinator: DirectBootScheduleCoordinator,
    private val radioDispatcher: ScheduledSmsRadioDispatcher,
    private val exactAlarmCapability: ExactAlarmCapability,
    private val appContext: Context,
    private val contactsResolver: ContactsResolver = EmptyContactsResolver,
    private val dispatcherProvider: DispatcherProvider = DefaultDispatcherProvider(),
    private val activeSimProvider: ActiveSimProvider = EmptyActiveSimProvider,
    private val vaultAuthSessionManager: VaultAuthSessionManager? = null,
    private val vaultTrashDao: VaultTrashDao? = null,
) : ViewModel() {
    @Inject
    constructor(
        ledgerDao: ScheduledMessageLedgerDao,
        coordinator: DirectBootScheduleCoordinator,
        radioDispatcher: ScheduledSmsRadioDispatcher,
        exactAlarmCapability: ExactAlarmCapability,
        @ApplicationContext appContext: Context,
        contactsResolver: ContactsResolver,
        dispatcherProvider: DispatcherProvider,
        activeSimProvider: ActiveSimProvider,
        vaultAuthSessionManager: VaultAuthSessionManager,
        vaultTrashDaoProvider: Provider<VaultTrashDao>,
    ) : this(
        ledgerDao = ledgerDao,
        coordinator = coordinator,
        radioDispatcher = radioDispatcher,
        exactAlarmCapability = exactAlarmCapability,
        appContext = appContext,
        contactsResolver = contactsResolver,
        dispatcherProvider = dispatcherProvider,
        activeSimProvider = activeSimProvider,
        vaultAuthSessionManager = vaultAuthSessionManager,
        vaultTrashDao = vaultTrashDaoProvider.get(),
    )

    private data class SchedulerErrorBannerState(
        val fallbackMessage: String,
        @StringRes val messageRes: Int? = null,
        val isStreamLoadError: Boolean = false,
    )

    private sealed interface ObservedMessagesState {
        data object Loading : ObservedMessagesState

        data class Loaded(
            val messages: List<ScheduledMessageWithParts>,
        ) : ObservedMessagesState

        data class Error(
            val previousMessages: List<ScheduledMessageWithParts>,
        ) : ObservedMessagesState
    }

    private data class SchedulerStatusBannerState(
        val fallbackMessage: String,
        val statusDisplay: SchedulerStatusMessage? = null,
    )

    private data class SchedulerActionOverlayState(
        val statusMessage: SchedulerStatusBannerState? = null,
        val errorMessage: SchedulerErrorBannerState? = null,
        val retryingScheduleUuids: Set<String> = emptySet(),
    )

    private val transientStatusMessage = MutableStateFlow<SchedulerStatusBannerState?>(null)
    private val errorMessageState = MutableStateFlow<SchedulerErrorBannerState?>(null)
    private val retryingScheduleUuids = MutableStateFlow<Set<String>>(emptySet())
    private val streamRetryTrigger = MutableStateFlow(0)
    private val simRefreshTrigger = MutableStateFlow(0)
    private val contactsRefreshTrigger = MutableStateFlow(0)

    @Volatile
    private var lastObservedContactsPermission: Boolean? = null

    @Volatile
    private var lastLoadedMessages: List<ScheduledMessageWithParts> = emptyList()

    @Volatile
    private var streamLoadFailed: Boolean = false
    private var lastFailedAction: (() -> Unit)? = null
    private val contactDisplayNameCache = ContactDisplayNameCache()

    private val observedMessages: Flow<ObservedMessagesState> =
        streamRetryTrigger.flatMapLatest {
            ledgerDao
                .observeAllWithParts()
                .distinctUntilChanged()
                .map<List<ScheduledMessageWithParts>, ObservedMessagesState> { messages ->
                    lastLoadedMessages = messages
                    streamLoadFailed = false
                    if (errorMessageState.value?.isStreamLoadError == true) {
                        errorMessageState.value = null
                    }
                    ObservedMessagesState.Loaded(messages)
                }.onStart {
                    emit(ObservedMessagesState.Loading)
                }.catch { error ->
                    if (error is CancellationException) throw error
                    streamLoadFailed = true
                    lastFailedAction = { retryMessageStream() }
                    errorMessageState.value =
                        SchedulerErrorBannerState(
                            fallbackMessage = appContext.getString(R.string.scheduler_error_load),
                            messageRes = R.string.scheduler_error_load,
                            isStreamLoadError = true,
                        )
                    emit(ObservedMessagesState.Error(previousMessages = lastLoadedMessages))
                }
        }

    private val activeSimsFlow: Flow<List<ActiveSimSlot>> =
        combine(simRefreshTrigger, streamRetryTrigger) { simTick, retryTick -> simTick to retryTick }
            .map {
                runCatching { activeSimProvider.getActiveSims() }.getOrDefault(emptyList())
            }.distinctUntilChanged()
            .flowOn(dispatcherProvider.io)

    private val isVaultLockedFlow: Flow<Boolean> =
        vaultAuthSessionManager
            ?.isUnlocked
            ?.map { unlocked -> !unlocked }
            ?.distinctUntilChanged()
            ?: flowOf(true)

    private val vaultedThreadsFlow: Flow<List<VaultedThreadEntity>?> =
        ledgerDao
            .observeAllVaultedThreads()
            .map<List<VaultedThreadEntity>, List<VaultedThreadEntity>?> { fromLedger ->
                vaultTrashDao?.let { dao ->
                    runCatching { dao.getAllVaultedThreads() }.getOrDefault(fromLedger)
                } ?: fromLedger
            }.distinctUntilChanged()
            .catch { throwable ->
                if (throwable is CancellationException) throw throwable
                emit(null)
            }

    private val baseUiStateFlow: Flow<SchedulerUiState> =
        combine(
            observedMessages,
            coordinator.canScheduleExactAlarms,
            contactsRefreshTrigger,
            isVaultLockedFlow,
            vaultedThreadsFlow,
        ) { streamState, canExact, _, isVaultLocked, vaultedThreads ->
            lastObservedContactsPermission =
                runCatching { contactsResolver.hasReadContactsPermission() }.getOrDefault(false)
            val (rawMessages, isLoading, hasLoadError) =
                when (streamState) {
                    ObservedMessagesState.Loading -> Triple(lastLoadedMessages, true, false)
                    is ObservedMessagesState.Loaded -> Triple(streamState.messages, false, false)
                    is ObservedMessagesState.Error -> Triple(streamState.previousMessages, false, true)
                }
            val messages =
                when {
                    !isVaultLocked -> rawMessages
                    vaultedThreads == null -> emptyList()
                    rawMessages.isEmpty() -> rawMessages
                    else ->
                        ScheduledMessageVaultMatcher.filterNonVaulted(
                            messages = rawMessages,
                            vaultedThreads = vaultedThreads,
                        )
                }
            buildSchedulerUiState(
                allMessages = messages,
                canScheduleExactAlarms = canExact,
                armedDirectBootCount = 0,
                statusMessage = null,
                errorMessage = null,
                canRetryError = false,
                availableSims = emptyList(),
                contactsResolver = contactsResolver,
                contactDisplayNameCache = contactDisplayNameCache,
                resources = appContext.resources,
            ).copy(
                isLoading = isLoading,
                hasLoadError = hasLoadError,
            )
        }.distinctUntilChanged()
            .flowOn(dispatcherProvider.io)

    private val actionOverlayFlow: Flow<SchedulerActionOverlayState> =
        combine(
            transientStatusMessage,
            errorMessageState,
            retryingScheduleUuids,
        ) { statusMsg, errorMsg, retryingUuids ->
            SchedulerActionOverlayState(
                statusMessage = statusMsg,
                errorMessage = errorMsg,
                retryingScheduleUuids = retryingUuids,
            )
        }

    val uiState: StateFlow<SchedulerUiState> =
        combine(
            baseUiStateFlow,
            coordinator.armedDirectBootCount,
            activeSimsFlow,
            actionOverlayFlow,
        ) { baseState, armedCount, availableSims, overlay ->
            syncContactsPermissionIfChanged()
            baseState.copy(
                armedDirectBootCount = armedCount,
                availableSims = availableSims,
                statusMessage = overlay.statusMessage?.fallbackMessage,
                statusMessageDisplay = overlay.statusMessage?.statusDisplay,
                errorMessage = overlay.errorMessage?.fallbackMessage,
                errorMessageRes = overlay.errorMessage?.messageRes,
                canRetryError = (overlay.errorMessage != null && lastFailedAction != null) || baseState.hasLoadError,
                retryingScheduleUuids = overlay.retryingScheduleUuids,
            )
        }.distinctUntilChanged()
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000),
                initialValue =
                    SchedulerUiState(
                        isLoading = true,
                        canScheduleExactAlarms = coordinator.canScheduleExactAlarms.value,
                    ),
            )

    fun onForegroundResume() {
        contactDisplayNameCache.clear()
        simRefreshTrigger.value += 1
        contactsRefreshTrigger.value += 1
        runAction(
            errorMessageRes = R.string.scheduler_error_refresh,
            retry = { onForegroundResume() },
        ) {
            coordinator.reconcileAll(ReconcileReason.FOREGROUND_RESUME)
        }
    }

    fun onRetryFailedParts(scheduleUuid: String) {
        var added = false
        retryingScheduleUuids.update { current ->
            if (scheduleUuid in current) {
                current
            } else {
                added = true
                current + scheduleUuid
            }
        }
        if (!added) return
        runAction(
            errorMessageRes = R.string.scheduler_error_retry_parts,
            retry = { onRetryFailedParts(scheduleUuid) },
            onFinally = {
                retryingScheduleUuids.update { it - scheduleUuid }
            },
        ) {
            if (isVaultLocked() && isScheduleUuidVaulted(scheduleUuid)) return@runAction
            radioDispatcher.retryFailedParts(scheduleUuid)
            transientStatusMessage.value =
                SchedulerStatusBannerState(
                    fallbackMessage = appContext.getString(R.string.scheduler_status_retrying_failed_parts),
                    statusDisplay = SchedulerStatusMessage.RetryingFailedParts,
                )
        }
    }

    fun onCancelScheduledMessage(scheduleUuid: String) {
        runAction(
            errorMessageRes = R.string.scheduler_error_cancel,
            retry = { onCancelScheduledMessage(scheduleUuid) },
        ) {
            if (isVaultLocked() && isScheduleUuidVaulted(scheduleUuid)) return@runAction
            radioDispatcher.cancelScheduledMessage(scheduleUuid)
            transientStatusMessage.value =
                SchedulerStatusBannerState(
                    fallbackMessage = appContext.getString(R.string.scheduler_status_cancelled),
                    statusDisplay = SchedulerStatusMessage.Cancelled,
                )
        }
    }

    @Suppress("LongParameterList", "LongMethod")
    fun onEditScheduledMessage(
        scheduleUuid: String,
        scheduledForEpochMillis: Long,
        bodyText: String? = null,
        subId: Int? = null,
        updateSubId: Boolean = false,
        simLabel: String? = null,
        nowEpochMillis: Long = System.currentTimeMillis(),
        recurrenceRule: String? = null,
        updateRecurrenceRule: Boolean = false,
    ) {
        if (scheduledForEpochMillis <= nowEpochMillis) {
            transientStatusMessage.value =
                SchedulerStatusBannerState(
                    fallbackMessage = appContext.getString(R.string.scheduler_status_choose_future_time),
                    statusDisplay = SchedulerStatusMessage.ChooseFutureTime,
                )
            return
        }
        val retryAction = {
            onEditScheduledMessage(
                scheduleUuid = scheduleUuid,
                scheduledForEpochMillis = scheduledForEpochMillis,
                bodyText = bodyText,
                subId = subId,
                updateSubId = updateSubId,
                simLabel = simLabel,
                nowEpochMillis = System.currentTimeMillis(),
                recurrenceRule = recurrenceRule,
                updateRecurrenceRule = updateRecurrenceRule,
            )
        }
        viewModelScope.launch {
            val isVaulted =
                runCatching {
                    isVaultLocked() && isScheduleUuidVaulted(scheduleUuid)
                }.getOrElse { error ->
                    if (error is CancellationException) throw error
                    lastFailedAction = retryAction
                    errorMessageState.value =
                        SchedulerErrorBannerState(
                            fallbackMessage = appContext.getString(R.string.scheduler_error_update),
                            messageRes = R.string.scheduler_error_update,
                        )
                    return@launch
                }
            if (isVaulted) {
                return@launch
            }
            val result =
                runCatching {
                    radioDispatcher.updateScheduledMessage(
                        scheduleUuid = scheduleUuid,
                        scheduledForEpochMillis = scheduledForEpochMillis,
                        bodyText = bodyText,
                        subId = subId,
                        updateSubId = updateSubId,
                        simLabel = simLabel,
                        nowEpochMillis = nowEpochMillis,
                        recurrenceRule = recurrenceRule,
                        updateRecurrenceRule = updateRecurrenceRule,
                    )
                }
            result
                .onSuccess { updated ->
                    if (updated != null) {
                        onDismissError()
                        val formattedTime = TelephonyTimeFormatters.formatDateTime(scheduledForEpochMillis)
                        transientStatusMessage.value =
                            SchedulerStatusBannerState(
                                fallbackMessage =
                                    appContext.getString(R.string.scheduler_status_updated_format, formattedTime),
                                statusDisplay = SchedulerStatusMessage.UpdatedFor(formattedTime),
                            )
                    } else {
                        lastFailedAction = retryAction
                        errorMessageState.value =
                            SchedulerErrorBannerState(
                                fallbackMessage = appContext.getString(R.string.scheduler_error_update),
                                messageRes = R.string.scheduler_error_update,
                            )
                    }
                }.onFailure { error ->
                    if (error is CancellationException) throw error
                    lastFailedAction = retryAction
                    errorMessageState.value =
                        SchedulerErrorBannerState(
                            fallbackMessage = appContext.getString(R.string.scheduler_error_update),
                            messageRes = R.string.scheduler_error_update,
                        )
                }
        }
    }

    fun onUpdateScheduledMessage(
        scheduleUuid: String,
        bodyText: String,
        scheduledForEpochMillis: Long,
    ) {
        onEditScheduledMessage(
            scheduleUuid = scheduleUuid,
            scheduledForEpochMillis = scheduledForEpochMillis,
            bodyText = bodyText,
        )
    }

    fun onRetryLastError() {
        val action =
            lastFailedAction
                ?: if (streamLoadFailed) {
                    { retryMessageStream() }
                } else {
                    null
                }
                ?: return
        lastFailedAction = null
        errorMessageState.value = null
        action()
    }

    fun onDismissError() {
        if (!streamLoadFailed) {
            lastFailedAction = null
        }
        errorMessageState.value = null
    }

    private fun retryMessageStream() {
        streamLoadFailed = false
        errorMessageState.value = null
        streamRetryTrigger.value += 1
    }

    fun onExactAlarmSettingsLaunchFailed(message: String) {
        lastFailedAction = null
        errorMessageState.value =
            SchedulerErrorBannerState(
                fallbackMessage = message,
                messageRes = R.string.scheduler_error_exact_alarm_settings,
            )
    }

    fun onDismissStatusMessage() {
        transientStatusMessage.value = null
    }

    fun createRequestExactAlarmIntent(): Intent = exactAlarmCapability.createRequestExactAlarmIntent()

    private fun isVaultLocked(): Boolean = vaultAuthSessionManager?.isUnlocked?.value != true

    private suspend fun loadVaultedThreads(): List<VaultedThreadEntity> =
        vaultTrashDao?.getAllVaultedThreads() ?: ledgerDao.getAllVaultedThreadsForDispatch()

    private suspend fun isScheduleUuidVaulted(scheduleUuid: String): Boolean =
        withContext(dispatcherProvider.io) {
            val canonicalUuid =
                runCatching { UUID.fromString(scheduleUuid).toString().lowercase() }
                    .getOrElse { scheduleUuid }
            val bundle = ledgerDao.getWithParts(canonicalUuid) ?: return@withContext false
            val vaultedThreads = loadVaultedThreads()
            ScheduledMessageVaultMatcher.isVaulted(bundle.message, vaultedThreads)
        }

    private fun syncContactsPermissionIfChanged() {
        val hasPermission = runCatching { contactsResolver.hasReadContactsPermission() }.getOrDefault(false)
        val previous = lastObservedContactsPermission
        if (previous != null && previous != hasPermission) {
            lastObservedContactsPermission = hasPermission
            if (!hasPermission) {
                contactDisplayNameCache.clear()
            }
            contactsRefreshTrigger.value += 1
        }
    }

    private fun runAction(
        @StringRes errorMessageRes: Int,
        retry: () -> Unit,
        onFinally: () -> Unit = {},
        block: suspend () -> Unit,
    ) {
        val job =
            viewModelScope.launch {
                try {
                    runCatching { block() }
                        .onSuccess {
                            if (!streamLoadFailed) {
                                lastFailedAction = null
                            }
                            if (errorMessageState.value?.isStreamLoadError != true) {
                                errorMessageState.value = null
                            }
                        }.onFailure { error ->
                            if (error is CancellationException) throw error
                            lastFailedAction = retry
                            errorMessageState.value =
                                SchedulerErrorBannerState(
                                    fallbackMessage = appContext.getString(errorMessageRes),
                                    messageRes = errorMessageRes,
                                )
                        }
                } finally {
                    onFinally()
                }
            }
        if (job.isCancelled) {
            onFinally()
        }
    }
}

@Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod")
private fun buildSchedulerUiState(
    allMessages: List<ScheduledMessageWithParts>,
    canScheduleExactAlarms: Boolean,
    armedDirectBootCount: Int,
    statusMessage: String?,
    errorMessage: String?,
    canRetryError: Boolean,
    availableSims: List<ActiveSimSlot>,
    contactsResolver: ContactsResolver,
    contactDisplayNameCache: ContactDisplayNameCache,
    resources: Resources,
): SchedulerUiState {
    val needsAttention = mutableListOf<NeedsAttentionMessageCardUiModel>()
    val scheduled = mutableListOf<ScheduledQueueItemUiModel>()
    val sent = mutableListOf<ScheduledQueueItemUiModel>()
    val editableMeta = LinkedHashMap<String, EditableScheduledMessageMeta>()
    val editableDetails = LinkedHashMap<String, ScheduledMessageActionSheetTarget>()
    val emissionContactCache = HashMap<String, String?>()

    for (bundle in allMessages) {
        val state =
            runCatching { ScheduledMessageState.valueOf(bundle.message.state) }
                .getOrDefault(ScheduledMessageState.SCHEDULED)
        val orderedParts = bundle.orderedParts
        val totalParts = orderedParts.size.coerceAtLeast(1)
        val resolvedRecipients = bundle.message.resolvedRecipients()
        val groupRecipientCount = resolvedRecipients.size.coerceAtLeast(1)
        val attachmentCount = bundle.orderedAttachments.size.coerceAtLeast(bundle.message.attachmentCount)
        val recipientTitle =
            if (resolvedRecipients.size > 1) {
                resolvedRecipients
                    .joinToString(", ") { address ->
                        contactsResolver.resolveDisplayNameCached(
                            address = address,
                            displayNameCache = contactDisplayNameCache,
                            emissionCache = emissionContactCache,
                        ) ?: address
                    }.ifBlank { bundle.message.recipientDisplayName.ifBlank { bundle.message.recipientAddress } }
            } else {
                contactsResolver.resolveDisplayNameCached(
                    address = bundle.message.recipientAddress,
                    displayNameCache = contactDisplayNameCache,
                    emissionCache = emissionContactCache,
                ) ?: bundle.message.recipientDisplayName.ifBlank { bundle.message.recipientAddress }
            }
        val sentPartCount =
            orderedParts.count {
                it.state == ScheduledMessagePartState.SENT.name
            }
        val hasSentParts =
            orderedParts.any { part ->
                part.state == ScheduledMessagePartState.SENT.name ||
                    part.state == ScheduledMessagePartState.DISPATCHED_TO_RADIO.name
            }
        val normalizedRecurrenceRule =
            ReminderRecurrenceCalculator.normalizeSupportedRule(bundle.message.recurrenceRule)
        val recurrenceBadgeLabel = formatRecurrenceBadgeLabel(normalizedRecurrenceRule, resources)

        when (state) {
            ScheduledMessageState.NEEDS_ATTENTION,
            ScheduledMessageState.FAILED,
            -> {
                val formattedTime = TelephonyTimeFormatters.formatDateTime(bundle.message.scheduledForEpochMillis)
                needsAttention +=
                    NeedsAttentionMessageCardMapper.map(
                        input =
                            NeedsAttentionMessageInput(
                                scheduleUuid = bundle.message.scheduleUuid,
                                recipientDisplayName = recipientTitle,
                                recipientAddress = bundle.message.recipientAddress,
                                simLabel = bundle.message.simLabel,
                                scheduledForEpochMillis = bundle.message.scheduledForEpochMillis,
                                isUnicode = SmsSegmentSplitter.isUnicodeUcs2(bundle.message.bodyText),
                                parts =
                                    orderedParts.map { part ->
                                        ScheduledMessagePartStatusInput(
                                            partIndex = part.partIndex,
                                            stateName = part.state,
                                            completedAtEpochMillis = part.completedAtEpochMillis,
                                            failureReason = part.failureReason,
                                        )
                                    },
                            ),
                        formatDateTime = TelephonyTimeFormatters::formatDateTime,
                        formatTimeOnly = TelephonyTimeFormatters::formatTimeOnly,
                        fallbackOnBlankFailureReason = true,
                    )
                editableMeta[bundle.message.scheduleUuid] =
                    EditableScheduledMessageMeta(
                        scheduleUuid = bundle.message.scheduleUuid,
                        recipientTitle = recipientTitle,
                        bodyText = bundle.message.bodyText,
                        scheduledForEpochMillis = bundle.message.scheduledForEpochMillis,
                        subId = bundle.message.subId,
                        simLabel = bundle.message.simLabel,
                        partCount = totalParts,
                        hasSentParts = hasSentParts,
                        recurrenceRule = normalizedRecurrenceRule,
                    )
                editableDetails[bundle.message.scheduleUuid] =
                    ScheduledMessageActionSheetTarget(
                        scheduleUuid = bundle.message.scheduleUuid,
                        recipientTitle = recipientTitle,
                        scheduleSubtitle = formattedTime,
                        bodyText = bundle.message.bodyText,
                        scheduledForEpochMillis = bundle.message.scheduledForEpochMillis,
                        sentPartCount = sentPartCount,
                        subId = bundle.message.subId,
                        simLabel = bundle.message.simLabel,
                        recurrenceRule = normalizedRecurrenceRule,
                        isMms = bundle.message.isMms,
                        mmsSubject = bundle.message.mmsSubject,
                        attachmentCount = attachmentCount,
                        groupRecipientCount = groupRecipientCount,
                    )
            }

            ScheduledMessageState.SCHEDULED,
            ScheduledMessageState.SENDING,
            -> {
                val formattedTime = TelephonyTimeFormatters.formatDateTime(bundle.message.scheduledForEpochMillis)
                val bodyPreview = normalizeBodyPreview(bundle.message.bodyText)
                val timingDisplay =
                    if (state == ScheduledMessageState.SENDING) {
                        ScheduledTimingDisplay.Sending(formattedTime)
                    } else if (!canScheduleExactAlarms || !bundle.message.exactAlarmGranted) {
                        ScheduledTimingDisplay.ApproximateWindow(formattedTime)
                    } else {
                        ScheduledTimingDisplay.ExactTime(formattedTime)
                    }
                val timingLabel =
                    when (timingDisplay) {
                        is ScheduledTimingDisplay.Sending ->
                            resources.getString(R.string.scheduler_timing_sending_format, formattedTime)
                        is ScheduledTimingDisplay.ApproximateWindow ->
                            resources.getString(R.string.scheduler_timing_approximate_format, formattedTime)
                        is ScheduledTimingDisplay.ExactTime ->
                            resources.getString(R.string.scheduler_timing_exact_format, formattedTime)
                        is ScheduledTimingDisplay.Sent ->
                            resources.getQuantityString(
                                R.plurals.scheduler_sent_sms_parts,
                                timingDisplay.totalParts,
                                formattedTime,
                                timingDisplay.totalParts,
                            )
                        is ScheduledTimingDisplay.SentMms ->
                            resources.getString(R.string.scheduler_sent_mms_format, formattedTime)
                    }
                scheduled +=
                    ScheduledQueueItemUiModel(
                        scheduleUuid = bundle.message.scheduleUuid,
                        recipientTitle = recipientTitle,
                        timingSubtitle = timingLabel,
                        bodyPreview = bodyPreview,
                        simBadgeLabel = bundle.message.simLabel,
                        recurrenceBadgeLabel = recurrenceBadgeLabel,
                        isEditable = state == ScheduledMessageState.SCHEDULED,
                        timingDisplay = timingDisplay,
                        isMms = bundle.message.isMms,
                        mmsSubject = bundle.message.mmsSubject,
                        attachmentCount = attachmentCount,
                        groupRecipientCount = groupRecipientCount,
                    )
                if (state == ScheduledMessageState.SCHEDULED) {
                    editableMeta[bundle.message.scheduleUuid] =
                        EditableScheduledMessageMeta(
                            scheduleUuid = bundle.message.scheduleUuid,
                            recipientTitle = recipientTitle,
                            bodyText = bundle.message.bodyText,
                            scheduledForEpochMillis = bundle.message.scheduledForEpochMillis,
                            subId = bundle.message.subId,
                            simLabel = bundle.message.simLabel,
                            partCount = totalParts,
                            hasSentParts = hasSentParts,
                            recurrenceRule = normalizedRecurrenceRule,
                        )
                }
                editableDetails[bundle.message.scheduleUuid] =
                    ScheduledMessageActionSheetTarget(
                        scheduleUuid = bundle.message.scheduleUuid,
                        recipientTitle = recipientTitle,
                        scheduleSubtitle = formattedTime,
                        bodyText = bundle.message.bodyText,
                        scheduledForEpochMillis = bundle.message.scheduledForEpochMillis,
                        sentPartCount = sentPartCount,
                        subId = bundle.message.subId,
                        simLabel = bundle.message.simLabel,
                        recurrenceRule = normalizedRecurrenceRule,
                        isMms = bundle.message.isMms,
                        mmsSubject = bundle.message.mmsSubject,
                        attachmentCount = attachmentCount,
                        groupRecipientCount = groupRecipientCount,
                    )
            }

            ScheduledMessageState.SENT -> {
                val formattedSentTime = TelephonyTimeFormatters.formatDateTime(bundle.message.updatedAtEpochMillis)
                sent +=
                    ScheduledQueueItemUiModel(
                        scheduleUuid = bundle.message.scheduleUuid,
                        recipientTitle = recipientTitle,
                        timingSubtitle =
                            if (bundle.message.isMms) {
                                resources.getString(R.string.scheduler_sent_mms_format, formattedSentTime)
                            } else {
                                resources.getQuantityString(
                                    R.plurals.scheduler_sent_sms_parts,
                                    totalParts,
                                    formattedSentTime,
                                    totalParts,
                                )
                            },
                        bodyPreview = normalizeBodyPreview(bundle.message.bodyText),
                        simBadgeLabel = bundle.message.simLabel,
                        isEditable = false,
                        timingDisplay =
                            if (bundle.message.isMms) {
                                ScheduledTimingDisplay.SentMms(formattedSentTime)
                            } else {
                                ScheduledTimingDisplay.Sent(formattedSentTime, totalParts)
                            },
                        isMms = bundle.message.isMms,
                        mmsSubject = bundle.message.mmsSubject,
                        attachmentCount = attachmentCount,
                        groupRecipientCount = groupRecipientCount,
                    )
            }
        }
    }

    return SchedulerUiState(
        isLoading = false,
        canScheduleExactAlarms = canScheduleExactAlarms,
        isDirectBootReady = true,
        armedDirectBootCount = armedDirectBootCount,
        needsAttentionItems = needsAttention,
        scheduledItems = scheduled,
        sentItems = sent,
        editableMetaByUuid = editableMeta,
        editableDetailsByUuid = editableDetails,
        availableSims = availableSims,
        statusMessage = statusMessage,
        errorMessage = errorMessage,
        canRetryError = canRetryError,
    )
}

private val SCHEDULER_WHITESPACE_REGEX = Regex("\\s+")

private fun normalizeBodyPreview(bodyText: String): String = bodyText.trim().replace(SCHEDULER_WHITESPACE_REGEX, " ")

private fun formatRecurrenceBadgeLabel(
    normalizedRule: String?,
    resources: Resources,
): String? =
    when (normalizedRule) {
        null -> null
        ReminderRecurrenceCalculator.RULE_DAILY -> resources.getString(R.string.scheduler_recurrence_badge_daily)
        ReminderRecurrenceCalculator.RULE_WEEKLY -> resources.getString(R.string.scheduler_recurrence_badge_weekly)
        ReminderRecurrenceCalculator.RULE_MONTHLY -> resources.getString(R.string.scheduler_recurrence_badge_monthly)
        ReminderRecurrenceCalculator.RULE_YEARLY -> resources.getString(R.string.scheduler_recurrence_badge_yearly)
        else -> {
            val interval =
                normalizedRule
                    .substringAfter("INTERVAL=", missingDelimiterValue = "")
                    .toIntOrNull()
            if (normalizedRule.startsWith("FREQ=MONTHLY") && interval != null && interval > 1) {
                resources.getString(R.string.scheduler_recurrence_badge_every_n_months, interval)
            } else {
                null
            }
        }
    }
