package com.mysmsapp.privatesms.feature.scheduler

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveU9SchedulerEditDiscardGuardTest {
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

    private val baseNowMillis = Instant.parse("2026-05-15T10:00:00Z").toEpochMilli()
    private val sampleTarget =
        ScheduledMessageActionSheetTarget(
            scheduleUuid = "sched-u9-1",
            recipientTitle = "Aarav",
            scheduleSubtitle = "Today, 6:00 PM",
            bodyText = "See you soon",
            scheduledForEpochMillis = baseNowMillis + 3_600_000L,
            subId = 1,
            simLabel = "SIM 1",
        )
    private val sampleSims =
        listOf(
            ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, carrierName = "Airtel", displayName = "SIM 1"),
            ActiveSimSlot(subscriptionId = 2, simSlotIndex = 1, carrierName = "Jio", displayName = "SIM 2"),
        )

    @Test
    fun scheduledMessageActionSheet_backToActions_cleanIsImmediate_andDirtyPromptsDiscard() {
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                ScheduledMessageActionSheet(
                    target = sampleTarget,
                    onDismiss = { dismissCount += 1 },
                    onConfirmCancel = {},
                    onSaveEdit = { _, _, _ -> },
                    clockMillis = { baseNowMillis },
                    availableSims = sampleSims,
                    openDirectlyInEditMode = false,
                )
            }
        }

        // Open edit mode, then go back cleanly -> returns to actions immediately without prompt
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_ROW).performClick()
        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_BACK_BUTTON)
            .performScrollTo()
            .assertTextEquals("Back")
            .performClick()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_DISCARD_DIALOG).assertDoesNotExist()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_ROW).assertIsDisplayed()
        assertEquals(0, dismissCount)

        // Open edit mode, change SIM selection -> dirty
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_ROW).performClick()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.simChip(2)).performScrollTo().performClick()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_BACK_BUTTON).performScrollTo().performClick()

        // Discard dialog shown; Keep editing keeps edit mode active
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_DISCARD_DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_DISCARD_KEEP_BUTTON)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_DISCARD_DIALOG).assertDoesNotExist()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_SAVE_BUTTON).assertIsDisplayed()

        // Confirm Discard returns to actions
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_BACK_BUTTON).performScrollTo().performClick()
        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_DISCARD_CONFIRM_BUTTON)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_ROW).assertIsDisplayed()
        assertEquals(0, dismissCount)
    }

    @Test
    fun scheduledMessageActionSheet_directEditMode_cleanDismisses_andDirtyPromptsDiscard() {
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                ScheduledMessageActionSheet(
                    target = sampleTarget,
                    onDismiss = { dismissCount += 1 },
                    onConfirmCancel = {},
                    onSaveEdit = { _, _, _ -> },
                    clockMillis = { baseNowMillis },
                    availableSims = sampleSims,
                    openDirectlyInEditMode = true,
                )
            }
        }

        // Clean dismiss closes immediately and displays "Cancel" instead of "Back"
        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_BACK_BUTTON)
            .performScrollTo()
            .assertTextEquals("Cancel")
            .performClick()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_DISCARD_DIALOG).assertDoesNotExist()
        assertEquals(1, dismissCount)

        // Dirty via body edit -> prompts discard
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_BODY_FIELD).performTextInput("!")
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_BACK_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_DISCARD_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_DISCARD_KEEP_BUTTON).performClick()
        assertEquals(1, dismissCount)

        // Confirm Discard dismisses sheet
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_BACK_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_DISCARD_CONFIRM_BUTTON).performClick()
        assertEquals(2, dismissCount)
    }

    @Test
    fun scheduledMessageActionSheet_guardsScheduleTimePresetChangeBeforeDismiss() {
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                ScheduledMessageActionSheet(
                    target = sampleTarget,
                    onDismiss = { dismissCount += 1 },
                    onConfirmCancel = {},
                    onSaveEdit = { _, _, _ -> },
                    clockMillis = { baseNowMillis },
                    openDirectlyInEditMode = true,
                )
            }
        }

        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.PRESET_PLUS_1H).performScrollTo().performClick()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_BACK_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_DISCARD_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_DISCARD_CONFIRM_BUTTON).performClick()
        assertEquals(1, dismissCount)
    }
}
