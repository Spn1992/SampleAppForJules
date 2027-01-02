package com.mysmsapp.privatesms

import android.content.Context
import android.os.Build
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WidgetObserverCoordinatorAsyncTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun syncObserversForActiveWidgetsAsyncRunsWidgetLookupOffMainThread() =
        runTest {
            val executor =
                Executors.newSingleThreadExecutor { runnable ->
                    Thread(runnable, "test-widget-sync-io").apply { isDaemon = true }
                }
            val syncDispatcher = executor.asCoroutineDispatcher()
            try {
                val initCounts = mutableMapOf<String, AtomicInteger>()
                val providerInvoked = CountDownLatch(3)
                val observedOnMainThread = AtomicBoolean(false)
                val observedThreadName = AtomicReference<String?>(null)
                val coordinator =
                    WidgetObserverCoordinator(
                        context = context,
                        scope = backgroundScope,
                        collectors = trackingCollectors(initCounts),
                        activeWidgetIdsProvider = { _, providerClass ->
                            if (Looper.myLooper() == Looper.getMainLooper()) {
                                observedOnMainThread.set(true)
                            }
                            observedThreadName.set(Thread.currentThread().name)
                            providerInvoked.countDown()
                            if (providerClass == InboxUnreadWidgetProvider::class.java) {
                                intArrayOf(101)
                            } else {
                                IntArray(0)
                            }
                        },
                        syncDispatcher = syncDispatcher,
                    )

                val syncJob = coordinator.syncObserversForActiveWidgetsAsync()
                assertTrue("Async widget sync must run on background dispatcher", providerInvoked.await(5, TimeUnit.SECONDS))
                syncJob.join()
                runCurrent()

                assertFalse("Widget IPC lookup must never run on the main thread", observedOnMainThread.get())
                assertTrue(
                    "Widget IPC lookup must run on syncDispatcher thread, was ${observedThreadName.get()}",
                    observedThreadName.get()?.startsWith("test-widget-sync-io") == true,
                )
                assertTrue(coordinator.isObserverActiveForTesting("inboxThreads"))
                assertTrue(coordinator.isObserverActiveForTesting("blockingRules"))
                assertTrue(coordinator.isObserverActiveForTesting("previewPrivacy"))
                assertEquals(3, coordinator.activeObserverCountForTesting())
            } finally {
                syncDispatcher.close()
                executor.shutdownNow()
            }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun staleAsyncSyncDoesNotCancelWidgetEnabledWhileIpcIsInFlight() =
        runTest {
            val executor =
                Executors.newSingleThreadExecutor { runnable ->
                    Thread(runnable, "test-widget-sync-race-enable").apply { isDaemon = true }
                }
            val syncDispatcher = executor.asCoroutineDispatcher()
            try {
                val initCounts = mutableMapOf<String, AtomicInteger>()
                val ipcStarted = CountDownLatch(1)
                val allowIpcFinish = CountDownLatch(1)
                val coordinator =
                    WidgetObserverCoordinator(
                        context = context,
                        scope = backgroundScope,
                        collectors = trackingCollectors(initCounts),
                        activeWidgetIdsProvider = { _, providerClass ->
                            when (providerClass) {
                                InboxUnreadWidgetProvider::class.java -> {
                                    ipcStarted.countDown()
                                    assertTrue(allowIpcFinish.await(5, TimeUnit.SECONDS))
                                    IntArray(0)
                                }
                                UpcomingBillsWidgetProvider::class.java -> intArrayOf(7)
                                else -> IntArray(0)
                            }
                        },
                        syncDispatcher = syncDispatcher,
                    )

                val syncJob = coordinator.syncObserversForActiveWidgetsAsync()
                assertTrue("Background sync must enter widget IPC", ipcStarted.await(5, TimeUnit.SECONDS))

                // Must not block on stateLock while IPC is in flight, and must win over stale false snapshot
                coordinator.onWidgetEnabled(InboxUnreadWidgetProvider::class.java)
                runCurrent()
                assertTrue(coordinator.isObserverActiveForTesting("inboxThreads"))
                assertTrue(coordinator.isObserverActiveForTesting("blockingRules"))
                assertTrue(coordinator.isObserverActiveForTesting("previewPrivacy"))

                allowIpcFinish.countDown()
                syncJob.join()
                runCurrent()

                assertTrue("Concurrent onWidgetEnabled must survive stale sync", coordinator.isObserverActiveForTesting("inboxThreads"))
                assertTrue(coordinator.isObserverActiveForTesting("blockingRules"))
                assertTrue(coordinator.isObserverActiveForTesting("previewPrivacy"))
                assertTrue("Untouched provider must still adopt sync snapshot", coordinator.isObserverActiveForTesting("upcomingBills"))
                assertTrue(coordinator.isObserverActiveForTesting("financeLock"))
                assertTrue(coordinator.isObserverActiveForTesting("hideBalances"))
                assertEquals(6, coordinator.activeObserverCountForTesting())
            } finally {
                syncDispatcher.close()
                executor.shutdownNow()
            }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun staleAsyncSyncDoesNotResurrectWidgetDisabledWhileIpcIsInFlight() =
        runTest {
            val executor =
                Executors.newSingleThreadExecutor { runnable ->
                    Thread(runnable, "test-widget-sync-race-disable").apply { isDaemon = true }
                }
            val syncDispatcher = executor.asCoroutineDispatcher()
            try {
                val initCounts = mutableMapOf<String, AtomicInteger>()
                val ipcStarted = CountDownLatch(1)
                val allowIpcFinish = CountDownLatch(1)
                val coordinator =
                    WidgetObserverCoordinator(
                        context = context,
                        scope = backgroundScope,
                        collectors = trackingCollectors(initCounts),
                        activeWidgetIdsProvider = { _, providerClass ->
                            if (providerClass == InboxUnreadWidgetProvider::class.java) {
                                ipcStarted.countDown()
                                assertTrue(allowIpcFinish.await(5, TimeUnit.SECONDS))
                                intArrayOf(1)
                            } else {
                                IntArray(0)
                            }
                        },
                        syncDispatcher = syncDispatcher,
                    )

                coordinator.onWidgetEnabled(InboxUnreadWidgetProvider::class.java)
                runCurrent()
                assertEquals(3, coordinator.activeObserverCountForTesting())

                val syncJob = coordinator.syncObserversForActiveWidgetsAsync()
                assertTrue("Background sync must enter widget IPC", ipcStarted.await(5, TimeUnit.SECONDS))

                coordinator.onWidgetDisabled(InboxUnreadWidgetProvider::class.java)
                runCurrent()
                assertEquals(0, coordinator.activeObserverCountForTesting())

                allowIpcFinish.countDown()
                syncJob.join()
                runCurrent()

                assertFalse(
                    "Stale sync must not resurrect disabled widget observers",
                    coordinator.isObserverActiveForTesting("inboxThreads"),
                )
                assertEquals(0, coordinator.activeObserverCountForTesting())
            } finally {
                syncDispatcher.close()
                executor.shutdownNow()
            }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun olderSyncFinishingAfterNewerSyncDoesNotOverwriteNewerWidgetState() =
        runTest {
            val executor = Executors.newFixedThreadPool(2)
            val syncDispatcher = executor.asCoroutineDispatcher()
            try {
                val initCounts = mutableMapOf<String, AtomicInteger>()
                val inboxQueryCount = AtomicInteger(0)
                val firstSyncInIpc = CountDownLatch(1)
                val allowFirstSyncFinish = CountDownLatch(1)
                val coordinator =
                    WidgetObserverCoordinator(
                        context = context,
                        scope = backgroundScope,
                        collectors = trackingCollectors(initCounts),
                        activeWidgetIdsProvider = { _, providerClass ->
                            if (providerClass == InboxUnreadWidgetProvider::class.java) {
                                val callIndex = inboxQueryCount.incrementAndGet()
                                if (callIndex == 1) {
                                    firstSyncInIpc.countDown()
                                    assertTrue(allowFirstSyncFinish.await(5, TimeUnit.SECONDS))
                                    IntArray(0)
                                } else {
                                    intArrayOf(42)
                                }
                            } else {
                                IntArray(0)
                            }
                        },
                        syncDispatcher = syncDispatcher,
                    )

                val olderSync = coordinator.syncObserversForActiveWidgetsAsync()
                assertTrue("Older sync must enter IPC first", firstSyncInIpc.await(5, TimeUnit.SECONDS))

                val newerSync = coordinator.syncObserversForActiveWidgetsAsync()
                newerSync.join()
                runCurrent()
                assertTrue("Newer sync must activate inbox observers", coordinator.isObserverActiveForTesting("inboxThreads"))
                assertEquals(3, coordinator.activeObserverCountForTesting())

                allowFirstSyncFinish.countDown()
                olderSync.join()
                runCurrent()

                assertTrue(
                    "Older sync completing out of order must not overwrite newer sync state",
                    coordinator.isObserverActiveForTesting("inboxThreads"),
                )
                assertEquals(3, coordinator.activeObserverCountForTesting())
            } finally {
                syncDispatcher.close()
                executor.shutdownNow()
            }
        }

    private fun trackingCollectors(initCounts: MutableMap<String, AtomicInteger>): WidgetObserverCollectors {
        fun counter(key: String): AtomicInteger = initCounts.getOrPut(key) { AtomicInteger(0) }
        return object : WidgetObserverCollectors {
            override suspend fun collectInboxThreads() {
                counter("inboxThreads").incrementAndGet()
                awaitCancellation()
            }

            override suspend fun collectBlockingRules() {
                counter("blockingRules").incrementAndGet()
                awaitCancellation()
            }

            override suspend fun collectPreviewPrivacy() {
                counter("previewPrivacy").incrementAndGet()
                awaitCancellation()
            }

            override suspend fun collectUpcomingBills() {
                counter("upcomingBills").incrementAndGet()
                awaitCancellation()
            }

            override suspend fun collectFinanceLock() {
                counter("financeLock").incrementAndGet()
                awaitCancellation()
            }

            override suspend fun collectHideBalances() {
                counter("hideBalances").incrementAndGet()
                awaitCancellation()
            }

            override suspend fun collectPassbookManualCash() {
                counter("passbookManualCash").incrementAndGet()
                awaitCancellation()
            }

            override suspend fun collectPassbookSmsTransactions() {
                counter("passbookSmsTransactions").incrementAndGet()
                awaitCancellation()
            }

            override suspend fun collectPassbookBudgets() {
                counter("passbookBudgets").incrementAndGet()
                awaitCancellation()
            }
        }
    }
}
