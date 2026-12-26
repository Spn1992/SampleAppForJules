package com.mysmsapp.privatesms.feature.compose

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Bundle
import android.telephony.SmsManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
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
import com.mysmsapp.privatesms.core.telephony.mms.carrier.LongSmsToMmsConversionMode
import com.mysmsapp.privatesms.core.telephony.mms.carrier.LongSmsToMmsPolicy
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveV1ComposeMmsSubjectAndLongSmsTest {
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
    fun composeScreenComponents_hasNoRedundantExperimentalFoundationApiOptInAndSendButtonWorks() {
        val sourceFile =
            File(
                "src/main/kotlin/com/mysmsapp/privatesms/feature/compose/ComposeScreenComponents.kt",
            )
        assertTrue("Expected ComposeScreenComponents.kt to exist", sourceFile.exists())
        val text = sourceFile.readText()
        assertFalse(
            "Redundant ExperimentalFoundationApi OptIn/import must stay removed",
            text.contains("ExperimentalFoundationApi"),
        )

        var clicked = 0
        var scheduled = 0
        composeRule.setContent {
            MySmsTheme {
                ComposeSendActionButton(
                    uiState =
                        ComposeUiState(
                            recipients = "+919876543210",
                            body = "Hello",
                            isSmsRoleHeld = true,
                        ),
                    onSendClick = { clicked += 1 },
                    onScheduleLongPress = { scheduled += 1 },
                )
            }
        }

        val sendNode = composeRule.onNodeWithTag(ComposeTestTags.SEND_BUTTON)
        sendNode
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, clicked)
        assertEquals(0, scheduled)
    }

    @Test
    fun mmsSubjectHelpers_sanitizeStripLineBreaksCapLengthAndStripDuplicatedHeaderPrefix() {
        val raw = "Line1\nLine2\r\nLine3\u2028" + "X".repeat(60)
        val sanitized = sanitizeMmsSubjectInput(raw)
        assertEquals(MMS_SUBJECT_MAX_LENGTH, sanitized.length)
        assertFalse(sanitized.contains('\n'))
        assertFalse(sanitized.contains('\r'))
        assertFalse(sanitized.contains('\u2028'))

        assertNull(normalizeMmsSubjectForSend("   \n\t  "))
        assertEquals("Trip plan", normalizeMmsSubjectForSend("  Trip plan\n "))

        assertEquals(
            "Meet at 7pm",
            stripDuplicatedMmsSubjectFromBody("Trip plan · Meet at 7pm", "Trip plan"),
        )
        assertEquals(
            "",
            stripDuplicatedMmsSubjectFromBody("Trip plan", "Trip plan"),
        )
        assertEquals(
            "Unrelated body",
            stripDuplicatedMmsSubjectFromBody("Unrelated body", "Trip plan"),
        )
    }

    @Test
    fun carrierThresholdResolver_normalizesMissingOrNonPositiveValuesAndDetectsThresholds() {
        val empty = MmsCarrierConfig.fromCarrierBundle(subscriptionId = 1, bundle = null)
        assertEquals(MmsCarrierConfig.DISABLED_SMS_TO_MMS_THRESHOLD, empty.smsToMmsTextThreshold)
        assertEquals(MmsCarrierConfig.DISABLED_SMS_TO_MMS_THRESHOLD, empty.smsToMmsTextLengthThreshold)
        assertFalse(LongSmsToMmsPolicy.evaluate("A".repeat(1000), empty).shouldConvertToMms)

        val nonPositiveBundle =
            Bundle().apply {
                putInt(SmsManager.MMS_CONFIG_SMS_TO_MMS_TEXT_THRESHOLD, 0)
                putInt(SmsManager.MMS_CONFIG_SMS_TO_MMS_TEXT_LENGTH_THRESHOLD, -5)
            }
        val nonPositive = MmsCarrierConfig.fromCarrierBundle(subscriptionId = 1, bundle = nonPositiveBundle)
        assertEquals(MmsCarrierConfig.DISABLED_SMS_TO_MMS_THRESHOLD, nonPositive.smsToMmsTextThreshold)
        assertEquals(MmsCarrierConfig.DISABLED_SMS_TO_MMS_THRESHOLD, nonPositive.smsToMmsTextLengthThreshold)

        val partThresholdBundle =
            Bundle().apply {
                putInt(SmsManager.MMS_CONFIG_SMS_TO_MMS_TEXT_THRESHOLD, 2)
                putInt(SmsManager.MMS_CONFIG_SMS_TO_MMS_TEXT_LENGTH_THRESHOLD, -1)
            }
        val partThreshold = MmsCarrierConfig.fromCarrierBundle(subscriptionId = 1, bundle = partThresholdBundle)
        assertEquals(2, partThreshold.smsToMmsTextThreshold)
        assertEquals(-1, partThreshold.smsToMmsTextLengthThreshold)
        assertFalse(
            LongSmsToMmsPolicy
                .evaluate("A".repeat(160), partThreshold, LongSmsToMmsConversionMode.CarrierDefault)
                .shouldConvertToMms,
        )
        assertTrue(
            LongSmsToMmsPolicy
                .evaluate("A".repeat(161), partThreshold, LongSmsToMmsConversionMode.CarrierDefault)
                .shouldConvertToMms,
        )

        val lengthThresholdBundle =
            Bundle().apply {
                putInt(SmsManager.MMS_CONFIG_SMS_TO_MMS_TEXT_THRESHOLD, -1)
                putInt(SmsManager.MMS_CONFIG_SMS_TO_MMS_TEXT_LENGTH_THRESHOLD, 120)
            }
        val lengthThreshold = MmsCarrierConfig.fromCarrierBundle(subscriptionId = 1, bundle = lengthThresholdBundle)
        assertFalse(LongSmsToMmsPolicy.evaluate("A".repeat(119), lengthThreshold).shouldConvertToMms)
        assertTrue(LongSmsToMmsPolicy.evaluate("A".repeat(120), lengthThreshold).shouldConvertToMms)
    }

    @Test
    fun composeSubject_hiddenByDefault_menuToggles_subjectOnlySendsMmsAndDisablesMassAndSchedule() {
        val mmsRequests = mutableListOf<OutboundMmsRequest>()
        val viewModel = buildViewModel(onSendMms = { mmsRequests += it })
        viewModel.onRecipientsChanged("+919876543210, +919811112222")

        composeRule.setContent {
            val uiState by viewModel.uiState.collectAsState()
            MySmsTheme {
                ComposeScreen(
                    uiState = uiState,
                    onRecipientsChanged = viewModel::onRecipientsChanged,
                    onBodyChanged = viewModel::onBodyChanged,
                    onSubjectChanged = viewModel::onSubjectChanged,
                    onToggleSubjectField = viewModel::onToggleSubjectFieldVisibility,
                    onSelectMultiRecipientSendMode = viewModel::setMultiRecipientSendMode,
                    onSendClick = viewModel::onSendClicked,
                    onBackClick = {},
                )
            }
        }

        // Hidden by default
        assertFalse(viewModel.uiState.value.isSubjectFieldVisible)
        composeRule.onNodeWithTag(ComposeTestTags.SUBJECT_INPUT).assertDoesNotExist()

        // Overflow menu button is 48dp+ and reveals subject field
        composeRule
            .onNodeWithTag(ComposeTestTags.MORE_OPTIONS_BUTTON)
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule
            .onNodeWithTag(ComposeTestTags.TOGGLE_SUBJECT_MENU_ITEM)
            .assertIsDisplayed()
            .performClick()

        composeRule.onNodeWithTag(ComposeTestTags.SUBJECT_INPUT).assertIsDisplayed()

        // Subject-only MMS: enables send & scheduling, forces MMS mode, disables Mass SMS
        viewModel.onSubjectChanged("  Weekend\nPlans  ")
        composeRule.waitForIdle()

        val state = viewModel.uiState.value
        assertEquals("  WeekendPlans  ", state.subject)
        assertEquals("WeekendPlans", state.normalizedSubject)
        assertTrue(state.isMmsMode)
        assertTrue(state.canSend)
        assertTrue(state.canSchedule)
        assertEquals(MultiRecipientSendMode.GROUP_MMS, state.multiRecipientSendMode)

        composeRule.onNodeWithTag(ComposeTestTags.MASS_SMS_MODE_CHIP).assertIsNotEnabled()
        composeRule.onNodeWithTag(ComposeTestTags.SCHEDULE_SUBJECT_NOTE).assertIsDisplayed()

        // Send subject-only MMS -> passes trimmed subject to OutboundMmsRequest and clears draft
        viewModel.onSendClicked()
        assertEquals(1, mmsRequests.size)
        assertEquals("WeekendPlans", mmsRequests.single().subject)
        assertNull(mmsRequests.single().textBody)
        assertTrue(mmsRequests.single().attachments.isEmpty())
        assertEquals("", viewModel.uiState.value.subject)
    }

    @Test
    fun composeSubject_encryptedDraftPersistsAndAutoShowsFieldOnRestore() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val dao = db.appMetadataDao()
                val firstVm = buildViewModel(appMetadataDao = dao)
                firstVm.onToggleSubjectFieldVisibility()
                firstVm.onSubjectChanged("Board Agenda")
                firstVm.onBodyChanged("See attached notes")
                firstVm.persistDraftImmediately()

                val restoredVm = buildViewModel(appMetadataDao = dao)
                assertEquals("Board Agenda", restoredVm.uiState.value.subject)
                assertTrue(restoredVm.uiState.value.isSubjectFieldVisible)
                assertEquals("See attached notes", restoredVm.uiState.value.body)
            } finally {
                db.close()
            }
        }

    @Test
    fun composeSubject_hideBlankCollapsesSilentlyWithoutSnackbar() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val viewModel = buildViewModel()

        composeRule.setContent {
            val uiState by viewModel.uiState.collectAsState()
            MySmsTheme {
                ComposeScreen(
                    uiState = uiState,
                    onRecipientsChanged = viewModel::onRecipientsChanged,
                    onBodyChanged = viewModel::onBodyChanged,
                    onSubjectChanged = viewModel::onSubjectChanged,
                    onToggleSubjectField = viewModel::onToggleSubjectFieldVisibility,
                    onUndoRemoveSubject = viewModel::onUndoRemoveSubject,
                    onConsumeSubjectRemovalUndoEvent = viewModel::onConsumeSubjectRemovalUndoEvent,
                    onSendClick = viewModel::onSendClicked,
                    onBackClick = {},
                )
            }
        }

        composeRule.onNodeWithTag(ComposeTestTags.MORE_OPTIONS_BUTTON).performClick()
        composeRule
            .onNodeWithText(context.getString(R.string.compose_menu_show_subject))
            .assertIsDisplayed()
            .performClick()
        composeRule.onNodeWithTag(ComposeTestTags.SUBJECT_INPUT).assertIsDisplayed()

        composeRule.onNodeWithTag(ComposeTestTags.MORE_OPTIONS_BUTTON).performClick()
        composeRule
            .onNodeWithText(context.getString(R.string.compose_menu_hide_subject))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ComposeTestTags.SUBJECT_INPUT).assertDoesNotExist()
        assertNull(viewModel.uiState.value.subjectRemovalUndoEvent)
        composeRule
            .onNodeWithText(context.getString(R.string.compose_subject_removed_snackbar))
            .assertDoesNotExist()
    }

    @Test
    fun composeSubject_removeNonBlankShowsUndoSnackbarAndRestoresDraft() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val dao = db.appMetadataDao()
                val viewModel = buildViewModel(appMetadataDao = dao)
                viewModel.onToggleSubjectFieldVisibility()
                viewModel.onSubjectChanged("Quarterly Review")
                viewModel.persistDraftImmediately()

                composeRule.setContent {
                    val uiState by viewModel.uiState.collectAsState()
                    MySmsTheme {
                        ComposeScreen(
                            uiState = uiState,
                            onRecipientsChanged = viewModel::onRecipientsChanged,
                            onBodyChanged = viewModel::onBodyChanged,
                            onSubjectChanged = viewModel::onSubjectChanged,
                            onToggleSubjectField = viewModel::onToggleSubjectFieldVisibility,
                            onUndoRemoveSubject = viewModel::onUndoRemoveSubject,
                            onConsumeSubjectRemovalUndoEvent = viewModel::onConsumeSubjectRemovalUndoEvent,
                            onSendClick = viewModel::onSendClicked,
                            onBackClick = {},
                        )
                    }
                }

                composeRule.onNodeWithTag(ComposeTestTags.MORE_OPTIONS_BUTTON).performClick()
                composeRule
                    .onNodeWithText(context.getString(R.string.compose_menu_remove_subject))
                    .assertIsDisplayed()
                    .performClick()
                composeRule.waitForIdle()

                assertEquals("", viewModel.uiState.value.subject)
                assertFalse(viewModel.uiState.value.isSubjectFieldVisible)
                composeRule.onNodeWithTag(ComposeTestTags.SUBJECT_INPUT).assertDoesNotExist()
                composeRule
                    .onNodeWithText(context.getString(R.string.compose_subject_removed_snackbar))
                    .assertIsDisplayed()

                composeRule
                    .onNodeWithText(context.getString(R.string.compose_subject_undo_cta))
                    .assertIsDisplayed()
                    .performClick()
                composeRule.waitForIdle()
                viewModel.persistDraftImmediately()

                assertEquals("Quarterly Review", viewModel.uiState.value.subject)
                assertTrue(viewModel.uiState.value.isSubjectFieldVisible)
                assertNull(viewModel.uiState.value.subjectRemovalUndoEvent)
                composeRule.onNodeWithTag(ComposeTestTags.SUBJECT_INPUT).assertIsDisplayed()

                val restoredVm = buildViewModel(appMetadataDao = dao)
                assertEquals("Quarterly Review", restoredVm.uiState.value.subject)
                assertTrue(restoredVm.uiState.value.isSubjectFieldVisible)
            } finally {
                db.close()
            }
        }

    @Test
    fun composeLongSmsAutoMms_upgradesOneOnOnePreservesUnicodeAndSupportsOverride() {
        val mmsRequests = mutableListOf<OutboundMmsRequest>()
        val smsBodies = mutableListOf<String>()
        val thresholdBundle =
            Bundle().apply {
                putInt(SmsManager.MMS_CONFIG_SMS_TO_MMS_TEXT_THRESHOLD, 2)
                putInt(SmsManager.MMS_CONFIG_SMS_TO_MMS_TEXT_LENGTH_THRESHOLD, -1)
            }
        val viewModel =
            buildViewModel(
                carrierConfigBundle = thresholdBundle,
                onSendMms = { mmsRequests += it },
                onSendSms = { _, _, body -> smsBodies += body },
            )
        viewModel.onRecipientsChanged("+919876543210")
        viewModel.setSimpleCharactersEnabled(true)
        val unicodeLongBody = "Café naïve résumé 😀 " + "A".repeat(160)
        viewModel.onBodyChanged(unicodeLongBody)

        assertTrue(viewModel.uiState.value.isLongSmsAutoMms)
        assertTrue(viewModel.uiState.value.isMmsMode)
        assertEquals(unicodeLongBody, viewModel.uiState.value.effectiveBodyWithSignature)
        assertTrue(viewModel.uiState.value.canSchedule)

        composeRule.setContent {
            val uiState by viewModel.uiState.collectAsState()
            MySmsTheme {
                ComposeScreen(
                    uiState = uiState,
                    onRecipientsChanged = viewModel::onRecipientsChanged,
                    onBodyChanged = viewModel::onBodyChanged,
                    onForceSmsForLongDraftClick = viewModel::onForceSmsForLongDraftClicked,
                    onSendClick = viewModel::onSendClicked,
                    onBackClick = {},
                )
            }
        }

        composeRule
            .onNodeWithTag(ComposeTestTags.LONG_SMS_AUTO_MMS_NOTE)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithTag(ComposeTestTags.FORCE_SMS_OVERRIDE_CHIP)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertTrue(viewModel.uiState.value.forceSmsForLongDraft)
        assertFalse(viewModel.uiState.value.isMmsMode)
        viewModel.onSendClicked()
        assertEquals(1, smsBodies.size)
        assertFalse(viewModel.uiState.value.forceSmsForLongDraft)

        viewModel.onRecipientsChanged("+919876543210")
        viewModel.onBodyChanged(unicodeLongBody)
        viewModel.onSendClicked()
        assertEquals(1, mmsRequests.size)
        assertEquals(unicodeLongBody, mmsRequests.single().textBody)
        assertTrue(mmsRequests.single().attachments.isEmpty())
    }

    @Test
    fun composeLongSmsAutoMms_preservesDraftWhenMmsCoordinatorUnavailable() {
        val thresholdBundle =
            Bundle().apply {
                putInt(SmsManager.MMS_CONFIG_SMS_TO_MMS_TEXT_THRESHOLD, 2)
                putInt(SmsManager.MMS_CONFIG_SMS_TO_MMS_TEXT_LENGTH_THRESHOLD, -1)
            }
        val unicodeLongBody = "Café naïve résumé 😀 " + "A".repeat(160)
        val unavailableVm =
            buildViewModel(
                carrierConfigBundle = thresholdBundle,
                includeCoordinator = false,
            )
        unavailableVm.onRecipientsChanged("+919876543210")
        unavailableVm.onBodyChanged(unicodeLongBody)
        unavailableVm.onSendClicked()
        assertEquals(unicodeLongBody, unavailableVm.uiState.value.body)
        assertNotNull(unavailableVm.uiState.value.statusText)
    }

    private fun buildViewModel(
        appMetadataDao: AppMetadataDao? = null,
        carrierConfigBundle: Bundle? = null,
        includeCoordinator: Boolean = true,
        onSendSms: (Int, String, String) -> Unit = { _, _, _ -> },
        onSendMms: (OutboundMmsRequest) -> Unit = {},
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
                    MmsCarrierConfig
                        .fromCarrierBundle(
                            subscriptionId = subscriptionId,
                            bundle = carrierConfigBundle,
                        ).copy(maxMessageSizeBytes = 307_200)
            }
        val mmsGateway =
            object : MmsSmsManagerGateway {
                override fun getCarrierConfigValues(subscriptionId: Int): Bundle? = carrierConfigBundle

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
            if (includeCoordinator) {
                object : MmsTransportCoordinator {
                    override val transferStates = MutableStateFlow<Map<String, MmsTransferState>>(emptyMap())

                    override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult {
                        onSendMms(request)
                        return MmsSubmissionResult.InFlight(
                            transferId = "tx-1",
                            mmsId = 101L,
                            stagedContentUri = Uri.parse("content://mms/staged/1"),
                            slotId = "slot-1",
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
            } else {
                null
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
            appMetadataDao = appMetadataDao,
            mmsSmsManagerGateway = mmsGateway,
            ioDispatcher = Dispatchers.Unconfined,
        )
    }
}
