package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveConversationDraftAndStarTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var scopedRepository: ScopedInboxRepository
    private lateinit var offlinePassbookRepository: OfflinePassbookRepository
    private lateinit var outboundSmsCustodyHandler: OutboundSmsCustodyHandler

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        scopedRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined)
        offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao())
        outboundSmsCustodyHandler =
            OutboundSmsCustodyHandler(
                context = context,
                smsTransportGateway =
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
                    },
                notificationDispatcher =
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
                    },
                backgroundInboxSorter =
                    object : BackgroundInboxSorter {
                        override val sortingState: StateFlow<InboxSortingState> =
                            MutableStateFlow(InboxSortingState.UpToDate(0))

                        override fun syncAuthorizationState() = Unit

                        override fun startInitialSortIfAuthorized() = Unit
                    },
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `persists reply draft via telephony provider when SMS role held and restores on re-bind`() =
        runBlocking {
            val fakeTelephonyRepo = FakeDraftTelephonyThreadRepository()
            val roleController = fakeRoleController(held = true)

            val vm1 =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    telephonyThreadRepository = fakeTelephonyRepo,
                    outboundSmsCustodyHandler = outboundSmsCustodyHandler,
                    smsRoleController = roleController,
                    appMetadataDao = db.appMetadataDao(),
                    starredMessageDao = db.starredMessageDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                )
            vm1.bindConversation(senderAddress = "+919820144120", threadId = 42L)
            vm1.onReplyDraftChanged("I will call you back in 10 mins")

            assertEquals("I will call you back in 10 mins", fakeTelephonyRepo.draftsByThread[42L])
            assertTrue(vm1.uiState.value.isDraftSaved)

            val vm2 =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    telephonyThreadRepository = fakeTelephonyRepo,
                    outboundSmsCustodyHandler = outboundSmsCustodyHandler,
                    smsRoleController = roleController,
                    appMetadataDao = db.appMetadataDao(),
                    starredMessageDao = db.starredMessageDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                )
            vm2.bindConversation(senderAddress = "+919820144120", threadId = 42L)
            assertEquals("I will call you back in 10 mins", vm2.uiState.value.replyDraft)
            assertTrue(vm2.uiState.value.isDraftSaved)
        }

    @Test
    fun `falls back to AppMetadataDao for reply draft when SMS role is not held`() =
        runBlocking {
            val fakeTelephonyRepo = FakeDraftTelephonyThreadRepository()
            val roleController = fakeRoleController(held = false)

            val vm1 =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    telephonyThreadRepository = fakeTelephonyRepo,
                    outboundSmsCustodyHandler = outboundSmsCustodyHandler,
                    smsRoleController = roleController,
                    appMetadataDao = db.appMetadataDao(),
                    starredMessageDao = db.starredMessageDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                )
            vm1.bindConversation(senderAddress = "+919820144120", threadId = 55L)
            vm1.onReplyDraftChanged("Draft saved without default SMS role")

            assertNull(fakeTelephonyRepo.draftsByThread[55L])
            val expectedKey = LiveConversationViewModel.replyDraftMetadataKey(55L, "+919820144120")!!
            assertEquals(
                "Draft saved without default SMS role",
                db.appMetadataDao().getByKey(expectedKey)?.metadataValue,
            )

            val vm2 =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    telephonyThreadRepository = fakeTelephonyRepo,
                    outboundSmsCustodyHandler = outboundSmsCustodyHandler,
                    smsRoleController = roleController,
                    appMetadataDao = db.appMetadataDao(),
                    starredMessageDao = db.starredMessageDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                )
            vm2.bindConversation(senderAddress = "+919820144120", threadId = 55L)
            assertEquals("Draft saved without default SMS role", vm2.uiState.value.replyDraft)
            assertTrue(vm2.uiState.value.isDraftSaved)
        }

    @Test
    fun `toggleStarMessage persists starred message IDs in Room across ViewModel instances`() =
        runBlocking {
            val fakeTelephonyRepo = FakeDraftTelephonyThreadRepository()
            val roleController = fakeRoleController(held = true)

            val vm1 =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    telephonyThreadRepository = fakeTelephonyRepo,
                    outboundSmsCustodyHandler = outboundSmsCustodyHandler,
                    smsRoleController = roleController,
                    appMetadataDao = db.appMetadataDao(),
                    starredMessageDao = db.starredMessageDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                )
            vm1.toggleStarMessage("sms:101")
            assertTrue(db.starredMessageDao().isStarred("sms:101"))

            val vm2 =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    telephonyThreadRepository = fakeTelephonyRepo,
                    outboundSmsCustodyHandler = outboundSmsCustodyHandler,
                    smsRoleController = roleController,
                    appMetadataDao = db.appMetadataDao(),
                    starredMessageDao = db.starredMessageDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                )
            vm2.bindConversation(senderAddress = "+919820144120", threadId = 42L)
            assertTrue("sms:101" in vm2.uiState.value.starredMessageIds)

            vm2.toggleStarMessage("sms:101")
            assertFalse(db.starredMessageDao().isStarred("sms:101"))
        }

    @Test
    fun `bindConversation displays zero messages when TelephonyProvider is empty even if Passbook has rows`() =
        runBlocking {
            val sender = "AX-HDFCBK-S"
            offlinePassbookRepository.upsertSmsMessages(
                listOf(
                    com.mysmsapp.privatesms.core.model.PassbookSmsRecord(
                        smsId = "sms:9001",
                        senderAddress = sender,
                        body = "CONFIDENTIAL VAULTED BANK ALERT CANARY-9001",
                        timestampEpochMillis = 1_763_100_000_000L,
                        category = "TRANSACTIONS",
                    ),
                ),
            )

            val emptyTelephonyRepo =
                object : TelephonyThreadRepository {
                    override suspend fun loadMessagesForThread(
                        threadId: Long,
                        fallbackAddress: String?,
                    ): List<ThreadSmsRecord> = emptyList()

                    override suspend fun resolveThreadId(address: String): Long? = null

                    override suspend fun markThreadAsRead(
                        threadId: Long,
                        fallbackAddress: String?,
                    ): Int = 0
                }
            val vm =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    telephonyThreadRepository = emptyTelephonyRepo,
                    outboundSmsCustodyHandler = outboundSmsCustodyHandler,
                    smsRoleController = fakeRoleController(held = true),
                    appMetadataDao = db.appMetadataDao(),
                    starredMessageDao = db.starredMessageDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                )

            vm.bindConversation(senderAddress = sender, threadId = 900L)

            assertTrue(
                vm.uiState.value.messages
                    .isEmpty(),
            )
        }

    private fun fakeRoleController(held: Boolean): SmsRoleController =
        object : SmsRoleController {
            override val packageName: String = "com.mysmsapp.privatesms"
            override val sdkInt: Int = 34

            override fun isSmsRoleAvailable(): Boolean = true

            override fun isSmsRoleHeld(): Boolean = held

            override fun isNotificationsPermissionGranted(): Boolean = true

            override fun createRequestSmsRoleIntent(): Intent = Intent()

            override fun createAppInfoSettingsIntent(): Intent = Intent()
        }

    private class FakeDraftTelephonyThreadRepository : TelephonyThreadRepository {
        val draftsByThread = mutableMapOf<Long, String>()

        override suspend fun loadMessagesForThread(
            threadId: Long,
            fallbackAddress: String?,
        ): List<ThreadSmsRecord> =
            listOf(
                ThreadSmsRecord(
                    providerId = 101L,
                    threadId = threadId,
                    address = fallbackAddress ?: "+919820144120",
                    body = "Hello there!",
                    timestampEpochMs = System.currentTimeMillis() - 60_000L,
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    subId = 1,
                    isRead = true,
                ),
            )

        override suspend fun resolveThreadId(address: String): Long? = 42L

        override suspend fun markThreadAsRead(
            threadId: Long,
            fallbackAddress: String?,
        ): Int = 0

        override suspend fun loadDraftForThread(
            threadId: Long,
            fallbackAddress: String?,
        ): String? = draftsByThread[threadId]

        override suspend fun saveDraft(
            threadId: Long,
            address: String,
            body: String,
        ): Boolean {
            if (body.isBlank()) {
                draftsByThread.remove(threadId)
            } else {
                draftsByThread[threadId] = body
            }
            return true
        }

        override suspend fun clearDraft(
            threadId: Long,
            fallbackAddress: String?,
        ): Int = if (draftsByThread.remove(threadId) != null) 1 else 0
    }
}
