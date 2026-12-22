package com.mysmsapp.privatesms.feature.reminders

import android.content.Intent
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.common.DefaultDispatcherProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
import com.mysmsapp.privatesms.core.database.ReminderWithSchedules
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageVaultMatcher
import com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts
import com.mysmsapp.privatesms.core.database.SmartReminderEntity
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.designsystem.component.NeedsAttentionMessageCardMapper
import com.mysmsapp.privatesms.core.designsystem.component.NeedsAttentionMessageInput
import com.mysmsapp.privatesms.core.designsystem.component.ScheduledMessagePartStatusInput
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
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
import kotlinx.coroutines.channels.Channel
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
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Provider

sealed interface RemindersUiEvent {
    data class CompletedRemindersCleared(
        val count: Int,
    ) : RemindersUiEvent

    data class ClearCompletedFailed(
        @StringRes val messageRes: Int,
    ) : RemindersUiEvent
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
@Suppress("LongParameterList", "TooManyFunctions", "LargeClass")
class RemindersViewModel(
    private val reminderDao: ReminderScheduleDao,
    private val ledgerDao: ScheduledMessageLedgerDao,
    private val passbookDao: PassbookDao,
    private val coordinator: DirectBootScheduleCoordinator,
    private val radioDispatcher: ScheduledSmsRadioDispatcher,
    private val exactAlarmCapability: ExactAlarmCapability,
    private val financeAuthSessionManager: FinanceAuthSessionManager,
    private val contactsResolver: ContactsResolver = EmptyContactsResolver,
    private val dispatcherProvider: DispatcherProvider = DefaultDispatcherProvider(),
    private val vaultAuthSessionManager: VaultAuthSessionManager? = null,
    private val vaultTrashDao: VaultTrashDao? = null,
) : ViewModel() {
    @Inject
    constructor(
        reminderDao: ReminderScheduleDao,
        ledgerDao: ScheduledMessageLedgerDao,
        passbookDao: PassbookDao,
        coordinator: DirectBootScheduleCoordinator,
        radioDispatcher: ScheduledSmsRadioDispatcher,
        exactAlarmCapability: ExactAlarmCapability,
        financeAuthSessionManager: FinanceAuthSessionManager,
        contactsResolver: ContactsResolver,
        dispatcherProvider: DispatcherProvider,
        vaultAuthSessionManager: VaultAuthSessionManager,
        vaultTrashDaoProvider: Provider<VaultTrashDao>,
    ) : this(
        reminderDao = reminderDao,
        ledgerDao = ledgerDao,
        passbookDao = passbookDao,
        coordinator = coordinator,
        radioDispatcher = radioDispatcher,
        exactAlarmCapability = exactAlarmCapability,
        financeAuthSessionManager = financeAuthSessionManager,
        contactsResolver = contactsResolver,
        dispatcherProvider = dispatcherProvider,
        vaultAuthSessionManager = vaultAuthSessionManager,
        vaultTrashDao = vaultTrashDaoProvider.get(),
    )

    private val contactDisplayNameCache = ContactDisplayNameCache()

    @Volatile
    private var lastObservedContactsPermission: Boolean? = null

    private enum class LoadStream {
        REMINDERS,
        ATTENTION_SMS,
        AUTOPAY_NOTICES,
    }

    private data class RemindersErrorState(
        @StringRes val messageRes: Int,
        val retryAction: (suspend () -> Unit)? = null,
        val onFailure: (() -> Unit)? = null,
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

    private data class StagedSnooze(
        val reminderId: String,
        val snoozeDurationMillis: Long,
        val previewSnoozedUntilMillis: Long,
    )

    private data class RemindersHeaderState(
        val canScheduleExactAlarms: Boolean,
        val armedDirectBootCount: Int,
        val isFinanceLocked: Boolean,
        val searchQuery: String,
        val isClearingCompleted: Boolean,
    )

    private val errorFlow = MutableStateFlow<RemindersErrorState?>(null)
    private val failedLoadStreamsFlow = MutableStateFlow<Set<LoadStream>>(emptySet())
    private val remindersStreamRetryTrigger = MutableStateFlow(0)
    private val attentionSmsStreamRetryTrigger = MutableStateFlow(0)
    private val autoPayStreamRetryTrigger = MutableStateFlow(0)
    private val pendingCompletionIdsFlow = MutableStateFlow<Set<String>>(emptySet())
    private val pendingSnoozeFlow = MutableStateFlow<Map<String, StagedSnooze>>(emptyMap())
    private val contactsRefreshTrigger = MutableStateFlow(0)
    private val searchQueryFlow = MutableStateFlow("")
    private val isClearingCompletedFlow = MutableStateFlow(false)
    internal var currentTimeMillisProvider: () -> Long = System::currentTimeMillis
    private val currentTimeMillisFlow = MutableStateFlow(currentTimeMillisProvider())
    private val uiEventsChannel = Channel<RemindersUiEvent>(Channel.BUFFERED)
    val uiEvents: Flow<RemindersUiEvent> = uiEventsChannel.receiveAsFlow()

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
            searchQueryFlow,
            isClearingCompletedFlow,
        ) { canExact, armedCount, isFinanceLocked, searchQuery, isClearingCompleted ->
            RemindersHeaderState(
                canScheduleExactAlarms = canExact,
                armedDirectBootCount = armedCount,
                isFinanceLocked = isFinanceLocked,
                searchQuery = searchQuery,
                isClearingCompleted = isClearingCompleted,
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
            pendingSnoozeFlow,
            currentTimeMillisFlow,
        ) { reminders, canScheduleExactAlarms, pendingCompletionIds, pendingSnoozes, nowEpochMillis ->
            MappedReminderSections(
                suggestedReminders =
                    reminders
                        .filter { it.reminder.status == ReminderStatus.SUGGESTED.name }
                        .map { bundle ->
                            mapReminderCard(
                                bundle = bundle,
                                canScheduleExactAlarms = canScheduleExactAlarms,
                                isSuggested = true,
                                nowEpochMillis = nowEpochMillis,
                            )
                        },
                activeReminders =
                    reminders
                        .filter {
                            it.reminder.status == ReminderStatus.ACTIVE.name &&
                                it.reminder.reminderId !in pendingCompletionIds
                        }.map { bundle ->
                            mapReminderCard(
                                bundle = bundle,
                                canScheduleExactAlarms = canScheduleExactAlarms,
                                isSuggested = false,
                                nowEpochMillis = nowEpochMillis,
                                stagedSnoozePreviewMillis =
                                    pendingSnoozes[bundle.reminder.reminderId]?.previewSnoozedUntilMillis,
                            )
                        },
                completedReminders =
                    reminders
                        .filter { it.reminder.status == ReminderStatus.COMPLETED.name }
                        .sortedByDescending { it.reminder.updatedAtEpochMillis }
                        .map { bundle -> mapCompletedReminderCard(bundle) },
            )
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

    private val mappedAttentionMessagesFlow =
        combine(
            failingScheduledMessagesFlow,
            contactsRefreshTrigger,
            isVaultLockedFlow,
            vaultedThreadsFlow,
        ) { messages, _, isVaultLocked, vaultedThreads ->
            lastObservedContactsPermission =
                runCatching { contactsResolver.hasReadContactsPermission() }.getOrDefault(false)
            if (isVaultLocked && vaultedThreads == null) {
                emptyList()
            } else {
                mapNeedsAttentionMessages(
                    messages = messages,
                    contactsResolver = contactsResolver,
                    contactDisplayNameCache = contactDisplayNameCache,
                    vaultedThreads = if (isVaultLocked) vaultedThreads.orEmpty() else emptyList(),
                    isVaultLocked = isVaultLocked,
                )
            }
        }.distinctUntilChanged()
            .flowOn(dispatcherProvider.io)

    private val mappedAutoPayNoticesFlow =
        combine(
            autoPayNoticesFlow,
            isFinanceLockedFlow,
        ) { autoPayEntities, isFinanceLocked ->
            if (isFinanceLocked) {
                emptyList()
            } else {
                autoPayEntities.map { it.toDomain() }
            }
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
            val query = headerState.searchQuery
            val filteredActiveReminders = sections.activeReminders.filter { it.matchesSearchQuery(query) }
            val activeBills = filteredActiveReminders.filter { it.reminderType == ReminderType.BILL }
            val unpaidBillsTotalPaise =
                activeBills.sumOf { bill -> bill.amountPaise?.takeIf { it > 0L } ?: 0L }
            val overdueBillsCount = activeBills.count { it.isOverdue }
            RemindersUiState(
                isLoading = false,
                canScheduleExactAlarms = headerState.canScheduleExactAlarms,
                isDirectBootReady = true,
                armedDirectBootCount = headerState.armedDirectBootCount,
                searchQuery = query,
                isClearingCompleted = headerState.isClearingCompleted,
                autoPayNotices =
                    if (headerState.isFinanceLocked) {
                        emptyList()
                    } else {
                        autoPayNotices.filter { it.matchesSearchQuery(query) }
                    },
                suggestedReminders = sections.suggestedReminders.filter { it.matchesSearchQuery(query) },
                activeReminders = filteredActiveReminders,
                completedReminders = sections.completedReminders.filter { it.matchesSearchQuery(query) },
                unpaidBillsTotalPaise = unpaidBillsTotalPaise,
                unpaidBillsCount = activeBills.size,
                overdueBillsCount = overdueBillsCount,
                needsAttentionMessages = attentionSms,
                isFinanceLocked = headerState.isFinanceLocked,
                errorMessage = null,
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
        currentTimeMillisFlow.value = currentTimeMillisProvider()
        contactDisplayNameCache.clear()
        contactsRefreshTrigger.value += 1
        if (failedLoadStreamsFlow.value.isNotEmpty()) {
            errorFlow.value = null
            viewModelScope.launch {
                retryFailedLoadStreams(reconcile = true)
            }
            return
        }
        runMutation(R.string.reminders_error_refresh) {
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
        runMutation(R.string.reminders_error_save) {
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
        pendingSnoozeFlow.update { it - reminderId }
        runMutation(R.string.reminders_error_complete) {
            coordinator.markReminderCompleted(reminderId)
        }
    }

    fun onStageReminderCompletion(reminderId: String) {
        pendingSnoozeFlow.update { it - reminderId }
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
        runMutation(R.string.reminders_error_complete) {
            reminderIds.forEach { id ->
                coordinator.markReminderCompleted(id)
            }
        }
    }

    fun onStageReminderSnooze(
        reminderId: String,
        snoozeDurationMillis: Long = DEFAULT_SNOOZE_DURATION_MILLIS,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        val effectiveDuration = snoozeDurationMillis.coerceAtLeast(MIN_SNOOZE_DURATION_MILLIS)
        val staged =
            StagedSnooze(
                reminderId = reminderId,
                snoozeDurationMillis = effectiveDuration,
                previewSnoozedUntilMillis = nowEpochMillis + effectiveDuration,
            )
        val previous = pendingSnoozeFlow.getAndUpdate { mapOf(reminderId to staged) } - reminderId
        if (previous.isNotEmpty()) {
            commitStagedSnoozes(previous.values)
        }
    }

    fun onCancelStagedReminderSnooze(reminderId: String) {
        pendingSnoozeFlow.update { it - reminderId }
    }

    fun onCommitStagedReminderSnooze(reminderId: String) {
        var toCommit: StagedSnooze? = null
        pendingSnoozeFlow.update { current ->
            val staged = current[reminderId]
            if (staged != null) {
                toCommit = staged
                current - reminderId
            } else {
                current
            }
        }
        toCommit?.let { commitStagedSnoozes(listOf(it)) }
    }

    fun flushStagedSnoozes() {
        val toCommit = pendingSnoozeFlow.getAndUpdate { emptyMap() }
        if (toCommit.isNotEmpty()) {
            commitStagedSnoozes(toCommit.values)
        }
    }

    private fun commitStagedSnoozes(stagedSnoozes: Collection<StagedSnooze>) {
        runMutation(R.string.reminders_error_snooze) {
            stagedSnoozes.forEach { staged ->
                coordinator.snoozeReminder(staged.reminderId, staged.snoozeDurationMillis)
            }
        }
    }

    override fun onCleared() {
        val completionsToCommit = pendingCompletionIdsFlow.getAndUpdate { emptySet() }
        val snoozesToCommit = pendingSnoozeFlow.getAndUpdate { emptyMap() }.values
        if (completionsToCommit.isNotEmpty() || snoozesToCommit.isNotEmpty()) {
            CoroutineScope(SupervisorJob() + dispatcherProvider.io).launch {
                completionsToCommit.forEach { id ->
                    runCatching { coordinator.markReminderCompleted(id) }
                }
                snoozesToCommit.forEach { staged ->
                    runCatching {
                        coordinator.snoozeReminder(staged.reminderId, staged.snoozeDurationMillis)
                    }
                }
            }
        }
        super.onCleared()
    }

    fun onConfirmSuggestedReminder(reminderId: String) {
        runMutation(R.string.reminders_error_confirm_suggested) {
            coordinator.confirmSuggestedReminder(reminderId)
        }
    }

    fun onDismissReminder(reminderId: String) {
        pendingSnoozeFlow.update { it - reminderId }
        runMutation(R.string.reminders_error_dismiss) {
            coordinator.dismissReminder(reminderId)
        }
    }

    fun onReopenReminder(reminderId: String) {
        runMutation(R.string.reminders_error_reopen) {
            val now = currentTimeMillisProvider()
            coordinator.reopenReminder(
                reminderId = reminderId,
                nowEpochMillis = now,
            )
        }
    }

    fun onRestoreSuggestedReminder(reminderId: String) {
        runMutation(R.string.reminders_error_restore_suggested) {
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

    fun onSearchQueryChange(query: String) {
        searchQueryFlow.value = query
    }

    fun onDeleteReminder(reminderId: String) {
        pendingSnoozeFlow.update { it - reminderId }
        runMutation(R.string.reminders_error_delete) {
            coordinator.dismissReminder(reminderId)
            withContext(dispatcherProvider.io) {
                reminderDao.deleteSchedulesForReminder(reminderId)
            }
        }
    }

    fun onClearCompletedReminders() {
        if (!isClearingCompletedFlow.compareAndSet(false, true)) return
        val querySnapshot = searchQueryFlow.value.trim()
        runMutation(
            failureMessageRes = R.string.reminders_error_clear_completed,
            onFailure = {
                uiEventsChannel.trySend(
                    RemindersUiEvent.ClearCompletedFailed(R.string.reminders_error_clear_completed),
                )
            },
        ) {
            isClearingCompletedFlow.value = true
            try {
                val clearedCount =
                    if (querySnapshot.isEmpty()) {
                        coordinator.dismissCompletedReminders()
                    } else {
                        dismissMatchingCompletedReminders(querySnapshot)
                    }
                if (clearedCount > 0) {
                    uiEventsChannel.trySend(RemindersUiEvent.CompletedRemindersCleared(clearedCount))
                }
            } finally {
                isClearingCompletedFlow.value = false
            }
        }
    }

    private suspend fun dismissMatchingCompletedReminders(query: String): Int {
        val matchingIds =
            withContext(dispatcherProvider.io) {
                reminderDao
                    .getCompletedRemindersWithSchedules()
                    .filter { bundle -> mapCompletedReminderCard(bundle).matchesSearchQuery(query) }
                    .map { bundle -> bundle.reminder.reminderId }
            }
        for (reminderId in matchingIds) {
            coordinator.dismissReminder(reminderId)
            withContext(dispatcherProvider.io) {
                reminderDao.deleteSchedulesForReminder(reminderId)
            }
        }
        return matchingIds.size
    }

    fun onSnoozeReminder(
        reminderId: String,
        snoozeDurationMillis: Long = DEFAULT_SNOOZE_DURATION_MILLIS,
    ) {
        pendingSnoozeFlow.update { it - reminderId }
        runMutation(R.string.reminders_error_snooze) {
            coordinator.snoozeReminder(reminderId, snoozeDurationMillis)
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
        pendingSnoozeFlow.update { it - reminderId }
        val normalizedRecurrenceRule = ReminderRecurrencePreset.normalizeRule(recurrenceRule)
        runMutation(R.string.reminders_error_update) {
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
        runMutation(R.string.reminders_error_retry_sms_parts) {
            if (isVaultLocked() && isScheduleUuidVaulted(scheduleUuid)) return@runMutation
            radioDispatcher.retryFailedParts(scheduleUuid)
        }
    }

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
                runMutation(pending.messageRes, pending.onFailure, action)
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
        @StringRes failureMessageRes: Int,
        onFailure: (() -> Unit)? = null,
        action: suspend () -> Unit,
    ) {
        viewModelScope.launch {
            runCatching {
                action()
            }.onSuccess {
                errorFlow.value = null
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
                onFailure?.invoke()
                errorFlow.value =
                    RemindersErrorState(
                        messageRes = failureMessageRes,
                        retryAction = action,
                        onFailure = onFailure,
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

@JvmOverloads
private fun mapNeedsAttentionMessages(
    messages: List<ScheduledMessageWithParts>,
    contactsResolver: ContactsResolver,
    contactDisplayNameCache: ContactDisplayNameCache,
    vaultedThreads: List<VaultedThreadEntity> = emptyList(),
    isVaultLocked: Boolean = true,
) = run {
    val emissionContactCache = HashMap<String, String?>()
    val visibleMessages =
        if (isVaultLocked && vaultedThreads.isNotEmpty()) {
            ScheduledMessageVaultMatcher.filterNonVaulted(messages, vaultedThreads)
        } else {
            messages
        }
    visibleMessages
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

private fun resolvePrimarySchedule(bundle: ReminderWithSchedules): ReminderScheduleEntity? =
    bundle.schedules
        .filter { it.firedAtEpochMillis == null }
        .ifEmpty { bundle.schedules }
        .minByOrNull { it.snoozedUntilMillis ?: it.triggerEpochMillis }

private fun mapReminderCard(
    bundle: ReminderWithSchedules,
    canScheduleExactAlarms: Boolean,
    isSuggested: Boolean,
    nowEpochMillis: Long,
    stagedSnoozePreviewMillis: Long? = null,
): ReminderCardUiModel {
    val reminder = bundle.reminder
    val type = runCatching { ReminderType.valueOf(reminder.reminderType) }.getOrDefault(ReminderType.CUSTOM)
    val primarySchedule = resolvePrimarySchedule(bundle)
    val hydrated = stagedSnoozePreviewMillis == null && bundle.schedules.any { it.firedInDirectBoot }
    val triggerTime =
        stagedSnoozePreviewMillis
            ?: primarySchedule?.snoozedUntilMillis
            ?: primarySchedule?.triggerEpochMillis
            ?: reminder.eventEpochMillis
    val modeRes =
        resolveReminderModeRes(
            isSuggested = isSuggested,
            hydrated = hydrated,
            canScheduleExactAlarms = canScheduleExactAlarms,
            exactAlarmGranted = primarySchedule?.exactAlarmGranted,
        )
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
        scheduleSummary = "",
        subtitleDisplay = subtitleDisplay,
        scheduleDisplay = ReminderScheduleDisplay.Active(formattedTriggerTime, modeRes),
        hydratedFromDirectBoot = hydrated,
        providerName = reminder.providerName,
        amountPaise = reminder.amountPaise,
        eventEpochMillis = reminder.eventEpochMillis,
        triggerEpochMillis = triggerTime,
        referenceCode = reminder.referenceCode,
        sourceMessageId = reminder.sourceMessageId,
        isOverdue = !isSuggested && type == ReminderType.BILL && reminder.eventEpochMillis in 1L until nowEpochMillis,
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

private fun resolveReminderModeRes(
    isSuggested: Boolean,
    hydrated: Boolean,
    canScheduleExactAlarms: Boolean,
    exactAlarmGranted: Boolean?,
): Int =
    when {
        isSuggested -> R.string.reminders_mode_confirm_alert
        hydrated -> R.string.reminders_mode_locked_alert
        !canScheduleExactAlarms || exactAlarmGranted == false -> R.string.reminders_mode_approximate
        else -> R.string.reminders_mode_exact
    }

private fun mapCompletedReminderCard(bundle: ReminderWithSchedules): ReminderCardUiModel {
    val reminder = bundle.reminder
    val type = runCatching { ReminderType.valueOf(reminder.reminderType) }.getOrDefault(ReminderType.CUSTOM)
    val isPaidViaPassbook = type == ReminderType.BILL && !reminder.matchedTransactionId.isNullOrBlank()
    val completedRes =
        when {
            isPaidViaPassbook -> R.string.reminders_completed_paid_via_passbook
            type == ReminderType.BILL -> R.string.reminders_completed_paid
            else -> R.string.reminders_completed_done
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
        scheduleSummary = "",
        subtitleDisplay = subtitleDisplay,
        scheduleDisplay = ReminderScheduleDisplay.Completed(completedRes, formattedUpdatedAt),
        providerName = reminder.providerName,
        amountPaise = reminder.amountPaise,
        eventEpochMillis = reminder.eventEpochMillis,
        triggerEpochMillis = reminder.eventEpochMillis,
        referenceCode = reminder.referenceCode,
        sourceMessageId = reminder.sourceMessageId,
        matchedTransactionId = reminder.matchedTransactionId,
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
        return "" to ReminderSubtitleDisplay.Suggested(formattedEvent)
    }
    val parts = listOfNotNull(providerName?.takeIf { it.isNotBlank() }, referenceCode?.takeIf { it.isNotBlank() })
    return if (parts.isEmpty()) {
        "" to ReminderSubtitleDisplay.PrivateLocal
    } else {
        parts.joinToString(" · ") to null
    }
}

private fun ReminderCardUiModel.matchesSearchQuery(rawQuery: String): Boolean {
    val normalizedQuery = rawQuery.trim()
    if (normalizedQuery.isEmpty()) return true
    return matchesSearchFields(
        query = normalizedQuery,
        title = title,
        provider = providerName,
        referenceCode = referenceCode,
        amountPaise = amountPaise,
    )
}

private fun SmartReminderItem.matchesSearchQuery(rawQuery: String): Boolean {
    val normalizedQuery = rawQuery.trim()
    if (normalizedQuery.isEmpty()) return true
    return matchesSearchFields(
        query = normalizedQuery,
        title = title,
        provider = provider,
        referenceCode = umnOrMandateRef,
        amountPaise = amountPaise,
    )
}

@Suppress("ReturnCount")
private fun matchesSearchFields(
    query: String,
    title: String,
    provider: String?,
    referenceCode: String?,
    amountPaise: Long?,
): Boolean {
    if (title.contains(query, ignoreCase = true)) return true
    if (provider?.contains(query, ignoreCase = true) == true) return true
    if (referenceCode?.contains(query, ignoreCase = true) == true) return true
    if (amountPaise != null) {
        val formattedAmount = InrCurrencyFormatter.formatRupeesFromPaise(amountPaise)
        if (formattedAmount.contains(query, ignoreCase = true)) return true
        val ungroupedAmount = formattedAmount.replace(",", "")
        if (ungroupedAmount.contains(query, ignoreCase = true)) return true
    }
    return false
}
