package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.DirectBootItemType
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.NotificationShadeSnoozeDuration
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.telephony.notifications.NotificationActionReceiver
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1281SnoozeReceiverAndCoordinatorTest {
    private lateinit var context: Application
    private lateinit var db: PrivateSmsDatabase
    private lateinit var notificationManager: NotificationManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notificationManager = context.getSystemService(NotificationManager::class.java)!!
        shadowOf(notificationManager).setNotificationsEnabled(true)
        context
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `handleSnoozeConversation uses localized contact title, binds message and thread metadata, and cancels notification on success`() =
        runBlocking {
            val (coordinator, indexStore) = createCoordinator()
            val receiver =
                NotificationActionReceiver(
                    directBootScheduleCoordinatorOverride = coordinator,
                    appMetadataDaoOverride = db.appMetadataDao(),
                    asyncDispatcher = Dispatchers.Unconfined,
                )

            val notificationId = 9001
            postDummyNotification(notificationId)
            assertEquals(1, shadowOf(notificationManager).allNotifications.size)

            val intent =
                Intent(NotificationActionContract.ACTION_SNOOZE_CONVERSATION).apply {
                    putExtra(NotificationActionContract.EXTRA_THREAD_ID, 42L)
                    putExtra(NotificationActionContract.EXTRA_SENDER, "+15550000042")
                    putExtra(NotificationActionContract.EXTRA_DISPLAY_TITLE, "Alice")
                    putExtra(NotificationActionContract.EXTRA_MESSAGE_URI, "content://sms/inbox/777")
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, notificationId)
                    putExtra(
                        NotificationActionContract.EXTRA_SNOOZE_DURATION_MILLIS,
                        NotificationShadeSnoozeDuration.THREE_HOURS.durationMillis,
                    )
                }

            receiver.onReceive(context, intent)
            receiver.lastAsyncJob?.join()

            // Original notification should be cancelled only after scheduling succeeds.
            assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())

            val reminders = db.reminderScheduleDao().observeAllRemindersWithSchedules().first()
            assertEquals(1, reminders.size)
            val saved = reminders.single().reminder
            assertEquals("Follow up with Alice", saved.title)
            assertEquals(777L, saved.sourceMessageId)
            assertEquals(42L, saved.sourceThreadId)
            assertEquals(
                SenderAddressNormalizer.DEFAULT.normalize("+15550000042"),
                saved.normalizedSenderKey,
            )
            assertEquals("+15550000042", saved.conversationSender)

            // Direct Boot trigger store must remain opaque (no PII in serialized trigger entries).
            val entries = indexStore.readEntries()
            assertEquals(1, entries.size)
            assertTrue(!entries.single().toString().contains("Alice"))
            assertTrue(!entries.single().toString().contains("5550000042"))
        }

    @Test
    fun `handleSnoozeConversation does NOT cancel original notification when scheduleCoordinator is unavailable`() =
        runBlocking {
            val receiver =
                NotificationActionReceiver(
                    directBootScheduleCoordinatorOverride = null,
                    appMetadataDaoOverride = db.appMetadataDao(),
                    asyncDispatcher = Dispatchers.Unconfined,
                )

            val notificationId = 9002
            postDummyNotification(notificationId)
            assertEquals(1, shadowOf(notificationManager).allNotifications.size)

            val intent =
                Intent(NotificationActionContract.ACTION_SNOOZE_CONVERSATION).apply {
                    putExtra(NotificationActionContract.EXTRA_THREAD_ID, 43L)
                    putExtra(NotificationActionContract.EXTRA_SENDER, "+15550000043")
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, notificationId)
                }

            receiver.onReceive(context, intent)
            receiver.lastAsyncJob?.join()

            // Notification must remain active since snooze scheduling did not succeed.
            assertEquals(1, shadowOf(notificationManager).allNotifications.size)
        }

    @Test
    @Suppress("LongMethod")
    fun `scheduleReminder rejects vaulted or blocked threads and purges snoozes while preserving custom reminders`() =
        runBlocking {
            val (coordinator, indexStore) = createCoordinator()
            val now = 1_800_000_000_000L
            val vaultedKey = SenderAddressNormalizer.DEFAULT.normalize("+15550000200")
            val blockedKey = SenderAddressNormalizer.DEFAULT.normalize("+15550000300")
            val normalKey = SenderAddressNormalizer.DEFAULT.normalize("+15550000100")

            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 200L,
                    normalizedAddressKey = vaultedKey,
                    lockedAtMillis = now,
                ),
            )
            db.blockRuleDao().upsertRule(
                BlockRuleEntity(
                    ruleId = "block-300",
                    ruleType = BlockRuleType.SENDER.name,
                    pattern = "+15550000300",
                    normalizedPattern = blockedKey,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                    isEnabled = true,
                ),
            )

            // Vaulted thread -> rejected at schedule time
            val vaultedId = UUID.randomUUID().toString()
            coordinator.scheduleReminder(
                reminderId = vaultedId,
                reminderType = ReminderType.CUSTOM,
                title = "Follow up vaulted",
                eventEpochMillis = now + 3_600_000L,
                triggerEpochMillis = now + 3_600_000L,
                sourceThreadId = 200L,
                normalizedSenderKey = vaultedKey,
                conversationSender = "+15550000200",
                nowEpochMillis = now,
            )
            assertNull(db.reminderScheduleDao().getReminderWithSchedules(vaultedId))

            // Blocked sender -> rejected at schedule time
            val blockedId = UUID.randomUUID().toString()
            coordinator.scheduleReminder(
                reminderId = blockedId,
                reminderType = ReminderType.CUSTOM,
                title = "Follow up blocked",
                eventEpochMillis = now + 3_600_000L,
                triggerEpochMillis = now + 3_600_000L,
                sourceThreadId = 300L,
                normalizedSenderKey = blockedKey,
                conversationSender = "+15550000300",
                nowEpochMillis = now,
            )
            assertNull(db.reminderScheduleDao().getReminderWithSchedules(blockedId))

            // Normal snooze + manual custom reminder -> both persisted
            val threadSnoozeId = UUID.randomUUID().toString()
            val senderSnoozeId = UUID.randomUUID().toString()
            val manualCustomId = UUID.randomUUID().toString()
            coordinator.scheduleReminder(
                reminderId = threadSnoozeId,
                reminderType = ReminderType.CUSTOM,
                title = "Follow up thread",
                eventEpochMillis = now + 3_600_000L,
                triggerEpochMillis = now + 3_600_000L,
                sourceThreadId = 100L,
                normalizedSenderKey = normalKey,
                conversationSender = "+15550000100",
                nowEpochMillis = now,
            )
            coordinator.scheduleReminder(
                reminderId = senderSnoozeId,
                reminderType = ReminderType.CUSTOM,
                title = "Follow up sender",
                eventEpochMillis = now + 3_600_000L,
                triggerEpochMillis = now + 3_600_000L,
                sourceThreadId = 101L,
                normalizedSenderKey = SenderAddressNormalizer.DEFAULT.normalize("+15550000101"),
                conversationSender = "+15550000101",
                nowEpochMillis = now,
            )
            coordinator.scheduleReminder(
                reminderId = manualCustomId,
                reminderType = ReminderType.CUSTOM,
                title = "Buy groceries",
                eventEpochMillis = now + 3_600_000L,
                triggerEpochMillis = now + 3_600_000L,
                nowEpochMillis = now,
            )
            assertEquals(3, indexStore.readEntries().size)

            // Purge by thread ID removes threadSnoozeId only
            assertEquals(1, coordinator.purgeRemindersForSourceThreadIds(listOf(100L), now))
            assertNull(db.reminderScheduleDao().getReminderWithSchedules(threadSnoozeId))
            assertNotNull(db.reminderScheduleDao().getReminderWithSchedules(senderSnoozeId))
            assertNotNull(db.reminderScheduleDao().getReminderWithSchedules(manualCustomId))

            // Purge by normalized sender key removes senderSnoozeId only, preserving manual custom reminder
            assertEquals(
                1,
                coordinator.purgeRemindersForNormalizedSenderKeys(listOf("+15550000101"), now),
            )
            assertNull(db.reminderScheduleDao().getReminderWithSchedules(senderSnoozeId))
            assertNotNull(db.reminderScheduleDao().getReminderWithSchedules(manualCustomId))
            assertEquals(1, indexStore.readEntries().size)
        }

    @Test
    @Suppress("LongMethod")
    fun `fireAndHydrateUnlockedReminder silently dismisses snoozed reminder if thread became muted or read`() =
        runBlocking {
            val (coordinator, _) = createCoordinator()
            val now = 1_800_000_000_000L
            val fireTime = now + 3_600_000L
            val mutedKey = SenderAddressNormalizer.DEFAULT.normalize("+15550000801")
            val readKey = SenderAddressNormalizer.DEFAULT.normalize("+15550000802")

            // Seed unread threads at schedule time
            db.inboxThreadSummaryDao().upsertAll(
                listOf(
                    InboxThreadSummaryEntity(
                        threadKey = "thread:801",
                        threadId = 801L,
                        latestMessageRowId = 8011L,
                        latestMessageIsMms = false,
                        senderAddress = "+15550000801",
                        snippet = "Hey",
                        timestampEpochMs = now,
                        latestMessageIsRead = false,
                        subId = 1,
                        mmsDownloadState = "NONE",
                        unreadCount = 1,
                        isOtp = false,
                        hasAutoPayNotice = false,
                        category = SmsCategory.PERSONAL.name,
                        updatedAtEpochMs = now,
                    ),
                    InboxThreadSummaryEntity(
                        threadKey = "thread:802",
                        threadId = 802L,
                        latestMessageRowId = 8021L,
                        latestMessageIsMms = false,
                        senderAddress = "+15550000802",
                        snippet = "Hey",
                        timestampEpochMs = now,
                        latestMessageIsRead = false,
                        subId = 1,
                        mmsDownloadState = "NONE",
                        unreadCount = 1,
                        isOtp = false,
                        hasAutoPayNotice = false,
                        category = SmsCategory.PERSONAL.name,
                        updatedAtEpochMs = now,
                    ),
                ),
            )

            val mutedRemId = UUID.randomUUID().toString()
            val readRemId = UUID.randomUUID().toString()
            coordinator.scheduleReminder(
                reminderId = mutedRemId,
                reminderType = ReminderType.CUSTOM,
                title = "Follow up with Muted Contact",
                eventEpochMillis = fireTime,
                triggerEpochMillis = fireTime,
                sourceThreadId = 801L,
                normalizedSenderKey = mutedKey,
                conversationSender = "+15550000801",
                nowEpochMillis = now,
            )
            coordinator.scheduleReminder(
                reminderId = readRemId,
                reminderType = ReminderType.CUSTOM,
                title = "Follow up with Read Contact",
                eventEpochMillis = fireTime,
                triggerEpochMillis = fireTime,
                sourceThreadId = 802L,
                normalizedSenderKey = readKey,
                conversationSender = "+15550000802",
                nowEpochMillis = now,
            )

            val mutedSchedId =
                db
                    .reminderScheduleDao()
                    .getReminderWithSchedules(mutedRemId)!!
                    .schedules
                    .single()
                    .scheduleId
            val readSchedId =
                db
                    .reminderScheduleDao()
                    .getReminderWithSchedules(readRemId)!!
                    .schedules
                    .single()
                    .scheduleId

            // Before fire time: thread 801 gets muted; thread 802 gets marked as read
            db.conversationNotificationPreferenceDao().upsert(
                ConversationNotificationPreferenceEntity(
                    threadKey = "thread:801",
                    isMuted = true,
                    mutedUntilEpochMillis = fireTime + 3_600_000L,
                    updatedAtEpochMillis = now + 1000L,
                ),
            )
            db.inboxThreadSummaryDao().upsertAll(
                listOf(
                    InboxThreadSummaryEntity(
                        threadKey = "thread:802",
                        threadId = 802L,
                        latestMessageRowId = 8021L,
                        latestMessageIsMms = false,
                        senderAddress = "+15550000802",
                        snippet = "Hey",
                        timestampEpochMs = now,
                        latestMessageIsRead = true,
                        subId = 1,
                        mmsDownloadState = "NONE",
                        unreadCount = 0,
                        isOtp = false,
                        hasAutoPayNotice = false,
                        category = SmsCategory.PERSONAL.name,
                        updatedAtEpochMs = now + 1000L,
                    ),
                ),
            )

            coordinator.onAlarmTriggered(
                itemType = DirectBootItemType.CUSTOM_REMINDER,
                scheduleUuid = mutedSchedId,
                nowEpochMillis = fireTime + 1000L,
            )
            coordinator.onAlarmTriggered(
                itemType = DirectBootItemType.CUSTOM_REMINDER,
                scheduleUuid = readSchedId,
                nowEpochMillis = fireTime + 1000L,
            )

            assertTrue(
                "No notification should be posted for muted or already-read snoozed threads",
                shadowOf(notificationManager).allNotifications.isEmpty(),
            )
            assertEquals(
                ReminderStatus.DISMISSED.name,
                db
                    .reminderScheduleDao()
                    .getReminderWithSchedules(mutedRemId)
                    ?.reminder
                    ?.status,
            )
            assertEquals(
                ReminderStatus.DISMISSED.name,
                db
                    .reminderScheduleDao()
                    .getReminderWithSchedules(readRemId)
                    ?.reminder
                    ?.status,
            )
        }

    @Test
    @Suppress("LongMethod")
    fun `fired conversation snooze honors saved 30m preset, avoids duplicate contact subtitle, and prompts to open conversation`() =
        runBlocking {
            val now = 1_800_000_000_000L
            db.appMetadataDao().upsertValue(
                NotificationActionContract.METADATA_KEY_NOTIFICATION_SHADE_SNOOZE_DURATION,
                NotificationShadeSnoozeDuration.THIRTY_MINUTES.storageValue,
                now,
            )
            db.inboxThreadSummaryDao().upsertAll(
                listOf(
                    InboxThreadSummaryEntity(
                        threadKey = "thread:42",
                        threadId = 42L,
                        latestMessageRowId = 4201L,
                        latestMessageIsMms = false,
                        senderAddress = "+15550000042",
                        snippet = "Checking in",
                        timestampEpochMs = now,
                        latestMessageIsRead = false,
                        subId = 1,
                        mmsDownloadState = "NONE",
                        unreadCount = 1,
                        isOtp = false,
                        hasAutoPayNotice = false,
                        category = SmsCategory.PERSONAL.name,
                        updatedAtEpochMs = now,
                    ),
                ),
            )
            val (coordinator, _) = createCoordinator(appMetadataDaoProvider = Provider { db.appMetadataDao() })
            val remId = UUID.randomUUID().toString()
            val schedId = UUID.randomUUID().toString()
            val fireTime = now + 60_000L

            coordinator.scheduleReminder(
                reminderId = remId,
                scheduleId = schedId,
                reminderType = ReminderType.CUSTOM,
                title = "Follow up with Alice",
                providerName = "Alice",
                eventEpochMillis = fireTime,
                triggerEpochMillis = fireTime,
                sourceThreadId = 42L,
                normalizedSenderKey = SenderAddressNormalizer.DEFAULT.normalize("+15550000042"),
                conversationSender = "+15550000042",
                nowEpochMillis = now,
            )

            coordinator.onAlarmTriggered(
                itemType = DirectBootItemType.CUSTOM_REMINDER,
                scheduleUuid = schedId,
                nowEpochMillis = fireTime + 1_000L,
            )

            val firedNotification = shadowOf(notificationManager).allNotifications.single()
            assertEquals("Follow up with Alice", firedNotification.extras.getString(Notification.EXTRA_TITLE))
            assertEquals(
                "Tap to open conversation",
                firedNotification.extras.getString(Notification.EXTRA_TEXT),
            )
            val snoozeAction = firedNotification.actions.first { it.title.toString().startsWith("Snooze") }
            assertEquals("Snooze 30m", snoozeAction.title.toString())
            assertEquals(
                NotificationShadeSnoozeDuration.THIRTY_MINUTES.durationMillis,
                shadowOf(snoozeAction.actionIntent)
                    .savedIntent
                    .getLongExtra(NotificationActionContract.EXTRA_SNOOZE_DURATION_MILLIS, -1L),
            )
        }

    @Test
    fun `fired reminder falls back to 1h snooze when AppMetadataDao is absent and uses localized reminder card fallback`() =
        runBlocking {
            val now = 1_800_000_000_000L
            val (coordinator, _) = createCoordinator(appMetadataDaoProvider = null)
            val remId = UUID.randomUUID().toString()
            val schedId = UUID.randomUUID().toString()
            val fireTime = now + 60_000L

            coordinator.scheduleReminder(
                reminderId = remId,
                scheduleId = schedId,
                reminderType = ReminderType.CUSTOM,
                title = "Pay rent",
                providerName = null,
                eventEpochMillis = fireTime,
                triggerEpochMillis = fireTime,
                nowEpochMillis = now,
            )

            coordinator.onAlarmTriggered(
                itemType = DirectBootItemType.CUSTOM_REMINDER,
                scheduleUuid = schedId,
                nowEpochMillis = fireTime + 1_000L,
            )

            val firedNotification = shadowOf(notificationManager).allNotifications.single()
            assertEquals("Pay rent", firedNotification.extras.getString(Notification.EXTRA_TITLE))
            assertEquals(
                "Tap to open reminder card",
                firedNotification.extras.getString(Notification.EXTRA_TEXT),
            )
            val snoozeAction = firedNotification.actions.first { it.title.toString().startsWith("Snooze") }
            assertEquals("Snooze 1h", snoozeAction.title.toString())
            assertEquals(
                NotificationActionContract.DEFAULT_REMINDER_SNOOZE_MILLIS,
                shadowOf(snoozeAction.actionIntent)
                    .savedIntent
                    .getLongExtra(NotificationActionContract.EXTRA_SNOOZE_DURATION_MILLIS, -1L),
            )
        }

    private fun postDummyNotification(notificationId: Int) {
        val notification =
            NotificationCompat
                .Builder(context, "test")
                .setSmallIcon(android.R.drawable.ic_dialog_email)
                .setContentTitle("Test")
                .build()
        notificationManager.notify(notificationId, notification)
    }

    private fun createCoordinator(
        appMetadataDaoProvider: Provider<AppMetadataDao>? = Provider { db.appMetadataDao() },
    ): Pair<DirectBootScheduleCoordinator, DirectBootTriggerIndexStore> {
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val indexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        val coordinator =
            DirectBootScheduleCoordinator(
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
                reminderDaoProvider = Provider { db.reminderScheduleDao() },
                ledgerDaoProvider = Provider { db.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { error("Not used") },
                ioDispatcher = Dispatchers.Unconfined,
                zoneIdProvider = { java.time.ZoneId.of("Asia/Kolkata") },
                blockRuleDaoProvider = Provider { db.blockRuleDao() },
                blockRuleMatcherProvider = Provider { BlockRuleMatcher(db.blockRuleDao()) },
                threadTriageStateDaoProvider = Provider { db.threadTriageStateDao() },
                conversationNotificationPreferenceDaoProvider = Provider { db.conversationNotificationPreferenceDao() },
                inboxThreadSummaryDaoProvider = Provider { db.inboxThreadSummaryDao() },
                appMetadataDaoProvider = appMetadataDaoProvider,
            )
        return coordinator to indexStore
    }
}
