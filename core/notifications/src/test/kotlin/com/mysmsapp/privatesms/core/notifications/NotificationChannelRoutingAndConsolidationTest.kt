package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.runBlocking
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class NotificationChannelRoutingAndConsolidationTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var privacyFilter: MessageNotificationPrivacyFilter

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        privacyFilter =
            MessageNotificationPrivacyFilter(
                dao = db.vaultTrashDao(),
                threadTriageStateDao = db.threadTriageStateDao(),
                blockRuleDao = db.blockRuleDao(),
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `selectIncomingChannelId respects explicit category and gives OTP highest priority`() {
        // OTP always takes highest priority regardless of explicit category
        assertEquals(
            NotificationChannelRouter.CHANNEL_OTP,
            NotificationChannelRouter.selectIncomingChannelId("VM-SHOP-P", "Your OTP is 482910 to sign in.", SmsCategory.PROMOTIONS),
        )
        assertEquals(
            NotificationChannelRouter.CHANNEL_OTP,
            NotificationChannelRouter.selectIncomingChannelId("+919876543210", "Verification code 991122", SmsCategory.PERSONAL),
        )

        // Explicit category overrides TRAI sender suffix heuristics
        assertEquals(
            NotificationChannelRouter.CHANNEL_PROMOTIONS,
            NotificationChannelRouter.selectIncomingChannelId("AD-HDFCBK-T", "Festive loan offer", SmsCategory.PROMOTIONS),
        )
        assertEquals(
            NotificationChannelRouter.CHANNEL_PROMOTIONS,
            NotificationChannelRouter.selectIncomingChannelId("+919876543210", "Win a free prize now", SmsCategory.SPAM),
        )
        assertEquals(
            NotificationChannelRouter.CHANNEL_TRANSACTIONS,
            NotificationChannelRouter.selectIncomingChannelId("+919876543210", "Rs 500 debited", SmsCategory.TRANSACTIONS),
        )
        assertEquals(
            NotificationChannelRouter.CHANNEL_PERSONAL,
            NotificationChannelRouter.selectIncomingChannelId("VM-SHOP-P", "Classified personal", SmsCategory.PERSONAL),
        )
        assertEquals(
            NotificationChannelRouter.CHANNEL_PERSONAL,
            NotificationChannelRouter.selectIncomingChannelId("VM-SHOP-P", "Moved to custom folder", SmsCategory.CUSTOM_FOLDER),
        )
        assertEquals(
            NotificationChannelRouter.CHANNEL_PERSONAL,
            NotificationChannelRouter.selectIncomingChannelId("VM-SHOP-P", "General message", SmsCategory.GENERAL),
        )
    }

    @Test
    fun `selectIncomingChannelId falls back to TRAI suffix heuristics when category is null`() {
        assertEquals(
            NotificationChannelRouter.CHANNEL_PROMOTIONS,
            NotificationChannelRouter.selectIncomingChannelId("VM-SHOP-P", "Mega sale", category = null),
        )
        assertEquals(
            NotificationChannelRouter.CHANNEL_PROMOTIONS,
            NotificationChannelRouter.selectIncomingChannelId("1409876543", "Telemarketing", category = null),
        )
        assertEquals(
            NotificationChannelRouter.CHANNEL_TRANSACTIONS,
            NotificationChannelRouter.selectIncomingChannelId("AD-HDFCBK-T", "Account update", category = null),
        )
        assertEquals(
            NotificationChannelRouter.CHANNEL_TRANSACTIONS,
            NotificationChannelRouter.selectIncomingChannelId("AD-AIRTEL-S", "Service alert", category = null),
        )
        assertEquals(
            NotificationChannelRouter.CHANNEL_TRANSACTIONS,
            NotificationChannelRouter.selectIncomingChannelId("AD-GOVIND-G", "Gov alert", category = null),
        )
        assertEquals(
            NotificationChannelRouter.CHANNEL_PERSONAL,
            NotificationChannelRouter.selectIncomingChannelId("+919876543210", "Hey there", category = null),
        )
    }

    @Test
    fun `dispatcher and schedule helper register identical channel names in either call order`() {
        val manager = context.getSystemService(NotificationManager::class.java)!!
        val dispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter)
        val helper = ScheduleNotificationHelper(context)
        val expectedNames = NotificationChannelsContract.allChannels.associate { it.channelId to it.displayName }

        // Order 1: dispatcher first, then schedule helper
        dispatcher.ensureChannelsRegistered()
        val afterDispatcher = manager.notificationChannels.associate { it.id to it.name.toString() }
        helper.ensureChannelsRegistered()
        val afterHelperSecond = manager.notificationChannels.associate { it.id to it.name.toString() }

        assertEquals(expectedNames, afterDispatcher)
        assertEquals(expectedNames, afterHelperSecond)

        // Clear channels and test Order 2: schedule helper first, then dispatcher
        NotificationChannelsContract.allChannels.forEach { manager.deleteNotificationChannel(it.channelId) }
        NotificationChannelSupport.resetRegistrationCacheForTesting()
        assertTrue(manager.notificationChannels.isEmpty())

        helper.ensureChannelsRegistered()
        val afterHelperFirst = manager.notificationChannels.associate { it.id to it.name.toString() }
        dispatcher.ensureChannelsRegistered()
        val afterDispatcherSecond = manager.notificationChannels.associate { it.id to it.name.toString() }

        assertEquals(expectedNames, afterHelperFirst)
        assertEquals(expectedNames, afterDispatcherSecond)
    }

    @Test
    fun `notifyIncomingSms and notifyIncomingMms route by category and suppress muted threads`() =
        runBlocking {
            val manager = context.getSystemService(NotificationManager::class.java)!!
            val dispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter)

            db.threadTriageStateDao().upsert(
                ThreadTriageStateEntity(
                    threadKey = "thread:505",
                    isMuted = true,
                ),
            )

            // Muted thread is suppressed even with explicit category
            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/505"),
                sender = "+919876543210",
                body = "Muted promo",
                subId = 1,
                threadId = 505L,
                senderDisplayName = "Muted Brand",
                category = SmsCategory.PROMOTIONS,
            )
            assertEquals(0, manager.activeNotifications.size)

            // Explicit TRANSACTIONS category routes numeric sender to messages_transactions
            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/506"),
                sender = "+919800001111",
                body = "Payment received",
                subId = 1,
                threadId = 506L,
                senderDisplayName = "Bank Alert",
                category = SmsCategory.TRANSACTIONS,
            )
            val smsId = dispatcher.threadNotificationId(506L, "+919800001111")
            val smsNotif = manager.activeNotifications.first { it.id == smsId }.notification
            assertEquals(NotificationChannelRouter.CHANNEL_TRANSACTIONS, smsNotif.channelId)

            // Explicit PROMOTIONS category routes MMS to messages_promotions
            dispatcher.notifyIncomingMms(
                mmsUri = Uri.parse("content://mms/inbox/507"),
                sender = "+919800002222",
                subject = "Weekend catalog",
                retryableDownloadPending = false,
                subId = 1,
                threadId = 507L,
                senderDisplayName = "Store",
                category = SmsCategory.PROMOTIONS,
            )
            val mmsId = dispatcher.threadNotificationId(507L, "+919800002222")
            val mmsNotif = manager.activeNotifications.first { it.id == mmsId }.notification
            assertEquals(NotificationChannelRouter.CHANNEL_PROMOTIONS, mmsNotif.channelId)
        }

    @Test
    fun `promotions channel is low importance without forcing per-notification silent override while inline reply stays silent`() {
        val manager = context.getSystemService(NotificationManager::class.java)!!
        val dispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter)

        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/601"),
            sender = "+919800003333",
            body = "50% off weekend sale",
            subId = 1,
            threadId = 601L,
            senderDisplayName = "Shop",
            category = SmsCategory.PROMOTIONS,
        )

        val promoChannel = manager.getNotificationChannel(NotificationChannelRouter.CHANNEL_PROMOTIONS)
        assertNotNull(promoChannel)
        assertEquals(NotificationManager.IMPORTANCE_LOW, promoChannel.importance)
        assertNull(promoChannel.sound)
        assertFalse(promoChannel.shouldVibrate())

        val promoId = dispatcher.threadNotificationId(601L, "+919800003333")
        val promoNotif = manager.activeNotifications.first { it.id == promoId }.notification
        assertEquals(NotificationChannelRouter.CHANNEL_PROMOTIONS, promoNotif.channelId)
        // Not forced silent on the notification itself (retains GROUP_ALERT_CHILDREN so channel controls sound/vibration)
        assertEquals(Notification.GROUP_ALERT_CHILDREN, promoNotif.groupAlertBehavior)

        // Inline reply update keeps silentOverride = true (AndroidX flips child groupAlertBehavior to GROUP_ALERT_SUMMARY)
        dispatcher.appendInlineReply(
            notificationId = promoId,
            sender = "+919800003333",
            replyText = "STOP",
            threadId = 601L,
            subId = 1,
            senderDisplayName = "Shop",
        )
        val replyUpdatedNotif = manager.activeNotifications.first { it.id == promoId }.notification
        assertEquals(Notification.GROUP_ALERT_SUMMARY, replyUpdatedNotif.groupAlertBehavior)
    }
}
