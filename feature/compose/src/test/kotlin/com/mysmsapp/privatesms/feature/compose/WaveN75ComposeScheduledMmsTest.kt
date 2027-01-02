package com.mysmsapp.privatesms.feature.compose

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScheduledMessageAttachmentEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageRecipientsCodec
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
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN75ComposeScheduledMmsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun canScheduleIsTrueForAttachmentOnlySubjectOnlyAndGroupMmsDrafts() {
        val attachmentOnly =
            ComposeUiState(
                isSmsRoleHeld = true,
                recipients = "+15551234567",
                body = "",
                pendingAttachments =
                    listOf(DraftMmsAttachment("content://test/img1", "image/jpeg", "img1.jpg", 1024L)),
            )
        assertTrue(attachmentOnly.canSchedule)
        assertTrue(attachmentOnly.isMmsMode)

        val subjectOnly =
            ComposeUiState(
                isSmsRoleHeld = true,
                recipients = "+15551234567",
                body = "",
                subject = "Quarterly Update",
            )
        assertTrue(subjectOnly.canSchedule)
        assertTrue(subjectOnly.isMmsMode)

        val groupMms =
            ComposeUiState(
                isSmsRoleHeld = true,
                recipients = "+15551111111, +15552222222",
                body = "See you all soon",
                multiRecipientSendMode = MultiRecipientSendMode.GROUP_MMS,
            )
        assertTrue(groupMms.canSchedule)
        assertTrue(groupMms.isMmsMode)

        val emptyDraft =
            ComposeUiState(
                isSmsRoleHeld = true,
                recipients = "+15551234567",
                body = "",
            )
        assertFalse(emptyDraft.canSchedule)
    }

    @Test
    fun scheduleAttachmentsAndSubjectNotesReflectSupportedMmsScheduling() {
        composeRule.setContent {
            MySmsTheme {
                ComposeScheduleAttachmentsNote()
                ComposeScheduleSubjectNote()
            }
        }

        composeRule
            .onNodeWithTag(ComposeTestTags.SCHEDULE_ATTACHMENTS_NOTE)
            .assertIsDisplayed()
            .assertTextContains("encrypted", substring = true, ignoreCase = true)

        composeRule
            .onNodeWithTag(ComposeTestTags.SCHEDULE_SUBJECT_NOTE)
            .assertIsDisplayed()
            .assertTextContains("MMS", substring = true, ignoreCase = true)
    }

    @Test
    fun loadScheduledMessageForEdit_mediaOnlyMmsHydratesReadOnlyAttachmentsAndBuildsMmsUpdateArgs() =
        runBlocking {
            val scheduleUuid = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            val updatedScheduledFor = now + 86_400_000L
            val privatePathOne = "scheduled_mms_attachments/secret-1.tink"
            val privatePathTwo = "scheduled_mms_attachments/secret-2.tink"

            insertScheduledRow(
                scheduleUuid = scheduleUuid,
                recipientAddress = "+15551234567",
                bodyText = "",
                scheduledForEpochMillis = now + 3_600_000L,
                nowEpochMillis = now,
                isMms = true,
                attachmentCount = 2,
            )
            db.scheduledMessageLedgerDao().upsertAttachments(
                listOf(
                    attachmentRow(scheduleUuid, "att-2", 1, "application/pdf", "itinerary.pdf", privatePathTwo, now),
                    attachmentRow(scheduleUuid, "att-1", 0, "image/jpeg", "beach.jpg", privatePathOne, now),
                ),
            )

            val viewModel = buildViewModelForScheduledEdit(scheduleUuid)
            val state = viewModel.uiState.value

            assertTrue(state.isEditingScheduledSms && state.isEditingScheduledMms)
            assertTrue(state.isMmsMode && state.canSchedule && state.isSubjectFieldVisible)
            assertEquals(listOf("att-1", "att-2"), state.scheduledMmsAttachments.map { it.attachmentUuid })
            assertEquals(listOf("beach.jpg", "itinerary.pdf"), state.scheduledMmsAttachments.map { it.displayName })
            assertFalse(state.toString().contains(privatePathOne))
            assertFalse(state.toString().contains(privatePathTwo))

            viewModel.onAddAttachment(Uri.parse("content://shared/extra.jpg"))
            viewModel.onRemoveAttachment("att-1")
            assertTrue(
                viewModel.uiState.value.pendingAttachments
                    .isEmpty(),
            )
            assertEquals(2, viewModel.uiState.value.scheduledMmsAttachments.size)

            viewModel.onOpenScheduleSheet()
            assertTrue(viewModel.uiState.value.showScheduleSheet)
            viewModel.onSetCustomScheduleEpochMillis(updatedScheduledFor, nowEpochMillis = now)

            val args =
                ComposeScheduledEditHelpers.buildUpdateArgs(
                    editingUuid = scheduleUuid,
                    snapshot = viewModel.uiState.value,
                    effectiveSubId = 1,
                    simLabel = "SIM 1",
                    scheduledEpochMillis = updatedScheduledFor,
                    nowEpochMillis = now,
                )
            assertEquals(updatedScheduledFor, args.scheduledForEpochMillis)
            assertEquals("", args.bodyText)
            assertNull(args.mmsSubject)
            assertTrue(args.updateMmsSubject)
            val saved = db.scheduledMessageLedgerDao().getWithParts(scheduleUuid)!!
            assertEquals(listOf("att-1", "att-2"), saved.orderedAttachments.map { it.attachmentUuid })
        }

    @Test
    fun loadScheduledMessageForEdit_subjectOnlyMmsHydratesAndAllowsSubjectEditingAndToggling() =
        runBlocking {
            val scheduleUuid = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            val updatedScheduledFor = now + 7_200_000L

            insertScheduledRow(
                scheduleUuid = scheduleUuid,
                recipientAddress = "+15559876543",
                bodyText = "",
                scheduledForEpochMillis = now + 3_600_000L,
                nowEpochMillis = now,
                isMms = true,
                mmsSubject = "Quarterly Update",
            )

            val viewModel = buildViewModelForScheduledEdit(scheduleUuid)
            val initial = viewModel.uiState.value
            assertTrue(initial.isEditingScheduledMms && initial.isMmsMode && initial.canSchedule)
            assertTrue(initial.isSubjectFieldVisible)
            assertEquals("Quarterly Update", initial.subject)

            viewModel.onToggleSubjectFieldVisibility()
            assertFalse(viewModel.uiState.value.isSubjectFieldVisible)
            assertEquals("", viewModel.uiState.value.subject)
            assertTrue(viewModel.uiState.value.isMmsMode)
            assertFalse(viewModel.uiState.value.canSchedule)

            viewModel.onToggleSubjectFieldVisibility()
            viewModel.onSubjectChanged("Board Recap")
            assertTrue(viewModel.uiState.value.isSubjectFieldVisible && viewModel.uiState.value.canSchedule)

            val args =
                ComposeScheduledEditHelpers.buildUpdateArgs(
                    editingUuid = scheduleUuid,
                    snapshot = viewModel.uiState.value,
                    effectiveSubId = 1,
                    simLabel = "SIM 1",
                    scheduledEpochMillis = updatedScheduledFor,
                    nowEpochMillis = now,
                )
            assertEquals("Board Recap", args.mmsSubject)
            assertEquals("", args.bodyText)
            assertTrue(args.updateMmsSubject)
        }

    @Test
    fun loadScheduledMessageForEdit_singleRecipientMmsSkipsSmsTransliterationAndUpdatesSubject() =
        runBlocking {
            val scheduleUuid = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            val updatedScheduledFor = now + 7_200_000L

            insertScheduledRow(
                scheduleUuid = scheduleUuid,
                recipientAddress = "+15551112222",
                bodyText = "Café — naïve",
                scheduledForEpochMillis = now + 3_600_000L,
                nowEpochMillis = now,
                isMms = true,
                mmsSubject = "Old Subject",
                attachmentCount = 1,
            )
            db.scheduledMessageLedgerDao().upsertAttachments(
                listOf(
                    attachmentRow(
                        scheduleUuid = scheduleUuid,
                        attachmentUuid = "att-single-1",
                        sortOrder = 0,
                        contentType = "image/png",
                        displayName = "menu.png",
                        relativeFilePath = "scheduled_mms_attachments/menu.tink",
                        nowEpochMillis = now,
                    ),
                ),
            )

            val viewModel = buildViewModelForScheduledEdit(scheduleUuid)
            viewModel.setSimpleCharactersEnabled(true)
            viewModel.onBodyChanged("Résumé — café")
            viewModel.onSubjectChanged("Updated Subject")

            val args =
                ComposeScheduledEditHelpers.buildUpdateArgs(
                    editingUuid = scheduleUuid,
                    snapshot = viewModel.uiState.value,
                    effectiveSubId = 1,
                    simLabel = "SIM 1",
                    scheduledEpochMillis = updatedScheduledFor,
                    nowEpochMillis = now,
                )
            assertTrue(viewModel.uiState.value.isMmsMode)
            assertEquals("Résumé — café", args.bodyText)
            assertEquals("Updated Subject", args.mmsSubject)
            assertTrue(args.updateMmsSubject)
        }

    @Test
    fun loadScheduledMessageForEdit_groupMmsHydratesAllResolvedRecipientsAndPreservesGroupMode() =
        runBlocking {
            val scheduleUuid = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            val updatedScheduledFor = now + 10_800_000L
            val groupRecipients = listOf("+15551111111", "+15552222222", "+15553333333")

            insertScheduledRow(
                scheduleUuid = scheduleUuid,
                recipientAddress = groupRecipients.first(),
                bodyText = "Dinner at 7",
                scheduledForEpochMillis = now + 3_600_000L,
                nowEpochMillis = now,
                isMms = true,
                mmsSubject = "Team Dinner",
                groupRecipientsJson = ScheduledMessageRecipientsCodec.encode(groupRecipients),
                attachmentCount = 1,
            )
            db.scheduledMessageLedgerDao().upsertAttachments(
                listOf(attachmentRow(scheduleUuid, "att-group-1", 0, "image/jpeg", "map.jpg", "scheduled_mms_attachments/map.tink", now)),
            )

            val sims =
                listOf(
                    ActiveSimSlot(1, 0, "Personal", "CarrierA", isDefaultSms = true),
                    ActiveSimSlot(2, 1, "Work", "CarrierB", isDefaultSms = false),
                )
            val viewModel = buildViewModelForScheduledEdit(scheduleUuid = scheduleUuid, sims = sims)
            val state = viewModel.uiState.value
            assertEquals(groupRecipients, state.selectedRecipients.map { it.phoneNumber })
            assertEquals(groupRecipients, state.parsedRecipients)
            assertTrue(state.isEditingScheduledMms && state.isMmsMode && !state.isMassSmsMode)
            assertEquals(MultiRecipientSendMode.GROUP_MMS, state.effectiveMultiRecipientSendMode)
            assertEquals("Team Dinner", state.subject)
            assertEquals(listOf("map.jpg"), state.scheduledMmsAttachments.map { it.displayName })

            viewModel.setMultiRecipientSendMode(MultiRecipientSendMode.MASS_SMS)
            assertEquals(MultiRecipientSendMode.GROUP_MMS, viewModel.uiState.value.effectiveMultiRecipientSendMode)

            viewModel.onSelectSim(2)
            val args =
                ComposeScheduledEditHelpers.buildUpdateArgs(
                    editingUuid = scheduleUuid,
                    snapshot = viewModel.uiState.value,
                    effectiveSubId = viewModel.uiState.value.selectedSubscriptionId,
                    simLabel =
                        viewModel.uiState.value.selectedSim
                            ?.chipLabel,
                    scheduledEpochMillis = updatedScheduledFor,
                    nowEpochMillis = now,
                )
            assertEquals(2, args.subId)
            assertEquals(updatedScheduledFor, args.scheduledForEpochMillis)
            assertEquals("Team Dinner", args.mmsSubject)
            assertTrue(args.updateMmsSubject)
        }

    @Test
    fun loadScheduledMessageForEdit_standardScheduledSmsPreservesSmsModeTransliterationAndHidesSubject() =
        runBlocking {
            val scheduleUuid = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            val updatedScheduledFor = now + 7_200_000L

            insertScheduledRow(
                scheduleUuid = scheduleUuid,
                recipientAddress = "+15554445555",
                bodyText = "Hello — naïve",
                scheduledForEpochMillis = now + 3_600_000L,
                nowEpochMillis = now,
                isMms = false,
            )

            val viewModel = buildViewModelForScheduledEdit(scheduleUuid)
            val state = viewModel.uiState.value
            assertTrue(state.isEditingScheduledSms)
            assertFalse(state.isEditingScheduledMms || state.isMmsMode || state.isSubjectFieldVisible)

            viewModel.onToggleSubjectFieldVisibility()
            viewModel.onSubjectChanged("Ignored Subject")
            assertFalse(viewModel.uiState.value.isSubjectFieldVisible)
            assertEquals("", viewModel.uiState.value.subject)

            viewModel.setSimpleCharactersEnabled(true)
            val args =
                ComposeScheduledEditHelpers.buildUpdateArgs(
                    editingUuid = scheduleUuid,
                    snapshot = viewModel.uiState.value,
                    effectiveSubId = 1,
                    simLabel = "SIM 1",
                    scheduledEpochMillis = updatedScheduledFor,
                    nowEpochMillis = now,
                )
            assertEquals("Hello - naive", args.bodyText)
            assertNull(args.mmsSubject)
            assertFalse(args.updateMmsSubject)
        }

    @Test
    fun composeScreen_scheduledMmsEditShowsReadOnlyAttachmentsSubjectFieldAndDisablesAttachControls() {
        var subjectToggleCount = 0
        val uiState =
            ComposeUiState(
                recipients = "+15551111111, +15552222222",
                selectedRecipients = listOf(SelectedRecipientChip("+15551111111"), SelectedRecipientChip("+15552222222")),
                body = "",
                subject = "Photo Update",
                isSubjectFieldVisible = true,
                editingScheduleUuid = "sched-mms-1",
                isEditingScheduledMms = true,
                isSmsRoleHeld = true,
                scheduledMmsAttachments =
                    listOf(ScheduledMmsAttachmentSummary("att-1", "image/jpeg", "sunset.jpg", 9_000L)),
            )

        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState = uiState,
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                    onToggleSubjectField = { subjectToggleCount++ },
                    onSubjectChanged = {},
                )
            }
        }

        composeRule
            .onNodeWithTag(ComposeTestTags.SCHEDULED_RECIPIENT_READONLY_NOTE)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("attachments", substring = true, ignoreCase = true)
        composeRule.onNodeWithTag(ComposeTestTags.recipientChip(0)).assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.recipientChip(1)).assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.recipientChipRemove(0)).assertDoesNotExist()
        composeRule.onNodeWithTag(ComposeTestTags.ATTACHMENT_STRIP).performScrollTo().assertIsDisplayed()
        composeRule
            .onNodeWithTag(ComposeTestTags.scheduledAttachmentItem(0))
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("sunset.jpg", substring = true)
        composeRule.onNodeWithTag("compose_remove_attachment_0").assertDoesNotExist()
        composeRule.onNodeWithTag(ComposeTestTags.ATTACH_BUTTON).assertIsDisplayed().assertIsNotEnabled()
        composeRule.onNodeWithTag(ComposeTestTags.SUBJECT_INPUT).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.SCHEDULE_BUTTON).assertIsEnabled()
        composeRule.onNodeWithTag(ComposeTestTags.MULTI_RECIPIENT_MODE_ROW).assertDoesNotExist()

        composeRule.onNodeWithTag(ComposeTestTags.MORE_OPTIONS_BUTTON).assertIsDisplayed().performClick()
        composeRule.onNodeWithTag(ComposeTestTags.TOGGLE_SUBJECT_MENU_ITEM).assertIsDisplayed().performClick()
        assertEquals(1, subjectToggleCount)
    }

    @Test
    fun composeScreen_scheduledSmsEditKeepsSubjectControlsHiddenAndAttachDisabled() {
        val uiState =
            ComposeUiState(
                recipients = "+15551111111",
                selectedRecipients = listOf(SelectedRecipientChip("+15551111111")),
                body = "Plain scheduled SMS",
                editingScheduleUuid = "sched-sms-1",
                isEditingScheduledMms = false,
                isSmsRoleHeld = true,
            )

        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState = uiState,
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                    onToggleSubjectField = {},
                    onSubjectChanged = {},
                )
            }
        }

        composeRule
            .onNodeWithTag(ComposeTestTags.SCHEDULED_RECIPIENT_READONLY_NOTE)
            .assertIsDisplayed()
            .assertTextContains("SMS", substring = true)
        composeRule.onNodeWithTag(ComposeTestTags.MORE_OPTIONS_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(ComposeTestTags.SUBJECT_INPUT).assertDoesNotExist()
        composeRule.onNodeWithTag(ComposeTestTags.ATTACH_BUTTON).assertIsNotEnabled()
    }

    @Suppress("LongParameterList")
    private suspend fun insertScheduledRow(
        scheduleUuid: String,
        recipientAddress: String,
        bodyText: String,
        scheduledForEpochMillis: Long,
        nowEpochMillis: Long,
        isMms: Boolean,
        mmsSubject: String? = null,
        groupRecipientsJson: String? = null,
        attachmentCount: Int = 0,
    ) {
        db.scheduledMessageLedgerDao().upsertMessage(
            ScheduledMessageEntity(
                scheduleUuid = scheduleUuid,
                conversationId = 10L,
                recipientAddress = recipientAddress,
                recipientDisplayName = recipientAddress,
                bodyText = bodyText,
                subId = 1,
                simLabel = "SIM 1",
                scheduledForEpochMillis = scheduledForEpochMillis,
                exactAlarmGranted = true,
                state = "SCHEDULED",
                attemptCount = 0,
                createdAtEpochMillis = nowEpochMillis - 60_000L,
                updatedAtEpochMillis = nowEpochMillis - 60_000L,
                isMms = isMms,
                mmsSubject = mmsSubject,
                groupRecipientsJson = groupRecipientsJson,
                attachmentCount = attachmentCount,
            ),
        )
    }

    @Suppress("LongParameterList")
    private fun attachmentRow(
        scheduleUuid: String,
        attachmentUuid: String,
        sortOrder: Int,
        contentType: String,
        displayName: String,
        relativeFilePath: String,
        nowEpochMillis: Long,
    ): ScheduledMessageAttachmentEntity =
        ScheduledMessageAttachmentEntity(
            attachmentUuid = attachmentUuid,
            scheduleUuid = scheduleUuid,
            sortOrder = sortOrder,
            contentType = contentType,
            displayName = displayName,
            relativeFilePath = relativeFilePath,
            plaintextSha256 = "plain-$attachmentUuid",
            ciphertextSha256 = "cipher-$attachmentUuid",
            plaintextByteSize = 4_096L,
            associatedData = "aad-$attachmentUuid",
            createdAtEpochMillis = nowEpochMillis - 60_000L,
        )

    private fun buildViewModelForScheduledEdit(
        scheduleUuid: String,
        sims: List<ActiveSimSlot> = listOf(ActiveSimSlot(1, 0, "Personal", "CarrierA", isDefaultSms = true)),
    ): ComposeViewModel {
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
        val gateway =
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
        val exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent()
            }
        val simProvider =
            object : ActiveSimProvider {
                override fun hasReadPhoneStatePermission(): Boolean = true

                override fun getActiveSims(): List<ActiveSimSlot> = sims

                override fun getDefaultSmsSubscriptionId(): Int = sims.firstOrNull()?.subscriptionId ?: -1
            }

        return ComposeViewModel(
            savedStateHandle = SavedStateHandle(mapOf(ComposeDestination::scheduleUuid.name to scheduleUuid)),
            smsRoleController = roleController,
            outboundSmsCustodyHandler = OutboundSmsCustodyHandler(context, gateway, notifications, sorter),
            activeSimProvider = simProvider,
            scheduledMessageLedgerDao = db.scheduledMessageLedgerDao(),
            exactAlarmCapability = exactAlarmCapability,
            appMetadataDao = db.appMetadataDao(),
            ioDispatcher = Dispatchers.Unconfined,
        )
    }
}
