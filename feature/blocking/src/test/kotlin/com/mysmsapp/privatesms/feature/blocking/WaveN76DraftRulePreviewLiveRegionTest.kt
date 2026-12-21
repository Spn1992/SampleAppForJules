package com.mysmsapp.privatesms.feature.blocking

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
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
class WaveN76DraftRulePreviewLiveRegionTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun draftRulePreviewMatchesWarning_usesAccessibleStatusBannerPoliteLiveRegionAndDecorativeIcon() {
        val previewState =
            DraftRulePreviewState.Matches(
                totalMatchCount = 2,
                sampleMessages =
                    listOf(
                        DraftRulePreviewMessage(
                            smsId = "sms:n76",
                            senderAddress = "HDFCBK",
                            bodyPreview = "Your account statement is ready",
                            timestampEpochMillis = 1_700_000_000_000L,
                            category = "PERSONAL",
                        ),
                    ),
                scannedMessageCount = 10,
                legitimateMatchCount = 1,
            )

        composeRule.setContent {
            MySmsTheme {
                DraftRulePreviewSection(
                    previewState = previewState,
                    onRetryPreview = {},
                )
            }
        }
        composeRule.waitForIdle()

        val warningNode =
            composeRule
                .onNodeWithTag("add_block_rule_preview_warning", useUnmergedTree = true)
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()

        val childDescriptions =
            warningNode
                .collectDescendants()
                .mapNotNull { it.config.getOrNull(SemanticsProperties.ContentDescription) }
                .flatten()
        assertTrue(
            "Warning banner icon must be decorative with no child ContentDescription, got: $childDescriptions",
            childDescriptions.isEmpty(),
        )
    }

    private fun SemanticsNode.collectDescendants(): List<SemanticsNode> =
        children.flatMap { child -> listOf(child) + child.collectDescendants() }
}
