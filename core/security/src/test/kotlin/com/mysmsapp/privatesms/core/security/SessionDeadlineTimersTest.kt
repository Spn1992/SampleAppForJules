package com.mysmsapp.privatesms.core.security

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
class SessionDeadlineTimersTest {
    @Test
    fun `awaitAutoLockDeadline sleeps once to deadline without polling and re-arms on activity`() =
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
                        },
                    )
                }

            advanceTimeBy(30_000L)
            runCurrent()
            assertEquals(0, checkCount.get())
            assertTrue(session.isUnlocked.value)

            session.onVaultUserInteraction()

            advanceTimeBy(30_000L)
            runCurrent()
            assertEquals(1, checkCount.get())
            assertTrue(session.isUnlocked.value)

            advanceTimeBy(30_000L)
            runCurrent()
            assertEquals(2, checkCount.get())
            assertFalse(session.isUnlocked.value)
            assertTrue(job.isCompleted)
        }

    @Test
    fun `awaitAutoLockDeadline exits immediately when locked or zero-delay guard trips`() =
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
    fun `awaitThrottleCountdown wakes only at whole-second boundaries and exits immediately when unthrottled`() =
        runTest {
            val unthrottled = mutableListOf<Long>()
            awaitThrottleCountdown(
                remainingThrottleMillis = { 0L },
                onSecondsChanged = { unthrottled += it },
            )
            assertEquals(listOf(0L), unthrottled)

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

            advanceTimeBy(399L)
            runCurrent()
            assertEquals(listOf(3L), emissions)

            advanceTimeBy(1L)
            runCurrent()
            assertEquals(listOf(3L, 2L), emissions)

            advanceTimeBy(1_000L)
            runCurrent()
            assertEquals(listOf(3L, 2L, 1L), emissions)

            advanceTimeBy(1_000L)
            runCurrent()
            assertEquals(listOf(3L, 2L, 1L, 0L), emissions)
            assertTrue(job.isCompleted)
        }
}
