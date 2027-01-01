package com.mysmsapp.privatesms.feature.reminders

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ReminderType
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
class WaveN43RemindersChipGroupA11yTest {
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
    fun reminderCategoryFilterRow_exposesSelectableGroupAndRadioButtonRoles() {
        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state = RemindersUiState(isLoading = false),
                )
            }
        }
        composeRule.waitForIdle()

        val selectableGroupMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)
        composeRule
            .onNode(hasTestTag("reminders_filter_ALL") and hasAnyAncestor(selectableGroupMatcher))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()
        composeRule
            .onNode(hasTestTag("reminders_filter_BILLS") and hasAnyAncestor(selectableGroupMatcher))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()

        composeRule.onNodeWithTag("reminders_filter_BILLS").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("reminders_filter_BILLS").assertIsSelected()
        composeRule.onNodeWithTag("reminders_filter_ALL").assertIsNotSelected()
    }

    @Test
    fun reminderEditorSheet_exposesSelectableGroupAndRadioButtonRolesForTypePresetAndRecurrence() {
        val fixedNow = Instant.parse("2026-05-15T10:00:00Z").toEpochMilli()
        composeRule.setContent {
            MySmsTheme {
                ReminderEditorBottomSheet(
                    sheetTitle = "New reminder",
                    initialTitle = "Pay bill",
                    initialType = ReminderType.BILL,
                    nowProvider = { fixedNow },
                    onDismiss = {},
                    onSave = { _, _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        val selectableGroupMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)

        // ReminderTypeChipRow
        composeRule
            .onNode(hasTestTag("new_reminder_type_BILL") and hasAnyAncestor(selectableGroupMatcher))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()
        composeRule
            .onNode(hasTestTag("new_reminder_type_TRAVEL") and hasAnyAncestor(selectableGroupMatcher))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()

        composeRule.onNodeWithTag("new_reminder_type_TRAVEL").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("new_reminder_type_TRAVEL").assertIsSelected()
        composeRule.onNodeWithTag("new_reminder_type_BILL").assertIsNotSelected()

        // ReminderPresetChipRow
        composeRule
            .onNode(hasTestTag("new_reminder_preset_IN_ONE_HOUR") and hasAnyAncestor(selectableGroupMatcher))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        composeRule
            .onNode(hasTestTag("new_reminder_preset_CUSTOM") and hasAnyAncestor(selectableGroupMatcher))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))

        composeRule.onNodeWithTag("new_reminder_preset_CUSTOM").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("new_reminder_preset_CUSTOM").assertIsSelected()

        // ReminderRecurrenceChipRow (inside collapsible disclosure section)
        composeRule.onNodeWithTag("new_reminder_repeat_alerts_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule
            .onNode(hasTestTag("new_reminder_repeat_NONE") and hasAnyAncestor(selectableGroupMatcher))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()
        composeRule
            .onNode(hasTestTag("new_reminder_repeat_WEEKLY") and hasAnyAncestor(selectableGroupMatcher))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()

        composeRule.onNodeWithTag("new_reminder_repeat_WEEKLY").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("new_reminder_repeat_WEEKLY").assertIsSelected()
        composeRule.onNodeWithTag("new_reminder_repeat_NONE").assertIsNotSelected()
    }
}
