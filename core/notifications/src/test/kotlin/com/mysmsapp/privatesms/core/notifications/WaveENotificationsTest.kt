package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveENotificationsTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var privacyFilter: MessageNotificationPrivacyFilter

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
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        privacyFilter = MessageNotificationPrivacyFilter(db.vaultTrashDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `unlocked SMS notification prefers senderDisplayName, attaches Delete within 3-action budget, and keeps lock-screen redacted`() {
        val dispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter)
        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/42"),
            sender = "+15551234567",
            body = "Are we still on for lunch at noon?",
            subId = 2,
            threadId = 19L,
            senderDisplayName = "Aanya Sharma",
        )

        val manager = context.getSystemService(NotificationManager::class.java)!!
        val notification =
            shadowOf(manager)
                .allNotifications
                .first { it.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() == "Aanya Sharma" }

        assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
        assertNotNull(notification.publicVersion)
        val publicText =
            notification.publicVersion.extras
                .getCharSequence(Notification.EXTRA_TEXT)
                ?.toString()
                .orEmpty()
        assertFalse(publicText.contains("Aanya"))
        assertFalse(publicText.contains("+15551234567"))

        val contentIntent = shadowOf(notification.contentIntent).savedIntent
        assertEquals("+15551234567", contentIntent.getStringExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER))
        assertEquals(19L, contentIntent.getLongExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, -1L))

        val actionTitles = notification.actions.map { it.title?.toString() }
        assertEquals(listOf("Reply", "Mark as read", "Delete"), actionTitles)
        val deleteAction = notification.actions.first { it.title?.toString() == "Delete" }
        assertEquals(NotificationCompat.Action.SEMANTIC_ACTION_DELETE, deleteAction.semanticAction)
        val deleteShadow = shadowOf(deleteAction.actionIntent)
        assertTrue((deleteShadow.flags and PendingIntent.FLAG_IMMUTABLE) != 0)
        assertEquals(NotificationActionContract.ACTION_DELETE, deleteShadow.savedIntent.action)
        assertEquals(
            "content://sms/inbox/42",
            deleteShadow.savedIntent.getStringExtra(NotificationActionContract.EXTRA_MESSAGE_URI),
        )
        assertEquals(19L, deleteShadow.savedIntent.getLongExtra(NotificationActionContract.EXTRA_THREAD_ID, -1L))
        assertEquals("+15551234567", deleteShadow.savedIntent.getStringExtra(NotificationActionContract.EXTRA_SENDER))
    }

    @Test
    fun `OTP SMS notification omits Block sender and attaches Copy OTP plus Copy and Delete`() {
        val dispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter)
        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/77"),
            sender = "AD-HDFCBK-S",
            body = "Your OTP is 849201 for login.",
            subId = 1,
            threadId = 21L,
            senderDisplayName = "HDFC Bank",
        )

        val manager = context.getSystemService(NotificationManager::class.java)!!
        val notification =
            shadowOf(manager)
                .allNotifications
                .first { it.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() == "HDFC Bank" }

        val actionTitles = notification.actions.map { it.title?.toString() }
        assertTrue(actionTitles.contains("Copy OTP"))
        assertTrue(actionTitles.contains("Copy & Delete"))
        assertFalse(actionTitles.contains("Block sender"))
    }

    @Test
    fun `failed message notification prefers recipientDisplayName and deep-links to conversation`() {
        val dispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter)
        dispatcher.notifyFailedMessage(
            messageUri = Uri.parse("content://sms/failed/10"),
            recipient = "+15559876543",
            threadId = 88L,
            recipientDisplayName = "Rohan Mehta",
        )

        val manager = context.getSystemService(NotificationManager::class.java)!!
        val notification =
            shadowOf(manager)
                .allNotifications
                .first {
                    it.extras
                        .getCharSequence(Notification.EXTRA_TEXT)
                        ?.toString()
                        ?.contains("Rohan Mehta") == true
                }

        assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
        assertNotNull(notification.contentIntent)
        val savedIntent = shadowOf(notification.contentIntent).savedIntent
        assertTrue(savedIntent.getBooleanExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, false))
        assertEquals("+15559876543", savedIntent.getStringExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER))
        assertEquals(88L, savedIntent.getLongExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, -1L))
    }

    @Test
    fun `ScheduleNotificationHelper attaches Reminders deep link with bill-specific actions and flexible snooze extra`() =
        runTest {
            val helper = ScheduleNotificationHelper(context)
            val customSnoozeMillis = 30L * 60_000L
            helper.postHydratedReminderAlert(
                scheduleId = UUID.randomUUID().toString(),
                reminderType = com.mysmsapp.privatesms.core.model.ReminderType.BILL,
                title = "Pay electricity bill",
                subtitle = "Due tomorrow",
                reminderId = "rem-123",
                snoozeDurationMillis = customSnoozeMillis,
            )

            val manager = context.getSystemService(NotificationManager::class.java)!!
            val billNotif =
                shadowOf(manager)
                    .allNotifications
                    .first { it.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() == "Pay electricity bill" }
            assertEquals(NotificationCompat.VISIBILITY_PRIVATE, billNotif.visibility)
            val reminderContent = shadowOf(billNotif.contentIntent)
            assertTrue((reminderContent.flags and PendingIntent.FLAG_IMMUTABLE) != 0)
            assertEquals(
                NotificationActionContract.DESTINATION_REMINDERS,
                reminderContent.savedIntent.getStringExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
            )
            assertEquals(3, billNotif.actions.size)
            val snoozeAction = billNotif.actions.firstOrNull { it.title?.toString() == "Snooze 30m" }
            val markPaidAction = billNotif.actions.firstOrNull { it.title?.toString() == "Mark as paid" }
            val payBillAction = billNotif.actions.firstOrNull { it.title?.toString() == "Pay bill" }
            assertNotNull(snoozeAction)
            assertNotNull(markPaidAction)
            assertNotNull(payBillAction)
            assertEquals(
                NotificationActionContract.ACTION_SNOOZE_REMINDER,
                shadowOf(snoozeAction!!.actionIntent).savedIntent.action,
            )
            assertEquals(
                "rem-123",
                shadowOf(snoozeAction.actionIntent).savedIntent.getStringExtra(NotificationActionContract.EXTRA_REMINDER_ID),
            )
            assertEquals(
                customSnoozeMillis,
                shadowOf(snoozeAction.actionIntent)
                    .savedIntent
                    .getLongExtra(NotificationActionContract.EXTRA_SNOOZE_DURATION_MILLIS, -1L),
            )
            assertEquals(
                NotificationActionContract.ACTION_MARK_REMINDER_DONE,
                shadowOf(markPaidAction!!.actionIntent).savedIntent.action,
            )
            val payBillIntent = shadowOf(payBillAction!!.actionIntent).savedIntent
            assertEquals(Intent.ACTION_VIEW, payBillIntent.action)
            assertEquals(NotificationActionContract.BILL_PAY_WEB_FALLBACK_URL, payBillIntent.dataString)
        }

    @Test
    fun `ScheduleNotificationHelper uses UPI intent when a CATEGORY_DEFAULT handler exists and falls back otherwise`() =
        runTest {
            val helper = ScheduleNotificationHelper(context)
            val shadowPm = shadowOf(context.packageManager)
            val nonDefaultUpiComponent = ComponentName("com.example.upi.nondefault", "com.example.upi.NonDefaultActivity")
            shadowPm.addActivityIfNotPresent(nonDefaultUpiComponent)
            shadowPm.addIntentFilterForActivity(
                nonDefaultUpiComponent,
                IntentFilter(Intent.ACTION_VIEW).apply {
                    addDataScheme("upi")
                },
            )

            helper.postHydratedReminderAlert(
                scheduleId = UUID.randomUUID().toString(),
                reminderType = com.mysmsapp.privatesms.core.model.ReminderType.BILL,
                title = "Pay gas bill",
                subtitle = "Due today",
                reminderId = "rem-gas-1",
            )
            val manager = context.getSystemService(NotificationManager::class.java)!!
            val fallbackNotif =
                shadowOf(manager)
                    .allNotifications
                    .first { it.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() == "Pay gas bill" }
            val fallbackPayIntent =
                shadowOf(fallbackNotif.actions.first { it.title?.toString() == "Pay bill" }.actionIntent).savedIntent
            assertEquals(Intent.ACTION_VIEW, fallbackPayIntent.action)
            assertEquals(NotificationActionContract.BILL_PAY_WEB_FALLBACK_URL, fallbackPayIntent.dataString)

            val defaultUpiComponent = ComponentName("com.example.upi.defaultapp", "com.example.upi.UpiPayActivity")
            shadowPm.addActivityIfNotPresent(defaultUpiComponent)
            shadowPm.addIntentFilterForActivity(
                defaultUpiComponent,
                IntentFilter(Intent.ACTION_VIEW).apply {
                    addCategory(Intent.CATEGORY_DEFAULT)
                    addDataScheme("upi")
                },
            )

            helper.postHydratedReminderAlert(
                scheduleId = UUID.randomUUID().toString(),
                reminderType = com.mysmsapp.privatesms.core.model.ReminderType.BILL,
                title = "Pay water bill",
                subtitle = "Due tomorrow",
                reminderId = "rem-water-2",
            )
            val upiNotif =
                shadowOf(manager)
                    .allNotifications
                    .first { it.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() == "Pay water bill" }
            val upiPayIntent =
                shadowOf(upiNotif.actions.first { it.title?.toString() == "Pay bill" }.actionIntent).savedIntent
            assertEquals(Intent.ACTION_VIEW, upiPayIntent.action)
            assertEquals(NotificationActionContract.BILL_PAY_UPI_URI, upiPayIntent.dataString)
        }

    @Test
    fun `ScheduleNotificationHelper uses Mark done and default snooze for non-bill reminders`() =
        runTest {
            val helper = ScheduleNotificationHelper(context)
            helper.postHydratedReminderAlert(
                scheduleId = UUID.randomUUID().toString(),
                reminderType = com.mysmsapp.privatesms.core.model.ReminderType.TRAVEL,
                title = "Flight to BLR",
                subtitle = "Boarding at 7 AM",
                reminderId = "rem-456",
                snoozeDurationMillis = -5L,
            )

            val manager = context.getSystemService(NotificationManager::class.java)!!
            val travelNotif =
                shadowOf(manager)
                    .allNotifications
                    .first { it.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() == "Flight to BLR" }
            assertEquals(2, travelNotif.actions.size)
            val travelSnooze = travelNotif.actions.firstOrNull { it.title?.toString() == "Snooze 1h" }
            val travelDone = travelNotif.actions.firstOrNull { it.title?.toString() == "Mark done" }
            assertNotNull(travelSnooze)
            assertNotNull(travelDone)
            assertNull(travelNotif.actions.firstOrNull { it.title?.toString() == "Pay bill" })
            assertEquals(
                NotificationActionContract.DEFAULT_REMINDER_SNOOZE_MILLIS,
                shadowOf(travelSnooze!!.actionIntent)
                    .savedIntent
                    .getLongExtra(NotificationActionContract.EXTRA_SNOOZE_DURATION_MILLIS, -1L),
            )
        }

    @Test
    fun `ScheduleNotificationHelper attaches Scheduler deep link and Retry only on failure`() =
        runTest {
            val helper = ScheduleNotificationHelper(context)
            val failedScheduleUuid = UUID.randomUUID().toString()

            helper.postScheduledSmsOutcomeAlert(
                scheduleUuid = failedScheduleUuid,
                succeeded = false,
                summaryText = "Tap Retry to resend",
                isVaultedConversation = false,
            )
            helper.postScheduledSmsOutcomeAlert(
                scheduleUuid = UUID.randomUUID().toString(),
                succeeded = true,
                summaryText = "Delivered to outbox",
                isVaultedConversation = false,
            )

            val all = shadowOf(context.getSystemService(NotificationManager::class.java)!!).allNotifications
            val failedSchedNotif =
                all.first { it.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() == "Scheduled message needs attention" }
            assertEquals(
                NotificationActionContract.DESTINATION_SCHEDULER,
                shadowOf(failedSchedNotif.contentIntent)
                    .savedIntent
                    .getStringExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
            )
            val retryAction = failedSchedNotif.actions.firstOrNull { it.title?.toString() == "Retry" }
            assertNotNull(retryAction)
            assertEquals(
                NotificationActionContract.ACTION_RETRY_SCHEDULED_SMS,
                shadowOf(retryAction!!.actionIntent).savedIntent.action,
            )
            assertEquals(
                failedScheduleUuid,
                shadowOf(retryAction.actionIntent).savedIntent.getStringExtra(NotificationActionContract.EXTRA_SCHEDULE_UUID),
            )

            val okSchedNotif =
                all.first { it.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() == "Scheduled message sent" }
            assertNull(okSchedNotif.actions?.firstOrNull { it.title?.toString() == "Retry" })
        }
}
