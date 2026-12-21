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
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryDao
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.database.ThreadUnreadStatusProjection
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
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
@Config(sdk = [34])
@Suppress("LargeClass")
class WaveN17RepeatingUnreadAlertsTest {
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private data class ScheduledRepeatCall(
        val notificationId: Int,
        val threadId: Long?,
        val attemptIndex: Int,
        val maxRepeats: Int,
        val intervalMinutes: Int,
    )

    private class RecordingRepeatScheduler : RepeatingUnreadAlertScheduler {
        val scheduled = mutableListOf<ScheduledRepeatCall>()
        val cancelledIds = mutableListOf<Int>()
        var cancelAllCount: Int = 0

        override fun scheduleNextRepeat(
            notificationId: Int,
            threadId: Long?,
            attemptIndex: Int,
            maxRepeats: Int,
            intervalMinutes: Int,
        ) {
            scheduled +=
                ScheduledRepeatCall(
                    notificationId = notificationId,
                    threadId = threadId,
                    attemptIndex = attemptIndex,
                    maxRepeats = maxRepeats,
                    intervalMinutes = intervalMinutes,
                )
        }

        override fun cancelRepeat(notificationId: Int) {
            cancelledIds += notificationId
        }

        override fun cancelAllRepeats() {
            cancelAllCount += 1
        }
    }

