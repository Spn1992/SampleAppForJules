package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.AndroidSmsNotificationDispatcher
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.NotificationRoutingStores
import com.mysmsapp.privatesms.core.notifications.NotificationShadeMuteDuration
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.notifications.NotificationActionReceiver
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
import java.time.ZoneId
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class NotificationMuteAndArchiveReceiverTest {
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
    fun `ACTION_MUTE_CONVERSATION activates timed snooze, cancels notification, and silences alerts until expiry`() =
        runTest {
            var nowMillis = 1_700_000_000_000L
            val dispatcher = createTestDispatcher { nowMillis }
            val threadId = 701L
            val sender = "+15550000701"

            dispatchPersonalPing(dispatcher, messageId = 701, threadId = threadId, sender = sender, body = "Ping 1")
            val notificationId = activeChildNotificationId()
            assertNotNull(shadowOf(notificationManager).getNotification(notificationId))

            val muteDurationMillis = NotificationShadeMuteDuration.TWO_HOURS.durationMillis
            val receiver =
                NotificationActionReceiver(
                    notificationDispatcherOverride = dispatcher,
                    vaultAuthSessionManagerOverride = unlockedAuthManager(),
                    asyncDispatcher = UnconfinedTestDispatcher(testScheduler),
                    appMetadataDaoOverride = db.appMetadataDao(),
                    threadTriageStateDaoOverride = db.threadTriageStateDao(),
                    conversationNotificationPreferenceDaoOverride = db.conversationNotificationPreferenceDao(),
                    clockMillisOverride = { nowMillis },
                )
            receiver.onReceive(
                context,
                Intent(NotificationActionContract.ACTION_MUTE_CONVERSATION).apply {
                    putExtra(NotificationActionContract.EXTRA_THREAD_ID, threadId)
                    putExtra(NotificationActionContract.EXTRA_SENDER, sender)
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, notificationId)
                    putExtra(NotificationActionContract.EXTRA_MUTE_DURATION_MILLIS, muteDurationMillis)
                },
            )
            receiver.lastAsyncJob?.join()

            val expectedUntil = nowMillis + muteDurationMillis
            assertNull(shadowOf(notificationManager).getNotification(notificationId))
            assertTimedMutePersisted(threadId = threadId, expectedUntil = expectedUntil)

            // Subsequent alert before expiry is silenced.
            nowMillis += 30L * 60L * 1000L
            dispatchPersonalPing(dispatcher, messageId = 702, threadId = threadId, sender = sender, body = "Ping 2")
            assertNull(shadowOf(notificationManager).getNotification(notificationId))

            // Alert after timed mute window expires resumes automatically and clears snooze state.
            nowMillis = expectedUntil + 1_000L
            dispatchPersonalPing(dispatcher, messageId = 703, threadId = threadId, sender = sender, body = "Ping 3")
            assertNotNull(shadowOf(notificationManager).getNotification(notificationId))
            assertNull(db.appMetadataDao().getByKey("chat_snooze:thread_$threadId"))
            assertFalse(db.threadTriageStateDao().getByThreadKey("thread:$threadId")!!.isMuted)
        }

    private fun createTestDispatcher(clock: () -> Long): AndroidSmsNotificationDispatcher =
        AndroidSmsNotificationDispatcher(
            context = context,
            privacyFilter = privacyFilter,
            routingStores =
                NotificationRoutingStores(
                    appMetadataDao = db.appMetadataDao(),
                    conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                    threadTriageStateDao = db.threadTriageStateDao(),
                ),
            clockMillis = clock,
        )

    private suspend fun dispatchPersonalPing(
        dispatcher: AndroidSmsNotificationDispatcher,
        messageId: Int,
        threadId: Long,
        sender: String,
        body: String,
    ) {
        dispatcher.notifyIncomingSmsSuspend(
            messageUri = Uri.parse("content://sms/inbox/$messageId"),
            sender = sender,
            body = body,
            subId = 1,
            threadId = threadId,
            senderDisplayName = "Noisy Group",
            category = SmsCategory.PERSONAL,
        )
    }

    private suspend fun assertTimedMutePersisted(
        threadId: Long,
        expectedUntil: Long,
    ) {
        assertEquals(
            expectedUntil.toString(),
            db.appMetadataDao().getByKey("chat_snooze:thread_$threadId")?.metadataValue,
        )
        val triage = db.threadTriageStateDao().getByThreadKey("thread:$threadId")
        assertNotNull(triage)
        assertTrue(triage!!.isMuted)
        val pref = db.conversationNotificationPreferenceDao().getByThreadKey("thread:$threadId")
        assertNotNull(pref)
        assertTrue(pref!!.isMuted)
        assertEquals(ConversationAlertLevel.MUTED.name, pref.alertLevel)
        assertEquals(expectedUntil, pref.mutedUntilEpochMillis)
    }

    @Test
    fun `ACTION_ARCHIVE_CONVERSATION marks thread archived, preserves triage flags, and cancels notification`() =
        runTest {
            val nowMillis = 1_700_000_500_000L
            val threadId = 702L
            val sender = "+15550000702"
            db.threadTriageStateDao().upsert(
                ThreadTriageStateEntity(
                    threadKey = "thread:$threadId",
                    isPinned = true,
                    pinnedAtMillis = 1234L,
                    isStarred = true,
                    isArchived = false,
                    isMuted = false,
                    updatedAtMillis = 1000L,
                ),
            )
            val dispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter)
            dispatcher.notifyIncomingSmsSuspend(
                messageUri = Uri.parse("content://sms/inbox/704"),
                sender = sender,
                body = "Order shipped",
                subId = 1,
                threadId = threadId,
                senderDisplayName = "Store",
                category = SmsCategory.TRANSACTIONS,
            )
            val notificationId = activeChildNotificationId()
            assertNotNull(shadowOf(notificationManager).getNotification(notificationId))

            val receiver =
                NotificationActionReceiver(
                    notificationDispatcherOverride = dispatcher,
                    vaultAuthSessionManagerOverride = unlockedAuthManager(),
                    asyncDispatcher = UnconfinedTestDispatcher(testScheduler),
                    threadTriageStateDaoOverride = db.threadTriageStateDao(),
                    clockMillisOverride = { nowMillis },
                )
            receiver.onReceive(
                context,
                Intent(NotificationActionContract.ACTION_ARCHIVE_CONVERSATION).apply {
                    putExtra(NotificationActionContract.EXTRA_THREAD_ID, threadId)
                    putExtra(NotificationActionContract.EXTRA_SENDER, sender)
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, notificationId)
                },
            )
            receiver.lastAsyncJob?.join()

            assertNull(shadowOf(notificationManager).getNotification(notificationId))
            val updated = db.threadTriageStateDao().getByThreadKey("thread:$threadId")
            assertNotNull(updated)
            assertTrue(updated!!.isArchived)
            assertTrue(updated.isPinned)
            assertTrue(updated.isStarred)
            assertFalse(updated.isMuted)
            assertEquals(nowMillis, updated.updatedAtMillis)
        }

    @Test
    fun `whole-app lock blocks both ACTION_MUTE_CONVERSATION and ACTION_ARCHIVE_CONVERSATION`() =
        runTest {
            val threadId = 703L
            val sender = "+15550000703"
            val lockedAuth = lockedAuthManager()
            val dispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter)
            dispatcher.notifyIncomingSmsSuspend(
                messageUri = Uri.parse("content://sms/inbox/705"),
                sender = sender,
                body = "Locked test",
                subId = 1,
                threadId = threadId,
                senderDisplayName = "Locked Contact",
            )
            val notificationId = activeChildNotificationId()
            assertNotNull(shadowOf(notificationManager).getNotification(notificationId))

            val receiver =
                NotificationActionReceiver(
                    notificationDispatcherOverride = dispatcher,
                    vaultAuthSessionManagerOverride = lockedAuth,
                    asyncDispatcher = UnconfinedTestDispatcher(testScheduler),
                    appMetadataDaoOverride = db.appMetadataDao(),
                    threadTriageStateDaoOverride = db.threadTriageStateDao(),
                    conversationNotificationPreferenceDaoOverride = db.conversationNotificationPreferenceDao(),
                )

            receiver.onReceive(
                context,
                Intent(NotificationActionContract.ACTION_MUTE_CONVERSATION).apply {
                    putExtra(NotificationActionContract.EXTRA_THREAD_ID, threadId)
                    putExtra(NotificationActionContract.EXTRA_SENDER, sender)
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, notificationId)
                    putExtra(
                        NotificationActionContract.EXTRA_MUTE_DURATION_MILLIS,
                        NotificationShadeMuteDuration.ONE_HOUR.durationMillis,
                    )
                },
            )
            receiver.lastAsyncJob?.join()

            receiver.onReceive(
                context,
                Intent(NotificationActionContract.ACTION_ARCHIVE_CONVERSATION).apply {
                    putExtra(NotificationActionContract.EXTRA_THREAD_ID, threadId)
                    putExtra(NotificationActionContract.EXTRA_SENDER, sender)
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, notificationId)
                },
            )
            receiver.lastAsyncJob?.join()

            assertNotNull(shadowOf(notificationManager).getNotification(notificationId))
            assertNull(db.appMetadataDao().getByKey("chat_snooze:thread_$threadId"))
            assertNull(db.threadTriageStateDao().getByThreadKey("thread:$threadId"))
            assertNull(db.conversationNotificationPreferenceDao().getByThreadKey("thread:$threadId"))
        }

    @Test
    fun `ACTION_SNOOZE_CONVERSATION schedules 1h CUSTOM reminder, clamps invalid duration, and cancels notification`() =
        runTest {
            val nowMillis = 1_700_001_000_000L
            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            val coordinator = createScheduleCoordinator(testDispatcher)
            val dispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter)
            dispatchPersonalPing(dispatcher, messageId = 710, threadId = 710L, sender = "+15550000710", body = "Call me")
            val notificationId = activeChildNotificationId()

            val receiver =
                NotificationActionReceiver(
                    notificationDispatcherOverride = dispatcher,
                    vaultAuthSessionManagerOverride = unlockedAuthManager(),
                    asyncDispatcher = testDispatcher,
                    directBootScheduleCoordinatorOverride = coordinator,
                    clockMillisOverride = { nowMillis },
                )
            receiver.onReceive(
                context,
                Intent(NotificationActionContract.ACTION_SNOOZE_CONVERSATION).apply {
                    putExtra(NotificationActionContract.EXTRA_THREAD_ID, 710L)
                    putExtra(NotificationActionContract.EXTRA_SENDER, "+15550000710")
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, notificationId)
                    putExtra(NotificationActionContract.EXTRA_SNOOZE_DURATION_MILLIS, 500L)
                },
            )
            receiver.lastAsyncJob?.join()

            assertNull(shadowOf(notificationManager).getNotification(notificationId))
            val expectedTrigger = nowMillis + NotificationActionContract.DEFAULT_REMINDER_SNOOZE_MILLIS
            val reminders = db.reminderScheduleDao().observeAllRemindersWithSchedules().first()
            assertEquals(1, reminders.size)
            val saved = reminders.first()
            assertEquals(ReminderType.CUSTOM.name, saved.reminder.reminderType)
            assertEquals("+15550000710", saved.reminder.providerName)
            assertEquals(expectedTrigger, saved.reminder.eventEpochMillis)
            assertEquals(1, saved.schedules.size)
            assertEquals(expectedTrigger, saved.schedules.first().triggerEpochMillis)
        }

    @Test
    fun `ACTION_SNOOZE_CONVERSATION skips scheduling and keeps notification active when target missing or coordinator unavailable`() =
        runTest {
            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            val coordinator = createScheduleCoordinator(testDispatcher)
            val dispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter)
            dispatchPersonalPing(dispatcher, messageId = 711, threadId = 711L, sender = "+15550000711", body = "Ping")
            val missingTargetNotifId = activeChildNotificationId()

            val receiverWithCoordinator =
                NotificationActionReceiver(
                    notificationDispatcherOverride = dispatcher,
                    vaultAuthSessionManagerOverride = unlockedAuthManager(),
                    asyncDispatcher = testDispatcher,
                    directBootScheduleCoordinatorOverride = coordinator,
                )
            receiverWithCoordinator.onReceive(
                context,
                Intent(NotificationActionContract.ACTION_SNOOZE_CONVERSATION).apply {
                    putExtra(NotificationActionContract.EXTRA_THREAD_ID, -1L)
                    putExtra(NotificationActionContract.EXTRA_SENDER, "   ")
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, missingTargetNotifId)
                },
            )
            receiverWithCoordinator.lastAsyncJob?.join()
            assertNotNull(shadowOf(notificationManager).getNotification(missingTargetNotifId))
            assertEquals(0, db.reminderScheduleDao().countAll())

            notificationManager.cancelAll()
            dispatchPersonalPing(dispatcher, messageId = 712, threadId = 712L, sender = "+15550000712", body = "Ping 2")
            val noCoordinatorNotifId = activeChildNotificationId()
            val receiverWithoutCoordinator =
                NotificationActionReceiver(
                    notificationDispatcherOverride = dispatcher,
                    vaultAuthSessionManagerOverride = unlockedAuthManager(),
                    asyncDispatcher = testDispatcher,
                )
            receiverWithoutCoordinator.onReceive(
                context,
                Intent(NotificationActionContract.ACTION_SNOOZE_CONVERSATION).apply {
                    putExtra(NotificationActionContract.EXTRA_THREAD_ID, 712L)
                    putExtra(NotificationActionContract.EXTRA_SENDER, "+15550000712")
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, noCoordinatorNotifId)
                },
            )
            receiverWithoutCoordinator.lastAsyncJob?.join()
            assertNotNull(shadowOf(notificationManager).getNotification(noCoordinatorNotifId))
            assertEquals(0, db.reminderScheduleDao().countAll())
        }

    @Test
    fun `whole-app lock blocks ACTION_SNOOZE_CONVERSATION`() =
        runTest {
            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            val coordinator = createScheduleCoordinator(testDispatcher)
            val dispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter)
            dispatchPersonalPing(dispatcher, messageId = 713, threadId = 713L, sender = "+15550000713", body = "Locked")
            val notificationId = activeChildNotificationId()

            val receiver =
                NotificationActionReceiver(
                    notificationDispatcherOverride = dispatcher,
                    vaultAuthSessionManagerOverride = lockedAuthManager(),
                    asyncDispatcher = testDispatcher,
                    directBootScheduleCoordinatorOverride = coordinator,
                )
            receiver.onReceive(
                context,
                Intent(NotificationActionContract.ACTION_SNOOZE_CONVERSATION).apply {
                    putExtra(NotificationActionContract.EXTRA_THREAD_ID, 713L)
                    putExtra(NotificationActionContract.EXTRA_SENDER, "+15550000713")
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, notificationId)
                    putExtra(
                        NotificationActionContract.EXTRA_SNOOZE_DURATION_MILLIS,
                        NotificationActionContract.DEFAULT_REMINDER_SNOOZE_MILLIS,
                    )
                },
            )
            receiver.lastAsyncJob?.join()

            assertNotNull(shadowOf(notificationManager).getNotification(notificationId))
            assertEquals(0, db.reminderScheduleDao().countAll())
        }

    private fun createScheduleCoordinator(ioDispatcher: CoroutineDispatcher): DirectBootScheduleCoordinator {
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val indexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        return DirectBootScheduleCoordinator(
            context = context,
            directBootIndexStore = indexStore,
            notificationHelper = ScheduleNotificationHelper(context),
            exactAlarmCapability =
                object : ExactAlarmCapability {
                    override fun canScheduleExactAlarms(): Boolean = true

                    override fun createRequestExactAlarmIntent(): Intent = Intent()
                },
            userUnlockedChecker =
                object : UserUnlockedChecker {
                    override fun isUserUnlocked(): Boolean = true
                },
            fallbackWorkScheduler =
                object : FallbackWorkScheduler {
                    override fun scheduleInexactFallbackWork(
                        uniqueKey: String,
                        delayMillis: Long,
                    ) = Unit

                    override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
                },
            reminderDaoProvider = Provider<ReminderScheduleDao> { db.reminderScheduleDao() },
            ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { db.scheduledMessageLedgerDao() },
            radioDispatcherProvider = Provider { error("radioDispatcher unused in snooze tests") },
            ioDispatcher = ioDispatcher,
            zoneIdProvider = { ZoneId.of("UTC") },
        )
    }

    private fun activeChildNotificationId(): Int =
        notificationManager.activeNotifications
            .first { it.id != NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID }
            .id

    private fun unlockedAuthManager(): VaultAuthSessionManager = VaultAuthSessionManager()

    private fun lockedAuthManager(): VaultAuthSessionManager =
        VaultAuthSessionManager().apply {
            setAppLockEnabled(true)
            lockSession()
        }
}
