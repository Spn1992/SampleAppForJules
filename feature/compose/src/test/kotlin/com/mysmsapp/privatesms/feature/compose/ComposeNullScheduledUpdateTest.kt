package com.mysmsapp.privatesms.feature.compose

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScheduledMessageAttachmentEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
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
import org.junit.Assert.assertNotNull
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
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class ComposeNullScheduledUpdateTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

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
    fun onConfirmScheduleClicked_whenRowAlreadySent_failsClosedPreservesEditsAndDraftWithoutRetry() =
        runBlocking {
            assertFailedUpdatePreservesState(
                mutateLedgerBeforeConfirm = { scheduleUuid, now ->
                    db.scheduledMessageLedgerDao().updateMessageState(
                        scheduleUuid = scheduleUuid,
                        state = ScheduledMessageState.SENT.name,
                        updatedAtEpochMillis = now,
                    )
                },
            )
        }

    @Test
    fun onConfirmScheduleClicked_whenRowCurrentlySending_failsClosedPreservesEditsAndDraftWithoutRetry() =
        runBlocking {
            assertFailedUpdatePreservesState(
                mutateLedgerBeforeConfirm = { scheduleUuid, now ->
                    db.scheduledMessageLedgerDao().updateMessageState(
                        scheduleUuid = scheduleUuid,
                        state = ScheduledMessageState.SENDING.name,
                        updatedAtEpochMillis = now,
                    )
                },
            )
        }

    @Test
    fun onConfirmScheduleClicked_whenRowMissing_failsClosedPreservesEditsAndDraftWithoutRetry() =
        runBlocking {
            assertFailedUpdatePreservesState(
                mutateLedgerBeforeConfirm = { scheduleUuid, _ ->
                    db.scheduledMessageLedgerDao().deleteScheduledMessage(scheduleUuid)
                },
            )
        }

    @Test
    fun onConfirmScheduleClicked_whenRowScheduled_succeedsClearsDraftAndSetsUpdatedConfirmation() =
        runBlocking {
            val scheduleUuid = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            val updatedScheduledFor = now + 7_200_000L
            insertScheduledMmsRow(
                scheduleUuid = scheduleUuid,
                bodyText = "Original scheduled body",
                mmsSubject = "Original Subject",
                scheduledForEpochMillis = now + 3_600_000L,
                nowEpochMillis = now,
            )
            seedPersistedDraft()

            val viewModel = buildViewModelForScheduledEdit(scheduleUuid)
            viewModel.onBodyChanged("Updated scheduled body")
            viewModel.onSubjectChanged("Updated Subject")
            viewModel.onSetCustomScheduleEpochMillis(updatedScheduledFor, nowEpochMillis = now)

            viewModel.onConfirmScheduleClicked(nowEpochMillis = now)
            composeRule.waitForIdle()

            val state = viewModel.uiState.value
            assertTrue(state.scheduledSuccessfully)
            assertFalse(state.isStatusError)
            assertNull(state.lastFailedAction)
            assertEquals("", state.subject)
            assertTrue(state.scheduledMmsAttachments.isEmpty())
            assertTrue(state.pendingAttachments.isEmpty())
            assertFalse(state.hasUnsavedScheduledEdits)
            val statusText = state.statusText as? ComposeUiText.Resource
            assertNotNull(statusText)
            assertEquals(R.string.compose_schedule_updated_confirmation, statusText?.resId)

            val restoredDraft =
                ComposeDraftStorage(
                    appMetadataDao = db.appMetadataDao(),
                    telephonyThreadRepository = null,
                    ioDispatcher = Dispatchers.Unconfined,
                ).restore()
            assertNull(restoredDraft)

            val persistedRow = db.scheduledMessageLedgerDao().getWithParts(scheduleUuid)
            assertNotNull(persistedRow)
            assertEquals("Updated scheduled body", persistedRow?.message?.bodyText)
            assertEquals("Updated Subject", persistedRow?.message?.mmsSubject)
            assertEquals(updatedScheduledFor, persistedRow?.message?.scheduledForEpochMillis)
        }

    @Test
    fun applyScheduleOutcome_editFailurePreservesPendingAndScheduledAttachmentsSubjectBodyAndOmitsRetry() {
        val pendingAttachment =
            DraftMmsAttachment(
                uri = "content://test/pending.jpg",
                contentType = "image/jpeg",
                displayName = "pending.jpg",
                sizeBytes = 2048L,
            )
        val scheduledAttachment =
            ScheduledMmsAttachmentSummary(
                attachmentUuid = "att-1",
                contentType = "application/pdf",
                displayName = "receipt.pdf",
                plaintextByteSize = 4096L,
            )
        val initial =
            ComposeUiState(
                editingScheduleUuid = UUID.randomUUID().toString(),
                body = "Edited text that must survive failure",
                subject = "Edited subject",
                isSubjectFieldVisible = true,
                pendingAttachments = listOf(pendingAttachment),
                scheduledMmsAttachments = listOf(scheduledAttachment),
                isSending = true,
            )

        val editFailed =
            ComposeViewModelHelpers.applyScheduleOutcome(
                current = initial,
                succeeded = false,
                scheduledEpochMillis = System.currentTimeMillis() + 3_600_000L,
                isEditing = true,
            )

        assertFalse(editFailed.isSending)
        assertFalse(editFailed.scheduledSuccessfully)
        assertTrue(editFailed.isStatusError)
        assertNull(editFailed.lastFailedAction)
        assertEquals(
            ComposeUiText.Resource(R.string.compose_schedule_update_failed_error),
            editFailed.statusText,
        )
        assertEquals("Edited text that must survive failure", editFailed.body)
        assertEquals("Edited subject", editFailed.subject)
        assertTrue(editFailed.isSubjectFieldVisible)
        assertEquals(listOf(pendingAttachment), editFailed.pendingAttachments)
        assertEquals(listOf(scheduledAttachment), editFailed.scheduledMmsAttachments)

        val createFailed =
            ComposeViewModelHelpers.applyScheduleOutcome(
                current = initial.copy(editingScheduleUuid = null),
                succeeded = false,
                scheduledEpochMillis = System.currentTimeMillis() + 3_600_000L,
                isEditing = false,
            )
        assertEquals(
            ComposeUiText.Resource(R.string.compose_schedule_failed_error),
            createFailed.statusText,
        )
        assertEquals(ComposeRetryAction.SCHEDULE, createFailed.lastFailedAction)
    }

    @Test
    fun composeRoute_afterFailedNullScheduledUpdate_doesNotExitOmitsRetryButtonAndKeepsDiscardDialogWorking(): Unit =
        runBlocking {
            val scheduleUuid = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            val updatedScheduledFor = now + 7_200_000L
            insertScheduledMmsRow(
                scheduleUuid = scheduleUuid,
                bodyText = "Original scheduled text",
                mmsSubject = "Original Subject",
                scheduledForEpochMillis = now + 3_600_000L,
                nowEpochMillis = now,
            )
            val viewModel = buildViewModelForScheduledEdit(scheduleUuid)
            var scheduledExitCount = 0
            var backExitCount = 0

            composeRule.setContent {
                MySmsTheme {
                    ComposeRoute(
                        viewModel = viewModel,
                        onBackClick = { backExitCount++ },
                        onMessageScheduled = { scheduledExitCount++ },
                    )
                }
            }
            composeRule.waitForIdle()

            viewModel.onBodyChanged("Edited text after send race")
            viewModel.onSubjectChanged("Edited Subject")
            viewModel.onSetCustomScheduleEpochMillis(updatedScheduledFor, nowEpochMillis = now)

            db.scheduledMessageLedgerDao().updateMessageState(
                scheduleUuid = scheduleUuid,
                state = ScheduledMessageState.SENT.name,
                updatedAtEpochMillis = now,
            )

            viewModel.onConfirmScheduleClicked(nowEpochMillis = now)
            composeRule.waitForIdle()

            assertEquals(0, scheduledExitCount)
            composeRule
                .onNodeWithTag(ComposeTestTags.STATUS_BANNER)
                .assertIsDisplayed()
                .assertTextContains(
                    context.getString(R.string.compose_schedule_update_failed_error),
                    substring = true,
                )
            composeRule.onNodeWithTag(ComposeTestTags.STATUS_RETRY_BUTTON).assertDoesNotExist()

            // Discard confirmation dialog must still protect the preserved edits on Back
            composeRule.onNodeWithTag(ComposeTestTags.BACK_BUTTON).performClick()
            composeRule.waitForIdle()
            assertEquals(0, backExitCount)
            composeRule.onNodeWithTag(ComposeTestTags.SCHEDULED_EDIT_DISCARD_DIALOG).assertIsDisplayed()
        }

    private suspend fun assertFailedUpdatePreservesState(
        mutateLedgerBeforeConfirm: suspend (scheduleUuid: String, nowEpochMillis: Long) -> Unit,
    ) {
        val scheduleUuid = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val updatedScheduledFor = now + 7_200_000L
        insertScheduledMmsRow(
            scheduleUuid = scheduleUuid,
            bodyText = "Original scheduled body",
            mmsSubject = "Original Subject",
            scheduledForEpochMillis = now + 3_600_000L,
            nowEpochMillis = now,
        )
        seedPersistedDraft()

        val viewModel = buildViewModelForScheduledEdit(scheduleUuid)
        viewModel.onBodyChanged("Edited body that must not be lost")
        viewModel.onSubjectChanged("Edited Subject")
        viewModel.onSetCustomScheduleEpochMillis(updatedScheduledFor, nowEpochMillis = now)

        mutateLedgerBeforeConfirm(scheduleUuid, now)

        viewModel.onConfirmScheduleClicked(nowEpochMillis = now)
        composeRule.waitForIdle()

        val state = viewModel.uiState.value
        assertFalse(state.isSending)
        assertFalse(state.scheduledSuccessfully)
        assertTrue(state.isStatusError)
        assertNull(state.lastFailedAction)
        assertEquals(
            ComposeUiText.Resource(R.string.compose_schedule_update_failed_error),
            state.statusText,
        )
        assertEquals("Edited body that must not be lost", state.body)
        assertEquals("Edited Subject", state.subject)
        assertTrue(state.isSubjectFieldVisible)
        assertEquals(1, state.scheduledMmsAttachments.size)
        assertEquals("photo.jpg", state.scheduledMmsAttachments.single().displayName)
        assertTrue(state.hasUnsavedScheduledEdits)

        val restoredDraft =
            ComposeDraftStorage(
                appMetadataDao = db.appMetadataDao(),
                telephonyThreadRepository = null,
                ioDispatcher = Dispatchers.Unconfined,
            ).restore()
        assertNotNull(restoredDraft)
        assertEquals("Preserved unrelated draft", restoredDraft?.body)
    }

    private suspend fun seedPersistedDraft() {
        ComposeDraftStorage(
            appMetadataDao = db.appMetadataDao(),
            telephonyThreadRepository = null,
            ioDispatcher = Dispatchers.Unconfined,
        ).persist(
            recipients = "+15551234567",
            parsedRecipients = listOf("+15551234567"),
            body = "Preserved unrelated draft",
            roleHeld = true,
        )
    }

    private suspend fun insertScheduledMmsRow(
        scheduleUuid: String,
        bodyText: String,
        mmsSubject: String,
        scheduledForEpochMillis: Long,
        nowEpochMillis: Long,
    ) {
        db.scheduledMessageLedgerDao().upsertMessage(
            ScheduledMessageEntity(
                scheduleUuid = scheduleUuid,
                conversationId = 10L,
                recipientAddress = "+15551234567",
                recipientDisplayName = "+15551234567",
                bodyText = bodyText,
                subId = 1,
                simLabel = "SIM 1",
                scheduledForEpochMillis = scheduledForEpochMillis,
                exactAlarmGranted = true,
                state = ScheduledMessageState.SCHEDULED.name,
                attemptCount = 0,
                createdAtEpochMillis = nowEpochMillis - 60_000L,
                updatedAtEpochMillis = nowEpochMillis - 60_000L,
                isMms = true,
                mmsSubject = mmsSubject,
                attachmentCount = 1,
            ),
        )
        db.scheduledMessageLedgerDao().upsertAttachments(
            listOf(
                ScheduledMessageAttachmentEntity(
                    attachmentUuid = "att-1",
                    scheduleUuid = scheduleUuid,
                    sortOrder = 0,
                    contentType = "image/jpeg",
                    displayName = "photo.jpg",
                    relativeFilePath = "scheduled_mms_attachments/photo.tink",
                    plaintextSha256 = "plain-att-1",
                    ciphertextSha256 = "cipher-att-1",
                    plaintextByteSize = 2048L,
                    associatedData = "aad-att-1",
                    createdAtEpochMillis = nowEpochMillis - 60_000L,
                ),
            ),
        )
    }

    private suspend fun simulateDispatcherUpdateScheduledMessage(args: ScheduledMessageUpdateArgs): ScheduledMessageWithParts? {
        val dao = db.scheduledMessageLedgerDao()
        val existing = dao.getWithParts(args.scheduleUuid) ?: return null
        val existingState =
            runCatching { ScheduledMessageState.valueOf(existing.message.state) }
                .getOrDefault(ScheduledMessageState.SCHEDULED)
        if (existingState == ScheduledMessageState.SENT || existingState == ScheduledMessageState.SENDING) {
            return null
        }
        val updatedEntity =
            existing.message.copy(
                bodyText = args.bodyText,
                scheduledForEpochMillis = args.scheduledForEpochMillis,
                subId = args.subId,
                simLabel = args.simLabel,
                recurrenceRule = args.recurrenceRule,
                recurrenceEndEpochMillis = args.recurrenceEndEpochMillis,
                recurrenceMaxOccurrences = args.recurrenceMaxOccurrences,
                mmsSubject = if (args.updateMmsSubject) args.mmsSubject else existing.message.mmsSubject,
                updatedAtEpochMillis = args.nowEpochMillis,
            )
        dao.upsertMessage(updatedEntity)
        return dao.getWithParts(args.scheduleUuid)
    }

    private fun buildViewModelForScheduledEdit(scheduleUuid: String): ComposeViewModel {
        val sims = listOf(ActiveSimSlot(1, 0, "Personal", "CarrierA", isDefaultSms = true))
        val roleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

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
        val inboxSorter =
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

                override fun getDefaultSmsSubscriptionId(): Int = 1
            }

        return ComposeViewModel(
            savedStateHandle = SavedStateHandle(mapOf(ComposeDestination::scheduleUuid.name to scheduleUuid)),
            smsRoleController = roleController,
            outboundSmsCustodyHandler = OutboundSmsCustodyHandler(context, gateway, notifications, inboxSorter),
            activeSimProvider = simProvider,
            scheduledMessageLedgerDao = db.scheduledMessageLedgerDao(),
            exactAlarmCapability = exactAlarmCapability,
            appMetadataDao = db.appMetadataDao(),
            ioDispatcher = Dispatchers.Unconfined,
        ).apply {
            scheduledMessageUpdaterOverride = ::simulateDispatcherUpdateScheduledMessage
        }
    }
}
