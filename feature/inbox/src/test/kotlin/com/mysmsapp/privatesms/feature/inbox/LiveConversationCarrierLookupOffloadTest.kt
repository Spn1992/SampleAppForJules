package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.net.Uri
import android.os.Looper
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorMapper
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundWapPushOutcome
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveConversationCarrierLookupOffloadTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var scopedInboxRepository: ScopedInboxRepository
    private lateinit var offlinePassbookRepository: OfflinePassbookRepository
    private lateinit var ioExecutor: ExecutorService

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        scopedInboxRepository =
            ScopedInboxRepository(
                database = db,
                ioDispatcher = Dispatchers.Unconfined,
            )
        offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao())
        ioExecutor = Executors.newFixedThreadPool(2)
    }

    @After
    fun tearDown() {
        ioExecutor.shutdownNow()
        db.close()
    }

    @Test
    fun `all four group conversation workflows resolve carrier config off the main thread`() {
        val mmsCoordinator = RecordingMmsCoordinator()
        val resolver =
            ThreadRecordingCarrierConfigResolver { subId ->
                when (subId) {
                    2 -> MmsCarrierConfig(subscriptionId = 2, groupMmsEnabled = false, smsToMmsTextThreshold = 2)
                    else -> MmsCarrierConfig(subscriptionId = subId, groupMmsEnabled = true, smsToMmsTextThreshold = 4)
                }
            }
        val vm = createGroupViewModel(resolver = resolver, mmsCoordinator = mmsCoordinator)

        // 1. Thread load
        vm.bindConversation(senderAddress = "+14155550101", threadId = 77L)
        waitUntil { vm.uiState.value.isGroupMmsThread && vm.uiState.value.groupParticipants.size == 2 }
        assertTrue(vm.uiState.value.isGroupMmsSupportedByCarrier)
        val callsAfterLoad = resolver.totalCalls
        assertTrue("Expected carrier config lookup during group thread load", callsAfterLoad > 0)

        // 2. SIM refresh
        vm.refreshSimAndRoleState()
        waitUntil { resolver.totalCalls > callsAfterLoad && vm.uiState.value.availableSims.size == 2 }
        val callsAfterRefresh = resolver.totalCalls

        // 3. SIM select (SIM 2 blocks group MMS, then switch back to SIM 1)
        vm.onSelectSim(2)
        waitUntil {
            !vm.uiState.value.isGroupMmsSupportedByCarrier &&
                vm.uiState.value.outgoingSendMode.subscriptionId == 2
        }
        assertEquals(
            MmsErrorMapper.groupMmsUnsupported().userMessage,
            vm.uiState.value.mmsStatusMessage,
        )
        vm.onSelectSim(1)
        waitUntil {
            vm.uiState.value.isGroupMmsSupportedByCarrier &&
                vm.uiState.value.outgoingSendMode.subscriptionId == 1
        }
        assertNull(vm.uiState.value.mmsStatusMessage)
        val callsAfterSelect = resolver.totalCalls
        assertTrue(callsAfterSelect > callsAfterRefresh)

        // 4. Group MMS send
        vm.onReplyDraftChanged("Hello group on SIM 1")
        vm.onSendReply()
        waitUntil { mmsCoordinator.sentRequests.size == 1 && !vm.uiState.value.isSendingReply }
        assertTrue(resolver.totalCalls > callsAfterSelect)

        assertEquals(
            "Expected zero main-thread carrier config lookups across all four workflows",
            0,
            resolver.mainThreadCalls,
        )
    }

    @Test
    fun `blocked group MMS send validates carrier off main thread and resets sending state`() {
        val mmsCoordinator = RecordingMmsCoordinator()
        val resolver =
            ThreadRecordingCarrierConfigResolver { subId ->
                MmsCarrierConfig(subscriptionId = subId, groupMmsEnabled = false)
            }
        val vm = createGroupViewModel(resolver = resolver, mmsCoordinator = mmsCoordinator)

        vm.bindConversation(senderAddress = "+14155550101", threadId = 77L)
        waitUntil { vm.uiState.value.isGroupMmsThread && !vm.uiState.value.isGroupMmsSupportedByCarrier }
        val callsBeforeSend = resolver.totalCalls

        vm.onReplyDraftChanged("Blocked group message")
        vm.onSendReply()
        waitUntil {
            resolver.totalCalls > callsBeforeSend &&
                !vm.uiState.value.isSendingReply &&
                vm.uiState.value.mmsStatusMessage == MmsErrorMapper.groupMmsUnsupported().userMessage
        }

        assertFalse(vm.uiState.value.isSendingReply)
        assertFalse(vm.uiState.value.isGroupMmsSupportedByCarrier)
        assertFalse(vm.uiState.value.canRetryReplySend)
        assertEquals(0, mmsCoordinator.sentRequests.size)
        assertEquals(0, resolver.mainThreadCalls)
    }

    @Test
    fun `rapid SIM switches in onSelectSim apply only the latest selected SIM carrier config`() {
        val sim1LookupStarted = CountDownLatch(1)
        val releaseSim1Lookup = CountDownLatch(1)
        val blockNextSim1Lookup = AtomicInteger(0)
        val resolver =
            ThreadRecordingCarrierConfigResolver { subId ->
                if (subId == 1 && blockNextSim1Lookup.getAndSet(0) == 1) {
                    sim1LookupStarted.countDown()
                    releaseSim1Lookup.await(3L, TimeUnit.SECONDS)
                }
                when (subId) {
                    2 -> MmsCarrierConfig(subscriptionId = 2, groupMmsEnabled = false, smsToMmsTextThreshold = 2)
                    else -> MmsCarrierConfig(subscriptionId = subId, groupMmsEnabled = true, smsToMmsTextThreshold = 5)
                }
            }
        val vm = createGroupViewModel(resolver = resolver, mmsCoordinator = RecordingMmsCoordinator())

        vm.bindConversation(senderAddress = "+14155550101", threadId = 77L)
        waitUntil { vm.uiState.value.isGroupMmsThread && vm.uiState.value.availableSims.size == 2 }

        // Trigger a slow SIM 1 switch followed immediately by a fast SIM 2 switch
        blockNextSim1Lookup.set(1)
        vm.onSelectSim(1)
        assertTrue("SIM 1 background lookup did not start", sim1LookupStarted.await(3L, TimeUnit.SECONDS))

        vm.onSelectSim(2)
        waitUntil {
            vm.uiState.value.selectedSubscriptionId == 2 &&
                vm.uiState.value.outgoingSendMode.subscriptionId == 2 &&
                !vm.uiState.value.isGroupMmsSupportedByCarrier
        }

        // Release the stale SIM 1 lookup and ensure it does not overwrite SIM 2 state
        releaseSim1Lookup.countDown()
        Thread.sleep(100L)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val finalState = vm.uiState.value
        assertEquals(2, finalState.selectedSubscriptionId)
        assertEquals(2, finalState.outgoingSendMode.subscriptionId)
        assertEquals(2, finalState.outgoingSendMode.carrierConfig.smsToMmsTextThreshold)
        assertFalse(finalState.isGroupMmsSupportedByCarrier)
        assertEquals(MmsErrorMapper.groupMmsUnsupported().userMessage, finalState.mmsStatusMessage)
        assertEquals(0, resolver.mainThreadCalls)
    }

    private fun waitUntil(predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 3_000L
        while (!predicate() && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20L)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Timed out waiting for expected LiveConversationViewModel state", predicate())
    }

    private fun createGroupViewModel(
        resolver: MmsCarrierConfigResolver,
        mmsCoordinator: MmsTransportCoordinator,
    ): LiveConversationViewModel {
        val groupRecords =
            listOf(
                ThreadSmsRecord(
                    providerId = 101L,
                    threadId = 77L,
                    address = "+14155550101",
                    body = "Group kickoff message",
                    timestampEpochMs = 1_764_920_000_000L,
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    subId = 1,
                    isRead = true,
                    isMms = true,
                    participantAddresses = listOf("+14155550101", "+14155550102"),
                ),
            )
        val fakeRepo =
            object : TelephonyThreadRepository {
                override suspend fun loadMessagesForThread(
                    threadId: Long,
                    fallbackAddress: String?,
                ): List<ThreadSmsRecord> = groupRecords

                override suspend fun loadThreadParticipants(threadId: Long): List<String> = listOf("+14155550101", "+14155550102")

                override suspend fun resolveThreadId(address: String): Long = 77L

                override suspend fun markThreadAsRead(
                    threadId: Long,
                    fallbackAddress: String?,
                ): Int = 0
            }
        val fakeSimProvider =
            object : ActiveSimProvider {
                override fun hasReadPhoneStatePermission(): Boolean = true

                override fun getActiveSims(): List<ActiveSimSlot> =
                    listOf(
                        ActiveSimSlot(
                            subscriptionId = 1,
                            simSlotIndex = 0,
                            displayName = "Carrier A",
                            carrierName = "Carrier A",
                            iconTintArgb = 0xFF0077CC.toInt(),
                            phoneNumber = "+14155559999",
                        ),
                        ActiveSimSlot(
                            subscriptionId = 2,
                            simSlotIndex = 1,
                            displayName = "Carrier B",
                            carrierName = "Carrier B",
                            iconTintArgb = 0xFF009944.toInt(),
                            phoneNumber = "+14155558888",
                        ),
                    )

                override fun getDefaultSmsSubscriptionId(): Int = 1
            }
        val fakeContacts =
            object : ContactsResolver {
                override fun hasReadContactsPermission(): Boolean = true

                override fun resolveSavedContactStatus(addresses: Collection<String>): Map<String, Boolean> =
                    addresses.associateWith { true }

                override fun lookupByPhoneNumber(address: String): ContactSummary? = null

                override fun searchContacts(
                    query: String,
                    limit: Int,
                ): List<ContactSummary> = emptyList()

                override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
            }

        return LiveConversationViewModel(
            scopedInboxRepository = scopedInboxRepository,
            offlinePassbookRepository = offlinePassbookRepository,
            telephonyThreadRepository = fakeRepo,
            outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
            activeSimProvider = fakeSimProvider,
            contactsResolver = fakeContacts,
            mmsTransportCoordinator = mmsCoordinator,
            mmsCarrierConfigResolver = resolver,
            mmsAttachmentPreparer = MmsAttachmentPreparer(),
            ioDispatcher = ioExecutor.asCoroutineDispatcher(),
        )
    }

    private class ThreadRecordingCarrierConfigResolver(
        private val delegate: (Int) -> MmsCarrierConfig,
    ) : MmsCarrierConfigResolver {
        private val mainThread: Thread = Looper.getMainLooper().thread
        private val mainThreadCallCount = AtomicInteger(0)
        private val totalCallCount = AtomicInteger(0)

        val mainThreadCalls: Int
            get() = mainThreadCallCount.get()

        val totalCalls: Int
            get() = totalCallCount.get()

        override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig {
            totalCallCount.incrementAndGet()
            if (Thread.currentThread() === mainThread) {
                mainThreadCallCount.incrementAndGet()
            }
            return delegate(subscriptionId)
        }
    }

    private class RecordingMmsCoordinator : MmsTransportCoordinator {
        val sentRequests = CopyOnWriteArrayList<OutboundMmsRequest>()
        override val transferStates = MutableStateFlow<Map<String, MmsTransferState>>(emptyMap())

        override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult {
            sentRequests += request
            return MmsSubmissionResult.InFlight(
                transferId = "tx-offload-${sentRequests.size}",
                mmsId = 500L + sentRequests.size,
                stagedContentUri = Uri.parse("content://mms/staged/${sentRequests.size}"),
                slotId = "slot-${sentRequests.size}",
            )
        }

        override fun handleInboundWapPush(
            rawPduBytes: ByteArray,
            subscriptionId: Int,
            autoDownload: Boolean,
        ): InboundWapPushOutcome = error("Not used in test")

        override fun retryDownloadNotification(
            notificationMmsId: Long,
            contentLocation: String,
            transactionId: String,
            subscriptionId: Int,
        ): MmsSubmissionResult = error("Not used in test")

        override fun retryFailedOutboundMms(
            mmsId: Long,
            subscriptionIdOverride: Int?,
        ): MmsSubmissionResult = error("Not used in test")

        override fun onPendingIntentResult(
            transferId: String,
            resultCode: Int,
            responseData: ByteArray?,
            httpStatusCode: Int,
        ) = Unit
    }
}
