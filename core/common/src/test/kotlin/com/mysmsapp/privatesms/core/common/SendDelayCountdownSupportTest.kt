package com.mysmsapp.privatesms.core.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SendDelayCountdownSupportTest {
    @Test
    fun parseSmsSendDelaySeconds_supportsAllPresetsAndFallbacks() {
        assertEquals(0, parseSmsSendDelaySeconds(null))
        assertEquals(0, parseSmsSendDelaySeconds(""))
        assertEquals(0, parseSmsSendDelaySeconds("0"))
        assertEquals(0, parseSmsSendDelaySeconds("OFF"))
        assertEquals(0, parseSmsSendDelaySeconds("invalid"))
        assertEquals(0, parseSmsSendDelaySeconds("2"))
        assertEquals(3, parseSmsSendDelaySeconds("3"))
        assertEquals(3, parseSmsSendDelaySeconds("THREE_SECONDS"))
        assertEquals(5, parseSmsSendDelaySeconds("5"))
        assertEquals(5, parseSmsSendDelaySeconds("FIVE_SECONDS"))
        assertEquals(5, parseSmsSendDelaySeconds("9"))
        assertEquals(30, parseSmsSendDelaySeconds("30"))
        assertEquals(30, parseSmsSendDelaySeconds("THIRTY_SECONDS"))
        assertEquals(30, parseSmsSendDelaySeconds("45"))
    }

    @Test
    fun resolveAccessibleSmsSendDelaySeconds_scalesUpAndCapsAtMax() {
        assertEquals(0, resolveAccessibleSmsSendDelaySeconds(0, 60_000L))
        assertEquals(3, resolveAccessibleSmsSendDelaySeconds(3, null))
        assertEquals(3, resolveAccessibleSmsSendDelaySeconds(3, 3_000L))
        assertEquals(15, resolveAccessibleSmsSendDelaySeconds(3, 15_000L))
        assertEquals(30, resolveAccessibleSmsSendDelaySeconds(30, 10_000L))
        assertEquals(45, resolveAccessibleSmsSendDelaySeconds(30, 44_200L))
        assertEquals(
            MAX_SMS_SEND_DELAY_SECONDS,
            resolveAccessibleSmsSendDelaySeconds(30, Long.MAX_VALUE),
        )
    }

    @Test
    fun extendSmsSendDelaySeconds_allowsAtLeastTenRepeatedExtensionsFromThirtySeconds() {
        var state = SendDelayCountdownState(remainingSeconds = SEND_DELAY_THIRTY_SECONDS)
        repeat(10) { index ->
            val before = state.remainingSeconds
            state = state.extend()
            assertEquals(before + SEND_DELAY_EXTEND_SECONDS, state.remainingSeconds)
            assertEquals(index + 1, state.extensionCount)
        }
        assertEquals(130, state.remainingSeconds)
        assertEquals(130, state.totalSeconds)
        assertTrue(state.remainingSeconds <= MAX_SMS_SEND_DELAY_SECONDS)
    }

    @Test
    fun countdownState_pauseFreezesTickAndResumeAllowsDecrement() {
        val initial = SendDelayCountdownState(remainingSeconds = 5)
        val paused = initial.togglePause()
        assertTrue(paused.isPaused)
        assertEquals(5, paused.tick().remainingSeconds)

        val resumed = paused.togglePause()
        assertFalse(resumed.isPaused)
        assertEquals(4, resumed.tick().remainingSeconds)
    }

    @Test
    fun shouldAnnounceSendDelayCountdown_throttlesPerSecondTicks() {
        assertTrue(shouldAnnounceSendDelayCountdown(null, 30, wasPaused = false, isPaused = false))
        assertFalse(shouldAnnounceSendDelayCountdown(30, 29, wasPaused = false, isPaused = false))
        assertFalse(shouldAnnounceSendDelayCountdown(8, 7, wasPaused = false, isPaused = false))
        assertFalse(shouldAnnounceSendDelayCountdown(7, 6, wasPaused = false, isPaused = false))
        assertTrue(shouldAnnounceSendDelayCountdown(6, 5, wasPaused = false, isPaused = false))
        assertFalse(shouldAnnounceSendDelayCountdown(5, 4, wasPaused = false, isPaused = false))
        assertTrue(shouldAnnounceSendDelayCountdown(5, 5, wasPaused = false, isPaused = true))
        assertTrue(shouldAnnounceSendDelayCountdown(5, 5, wasPaused = true, isPaused = false))
        assertTrue(shouldAnnounceSendDelayCountdown(5, 15, wasPaused = false, isPaused = false))
    }
}
