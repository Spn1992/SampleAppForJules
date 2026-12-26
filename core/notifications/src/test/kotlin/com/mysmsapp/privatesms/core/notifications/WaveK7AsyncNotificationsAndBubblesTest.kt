package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultPinKeyPolicy
import com.mysmsapp.privatesms.core.security.VaultPinRecord
import com.mysmsapp.privatesms.core.security.VaultPinStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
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
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveK7AsyncNotificationsAndBubblesTest {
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
    fun `notifyIncomingSmsSuspend queries OTP clipboard delay storage only once when default null is returned`() =
        runTest {
            val realDao = database.appMetadataDao()
            val otpDelayQueryCount = AtomicInteger(0)
            val spyDao =
                object : AppMetadataDao by realDao {
                    override suspend fun getByKey(key: String): AppMetadataEntity? {
                        if (key == NotificationActionContract.METADATA_KEY_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS) {
                            otpDelayQueryCount.incrementAndGet()
                        }
                        return realDao.getByKey(key)
                    }
                }
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                    routingStores = NotificationRoutingStores(appMetadataDao = spyDao),
                )
            try {
                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = Uri.parse("content://sms/inbox/901"),
                    sender = "AD-HDFCBK-S",
                    body = "Your OTP is 482910 for login.",
                    subId = 1,
                    threadId = 901L,
                )

                assertEquals(
                    "Default/null OTP clipboard delay must be queried once without runBlocking fallback",
                    1,
                    otpDelayQueryCount.get(),
                )
                val posted =
                    shadowOf(notificationManager).allNotifications.firstOrNull {
                        (it.flags and Notification.FLAG_GROUP_SUMMARY) == 0
                    }
                assertNotNull(posted)
                assertEquals(
                    NotificationActionContract.DEFAULT_CLIPBOARD_AUTO_CLEAR_SECONDS,
                    posted!!.extras.getInt(NotificationActionContract.EXTRA_CLIPBOARD_AUTO_CLEAR_SECONDS, -1),
                )
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }

    @Test
    fun `notifyIncomingSmsSuspend honors explicit otpMetadata without querying OTP delay storage`() =
        runTest {
            val realDao = database.appMetadataDao()
            val otpDelayQueryCount = AtomicInteger(0)
            val spyDao =
                object : AppMetadataDao by realDao {
                    override suspend fun getByKey(key: String): AppMetadataEntity? {
                        if (key == NotificationActionContract.METADATA_KEY_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS) {
                            otpDelayQueryCount.incrementAndGet()
                        }
                        return realDao.getByKey(key)
                    }
                }
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                    routingStores = NotificationRoutingStores(appMetadataDao = spyDao),
                )
            try {
                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = Uri.parse("content://sms/inbox/902"),
                    sender = "AD-HDFCBK-S",
                    body = "Your OTP is 774120 for login.",
                    subId = 1,
                    threadId = 902L,
                    otpMetadata = OtpNotificationMetadata(clipboardAutoClearSeconds = 45),
                )

                assertEquals(
                    "Explicit OTP clipboard delay must skip storage query",
                    0,
                    otpDelayQueryCount.get(),
                )
                val posted =
                    shadowOf(notificationManager).allNotifications.firstOrNull {
                        (it.flags and Notification.FLAG_GROUP_SUMMARY) == 0
                    }
                assertNotNull(posted)
                assertEquals(
                    45,
                    posted!!.extras.getInt(NotificationActionContract.EXTRA_CLIPBOARD_AUTO_CLEAR_SECONDS, -1),
                )
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `appendInlineReplySuspend resolves privacy mode via suspending path and preserves fail-closed redaction`() =
        runTest {
            val suspendCalls = AtomicInteger(0)
            val currentMode = MutableStateFlow(NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS)
            var shouldThrow = false
            val fakePreviewStore =
                object : NotificationPreviewPreferencesStore {
                    override fun observeMode(): Flow<NotificationPreviewPrivacyMode> = currentMode

                    override suspend fun getMode(): NotificationPreviewPrivacyMode {
                        suspendCalls.incrementAndGet()
                        if (shouldThrow) error("Simulated preferences failure")
                        return currentMode.value
                    }

                    override suspend fun setMode(mode: NotificationPreviewPrivacyMode) {
                        currentMode.value = mode
                    }
                }
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                    previewPreferencesStore = fakePreviewStore,
                )
            try {
                val notificationId = dispatcher.threadNotificationId(threadId = 55L, sender = "+919820001122")
                dispatcher.appendInlineReplySuspend(
                    notificationId = notificationId,
                    sender = "+919820001122",
                    replyText = "On my way!",
                    threadId = 55L,
                    subId = 1,
                    senderDisplayName = "Asha",
                )
                assertEquals(1, suspendCalls.get())
                val firstPosted = shadowOf(notificationManager).getNotification(notificationId)
                assertNotNull(firstPosted)
                val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(firstPosted!!)
                assertNotNull(style)
                assertEquals(
                    "On my way!",
                    style!!
                        .messages
                        .last()
                        .text
                        .toString(),
                )

                // Throwing store must fail closed to redacted locked notification (no MessagingStyle, no bubble)
                shouldThrow = true
                dispatcher.appendInlineReplySuspend(
                    notificationId = notificationId,
                    sender = "+919820001122",
                    replyText = "Secret follow-up",
                    threadId = 55L,
                    subId = 1,
                    senderDisplayName = "Asha",
                )
                assertEquals(2, suspendCalls.get())
                val redactedPosted = shadowOf(notificationManager).getNotification(notificationId)
                assertNotNull(redactedPosted)
                assertNull(NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(redactedPosted!!))
                assertNull(redactedPosted.shortcutId)
                assertNull(redactedPosted.bubbleMetadata)
                val redactedText =
                    redactedPosted.extras
                        .getCharSequence(Notification.EXTRA_TEXT)
                        ?.toString()
                        .orEmpty()
                assertFalse(redactedText.contains("Secret follow-up"))
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }

    @Test
    fun `appendInlineReplySuspend fails closed when Whole-App Lock is active`() =
        runTest {
            val lockedStore =
                object : VaultPinStore {
                    override val policy: VaultPinKeyPolicy = VaultPinKeyPolicy()

                    override fun read(): VaultPinRecord = VaultPinRecord(appLockEnabled = true)

                    override fun write(record: VaultPinRecord) = Unit

                    override fun clear() = Unit
                }
            val authManager = VaultAuthSessionManager(pinStore = lockedStore)
            authManager.awaitHydration()

            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                    vaultAuthSessionManager = authManager,
                )
            try {
                val notificationId = dispatcher.threadNotificationId(threadId = 56L, sender = "+919820001133")
                dispatcher.appendInlineReplySuspend(
                    notificationId = notificationId,
                    sender = "+919820001133",
                    replyText = "Private reply",
                    threadId = 56L,
                    subId = 1,
                    senderDisplayName = "Priya",
                )
                val posted = shadowOf(notificationManager).getNotification(notificationId)
                assertNotNull(posted)
                assertNull(NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(posted!!))
                assertNull(posted.shortcutId)
                assertNull(posted.bubbleMetadata)
                val title =
                    posted.extras
                        .getCharSequence(Notification.EXTRA_TITLE)
                        ?.toString()
                        .orEmpty()
                assertFalse(title.contains("Priya"))
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `personal notifications publish long-lived conversation shortcut and BubbleMetadata while OTP, scam, and locked skip bubbles`() =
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
                // 1. Personal conversation attaches long-lived shortcut and non-auto-expanding BubbleMetadata
                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = Uri.parse("content://sms/inbox/301"),
                    sender = "+919820111222",
                    body = "See you for dinner at 8!",
                    subId = 1,
                    threadId = 301L,
                    senderDisplayName = "Rohan",
                    category = SmsCategory.PERSONAL,
                )
                val expectedShortcutId =
                    ConversationBubbleSupport.shortcutIdForConversation(
                        threadId = 301L,
                        sender = "+919820111222",
                    )
                assertNotNull(expectedShortcutId)
                val personalNotifId = dispatcher.threadNotificationId(threadId = 301L, sender = "+919820111222")
                val personalNotif = shadowOf(notificationManager).getNotification(personalNotifId)
                assertNotNull(personalNotif)
                assertEquals(expectedShortcutId, personalNotif!!.shortcutId)
                val bubbleMetadata = personalNotif.bubbleMetadata
                assertNotNull("Expected BubbleMetadata on personal conversation notification", bubbleMetadata)
                assertFalse("Bubble must never auto-expand", bubbleMetadata!!.autoExpandBubble)
                assertEquals(ConversationBubbleSupport.DEFAULT_BUBBLE_DESIRED_HEIGHT_DP, bubbleMetadata.desiredHeight)
                val shadowBubblePi = shadowOf(bubbleMetadata.intent)
                assertTrue("Bubble PendingIntent must be an activity intent", shadowBubblePi.isActivity)
                assertTrue(
                    "Bubble PendingIntent must be FLAG_MUTABLE",
                    (shadowBubblePi.flags and PendingIntent.FLAG_MUTABLE) != 0,
                )
                assertTrue(
                    "Bubble PendingIntent must include FLAG_UPDATE_CURRENT",
                    (shadowBubblePi.flags and PendingIntent.FLAG_UPDATE_CURRENT) != 0,
                )
                val bubbleTargetIntent = shadowBubblePi.savedIntent
                assertEquals(
                    NotificationActionContract.BUBBLE_ACTIVITY_CLASS_NAME,
                    bubbleTargetIntent.component?.className,
                )
                assertEquals("+919820111222", bubbleTargetIntent.getStringExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER))
                assertEquals(301L, bubbleTargetIntent.getLongExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, -1L))

                val dynamicShortcuts = ShortcutManagerCompat.getDynamicShortcuts(context)
                assertTrue(
                    "Expected dynamic conversation shortcut to be published",
                    dynamicShortcuts.any { it.id == expectedShortcutId },
                )

                // 2. OTP notifications must NOT attach shortcutId or BubbleMetadata
                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = Uri.parse("content://sms/inbox/302"),
                    sender = "AD-ICICIB-S",
                    body = "Your OTP is 654321 for payment.",
                    subId = 1,
                    threadId = 302L,
                )
                val otpNotifId = dispatcher.threadNotificationId(threadId = 302L, sender = "AD-ICICIB-S")
                val otpNotif = shadowOf(notificationManager).getNotification(otpNotifId)
                assertNotNull(otpNotif)
                assertNull("OTP notification must not attach shortcutId", otpNotif!!.shortcutId)
                assertNull("OTP notification must not attach BubbleMetadata", otpNotif.bubbleMetadata)

                // 3. Scam notifications must NOT attach shortcutId or BubbleMetadata
                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = Uri.parse("content://sms/inbox/303"),
                    sender = "+919820999888",
                    body = "Your KYC suspended, click here to verify immediately",
                    subId = 1,
                    threadId = 303L,
                    isScamFlagged = true,
                )
                val scamNotifId = dispatcher.threadNotificationId(threadId = 303L, sender = "+919820999888")
                val scamNotif = shadowOf(notificationManager).getNotification(scamNotifId)
                assertNotNull(scamNotif)
                assertNull("Scam notification must not attach shortcutId", scamNotif!!.shortcutId)
                assertNull("Scam notification must not attach BubbleMetadata", scamNotif.bubbleMetadata)

                // 4. Full data erasure clears dynamic conversation shortcuts
                DatabaseDataErasureNotifier.notifyAllAppDataErased()
                assertTrue(
                    "Expected dynamic conversation shortcuts to be cleared on data erasure",
                    ShortcutManagerCompat.getDynamicShortcuts(context).isEmpty(),
                )
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }

    @Test
    fun `conversation and non-muted per-thread channels enable allowBubbles while muted and OTP channels do not`() {
        NotificationChannelSupport.ensureChannelsRegistered(context)
        val personalChannel = notificationManager.getNotificationChannel(NotificationChannelRouter.CHANNEL_PERSONAL)
        val otpChannel = notificationManager.getNotificationChannel(NotificationChannelRouter.CHANNEL_OTP)
        val promosChannel = notificationManager.getNotificationChannel(NotificationChannelRouter.CHANNEL_PROMOTIONS)
        assertNotNull(personalChannel)
        assertNotNull(otpChannel)
        assertNotNull(promosChannel)
        assertTrue("Personal conversation channel must allow bubbles", personalChannel!!.canBubble())
        assertFalse("OTP channel must not allow bubbles", otpChannel!!.canBubble())
        assertFalse("Promotions channel must not allow bubbles", promosChannel!!.canBubble())

        val activeThreadChannelId =
            PerThreadNotificationChannelManager.ensurePerThreadChannel(
                context = context,
                preference =
                    ConversationNotificationPreferenceEntity(
                        threadKey = "thread:401",
                        alertLevel = ConversationAlertLevel.HIGH_PRIORITY.name,
                        isMuted = false,
                        updatedAtEpochMillis = 1_771_000_000_000L,
                    ),
            )
        val activeThreadChannel = notificationManager.getNotificationChannel(activeThreadChannelId)
        assertNotNull(activeThreadChannel)
        assertTrue("Non-muted per-thread channel must allow bubbles", activeThreadChannel!!.canBubble())

        val mutedThreadChannelId =
            PerThreadNotificationChannelManager.ensurePerThreadChannel(
                context = context,
                preference =
                    ConversationNotificationPreferenceEntity(
                        threadKey = "thread:402",
                        alertLevel = ConversationAlertLevel.MUTED.name,
                        isMuted = true,
                        updatedAtEpochMillis = 1_771_000_000_000L,
                    ),
            )
        val mutedThreadChannel = notificationManager.getNotificationChannel(mutedThreadChannelId)
        assertNotNull(mutedThreadChannel)
        assertFalse("Muted per-thread channel must not allow bubbles", mutedThreadChannel!!.canBubble())
    }
}
