package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN278InlineScheduleRecurrenceEndUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun inlineScheduledCard_displaysOccurrenceProgressAndPausedState() {
        val futureEpochMillis = System.currentTimeMillis() + 3_600_000L
        val scheduled =
            InlineScheduledMessageUiModel(
                scheduleUuid = "inline-n278-1",
                bodyText = "Weekly standup reminder",
                scheduledForEpochMillis = futureEpochMillis,
                recurrenceRule = "FREQ=WEEKLY;INTERVAL=1",
                recurrenceMaxOccurrences = 6,
                recurrenceCompletedCount = 2,
                isPaused = true,
            )

        composeRule.setContent {
            MaterialTheme {
                InlineScheduledMessageCard(
                    scheduled = scheduled,
                    onEditClick = {},
                    onSendNowClick = {},
                    onCancelClick = {},
                )
            }
        }

        composeRule
            .onNodeWithTag("inline_scheduled_recurrence_badge_inline-n278-1")
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag("inline_scheduled_paused_badge_inline-n278-1")
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag("inline_scheduled_recurrence_progress_inline-n278-1")
            .assertIsDisplayed()
            .assertTextContains("Sent 2 of 6", substring = true)
        composeRule
            .onNodeWithTag("inline_scheduled_send_now_inline-n278-1")
            .assertDoesNotExist()
    }

    @Test
    fun editScheduledMessageDialog_allowsConfiguringMaxOccurrencesEndRule() {
        val futureEpochMillis = System.currentTimeMillis() + 3_600_000L
        val scheduled =
            InlineScheduledMessageUiModel(
                scheduleUuid = "inline-n278-2",
                bodyText = "Daily check-in",
                scheduledForEpochMillis = futureEpochMillis,
                recurrenceRule = "FREQ=DAILY;INTERVAL=1",
            )
        var capturedMaxOccurrences: Int? = null
        var capturedEndEpochMillis: Long? = -1L
        var capturedUpdateEndRules = false

        composeRule.setContent {
            MaterialTheme {
                EditScheduledMessageDialog(
                    scheduled = scheduled,
                    onConfirmEdit = { _, _ -> },
                    onDismiss = {},
                    onConfirmEditWithRecurrenceEndRules = {
                        _,
                        _,
                        _,
                        _,
                        endEpochMillis,
                        maxOccurrences,
                        updateEndRules,
                        ->
                        capturedEndEpochMillis = endEpochMillis
                        capturedMaxOccurrences = maxOccurrences
                        capturedUpdateEndRules = updateEndRules
                    },
                )
            }
        }

        composeRule
            .onNodeWithTag(InboxScheduleSendTestTags.repeatEndAfterCount)
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(InboxScheduleSendTestTags.repeatEndCountPlusButton)
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag("inline_scheduled_edit_save_btn")
            .performClick()

        assertTrue(capturedUpdateEndRules)
        assertNull(capturedEndEpochMillis)
        assertEquals(6, capturedMaxOccurrences)
    }
}