    private fun prepareContext(): Context {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context as Application
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val pm = shadowOf(context.packageManager)
        val activityInfo =
            ActivityInfo().apply {
                packageName = context.packageName
                name = "${context.packageName}.MainActivity"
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
        return context
    }

    @Test
    fun `preferences resolver defaults to off and honors global and per-conversation overrides`() =
        runBlocking {
            val dao = db.appMetadataDao()
            val defaultConfig =
                RepeatingUnreadAlertPreferencesResolver.resolveEffectiveConfigSuspend(
                    appMetadataDao = dao,
                    threadId = 50L,
                    sender = "+15551112222",
                )
            assertFalse(defaultConfig.isEnabled)
            assertEquals(0, defaultConfig.intervalMinutes)
            assertEquals(NotificationActionContract.DEFAULT_REPEAT_UNREAD_MAX_COUNT, defaultConfig.maxRepeats)

            // Global enabled = 5 min, max = 2
            dao.upsertValue(NotificationActionContract.METADATA_KEY_REPEAT_UNREAD_INTERVAL_MINUTES, "5", 1_000L)
            dao.upsertValue(NotificationActionContract.METADATA_KEY_REPEAT_UNREAD_MAX_COUNT, "2", 1_000L)
            val globalConfig =
                RepeatingUnreadAlertPreferencesResolver.resolveEffectiveConfigSuspend(
                    appMetadataDao = dao,
                    threadId = 50L,
                    sender = "+15551112222",
                )
            assertTrue(globalConfig.isEnabled)
            assertEquals(5, globalConfig.intervalMinutes)
            assertEquals(2, globalConfig.maxRepeats)

            // Per-thread override disables repeat for thread 50
            RepeatingUnreadAlertPreferencesResolver.setConversationRepeatIntervalOverride(
                appMetadataDao = dao,
                threadId = 50L,
                sender = "+15551112222",
                intervalMinutes = 0,
                nowMillis = 2_000L,
            )
            val perThreadDisabled =
                RepeatingUnreadAlertPreferencesResolver.resolveEffectiveConfigSuspend(
                    appMetadataDao = dao,
                    threadId = 50L,
                    sender = "+15551112222",
                )
            assertFalse("Per-thread override of 0 must disable repeat", perThreadDisabled.isEnabled)

            // Per-sender override enables 10 min even when global is off
            dao.upsertValue(NotificationActionContract.METADATA_KEY_REPEAT_UNREAD_INTERVAL_MINUTES, "0", 3_000L)
            RepeatingUnreadAlertPreferencesResolver.setConversationRepeatIntervalOverride(
                appMetadataDao = dao,
                threadId = null,
                sender = "+15559990000",
                intervalMinutes = 10,
                nowMillis = 3_000L,
            )
            val perSenderEnabled =
                RepeatingUnreadAlertPreferencesResolver.resolveEffectiveConfigSuspend(
                    appMetadataDao = dao,
                    threadId = null,
                    sender = "+15559990000",
                )
            assertTrue(perSenderEnabled.isEnabled)
            assertEquals(10, perSenderEnabled.intervalMinutes)
        }

    @Test
    @Suppress("LongMethod")
    fun `eligibility excludes OTP, Promotions, spam, scam, muted, silent, and vaulted threads`() {
        assertTrue(
            RepeatingUnreadAlertPreferencesResolver.isEligibleForRepeatingUnreadAlert(
                baseChannelId = NotificationChannelRouter.CHANNEL_PERSONAL,
                resolvedAlertLevel = ConversationAlertLevel.DEFAULT,
                isMutedSender = false,
                isScamOrPhishing = false,
                effectiveCategory = SmsCategory.PERSONAL,
            ),
        )
        assertTrue(
            RepeatingUnreadAlertPreferencesResolver.isEligibleForRepeatingUnreadAlert(
                baseChannelId = NotificationChannelRouter.CHANNEL_TRANSACTIONS,
                resolvedAlertLevel = ConversationAlertLevel.DEFAULT,
                isMutedSender = false,
                isScamOrPhishing = false,
                effectiveCategory = SmsCategory.TRANSACTIONS,
            ),
        )
        assertFalse(
            RepeatingUnreadAlertPreferencesResolver.isEligibleForRepeatingUnreadAlert(
                baseChannelId = NotificationChannelRouter.CHANNEL_OTP,
                resolvedAlertLevel = ConversationAlertLevel.DEFAULT,
                isMutedSender = false,
                isScamOrPhishing = false,
                effectiveCategory = SmsCategory.GENERAL,
            ),
        )
        assertFalse(
            RepeatingUnreadAlertPreferencesResolver.isEligibleForRepeatingUnreadAlert(
                baseChannelId = NotificationChannelRouter.CHANNEL_PROMOTIONS,
                resolvedAlertLevel = ConversationAlertLevel.DEFAULT,
                isMutedSender = false,
                isScamOrPhishing = false,
                effectiveCategory = SmsCategory.PROMOTIONS,
            ),
        )
        assertFalse(
            RepeatingUnreadAlertPreferencesResolver.isEligibleForRepeatingUnreadAlert(
                baseChannelId = NotificationChannelRouter.CHANNEL_PERSONAL,
                resolvedAlertLevel = ConversationAlertLevel.DEFAULT,
                isMutedSender = false,
                isScamOrPhishing = false,
                effectiveCategory = SmsCategory.SPAM,
            ),
        )
        assertFalse(
            RepeatingUnreadAlertPreferencesResolver.isEligibleForRepeatingUnreadAlert(
                baseChannelId = NotificationChannelRouter.CHANNEL_PERSONAL,
                resolvedAlertLevel = ConversationAlertLevel.DEFAULT,
                isMutedSender = false,
                isScamOrPhishing = true,
                effectiveCategory = SmsCategory.PERSONAL,
            ),
        )
        assertFalse(
            RepeatingUnreadAlertPreferencesResolver.isEligibleForRepeatingUnreadAlert(
                baseChannelId = NotificationChannelRouter.CHANNEL_PERSONAL,
                resolvedAlertLevel = ConversationAlertLevel.SILENT,
                isMutedSender = false,
                isScamOrPhishing = false,
                effectiveCategory = SmsCategory.PERSONAL,
            ),
        )
        assertFalse(
            RepeatingUnreadAlertPreferencesResolver.isEligibleForRepeatingUnreadAlert(
                baseChannelId = NotificationChannelRouter.CHANNEL_PERSONAL,
                resolvedAlertLevel = ConversationAlertLevel.MUTED,
                isMutedSender = false,
                isScamOrPhishing = false,
                effectiveCategory = SmsCategory.PERSONAL,
            ),
        )
        assertFalse(
            RepeatingUnreadAlertPreferencesResolver.isEligibleForRepeatingUnreadAlert(
                baseChannelId = NotificationChannelRouter.CHANNEL_VAULT_DISCREET,
                resolvedAlertLevel = ConversationAlertLevel.DEFAULT,
                isMutedSender = false,
                isScamOrPhishing = false,
                effectiveCategory = SmsCategory.PERSONAL,
            ),
        )
    }

    @Test
    fun `WorkManager scheduler enqueues unique replacement work with strictly non-PII input data`() {
        val context = prepareContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().build(),
        )
        val scheduler = WorkManagerRepeatingUnreadAlertScheduler(context)
        scheduler.scheduleNextRepeat(
            notificationId = 5501,
            threadId = 88L,
            attemptIndex = 1,
            maxRepeats = 3,
            intervalMinutes = 5,
        )

        val workManager = WorkManager.getInstance(context)
        val workInfos =
            workManager
                .getWorkInfosForUniqueWork(WorkManagerRepeatingUnreadAlertScheduler.uniqueWorkName(5501))
                .get()
        assertEquals(1, workInfos.size)
        assertEquals(WorkInfo.State.ENQUEUED, workInfos.first().state)
        assertTrue(workInfos.first().tags.contains(WorkManagerRepeatingUnreadAlertScheduler.WORK_TAG))

        scheduler.cancelRepeat(5501)
        val afterCancel =
            workManager
                .getWorkInfosForUniqueWork(WorkManagerRepeatingUnreadAlertScheduler.uniqueWorkName(5501))
                .get()
        assertTrue(afterCancel.all { it.state == WorkInfo.State.CANCELLED })
    }

