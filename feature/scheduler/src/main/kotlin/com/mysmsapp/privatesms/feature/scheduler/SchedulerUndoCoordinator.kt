package com.mysmsapp.privatesms.feature.scheduler

import android.content.Context
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import com.mysmsapp.privatesms.core.telephony.TelephonyTimeFormatters
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

internal class SchedulerUndoCoordinator(
    private val radioDispatcher: ScheduledSmsRadioDispatcher,
    private val appContext: Context,
    private val dispatcherProvider: DispatcherProvider,
    private val nowEpochMillisProvider: () -> Long,
) {
    private val uiEventsInternal = MutableSharedFlow<SchedulerUiEvent>(extraBufferCapacity = 16)
    val uiEvents: SharedFlow<SchedulerUiEvent> = uiEventsInternal.asSharedFlow()

    private val pendingCancelUuids = MutableStateFlow<Set<String>>(emptySet())
    private val committingCancelUuids = MutableStateFlow<Set<String>>(emptySet())
    private val undoTokenSequence = AtomicLong(0L)
    private val lockGeneration = AtomicLong(0L)
    private val activeUndoTokens: MutableSet<Long> = Collections.newSetFromMap(ConcurrentHashMap())
    private val pendingCancelTokens = ConcurrentHashMap<String, Long>()
    private val commitScope = CoroutineScope(SupervisorJob() + dispatcherProvider.io)

    val hiddenCancelUuidsFlow: Flow<Set<String>> =
        combine(pendingCancelUuids, committingCancelUuids) { pending, committing ->
            pending + committing
        }.distinctUntilChanged()

    val hasEventSubscribers: Boolean
        get() = uiEventsInternal.subscriptionCount.value > 0

    val currentLockGeneration: Long
        get() = lockGeneration.get()

    fun issueUndoToken(): Long =
        undoTokenSequence.incrementAndGet().also { token ->
            activeUndoTokens.add(token)
        }

    fun consumeUndoToken(
        token: Long,
        expectedLockGeneration: Long,
    ): Boolean {
        if (expectedLockGeneration != lockGeneration.get()) return false
        return activeUndoTokens.remove(token)
    }

    fun emitSnackbarEvent(
        display: SchedulerStatusMessage,
        undoAction: SchedulerUndoAction? = null,
    ) {
        uiEventsInternal.tryEmit(
            SchedulerUiEvent.ShowSnackbar(
                message = display,
                undoAction = undoAction,
            ),
        )
    }

    fun onSecurityLockTransition() {
        lockGeneration.incrementAndGet()
        activeUndoTokens.clear()
        uiEventsInternal.tryEmit(SchedulerUiEvent.DismissActiveSnackbar)
        val toCommit = pendingCancelTokens.keys.toList()
        pendingCancelTokens.clear()
        pendingCancelUuids.value = emptySet()
        toCommit.forEach(::commitSinglePendingCancellation)
    }

    fun onCleared() {
        activeUndoTokens.clear()
        val toCommit = pendingCancelTokens.keys.toList()
        pendingCancelTokens.clear()
        pendingCancelUuids.value = emptySet()
        toCommit.forEach(::commitSinglePendingCancellation)
    }

    suspend fun beginPendingCancel(scheduleUuid: String): SchedulerUndoAction.Cancel? {
        if (scheduleUuid in pendingCancelUuids.value || scheduleUuid in committingCancelUuids.value) {
            return null
        }
        pendingCancelUuids.update { it + scheduleUuid }
        var suppressed = false
        try {
            suppressed =
                radioDispatcher.suppressTriggerForPendingCancel(
                    scheduleUuid = scheduleUuid,
                    nowEpochMillis = nowEpochMillisProvider(),
                )
        } finally {
            if (!suppressed) {
                pendingCancelUuids.update { it - scheduleUuid }
            }
        }
        if (!suppressed) {
            return null
        }
        val token = issueUndoToken()
        pendingCancelTokens[scheduleUuid] = token
        return SchedulerUndoAction.Cancel(
            scheduleUuid = scheduleUuid,
            token = token,
            lockGeneration = lockGeneration.get(),
        )
    }

    fun onSnackbarDismissed(action: SchedulerUndoAction) {
        activeUndoTokens.remove(action.token)
        if (action is SchedulerUndoAction.Cancel) {
            val removed = pendingCancelTokens.remove(action.scheduleUuid, action.token)
            if (removed) {
                commitSinglePendingCancellation(action.scheduleUuid)
            }
        }
    }

    suspend fun executeUndo(action: SchedulerUndoAction): SchedulerStatusBannerState? =
        when (action) {
            is SchedulerUndoAction.Cancel -> executePendingCancelUndo(action)
            is SchedulerUndoAction.TogglePause ->
                executeTogglePauseUndo(
                    action = action,
                    radioDispatcher = radioDispatcher,
                    appContext = appContext,
                )
            is SchedulerUndoAction.RestoreSkippedOccurrence ->
                executeSkipOccurrenceUndo(
                    action = action,
                    radioDispatcher = radioDispatcher,
                    appContext = appContext,
                    nowEpochMillis = nowEpochMillisProvider(),
                )
        }

    private suspend fun executePendingCancelUndo(action: SchedulerUndoAction.Cancel): SchedulerStatusBannerState? {
        val removed = pendingCancelTokens.remove(action.scheduleUuid, action.token)
        if (!removed) return null
        pendingCancelUuids.update { it - action.scheduleUuid }
        val restored =
            radioDispatcher.restoreTriggerFromPendingCancel(
                scheduleUuid = action.scheduleUuid,
                nowEpochMillis = nowEpochMillisProvider(),
            )
        return if (restored) {
            SchedulerStatusBannerState(
                fallbackMessage = appContext.getString(R.string.scheduler_status_cancel_restored),
                statusDisplay = SchedulerStatusMessage.CancelRestored,
            )
        } else {
            null
        }
    }

    private fun commitSinglePendingCancellation(scheduleUuid: String) {
        pendingCancelUuids.update { it - scheduleUuid }
        committingCancelUuids.update { it + scheduleUuid }
        commitScope.launch {
            try {
                runCatching {
                    radioDispatcher.cancelScheduledMessage(scheduleUuid)
                }
            } finally {
                committingCancelUuids.update { it - scheduleUuid }
            }
        }
    }
}

