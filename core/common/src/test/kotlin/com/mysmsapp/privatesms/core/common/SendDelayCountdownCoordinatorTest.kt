package com.mysmsapp.privatesms.core.common

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class SendDelayCountdownCoordinatorTest {
    @Test
    fun start_ticksDownAndDispatchesOnceOnExpiry() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val snapshots = mutableListOf<PendingSendDelayEntry<String>?>()
            val expired = mutableListOf<String>()
            val coordinator =
                SendDelayCountdownCoordinator(
                    scope = this,
                    ioDispatcher = dispatcher,
                    callbacks =
                        SendDelayCountdownCallbacks<String>(
                            onEntryChanged = { snapshots += it },
                            onCountdownExpired = { expired += it },
                            onFlushSendOnExit = {},
                        ),
                    tickMillisProvider = { 1_000L },
                )

            val started = coordinator.start("hello", delaySeconds = 3)
            assertEquals("hello", started.payload)
            assertEquals(3, started.state.remainingSeconds)
            assertFalse(started.state.isPaused)
            assertTrue(coordinator.hasPending)
            assertTrue(expired.isEmpty())

            advanceTimeBy(1_000L)
            runCurrent()
            assertEquals(2, coordinator.activeEntry?.state?.remainingSeconds)
            assertTrue(expired.isEmpty())

            advanceTimeBy(1_000L)
            runCurrent()
            assertEquals(1, coordinator.activeEntry?.state?.remainingSeconds)
            assertTrue(expired.isEmpty())

            advanceTimeBy(1_000L)
            runCurrent()
            assertNull(coordinator.activeEntry)
            assertFalse(coordinator.hasPending)
            assertEquals(listOf("hello"), expired)
            assertNull(snapshots.last())
        }

    @Test
    fun togglePause_freezesCountdownAndResumeContinuesToExpiry() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val expired = mutableListOf<String>()
            val coordinator =
                SendDelayCountdownCoordinator(
                    scope = this,
                    ioDispatcher = dispatcher,
                    callbacks =
                        SendDelayCountdownCallbacks<String>(
                            onEntryChanged = {},
                            onCountdownExpired = { expired += it },
                            onFlushSendOnExit = {},
                        ),
                    tickMillisProvider = { 1_000L },
                )

            coordinator.start("pause-me", delaySeconds = 3)
            advanceTimeBy(1_000L)
            runCurrent()
            assertEquals(2, coordinator.activeEntry?.state?.remainingSeconds)

            val paused = coordinator.togglePause()
            assertNotNull(paused)
            assertTrue(paused!!.state.isPaused)
            assertEquals(2, paused.state.remainingSeconds)

            advanceTimeBy(10_000L)
            runCurrent()
            assertTrue(expired.isEmpty())
            assertEquals(2, coordinator.activeEntry?.state?.remainingSeconds)
            assertTrue(coordinator.activeEntry?.state?.isPaused == true)

            val resumed = coordinator.togglePause()
            assertNotNull(resumed)
            assertFalse(resumed!!.state.isPaused)

            advanceTimeBy(2_000L)
            runCurrent()
            assertEquals(listOf("pause-me"), expired)
            assertNull(coordinator.activeEntry)
        }

    @Test
    fun extend_increasesRemainingAndTotalWhilePreservingPausedStateAndCappingAtMax() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val coordinator =
                SendDelayCountdownCoordinator(
                    scope = this,
                    ioDispatcher = dispatcher,
                    callbacks =
                        SendDelayCountdownCallbacks<String>(
                            onEntryChanged = {},
                            onCountdownExpired = {},
                            onFlushSendOnExit = {},
                        ),
                    tickMillisProvider = { 1_000L },
                )

            coordinator.start("extend-me", delaySeconds = 5)
            coordinator.togglePause()
            val extended = coordinator.extend(SEND_DELAY_EXTEND_SECONDS)
            assertNotNull(extended)
            assertEquals(15, extended!!.state.remainingSeconds)
            assertEquals(15, extended.state.totalSeconds)
            assertEquals(1, extended.state.extensionCount)
            assertTrue(extended.state.isPaused)

            val capped = coordinator.extend(MAX_SMS_SEND_DELAY_SECONDS * 2)
            assertEquals(MAX_SMS_SEND_DELAY_SECONDS, capped!!.state.remainingSeconds)
            assertEquals(MAX_SMS_SEND_DELAY_SECONDS, capped.state.totalSeconds)
            assertEquals(2, capped.state.extensionCount)
            assertTrue(capped.state.isPaused)

            coordinator.cancel()
        }

    @Test
    fun cancel_preventsExpiryAndClearsState() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val expired = mutableListOf<String>()
            val coordinator =
                SendDelayCountdownCoordinator(
                    scope = this,
                    ioDispatcher = dispatcher,
                    callbacks =
                        SendDelayCountdownCallbacks<String>(
                            onEntryChanged = {},
                            onCountdownExpired = { expired += it },
                            onFlushSendOnExit = {},
                        ),
                    tickMillisProvider = { 1_000L },
                )

            coordinator.start("cancel-me", delaySeconds = 3)
            assertEquals("cancel-me", coordinator.cancel())
            assertNull(coordinator.cancel())
            assertFalse(coordinator.hasPending)
            assertNull(coordinator.activeEntry)

            advanceTimeBy(5_000L)
            runCurrent()
            assertTrue(expired.isEmpty())
        }

    @Test
    fun sendNow_dispatchesOnceEvenWhenPaused() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val sentNow = mutableListOf<String>()
            val expired = mutableListOf<String>()
            val coordinator =
                SendDelayCountdownCoordinator(
                    scope = this,
                    ioDispatcher = dispatcher,
                    callbacks =
                        SendDelayCountdownCallbacks<String>(
                            onEntryChanged = {},
                            onCountdownExpired = { expired += it },
                            onSendNow = { sentNow += it },
                            onFlushSendOnExit = {},
                        ),
                    tickMillisProvider = { 1_000L },
                )

            coordinator.start("send-now-paused", delaySeconds = 5)
            coordinator.togglePause()

            assertEquals("send-now-paused", coordinator.sendNow())
            assertNull(coordinator.sendNow())
            advanceTimeBy(6_000L)
            runCurrent()

            assertEquals(listOf("send-now-paused"), sentNow)
            assertTrue(expired.isEmpty())
            assertFalse(coordinator.hasPending)
        }

    @Test
    fun flushOnExit_whenRunning_dispatchesOnceAndSkipsDraftPreservation() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val flushed = mutableListOf<String>()
            val preserved = mutableListOf<String>()
            val expired = mutableListOf<String>()
            val coordinator =
                SendDelayCountdownCoordinator(
                    scope = this,
                    ioDispatcher = dispatcher,
                    callbacks =
                        SendDelayCountdownCallbacks<String>(
                            onEntryChanged = {},
                            onCountdownExpired = { expired += it },
                            onFlushSendOnExit = { flushed += it },
                            onPreservePausedDraftOnExit = { preserved += it },
                        ),
                    tickMillisProvider = { 1_000L },
                )

            coordinator.start("flush-running", delaySeconds = 5)
            assertEquals(SendDelayExitAction.FLUSHED_SEND, coordinator.flushOnExit())
            assertEquals(SendDelayExitAction.NONE, coordinator.flushOnExit())

            advanceUntilIdle()
            assertEquals(listOf("flush-running"), flushed)
            assertTrue(preserved.isEmpty())
            assertTrue(expired.isEmpty())
            assertFalse(coordinator.hasPending)
        }

    @Test
    fun flushOnExit_whenPaused_skipsSendAndPreservesDraft() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val flushed = mutableListOf<String>()
            val preserved = mutableListOf<String>()
            val expired = mutableListOf<String>()
            val coordinator =
                SendDelayCountdownCoordinator(
                    scope = this,
                    ioDispatcher = dispatcher,
                    callbacks =
                        SendDelayCountdownCallbacks<String>(
                            onEntryChanged = {},
                            onCountdownExpired = { expired += it },
                            onFlushSendOnExit = { flushed += it },
                            onPreservePausedDraftOnExit = { preserved += it },
                        ),
                    tickMillisProvider = { 1_000L },
                )

            coordinator.start("flush-paused", delaySeconds = 5)
            coordinator.togglePause()

            assertEquals(SendDelayExitAction.PRESERVED_PAUSED_DRAFT, coordinator.flushOnExit())
            assertEquals(SendDelayExitAction.NONE, coordinator.flushOnExit())

            advanceUntilIdle()
            assertTrue(flushed.isEmpty())
            assertTrue(expired.isEmpty())
            assertEquals(listOf("flush-paused"), preserved)
            assertFalse(coordinator.hasPending)
        }

    @Test
    fun startDeferred_sendNowDuringInFlightLookup_dispatchesOnlyOnce() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val deferredDelay = CompletableDeferred<Int>()
            val immediate = mutableListOf<String>()
            val sentNow = mutableListOf<String>()
            val expired = mutableListOf<String>()
            val coordinator =
                SendDelayCountdownCoordinator(
                    scope = this,
                    ioDispatcher = dispatcher,
                    callbacks =
                        SendDelayCountdownCallbacks<String>(
                            onEntryChanged = {},
                            onCountdownExpired = { expired += it },
                            onSendNow = { sentNow += it },
                            onFlushSendOnExit = {},
                        ),
                    tickMillisProvider = { 1_000L },
                )

            coordinator.startDeferred(
                payload = "deferred-race",
                resolveDelaySeconds = { deferredDelay.await() },
                onImmediateDispatch = { immediate += it },
            )
            assertTrue(coordinator.hasPending)
            assertNull(coordinator.activeEntry)

            assertEquals("deferred-race", coordinator.sendNow())
            deferredDelay.complete(3)
            advanceTimeBy(5_000L)
            advanceUntilIdle()

            assertEquals(listOf("deferred-race"), sentNow)
            assertTrue(immediate.isEmpty())
            assertTrue(expired.isEmpty())
        }

    @Test
    fun concurrentRaceAcrossFlushSendNowAndCancel_claimsPayloadAtMostOnce() =
        runTest {
            val pool = Executors.newFixedThreadPool(4)
            try {
                repeat(25) { iteration ->
                    assertSingleClaimUnderConcurrentRace(scope = this, pool = pool, iteration = iteration)
                }
            } finally {
                pool.shutdownNow()
            }
        }

    private fun assertSingleClaimUnderConcurrentRace(
        scope: kotlinx.coroutines.CoroutineScope,
        pool: java.util.concurrent.ExecutorService,
        iteration: Int,
    ) {
        val sends = AtomicInteger(0)
        val preserved = AtomicInteger(0)
        val flushedPayloads = CopyOnWriteArrayList<String>()
        val coordinator =
            SendDelayCountdownCoordinator(
                scope = scope,
                ioDispatcher = Dispatchers.Unconfined,
                callbacks =
                    SendDelayCountdownCallbacks<String>(
                        onEntryChanged = {},
                        onCountdownExpired = { sends.incrementAndGet() },
                        onSendNow = { sends.incrementAndGet() },
                        onFlushSendOnExit = {
                            sends.incrementAndGet()
                            flushedPayloads += it
                        },
                        onPreservePausedDraftOnExit = { preserved.incrementAndGet() },
                    ),
                tickMillisProvider = { 5_000L },
            )

        coordinator.start("race-$iteration", delaySeconds = 5)
        val startGate = CountDownLatch(1)
        val doneGate = CountDownLatch(4)
        val actions =
            listOf<() -> Unit>(
                { coordinator.flushOnExit() },
                { coordinator.sendNow() },
                { coordinator.flushOnExit() },
                { coordinator.cancel() },
            )
        actions.forEach { action ->
            pool.execute {
                startGate.await()
                action()
                doneGate.countDown()
            }
        }

        startGate.countDown()
        assertTrue(doneGate.await(5, TimeUnit.SECONDS))
        assertTrue(
            "Concurrent flush/sendNow/cancel must transmit at most once (was ${sends.get()})",
            sends.get() <= 1,
        )
        assertEquals(0, preserved.get())
        assertFalse(coordinator.hasPending)
    }
}
