package com.mysmsapp.privatesms.feature.compose

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.PRIVATE_SMS_FILTER_CHIP_CHECK_TAG
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.SmsSimpleCharacterTransliterator
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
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
import org.junit.Assert.assertNotNull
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
class WaveAu4ComposeFixesTest {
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
    fun composeViewModel_partialUnreadableMmsAbortsDispatchPreservesDraftAndNamesFile() {
        val goodUri = "content://media/external/images/media/101"
        val badUri = "content://media/external/images/media/102"
        val coordinator = WaveAu4TestFixtures.RecordingMmsCoordinator()
        val loader = WaveAu4TestFixtures.partialAttachmentLoader(goodUri = goodUri, badUri = badUri)
        val viewModel = WaveAu4TestFixtures.buildViewModel(coordinator = coordinator, loader = loader)

        viewModel.onRecipientsChanged("+919876543210")
        viewModel.onBodyChanged("See attached photos")
        viewModel.stageSharedAttachmentUris(listOf(Uri.parse(goodUri), Uri.parse(badUri)))
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            viewModel.uiState.value.pendingAttachments.size == 2
        }

        viewModel.onSendClicked()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            viewModel.uiState.value.isStatusError && !viewModel.uiState.value.isSending
        }

        val state = viewModel.uiState.value
        assertTrue("MMS dispatch must abort on partial attachment read failure", coordinator.sentRequests.isEmpty())
        assertFalse(state.sentSuccessfully)
        assertTrue(state.isStatusError)
        assertEquals("See attached photos", state.body)
        assertEquals(2, state.pendingAttachments.size)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val error = state.statusText?.resolve(context).orEmpty()
        assertTrue("Error should name unreadable file display name", error.contains("corrupted.jpg"))
        assertFalse("Error must never expose raw content URI", error.contains("content://"))
    }

    @Test
    fun strictMmsAttachmentLoadResult_sanitizesRawContentUriInDisplayName() {
        val unreadable =
            StrictMmsAttachmentLoadResult.Unreadable(
                listOf(
                    DraftMmsAttachment(
                        uri = "content://media/external/images/media/99",
                        contentType = "image/jpeg",
                        displayName = "content://media/external/images/media/99",
                        sizeBytes = 128L,
                    ),
                ),
            )
        val message = unreadable.formatErrorMessage()
        assertFalse("Formatted error must never expose raw content URI", message.contains("content://"))
        assertTrue(message.contains("attachment"))
    }

    @Test
    fun composeRoute_propagatesSendAndScheduleConfirmationMessages() {
        val viewModel = WaveAu4TestFixtures.buildViewModel()
        viewModel.onRecipientsChanged("+919876543210")
        viewModel.onBodyChanged("Hello confirmation")
        val sentConfirmations = mutableListOf<String>()
        val scheduledConfirmations = mutableListOf<String>()

        composeRule.setContent {
            MySmsTheme {
                ComposeRoute(
                    viewModel = viewModel,
                    onBackClick = {},
                    onMessageSent = { sentConfirmations += it },
                    onMessageScheduled = { scheduledConfirmations += it },
                )
                ObserveComposeCompletionEffects(
                    uiState =
                        ComposeUiState(
                            scheduledSuccessfully = true,
                            scheduledConfirmationMessage = "Scheduled SMS for Tomorrow, 8:30 AM.",
                        ),
                    defaultSentConfirmation = "Sent",
                    defaultScheduledConfirmation = "Scheduled",
                    onMessageSent = {},
                    onMessageSentWithConfirmation = null,
                    onMessageScheduled = { scheduledConfirmations += it },
                )
            }
        }

        viewModel.onSendClicked()
        composeRule.waitUntil(timeoutMillis = 3_000L) { sentConfirmations.isNotEmpty() }

        assertEquals(listOf("Message is on its way."), sentConfirmations)
        assertEquals(listOf("Scheduled SMS for Tomorrow, 8:30 AM."), scheduledConfirmations)
    }

    @Test
    fun composeScreen_simpleCharsFilterChipExposesCheckmarkAndSemantics() {
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            body = "Smart \u201Cquotes\u201D test",
                            simpleCharactersEnabled = false,
                        ),
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                    onToggleSimpleCharacters = {},
                )
            }
        }

        composeRule
            .onNodeWithTag(ComposeTestTags.SIMPLE_CHARS_TOGGLE)
            .assertIsDisplayed()
            .assertIsNotSelected()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription))
        composeRule
            .onNodeWithTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG, useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Test
    fun composeScreen_selectedSimpleCharsFilterChipShowsNonColorCheckmark() {
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            body = "Smart \u201Cquotes\u201D test",
                            simpleCharactersEnabled = true,
                        ),
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                    onToggleSimpleCharacters = {},
                )
            }
        }

        composeRule
            .onNodeWithTag(ComposeTestTags.SIMPLE_CHARS_TOGGLE)
            .assertIsDisplayed()
            .assertIsSelected()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG, useUnmergedTree = true)
            .assertExists()
    }

    @Test
    fun composeStatusCounter_appliesWarningStylesAndPreservesMmsOverBudgetStyle() {
        var normalStyle: Pair<Color, FontWeight>? = null
        var multipartStyle: Pair<Color, FontWeight>? = null
        var ucs2Style: Pair<Color, FontWeight>? = null
        var overBudgetStyle: Pair<Color, FontWeight>? = null
        var expectedColors: Triple<Color, Color, Color>? = null

        composeRule.setContent {
            MySmsTheme {
                val colors = MaterialTheme.colorScheme
                expectedColors = Triple(colors.onSurfaceVariant, colors.tertiary, colors.error)
                normalStyle = resolveComposeStatusCounterStyle(false, SmsSegmentWarningLevel.NONE)
                multipartStyle = resolveComposeStatusCounterStyle(false, SmsSegmentWarningLevel.MULTIPART)
                ucs2Style = resolveComposeStatusCounterStyle(false, SmsSegmentWarningLevel.UCS2)
                overBudgetStyle = resolveComposeStatusCounterStyle(true, SmsSegmentWarningLevel.NONE)
            }
        }
        composeRule.waitForIdle()

        val (onSurfaceVariant, tertiary, error) = requireNotNull(expectedColors)
        assertEquals(onSurfaceVariant to FontWeight.Normal, normalStyle)
        assertEquals(tertiary to FontWeight.Medium, multipartStyle)
        assertEquals(error to FontWeight.Medium, ucs2Style)
        assertEquals(error to FontWeight.SemiBold, overBudgetStyle)
    }

    @Test
    fun composeStatusCounter_displaysRemainingCharsAndUpdatesForSimpleCharacters() {
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            body = "Smart \u201Cquotes\u201D test",
                            simpleCharactersEnabled = false,
                        ),
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                    onToggleSimpleCharacters = {},
                )
            }
        }

        composeRule
            .onNodeWithTag(ComposeTestTags.SEGMENT_COUNTER)
            .assertIsDisplayed()
            .assertTextContains("UCS-2", substring = true)
        composeRule
            .onNodeWithTag(ComposeTestTags.SEGMENT_REMAINING_COUNTER)
            .assertIsDisplayed()
            .assertTextContains("51 left", substring = true)
    }

    @Test
    fun composeStatusCounter_switchesRemainingCharsToGsm7WhenSimpleCharactersEnabled() {
        assertEquals("नमस्ते 😊 \"hi\"", SmsSimpleCharacterTransliterator.transliterate("नमस्ते 😊 “hi”"))

        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            body = "Smart \u201Cquotes\u201D test",
                            simpleCharactersEnabled = true,
                        ),
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                    onToggleSimpleCharacters = {},
                )
            }
        }

        composeRule
            .onNodeWithTag(ComposeTestTags.SEGMENT_COUNTER)
            .assertIsDisplayed()
            .assertTextContains("GSM-7", substring = true)
        composeRule
            .onNodeWithTag(ComposeTestTags.SEGMENT_REMAINING_COUNTER)
            .assertIsDisplayed()
            .assertTextContains("141 left", substring = true)
    }

    @Test
    fun composeScreen_scheduleSheetShowsRemainingCharactersAndEncoding() {
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            recipients = "+919876543210",
                            body = "Smart \u201Cquotes\u201D test",
                            simpleCharactersEnabled = true,
                            showScheduleSheet = true,
                        ),
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                )
            }
        }

        val summaryNode = composeRule.onNodeWithText("141 left (Standard)", substring = true)
        assertNotNull(summaryNode)
        summaryNode.assertIsDisplayed()
    }
}

