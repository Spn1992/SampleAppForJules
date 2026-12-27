package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModePreset
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeScheduleRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.DayOfWeek

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsScheduleControlsUiTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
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
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `SettingsScheduleInlineTimeEditor wraps 24-hour and 15-minute boundaries cleanly`() {
        var minuteOfDay by mutableIntStateOf(0)
        var doneClicked = false
        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsScheduleInlineTimeEditor(
                        target = SettingsScheduleTimeTarget.START,
                        minuteOfDay = minuteOfDay,
                        editorTestTag = "test_editor",
                        hourTagPrefix = "test_hour",
                        minuteTagPrefix = "test_minute",
                        doneButtonTestTag = "test_done",
                        onUpdateMinuteOfDay = { minuteOfDay = it },
                        onDone = { doneClicked = true },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // 00:00 -> decrement hour wraps to 23:00
        composeRule.onNodeWithTag("test_hour_dec").performClick()
        composeRule.waitForIdle()
        assertEquals(23 * 60, minuteOfDay)

        // 23:00 -> increment hour wraps back to 00:00
        composeRule.onNodeWithTag("test_hour_inc").performClick()
        composeRule.waitForIdle()
        assertEquals(0, minuteOfDay)

        // 00:00 -> decrement minute wraps to 00:45
        composeRule.onNodeWithTag("test_minute_dec").performClick()
        composeRule.waitForIdle()
        assertEquals(45, minuteOfDay)

        // 00:45 -> increment minute wraps back to 00:00
        composeRule.onNodeWithTag("test_minute_inc").performClick()
        composeRule.waitForIdle()
        assertEquals(0, minuteOfDay)

        composeRule.onNodeWithTag("test_done").assertHeightIsAtLeast(48.dp).performClick()
        composeRule.waitForIdle()
        assertTrue(doneClicked)
    }

    @Test
    fun `AwayModeScheduleEditorDialog uses shared time controls overnight hint and single-day guard`() {
        var savedRule: AwayModeScheduleRule? = null
        setAwayModeEditorContent(onSave = { savedRule = it })

        val context = ApplicationProvider.getApplicationContext<Context>()
        val overnightHint = context.getString(R.string.settings_auto_reply_schedule_editor_overnight_hint)
        composeRule
            .onNodeWithText(overnightHint)
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule
            .onNodeWithTag(AwayModeTestTags.SCHEDULE_EDITOR_START_BUTTON)
            .performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(AwayModeTestTags.SCHEDULE_EDITOR_START_BUTTON)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULE_EDITOR_TIME_PANEL).performScrollTo().assertIsDisplayed()

        // Step 23:45 minute +15 -> 23:00
        composeRule.onNodeWithTag("settings_away_mode_schedule_minute_inc").performScrollTo().performClick()
        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULE_EDITOR_TIME_DONE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        // Single active day (Friday) must be disabled; Saturday must be enabled
        composeRule.onNodeWithTag(AwayModeTestTags.scheduleEditorDay(DayOfWeek.FRIDAY)).performScrollTo().assertIsNotEnabled()
        composeRule
            .onNodeWithTag(AwayModeTestTags.scheduleEditorDay(DayOfWeek.SATURDAY))
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULE_EDITOR_SAVE_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(23 * 60, savedRule?.startMinutesOfDay)
        assertEquals(setOf(DayOfWeek.FRIDAY, DayOfWeek.SATURDAY), savedRule?.activeDays)
    }

    private fun setAwayModeEditorContent(onSave: (AwayModeScheduleRule) -> Unit) {
        val initialRule =
            AwayModeScheduleRule(
                id = "night-shift",
                label = "Night Shift",
                enabled = true,
                activeDays = setOf(DayOfWeek.FRIDAY),
                startMinutesOfDay = 23 * 60 + 45,
                endMinutesOfDay = 6 * 60,
                preset = AwayModePreset.DRIVING,
            )
        composeRule.setContent {
            MySmsTheme {
                AwayModeScheduleEditorDialog(
                    initialRule = initialRule,
                    onSave = onSave,
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
    }
}
