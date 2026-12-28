package com.mysmsapp.privatesms.core.designsystem.component

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class AdaptiveReflowChipTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun adaptiveMaxLines_respectsThresholdBoundaries() {
        assertEquals(1, adaptiveMaxLines(fontScale = 1.0f, availableWidth = 360.dp))
        assertEquals(1, adaptiveMaxLines(fontScale = 1.49f, availableWidth = 390.dp))
        assertEquals(2, adaptiveMaxLines(fontScale = 1.0f, availableWidth = 360.dp, standardMaxLines = 2))

        assertEquals(Int.MAX_VALUE, adaptiveMaxLines(fontScale = 1.0f, availableWidth = 359.dp))
        assertEquals(Int.MAX_VALUE, adaptiveMaxLines(fontScale = 1.0f, availableWidth = 320.dp))
        assertEquals(
            Int.MAX_VALUE,
            adaptiveMaxLines(fontScale = AdaptiveLayoutDefaults.REFLOW_FONT_SCALE, availableWidth = 360.dp),
        )
        assertEquals(Int.MAX_VALUE, adaptiveMaxLines(fontScale = 2.0f, availableWidth = 411.dp))
        assertEquals(4, adaptiveMaxLines(fontScale = 1.5f, availableWidth = 360.dp, reflowMaxLines = 4))
    }

    @Test
    fun adaptiveTextOverflow_respectsThresholdBoundaries() {
        assertEquals(TextOverflow.Ellipsis, adaptiveTextOverflow(fontScale = 1.0f, availableWidth = 360.dp))
        assertEquals(TextOverflow.Ellipsis, adaptiveTextOverflow(fontScale = 1.49f, availableWidth = 390.dp))

        assertEquals(TextOverflow.Clip, adaptiveTextOverflow(fontScale = 1.0f, availableWidth = 359.dp))
        assertEquals(
            TextOverflow.Clip,
            adaptiveTextOverflow(fontScale = AdaptiveLayoutDefaults.REFLOW_FONT_SCALE, availableWidth = 360.dp),
        )
        assertEquals(TextOverflow.Clip, adaptiveTextOverflow(fontScale = 2.0f, availableWidth = 320.dp))
    }

    @Test
    @Config(qualifiers = "w390dp-h844dp-xxhdpi", fontScale = 1.0f)
    fun adaptiveReflowChip_staysCompactSingleLineEllipsisAtStandardScale() {
        val longLabel =
            "Very Long Custom Inbox Category Name That Should Ellipsize On One Line At Standard Scale"
        composeRule.setContent {
            MySmsTheme {
                AdaptiveReflowChip(
                    label = longLabel,
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.testTag("reflow_chip_standard"),
                    interactionModifier = Modifier.clickable(role = Role.Button, onClick = {}),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("reflow_chip_standard")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))

        val layout = getTextLayoutResult(longLabel)
        assertEquals("Expected single line at standard scale", 1, layout.lineCount)
        assertTrue("Expected ellipsis at standard scale", layout.isLineEllipsized(0))
    }

    @Test
    @Config(qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
    fun adaptiveReflowChip_wrapsWithoutEllipsisAndKeeps48dpHeightAt200PercentScale() {
        val longLabel = "Sort: Unread Priority Conversations First"
        var clicked = false

        composeRule.setContent {
            MySmsTheme {
                AdaptiveReflowChip(
                    label = longLabel,
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.testTag("reflow_chip_scaled"),
                    interactionModifier = Modifier.clickable(role = Role.Button, onClick = { clicked = true }),
                    leadingContent = {
                        Icon(
                            imageVector = Icons.Filled.Star,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    trailingContent = {
                        Icon(
                            imageVector = Icons.Filled.ArrowDropDown,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                )
            }
        }
        composeRule.waitForIdle()

        val chipNode =
            composeRule
                .onNodeWithTag("reflow_chip_scaled")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        val bounds = chipNode.getUnclippedBoundsInRoot()
        assertTrue("Expected chip to stay within 320dp viewport ($bounds)", bounds.right <= 321.dp)

        val layout = assertNoVisualOverflowOrEllipsis(longLabel)
        assertTrue("Expected multi-line wrapping at 200% font scale, got ${layout.lineCount}", layout.lineCount > 1)

        chipNode.performClick()
        assertTrue(clicked)
    }

    private fun assertNoVisualOverflowOrEllipsis(text: String): TextLayoutResult {
        val layout = getTextLayoutResult(text)
        assertFalse("Expected '$text' without visual overflow", layout.hasVisualOverflow)
        for (line in 0 until layout.lineCount) {
            assertFalse("Expected line $line of '$text' not to be ellipsized", layout.isLineEllipsized(line))
        }
        return layout
    }

    private fun getTextLayoutResult(text: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        val resolved =
            composeRule
                .onNodeWithText(text, useUnmergedTree = true)
                .fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult]
                .action
                ?.invoke(layouts) == true
        assertTrue("Expected TextLayoutResult for '$text'", resolved && layouts.isNotEmpty())
        return layouts.first()
    }
}
