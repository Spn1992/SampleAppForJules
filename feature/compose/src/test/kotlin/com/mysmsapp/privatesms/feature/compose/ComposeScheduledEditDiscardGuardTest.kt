package com.mysmsapp.privatesms.feature.compose

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
class ComposeScheduledEditDiscardGuardTest {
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
    fun hydrateScheduledMessage_capturesBaselineAndTracksAllEditableFields() {
        val scheduledFor = System.currentTimeMillis() + 3_600_000L
        val recurrenceEnd = scheduledFor + 86_400_000L
        val loaded =
            ScheduledMessageWithParts(
                message =
                    ScheduledMessageEntity(
                        scheduleUuid = "sched-baseline-1",
                        conversationId = 10L,
                        recipientAddress = "+15551234567",
                        recipientDisplayName = "+15551234567",
                        bodyText = "Original body",
                        subId = 1,
                        simLabel = "SIM 1",
                        scheduledForEpochMillis = scheduledFor,
                        exactAlarmGranted = true,
                        state = "SCHEDULED",
                        attemptCount = 0,
                        createdAtEpochMillis = scheduledFor - 60_000L,
                        updatedAtEpochMillis = scheduledFor - 60_000L,
                        recurrenceRule = "FREQ=DAILY;INTERVAL=1",
                        recurrenceEndEpochMillis = recurrenceEnd,
                        recurrenceMaxOccurrences = null,
                        isMms = true,
                        mmsSubject = "Initial Subject",
                    ),
                parts = emptyList(),
                attachments = emptyList(),
            )

        val hydrated = ComposeScheduledEditHelpers.hydrateScheduledMessage(ComposeUiState(), loaded)

        assertNotNull(hydrated.scheduledEditBaseline)
        assertFalse(hydrated.hasUnsavedScheduledEdits)

        assertTrue(hydrated.copy(body = "Edited body").hasUnsavedScheduledEdits)
        assertTrue(hydrated.copy(subject = "Edited Subject").hasUnsavedScheduledEdits)
        assertTrue(hydrated.copy(selectedSubscriptionId = 2).hasUnsavedScheduledEdits)
        assertTrue(hydrated.copy(customScheduledEpochMillis = scheduledFor + 60_000L).hasUnsavedScheduledEdits)
        assertTrue(hydrated.copy(selectedPreset = SchedulePresetOption.TOMORROW_MORNING).hasUnsavedScheduledEdits)
        assertTrue(hydrated.copy(selectedRecurrenceRule = "FREQ=WEEKLY;INTERVAL=1").hasUnsavedScheduledEdits)
        assertTrue(
            hydrated.copy(selectedRecurrenceEndEpochMillis = recurrenceEnd + 86_400_000L).hasUnsavedScheduledEdits,
        )
        assertTrue(
            hydrated
                .copy(selectedRecurrenceEndEpochMillis = null, selectedRecurrenceMaxOccurrences = 5)
                .hasUnsavedScheduledEdits,
        )

        // Reverting back to baseline clears dirty flag
        val reverted =
            hydrated
                .copy(body = "Edited body", selectedSubscriptionId = 2)
                .copy(body = "Original body", selectedSubscriptionId = 1)
        assertFalse(reverted.hasUnsavedScheduledEdits)

        // Completed save clears dirty flag
        assertFalse(hydrated.copy(body = "Edited body", scheduledSuccessfully = true).hasUnsavedScheduledEdits)

        // Non-scheduled-edit mode never reports unsaved scheduled edits
        assertFalse(hydrated.copy(body = "Edited body", editingScheduleUuid = null).hasUnsavedScheduledEdits)
    }

