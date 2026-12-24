package com.mysmsapp.privatesms.core.designsystem.component

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.R
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ScheduleSendRecurrenceEndSelectorLiveRegionTest {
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
    fun recurrenceEndCountStepper_exposesPoliteLiveRegionAndUpdatesWithoutShiftingFocus() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val tags = ScheduleSendSheetTestTags.Default
        var maxOccurrences by mutableStateOf<Int?>(3)

        composeRule.setContent {
            MySmsTheme {
                ScheduleSendRecurrenceEndSelector(
                    recurrenceEndEpochMillis = null,
                    recurrenceMaxOccurrences = maxOccurrences,
                    onSelectRecurrenceEndEpochMillis = {},
                    onSelectRecurrenceMaxOccurrences = { maxOccurrences = it },
                    testTags = tags,
                )
            }
        }
        composeRule.waitForIdle()

        val countNode = composeRule.onNodeWithTag(tags.repeatEndCountValue)
        countNode
            .assertIsDisplayed()
            .assertTextEquals(app.getString(R.string.schedule_send_ends_count_summary_format, 3))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Focused))

        composeRule.onNodeWithTag(tags.repeatEndCountPlusButton).performClick()
        composeRule.waitForIdle()
        countNode
            .assertTextEquals(app.getString(R.string.schedule_send_ends_count_summary_format, 4))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Focused))

        composeRule.onNodeWithTag(tags.repeatEndCountMinusButton).performClick()
        composeRule.waitForIdle()
        countNode
            .assertTextEquals(app.getString(R.string.schedule_send_ends_count_summary_format, 3))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Focused))
    }
}