private suspend fun executeTogglePauseUndo(
    action: SchedulerUndoAction.TogglePause,
    radioDispatcher: ScheduledSmsRadioDispatcher,
    appContext: Context,
): SchedulerStatusBannerState? =
    if (action.restorePaused) {
        val paused = radioDispatcher.pauseScheduledMessage(action.scheduleUuid)
        paused?.let {
            SchedulerStatusBannerState(
                fallbackMessage = appContext.getString(R.string.scheduler_status_paused),
                statusDisplay = SchedulerStatusMessage.Paused,
            )
        }
    } else {
        val resumed = radioDispatcher.resumeScheduledMessage(action.scheduleUuid)
        resumed?.let {
            val formattedTime =
                TelephonyTimeFormatters.formatDateTime(it.message.scheduledForEpochMillis)
            SchedulerStatusBannerState(
                fallbackMessage =
                    appContext.getString(R.string.scheduler_status_resumed_format, formattedTime),
                statusDisplay = SchedulerStatusMessage.ResumedFor(formattedTime),
            )
        }
    }

private suspend fun executeSkipOccurrenceUndo(
    action: SchedulerUndoAction.RestoreSkippedOccurrence,
    radioDispatcher: ScheduledSmsRadioDispatcher,
    appContext: Context,
    nowEpochMillis: Long,
): SchedulerStatusBannerState? {
    if (action.priorScheduledForEpochMillis <= nowEpochMillis) {
        return SchedulerStatusBannerState(
            fallbackMessage = appContext.getString(R.string.scheduler_status_skip_undo_elapsed),
            statusDisplay = SchedulerStatusMessage.SkipUndoTimeElapsed,
        )
    }
    val restored =
        radioDispatcher.updateScheduledMessage(
            scheduleUuid = action.scheduleUuid,
            scheduledForEpochMillis = action.priorScheduledForEpochMillis,
            nowEpochMillis = nowEpochMillis,
        )
    return restored?.let {
        val formattedTime =
            TelephonyTimeFormatters.formatDateTime(it.message.scheduledForEpochMillis)
        SchedulerStatusBannerState(
            fallbackMessage =
                appContext.getString(R.string.scheduler_status_skip_restored_format, formattedTime),
            statusDisplay = SchedulerStatusMessage.SkipRestored(formattedTime),
        )
    }
}

