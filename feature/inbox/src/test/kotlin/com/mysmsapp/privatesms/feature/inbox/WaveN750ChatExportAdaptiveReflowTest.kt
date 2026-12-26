package com.mysmsapp.privatesms.feature.inbox

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
class WaveN750ChatExportAdaptiveReflowTest {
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
    fun chatExportFormatDialog_stacksScopeAndDeliveryWithoutEllipsisAndShowsCheckmarks_lightTheme() {
        assertExportDialogReflowAndSelectionCues(darkTheme = false)
    }

    @Test
    fun chatExportFormatDialog_stacksScopeAndDeliveryWithoutEllipsisAndShowsCheckmarks_darkTheme() {
        assertExportDialogReflowAndSelectionCues(darkTheme = true)
    }

    private fun assertExportDialogReflowAndSelectionCues(darkTheme: Boolean) {
        var selectedScope by mutableStateOf(ChatExportScope.FULL_CONVERSATION)
        var selectedDelivery by mutableStateOf(ChatExportDelivery.SAVE_TO_DEVICE)

        composeRule.setContent {
            MySmsTheme(darkTheme = darkTheme) {
                ChatExportFormatDialog(
                    conversationTitle = "Alex Rivera",
                    messageCount = 1234,
                    hasMoreOlderMessages = true,
                    selectedScope = selectedScope,
                    onSelectScope = { selectedScope = it },
                    allowShare = true,
                    selectedDelivery = selectedDelivery,
                    onSelectDelivery = { selectedDelivery = it },
                    selectedFormat = ChatExportFormat.TXT,
                    onSelectFormat = {},
                    onConfirmExport = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertStackedGroup("export_scope_group", "export_scope_full", "export_scope_loaded")
        val shareDeliveryNode = assertStackedGroup("export_delivery_group", "export_delivery_save", "export_delivery_share")

        // Checkmark icon is present for selected options and absent for unselected options.
        composeRule.onNodeWithTag("export_scope_full_selected_check", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithTag("export_scope_loaded_selected_check", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag("export_delivery_save_selected_check", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithTag("export_delivery_share_selected_check", useUnmergedTree = true).assertDoesNotExist()

        // Zero ellipsized characters on option labels.
        assertNoTextOverflow(composeRule.onNodeWithText("Full conversation", useUnmergedTree = true))
        assertNoTextOverflow(composeRule.onNodeWithText("Loaded messages only (1234)", useUnmergedTree = true))
        assertNoTextOverflow(composeRule.onNodeWithText("Save to device", useUnmergedTree = true))
        assertNoTextOverflow(composeRule.onNodeWithText("Share", useUnmergedTree = true))

        // Switching delivery selection moves the non-color checkmark cue.
        shareDeliveryNode.performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("export_delivery_save_selected_check", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag("export_delivery_share_selected_check", useUnmergedTree = true).assertExists()
    }

    private fun assertStackedGroup(
        groupTag: String,
        firstTag: String,
        secondTag: String,
    ): SemanticsNodeInteraction {
        composeRule
            .onNodeWithTag(groupTag)
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
        val firstNode =
            composeRule
                .onNodeWithTag(firstTag)
                .performScrollTo()
                .assertIsDisplayed()
                .assertIsSelected()
                .assertHeightIsAtLeast(48.dp)
        val secondNode =
            composeRule
                .onNodeWithTag(secondTag)
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
        val firstBounds = firstNode.getUnclippedBoundsInRoot()
        val secondBounds = secondNode.getUnclippedBoundsInRoot()
        assertTrue(
            "Expected $firstTag and $secondTag to stack vertically ($firstBounds vs $secondBounds)",
            secondBounds.top >= firstBounds.bottom,
        )
        assertTrue("Expected $firstTag within 320dp ($firstBounds)", firstBounds.right <= 321.dp)
        assertTrue("Expected $secondTag within 320dp ($secondBounds)", secondBounds.right <= 321.dp)
        return secondNode
    }

    private fun assertNoTextOverflow(node: SemanticsNodeInteraction) {
        val layouts = mutableListOf<TextLayoutResult>()
        node
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layouts)
        assertTrue("Expected TextLayoutResult for node", layouts.isNotEmpty())
        val layout = layouts.first()
        assertFalse(
            "Expected zero vertical overflow (size=${layout.size}, lines=${layout.lineCount}, text='${layout.layoutInput.text}')",
            layout.didOverflowHeight,
        )
        for (line in 0 until layout.lineCount) {
            assertFalse("Expected line $line not to be ellipsized", layout.isLineEllipsized(line))
            val lineWidth = layout.getLineRight(line) - layout.getLineLeft(line)
            assertTrue(
                "Expected line $line width ($lineWidth) to fit within layout width (${layout.size.width})",
                lineWidth <= layout.size.width + 1f,
            )
        }
    }
}
