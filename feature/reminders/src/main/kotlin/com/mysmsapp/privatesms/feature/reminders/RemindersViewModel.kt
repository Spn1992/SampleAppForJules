package com.mysmsapp.privatesms.feature.reminders

import android.content.Intent
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.common.DefaultDispatcherProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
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
import com.mysmsapp.privatesms.core.telephony.ContactDisplayNameCache
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.core.telephony.TelephonyTimeFormatters
import com.mysmsapp.privatesms.core.telephony.resolveDisplayNameCached
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.ReconcileReason
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.core.telephony.schedule.SmsSegmentSplitter
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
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
        private val contactDisplayNameCache = ContactDisplayNameCache()

        @Volatile
        private var lastObservedContactsPermission: Boolean? = null

        private enum class LoadStream {
            REMINDERS,
            ATTENTION_SMS,
            AUTOPAY_NOTICES,
        }

        private data class RemindersErrorState(
            val message: String,
            @StringRes val messageRes: Int? = null,
            val retryAction: (suspend () -> Unit)? = null,
            val isStreamLoadError: Boolean = false,
        )

        private data class ErrorAndLoadState(
            val error: RemindersErrorState?,
            val hasLoadError: Boolean,
        )

        private data class MappedReminderSections(
            val suggestedReminders: List<ReminderCardUiModel>,
            val activeReminders: List<ReminderCardUiModel>,
            val completedReminders: List<ReminderCardUiModel>,
        )

        private data class RemindersHeaderState(
            val canScheduleExactAlarms: Boolean,
            val armedDirectBootCount: Int,
            val isFinanceLocked: Boolean,
        )

        private val errorFlow = MutableStateFlow<RemindersErrorState?>(null)
        private val failedLoadStreamsFlow = MutableStateFlow<Set<LoadStream>>(emptySet())
        private val remindersStreamRetryTrigger = MutableStateFlow(0)
        private val attentionSmsStreamRetryTrigger = MutableStateFlow(0)
        private val autoPayStreamRetryTrigger = MutableStateFlow(0)
        private val pendingCompletionIdsFlow = MutableStateFlow<Set<String>>(emptySet())
        private val contactsRefreshTrigger = MutableStateFlow(0)

        private val errorAndLoadStateFlow: Flow<ErrorAndLoadState> =
            combine(errorFlow, failedLoadStreamsFlow) { error, failedStreams ->
                ErrorAndLoadState(
                    error = error,
                    hasLoadError = failedStreams.isNotEmpty(),
                )
            }.distinctUntilChanged()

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

        private val headerStateFlow: Flow<RemindersHeaderState> =
            combine(
                coordinator.canScheduleExactAlarms,
                coordinator.armedDirectBootCount,
                isFinanceLockedFlow,
            ) { canExact, armedCount, isFinanceLocked ->
                RemindersHeaderState(
                    canScheduleExactAlarms = canExact,
                    armedDirectBootCount = armedCount,
                    isFinanceLocked = isFinanceLocked,
                )
            }.distinctUntilChanged()

        private val visibleRemindersFlow: Flow<List<ReminderWithSchedules>> =
            remindersStreamRetryTrigger.flatMapLatest {
                reminderDao
                    .observeNonDismissedRemindersWithSchedules()
                    .onEach { failedLoadStreamsFlow.update { it - LoadStream.REMINDERS } }
                    .distinctUntilChanged()
                    .catch { throwable ->
                        if (throwable is CancellationException) throw throwable
                        failedLoadStreamsFlow.update { it + LoadStream.REMINDERS }
                        errorFlow.value =
                            RemindersErrorState(
                                message = "Unable to load reminders right now.",
                                messageRes = R.string.reminders_error_load,
                                retryAction = { retryFailedLoadStreams(reconcile = true) },
                                isStreamLoadError = true,
                            )
                        emit(emptyList())
                    }
            }

        private val failingScheduledMessagesFlow: Flow<List<ScheduledMessageWithParts>> =
            attentionSmsStreamRetryTrigger.flatMapLatest {
                ledgerDao
                    .observeWithPartsByStates(ATTENTION_MESSAGE_STATES)
                    .onEach { failedLoadStreamsFlow.update { it - LoadStream.ATTENTION_SMS } }
                    .distinctUntilChanged()
                    .catch { throwable ->
                        if (throwable is CancellationException) throw throwable
                        failedLoadStreamsFlow.update { it + LoadStream.ATTENTION_SMS }
                        errorFlow.value =
                            RemindersErrorState(
                                message = "Unable to load scheduled SMS alerts right now.",
                                messageRes = R.string.reminders_error_load_sms_alerts,
                                retryAction = { retryFailedLoadStreams(reconcile = true) },
                                isStreamLoadError = true,
                            )
                        emit(emptyList())
                    }
            }

        private val autoPayNoticesFlow: Flow<List<SmartReminderEntity>> =
            autoPayStreamRetryTrigger.flatMapLatest {
                passbookDao
                    .observeReminders()
                    .onEach { failedLoadStreamsFlow.update { it - LoadStream.AUTOPAY_NOTICES } }
                    .distinctUntilChanged()
                    .catch { throwable ->
                        if (throwable is CancellationException) throw throwable
                        failedLoadStreamsFlow.update { it + LoadStream.AUTOPAY_NOTICES }
                        errorFlow.value =
                            RemindersErrorState(
                                message = "Unable to load AutoPay notices right now.",
                                messageRes = R.string.reminders_error_load_autopay,
                                retryAction = { retryFailedLoadStreams(reconcile = false) },
                                isStreamLoadError = true,
                            )
                        emit(emptyList())
                    }
            }

        private val mappedReminderSectionsFlow: Flow<MappedReminderSections> =
            combine(
                visibleRemindersFlow,
                coordinator.canScheduleExactAlarms,
                pendingCompletionIdsFlow,
            ) { reminders, canScheduleExactAlarms, pendingCompletionIds ->
                MappedReminderSections(
                    suggestedReminders =
                        reminders
                            .filter { it.reminder.status == ReminderStatus.SUGGESTED.name }
                            .map { bundle -> mapReminderCard(bundle, canScheduleExactAlarms, isSuggested = true) },
                    activeReminders =
                        reminders
                            .filter {
                                it.reminder.status == ReminderStatus.ACTIVE.name &&
                                    it.reminder.reminderId !in pendingCompletionIds
                            }.map { bundle -> mapReminderCard(bundle, canScheduleExactAlarms, isSuggested = false) },
                    completedReminders =
                        reminders
                            .filter { it.reminder.status == ReminderStatus.COMPLETED.name }
                            .sortedByDescending { it.reminder.updatedAtEpochMillis }
                            .map { bundle -> mapCompletedReminderCard(bundle) },
                )
            }.distinctUntilChanged()
                .flowOn(dispatcherProvider.io)

        private val mappedAttentionMessagesFlow =
            combine(
                failingScheduledMessagesFlow,
                contactsRefreshTrigger,
            ) { messages, _ ->
                lastObservedContactsPermission =
                    runCatching { contactsResolver.hasReadContactsPermission() }.getOrDefault(false)
                mapNeedsAttentionMessages(messages, contactsResolver, contactDisplayNameCache)
            }.distinctUntilChanged()
                .flowOn(dispatcherProvider.io)

        private val mappedAutoPayNoticesFlow =
            combine(
                autoPayNoticesFlow,
                isFinanceLockedFlow,
            ) { autoPayEntities, isFinanceLocked ->
                if (isFinanceLocked) emptyList() else autoPayEntities.map { it.toDomain() }
            }.distinctUntilChanged()
                .flowOn(dispatcherProvider.io)

        val uiState: StateFlow<RemindersUiState> =
            combine(
                mappedReminderSectionsFlow,
                mappedAttentionMessagesFlow,
                mappedAutoPayNoticesFlow,
                headerStateFlow,
                errorAndLoadStateFlow,
            ) { sections, attentionSms, autoPayNotices, headerState, errorAndLoad ->
                syncContactsPermissionIfChanged()
                val errorState = errorAndLoad.error
                RemindersUiState(
                    isLoading = false,
                    canScheduleExactAlarms = headerState.canScheduleExactAlarms,
                    isDirectBootReady = true,
                    armedDirectBootCount = headerState.armedDirectBootCount,
                    autoPayNotices = if (headerState.isFinanceLocked) emptyList() else autoPayNotices,
                    suggestedReminders = sections.suggestedReminders,
                    activeReminders = sections.activeReminders,
                    completedReminders = sections.completedReminders,
                    needsAttentionMessages = attentionSms,
                    isFinanceLocked = headerState.isFinanceLocked,
                    errorMessage = errorState?.message,
                    errorMessageRes = errorState?.messageRes,
                    canRetryError = errorState?.retryAction != null || errorAndLoad.hasLoadError,
                    hasLoadError = errorAndLoad.hasLoadError,
                )
            }.distinctUntilChanged()
                .stateIn(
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
            contactsRefreshTrigger.value += 1
            if (failedLoadStreamsFlow.value.isNotEmpty()) {
                errorFlow.value = null
                viewModelScope.launch {
                    retryFailedLoadStreams(reconcile = true)
                }
                return
            }
            runMutation("Could not refresh reminder schedules.", R.string.reminders_error_refresh) {
                coordinator.reconcileAll(ReconcileReason.FOREGROUND_RESUME)
            }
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

        fun onCreateReminder(
            title: String,
            reminderType: ReminderType,
            triggerEpochMillis: Long,
            providerName: String? = null,
            recurrenceRule: String? = null,
            alertOffsetsMillis: List<Long> = listOf(0L),
        ) {
            val trimmedTitle = title.trim()
            if (trimmedTitle.isEmpty()) return
            val normalizedRecurrenceRule = ReminderRecurrencePreset.normalizeRule(recurrenceRule)
            val resolvedTriggers =
                ReminderAlertOffsetMath.computeTriggerEpochMillisList(
                    eventEpochMillis = triggerEpochMillis,
                    offsetsMillis = alertOffsetsMillis,
                )
            val reminderId = UUID.randomUUID().toString().lowercase()
            runMutation("Could not save reminder.", R.string.reminders_error_save) {
                val now = System.currentTimeMillis()
                val primaryTrigger = resolvedTriggers.firstOrNull { it > now } ?: resolvedTriggers.first()
                coordinator.scheduleReminder(
                    reminderId = reminderId,
                    scheduleId = ReminderAlertOffsetMath.deterministicScheduleId(reminderId, primaryTrigger),
                    reminderType = reminderType,
                    title = trimmedTitle,
                    providerName = providerName?.trim()?.takeIf { it.isNotBlank() },
                    eventEpochMillis = triggerEpochMillis,
                    triggerEpochMillis = primaryTrigger,
                    nowEpochMillis = now,
                    recurrenceRule = normalizedRecurrenceRule,
                )
                if (resolvedTriggers.size > 1) {
                    persistReminderSchedulesAndReconcile(
                        reminderId = reminderId,
                        triggerEpochMillisList = resolvedTriggers,
                        nowEpochMillis = now,
                    )
                }
            }
        }

        fun onMarkReminderCompleted(reminderId: String) {
            pendingCompletionIdsFlow.update { it - reminderId }
            runMutation("Could not mark reminder as completed.", R.string.reminders_error_complete) {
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
            runMutation("Could not mark reminder as completed.", R.string.reminders_error_complete) {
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
            runMutation("Could not confirm suggested reminder.", R.string.reminders_error_confirm_suggested) {
                coordinator.confirmSuggestedReminder(reminderId)
            }
        }

        fun onDismissReminder(reminderId: String) {
            runMutation("Could not dismiss reminder.", R.string.reminders_error_dismiss) {
                coordinator.dismissReminder(reminderId)
            }
        }

        fun onReopenReminder(reminderId: String) {
            runMutation("Could not reopen reminder.", R.string.reminders_error_reopen) {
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
            runMutation("Could not restore suggested reminder.", R.string.reminders_error_restore_suggested) {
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
            runMutation("Could not delete reminder.", R.string.reminders_error_delete) {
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
            runMutation("Could not snooze reminder.", R.string.reminders_error_snooze) {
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
            runMutation("Could not undo snooze.", R.string.reminders_error_undo_snooze) {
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
            alertOffsetsMillis: List<Long>? = null,
        ) {
            val trimmedTitle = title.trim()
            if (trimmedTitle.isEmpty()) return
            val normalizedRecurrenceRule = ReminderRecurrencePreset.normalizeRule(recurrenceRule)
            runMutation("Could not update reminder.", R.string.reminders_error_update) {
                val existingBundle =
                    withContext(dispatcherProvider.io) {
                        reminderDao.getReminderWithSchedules(reminderId)
                    }
                val previouslyFiredTriggers: Map<Long, Pair<Long, Boolean>> =
                    existingBundle
                        ?.schedules
                        ?.mapNotNull { schedule ->
                            val firedAt = schedule.firedAtEpochMillis ?: return@mapNotNull null
                            schedule.triggerEpochMillis to (firedAt to schedule.firedInDirectBoot)
                        }?.toMap()
                        .orEmpty()
                val effectiveOffsets =
                    if (alertOffsetsMillis != null) {
                        ReminderAlertOffsetMath.normalizeOffsets(alertOffsetsMillis)
                    } else {
                        existingBundle?.let { existing ->
                            ReminderAlertOffsetMath.extractOffsetsFromSchedules(
                                eventEpochMillis = existing.reminder.eventEpochMillis,
                                triggerEpochMillisList = existing.schedules.map { it.triggerEpochMillis },
                            )
                        } ?: listOf(0L)
                    }
                coordinator.updateReminder(
                    reminderId = reminderId,
                    title = trimmedTitle,
                    reminderType = reminderType,
                    eventEpochMillis = triggerEpochMillis,
                    recurrenceRule = normalizedRecurrenceRule,
                )
                val resolvedTriggers =
                    ReminderAlertOffsetMath.computeTriggerEpochMillisList(
                        eventEpochMillis = triggerEpochMillis,
                        offsetsMillis = effectiveOffsets,
                    )
                if (
                    resolvedTriggers.size > 1 ||
                    resolvedTriggers.first() != triggerEpochMillis ||
                    resolvedTriggers.any { it in previouslyFiredTriggers }
                ) {
                    persistReminderSchedulesAndReconcile(
                        reminderId = reminderId,
                        triggerEpochMillisList = resolvedTriggers,
                        previouslyFiredTriggers = previouslyFiredTriggers,
                    )
                }
            }
        }

        private suspend fun persistReminderSchedulesAndReconcile(
            reminderId: String,
            triggerEpochMillisList: List<Long>,
            previouslyFiredTriggers: Map<Long, Pair<Long, Boolean>> = emptyMap(),
            nowEpochMillis: Long = System.currentTimeMillis(),
        ) {
            val exactAllowed = exactAlarmCapability.canScheduleExactAlarms()
            val hasFutureTrigger = triggerEpochMillisList.any { it > nowEpochMillis }
            val schedules =
                triggerEpochMillisList.map { trigger ->
                    val previousFire = previouslyFiredTriggers[trigger]
                    val firedAtEpochMillis =
                        when {
                            previousFire != null -> previousFire.first
                            hasFutureTrigger && trigger <= nowEpochMillis -> nowEpochMillis
                            else -> null
                        }
                    val firedInDirectBoot = previousFire?.second ?: false
                    ReminderScheduleEntity(
                        scheduleId = ReminderAlertOffsetMath.deterministicScheduleId(reminderId, trigger),
                        reminderId = reminderId,
                        triggerEpochMillis = trigger,
                        exactAlarmGranted = exactAllowed,
                        firedAtEpochMillis = firedAtEpochMillis,
                        firedInDirectBoot = firedInDirectBoot,
                        createdAtEpochMillis = nowEpochMillis,
                        updatedAtEpochMillis = nowEpochMillis,
                    )
                }
            withContext(dispatcherProvider.io) {
                reminderDao.deleteSchedulesForReminder(reminderId)
                reminderDao.upsertSchedules(schedules)
            }
            coordinator.reconcileAll(ReconcileReason.FOREGROUND_RESUME, nowEpochMillis = nowEpochMillis)
        }

        fun onRetryFailedSmsParts(scheduleUuid: String) {
            runMutation("Could not retry failed SMS parts.", R.string.reminders_error_retry_sms_parts) {
                radioDispatcher.retryFailedParts(scheduleUuid)
            }
        }

        fun onRetryLastError() {
            val pending = errorFlow.value
            if (pending != null) {
                val action = pending.retryAction ?: return
                if (pending.isStreamLoadError) {
                    errorFlow.value = null
                    viewModelScope.launch {
                        action()
                    }
                } else {
                    runMutation(pending.message, pending.messageRes, action)
                }
                return
            }
            if (failedLoadStreamsFlow.value.isNotEmpty()) {
                viewModelScope.launch {
                    retryFailedLoadStreams(reconcile = true)
                }
            }
        }

        private suspend fun retryFailedLoadStreams(reconcile: Boolean) {
            val failed = failedLoadStreamsFlow.value
            if (LoadStream.REMINDERS in failed || failed.isEmpty()) {
                remindersStreamRetryTrigger.update { it + 1 }
            }
            if (LoadStream.ATTENTION_SMS in failed || failed.isEmpty()) {
                attentionSmsStreamRetryTrigger.update { it + 1 }
            }
            if (LoadStream.AUTOPAY_NOTICES in failed || failed.isEmpty()) {
                autoPayStreamRetryTrigger.update { it + 1 }
            }
            if (reconcile) {
                runCatching {
                    coordinator.reconcileAll(ReconcileReason.FOREGROUND_RESUME)
                }.onFailure { throwable ->
                    if (throwable is CancellationException) throw throwable
                    if (errorFlow.value == null) {
                        errorFlow.value =
                            RemindersErrorState(
                                message = "Could not refresh reminder schedules.",
                                messageRes = R.string.reminders_error_refresh,
                                retryAction = { retryFailedLoadStreams(reconcile = true) },
                                isStreamLoadError = true,
                            )
                    }
                }
            }
        }

        fun onDismissError() {
            errorFlow.value = null
        }

        private fun runMutation(
            failureMessage: String,
            @StringRes failureMessageRes: Int? = null,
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
                            messageRes = failureMessageRes,
                            retryAction = action,
                        )
                }
            }
        }

        fun createRequestExactAlarmIntent(): Intent = exactAlarmCapability.createRequestExactAlarmIntent()

        companion object {
            const val DEFAULT_SNOOZE_DURATION_MILLIS = 3_600_000L
            const val MIN_SNOOZE_DURATION_MILLIS = 60_000L
            private val ATTENTION_MESSAGE_STATES =
                listOf(
                    ScheduledMessageState.NEEDS_ATTENTION.name,
                    ScheduledMessageState.FAILED.name,
                )
        }
    }

private fun mapNeedsAttentionMessages(
    messages: List<ScheduledMessageWithParts>,
    contactsResolver: ContactsResolver,
    contactDisplayNameCache: ContactDisplayNameCache,
) = run {
    val emissionContactCache = HashMap<String, String?>()
    messages
        .filter {
            it.message.state == ScheduledMessageState.NEEDS_ATTENTION.name ||
                it.message.state == ScheduledMessageState.FAILED.name
        }.map { bundle ->
            val resolvedDisplayName =
                contactsResolver.resolveDisplayNameCached(
                    address = bundle.message.recipientAddress,
                    displayNameCache = contactDisplayNameCache,
                    emissionCache = emissionContactCache,
                ) ?: bundle.message.recipientDisplayName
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
                formatDateTime = TelephonyTimeFormatters::formatDateTime,
                formatTimeOnly = TelephonyTimeFormatters::formatTimeOnly,
                fallbackOnBlankFailureReason = false,
            )
        }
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
    val candidateSchedules =
        bundle.schedules
            .filter { it.firedAtEpochMillis == null }
            .ifEmpty { bundle.schedules }
    val primarySchedule = candidateSchedules.minByOrNull { it.snoozedUntilMillis ?: it.triggerEpochMillis }
    val hydrated = bundle.schedules.any { it.firedInDirectBoot }
    val triggerTime = primarySchedule?.snoozedUntilMillis ?: primarySchedule?.triggerEpochMillis ?: reminder.eventEpochMillis
    val (modeSuffix, modeRes) =
        when {
            isSuggested -> "Confirm to enable alert" to R.string.reminders_mode_confirm_alert
            hydrated -> "Alert shown while locked" to R.string.reminders_mode_locked_alert
            !canScheduleExactAlarms || primarySchedule?.exactAlarmGranted == false ->
                "Approximate window (±10 min)" to R.string.reminders_mode_approximate
            else -> "Exact time" to R.string.reminders_mode_exact
        }
    val formattedTriggerTime = TelephonyTimeFormatters.formatDateTime(triggerTime)
    val (subtitle, subtitleDisplay) =
        buildReminderSubtitleWithDisplay(
            providerName = reminder.providerName,
            referenceCode = reminder.referenceCode,
            eventEpochMillis = reminder.eventEpochMillis,
            isSuggested = isSuggested,
        )
    return ReminderCardUiModel(
        reminderId = reminder.reminderId,
        reminderType = type,
        title = reminder.title,
        subtitle = subtitle,
        scheduleSummary = "$formattedTriggerTime · $modeSuffix",
        subtitleDisplay = subtitleDisplay,
        scheduleDisplay = ReminderScheduleDisplay.Active(formattedTriggerTime, modeRes),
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
        alertOffsetsMillis =
            ReminderAlertOffsetMath.extractOffsetsFromSchedules(
                eventEpochMillis = reminder.eventEpochMillis,
                triggerEpochMillisList = bundle.schedules.map { it.triggerEpochMillis },
            ),
    )
}

private fun mapCompletedReminderCard(bundle: ReminderWithSchedules): ReminderCardUiModel {
    val reminder = bundle.reminder
    val type = runCatching { ReminderType.valueOf(reminder.reminderType) }.getOrDefault(ReminderType.CUSTOM)
    val (completedLabel, completedRes) =
        if (type == ReminderType.BILL) {
            "Paid" to R.string.reminders_completed_paid
        } else {
            "Completed" to R.string.reminders_completed_done
        }
    val formattedUpdatedAt = TelephonyTimeFormatters.formatDateTime(reminder.updatedAtEpochMillis)
    val (subtitle, subtitleDisplay) =
        buildReminderSubtitleWithDisplay(
            providerName = reminder.providerName,
            referenceCode = reminder.referenceCode,
            eventEpochMillis = reminder.eventEpochMillis,
            isSuggested = false,
        )
    return ReminderCardUiModel(
        reminderId = reminder.reminderId,
        reminderType = type,
        title = reminder.title,
        subtitle = subtitle,
        scheduleSummary = "$completedLabel · $formattedUpdatedAt",
        subtitleDisplay = subtitleDisplay,
        scheduleDisplay = ReminderScheduleDisplay.Completed(completedRes, formattedUpdatedAt),
        providerName = reminder.providerName,
        amountPaise = reminder.amountPaise,
        eventEpochMillis = reminder.eventEpochMillis,
        triggerEpochMillis = reminder.eventEpochMillis,
        referenceCode = reminder.referenceCode,
        sourceMessageId = reminder.sourceMessageId,
        isCompleted = true,
        recurrenceRule = reminder.recurrenceRule,
        alertOffsetsMillis =
            ReminderAlertOffsetMath.extractOffsetsFromSchedules(
                eventEpochMillis = reminder.eventEpochMillis,
                triggerEpochMillisList = bundle.schedules.map { it.triggerEpochMillis },
            ),
    )
}

private fun buildReminderSubtitleWithDisplay(
    providerName: String?,
    referenceCode: String?,
    eventEpochMillis: Long,
    isSuggested: Boolean,
): Pair<String, ReminderSubtitleDisplay?> {
    if (isSuggested) {
        val formattedEvent = TelephonyTimeFormatters.formatDateTime(eventEpochMillis)
        return "Detected from SMS · $formattedEvent · Confirm to enable alert" to
            ReminderSubtitleDisplay.Suggested(formattedEvent)
    }
    val parts = listOfNotNull(providerName?.takeIf { it.isNotBlank() }, referenceCode?.takeIf { it.isNotBlank() })
    return if (parts.isEmpty()) {
        "Private local reminder" to ReminderSubtitleDisplay.PrivateLocal
    } else {
        parts.joinToString(" · ") to null
    }
}