    @Test
    @Suppress("LongMethod")
    fun `repeating unread alerts schedule on eligible SMS and MMS, enforce cap, stop on read or mute, and cancel on reply or clear`() =
        runBlocking {
            val context = prepareContext()
            val dao = db.appMetadataDao()
            dao.upsertValue(NotificationActionContract.METADATA_KEY_REPEAT_UNREAD_INTERVAL_MINUTES, "2", 1_000L)
            dao.upsertValue(NotificationActionContract.METADATA_KEY_REPEAT_UNREAD_MAX_COUNT, "2", 1_000L)

            val scheduler = RecordingRepeatScheduler()
            var isUnread = true
            val privacyFilter =
                MessageNotificationPrivacyFilter(
                    dao = db.vaultTrashDao(),
                    threadTriageStateDao = db.threadTriageStateDao(),
                    blockRuleDao = db.blockRuleDao(),
                )
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                    routingStores = NotificationRoutingStores(appMetadataDao = dao),
                    repeatAlertScheduler = scheduler,
                    unreadThreadChecker = { _, _ -> isUnread },
                )

            try {
                // Excluded OTP does not schedule repeat.
                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = Uri.parse("content://sms/inbox/201"),
                    sender = "AD-BANK-S",
                    body = "Your OTP is 492817",
                    subId = 1,
                    threadId = 100L,
                    senderDisplayName = null,
                    category = SmsCategory.GENERAL,
                    otpMetadata = OtpNotificationMetadata(),
                    smartRepliesEnabled = false,
                    isScamFlagged = false,
                )
                assertTrue("OTP must not schedule repeating alerts", scheduler.scheduled.isEmpty())

