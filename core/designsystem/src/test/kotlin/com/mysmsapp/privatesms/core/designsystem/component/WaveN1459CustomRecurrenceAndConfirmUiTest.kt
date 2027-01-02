package com.mysmsapp.privatesms.core.designsystem.component

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.RecurrenceFrequency
import com.mysmsapp.privatesms.core.model.RecurrenceWeekday
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1459CustomRecurrenceAndConfirmUiTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val info =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun `custom recurrence builder emits canonical interval and BYDAY rules, keeps end selector visible, and toggles ask before sending`() {
        val tags = ScheduleSendSheetTestTags.Default
        var selectedRule by mutableStateOf<String?>(null)
        var askBeforeSending by mutableStateOf(false)

        composeRule.setContent {
            MySmsTheme {
                ScheduleSendBottomSheet(
                    selectedPreset = ScheduleSendPreset.LATER_TODAY,
                    customScheduledEpochMillis = 1_800_000_000_000L,
                    simAndPartSummary = "SIM 1 · 1 SMS",
                    canScheduleExactAlarms = true,
                    onSelectPreset = {},
                    onAdjustCustomSchedule = { _, _ -> },
                    onSetCustomScheduleEpochMillis = {},
                    onConfirmClick = {},
                    onCancelClick = {},
                    selectedRecurrenceRule = selectedRule,
                    onSelectRecurrenceRule = { selectedRule = it },
                    askBeforeSending = askBeforeSending,
                    onAskBeforeSendingChange = { askBeforeSending = it },
                )
            }
        }
        composeRule.waitForIdle()

        // Tap Custom option -> expands builder
        scrollAndClickAccessible(tags.repeatCustom)
        composeRule.onNodeWithTag(tags.repeatCustom).assertIsSelected()
        composeRule.onNodeWithTag(tags.repeatCustomIntervalValue).performScrollTo().assertIsDisplayed()

        // Increment interval from default custom 2 -> 3
        scrollAndClickAccessible(tags.repeatCustomIntervalPlus, checkWidth = true)

        // Select Weekly unit
        scrollAndClickAccessible(tags.repeatCustomUnitTag(RecurrenceFrequency.WEEKLY))

        // Toggle Monday and Wednesday chips (and verify >= 48dp touch targets)
        scrollAndClickAccessible(tags.repeatCustomWeekdayTag(RecurrenceWeekday.MO), checkWidth = true)
        scrollAndClickAccessible(tags.repeatCustomWeekdayTag(RecurrenceWeekday.WE), checkWidth = true)

        assertTrue(
            "Expected canonical weekly interval 3 rule with BYDAY, got $selectedRule",
            selectedRule?.startsWith("FREQ=WEEKLY;INTERVAL=3;BYDAY=") == true,
        )

        // End selector remains visible for custom rule
        composeRule.onNodeWithTag(tags.repeatEndGroup).performScrollTo().assertIsDisplayed()

        // Ask before sending row has >= 48dp height and toggles state
        scrollAndClickAccessible(tags.askBeforeSendingRow)
        assertTrue(askBeforeSending)
    }

    private fun scrollAndClickAccessible(
        tag: String,
        checkWidth: Boolean = false,
    ) {
        val node = composeRule.onNodeWithTag(tag).performScrollTo().assertHeightIsAtLeast(48.dp)
        if (checkWidth) {
            node.assertWidthIsAtLeast(48.dp)
        }
        node.performClick()
        composeRule.waitForIdle()
    }

    @Test
    fun `ScheduleRecurrenceLabelFormatter formats standard and custom recurrence rules`() {
        val resources = ApplicationProvider.getApplicationContext<Application>().resources
        assertEquals("Daily", ScheduleRecurrenceLabelFormatter.format("FREQ=DAILY;INTERVAL=1", resources))
        assertEquals("Repeats monthly", ScheduleRecurrenceLabelFormatter.formatBadge("FREQ=MONTHLY;INTERVAL=1", resources))
        assertEquals("Every 3 days", ScheduleRecurrenceLabelFormatter.format("FREQ=DAILY;INTERVAL=3", resources))
        assertEquals("Repeats every 3 days", ScheduleRecurrenceLabelFormatter.formatBadge("FREQ=DAILY;INTERVAL=3", resources))
        assertEquals(
            "Every 2 weeks on Mon, Wed, Fri",
            ScheduleRecurrenceLabelFormatter.format("FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,WE,FR", resources),
        )
        assertEquals(
            "Repeats every 2 weeks on Mon, Wed, Fri",
            ScheduleRecurrenceLabelFormatter.formatBadge("FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,WE,FR", resources),
        )
        assertEquals(
            "Mon, Wed, Fri",
            ScheduleRecurrenceLabelFormatter.format("FREQ=WEEKLY;INTERVAL=1;BYDAY=MO,WE,FR", resources),
        )
        assertEquals(
            "Repeats Mon, Wed, Fri",
            ScheduleRecurrenceLabelFormatter.formatBadge("FREQ=WEEKLY;INTERVAL=1;BYDAY=MO,WE,FR", resources),
        )
    }
}
