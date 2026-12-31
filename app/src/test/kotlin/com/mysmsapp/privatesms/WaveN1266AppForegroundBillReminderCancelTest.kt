package com.mysmsapp.privatesms

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.net.Uri
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.notifications.AndroidSmsNotificationDispatcher
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1266AppForegroundBillReminderCancelTest {
    @Test
    fun `handleActivityStopSessionLock cancels both budget alerts and bill reminders on background worker when Finance Lock engages`() {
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

        val cancelAllCalls = AtomicInteger(0)
        val cancelBudgetCalls = AtomicInteger(0)
        val cancelBillCalls = AtomicInteger(0)
        val cancelBillThread = AtomicReference<String?>()
        val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "wave-n1266-bg-worker") }
        val backgroundDispatcher = executor.asCoroutineDispatcher()
        try {
            val dispatcher =
                RecordingFinanceNotificationDispatcher(
                    onCancelAll = { cancelAllCalls.incrementAndGet() },
                    onCancelBudget = { cancelBudgetCalls.incrementAndGet() },
                    onCancelBills = {
                        cancelBillThread.set(Thread.currentThread().name)
                        cancelBillCalls.incrementAndGet()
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
            assertEquals(1, cancelBillCalls.get())
            assertTrue(
                "Expected bill reminder cancellation on background worker, got ${cancelBillThread.get()}",
                cancelBillThread.get().orEmpty().startsWith("wave-n1266-bg-worker"),
            )
        } finally {
            backgroundDispatcher.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun `lockAppSessionsOnBackground removes active bill reminder notifications from shade while preserving non-bill reminders`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        shadowOf(notificationManager).setNotificationsEnabled(true)

        val financeAuth = createUnlockedFinanceAuth()
        val scheduleHelper = ScheduleNotificationHelper(context = context, financeAuthSessionManager = financeAuth)
        val realDispatcher = AndroidSmsNotificationDispatcher(context = context)
        runBlocking { postSampleBillAndTravelReminders(scheduleHelper) }
        assertEquals(2, shadowOf(notificationManager).allNotifications.size)

        val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "wave-n1266-e2e-worker") }
        val backgroundDispatcher = executor.asCoroutineDispatcher()
        try {
            val job =
                lockAppSessionsOnBackground(
                    vaultAuthSessionManager = null,
                    financeAuthSessionManager = financeAuth,
                    smsNotificationDispatcherProvider = { realDispatcher },
                    notificationCancelDispatcher = backgroundDispatcher,
                )
            assertNotNull(job)
            runBlocking { job?.join() }

            val remaining = shadowOf(notificationManager).allNotifications
            assertEquals(1, remaining.size)
            assertEquals(ScheduleNotificationHelper.CHANNEL_REMINDERS, remaining.single().channelId)
            assertEquals(
                "Train 12001 Shatabdi",
                remaining
                    .single()
                    .extras
                    .getCharSequence(Notification.EXTRA_TITLE)
                    ?.toString(),
            )
        } finally {
            backgroundDispatcher.close()
            executor.shutdownNow()
        }
    }

    private fun createUnlockedFinanceAuth(): FinanceAuthSessionManager =
        FinanceAuthSessionManager(pbkdf2Iterations = 10_000).apply {
            unlockWithBiometricSuccess()
            configureFinancePin("5678".toCharArray())
            setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
        }

    private suspend fun postSampleBillAndTravelReminders(scheduleHelper: ScheduleNotificationHelper) {
        assertTrue(
            scheduleHelper.postHydratedReminderAlert(
                scheduleId = "77777777-7777-4777-8777-777777777777",
                reminderType = ReminderType.BILL,
                title = "Gas Bill ₹1,450",
                subtitle = "IGL · Ref GAS-302",
                reminderId = "bill-rem-active",
            ),
        )
        assertTrue(
            scheduleHelper.postHydratedReminderAlert(
                scheduleId = "88888888-8888-4888-8888-888888888888",
                reminderType = ReminderType.TRAVEL,
                title = "Train 12001 Shatabdi",
                subtitle = "IRCTC · Ref PNR-771",
                reminderId = "travel-rem-active",
            ),
        )
    }

    private class RecordingFinanceNotificationDispatcher(
        private val onCancelAll: () -> Unit = {},
        private val onCancelBudget: () -> Unit = {},
        private val onCancelBills: () -> Unit = {},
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

        override fun cancelActiveBillReminderNotifications() {
            onCancelBills()
        }
    }
}
