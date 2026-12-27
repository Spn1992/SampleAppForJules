package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.PassbookRecurringCommitmentDao
import com.mysmsapp.privatesms.core.database.PassbookRecurringCommitmentEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class RoomPassbookRecurringCommitmentStoreConcurrencyTest {
    @Test
    fun roomStore_serializesBackToBackMutationsAndPreventsStaleObserveAllRollbacks() =
        runBlocking {
            val firstWriteStarted = CompletableDeferred<Unit>()
            val allowFirstWriteToFinish = CompletableDeferred<Unit>()
            val fakeDao =
                ControlledFakeRecurringCommitmentDao(
                    onBeforeFirstUpsert = {
                        firstWriteStarted.complete(Unit)
                        allowFirstWriteToFinish.await()
                    },
                )
            val store =
                RoomPassbookRecurringCommitmentStore(
                    dao = fakeDao,
                    ioDispatcher = Dispatchers.IO,
                    clockMillis = { 1_800_000_000_000L },
                )
            withTimeout(5_000L) { fakeDao.subscriptionCount.first { it > 0 } }

            // Back-to-back mutations on the same merchantKey while the first Room write is suspended
            store.setLifecycleState("hdfc-emi", PassbookCommitmentLifecycleState.PAUSED)
            withTimeout(5_000L) { firstWriteStarted.await() }

            store.setRemainingInstallments("hdfc-emi", 0)
            store.setCadenceOverride("hdfc-emi", PassbookRecurringCadence.QUARTERLY)

            // Inject a stale observeAll snapshot reflecting only the first write before queue drains
            fakeDao.emitStaleSnapshot(
                listOf(
                    PassbookRecurringCommitmentEntity(
                        merchantKey = "hdfc-emi",
                        lifecycleState = PassbookCommitmentLifecycleState.PAUSED.name,
                        remainingInstallments = null,
                        cadenceOverride = null,
                        commitmentKindOverride = null,
                        updatedAtEpochMillis = 1_800_000_000_000L,
                    ),
                ),
            )

            // In-memory state must NOT roll back to the stale snapshot
            assertEquals(0, store.overrides.value["hdfc-emi"]?.remainingInstallments)
            assertEquals(PassbookRecurringCadence.QUARTERLY, store.overrides.value["hdfc-emi"]?.cadenceOverride)

            allowFirstWriteToFinish.complete(Unit)
            store.awaitPendingWrites()

            val persisted = fakeDao.findRowByMerchantKey("hdfc-emi")
            assertNotNull(persisted)
            assertEquals(PassbookCommitmentLifecycleState.PAUSED.name, persisted!!.lifecycleState)
            assertEquals(0, persisted.remainingInstallments)
            assertEquals(PassbookRecurringCadence.QUARTERLY.name, persisted.cadenceOverride)
            assertEquals(3, fakeDao.upsertCount)

            // Now verify back-to-back update -> clearOverride persists deletion in call order
            store.updateCommitmentOverride(
                merchantKey = "hdfc-emi",
                lifecycleState = PassbookCommitmentLifecycleState.CANCELLED,
                remainingInstallments = 3,
                cadenceOverride = PassbookRecurringCadence.MONTHLY,
            )
            fakeDao.suppressDeleteEmissions = true
            store.clearOverride("hdfc-emi")
            store.awaitPendingWrites()
            fakeDao.suppressDeleteEmissions = false

            // Stale emission after clearOverride must not resurrect deleted row
            emitAndAwaitSnapshotVerification(fakeDao, listOf(persisted))
            // Deliver fresh post-delete snapshot and confirm verification completes with deleted row intact
            emitAndAwaitSnapshotVerification(fakeDao, emptyList())

            assertNull(fakeDao.findRowByMerchantKey("hdfc-emi"))
            assertNull(store.overrides.value["hdfc-emi"])
            // updateCommitmentOverride issued exactly one additional upsert (total 4)
            assertEquals(4, fakeDao.upsertCount)
        }

    private suspend fun emitAndAwaitSnapshotVerification(
        fakeDao: ControlledFakeRecurringCommitmentDao,
        snapshot: List<PassbookRecurringCommitmentEntity>,
    ) {
        val before = fakeDao.snapshotVerificationCount.value
        fakeDao.emitStaleSnapshot(snapshot)
        withTimeout(5_000L) { fakeDao.snapshotVerificationCount.first { it > before } }
    }

    @Test
    fun roomStore_realInMemoryRoomPersistsRapidBackToBackEditsInCallOrder() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val store =
                    RoomPassbookRecurringCommitmentStore(
                        dao = db.passbookRecurringCommitmentDao(),
                        ioDispatcher = Dispatchers.IO,
                        clockMillis = { 1_800_000_000_000L },
                    )

                repeat(10) { iteration ->
                    store.setLifecycleState("bajaj-emi", PassbookCommitmentLifecycleState.PAUSED)
                    store.setRemainingInstallments("bajaj-emi", iteration)
                    store.setLifecycleState("bajaj-emi", PassbookCommitmentLifecycleState.ACTIVE)
                }
                store.updateCommitmentOverride(
                    merchantKey = "bajaj-emi",
                    lifecycleState = PassbookCommitmentLifecycleState.PAUSED,
                    remainingInstallments = 0,
                    cadenceOverride = PassbookRecurringCadence.MONTHLY,
                )
                store.awaitPendingWrites()

                val persisted =
                    db.passbookRecurringCommitmentDao().getByMerchantKeys(listOf("bajaj-emi")).singleOrNull()
                assertNotNull(persisted)
                assertEquals(PassbookCommitmentLifecycleState.PAUSED.name, persisted!!.lifecycleState)
                assertEquals(0, persisted.remainingInstallments)
                assertEquals(PassbookRecurringCadence.MONTHLY.name, persisted.cadenceOverride)
                assertEquals(
                    PassbookCommitmentLifecycleState.PAUSED,
                    store.overrides.value["bajaj-emi"]?.lifecycleState,
                )
                assertEquals(0, store.overrides.value["bajaj-emi"]?.remainingInstallments)

                store.clearOverride("bajaj-emi")
                store.awaitPendingWrites()
                assertNull(
                    db.passbookRecurringCommitmentDao().getByMerchantKeys(listOf("bajaj-emi")).singleOrNull(),
                )
                assertNull(store.overrides.value["bajaj-emi"])
            } finally {
                db.close()
            }
        }

    @Test
    fun roomStore_erasureDropsQueuedPreErasureWrites() =
        runBlocking {
            val firstWriteStarted = CompletableDeferred<Unit>()
            val allowFirstWriteToFinish = CompletableDeferred<Unit>()
            val fakeDao =
                ControlledFakeRecurringCommitmentDao(
                    onAfterFirstUpsert = {
                        firstWriteStarted.complete(Unit)
                        allowFirstWriteToFinish.await()
                    },
                )
            val store =
                RoomPassbookRecurringCommitmentStore(
                    dao = fakeDao,
                    ioDispatcher = Dispatchers.IO,
                    clockMillis = { 1_800_000_000_000L },
                )

            store.setLifecycleState("hdfc-emi", PassbookCommitmentLifecycleState.PAUSED)
            firstWriteStarted.await()

            // Enqueue a second write while the first is in flight, then erase all data
            store.setLifecycleState("icici-emi", PassbookCommitmentLifecycleState.CANCELLED)
            fakeDao.clearAll()
            DatabaseDataErasureNotifier.notifyAllAppDataErased()

            allowFirstWriteToFinish.complete(Unit)
            store.awaitPendingWrites()

            // Queued pre-erasure write for icici-emi must be dropped instead of resurrecting data
            assertTrue(store.overrides.value.isEmpty())
            assertNull(fakeDao.findRowByMerchantKey("icici-emi"))
            assertEquals(1, fakeDao.upsertCount)
        }

    @Test
    fun roomStore_snapshotReloadRethrowsCancellationExceptionAndIgnoresNonCancellationErrors() =
        runBlocking {
            val enableErrors = AtomicBoolean(false)
            val snapshotCallCount = AtomicInteger(0)
            val firstErrorThrown = CompletableDeferred<Unit>()
            val observerCompletion = CompletableDeferred<Throwable?>()
            val fakeDao =
                ControlledFakeRecurringCommitmentDao(
                    onGetAllSnapshot = {
                        if (!enableErrors.get()) {
                            emptyList()
                        } else {
                            when (snapshotCallCount.incrementAndGet()) {
                                1 -> {
                                    firstErrorThrown.complete(Unit)
                                    error("transient db read error")
                                }
                                2 -> throw CancellationException("simulated snapshot cancellation")
                                else -> emptyList()
                            }
                        }
                    },
                    onObserveCompletion = { cause -> observerCompletion.complete(cause) },
                )
            val store =
                RoomPassbookRecurringCommitmentStore(
                    dao = fakeDao,
                    ioDispatcher = Dispatchers.IO,
                    clockMillis = { 1_800_000_000_000L },
                )

            // Bump writeGeneration > 0 so observeAll emissions trigger getAllSnapshot() reloads
            store.setLifecycleState("hdfc-emi", PassbookCommitmentLifecycleState.PAUSED)
            store.awaitPendingWrites()

            enableErrors.set(true)
            // First emission hits IllegalStateException and must be ignored without killing observer
            fakeDao.emitStaleSnapshot(emptyList())
            withTimeout(5_000L) { firstErrorThrown.await() }

            // Second emission hits CancellationException and must propagate to cancel observer
            fakeDao.emitStaleSnapshot(emptyList())

            val cause = withTimeout(5_000L) { observerCompletion.await() }
            assertTrue("Expected CancellationException, got $cause", cause is CancellationException)
            assertEquals(2, snapshotCallCount.get())
        }

    @Test
    fun coordinator_deferredSnapshotRefreshRethrowsCancellationException() =
        runBlocking {
            val firstWriteStarted = CompletableDeferred<Unit>()
            val allowFirstWriteToFinish = CompletableDeferred<Unit>()
            val stream1RefreshCalled = CompletableDeferred<Unit>()
            val secondStreamRefreshed = AtomicBoolean(false)
            val stream1Emissions = MutableSharedFlow<Int>(replay = 0)
            val stream2Emissions = MutableSharedFlow<Int>(replay = 0)
            val coordinator =
                PassbookRoomStoreCoordinator(
                    ioDispatcher = Dispatchers.Unconfined,
                    onEraseLocked = {},
                )

            coordinator.observeStream(
                flow = stream1Emissions.asSharedFlow(),
                fetchSnapshot = {
                    stream1RefreshCalled.complete(Unit)
                    throw CancellationException("cancelled during deferred refresh")
                },
                map = { it },
                applyLocked = {},
            )
            coordinator.observeStream(
                flow = stream2Emissions.asSharedFlow(),
                fetchSnapshot = {
                    secondStreamRefreshed.set(true)
                    1
                },
                map = { it },
                applyLocked = {},
            )

            coordinator.withLock {
                coordinator.enqueuePersistLocked {
                    firstWriteStarted.complete(Unit)
                    allowFirstWriteToFinish.await()
                }
            }
            firstWriteStarted.await()

            // With Dispatchers.Unconfined, emit synchronously marks both streams deferred
            stream1Emissions.emit(1)
            stream2Emissions.emit(1)

            allowFirstWriteToFinish.complete(Unit)
            coordinator.awaitPendingWrites()

            withTimeout(5_000L) { stream1RefreshCalled.await() }
            // If CancellationException was rethrown on stream 1, stream 2's refresh was never reached
            assertTrue(!secondStreamRefreshed.get())
        }
}

