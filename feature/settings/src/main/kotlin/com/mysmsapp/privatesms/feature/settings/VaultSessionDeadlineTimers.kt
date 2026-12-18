package com.mysmsapp.privatesms.feature.settings

import kotlinx.coroutines.delay
import kotlin.math.ceil

/**
 * Sleeps until the next Vault inactivity auto-lock deadline returned by [nextDelayMillis]
 * instead of polling at a fixed 1 Hz cadence.
 *
 * When the deadline elapses, invokes [checkAutoLockOnTimeout]. If user activity extended the
 * deadline in the meantime, [nextDelayMillis] returns the new positive remaining duration and
 * the coroutine sleeps once more until that updated deadline. Exits immediately when locked
 * (`nextDelayMillis() == null`) or if a defensive zero-delay guard trips.
 */
internal suspend fun awaitVaultAutoLockDeadline(
    nextDelayMillis: () -> Long?,
    checkAutoLockOnTimeout: () -> Unit,
) {
    while (true) {
        val delayMs = nextDelayMillis() ?: break
        if (delayMs > 0L) {
            delay(delayMs)
        }
        checkAutoLockOnTimeout()
        val remainingAfterCheck = nextDelayMillis() ?: break
        if (remainingAfterCheck <= 0L) {
            // Defensive guard: never spin if the session remained unlocked with 0 ms remaining.
            break
        }
    }
}

/**
 * Updates a whole-second PIN throttle countdown by sleeping to the exact next whole-second
 * boundary rather than polling at 4 Hz (`250 ms`). Emits `0L` and returns immediately when
 * not throttled.
 */
internal suspend fun awaitSettingsThrottleCountdown(
    remainingThrottleMillis: () -> Long,
    onSecondsChanged: (Long) -> Unit,
) {
    while (true) {
        val remainingMs = remainingThrottleMillis().coerceAtLeast(0L)
        if (remainingMs <= 0L) {
            onSecondsChanged(0L)
            break
        }
        val seconds = ceil(remainingMs / 1_000.0).toLong()
        onSecondsChanged(seconds)
        val delayToNextSecondBoundary = ((remainingMs - 1L) % 1_000L) + 1L
        delay(delayToNextSecondBoundary)
    }
}
