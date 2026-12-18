package com.mysmsapp.privatesms.feature.compose

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.speech.RecognizerIntent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.QuickReplyDefaults
import com.mysmsapp.privatesms.core.common.VoiceTypingSupport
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveT2ComposeExtrasTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun sharedAttachmentUris_validAttachmentIsStagedAndUnsupportedOrOversizedSurfaceInlineError() {
        val inspectMap =
            mapOf(
                "content://shared/photo.jpg" to
                    DraftMmsAttachment(
                        uri = "content://shared/photo.jpg",
                        contentType = "image/jpeg",
                        displayName = "photo.jpg",
                        sizeBytes = 64_000L,
                    ),
                "content://shared/archive.zip" to
                    DraftMmsAttachment(
                        uri = "content://shared/archive.zip",
                        contentType = "application/zip",
                        displayName = "archive.zip",
                        sizeBytes = 10_000L,
                    ),
                "content://shared/huge.pdf" to
                    DraftMmsAttachment(
                        uri = "content://shared/huge.pdf",
                        contentType = "application/pdf",
                        displayName = "huge.pdf",
                        sizeBytes = 600_000L,
                    ),
            )
        val viewModel = buildViewModel(inspectMap = inspectMap)

        viewModel.stageSharedAttachmentUriStrings(
            listOf(
                "content://shared/photo.jpg",
                "content://shared/archive.zip",
                "content://shared/huge.pdf",
            ),
        )

        val context = ApplicationProvider.getApplicationContext<Context>()
        val state = viewModel.uiState.value
        assertEquals(1, state.pendingAttachments.size)
        assertEquals("content://shared/photo.jpg", state.pendingAttachments.first().uri)
        val attachmentError = state.attachmentValidationErrorText?.resolve(context)
        assertNotNull(attachmentError)
        assertTrue(attachmentError!!.contains("isn't a supported file type"))
        assertTrue(attachmentError.contains("MMS size limit"))

        composeRule.setContent {
            val uiState by viewModel.uiState.collectAsState()
            MySmsTheme {
                ComposeScreen(
                    uiState = uiState,
                    onRecipientsChanged = viewModel::onRecipientsChanged,
                    onBodyChanged = viewModel::onBodyChanged,
                    onSendClick = viewModel::onSendClicked,
                    onBackClick = {},
                )
            }
        }

        composeRule.onNodeWithTag(ComposeTestTags.ATTACHMENT_ERROR_BANNER).assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.ATTACHMENT_STRIP).assertIsDisplayed()
    }

    @Test
    fun signaturePreview_reflectsPerSimOverrideAndCountsTowardLiveSegmentsAndSendPayload() {
        val sentBodies = mutableListOf<String>()
        val viewModel = buildViewModel(onSendSms = { _, _, body -> sentBodies += body })

        viewModel.onRecipientsChanged("+919876543210")
        viewModel.setGlobalSignature("-- Sent via PrivateSMS")
        viewModel.setPerSimSignature(subscriptionId = 2, signature = "-- Work SIM")
        viewModel.setSignatureEnabled(true)
        viewModel.onBodyChanged("A".repeat(150))

        // SIM 1 uses global signature: 150 + 1 (\n) + 22 = 173 chars -> 2 segments
        assertEquals("-- Sent via PrivateSMS", viewModel.uiState.value.activeSignature)
        assertEquals(173, viewModel.uiState.value.effectiveBodyWithSignature.length)

        composeRule.setContent {
            val uiState by viewModel.uiState.collectAsState()
            MySmsTheme {
                ComposeScreen(
                    uiState = uiState,
                    onRecipientsChanged = viewModel::onRecipientsChanged,
                    onBodyChanged = viewModel::onBodyChanged,
                    onSendClick = viewModel::onSendClicked,
                    onBackClick = {},
                    onSelectSim = viewModel::onSelectSim,
                )
            }
        }

        composeRule.onNodeWithTag(ComposeTestTags.SIGNATURE_PREVIEW).assertIsDisplayed()
        composeRule.onNodeWithText("-- Sent via PrivateSMS", substring = true).assertIsDisplayed()
        composeRule
            .onNodeWithTag(ComposeTestTags.SEGMENT_COUNTER)
            .assertIsDisplayed()
            .assertTextContains("2 SMS", substring = true)

        // Switch to SIM 2 -> per-SIM override takes precedence
        viewModel.onSelectSim(2)
        composeRule.waitForIdle()

        assertEquals("-- Work SIM", viewModel.uiState.value.activeSignature)
        composeRule.onNodeWithText("-- Work SIM", substring = true).assertIsDisplayed()

        viewModel.onSendClicked()
        assertEquals(1, sentBodies.size)
        assertTrue(sentBodies.first().endsWith("\n-- Work SIM"))
    }

    @Test
    fun quickReplyTemplates_expandAndInsertIntoComposeBody() {
        val viewModel = buildViewModel()
        composeRule.setContent {
            val uiState by viewModel.uiState.collectAsState()
            MySmsTheme {
                ComposeScreen(
                    uiState = uiState,
                    onRecipientsChanged = viewModel::onRecipientsChanged,
                    onBodyChanged = viewModel::onBodyChanged,
                    onSendClick = viewModel::onSendClicked,
                    onBackClick = {},
                    onInsertQuickReplyTemplate = viewModel::onInsertQuickReplyTemplate,
                )
            }
        }

        composeRule.onNodeWithTag(ComposeTestTags.QUICK_REPLY_TOGGLE_BUTTON).assertIsDisplayed().performClick()
        composeRule.onNodeWithTag(ComposeTestTags.QUICK_REPLY_STRIP).assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.quickReplyChip(0)).assertIsDisplayed().performClick()

        assertEquals(QuickReplyDefaults.DEFAULT_TEMPLATES.first(), viewModel.uiState.value.body)
    }

    @Test
    fun voiceTyping_buildsSystemRecognizerIntentAndShowsFallbackHintWhenUnavailable() {
        val intent = VoiceTypingSupport.buildRecognizeSpeechIntent("Speak your message")
        assertEquals(RecognizerIntent.ACTION_RECOGNIZE_SPEECH, intent.action)
        assertEquals(
            RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
            intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL),
        )

        val resultIntent =
            Intent().apply {
                putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, arrayListOf("See you at 5 PM"))
            }
        assertEquals("See you at 5 PM", VoiceTypingSupport.extractSpokenText(Activity.RESULT_OK, resultIntent))
        assertNull(VoiceTypingSupport.extractSpokenText(Activity.RESULT_CANCELED, resultIntent))

        val viewModel = buildViewModel()
        composeRule.setContent {
            val uiState by viewModel.uiState.collectAsState()
            MySmsTheme {
                ComposeScreen(
                    uiState = uiState,
                    onRecipientsChanged = viewModel::onRecipientsChanged,
                    onBodyChanged = viewModel::onBodyChanged,
                    onSendClick = viewModel::onSendClicked,
                    onBackClick = {},
                    onVoiceTypingClick = {
                        viewModel.onVoiceTypingUnavailable("No speech recognizer is installed on this device.")
                    },
                )
            }
        }

        composeRule.onNodeWithTag(ComposeTestTags.VOICE_TYPING_BUTTON).assertIsDisplayed().performClick()
        composeRule
            .onNodeWithTag(ComposeTestTags.VOICE_TYPING_HINT_BANNER)
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("No speech recognizer", substring = true)
            .assertIsDisplayed()
    }

    @Test
    fun composeDestination_roundTripsEncodedAttachmentUris() {
        val uris = listOf("content://media/external/images/media/1", "content://media/external/images/media/2")
        val encoded = ComposeDestination.encodeAttachmentUris(uris)
        assertEquals(uris, ComposeDestination.decodeAttachmentUris(encoded))
    }

    private fun buildViewModel(
        inspectMap: Map<String, DraftMmsAttachment> = emptyMap(),
        onSendSms: (Int, String, String) -> Unit = { _, _, _ -> },
    ): ComposeViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val gateway =
            object : SmsTransportGateway {
                override fun sendTextSms(
                    subId: Int,
                    destinationAddress: String,
                    body: String,
                    sentIntent: PendingIntent?,
                ) {
                    onSendSms(subId, destinationAddress, body)
                }

                override fun downloadMultimediaMessage(
                    subId: Int,
                    contentLocation: String,
                    destinationContentUri: Uri,
                    downloadedIntent: PendingIntent?,
                ) = Unit
            }
        val notifications =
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
        val sorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit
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
                            displayName = "Personal",
                            isDefaultSms = true,
                        ),
                        ActiveSimSlot(
                            subscriptionId = 2,
                            simSlotIndex = 1,
                            carrierName = "Jio",
                            displayName = "Work",
                            isDefaultSms = false,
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
                    inspectMap[uri.toString()]
                        ?: DraftMmsAttachment(
                            uri = uri.toString(),
                            contentType = "image/jpeg",
                            displayName = "default.jpg",
                            sizeBytes = 32_000L,
                        )

                override fun readAttachmentInput(uri: Uri): MmsAttachmentInput =
                    MmsAttachmentInput(
                        contentType = "image/jpeg",
                        bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()),
                        filename = "default.jpg",
                    )
            }
        val carrierConfigResolver =
            object : MmsCarrierConfigResolver {
                override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig =
                    MmsCarrierConfig(
                        subscriptionId = subscriptionId,
                        maxMessageSizeBytes = 307_200,
                    )
            }
        val coordinator =
            object : MmsTransportCoordinator {
                override val transferStates = MutableStateFlow<Map<String, MmsTransferState>>(emptyMap())

                override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult =
                    MmsSubmissionResult.InFlight(
                        transferId = "tx-1",
                        mmsId = 101L,
                        stagedContentUri = Uri.parse("content://mms/staged/1"),
                        slotId = "slot-1",
                    )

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
                ) = Unit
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
}
