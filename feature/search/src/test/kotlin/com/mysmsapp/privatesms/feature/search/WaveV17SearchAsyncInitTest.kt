package com.mysmsapp.privatesms.feature.search

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class WaveV17SearchAsyncInitTest {
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `OfflineSearchViewModel does not call getActiveSims synchronously during construction`() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            try {
                val getActiveSimsCalls = AtomicInteger(0)
                val singleSimProvider =
                    object : ActiveSimProvider {
                        override fun hasReadPhoneStatePermission(): Boolean = true

                        override fun getActiveSims(): List<ActiveSimSlot> {
                            getActiveSimsCalls.incrementAndGet()
                            return listOf(ActiveSimSlot(1, 0, "Jio", "SIM 1"))
                        }

                        override fun getDefaultSmsSubscriptionId(): Int = 1
                    }
                val repo =
                    MessageSearchRepository(
                        dao = db.vaultTrashDao(),
                        recentSearchQueryDao = db.recentSearchQueryDao(),
                        classificationAuditDao = db.classificationAuditDao(),
                        activeSimProvider = singleSimProvider,
                    )

                val vm =
                    OfflineSearchViewModel(
                        repository = repo,
                        activeSimProvider = singleSimProvider,
                        ioDispatcher = testDispatcher,
                        debounceMillis = 0L,
                    )

                assertEquals(
                    "Active SIM IPC must not run synchronously on the calling thread during ViewModel construction",
                    0,
                    getActiveSimsCalls.get(),
                )
                assertTrue(vm.uiState.value.isDualSimAvailable)

                advanceUntilIdle()

                assertEquals(1, getActiveSimsCalls.get())
                assertFalse(vm.uiState.value.isDualSimAvailable)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun `OfflineSearchViewModel queries active SIMs on injected IO dispatcher thread`() =
        runTest {
            val mainDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(mainDispatcher)
            val ioExecutor =
                Executors.newSingleThreadExecutor { runnable ->
                    Thread(runnable, "search-sim-io-test-thread")
                }
            val ioDispatcher = ioExecutor.asCoroutineDispatcher()
            try {
                val callingThreadId = Thread.currentThread().id
                val simQueryThreadId = AtomicReference<Long?>(null)
                val simQueryThreadName = AtomicReference<String?>(null)
                val latch = CountDownLatch(1)
                val singleSimProvider =
                    object : ActiveSimProvider {
                        override fun hasReadPhoneStatePermission(): Boolean = true

                        override fun getActiveSims(): List<ActiveSimSlot> {
                            simQueryThreadId.set(Thread.currentThread().id)
                            simQueryThreadName.set(Thread.currentThread().name)
                            latch.countDown()
                            return listOf(ActiveSimSlot(1, 0, "Airtel", "SIM 1"))
                        }

                        override fun getDefaultSmsSubscriptionId(): Int = 1
                    }
                val repo =
                    MessageSearchRepository(
                        dao = db.vaultTrashDao(),
                        recentSearchQueryDao = db.recentSearchQueryDao(),
                        classificationAuditDao = db.classificationAuditDao(),
                        activeSimProvider = singleSimProvider,
                    )

                val vm =
                    OfflineSearchViewModel(
                        repository = repo,
                        activeSimProvider = singleSimProvider,
                        ioDispatcher = ioDispatcher,
                        debounceMillis = 0L,
                    )
                advanceUntilIdle()

                assertTrue("Timed out waiting for IO active SIM query", latch.await(5, TimeUnit.SECONDS))
                val actualThreadName = simQueryThreadName.get().orEmpty()
                assertTrue(
                    "Expected IO test thread, got: $actualThreadName",
                    actualThreadName.startsWith("search-sim-io-test-thread"),
                )
                assertTrue(
                    "SIM query must run off the calling/main thread",
                    simQueryThreadId.get() != callingThreadId,
                )

                // Wait for the state update to propagate back on the main test dispatcher
                repeat(20) {
                    advanceUntilIdle()
                    if (!vm.uiState.value.isDualSimAvailable) return@repeat
                    Thread.sleep(10L)
                }
                assertFalse(vm.uiState.value.isDualSimAvailable)
            } finally {
                ioDispatcher.close()
                ioExecutor.shutdownNow()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun `OfflineSearchViewModel clears active SIM filter if async SIM query resolves to single-SIM`() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            try {
                val singleSimProvider =
                    object : ActiveSimProvider {
                        override fun hasReadPhoneStatePermission(): Boolean = true

                        override fun getActiveSims(): List<ActiveSimSlot> = listOf(ActiveSimSlot(1, 0, "Jio", "SIM 1"))

                        override fun getDefaultSmsSubscriptionId(): Int = 1
                    }
                val repo =
                    MessageSearchRepository(
                        dao = db.vaultTrashDao(),
                        recentSearchQueryDao = db.recentSearchQueryDao(),
                        classificationAuditDao = db.classificationAuditDao(),
                        activeSimProvider = singleSimProvider,
                    )
                val vm =
                    OfflineSearchViewModel(
                        repository = repo,
                        activeSimProvider = singleSimProvider,
                        ioDispatcher = testDispatcher,
                        debounceMillis = 0L,
                    )

                // User selects SIM filter before async SIM detection finishes
                vm.setSimFilter(SearchSimFilter.SIM_2)
                assertEquals(SearchSimFilter.SIM_2, vm.uiState.value.filters.simFilter)

                advanceUntilIdle()

                assertFalse(vm.uiState.value.isDualSimAvailable)
                assertEquals(SearchSimFilter.ANY, vm.uiState.value.filters.simFilter)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun `OfflineSearchViewModel degrades safely to dual-SIM default when activeSimProvider throws`() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            try {
                val failingSimProvider =
                    object : ActiveSimProvider {
                        override fun hasReadPhoneStatePermission(): Boolean = true

                        override fun getActiveSims(): List<ActiveSimSlot> = throw SecurityException("IPC failure")

                        override fun getDefaultSmsSubscriptionId(): Int = -1
                    }
                val repo =
                    MessageSearchRepository(
                        dao = db.vaultTrashDao(),
                        recentSearchQueryDao = db.recentSearchQueryDao(),
                        classificationAuditDao = db.classificationAuditDao(),
                        activeSimProvider = failingSimProvider,
                    )
                val vm =
                    OfflineSearchViewModel(
                        repository = repo,
                        activeSimProvider = failingSimProvider,
                        ioDispatcher = testDispatcher,
                        debounceMillis = 0L,
                    )

                advanceUntilIdle()

                assertTrue(vm.uiState.value.isDualSimAvailable)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun `OfflineSearchViewModel refreshes results without SIM filter when pending single-SIM detection clears active filter`() =
        runTest {
            val mainDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(mainDispatcher)
            val ioExecutor = Executors.newFixedThreadPool(2)
            val ioDispatcher = ioExecutor.asCoroutineDispatcher()
            val simQueryStarted = CountDownLatch(1)
            val releaseSimQuery = CountDownLatch(1)
            try {
                seedDualSimInvoiceMessages()
                val repo =
                    MessageSearchRepository(
                        dao = db.vaultTrashDao(),
                        recentSearchQueryDao = db.recentSearchQueryDao(),
                        classificationAuditDao = db.classificationAuditDao(),
                        activeSimProvider = singleSimProvider(),
                    )
                val vm =
                    OfflineSearchViewModel(
                        repository = repo,
                        activeSimProvider =
                            singleSimProvider {
                                simQueryStarted.countDown()
                                releaseSimQuery.await(5, TimeUnit.SECONDS)
                            },
                        ioDispatcher = ioDispatcher,
                        debounceMillis = 0L,
                    )

                advanceUntilIdle()
                assertTrue("Timed out waiting for pending SIM query to start", simQueryStarted.await(5, TimeUnit.SECONDS))
                assertTrue(vm.uiState.value.isDualSimAvailable)

                // Apply query + SIM_2 filter while async SIM detection is still pending
                vm.onQueryChange("Invoice")
                vm.setSimFilter(SearchSimFilter.SIM_2)
                awaitState(vm) { !it.isLoading && it.results.size == 1 }
                assertEquals(SearchSimFilter.SIM_2, vm.uiState.value.filters.simFilter)
                assertEquals(
                    listOf(102L),
                    vm.uiState.value.results
                        .map { it.providerMessageId },
                )

                // Complete pending single-SIM detection; simFilter should clear and results should refresh
                releaseSimQuery.countDown()
                awaitState(vm) { !it.isDualSimAvailable && !it.isLoading && it.results.size == 2 }

                val finalState = vm.uiState.value
                assertFalse(finalState.isDualSimAvailable)
                assertEquals(SearchSimFilter.ANY, finalState.filters.simFilter)
                assertFalse(finalState.isLoading)
                assertEquals(setOf(101L, 102L), finalState.results.map { it.providerMessageId }.toSet())
            } finally {
                releaseSimQuery.countDown()
                ioDispatcher.close()
                ioExecutor.shutdownNow()
                Dispatchers.resetMain()
            }
        }

    private fun kotlinx.coroutines.test.TestScope.awaitState(
        vm: OfflineSearchViewModel,
        predicate: (OfflineSearchUiState) -> Boolean,
    ) {
        repeat(50) {
            advanceUntilIdle()
            if (predicate(vm.uiState.value)) return
            Thread.sleep(10L)
        }
    }

    private fun singleSimProvider(beforeReturn: () -> Unit = {}): ActiveSimProvider =
        object : ActiveSimProvider {
            override fun hasReadPhoneStatePermission(): Boolean = true

            override fun getActiveSims(): List<ActiveSimSlot> {
                beforeReturn()
                return listOf(ActiveSimSlot(1, 0, "Jio", "SIM 1"))
            }

            override fun getDefaultSmsSubscriptionId(): Int = 1
        }

    private suspend fun seedDualSimInvoiceMessages() {
        insertIndexedMessage(
            providerId = 101L,
            address = "+15550001001",
            body = "Invoice alpha on SIM 1",
            simSlot = 1,
            subscriptionId = 1,
        )
        insertIndexedMessage(
            providerId = 102L,
            address = "+15550001002",
            body = "Invoice beta on SIM 2",
            simSlot = 2,
            subscriptionId = 2,
        )
    }

    private suspend fun insertIndexedMessage(
        providerId: Long,
        address: String,
        body: String,
        simSlot: Int?,
        subscriptionId: Int?,
    ) {
        val now = 1_765_200_000_000L
        val metaId =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = providerId,
                    address = address,
                    protocol = MessageProtocol.SMS,
                    providerMessageId = providerId,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = now,
                    isRead = true,
                    displayTitle = address,
                    previewSummary = body,
                    createdAtMillis = now,
                    updatedAtMillis = now,
                    subscriptionId = subscriptionId,
                    simSlot = simSlot,
                ),
            )
        db.vaultTrashDao().upsertFtsEntry(
            MessageSearchFtsEntity(
                rowId = metaId,
                senderAddress = address,
                displayTitle = address,
                searchableBody = body,
            ),
        )
    }
}
