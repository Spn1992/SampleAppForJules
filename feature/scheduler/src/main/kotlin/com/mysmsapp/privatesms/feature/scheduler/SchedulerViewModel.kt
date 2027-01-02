package com.mysmsapp.privatesms.feature.scheduler

import android.content.Context
import android.content.Intent
import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.common.DefaultDispatcherProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageVaultGuard
import com.mysmsapp.privatesms.core.database.ScheduledMessageVaultMatcher
import com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.designsystem.component.NeedsAttentionMessageCardMapper
import com.mysmsapp.privatesms.core.designsystem.component.NeedsAttentionMessageInput
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleRecurrenceLabelFormatter
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendTimeCalculator
import com.mysmsapp.privatesms.core.designsystem.component.ScheduledMessagePartStatusInput
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.ContactDisplayNameCache
import com.mysmsapp.privatesms.core.telephony.ContactsPermissionRefreshTracker
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.core.telephony.TelephonyTimeFormatters
import com.mysmsapp.privatesms.core.telephony.resolveDisplayNamesBatchCached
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
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Provider

sealed interface SchedulerUndoAction {
    val scheduleUuid: String
    val token: Long
    val lockGeneration: Long

    data class Cancel(
        override val scheduleUuid: String,
        override val token: Long,
        override val lockGeneration: Long,
    ) : SchedulerUndoAction

    data class TogglePause(
        override val scheduleUuid: String,
        val restorePaused: Boolean,
        override val token: Long,
        override val lockGeneration: Long,
    ) : SchedulerUndoAction

    data class RestoreSkippedOccurrence(
        override val scheduleUuid: String,
        val priorScheduledForEpochMillis: Long,
        override val token: Long,
        override val lockGeneration: Long,
    ) : SchedulerUndoAction
}

sealed interface SchedulerUiEvent {
    data class ShowSnackbar(
        val message: SchedulerStatusMessage,
        val undoAction: SchedulerUndoAction? = null,
    ) : SchedulerUiEvent

