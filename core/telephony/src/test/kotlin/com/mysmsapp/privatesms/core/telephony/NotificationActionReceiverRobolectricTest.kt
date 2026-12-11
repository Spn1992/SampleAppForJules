package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.BaseColumns
import android.provider.Telephony
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.AndroidSmsNotificationDispatcher
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.notifications.NotificationActionReceiver
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import java.io.File
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class NotificationActionReceiverRobolectricTest {

    private lateinit var context: Context
    private lateinit var smsProvider: NotificationActionTestSmsProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val app = context as Application
        shadowOf(app).grantPermissions(
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.READ_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.POST_NOTIFICATIONS,
        )
        smsProvider = Robolectric.setupContentProvider(NotificationActionTestSmsProvider::class.java, "sms")
    }

    @Test
    fun `inline Reply action sends SMS on original subId via OutboundSmsCustodyHandler and appends to MessagingStyle`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val notifications = AndroidSmsNotificationDispatcher(context)
        val recordedSends = mutableListOf<Triple<Int, String, String>>()
        val fakeGateway = object : SmsTransportGateway {
            override fun sendTextSms(
                subId: Int,
                destinationAddress: String,
                body: String,
                sentIntent: PendingIntent?,
            ) {
                recordedSends += Triple(subId, destinationAddress, body)
            }

            override fun sendTextSms(
                subId: Int,
                destinationAddress: String,
                body: String,
                sentIntentFactory: (partIndex: Int, totalParts: Int) -> PendingIntent?,
            ) {
                recordedSends += Triple(subId, destinationAddress, body)
            }

            override fun downloadMultimediaMessage(
                subId: Int,
                contentLocation: String,
                destinationContentUri: Uri,
                downloadedIntent: PendingIntent?,
            ) = Unit
        }
        val store = CompletedOnboardingStoreStub()
        val roleController = RoleHeldControllerStub()
        val guard = TelephonyAccessGuard(store, roleController)
        val sorter = DefaultBackgroundInboxSorter(
            onboardingStateStore = store,
            smsRoleController = roleController,
            accessGuard = guard,
            inboxCounter = ContentResolverTelephonyInboxCounter(context, guard),
            ioDispatcher = dispatcher,
        )
        val outboundHandler = OutboundSmsCustodyHandler(
            context = context,
            smsTransportGateway = fakeGateway,
            notificationDispatcher = notifications,
            backgroundInboxSorter = sorter,
        )
        val threadRepo = AndroidTelephonyThreadRepository(
            context = context,
            accessGuard = guard,
            backgroundInboxSorter = sorter,
            ioDispatcher = dispatcher,
        )

        // Post initial incoming SMS notification
        notifications.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/10"),
            sender = "+919876543210",
            body = "Are we still on for lunch?",
            subId = 2,
            threadId = 21L,
        )
        val notifManager = context.getSystemService(NotificationManager::class.java)!!
        val initialNotif = notifManager.activeNotifications.first {
            it.id != NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID
        }
        val notifId = initialNotif.id

        // Simulate RemoteInput reply broadcast
        val replyIntent = Intent(NotificationActionContract.ACTION_REPLY).apply {
            putExtra(NotificationActionContract.EXTRA_SENDER, "+919876543210")
            putExtra(NotificationActionContract.EXTRA_THREAD_ID, 21L)
            putExtra(NotificationActionContract.EXTRA_SUB_ID, 2)
            putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, notifId)
        }
        val remoteInputBundle = Bundle().apply {
            putCharSequence(NotificationActionContract.KEY_TEXT_REPLY, "Yes, see you at 1pm!")
        }
        RemoteInput.addResultsToIntent(
            arrayOf(RemoteInput.Builder(NotificationActionContract.KEY_TEXT_REPLY).build()),
            replyIntent,
            remoteInputBundle,
        )

        val receiver = NotificationActionReceiver(
            outboundSmsHandlerOverride = outboundHandler,
            threadRepositoryOverride = threadRepo,
            notificationDispatcherOverride = notifications,
            asyncDispatcher = dispatcher,
        )
        receiver.onReceive(context, replyIntent)
        receiver.lastAsyncJob?.join()

        assertEquals(1, recordedSends.size)
        assertEquals(Triple(2, "+919876543210", "Yes, see you at 1pm!"), recordedSends.single())

        // Verify updated MessagingStyle includes both incoming message and inline reply
        val updatedNotif = notifManager.activeNotifications.first { it.id == notifId }.notification
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(updatedNotif)
        assertNotNull(style)
        assertEquals(2, style!!.messages.size)
        assertEquals("Are we still on for lunch?", style.messages[0].text.toString())
        assertEquals("Yes, see you at 1pm!", style.messages[1].text.toString())
    }

    @Test
    fun `whitespace-only inline Reply does not send SMS and cancels notification to clear RemoteInput spinner`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val notifications = AndroidSmsNotificationDispatcher(context)
        val recordedSends = mutableListOf<Triple<Int, String, String>>()
        val fakeGateway = object : SmsTransportGateway {
            override fun sendTextSms(
                subId: Int,
                destinationAddress: String,
                body: String,
                sentIntent: PendingIntent?,
            ) {
                recordedSends += Triple(subId, destinationAddress, body)
            }

            override fun sendTextSms(
                subId: Int,
                destinationAddress: String,
                body: String,
                sentIntentFactory: (partIndex: Int, totalParts: Int) -> PendingIntent?,
            ) {
                recordedSends += Triple(subId, destinationAddress, body)
            }

            override fun downloadMultimediaMessage(
                subId: Int,
                contentLocation: String,
                destinationContentUri: Uri,
                downloadedIntent: PendingIntent?,
            ) = Unit
        }
        val store = CompletedOnboardingStoreStub()
        val roleController = RoleHeldControllerStub()
        val guard = TelephonyAccessGuard(store, roleController)
        val sorter = DefaultBackgroundInboxSorter(
            onboardingStateStore = store,
            smsRoleController = roleController,
            accessGuard = guard,
            inboxCounter = ContentResolverTelephonyInboxCounter(context, guard),
            ioDispatcher = dispatcher,
        )
        val outboundHandler = OutboundSmsCustodyHandler(
            context = context,
            smsTransportGateway = fakeGateway,
            notificationDispatcher = notifications,
            backgroundInboxSorter = sorter,
        )

        notifications.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/11"),
            sender = "+919876543210",
            body = "Hello there",
            subId = 2,
            threadId = 22L,
        )
        val notifManager = context.getSystemService(NotificationManager::class.java)!!
        val childNotif = notifManager.activeNotifications.first {
            it.id != NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID
        }
        assertEquals(2, notifManager.activeNotifications.size)

        val replyIntent = Intent(NotificationActionContract.ACTION_REPLY).apply {
            putExtra(NotificationActionContract.EXTRA_SENDER, "+919876543210")
            putExtra(NotificationActionContract.EXTRA_THREAD_ID, 22L)
            putExtra(NotificationActionContract.EXTRA_SUB_ID, 2)
            putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, childNotif.id)
        }
        val remoteInputBundle = Bundle().apply {
            putCharSequence(NotificationActionContract.KEY_TEXT_REPLY, "   \t\n  ")
        }
        RemoteInput.addResultsToIntent(
            arrayOf(RemoteInput.Builder(NotificationActionContract.KEY_TEXT_REPLY).build()),
            replyIntent,
            remoteInputBundle,
        )

        val receiver = NotificationActionReceiver(
            outboundSmsHandlerOverride = outboundHandler,
            notificationDispatcherOverride = notifications,
            asyncDispatcher = dispatcher,
        )
        receiver.onReceive(context, replyIntent)
        receiver.lastAsyncJob?.join()

        assertTrue("Whitespace-only inline reply must not send an SMS", recordedSends.isEmpty())
        assertEquals(
            "Whitespace-only inline reply must cancel notification and empty group summary to clear spinner",
            0,
            notifManager.activeNotifications.size,
        )
    }

    @Test
    fun `Mark as read action updates unread SMS rows and cancels notification and empty group summary`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val notifications = AndroidSmsNotificationDispatcher(context)
        val store = CompletedOnboardingStoreStub()
        val roleController = RoleHeldControllerStub()
        val guard = TelephonyAccessGuard(store, roleController)
        val sorter = DefaultBackgroundInboxSorter(
            onboardingStateStore = store,
            smsRoleController = roleController,
            accessGuard = guard,
            inboxCounter = ContentResolverTelephonyInboxCounter(context, guard),
            ioDispatcher = dispatcher,
        )
        val threadRepo = AndroidTelephonyThreadRepository(
            context = context,
            accessGuard = guard,
            backgroundInboxSorter = sorter,
            ioDispatcher = dispatcher,
        )

        smsProvider.insertUnreadInboxRow(threadId = 31L, address = "+919900112233", body = "Unread message")

        notifications.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/31"),
            sender = "+919900112233",
            body = "Unread message",
            subId = 1,
            threadId = 31L,
        )
        val notifManager = context.getSystemService(NotificationManager::class.java)!!
        val childNotif = notifManager.activeNotifications.first {
            it.id != NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID
        }
        assertEquals(2, notifManager.activeNotifications.size)

        val markReadIntent = Intent(NotificationActionContract.ACTION_MARK_AS_READ).apply {
            putExtra(NotificationActionContract.EXTRA_THREAD_ID, 31L)
            putExtra(NotificationActionContract.EXTRA_SENDER, "+919900112233")
            putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, childNotif.id)
        }
        val receiver = NotificationActionReceiver(
            threadRepositoryOverride = threadRepo,
            notificationDispatcherOverride = notifications,
            asyncDispatcher = dispatcher,
        )
        receiver.onReceive(context, markReadIntent)
        receiver.lastAsyncJob?.join()

        assertEquals(0, smsProvider.unreadCountForThread(31L))
        assertEquals(
            "Cancelling the last child notification must also cancel the empty group summary",
            0,
            notifManager.activeNotifications.size,
        )
    }

    @Test
    fun `Copy OTP action sets ClipDescription EXTRA_IS_SENSITIVE on API 33+, does not log OTP, marks thread read, and cancels notification`() = runTest {
        ShadowLog.clear()
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val notifications = AndroidSmsNotificationDispatcher(context)
        val store = CompletedOnboardingStoreStub()
        val roleController = RoleHeldControllerStub()
        val guard = TelephonyAccessGuard(store, roleController)
        val sorter = DefaultBackgroundInboxSorter(
            onboardingStateStore = store,
            smsRoleController = roleController,
            accessGuard = guard,
            inboxCounter = ContentResolverTelephonyInboxCounter(context, guard),
            ioDispatcher = dispatcher,
        )
        val threadRepo = AndroidTelephonyThreadRepository(
            context = context,
            accessGuard = guard,
            backgroundInboxSorter = sorter,
            ioDispatcher = dispatcher,
        )

        smsProvider.insertUnreadInboxRow(
            threadId = 44L,
            address = "AD-HDFCBK-S",
            body = "Your verification code is 739104. Do not share.",
        )

        notifications.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/44"),
            sender = "AD-HDFCBK-S",
            body = "Your verification code is 739104. Do not share.",
            subId = 1,
            threadId = 44L,
        )
        val notifManager = context.getSystemService(NotificationManager::class.java)!!
        val childNotif = notifManager.activeNotifications.first {
            it.id != NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID
        }

        val copyOtpIntent = Intent(NotificationActionContract.ACTION_COPY_OTP).apply {
            putExtra(NotificationActionContract.EXTRA_OTP_CODE, "739104")
            putExtra(NotificationActionContract.EXTRA_THREAD_ID, 44L)
            putExtra(NotificationActionContract.EXTRA_SENDER, "AD-HDFCBK-S")
            putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, childNotif.id)
        }
        val receiver = NotificationActionReceiver(
            threadRepositoryOverride = threadRepo,
            notificationDispatcherOverride = notifications,
            asyncDispatcher = dispatcher,
        )
        receiver.onReceive(context, copyOtpIntent)
        receiver.lastAsyncJob?.join()

        val clipboard = context.getSystemService(ClipboardManager::class.java)!!
        val primaryClip = clipboard.primaryClip
        assertNotNull("Expected OTP clip on clipboard", primaryClip)
        assertEquals("739104", primaryClip!!.getItemAt(0).text.toString())
        assertTrue(
            "Copy OTP must mark clip with ClipDescription.EXTRA_IS_SENSITIVE on API 33+",
            primaryClip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true,
        )

        // Verify OTP value is never logged via Android Log / Robolectric ShadowLog
        assertFalse(
            "OTP value must never appear in log output",
            ShadowLog.getLogs().any { logItem ->
                logItem.msg.orEmpty().contains("739104") ||
                    logItem.tag.orEmpty().contains("739104") ||
                    logItem.throwable?.stackTraceToString().orEmpty().contains("739104")
            },
        )

        assertEquals(0, smsProvider.unreadCountForThread(44L))
        assertEquals(0, notifManager.activeNotifications.size)
    }

    @Test
    fun `Copy and Delete OTP sets sensitive clipboard, moves message to Recycle Bin via VaultTrashStateMachine, and cancels notification`() = runTest {
        ShadowLog.clear()
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val notifications = AndroidSmsNotificationDispatcher(context)
        val store = CompletedOnboardingStoreStub()
        val roleController = RoleHeldControllerStub()
        val guard = TelephonyAccessGuard(store, roleController)
        val sorter = DefaultBackgroundInboxSorter(
            onboardingStateStore = store,
            smsRoleController = roleController,
            accessGuard = guard,
            inboxCounter = ContentResolverTelephonyInboxCounter(context, guard),
            ioDispatcher = dispatcher,
        )
        val threadRepo = AndroidTelephonyThreadRepository(
            context = context,
            accessGuard = guard,
            backgroundInboxSorter = sorter,
            ioDispatcher = dispatcher,
        )

        val db = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.vaultTrashDao()
            val providerPartsDir = File(context.cacheDir, "otp_provider_parts_${UUID.randomUUID()}").apply { mkdirs() }
            val fakeProviderGateway = AospSimulatingTelephonyProvider(providerPartsDir)
            val providerId = fakeProviderGateway.seedSms(
                address = "VM-HDFCBK-T",
                body = "Your OTP is 482916",
            )
            val metaId = dao.insertMessageMeta(
                MessageMetaEntity(
                    protocol = MessageProtocol.SMS,
                    providerMessageId = providerId,
                    threadId = 55L,
                    address = "VM-HDFCBK-T",
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = 1_730_000_000_000L,
                    isRead = false,
                    displayTitle = "VM-HDFCBK-T",
                    previewSummary = "Your OTP is 482916",
                    createdAtMillis = 1_730_000_000_000L,
                    updatedAtMillis = 1_730_000_000_000L,
                ),
            )

            val cryptoDir = File(context.cacheDir, "otp_trash_test_${UUID.randomUUID()}").apply { mkdirs() }
            val crypto = TinkStreamingAttachmentCrypto(cryptoDir, EphemeralAesGcmKeyWrapper())
            val stateMachine = VaultTrashStateMachine(
                dao = dao,
                providerGateway = fakeProviderGateway,
                attachmentCrypto = crypto,
            )

            val messageUri = Uri.parse("content://sms/inbox/$providerId")
            notifications.notifyIncomingSms(
                messageUri = messageUri,
                sender = "VM-HDFCBK-T",
                body = "Your OTP is 482916",
                subId = 1,
                threadId = 55L,
            )
            val notifManager = context.getSystemService(NotificationManager::class.java)!!
            val childNotif = notifManager.activeNotifications.first {
                it.id != NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID
            }

            val intent = Intent(NotificationActionContract.ACTION_COPY_AND_DELETE_OTP).apply {
                putExtra(NotificationActionContract.EXTRA_OTP_CODE, "482916")
                putExtra(NotificationActionContract.EXTRA_THREAD_ID, 55L)
                putExtra(NotificationActionContract.EXTRA_SENDER, "VM-HDFCBK-T")
                putExtra(NotificationActionContract.EXTRA_MESSAGE_URI, messageUri.toString())
                putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, childNotif.id)
            }
            val receiver = NotificationActionReceiver(
                threadRepositoryOverride = threadRepo,
                notificationDispatcherOverride = notifications,
                vaultTrashStateMachineOverride = stateMachine,
                vaultTrashDaoOverride = dao,
                asyncDispatcher = dispatcher,
            )
            receiver.onReceive(context, intent)
            receiver.lastAsyncJob?.join()

            val clipboard = context.getSystemService(ClipboardManager::class.java)!!
            val primaryClip = clipboard.primaryClip
            assertNotNull(primaryClip)
            assertEquals("482916", primaryClip!!.getItemAt(0).text.toString())
            assertTrue(primaryClip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true)

            val updatedMeta = dao.getMessageMetaById(metaId)
            assertNotNull(updatedMeta)
            assertEquals(MessageStorageState.TRASH_OWNED, updatedMeta!!.storageState)
            assertEquals(0, fakeProviderGateway.currentSmsCount())
            assertEquals(0, notifManager.activeNotifications.size)

            assertFalse(
                ShadowLog.getLogs().any { it.msg.orEmpty().contains("482916") },
            )
        } finally {
            db.close()
        }
    }

    @Test
    fun `Block sender action persists ALL_NON_OTP SPAM rule in ScopedMoveRuleDao and cancels notification`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val notifications = AndroidSmsNotificationDispatcher(context)
        val store = CompletedOnboardingStoreStub()
        val roleController = RoleHeldControllerStub()
        val guard = TelephonyAccessGuard(store, roleController)
        val sorter = DefaultBackgroundInboxSorter(
            onboardingStateStore = store,
            smsRoleController = roleController,
            accessGuard = guard,
            inboxCounter = ContentResolverTelephonyInboxCounter(context, guard),
            ioDispatcher = dispatcher,
        )
        val threadRepo = AndroidTelephonyThreadRepository(
            context = context,
            accessGuard = guard,
            backgroundInboxSorter = sorter,
            ioDispatcher = dispatcher,
        )

        val db = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            notifications.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/88"),
                sender = "AD-SPAMMR-P",
                body = "Win a prize today!",
                subId = 1,
                threadId = 88L,
            )
            val notifManager = context.getSystemService(NotificationManager::class.java)!!
            val childNotif = notifManager.activeNotifications.first {
                it.id != NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID
            }

            val blockIntent = Intent(NotificationActionContract.ACTION_BLOCK_SENDER).apply {
                putExtra(NotificationActionContract.EXTRA_SENDER, "AD-SPAMMR-P")
                putExtra(NotificationActionContract.EXTRA_THREAD_ID, 88L)
                putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, childNotif.id)
            }
            val receiver = NotificationActionReceiver(
                threadRepositoryOverride = threadRepo,
                notificationDispatcherOverride = notifications,
                scopedMoveRuleDaoOverride = db.scopedMoveRuleDao(),
                asyncDispatcher = dispatcher,
            )
            receiver.onReceive(context, blockIntent)
            receiver.lastAsyncJob?.join()

            val rules = db.scopedMoveRuleDao().getAllRules()
            assertEquals(1, rules.size)
            assertEquals(RuleScope.ALL_NON_OTP.name, rules.single().scope)
            assertEquals(SmsCategory.SPAM.name, rules.single().targetCategory)
            assertEquals("AD-SPAMMR-P", rules.single().normalizedSender)
            assertEquals(0, notifManager.activeNotifications.size)
        } finally {
            db.close()
        }
    }

    @Test
    fun `Reminder Snooze and Mark done actions update reminder schedule and cancel reminder notification`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val db = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val helper = ScheduleNotificationHelper(context)
            val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val indexStore = DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider = object : DirectBootWrappingKeyProvider {
                    override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                },
            )
            val coordinator = DirectBootScheduleCoordinator(
                context = context,
                directBootIndexStore = indexStore,
                notificationHelper = helper,
                exactAlarmCapability = object : ExactAlarmCapability {
                    override fun canScheduleExactAlarms(): Boolean = true
                    override fun createRequestExactAlarmIntent(): Intent = Intent()
                },
                userUnlockedChecker = object : UserUnlockedChecker {
                    override fun isUserUnlocked(): Boolean = true
                },
                fallbackWorkScheduler = object : FallbackWorkScheduler {
                    override fun scheduleInexactFallbackWork(uniqueKey: String, delayMillis: Long) = Unit
                    override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
                },
                reminderDaoProvider = Provider { db.reminderScheduleDao() },
                ledgerDaoProvider = Provider { db.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { error("Not needed in reminder test") },
            )

            val reminderId = UUID.randomUUID().toString()
            val scheduleId = UUID.randomUUID().toString()
            val initialTime = System.currentTimeMillis() + 60_000L
            coordinator.scheduleReminder(
                reminderId = reminderId,
                scheduleId = scheduleId,
                reminderType = ReminderType.BILL,
                title = "Pay Electricity Bill",
                eventEpochMillis = initialTime,
                triggerEpochMillis = initialTime,
            )
            helper.postHydratedReminderAlert(
                scheduleId = scheduleId,
                reminderType = ReminderType.BILL,
                title = "Pay Electricity Bill",
                subtitle = "Due today",
            )
            val notifManager = context.getSystemService(NotificationManager::class.java)!!
            val reminderNotifId = notifManager.activeNotifications.single().id

            val receiver = NotificationActionReceiver(
                scheduleCoordinatorOverride = coordinator,
                scheduleNotificationHelperOverride = helper,
                asyncDispatcher = dispatcher,
            )

            // 1. Snooze
            val snoozeIntent = Intent(NotificationActionContract.ACTION_REMINDER_SNOOZE).apply {
                putExtra(NotificationActionContract.EXTRA_REMINDER_SCHEDULE_ID, scheduleId)
                putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, reminderNotifId)
            }
            receiver.onReceive(context, snoozeIntent)
            receiver.lastAsyncJob?.join()

            val snoozedSchedule = db.reminderScheduleDao().getScheduleById(scheduleId)
            assertNotNull(snoozedSchedule?.snoozedUntilMillis)
            assertEquals(0, notifManager.activeNotifications.size)

            // 2. Mark done
            helper.postHydratedReminderAlert(
                scheduleId = scheduleId,
                reminderType = ReminderType.BILL,
                title = "Pay Electricity Bill",
                subtitle = "Due today",
            )
            val markDoneIntent = Intent(NotificationActionContract.ACTION_REMINDER_MARK_DONE).apply {
                putExtra(NotificationActionContract.EXTRA_REMINDER_SCHEDULE_ID, scheduleId)
                putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, reminderNotifId)
            }
            receiver.onReceive(context, markDoneIntent)
            receiver.lastAsyncJob?.join()

            val updatedReminder = db.reminderScheduleDao().getReminderWithSchedules(reminderId)?.reminder
            assertEquals(ReminderStatus.COMPLETED.name, updatedReminder?.status)
            assertEquals(0, notifManager.activeNotifications.size)
        } finally {
            db.close()
        }
    }

    private class CompletedOnboardingStoreStub : OnboardingStateStore {
        private val state = MutableStateFlow<OnboardingCompletionState>(OnboardingCompletionState.Completed)
        override val completionState: StateFlow<OnboardingCompletionState> = state
        override suspend fun markOnboardingCompleted() {
            state.value = OnboardingCompletionState.Completed
        }
        override suspend fun resetOnboarding() {
            state.value = OnboardingCompletionState.Incomplete
        }
    }

    private class RoleHeldControllerStub : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        override fun isSmsRoleAvailable(): Boolean = true
        override fun isSmsRoleHeld(): Boolean = true
        override fun isNotificationsPermissionGranted(): Boolean = true
        override fun createRequestSmsRoleIntent(): Intent = Intent()
        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }
}

