package com.mysmsapp.privatesms.core.common

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * Snapshot pairing an active delayed-send payload [payload] with its immutable countdown [state].
 */
data class PendingSendDelayEntry<T>(
    val payload: T,
    val state: SendDelayCountdownState,
)

/**
 * Outcome of invoking [SendDelayCountdownCoordinator.flushOnExit].
 */
enum class SendDelayExitAction {
    /** No pending delayed send was active. */
    NONE,

    /** An unpaused countdown was claimed and handed to the exit-safe send callback. */
    FLUSHED_SEND,

    /** A paused countdown was claimed without transmitting SMS; draft preservation was scheduled. */
    PRESERVED_PAUSED_DRAFT,
}

/**
 * Callbacks invoked by [SendDelayCountdownCoordinator] on state transitions and exit handling.
 */
class SendDelayCountdownCallbacks<T>(
    val onEntryChanged: (PendingSendDelayEntry<T>?) -> Unit,
    val onCountdownExpired: (T) -> Unit,
    val onSendNow: (T) -> Unit = onCountdownExpired,
    val onFlushSendOnExit: suspend (T) -> Unit,
    val onPreservePausedDraftOnExit: suspend (T) -> Unit = {},
)

/**
 * Shared generic coordinator owning the single atomic pending entry (payload [T] plus
 * [SendDelayCountdownState]) for Send Delay countdowns across conversation reply and compose flows.
 *
 * All transitions (`start`, `startDeferred`, `togglePause`, `extend`, `cancel`, `sendNow`,
 * `flushOnExit`, and countdown expiry) operate atomically on the same state cell so UI state and
 * the single-claim token can never diverge and rapid concurrent calls can never transmit twice.
 */
