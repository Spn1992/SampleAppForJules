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
import com.mysmsapp.privatesms.core.model.AppBrandConfig
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
class SmsNotificationDispatcherRobolectricTest {
    private lateinit var defaultPrivacyDb: PrivateSmsDatabase
    private lateinit var defaultPrivacyFilter: MessageNotificationPrivacyFilter

    @Before
    fun setUpPrivacyFilter() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        defaultPrivacyDb =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        defaultPrivacyFilter = MessageNotificationPrivacyFilter(defaultPrivacyDb.vaultTrashDao())
    }

    @After
    fun tearDownPrivacyFilter() {
        defaultPrivacyDb.close()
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
    fun `posts OTP, personal, promotional, and failed notifications on contract channels with redacted lock-screen previews`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context as Application
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        registerLauncherActivity(context)

        val dispatcher = AndroidSmsNotificationDispatcher(context, defaultPrivacyFilter)
        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/101"),
            sender = "AD-AIRTEL-S",
            body = "Your OTP is 849201 for Airtel account login.",
            subId = 1,
            threadId = 77L,
        )

        val manager = context.getSystemService(NotificationManager::class.java)!!
        assertEquals(NotificationChannelsContract.allChannels.size, manager.notificationChannels.size)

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
        assertEquals(
            "Your OTP is •••••• for Airtel account login.",
            style.messages
                .single()
                .text
                .toString(),
        )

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
        val failedPublicText =
            failedNotif.publicVersion.extras
                .getCharSequence(Notification.EXTRA_TEXT)
                ?.toString()
                .orEmpty()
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

        val dispatcher = AndroidSmsNotificationDispatcher(context, defaultPrivacyFilter)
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
        val expectedLaunchFlags =
            Intent.FLAG_ACTIVITY_NEW_TASK or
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

        val dispatcher = AndroidSmsNotificationDispatcher(context, defaultPrivacyFilter)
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
        assertEquals(
            "MMS · Vacation photos",
            style!!
                .messages
                .single()
                .text
                .toString(),
        )

        val actionTitles = mmsNotif.actions.map { it.title.toString() }
        assertTrue("Expected Reply action on personal MMS", "Reply" in actionTitles)
        assertTrue("Expected Mark as read action on incoming MMS", "Mark as read" in actionTitles)

        val launchIntent = shadowOf(mmsNotif.contentIntent).savedIntent
        assertTrue(launchIntent.getBooleanExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, false))
        assertEquals("+919911223344", launchIntent.getStringExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER))
        assertEquals(88L, launchIntent.getLongExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, -1L))
    }

    @Test
    fun `vaulted and trashed threads suppress notifications and group summary completely`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val app = context as Application
            shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

            val db =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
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

        val dispatcher = AndroidSmsNotificationDispatcher(context, defaultPrivacyFilter)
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
        assertEquals(
            "Your OTP is •••••• for login.",
            style.messages
                .single()
                .text
                .toString(),
        )
    }

    @Test
    fun `bounds per-thread MessagingStyle history to 20 entries using immutable snapshots`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context as Application
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        registerLauncherActivity(context)

        val dispatcher = AndroidSmsNotificationDispatcher(context, defaultPrivacyFilter)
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
        assertEquals(
            "Message #6",
            style.messages
                .first()
                .text
                .toString(),
        )
        assertEquals(
            "Message #25",
            style.messages
                .last()
                .text
                .toString(),
        )
    }

    @Test
    fun `whole-app lock redacts incoming SMS, MMS, inline reply, and failed notifications without history or quick actions`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        registerLauncherActivity(context)

        val auth =
            VaultAuthSessionManager().apply {
                setAppLockEnabled(true)
                lockSession()
            }
        val dispatcher = AndroidSmsNotificationDispatcher(context, defaultPrivacyFilter, auth)
        val manager = context.getSystemService(NotificationManager::class.java)!!
        val smsId = dispatcher.threadNotificationId(77L, "+15550100001")
        val mmsId = dispatcher.threadNotificationId(78L, "+15550100002")

        dispatcher.notifyIncomingSms(
            Uri.parse("content://sms/inbox/101"),
            "+15550100001",
            "Your verification code is 123456 [CANARY_APPLOCK_NOTIF]",
            1,
            77L,
        )
        assertRedactedLockedNotification(
            manager.activeNotifications.first { it.id == smsId }.notification,
            "New message",
            listOf("+15550100001", "123456", "CANARY_APPLOCK_NOTIF"),
        )
        dispatcher.notifyIncomingMms(Uri.parse("content://mms/inbox/102"), "+15550100002", "Private MMS Subject 654321", false, 1, 78L)
        dispatcher.appendInlineReply(smsId, "+15550100001", "Secret inline reply text", 77L, 1)
        dispatcher.notifyFailedMessage(Uri.parse("content://sms/failed/103"), "+15550100003")

        assertRedactedLockedNotification(
            manager.activeNotifications.first { it.id == smsId }.notification,
            "New message",
            listOf("+15550100001", "123456", "CANARY_APPLOCK_NOTIF", "Secret inline reply"),
        )
        assertRedactedLockedNotification(
            manager.activeNotifications.first { it.id == mmsId }.notification,
            "New multimedia message",
            listOf("+15550100002", "Private MMS Subject", "654321"),
        )
        assertRedactedLockedNotification(
            manager.activeNotifications.first { it.notification.channelId == "failed_messages" }.notification,
            "Message not sent",
            listOf("+15550100003"),
        )
    }

    @Test
    fun `cancelAllActiveNotifications clears pre-lock plaintext notifications and preserves vaulted suppression while locked`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            registerLauncherActivity(context)

            val db =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .build()
            try {
                val dao = db.vaultTrashDao()
                dao.upsertVaultedThread(
                    VaultedThreadEntity(
                        threadId = 420L,
                        normalizedAddressKey = "+15550109999",
                        lockedAtMillis = 1_730_000_000_000L,
                    ),
                )
                val auth = VaultAuthSessionManager()
                val dispatcher = AndroidSmsNotificationDispatcher(context, MessageNotificationPrivacyFilter(dao), auth)
                val manager = context.getSystemService(NotificationManager::class.java)!!

                // Post plaintext notification while unlocked, then lock and clear
                dispatcher.notifyIncomingSms(Uri.parse("content://sms/inbox/201"), "+15550100011", "Pre-lock secret", 1, 81L)
                dispatcher.notifyFailedMessage(Uri.parse("content://sms/failed/202"), "+15550100012")
                assertTrue(manager.activeNotifications.isNotEmpty())

                auth.setAppLockEnabled(true)
                auth.lockSession()
                dispatcher.cancelAllActiveNotifications()
                assertEquals(0, manager.activeNotifications.size)

                // Vaulted thread remains completely suppressed even when Whole-App Lock is locked
                dispatcher.notifyIncomingSms(Uri.parse("content://sms/inbox/203"), "+15550109999", "Vault secret", 1, 420L)
                assertEquals(0, manager.activeNotifications.size)
            } finally {
                db.close()
            }
        }

    @Test
    fun `notifyFailedMessage routes to conversation with recipient and optional threadId when unlocked`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        registerLauncherActivity(context)

        val dispatcher = AndroidSmsNotificationDispatcher(context, defaultPrivacyFilter)
        val manager = context.getSystemService(NotificationManager::class.java)!!

        // 2-arg call defaults threadId to -1L while attaching sender conversation extras
        dispatcher.notifyFailedMessage(
            messageUri = Uri.parse("content://sms/failed/301"),
            recipient = "+919876543210",
        )
        val defaultNotif = manager.activeNotifications.single { it.notification.channelId == "failed_messages" }.notification
        val defaultIntent = shadowOf(defaultNotif.contentIntent).savedIntent
        assertTrue(defaultIntent.getBooleanExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, false))
        assertEquals("+919876543210", defaultIntent.getStringExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER))
        assertEquals(-1L, defaultIntent.getLongExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, -99L))

        // 3-arg call passes explicit threadId through to launch intent
        manager.cancelAll()
        dispatcher.notifyFailedMessage(
            messageUri = Uri.parse("content://sms/failed/302"),
            recipient = "+919811223344",
            threadId = 88L,
        )
        val threadedNotif = manager.activeNotifications.single { it.notification.channelId == "failed_messages" }.notification
        val threadedIntent = shadowOf(threadedNotif.contentIntent).savedIntent
        assertTrue(threadedIntent.getBooleanExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, false))
        assertEquals("+919811223344", threadedIntent.getStringExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER))
        assertEquals(88L, threadedIntent.getLongExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, -1L))

        // Blank recipient omits conversation deep-link extras and falls back to inbox launch
        manager.cancelAll()
        dispatcher.notifyFailedMessage(
            messageUri = Uri.parse("content://sms/failed/303"),
            recipient = "   ",
            threadId = 88L,
        )
        val blankNotif = manager.activeNotifications.single { it.notification.channelId == "failed_messages" }.notification
        val blankIntent = shadowOf(blankNotif.contentIntent).savedIntent
        assertFalse(blankIntent.getBooleanExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, false))
        assertNull(blankIntent.getStringExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER))
    }

    @Test
    fun `ensureChannelsRegistered populates localized channel names and descriptions from string resources`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dispatcher = AndroidSmsNotificationDispatcher(context, defaultPrivacyFilter)
        dispatcher.ensureChannelsRegistered()

        val manager = context.getSystemService(NotificationManager::class.java)!!
        for (spec in NotificationChannelsContract.allChannels) {
            val channel = manager.getNotificationChannel(spec.channelId)
            assertNotNull("Expected registered channel ${spec.channelId}", channel)
            val expectedName = context.getString(spec.displayNameResId!!)
            val expectedDescription = context.getString(spec.descriptionResId!!)
            assertEquals(expectedName, channel.name.toString())
            assertEquals(expectedDescription, channel.description)
            assertTrue(
                "Channel ${spec.channelId} description must not be blank",
                !channel.description.isNullOrBlank(),
            )
        }
    }

    private fun assertRedactedLockedNotification(
        notification: Notification,
        expectedText: String,
        forbiddenTokens: List<String>,
    ) {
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
        assertEquals(AppBrandConfig.DEFAULT_APP_NAME, title)
        assertEquals(expectedText, text)
        assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
        assertNotNull(notification.publicVersion)
        assertNull(NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification))
        assertTrue(notification.actions.isNullOrEmpty())
        val launchIntent = shadowOf(notification.contentIntent).savedIntent
        assertFalse(launchIntent.getBooleanExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, false))
        assertNull(launchIntent.getStringExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER))
        for (token in forbiddenTokens) {
            assertFalse("Notification title leaked $token", title.contains(token))
            assertFalse("Notification text leaked $token", text.contains(token))
        }
    }
}
