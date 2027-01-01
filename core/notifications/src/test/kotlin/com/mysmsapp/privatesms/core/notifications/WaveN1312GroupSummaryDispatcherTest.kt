package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.UserManager
import androidx.core.app.NotificationCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.AppBrandConfig
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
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
class WaveN1312GroupSummaryDispatcherTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var privacyFilter: MessageNotificationPrivacyFilter
    private lateinit var notificationManager: NotificationManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notificationManager = context.getSystemService(NotificationManager::class.java)!!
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

    @Test
    fun `unlocked multi-sender group summary renders InboxStyle lines ordered by recency, counts, and Mark all as read`() =
        runBlocking {
            var now = 10_000L
            val dispatcher = createDispatcher(NotificationPreviewPrivacyMode.HIDE_OTP_CODES, clockMillis = { now })

            dispatcher.notifyIncomingSms(
                Uri.parse("content://sms/1"),
                "+15550001001",
                "First ping",
                threadId = 101L,
                senderDisplayName = "Alice",
            )
            now += 1_000L
            dispatcher.notifyIncomingSms(
                Uri.parse("content://sms/2"),
                "+15550001001",
                "Second ping",
                threadId = 101L,
                senderDisplayName = "Alice",
            )
            now += 1_000L
            dispatcher.notifyIncomingSms(
                Uri.parse("content://sms/3"),
                "+15550001002",
                "Your OTP is 482910",
                threadId = 102L,
                senderDisplayName = "Bank",
            )
            now += 1_000L
            dispatcher.notifyIncomingSms(
                Uri.parse("content://sms/4"),
                "+15550001003",
                "On my way",
                threadId = 103L,
                senderDisplayName = "Bob",
            )

            val summary = getSummaryNotification()
            assertEquals("4 new messages from 3 chats", summary.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
            assertEquals("4 new messages from 3 chats", summary.extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)?.toString())
            val lines = extractInboxLines(summary)
            assertEquals(3, lines.size)
            assertEquals("Bob: On my way", lines[0])
            assertTrue("Expected OTP masked in summary line: ${lines[1]}", lines[1].startsWith("Bank: ") && !lines[1].contains("482910"))
            assertEquals("Alice: Second ping", lines[2])

            val markAllAction = summary.actions?.singleOrNull()
            assertNotNull(markAllAction)
            assertEquals(context.getString(R.string.notification_action_mark_all_as_read), markAllAction!!.title.toString())
            val intent = shadowOf(markAllAction.actionIntent).savedIntent
            assertEquals(NotificationActionContract.ACTION_MARK_ALL_AS_READ, intent.action)
            assertEquals(listOf(103L, 102L, 101L), intent.getLongArrayExtra(NotificationActionContract.EXTRA_MARK_ALL_THREAD_IDS)?.toList())
            assertEquals(3, intent.getIntArrayExtra(NotificationActionContract.EXTRA_MARK_ALL_NOTIFICATION_IDS)?.size)

            val publicVersion = summary.publicVersion
            assertNotNull(publicVersion)
            assertEquals(
                context.getString(R.string.notification_group_summary_text),
                publicVersion!!.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            )
            assertTrue(publicVersion.actions.isNullOrEmpty())
            assertNull(publicVersion.extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES))
        }

    @Test
    fun `group summary caps InboxStyle lines at five and refreshes on partial cancel until last child clears it`() =
        runBlocking {
            var now = 20_000L
            val dispatcher =
                createDispatcher(
                    privacyMode = NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS,
                    clockMillis = { now },
                )

            for (index in 1..6) {
                now += 1_000L
                dispatcher.notifyIncomingSms(
                    messageUri = Uri.parse("content://sms/20$index"),
                    sender = "+1555000200$index",
                    body = "Message $index",
                    threadId = 200L + index,
                    senderDisplayName = "Sender$index",
                )
            }

            val fullSummary = getSummaryNotification()
            assertEquals("6 new messages from 6 chats", fullSummary.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
            val lines = extractInboxLines(fullSummary)
            assertEquals(5, lines.size)
            assertEquals("Sender6: Message 6", lines.first())
            assertEquals("Sender2: Message 2", lines.last())

            // Cancel Sender6 and verify summary updates to remaining 5 chats.
            dispatcher.cancelConversationNotification(threadId = 206L, sender = "+15550002006")
            val updatedSummary = getSummaryNotification()
            assertEquals("5 new messages from 5 chats", updatedSummary.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
            val updatedLines = extractInboxLines(updatedSummary)
            assertEquals(5, updatedLines.size)
            assertEquals("Sender5: Message 5", updatedLines.first())
            assertEquals("Sender1: Message 1", updatedLines.last())

            // Cancel remaining children and verify group summary is cleared.
            for (index in 1..5) {
                dispatcher.cancelConversationNotification(threadId = 200L + index, sender = "+1555000200$index")
            }
            assertNull(shadowOf(notificationManager).getNotification(NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID))
        }

    @Test
    fun `SHOW_SENDER_ONLY renders sender-only lines without message content`() =
        runBlocking {
            val senderOnlyDispatcher = createDispatcher(privacyMode = NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY)
            senderOnlyDispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/301"),
                sender = "+15550003001",
                body = "Private text body",
                threadId = 301L,
                senderDisplayName = "Charlie",
            )
            val senderOnlySummary = getSummaryNotification()
            val senderOnlyLines = extractInboxLines(senderOnlySummary)
            assertEquals(listOf("Charlie"), senderOnlyLines)
            assertFalse(senderOnlyLines.any { it.contains("Private text body") })
            assertEquals(1, senderOnlySummary.actions?.size ?: 0)
        }

    @Test
    fun `HIDE_SENDER_AND_CONTENT, whole-app lock, and Direct Boot lock omit summary lines and Mark all action`() =
        runBlocking {
            val strictDispatcher = createDispatcher(privacyMode = NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT)
            strictDispatcher.notifyIncomingSms(
                Uri.parse("content://sms/302"),
                "+15550003002",
                "Secret content",
                threadId = 302L,
                senderDisplayName = "Hidden Sender",
            )
            assertSummaryRedacted(getSummaryNotification())
            strictDispatcher.cancelAllActiveNotifications()

            val lockManager =
                VaultAuthSessionManager().apply {
                    setAppLockEnabled(true)
                    lockSession()
                }
            val lockedDispatcher =
                createDispatcher(
                    privacyMode = NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS,
                    vaultAuthSessionManager = lockManager,
                )
            lockedDispatcher.notifyIncomingSms(
                Uri.parse("content://sms/303"),
                "+15550003003",
                "Whole-app locked body",
                threadId = 303L,
                senderDisplayName = "Locked Sender",
            )
            assertSummaryRedacted(getSummaryNotification())
            lockedDispatcher.cancelAllActiveNotifications()

            val userManager = context.getSystemService(UserManager::class.java)!!
            shadowOf(userManager).setUserUnlocked(false)
            try {
                val directBootDispatcher = createDispatcher(privacyMode = NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS)
                directBootDispatcher.notifyIncomingSms(
                    Uri.parse("content://sms/304"),
                    "+15550003004",
                    "Direct boot body",
                    threadId = 304L,
                    senderDisplayName = "Boot Sender",
                )
                assertSummaryRedacted(getSummaryNotification())
            } finally {
                shadowOf(userManager).setUserUnlocked(true)
            }
        }

    private fun assertSummaryRedacted(summary: Notification) {
        assertTrue(extractInboxLines(summary).isEmpty())
        assertTrue(summary.actions.isNullOrEmpty())
    }

    @Test
    fun `process restart with empty threadStates falls back to active grouped notification count gracefully`() {
        val childNotification =
            NotificationCompat
                .Builder(context, NotificationChannelRouter.CHANNEL_PERSONAL)
                .setSmallIcon(android.R.drawable.sym_action_chat)
                .setContentTitle(AppBrandConfig.DEFAULT_APP_NAME)
                .setContentText("Recovered child")
                .setGroup(NotificationActionContract.GROUP_KEY_INCOMING_MESSAGES)
                .build()
        notificationManager.notify(7771, childNotification)
        notificationManager.notify(7772, childNotification)

        val freshDispatcher = createDispatcher(privacyMode = NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS)
        freshDispatcher.cancelThreadNotification(7771)

        val recoveredSummary = getSummaryNotification()
        assertEquals("1 new message", recoveredSummary.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
        assertTrue(extractInboxLines(recoveredSummary).isEmpty())
        assertTrue(recoveredSummary.actions.isNullOrEmpty())
    }

    private fun createDispatcher(
        privacyMode: NotificationPreviewPrivacyMode,
        vaultAuthSessionManager: VaultAuthSessionManager? = null,
        clockMillis: () -> Long = System::currentTimeMillis,
    ): AndroidSmsNotificationDispatcher =
        AndroidSmsNotificationDispatcher(
            context = context,
            privacyFilter = privacyFilter,
            vaultAuthSessionManager = vaultAuthSessionManager,
            previewPreferencesStore = FixedPreviewPreferencesStore(privacyMode),
            clockMillis = clockMillis,
        )

    private fun getSummaryNotification(): Notification {
        val posted = shadowOf(notificationManager).getNotification(NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID)
        assertNotNull("Expected group summary notification to be posted", posted)
        return posted
    }

    private fun extractInboxLines(notification: Notification): List<String> =
        notification.extras
            .getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.map { it.toString() }
            .orEmpty()

    private class FixedPreviewPreferencesStore(
        private val mode: NotificationPreviewPrivacyMode,
    ) : NotificationPreviewPreferencesStore {
        override fun observeMode(): Flow<NotificationPreviewPrivacyMode> = MutableStateFlow(mode)

        override suspend fun getMode(): NotificationPreviewPrivacyMode = mode
    }
}