    @Test
    fun composeRoute_cleanScheduledEditExitsImmediatelyWithoutDialog() =
        runBlocking {
            val scheduleUuid = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            insertScheduledRow(scheduleUuid, "Clean message", now + 3_600_000L, now)
            val viewModel = buildViewModelForScheduledEdit(scheduleUuid)
            var backClicks = 0

            composeRule.setContent {
                MySmsTheme {
                    ComposeRoute(
                        viewModel = viewModel,
                        onBackClick = { backClicks++ },
                    )
                }
            }
            composeRule.waitForIdle()

            assertFalse(viewModel.uiState.value.hasUnsavedScheduledEdits)
            composeRule.onNodeWithTag(ComposeTestTags.BACK_BUTTON).performClick()
            composeRule.waitForIdle()

            assertEquals(1, backClicks)
            composeRule.onNodeWithTag(ComposeTestTags.SCHEDULED_EDIT_DISCARD_DIALOG).assertDoesNotExist()
        }

    @Test
    fun composeRoute_dirtyScheduledEditTopBarBack_keepEditingPreservesAndDiscardExitsWithoutSaving() =
        runBlocking {
            val scheduleUuid = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            insertScheduledRow(scheduleUuid, "Original text", now + 3_600_000L, now)
            val viewModel = buildViewModelForScheduledEdit(scheduleUuid)
            var backClicks = 0

            composeRule.setContent {
                MySmsTheme {
                    ComposeRoute(
                        viewModel = viewModel,
                        onBackClick = { backClicks++ },
                    )
                }
            }
            composeRule.waitForIdle()

            viewModel.onBodyChanged("Unsaved updated text")
            composeRule.waitForIdle()
            assertTrue(viewModel.uiState.value.hasUnsavedScheduledEdits)
            assertFalse(viewModel.uiState.value.isDraftSaved)

            // Tap top-bar Back -> dialog opens, does not exit
            composeRule.onNodeWithTag(ComposeTestTags.BACK_BUTTON).performClick()
            composeRule.waitForIdle()
            assertEquals(0, backClicks)
            composeRule.onNodeWithTag(ComposeTestTags.SCHEDULED_EDIT_DISCARD_DIALOG).assertIsDisplayed()

            // Tap Keep editing -> dialog closes, edits remain intact
            composeRule.onNodeWithTag(ComposeTestTags.SCHEDULED_EDIT_DISCARD_KEEP_BUTTON).performClick()
            composeRule.waitForIdle()
            assertEquals(0, backClicks)
            assertEquals("Unsaved updated text", viewModel.uiState.value.body)
            composeRule.onNodeWithTag(ComposeTestTags.SCHEDULED_EDIT_DISCARD_DIALOG).assertDoesNotExist()

            // Tap top-bar Back again and confirm Discard -> exits without modifying DB
            composeRule.onNodeWithTag(ComposeTestTags.BACK_BUTTON).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(ComposeTestTags.SCHEDULED_EDIT_DISCARD_CONFIRM_BUTTON).performClick()
            composeRule.waitForIdle()

            assertEquals(1, backClicks)
            val persisted = db.scheduledMessageLedgerDao().getWithParts(scheduleUuid)!!
            assertEquals("Original text", persisted.message.bodyText)
        }

