package com.mysmsapp.privatesms.core.designsystem.component

import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.QuickReplyDefaults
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
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
class WaveN750QuickReplyNoTruncationTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun quickReplyManagerContent_rendersFull160CharTemplateWithoutEllipsisAt320dpAnd200PercentScale() {
        val fullLengthTemplate =
            "Thanks for checking in! I am currently in a client meeting and will call you back with the full project update as soon as I step out around 5:30 PM today."
                .padEnd(QuickReplyDefaults.MAX_TEMPLATE_LENGTH, '.')
                .take(QuickReplyDefaults.MAX_TEMPLATE_LENGTH)
        assertEquals(QuickReplyDefaults.MAX_TEMPLATE_LENGTH, fullLengthTemplate.length)

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    QuickReplyManagerContent(
                        templates = listOf(fullLengthTemplate),
                        onAddTemplate = {},
                        onEditTemplate = { _, _ -> },
                        onDeleteTemplate = {},
                        onResetToDefaults = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val textNode =
            composeRule
                .onNodeWithText(fullLengthTemplate)
                .performScrollTo()
                .assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        textNode
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layouts)
        assertTrue("Expected TextLayoutResult for template text", layouts.isNotEmpty())
        val layout = layouts.first()
        assertFalse("Expected 160-char quick reply to render without visual overflow", layout.hasVisualOverflow)
        for (line in 0 until layout.lineCount) {
            assertFalse("Expected line $line not to be ellipsized", layout.isLineEllipsized(line))
        }

        val editBounds =
            composeRule
                .onNodeWithTag(QuickReplyManagerTestTags.editButton(0))
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        val deleteBounds =
            composeRule
                .onNodeWithTag(QuickReplyManagerTestTags.deleteButton(0))
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        assertTrue("Expected edit button within 320dp ($editBounds)", editBounds.right <= 321.dp)
        assertTrue("Expected delete button within 320dp ($deleteBounds)", deleteBounds.right <= 321.dp)
    }
}
