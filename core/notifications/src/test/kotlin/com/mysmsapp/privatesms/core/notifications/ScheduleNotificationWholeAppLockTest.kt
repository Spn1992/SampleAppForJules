package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultPinKeyPolicy
import com.mysmsapp.privatesms.core.security.VaultPinRecord
import com.mysmsapp.privatesms.core.security.VaultPinStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ScheduleNotificationWholeAppLockTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val pm = shadowOf(context.packageManager)
        val activityInfo =
            ActivityInfo().apply {
                packageName = context.packageName
                name = "${context.packageName}.MainActivity"
                exported = true
            }
        pm.addOrUpdateActivity(activityInfo)
        val launcherFilter =
            IntentFilter(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
        pm.addIntentFilterForActivity(
            ComponentName(context.packageName, activityInfo.name),
            launcherFilter,
        )
    }

    @Test
    fun `postHydratedReminderAlert redacts sensitive details and omits actions while Whole-App Lock is locked`() =
        runTest {
            val auth =
                VaultAuthSessionManager().apply {
                    setAppLockEnabled(true)
                    lockSession()
                }
            val helper = ScheduleNotificationHelper(context, auth)
            val manager = context.getSystemService(NotificationManager::class.java)!!

            helper.postHydratedReminderAlert(
                scheduleId = UUID.randomUUID().toString(),
                reminderType = ReminderType.BILL,
                title = "Pay HDFC Credit Card XX4821",
                subtitle = "INR 18,450 due tomorrow · Ref BILL998811",
                reminderId = "rem-bill-1",
            )
            helper.postHydratedReminderAlert(
                scheduleId = UUID.randomUUID().toString(),
                reminderType = ReminderType.TRAVEL,
                title = "IndiGo 6E-204 DEL to BLR",
                subtitle = "PNR ABC123 · Boarding 06:15",
                reminderId = "rem-travel-2",
            )

            val notifications = manager.activeNotifications.map { it.notification }
            assertEquals(2, notifications.size)
            val billNotif = notifications.first { it.channelId == ScheduleNotificationHelper.CHANNEL_BILLS }
            val travelNotif = notifications.first { it.channelId == ScheduleNotificationHelper.CHANNEL_REMINDERS }

            assertRedactedScheduleNotification(
                notification = billNotif,
                expectedTitle = "Bill reminder",
                expectedText = "Unlock to view reminder details.",
                forbiddenSnippets = listOf("HDFC", "4821", "18,450", "BILL998811"),
                expectedDestination = NotificationActionContract.DESTINATION_REMINDERS,
            )
            assertRedactedScheduleNotification(
                notification = travelNotif,
                expectedTitle = "Upcoming reminder",
                expectedText = "Unlock to view reminder details.",
                forbiddenSnippets = listOf("IndiGo", "6E-204", "ABC123", "DEL"),
                expectedDestination = NotificationActionContract.DESTINATION_REMINDERS,
            )
        }

    @Test
    fun `postScheduledSmsOutcomeAlert redacts summary and omits Retry action while locked or on read error`() =
        runTest {
            val failingStore =
                object : VaultPinStore {
                    override val policy: VaultPinKeyPolicy = VaultPinKeyPolicy()

                    override fun read(): VaultPinRecord = throw IOException("Simulated read error")

                    override fun write(record: VaultPinRecord) = Unit

                    override fun clear() = Unit
                }
            val auth = VaultAuthSessionManager(pinStore = failingStore, pbkdf2Iterations = 10_000)
            assertTrue(auth.hasPinStorageReadError.value)
            assertTrue(auth.isWholeAppLocked())

            val helper = ScheduleNotificationHelper(context, auth)
            val manager = context.getSystemService(NotificationManager::class.java)!!

            helper.postScheduledSmsOutcomeAlert(
                scheduleUuid = UUID.randomUUID().toString(),
                succeeded = true,
                summaryText = "Sent to +15551234567: Happy birthday secret!",
                isVaultedConversation = false,
            )
            helper.postScheduledSmsOutcomeAlert(
                scheduleUuid = UUID.randomUUID().toString(),
                succeeded = false,
                summaryText = "Failed sending to Aanya Sharma (+15559876543)",
                isVaultedConversation = false,
            )

            val notifications = manager.activeNotifications.map { it.notification }
            assertEquals(2, notifications.size)
            val sentNotif = notifications.first { it.channelId == ScheduleNotificationHelper.CHANNEL_SCHEDULED_MESSAGES }
            val failedNotif = notifications.first { it.channelId == ScheduleNotificationHelper.CHANNEL_FAILED_MESSAGES }

            assertRedactedScheduleNotification(
                notification = sentNotif,
                expectedTitle = "Scheduled message sent",
                expectedText = "Unlock to inspect scheduled message status.",
                forbiddenSnippets = listOf("+15551234567", "Happy birthday secret"),
                expectedDestination = NotificationActionContract.DESTINATION_SCHEDULER,
            )
            assertRedactedScheduleNotification(
                notification = failedNotif,
                expectedTitle = "Scheduled message needs attention",
                expectedText = "Unlock to inspect scheduled message status.",
                forbiddenSnippets = listOf("Aanya", "+15559876543"),
                expectedDestination = NotificationActionContract.DESTINATION_SCHEDULER,
            )
        }

    @Test
    fun `cancelAllActiveNotifications clears active reminders, bills, and scheduled_messages notifications`() =
        runTest {
            val auth = VaultAuthSessionManager()
            val helper = ScheduleNotificationHelper(context, auth)
            val dispatcher = AndroidSmsNotificationDispatcher(context, auth)
            val manager = context.getSystemService(NotificationManager::class.java)!!

            helper.postHydratedReminderAlert(
                scheduleId = UUID.randomUUID().toString(),
                reminderType = ReminderType.BILL,
                title = "Pay electricity bill",
                subtitle = "Due today",
                reminderId = "rem-1",
            )
            helper.postHydratedReminderAlert(
                scheduleId = UUID.randomUUID().toString(),
                reminderType = ReminderType.CUSTOM,
                title = "Doctor appointment",
                subtitle = "At 4 PM",
                reminderId = "rem-2",
            )
            helper.postScheduledSmsOutcomeAlert(
                scheduleUuid = UUID.randomUUID().toString(),
                succeeded = true,
                summaryText = "Delivered to outbox",
                isVaultedConversation = false,
            )
            assertEquals(3, manager.activeNotifications.size)

            auth.setAppLockEnabled(true)
            auth.lockSession()
            dispatcher.cancelAllActiveNotifications()

            assertEquals(0, manager.activeNotifications.size)
        }

    private fun assertRedactedScheduleNotification(
        notification: Notification,
        expectedTitle: String,
        expectedText: String,
        forbiddenSnippets: List<String>,
        expectedDestination: String,
    ) {
        assertEquals(NotificationCompat.VISIBILITY_PRIVATE, notification.visibility)
        val title =
            notification.extras
                .getCharSequence(Notification.EXTRA_TITLE)
                ?.toString()
                .orEmpty()
        val text =
            notification.extras
                .getCharSequence(Notification.EXTRA_TEXT)
                ?.toString()
                .orEmpty()
        assertEquals(expectedTitle, title)
        assertEquals(expectedText, text)
        for (snippet in forbiddenSnippets) {
            assertFalse("Title leaked '$snippet'", title.contains(snippet))
            assertFalse("Text leaked '$snippet'", text.contains(snippet))
        }
        assertTrue(
            "Locked schedule notification must not expose quick actions",
            notification.actions.isNullOrEmpty(),
        )
        val savedIntent = shadowOf(notification.contentIntent).savedIntent
        assertEquals(
            "Locked schedule notification must preserve static non-PII destination extra",
            expectedDestination,
            savedIntent.getStringExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
        )
    }
}
