package com.mysmsapp.privatesms.feature.inbox

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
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
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xxhdpi")
class WaveN49SwatchAndGalleryCheckboxContrastTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun chatThemeColorPickerSheet_preservesSwatchHexValuesRolesAndSelectionSemantics() {
        assertEquals(Color(0xFF1565C0), ChatThemeColor.DEFAULT.swatchColor)
        assertEquals(Color(0xFF006BA6), ChatThemeColor.OCEAN.swatchColor)
        assertEquals(Color(0xFF217A4B), ChatThemeColor.FOREST.swatchColor)
        assertEquals(Color(0xFF6F35A3), ChatThemeColor.PLUM.swatchColor)
        assertEquals(Color(0xFFC24A08), ChatThemeColor.SUNSET.swatchColor)
        assertEquals(Color(0xFFAD2460), ChatThemeColor.BERRY.swatchColor)
        assertEquals(Color(0xFF455A64), ChatThemeColor.SLATE.swatchColor)

        var selected: ChatThemeColor? = null
        var dismissed = false

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.AMOLED) {
                ChatThemeColorPickerSheet(
                    selectedThemeColor = ChatThemeColor.OCEAN,
                    onSelectThemeColor = { selected = it },
                    onDismiss = { dismissed = true },
                )
            }
        }
        composeRule.waitForIdle()

        ChatThemeColor.entries.forEach { preset ->
            val node = composeRule.onNodeWithTag("chat_theme_color_${preset.name}")
            node.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            if (preset == ChatThemeColor.OCEAN) {
                node.assertIsSelected()
            } else {
                node.assertIsNotSelected()
            }
        }

        composeRule.onNodeWithTag("chat_theme_color_SLATE").performClick()
        composeRule.waitForIdle()

        assertEquals(ChatThemeColor.SLATE, selected)
        assertTrue(dismissed)
    }

    @Test
    fun threadGalleryMediaSelection_rendersScrimmedCheckboxesWithoutCrowdingSizeBadge() {
        composeRule.setContent {
            MySmsTheme(darkTheme = true) {
                ConversationThreadGalleryDialog(
                    threadTitle = "Alex",
                    content = sampleGalleryMediaContent(),
                    isLoading = false,
                    initialTab = ThreadGalleryTab.MEDIA,
                    onDismiss = {},
                    onOpenPhoto = { _, _ -> },
                    onOpenMediaFile = {},
                    onOpenLink = {},
                    onShowInChat = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("thread_gallery_media_item_0").performTouchInput { longClick() }
        composeRule.waitForIdle()

        val selectedCheckbox =
            composeRule
                .onNodeWithTag("thread_gallery_media_checkbox_0", useUnmergedTree = true)
                .assertIsDisplayed()
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))
        composeRule
            .onNodeWithTag("thread_gallery_media_checkbox_1", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))

        composeRule
            .onNodeWithTag("thread_gallery_media_item_0")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Selected"))
        composeRule
            .onNodeWithTag("thread_gallery_media_item_1")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Not selected"))

        val sizeBadgeBounds =
            composeRule
                .onNodeWithTag("thread_gallery_media_size_0", useUnmergedTree = true)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        val checkboxBounds = selectedCheckbox.fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expected top-end checkbox scrim (${checkboxBounds.left}) not to overlap top-start size badge (${sizeBadgeBounds.right})",
            checkboxBounds.left >= sizeBadgeBounds.right,
        )
    }

    private fun sampleGalleryMediaContent(): ThreadGalleryContent =
        ThreadGalleryContent(
            media =
                listOf(
                    ThreadGalleryMediaItem(
                        messageId = "mms:1",
                        part = ThreadMmsPart(1L, Uri.parse("content://mms/part/1"), "image/jpeg", "bright.jpg"),
                        timestampEpochMs = 1_760_000_000_000L,
                        isVideo = false,
                        sizeBytes = 1_536_000L,
                    ),
                    ThreadGalleryMediaItem(
                        messageId = "mms:2",
                        part = ThreadMmsPart(2L, Uri.parse("content://mms/part/2"), "image/jpeg", "dark.jpg"),
                        timestampEpochMs = 1_760_000_001_000L,
                        isVideo = false,
                        sizeBytes = 512_000L,
                    ),
                ),
        )
}
