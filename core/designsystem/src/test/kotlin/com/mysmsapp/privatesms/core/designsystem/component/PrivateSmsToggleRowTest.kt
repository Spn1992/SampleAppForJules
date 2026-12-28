package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PrivateSmsToggleRowTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun subtitleContentDescription_replacesVisualSubtitleInMergedSwitchSemanticsWithoutMaskGlyphs() {
        composeRule.setContent {
            MySmsTheme {
                Column {
                    PrivateSmsToggleRow(
                        title = "Include recurring income",
                        subtitle = "Includes estimated monthly income of ₹••••• from recent settled credits.",
                        subtitleContentDescription =
                            "Includes estimated monthly income of Amount hidden from recent settled credits.",
                        checked = true,
                        onCheckedChange = {},
                        modifier = Modifier.testTag("toggle_masked"),
                    )
                    PrivateSmsToggleRow(
                        title = "Include recurring income",
                        subtitle = "Includes estimated monthly income of ₹30,000 from recent settled credits.",
                        checked = true,
                        onCheckedChange = {},
                        modifier = Modifier.testTag("toggle_visible"),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val maskedNode =
            composeRule
                .onNodeWithTag("toggle_masked")
                .assertHeightIsAtLeast(48.dp)
                .assertIsOn()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
                .fetchSemanticsNode()
        assertNull(
            "Masked toggle row must not leak raw visual Text alongside ContentDescription",
            maskedNode.config.getOrNull(SemanticsProperties.Text),
        )
        val maskedCd =
            maskedNode.config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.joinToString(" ")
                .orEmpty()
        assertTrue("Expected title first in ContentDescription ($maskedCd)", maskedCd.startsWith("Include recurring income"))
        assertTrue("Expected spoken subtitle in ContentDescription ($maskedCd)", maskedCd.contains("Amount hidden"))
        assertFalse("Masked subtitle glyphs must not leak into ContentDescription ($maskedCd)", maskedCd.contains('•'))
        maskedNode.assertVoiceLabelAndToggleSemantics()

        val visibleNode = composeRule.onNodeWithTag("toggle_visible").fetchSemanticsNode()
        val visibleMergedText =
            visibleNode.config
                .getOrNull(SemanticsProperties.Text)
                ?.joinToString(" ") { it.text }
                .orEmpty()
        assertTrue("Expected visible subtitle in merged text ($visibleMergedText)", visibleMergedText.contains("₹30,000"))
        assertNull(
            "Default toggle row without subtitleContentDescription should not duplicate ContentDescription",
            visibleNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )
        visibleNode.assertVoiceLabelAndToggleSemantics()
        composeRule.onRoot(useUnmergedTree = true).fetchSemanticsNode().assertNoNestedInteractiveNodes()
    }
}
