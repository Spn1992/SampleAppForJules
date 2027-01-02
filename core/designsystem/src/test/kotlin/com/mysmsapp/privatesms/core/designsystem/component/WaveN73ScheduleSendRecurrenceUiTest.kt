package com.mysmsapp.privatesms.core.designsystem.component

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
class WaveN73ScheduleSendRecurrenceUiTest {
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
    fun `ScheduleSendBottomSheet renders accessible repeat options and emits canonical RFC 5545 rules`() {
        val tags = ScheduleSendSheetTestTags.Default
        var selectedRule by mutableStateOf<String?>(null)
        val emittedRules = mutableListOf<String?>()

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
                    onSelectRecurrenceRule = { rule ->
                        selectedRule = rule
                        emittedRules += rule
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(repeatTagFor(tags, ScheduleSendRecurrenceOption.NEVER))
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .assertIsSelected()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertContentDescriptionContains("Never, repeat schedule", substring = true)

        val expectedSequence =
            listOf(
                ScheduleSendRecurrenceOption.DAILY to "FREQ=DAILY;INTERVAL=1",
                ScheduleSendRecurrenceOption.WEEKLY to "FREQ=WEEKLY;INTERVAL=1",
                ScheduleSendRecurrenceOption.MONTHLY to "FREQ=MONTHLY;INTERVAL=1",
                ScheduleSendRecurrenceOption.YEARLY to "FREQ=YEARLY;INTERVAL=1",
                ScheduleSendRecurrenceOption.NEVER to null,
            )

        expectedSequence.forEach { (option, expectedRule) ->
            val tag = repeatTagFor(tags, option)
            composeRule
                .onNodeWithTag(tag)
                .performScrollTo()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(tag).assertIsSelected()
            if (expectedRule == null) assertNull(emittedRules.last()) else assertEquals(expectedRule, emittedRules.last())
        }
    }

    private fun repeatTagFor(
        tags: ScheduleSendSheetTestTags,
        option: ScheduleSendRecurrenceOption,
    ): String =
        when (option) {
            ScheduleSendRecurrenceOption.NEVER -> tags.repeatNever
            ScheduleSendRecurrenceOption.DAILY -> tags.repeatDaily
            ScheduleSendRecurrenceOption.WEEKLY -> tags.repeatWeekly
            ScheduleSendRecurrenceOption.MONTHLY -> tags.repeatMonthly
            ScheduleSendRecurrenceOption.YEARLY -> tags.repeatYearly
            ScheduleSendRecurrenceOption.CUSTOM -> tags.repeatCustom
        }

    @Test
    fun `ScheduleSendBottomSheet repeat options maintain 48dp minimum height at 200 percent fontScale`() {
        val tags = ScheduleSendSheetTestTags.Default
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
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
                        selectedRecurrenceRule = "FREQ=MONTHLY;INTERVAL=1",
                        onSelectRecurrenceRule = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        listOf(
            tags.repeatNever,
            tags.repeatDaily,
            tags.repeatWeekly,
            tags.repeatMonthly,
            tags.repeatYearly,
        ).forEach { tag ->
            composeRule
                .onNodeWithTag(tag)
                .performScrollTo()
                .assertHeightIsAtLeast(48.dp)
        }
        composeRule
            .onNodeWithTag(tags.repeatMonthly)
            .assertIsSelected()
    }

    @Test
    fun `RecurrenceEndDateButton accessible name starts verbatim with rendered Ends label`() {
        val tags = ScheduleSendSheetTestTags.Default
        val endEpochMillis = 1_800_000_000_000L
        val expectedDate = ScheduleSendTimeCalculator.formatDateOnly(endEpochMillis)
        val expectedVisibleLabel = "Ends $expectedDate"

        composeRule.setContent {
            MySmsTheme {
                ScheduleSendRecurrenceEndSelector(
                    recurrenceEndEpochMillis = endEpochMillis,
                    recurrenceMaxOccurrences = null,
                    onSelectRecurrenceEndEpochMillis = {},
                    onSelectRecurrenceMaxOccurrences = {},
                    referenceEpochMillis = endEpochMillis - 86_400_000L,
                    testTags = tags,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(tags.repeatEndPickDateButton)
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertContentDescriptionEquals("$expectedVisibleLabel, Pick recurrence end date")
    }
}
