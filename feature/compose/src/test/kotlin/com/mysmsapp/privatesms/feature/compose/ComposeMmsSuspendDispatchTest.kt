package com.mysmsapp.privatesms.feature.compose

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundWapPushOutcome
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSmsManagerGateway
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ComposeMmsSuspendDispatchTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun `dispatchComposeMms invokes sendMultimediaMessageSuspend and never blocking sendMultimediaMessage`() =
        runBlocking {
            val expectedResult =
                MmsSubmissionResult.InFlight(
                    transferId = "tx-compose-suspend-1",
                    mmsId = 101L,
                    stagedContentUri = Uri.parse("content://mms/staged/101"),
                    slotId = "slot-101",
                )
            val coordinator = StrictSuspendMmsCoordinator(sendHandler = { expectedResult })
            val snapshot =
                ComposeUiState(
                    recipients = "+919876543210",
                    body = "Hello MMS",
                    subject = "Trip photos",
                    selectedSubscriptionId = 2,
                    pendingAttachments =
                        listOf(
                            DraftMmsAttachment(
                                uri = "content://media/external/images/media/42",
                                contentType = "image/jpeg",
                                displayName = "photo.jpg",
                                sizeBytes = 1024L,
                            ),
                        ),
                )

            val outcome =
                ComposeViewModelHelpers.dispatchComposeMms(
                    coordinator = coordinator,
                    loader = ComposeMmsSuspendTestFakes.attachmentLoader(),
                    snapshot = snapshot,
                    recipientList = listOf("+919876543210"),
                )

            assertEquals(ComposeMmsDispatchOutcome.Submitted(expectedResult), outcome)
            assertEquals(1, coordinator.suspendSendRequests.size)
            val sent = coordinator.suspendSendRequests.single()
            assertEquals(listOf("+919876543210"), sent.recipients)
            assertEquals("Hello MMS", sent.textBody)
            assertEquals("Trip photos", sent.subject)
            assertEquals(2, sent.subscriptionId)
            assertEquals(1, sent.attachments.size)
            assertEquals("photo.jpg", sent.attachments.single().filename)
        }

    @Test
    fun `dispatchComposeMms propagates CancellationException cleanly without swallowing it`() =
        runBlocking {
            val coordinator =
                StrictSuspendMmsCoordinator(
                    sendHandler = { throw CancellationException("Compose MMS cancelled") },
                )
            val snapshot =
                ComposeUiState(
                    recipients = "+919876543210, +919876543211",
                    body = "Group update",
                    selectedSubscriptionId = 1,
                )

            try {
                ComposeViewModelHelpers.dispatchComposeMms(
                    coordinator = coordinator,
                    loader = ComposeMmsSuspendTestFakes.attachmentLoader(),
                    snapshot = snapshot,
                    recipientList = listOf("+919876543210", "+919876543211"),
                )
                fail("Expected CancellationException to propagate from dispatchComposeMms")
            } catch (ce: CancellationException) {
                assertEquals("Compose MMS cancelled", ce.message)
            }
            assertEquals(1, coordinator.suspendSendRequests.size)
        }

    @Test
    fun `ComposeViewModel sendMms routes through sendMultimediaMessageSuspend and propagates cancellation`() {
        val successCoordinator = StrictSuspendMmsCoordinator()
        val viewModel = ComposeMmsSuspendTestFakes.buildViewModel(context, successCoordinator)
        ShadowLooper.idleMainLooper()

        viewModel.onRecipientsChanged("+919876543210, +919876543211")
        viewModel.onBodyChanged("Group MMS via suspend")
        viewModel.onSendClicked()
        ShadowLooper.idleMainLooper()

        assertEquals(1, successCoordinator.suspendSendRequests.size)
        assertTrue(viewModel.uiState.value.sentSuccessfully)

        val cancelledCoordinator =
            StrictSuspendMmsCoordinator(
                sendHandler = { throw CancellationException("ViewModel MMS cancelled") },
            )
        val cancelledVm = ComposeMmsSuspendTestFakes.buildViewModel(context, cancelledCoordinator)
        ShadowLooper.idleMainLooper()

        cancelledVm.onRecipientsChanged("+919876543210, +919876543211")
        cancelledVm.onBodyChanged("Cancelled MMS")
        cancelledVm.onSendClicked()
        ShadowLooper.idleMainLooper()

        assertEquals(1, cancelledCoordinator.suspendSendRequests.size)
        assertFalse(cancelledVm.uiState.value.sentSuccessfully)
        assertFalse(cancelledVm.uiState.value.isStatusError)
    }

    private class StrictSuspendMmsCoordinator(
        private val sendHandler: suspend (OutboundMmsRequest) -> MmsSubmissionResult = {
            MmsSubmissionResult.InFlight(
                transferId = "tx-default-1",
                mmsId = 1L,
                stagedContentUri = Uri.parse("content://mms/staged/1"),
                slotId = "slot-1",
            )
        },
    ) : MmsTransportCoordinator {
        override val transferStates = MutableStateFlow<Map<String, MmsTransferState>>(emptyMap())
        val suspendSendRequests = mutableListOf<OutboundMmsRequest>()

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

        override fun onPendingIntentResult(
            transferId: String,
            resultCode: Int,
            responseData: ByteArray?,
            httpStatusCode: Int,
        ) = Unit
    }
}