internal fun SchedulerViewModel.observeSecurityLockTransitions() {
    var wasUnlocked = !vaultGuard.isVaultLocked()
    viewModelScope.launch {
        vaultGuard.isVaultLockedFlow.collect { isLocked ->
            if (isLocked && wasUnlocked) {
                onSecurityLockTransition()
            }
            wasUnlocked = !isLocked
        }
    }
    vaultAuthSessionManager?.let { authManager ->
        viewModelScope.launch {
            authManager.vaultSessionMode.collect { mode ->
                if (mode == VaultSessionMode.UNLOCKED_DECOY) {
                    onSecurityLockTransition()
                }
            }
        }
        viewModelScope.launch {
            combine(
                authManager.isAppLockEnabled,
                authManager.hasPinStorageReadError,
                authManager.isAppUnlocked,
            ) { enabled, hasReadError, isUnlocked ->
                (enabled || hasReadError) && !isUnlocked
            }.distinctUntilChanged().collect { isAppLocked ->
                if (isAppLocked) {
                    onSecurityLockTransition()
                }
            }
        }
    }
}

internal fun SchedulerViewModel.executeRetryFailedParts(scheduleUuid: String) {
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
        if (vaultGuard.isVaultLocked() && vaultGuard.isScheduleUuidVaulted(scheduleUuid)) return@runAction
        radioDispatcher.retryFailedParts(scheduleUuid)
        emitStatusFeedback(
            SchedulerStatusBannerState(
                fallbackMessage = appContext.getString(R.string.scheduler_status_retrying_failed_parts),
                statusDisplay = SchedulerStatusMessage.RetryingFailedParts,
            ),
        )
    }
}

internal fun SchedulerViewModel.executeCancelScheduledMessage(scheduleUuid: String) {
    val deferCommit = undoCoordinator.hasEventSubscribers
    runAction(
        errorMessageRes = R.string.scheduler_error_cancel,
        retry = { onCancelScheduledMessage(scheduleUuid) },
    ) {
        if (isSecurityLocked()) return@runAction
        if (vaultGuard.isVaultLocked() && vaultGuard.isScheduleUuidVaulted(scheduleUuid)) return@runAction
        if (!deferCommit) {
            val cancelled = radioDispatcher.cancelScheduledMessage(scheduleUuid)
            if (cancelled) {
                emitStatusFeedback(
                    SchedulerStatusBannerState(
                        fallbackMessage = appContext.getString(R.string.scheduler_status_cancelled),
                        statusDisplay = SchedulerStatusMessage.Cancelled,
                    ),
                )
            }
            return@runAction
        }
        val undoAction = undoCoordinator.beginPendingCancel(scheduleUuid) ?: return@runAction
        emitStatusFeedback(
            banner =
                SchedulerStatusBannerState(
                    fallbackMessage = appContext.getString(R.string.scheduler_status_cancelled),
                    statusDisplay = SchedulerStatusMessage.Cancelled,
                ),
            undoAction = undoAction,
        )
    }
}

internal fun SchedulerViewModel.executeSendScheduledMessageNow(scheduleUuid: String) {
    runAction(
        errorMessageRes = R.string.scheduler_error_send_now,
        retry = { onSendScheduledMessageNow(scheduleUuid) },
    ) {
        if (vaultGuard.isVaultLocked() && vaultGuard.isScheduleUuidVaulted(scheduleUuid)) return@runAction
        radioDispatcher.confirmScheduledMessage(scheduleUuid)
        emitStatusFeedback(
            SchedulerStatusBannerState(
                fallbackMessage = appContext.getString(R.string.scheduler_status_sending_now),
                statusDisplay = SchedulerStatusMessage.SendingNow,
            ),
        )
    }
}

