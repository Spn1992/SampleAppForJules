package com.mysmsapp.privatesms.feature.scheduler

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.common.DefaultDispatcherProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts
import com.mysmsapp.privatesms.core.designsystem.component.NeedsAttentionMessageCardMapper
import com.mysmsapp.privatesms.core.designsystem.component.NeedsAttentionMessageCardUiModel
import com.mysmsapp.privatesms.core.designsystem.component.NeedsAttentionMessageInput
import com.mysmsapp.privatesms.core.designsystem.component.ScheduledMessagePartStatusInput
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.AndroidContactsResolver
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.ReconcileReason
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.core.telephony.schedule.SmsSegmentSplitter
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
@Suppress("TooManyFunctions")
class SchedulerViewModel
    @Inject
    @Suppress("LongParameterList")
    constructor(
        private val ledgerDao: ScheduledMessageLedgerDao,
        private val coordinator: DirectBootScheduleCoordinator,
        private val radioDispatcher: ScheduledSmsRadioDispatcher,
        private val exactAlarmCapability: ExactAlarmCapability,
        private val contactsResolver: ContactsResolver = EmptyContactsResolver,
        private val dispatcherProvider: DispatcherProvider = DefaultDispatcherProvider(),
        private val activeSimProvider: ActiveSimProvider = EmptyActiveSimProvider,
    ) : ViewModel() {
        private val transientStatusMessage = MutableStateFlow<String?>(null)
        private val errorMessageState = MutableStateFlow<String?>(null)
        private val streamRetryTrigger = MutableStateFlow(0)
        private val simRefreshTrigger = MutableStateFlow(0)
        private val contactsRefreshTrigger = MutableStateFlow(0)

        @Volatile
        private var lastObservedContactsPermission: Boolean? = null
        private var lastFailedAction: (() -> Unit)? = null
        private val contactDisplayNameCache = SchedulerContactDisplayNameCache(MAX_CONTACT_CACHE_SIZE)

        private val observedMessages: Flow<List<ScheduledMessageWithParts>> =
            streamRetryTrigger.flatMapLatest {
                ledgerDao.observeAllWithParts().distinctUntilChanged().catch { error ->
                    lastFailedAction = { streamRetryTrigger.value += 1 }
                    errorMessageState.value =
                        error.message?.takeIf { it.isNotBlank() }
                            ?: "Unable to load scheduled messages. Tap Retry to try again."
                    emit(emptyList())
                }
            }

        private val activeSimsFlow: Flow<List<ActiveSimSlot>> =
            combine(simRefreshTrigger, streamRetryTrigger) { simTick, retryTick -> simTick to retryTick }
                .map {
                    runCatching { activeSimProvider.getActiveSims() }.getOrDefault(emptyList())
                }.distinctUntilChanged()
                .flowOn(dispatcherProvider.io)

        private val baseRefreshSignal: Flow<Pair<Int, Int>> =
            combine(simRefreshTrigger, contactsRefreshTrigger) { simTick, contactsTick ->
                simTick to contactsTick
            }

        private val baseUiStateFlow: Flow<SchedulerUiState> =
            combine(
                observedMessages,
                coordinator.canScheduleExactAlarms,
                coordinator.armedDirectBootCount,
                activeSimsFlow,
                baseRefreshSignal,
            ) { allMessages, canExact, armedCount, availableSims, _ ->
                lastObservedContactsPermission =
                    runCatching { contactsResolver.hasReadContactsPermission() }.getOrDefault(false)
                buildSchedulerUiState(
                    allMessages = allMessages,
                    canScheduleExactAlarms = canExact,
                    armedDirectBootCount = armedCount,
                    statusMessage = null,
                    errorMessage = null,
                    canRetryError = false,
                    availableSims = availableSims,
                    contactsResolver = contactsResolver,
                    contactDisplayNameCache = contactDisplayNameCache,
                )
            }.flowOn(dispatcherProvider.io)

        val uiState: StateFlow<SchedulerUiState> =
            combine(
                baseUiStateFlow,
                transientStatusMessage,
                errorMessageState,
            ) { baseState, statusMsg, errorMsg ->
                syncContactsPermissionIfChanged()
                baseState.copy(
                    statusMessage = statusMsg,
                    errorMessage = errorMsg,
                    canRetryError = errorMsg != null && lastFailedAction != null,
                )
            }.stateIn(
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
            runAction(
                fallbackError = "Unable to refresh scheduled messages.",
                retry = { onForegroundResume() },
            ) {
                coordinator.reconcileAll(ReconcileReason.FOREGROUND_RESUME)
            }
        }

        fun onRetryFailedParts(scheduleUuid: String) {
            runAction(
                fallbackError = "Unable to retry failed SMS parts.",
                retry = { onRetryFailedParts(scheduleUuid) },
            ) {
                radioDispatcher.retryFailedParts(scheduleUuid)
            }
        }

        fun onCancelScheduledMessage(scheduleUuid: String) {
            runAction(
                fallbackError = "Unable to cancel scheduled SMS.",
                retry = { onCancelScheduledMessage(scheduleUuid) },
            ) {
                radioDispatcher.cancelScheduledMessage(scheduleUuid)
                transientStatusMessage.value = "Scheduled SMS cancelled."
            }
        }

        @Suppress("LongParameterList")
        fun onEditScheduledMessage(
            scheduleUuid: String,
            scheduledForEpochMillis: Long,
            bodyText: String? = null,
            subId: Int? = null,
            updateSubId: Boolean = false,
            simLabel: String? = null,
            nowEpochMillis: Long = System.currentTimeMillis(),
        ) {
            if (scheduledForEpochMillis <= nowEpochMillis) {
                transientStatusMessage.value = "Choose a future date and time."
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
                )
            }
            viewModelScope.launch {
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
                        )
                    }
                result
                    .onSuccess { updated ->
                        if (updated != null) {
                            onDismissError()
                            transientStatusMessage.value =
                                "Updated scheduled SMS for ${formatScheduledDateTime(scheduledForEpochMillis)}."
                        } else {
                            lastFailedAction = retryAction
                            errorMessageState.value = "Unable to update scheduled SMS."
                        }
                    }.onFailure { error ->
                        lastFailedAction = retryAction
                        errorMessageState.value =
                            error.message?.takeIf { it.isNotBlank() } ?: "Unable to update scheduled SMS."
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
            val action = lastFailedAction ?: return
            lastFailedAction = null
            errorMessageState.value = null
            action()
        }

        fun onDismissError() {
            lastFailedAction = null
            errorMessageState.value = null
        }

        fun onDismissStatusMessage() {
            transientStatusMessage.value = null
        }

        fun createRequestExactAlarmIntent(): Intent = exactAlarmCapability.createRequestExactAlarmIntent()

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
            fallbackError: String,
            retry: () -> Unit,
            block: suspend () -> Unit,
        ) {
            viewModelScope.launch {
                runCatching { block() }
                    .onSuccess {
                        lastFailedAction = null
                        errorMessageState.value = null
                    }.onFailure { error ->
                        lastFailedAction = retry
                        errorMessageState.value =
                            error.message?.takeIf { it.isNotBlank() } ?: fallbackError
                    }
            }
        }

        private companion object {
            private const val MAX_CONTACT_CACHE_SIZE = 256
        }
    }

