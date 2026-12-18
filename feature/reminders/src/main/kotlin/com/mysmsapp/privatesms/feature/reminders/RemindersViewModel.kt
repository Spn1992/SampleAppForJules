package com.mysmsapp.privatesms.feature.reminders

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.common.DefaultDispatcherProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ReminderWithSchedules
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts
import com.mysmsapp.privatesms.core.database.SmartReminderEntity
import com.mysmsapp.privatesms.core.designsystem.component.NeedsAttentionMessageCardMapper
import com.mysmsapp.privatesms.core.designsystem.component.NeedsAttentionMessageInput
import com.mysmsapp.privatesms.core.designsystem.component.ScheduledMessagePartStatusInput
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.AndroidContactsResolver
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.ReconcileReason
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.core.telephony.schedule.SmsSegmentSplitter
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

@HiltViewModel
@Suppress("LongParameterList", "TooManyFunctions")
class RemindersViewModel
    @Inject
    constructor(
        private val reminderDao: ReminderScheduleDao,
        private val ledgerDao: ScheduledMessageLedgerDao,
        private val passbookDao: PassbookDao,
        private val coordinator: DirectBootScheduleCoordinator,
        private val radioDispatcher: ScheduledSmsRadioDispatcher,
        private val exactAlarmCapability: ExactAlarmCapability,
        private val financeAuthSessionManager: FinanceAuthSessionManager,
        private val contactsResolver: ContactsResolver = EmptyContactsResolver,
        private val dispatcherProvider: DispatcherProvider = DefaultDispatcherProvider(),
    ) : ViewModel() {
        private val contactDisplayNameCache = RemindersContactDisplayNameCache()

        private data class RemindersErrorState(
            val message: String,
            val retryAction: (suspend () -> Unit)? = null,
        )

        private data class RemindersGateState(
            val canScheduleExactAlarms: Boolean,
            val armedDirectBootCount: Int,
            val isFinanceLocked: Boolean,
            val pendingCompletionIds: Set<String> = emptySet(),
        )

        private val errorFlow = MutableStateFlow<RemindersErrorState?>(null)
        private val pendingCompletionIdsFlow = MutableStateFlow<Set<String>>(emptySet())

        private val isFinanceLockedFlow: Flow<Boolean> =
            combine(
                financeAuthSessionManager.isAuthStateHydrated,
                financeAuthSessionManager.isFinanceLockEnabled,
                financeAuthSessionManager.isFinanceUnlocked,
                financeAuthSessionManager.hasPinStorageReadError,
            ) { hydrated, lockEnabled, unlocked, hasReadError ->
                val effectiveLockEnabled = lockEnabled || hasReadError
                !hydrated || (effectiveLockEnabled && !unlocked)
            }.distinctUntilChanged()

        private val gateStateFlow: Flow<RemindersGateState> =
            combine(
                coordinator.canScheduleExactAlarms,
                coordinator.armedDirectBootCount,
                isFinanceLockedFlow,
                pendingCompletionIdsFlow,
            ) { canExact, armedCount, isFinanceLocked, pendingCompletionIds ->
                RemindersGateState(
                    canScheduleExactAlarms = canExact,
                    armedDirectBootCount = armedCount,
                    isFinanceLocked = isFinanceLocked,
                    pendingCompletionIds = pendingCompletionIds,
                )
            }.distinctUntilChanged()

        private val visibleRemindersFlow: Flow<List<ReminderWithSchedules>> =
            reminderDao
                .observeAllRemindersWithSchedules()
                .map { reminders ->
                    reminders.filter { it.reminder.status != ReminderStatus.DISMISSED.name }
                }.distinctUntilChanged()
                .catch { throwable ->
                    if (throwable is CancellationException) throw throwable
                    errorFlow.value =
                        RemindersErrorState(
                            message = "Unable to load reminders right now.",
                            retryAction = { coordinator.reconcileAll(ReconcileReason.FOREGROUND_RESUME) },
                        )
                    emit(emptyList())
                }

        private val failingScheduledMessagesFlow: Flow<List<ScheduledMessageWithParts>> =
            ledgerDao
                .observeAllWithParts()
                .map { messages ->
                    messages.filter {
                        it.message.state == ScheduledMessageState.NEEDS_ATTENTION.name ||
                            it.message.state == ScheduledMessageState.FAILED.name
                    }
                }.distinctUntilChanged()
                .catch { throwable ->
                    if (throwable is CancellationException) throw throwable
                    errorFlow.value =
                        RemindersErrorState(
                            message = "Unable to load scheduled SMS alerts right now.",
                            retryAction = { coordinator.reconcileAll(ReconcileReason.FOREGROUND_RESUME) },
                        )
                    emit(emptyList())
                }

        private val autoPayNoticesFlow: Flow<List<SmartReminderEntity>> =
            passbookDao
                .observeReminders()
                .distinctUntilChanged()
                .catch { throwable ->
                    if (throwable is CancellationException) throw throwable
                    errorFlow.value =
                        RemindersErrorState(
                            message = "Unable to load AutoPay notices right now.",
                        )
                    emit(emptyList())
                }

        private val baseUiStateFlow: Flow<RemindersUiState> =
            combine(
                visibleRemindersFlow,
                failingScheduledMessagesFlow,
                autoPayNoticesFlow,
                gateStateFlow,
            ) { reminders, messages, autoPayEntities, gateState ->
                buildRemindersUiState(
                    reminders = reminders,
                    messages = messages,
                    autoPayEntities = if (gateState.isFinanceLocked) emptyList() else autoPayEntities,
                    canScheduleExactAlarms = gateState.canScheduleExactAlarms,
                    armedDirectBootCount = gateState.armedDirectBootCount,
                    contactsResolver = contactsResolver,
                    contactDisplayNameCache = contactDisplayNameCache,
                    pendingCompletionIds = gateState.pendingCompletionIds,
                ).copy(
                    isFinanceLocked = gateState.isFinanceLocked,
                )
            }.flowOn(dispatcherProvider.io)

        val uiState: StateFlow<RemindersUiState> =
            combine(
                baseUiStateFlow,
                errorFlow,
            ) { baseState, errorState ->
                baseState.copy(
                    errorMessage = errorState?.message,
                    canRetryError = errorState?.retryAction != null,
                )
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000),
                initialValue =
                    RemindersUiState(
                        isLoading = true,
                        canScheduleExactAlarms = coordinator.canScheduleExactAlarms.value,
                        isFinanceLocked = financeAuthSessionManager.isCurrentlyLocked(),
                    ),
            )

        fun onForegroundResume() {
            contactDisplayNameCache.clear()
            runMutation("Could not refresh reminder schedules.") {
                coordinator.reconcileAll(ReconcileReason.FOREGROUND_RESUME)
            }
        }

        fun onCreateReminder(
            title: String,
            reminderType: ReminderType,
            triggerEpochMillis: Long,
            providerName: String? = null,
            recurrenceRule: String? = null,
        ) {
            val trimmedTitle = title.trim()
            if (trimmedTitle.isEmpty()) return
            val normalizedRecurrenceRule = ReminderRecurrencePreset.normalizeRule(recurrenceRule)
            val reminderId = UUID.randomUUID().toString().lowercase()
            runMutation("Could not save reminder.") {
                coordinator.scheduleReminder(
                    reminderId = reminderId,
                    reminderType = reminderType,
                    title = trimmedTitle,
                    providerName = providerName?.trim()?.takeIf { it.isNotBlank() },
                    eventEpochMillis = triggerEpochMillis,
                    triggerEpochMillis = triggerEpochMillis,
                )
                if (normalizedRecurrenceRule != null) {
                    withContext(dispatcherProvider.io) {
                        reminderDao.getReminderWithSchedules(reminderId)?.reminder?.let { existing ->
                            reminderDao.upsertReminder(
                                existing.copy(recurrenceRule = normalizedRecurrenceRule),
                            )
                        }
                    }
                }
            }
        }

        fun onMarkReminderCompleted(reminderId: String) {
            pendingCompletionIdsFlow.update { it - reminderId }
            runMutation("Could not mark reminder as completed.") {
                coordinator.markReminderCompleted(reminderId)
            }
        }

        fun onStageReminderCompletion(reminderId: String) {
            val previousIds = pendingCompletionIdsFlow.getAndUpdate { setOf(reminderId) } - reminderId
            if (previousIds.isNotEmpty()) {
                commitReminderCompletions(previousIds)
            }
        }

        fun onCancelStagedReminderCompletion(reminderId: String) {
            pendingCompletionIdsFlow.update { it - reminderId }
        }

        fun onCommitStagedReminderCompletion(reminderId: String) {
            var shouldCommit = false
            pendingCompletionIdsFlow.update { current ->
                if (reminderId in current) {
                    shouldCommit = true
                    current - reminderId
                } else {
                    current
                }
            }
            if (shouldCommit) {
                commitReminderCompletions(setOf(reminderId))
            }
        }

        fun flushStagedCompletions() {
            val toCommit = pendingCompletionIdsFlow.getAndUpdate { emptySet() }
            if (toCommit.isNotEmpty()) {
                commitReminderCompletions(toCommit)
            }
        }

        private fun commitReminderCompletions(reminderIds: Set<String>) {
            runMutation("Could not mark reminder as completed.") {
                reminderIds.forEach { id ->
                    coordinator.markReminderCompleted(id)
                }
            }
        }

        override fun onCleared() {
            val toCommit = pendingCompletionIdsFlow.getAndUpdate { emptySet() }
            if (toCommit.isNotEmpty()) {
                CoroutineScope(SupervisorJob() + dispatcherProvider.io).launch {
                    toCommit.forEach { id ->
                        runCatching { coordinator.markReminderCompleted(id) }
                    }
                }
            }
            super.onCleared()
        }

        fun onConfirmSuggestedReminder(reminderId: String) {
            runMutation("Could not confirm suggested reminder.") {
                coordinator.confirmSuggestedReminder(reminderId)
            }
        }

        fun onDismissReminder(reminderId: String) {
            runMutation("Could not dismiss reminder.") {
                coordinator.dismissReminder(reminderId)
            }
        }

        fun onReopenReminder(reminderId: String) {
            runMutation("Could not reopen reminder.") {
                val now = System.currentTimeMillis()
                withContext(dispatcherProvider.io) {
                    reminderDao.updateReminderStatus(
                        reminderId = reminderId,
                        status = ReminderStatus.ACTIVE.name,
                        updatedAtEpochMillis = now,
                    )
                }
                coordinator.reconcileAll(ReconcileReason.FOREGROUND_RESUME, nowEpochMillis = now)
            }
        }

        fun onRestoreSuggestedReminder(reminderId: String) {
            runMutation("Could not restore suggested reminder.") {
                val now = System.currentTimeMillis()
                withContext(dispatcherProvider.io) {
                    reminderDao.updateReminderStatus(
                        reminderId = reminderId,
                        status = ReminderStatus.SUGGESTED.name,
                        updatedAtEpochMillis = now,
                    )
                }
                coordinator.reconcileAll(ReconcileReason.FOREGROUND_RESUME, nowEpochMillis = now)
            }
        }

        fun onDeleteReminder(reminderId: String) {
            runMutation("Could not delete reminder.") {
                coordinator.dismissReminder(reminderId)
                withContext(dispatcherProvider.io) {
                    reminderDao.deleteSchedulesForReminder(reminderId)
                }
            }
        }

        fun onSnoozeReminder(
            reminderId: String,
            snoozeDurationMillis: Long = DEFAULT_SNOOZE_DURATION_MILLIS,
        ) {
            runMutation("Could not snooze reminder.") {
                coordinator.snoozeReminder(reminderId, snoozeDurationMillis)
            }
        }

        fun onUndoSnooze(
            reminderId: String,
            title: String,
            reminderType: ReminderType,
            priorTriggerEpochMillis: Long,
        ) {
            val trimmedTitle = title.trim()
            if (trimmedTitle.isEmpty()) return
            runMutation("Could not undo snooze.") {
                coordinator.updateReminder(
                    reminderId = reminderId,
                    title = trimmedTitle,
                    reminderType = reminderType,
                    eventEpochMillis = priorTriggerEpochMillis,
                )
            }
        }

        fun onEditReminder(
            reminderId: String,
            title: String,
            reminderType: ReminderType,
            triggerEpochMillis: Long,
            recurrenceRule: String? = null,
        ) {
            val trimmedTitle = title.trim()
            if (trimmedTitle.isEmpty()) return
            val normalizedRecurrenceRule = ReminderRecurrencePreset.normalizeRule(recurrenceRule)
            runMutation("Could not update reminder.") {
                coordinator.updateReminder(
                    reminderId = reminderId,
                    title = trimmedTitle,
                    reminderType = reminderType,
                    eventEpochMillis = triggerEpochMillis,
                    recurrenceRule = normalizedRecurrenceRule,
                )
            }
        }

        fun onRetryFailedSmsParts(scheduleUuid: String) {
            runMutation("Could not retry failed SMS parts.") {
                radioDispatcher.retryFailedParts(scheduleUuid)
            }
        }

        fun onRetryLastError() {
            val pending = errorFlow.value ?: return
            val action = pending.retryAction ?: return
            runMutation(pending.message, action)
        }

        fun onDismissError() {
            errorFlow.value = null
        }

        private fun runMutation(
            failureMessage: String,
            action: suspend () -> Unit,
        ) {
            viewModelScope.launch {
                runCatching {
                    action()
                }.onSuccess {
                    errorFlow.value = null
                }.onFailure { throwable ->
                    if (throwable is CancellationException) throw throwable
                    errorFlow.value =
                        RemindersErrorState(
                            message = failureMessage,
                            retryAction = action,
                        )
                }
            }
        }

        fun createRequestExactAlarmIntent(): Intent = exactAlarmCapability.createRequestExactAlarmIntent()

        companion object {
            const val DEFAULT_SNOOZE_DURATION_MILLIS = 3_600_000L
            const val MIN_SNOOZE_DURATION_MILLIS = 60_000L
        }
    }