    @Test
    fun composeRoute_dirtyScheduledEditSystemBack_promptsAndSupportsKeepAndDiscard() =
        runBlocking {
            val scheduleUuid = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            insertScheduledRow(scheduleUuid, "Original text", now + 3_600_000L, now)
            val viewModel = buildViewModelForScheduledEdit(scheduleUuid)
            var backClicks = 0

            composeRule.setContent {
                MySmsTheme {
                    ComposeRoute(
                        viewModel = viewModel,
                        onBackClick = { backClicks++ },
                    )
                }
            }
            composeRule.waitForIdle()

            viewModel.onBodyChanged("Edited via system back test")
            composeRule.waitForIdle()

            composeRule.runOnUiThread {
                composeRule.activity.onBackPressedDispatcher.onBackPressed()
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithTag(ComposeTestTags.SCHEDULED_EDIT_DISCARD_DIALOG).assertIsDisplayed()
            assertEquals(0, backClicks)

            // Keep editing preserves changes
            composeRule.onNodeWithTag(ComposeTestTags.SCHEDULED_EDIT_DISCARD_KEEP_BUTTON).performClick()
            composeRule.waitForIdle()
            assertEquals("Edited via system back test", viewModel.uiState.value.body)

            // Trigger system Back again and confirm Discard
            composeRule.runOnUiThread {
                composeRule.activity.onBackPressedDispatcher.onBackPressed()
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(ComposeTestTags.SCHEDULED_EDIT_DISCARD_CONFIRM_BUTTON).performClick()
            composeRule.waitForIdle()

            assertEquals(1, backClicks)
            val persisted = db.scheduledMessageLedgerDao().getWithParts(scheduleUuid)!!
            assertEquals("Original text", persisted.message.bodyText)
        }

    @Test
    fun composeRoute_revertedScheduledEditExitsImmediatelyWithoutDialog() =
        runBlocking {
            val scheduleUuid = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            insertScheduledRow(scheduleUuid, "Original text", now + 3_600_000L, now)
            val viewModel = buildViewModelForScheduledEdit(scheduleUuid)
            var backClicks = 0

            composeRule.setContent {
                MySmsTheme {
                    ComposeRoute(
                        viewModel = viewModel,
                        onBackClick = { backClicks++ },
                    )
                }
            }
            composeRule.waitForIdle()

            viewModel.onBodyChanged("Temporary change")
            assertTrue(viewModel.uiState.value.hasUnsavedScheduledEdits)
            viewModel.onBodyChanged("Original text")
            composeRule.waitForIdle()
            assertFalse(viewModel.uiState.value.hasUnsavedScheduledEdits)

            composeRule.onNodeWithTag(ComposeTestTags.BACK_BUTTON).performClick()
            composeRule.waitForIdle()

            assertEquals(1, backClicks)
            composeRule.onNodeWithTag(ComposeTestTags.SCHEDULED_EDIT_DISCARD_DIALOG).assertDoesNotExist()
        }

    @Test
    fun composeScheduledEdit_completedSaveClearsDirtyStateAndBuildsUpdatedArgs() =
        runBlocking {
            val scheduleUuid = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            val updatedScheduledFor = now + 7_200_000L
            insertScheduledRow(scheduleUuid, "Original text", now + 3_600_000L, now)
            val viewModel = buildViewModelForScheduledEdit(scheduleUuid)

            viewModel.onBodyChanged("Saved updated text")
            viewModel.onSetCustomScheduleEpochMillis(updatedScheduledFor, nowEpochMillis = now)
            val editedState = viewModel.uiState.value
            assertTrue(editedState.hasUnsavedScheduledEdits)

            val args =
                ComposeScheduledEditHelpers.buildUpdateArgs(
                    editingUuid = scheduleUuid,
                    snapshot = editedState,
                    effectiveSubId = 1,
                    simLabel = "SIM 1",
                    scheduledEpochMillis = updatedScheduledFor,
                    nowEpochMillis = now,
                )
            assertEquals("Saved updated text", args.bodyText)
            assertEquals(updatedScheduledFor, args.scheduledForEpochMillis)

            // Once scheduledSuccessfully is true, hasUnsavedScheduledEdits is false so exit is unguarded
            val savedState = editedState.copy(scheduledSuccessfully = true)
            assertFalse(savedState.hasUnsavedScheduledEdits)
        }

    private suspend fun insertScheduledRow(
        scheduleUuid: String,
        bodyText: String,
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
                state = "SCHEDULED",
                attemptCount = 0,
                createdAtEpochMillis = nowEpochMillis - 60_000L,
                updatedAtEpochMillis = nowEpochMillis - 60_000L,
            ),
        )
    }

    private fun buildViewModelForScheduledEdit(scheduleUuid: String): ComposeViewModel {
        val sims = listOf(ActiveSimSlot(1, 0, "Personal", "CarrierA", isDefaultSms = true))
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

                override fun getDefaultSmsSubscriptionId(): Int = 1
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