@Suppress("LongMethod", "LongParameterList")
private fun buildSchedulerUiState(
    allMessages: List<ScheduledMessageWithParts>,
    canScheduleExactAlarms: Boolean,
    armedDirectBootCount: Int,
    statusMessage: String?,
    errorMessage: String?,
    canRetryError: Boolean,
    availableSims: List<ActiveSimSlot>,
    contactsResolver: ContactsResolver,
    contactDisplayNameCache: SchedulerContactDisplayNameCache,
): SchedulerUiState {
    val needsAttention = mutableListOf<NeedsAttentionMessageCardUiModel>()
    val scheduled = mutableListOf<ScheduledQueueItemUiModel>()
    val sent = mutableListOf<ScheduledQueueItemUiModel>()
    val editableMeta = LinkedHashMap<String, EditableScheduledMessageMeta>()
    val editableDetails = LinkedHashMap<String, ScheduledMessageActionSheetTarget>()
    val emissionContactCache = HashMap<String, String>()

    for (bundle in allMessages) {
        val state =
            runCatching { ScheduledMessageState.valueOf(bundle.message.state) }
                .getOrDefault(ScheduledMessageState.SCHEDULED)
        val orderedParts = bundle.orderedParts
        val totalParts = orderedParts.size.coerceAtLeast(1)
        val recipientTitle =
            resolveSchedulerRecipientDisplayName(
                recipientAddress = bundle.message.recipientAddress,
                storedDisplayName = bundle.message.recipientDisplayName,
                emissionCache = emissionContactCache,
                contactsResolver = contactsResolver,
                contactDisplayNameCache = contactDisplayNameCache,
            )
        val sentPartCount =
            orderedParts.count {
                it.state == ScheduledMessagePartState.SENT.name
            }
        val hasSentParts =
            orderedParts.any { part ->
                part.state == ScheduledMessagePartState.SENT.name ||
                    part.state == ScheduledMessagePartState.DISPATCHED_TO_RADIO.name
            }

        when (state) {
            ScheduledMessageState.NEEDS_ATTENTION,
            ScheduledMessageState.FAILED,
            -> {
                val formattedTime = formatScheduledDateTime(bundle.message.scheduledForEpochMillis)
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
                        formatDateTime = ::formatScheduledDateTime,
                        formatTimeOnly = ::formatScheduledTimeOnly,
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
                    )
            }

            ScheduledMessageState.SCHEDULED,
            ScheduledMessageState.SENDING,
            -> {
                val formattedTime = formatScheduledDateTime(bundle.message.scheduledForEpochMillis)
                val bodyPreview = normalizeBodyPreview(bundle.message.bodyText)
                val timingLabel =
                    if (state == ScheduledMessageState.SENDING) {
                        "$formattedTime · Sending to cellular radio"
                    } else if (!canScheduleExactAlarms || !bundle.message.exactAlarmGranted) {
                        "$formattedTime · Approximate window (±10 min)"
                    } else {
                        "$formattedTime · Exact alarm"
                    }
                scheduled +=
                    ScheduledQueueItemUiModel(
                        scheduleUuid = bundle.message.scheduleUuid,
                        recipientTitle = recipientTitle,
                        timingSubtitle = timingLabel,
                        bodyPreview = bodyPreview,
                        simBadgeLabel = bundle.message.simLabel,
                        isEditable = state == ScheduledMessageState.SCHEDULED,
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
                    )
            }

            ScheduledMessageState.SENT -> {
                sent +=
                    ScheduledQueueItemUiModel(
                        scheduleUuid = bundle.message.scheduleUuid,
                        recipientTitle = recipientTitle,
                        timingSubtitle =
                            "${formatScheduledDateTime(bundle.message.updatedAtEpochMillis)} · " +
                                "Sent ($totalParts SMS ${if (totalParts == 1) "part" else "parts"})",
                        bodyPreview = normalizeBodyPreview(bundle.message.bodyText),
                        simBadgeLabel = bundle.message.simLabel,
                        isEditable = false,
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

private fun resolveSchedulerRecipientDisplayName(
    recipientAddress: String,
    storedDisplayName: String,
    emissionCache: MutableMap<String, String>,
    contactsResolver: ContactsResolver,
    contactDisplayNameCache: SchedulerContactDisplayNameCache,
): String {
    val fallbackName = storedDisplayName.ifBlank { recipientAddress }
    if (!contactsResolver.hasReadContactsPermission()) {
        contactDisplayNameCache.clear()
        return fallbackName
    }
    val key = recipientAddress.trim()
    if (key.isEmpty()) {
        return fallbackName
    }
    val generationBeforeLookup = contactDisplayNameCache.syncGeneration(contactsResolver)
    val cached = emissionCache[key] ?: contactDisplayNameCache.get(key)
    val freshName =
        if (cached != null) {
            emissionCache.putIfAbsent(key, cached)
            cached.ifEmpty { null }
        } else {
            val lookupResult =
                runCatching {
                    contactsResolver
                        .lookupByPhoneNumber(key)
                        ?.displayName
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                }
            if (!contactsResolver.hasReadContactsPermission()) {
                contactDisplayNameCache.clear()
                return fallbackName
            }
            val resolved = lookupResult.getOrNull().orEmpty()
            emissionCache[key] = resolved
            if (lookupResult.isSuccess) {
                contactDisplayNameCache.putIfGenerationUnchanged(
                    key = key,
                    value = resolved,
                    contactsResolver = contactsResolver,
                    expectedGeneration = generationBeforeLookup,
                )
            }
            resolved.ifEmpty { null }
        }
    return freshName ?: fallbackName
}

private class SchedulerContactDisplayNameCache(
    private val maxEntries: Int,
) {
    private val lastObservedGeneration = AtomicLong(Long.MIN_VALUE)
    private val entries =
        object : LinkedHashMap<String, String>(maxEntries, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > maxEntries
        }

    fun syncGeneration(contactsResolver: ContactsResolver): Long? {
        val currentGeneration = (contactsResolver as? AndroidContactsResolver)?.cacheGeneration ?: return null
        if (lastObservedGeneration.getAndSet(currentGeneration) != currentGeneration) {
            clear()
        }
        return currentGeneration
    }

    fun get(key: String): String? = synchronized(entries) { entries[key] }

    fun putIfGenerationUnchanged(
        key: String,
        value: String,
        contactsResolver: ContactsResolver,
        expectedGeneration: Long?,
    ) {
        val currentGeneration = (contactsResolver as? AndroidContactsResolver)?.cacheGeneration
        if (expectedGeneration != null && currentGeneration != expectedGeneration) {
            if (currentGeneration != null) {
                lastObservedGeneration.set(currentGeneration)
            }
            clear()
            return
        }
        synchronized(entries) {
            entries[key] = value
        }
    }

    fun clear() {
        synchronized(entries) {
            entries.clear()
        }
    }
}

internal fun formatScheduledTimeOnly(
    epochMillis: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String =
    Instant
        .ofEpochMilli(epochMillis)
        .atZone(zoneId)
        .format(DateTimeFormatter.ofPattern("h:mm a", locale))

internal fun formatScheduledDateTime(
    epochMillis: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String =
    Instant
        .ofEpochMilli(epochMillis)
        .atZone(zoneId)
        .format(DateTimeFormatter.ofPattern("MMM d, h:mm a", locale))
