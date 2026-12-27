package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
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
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.QuickReplyDefaults
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
class WaveN750SettingsQuickRepliesNoTruncationTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val componentActivityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(componentActivityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun settingsCustomQuickRepliesCard_rendersFull160CharTemplateWithoutEllipsisAt320dpAnd200PercentScale() {
        val fullLengthTemplate =
            "Thanks for reaching out! I am currently driving and will reply with the complete delivery confirmation and receipt details as soon as I park safely later."
                .padEnd(QuickReplyDefaults.MAX_TEMPLATE_LENGTH, '.')
                .take(QuickReplyDefaults.MAX_TEMPLATE_LENGTH)
        assertEquals(QuickReplyDefaults.MAX_TEMPLATE_LENGTH, fullLengthTemplate.length)

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsCustomQuickRepliesCard(
                        templates = listOf(fullLengthTemplate),
                        onAddQuickReply = {},
                        onEditQuickReply = { _, _ -> },
                        onDeleteQuickReply = {},
                        onResetQuickRepliesToDefaults = {},
                        initialExpanded = true,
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
        assertTrue("Expected TextLayoutResult for Settings quick-reply text", layouts.isNotEmpty())
        val layout = layouts.first()
        assertFalse("Expected 160-char Settings quick reply to render without visual overflow", layout.hasVisualOverflow)
        for (line in 0 until layout.lineCount) {
            assertFalse("Expected line $line not to be ellipsized", layout.isLineEllipsized(line))
        }

        val editBounds =
            composeRule
                .onNodeWithTag(SettingsWaveD9TestTags.quickReplyEditButton(0))
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        val deleteBounds =
            composeRule
                .onNodeWithTag(SettingsWaveD9TestTags.quickReplyDeleteButton(0))
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        assertTrue("Expected edit button within 320dp ($editBounds)", editBounds.right <= 321.dp)
        assertTrue("Expected delete button within 320dp ($deleteBounds)", deleteBounds.right <= 321.dp)
    }
}
