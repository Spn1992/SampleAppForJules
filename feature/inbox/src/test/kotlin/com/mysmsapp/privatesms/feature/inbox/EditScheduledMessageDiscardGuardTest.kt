package com.mysmsapp.privatesms.feature.inbox

import android.os.Build
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipeDown
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendRecurrenceOption
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class EditScheduledMessageDiscardGuardTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun hasUnsavedScheduledEditChanges_detectsBodyTimeAndRecurrenceChanges() {
        val futureEpoch = System.currentTimeMillis() + 3_600_000L
        val endEpoch = futureEpoch + 86_400_000L
        val scheduled =
            InlineScheduledMessageUiModel(
                scheduleUuid = "inline-dirty-1",
                bodyText = "Initial body",
                scheduledForEpochMillis = futureEpoch,
                recurrenceRule = "FREQ=DAILY;INTERVAL=1",
                recurrenceEndEpochMillis = endEpoch,
                recurrenceMaxOccurrences = null,
            )
        val baselineDraft =
            InlineScheduledEditDraft(
                bodyText = "Initial body",
                targetEpochMillis = futureEpoch,
                selectedRecurrenceOption = ScheduleSendRecurrenceOption.DAILY,
                selectedRecurrenceEndEpochMillis = endEpoch,
                selectedRecurrenceMaxOccurrences = null,
            )

        assertFalse(hasUnsavedScheduledEditChanges(scheduled, baselineDraft))
        assertTrue(hasUnsavedScheduledEditChanges(scheduled, baselineDraft.copy(bodyText = "Modified body")))
        assertTrue(hasUnsavedScheduledEditChanges(scheduled, baselineDraft.copy(targetEpochMillis = futureEpoch + 60_000L)))
        assertTrue(
            hasUnsavedScheduledEditChanges(
                scheduled,
                baselineDraft.copy(selectedRecurrenceOption = ScheduleSendRecurrenceOption.WEEKLY),
            ),
        )
    }

    @Test
    fun hasUnsavedScheduledEditChanges_detectsEffectiveRecurrenceEndRules() {
        val futureEpoch = System.currentTimeMillis() + 3_600_000L
        val endEpoch = futureEpoch + 86_400_000L
        val scheduled =
            InlineScheduledMessageUiModel(
                scheduleUuid = "inline-dirty-1",
                bodyText = "Initial body",
                scheduledForEpochMillis = futureEpoch,
                recurrenceRule = "FREQ=DAILY;INTERVAL=1",
                recurrenceEndEpochMillis = endEpoch,
                recurrenceMaxOccurrences = null,
            )
        val baselineDraft =
            InlineScheduledEditDraft(
                bodyText = "Initial body",
                targetEpochMillis = futureEpoch,
                selectedRecurrenceOption = ScheduleSendRecurrenceOption.DAILY,
                selectedRecurrenceEndEpochMillis = endEpoch,
                selectedRecurrenceMaxOccurrences = null,
            )

        assertTrue(
            hasUnsavedScheduledEditChanges(
                scheduled,
                baselineDraft.copy(selectedRecurrenceEndEpochMillis = endEpoch + 86_400_000L),
            ),
        )
        assertTrue(
            hasUnsavedScheduledEditChanges(
                scheduled,
                baselineDraft.copy(selectedRecurrenceEndEpochMillis = null, selectedRecurrenceMaxOccurrences = 4),
            ),
        )

        // When initial recurrence is NEVER, stale end rules are ignored as effective null
        val nonRecurring =
            InlineScheduledMessageUiModel(
                scheduleUuid = "inline-dirty-2",
                bodyText = "One-off",
                scheduledForEpochMillis = futureEpoch,
                recurrenceRule = null,
                recurrenceEndEpochMillis = endEpoch,
                recurrenceMaxOccurrences = 3,
            )
        assertFalse(
            hasUnsavedScheduledEditChanges(
                scheduled = nonRecurring,
                draft =
                    InlineScheduledEditDraft(
                        bodyText = "One-off",
                        targetEpochMillis = futureEpoch,
                        selectedRecurrenceOption = ScheduleSendRecurrenceOption.NEVER,
                        selectedRecurrenceEndEpochMillis = null,
                        selectedRecurrenceMaxOccurrences = null,
                    ),
            ),
        )
    }

    @Test
    fun editScheduledMessageDialog_cleanCancelDismissesImmediatelyWithoutDialog() {
        val futureEpoch = System.currentTimeMillis() + 3_600_000L
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                EditScheduledMessageDialog(
                    scheduled =
                        InlineScheduledMessageUiModel(
                            scheduleUuid = "inline-clean-1",
                            bodyText = "Clean body",
                            scheduledForEpochMillis = futureEpoch,
                        ),
                    onConfirmEdit = { _, _ -> },
                    onDismiss = { dismissCount++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inline_scheduled_edit_cancel_btn").performClick()
        composeRule.waitForIdle()

        assertEquals(1, dismissCount)
        composeRule.onNodeWithTag("inline_scheduled_edit_discard_dialog").assertDoesNotExist()
    }

    @Test
    fun editScheduledMessageDialog_dirtyCancel_keepEditingPreservesAndDiscardDismissesWithoutSaving() {
        val futureEpoch = System.currentTimeMillis() + 3_600_000L
        var dismissCount = 0
        var saveCount = 0

        composeRule.setContent {
            MySmsTheme {
                EditScheduledMessageDialog(
                    scheduled =
                        InlineScheduledMessageUiModel(
                            scheduleUuid = "inline-dirty-cancel-1",
                            bodyText = "Original body",
                            scheduledForEpochMillis = futureEpoch,
                        ),
                    onConfirmEdit = { _, _ -> saveCount++ },
                    onDismiss = { dismissCount++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("inline_scheduled_edit_body_field")
            .performTextReplacement("Edited unsaved body")
        composeRule.waitForIdle()

        // Tapping Cancel opens discard dialog without dismissing
        composeRule.onNodeWithTag("inline_scheduled_edit_cancel_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(0, dismissCount)
        composeRule.onNodeWithTag("inline_scheduled_edit_discard_dialog").assertIsDisplayed()

        // Tapping Keep editing closes discard dialog and keeps edits intact
        composeRule.onNodeWithTag("inline_scheduled_edit_discard_keep_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(0, dismissCount)
        composeRule.onNodeWithTag("inline_scheduled_edit_discard_dialog").assertDoesNotExist()
        composeRule
            .onNodeWithTag("inline_scheduled_edit_body_field")
            .assertTextContains("Edited unsaved body")

        // Tapping Cancel again and confirming Discard dismisses without saving
        composeRule.onNodeWithTag("inline_scheduled_edit_cancel_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inline_scheduled_edit_discard_confirm_btn").performClick()
        composeRule.waitForIdle()

        assertEquals(1, dismissCount)
        assertEquals(0, saveCount)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun editScheduledMessageDialog_dirtyEscapeKey_promptsAndDiscardDismisses() {
        val futureEpoch = System.currentTimeMillis() + 3_600_000L
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                EditScheduledMessageDialog(
                    scheduled =
                        InlineScheduledMessageUiModel(
                            scheduleUuid = "inline-dirty-esc-1",
                            bodyText = "Original body",
                            scheduledForEpochMillis = futureEpoch,
                        ),
                    onConfirmEdit = { _, _ -> },
                    onDismiss = { dismissCount++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("inline_scheduled_edit_body_field")
            .performTextReplacement("Edited body before Escape")
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("inline_scheduled_edit_dialog")
            .performKeyInput { pressKey(Key.Escape) }
        composeRule.waitForIdle()

        assertEquals(0, dismissCount)
        composeRule.onNodeWithTag("inline_scheduled_edit_discard_dialog").assertIsDisplayed()

        composeRule.onNodeWithTag("inline_scheduled_edit_discard_confirm_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissCount)
    }

    @Test
    fun editScheduledMessageDialog_dirtySwipeDown_promptsAndKeepEditingPreservesSheet() {
        val futureEpoch = System.currentTimeMillis() + 3_600_000L
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                EditScheduledMessageDialog(
                    scheduled =
                        InlineScheduledMessageUiModel(
                            scheduleUuid = "inline-dirty-swipe-1",
                            bodyText = "Original body",
                            scheduledForEpochMillis = futureEpoch,
                        ),
                    onConfirmEdit = { _, _ -> },
                    onDismiss = { dismissCount++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("inline_scheduled_edit_body_field")
            .performTextReplacement("Edited body before swipe")
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("inline_scheduled_edit_dialog")
            .performTouchInput { swipeDown() }
        composeRule.waitForIdle()

        assertEquals(0, dismissCount)
        composeRule.onNodeWithTag("inline_scheduled_edit_discard_dialog").assertIsDisplayed()

        composeRule.onNodeWithTag("inline_scheduled_edit_discard_keep_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(0, dismissCount)
        composeRule
            .onNodeWithTag("inline_scheduled_edit_body_field")
            .assertTextContains("Edited body before swipe")
    }

    @Test
    fun editScheduledMessageDialog_revertedEditAndSaveAreUnguarded() {
        val futureEpoch = System.currentTimeMillis() + 3_600_000L
        var dismissCount = 0
        var savedBody: String? = null

        composeRule.setContent {
            MySmsTheme {
                EditScheduledMessageDialog(
                    scheduled =
                        InlineScheduledMessageUiModel(
                            scheduleUuid = "inline-revert-1",
                            bodyText = "Original body",
                            scheduledForEpochMillis = futureEpoch,
                        ),
                    onConfirmEdit = { body, _ -> savedBody = body },
                    onDismiss = { dismissCount++ },
                )
            }
        }
        composeRule.waitForIdle()

        // Edit and revert back to original -> Cancel dismisses immediately
        composeRule
            .onNodeWithTag("inline_scheduled_edit_body_field")
            .performTextReplacement("Temporary edit")
        composeRule
            .onNodeWithTag("inline_scheduled_edit_body_field")
            .performTextReplacement("Original body")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inline_scheduled_edit_cancel_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissCount)
        composeRule.onNodeWithTag("inline_scheduled_edit_discard_dialog").assertDoesNotExist()

        // Edit and tap Save -> saves immediately with no discard dialog
        composeRule
            .onNodeWithTag("inline_scheduled_edit_body_field")
            .performTextReplacement("Final saved body")
        composeRule.onNodeWithTag("inline_scheduled_edit_save_btn").performClick()
        composeRule.waitForIdle()

        assertEquals("Final saved body", savedBody)
        composeRule.onNodeWithTag("inline_scheduled_edit_discard_dialog").assertDoesNotExist()
    }
}
