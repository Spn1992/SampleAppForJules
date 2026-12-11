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
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.DirectBootItemType
import com.mysmsapp.privatesms.core.model.DirectBootTriggerEntry
import com.mysmsapp.privatesms.core.model.ReminderType
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ScheduleNotificationHelperRobolectricTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val app = context as Application
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

        val pm = shadowOf(context.packageManager)
        val activityInfo = ActivityInfo().apply {
            packageName = context.packageName
            name = "${context.packageName}.MainActivity"
            exported = true
        }
        pm.addOrUpdateActivity(activityInfo)
        val launcherFilter = IntentFilter(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        pm.addIntentFilterForActivity(
            ComponentName(context.packageName, activityInfo.name),
            launcherFilter,
        )
    }

    @Test
    fun `postHydratedReminderAlert attaches REMINDERS deep link, Snooze and Mark done actions, and redacted publicVersion`() {
        val helper = ScheduleNotificationHelper(context)
        val scheduleId = UUID.randomUUID().toString()

        assertTrue(
            helper.postHydratedReminderAlert(
                scheduleId = scheduleId,
                reminderType = ReminderType.BILL,
                title = "HDFC Credit Card Bill Due",
                subtitle = "₹12,450 due tomorrow",
            ),
        )

        val manager = context.getSystemService(NotificationManager::class.java)!!
        val posted = shadowOf(manager).allNotifications.single()

        assertEquals(ScheduleNotificationHelper.CHANNEL_BILLS, posted.channelId)
        assertEquals(Notification.VISIBILITY_PRIVATE, posted.visibility)
        assertNotNull(posted.publicVersion)
        val publicText = posted.publicVersion.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertFalse(publicText.contains("12,450"))
        assertFalse(publicText.contains("HDFC"))

        // Content intent targets REMINDERS route
        assertNotNull(posted.contentIntent)
        val contentPi = shadowOf(posted.contentIntent)
        assertTrue((contentPi.flags and PendingIntent.FLAG_IMMUTABLE) != 0)
        assertEquals(
            NotificationActionContract.ROUTE_REMINDERS,
            contentPi.savedIntent.getStringExtra(NotificationActionContract.EXTRA_DEEP_LINK_ROUTE),
        )

        // Snooze and Mark done actions
        val actions = posted.actions?.toList().orEmpty()
        val snoozeAction = actions.firstOrNull { it.title == "Snooze" }
        val markDoneAction = actions.firstOrNull { it.title == "Mark done" }
        assertNotNull("Expected Snooze action on hydrated reminder alert", snoozeAction)
        assertNotNull("Expected Mark done action on hydrated reminder alert", markDoneAction)

        val snoozePi = shadowOf(snoozeAction!!.actionIntent)
        assertTrue((snoozePi.flags and PendingIntent.FLAG_IMMUTABLE) != 0)
        assertEquals(NotificationActionContract.ACTION_REMINDER_SNOOZE, snoozePi.savedIntent.action)
        assertEquals(scheduleId, snoozePi.savedIntent.getStringExtra(NotificationActionContract.EXTRA_REMINDER_SCHEDULE_ID))
        assertEquals(NotificationActionContract.ACTION_RECEIVER_CLASS_NAME, snoozePi.savedIntent.component?.className)

        val markDonePi = shadowOf(markDoneAction!!.actionIntent)
        assertTrue((markDonePi.flags and PendingIntent.FLAG_IMMUTABLE) != 0)
        assertEquals(NotificationActionContract.ACTION_REMINDER_MARK_DONE, markDonePi.savedIntent.action)
        assertEquals(scheduleId, markDonePi.savedIntent.getStringExtra(NotificationActionContract.EXTRA_REMINDER_SCHEDULE_ID))
        assertEquals(NotificationActionContract.ACTION_RECEIVER_CLASS_NAME, markDonePi.savedIntent.component?.className)
    }

    @Test
    fun `postScheduledSmsOutcomeAlert and postPreUnlockRedactedAlert attach SCHEDULER and REMINDERS content intents`() {
        val helper = ScheduleNotificationHelper(context)
        val smsScheduleId = UUID.randomUUID().toString()
        val reminderScheduleId = UUID.randomUUID().toString()

        assertTrue(
            helper.postScheduledSmsOutcomeAlert(
                scheduleUuid = smsScheduleId,
                succeeded = true,
                summaryText = "Sent scheduled message to Priya",
            ),
        )
        assertTrue(
            helper.postPreUnlockRedactedAlert(
                DirectBootTriggerEntry(
                    scheduleUuid = reminderScheduleId,
                    triggerEpochMillis = System.currentTimeMillis(),
                    itemType = DirectBootItemType.TRAVEL_REMINDER,
                ),
            ),
        )

        val manager = context.getSystemService(NotificationManager::class.java)!!
        val all = shadowOf(manager).allNotifications
        assertEquals(2, all.size)

        val smsNotif = all.first { it.channelId == ScheduleNotificationHelper.CHANNEL_SCHEDULED_MESSAGES }
        assertEquals(
            NotificationActionContract.ROUTE_SCHEDULER,
            shadowOf(smsNotif.contentIntent).savedIntent.getStringExtra(NotificationActionContract.EXTRA_DEEP_LINK_ROUTE),
        )

        val preUnlockNotif = all.first { it.channelId == ScheduleNotificationHelper.CHANNEL_REMINDERS }
        assertEquals(
            NotificationActionContract.ROUTE_REMINDERS,
            shadowOf(preUnlockNotif.contentIntent).savedIntent.getStringExtra(NotificationActionContract.EXTRA_DEEP_LINK_ROUTE),
        )
    }
}