    data object DismissActiveSnackbar : SchedulerUiEvent
}

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel
@Suppress("TooManyFunctions", "LongParameterList")
class SchedulerViewModel(
    internal val ledgerDao: ScheduledMessageLedgerDao,
    private val coordinator: DirectBootScheduleCoordinator,
    internal val radioDispatcher: ScheduledSmsRadioDispatcher,
    private val exactAlarmCapability: ExactAlarmCapability,
    internal val appContext: Context,
    private val contactsResolver: ContactsResolver = EmptyContactsResolver,
    internal val dispatcherProvider: DispatcherProvider = DefaultDispatcherProvider(),
    private val activeSimProvider: ActiveSimProvider = EmptyActiveSimProvider,
    internal val vaultAuthSessionManager: VaultAuthSessionManager? = null,
    private val vaultTrashDao: VaultTrashDao? = null,
    private val searchDebounceMillis: Long = DEFAULT_SEARCH_DEBOUNCE_MILLIS,
    private val onFilterEvaluated: (
        (
            query: String,
            statusFilter: SchedulerStatusFilter,
            threadName: String,
            durationNanos: Long,
        ) -> Unit
    )? = null,
    private val vaultMembershipResolver: VaultMembershipResolver? = null,
    private val savedStateHandle: SavedStateHandle = SavedStateHandle(),
    private val nowEpochMillisProvider: () -> Long = System::currentTimeMillis,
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
        vaultMembershipResolverProvider: Provider<VaultMembershipResolver>,
        savedStateHandle: SavedStateHandle,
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
        vaultMembershipResolver = vaultMembershipResolverProvider.get(),
        savedStateHandle = savedStateHandle,
    )

    internal val transientStatusMessage = MutableStateFlow<SchedulerStatusBannerState?>(null)
    internal val errorMessageState = MutableStateFlow<SchedulerErrorBannerState?>(null)
    internal val undoCoordinator =
        SchedulerUndoCoordinator(
            radioDispatcher = radioDispatcher,
            appContext = appContext,
            dispatcherProvider = dispatcherProvider,
            nowEpochMillisProvider = nowEpochMillisProvider,
        )
    val uiEvents: SharedFlow<SchedulerUiEvent> = undoCoordinator.uiEvents
    internal val retryingScheduleUuids = MutableStateFlow<Set<String>>(emptySet())
    private val streamRetryTrigger = MutableStateFlow(0)
    private val simRefreshTrigger = MutableStateFlow(0)
    private val searchQueryState = MutableStateFlow("")
    private val selectedStatusFilterState = MutableStateFlow(SchedulerStatusFilter.ALL)
    val searchQuery: StateFlow<String> = searchQueryState.asStateFlow()
    private val sheetStateController = SchedulerSheetStateController(savedStateHandle)
    val sheetHostState: StateFlow<SchedulerSheetHostState> = sheetStateController.hostState
    val actionSheetDraftState: StateFlow<SchedulerActionSheetDraftState?> = sheetStateController.draftState

    @Volatile
    private var lastLoadedMessages: List<ScheduledMessageWithParts> = emptyList()

    @Volatile
    private var streamLoadFailed: Boolean = false
    internal var lastFailedAction: (() -> Unit)? = null
    private val contactDisplayNameCache = ContactDisplayNameCache()
    private val contactsPermissionTracker =
        ContactsPermissionRefreshTracker(
            contactsResolver = contactsResolver,
            displayNameCache = contactDisplayNameCache,
        )
    internal val vaultGuard =
        ScheduledMessageVaultGuard(
            ledgerDao = ledgerDao,
            vaultAuthSessionManager = vaultAuthSessionManager,
            vaultTrashDao = vaultTrashDao,
            ioDispatcher = dispatcherProvider.io,
            vaultMembershipResolver = vaultMembershipResolver,
        )

    init {
        observeSecurityLockTransitions()
    }

    override fun onCleared() {
        super.onCleared()
        undoCoordinator.onCleared()
    }

    internal fun onSecurityLockTransition() {
        sheetStateController.clearAllSheets()
        transientStatusMessage.value = null
        undoCoordinator.onSecurityLockTransition()
    }

    internal fun isSecurityLocked(): Boolean {
        val authManager = vaultAuthSessionManager ?: return false
        if (authManager.vaultSessionMode.value == VaultSessionMode.UNLOCKED_DECOY) return true
        return (authManager.isAppLockEnabled.value || authManager.hasPinStorageReadError.value) &&
            !authManager.isAppUnlocked.value
    }

    internal fun emitStatusFeedback(
        banner: SchedulerStatusBannerState,
        undoAction: SchedulerUndoAction? = null,
    ) {
        transientStatusMessage.value = banner
        banner.statusDisplay?.let { display ->
            undoCoordinator.emitSnackbarEvent(display = display, undoAction = undoAction)
        }
    }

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

    private val visibilityFilterFlow: Flow<SchedulerVisibilityFilter> =
        combine(
            vaultGuard.isVaultLockedFlow,
            vaultGuard.vaultMembershipSnapshotFlow,
            undoCoordinator.hiddenCancelUuidsFlow,
        ) { isVaultLocked, vaultSnapshot, hiddenCancelUuids ->
            SchedulerVisibilityFilter(
                isVaultLocked = isVaultLocked,
                vaultSnapshot = vaultSnapshot,
                hiddenCancelUuids = hiddenCancelUuids,
            )
        }.distinctUntilChanged()

    private val baseSnapshotFlow: Flow<SchedulerResolvedSnapshot> =
        combine(
            observedMessages,
            coordinator.canScheduleExactAlarms,
            contactsPermissionTracker.refreshTrigger,
            visibilityFilterFlow,
        ) { streamState, canExact, _, visibilityFilter ->
            contactsPermissionTracker.recordCurrentPermission()
            val (rawMessages, isLoading, hasLoadError) =
                when (streamState) {
                    ObservedMessagesState.Loading -> Triple(lastLoadedMessages, true, false)
                    is ObservedMessagesState.Loaded -> Triple(streamState.messages, false, false)
                    is ObservedMessagesState.Error -> Triple(streamState.previousMessages, false, true)
                }
            val vaultFiltered =
                when {
                    !visibilityFilter.isVaultLocked -> rawMessages
                    visibilityFilter.vaultSnapshot == null -> emptyList()
                    rawMessages.isEmpty() -> rawMessages
                    else ->
                        ScheduledMessageVaultMatcher.filterNonVaulted(
                            messages = rawMessages,
                            snapshot = visibilityFilter.vaultSnapshot,
                        )
                }
            val messages =
                if (visibilityFilter.hiddenCancelUuids.isEmpty()) {
                    vaultFiltered
                } else {
                    vaultFiltered.filterNot { it.message.scheduleUuid in visibilityFilter.hiddenCancelUuids }
                }
            buildSchedulerResolvedSnapshot(
                allMessages = messages,
                canScheduleExactAlarms = canExact,
                isLoading = isLoading,
                hasLoadError = hasLoadError,
                contactsResolver = contactsResolver,
                contactDisplayNameCache = contactDisplayNameCache,
                resources = appContext.resources,
            )
        }.distinctUntilChanged()
            .flowOn(dispatcherProvider.io)

    private val filterCriteriaFlow: Flow<SchedulerFilterCriteria> =
        combine(
            searchQueryState.debounce { query ->
                if (query.isBlank()) 0L else searchDebounceMillis
            },
            selectedStatusFilterState,
        ) { query, statusFilter ->
            SchedulerFilterCriteria(
                query = query,
                statusFilter = statusFilter,
            )
        }.distinctUntilChanged()

    private val baseUiStateFlow: Flow<SchedulerUiState> =
        combine(
            baseSnapshotFlow,
            filterCriteriaFlow,
        ) { snapshot, criteria ->
            val callback = onFilterEvaluated
            if (callback != null) {
                val startNanos = System.nanoTime()
                val filteredState =
                    applySchedulerSearchAndFilter(
                        snapshot = snapshot,
                        searchQuery = criteria.query,
                        selectedStatusFilter = criteria.statusFilter,
                    )
                callback(
                    criteria.query,
                    criteria.statusFilter,
                    Thread.currentThread().name,
                    System.nanoTime() - startNanos,
                )
                filteredState
            } else {
                applySchedulerSearchAndFilter(
                    snapshot = snapshot,
                    searchQuery = criteria.query,
                    selectedStatusFilter = criteria.statusFilter,
                )
            }
        }.distinctUntilChanged()
            .flowOn(dispatcherProvider.default)

    private val actionOverlayFlow: Flow<SchedulerActionOverlayState> =
        combine(
            transientStatusMessage,
            errorMessageState,
            retryingScheduleUuids,
        ) { statusMsg, errorMsg, retryingUuids ->
            contactsPermissionTracker.syncPermissionIfChanged()
            SchedulerActionOverlayState(
                statusMessage = statusMsg,
                errorMessage = errorMsg,
                retryingScheduleUuids = retryingUuids,
            )
        }.flowOn(dispatcherProvider.io)

    val uiState: StateFlow<SchedulerUiState> =
        combine(
            baseUiStateFlow,
            coordinator.armedDirectBootCount,
            activeSimsFlow,
            actionOverlayFlow,
        ) { baseState, armedCount, availableSims, overlay ->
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

    fun onInitialSelectedScheduleUuid(scheduleUuid: String?) = sheetStateController.onInitialSelectedScheduleUuid(scheduleUuid)

    fun openActionSheet(scheduleUuid: String) = sheetStateController.openActionSheet(scheduleUuid)

    fun dismissActionSheet() = sheetStateController.dismissActionSheet()

    fun openInlineEdit(scheduleUuid: String) = sheetStateController.openInlineEdit(scheduleUuid)

    fun dismissInlineEdit() = sheetStateController.dismissInlineEdit()

    fun openNeedsAttentionSheet(scheduleUuid: String) = sheetStateController.openNeedsAttentionSheet(scheduleUuid)

    fun dismissNeedsAttentionSheet() = sheetStateController.dismissNeedsAttentionSheet()

    fun requestActionConfirmation(
        scheduleUuid: String,
        actionType: SchedulerPendingActionType,
    ) = sheetStateController.requestActionConfirmation(scheduleUuid, actionType)

    fun dismissActionConfirmation() = sheetStateController.dismissActionConfirmation()

    fun requestCancelConfirmation(scheduleUuid: String) = sheetStateController.requestCancelConfirmation(scheduleUuid)

    fun requestSendNowConfirmation(scheduleUuid: String) =
        sheetStateController.requestActionConfirmation(scheduleUuid, SchedulerPendingActionType.SEND_NOW)

    fun requestSkipNextConfirmation(scheduleUuid: String) =
        sheetStateController.requestActionConfirmation(scheduleUuid, SchedulerPendingActionType.SKIP_NEXT)

    fun dismissCancelConfirmation() = sheetStateController.dismissCancelConfirmation()

    fun onUpdateActionSheetDraft(draft: SchedulerActionSheetDraftState?) = sheetStateController.updateDraft(draft)

    fun onSearchQueryChange(query: String) {
        searchQueryState.value = query
    }

    fun onClearSearchQuery() {
        searchQueryState.value = ""
    }

    fun onSelectStatusFilter(filter: SchedulerStatusFilter) {
        selectedStatusFilterState.value = filter
    }

    fun onResetSearchAndFilters() {
        searchQueryState.value = ""
        selectedStatusFilterState.value = SchedulerStatusFilter.ALL
    }

    fun onForegroundResume() {
        simRefreshTrigger.value += 1
        contactsPermissionTracker.invalidateAndRefresh()
        runAction(
            errorMessageRes = R.string.scheduler_error_refresh,
            retry = { onForegroundResume() },
        ) {
            coordinator.reconcileAll(ReconcileReason.FOREGROUND_RESUME)
        }
    }

    fun onRetryFailedParts(scheduleUuid: String) {
        executeRetryFailedParts(scheduleUuid)
    }

    fun onCancelScheduledMessage(scheduleUuid: String) {
        executeCancelScheduledMessage(scheduleUuid)
    }

    fun onSendScheduledMessageNow(scheduleUuid: String) {
        executeSendScheduledMessageNow(scheduleUuid)
    }

    fun onSnoozeScheduledMessage(scheduleUuid: String) {
        executeSnoozeScheduledMessage(scheduleUuid)
    }

    fun onSkipNextOccurrence(scheduleUuid: String) {
        executeSkipNextOccurrence(scheduleUuid)
    }

    fun onTogglePauseScheduledMessage(
        scheduleUuid: String,
        pause: Boolean,
    ) {
        executeTogglePauseScheduledMessage(scheduleUuid = scheduleUuid, pause = pause)
    }

    fun onSnackbarDismissed(action: SchedulerUndoAction) {
        undoCoordinator.onSnackbarDismissed(action)
    }

    fun onUndoAction(action: SchedulerUndoAction) {
        if (!undoCoordinator.consumeUndoToken(action.token, action.lockGeneration)) return
        if (isSecurityLocked()) return
        runAction(
            errorMessageRes = R.string.scheduler_error_undo,
            retry = {},
        ) {
            if (isSecurityLocked()) return@runAction
            if (vaultGuard.isVaultLocked() && vaultGuard.isScheduleUuidVaulted(action.scheduleUuid)) return@runAction
            undoCoordinator.executeUndo(action)?.let(::emitStatusFeedback)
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
        recurrenceRule: String? = null,
        updateRecurrenceRule: Boolean = false,
        recurrenceEndEpochMillis: Long? = null,
        recurrenceMaxOccurrences: Int? = null,
        updateRecurrenceEndRules: Boolean = false,
        askBeforeSending: Boolean = false,
        updateAskBeforeSending: Boolean = false,
    ) {
        executeEditScheduledMessage(
            scheduleUuid = scheduleUuid,
            scheduledForEpochMillis = scheduledForEpochMillis,
            bodyText = bodyText,
            subId = subId,
            updateSubId = updateSubId,
            simLabel = simLabel,
            nowEpochMillis = nowEpochMillis,
            recurrenceRule = recurrenceRule,
            updateRecurrenceRule = updateRecurrenceRule,
            recurrenceEndEpochMillis = recurrenceEndEpochMillis,
            recurrenceMaxOccurrences = recurrenceMaxOccurrences,
            updateRecurrenceEndRules = updateRecurrenceEndRules,
            askBeforeSending = askBeforeSending,
            updateAskBeforeSending = updateAskBeforeSending,
        )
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

    @Suppress("LongParameterList")
    fun onDuplicateScheduledMessage(
        sourceScheduleUuid: String,
        scheduledForEpochMillis: Long,
        bodyText: String? = null,
        subId: Int? = null,
        updateSubId: Boolean = false,
        simLabel: String? = null,
        nowEpochMillis: Long = System.currentTimeMillis(),
        recurrenceRule: String? = null,
        updateRecurrenceRule: Boolean = false,
        recurrenceEndEpochMillis: Long? = null,
        recurrenceMaxOccurrences: Int? = null,
        updateRecurrenceEndRules: Boolean = false,
        askBeforeSending: Boolean = false,
        updateAskBeforeSending: Boolean = false,
    ) = duplicateScheduledMessage(
        DuplicateScheduledMessageRequest(
            sourceScheduleUuid = sourceScheduleUuid,
            scheduledForEpochMillis = scheduledForEpochMillis,
            bodyText = bodyText,
            subId = subId,
            updateSubId = updateSubId,
            simLabel = simLabel,
            nowEpochMillis = nowEpochMillis,
            recurrenceRule = recurrenceRule,
            updateRecurrenceRule = updateRecurrenceRule,
            recurrenceEndEpochMillis = recurrenceEndEpochMillis,
            recurrenceMaxOccurrences = recurrenceMaxOccurrences,
            updateRecurrenceEndRules = updateRecurrenceEndRules,
            askBeforeSending = askBeforeSending,
            updateAskBeforeSending = updateAskBeforeSending,
        ),
    )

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

    internal fun runAction(
        @StringRes errorMessageRes: Int,
        retry: () -> Unit,
        onFinally: () -> Unit = {},
        block: suspend () -> Unit,
    ) {
        val job =
            viewModelScope.launch {
                try {
                    withContext(dispatcherProvider.io) {
                        contactsPermissionTracker.syncPermissionIfChanged()
                    }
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

    companion object {
        const val DEFAULT_SEARCH_DEBOUNCE_MILLIS: Long = 150L
    }
}

internal data class SchedulerErrorBannerState(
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

private data class SchedulerActionOverlayState(
    val statusMessage: SchedulerStatusBannerState? = null,
    val errorMessage: SchedulerErrorBannerState? = null,
    val retryingScheduleUuids: Set<String> = emptySet(),
)

private data class SchedulerFilterCriteria(
    val query: String = "",
    val statusFilter: SchedulerStatusFilter = SchedulerStatusFilter.ALL,
)

private data class SchedulerVisibilityFilter(
    val isVaultLocked: Boolean,
    val vaultSnapshot: com.mysmsapp.privatesms.core.database.VaultMembershipSnapshot?,
    val hiddenCancelUuids: Set<String>,
)

@Suppress("LongParameterList", "LongMethod")
private fun SchedulerViewModel.executeEditScheduledMessage(
    scheduleUuid: String,
    scheduledForEpochMillis: Long,
    bodyText: String?,
    subId: Int?,
    updateSubId: Boolean,
    simLabel: String?,
    nowEpochMillis: Long,
    recurrenceRule: String?,
    updateRecurrenceRule: Boolean,
    recurrenceEndEpochMillis: Long?,
    recurrenceMaxOccurrences: Int?,
    updateRecurrenceEndRules: Boolean,
    askBeforeSending: Boolean = false,
    updateAskBeforeSending: Boolean = false,
) {
    if (scheduledForEpochMillis <= nowEpochMillis) {
        emitStatusFeedback(
            SchedulerStatusBannerState(
                fallbackMessage = appContext.getString(R.string.scheduler_status_choose_future_time),
                statusDisplay = SchedulerStatusMessage.ChooseFutureTime,
            ),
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
            recurrenceEndEpochMillis = recurrenceEndEpochMillis,
            recurrenceMaxOccurrences = recurrenceMaxOccurrences,
            updateRecurrenceEndRules = updateRecurrenceEndRules,
            askBeforeSending = askBeforeSending,
            updateAskBeforeSending = updateAskBeforeSending,
        )
    }
    viewModelScope.launch {
        val isVaulted =
            runCatching {
                vaultGuard.isVaultLocked() && vaultGuard.isScheduleUuidVaulted(scheduleUuid)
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
                    recurrenceEndEpochMillis = recurrenceEndEpochMillis,
                    recurrenceMaxOccurrences = recurrenceMaxOccurrences,
                    updateRecurrenceEndRules = updateRecurrenceEndRules,
                    askBeforeSending = askBeforeSending,
                    updateAskBeforeSending = updateAskBeforeSending,
                )
            }
        result
            .onSuccess { updated ->
                if (updated != null) {
                    onDismissError()
                    val formattedTime = TelephonyTimeFormatters.formatDateTime(scheduledForEpochMillis)
                    emitStatusFeedback(
                        SchedulerStatusBannerState(
                            fallbackMessage =
                                appContext.getString(R.string.scheduler_status_updated_format, formattedTime),
                            statusDisplay = SchedulerStatusMessage.UpdatedFor(formattedTime),
                        ),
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

@Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod")
private fun buildSchedulerResolvedSnapshot(
    allMessages: List<ScheduledMessageWithParts>,
    canScheduleExactAlarms: Boolean,
    isLoading: Boolean,
    hasLoadError: Boolean,
    contactsResolver: ContactsResolver,
    contactDisplayNameCache: ContactDisplayNameCache,
    resources: Resources,
): SchedulerResolvedSnapshot {
    val needsAttention = mutableListOf<ResolvedNeedsAttentionEntry>()
    val scheduled = mutableListOf<ResolvedQueueEntry>()
    val sent = mutableListOf<ResolvedQueueEntry>()
    val editableDetails = LinkedHashMap<String, ScheduledMessageActionSheetTarget>()
    val recipientsByMessage = allMessages.map { it.message.resolvedRecipients() }
    val allRecipientAddresses =
        buildList(allMessages.size) {
            for (index in allMessages.indices) {
                val resolvedRecipients = recipientsByMessage[index]
                if (resolvedRecipients.size > 1) {
                    addAll(resolvedRecipients)
                } else {
                    add(allMessages[index].message.recipientAddress)
                }
            }
        }
    val resolvedDisplayNames =
        contactsResolver.resolveDisplayNamesBatchCached(
            addresses = allRecipientAddresses,
            displayNameCache = contactDisplayNameCache,
        )

    for (index in allMessages.indices) {
        val bundle = allMessages[index]
        val state =
            runCatching { ScheduledMessageState.valueOf(bundle.message.state) }
                .getOrDefault(ScheduledMessageState.SCHEDULED)
        val orderedParts = bundle.orderedParts
        val totalParts = orderedParts.size.coerceAtLeast(1)
        val resolvedRecipients = recipientsByMessage[index]
        val groupRecipientCount = resolvedRecipients.size.coerceAtLeast(1)
        val attachmentCount = bundle.orderedAttachments.size.coerceAtLeast(bundle.message.attachmentCount)
        val recipientTitle =
            if (resolvedRecipients.size > 1) {
                resolvedRecipients
                    .joinToString(", ") { address ->
                        resolvedDisplayNames[address.trim()] ?: address
                    }.ifBlank { bundle.message.recipientDisplayName.ifBlank { bundle.message.recipientAddress } }
            } else {
                resolvedDisplayNames[bundle.message.recipientAddress.trim()]
                    ?: bundle.message.recipientDisplayName.ifBlank { bundle.message.recipientAddress }
            }
        val sentPartCount =
            orderedParts.count {
                it.state == ScheduledMessagePartState.SENT.name
            }
        val normalizedRecurrenceRule =
            ReminderRecurrenceCalculator.normalizeSupportedRule(bundle.message.recurrenceRule)
        val recurrenceBadgeLabel = formatRecurrenceBadgeLabel(normalizedRecurrenceRule, resources)
        val recurrenceProgressLabel =
            formatRecurrenceProgressLabel(
                normalizedRule = normalizedRecurrenceRule,
                completedCount = bundle.message.recurrenceCompletedCount ?: 0,
                maxOccurrences = bundle.message.recurrenceMaxOccurrences,
                endEpochMillis = bundle.message.recurrenceEndEpochMillis,
                resources = resources,
            )

        val rawRecipientAddresses =
            buildList {
                if (bundle.message.recipientAddress.isNotBlank()) {
                    add(bundle.message.recipientAddress)
                }
                for (address in resolvedRecipients) {
                    if (address.isNotBlank() && address != bundle.message.recipientAddress) {
                        add(address)
                    }
                }
            }
        val hasRecurrence = normalizedRecurrenceRule != null

        when (state) {
            ScheduledMessageState.NEEDS_ATTENTION,
            ScheduledMessageState.FAILED,
            -> {
                val formattedTime = TelephonyTimeFormatters.formatDateTime(bundle.message.scheduledForEpochMillis)
                needsAttention +=
                    ResolvedNeedsAttentionEntry(
                        uiModel =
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
                            ),
                        metadata =
                            buildSearchableMetadata(
                                bundle = bundle,
                                recipientTitle = recipientTitle,
                                rawRecipientAddresses = rawRecipientAddresses,
                                isPaused = false,
                                hasRecurrence = hasRecurrence,
                            ),
                    )
                editableDetails[bundle.message.scheduleUuid] =
                    buildActionSheetTarget(
                        bundle = bundle,
                        recipientTitle = recipientTitle,
                        scheduleSubtitle = formattedTime,
                        sentPartCount = sentPartCount,
                        normalizedRecurrenceRule = normalizedRecurrenceRule,
                        attachmentCount = attachmentCount,
                        groupRecipientCount = groupRecipientCount,
                        isPaused = false,
                        isPending = false,
                    )
            }

            ScheduledMessageState.SCHEDULED,
            ScheduledMessageState.AWAITING_CONFIRMATION,
            ScheduledMessageState.PAUSED,
            ScheduledMessageState.SENDING,
            -> {
                val formattedTime = TelephonyTimeFormatters.formatDateTime(bundle.message.scheduledForEpochMillis)
                val bodyPreview = normalizeBodyPreview(bundle.message.bodyText)
                val isPaused = state == ScheduledMessageState.PAUSED
                val isAwaitingConfirmation = state == ScheduledMessageState.AWAITING_CONFIRMATION
                val timingDisplay =
                    when {
                        state == ScheduledMessageState.SENDING -> ScheduledTimingDisplay.Sending(formattedTime)
                        isAwaitingConfirmation -> ScheduledTimingDisplay.AwaitingConfirmation(formattedTime)
                        isPaused -> ScheduledTimingDisplay.Paused(formattedTime)
                        !canScheduleExactAlarms || !bundle.message.exactAlarmGranted ->
                            ScheduledTimingDisplay.ApproximateWindow(formattedTime)
                        else -> ScheduledTimingDisplay.ExactTime(formattedTime)
                    }
                val timingLabel =
                    when (timingDisplay) {
                        is ScheduledTimingDisplay.Sending ->
                            resources.getString(R.string.scheduler_timing_sending_format, formattedTime)
                        is ScheduledTimingDisplay.AwaitingConfirmation ->
                            resources.getString(R.string.scheduler_timing_awaiting_confirmation_format, formattedTime)
                        is ScheduledTimingDisplay.Paused ->
                            resources.getString(R.string.scheduler_timing_paused_format, formattedTime)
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
                val canEditOrManage =
                    state == ScheduledMessageState.SCHEDULED ||
                        state == ScheduledMessageState.AWAITING_CONFIRMATION ||
                        state == ScheduledMessageState.PAUSED
                scheduled +=
                    ResolvedQueueEntry(
                        uiModel =
                            ScheduledQueueItemUiModel(
                                scheduleUuid = bundle.message.scheduleUuid,
                                recipientTitle = recipientTitle,
                                timingSubtitle = timingLabel,
                                bodyPreview = bodyPreview,
                                simBadgeLabel = bundle.message.simLabel,
                                recurrenceBadgeLabel = recurrenceBadgeLabel,
                                isEditable = canEditOrManage,
                                timingDisplay = timingDisplay,
                                isMms = bundle.message.isMms,
                                mmsSubject = bundle.message.mmsSubject,
                                attachmentCount = attachmentCount,
                                groupRecipientCount = groupRecipientCount,
                                recurrenceProgressLabel = recurrenceProgressLabel,
                                isPaused = isPaused,
                                isAwaitingConfirmation = isAwaitingConfirmation,
                                askBeforeSending = bundle.message.askBeforeSending,
                                subId = bundle.message.subId,
                                scheduledForEpochMillis = bundle.message.scheduledForEpochMillis,
                                recurrenceRule = normalizedRecurrenceRule,
                            ),
                        metadata =
                            buildSearchableMetadata(
                                bundle = bundle,
                                recipientTitle = recipientTitle,
                                rawRecipientAddresses = rawRecipientAddresses,
                                isPaused = isPaused,
                                hasRecurrence = hasRecurrence,
                            ),
                    )
                editableDetails[bundle.message.scheduleUuid] =
                    buildActionSheetTarget(
                        bundle = bundle,
                        recipientTitle = recipientTitle,
                        scheduleSubtitle = formattedTime,
                        sentPartCount = sentPartCount,
                        normalizedRecurrenceRule = normalizedRecurrenceRule,
                        attachmentCount = attachmentCount,
                        groupRecipientCount = groupRecipientCount,
                        isPaused = isPaused,
                        isPending = canEditOrManage,
                        isAwaitingConfirmation = isAwaitingConfirmation,
                    )
            }

            ScheduledMessageState.SENT -> {
                val formattedSentTime = TelephonyTimeFormatters.formatDateTime(bundle.message.updatedAtEpochMillis)
                sent +=
                    ResolvedQueueEntry(
                        uiModel =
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
                                subId = bundle.message.subId,
                                scheduledForEpochMillis = bundle.message.scheduledForEpochMillis,
                                recurrenceRule = normalizedRecurrenceRule,
                            ),
                        metadata =
                            buildSearchableMetadata(
                                bundle = bundle,
                                recipientTitle = recipientTitle,
                                rawRecipientAddresses = rawRecipientAddresses,
                                isPaused = false,
                                hasRecurrence = false,
                            ),
                    )
                editableDetails[bundle.message.scheduleUuid] =
                    buildActionSheetTarget(
                        bundle = bundle,
                        recipientTitle = recipientTitle,
                        scheduleSubtitle = formattedSentTime,
                        sentPartCount = sentPartCount,
                        normalizedRecurrenceRule = normalizedRecurrenceRule,
                        attachmentCount = attachmentCount,
                        groupRecipientCount = groupRecipientCount,
                        isPaused = false,
                        isPending = false,
                        isSentHistory = true,
                    )
            }
        }
    }

    return SchedulerResolvedSnapshot(
        isLoading = isLoading,
        hasLoadError = hasLoadError,
        canScheduleExactAlarms = canScheduleExactAlarms,
        needsAttentionEntries = needsAttention,
        scheduledEntries = scheduled,
        sentEntries = sent,
        editableDetailsByUuid = editableDetails,
    )
}

private fun buildSearchableMetadata(
    bundle: ScheduledMessageWithParts,
    recipientTitle: String,
    rawRecipientAddresses: List<String>,
    isPaused: Boolean,
    hasRecurrence: Boolean,
): SearchableMetadata =
    SearchableMetadata(
        recipientTitle = recipientTitle,
        rawRecipientAddresses = rawRecipientAddresses,
        bodyText = bundle.message.bodyText,
        mmsSubject = bundle.message.mmsSubject,
        isPaused = isPaused,
        hasRecurrence = hasRecurrence,
    )

@Suppress("LongParameterList")
private fun buildActionSheetTarget(
    bundle: ScheduledMessageWithParts,
    recipientTitle: String,
    scheduleSubtitle: String,
    sentPartCount: Int,
    normalizedRecurrenceRule: String?,
    attachmentCount: Int,
    groupRecipientCount: Int,
    isPaused: Boolean,
    isPending: Boolean,
    isSentHistory: Boolean = false,
    isAwaitingConfirmation: Boolean = false,
): ScheduledMessageActionSheetTarget =
    ScheduledMessageActionSheetTarget(
        scheduleUuid = bundle.message.scheduleUuid,
        recipientTitle = recipientTitle,
        scheduleSubtitle = scheduleSubtitle,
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
        recurrenceEndEpochMillis = bundle.message.recurrenceEndEpochMillis,
        recurrenceMaxOccurrences = bundle.message.recurrenceMaxOccurrences,
        recurrenceCompletedCount = bundle.message.recurrenceCompletedCount ?: 0,
        isPaused = isPaused,
        isPending = isPending,
        isSentHistory = isSentHistory,
        isAwaitingConfirmation = isAwaitingConfirmation,
        askBeforeSending = bundle.message.askBeforeSending,
    )

private val SCHEDULER_WHITESPACE_REGEX = Regex("\\s+")

private fun normalizeBodyPreview(bodyText: String): String = bodyText.trim().replace(SCHEDULER_WHITESPACE_REGEX, " ")

internal fun formatRecurrenceBadgeLabel(
    normalizedRule: String?,
    resources: Resources,
): String? = ScheduleRecurrenceLabelFormatter.formatBadge(normalizedRule, resources)

private fun formatRecurrenceProgressLabel(
    normalizedRule: String?,
    completedCount: Int,
    maxOccurrences: Int?,
    endEpochMillis: Long?,
    resources: Resources,
): String? {
    if (normalizedRule == null) return null
    val hasMax = maxOccurrences != null && maxOccurrences > 0
    val hasEndDate = endEpochMillis != null && endEpochMillis > 0L
    return when {
        hasMax && hasEndDate -> {
            val formattedDate = ScheduleSendTimeCalculator.formatDateOnly(endEpochMillis)
            resources.getString(
                R.string.scheduler_recurrence_progress_and_end_format,
                completedCount,
                maxOccurrences,
                formattedDate,
            )
        }
        hasMax ->
            resources.getString(
                R.string.scheduler_recurrence_progress_count_format,
                completedCount,
                maxOccurrences,
            )
        hasEndDate -> {
            val formattedDate = ScheduleSendTimeCalculator.formatDateOnly(endEpochMillis)
            resources.getString(R.string.scheduler_recurrence_ends_on_format, formattedDate)
        }
        else -> null
    }
}
