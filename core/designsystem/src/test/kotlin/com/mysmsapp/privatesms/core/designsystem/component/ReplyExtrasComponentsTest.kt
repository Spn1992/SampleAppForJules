package com.mysmsapp.privatesms.core.designsystem.component

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.QuickReplyDefaults
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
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
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ReplyExtrasComponentsTest {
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
    fun signaturePreviewRow_showsDisableButtonAndInvokesCallback() {
        var disableClicks = 0
        composeRule.setContent {
            MySmsTheme {
                SignaturePreviewRow(
                    previewText = "Signature: -- Work SIM",
                    disableActionLabel = "Hide",
                    previewTestTag = "sig_preview_tag",
                    disableButtonTestTag = "sig_hide_tag",
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    onDisableSignatureClick = { disableClicks += 1 },
                )
            }
        }

        composeRule.onNodeWithTag("sig_preview_tag").assertIsDisplayed()
        composeRule.onNodeWithText("Signature: -- Work SIM").assertIsDisplayed()
        composeRule
            .onNodeWithTag("sig_hide_tag")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, disableClicks)
    }

    @Test
    fun signaturePreviewRow_hidesDisableButtonWhenCallbackIsNull() {
        composeRule.setContent {
            MySmsTheme {
                SignaturePreviewRow(
                    previewText = "Signature: -- Global",
                    disableActionLabel = "Hide",
                    previewTestTag = "sig_preview_tag",
                    disableButtonTestTag = "sig_hide_tag",
                    onDisableSignatureClick = null,
                )
            }
        }

        composeRule.onNodeWithTag("sig_preview_tag").assertIsDisplayed()
        composeRule.onNodeWithTag("sig_hide_tag").assertDoesNotExist()
    }

    @Test
    fun quickReplyTemplateStrip_rendersChipsAndDispatchesSelectedTemplate() {
        val selected = mutableListOf<String>()
        composeRule.setContent {
            MySmsTheme {
                QuickReplyTemplateStrip(
                    templates = listOf("On my way", "Call you back"),
                    onSelectTemplate = { selected += it },
                    stripTestTag = "quick_strip_tag",
                    chipTestTag = { index -> "quick_chip_$index" },
                )
            }
        }

        composeRule.onNodeWithTag("quick_strip_tag").assertIsDisplayed()
        composeRule
            .onNodeWithTag("quick_chip_0")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.onNodeWithTag("quick_chip_1").assertIsDisplayed().performClick()
        assertEquals(listOf("On my way", "Call you back"), selected)
    }

    @Test
    fun quickReplyTemplateStrip_rendersNothingWhenEmpty() {
        composeRule.setContent {
            MySmsTheme {
                QuickReplyTemplateStrip(
                    templates = emptyList(),
                    onSelectTemplate = {},
                    stripTestTag = "quick_strip_tag",
                    chipTestTag = { index -> "quick_chip_$index" },
                )
            }
        }

        composeRule.onNodeWithTag("quick_strip_tag").assertDoesNotExist()
    }

    @Test
    fun quickReplyTemplateStrip_rendersManageChipEvenWhenEmpty() {
        var manageClicked = 0
        composeRule.setContent {
            MySmsTheme {
                QuickReplyTemplateStrip(
                    templates = emptyList(),
                    onSelectTemplate = {},
                    stripTestTag = "quick_strip_tag",
                    chipTestTag = { index -> "quick_chip_$index" },
                    onManageTemplates = { manageClicked++ },
                    manageChipTestTag = "quick_manage_chip",
                )
            }
        }

        composeRule.onNodeWithTag("quick_strip_tag").assertIsDisplayed()
        composeRule
            .onNodeWithTag("quick_manage_chip")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, manageClicked)
    }

    @Test
    fun quickReplyManagerBottomSheet_supportsReorderTalkBackLabelsAndCrud() {
        var templates by mutableStateOf(listOf("First reply", "Second reply"))
        var dismissed = false

        composeRule.setContent {
            MySmsTheme {
                QuickReplyManagerBottomSheet(
                    templates = templates,
                    onAddTemplate = { text -> templates = templates + text },
                    onEditTemplate = { index, text ->
                        templates = templates.mapIndexed { i, v -> if (i == index) text else v }
                    },
                    onDeleteTemplate = { index ->
                        templates = templates.filterIndexed { i, _ -> i != index }
                    },
                    onReorderTemplate = { from, to ->
                        val mutable = templates.toMutableList()
                        val item = mutable.removeAt(from)
                        mutable.add(to, item)
                        templates = mutable
                    },
                    onResetToDefaults = { templates = listOf("Default one", "Default two") },
                    onDismissRequest = { dismissed = true },
                )
            }
        }

        // Boundary disabling & TalkBack labels
        composeRule
            .onNodeWithTag(QuickReplyManagerTestTags.moveUpButton(0))
            .assertIsNotEnabled()
            .assertContentDescriptionEquals("Move quick reply First reply up")
        composeRule
            .onNodeWithTag(QuickReplyManagerTestTags.moveDownButton(0))
            .assertIsEnabled()
            .assertContentDescriptionEquals("Move quick reply First reply down")
            .performClick()
        assertEquals(listOf("Second reply", "First reply"), templates)

        composeRule
            .onNodeWithTag(QuickReplyManagerTestTags.moveDownButton(1))
            .assertIsNotEnabled()
            .assertContentDescriptionEquals("Move quick reply First reply down")

        // Add template
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.ADD_BUTTON).performClick()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DIALOG_INPUT).performTextInput("Third reply")
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DIALOG_SAVE_BUTTON).performClick()
        assertEquals(listOf("Second reply", "First reply", "Third reply"), templates)

        // Delete template via confirmation dialog
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.deleteButton(2)).performClick()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DELETE_CONFIRM_BUTTON).performClick()
        assertEquals(listOf("Second reply", "First reply"), templates)

        // Reset defaults via confirmation dialog
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.RESET_BUTTON).performClick()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.RESET_CONFIRM_BUTTON).performClick()
        assertEquals(listOf("Default one", "Default two"), templates)

        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DONE_BUTTON).performClick()
        assertEquals(true, dismissed)
    }

    @Test
    fun quickReplyTemplateStrip_pinsManageChipVisibleWithDefaultsAndTwentyCustomTemplatesWhileScrolled() {
        var manageClicks = 0
        var templates by mutableStateOf(QuickReplyDefaults.DEFAULT_TEMPLATES)

        composeRule.setContent {
            MySmsTheme {
                QuickReplyTemplateStrip(
                    templates = templates,
                    onSelectTemplate = {},
                    stripTestTag = "quick_strip_tag",
                    chipTestTag = { index -> "quick_chip_$index" },
                    onManageTemplates = { manageClicks++ },
                    manageChipTestTag = "quick_manage_chip",
                    maxTemplatesHeight = 144.dp,
                )
            }
        }

        // Visible immediately on 5 default templates without scrolling
        composeRule
            .onNodeWithTag("quick_manage_chip")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, manageClicks)

        // Switch to 20 custom templates and scroll template row to the last chip
        templates = (1..QuickReplyDefaults.MAX_TEMPLATES_COUNT).map { "Custom template reply #$it" }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("quick_manage_chip").assertIsDisplayed()
        composeRule.onNodeWithTag("quick_chip_19").performScrollTo().assertIsDisplayed()
        composeRule
            .onNodeWithTag("quick_manage_chip")
            .assertIsDisplayed()
            .performClick()
        assertEquals(2, manageClicks)
    }

    @Test
    fun quickReplyManagerBottomSheet_displaysInlineErrorBannerWithRetryAndDismiss() {
        var retryClicks = 0
        var dismissClicks = 0

        composeRule.setContent {
            MySmsTheme {
                QuickReplyManagerBottomSheet(
                    templates = listOf("Custom reply"),
                    onDismissRequest = {},
                    onAddTemplate = {},
                    onEditTemplate = { _, _ -> },
                    onDeleteTemplate = {},
                    onReorderTemplate = { _, _ -> },
                    onResetToDefaults = {},
                    errorMessage = "Couldn’t save quick reply. Your saved list is unchanged.",
                    onRetryError = { retryClicks++ },
                    onDismissError = { dismissClicks++ },
                )
            }
        }

        composeRule.onNodeWithTag(QuickReplyManagerTestTags.ERROR_BANNER).assertIsDisplayed()
        composeRule
            .onNodeWithTag(QuickReplyManagerTestTags.ERROR_RETRY_BUTTON)
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule
            .onNodeWithTag(QuickReplyManagerTestTags.ERROR_DISMISS_BUTTON)
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertEquals(1, retryClicks)
        assertEquals(1, dismissClicks)
    }

    @Test
    fun quickReplyTemplateStrip_wrapsAllChipsWithin320dpAt200PercentFontScaleWithoutHorizontalScroll() {
        val templates = listOf("On my way", "Call you back", "Running 10 mins late", "See you soon")
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp).testTag("quick_reply_reflow_container")) {
                        QuickReplyTemplateStrip(
                            templates = templates,
                            onSelectTemplate = {},
                            stripTestTag = "quick_strip_reflow",
                            chipTestTag = { index -> "quick_reflow_chip_$index" },
                            onManageTemplates = {},
                            manageChipTestTag = "quick_reflow_manage",
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val container = composeRule.onNodeWithTag("quick_reply_reflow_container").fetchSemanticsNode().boundsInRoot
        val chipBounds =
            templates.indices.map { index ->
                val node = composeRule.onNodeWithTag("quick_reflow_chip_$index").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
                node.fetchSemanticsNode().boundsInRoot
            }
        chipBounds.forEachIndexed { index, bounds ->
            assertTrue(
                "Chip $index should remain within 320dp container ($bounds vs $container)",
                bounds.left >= container.left - 1f && bounds.right <= container.right + 1f,
            )
        }
        assertTrue(
            "Expected multi-row wrapping at 320dp / 2.0f fontScale",
            chipBounds.maxOf { it.top } >= chipBounds.minOf { it.bottom } - 1f,
        )
        val manageBounds =
            composeRule
                .onNodeWithTag("quick_reflow_manage")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
                .boundsInRoot
        assertTrue(
            "Manage chip should remain within 320dp container ($manageBounds vs $container)",
            manageBounds.right <= container.right + 1f,
        )
    }
}
