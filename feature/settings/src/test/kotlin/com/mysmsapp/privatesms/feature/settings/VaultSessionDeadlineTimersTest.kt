package com.mysmsapp.privatesms.feature.settings

import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.awaitAutoLockDeadline
import com.mysmsapp.privatesms.core.security.awaitThrottleCountdown
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class VaultSessionDeadlineTimersTest {
    @Test
    fun `awaitVaultAutoLockDeadline sleeps once to Vault deadline without 1Hz polling and re-arms on activity`() =
        runTest {
            val timeoutMs = 60_000L
            val session =
                VaultAuthSessionManager(
                    pinStore = InMemoryVaultPinStore(),
                    clockMillis = { testScheduler.currentTime },
                    inactivityTimeoutMillis = timeoutMs,
                    pbkdf2Iterations = 10_000,
                )
            session.unlockVaultWithBiometricSuccess()
            assertTrue(session.isUnlocked.value)

            val checkCount = AtomicInteger(0)
            val job =
                launch {
                    awaitAutoLockDeadline(
                        nextDelayMillis = {
                            if (session.isUnlocked.value) session.nextAutoLockDelayMillis() else null
                        },
                        checkAutoLockOnTimeout = {
                            checkCount.incrementAndGet()
                            session.checkVaultAutoLockOnTimeout()
                            session.checkAppLockAutoLockOnTimeout()
                        },
                    )
                }

            // Advance 30s — timer must not wake up (no 1 Hz polling).
            advanceTimeBy(30_000L)
            runCurrent()
            assertEquals(0, checkCount.get())
            assertTrue(session.isUnlocked.value)

            // Vault user interaction at t=30s extends Vault deadline to t=90s.
            session.onVaultUserInteraction()

            // Advance to t=60s — timer wakes once, sees 30s remaining, stays unlocked.
            advanceTimeBy(30_000L)
            runCurrent()
            assertEquals(1, checkCount.get())
            assertTrue(session.isUnlocked.value)

            // Advance to t=90s — timer wakes a second time and locks Vault.
            advanceTimeBy(30_000L)
            runCurrent()
            assertEquals(2, checkCount.get())
            assertFalse(session.isUnlocked.value)
            assertTrue(job.isCompleted)
        }

    @Test
    fun `awaitVaultAutoLockDeadline continues to Vault deadline when App Lock expires earlier`() =
        runTest {
            val timeoutMs = 60_000L
            val session =
                VaultAuthSessionManager(
                    pinStore = InMemoryVaultPinStore(),
                    clockMillis = { testScheduler.currentTime },
                    inactivityTimeoutMillis = timeoutMs,
                    pbkdf2Iterations = 10_000,
                )
            session.setAppLockEnabled(true)
            session.unlockAppWithBiometricSuccess()
            // Advance 20s before unlocking Vault so App Lock expires at t=60s while Vault expires at t=80s.
            advanceTimeBy(20_000L)
            session.unlockVaultWithBiometricSuccess()
            assertTrue(session.isAppUnlocked.value)
            assertTrue(session.isUnlocked.value)

            val checkCount = AtomicInteger(0)
            val job =
                launch {
                    awaitAutoLockDeadline(
                        nextDelayMillis = {
                            if (session.isUnlocked.value) session.nextAutoLockDelayMillis() else null
                        },
                        checkAutoLockOnTimeout = {
                            checkCount.incrementAndGet()
                            session.checkVaultAutoLockOnTimeout()
                            session.checkAppLockAutoLockOnTimeout()
                        },
                    )
                }

            // At t=60s, App Lock expires while Vault still has 20s left.
            advanceTimeBy(40_000L)
            runCurrent()
            assertEquals(1, checkCount.get())
            assertFalse(session.isAppUnlocked.value)
            assertTrue(session.isUnlocked.value)
            assertFalse(job.isCompleted)

            // At t=80s, Vault expires and the timer completes.
            advanceTimeBy(20_000L)
            runCurrent()
            assertEquals(2, checkCount.get())
            assertFalse(session.isUnlocked.value)
            assertTrue(job.isCompleted)
        }

    @Test
    fun `awaitVaultAutoLockDeadline exits immediately when locked or zero-delay guard trips`() =
        runTest {
            val checkCount = AtomicInteger(0)
            awaitAutoLockDeadline(
                nextDelayMillis = { null },
                checkAutoLockOnTimeout = { checkCount.incrementAndGet() },
            )
            assertEquals(0, checkCount.get())

            awaitAutoLockDeadline(
                nextDelayMillis = { 0L },
                checkAutoLockOnTimeout = { checkCount.incrementAndGet() },
            )
            assertEquals(1, checkCount.get())
        }

    @Test
    fun `awaitSettingsThrottleCountdown wakes only at whole-second boundaries and exits immediately when unthrottled`() =
        runTest {
            val unthrottledEmissions = mutableListOf<Long>()
            awaitThrottleCountdown(
                remainingThrottleMillis = { 0L },
                onSecondsChanged = { unthrottledEmissions += it },
            )
            assertEquals(listOf(0L), unthrottledEmissions)

            val emissions = mutableListOf<Long>()
            val throttleEndMs = 2_400L
            val job =
                launch {
                    awaitThrottleCountdown(
                        remainingThrottleMillis = { (throttleEndMs - testScheduler.currentTime).coerceAtLeast(0L) },
                        onSecondsChanged = { emissions += it },
                    )
                }

            runCurrent()
            assertEquals(listOf(3L), emissions)

            // 399ms later: still 2001ms remaining — no wakeup yet (no 250 ms polling).
            advanceTimeBy(399L)
            runCurrent()
            assertEquals(listOf(3L), emissions)

            // 1ms later (t=400ms): exact boundary to 2000ms -> emits 2s.
            advanceTimeBy(1L)
            runCurrent()
            assertEquals(listOf(3L, 2L), emissions)

            // 1000ms later (t=1400ms): exact boundary to 1000ms -> emits 1s.
            advanceTimeBy(1_000L)
            runCurrent()
            assertEquals(listOf(3L, 2L, 1L), emissions)

            // 1000ms later (t=2400ms): expires -> emits 0s and completes.
            advanceTimeBy(1_000L)
            runCurrent()
            assertEquals(listOf(3L, 2L, 1L, 0L), emissions)
            assertTrue(job.isCompleted)
        }
}
