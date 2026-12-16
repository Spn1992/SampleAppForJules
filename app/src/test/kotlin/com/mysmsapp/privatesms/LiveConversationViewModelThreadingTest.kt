package com.mysmsapp.privatesms

import android.app.PendingIntent
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.feature.inbox.LiveConversationViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class LiveConversationViewModelThreadingTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    @Suppress("ktlint:standard:max-line-length")
    fun `constructor does not invoke synchronous SIM or role IPC and bindConversation displays messages before slow markThreadAsRead finishes`() =
        runTest(testDispatcher) {
            var simIpcCalled = false
            var roleIpcCalled = false
            val markAsReadGate = CompletableDeferred<Int>()

            val simProvider =
                object : ActiveSimProvider {
                    override fun hasReadPhoneStatePermission(): Boolean {
                        simIpcCalled = true
                        return true
                    }

                    override fun getActiveSims(): List<ActiveSimSlot> {
                        simIpcCalled = true
                        return listOf(ActiveSimSlot(1, 0, "Jio", "SIM 1", isDefaultSms = true))
                    }

                    override fun getDefaultSmsSubscriptionId(): Int = 1
                }
            val roleController =
                object : SmsRoleController {
                    override val packageName: String = "com.mysmsapp.privatesms"
                    override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                    override fun isSmsRoleAvailable(): Boolean = true

                    override fun isSmsRoleHeld(): Boolean {
                        roleIpcCalled = true
                        return true
                    }

                    override fun isNotificationsPermissionGranted(): Boolean = true

                    override fun createRequestSmsRoleIntent(): android.content.Intent = android.content.Intent()

                    override fun createAppInfoSettingsIntent(): android.content.Intent = android.content.Intent()
                }
            val threadRepo =
                object : TelephonyThreadRepository {
                    override suspend fun resolveThreadId(address: String): Long? = 42L

                    override suspend fun loadMessagesForThread(
                        threadId: Long,
                        fallbackAddress: String?,
                    ): List<ThreadSmsRecord> =
                        listOf(
                            ThreadSmsRecord(
                                providerId = 100L,
                                threadId = 42L,
                                address = "+919876543210",
                                body = "Hello from thread 42",
                                timestampEpochMs = 1_765_000_000_000L,
                                smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                                subId = 1,
                                isRead = false,
                            ),
                        )

                    override suspend fun markThreadAsRead(
                        threadId: Long,
                        fallbackAddress: String?,
                    ): Int = markAsReadGate.await()
                }
            val context = ApplicationProvider.getApplicationContext<Context>()
            val noOpGateway =
                object : SmsTransportGateway {
                    override fun sendTextSms(
                        subId: Int,
                        destinationAddress: String,
                        body: String,
                        sentIntent: PendingIntent?,
                    ) = Unit

                    override fun downloadMultimediaMessage(
                        subId: Int,
                        contentLocation: String,
                        destinationContentUri: Uri,
                        downloadedIntent: PendingIntent?,
                    ) = Unit
                }
            val noOpNotifications =
                object : SmsNotificationDispatcher {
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
                }
            val noOpSorter =
                object : BackgroundInboxSorter {
                    override val sortingState: StateFlow<InboxSortingState> =
                        MutableStateFlow(InboxSortingState.UpToDate(0))

                    override fun syncAuthorizationState() = Unit

                    override fun startInitialSortIfAuthorized() = Unit
                }
            val custodyHandler =
                OutboundSmsCustodyHandler(
                    context = context,
                    smsTransportGateway = noOpGateway,
                    notificationDispatcher = noOpNotifications,
                    backgroundInboxSorter = noOpSorter,
                )

            val passbookRepo = OfflinePassbookRepository(db.passbookDao())
            val scopedRepo =
                ScopedInboxRepository(
                    database = db,
                    passbookRepository = passbookRepo,
                    ioDispatcher = testDispatcher,
                )

            val vm =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepo,
                    offlinePassbookRepository = passbookRepo,
                    telephonyThreadRepository = threadRepo,
                    outboundSmsCustodyHandler = custodyHandler,
                    activeSimProvider = simProvider,
                    smsRoleController = roleController,
                    ioDispatcher = testDispatcher,
                )

            // Constructing the ViewModel during navigation must NOT do synchronous Binder IPC
            assertFalse("Constructor must not call ActiveSimProvider synchronously", simIpcCalled)
            assertFalse("Constructor must not call SmsRoleController synchronously", roleIpcCalled)

            // Bind with blank sender + valid threadId: messages must load even while markThreadAsRead is still pending
            vm.bindConversation(senderAddress = "", threadId = 42L)
            testScheduler.runCurrent()

            val stateBeforeMarkRead = vm.uiState.value
            assertEquals(1, stateBeforeMarkRead.messages.size)
            assertEquals("Hello from thread 42", stateBeforeMarkRead.messages[0].sms.body)
            assertEquals("+919876543210", stateBeforeMarkRead.threadHeader.rawSender)
            assertTrue("SIM IPC should run asynchronously on bind", simIpcCalled)
            assertTrue("Role IPC should run asynchronously on bind", roleIpcCalled)

            // Complete markThreadAsRead and settle
            markAsReadGate.complete(1)
            advanceUntilIdle()
        }

    @Test
    fun `bindConversation skips markThreadAsRead while locked and markBoundThreadAsRead marks read after unlock`() =
        runTest(testDispatcher) {
            var markReadCalls = 0
            var lastMarkedThreadId = -1L
            var lastMarkedFallback: String? = null
            val threadRepo =
                createUnreadThreadRepo(
                    onMarkRead = { threadId, fallback ->
                        markReadCalls += 1
                        lastMarkedThreadId = threadId
                        lastMarkedFallback = fallback
                        1
                    },
                )
            val vm = createTestViewModel(threadRepo)

            vm.bindConversation(
                senderAddress = "+919876543210",
                threadId = 42L,
                allowMarkAsRead = false,
            )
            advanceUntilIdle()

            assertEquals(1, vm.uiState.value.messages.size)
            assertEquals("markThreadAsRead must not run while locked", 0, markReadCalls)

            vm.markBoundThreadAsRead()
            advanceUntilIdle()

            assertEquals("markBoundThreadAsRead must mark bound thread as read on unlock", 1, markReadCalls)
            assertEquals(42L, lastMarkedThreadId)
            assertEquals("+919876543210", lastMarkedFallback)
        }

    @Test
    fun `markBoundThreadAsRead called before initial bind completes marks read exactly once`() =
        runTest(testDispatcher) {
            var markReadCalls = 0
            val threadRepo =
                createUnreadThreadRepo(
                    onMarkRead = { _, _ ->
                        markReadCalls += 1
                        1
                    },
                )
            val vm = createTestViewModel(threadRepo)

            vm.bindConversation(
                senderAddress = "+919876543210",
                threadId = 42L,
                allowMarkAsRead = false,
            )
            vm.markBoundThreadAsRead()
            advanceUntilIdle()

            assertEquals("Unlocking mid-bind should mark thread read exactly once", 1, markReadCalls)
        }

    private fun createUnreadThreadRepo(onMarkRead: (Long, String?) -> Int): TelephonyThreadRepository =
        object : TelephonyThreadRepository {
            override suspend fun resolveThreadId(address: String): Long? = 42L

            override suspend fun loadMessagesForThread(
                threadId: Long,
                fallbackAddress: String?,
            ): List<ThreadSmsRecord> =
                listOf(
                    ThreadSmsRecord(
                        providerId = 101L,
                        threadId = 42L,
                        address = "+919876543210",
                        body = "Unread message behind App Lock",
                        timestampEpochMs = 1_765_000_000_000L,
                        smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                        subId = 1,
                        isRead = false,
                    ),
                )

            override suspend fun markThreadAsRead(
                threadId: Long,
                fallbackAddress: String?,
            ): Int = onMarkRead(threadId, fallbackAddress)
        }

    private fun createTestViewModel(threadRepo: TelephonyThreadRepository): LiveConversationViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val noOpGateway =
            object : SmsTransportGateway {
                override fun sendTextSms(
                    subId: Int,
                    destinationAddress: String,
                    body: String,
                    sentIntent: PendingIntent?,
                ) = Unit

                override fun downloadMultimediaMessage(
                    subId: Int,
                    contentLocation: String,
                    destinationContentUri: Uri,
                    downloadedIntent: PendingIntent?,
                ) = Unit
            }
        val noOpNotifications =
            object : SmsNotificationDispatcher {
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
            }
        val noOpSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit
            }
        val custodyHandler =
            OutboundSmsCustodyHandler(
                context = context,
                smsTransportGateway = noOpGateway,
                notificationDispatcher = noOpNotifications,
                backgroundInboxSorter = noOpSorter,
            )
        val passbookRepo = OfflinePassbookRepository(db.passbookDao())
        val scopedRepo =
            ScopedInboxRepository(
                database = db,
                passbookRepository = passbookRepo,
                ioDispatcher = testDispatcher,
            )
        return LiveConversationViewModel(
            scopedInboxRepository = scopedRepo,
            offlinePassbookRepository = passbookRepo,
            telephonyThreadRepository = threadRepo,
            outboundSmsCustodyHandler = custodyHandler,
            ioDispatcher = testDispatcher,
        )
    }
}