private object WaveAu4TestFixtures {
    class RecordingMmsCoordinator : MmsTransportCoordinator {
        val sentRequests = mutableListOf<OutboundMmsRequest>()
        override val transferStates: StateFlow<Map<String, MmsTransferState>> = MutableStateFlow(emptyMap())

        override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult {
            sentRequests += request
            return MmsSubmissionResult.InFlight(
                transferId = "tx-${sentRequests.size}",
                mmsId = 900L + sentRequests.size,
                stagedContentUri = Uri.parse("content://mms/staged/test"),
                slotId = "slot-test",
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
        ) = Unit
    }

    fun partialAttachmentLoader(
        goodUri: String,
        badUri: String,
    ): MmsAttachmentUriLoader =
        object : MmsAttachmentUriLoader {
            override fun inspectUri(uri: Uri): DraftMmsAttachment? =
                when (uri.toString()) {
                    goodUri ->
                        DraftMmsAttachment(
                            uri = goodUri,
                            contentType = "image/jpeg",
                            displayName = "good.jpg",
                            sizeBytes = 64L,
                        )
                    badUri ->
                        DraftMmsAttachment(
                            uri = badUri,
                            contentType = "image/jpeg",
                            displayName = "corrupted.jpg",
                            sizeBytes = 64L,
                        )
                    else -> null
                }

            override fun readAttachmentInput(uri: Uri): MmsAttachmentInput? =
                if (uri.toString() == goodUri) {
                    MmsAttachmentInput(
                        contentType = "image/jpeg",
                        bytes = byteArrayOf(1, 2, 3),
                        filename = "good.jpg",
                    )
                } else {
                    null
                }
        }

    fun buildViewModel(
        coordinator: MmsTransportCoordinator? = null,
        loader: MmsAttachmentUriLoader? = null,
    ): ComposeViewModel {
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

                override fun refreshInboxIfAuthorized() = Unit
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
        val custody =
            OutboundSmsCustodyHandler(
                context = context,
                smsTransportGateway = noOpGateway,
                notificationDispatcher = noOpNotifications,
                backgroundInboxSorter = noOpSorter,
            )
        return ComposeViewModel(
            savedStateHandle = SavedStateHandle(),
            smsRoleController = roleController,
            outboundSmsCustodyHandler = custody,
            mmsTransportCoordinator = coordinator,
            mmsAttachmentUriLoader = loader,
            ioDispatcher = Dispatchers.Unconfined,
        )
    }
}