private class ControlledFakeRecurringCommitmentDao(
    private val onBeforeFirstUpsert: suspend () -> Unit = {},
    private val onAfterFirstUpsert: suspend () -> Unit = {},
    private val onGetAllSnapshot: (suspend () -> List<PassbookRecurringCommitmentEntity>)? = null,
    private val onObserveCompletion: ((Throwable?) -> Unit)? = null,
) : PassbookRecurringCommitmentDao {
    private val lock = Any()
    private val rows = LinkedHashMap<String, PassbookRecurringCommitmentEntity>()
    private val emissions = MutableSharedFlow<List<PassbookRecurringCommitmentEntity>>(replay = 1)
    private val snapshotFetchCount = MutableStateFlow(0)
    private var firstUpsertHandled = false
    val subscriptionCount: StateFlow<Int>
        get() = emissions.subscriptionCount
    val snapshotVerificationCount: StateFlow<Int>
        get() = snapshotFetchCount.asStateFlow()

    @Volatile
    var suppressDeleteEmissions: Boolean = false
    var upsertCount: Int = 0
        private set

    init {
        emissions.tryEmit(emptyList())
    }

    suspend fun emitStaleSnapshot(snapshot: List<PassbookRecurringCommitmentEntity>) {
        emissions.emit(snapshot)
    }

    override fun observeAll(): Flow<List<PassbookRecurringCommitmentEntity>> =
        if (onObserveCompletion != null) {
            emissions.asSharedFlow().onCompletion { cause -> onObserveCompletion.invoke(cause) }
        } else {
            emissions.asSharedFlow()
        }

    override suspend fun getAllSnapshot(): List<PassbookRecurringCommitmentEntity> {
        val snapshot = onGetAllSnapshot?.invoke() ?: synchronized(lock) { rows.values.toList() }
        snapshotFetchCount.update { it + 1 }
        return snapshot
    }

    fun findRowByMerchantKey(merchantKey: String): PassbookRecurringCommitmentEntity? = synchronized(lock) { rows[merchantKey] }

    override suspend fun upsert(entity: PassbookRecurringCommitmentEntity) {
        val isFirstUpsert =
            synchronized(lock) {
                val first = !firstUpsertHandled
                firstUpsertHandled = true
                first
            }
        if (isFirstUpsert) {
            onBeforeFirstUpsert()
        }
        val snapshot =
            synchronized(lock) {
                upsertCount++
                rows[entity.merchantKey] = entity
                rows.values.toList()
            }
        emissions.emit(snapshot)
        if (isFirstUpsert) {
            onAfterFirstUpsert()
        }
    }

    override suspend fun upsertAll(entities: List<PassbookRecurringCommitmentEntity>) {
        if (entities.isEmpty()) return
        val snapshot =
            synchronized(lock) {
                for (entity in entities) {
                    upsertCount++
                    rows[entity.merchantKey] = entity
                }
                rows.values.toList()
            }
        emissions.emit(snapshot)
    }

    override suspend fun deleteByMerchantKey(merchantKey: String) {
        val snapshot =
            synchronized(lock) {
                rows.remove(merchantKey)
                rows.values.toList()
            }
        if (!suppressDeleteEmissions) {
            emissions.emit(snapshot)
        }
    }

    override suspend fun clearAll() {
        synchronized(lock) {
            rows.clear()
        }
        emissions.emit(emptyList())
    }
}
