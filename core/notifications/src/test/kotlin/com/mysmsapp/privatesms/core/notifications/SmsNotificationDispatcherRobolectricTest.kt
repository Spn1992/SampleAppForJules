package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class SmsNotificationDispatcherRobolectricTest {

    private fun registerLauncherActivity(context: Context) {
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
            android.content.ComponentName(context.packageName, activityInfo.name),
            launcherFilter,
        )
    }

    @Test
    fun `posts OTP, personal, promotional, and failed notifications on contract channels with redacted lock-screen previews`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context as Application
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        registerLauncherActivity(context)

        val dispatcher = AndroidSmsNotificationDispatcher(context)
        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/101"),
            sender = "AD-AIRTEL-S",
            body = "Your OTP is 849201 for Airtel account login.",
            subId = 1,
            threadId = 77L,
        )

        val manager = context.getSystemService(NotificationManager::class.java)!!
        assertEquals(9, manager.notificationChannels.size)

        val shadowManager = shadowOf(manager)
        val posted = shadowManager.allNotifications
        assertEquals(2, posted.size)

        val summary = posted.first { (it.flags and Notification.FLAG_GROUP_SUMMARY) != 0 }
        assertEquals(NotificationActionContract.GROUP_KEY_INCOMING_MESSAGES, summary.group)
        assertEquals(Notification.VISIBILITY_PRIVATE, summary.visibility)
        assertNotNull(summary.publicVersion)

        val otpNotification = posted.first { (it.flags and Notification.FLAG_GROUP_SUMMARY) == 0 }
        assertEquals("messages_otp", otpNotification.channelId)
        assertEquals(NotificationActionContract.GROUP_KEY_INCOMING_MESSAGES, otpNotification.group)
        assertEquals(Notification.VISIBILITY_PRIVATE, otpNotification.visibility)
        assertNotNull("Expected redacted publicVersion for lock screen", otpNotification.publicVersion)

        val publicExtras = otpNotification.publicVersion.extras
        val publicTitle = publicExtras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val publicText = publicExtras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertFalse("Public lock-screen preview must not leak sender header", publicTitle.contains("AIRTEL"))
        assertFalse("Public lock-screen preview must not leak OTP code", publicText.contains("849201"))
        assertEquals("New message", publicText)

        // Verify MessagingStyle is attached
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(otpNotification)
        assertNotNull("Expected MessagingStyle on incoming OTP SMS", style)
        assertEquals(1, style!!.messages.size)
        assertEquals("Your OTP is 849201 for Airtel account login.", style.messages.single().text.toString())

        // Verify Copy OTP and Mark as read actions (and NO Reply action for OTP)
        val actions = otpNotification.actions?.toList().orEmpty()
        val copyOtpAction = actions.firstOrNull { it.title == "Copy OTP" }
        val markReadAction = actions.firstOrNull { it.title == "Mark as read" }
        val replyAction = actions.firstOrNull { it.title == "Reply" }
        assertNotNull("Expected Copy OTP action on OTP notification", copyOtpAction)
        assertNotNull("Expected Mark as read action on OTP notification", markReadAction)
        assertNull("OTP notifications should not attach inline Reply action", replyAction)

        val shadowCopyPi = shadowOf(copyOtpAction!!.actionIntent)
        assertTrue(
            "Copy OTP PendingIntent must be FLAG_IMMUTABLE",
            (shadowCopyPi.flags and PendingIntent.FLAG_IMMUTABLE) != 0,
        )
        assertEquals(NotificationActionContract.ACTION_COPY_OTP, shadowCopyPi.savedIntent.action)
        assertEquals("849201", shadowCopyPi.savedIntent.getStringExtra(NotificationActionContract.EXTRA_OTP_CODE))
        assertEquals(77L, shadowCopyPi.savedIntent.getLongExtra(NotificationActionContract.EXTRA_THREAD_ID, -1L))
        assertEquals(
            NotificationActionContract.ACTION_RECEIVER_CLASS_NAME,
            shadowCopyPi.savedIntent.component?.className,
        )

        // Failed quick-reply alert uses failed_messages channel with redacted publicVersion
        dispatcher.notifyFailedMessage(
            messageUri = Uri.parse("content://sms/failed/202"),
            recipient = "+919876543210",
        )
        val failedNotif = shadowManager.allNotifications.first { it.channelId == "failed_messages" }
        assertEquals(Notification.VISIBILITY_PRIVATE, failedNotif.visibility)
        val failedPublicText = failedNotif.publicVersion.extras
            .getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertFalse(failedPublicText.contains("9876543210"))
        assertEquals("Message not sent", failedPublicText)

        // Verify promotions channel is silent by default
        val promoChannel = manager.getNotificationChannel("messages_promotions")
        assertNotNull(promoChannel)
        assertTrue(promoChannel.importance <= NotificationManager.IMPORTANCE_LOW)
    }

    @Test
    fun `notifyIncomingSms collapses same-thread messages into MessagingStyle with Reply, Mark as read, and per-thread deep links`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context as Application
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        registerLauncherActivity(context)

        val dispatcher = AndroidSmsNotificationDispatcher(context)
        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/1"),
            sender = "+919876543210",
            body = "Hey, are you free tonight?",
            subId = 2,
            threadId = 15L,
        )
        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/2"),
            sender = "+919876543210",
            body = "Dinner at 8pm?",
            subId = 2,
            threadId = 15L,
        )
        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/3"),
            sender = "+919800001111",
            body = "See you tomorrow!",
            subId = 1,
            threadId = 16L,
        )

        val manager = context.getSystemService(NotificationManager::class.java)!!
        val active = manager.activeNotifications
        // 1 group summary + 2 distinct thread notifications (thread 15 collapsed into 1)
        assertEquals(3, active.size)

        val thread15Id = dispatcher.threadNotificationId(15L, "+919876543210")
        val thread16Id = dispatcher.threadNotificationId(16L, "+919800001111")
        assertNotEquals(thread15Id, thread16Id)

        val notif15 = active.first { it.id == thread15Id }.notification
        val notif16 = active.first { it.id == thread16Id }.notification

        val style15 = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notif15)
        assertNotNull(style15)
        assertEquals(2, style15!!.messages.size)
        assertEquals("Hey, are you free tonight?", style15.messages[0].text.toString())
        assertEquals("Dinner at 8pm?", style15.messages[1].text.toString())

        // Verify Reply action uses RemoteInput + FLAG_MUTABLE + explicit component
        val replyAction = notif15.actions.first { it.title == "Reply" }
        assertNotNull(replyAction.remoteInputs)
        assertEquals(1, replyAction.remoteInputs.size)
        assertEquals(NotificationActionContract.KEY_TEXT_REPLY, replyAction.remoteInputs[0].resultKey)
        val shadowReplyPi = shadowOf(replyAction.actionIntent)
        assertTrue(
            "Reply PendingIntent must be FLAG_MUTABLE",
            (shadowReplyPi.flags and PendingIntent.FLAG_MUTABLE) != 0,
        )
        assertEquals(
            NotificationActionContract.ACTION_RECEIVER_CLASS_NAME,
            shadowReplyPi.savedIntent.component?.className,
        )
        assertEquals("+919876543210", shadowReplyPi.savedIntent.getStringExtra(NotificationActionContract.EXTRA_SENDER))
        assertEquals(15L, shadowReplyPi.savedIntent.getLongExtra(NotificationActionContract.EXTRA_THREAD_ID, -1L))
        assertEquals(2, shadowReplyPi.savedIntent.getIntExtra(NotificationActionContract.EXTRA_SUB_ID, -1))
        assertEquals(thread15Id, shadowReplyPi.savedIntent.getIntExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, -1))

        // Verify Mark as read action uses FLAG_IMMUTABLE
        val markReadAction = notif15.actions.first { it.title == "Mark as read" }
        val shadowMarkReadPi = shadowOf(markReadAction.actionIntent)
        assertTrue(
            "Mark as read PendingIntent must be FLAG_IMMUTABLE",
            (shadowMarkReadPi.flags and PendingIntent.FLAG_IMMUTABLE) != 0,
        )
        assertEquals(NotificationActionContract.ACTION_MARK_AS_READ, shadowMarkReadPi.savedIntent.action)

        // Verify per-thread conversation deep-link PendingIntents have distinct request codes, extras, and SINGLE_TOP flag
        val contentPi15 = shadowOf(notif15.contentIntent)
        val contentPi16 = shadowOf(notif16.contentIntent)
        assertNotEquals(contentPi15.requestCode, contentPi16.requestCode)
        val expectedLaunchFlags = Intent.FLAG_ACTIVITY_NEW_TASK or
            Intent.FLAG_ACTIVITY_CLEAR_TOP or
            Intent.FLAG_ACTIVITY_SINGLE_TOP
        assertEquals(
            "Launch intent must include NEW_TASK, CLEAR_TOP, and SINGLE_TOP for warm-start onNewIntent delivery",
            expectedLaunchFlags,
            contentPi15.savedIntent.flags and expectedLaunchFlags,
        )
        assertEquals(
            expectedLaunchFlags,
            contentPi16.savedIntent.flags and expectedLaunchFlags,
        )
        assertTrue(contentPi15.savedIntent.getBooleanExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, false))
        assertEquals(
            "+919876543210",
            contentPi15.savedIntent.getStringExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER),
        )
        assertEquals(
            15L,
            contentPi15.savedIntent.getLongExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, -1L),
        )
        assertEquals(
            "+919800001111",
            contentPi16.savedIntent.getStringExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER),
        )
        assertEquals(
            16L,
            contentPi16.savedIntent.getLongExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, -1L),
        )

        // Cancelling thread 15 leaves thread 16 + group summary; cancelling thread 16 cancels group summary too
        dispatcher.cancelThreadNotification(thread15Id)
        assertEquals(2, manager.activeNotifications.size)
        dispatcher.cancelThreadNotification(thread16Id)
        assertEquals(0, manager.activeNotifications.size)
    }

    @Test
    fun `notifyIncomingMms uses MessagingStyle, group summary, quick actions, and deep-link extras`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context as Application
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        registerLauncherActivity(context)

        val dispatcher = AndroidSmsNotificationDispatcher(context)
        dispatcher.notifyIncomingMms(
            mmsUri = Uri.parse("content://mms/inbox/55"),
            sender = "+919911223344",
            subject = "Vacation photos",
            retryableDownloadPending = false,
            subId = 1,
            threadId = 88L,
        )

        val manager = context.getSystemService(NotificationManager::class.java)!!
        val threadId = dispatcher.threadNotificationId(88L, "+919911223344")
        val mmsNotif = manager.activeNotifications.first { it.id == threadId }.notification

        assertEquals(NotificationActionContract.GROUP_KEY_INCOMING_MESSAGES, mmsNotif.group)
        assertEquals(Notification.VISIBILITY_PRIVATE, mmsNotif.visibility)
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(mmsNotif)
        assertNotNull("Expected MessagingStyle on incoming MMS", style)
        assertEquals("MMS · Vacation photos", style!!.messages.single().text.toString())

        val actionTitles = mmsNotif.actions.map { it.title.toString() }
        assertTrue("Expected Reply action on personal MMS", "Reply" in actionTitles)
        assertTrue("Expected Mark as read action on incoming MMS", "Mark as read" in actionTitles)

        val launchIntent = shadowOf(mmsNotif.contentIntent).savedIntent
        assertTrue(launchIntent.getBooleanExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, false))
        assertEquals("+919911223344", launchIntent.getStringExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER))
        assertEquals(88L, launchIntent.getLongExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, -1L))
    }

    @Test
    fun `vaulted and trashed threads suppress notifications and group summary completely`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context as Application
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

        val db = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.vaultTrashDao()
            dao.upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 42L,
                    normalizedAddressKey = "+919876543210",
                    lockedAtMillis = 1_730_000_000_000L,
                ),
            )
            dao.insertMessageMeta(
                MessageMetaEntity(
                    protocol = MessageProtocol.SMS,
                    providerMessageId = 505L,
                    threadId = 99L,
                    address = "+919876500000",
                    storageState = MessageStorageState.TRASH_OWNED,
                    timestampMillis = 1_730_000_000_000L,
                    isRead = false,
                    displayTitle = "+919876500000",
                    previewSummary = "Trashed message",
                    createdAtMillis = 1_730_000_000_000L,
                    updatedAtMillis = 1_730_000_000_000L,
                ),
            )

            val filter = MessageNotificationPrivacyFilter(dao)
            val dispatcher = AndroidSmsNotificationDispatcher(context, filter)

            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/404"),
                sender = "+919876543210",
                body = "Secret vaulted message",
                subId = 1,
                threadId = 42L,
            )
            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/505"),
                sender = "+919876500000",
                body = "Trashed message",
                subId = 1,
                threadId = 99L,
            )

            val manager = context.getSystemService(NotificationManager::class.java)!!
            assertEquals(
                "Vaulted and trashed threads must never emit notifications or group summaries",
                0,
                shadowOf(manager).allNotifications.size,
            )
        } finally {
            db.close()
        }
    }

    @Test
    fun `prunes stale threadStates against activeNotifications when notification is dismissed outside dispatcher`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context as Application
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        registerLauncherActivity(context)

        val dispatcher = AndroidSmsNotificationDispatcher(context)
        val manager = context.getSystemService(NotificationManager::class.java)!!

        // Post an initial OTP notification on thread 70
        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/701"),
            sender = "AD-BANK-S",
            body = "Your OTP is 111222 for login.",
            subId = 1,
            threadId = 70L,
        )
        val thread70Id = dispatcher.threadNotificationId(70L, "AD-BANK-S")

        // Simulate user swiping away or tapping (autoCancel) the notification directly in NotificationManager
        manager.cancel(thread70Id)

        // When a subsequent message arrives on the same thread, stale prior OTP must not resurface
        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/702"),
            sender = "AD-BANK-S",
            body = "Your OTP is 999888 for login.",
            subId = 1,
            threadId = 70L,
        )

        val refreshedNotif = manager.activeNotifications.first { it.id == thread70Id }.notification
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(refreshedNotif)
        assertNotNull(style)
        assertEquals(
            "Dismissed notification history must be pruned before recording new messages",
            1,
            style!!.messages.size,
        )
        assertEquals("Your OTP is 999888 for login.", style.messages.single().text.toString())
    }

    @Test
    fun `bounds per-thread MessagingStyle history to 20 entries using immutable snapshots`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context as Application
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        registerLauncherActivity(context)

        val dispatcher = AndroidSmsNotificationDispatcher(context)
        val manager = context.getSystemService(NotificationManager::class.java)!!
        val threadId = 91L
        val sender = "+919876543299"

        for (index in 1..25) {
            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/$index"),
                sender = sender,
                body = "Message #$index",
                subId = 1,
                threadId = threadId,
            )
        }

        val notifId = dispatcher.threadNotificationId(threadId, sender)
        val notif = manager.activeNotifications.first { it.id == notifId }.notification
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notif)
        assertNotNull(style)
        assertEquals(20, style!!.messages.size)
        assertEquals("Message #6", style.messages.first().text.toString())
        assertEquals("Message #25", style.messages.last().text.toString())
    }

    @Test
    fun `attaches Copy & Delete on OTP, Block sender on personal, and messageUri plus recipient on launch intents`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context as Application
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        registerLauncherActivity(context)

        val dispatcher = AndroidSmsNotificationDispatcher(context)
        val otpUri = Uri.parse("content://sms/inbox/901")
        dispatcher.notifyIncomingSms(
            messageUri = otpUri,
            sender = "VM-HDFCBK-T",
            body = "Your verification code is 482916. Do not share.",
            subId = 1,
            threadId = 301L,
        )
        val personalUri = Uri.parse("content://sms/inbox/902")
        dispatcher.notifyIncomingSms(
            messageUri = personalUri,
            sender = "+919811223344",
            body = "Lunch at 1 PM?",
            subId = 1,
            threadId = 302L,
        )
        val failedUri = Uri.parse("content://sms/failed/903")
        dispatcher.notifyFailedMessage(
            messageUri = failedUri,
            recipient = "+919822334455",
        )

        val manager = context.getSystemService(NotificationManager::class.java)!!
        val otpNotifId = dispatcher.threadNotificationId(301L, "VM-HDFCBK-T")
        val personalNotifId = dispatcher.threadNotificationId(302L, "+919811223344")

        val otpNotif = manager.activeNotifications.first { it.id == otpNotifId }.notification
        val copyDeleteAction = otpNotif.actions.firstOrNull { it.title == "Copy & Delete" }
        assertNotNull("Expected Copy & Delete action on OTP notification", copyDeleteAction)
        val shadowCopyDeletePi = shadowOf(copyDeleteAction!!.actionIntent)
        assertTrue((shadowCopyDeletePi.flags and PendingIntent.FLAG_IMMUTABLE) != 0)
        assertEquals(NotificationActionContract.ACTION_COPY_AND_DELETE_OTP, shadowCopyDeletePi.savedIntent.action)
        assertEquals("482916", shadowCopyDeletePi.savedIntent.getStringExtra(NotificationActionContract.EXTRA_OTP_CODE))
        assertEquals(otpUri.toString(), shadowCopyDeletePi.savedIntent.getStringExtra(NotificationActionContract.EXTRA_MESSAGE_URI))
        assertEquals(otpUri.toString(), shadowOf(otpNotif.contentIntent).savedIntent.getStringExtra(NotificationActionContract.EXTRA_MESSAGE_URI))

        val personalNotif = manager.activeNotifications.first { it.id == personalNotifId }.notification
        val blockAction = personalNotif.actions.firstOrNull { it.title == "Block sender" }
        assertNotNull("Expected Block sender action on personal notification", blockAction)
        val shadowBlockPi = shadowOf(blockAction!!.actionIntent)
        assertTrue((shadowBlockPi.flags and PendingIntent.FLAG_IMMUTABLE) != 0)
        assertEquals(NotificationActionContract.ACTION_BLOCK_SENDER, shadowBlockPi.savedIntent.action)
        assertEquals("+919811223344", shadowBlockPi.savedIntent.getStringExtra(NotificationActionContract.EXTRA_SENDER))
        assertEquals(personalUri.toString(), shadowOf(personalNotif.contentIntent).savedIntent.getStringExtra(NotificationActionContract.EXTRA_MESSAGE_URI))

        val failedNotif = shadowOf(manager).allNotifications.first { it.channelId == "failed_messages" }
        val failedLaunchIntent = shadowOf(failedNotif.contentIntent).savedIntent
        assertTrue(failedLaunchIntent.getBooleanExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, false))
        assertEquals("+919822334455", failedLaunchIntent.getStringExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER))
        assertEquals(failedUri.toString(), failedLaunchIntent.getStringExtra(NotificationActionContract.EXTRA_MESSAGE_URI))
    }
}