class SendDelayCountdownCoordinator<T>(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val callbacks: SendDelayCountdownCallbacks<T>,
    private val tickMillisProvider: () -> Long = { DEFAULT_SMS_SEND_DELAY_TICK_MS },
) {
    private data class InternalEntry<T>(
        val tokenId: Long,
        val payload: T,
        val state: SendDelayCountdownState?,
    ) {
        fun toPublicOrNull(): PendingSendDelayEntry<T>? = state?.let { PendingSendDelayEntry(payload = payload, state = it) }
    }

    private val nextTokenId = AtomicLong(0L)
    private val internalEntry = MutableStateFlow<InternalEntry<T>?>(null)

    @Volatile
    private var countdownJob: Job? = null

    /**
     * `true` when either a countdown is active or a deferred delay-preference lookup is in flight.
     */
    val hasPending: Boolean
        get() = internalEntry.value != null

    /**
     * Current active countdown entry, or `null` when idle or still resolving a deferred delay.
     */
    val activeEntry: PendingSendDelayEntry<T>?
        get() = internalEntry.value?.toPublicOrNull()

    /**
     * Starts a new countdown for [payload] with [delaySeconds] (coerced to at least 1 second),
     * replacing any prior active countdown.
     */
    fun start(
        payload: T,
        delaySeconds: Int,
    ): PendingSendDelayEntry<T> {
        countdownJob?.cancel()
        val safeDelay = delaySeconds.coerceAtLeast(1)
        val state =
            SendDelayCountdownState(
                remainingSeconds = safeDelay,
                totalSeconds = safeDelay,
                isPaused = false,
                extensionCount = 0,
            )
        val tokenId = nextTokenId.incrementAndGet()
        val entry = InternalEntry(tokenId = tokenId, payload = payload, state = state)
        internalEntry.value = entry
        val publicEntry = PendingSendDelayEntry(payload = payload, state = state)
        callbacks.onEntryChanged(publicEntry)
        countdownJob =
            scope.launch {
                runCountdownLoop(tokenId)
            }
        return publicEntry
    }

    /**
     * Stages [payload] atomically while [resolveDelaySeconds] runs asynchronously.
     *
     * If [resolveDelaySeconds] returns `> 0` and the staged entry has not been claimed by
     * [sendNow], [cancel], or [flushOnExit], transitions atomically into an active countdown.
     * If it returns `<= 0` and the staged entry is still unclaimed, atomically claims it and
     * invokes [onImmediateDispatch].
     */
    fun startDeferred(
        payload: T,
        resolveDelaySeconds: suspend () -> Int,
        onCountdownStarting: (delaySeconds: Int) -> Unit = {},
        onImmediateDispatch: (payload: T) -> Unit,
    ) {
        countdownJob?.cancel()
        val tokenId = nextTokenId.incrementAndGet()
        val staged = InternalEntry(tokenId = tokenId, payload = payload, state = null)
        internalEntry.value = staged
        countdownJob =
            scope.launch {
                val resolvedDelay = resolveDelaySeconds()
                if (resolvedDelay > 0) {
                    val state =
                        SendDelayCountdownState(
                            remainingSeconds = resolvedDelay,
                            totalSeconds = resolvedDelay,
                            isPaused = false,
                            extensionCount = 0,
                        )
                    val active = staged.copy(state = state)
                    if (!internalEntry.compareAndSet(staged, active)) return@launch
                    onCountdownStarting(resolvedDelay)
                    callbacks.onEntryChanged(PendingSendDelayEntry(payload = payload, state = state))
                    runCountdownLoop(tokenId)
                } else {
                    if (!internalEntry.compareAndSet(staged, null)) return@launch
                    countdownJob = null
                    callbacks.onEntryChanged(null)
                    onImmediateDispatch(payload)
                }
            }
    }

    /**
     * Atomically toggles `isPaused` on the active countdown entry. Pausing cancels the tick loop;
     * resuming restarts it from the preserved remaining seconds.
     */
    fun togglePause(): PendingSendDelayEntry<T>? {
        var toggled: InternalEntry<T>? = null
        while (true) {
            val current = internalEntry.value ?: return null
            val currentState = current.state ?: return null
            if (currentState.remainingSeconds <= 0) return null
            val nextState = currentState.togglePause()
            val updated = current.copy(state = nextState)
            if (internalEntry.compareAndSet(current, updated)) {
                toggled = updated
                break
            }
        }
        val entry = toggled ?: return null
        val publicEntry = entry.toPublicOrNull() ?: return null
        if (publicEntry.state.isPaused) {
            countdownJob?.cancel()
            countdownJob = null
            callbacks.onEntryChanged(publicEntry)
        } else {
            callbacks.onEntryChanged(publicEntry)
            countdownJob?.cancel()
            countdownJob =
                scope.launch {
                    runCountdownLoop(entry.tokenId)
                }
        }
        return publicEntry
    }

    /**
     * Atomically extends the active countdown by [extraSeconds] (capped at
     * [MAX_SMS_SEND_DELAY_SECONDS]) while preserving its paused/running state.
     */
    fun extend(extraSeconds: Int = SEND_DELAY_EXTEND_SECONDS): PendingSendDelayEntry<T>? {
        if (extraSeconds <= 0) return null
        var extended: InternalEntry<T>? = null
        while (true) {
            val current = internalEntry.value ?: return null
            val currentState = current.state ?: return null
            val nextState = currentState.extend(extraSeconds)
            val updated = current.copy(state = nextState)
            if (internalEntry.compareAndSet(current, updated)) {
                extended = updated
                break
            }
        }
        val publicEntry = extended?.toPublicOrNull() ?: return null
        callbacks.onEntryChanged(publicEntry)
        return publicEntry
    }

    /**
     * Atomically claims and cancels any pending entry without transmitting.
     */
    fun cancel(): T? {
        val claimed = internalEntry.getAndUpdate { null } ?: return null
        countdownJob?.cancel()
        countdownJob = null
        callbacks.onEntryChanged(null)
        return claimed.payload
    }

    /**
     * Atomically claims any pending entry (whether running, paused, or staging) and dispatches it
     * immediately via [SendDelayCountdownCallbacks.onSendNow].
     */
    fun sendNow(): T? {
        val claimed = internalEntry.getAndUpdate { null } ?: return null
        countdownJob?.cancel()
        countdownJob = null
        callbacks.onEntryChanged(null)
        callbacks.onSendNow(claimed.payload)
        return claimed.payload
    }

    /**
     * Atomically claims any pending entry on screen exit, thread switch, or ViewModel disposal.
     *
     * - If `state.isPaused` is `false` (or entry was staging): invokes
     *   [SendDelayCountdownCallbacks.onFlushSendOnExit] on `SupervisorJob() + ioDispatcher`.
     * - If `state.isPaused` is `true`: skips SMS transmission and invokes
     *   [SendDelayCountdownCallbacks.onPreservePausedDraftOnExit] on
     *   `SupervisorJob() + ioDispatcher`.
     */
    fun flushOnExit(): SendDelayExitAction {
        val claimed = internalEntry.getAndUpdate { null } ?: return SendDelayExitAction.NONE
        countdownJob?.cancel()
        countdownJob = null
        callbacks.onEntryChanged(null)
        val isPaused = claimed.state?.isPaused == true
        return if (isPaused) {
            CoroutineScope(SupervisorJob() + ioDispatcher).launch {
                callbacks.onPreservePausedDraftOnExit(claimed.payload)
            }
            SendDelayExitAction.PRESERVED_PAUSED_DRAFT
        } else {
            CoroutineScope(SupervisorJob() + ioDispatcher).launch {
                callbacks.onFlushSendOnExit(claimed.payload)
            }
            SendDelayExitAction.FLUSHED_SEND
        }
    }

    private sealed interface TickOutcome<out T> {
        data object Stop : TickOutcome<Nothing>

        data class Ticked<T>(
            val entry: PendingSendDelayEntry<T>,
        ) : TickOutcome<T>

        data class Expired<T>(
            val payload: T,
        ) : TickOutcome<T>
    }

    private suspend fun runCountdownLoop(tokenId: Long) {
        while (isRunningToken(tokenId)) {
            delay(tickMillisProvider())
            when (val outcome = applyTick(tokenId)) {
                TickOutcome.Stop -> return
                is TickOutcome.Ticked -> callbacks.onEntryChanged(outcome.entry)
                is TickOutcome.Expired -> {
                    countdownJob = null
                    callbacks.onEntryChanged(null)
                    callbacks.onCountdownExpired(outcome.payload)
                    return
                }
            }
        }
    }

    private fun isRunningToken(tokenId: Long): Boolean {
        val current = internalEntry.value ?: return false
        val state = current.state ?: return false
        return current.tokenId == tokenId && !state.isPaused && state.remainingSeconds > 0
    }

    private fun applyTick(tokenId: Long): TickOutcome<T> {
        while (true) {
            val current = internalEntry.value ?: return TickOutcome.Stop
            val currentState = current.state ?: return TickOutcome.Stop
            if (current.tokenId != tokenId || currentState.isPaused) return TickOutcome.Stop
            val ticked = currentState.tick()
            if (ticked.remainingSeconds <= 0) {
                if (internalEntry.compareAndSet(current, null)) {
                    return TickOutcome.Expired(current.payload)
                }
            } else {
                val updated = current.copy(state = ticked)
                if (internalEntry.compareAndSet(current, updated)) {
                    return TickOutcome.Ticked(PendingSendDelayEntry(payload = updated.payload, state = ticked))
                }
            }
        }
    }
}
