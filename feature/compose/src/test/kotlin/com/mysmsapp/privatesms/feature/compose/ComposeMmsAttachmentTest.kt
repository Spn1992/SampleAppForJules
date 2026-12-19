package com.mysmsapp.privatesms.feature.compose

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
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
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ComposeMmsAttachmentTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun `ComposeScreen attaches photo, updates Send button to Send MMS, and dispatches via MmsTransportCoordinator`() {
        val coordinator = RecordingComposeMmsCoordinator()
        val vm = buildViewModel(coordinator)

        composeRule.setContent {
            val state by vm.uiState.collectAsState()
            MySmsTheme {
                ComposeScreen(
                    uiState = state,
                    onRecipientsChanged = vm::onRecipientsChanged,
                    onBodyChanged = vm::onBodyChanged,
                    onSendClick = vm::onSendClicked,
                    onBackClick = {},
                    onAttachClick = { vm.onAddAttachment(Uri.parse("content://media/external/images/media/42")) },
                    onRemoveAttachment = vm::onRemoveAttachment,
                )
            }
        }

        // Prefill recipient (simulating sms: intent) — must NOT auto-send
        vm.applyDraft("+919876543210", "")
        composeRule.waitForIdle()
        assertTrue(coordinator.sentRequests.isEmpty())
        composeRule.onNodeWithText("Send SMS").assertIsDisplayed()

        // Tap attach button -> draft strip appears, live byte budget replaces GSM-7 counter, and button becomes Send MMS
        composeRule.onNodeWithTag(ComposeTestTags.ATTACH_BUTTON).performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.uiState.value.pendingAttachments.size == 1 && vm.uiState.value.mmsBudget != null
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("1 KB / 300 KB · MMS").assertIsDisplayed()
        composeRule.onNodeWithText("Send MMS").assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.ATTACHMENT_STRIP).assertIsDisplayed()
        composeRule
            .onNodeWithTag("compose_remove_attachment_0")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        // Tap Send MMS -> dispatches MmsTransportCoordinator.sendMultimediaMessage
        composeRule.onNodeWithTag(ComposeTestTags.SEND_BUTTON).performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            coordinator.sentRequests.size == 1
        }
        val sent = coordinator.sentRequests.single()
        assertEquals(listOf("+919876543210"), sent.recipients)
        assertEquals(1, sent.attachments.size)
        assertEquals("photo.jpg", sent.attachments.single().filename)
        assertTrue(vm.uiState.value.sentSuccessfully)
    }

    @Test
    fun `ComposeViewModel routes multi-recipient group message to MmsTransportCoordinator and supports attachment removal`() {
        val coordinator = RecordingComposeMmsCoordinator()
        val vm = buildViewModel(coordinator)

        vm.onAddAttachment(Uri.parse("content://media/external/images/media/7"))
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.uiState.value.pendingAttachments.size == 1
        }
        vm.onRemoveAttachment("content://media/external/images/media/7")
        assertTrue(
            vm.uiState.value.pendingAttachments
                .isEmpty(),
        )
        assertFalse(vm.uiState.value.isMmsMode)

        // Multiple recipients -> automatically switches to MMS mode
        vm.onRecipientsChanged("+919876543210, +919876543211")
        vm.onBodyChanged("Dinner at 8 PM?")
        assertTrue(vm.uiState.value.isMmsMode)

        vm.onSendClicked()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            coordinator.sentRequests.size == 1
        }
        val sent = coordinator.sentRequests.single()
        assertEquals(listOf("+919876543210", "+919876543211"), sent.recipients)
        assertEquals("Dinner at 8 PM?", sent.textBody)
        assertTrue(sent.attachments.isEmpty())
    }

    @Test
    fun `ComposeScreen offers Photo Picker and Document Picker menu when split callbacks are provided`() {
        var visualMediaClicked = false
        var documentClicked = false
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            recipients = "+919876543210",
                            body = "Hello",
                            isSmsRoleHeld = true,
                        ),
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                    onAttachVisualMediaClick = { visualMediaClicked = true },
                    onAttachDocumentClick = { documentClicked = true },
                )
            }
        }

        // Plain single-recipient SMS keeps Standard counter
        composeRule
            .onNodeWithText(
                com.mysmsapp.privatesms.core.telephony.SmsSegmentCounter
                    .calculate("Hello")
                    .formatUserSummary(),
            ).assertIsDisplayed()

        composeRule.onNodeWithTag(ComposeTestTags.ATTACH_BUTTON).performClick()
        composeRule.onNodeWithText("Photos & videos").assertIsDisplayed().performClick()
        assertTrue(visualMediaClicked)

        composeRule.onNodeWithTag(ComposeTestTags.ATTACH_BUTTON).performClick()
        composeRule.onNodeWithText("Audio & contact card").assertIsDisplayed().performClick()
        assertTrue(documentClicked)
    }

    private fun buildViewModel(coordinator: RecordingComposeMmsCoordinator): ComposeViewModel {
        val gateway =
            object : SmsTransportGateway {
                override fun sendTextSms(
                    subId: Int,
                    destinationAddress: String,
                    body: String,
                    sentIntent: PendingIntent?,
                ) {
                    // No-op in test
                }

                override fun downloadMultimediaMessage(
                    subId: Int,
                    contentLocation: String,
                    destinationContentUri: Uri,
                    downloadedIntent: PendingIntent?,
                ) {
                    // No-op in test
                }
            }
        val notifications =
            object : SmsNotificationDispatcher {
                override fun ensureChannelsRegistered() {
                    // No-op
                }

                override fun notifyIncomingSms(
                    messageUri: Uri?,
                    sender: String,
                    body: String,
                    subId: Int,
                    threadId: Long?,
                ) {
                    // No-op
                }

                override fun notifyIncomingMms(
                    mmsUri: Uri?,
                    sender: String?,
                    subject: String?,
                    retryableDownloadPending: Boolean,
                    subId: Int,
                    threadId: Long?,
                ) {
                    // No-op
                }

                override fun notifyFailedMessage(
                    messageUri: Uri?,
                    recipient: String,
                ) {
                    // No-op
                }
            }
        val sorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() {
                    // No-op
                }

                override fun startInitialSortIfAuthorized() {
                    // No-op
                }
            }
        val simProvider =
            object : ActiveSimProvider {
                override fun hasReadPhoneStatePermission(): Boolean = true

                override fun getActiveSims(): List<ActiveSimSlot> =
                    listOf(
                        ActiveSimSlot(
                            subscriptionId = 1,
                            simSlotIndex = 0,
                            carrierName = "Airtel",
                            displayName = "Airtel",
                            isDefaultSms = true,
                        ),
                    )

                override fun getDefaultSmsSubscriptionId(): Int = 1
            }
        val roleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = 34

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        val loader =
            object : MmsAttachmentUriLoader {
                override fun inspectUri(uri: Uri): DraftMmsAttachment =
                    DraftMmsAttachment(
                        uri = uri.toString(),
                        contentType = "image/jpeg",
                        displayName = "photo.jpg",
                        sizeBytes = 50_000L,
                    )

                override fun readAttachmentInput(uri: Uri): MmsAttachmentInput =
                    MmsAttachmentInput(
                        contentType = "image/jpeg",
                        bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()),
                        filename = "photo.jpg",
                    )
            }
        val carrierConfigResolver =
            object : MmsCarrierConfigResolver {
                override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig =
                    MmsCarrierConfig(
                        subscriptionId = subscriptionId,
                        maxMessageSizeBytes = 307_200, // 300 KiB
                    )
            }
        return ComposeViewModel(
            savedStateHandle = SavedStateHandle(),
            smsRoleController = roleController,
            outboundSmsCustodyHandler = OutboundSmsCustodyHandler(context, gateway, notifications, sorter),
            activeSimProvider = simProvider,
            mmsTransportCoordinator = coordinator,
            mmsAttachmentUriLoader = loader,
            mmsCarrierConfigResolver = carrierConfigResolver,
            mmsAttachmentPreparer = MmsAttachmentPreparer(),
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    private class RecordingComposeMmsCoordinator : MmsTransportCoordinator {
        override val transferStates = MutableStateFlow<Map<String, MmsTransferState>>(emptyMap())
        val sentRequests = ArrayList<OutboundMmsRequest>()

        override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult {
            sentRequests += request
            return MmsSubmissionResult.InFlight(
                transferId = "tx-compose-${sentRequests.size}",
                mmsId = 900L + sentRequests.size,
                stagedContentUri = Uri.parse("content://mms/staged/compose"),
                slotId = "slot-compose",
            )
        }

        override fun handleInboundWapPush(
            rawPduBytes: ByteArray,
            subscriptionId: Int,
            autoDownload: Boolean,
        ): InboundWapPushOutcome = error("Not used")

        override fun retryDownloadNotification(
            notificationMmsId: Long,
            contentLocation: String,
            transactionId: String,
            subscriptionId: Int,
        ): MmsSubmissionResult = error("Not used")

        override fun retryFailedOutboundMms(
            mmsId: Long,
            subscriptionIdOverride: Int?,
        ): MmsSubmissionResult = error("Not used")

        override fun onPendingIntentResult(
            transferId: String,
            resultCode: Int,
            responseData: ByteArray?,
            httpStatusCode: Int,
        ) {
            // No-op
        }
    }
}
