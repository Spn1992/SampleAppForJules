package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class PassbookRoomStoreCoordinatorTest {
    @Test
    fun observeStream_dropsUnchangedEmissionsWithoutExtraMapOrFetchCalls() =
        runBlocking {
            val emissions = MutableSharedFlow<List<String>>(replay = 0)
            val fetchCount = AtomicInteger(0)
            val mapCount = AtomicInteger(0)
            val applied = AtomicReference<List<String>>(emptyList())
            val coordinator =
                PassbookRoomStoreCoordinator(
                    ioDispatcher = Dispatchers.Unconfined,
                    onEraseLocked = { applied.set(emptyList()) },
                )

            coordinator.observeStream(
                flow = emissions.asSharedFlow(),
                fetchSnapshot = {
                    fetchCount.incrementAndGet()
                    applied.get()
                },
                map = { raw ->
                    mapCount.incrementAndGet()
                    raw
                },
                applyLocked = { mapped -> applied.set(mapped) },
            )

            emissions.emit(listOf("a"))
            emissions.emit(listOf("a"))
            emissions.emit(listOf("a"))
            assertEquals(listOf("a"), applied.get())
            assertEquals(1, mapCount.get())
            assertEquals(0, fetchCount.get())

            emissions.emit(listOf("a", "b"))
            emissions.emit(listOf("a", "b"))
            assertEquals(listOf("a", "b"), applied.get())
            assertEquals(2, mapCount.get())
            assertEquals(0, fetchCount.get())
        }

    @Test
    fun steadyStateEmissionsAfterCompletedWrite_skipFetchSnapshotAndPersistMutex() =
        runBlocking {
            val emissions = MutableSharedFlow<String>(replay = 0)
            val storage = AtomicReference("initial")
            val fetchCount = AtomicInteger(0)
            val mapCount = AtomicInteger(0)
            val applied = AtomicReference("initial")
            val coordinator =
                PassbookRoomStoreCoordinator(
                    ioDispatcher = Dispatchers.Unconfined,
                    onEraseLocked = { applied.set("") },
                )

            coordinator.observeStream(
                flow = emissions.asSharedFlow(),
                fetchSnapshot = {
                    fetchCount.incrementAndGet()
                    storage.get()
                },
                map = { raw ->
                    mapCount.incrementAndGet()
                    raw
                },
                applyLocked = { mapped -> applied.set(mapped) },
            )

            // Complete a local write so writeGeneration > 0
            coordinator.withLock {
                applied.set("written-v1")
                coordinator.enqueuePersistLocked {
                    storage.set("written-v1")
                }
            }
            coordinator.awaitPendingWrites()
            assertEquals(0, fetchCount.get())

            // First matching emission reconciles the stream once against fetchSnapshot()
            emissions.emit("written-v1")
            assertEquals(1, fetchCount.get())
            assertEquals(1, mapCount.get())
            assertEquals("written-v1", applied.get())

            // Hold persistMutex to prove steady-state emissions never acquire persistMutex or call fetchSnapshot()
            val mutexAcquired = CompletableDeferred<Unit>()
            val releaseMutex = CompletableDeferred<Unit>()
            val lockHolder =
                launch(Dispatchers.Default) {
                    coordinator.withPersistLock {
                        mutexAcquired.complete(Unit)
                        releaseMutex.await()
                    }
                }
            withTimeout(5_000L) { mutexAcquired.await() }

            try {
                emissions.emit("steady-v2")
                emissions.emit("steady-v2")
                emissions.emit("steady-v3")

                assertEquals("steady-v3", applied.get())
                assertEquals(1, fetchCount.get())
                assertEquals(3, mapCount.get())
            } finally {
                releaseMutex.complete(Unit)
                lockHolder.join()
            }
        }

    @Test
    fun deferredRefreshAfterWrite_runsAtMostOnceOutsidePersistMutex() =
        runBlocking {
            val emissions = MutableSharedFlow<String>(replay = 0)
            val writeStarted = CompletableDeferred<Unit>()
            val allowWriteToFinish = CompletableDeferred<Unit>()
            val fetchStarted = CompletableDeferred<Unit>()
            val allowFetchToFinish = CompletableDeferred<Unit>()
            val fetchCount = AtomicInteger(0)
            val storage = AtomicReference("initial")
            val applied = AtomicReference("initial")
            val coordinator =
                PassbookRoomStoreCoordinator(
                    ioDispatcher = Dispatchers.IO,
                    onEraseLocked = { applied.set("") },
                )

            val collectorReady = CompletableDeferred<Unit>()
            coordinator.observeStream(
                flow = emissions.asSharedFlow(),
                fetchSnapshot = {
                    fetchCount.incrementAndGet()
                    fetchStarted.complete(Unit)
                    allowFetchToFinish.await()
                    storage.get()
                },
                map = { it },
                applyLocked = { mapped ->
                    applied.set(mapped)
                    collectorReady.complete(Unit)
                },
            )
            // Wait for observer coroutine on Dispatchers.IO to subscribe
            withTimeout(5_000L) { emissions.subscriptionCount.first { it > 0 } }
            emissions.emit("initial")
            withTimeout(5_000L) { collectorReady.await() }

            coordinator.withLock {
                applied.set("v1")
                coordinator.enqueuePersistLocked {
                    writeStarted.complete(Unit)
                    allowWriteToFinish.await()
                    storage.set("v1")
                }
            }
            withTimeout(5_000L) { writeStarted.await() }

            // Emit while write is in flight so the stream is marked deferred
            emissions.emit("stale-during-write")
            // Allow write operation() to finish and release persistMutex before deferred fetchSnapshot()
            allowWriteToFinish.complete(Unit)

            withTimeout(5_000L) { fetchStarted.await() }

            // Because persistMutex is released before refreshDeferred(), withPersistLock must not block
            val concurrentLockResult =
                async(Dispatchers.Default) {
                    coordinator.withPersistLock { "acquired-while-fetching" }
                }
            assertEquals("acquired-while-fetching", withTimeout(5_000L) { concurrentLockResult.await() })

            allowFetchToFinish.complete(Unit)
            coordinator.awaitPendingWrites()

            assertEquals(1, fetchCount.get())
            assertEquals("v1", applied.get())
        }

    @Test
    fun staleEmissionAfterWrite_verifiesOnceOffMutexAndNeverRollsBackState() =
        runBlocking {
            val emissions = MutableSharedFlow<String>(replay = 0)
            val storage = AtomicReference("initial")
            val applied = AtomicReference("initial")
            val fetchCount = AtomicInteger(0)
            val fetchStarted = CompletableDeferred<Unit>()
            val allowFetchToFinish = CompletableDeferred<Unit>()
            val pauseNextFetch = AtomicBoolean(false)
            val coordinator =
                PassbookRoomStoreCoordinator(
                    ioDispatcher = Dispatchers.IO,
                    onEraseLocked = { applied.set("erased") },
                )

            val initialApplied = CompletableDeferred<Unit>()
            coordinator.observeStream(
                flow = emissions.asSharedFlow(),
                fetchSnapshot = {
                    fetchCount.incrementAndGet()
                    if (pauseNextFetch.compareAndSet(true, false)) {
                        fetchStarted.complete(Unit)
                        allowFetchToFinish.await()
                    }
                    storage.get()
                },
                map = { it },
                applyLocked = { mapped ->
                    applied.set(mapped)
                    initialApplied.complete(Unit)
                },
            )
            withTimeout(5_000L) { emissions.subscriptionCount.first { it > 0 } }
            emissions.emit("initial")
            withTimeout(5_000L) { initialApplied.await() }

            coordinator.withLock {
                applied.set("v2")
                coordinator.enqueuePersistLocked {
                    storage.set("v2")
                }
            }
            coordinator.awaitPendingWrites()

            // Deliver a stale emission after write: must verify via fetchSnapshot() outside persistMutex
            pauseNextFetch.set(true)
            emissions.emit("stale-v1")
            withTimeout(5_000L) { fetchStarted.await() }

            // persistMutex must NOT be held during collectSnapshot's fetchSnapshot()
            val lockCheck =
                async(Dispatchers.Default) {
                    coordinator.withPersistLock { "not-blocked" }
                }
            assertEquals("not-blocked", withTimeout(5_000L) { lockCheck.await() })

            allowFetchToFinish.complete(Unit)
            emissions.emit("v2")
            withTimeout(5_000L) {
                while (fetchCount.get() < 2) {
                    kotlinx.coroutines.yield()
                }
            }
            assertEquals("v2", applied.get())
        }

    @Test
    fun staleEmissionAfterErasure_verifiesOffMutexAndAllowsPostErasureRestore() =
        runBlocking {
            val emissions = MutableSharedFlow<String>(replay = 0)
            val storage = AtomicReference("v1")
            val applied = AtomicReference("v1")
            val fetchCount = AtomicInteger(0)
            val coordinator =
                PassbookRoomStoreCoordinator(
                    ioDispatcher = Dispatchers.Unconfined,
                    onEraseLocked = { applied.set("erased") },
                )

            coordinator.observeStream(
                flow = emissions.asSharedFlow(),
                fetchSnapshot = {
                    fetchCount.incrementAndGet()
                    storage.get()
                },
                map = { it },
                applyLocked = { mapped -> applied.set(mapped) },
            )
            emissions.emit("v1")
            assertEquals("v1", applied.get())

            // Trigger erasure and verify stale post-erasure emission cannot resurrect old state
            storage.set("erased")
            DatabaseDataErasureNotifier.notifyAllAppDataErased()
            assertEquals("erased", applied.get())

            emissions.emit("v1")
            assertEquals(1, fetchCount.get())
            assertEquals("erased", applied.get())

            // Reconcile stream with erased state, then verify subsequent restore skips fetchSnapshot()
            emissions.emit("erased")
            assertEquals(2, fetchCount.get())
            assertEquals("erased", applied.get())

            emissions.emit("restored-v2")
            assertEquals(2, fetchCount.get())
            assertEquals("restored-v2", applied.get())
        }

    @Test
    fun collectSnapshot_swallowsNonCancellationErrorsAndRethrowsCancellationException() =
        runBlocking {
            val emissions = MutableSharedFlow<String>(replay = 0)
            val fetchCalls = AtomicInteger(0)
            val firstErrorHit = CompletableDeferred<Unit>()
            val completionCause = CompletableDeferred<Throwable?>()
            val coordinator =
                PassbookRoomStoreCoordinator(
                    ioDispatcher = Dispatchers.Unconfined,
                    onEraseLocked = {},
                )

            coordinator.observeStream(
                flow = emissions.asSharedFlow().onCompletion { cause -> completionCause.complete(cause) },
                fetchSnapshot = {
                    when (fetchCalls.incrementAndGet()) {
                        1 -> {
                            firstErrorHit.complete(Unit)
                            error("transient storage failure")
                        }
                        2 -> throw CancellationException("cancelled snapshot fetch")
                        else -> "ok"
                    }
                },
                map = { it },
                applyLocked = {},
            )

            // Bump writeGeneration so stream verification runs fetchSnapshot()
            coordinator.withLock {
                coordinator.enqueuePersistLocked {}
            }
            coordinator.awaitPendingWrites()

            // First emission hits non-cancellation error -> swallowed, observer stays alive
            emissions.emit("same-payload")
            withTimeout(5_000L) { firstErrorHit.await() }

            // Repeating the same payload after a failed fetch retries instead of being dropped
            emissions.emit("same-payload")
            val cause = withTimeout(5_000L) { completionCause.await() }
            assertTrue("Expected CancellationException, got $cause", cause is CancellationException)
            assertEquals(2, fetchCalls.get())
        }
}
