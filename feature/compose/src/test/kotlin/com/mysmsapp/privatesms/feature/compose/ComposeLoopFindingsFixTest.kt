package com.mysmsapp.privatesms.feature.compose

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.QuickReplyDefaults
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.CustomQuickRepliesStore
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorCode
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsUiErrorState
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundWapPushOutcome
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ComposeLoopFindingsFixTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun composeScreen_at200PercentFontScaleAnd320dpWidth_rendersBannersCountersSignatureAndStackedActions() {
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        ComposeScreen(
                            uiState = buildLargeTextUiState(),
                            onRecipientsChanged = {},
                            onBodyChanged = {},
                            onSendClick = {},
                            onBackClick = {},
                            onToggleSignatureEnabled = {},
                            onRetryStatusActionClick = {},
                        )
                    }
                }
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ComposeTestTags.recipientChip(0)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.contactSuggestionRow(0)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.BODY_INPUT).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.ATTACHMENT_ERROR_BANNER).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.VOICE_TYPING_HINT_BANNER).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.SIGNATURE_HIDDEN_ROW).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.STATUS_BANNER).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.SIM_CHIP).assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag(ComposeTestTags.ATTACH_BUTTON).assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag(ComposeTestTags.SEGMENT_COUNTER).assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.SEGMENT_REMAINING_COUNTER).assertIsDisplayed()
        composeRule
            .onNodeWithTag(ComposeTestTags.SCHEDULE_BUTTON)
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals(
                ApplicationProvider
                    .getApplicationContext<Context>()
                    .getString(R.string.compose_schedule_send_cta),
            )
        composeRule
            .onNodeWithTag(ComposeTestTags.SEND_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        val scheduleBounds = composeRule.onNodeWithTag(ComposeTestTags.SCHEDULE_BUTTON).getUnclippedBoundsInRoot()
        val sendBounds = composeRule.onNodeWithTag(ComposeTestTags.SEND_BUTTON).getUnclippedBoundsInRoot()
        assertTrue(
            "Expected SCHEDULE_BUTTON (${scheduleBounds.right}) to sit to the left of SEND_BUTTON (${sendBounds.left}) in a single row at 2.0x font scale",
            scheduleBounds.right <= sendBounds.left + 1.dp,
        )
        assertTrue(
            "Expected SCHEDULE_BUTTON and SEND_BUTTON to share a single horizontal row at 2.0x font scale",
            scheduleBounds.top < sendBounds.bottom && sendBounds.top < scheduleBounds.bottom,
        )
    }

    @Test
    fun composeScreen_idleEmptySmsDraft_hidesZeroCounterAndScheduleButton() {
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState = ComposeUiState(),
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ComposeTestTags.SEGMENT_COUNTER).assertDoesNotExist()
        composeRule.onNodeWithTag(ComposeTestTags.SEGMENT_REMAINING_COUNTER).assertDoesNotExist()
        composeRule.onNodeWithTag(ComposeTestTags.SCHEDULE_BUTTON).assertDoesNotExist()
        composeRule
            .onNodeWithTag(ComposeTestTags.SEND_BUTTON)
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun composeScreen_statusCounterAppearsImmediatelyForBodySubjectAttachmentAndGroupMms() {
        var state by mutableStateOf(ComposeUiState())
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState = state,
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ComposeTestTags.SEGMENT_COUNTER).assertDoesNotExist()

        state = ComposeUiState(body = "H")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ComposeTestTags.SEGMENT_COUNTER).assertIsDisplayed()

        state = ComposeUiState(subject = "Agenda")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ComposeTestTags.SEGMENT_COUNTER).assertIsDisplayed()

        state =
            ComposeUiState(
                pendingAttachments =
                    listOf(
                        DraftMmsAttachment(
                            uri = "content://media/external/images/media/1",
                            contentType = "image/jpeg",
                            displayName = "photo.jpg",
                            sizeBytes = 2048L,
                        ),
                    ),
            )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ComposeTestTags.SEGMENT_COUNTER).assertIsDisplayed()

        state =
            ComposeUiState(
                recipients = "+15551111111, +15552222222",
                selectedRecipients =
                    listOf(
                        SelectedRecipientChip(phoneNumber = "+15551111111"),
                        SelectedRecipientChip(phoneNumber = "+15552222222"),
                    ),
                multiRecipientSendMode = MultiRecipientSendMode.GROUP_MMS,
            )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ComposeTestTags.SEGMENT_COUNTER).assertIsDisplayed()
    }

    @Test
    fun composeScreen_dockedBottomBarShowsControlsAndCounterAboveActionsWithoutScrolling() {
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            recipients = "+15551234567",
                            body = "Hello there",
                            quickReplyTemplates = listOf("On my way", "Call you back"),
                        ),
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                )
            }
        }

        composeRule.waitForIdle()
        val simBounds =
            composeRule
                .onNodeWithTag(ComposeTestTags.SIM_CHIP)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        val attachBounds =
            composeRule
                .onNodeWithTag(ComposeTestTags.ATTACH_BUTTON)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        val quickReplyToggleBounds =
            composeRule
                .onNodeWithTag(ComposeTestTags.QUICK_REPLY_TOGGLE_BUTTON)
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        composeRule.onNodeWithTag(ComposeTestTags.SEGMENT_COUNTER).assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.SEGMENT_REMAINING_COUNTER).assertIsDisplayed()
        val scheduleBounds =
            composeRule.onNodeWithTag(ComposeTestTags.SCHEDULE_BUTTON).assertIsDisplayed().getUnclippedBoundsInRoot()
        val sendBounds =
            composeRule.onNodeWithTag(ComposeTestTags.SEND_BUTTON).assertIsDisplayed().getUnclippedBoundsInRoot()

        assertTrue(simBounds.bottom <= scheduleBounds.top + 1.dp)
        assertTrue(attachBounds.bottom <= sendBounds.top + 1.dp)
        assertTrue(quickReplyToggleBounds.bottom <= sendBounds.top + 1.dp)
    }

    @Test
    fun composeScreen_dockedBottomBarExpandsQuickReplyStripAboveControlsAndOpensAttachMenu() {
        var state by mutableStateOf(
            ComposeUiState(
                recipients = "+15551234567",
                body = "Hello there",
                quickReplyTemplates = listOf("On my way", "Call you back"),
            ),
        )
        var visualMediaClicks = 0

        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState = state,
                    onRecipientsChanged = {},
                    onBodyChanged = { next -> state = state.copy(body = next) },
                    onSendClick = {},
                    onBackClick = {},
                    onAttachVisualMediaClick = { visualMediaClicks++ },
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ComposeTestTags.QUICK_REPLY_TOGGLE_BUTTON).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        val stripBounds =
            composeRule.onNodeWithTag(ComposeTestTags.QUICK_REPLY_STRIP).assertIsDisplayed().getUnclippedBoundsInRoot()
        val attachBounds =
            composeRule.onNodeWithTag(ComposeTestTags.ATTACH_BUTTON).assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(stripBounds.bottom <= attachBounds.top + 1.dp)

        composeRule.onNodeWithTag(ComposeTestTags.quickReplyChip(0)).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(state.body.contains("On my way"))

        composeRule.onNodeWithTag(ComposeTestTags.ATTACH_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ComposeTestTags.ATTACH_MENU_MEDIA).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(1, visualMediaClicks)
    }

    @Test
    fun composeScreen_scheduleIconButton_visibleAt48dpWhenSchedulableOrEditingScheduledDraft() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scheduleLabel = context.getString(R.string.compose_schedule_send_cta)
        var state by mutableStateOf(
            ComposeUiState(
                recipients = "+15551234567",
                body = "Hello",
            ),
        )
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState = state,
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                )
            }
        }

        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(ComposeTestTags.SCHEDULE_BUTTON)
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals(scheduleLabel)

        state =
            ComposeUiState(
                recipients = "+15551234567",
                body = "",
                editingScheduleUuid = "sched-uuid-1",
            )
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(ComposeTestTags.SCHEDULE_BUTTON)
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals(scheduleLabel)
    }

    @Test
    fun composeScreen_narrowWidthUnder200dp_stacksScheduleAndSendButtonsVertically() {
        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(196.dp)) {
                    ComposeScreen(
                        uiState =
                            ComposeUiState(
                                recipients = "+15551234567",
                                body = "Hello narrow",
                            ),
                        onRecipientsChanged = {},
                        onBodyChanged = {},
                        onSendClick = {},
                        onBackClick = {},
                    )
                }
            }
        }

        composeRule.waitForIdle()
        val scheduleBounds =
            composeRule
                .onNodeWithTag(ComposeTestTags.SCHEDULE_BUTTON)
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        val sendBounds =
            composeRule
                .onNodeWithTag(ComposeTestTags.SEND_BUTTON)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        assertTrue(
            "Expected SCHEDULE_BUTTON (${scheduleBounds.bottom}) to stack above SEND_BUTTON (${sendBounds.top}) below 200.dp",
            scheduleBounds.bottom <= sendBounds.top + 1.dp,
        )
    }

    private fun buildLargeTextUiState(): ComposeUiState =
        ComposeUiState(
            recipients = "+15551234567",
            selectedRecipients =
                listOf(
                    SelectedRecipientChip(
                        phoneNumber = "+15551234567",
                        displayName = "Alexandria Montgomery-Smythe",
                    ),
                ),
            body = "A".repeat(145),
            attachmentValidationErrorText =
                ComposeUiText.Resource(R.string.compose_attachment_invalid_source_error),
            voiceTypingHintMessage = "Voice typing isn't available on this device.",
            statusText = ComposeUiText.Resource(R.string.compose_sms_send_failed_error),
            isStatusError = true,
            lastFailedAction = ComposeRetryAction.SEND,
            globalSignature = "Sent from MySMSApp",
            isSignatureEnabled = false,
            multiRecipientSendMode = MultiRecipientSendMode.MASS_SMS,
            hasReadContactsPermission = true,
            recipientQuery = "Chris",
            contactSuggestions =
                listOf(
                    ContactSummary(
                        displayName = "Christopher Bartholomew",
                        phoneNumber = "+15559876543",
                    ),
                ),
        )

    @Test
    fun scheduleSendSheet_at200PercentFontScaleAnd320dpWidth_rendersPresetsAndStackedPickers() {
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        ComposeScreen(
                            uiState =
                                ComposeUiState(
                                    recipients = "+15551234567",
                                    body = "Hello schedule",
                                    showScheduleSheet = true,
                                    selectedPreset = SchedulePresetOption.CUSTOM,
                                    customScheduledEpochMillis = 1_800_003_600_000L,
                                    canScheduleExactAlarms = true,
                                    scheduleValidationError = "Choose a future date and time",
                                ),
                            onRecipientsChanged = {},
                            onBodyChanged = {},
                            onSendClick = {},
                            onBackClick = {},
                        )
                    }
                }
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ComposeTestTags.SCHEDULE_SHEET).assertIsDisplayed()
        composeRule
            .onNodeWithTag(ComposeTestTags.CUSTOM_PICK_DATE_BUTTON)
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(ComposeTestTags.CUSTOM_PICK_TIME_BUTTON)
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(ComposeTestTags.CONFIRM_SCHEDULE_BUTTON)
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun composeViewModel_readsCustomQuickRepliesFromAppMetadataDaoAndFallsBackGracefully() {
        val quickRepliesFlow =
            MutableStateFlow<AppMetadataEntity?>(
                AppMetadataEntity(
                    metadataKey = CustomQuickRepliesStore.KEY_CUSTOM_QUICK_REPLIES,
                    metadataValue = """["Be right there","Running 5 mins late"]""",
                    createdAtEpochMillis = 1L,
                    updatedAtEpochMillis = 1L,
                ),
            )
        val fakeDao =
            object : AppMetadataDao {
                override fun observeByKey(key: String): Flow<AppMetadataEntity?> =
                    if (key == CustomQuickRepliesStore.KEY_CUSTOM_QUICK_REPLIES) quickRepliesFlow else flowOf(null)

                override suspend fun getByKey(key: String): AppMetadataEntity? =
                    if (key == CustomQuickRepliesStore.KEY_CUSTOM_QUICK_REPLIES) quickRepliesFlow.value else null

                override suspend fun upsert(entity: AppMetadataEntity) = Unit

                override suspend fun deleteByKey(key: String) = Unit
            }

        val context = ApplicationProvider.getApplicationContext<Context>()
        val viewModel = buildRejectingMmsViewModel(context, appMetadataDao = fakeDao)
        assertEquals(
            listOf("Be right there", "Running 5 mins late"),
            viewModel.uiState.value.quickReplyTemplates,
        )

        quickRepliesFlow.value =
            AppMetadataEntity(
                metadataKey = CustomQuickRepliesStore.KEY_CUSTOM_QUICK_REPLIES,
                metadataValue = "[]",
                createdAtEpochMillis = 1L,
                updatedAtEpochMillis = 2L,
            )
        assertEquals(emptyList<String>(), viewModel.uiState.value.quickReplyTemplates)

        quickRepliesFlow.value =
            AppMetadataEntity(
                metadataKey = CustomQuickRepliesStore.KEY_CUSTOM_QUICK_REPLIES,
                metadataValue = "{invalid",
                createdAtEpochMillis = 1L,
                updatedAtEpochMillis = 3L,
            )
        assertEquals(QuickReplyDefaults.DEFAULT_TEMPLATES, viewModel.uiState.value.quickReplyTemplates)

        quickRepliesFlow.value =
            AppMetadataEntity(
                metadataKey = CustomQuickRepliesStore.KEY_CUSTOM_QUICK_REPLIES,
                metadataValue = """["Custom reply 1"]""",
                createdAtEpochMillis = 1L,
                updatedAtEpochMillis = 4L,
            )
        assertEquals(listOf("Custom reply 1"), viewModel.uiState.value.quickReplyTemplates)

        quickRepliesFlow.value = null
        assertEquals(QuickReplyDefaults.DEFAULT_TEMPLATES, viewModel.uiState.value.quickReplyTemplates)
    }

    @Test
    fun mmsErrorMapper_mapsEveryMmsErrorCodeToPlainJargonFreeLocalizedCopy() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val forbiddenJargon = listOf("HTTP", "APN", "PDU", "MMSC", "outbox", "GSM-7", "UCS-2", "stage", "content://")

        MmsErrorCode.entries.forEach { code ->
            val resolved = ComposeMmsErrorMapper.toUiText(code).resolve(context)
            assertTrue("Expected non-blank message for $code", resolved.isNotBlank())
            forbiddenJargon.forEach { jargon ->
                assertFalse(
                    "Message for $code must not expose technical jargon '$jargon': $resolved",
                    resolved.contains(jargon, ignoreCase = true),
                )
            }
        }
    }

    @Test
    fun attachmentAndRecipientValidators_emitLocalizedJargonFreeComposeUiText() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        val unsupported =
            ComposeAttachmentValidator.validate(
                DraftMmsAttachment(
                    uri = "content://shared/archive.zip",
                    contentType = "application/zip",
                    displayName = "archive.zip",
                    sizeBytes = 1024L,
                ),
            )
        assertTrue(unsupported is AttachmentValidationResult.Invalid)
        val unsupportedMsg = (unsupported as AttachmentValidationResult.Invalid).errorText.resolve(context)
        assertTrue(unsupportedMsg.contains("archive.zip"))
        assertFalse("Must not expose raw MIME type", unsupportedMsg.contains("application/zip"))

        val invalidScheme =
            ComposeAttachmentValidator.validate(
                DraftMmsAttachment(
                    uri = "file:///etc/passwd",
                    contentType = "image/jpeg",
                    displayName = "photo.jpg",
                    sizeBytes = 1024L,
                ),
            )
        assertTrue(invalidScheme is AttachmentValidationResult.Invalid)
        val invalidSchemeMsg = (invalidScheme as AttachmentValidationResult.Invalid).errorText.resolve(context)
        assertFalse(invalidSchemeMsg.contains("file://"))
        assertFalse(invalidSchemeMsg.contains("stage", ignoreCase = true))

        val emptyRecipient = ComposeRecipientValidator.validate(emptyList())
        assertTrue(emptyRecipient is RecipientValidationResult.Invalid)
        val emptyMsg = (emptyRecipient as RecipientValidationResult.Invalid).errorText.resolve(context)
        assertTrue(emptyMsg.isNotBlank())

        val badRecipient = ComposeRecipientValidator.validate(listOf("not-a-number"))
        assertTrue(badRecipient is RecipientValidationResult.Invalid)
        val badMsg = (badRecipient as RecipientValidationResult.Invalid).errorText.resolve(context)
        assertTrue(badMsg.contains("not-a-number"))
    }

    @Test
    fun pluralsResources_formatSingularAndPluralCorrectly() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        assertTrue(
            ComposeUiText
                .PluralResource(R.plurals.compose_schedule_sms_parts, 1, listOf(1))
                .resolve(context)
                .contains("1 SMS part"),
        )
        assertTrue(
            ComposeUiText
                .PluralResource(R.plurals.compose_schedule_sms_parts, 3, listOf(3))
                .resolve(context)
                .contains("3 SMS parts"),
        )
        assertTrue(
            ComposeUiText
                .PluralResource(R.plurals.compose_attachment_skipped_invalid_error, 1, listOf(1))
                .resolve(context)
                .contains("1 unsupported attachment."),
        )
        assertTrue(
            ComposeUiText
                .PluralResource(R.plurals.compose_attachment_skipped_invalid_error, 2, listOf(2))
                .resolve(context)
                .contains("2 unsupported attachments."),
        )
    }

    @Test
    fun composeViewModel_mapsRejectedMmsReasonViaMmsErrorMapperInsteadOfRawTechnicalReason() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val uri = "content://media/external/images/media/1"
        val viewModel = buildRejectingMmsViewModel(context)

        viewModel.onRecipientsChanged("+15551234567")
        viewModel.onBodyChanged("Photo")
        viewModel.stageSharedAttachmentUriStrings(listOf(uri))
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            viewModel.uiState.value.pendingAttachments.size == 1
        }
        viewModel.onSendClicked()

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            viewModel.uiState.value.isStatusError && !viewModel.uiState.value.isSending
        }

        val status =
            viewModel.uiState.value.statusText
                ?.resolve(context)
        assertNotNull(status)
        assertFalse("Must not leak raw MMSC/HTTP/PDU text", status!!.contains("MMSC"))
        assertFalse("Must not leak raw HTTP text", status.contains("HTTP"))
        assertFalse("Must not leak raw PDU text", status.contains("PDU"))
        assertTrue(status.contains("mobile network", ignoreCase = true))
    }

    private fun buildRejectingMmsViewModel(
        context: Context,
        appMetadataDao: AppMetadataDao? = null,
    ): ComposeViewModel {
        val rejectingCoordinator =
            object : MmsTransportCoordinator {
                override val transferStates: StateFlow<Map<String, MmsTransferState>> = MutableStateFlow(emptyMap())

                override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult =
                    MmsSubmissionResult.Rejected(
                        error =
                            MmsUiErrorState(
                                code = MmsErrorCode.MMSC_HTTP_ERROR,
                                title = "MMSC HTTP Error",
                                userMessage = "MMSC HTTP 502 PDU transport error",
                                canRetry = true,
                            ),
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

        val attachmentLoader =
            object : MmsAttachmentUriLoader {
                override fun inspectUri(uri: Uri): DraftMmsAttachment =
                    DraftMmsAttachment(
                        uri = uri.toString(),
                        contentType = "image/jpeg",
                        displayName = "photo.jpg",
                        sizeBytes = 1024L,
                    )

                override fun readAttachmentInput(uri: Uri): MmsAttachmentInput =
                    MmsAttachmentInput(
                        contentType = "image/jpeg",
                        bytes = byteArrayOf(1, 2, 3),
                        filename = "photo.jpg",
                    )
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

        return ComposeViewModel(
            savedStateHandle = SavedStateHandle(),
            smsRoleController = roleController,
            outboundSmsCustodyHandler =
                OutboundSmsCustodyHandler(
                    context = context,
                    smsTransportGateway = noOpGateway,
                    notificationDispatcher = noOpNotifications,
                    backgroundInboxSorter = noOpSorter,
                ),
            mmsTransportCoordinator = rejectingCoordinator,
            mmsAttachmentUriLoader = attachmentLoader,
            appMetadataDao = appMetadataDao,
            ioDispatcher = Dispatchers.Unconfined,
        )
    }
}
