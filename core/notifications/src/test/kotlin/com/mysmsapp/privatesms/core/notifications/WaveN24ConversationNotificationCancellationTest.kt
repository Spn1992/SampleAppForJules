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
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import org.junit.After
import org.junit.Assert.assertEquals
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
class WaveN24ConversationNotificationCancellationTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var dispatcher: AndroidSmsNotificationDispatcher

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        registerLauncherActivity(context)
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        dispatcher = AndroidSmsNotificationDispatcher(context, MessageNotificationPrivacyFilter(db.vaultTrashDao()))
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun registerLauncherActivity(context: Context) {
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
    fun `cancelConversationNotification by threadId cancels notification clears history and removes orphaned summary`() {
        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/10"),
            sender = "+91 98765 43210",
            body = "Secret vault conversation message 1",
            subId = 1,
            threadId = 42L,
        )
        val manager = context.getSystemService(NotificationManager::class.java)!!
        val shadowManager = shadowOf(manager)
        assertEquals(2, shadowManager.allNotifications.size)

        dispatcher.cancelConversationNotification(threadId = 42L)

        assertTrue(
            "Canceling the only active conversation must remove both child and group summary notifications",
            shadowManager.allNotifications.isEmpty(),
        )

        // Posting again for the same thread must start fresh without retaining pre-cancel messages.
        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/11"),
            sender = "+91 98765 43210",
            body = "Fresh message after cancel",
            subId = 1,
            threadId = 42L,
        )
        val repostedChild =
            shadowManager.allNotifications.first { (it.flags and Notification.FLAG_GROUP_SUMMARY) == 0 }
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(repostedChild)
        assertNotNull(style)
        assertEquals(1, style!!.messages.size)
        assertEquals(
            "Fresh message after cancel",
            style.messages
                .single()
                .text
                .toString(),
        )
    }

    @Test
    fun `cancelConversationNotification by normalized sender cancels matching thread and keeps sibling and summary`() {
        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/20"),
            sender = "+1 (555) 234-5678",
            body = "Private thread message",
            subId = 1,
            threadId = 501L,
        )
        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/21"),
            sender = "+1 (555) 999-0000",
            body = "Public thread message",
            subId = 1,
            threadId = 502L,
        )
        val manager = context.getSystemService(NotificationManager::class.java)!!
        val shadowManager = shadowOf(manager)
        assertEquals(3, shadowManager.allNotifications.size)

        // Cancel using differently formatted sender address without threadId.
        dispatcher.cancelConversationNotification(threadId = null, sender = "+15552345678")

        val remaining = shadowManager.allNotifications
        assertEquals(2, remaining.size)
        val remainingChildren = remaining.filter { (it.flags and Notification.FLAG_GROUP_SUMMARY) == 0 }
        assertEquals(1, remainingChildren.size)
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(remainingChildren.single())
        assertEquals(
            "Public thread message",
            style!!
                .messages
                .single()
                .text
                .toString(),
        )
        assertTrue(
            "Group summary should remain while another conversation notification is still active",
            remaining.any { (it.flags and Notification.FLAG_GROUP_SUMMARY) != 0 },
        )
    }
}
