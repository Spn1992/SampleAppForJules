package com.mysmsapp.privatesms

import android.app.Activity
import android.net.Uri
import android.os.Build
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN464BackgroundLockNotificationOffloadTest {
    @Test
    fun `handleActivityStopSessionLock locks sessions synchronously and cancels all notifications on background dispatcher`() {
        val vaultAuth = createUnlockedWholeAppLockAuth()
        val financeAuth = createUnlockedFinanceLockAuth()
        val tracker = AppForegroundActivityTracker()
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        tracker.onActivityStarted(activity)

        val callerThreadName = Thread.currentThread().name
        val providerResolveThread = AtomicReference<String?>()
        val cancelAllThread = AtomicReference<String?>()
        val cancelAllCalls = AtomicInteger(0)
        val cancelBudgetCalls = AtomicInteger(0)
        val releaseWorkerLatch = CountDownLatch(1)
        val workerStartedLatch = CountDownLatch(1)

        withBackgroundDispatcher("wave-n464-bg-cancel-worker") { backgroundDispatcher ->
            try {
                val dispatcher =
                    RecordingNotificationDispatcher(
                        onCancelAll = {
                            cancelAllThread.set(Thread.currentThread().name)
                            cancelAllCalls.incrementAndGet()
                            workerStartedLatch.countDown()
                            releaseWorkerLatch.await(5, TimeUnit.SECONDS)
                        },
                        onCancelBudget = { cancelBudgetCalls.incrementAndGet() },
                    )

                val job =
                    handleActivityStopSessionLock(
                        activity = activity,
                        foregroundActivityTracker = tracker,
                        vaultAuthSessionManager = vaultAuth,
                        financeAuthSessionManager = financeAuth,
                        smsNotificationDispatcherProvider = {
                            providerResolveThread.set(Thread.currentThread().name)
                            dispatcher
                        },
                        notificationCancelDispatcher = backgroundDispatcher,
                    )

                // Auth sessions must already be locked synchronously before background work finishes.
                assertFalse("Vault app session must lock synchronously", vaultAuth.isAppUnlocked.value)
                assertFalse("Finance session must lock synchronously", financeAuth.isFinanceUnlocked.value)
                assertNotNull("Background notification cancellation job must be scheduled", job)

                assertTrue("Background cancellation did not start", workerStartedLatch.await(5, TimeUnit.SECONDS))
                releaseWorkerLatch.countDown()
                runBlocking { job?.join() }

                assertEquals(1, cancelAllCalls.get())
                assertEquals(0, cancelBudgetCalls.get())
                assertTrue(
                    "Expected provider resolution on background worker thread, got ${providerResolveThread.get()}",
                    providerResolveThread.get().orEmpty().startsWith("wave-n464-bg-cancel-worker"),
                )
                assertTrue(
                    "Expected cancelAllActiveNotifications on background worker thread, got ${cancelAllThread.get()}",
                    cancelAllThread.get().orEmpty().startsWith("wave-n464-bg-cancel-worker"),
                )
                assertNotEquals(callerThreadName, cancelAllThread.get())
            } finally {
                releaseWorkerLatch.countDown()
            }
        }
    }

    private fun createUnlockedWholeAppLockAuth(): VaultAuthSessionManager =
        VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
            unlockVaultWithBiometricSuccess()
            configureVaultPin("1234".toCharArray())
            setAppLockEnabled(true)
        }

    private fun createUnlockedFinanceLockAuth(): FinanceAuthSessionManager =
        FinanceAuthSessionManager(pbkdf2Iterations = 10_000).apply {
            unlockWithBiometricSuccess()
            configureFinancePin("5678".toCharArray())
            setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
        }

    private inline fun withBackgroundDispatcher(
        threadName: String,
        block: (kotlinx.coroutines.CoroutineDispatcher) -> Unit,
    ) {
        val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, threadName) }
        val dispatcher = executor.asCoroutineDispatcher()
        try {
            block(dispatcher)
        } finally {
            dispatcher.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun `handleActivityStopSessionLock cancels only budget alerts on background dispatcher when only finance lock is active`() {
        val vaultAuth =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
            }
        val financeAuth =
            FinanceAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockWithBiometricSuccess()
                configureFinancePin("5678".toCharArray())
                setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
            }
        val tracker = AppForegroundActivityTracker()
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        tracker.onActivityStarted(activity)

        val cancelBudgetThread = AtomicReference<String?>()
        val cancelAllCalls = AtomicInteger(0)
        val cancelBudgetCalls = AtomicInteger(0)
        val backgroundExecutor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "wave-n464-finance-bg-worker")
            }
        val backgroundDispatcher = backgroundExecutor.asCoroutineDispatcher()
        try {
            val dispatcher =
                RecordingNotificationDispatcher(
                    onCancelAll = { cancelAllCalls.incrementAndGet() },
                    onCancelBudget = {
                        cancelBudgetThread.set(Thread.currentThread().name)
                        cancelBudgetCalls.incrementAndGet()
                    },
                )

            val job =
                handleActivityStopSessionLock(
                    activity = activity,
                    foregroundActivityTracker = tracker,
                    vaultAuthSessionManager = vaultAuth,
                    financeAuthSessionManager = financeAuth,
                    smsNotificationDispatcherProvider = { dispatcher },
                    notificationCancelDispatcher = backgroundDispatcher,
                )

            assertFalse("Finance session must lock synchronously", financeAuth.isFinanceUnlocked.value)
            assertNotNull(job)
            runBlocking { job?.join() }

            assertEquals(0, cancelAllCalls.get())
            assertEquals(1, cancelBudgetCalls.get())
            assertTrue(
                "Expected cancelActiveBudgetAlertNotifications on background worker thread, got ${cancelBudgetThread.get()}",
                cancelBudgetThread.get().orEmpty().startsWith("wave-n464-finance-bg-worker"),
            )
        } finally {
            backgroundDispatcher.close()
            backgroundExecutor.shutdownNow()
        }
    }

    @Test
    fun `handleActivityStopSessionLock never resolves lazy dispatcher when shouldLock is false or locks are disabled`() {
        val providerInvocations = AtomicInteger(0)
        val dispatcher = RecordingNotificationDispatcher()

        // Case 1: shouldLock is false because another activity remains started.
        val lockedVaultAuth =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("1234".toCharArray())
                setAppLockEnabled(true)
            }
        val tracker = AppForegroundActivityTracker()
        val first = Robolectric.buildActivity(Activity::class.java).create().get()
        val second = Robolectric.buildActivity(Activity::class.java).create().get()
        tracker.onActivityStarted(first)
        tracker.onActivityStarted(second)

        val firstJob =
            handleActivityStopSessionLock(
                activity = second,
                foregroundActivityTracker = tracker,
                vaultAuthSessionManager = lockedVaultAuth,
                financeAuthSessionManager = null,
                smsNotificationDispatcherProvider = {
                    providerInvocations.incrementAndGet()
                    dispatcher
                },
            )
        assertNull(firstJob)
        assertEquals(0, providerInvocations.get())

        // Case 2: shouldLock is true, but neither Whole-App Lock nor Finance Lock is enabled.
        val unlockedVaultAuth =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
            }
        val unlockedFinanceAuth =
            FinanceAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockWithBiometricSuccess()
            }
        val secondJob =
            handleActivityStopSessionLock(
                activity = first,
                foregroundActivityTracker = tracker,
                vaultAuthSessionManager = unlockedVaultAuth,
                financeAuthSessionManager = unlockedFinanceAuth,
                smsNotificationDispatcherProvider = {
                    providerInvocations.incrementAndGet()
                    dispatcher
                },
            )
        assertNull(secondJob)
        assertFalse(unlockedVaultAuth.isUnlocked.value)
        assertFalse(unlockedFinanceAuth.isFinanceUnlocked.value)
        assertEquals(0, providerInvocations.get())
    }

    @Test
    fun `lockAppSessionsOnBackground catches system service failures and rethrows CancellationException`() {
        val vaultAuth =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("1234".toCharArray())
                setAppLockEnabled(true)
            }
        val backgroundExecutor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "wave-n464-error-handling-worker")
            }
        val backgroundDispatcher = backgroundExecutor.asCoroutineDispatcher()
        try {
            val failingJob =
                lockAppSessionsOnBackground(
                    vaultAuthSessionManager = vaultAuth,
                    financeAuthSessionManager = null,
                    smsNotificationDispatcherProvider = {
                        RecordingNotificationDispatcher(
                            onCancelAll = { throw IllegalStateException("NotificationManager Binder failure") },
                        )
                    },
                    notificationCancelDispatcher = backgroundDispatcher,
                )
            assertNotNull(failingJob)
            runBlocking { failingJob?.join() }
            assertFalse("Non-cancellation failure should be caught without cancelling job", failingJob!!.isCancelled)

            val cancellingJob =
                lockAppSessionsOnBackground(
                    vaultAuthSessionManager = vaultAuth,
                    financeAuthSessionManager = null,
                    smsNotificationDispatcherProvider = {
                        RecordingNotificationDispatcher(
                            onCancelAll = { throw CancellationException("Cancelled") },
                        )
                    },
                    notificationCancelDispatcher = backgroundDispatcher,
                )
            assertNotNull(cancellingJob)
            runBlocking { cancellingJob?.join() }
            assertTrue("CancellationException must not be swallowed", cancellingJob!!.isCancelled)
        } finally {
            backgroundDispatcher.close()
            backgroundExecutor.shutdownNow()
        }
    }

    private class RecordingNotificationDispatcher(
        private val onCancelAll: () -> Unit = {},
        private val onCancelBudget: () -> Unit = {},
    ) : SmsNotificationDispatcher {
        override fun ensureChannelsRegistered() = Unit

        override fun notifyIncomingSms(
            messageUri: Uri?,
            sender: String,
            body: String,
            subId: Int,
            threadId: Long?,
        ) = Unit

        override fun notifyIncomingMms(
            mmsUri: Uri?,
            sender: String?,
            subject: String?,
            retryableDownloadPending: Boolean,
            subId: Int,
            threadId: Long?,
        ) = Unit

        override fun notifyFailedMessage(
            messageUri: Uri?,
            recipient: String,
        ) = Unit

        override fun cancelAllActiveNotifications() {
            onCancelAll()
        }

        override fun cancelActiveBudgetAlertNotifications() {
            onCancelBudget()
        }
    }
}
