package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.After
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
class WaveN654PendingIntentCompatTest {
    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var privacyFilter: MessageNotificationPrivacyFilter
    private lateinit var notificationManager: NotificationManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        privacyFilter = MessageNotificationPrivacyFilter(database.vaultTrashDao())
        notificationManager = context.getSystemService(NotificationManager::class.java)!!
        ConversationBubbleSupport.clearConversationShortcuts(context)
    }

    @After
    fun tearDown() {
        PerThreadNotificationChannelManager.deleteAllPerThreadChannels(context)
        ConversationBubbleSupport.clearConversationShortcuts(context)
        database.close()
    }

    @Test
    fun `buildBubbleMetadata creates mutable update-current activity PendingIntent via PendingIntentCompat`() {
        val metadata =
            ConversationBubbleSupport.buildBubbleMetadata(
                context = context,
                notificationId = 4242,
                sender = "+919820111222",
                threadId = 42L,
            )

        val bubblePendingIntent = metadata.intent
        assertNotNull("BubbleMetadata must provide a non-null PendingIntent", bubblePendingIntent)
        val shadowPi = shadowOf(bubblePendingIntent)
        assertTrue("Bubble PendingIntent must target an Activity", shadowPi.isActivity)
        assertTrue(
            "Bubble PendingIntent must include FLAG_UPDATE_CURRENT",
            (shadowPi.flags and PendingIntent.FLAG_UPDATE_CURRENT) != 0,
        )
        assertTrue(
            "Bubble PendingIntent must include FLAG_MUTABLE on Android 12+",
            (shadowPi.flags and PendingIntent.FLAG_MUTABLE) != 0,
        )
        assertFalse(
            "Bubble PendingIntent must not be FLAG_IMMUTABLE",
            (shadowPi.flags and PendingIntent.FLAG_IMMUTABLE) != 0,
        )
        assertEquals(
            NotificationActionContract.BUBBLE_ACTIVITY_CLASS_NAME,
            shadowPi.savedIntent.component?.className,
        )
        assertEquals("+919820111222", shadowPi.savedIntent.getStringExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER))
        assertEquals(42L, shadowPi.savedIntent.getLongExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, -1L))
    }

    @Test
    fun `inline SMS reply action creates mutable update-current broadcast PendingIntent via PendingIntentCompat`() =
        runTest {
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                    previewPreferencesStore =
                        object : NotificationPreviewPreferencesStore {
                            override fun observeMode(): Flow<NotificationPreviewPrivacyMode> =
                                flowOf(NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS)

                            override suspend fun getMode(): NotificationPreviewPrivacyMode =
                                NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS

                            override suspend fun setMode(mode: NotificationPreviewPrivacyMode) = Unit
                        },
                )
            try {
                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = Uri.parse("content://sms/inbox/654"),
                    sender = "+919820333444",
                    body = "Can you confirm the meeting time?",
                    subId = 2,
                    threadId = 654L,
                    senderDisplayName = "Ananya",
                    category = SmsCategory.PERSONAL,
                )

                val notificationId = dispatcher.threadNotificationId(threadId = 654L, sender = "+919820333444")
                val posted = shadowOf(notificationManager).getNotification(notificationId)
                assertNotNull(posted)

                val replyAction = posted!!.actions.firstOrNull { it.title == "Reply" }
                assertNotNull("Expected Reply action on personal notification", replyAction)
                val shadowReplyPi = shadowOf(replyAction!!.actionIntent)
                assertTrue("Reply PendingIntent must target a BroadcastReceiver", shadowReplyPi.isBroadcast)
                assertTrue(
                    "Reply PendingIntent must include FLAG_UPDATE_CURRENT",
                    (shadowReplyPi.flags and PendingIntent.FLAG_UPDATE_CURRENT) != 0,
                )
                assertTrue(
                    "Reply PendingIntent must include FLAG_MUTABLE on Android 12+",
                    (shadowReplyPi.flags and PendingIntent.FLAG_MUTABLE) != 0,
                )
                assertFalse(
                    "Reply PendingIntent must not be FLAG_IMMUTABLE",
                    (shadowReplyPi.flags and PendingIntent.FLAG_IMMUTABLE) != 0,
                )
                assertEquals(NotificationActionContract.ACTION_REPLY, shadowReplyPi.savedIntent.action)
                assertEquals(
                    NotificationActionContract.ACTION_RECEIVER_CLASS_NAME,
                    shadowReplyPi.savedIntent.component?.className,
                )
                assertEquals("+919820333444", shadowReplyPi.savedIntent.getStringExtra(NotificationActionContract.EXTRA_SENDER))
                assertEquals(654L, shadowReplyPi.savedIntent.getLongExtra(NotificationActionContract.EXTRA_THREAD_ID, -1L))
                assertEquals(2, shadowReplyPi.savedIntent.getIntExtra(NotificationActionContract.EXTRA_SUB_ID, -1))
                assertEquals(
                    notificationId,
                    shadowReplyPi.savedIntent.getIntExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, -1),
                )
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }
}