private object ComposeMmsSuspendTestFakes {
    fun buildViewModel(
        context: Context,
        coordinator: MmsTransportCoordinator,
    ): ComposeViewModel {
        val custodyHandler =
            OutboundSmsCustodyHandler(
                context = context,
                smsTransportGateway = noOpSmsGateway(),
                notificationDispatcher = noOpNotifications(),
                backgroundInboxSorter = noOpSorter(),
            )
        return ComposeViewModel(
            savedStateHandle = SavedStateHandle(),
            smsRoleController = roleController(context),
            outboundSmsCustodyHandler = custodyHandler,
            activeSimProvider = simProvider(),
            mmsTransportCoordinator = coordinator,
            mmsAttachmentUriLoader = attachmentLoader(),
            mmsCarrierConfigResolver = carrierConfigResolver(),
            mmsAttachmentPreparer = MmsAttachmentPreparer(),
            mmsSmsManagerGateway = noOpMmsGateway(),
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    fun attachmentLoader(): MmsAttachmentUriLoader =
        object : MmsAttachmentUriLoader {
            override fun inspectUri(uri: Uri): DraftMmsAttachment = DraftMmsAttachment(uri.toString(), "image/jpeg", "photo.jpg", 1024L)

            override fun readAttachmentInput(uri: Uri): MmsAttachmentInput =
                MmsAttachmentInput("image/jpeg", byteArrayOf(1, 2, 3), "photo.jpg")
        }

    private fun roleController(context: Context): SmsRoleController =
        object : SmsRoleController {
            override val packageName: String = context.packageName
            override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

            override fun isSmsRoleAvailable(): Boolean = true

            override fun isSmsRoleHeld(): Boolean = true

            override fun isNotificationsPermissionGranted(): Boolean = true

            override fun createRequestSmsRoleIntent(): Intent = Intent()

            override fun createAppInfoSettingsIntent(): Intent = Intent()
        }

    private fun simProvider(): ActiveSimProvider =
        object : ActiveSimProvider {
            override fun hasReadPhoneStatePermission(): Boolean = true

            override fun getActiveSims(): List<ActiveSimSlot> = listOf(ActiveSimSlot(1, 0, "Airtel", "Personal", isDefaultSms = true))

            override fun getDefaultSmsSubscriptionId(): Int = 1
        }

    private fun carrierConfigResolver(): MmsCarrierConfigResolver =
        object : MmsCarrierConfigResolver {
            override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig =
                MmsCarrierConfig(subscriptionId = subscriptionId, maxMessageSizeBytes = 307_200)
        }

    private fun noOpSmsGateway(): SmsTransportGateway =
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

    private fun noOpNotifications(): SmsNotificationDispatcher =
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

    private fun noOpSorter(): BackgroundInboxSorter =
        object : BackgroundInboxSorter {
            override val sortingState: StateFlow<InboxSortingState> =
                MutableStateFlow(InboxSortingState.UpToDate(0))

            override fun syncAuthorizationState() = Unit

            override fun startInitialSortIfAuthorized() = Unit
        }

    private fun noOpMmsGateway(): MmsSmsManagerGateway =
        object : MmsSmsManagerGateway {
            override fun getCarrierConfigValues(subscriptionId: Int): Bundle? = null

            override fun sendMultimediaMessage(
                subscriptionId: Int,
                contentUri: Uri,
                locationUrl: String?,
                configOverrides: Bundle?,
                sentIntent: PendingIntent?,
            ) = Unit

            override fun downloadMultimediaMessage(
                subscriptionId: Int,
                locationUrl: String,
                contentUri: Uri,
                configOverrides: Bundle?,
                downloadedIntent: PendingIntent?,
            ) = Unit
        }
}
