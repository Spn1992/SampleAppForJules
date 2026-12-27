package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveJm1AccessibilityFixesTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun exactTimingPausedBanner_marksWarningIconDecorativeWithoutRepeatingLabel() {
        composeRule.setContent {
            MySmsTheme {
                ExactTimingPausedBanner(onAllowExactTimingClick = {})
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(ScheduleStatusTestTags.EXACT_TIMING_BANNER)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNode(
                SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
            ).assertIsDisplayed()
        composeRule
            .onNodeWithTag(ScheduleStatusTestTags.ALLOW_EXACT_TIMING_BUTTON)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        val repeatedIconNodes =
            composeRule
                .onAllNodesWithContentDescription("Exact timing warning", useUnmergedTree = true)
                .fetchSemanticsNodes()
        assertEquals(
            "Decorative warning icon beside visible heading/body must not expose redundant contentDescription",
            0,
            repeatedIconNodes.size,
        )
    }

    @Test
    fun accessibleStatusBanner_allowsOptingOutOfLiveRegionForCustomAnnouncementControl() {
        composeRule.setContent {
            MySmsTheme {
                AccessibleStatusBanner(
                    message = "Sending SMS in 3 seconds…",
                    severity = AccessibleStatusBannerSeverity.Info,
                    liveRegionMode = null,
                    modifier = Modifier.testTag("custom_banner"),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("custom_banner")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
    }
}