@Suppress("LongParameterList")
private fun buildRemindersUiState(
    reminders: List<ReminderWithSchedules>,
    messages: List<ScheduledMessageWithParts>,
    autoPayEntities: List<SmartReminderEntity>,
    canScheduleExactAlarms: Boolean,
    armedDirectBootCount: Int,
    contactsResolver: ContactsResolver,
    contactDisplayNameCache: RemindersContactDisplayNameCache,
    pendingCompletionIds: Set<String> = emptySet(),
): RemindersUiState {
    val suggestedCards =
        reminders
            .filter { it.reminder.status == ReminderStatus.SUGGESTED.name }
            .map { bundle -> mapReminderCard(bundle, canScheduleExactAlarms, isSuggested = true) }

    val activeCards =
        reminders
            .filter {
                it.reminder.status == ReminderStatus.ACTIVE.name &&
                    it.reminder.reminderId !in pendingCompletionIds
            }.map { bundle -> mapReminderCard(bundle, canScheduleExactAlarms, isSuggested = false) }

    val completedCards =
        reminders
            .filter { it.reminder.status == ReminderStatus.COMPLETED.name }
            .sortedByDescending { it.reminder.updatedAtEpochMillis }
            .map { bundle -> mapCompletedReminderCard(bundle) }

    val attentionSms = mapNeedsAttentionMessages(messages, contactsResolver, contactDisplayNameCache)

    return RemindersUiState(
        isLoading = false,
        canScheduleExactAlarms = canScheduleExactAlarms,
        isDirectBootReady = true,
        armedDirectBootCount = armedDirectBootCount,
        autoPayNotices = autoPayEntities.map { it.toDomain() },
        suggestedReminders = suggestedCards,
        activeReminders = activeCards,
        completedReminders = completedCards,
        needsAttentionMessages = attentionSms,
    )
}

