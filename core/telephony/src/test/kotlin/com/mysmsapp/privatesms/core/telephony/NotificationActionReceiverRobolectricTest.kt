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
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.notifications.AndroidSmsNotificationDispatcher
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.security.KeystoreVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.notifications.NotificationActionReceiver
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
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
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class NotificationActionReceiverRobolectricTest {
    private lateinit var context: Context
    private lateinit var smsProvider: NotificationActionTestSmsProvider
    private lateinit var privacyDb: PrivateSmsDatabase
    private lateinit var privacyFilter: MessageNotificationPrivacyFilter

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
        privacyDb =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        privacyFilter = MessageNotificationPrivacyFilter(privacyDb.vaultTrashDao())
    }

    @After
    fun tearDown() {
        privacyDb.close()
    }

    @Test
    fun `inline Reply action sends SMS on original subId via OutboundSmsCustodyHandler and appends to MessagingStyle`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val notifications = AndroidSmsNotificationDispatcher(context, privacyFilter)
            val recordedSends = mutableListOf<Triple<Int, String, String>>()
            val fakeGateway =
                object : SmsTransportGateway {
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
            val sorter =
                DefaultBackgroundInboxSorter(
                    onboardingStateStore = store,
                    smsRoleController = roleController,
                    accessGuard = guard,
                    inboxCounter = ContentResolverTelephonyInboxCounter(context, guard),
                    ioDispatcher = dispatcher,
                )
            val outboundHandler =
                OutboundSmsCustodyHandler(
                    context = context,
                    smsTransportGateway = fakeGateway,
                    notificationDispatcher = notifications,
                    backgroundInboxSorter = sorter,
                )
            val threadRepo =
                AndroidTelephonyThreadRepository(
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
            val initialNotif =
                notifManager.activeNotifications.first {
                    it.id != NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID
                }
            val notifId = initialNotif.id

            // Simulate RemoteInput reply broadcast
            val replyIntent =
                Intent(NotificationActionContract.ACTION_REPLY).apply {
                    putExtra(NotificationActionContract.EXTRA_SENDER, "+919876543210")
                    putExtra(NotificationActionContract.EXTRA_THREAD_ID, 21L)
                    putExtra(NotificationActionContract.EXTRA_SUB_ID, 2)
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, notifId)
                }
            val remoteInputBundle =
                Bundle().apply {
                    putCharSequence(NotificationActionContract.KEY_TEXT_REPLY, "Yes, see you at 1pm!")
                }
            RemoteInput.addResultsToIntent(
                arrayOf(RemoteInput.Builder(NotificationActionContract.KEY_TEXT_REPLY).build()),
                replyIntent,
                remoteInputBundle,
            )

            val receiver =
                NotificationActionReceiver(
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
    fun `whitespace-only inline Reply does not send SMS and cancels notification to clear RemoteInput spinner`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val notifications = AndroidSmsNotificationDispatcher(context, privacyFilter)
            val recordedSends = mutableListOf<Triple<Int, String, String>>()
            val fakeGateway =
                object : SmsTransportGateway {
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
            val sorter =
                DefaultBackgroundInboxSorter(
                    onboardingStateStore = store,
                    smsRoleController = roleController,
                    accessGuard = guard,
                    inboxCounter = ContentResolverTelephonyInboxCounter(context, guard),
                    ioDispatcher = dispatcher,
                )
            val outboundHandler =
                OutboundSmsCustodyHandler(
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
            val childNotif =
                notifManager.activeNotifications.first {
                    it.id != NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID
                }
            assertEquals(2, notifManager.activeNotifications.size)

            val replyIntent =
                Intent(NotificationActionContract.ACTION_REPLY).apply {
                    putExtra(NotificationActionContract.EXTRA_SENDER, "+919876543210")
                    putExtra(NotificationActionContract.EXTRA_THREAD_ID, 22L)
                    putExtra(NotificationActionContract.EXTRA_SUB_ID, 2)
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, childNotif.id)
                }
            val remoteInputBundle =
                Bundle().apply {
                    putCharSequence(NotificationActionContract.KEY_TEXT_REPLY, "   \t\n  ")
                }
            RemoteInput.addResultsToIntent(
                arrayOf(RemoteInput.Builder(NotificationActionContract.KEY_TEXT_REPLY).build()),
                replyIntent,
                remoteInputBundle,
            )

            val receiver =
                NotificationActionReceiver(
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
    fun `Mark as read action updates unread SMS rows and cancels notification and empty group summary`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val notifications = AndroidSmsNotificationDispatcher(context, privacyFilter)
            val store = CompletedOnboardingStoreStub()
            val roleController = RoleHeldControllerStub()
            val guard = TelephonyAccessGuard(store, roleController)
            val sorter =
                DefaultBackgroundInboxSorter(
                    onboardingStateStore = store,
                    smsRoleController = roleController,
                    accessGuard = guard,
                    inboxCounter = ContentResolverTelephonyInboxCounter(context, guard),
                    ioDispatcher = dispatcher,
                )
            val threadRepo =
                AndroidTelephonyThreadRepository(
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
            val childNotif =
                notifManager.activeNotifications.first {
                    it.id != NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID
                }
            assertEquals(2, notifManager.activeNotifications.size)

            val markReadIntent =
                Intent(NotificationActionContract.ACTION_MARK_AS_READ).apply {
                    putExtra(NotificationActionContract.EXTRA_THREAD_ID, 31L)
                    putExtra(NotificationActionContract.EXTRA_SENDER, "+919900112233")
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, childNotif.id)
                }
            val receiver =
                NotificationActionReceiver(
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
    @Suppress("ktlint:standard:max-line-length")
    fun `Copy OTP action sets ClipDescription EXTRA_IS_SENSITIVE on API 33+, does not log OTP, marks thread read, and cancels notification`() =
        runTest {
            ShadowLog.clear()
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val notifications = AndroidSmsNotificationDispatcher(context, privacyFilter)
            val store = CompletedOnboardingStoreStub()
            val roleController = RoleHeldControllerStub()
            val guard = TelephonyAccessGuard(store, roleController)
            val sorter =
                DefaultBackgroundInboxSorter(
                    onboardingStateStore = store,
                    smsRoleController = roleController,
                    accessGuard = guard,
                    inboxCounter = ContentResolverTelephonyInboxCounter(context, guard),
                    ioDispatcher = dispatcher,
                )
            val threadRepo =
                AndroidTelephonyThreadRepository(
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
            val childNotif =
                notifManager.activeNotifications.first {
                    it.id != NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID
                }

            val copyOtpIntent =
                Intent(NotificationActionContract.ACTION_COPY_OTP).apply {
                    putExtra(NotificationActionContract.EXTRA_OTP_CODE, "739104")
                    putExtra(NotificationActionContract.EXTRA_THREAD_ID, 44L)
                    putExtra(NotificationActionContract.EXTRA_SENDER, "AD-HDFCBK-S")
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, childNotif.id)
                }
            val receiver =
                NotificationActionReceiver(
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
                        logItem.throwable
                            ?.stackTraceToString()
                            .orEmpty()
                            .contains("739104")
                },
            )

            assertEquals(0, smsProvider.unreadCountForThread(44L))
            assertEquals(0, notifManager.activeNotifications.size)
        }

    @Test
    fun `whole-app lock blocks Reply, Copy OTP, and Mark as read without sending SMS, copying clipboard, or mutating read state`() =
        runTest {
            ShadowLog.clear()
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val auth =
                VaultAuthSessionManager().apply {
                    setAppLockEnabled(true)
                    lockSession()
                }
            val notifications = AndroidSmsNotificationDispatcher(context, auth)
            val recordedSends = mutableListOf<Triple<Int, String, String>>()
            val (outboundHandler, threadRepo) = buildTestCustodyDependencies(dispatcher, notifications, recordedSends)
            smsProvider.insertUnreadInboxRow(threadId = 77L, address = "+15550100001", body = "Your code is 123456")

            val receiver =
                NotificationActionReceiver(outboundHandler, threadRepo, notifications, auth, dispatcher)
            val replyIntent = buildLockedReplyIntent("+15550100001", 77L, "Blocked reply")
            val copyOtpIntent =
                Intent(NotificationActionContract.ACTION_COPY_OTP)
                    .putExtra(NotificationActionContract.EXTRA_OTP_CODE, "123456")
                    .putExtra(NotificationActionContract.EXTRA_THREAD_ID, 77L)
                    .putExtra(NotificationActionContract.EXTRA_SENDER, "+15550100001")
                    .putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 5001)
            val markReadIntent =
                Intent(NotificationActionContract.ACTION_MARK_AS_READ)
                    .putExtra(NotificationActionContract.EXTRA_THREAD_ID, 77L)
                    .putExtra(NotificationActionContract.EXTRA_SENDER, "+15550100001")
                    .putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 5001)

            receiver.onReceive(context, replyIntent)
            receiver.onReceive(context, copyOtpIntent)
            receiver.onReceive(context, markReadIntent)
            receiver.lastAsyncJob?.join()

            assertTrue("Locked Reply must not send SMS", recordedSends.isEmpty())
            val clipboard = context.getSystemService(ClipboardManager::class.java)!!
            assertFalse("Locked Copy OTP must not write clipboard", clipboard.hasPrimaryClip())
            assertEquals("Locked actions must not mark thread read", 1, smsProvider.unreadCountForThread(77L))
            assertFalse(
                "Locked action rejection must not log sender or OTP",
                ShadowLog.getLogs().any { log ->
                    log.msg.orEmpty().contains("123456") || log.msg.orEmpty().contains("+15550100001")
                },
            )
        }

    private fun buildLockedReplyIntent(
        sender: String,
        threadId: Long,
        replyText: String,
    ): Intent {
        val intent =
            Intent(NotificationActionContract.ACTION_REPLY)
                .putExtra(NotificationActionContract.EXTRA_SENDER, sender)
                .putExtra(NotificationActionContract.EXTRA_THREAD_ID, threadId)
                .putExtra(NotificationActionContract.EXTRA_SUB_ID, 1)
                .putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 5001)
        RemoteInput.addResultsToIntent(
            arrayOf(RemoteInput.Builder(NotificationActionContract.KEY_TEXT_REPLY).build()),
            intent,
            Bundle().apply { putCharSequence(NotificationActionContract.KEY_TEXT_REPLY, replyText) },
        )
        return intent
    }

    @Test
    fun `fails closed when Hilt is unavailable and persisted VaultPinStore state cannot be read`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val notifications = AndroidSmsNotificationDispatcher(context)
            val recordedSends = mutableListOf<Triple<Int, String, String>>()
            val (outboundHandler, threadRepo) = buildTestCustodyDependencies(dispatcher, notifications, recordedSends)

            smsProvider.insertUnreadInboxRow(threadId = 88L, address = "+15550100088", body = "OTP 654321")
            val stateFile = File(context.noBackupFilesDir, KeystoreVaultPinStore.ENCRYPTED_STATE_FILE_NAME)
            stateFile.parentFile?.mkdirs()
            stateFile.writeBytes(byteArrayOf(1, 2, 3, 4))
            try {
                val receiver =
                    NotificationActionReceiver(
                        outboundSmsHandlerOverride = outboundHandler,
                        threadRepositoryOverride = threadRepo,
                        notificationDispatcherOverride = notifications,
                        asyncDispatcher = dispatcher,
                    )
                val copyOtpIntent =
                    Intent(NotificationActionContract.ACTION_COPY_OTP).apply {
                        putExtra(NotificationActionContract.EXTRA_OTP_CODE, "654321")
                        putExtra(NotificationActionContract.EXTRA_THREAD_ID, 88L)
                        putExtra(NotificationActionContract.EXTRA_SENDER, "+15550100088")
                        putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 5002)
                    }
                receiver.onReceive(context, copyOtpIntent)
                receiver.lastAsyncJob?.join()

                val clipboard = context.getSystemService(ClipboardManager::class.java)!!
                assertFalse("Fail-closed fallback must not copy OTP to clipboard", clipboard.hasPrimaryClip())
                assertEquals("Fail-closed fallback must not mark thread read", 1, smsProvider.unreadCountForThread(88L))
            } finally {
                stateFile.delete()
            }
        }

    private fun buildTestCustodyDependencies(
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        notifications: AndroidSmsNotificationDispatcher,
        recordedSends: MutableList<Triple<Int, String, String>>,
    ): Pair<OutboundSmsCustodyHandler, AndroidTelephonyThreadRepository> {
        val fakeGateway =
            object : SmsTransportGateway {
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
        val sorter =
            DefaultBackgroundInboxSorter(
                onboardingStateStore = store,
                smsRoleController = roleController,
                accessGuard = guard,
                inboxCounter = ContentResolverTelephonyInboxCounter(context, guard),
                ioDispatcher = dispatcher,
            )
        return OutboundSmsCustodyHandler(
            context = context,
            smsTransportGateway = fakeGateway,
            notificationDispatcher = notifications,
            backgroundInboxSorter = sorter,
        ) to
            AndroidTelephonyThreadRepository(
                context = context,
                accessGuard = guard,
                backgroundInboxSorter = sorter,
                ioDispatcher = dispatcher,
            )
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

    @Test
    @Suppress("LongMethod")
    fun `inline Reply invokes suspending appendInlineReplySuspend instead of blocking appendInlineReply`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            var syncReplyCalls = 0
            var suspendReplyCalls = 0
            var capturedReplyText: String? = null
            val spyDispatcher =
                object : com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher {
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

                    override fun appendInlineReply(
                        notificationId: Int,
                        sender: String,
                        replyText: String,
                        threadId: Long?,
                        subId: Int,
                        senderDisplayName: String?,
                    ) {
                        syncReplyCalls++
                    }

                    override suspend fun appendInlineReplySuspend(
                        notificationId: Int,
                        sender: String,
                        replyText: String,
                        threadId: Long?,
                        subId: Int,
                        senderDisplayName: String?,
                    ) {
                        suspendReplyCalls++
                        capturedReplyText = replyText
                    }
                }
            val fakeGateway =
                object : SmsTransportGateway {
                    override fun sendTextSms(
                        subId: Int,
                        destinationAddress: String,
                        body: String,
                        sentIntent: PendingIntent?,
                    ) = Unit

                    override fun sendTextSms(
                        subId: Int,
                        destinationAddress: String,
                        body: String,
                        sentIntentFactory: (partIndex: Int, totalParts: Int) -> PendingIntent?,
                    ) = Unit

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
            val sorter =
                DefaultBackgroundInboxSorter(
                    onboardingStateStore = store,
                    smsRoleController = roleController,
                    accessGuard = guard,
                    inboxCounter = ContentResolverTelephonyInboxCounter(context, guard),
                    ioDispatcher = dispatcher,
                )
            val outboundHandler =
                OutboundSmsCustodyHandler(
                    context = context,
                    smsTransportGateway = fakeGateway,
                    notificationDispatcher = spyDispatcher,
                    backgroundInboxSorter = sorter,
                )
            val threadRepo =
                AndroidTelephonyThreadRepository(
                    context = context,
                    accessGuard = guard,
                    backgroundInboxSorter = sorter,
                    ioDispatcher = dispatcher,
                )

            val replyIntent =
                Intent(NotificationActionContract.ACTION_REPLY).apply {
                    putExtra(NotificationActionContract.EXTRA_SENDER, "+919876543210")
                    putExtra(NotificationActionContract.EXTRA_THREAD_ID, 22L)
                    putExtra(NotificationActionContract.EXTRA_SUB_ID, 1)
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 2201)
                }
            val remoteInputBundle =
                Bundle().apply {
                    putCharSequence(NotificationActionContract.KEY_TEXT_REPLY, "Sounds good!")
                }
            RemoteInput.addResultsToIntent(
                arrayOf(RemoteInput.Builder(NotificationActionContract.KEY_TEXT_REPLY).build()),
                replyIntent,
                remoteInputBundle,
            )

            val receiver =
                NotificationActionReceiver(
                    outboundSmsHandlerOverride = outboundHandler,
                    threadRepositoryOverride = threadRepo,
                    notificationDispatcherOverride = spyDispatcher,
                    contactsResolverOverride = EmptyContactsResolver,
                    asyncDispatcher = dispatcher,
                )
            receiver.onReceive(context, replyIntent)
            receiver.lastAsyncJob?.join()

            assertEquals("Expected NotificationActionReceiver to call appendInlineReplySuspend", 1, suspendReplyCalls)
            assertEquals("Expected synchronous appendInlineReply not to be called", 0, syncReplyCalls)
            assertEquals("Sounds good!", capturedReplyText)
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

    fun insertUnreadInboxRow(
        threadId: Long,
        address: String,
        body: String,
    ): Long {
        val id = nextId++
        rows +=
            ContentValues().apply {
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
        val cols =
            projection ?: arrayOf(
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

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri {
        val id = nextId++
        val copy =
            ContentValues(values ?: ContentValues()).apply {
                put(BaseColumns._ID, id)
            }
        rows += copy
        return ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, id)
    }

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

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
            val matches =
                when {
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
