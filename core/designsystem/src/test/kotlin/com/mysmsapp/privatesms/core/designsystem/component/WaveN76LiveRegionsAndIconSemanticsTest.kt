package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN76LiveRegionsAndIconSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun exactTimingPausedBanner_exposesPoliteLiveRegionAndDecorativeWarningIcon() {
        composeRule.setContent {
            MySmsTheme {
                ExactTimingPausedBanner(onAllowExactTimingClick = {})
            }
        }
        composeRule.waitForIdle()

        val banner =
            composeRule
                .onNodeWithTag(ScheduleStatusTestTags.EXACT_TIMING_BANNER, useUnmergedTree = true)
                .assertIsDisplayed()
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
                .fetchSemanticsNode()

        composeRule
            .onNode(
                SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
            ).assertIsDisplayed()
        composeRule
            .onNodeWithTag(ScheduleStatusTestTags.ALLOW_EXACT_TIMING_BUTTON)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))

        val nonButtonDescriptions =
            banner
                .collectDescendants()
                .filter { node ->
                    node.config.getOrNull(SemanticsProperties.TestTag) !=
                        ScheduleStatusTestTags.ALLOW_EXACT_TIMING_BUTTON
                }.mapNotNull { it.config.getOrNull(SemanticsProperties.ContentDescription) }
                .flatten()

        assertTrue(
            "Expected no redundant child ContentDescription entries beside visible banner text, got: $nonButtonDescriptions",
            nonButtonDescriptions.isEmpty(),
        )
    }

    @Test
    fun accessibleStatusBanner_warningAndProgressUsePoliteLiveRegionWithDecorativeIcons() {
        composeRule.setContent {
            MySmsTheme {
                AccessibleStatusBanner(
                    message = "Matches may affect legitimate messages.",
                    severity = AccessibleStatusBannerSeverity.Warning,
                    leadingIcon = Icons.Outlined.WarningAmber,
                    modifier = Modifier.testTag("n76_warning_banner"),
                )
            }
        }
        composeRule.waitForIdle()

        val warningNode =
            composeRule
                .onNodeWithTag("n76_warning_banner", useUnmergedTree = true)
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()

        val childDescriptions =
            warningNode
                .collectDescendants()
                .mapNotNull { it.config.getOrNull(SemanticsProperties.ContentDescription) }
                .flatten()
        assertEquals(emptyList<String>(), childDescriptions)
    }

    @Test
    fun privateSmsLabeledTextField_bindsErrorSemanticsAndPoliteErrorLiveRegion() {
        composeRule.setContent {
            MySmsTheme {
                PrivateSmsLabeledTextField(
                    value = "",
                    onValueChange = {},
                    label = "Category name",
                    errorMessage = "Enter a category name",
                    errorTestTag = "n76_field_error",
                    modifier = Modifier.testTag("n76_field_input"),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("n76_field_input")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, "Enter a category name"))

        composeRule
            .onNodeWithTag("n76_field_error", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    private fun androidx.compose.ui.semantics.SemanticsNode.collectDescendants(): List<androidx.compose.ui.semantics.SemanticsNode> =
        children.flatMap { child -> listOf(child) + child.collectDescendants() }
}