private fun mapNeedsAttentionMessages(
    messages: List<ScheduledMessageWithParts>,
    contactsResolver: ContactsResolver,
    contactDisplayNameCache: RemindersContactDisplayNameCache,
) = run {
    val emissionContactCache = HashMap<String, String>()
    messages
        .filter {
            it.message.state == ScheduledMessageState.NEEDS_ATTENTION.name ||
                it.message.state == ScheduledMessageState.FAILED.name
        }.map { bundle ->
            val resolvedDisplayName =
                resolveCachedRecipientDisplayName(
                    recipientAddress = bundle.message.recipientAddress,
                    storedDisplayName = bundle.message.recipientDisplayName,
                    contactsResolver = contactsResolver,
                    contactDisplayNameCache = contactDisplayNameCache,
                    emissionCache = emissionContactCache,
                )
            NeedsAttentionMessageCardMapper.map(
                input =
                    NeedsAttentionMessageInput(
                        scheduleUuid = bundle.message.scheduleUuid,
                        recipientDisplayName = resolvedDisplayName,
                        recipientAddress = bundle.message.recipientAddress,
                        simLabel = bundle.message.simLabel,
                        scheduledForEpochMillis = bundle.message.scheduledForEpochMillis,
                        isUnicode = SmsSegmentSplitter.isUnicodeUcs2(bundle.message.bodyText),
                        parts =
                            bundle.orderedParts.map { part ->
                                ScheduledMessagePartStatusInput(
                                    partIndex = part.partIndex,
                                    stateName = part.state,
                                    completedAtEpochMillis = part.completedAtEpochMillis,
                                    failureReason = part.failureReason,
                                )
                            },
                    ),
                formatDateTime = ::formatReminderDateTime,
                formatTimeOnly = ::formatReminderTimeOnly,
                fallbackOnBlankFailureReason = false,
            )
        }
}

