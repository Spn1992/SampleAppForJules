package com.mysmsapp.privatesms.feature.reminders

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h844dp-xxhdpi")
class ReminderAlertOffsetsReflowTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun reminderAlertOffsetsSection_wrapsChipsAndAddCustomWithin320dpAtDefaultAnd200PercentScale() {
        var fontScale by mutableStateOf(1.0f)
        val customOffsetMillis = 45L * 60_000L

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = fontScale)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp).testTag("alerts_reflow_container")) {
                        ReminderAlertOffsetsSection(
                            selectedOffsetsMillis = listOf(0L, 60L * 60_000L, customOffsetMillis),
                            onToggleOffset = {},
                            onAddCustomOffset = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        assertOffsetsWrappedWithinContainer(customOffsetMillis, "320dp/1.0x")

        fontScale = 2.0f
        composeRule.waitForIdle()
        assertOffsetsWrappedWithinContainer(customOffsetMillis, "320dp/2.0x")
    }

    private fun assertOffsetsWrappedWithinContainer(
        customOffsetMillis: Long,
        caseLabel: String,
    ) {
        val container = composeRule.onNodeWithTag("alerts_reflow_container").fetchSemanticsNode().boundsInRoot
        val tags =
            listOf(
                "new_reminder_alert_offset_at_event",
                "new_reminder_alert_offset_15m",
                "new_reminder_alert_offset_1h",
                "new_reminder_alert_offset_2h",
                "new_reminder_alert_offset_1d",
                "new_reminder_alert_custom_$customOffsetMillis",
                "new_reminder_alert_add_custom_button",
            )
        val boundsList =
            tags.map { tag ->
                composeRule
                    .onNodeWithTag(tag)
                    .assertIsDisplayed()
                    .assertHeightIsAtLeast(48.dp)
                composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
            }
        boundsList.forEachIndexed { index, bounds ->
            assertTrue(
                "Expected ${tags[index]} within 320dp container ($bounds vs $container) at $caseLabel",
                bounds.left >= container.left - 1f && bounds.right <= container.right + 1f,
            )
        }
        val minBottom = boundsList.minOf { it.bottom }
        val maxTop = boundsList.maxOf { it.top }
        assertTrue("Expected reminder alert controls to wrap onto multiple lines at $caseLabel", maxTop >= minBottom - 1f)
    }
}
