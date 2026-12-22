package com.mysmsapp.privatesms.feature.scheduler

import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h920dp-xxhdpi")
class WaveN75SchedulerMmsQueueTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun schedulerScreen_rendersGroupMmsBadgeSubjectAndAttachmentCount() {
        val mmsItem =
            ScheduledQueueItemUiModel(
                scheduleUuid = "sched-mms-1",
                recipientTitle = "+15550001111, +15550002222",
                timingSubtitle = "Scheduled for tomorrow 9:00 AM",
                bodyPreview = "See attached flyers",
                simBadgeLabel = "SIM 1",
                isEditable = true,
                timingDisplay = ScheduledTimingDisplay.ExactTime("tomorrow 9:00 AM"),
                isMms = true,
                mmsSubject = "Team Offsite",
                attachmentCount = 2,
                groupRecipientCount = 2,
            )

        composeRule.setContent {
            MySmsTheme {
                SchedulerScreen(
                    state =
                        SchedulerUiState(
                            isLoading = false,
                            canScheduleExactAlarms = true,
                            isDirectBootReady = true,
                            armedDirectBootCount = 1,
                            needsAttentionItems = emptyList(),
                            scheduledItems = listOf(mmsItem),
                            sentItems = emptyList(),
                        ),
                )
            }
        }

        composeRule.onNodeWithText("Group MMS · 2", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Subject: Team Offsite", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("2 attachments", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("See attached flyers", substring = true).assertIsDisplayed()
    }

    @Test
    fun actionSheet_allowsSavingBlankBodyForScheduledMmsWithAttachments() {
        var savedBody: String? = null
        val target =
            ScheduledMessageActionSheetTarget(
                scheduleUuid = "sched-mms-2",
                recipientTitle = "+15550003333",
                scheduleSubtitle = "Tomorrow 10:00 AM",
                bodyText = "Initial caption",
                scheduledForEpochMillis = System.currentTimeMillis() + 3_600_000L,
                sentPartCount = 0,
                subId = null,
                simLabel = null,
                recurrenceRule = null,
                isMms = true,
                mmsSubject = "Receipts",
                attachmentCount = 1,
                groupRecipientCount = 1,
            )

        composeRule.setContent {
            MySmsTheme {
                ScheduledMessageActionSheet(
                    target = target,
                    availableSims = emptyList(),
                    onDismiss = {},
                    onConfirmCancel = {},
                    onSaveEdit = { _, body, _ -> savedBody = body },
                )
            }
        }

        composeRule.onNodeWithTag("scheduler_sheet_mms_summary").assertIsDisplayed()
        composeRule.onNodeWithText("Subject: Receipts", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("1 attachment", substring = true).assertIsDisplayed()

        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_ROW).performClick()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_BODY_FIELD).performTextClearance()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_BODY_ERROR).assertDoesNotExist()
        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_SAVE_BUTTON)
            .performScrollTo()
            .assertIsEnabled()
            .performClick()

        assertEquals("", savedBody)
    }

    @Test
    fun actionSheet_directEditModeDisplaysMmsSubjectGroupCountAndAttachmentCount() {
        val target =
            ScheduledMessageActionSheetTarget(
                scheduleUuid = "sched-mms-direct-edit",
                recipientTitle = "+15550001111, +15550002222",
                scheduleSubtitle = "Tomorrow 10:00 AM",
                bodyText = "See photo",
                scheduledForEpochMillis = System.currentTimeMillis() + 3_600_000L,
                sentPartCount = 0,
                subId = null,
                simLabel = null,
                recurrenceRule = null,
                isMms = true,
                mmsSubject = "Dinner Plans",
                attachmentCount = 2,
                groupRecipientCount = 3,
            )

        composeRule.setContent {
            MySmsTheme {
                ScheduledMessageActionSheet(
                    target = target,
                    availableSims = emptyList(),
                    openDirectlyInEditMode = true,
                    onDismiss = {},
                    onConfirmCancel = {},
                    onSaveEdit = { _, _, _ -> },
                )
            }
        }

        composeRule.onNodeWithTag("scheduler_sheet_mms_summary").assertIsDisplayed()
        composeRule.onNodeWithText("Subject: Dinner Plans", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Group MMS · 3 recipients", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("2 attachments", substring = true).assertIsDisplayed()
    }

    @Test
    fun schedulerScreen_sentTabRendersSentMmsSubtitleInsteadOfSmsParts() {
        val sentMms =
            ScheduledQueueItemUiModel(
                scheduleUuid = "sent-mms-1",
                recipientTitle = "Maya",
                timingSubtitle = "Today, 9:00 AM · Sent (MMS)",
                bodyPreview = "Photo attached",
                isEditable = false,
                timingDisplay = ScheduledTimingDisplay.SentMms("Today, 9:00 AM"),
                isMms = true,
                mmsSubject = "Album",
                attachmentCount = 1,
                groupRecipientCount = 1,
            )
        val sentSms =
            ScheduledQueueItemUiModel(
                scheduleUuid = "sent-sms-1",
                recipientTitle = "Aarav",
                timingSubtitle = "Today, 8:30 AM · Sent (1 SMS part)",
                bodyPreview = "On my way",
                isEditable = false,
                timingDisplay = ScheduledTimingDisplay.Sent("Today, 8:30 AM", totalParts = 1),
                isMms = false,
            )

        composeRule.setContent {
            MySmsTheme {
                SchedulerScreen(
                    state =
                        SchedulerUiState(
                            isLoading = false,
                            canScheduleExactAlarms = true,
                            isDirectBootReady = true,
                            armedDirectBootCount = 0,
                            needsAttentionItems = emptyList(),
                            scheduledItems = emptyList(),
                            sentItems = listOf(sentMms, sentSms),
                        ),
                )
            }
        }

        composeRule.onNodeWithText("Today, 9:00 AM · Sent (MMS)").assertIsDisplayed()
        composeRule.onNodeWithText("Today, 8:30 AM · Sent (1 SMS part)").assertIsDisplayed()
    }
}
