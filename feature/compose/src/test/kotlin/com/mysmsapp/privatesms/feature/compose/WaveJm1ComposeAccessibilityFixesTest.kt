package com.mysmsapp.privatesms.feature.compose

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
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
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSmsManagerGateway
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveJm1ComposeAccessibilityFixesTest {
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
    fun resolveAccessibleSmsSendDelaySeconds_scalesForAccessibilityTimeoutAndCapsAtMax() {
        assertEquals(0, resolveAccessibleSmsSendDelaySeconds(baseDelaySeconds = 0, recommendedTimeoutMillis = 30_000L))
        assertEquals(3, resolveAccessibleSmsSendDelaySeconds(baseDelaySeconds = 3, recommendedTimeoutMillis = null))
        assertEquals(3, resolveAccessibleSmsSendDelaySeconds(baseDelaySeconds = 3, recommendedTimeoutMillis = 3_000L))
        assertEquals(15, resolveAccessibleSmsSendDelaySeconds(baseDelaySeconds = 3, recommendedTimeoutMillis = 15_000L))
        assertEquals(
            MAX_SMS_SEND_DELAY_SECONDS,
            resolveAccessibleSmsSendDelaySeconds(baseDelaySeconds = 5, recommendedTimeoutMillis = Long.MAX_VALUE),
        )
    }

    @Test
    fun pauseResumeExtendAndAccessibilityTimeout_controlSendDelayCountdown() {
        val sent = mutableListOf<String>()
        val viewModel =
            buildViewModel(
                delayRawValue = "3",
                onSendSms = { _, _, body -> sent += body },
            )
        ShadowLooper.idleMainLooper()
        viewModel.onAccessibilityRecommendedSendDelayMillisChanged(10_000L)
        viewModel.onRecipientsChanged("+919876543210")
        viewModel.onBodyChanged("Adjustable timing SMS")
        viewModel.onSendClicked()

        // Scaled up from 3s to 10s via AccessibilityManager recommendation
        assertEquals(10, viewModel.uiState.value.pendingSmsSendCountdownSeconds)
        assertFalse(viewModel.uiState.value.isPendingSmsSendPaused)

        ShadowLooper.idleMainLooper(2, TimeUnit.SECONDS)
        assertEquals(8, viewModel.uiState.value.pendingSmsSendCountdownSeconds)

        // Pause freezes the countdown across time advancement
        viewModel.onTogglePausePendingSmsSend()
        assertTrue(viewModel.uiState.value.isPendingSmsSendPaused)
        ShadowLooper.idleMainLooper(15, TimeUnit.SECONDS)
        assertEquals(8, viewModel.uiState.value.pendingSmsSendCountdownSeconds)
        assertTrue(sent.isEmpty())

        // Extend adds +10s while paused
        viewModel.onExtendPendingSmsSend()
        assertEquals(18, viewModel.uiState.value.pendingSmsSendCountdownSeconds)
        assertTrue(viewModel.uiState.value.isPendingSmsSendPaused)

        // Resume restarts countdown from 18s and dispatches upon completion
        viewModel.onTogglePausePendingSmsSend()
        assertFalse(viewModel.uiState.value.isPendingSmsSendPaused)
        ShadowLooper.idleMainLooper(18, TimeUnit.SECONDS)
        ShadowLooper.idleMainLooper()

        assertEquals(listOf("Adjustable timing SMS"), sent)
    }

    @Test
    fun thirtySecondPreset_supportsAtLeastTenRepeatedExtensions() {
        val viewModel = buildViewModel(delayRawValue = "30", onSendSms = { _, _, _ -> })
        ShadowLooper.idleMainLooper()
        assertEquals(30, viewModel.uiState.value.smsSendDelaySeconds)

        viewModel.onRecipientsChanged("+919876543210")
        viewModel.onBodyChanged("Longer delay SMS")
        viewModel.onSendClicked()
        assertEquals(30, viewModel.uiState.value.pendingSmsSendCountdownSeconds)

        repeat(10) { index ->
            viewModel.onExtendPendingSmsSend()
            assertEquals(30 + (index + 1) * SEND_DELAY_EXTEND_SECONDS, viewModel.uiState.value.pendingSmsSendCountdownSeconds)
        }
        assertEquals(130, viewModel.uiState.value.pendingSmsSendCountdownSeconds)
    }

    private fun contentDescriptionOfTag(tag: String): String =
        composeRule
            .onNodeWithTag(tag)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.ContentDescription)
            ?.firstOrNull()
            .orEmpty()

    private fun visibleTextOfTag(tag: String): String =
        composeRule
            .onNodeWithTag(tag)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.Text)
            ?.joinToString(separator = " ") { it.text }
            .orEmpty()

    @Test
    fun countdownBanner_avoidsPerSecondLiveRegionSpamAndMatchesLabelInName() {
        var remaining by mutableIntStateOf(8)
        var paused by mutableStateOf(false)
        var extendedClicks = 0

        composeRule.setContent {
            MySmsTheme {
                ComposeSendDelayCountdownBanner(
                    remainingSeconds = remaining,
                    isPaused = paused,
                    onCancelClick = {},
                    onSendNowClick = {},
                    onTogglePauseClick = { paused = !paused },
                    onExtendClick = {
                        extendedClicks++
                        remaining += SEND_DELAY_EXTEND_SECONDS
                    },
                )
            }
        }
        composeRule.waitForIdle()

        val statusTextTag = "send_delay_countdown_status"
        composeRule
            .onNodeWithTag(ComposeTestTags.SEND_DELAY_COUNTDOWN_BANNER)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithTag(statusTextTag)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        val initialAnnouncement = contentDescriptionOfTag(statusTextTag)
        assertEquals("Sending SMS in 8 seconds…", initialAnnouncement)

        assertUndoButtonLabelInName()

        // Per-second ticks 8 -> 7 -> 6 must NOT churn the polite live-region announcement
        remaining = 7
        composeRule.waitForIdle()
        remaining = 6
        composeRule.waitForIdle()
        assertEquals(initialAnnouncement, contentDescriptionOfTag(statusTextTag))

        // Pausing updates the polite live-region announcement
        composeRule
            .onNodeWithTag(
                ComposeTestTags.SEND_DELAY_PAUSE_RESUME_BUTTON,
            ).assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        val pausedAnnouncement = contentDescriptionOfTag(statusTextTag)
        assertTrue("Paused announcement should announce pause state, was: $pausedAnnouncement", pausedAnnouncement.contains("paused"))

        // Extending (+10s) triggers callback and updates announcement
        composeRule
            .onNodeWithTag(ComposeTestTags.SEND_DELAY_EXTEND_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertEquals(1, extendedClicks)
        val extendedAnnouncement = contentDescriptionOfTag(statusTextTag)
        assertTrue("Extended announcement should announce 16 seconds, was: $extendedAnnouncement", extendedAnnouncement.contains("16"))
    }

    @Test
    fun sendAsSmsOverrideAndAttachButton_meetLabelInNameAndDecorativeIconRules() {
        composeRule.setContent {
            MySmsTheme {
                ComposeLongSmsAutoMmsRow(onSendAsSmsClick = {})
                ComposeAttachControlButton(
                    enabled = true,
                    attachMenuExpanded = false,
                    onExpandChange = {},
                    onAttachClick = {},
                    onAttachVisualMediaClick = null,
                    onAttachContactClick = null,
                    onAttachDocumentClick = null,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ComposeTestTags.FORCE_SMS_OVERRIDE_CHIP).assertIsDisplayed()
        val sendAsSmsVisibleLabel = visibleTextOfTag(ComposeTestTags.FORCE_SMS_OVERRIDE_CHIP)
        val sendAsSmsCd = contentDescriptionOfTag(ComposeTestTags.FORCE_SMS_OVERRIDE_CHIP)
        assertEquals("Send as SMS", sendAsSmsVisibleLabel)
        assertTrue(
            "Send as SMS accessible name must start with exact visible phrase '$sendAsSmsVisibleLabel', was: $sendAsSmsCd",
            sendAsSmsCd.startsWith(sendAsSmsVisibleLabel),
        )

        val repeatedAttachIconNodes =
            composeRule
                .onAllNodesWithContentDescription("Attach media", useUnmergedTree = true)
                .fetchSemanticsNodes()
        assertEquals(
            "Decorative AttachFile icon inside labeled Attach button must use contentDescription = null",
            0,
            repeatedAttachIconNodes.size,
        )
    }

    private fun buildViewModel(
        delayRawValue: String,
        onSendSms: (Int, String, String) -> Unit,
    ): ComposeViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val entity =
            AppMetadataEntity(
                metadataKey = KEY_SMS_SEND_DELAY_SECONDS,
                metadataValue = delayRawValue,
                createdAtEpochMillis = 1L,
                updatedAtEpochMillis = 1L,
            )
        val flow = MutableStateFlow<AppMetadataEntity?>(entity)
        val dao =
            object : AppMetadataDao {
                override fun observeByKey(key: String): Flow<AppMetadataEntity?> =
                    if (key == KEY_SMS_SEND_DELAY_SECONDS) flow else flowOf(null)

                override suspend fun getByKey(key: String): AppMetadataEntity? = if (key == KEY_SMS_SEND_DELAY_SECONDS) flow.value else null

                override suspend fun upsert(entity: AppMetadataEntity) = Unit

                override suspend fun deleteByKey(key: String) = Unit
            }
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
                override fun inspectUri(uri: Uri): DraftMmsAttachment = DraftMmsAttachment(uri.toString(), "image/jpeg", "a.jpg", 1024L)

                override fun readAttachmentInput(uri: Uri): MmsAttachmentInput = MmsAttachmentInput("image/jpeg", byteArrayOf(1), "a.jpg")
            }
        val carrierResolver =
            object : MmsCarrierConfigResolver {
                override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig =
                    MmsCarrierConfig(subscriptionId = subscriptionId, maxMessageSizeBytes = 307_200)
            }
        val mmsGateway =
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
        val coordinator =
            object : MmsTransportCoordinator {
                override val transferStates = MutableStateFlow<Map<String, MmsTransferState>>(emptyMap())

                override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult = error("Not used")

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
            mmsCarrierConfigResolver = carrierResolver,
            mmsAttachmentPreparer = MmsAttachmentPreparer(),
            appMetadataDao = dao,
            mmsSmsManagerGateway = mmsGateway,
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    private fun assertUndoButtonLabelInName() {
        composeRule.onNodeWithTag(ComposeTestTags.SEND_DELAY_CANCEL_BUTTON).assertHeightIsAtLeast(48.dp)
        val undoVisibleLabel = visibleTextOfTag(ComposeTestTags.SEND_DELAY_CANCEL_BUTTON)
        val undoCd = contentDescriptionOfTag(ComposeTestTags.SEND_DELAY_CANCEL_BUTTON)
        assertEquals("Undo", undoVisibleLabel)
        assertTrue(
            "Undo contentDescription must start with visible label '$undoVisibleLabel', was: $undoCd",
            undoCd.startsWith(undoVisibleLabel),
        )
    }
}
