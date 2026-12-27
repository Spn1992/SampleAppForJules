package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorMapper
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundWapPushOutcome
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class LiveConversationMmsSuspendDispatchTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var scopedInboxRepository: ScopedInboxRepository
    private lateinit var offlinePassbookRepository: OfflinePassbookRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        scopedInboxRepository = ScopedInboxRepository(database = db, ioDispatcher = Dispatchers.Unconfined)
        offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `sendMmsReply invokes sendMultimediaMessageSuspend and never blocking sendMultimediaMessage`() {
        val coordinator = StrictSuspendInboxMmsCoordinator()
        val vm = buildViewModel(coordinator)
        vm.bindConversation(senderAddress = "+919876543210", threadId = 10L)
        ShadowLooper.idleMainLooper()

        vm.onAddAttachment(Uri.parse("content://media/external/images/media/99"))
        ShadowLooper.idleMainLooper()
        vm.onReplyDraftChanged("Reply via suspend")
        vm.onSendReply()
        ShadowLooper.idleMainLooper()

        assertEquals(1, coordinator.suspendSendRequests.size)
        val request = coordinator.suspendSendRequests.single()
        assertEquals(listOf("+919876543210"), request.recipients)
        assertEquals("Reply via suspend", request.textBody)
        assertEquals(1, request.attachments.size)
        assertEquals("reply_photo.jpg", request.attachments.single().filename)
        assertTrue(
            vm.uiState.value.pendingAttachments
                .isEmpty(),
        )
        assertEquals("", vm.uiState.value.replyDraft)
    }

    @Test
    fun `sendMmsReply propagates CancellationException without trapping coroutine or setting fallback error`() {
        val coordinator =
            StrictSuspendInboxMmsCoordinator(
                sendHandler = { throw CancellationException("Reply cancelled") },
            )
        val vm = buildViewModel(coordinator)
        vm.bindConversation(senderAddress = "+919876543210", threadId = 10L)
        ShadowLooper.idleMainLooper()

        vm.onAddAttachment(Uri.parse("content://media/external/images/media/99"))
        ShadowLooper.idleMainLooper()
        vm.onReplyDraftChanged("Will cancel")
        vm.onSendReply()
        ShadowLooper.idleMainLooper()

        assertEquals(1, coordinator.suspendSendRequests.size)
        assertNull("CancellationException must not trigger fallback error message", vm.uiState.value.mmsStatusMessage)
        assertFalse("CancellationException must not enable fallback retry banner", vm.uiState.value.canRetryReplySend)
    }

    @Test
    fun `retryFailedOutboundMmsMessage invokes retryFailedOutboundMmsSuspend for InFlight and Rejected flows`() {
        val rejectedError = MmsErrorMapper.mapSmsManagerError(SmsManager.MMS_ERROR_DATA_DISABLED)
        val coordinator =
            StrictSuspendInboxMmsCoordinator(
                retryHandler = { mmsId, _ ->
                    if (mmsId == 42L) {
                        MmsSubmissionResult.InFlight(
                            transferId = "tx-retry-42",
                            mmsId = 42L,
                            stagedContentUri = Uri.parse("content://mms/staged/42"),
                            slotId = "slot-42",
                        )
                    } else {
                        MmsSubmissionResult.Rejected(rejectedError)
                    }
                },
            )
        val vm = buildViewModel(coordinator)
        vm.bindConversation(senderAddress = "+919876543210", threadId = 10L)
        ShadowLooper.idleMainLooper()

        vm.onRetryFailedMessage("content://mms/42")
        ShadowLooper.idleMainLooper()
        assertEquals(listOf(42L to 1), coordinator.suspendRetryCalls)

        vm.onRetryFailedMessage("content://mms/43")
        ShadowLooper.idleMainLooper()
        assertEquals(listOf(42L to 1, 43L to 1), coordinator.suspendRetryCalls)
        assertEquals(rejectedError.userMessage, vm.uiState.value.mmsStatusMessage)
        assertEquals(
            rejectedError,
            vm.uiState.value.mmsMetaByMessageId["mms:43"]
                ?.errorState,
        )
        assertEquals(
            OutboundMessageStatus.FAILED,
            vm.uiState.value.outboundMetaByMessageId["mms:43"]
                ?.status,
        )
    }

    @Test
    fun `retryFailedOutboundMmsMessage propagates CancellationException cleanly`() {
        val coordinator =
            StrictSuspendInboxMmsCoordinator(
                retryHandler = { _, _ -> throw CancellationException("Retry cancelled") },
            )
        val vm = buildViewModel(coordinator)
        vm.bindConversation(senderAddress = "+919876543210", threadId = 10L)
        ShadowLooper.idleMainLooper()

        vm.onRetryFailedMessage("content://mms/42")
        ShadowLooper.idleMainLooper()

        assertEquals(listOf(42L to 1), coordinator.suspendRetryCalls)
        assertNull(
            vm.uiState.value.mmsMetaByMessageId["mms:42"]
                ?.errorState,
        )
        assertNull(vm.uiState.value.mmsStatusMessage)
    }

    @Test
    fun `retryAllFailedMessages invokes retryFailedOutboundMmsSuspend and never blocking retryFailedOutboundMms`() {
        val coordinator = StrictSuspendInboxMmsCoordinator()
        val vm = buildViewModel(coordinator)
        vm.bindConversation(senderAddress = "+919876543210", threadId = 10L)
        ShadowLooper.idleMainLooper()

        vm.retryAllFailedMessages()
        ShadowLooper.idleMainLooper()

        assertEquals(setOf(42L, 43L), coordinator.suspendRetryCalls.map { it.first }.toSet())
    }

    private fun buildViewModel(coordinator: MmsTransportCoordinator): LiveConversationViewModel {
        val threadRepo =
            FakeInMemoryTelephonyThreadRepository(
                initialRecords =
                    listOf(
                        ThreadSmsRecord(
                            providerId = 42L,
                            threadId = 10L,
                            address = "+919876543210",
                            body = "Failed MMS 1",
                            timestampEpochMs = 1_764_920_040_000L,
                            smsType = Telephony.Sms.MESSAGE_TYPE_FAILED,
                            subId = 1,
                            isRead = true,
                            isMms = true,
                        ),
                        ThreadSmsRecord(
                            providerId = 43L,
                            threadId = 10L,
                            address = "+919876543210",
                            body = "Failed MMS 2",
                            timestampEpochMs = 1_764_920_050_000L,
                            smsType = Telephony.Sms.MESSAGE_TYPE_FAILED,
                            subId = 1,
                            isRead = true,
                            isMms = true,
                        ),
                    ),
                resolvedThreadId = 10L,
            )
        return LiveConversationViewModel(
            scopedInboxRepository = scopedInboxRepository,
            offlinePassbookRepository = offlinePassbookRepository,
            telephonyThreadRepository = threadRepo,
            outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
            activeSimProvider = InboxMmsSuspendTestFakes.simProvider(),
            mmsTransportCoordinator = coordinator,
            mmsAttachmentUriLoader = InboxMmsSuspendTestFakes.attachmentLoader(),
            mmsCarrierConfigResolver = InboxMmsSuspendTestFakes.carrierConfigResolver(),
            mmsAttachmentPreparer = MmsAttachmentPreparer(),
            ioDispatcher = Dispatchers.Unconfined,
            draftSaveDebounceMs = 0L,
        )
    }

    private class StrictSuspendInboxMmsCoordinator(
        private val sendHandler: suspend (OutboundMmsRequest) -> MmsSubmissionResult = {
            MmsSubmissionResult.InFlight(
                transferId = "tx-reply-1",
                mmsId = 100L,
                stagedContentUri = Uri.parse("content://mms/staged/100"),
                slotId = "slot-100",
            )
        },
        private val retryHandler: suspend (Long, Int?) -> MmsSubmissionResult = { mmsId, _ ->
            MmsSubmissionResult.InFlight(
                transferId = "tx-retry-$mmsId",
                mmsId = mmsId,
                stagedContentUri = Uri.parse("content://mms/staged/$mmsId"),
                slotId = "slot-$mmsId",
            )
        },
    ) : MmsTransportCoordinator {
        override val transferStates = MutableStateFlow<Map<String, MmsTransferState>>(emptyMap())
        val suspendSendRequests = mutableListOf<OutboundMmsRequest>()
        val suspendRetryCalls = mutableListOf<Pair<Long, Int?>>()

        override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult =
            throw AssertionError("Blocking sendMultimediaMessage must not be called")

        override suspend fun sendMultimediaMessageSuspend(
            request: OutboundMmsRequest,
            onBeforeRadioDispatch: suspend (transferId: String, mmsId: Long) -> Unit,
        ): MmsSubmissionResult {
            suspendSendRequests += request
            val result = sendHandler(request)
            if (result is MmsSubmissionResult.InFlight) {
                onBeforeRadioDispatch(result.transferId, result.mmsId)
            }
            return result
        }

        override fun handleInboundWapPush(
            rawPduBytes: ByteArray,
            subscriptionId: Int,
            autoDownload: Boolean,
        ): InboundWapPushOutcome = throw AssertionError("Unexpected handleInboundWapPush")

        override fun retryDownloadNotification(
            notificationMmsId: Long,
            contentLocation: String,
            transactionId: String,
            subscriptionId: Int,
        ): MmsSubmissionResult = throw AssertionError("Unexpected retryDownloadNotification")

        override fun retryFailedOutboundMms(
            mmsId: Long,
            subscriptionIdOverride: Int?,
        ): MmsSubmissionResult = throw AssertionError("Blocking retryFailedOutboundMms must not be called")

        override suspend fun retryFailedOutboundMmsSuspend(
            mmsId: Long,
            subscriptionIdOverride: Int?,
            onBeforeRadioDispatch: suspend (transferId: String, mmsId: Long) -> Unit,
        ): MmsSubmissionResult {
            suspendRetryCalls += mmsId to subscriptionIdOverride
            val result = retryHandler(mmsId, subscriptionIdOverride)
            if (result is MmsSubmissionResult.InFlight) {
                onBeforeRadioDispatch(result.transferId, result.mmsId)
            }
            return result
        }

        override fun onPendingIntentResult(
            transferId: String,
            resultCode: Int,
            responseData: ByteArray?,
            httpStatusCode: Int,
        ) = Unit
    }
}

private object InboxMmsSuspendTestFakes {
    fun simProvider(): ActiveSimProvider =
        object : ActiveSimProvider {
            override fun hasReadPhoneStatePermission(): Boolean = true

            override fun getActiveSims(): List<ActiveSimSlot> = listOf(ActiveSimSlot(1, 0, "SIM 1", "Jio", isDefaultSms = true))

            override fun getDefaultSmsSubscriptionId(): Int = 1
        }

    fun attachmentLoader(): MmsAttachmentUriLoader =
        object : MmsAttachmentUriLoader {
            override fun inspectUri(uri: Uri): DraftMmsAttachment =
                DraftMmsAttachment(uri.toString(), "image/jpeg", "reply_photo.jpg", 1024L)

            override fun readAttachmentInput(uri: Uri): MmsAttachmentInput =
                MmsAttachmentInput("image/jpeg", byteArrayOf(1, 2, 3), "reply_photo.jpg")
        }

    fun carrierConfigResolver(): MmsCarrierConfigResolver =
        object : MmsCarrierConfigResolver {
            override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig =
                MmsCarrierConfig(subscriptionId = subscriptionId, maxMessageSizeBytes = 307_200)
        }
}
