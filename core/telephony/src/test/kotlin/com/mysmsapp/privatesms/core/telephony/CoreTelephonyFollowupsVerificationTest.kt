package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Telephony
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import androidx.core.app.RemoteInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.notifications.AndroidSmsNotificationDispatcher
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.custody.InboundMessagePostPersistenceCoordinator
import com.mysmsapp.privatesms.core.telephony.custody.InboundMmsPostPersistenceRequest
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.mms.transport.isGroupMmsParticipantSet
import com.mysmsapp.privatesms.core.telephony.notifications.NotificationActionReceiver
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.ExtractedReminderRequest
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowSubscriptionManager
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class CoreTelephonyFollowupsVerificationTest {
    private lateinit var app: Application
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var tempAttachmentDir: File
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var scheduleNotificationHelper: ScheduleNotificationHelper
    private val executedSql = CopyOnWriteArrayList<String>()

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        context = app
        shadowOf(app).grantPermissions(
            Manifest.permission.POST_NOTIFICATIONS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.READ_PHONE_STATE,
        )
        context
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }

        executedSql.clear()
        dbFile = File(context.cacheDir, "telephony_followups_${System.nanoTime()}.db").apply { delete() }
        tempAttachmentDir = File(context.cacheDir, "telephony_followups_vault_${System.nanoTime()}").apply { mkdirs() }
        database =
            Room
                .databaseBuilder(context, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .setQueryCallback({ sql, _ -> executedSql.add(sql) }, Runnable::run)
                .allowMainThreadQueries()
                .build()

        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        directBootIndexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        scheduleNotificationHelper = ScheduleNotificationHelper(context)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
        File("${dbFile.absolutePath}-wal").delete()
        File("${dbFile.absolutePath}-shm").delete()
        tempAttachmentDir.deleteRecursively()
    }

    @Test
    fun `loadExistingRemindersById chunks getRemindersByIds by 500 without full-table scan`() =
        runTest {
            val now = 1_766_000_000_000L
            val coordinator = createScheduleCoordinator(testScheduler)
            val totalCount = 520
            val completedIdx = 515
            val completedId = deterministicUuid("chunked-rem-$completedIdx")

            database.reminderScheduleDao().upsertReminder(
                ReminderEntity(
                    reminderId = completedId,
                    reminderType = ReminderType.BILL.name,
                    title = "Already Paid Bill",
                    providerName = "BESCOM",
                    eventEpochMillis = now + 86_400_000L,
                    status = ReminderStatus.COMPLETED.name,
                    createdAtEpochMillis = now - 10_000L,
                    updatedAtEpochMillis = now - 10_000L,
                ),
            )
            executedSql.clear()

            val requests =
                (0 until totalCount).map { idx ->
                    ExtractedReminderRequest(
                        reminderId = deterministicUuid("chunked-rem-$idx"),
                        sourceMessageId = null,
                        reminderType = ReminderType.BILL,
                        title = "Bill #$idx",
                        providerName = "Utility",
                        eventEpochMillis = now + 86_400_000L + idx * 1_000L,
                        triggerEpochMillisList = listOf(now + 86_400_000L + idx * 1_000L),
                        status = ReminderStatus.SUGGESTED,
                    )
                }

            coordinator.scheduleExtractedReminders(requests = requests, nowEpochMillis = now)

            val chunkedQueries =
                executedSql.filter { sql ->
                    sql.contains("SELECT r.* FROM reminders r", ignoreCase = true) &&
                        sql.contains("WHERE r.reminder_id IN (", ignoreCase = true)
                }
            val fullTableScans =
                executedSql.filter { sql ->
                    sql.contains("ORDER BY r.event_epoch_millis ASC", ignoreCase = true)
                }
            assertEquals("Expected 2 chunked queries (500 + 20) for 520 IDs", 2, chunkedQueries.size)
            assertEquals("Must not run full-table observeAllRemindersWithSchedules scan", 0, fullTableScans.size)

            val preservedCompleted = database.reminderScheduleDao().getReminderWithSchedules(completedId)
            assertNotNull(preservedCompleted)
            assertEquals(ReminderStatus.COMPLETED.name, preservedCompleted!!.reminder.status)
            assertEquals("Already Paid Bill", preservedCompleted.reminder.title)
        }

    @Test
    @Suppress("LongMethod")
    fun `snoozeReminder snoozes only targeted schedule without refiring past alerts or dropping future schedules`() =
        runTest {
            val now = 1_766_100_000_000L
            val coordinator = createScheduleCoordinator(testScheduler)
            val reminderId = deterministicUuid("multi-trigger-bill")
            val pastScheduleId = deterministicUuid("sched-t-minus-3d")
            val firedScheduleId = deterministicUuid("sched-t-minus-1d")
            val futureDueDayScheduleId = deterministicUuid("sched-due-day")

            val dao = database.reminderScheduleDao()
            dao.upsertReminder(
                ReminderEntity(
                    reminderId = reminderId,
                    reminderType = ReminderType.BILL.name,
                    title = "Electricity Bill",
                    providerName = "BESCOM",
                    eventEpochMillis = now + 24L * 60L * 60L * 1_000L,
                    status = ReminderStatus.ACTIVE.name,
                    createdAtEpochMillis = now - 5 * 86_400_000L,
                    updatedAtEpochMillis = now - 1_000L,
                ),
            )
            dao.upsertSchedules(
                listOf(
                    ReminderScheduleEntity(
                        scheduleId = pastScheduleId,
                        reminderId = reminderId,
                        triggerEpochMillis = now - 2 * 86_400_000L,
                        exactAlarmGranted = true,
                        firedAtEpochMillis = now - 2 * 86_400_000L,
                        createdAtEpochMillis = now - 5 * 86_400_000L,
                        updatedAtEpochMillis = now - 2 * 86_400_000L,
                    ),
                    ReminderScheduleEntity(
                        scheduleId = firedScheduleId,
                        reminderId = reminderId,
                        triggerEpochMillis = now - 60_000L,
                        exactAlarmGranted = true,
                        firedAtEpochMillis = now - 30_000L,
                        createdAtEpochMillis = now - 5 * 86_400_000L,
                        updatedAtEpochMillis = now - 30_000L,
                    ),
                    ReminderScheduleEntity(
                        scheduleId = futureDueDayScheduleId,
                        reminderId = reminderId,
                        triggerEpochMillis = now + 24L * 60L * 60L * 1_000L,
                        exactAlarmGranted = true,
                        firedAtEpochMillis = null,
                        createdAtEpochMillis = now - 5 * 86_400_000L,
                        updatedAtEpochMillis = now - 5 * 86_400_000L,
                    ),
                ),
            )

            val snoozeDuration = 60L * 60L * 1_000L
            coordinator.snoozeReminder(
                reminderId = reminderId,
                snoozeDurationMillis = snoozeDuration,
                scheduleId = firedScheduleId,
                nowEpochMillis = now,
            )

            val schedulesById = dao.getReminderWithSchedules(reminderId)!!.schedules.associateBy { it.scheduleId }
            val past = schedulesById.getValue(pastScheduleId)
            val snoozed = schedulesById.getValue(firedScheduleId)
            val future = schedulesById.getValue(futureDueDayScheduleId)

            // Past T-3d alert remains fired and untouched
            assertEquals(now - 2 * 86_400_000L, past.firedAtEpochMillis)
            assertNull(past.snoozedUntilMillis)

            // Targeted T-1d alert is snoozed and re-armed
            assertNull(snoozed.firedAtEpochMillis)
            assertEquals(now + snoozeDuration, snoozed.snoozedUntilMillis)

            // Future due-day schedule preserves its original trigger and has no snooze override
            assertNull(future.firedAtEpochMillis)
            assertNull(future.snoozedUntilMillis)
            assertEquals(now + 24L * 60L * 60L * 1_000L, future.triggerEpochMillis)

            // Direct Boot index has only the 2 pending triggers (snoozed + future due-day), never past T-3d
            val armedIds = directBootIndexStore.readEntries().map { it.scheduleUuid }.toSet()
            assertEquals(setOf(firedScheduleId, futureDueDayScheduleId), armedIds)
        }

    @Test
    @Suppress("LongMethod")
    fun `snoozeReminder without scheduleId snoozes most recently fired alert and preserves past and future schedules`() =
        runTest {
            val now = 1_766_200_000_000L
            val coordinator = createScheduleCoordinator(testScheduler)
            val reminderId = deterministicUuid("multi-trigger-flight")
            val pastScheduleId = deterministicUuid("flight-t-24h")
            val recentFiredScheduleId = deterministicUuid("flight-t-3h")
            val futureDepartureId = deterministicUuid("flight-departure")

            val dao = database.reminderScheduleDao()
            dao.upsertReminder(
                ReminderEntity(
                    reminderId = reminderId,
                    reminderType = ReminderType.TRAVEL.name,
                    title = "IndiGo 6E-204",
                    providerName = "IndiGo",
                    eventEpochMillis = now + 3L * 60L * 60L * 1_000L,
                    status = ReminderStatus.ACTIVE.name,
                    createdAtEpochMillis = now - 86_400_000L,
                    updatedAtEpochMillis = now - 1_000L,
                ),
            )
            dao.upsertSchedules(
                listOf(
                    ReminderScheduleEntity(
                        scheduleId = pastScheduleId,
                        reminderId = reminderId,
                        triggerEpochMillis = now - 21L * 60L * 60L * 1_000L,
                        exactAlarmGranted = true,
                        firedAtEpochMillis = now - 21L * 60L * 60L * 1_000L,
                        createdAtEpochMillis = now - 86_400_000L,
                        updatedAtEpochMillis = now - 21L * 60L * 60L * 1_000L,
                    ),
                    ReminderScheduleEntity(
                        scheduleId = recentFiredScheduleId,
                        reminderId = reminderId,
                        triggerEpochMillis = now - 10_000L,
                        exactAlarmGranted = true,
                        firedAtEpochMillis = now - 5_000L,
                        createdAtEpochMillis = now - 86_400_000L,
                        updatedAtEpochMillis = now - 5_000L,
                    ),
                    ReminderScheduleEntity(
                        scheduleId = futureDepartureId,
                        reminderId = reminderId,
                        triggerEpochMillis = now + 3L * 60L * 60L * 1_000L,
                        exactAlarmGranted = true,
                        firedAtEpochMillis = null,
                        createdAtEpochMillis = now - 86_400_000L,
                        updatedAtEpochMillis = now - 86_400_000L,
                    ),
                ),
            )

            coordinator.snoozeReminder(
                reminderId = reminderId,
                snoozeDurationMillis = 30L * 60L * 1_000L,
                nowEpochMillis = now,
            )

            val schedulesById = dao.getReminderWithSchedules(reminderId)!!.schedules.associateBy { it.scheduleId }
            assertNotNull(schedulesById.getValue(pastScheduleId).firedAtEpochMillis)
            assertNull(schedulesById.getValue(recentFiredScheduleId).firedAtEpochMillis)
            assertEquals(now + 30L * 60L * 1_000L, schedulesById.getValue(recentFiredScheduleId).snoozedUntilMillis)
            assertNull(schedulesById.getValue(futureDepartureId).snoozedUntilMillis)
            assertEquals(now + 3L * 60L * 60L * 1_000L, schedulesById.getValue(futureDepartureId).triggerEpochMillis)
        }

    @Test
    fun `NotificationActionReceiver handles ACTION_DELETE_MESSAGE for non-OTP message without touching clipboard`() =
        runTest {
            val dao = database.vaultTrashDao()
            val provider = AospSimulatingTelephonyProvider(File(tempAttachmentDir, "provider_mms_parts").apply { mkdirs() })
            val smsProviderId =
                provider.seedSms(
                    address = "+919800001234",
                    body = "Are we still on for lunch?",
                )
            val metaId =
                dao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 77L,
                        address = "+919800001234",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = smsProviderId,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = 10_000L,
                        isRead = false,
                        displayTitle = "Asha",
                        previewSummary = "Are we still on for lunch?",
                        createdAtMillis = 10_000L,
                        updatedAtMillis = 10_000L,
                    ),
                )
            val crypto = TinkStreamingAttachmentCrypto(tempAttachmentDir, EphemeralAesGcmKeyWrapper())
            val stateMachine = VaultTrashStateMachine(dao = dao, providerGateway = provider, attachmentCrypto = crypto)
            val sorter = FakeBackgroundInboxSorter()
            val dispatcher = RecordingNotificationDispatcher()
            val threadRepo = FakeThreadRepository()

            val receiver =
                NotificationActionReceiver(
                    threadRepositoryOverride = threadRepo,
                    notificationDispatcherOverride = dispatcher,
                    vaultAuthSessionManagerOverride = unlockedAuthManager(),
                    asyncDispatcher = UnconfinedTestDispatcher(testScheduler),
                    vaultTrashDaoOverride = dao,
                    vaultTrashStateMachineOverride = stateMachine,
                    backgroundInboxSorterOverride = sorter,
                    userUnlockedOverride = { true },
                )

            val clipboard = context.getSystemService(ClipboardManager::class.java)!!
            clipboard.clearPrimaryClip()

            val intent =
                Intent(NotificationActionReceiver.ACTION_DELETE_MESSAGE).apply {
                    putExtra(NotificationActionContract.EXTRA_MESSAGE_URI, "content://sms/inbox/$smsProviderId")
                    putExtra(NotificationActionContract.EXTRA_SENDER, "+919800001234")
                    putExtra(NotificationActionContract.EXTRA_THREAD_ID, 77L)
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 4444)
                }

            receiver.onReceive(context, intent)
            receiver.lastAsyncJob?.join()

            assertEquals(MessageStorageState.TRASH_OWNED, dao.getMessageMetaById(metaId)?.storageState)
            assertEquals(listOf(4444), dispatcher.cancelledNotificationIds)
            assertEquals(listOf(77L), threadRepo.markedReadThreadIds)
            assertTrue(sorter.refreshCount > 0)
            assertFalse(clipboard.hasPrimaryClip())
        }

    @Test
    @Suppress("LongMethod")
    fun `group MMS notification suppresses inline reply and NotificationActionReceiver blocks group reply as 1-to-1 SMS`() =
        runTest {
            // 1. Group MMS participant detection
            assertTrue(
                isGroupMmsParticipantSet(
                    senderAddress = "+15550001111",
                    recipientAddresses = listOf("+15550002222", "+15550003333"),
                ),
            )
            assertFalse(
                isGroupMmsParticipantSet(
                    senderAddress = "+15550001111",
                    recipientAddresses = listOf("+15550002222"),
                ),
            )
            assertTrue(
                isGroupMmsParticipantSet(
                    senderAddress = "+15550001111",
                    recipientAddresses = listOf("+15550009999", "+15550002222"),
                    selfNumbers = listOf("+15550009999"),
                ),
            )

            // 2. InboundMessagePostPersistenceCoordinator suppresses inline reply on group MMS notification
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = MessageNotificationPrivacyFilter(database.vaultTrashDao()),
                )
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = FakeBackgroundInboxSorter(),
                    notificationAllowPredicate = { _, _, _ -> true },
                    isUserUnlocked = { true },
                )
            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 888L),
                    senderAddress = "+15550001111",
                    subject = "Weekend Trip",
                    previewText = "See you at 8am",
                    retryableDownloadPending = false,
                    subId = 1,
                    threadId = 88L,
                    receivedAtEpochMs = 1_766_300_000_000L,
                    isGroupThread = true,
                ),
            )
            val notificationManager = context.getSystemService(NotificationManager::class.java)!!
            val posted = shadowOf(notificationManager).allNotifications
            val groupNotification =
                posted.firstOrNull { notif ->
                    notif.actions?.any { action ->
                        shadowOf(action.actionIntent).savedIntent.action == NotificationActionContract.ACTION_MARK_AS_READ
                    } == true
                }
            assertNotNull("Expected group MMS notification to be posted", groupNotification)
            val replyActions =
                groupNotification!!
                    .actions
                    .orEmpty()
                    .filter { action ->
                        shadowOf(action.actionIntent).savedIntent.action == NotificationActionContract.ACTION_REPLY
                    }
            assertTrue("Group MMS notification must not attach inline Reply action", replyActions.isEmpty())

            // 3. NotificationActionReceiver guards ACTION_REPLY for group MMS threads (both by extra and by participants)
            val sentCount = CopyOnWriteArrayList<String>()
            val stubTransport =
                object : SmsTransportGateway {
                    override fun sendTextSms(
                        subId: Int,
                        destinationAddress: String,
                        body: String,
                        sentIntent: android.app.PendingIntent?,
                    ) {
                        sentCount.add(destinationAddress)
                    }

                    override fun sendTextSms(
                        subId: Int,
                        destinationAddress: String,
                        body: String,
                        sentIntentFactory: (partIndex: Int, totalParts: Int) -> android.app.PendingIntent?,
                    ) {
                        sentCount.add(destinationAddress)
                    }

                    override fun downloadMultimediaMessage(
                        subId: Int,
                        contentLocation: String,
                        destinationContentUri: Uri,
                        downloadedIntent: android.app.PendingIntent?,
                    ) = Unit
                }
            val recordingDispatcher = RecordingNotificationDispatcher()
            val outboundHandler =
                OutboundSmsCustodyHandler(
                    context = context,
                    smsTransportGateway = stubTransport,
                    notificationDispatcher = recordingDispatcher,
                    backgroundInboxSorter = FakeBackgroundInboxSorter(),
                )
            val groupThreadRepo =
                FakeThreadRepository(
                    participantsByThreadId = mapOf(88L to listOf("+15550001111", "+15550002222", "+15550009999")),
                )
            val activeSimProvider =
                object : ActiveSimProvider {
                    override fun hasReadPhoneStatePermission(): Boolean = true

                    override fun getActiveSims(): List<ActiveSimSlot> =
                        listOf(
                            ActiveSimSlot(
                                subscriptionId = 1,
                                simSlotIndex = 0,
                                carrierName = "Jio",
                                displayName = "Jio",
                                phoneNumber = "+15550009999",
                            ),
                        )

                    override fun getDefaultSmsSubscriptionId(): Int = 1
                }
            val receiver =
                NotificationActionReceiver(
                    outboundSmsHandlerOverride = outboundHandler,
                    threadRepositoryOverride = groupThreadRepo,
                    notificationDispatcherOverride = recordingDispatcher,
                    vaultAuthSessionManagerOverride = unlockedAuthManager(),
                    asyncDispatcher = UnconfinedTestDispatcher(testScheduler),
                    contactsResolverOverride = EmptyContactsResolver,
                    userUnlockedOverride = { true },
                    activeSimProviderOverride = activeSimProvider,
                )

            // Guard A: EXTRA_IS_GROUP_THREAD = true
            val intentWithExtra =
                Intent(NotificationActionContract.ACTION_REPLY).apply {
                    putExtra(NotificationActionContract.EXTRA_SENDER, "+15550001111")
                    putExtra(NotificationActionContract.EXTRA_THREAD_ID, 88L)
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 5501)
                    putExtra(NotificationActionReceiver.EXTRA_IS_GROUP_THREAD, true)
                }
            RemoteInput.addResultsToIntent(
                arrayOf(RemoteInput.Builder(NotificationActionContract.KEY_TEXT_REPLY).build()),
                intentWithExtra,
                Bundle().apply { putCharSequence(NotificationActionContract.KEY_TEXT_REPLY, "On my way") },
            )
            receiver.onReceive(context, intentWithExtra)
            receiver.lastAsyncJob?.join()

            // Guard B: Thread participants indicate group MMS even without EXTRA_IS_GROUP_THREAD
            val intentWithoutExtra =
                Intent(NotificationActionContract.ACTION_REPLY).apply {
                    putExtra(NotificationActionContract.EXTRA_SENDER, "+15550001111")
                    putExtra(NotificationActionContract.EXTRA_THREAD_ID, 88L)
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 5502)
                }
            RemoteInput.addResultsToIntent(
                arrayOf(RemoteInput.Builder(NotificationActionContract.KEY_TEXT_REPLY).build()),
                intentWithoutExtra,
                Bundle().apply { putCharSequence(NotificationActionContract.KEY_TEXT_REPLY, "Me too") },
            )
            receiver.onReceive(context, intentWithoutExtra)
            receiver.lastAsyncJob?.join()

            assertTrue("Group MMS reply must never be misrouted as 1:1 SMS", sentCount.isEmpty())
            assertEquals(listOf(5501, 5502), recordingDispatcher.cancelledNotificationIds)
        }

    @Test
    fun `BackgroundInboxSorter, ContactsResolver, and TelephonyTimeFormatters cache DateTimeFormatter and Regex`() {
        val usTimeFirst = ContentResolverTelephonyInboxThreadLoader.timeOnlyFormatter(Locale.US)
        val usTimeSecond = ContentResolverTelephonyInboxThreadLoader.timeOnlyFormatter(Locale.US)
        val ukTime = ContentResolverTelephonyInboxThreadLoader.timeOnlyFormatter(Locale.UK)
        assertSame(usTimeFirst, usTimeSecond)
        assertNotSame(usTimeFirst, ukTime)

        val usDayFirst = ContentResolverTelephonyInboxThreadLoader.dayMonthFormatter(Locale.US)
        val usDaySecond = ContentResolverTelephonyInboxThreadLoader.dayMonthFormatter(Locale.US)
        assertSame(usDayFirst, usDaySecond)

        assertSame(
            TelephonyTimeFormatters.timeOnlyFormatter(Locale.US),
            TelephonyTimeFormatters.timeOnlyFormatter(Locale.US),
        )
        assertSame(
            TelephonyTimeFormatters.dateTimeFormatter(Locale.US),
            TelephonyTimeFormatters.dateTimeFormatter(Locale.US),
        )

        assertEquals("AS", ContactSummary.computeContactInitials("Aarav Sharma"))
        assertEquals("AD", ContentResolverTelephonyInboxThreadLoader.computeAvatarInitials("AD-AIRTEL-S"))
        assertEquals("AS", ContentResolverTelephonyInboxThreadLoader.computeAvatarInitials("Aarav_Sharma"))
    }

    @Test
    fun `ActiveSimProvider exposes per-SIM icon tint highlight color and metadata with safe defaults`() {
        val subscriptionManager = app.getSystemService(SubscriptionManager::class.java)!!
        val provider = AndroidActiveSimProvider(app)
        val customTint = 0xFFE91E63.toInt()
        val sub1: SubscriptionInfo =
            ShadowSubscriptionManager.SubscriptionInfoBuilder
                .newBuilder()
                .setId(101)
                .setSimSlotIndex(0)
                .setCarrierName("Jio")
                .setDisplayName("Personal")
                .setIconTint(customTint)
                .setCountryIso("in")
                .buildSubscriptionInfo()
        val sub2: SubscriptionInfo =
            ShadowSubscriptionManager.SubscriptionInfoBuilder
                .newBuilder()
                .setId(202)
                .setSimSlotIndex(1)
                .setCarrierName("Airtel")
                .setDisplayName("Work")
                .setIconTint(0)
                .setCountryIso("us")
                .buildSubscriptionInfo()

        shadowOf(subscriptionManager).setActiveSubscriptionInfos(sub1, sub2)

        val sims = provider.getActiveSims()
        assertEquals(2, sims.size)
        assertEquals(customTint, sims[0].iconTintArgb)
        assertEquals(customTint, sims[0].highlightColorArgb)
        assertEquals("IN", sims[0].countryIso)

        // Zero iconTint falls back to deterministic per-slot default color
        assertNull(sims[1].iconTintArgb)
        assertEquals(ActiveSimSlot.DEFAULT_SIM_2_COLOR_ARGB, sims[1].highlightColorArgb)
        assertEquals("US", sims[1].countryIso)

        assertEquals(customTint, provider.findSimBySubscriptionId(101)?.highlightColorArgb)
        assertEquals(ActiveSimSlot.DEFAULT_SIM_2_COLOR_ARGB, provider.findSimBySubscriptionId(202)?.highlightColorArgb)
        assertNull(provider.findSimBySubscriptionId(999)?.highlightColorArgb)

        // Backward-compatible constructor defaults
        val legacySlot = ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, carrierName = "Jio", displayName = "Jio")
        assertNull(legacySlot.iconTintArgb)
        assertNull(legacySlot.countryIso)
        assertFalse(legacySlot.isEmbedded)
        assertEquals(ActiveSimSlot.DEFAULT_SIM_1_COLOR_ARGB, legacySlot.highlightColorArgb)
    }

    private fun createScheduleCoordinator(testScheduler: TestCoroutineScheduler): DirectBootScheduleCoordinator =
        DirectBootScheduleCoordinator(
            context = context,
            directBootIndexStore = directBootIndexStore,
            notificationHelper = scheduleNotificationHelper,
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
            reminderDaoProvider = Provider<ReminderScheduleDao> { database.reminderScheduleDao() },
            ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
            radioDispatcherProvider = Provider<ScheduledSmsRadioDispatcher> { error("Unexpected radio dispatch") },
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )

    private fun unlockedAuthManager(): VaultAuthSessionManager = VaultAuthSessionManager()

    private fun deterministicUuid(seed: String): String = UUID.nameUUIDFromBytes(seed.toByteArray()).toString().lowercase()

    private class FakeBackgroundInboxSorter : BackgroundInboxSorter {
        var refreshCount: Int = 0
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.UpToDate(categorizedMessages = 0))

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit

        override fun requestDebouncedRefreshIfAuthorized() {
            refreshCount += 1
        }
    }

    private class RecordingNotificationDispatcher : SmsNotificationDispatcher {
        val cancelledNotificationIds = mutableListOf<Int>()

        override fun ensureChannelsRegistered() = Unit

        override fun notifyIncomingSms(
            messageUri: Uri?,
            sender: String,
            body: String,
            subId: Int,
            threadId: Long?,
        ) = Unit

        override fun notifyIncomingMms(
            mmsUri: Uri?,
            sender: String?,
            subject: String?,
            retryableDownloadPending: Boolean,
            subId: Int,
            threadId: Long?,
        ) = Unit

        override fun notifyFailedMessage(
            messageUri: Uri?,
            recipient: String,
        ) = Unit

        override fun cancelThreadNotification(notificationId: Int) {
            cancelledNotificationIds += notificationId
        }
    }

    private class FakeThreadRepository(
        private val participantsByThreadId: Map<Long, List<String>> = emptyMap(),
    ) : TelephonyThreadRepository {
        val markedReadThreadIds = mutableListOf<Long>()

        override suspend fun resolveThreadId(address: String): Long? = null

        override suspend fun loadMessagesForThread(
            threadId: Long,
            fallbackAddress: String?,
        ): List<ThreadSmsRecord> = emptyList()

        override suspend fun markThreadAsRead(
            threadId: Long,
            fallbackAddress: String?,
        ): Int {
            markedReadThreadIds += threadId
            return 1
        }

        override suspend fun loadThreadParticipants(threadId: Long): List<String> = participantsByThreadId[threadId].orEmpty()
    }
}