internal fun SchedulerViewModel.executeSnoozeScheduledMessage(scheduleUuid: String) {
    runAction(
        errorMessageRes = R.string.scheduler_error_snooze,
        retry = { onSnoozeScheduledMessage(scheduleUuid) },
    ) {
        if (vaultGuard.isVaultLocked() && vaultGuard.isScheduleUuidVaulted(scheduleUuid)) return@runAction
        val snoozed = radioDispatcher.snoozeScheduledMessage(scheduleUuid) ?: return@runAction
        val formattedTime = TelephonyTimeFormatters.formatDateTime(snoozed.message.scheduledForEpochMillis)
        emitStatusFeedback(
            SchedulerStatusBannerState(
                fallbackMessage = appContext.getString(R.string.scheduler_status_snoozed_format, formattedTime),
                statusDisplay = SchedulerStatusMessage.SnoozedFor(formattedTime),
            ),
        )
    }
}

internal fun SchedulerViewModel.executeSkipNextOccurrence(scheduleUuid: String) {
    runAction(
        errorMessageRes = R.string.scheduler_error_skip_next,
        retry = { onSkipNextOccurrence(scheduleUuid) },
    ) {
        if (vaultGuard.isVaultLocked() && vaultGuard.isScheduleUuidVaulted(scheduleUuid)) return@runAction
        val priorEpochMillis =
            withContext(dispatcherProvider.io) {
                ledgerDao.getWithParts(scheduleUuid)?.message?.scheduledForEpochMillis
            }
        val updated = radioDispatcher.skipNextRecurringOccurrence(scheduleUuid)
        if (updated != null) {
            val formattedTime = TelephonyTimeFormatters.formatDateTime(updated.message.scheduledForEpochMillis)
            val undoAction =
                priorEpochMillis?.let { prior ->
                    SchedulerUndoAction.RestoreSkippedOccurrence(
                        scheduleUuid = scheduleUuid,
                        priorScheduledForEpochMillis = prior,
                        token = undoCoordinator.issueUndoToken(),
                        lockGeneration = undoCoordinator.currentLockGeneration,
                    )
                }
            emitStatusFeedback(
                banner =
                    SchedulerStatusBannerState(
                        fallbackMessage =
                            appContext.getString(R.string.scheduler_status_skipped_next_format, formattedTime),
                        statusDisplay = SchedulerStatusMessage.SkippedNext(formattedTime),
                    ),
                undoAction = undoAction,
            )
        } else {
            emitStatusFeedback(
                SchedulerStatusBannerState(
                    fallbackMessage = appContext.getString(R.string.scheduler_status_skip_blocked_end),
                    statusDisplay = SchedulerStatusMessage.SkipBlockedByEndRule,
                ),
            )
        }
    }
}

internal fun SchedulerViewModel.executeTogglePauseScheduledMessage(
    scheduleUuid: String,
    pause: Boolean,
) {
    runAction(
        errorMessageRes = R.string.scheduler_error_pause_resume,
        retry = { onTogglePauseScheduledMessage(scheduleUuid, pause) },
    ) {
        if (vaultGuard.isVaultLocked() && vaultGuard.isScheduleUuidVaulted(scheduleUuid)) return@runAction
        if (pause) {
            val paused = radioDispatcher.pauseScheduledMessage(scheduleUuid)
            if (paused != null) {
                emitStatusFeedback(
                    banner =
                        SchedulerStatusBannerState(
                            fallbackMessage = appContext.getString(R.string.scheduler_status_paused),
                            statusDisplay = SchedulerStatusMessage.Paused,
                        ),
                    undoAction =
                        SchedulerUndoAction.TogglePause(
                            scheduleUuid = scheduleUuid,
                            restorePaused = false,
                            token = undoCoordinator.issueUndoToken(),
                            lockGeneration = undoCoordinator.currentLockGeneration,
                        ),
                )
            }
        } else {
            val resumed = radioDispatcher.resumeScheduledMessage(scheduleUuid)
            if (resumed != null) {
                val formattedTime =
                    TelephonyTimeFormatters.formatDateTime(resumed.message.scheduledForEpochMillis)
                emitStatusFeedback(
                    banner =
                        SchedulerStatusBannerState(
                            fallbackMessage =
                                appContext.getString(R.string.scheduler_status_resumed_format, formattedTime),
                            statusDisplay = SchedulerStatusMessage.ResumedFor(formattedTime),
                        ),
                    undoAction =
                        SchedulerUndoAction.TogglePause(
                            scheduleUuid = scheduleUuid,
                            restorePaused = true,
                            token = undoCoordinator.issueUndoToken(),
                            lockGeneration = undoCoordinator.currentLockGeneration,
                        ),
                )
            }
        }
    }
}
