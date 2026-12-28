package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.PromoOptOutStore
import com.mysmsapp.privatesms.core.model.PromoOptOutMode
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PromoOptOutNotificationMutingTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var privacyFilter: MessageNotificationPrivacyFilter
    private lateinit var promoOptOutStore: PromoOptOutStore
    private lateinit var routingStores: NotificationRoutingStores

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        registerLauncherActivity(context)
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        privacyFilter = MessageNotificationPrivacyFilter(db.vaultTrashDao())
        promoOptOutStore = PromoOptOutStore(db.appMetadataDao())
        routingStores = NotificationRoutingStores(appMetadataDao = db.appMetadataDao())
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
            android.content.ComponentName(context.packageName, activityInfo.name),
            launcherFilter,
        )
    }

    @Test
    @Suppress("LongMethod")
    fun `opted-out sender mutes future promotional notifications while preserving transactional alerts and undo restores promos`() {
        val manager = context.getSystemService(NotificationManager::class.java)!!
        val shadowManager = shadowOf(manager)
        val dispatcher =
            AndroidSmsNotificationDispatcher(
                context = context,
                privacyFilter = privacyFilter,
                routingStores = routingStores,
            )

        runBlocking {
            promoOptOutStore.recordOptOut(
                senderAddress = "VM-SWIGGY-P",
                mode = PromoOptOutMode.LOCAL_PROMO_MUTE,
                nowMillis = 1_766_000_000_000L,
            )
        }

        // 1. Future promotional SMS from opted-out sender is locally muted (no notification posted)
        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/501"),
            sender = "VM-SWIGGY-P",
            body = "Flat 40% OFF on Swiggy tonight! Use code SAVE40.",
            subId = 1,
            threadId = 50L,
            senderDisplayName = "Swiggy",
            category = SmsCategory.PROMOTIONS,
        )
        assertTrue(
            "Expected promotional notification from opted-out sender to be muted",
            shadowManager.allNotifications.isEmpty(),
        )

        // 2. Transactional / OTP alert from the same sender is NOT blocked
        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/502"),
            sender = "VM-SWIGGY-P",
            body = "Your Swiggy order #849201 is out for delivery. OTP is 4920.",
            subId = 1,
            threadId = 50L,
            senderDisplayName = "Swiggy",
            category = SmsCategory.TRANSACTIONS,
        )
        val postedNonSummary =
            shadowManager.allNotifications.filter { (it.flags and Notification.FLAG_GROUP_SUMMARY) == 0 }
        assertEquals(1, postedNonSummary.size)
        assertEquals("messages_otp", postedNonSummary.first().channelId)

        // 3. Undo opt-out restores promotional notifications
        manager.cancelAll()
        runBlocking {
            promoOptOutStore.clearOptOut("VM-SWIGGY-P")
        }
        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/503"),
            sender = "VM-SWIGGY-P",
            body = "Weekend sale: Flat 25% OFF on Swiggy orders.",
            subId = 1,
            threadId = 50L,
            senderDisplayName = "Swiggy",
            category = SmsCategory.PROMOTIONS,
        )
        val restoredPromoNotifications =
            shadowManager.allNotifications.filter { (it.flags and Notification.FLAG_GROUP_SUMMARY) == 0 }
        assertEquals(1, restoredPromoNotifications.size)
        assertEquals(NotificationChannelRouter.CHANNEL_PROMOTIONS, restoredPromoNotifications.first().channelId)
    }

    @Test
    fun `opted-out TRAI sender mutes rotated promotional prefix while allowing transactional and service alerts`() {
        val manager = context.getSystemService(NotificationManager::class.java)!!
        val shadowManager = shadowOf(manager)
        val dispatcher =
            AndroidSmsNotificationDispatcher(
                context = context,
                privacyFilter = privacyFilter,
                routingStores = routingStores,
            )

        runBlocking {
            promoOptOutStore.recordOptOut(
                senderAddress = "VM-SWIGGY-P",
                mode = PromoOptOutMode.LOCAL_PROMO_MUTE,
                nowMillis = 1_766_000_000_000L,
            )
        }

        // Rotated operator prefix AD-SWIGGY-P promo is suppressed
        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/601"),
            sender = "AD-SWIGGY-P",
            body = "Flat 50% OFF on Swiggy tonight!",
            subId = 1,
            threadId = 60L,
            senderDisplayName = "Swiggy",
            category = SmsCategory.PROMOTIONS,
        )
        assertTrue(
            "Expected rotated promotional notification from AD-SWIGGY-P to be muted",
            shadowManager.allNotifications.isEmpty(),
        )

        // Transactional alert from AD-SWIGGY-T is NOT suppressed
        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/602"),
            sender = "AD-SWIGGY-T",
            body = "Your Swiggy OTP is 492011.",
            subId = 1,
            threadId = 61L,
            senderDisplayName = "Swiggy",
            category = SmsCategory.TRANSACTIONS,
        )
        // Service update from AD-SWIGGY-S is NOT suppressed
        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/603"),
            sender = "AD-SWIGGY-S",
            body = "Your Swiggy delivery partner has arrived.",
            subId = 1,
            threadId = 62L,
            senderDisplayName = "Swiggy",
            category = SmsCategory.GENERAL,
        )
        val postedNonSummary =
            shadowManager.allNotifications.filter { (it.flags and Notification.FLAG_GROUP_SUMMARY) == 0 }
        assertEquals(2, postedNonSummary.size)
    }
}