private const val MAX_REMINDERS_CONTACT_CACHE_SIZE = 256

private class RemindersContactDisplayNameCache(
    private val maxEntries: Int = MAX_REMINDERS_CONTACT_CACHE_SIZE,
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

private fun resolveCachedRecipientDisplayName(
    recipientAddress: String,
    storedDisplayName: String,
    contactsResolver: ContactsResolver,
    contactDisplayNameCache: RemindersContactDisplayNameCache,
    emissionCache: MutableMap<String, String>,
): String {
    if (!contactsResolver.hasReadContactsPermission()) {
        contactDisplayNameCache.clear()
        return storedDisplayName
    }
    val key = recipientAddress.trim()
    if (key.isEmpty()) return storedDisplayName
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
                return storedDisplayName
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
    return freshName ?: storedDisplayName
}

private fun FinanceAuthSessionManager.isCurrentlyLocked(): Boolean {
    val hydrated = isAuthStateHydrated.value
    val effectiveLockEnabled = isFinanceLockEnabled.value || hasPinStorageReadError.value
    return !hydrated || (effectiveLockEnabled && !isFinanceUnlocked.value)
}

private fun mapReminderCard(
    bundle: ReminderWithSchedules,
    canScheduleExactAlarms: Boolean,
    isSuggested: Boolean,
): ReminderCardUiModel {
    val reminder = bundle.reminder
    val type = runCatching { ReminderType.valueOf(reminder.reminderType) }.getOrDefault(ReminderType.CUSTOM)
    val primarySchedule = bundle.schedules.minByOrNull { it.snoozedUntilMillis ?: it.triggerEpochMillis }
    val hydrated = bundle.schedules.any { it.firedInDirectBoot }
    val triggerTime = primarySchedule?.snoozedUntilMillis ?: primarySchedule?.triggerEpochMillis ?: reminder.eventEpochMillis
    val modeSuffix =
        when {
            isSuggested -> "Confirm to arm alert"
            hydrated -> "Hydrated after Direct Boot alert"
            !canScheduleExactAlarms || primarySchedule?.exactAlarmGranted == false -> "Approximate window (±10 min)"
            else -> "Exact alarm"
        }
    return ReminderCardUiModel(
        reminderId = reminder.reminderId,
        reminderType = type,
        title = reminder.title,
        subtitle = buildReminderSubtitle(reminder.providerName, reminder.referenceCode, reminder.eventEpochMillis, isSuggested),
        scheduleSummary = "${formatReminderDateTime(triggerTime)} · $modeSuffix",
        hydratedFromDirectBoot = hydrated,
        providerName = reminder.providerName,
        amountPaise = reminder.amountPaise,
        eventEpochMillis = reminder.eventEpochMillis,
        triggerEpochMillis = triggerTime,
        referenceCode = reminder.referenceCode,
        sourceMessageId = reminder.sourceMessageId,
        smartAssistActions =
            SmartAssistActionHelper.deriveActions(
                reminderType = type,
                title = reminder.title,
                providerName = reminder.providerName,
                referenceCode = reminder.referenceCode,
            ),
        recurrenceRule = reminder.recurrenceRule,
    )
}

private fun mapCompletedReminderCard(bundle: ReminderWithSchedules): ReminderCardUiModel {
    val reminder = bundle.reminder
    val type = runCatching { ReminderType.valueOf(reminder.reminderType) }.getOrDefault(ReminderType.CUSTOM)
    val completedLabel = if (type == ReminderType.BILL) "Paid" else "Completed"
    return ReminderCardUiModel(
        reminderId = reminder.reminderId,
        reminderType = type,
        title = reminder.title,
        subtitle = buildReminderSubtitle(reminder.providerName, reminder.referenceCode, reminder.eventEpochMillis, isSuggested = false),
        scheduleSummary = "$completedLabel · ${formatReminderDateTime(reminder.updatedAtEpochMillis)}",
        providerName = reminder.providerName,
        amountPaise = reminder.amountPaise,
        eventEpochMillis = reminder.eventEpochMillis,
        triggerEpochMillis = reminder.eventEpochMillis,
        referenceCode = reminder.referenceCode,
        sourceMessageId = reminder.sourceMessageId,
        isCompleted = true,
        recurrenceRule = reminder.recurrenceRule,
    )
}

private fun buildReminderSubtitle(
    providerName: String?,
    referenceCode: String?,
    eventEpochMillis: Long,
    isSuggested: Boolean,
): String {
    if (isSuggested) {
        return "Detected from SMS · ${formatReminderDateTime(eventEpochMillis)} · Confirm to arm alert"
    }
    val parts = listOfNotNull(providerName?.takeIf { it.isNotBlank() }, referenceCode?.takeIf { it.isNotBlank() })
    return if (parts.isEmpty()) "Private local reminder" else parts.joinToString(" · ")
}

internal fun formatReminderTimeOnly(
    epochMillis: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String =
    Instant
        .ofEpochMilli(epochMillis)
        .atZone(zoneId)
        .format(DateTimeFormatter.ofPattern("h:mm a", locale))

internal fun formatReminderDateTime(
    epochMillis: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String =
    Instant
        .ofEpochMilli(epochMillis)
        .atZone(zoneId)
        .format(DateTimeFormatter.ofPattern("MMM d, h:mm a", locale))
