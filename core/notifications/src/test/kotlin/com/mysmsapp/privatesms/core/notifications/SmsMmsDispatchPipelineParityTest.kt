package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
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
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SmsMmsDispatchPipelineParityTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private val utc: ZoneId = ZoneId.of("UTC")

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private class RecordingRepeatScheduler : RepeatingUnreadAlertScheduler {
        val scheduledIds = mutableListOf<Int>()
        val cancelledIds = mutableListOf<Int>()

        override fun scheduleNextRepeat(
            notificationId: Int,
            threadId: Long?,
            attemptIndex: Int,
            maxRepeats: Int,
            intervalMinutes: Int,
        ) {
            scheduledIds += notificationId
        }

        override fun cancelRepeat(notificationId: Int) {
            cancelledIds += notificationId
        }

        override fun cancelAllRepeats() {
            cancelledIds.clear()
        }
    }

    private fun createDispatcher(
        nowMillis: Long = 1_771_000_000_000L,
        previewStore: NotificationPreviewPreferencesStore? = null,
        quietStore: QuietHoursPreferencesStore? = null,
        repeatScheduler: RepeatingUnreadAlertScheduler? = null,
        unreadChecker: (suspend (Long?, String?) -> Boolean?)? = null,
    ): AndroidSmsNotificationDispatcher {
        val privacyFilter =
            MessageNotificationPrivacyFilter(
                dao = db.vaultTrashDao(),
                threadTriageStateDao = db.threadTriageStateDao(),
                blockRuleMatcher = BlockRuleMatcher(db.blockRuleDao()),
                conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                appMetadataDao = db.appMetadataDao(),
                clockMillis = { nowMillis },
            )
        return AndroidSmsNotificationDispatcher(
            context = context,
            privacyFilter = privacyFilter,
            routingStores =
                NotificationRoutingStores(
                    conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                    appMetadataDao = db.appMetadataDao(),
                    threadTriageStateDao = db.threadTriageStateDao(),
                ),
            previewPreferencesStore = previewStore,
            clockMillis = { nowMillis },
            repeatAlertScheduler = repeatScheduler,
            unreadThreadChecker = unreadChecker,
            quietHoursPreferencesStore = quietStore,
            zoneIdProvider = { utc },
        )
    }

    private fun nonSummaryNotifications(manager: NotificationManager): List<Notification> =
        shadowOf(manager).allNotifications.filter { (it.flags and Notification.FLAG_GROUP_SUMMARY) == 0 }

    @Test
    fun `trimmed sender inputs match notification id, display title, and channel routing for SMS and MMS`() =
        runTest {
            val dispatcher = createDispatcher()
            val manager = context.getSystemService(NotificationManager::class.java)!!
            val expectedId = dispatcher.threadNotificationId(threadId = null, sender = "+15551234567")

            dispatcher.notifyIncomingSmsSuspend(
                messageUri = Uri.parse("content://sms/inbox/1"),
                sender = "  +15551234567  ",
                body = "Hello from SMS",
            )
            dispatcher.notifyIncomingMmsSuspend(
                mmsUri = Uri.parse("content://mms/inbox/2"),
                sender = "  +15551234567  ",
                subject = "Receipt",
                retryableDownloadPending = false,
            )

            val active = manager.activeNotifications.filter { it.id != NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID }
            assertEquals(1, active.size)
            assertEquals(expectedId, active.single().id)
            assertEquals(
                "+15551234567",
                active
                    .single()
                    .notification.extras
                    .getCharSequence(Notification.EXTRA_TITLE)
                    ?.toString(),
            )

            dispatcher.notifyIncomingSmsSuspend(
                messageUri = Uri.parse("content://sms/inbox/3"),
                sender = "  AD-BANK-T  ",
                body = "Card statement ready",
                threadId = 31L,
            )
            dispatcher.notifyIncomingMmsSuspend(
                mmsUri = Uri.parse("content://mms/inbox/4"),
                sender = "  AD-BANK-T  ",
                subject = "Statement PDF",
                retryableDownloadPending = false,
                threadId = 32L,
            )

            val byThread = manager.activeNotifications.associateBy { it.id }
            assertEquals(
                NotificationChannelRouter.CHANNEL_TRANSACTIONS,
                byThread[dispatcher.threadNotificationId(31L, "AD-BANK-T")]?.notification?.channelId,
            )
            assertEquals(
                NotificationChannelRouter.CHANNEL_TRANSACTIONS,
                byThread[dispatcher.threadNotificationId(32L, "AD-BANK-T")]?.notification?.channelId,
            )
        }

    @Test
    fun `muted sender, muted conversation preference, and active snooze suppress both SMS and MMS`() =
        runTest {
            val nowMillis = 1_771_000_000_000L
            db.conversationNotificationPreferenceDao().upsert(
                ConversationNotificationPreferenceEntity(
                    threadKey = "thread:40",
                    alertLevel = ConversationAlertLevel.MUTED.name,
                    isMuted = true,
                    updatedAtEpochMillis = nowMillis,
                ),
            )
            db.appMetadataDao().upsertValue(
                key = "${PerThreadNotificationChannelManager.CHAT_SNOOZE_METADATA_PREFIX}thread_41",
                value = (nowMillis + 60_000L).toString(),
                nowMillis = nowMillis,
            )
            val dispatcher = createDispatcher(nowMillis = nowMillis)
            val manager = context.getSystemService(NotificationManager::class.java)!!
            val mutedOptions = IncomingNotificationRoutingOptions(isMutedSender = true)

            dispatcher.notifyIncomingSmsSuspend(
                Uri.parse("content://sms/inbox/10"),
                "  +15550001111  ",
                "Muted sender SMS",
                threadId = 39L,
                routingOptions = mutedOptions,
            )
            dispatcher.notifyIncomingMmsSuspend(
                Uri.parse("content://mms/inbox/11"),
                "  +15550001111  ",
                "Muted sender MMS",
                false,
                threadId = 39L,
                routingOptions = mutedOptions,
            )
            dispatcher.notifyIncomingSmsSuspend(Uri.parse("content://sms/inbox/12"), "  +15550002222  ", "Muted SMS", threadId = 40L)
            dispatcher.notifyIncomingMmsSuspend(Uri.parse("content://mms/inbox/13"), "  +15550002222  ", "Muted MMS", false, threadId = 40L)
            dispatcher.notifyIncomingSmsSuspend(Uri.parse("content://sms/inbox/14"), "  +15550003333  ", "Snoozed SMS", threadId = 41L)
            dispatcher.notifyIncomingMmsSuspend(
                Uri.parse("content://mms/inbox/15"),
                "  +15550003333  ",
                "Snoozed MMS",
                false,
                threadId = 41L,
            )

            assertTrue(nonSummaryNotifications(manager).isEmpty())
        }

    @Test
    fun `quiet hours suppress and silent modes behave identically for SMS and MMS`() =
        runTest {
            val quietStore = AppMetadataQuietHoursPreferencesStore(db.appMetadataDao())
            val overnightMillis =
                LocalDateTime
                    .of(2026, 6, 2, 1, 30)
                    .atZone(utc)
                    .toInstant()
                    .toEpochMilli()
            quietStore.updateConfig(
                QuietHoursConfig(
                    enabled = true,
                    startMinutesOfDay = 22 * 60,
                    endMinutesOfDay = 7 * 60,
                    activeDays = DayOfWeek.entries.toSet(),
                    deliveryMode = QuietHoursDeliveryMode.SUPPRESS,
                    allowOtpExceptions = true,
                    allowVipExceptions = false,
                ),
            )
            val repeatScheduler = RecordingRepeatScheduler()
            db.appMetadataDao().upsertValue(NotificationActionContract.METADATA_KEY_REPEAT_UNREAD_INTERVAL_MINUTES, "5", 1L)
            val dispatcher = createDispatcher(nowMillis = overnightMillis, quietStore = quietStore, repeatScheduler = repeatScheduler)
            val manager = context.getSystemService(NotificationManager::class.java)!!

            dispatcher.notifyIncomingSmsSuspend(Uri.parse("content://sms/inbox/20"), "+15550001001", "Regular SMS", threadId = 50L)
            dispatcher.notifyIncomingMmsSuspend(Uri.parse("content://mms/inbox/21"), "+15550001002", "Regular MMS", false, threadId = 51L)
            assertTrue(nonSummaryNotifications(manager).isEmpty())

            dispatcher.notifyIncomingSmsSuspend(Uri.parse("content://sms/inbox/22"), "AD-BANK-S", "Your OTP is 123456", threadId = 52L)
            dispatcher.notifyIncomingMmsSuspend(
                Uri.parse("content://mms/inbox/23"),
                "AD-BANK-S",
                "Your OTP is 654321",
                false,
                threadId = 53L,
            )
            assertEquals(2, nonSummaryNotifications(manager).size)

            quietStore.updateConfig(
                QuietHoursConfig(
                    enabled = true,
                    startMinutesOfDay = 22 * 60,
                    endMinutesOfDay = 7 * 60,
                    activeDays = DayOfWeek.entries.toSet(),
                    deliveryMode = QuietHoursDeliveryMode.SILENT,
                    allowOtpExceptions = false,
                    allowVipExceptions = false,
                ),
            )
            dispatcher.notifyIncomingSmsSuspend(Uri.parse("content://sms/inbox/24"), "+15550001003", "Silent SMS", threadId = 54L)
            dispatcher.notifyIncomingMmsSuspend(Uri.parse("content://mms/inbox/25"), "+15550001004", "Silent MMS", false, threadId = 55L)
            assertEquals(4, nonSummaryNotifications(manager).size)
            assertTrue(repeatScheduler.scheduledIds.isEmpty())
            assertTrue(repeatScheduler.cancelledIds.contains(dispatcher.threadNotificationId(54L, "+15550001003")))
            assertTrue(repeatScheduler.cancelledIds.contains(dispatcher.threadNotificationId(55L, "+15550001004")))
        }

    @Test
    fun `hide sender and content redacts SMS and MMS while preserving isMms on repeat alerts`() =
        runTest {
            val previewStore = AppMetadataNotificationPreviewPreferencesStore(db.appMetadataDao())
            db.appMetadataDao().upsertValue(
                key = NotificationActionContract.METADATA_KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE,
                value = NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT.name,
                nowMillis = 1L,
            )
            db.appMetadataDao().upsertValue(NotificationActionContract.METADATA_KEY_REPEAT_UNREAD_INTERVAL_MINUTES, "5", 1L)
            db.appMetadataDao().upsertValue(NotificationActionContract.METADATA_KEY_REPEAT_UNREAD_MAX_COUNT, "2", 1L)
            val repeatScheduler = RecordingRepeatScheduler()
            val dispatcher =
                createDispatcher(
                    previewStore = previewStore,
                    repeatScheduler = repeatScheduler,
                    unreadChecker = { _, _ -> true },
                )
            val manager = context.getSystemService(NotificationManager::class.java)!!

            dispatcher.notifyIncomingSmsSuspend(Uri.parse("content://sms/inbox/30"), "  +15551110001  ", "Secret SMS", threadId = 60L)
            dispatcher.notifyIncomingMmsSuspend(
                Uri.parse("content://mms/inbox/31"),
                "  +15551110002  ",
                "Secret MMS",
                false,
                threadId = 61L,
            )

            val smsId = dispatcher.threadNotificationId(60L, "+15551110001")
            val mmsId = dispatcher.threadNotificationId(61L, "+15551110002")
            assertEquals(listOf(smsId, mmsId), repeatScheduler.scheduledIds)

            assertTrue(dispatcher.handleRepeatingUnreadAlertSuspend(smsId, 60L, attemptIndex = 1, maxRepeats = 2, intervalMinutes = 5))
            assertTrue(dispatcher.handleRepeatingUnreadAlertSuspend(mmsId, 61L, attemptIndex = 1, maxRepeats = 2, intervalMinutes = 5))

            val activeById = manager.activeNotifications.associateBy { it.id }
            assertEquals(
                context.getString(R.string.notification_redacted_new_message),
                activeById[smsId]
                    ?.notification
                    ?.extras
                    ?.getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString(),
            )
            assertEquals(
                context.getString(R.string.notification_redacted_new_mms),
                activeById[mmsId]
                    ?.notification
                    ?.extras
                    ?.getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString(),
            )
        }

    @Test
    fun `mms download pending, subject formatting, default title fallback, and sms smart reply differences are preserved`() =
        runTest {
            val dispatcher = createDispatcher()
            val manager = context.getSystemService(NotificationManager::class.java)!!

            dispatcher.notifyIncomingMmsSuspend(
                mmsUri = Uri.parse("content://mms/inbox/40"),
                sender = null,
                subject = "Ignored while pending",
                retryableDownloadPending = true,
                threadId = 70L,
            )
            dispatcher.notifyIncomingMmsSuspend(
                mmsUri = Uri.parse("content://mms/inbox/41"),
                sender = "+15552220001",
                subject = "Trip photos",
                retryableDownloadPending = false,
                threadId = 71L,
            )
            dispatcher.notifyIncomingSmsSuspend(
                messageUri = Uri.parse("content://sms/inbox/42"),
                sender = "+15552220002",
                body = "Are you free for lunch?",
                threadId = 72L,
            )

            val activeById = manager.activeNotifications.associateBy { it.id }
            val pendingMms = activeById[dispatcher.threadNotificationId(70L, null)]?.notification
            assertNotNull(pendingMms)
            assertEquals(
                context.getString(R.string.notification_default_mms_title),
                pendingMms!!.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            )
            assertEquals(
                context.getString(R.string.notification_mms_download_pending),
                pendingMms.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            )

            val subjectMms = activeById[dispatcher.threadNotificationId(71L, "+15552220001")]?.notification!!
            assertEquals(
                context.getString(R.string.notification_mms_subject_format, "Trip photos"),
                subjectMms.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            )
            assertFalse(NotificationCompat.getAllowSystemGeneratedContextualActions(subjectMms))

            val personalSms = activeById[dispatcher.threadNotificationId(72L, "+15552220002")]?.notification!!
            assertTrue(NotificationCompat.getAllowSystemGeneratedContextualActions(personalSms))
        }
}
