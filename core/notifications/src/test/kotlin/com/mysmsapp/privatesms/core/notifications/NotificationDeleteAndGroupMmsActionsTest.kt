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
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.room.Room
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
class NotificationDeleteAndGroupMmsActionsTest {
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
        pm.addIntentFilterForActivity(
            ComponentName(context.packageName, activityInfo.name),
            IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) },
        )
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        privacyFilter = MessageNotificationPrivacyFilter(db.vaultTrashDao())
        ConversationBubbleSupport.clearConversationShortcuts(context)
    }

    @After
    fun tearDown() {
        ConversationBubbleSupport.clearConversationShortcuts(context)
        db.close()
    }

    @Test
    fun `personal SMS with URI uses 3-action budget Reply, Mark as read, Delete with semantic delete and immutable intent`() =
        runTest {
            val dispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter)
            try {
                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = Uri.parse("content://sms/inbox/101"),
                    sender = "+15551000101",
                    body = "See you at 6pm",
                    subId = 1,
                    threadId = 101L,
                    senderDisplayName = "Maya",
                    category = SmsCategory.PERSONAL,
                )

                val notification = findNotificationByTitle("Maya")
                assertEquals(listOf("Reply", "Mark as read", "Delete"), notification.actionTitles())
                val deleteAction = notification.actions.first { it.title?.toString() == "Delete" }
                assertEquals(NotificationCompat.Action.SEMANTIC_ACTION_DELETE, deleteAction.semanticAction)
                val deleteShadow = shadowOf(deleteAction.actionIntent)
                assertTrue((deleteShadow.flags and PendingIntent.FLAG_IMMUTABLE) != 0)
                assertEquals(NotificationActionContract.ACTION_DELETE, deleteShadow.savedIntent.action)
                assertEquals(
                    "content://sms/inbox/101",
                    deleteShadow.savedIntent.getStringExtra(NotificationActionContract.EXTRA_MESSAGE_URI),
                )
                assertEquals(101L, deleteShadow.savedIntent.getLongExtra(NotificationActionContract.EXTRA_THREAD_ID, -1L))
                assertEquals("+15551000101", deleteShadow.savedIntent.getStringExtra(NotificationActionContract.EXTRA_SENDER))
                assertTrue(deleteShadow.savedIntent.getIntExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, -1) > 0)
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }

    @Test
    fun `promotional SMS with URI uses 3-action budget Reply, Mark as read, Delete`() =
        runTest {
            val dispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter)
            try {
                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = Uri.parse("content://sms/inbox/102"),
                    sender = "AD-SHOP-P",
                    body = "Weekend sale 40% off",
                    subId = 1,
                    threadId = 102L,
                    senderDisplayName = "Shop Deals",
                    category = SmsCategory.PROMOTIONS,
                )

                val notification = findNotificationByTitle("Shop Deals")
                assertEquals(listOf("Reply", "Mark as read", "Delete"), notification.actionTitles())
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }

    @Test
    fun `spam SMS with URI suppresses Reply and uses 3-action budget Mark as read, Delete, Block sender`() =
        runTest {
            val dispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter)
            try {
                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = Uri.parse("content://sms/inbox/103"),
                    sender = "+15551000103",
                    body = "Claim your prize now",
                    subId = 1,
                    threadId = 103L,
                    senderDisplayName = "Unknown Promo",
                    category = SmsCategory.SPAM,
                )

                val notification = findNotificationByTitle("Unknown Promo")
                assertEquals(listOf("Mark as read", "Delete", "Block sender"), notification.actionTitles())
                assertTrue(notification.actions.none { it.title?.toString() == "Reply" })
                val deleteAction = notification.actions.first { it.title?.toString() == "Delete" }
                assertEquals(NotificationCompat.Action.SEMANTIC_ACTION_DELETE, deleteAction.semanticAction)
                assertTrue((shadowOf(deleteAction.actionIntent).flags and PendingIntent.FLAG_IMMUTABLE) != 0)
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }

    @Test
    fun `OTP SMS keeps 3-action budget Copy OTP, Copy and Delete, Mark as read unchanged`() =
        runTest {
            val dispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter)
            try {
                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = Uri.parse("content://sms/inbox/104"),
                    sender = "VM-BANK-S",
                    body = "Your OTP is 492817 for login.",
                    subId = 1,
                    threadId = 104L,
                    senderDisplayName = "MyBank",
                )

                val notification = findNotificationByTitle("MyBank")
                assertEquals(listOf("Copy OTP", "Copy & Delete", "Mark as read"), notification.actionTitles())
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }

    @Test
    fun `null URI SMS and appendInlineReply omit Delete and keep Block sender within 3-action budget`() =
        runTest {
            val dispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter)
            try {
                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = null,
                    sender = "+15551000105",
                    body = "Ping without URI",
                    subId = 1,
                    threadId = 105L,
                    senderDisplayName = "NoUri Sender",
                    category = SmsCategory.PERSONAL,
                )

                val initialNotif = findNotificationByTitle("NoUri Sender")
                assertEquals(listOf("Reply", "Mark as read", "Block sender"), initialNotif.actionTitles())

                val notificationId = dispatcher.threadNotificationId(threadId = 105L, sender = "+15551000105")
                dispatcher.appendInlineReply(
                    notificationId = notificationId,
                    sender = "+15551000105",
                    replyText = "On my way",
                    threadId = 105L,
                    subId = 1,
                    senderDisplayName = "NoUri Sender",
                )

                val updatedNotif =
                    shadowOf(context.getSystemService(NotificationManager::class.java)!!)
                        .allNotifications
                        .last { it.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() == "NoUri Sender" }
                assertEquals(listOf("Reply", "Mark as read", "Block sender"), updatedNotif.actionTitles())
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }

    @Test
    fun `redacted lock-screen notification keeps zero actions`() =
        runTest {
            val previewStore =
                object : NotificationPreviewPreferencesStore {
                    override fun observeMode(): Flow<NotificationPreviewPrivacyMode> =
                        flowOf(NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT)

                    override suspend fun getMode(): NotificationPreviewPrivacyMode = NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT

                    override suspend fun setMode(mode: NotificationPreviewPrivacyMode) = Unit
                }
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                    previewPreferencesStore = previewStore,
                )
            try {
                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = Uri.parse("content://sms/inbox/106"),
                    sender = "+15551000106",
                    body = "Private message",
                    subId = 1,
                    threadId = 106L,
                    senderDisplayName = "Secret Contact",
                )

                val manager = context.getSystemService(NotificationManager::class.java)!!
                val notification =
                    shadowOf(manager)
                        .allNotifications
                        .first {
                            it.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() == "New message"
                        }
                assertTrue(notification.actions.isNullOrEmpty())
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }

    @Test
    fun `group MMS omits Reply action while keeping content intent, Mark as read, Delete, and Block sender`() =
        runTest {
            val dispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter)
            try {
                dispatcher.notifyIncomingMmsSuspend(
                    mmsUri = Uri.parse("content://mms/inbox/201"),
                    sender = "+15552000201",
                    subject = "Weekend trip photos",
                    retryableDownloadPending = false,
                    subId = 1,
                    threadId = 201L,
                    senderDisplayName = "Trip Group",
                    routingOptions = IncomingNotificationRoutingOptions(isGroupThread = true),
                )

                val notification = findNotificationByTitle("Trip Group")
                assertNotNull(notification.contentIntent)
                assertEquals(listOf("Mark as read", "Delete", "Block sender"), notification.actionTitles())
                assertTrue(notification.actions.all { it.remoteInputs.isNullOrEmpty() })
                assertFalse(
                    notification.actions.any {
                        shadowOf(it.actionIntent).savedIntent.action == NotificationActionContract.ACTION_REPLY
                    },
                )
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }

    @Test
    fun `one-to-one MMS still attaches Reply alongside Mark as read and Delete`() =
        runTest {
            val dispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter)
            try {
                dispatcher.notifyIncomingMmsSuspend(
                    mmsUri = Uri.parse("content://mms/inbox/202"),
                    sender = "+15552000202",
                    subject = "Dinner photo",
                    retryableDownloadPending = false,
                    subId = 1,
                    threadId = 202L,
                    senderDisplayName = "Aarav",
                    routingOptions = IncomingNotificationRoutingOptions(isGroupThread = false),
                )

                val notification = findNotificationByTitle("Aarav")
                assertEquals(listOf("Reply", "Mark as read", "Delete"), notification.actionTitles())
                val replyAction = notification.actions.first { it.title?.toString() == "Reply" }
                assertEquals(
                    NotificationActionContract.ACTION_REPLY,
                    shadowOf(replyAction.actionIntent).savedIntent.action,
                )
                assertFalse(replyAction.remoteInputs.isNullOrEmpty())
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }

    @Test
    fun `group MMS with blank sender and positive threadId sets group style, shortcut, and Bubble without Reply or Block`() =
        runTest {
            val dispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter)
            try {
                dispatcher.notifyIncomingMmsSuspend(
                    mmsUri = Uri.parse("content://mms/inbox/203"),
                    sender = null,
                    subject = "Dinner plans",
                    retryableDownloadPending = false,
                    subId = 1,
                    threadId = 203L,
                    senderDisplayName = "Family Chat",
                    routingOptions = IncomingNotificationRoutingOptions(isGroupThread = true),
                )

                val notification = findNotificationByTitle("Family Chat")
                val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
                assertNotNull("Expected MessagingStyle on group MMS notification", style)
                assertTrue("Expected group conversation flag on MessagingStyle", style!!.isGroupConversation)
                assertEquals("Family Chat", style.conversationTitle?.toString())

                val expectedShortcutId =
                    ConversationBubbleSupport.shortcutIdForConversation(
                        threadId = 203L,
                        sender = null,
                    )
                assertNotNull(expectedShortcutId)
                assertEquals(expectedShortcutId, notification.shortcutId)
                assertFalse("Shortcut ID must not contain raw threadId or PII", expectedShortcutId!!.contains("203"))

                val dynamicShortcuts = ShortcutManagerCompat.getDynamicShortcuts(context)
                assertTrue(
                    "Expected long-lived conversation shortcut to be published",
                    dynamicShortcuts.any { it.id == expectedShortcutId && it.shortLabel?.toString() == "Family Chat" },
                )

                val bubbleMetadata = notification.bubbleMetadata
                assertNotNull("Expected BubbleMetadata on thread-addressed group MMS", bubbleMetadata)
                assertFalse("Bubble must not auto-expand", bubbleMetadata!!.autoExpandBubble)
                val bubbleTargetIntent = shadowOf(bubbleMetadata.intent).savedIntent
                assertEquals(
                    NotificationActionContract.BUBBLE_ACTIVITY_CLASS_NAME,
                    bubbleTargetIntent.component?.className,
                )
                assertEquals("", bubbleTargetIntent.getStringExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER))
                assertEquals(203L, bubbleTargetIntent.getLongExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, -1L))

                assertEquals(listOf("Mark as read", "Delete"), notification.actionTitles())
                assertTrue(notification.actions.none { it.title?.toString() == "Reply" })
                assertTrue(notification.actions.none { it.title?.toString() == "Block sender" })
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }

    @Test
    fun `group MMS suppresses Bubbles and shortcuts for OTP, spam, scam, or non-positive threadId with blank sender`() =
        runTest {
            val dispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter)
            try {
                assertGroupMmsBubbleSuppressed(
                    dispatcher = dispatcher,
                    mmsId = 204L,
                    threadId = 204L,
                    subject = "Your OTP is 774411",
                    displayName = "OTP Group",
                )
                assertGroupMmsBubbleSuppressed(
                    dispatcher = dispatcher,
                    mmsId = 205L,
                    threadId = 205L,
                    subject = "Win cash now",
                    displayName = "Spam Group",
                    category = SmsCategory.SPAM,
                )
                assertGroupMmsBubbleSuppressed(
                    dispatcher = dispatcher,
                    mmsId = 206L,
                    threadId = 206L,
                    subject = "Urgent account verification",
                    displayName = "Scam Group",
                    isScamFlagged = true,
                )
                assertGroupMmsBubbleSuppressed(
                    dispatcher = dispatcher,
                    mmsId = 207L,
                    threadId = 0L,
                    subject = "No thread id",
                    displayName = "Invalid Thread Group",
                )
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }

    @Suppress("LongParameterList")
    private suspend fun assertGroupMmsBubbleSuppressed(
        dispatcher: AndroidSmsNotificationDispatcher,
        mmsId: Long,
        threadId: Long?,
        subject: String,
        displayName: String,
        category: SmsCategory? = null,
        isScamFlagged: Boolean = false,
    ) {
        dispatcher.notifyIncomingMmsSuspend(
            mmsUri = Uri.parse("content://mms/inbox/$mmsId"),
            sender = null,
            subject = subject,
            retryableDownloadPending = false,
            subId = 1,
            threadId = threadId,
            senderDisplayName = displayName,
            category = category,
            isScamFlagged = isScamFlagged,
            routingOptions = IncomingNotificationRoutingOptions(isGroupThread = true),
        )
        val notification = findNotificationByTitle(displayName)
        assertNull("$displayName must not attach shortcutId", notification.shortcutId)
        assertNull("$displayName must not attach BubbleMetadata", notification.bubbleMetadata)
    }

    @Test
    fun `group MMS suppresses Bubbles, shortcuts, and MessagingStyle under HIDE_SENDER_AND_CONTENT`() =
        runTest {
            val manager = context.getSystemService(NotificationManager::class.java)!!
            val previewStore =
                object : NotificationPreviewPreferencesStore {
                    override fun observeMode(): Flow<NotificationPreviewPrivacyMode> =
                        flowOf(NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT)

                    override suspend fun getMode(): NotificationPreviewPrivacyMode = NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT

                    override suspend fun setMode(mode: NotificationPreviewPrivacyMode) = Unit
                }
            val redactedDispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                    previewPreferencesStore = previewStore,
                )
            try {
                val redactedId = redactedDispatcher.threadNotificationId(threadId = 208L, sender = null)
                redactedDispatcher.notifyIncomingMmsSuspend(
                    mmsUri = Uri.parse("content://mms/inbox/208"),
                    sender = null,
                    subject = "Private group photo",
                    retryableDownloadPending = false,
                    subId = 1,
                    threadId = 208L,
                    senderDisplayName = "Private Group",
                    routingOptions = IncomingNotificationRoutingOptions(isGroupThread = true),
                )
                val redactedNotif = shadowOf(manager).getNotification(redactedId)
                assertNotNull(redactedNotif)
                assertNull("Redacted group MMS must not attach shortcutId", redactedNotif!!.shortcutId)
                assertNull("Redacted group MMS must not attach BubbleMetadata", redactedNotif.bubbleMetadata)
                assertNull(
                    "Redacted group MMS must not attach MessagingStyle",
                    NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(redactedNotif),
                )
            } finally {
                redactedDispatcher.unregisterDataErasureListener()
            }
        }

    private fun findNotificationByTitle(title: String): Notification {
        val manager = context.getSystemService(NotificationManager::class.java)!!
        return shadowOf(manager)
            .allNotifications
            .first {
                it.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() == title ||
                    it.extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString() == title
            }
    }

    private fun Notification.actionTitles(): List<String?> = actions?.map { it.title?.toString() }.orEmpty()
}