class NotificationActionTestSmsProvider : ContentProvider() {
    private var nextId = 1L
    private val rows = mutableListOf<ContentValues>()

    fun insertUnreadInboxRow(threadId: Long, address: String, body: String): Long {
        val id = nextId++
        rows += ContentValues().apply {
            put(BaseColumns._ID, id)
            put(Telephony.Sms.THREAD_ID, threadId)
            put(Telephony.Sms.ADDRESS, address)
            put(Telephony.Sms.BODY, body)
            put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX)
            put(Telephony.Sms.READ, 0)
            put(Telephony.Sms.SEEN, 0)
            put(Telephony.Sms.DATE, System.currentTimeMillis())
        }
        return id
    }

    fun unreadCountForThread(threadId: Long): Int =
        rows.count {
            it.getAsLong(Telephony.Sms.THREAD_ID) == threadId &&
                it.getAsInteger(Telephony.Sms.READ) == 0
        }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val cols = projection ?: arrayOf(
            BaseColumns._ID,
            Telephony.Sms.THREAD_ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.TYPE,
            Telephony.Sms.READ,
            Telephony.Sms.SEEN,
            Telephony.Sms.DATE,
        )
        val cursor = MatrixCursor(cols)
        for (row in rows) {
            cursor.addRow(cols.map { col -> row.get(col) }.toTypedArray())
        }
        return cursor
    }

    override fun getType(uri: Uri): String = "vnd.android.cursor.dir/sms"

    override fun insert(uri: Uri, values: ContentValues?): Uri {
        val id = nextId++
        val copy = ContentValues(values ?: ContentValues()).apply {
            put(BaseColumns._ID, id)
        }
        rows += copy
        return ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, id)
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        if (values == null) return 0
        var updated = 0
        val targetThreadId = selectionArgs?.firstOrNull()?.toLongOrNull()
        val targetAddress = selectionArgs?.firstOrNull()
        for (row in rows) {
            val matches = when {
                selection?.contains(Telephony.Sms.THREAD_ID) == true && targetThreadId != null ->
                    row.getAsLong(Telephony.Sms.THREAD_ID) == targetThreadId &&
                        row.getAsInteger(Telephony.Sms.READ) == 0
                selection?.contains(Telephony.Sms.ADDRESS) == true && targetAddress != null ->
                    row.getAsString(Telephony.Sms.ADDRESS) == targetAddress &&
                        row.getAsInteger(Telephony.Sms.READ) == 0
                else -> true
            }
            if (matches) {
                row.putAll(values)
                updated++
            }
        }
        return updated
    }
}
