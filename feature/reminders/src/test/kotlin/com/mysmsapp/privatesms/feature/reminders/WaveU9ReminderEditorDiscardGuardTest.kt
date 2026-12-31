package com.mysmsapp.privatesms.feature.reminders

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ReminderType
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
class WaveU9ReminderEditorDiscardGuardTest {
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
    fun reminderEditorBottomSheet_cleanDismissesImmediately_andDirtyPromptsDiscard() {
        val fixedNow = Instant.parse("2026-05-15T10:00:00Z").toEpochMilli()
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                ReminderEditorBottomSheet(
                    sheetTitle = "New Reminder",
                    initialTitle = "",
                    initialType = ReminderType.CUSTOM,
                    nowProvider = { fixedNow },
                    onDismiss = { dismissCount += 1 },
                    onSave = { _, _, _, _, _ -> },
                )
            }
        }

        // Clean dismiss closes immediately without showing a discard prompt
        composeRule.onNodeWithTag("new_reminder_close_button").performClick()
        composeRule.onNodeWithTag("reminder_editor_discard_dialog").assertDoesNotExist()
        assertEquals(1, dismissCount)

        // Edit title -> sheet becomes dirty
        composeRule.onNodeWithTag("new_reminder_title_input").performTextInput("Pay electricity bill")
        composeRule.onNodeWithTag("new_reminder_close_button").performClick()

        // Discard dialog appears; Keep editing preserves editor state
        composeRule.onNodeWithTag("reminder_editor_discard_dialog").assertIsDisplayed()
        composeRule
            .onNodeWithTag("reminder_editor_discard_keep_button")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.onNodeWithTag("reminder_editor_discard_dialog").assertDoesNotExist()
        composeRule.onNodeWithTag("new_reminder_sheet").assertIsDisplayed()
        assertEquals(1, dismissCount)

        // Confirm Discard dismisses sheet
        composeRule.onNodeWithTag("new_reminder_close_button").performClick()
        composeRule
            .onNodeWithTag("reminder_editor_discard_confirm_button")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(2, dismissCount)
    }

    @Test
    fun reminderEditorBottomSheet_guardsTypeAndTimePresetEditsBeforeDismiss() {
        val fixedNow = Instant.parse("2026-05-15T10:00:00Z").toEpochMilli()
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                ReminderEditorBottomSheet(
                    sheetTitle = "Edit Reminder",
                    initialTitle = "Flight check-in",
                    initialType = ReminderType.TRAVEL,
                    initialEventEpochMillis = fixedNow + 7_200_000L,
                    nowProvider = { fixedNow },
                    onDismiss = { dismissCount += 1 },
                    onSave = { _, _, _, _, _ -> },
                )
            }
        }

        // Changing reminder type marks editor dirty
        composeRule.onNodeWithTag("new_reminder_type_${ReminderType.BILL.name}").performScrollTo().performClick()
        composeRule.onNodeWithTag("new_reminder_close_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("reminder_editor_discard_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("reminder_editor_discard_keep_button").performClick()
        assertEquals(0, dismissCount)

        // Reverting back to initial type makes editor clean again
        composeRule.onNodeWithTag("new_reminder_type_${ReminderType.TRAVEL.name}").performScrollTo().performClick()
        composeRule.onNodeWithTag("new_reminder_close_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("reminder_editor_discard_dialog").assertDoesNotExist()
        assertEquals(1, dismissCount)

        // Changing time preset marks editor dirty
        composeRule
            .onNodeWithTag("new_reminder_preset_${ReminderTimePreset.IN_ONE_HOUR.name}")
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag("new_reminder_close_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("reminder_editor_discard_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("reminder_editor_discard_confirm_button").performClick()
        assertEquals(2, dismissCount)
    }

    @Test
    fun reminderEditorBottomSheet_discardConfirmDialogSurvivesSavedInstanceStateRestore() {
        val fixedNow = Instant.parse("2026-05-15T10:00:00Z").toEpochMilli()
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            MySmsTheme {
                ReminderEditorBottomSheet(
                    sheetTitle = "New Reminder",
                    initialTitle = "",
                    initialType = ReminderType.CUSTOM,
                    nowProvider = { fixedNow },
                    onDismiss = {},
                    onSave = { _, _, _, _, _ -> },
                )
            }
        }

        composeRule.onNodeWithTag("new_reminder_title_input").performTextInput("Draft reminder")
        composeRule.onNodeWithTag("new_reminder_close_button").performClick()
        composeRule.onNodeWithTag("reminder_editor_discard_dialog").assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()

        composeRule.onNodeWithTag("reminder_editor_discard_dialog").assertIsDisplayed()
    }
}
