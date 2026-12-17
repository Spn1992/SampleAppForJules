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
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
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
class SmartReplyNotificationRobolectricTest {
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
        privacyFilter = MessageNotificationPrivacyFilter(db.vaultTrashDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun notificationForThread(
        dispatcher: AndroidSmsNotificationDispatcher,
        threadId: Long,
        sender: String,
    ): Notification {
        val manager = context.getSystemService(NotificationManager::class.java)!!
        val notificationId = dispatcher.threadNotificationId(threadId, sender)
        return manager.activeNotifications.first { it.id == notificationId }.notification
    }

    @Test
    fun `personal SMS notification enables generated replies and attaches up to 3 contextual RemoteInput choices`() {
        val dispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter)
        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/10"),
            sender = "+919876543210",
            body = "Where are you right now?",
            subId = 1,
            threadId = 41L,
            senderDisplayName = "Aarav",
            category = SmsCategory.PERSONAL,
        )

        val notification = notificationForThread(dispatcher, 41L, "+919876543210")
        assertEquals(NotificationChannelRouter.CHANNEL_PERSONAL, notification.channelId)
        assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
        assertNotNull(notification.publicVersion)
        assertNull("Lock-screen publicVersion must never expose actions", notification.publicVersion.actions)

        val replyAction = notification.actions.firstOrNull { it.title == "Reply" }
        assertNotNull("Expected Reply action on personal notification", replyAction)
        assertTrue("Expected allowGeneratedReplies=true on personal SMS", replyAction!!.allowGeneratedReplies)

        val choices =
            replyAction.remoteInputs
                .single()
                .choices
                ?.map { it.toString() }
                .orEmpty()
        assertEquals(3, choices.size)
        assertEquals("On my way!", choices.first())
    }

    @Test
    fun `disabling smartRepliesEnabled suppresses generated replies and RemoteInput choices`() {
        val dispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter, smartRepliesEnabled = false)
        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/11"),
            sender = "+919876543210",
            body = "Where are you right now?",
            subId = 1,
            threadId = 42L,
            senderDisplayName = "Aarav",
            category = SmsCategory.PERSONAL,
        )

        val replyAction = notificationForThread(dispatcher, 42L, "+919876543210").actions.first { it.title == "Reply" }
        assertFalse("Expected allowGeneratedReplies=false when disabled", replyAction.allowGeneratedReplies)
        val choices = replyAction.remoteInputs.single().choices
        assertTrue("Expected no smart-reply choices when disabled", choices == null || choices.isEmpty())
    }

    @Test
    fun `suppresses reply action and smart replies for OTP and scam-flagged notifications`() {
        val dispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter)

        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/12"),
            sender = "VM-HDFCBK-T",
            body = "849201 is your OTP for login. Do not share.",
            threadId = 43L,
        )
        val otpNotif = notificationForThread(dispatcher, 43L, "VM-HDFCBK-T")
        assertEquals(NotificationChannelRouter.CHANNEL_OTP, otpNotif.channelId)
        assertNull("OTP notification must not have Reply action", otpNotif.actions?.firstOrNull { it.title == "Reply" })

        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/13"),
            sender = "+919811112222",
            body = "Where are you? Update KYC immediately!",
            threadId = 44L,
            senderDisplayName = null,
            category = SmsCategory.PERSONAL,
            smartRepliesEnabled = true,
            isScamFlagged = true,
        )
        val scamNotif = notificationForThread(dispatcher, 44L, "+919811112222")
        assertNull("Scam-flagged notification must not expose Reply action", scamNotif.actions?.firstOrNull { it.title == "Reply" })
    }

    @Test
    fun `suppresses notifications for vaulted threads and omits actions under Whole-App Lock`() {
        val dispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter)

        runBlocking {
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 45L,
                    normalizedAddressKey = "+919800009999",
                    lockedAtMillis = 1_000L,
                ),
            )
        }
        val manager = context.getSystemService(NotificationManager::class.java)!!
        val beforeVaultCount = shadowOf(manager).allNotifications.size
        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/14"),
            sender = "+919800009999",
            body = "Where are you?",
            threadId = 45L,
            senderDisplayName = "Secret",
            category = SmsCategory.PERSONAL,
        )
        assertEquals(beforeVaultCount, shadowOf(manager).allNotifications.size)

        val lockedAuth =
            VaultAuthSessionManager().apply {
                setAppLockEnabled(true)
                lockSession()
            }
        val lockedDispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter, lockedAuth)
        lockedDispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/15"),
            sender = "+919876543210",
            body = "Where are you?",
            threadId = 46L,
            senderDisplayName = "Aarav",
            category = SmsCategory.PERSONAL,
        )
        val lockedNotif = notificationForThread(lockedDispatcher, 46L, "+919876543210")
        assertTrue("Locked notification must not expose any actions", lockedNotif.actions.isNullOrEmpty())
    }

    @Test
    fun `transactional channel notifications do not enable generated replies or attach smart-reply choices`() {
        val dispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter)
        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/16"),
            sender = "AX-HDFCBK-S",
            body = "Thank you for banking with HDFC Bank.",
            threadId = 47L,
            senderDisplayName = "HDFC Bank",
            category = SmsCategory.TRANSACTIONS,
        )

        val notif = notificationForThread(dispatcher, 47L, "AX-HDFCBK-S")
        assertEquals(NotificationChannelRouter.CHANNEL_TRANSACTIONS, notif.channelId)
        val replyAction = notif.actions.first { it.title == "Reply" }
        assertFalse(replyAction.allowGeneratedReplies)
        val choices = replyAction.remoteInputs.single().choices
        assertTrue(choices == null || choices.isEmpty())
    }
}