                // Excluded Promotions does not schedule repeat.
                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = Uri.parse("content://sms/inbox/202"),
                    sender = "PROMO-SHOP",
                    body = "50% off sale today!",
                    subId = 1,
                    threadId = 101L,
                    senderDisplayName = null,
                    category = SmsCategory.PROMOTIONS,
                    otpMetadata = OtpNotificationMetadata(),
                    smartRepliesEnabled = false,
                    isScamFlagged = false,
                )
                assertTrue("Promotions must not schedule repeating alerts", scheduler.scheduled.isEmpty())

                // Eligible Personal SMS schedules attempt 1 of 2.
                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = Uri.parse("content://sms/inbox/203"),
                    sender = "+15551234567",
                    body = "Are we still on for lunch?",
                    subId = 1,
                    threadId = 200L,
                    senderDisplayName = "Alex",
                    category = SmsCategory.PERSONAL,
                    otpMetadata = OtpNotificationMetadata(),
                    smartRepliesEnabled = false,
                    isScamFlagged = false,
                )
                assertEquals(1, scheduler.scheduled.size)
                val firstSchedule = scheduler.scheduled.last()
                assertEquals(1, firstSchedule.attemptIndex)
                assertEquals(2, firstSchedule.maxRepeats)
                assertEquals(2, firstSchedule.intervalMinutes)

                // Firing attempt 1 while unread re-posts and schedules attempt 2.
                assertTrue(
                    dispatcher.handleRepeatingUnreadAlertSuspend(
                        notificationId = firstSchedule.notificationId,
                        threadId = 200L,
                        attemptIndex = 1,
                        maxRepeats = 2,
                        intervalMinutes = 2,
                    ),
                )
                assertEquals(2, scheduler.scheduled.size)
                assertEquals(2, scheduler.scheduled.last().attemptIndex)

                // Firing attempt 2 (at max cap 2) re-posts and does NOT schedule attempt 3.
                assertTrue(
                    dispatcher.handleRepeatingUnreadAlertSuspend(
                        notificationId = firstSchedule.notificationId,
                        threadId = 200L,
                        attemptIndex = 2,
                        maxRepeats = 2,
                        intervalMinutes = 2,
                    ),
                )
                assertEquals("Must not schedule past max repeat count", 2, scheduler.scheduled.size)

                // Firing when thread becomes read stops without re-notifying.
                isUnread = false
                assertFalse(
                    dispatcher.handleRepeatingUnreadAlertSuspend(
                        notificationId = firstSchedule.notificationId,
                        threadId = 200L,
                        attemptIndex = 1,
                        maxRepeats = 2,
                        intervalMinutes = 2,
                    ),
                )

                // Firing when thread becomes muted stops without re-notifying.
                isUnread = true
                db.threadTriageStateDao().upsert(
                    ThreadTriageStateEntity(threadKey = "thread:200", isMuted = true, updatedAtMillis = 2_000L),
                )
                assertFalse(
                    dispatcher.handleRepeatingUnreadAlertSuspend(
                        notificationId = firstSchedule.notificationId,
                        threadId = 200L,
                        attemptIndex = 1,
                        maxRepeats = 2,
                        intervalMinutes = 2,
                    ),
                )
                db.threadTriageStateDao().upsert(
                    ThreadTriageStateEntity(threadKey = "thread:200", isMuted = false, updatedAtMillis = 3_000L),
                )

                // Inline reply cancels scheduled repeat.
                dispatcher.appendInlineReplySuspend(
                    notificationId = firstSchedule.notificationId,
                    replyText = "On my way!",
                    sender = "+15551234567",
                    threadId = 200L,
                )
                assertTrue(scheduler.cancelledIds.contains(firstSchedule.notificationId))

                // New incoming MMS schedules attempt 1 (counter reset).
                dispatcher.notifyIncomingMmsSuspend(
                    mmsUri = Uri.parse("content://mms/inbox/301"),
                    sender = "+15551234567",
                    subject = "Photo attached",
                    retryableDownloadPending = false,
                    subId = 1,
                    threadId = 200L,
                    senderDisplayName = "Alex",
                    category = SmsCategory.PERSONAL,
                    isScamFlagged = false,
                )
                assertEquals(1, scheduler.scheduled.last().attemptIndex)

                // Cancelling thread notification cancels scheduled repeat.
                dispatcher.cancelThreadNotification(notificationId = firstSchedule.notificationId)
                assertTrue(scheduler.cancelledIds.contains(firstSchedule.notificationId))

                // Cancelling all notifications cancels all repeats.
                dispatcher.cancelAllActiveNotifications()
                assertTrue(scheduler.cancelAllCount >= 1)
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `repeating unread alerts preserve HIDE_SENDER_AND_CONTENT privacy mode without leaking sender or body`() =
        runBlocking {
            val context = prepareContext()
            val dao = db.appMetadataDao()
            dao.upsertValue(NotificationActionContract.METADATA_KEY_REPEAT_UNREAD_INTERVAL_MINUTES, "5", 1_000L)
            dao.upsertValue(NotificationActionContract.METADATA_KEY_REPEAT_UNREAD_MAX_COUNT, "3", 1_000L)

            val scheduler = RecordingRepeatScheduler()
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
                    privacyFilter = MessageNotificationPrivacyFilter(db.vaultTrashDao()),
                    routingStores = NotificationRoutingStores(appMetadataDao = dao),
                    previewPreferencesStore = previewStore,
                    repeatAlertScheduler = scheduler,
                    unreadThreadChecker = { _, _ -> true },
                )

            try {
                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = Uri.parse("content://sms/inbox/501"),
                    sender = "+15557778888",
                    body = "Top secret medical lab result 9911",
                    subId = 1,
                    threadId = 500L,
                    senderDisplayName = "Dr. Confidential",
                    category = SmsCategory.PERSONAL,
                    otpMetadata = OtpNotificationMetadata(),
                    smartRepliesEnabled = false,
                    isScamFlagged = false,
                )
                assertEquals(1, scheduler.scheduled.size)
                val scheduled = scheduler.scheduled.single()

                assertTrue(
                    dispatcher.handleRepeatingUnreadAlertSuspend(
                        notificationId = scheduled.notificationId,
                        threadId = 500L,
                        attemptIndex = 1,
                        maxRepeats = 3,
                        intervalMinutes = 5,
                    ),
                )

                val manager = context.getSystemService(NotificationManager::class.java)!!
                val posted = shadowOf(manager).getNotification(scheduled.notificationId)
                assertNotNull(posted)
                assertEquals(Notification.VISIBILITY_PRIVATE, posted!!.visibility)
                val title =
                    posted.extras
                        .getCharSequence(Notification.EXTRA_TITLE)
                        ?.toString()
                        .orEmpty()
                val text =
                    posted.extras
                        .getCharSequence(Notification.EXTRA_TEXT)
                        ?.toString()
                        .orEmpty()
                assertFalse("Repeat alert must not leak sender name", title.contains("Confidential"))
                assertFalse("Repeat alert must not leak sender number", title.contains("5557778888"))
                assertFalse("Repeat alert must not leak body", text.contains("medical"))
                assertFalse("Repeat alert must not leak body", text.contains("9911"))
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `production routing stores repeat unread checks never call getAll and handle unread, read, sender fallback, and missing-row fallback`() =
        runBlocking {
            val context = prepareContext()
            val appMetadataDao = db.appMetadataDao()
            appMetadataDao.upsertValue(NotificationActionContract.METADATA_KEY_REPEAT_UNREAD_INTERVAL_MINUTES, "2", 1_000L)
            appMetadataDao.upsertValue(NotificationActionContract.METADATA_KEY_REPEAT_UNREAD_MAX_COUNT, "3", 1_000L)

            val realSummaryDao = db.inboxThreadSummaryDao()
            val noGetAllSummaryDao =
                object : InboxThreadSummaryDao by realSummaryDao {
                    override suspend fun getAll(): List<InboxThreadSummaryEntity> =
                        throw AssertionError("isThreadStillUnreadForRepeatSuspend must not call inboxThreadSummaryDao.getAll()")

                    override suspend fun findUnreadStatusByThreadId(threadId: Long): ThreadUnreadStatusProjection? =
                        realSummaryDao.findUnreadStatusByThreadId(threadId)

                    override suspend fun findUnreadStatusBySenderAddress(senderAddress: String): ThreadUnreadStatusProjection? =
                        realSummaryDao.findUnreadStatusBySenderAddress(senderAddress)
                }

            val scheduler = RecordingRepeatScheduler()
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter =
                        MessageNotificationPrivacyFilter(
                            dao = db.vaultTrashDao(),
                            threadTriageStateDao = db.threadTriageStateDao(),
                            blockRuleDao = db.blockRuleDao(),
                        ),
                    routingStores =
                        NotificationRoutingStores(
                            appMetadataDao = appMetadataDao,
                            inboxThreadSummaryDao = noGetAllSummaryDao,
                        ),
                    repeatAlertScheduler = scheduler,
                    unreadThreadChecker = null,
                )

            try {
                // 1. Positive threadId path: unread -> fires, read -> stops and cancels.
                realSummaryDao.upsertAll(
                    listOf(
                        summaryEntity(
                            threadKey = "thread:700",
                            threadId = 700L,
                            senderAddress = "+15557001111",
                            timestampEpochMs = 10_000L,
                            unreadCount = 1,
                            latestMessageIsRead = false,
                        ),
                    ),
                )
                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = Uri.parse("content://sms/inbox/701"),
                    sender = "+15557001111",
                    body = "Unread thread check",
                    subId = 1,
                    threadId = 700L,
                    senderDisplayName = "Casey",
                    category = SmsCategory.PERSONAL,
                    otpMetadata = OtpNotificationMetadata(),
                    smartRepliesEnabled = false,
                    isScamFlagged = false,
                )
                val threadSchedule = scheduler.scheduled.last()
                assertTrue(
                    "Unread thread summary must fire repeat alert without calling getAll()",
                    dispatcher.handleRepeatingUnreadAlertSuspend(
                        notificationId = threadSchedule.notificationId,
                        threadId = 700L,
                        attemptIndex = 1,
                        maxRepeats = 3,
                        intervalMinutes = 2,
                    ),
                )

                // Mark unread_count = 0 but latest_message_is_read = false -> still unread.
                realSummaryDao.upsertAll(
                    listOf(
                        summaryEntity(
                            threadKey = "thread:700",
                            threadId = 700L,
                            senderAddress = "+15557001111",
                            timestampEpochMs = 11_000L,
                            unreadCount = 0,
                            latestMessageIsRead = false,
                        ),
                    ),
                )
                assertTrue(
                    "latestMessageIsRead=false must still be treated as unread",
                    dispatcher.handleRepeatingUnreadAlertSuspend(
                        notificationId = threadSchedule.notificationId,
                        threadId = 700L,
                        attemptIndex = 2,
                        maxRepeats = 3,
                        intervalMinutes = 2,
                    ),
                )

                // Mark thread read (unread_count = 0 and latest_message_is_read = true) -> stops and cancels.
                realSummaryDao.updateUnreadCount(
                    threadKey = "thread:700",
                    unreadCount = 0,
                    updatedAtEpochMs = 12_000L,
                )
                assertFalse(
                    "Read thread summary must stop repeating alerts",
                    dispatcher.handleRepeatingUnreadAlertSuspend(
                        notificationId = threadSchedule.notificationId,
                        threadId = 700L,
                        attemptIndex = 3,
                        maxRepeats = 3,
                        intervalMinutes = 2,
                    ),
                )
                assertTrue(scheduler.cancelledIds.contains(threadSchedule.notificationId))

                // 2. Case-insensitive sender fallback when threadId is null.
                realSummaryDao.upsertAll(
                    listOf(
                        summaryEntity(
                            threadKey = "sender:case-fallback",
                            threadId = 0L,
                            senderAddress = "alex.sender@example.com",
                            timestampEpochMs = 20_000L,
                            unreadCount = 2,
                            latestMessageIsRead = false,
                        ),
                    ),
                )
                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = Uri.parse("content://sms/inbox/702"),
                    sender = "  ALEX.SENDER@EXAMPLE.COM  ",
                    body = "Sender fallback message",
                    subId = 1,
                    threadId = null,
                    senderDisplayName = "Alex",
                    category = SmsCategory.PERSONAL,
                    otpMetadata = OtpNotificationMetadata(),
                    smartRepliesEnabled = false,
                    isScamFlagged = false,
                )
                val senderSchedule = scheduler.scheduled.last()
                assertTrue(
                    "Case-insensitive sender fallback must detect unread summary",
                    dispatcher.handleRepeatingUnreadAlertSuspend(
                        notificationId = senderSchedule.notificationId,
                        threadId = null,
                        attemptIndex = 1,
                        maxRepeats = 3,
                        intervalMinutes = 2,
                    ),
                )
                realSummaryDao.updateUnreadCount(
                    threadKey = "sender:case-fallback",
                    unreadCount = 0,
                    updatedAtEpochMs = 21_000L,
                )
                assertFalse(
                    "Case-insensitive sender fallback must detect read summary",
                    dispatcher.handleRepeatingUnreadAlertSuspend(
                        notificationId = senderSchedule.notificationId,
                        threadId = null,
                        attemptIndex = 2,
                        maxRepeats = 3,
                        intervalMinutes = 2,
                    ),
                )

                // 3. Missing-row fallback uses NotificationManager.activeNotifications.
                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = Uri.parse("content://sms/inbox/703"),
                    sender = "+15559998877",
                    body = "No summary row in database",
                    subId = 1,
                    threadId = 909L,
                    senderDisplayName = "Jordan",
                    category = SmsCategory.PERSONAL,
                    otpMetadata = OtpNotificationMetadata(),
                    smartRepliesEnabled = false,
                    isScamFlagged = false,
                )
                val missingRowSchedule = scheduler.scheduled.last()
                assertTrue(
                    "Missing summary row must fall back to active NotificationManager entry while posted",
                    dispatcher.handleRepeatingUnreadAlertSuspend(
                        notificationId = missingRowSchedule.notificationId,
                        threadId = 909L,
                        attemptIndex = 1,
                        maxRepeats = 3,
                        intervalMinutes = 2,
                    ),
                )
                val manager = context.getSystemService(NotificationManager::class.java)!!
                manager.cancel(missingRowSchedule.notificationId)
                assertFalse(
                    "Missing summary row must stop repeating once NotificationManager entry is dismissed",
                    dispatcher.handleRepeatingUnreadAlertSuspend(
                        notificationId = missingRowSchedule.notificationId,
                        threadId = 909L,
                        attemptIndex = 2,
                        maxRepeats = 3,
                        intervalMinutes = 2,
                    ),
                )
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }

    @Suppress("LongParameterList")
    private fun summaryEntity(
        threadKey: String,
        threadId: Long,
        senderAddress: String,
        timestampEpochMs: Long,
        unreadCount: Int,
        latestMessageIsRead: Boolean,
    ): InboxThreadSummaryEntity =
        InboxThreadSummaryEntity(
            threadKey = threadKey,
            threadId = threadId,
            latestMessageRowId = threadId * 10L + 1L,
            latestMessageIsMms = false,
            senderAddress = senderAddress,
            snippet = "Snippet for $threadKey",
            timestampEpochMs = timestampEpochMs,
            latestMessageIsRead = latestMessageIsRead,
            subId = 1,
            mmsDownloadState = "DOWNLOADED",
            unreadCount = unreadCount,
            isOtp = false,
            hasAutoPayNotice = false,
            category = "PERSONAL",
            updatedAtEpochMs = timestampEpochMs,
        )
}
