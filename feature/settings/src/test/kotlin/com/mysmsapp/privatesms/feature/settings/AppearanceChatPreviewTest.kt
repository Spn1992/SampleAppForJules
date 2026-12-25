package com.mysmsapp.privatesms.feature.settings

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class AppearanceChatPreviewTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private class AppearanceCardState(
        initialTheme: ThemePreference = ThemePreference.LIGHT,
        initialFontSize: ChatFontSizeOption = ChatFontSizeOption.NORMAL,
        initialDynamicColor: Boolean = false,
    ) {
        var theme by mutableStateOf(initialTheme)
        var fontSize by mutableStateOf(initialFontSize)
        var dynamicColor by mutableStateOf(initialDynamicColor)
    }

    @Test
    fun `preview mounts above theme pills and renders across Light, Dark, AMOLED, and Dynamic Color`() {
        val state = AppearanceCardState(initialTheme = ThemePreference.LIGHT)
        mountAppearanceCard(state)

        assertPreviewMountedAboveThemePills()
        assertPreviewState(expectedThemeLabel = "Light", expectedFontLabel = "Normal")
        captureScreenshot("/tmp/appearance_preview_light.png")

        selectThemeAndVerify(state, ThemePreference.DARK, "Dark")
        captureScreenshot("/tmp/appearance_preview_dark.png")

        selectThemeAndVerify(state, ThemePreference.AMOLED, "AMOLED")
        captureScreenshot("/tmp/appearance_preview_amoled.png")

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_DYNAMIC_COLOR_SWITCH).performClick()
        composeRule.waitForIdle()
        assertTrue(state.dynamicColor)
        assertPreviewState(expectedThemeLabel = "AMOLED", expectedDynamicColor = true)

        selectThemeAndVerify(state, ThemePreference.LIGHT, "Light", expectDynamicColor = true)
        captureScreenshot("/tmp/appearance_preview_dynamic.png")
    }

    @Test
    fun `preview updates message and timestamp text size across all ChatFontSizeOption pills`() {
        val state =
            AppearanceCardState(
                initialTheme = ThemePreference.DARK,
                initialFontSize = ChatFontSizeOption.SMALL,
            )
        mountAppearanceCard(state)

        var previousBodySizeSp = 0f
        var previousTimeSizeSp = 0f

        ChatFontSizeOption.entries.forEach { option ->
            composeRule.onNodeWithTag(SettingsTestTags.chatFontSizeOption(option)).performClick()
            composeRule.waitForIdle()
            assertEquals(option, state.fontSize)

            val (bodySizeSp, timeSizeSp) = assertFontScaleApplied(option)
            assertTrue("Expected body font size to increase for $option", bodySizeSp > previousBodySizeSp)
            assertTrue("Expected time font size to increase for $option", timeSizeSp > previousTimeSizeSp)
            previousBodySizeSp = bodySizeSp
            previousTimeSizeSp = timeSizeSp
        }

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_APPEARANCE_CHAT_PREVIEW)
            .assertContentDescriptionContains("Extra large", substring = true)
        captureScreenshot("/tmp/appearance_preview_extra_large.png")
    }

    @Test
    fun `extra large chat font with 2x OS font scale clamps bubble width and wraps without clipping`() {
        composeRule.activityRule.scenario.onActivity { it.actionBar?.hide() }
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme(themePreference = ThemePreference.LIGHT, dynamicColor = false) {
                    AppearanceChatPreviewBox(
                        selectedPreference = ThemePreference.LIGHT,
                        selectedChatFontSize = ChatFontSizeOption.EXTRA_LARGE,
                        dynamicColor = false,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        assertBubblesClampedAndWrapped()
        assertMergedTalkBackSemantics(expectedTheme = "Light", expectedFont = "Extra large")
        captureScreenshot("/tmp/appearance_preview_extra_large_os_2x.png")
    }

    private fun mountAppearanceCard(state: AppearanceCardState) {
        composeRule.activityRule.scenario.onActivity { it.actionBar?.hide() }
        composeRule.setContent {
            MySmsTheme(themePreference = state.theme, dynamicColor = state.dynamicColor) {
                SettingsAppearanceCard(
                    selectedPreference = state.theme,
                    selectedChatFontSize = state.fontSize,
                    dynamicColor = state.dynamicColor,
                    showDynamicColorToggle = true,
                    onSelectThemePreference = { state.theme = it },
                    onSelectChatFontSize = { state.fontSize = it },
                    onToggleDynamicColor = { state.dynamicColor = it },
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun selectThemeAndVerify(
        state: AppearanceCardState,
        option: ThemePreference,
        expectedLabel: String,
        expectDynamicColor: Boolean = false,
    ) {
        composeRule.onNodeWithTag(SettingsTestTags.themeOption(option)).performClick()
        composeRule.waitForIdle()
        assertEquals(option, state.theme)
        assertPreviewState(expectedThemeLabel = expectedLabel, expectedDynamicColor = expectDynamicColor)
    }

    private fun assertPreviewMountedAboveThemePills() {
        val previewBounds =
            composeRule
                .onNodeWithTag(SettingsTestTags.SETTINGS_APPEARANCE_CHAT_PREVIEW)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        val firstThemePillBounds =
            composeRule
                .onNodeWithTag(SettingsTestTags.themeOption(ThemePreference.SYSTEM))
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        assertTrue(
            "Expected preview (${previewBounds.bottom}) above theme pills (${firstThemePillBounds.top})",
            previewBounds.bottom <= firstThemePillBounds.top + 1f,
        )
    }

    private fun assertPreviewState(
        expectedThemeLabel: String,
        expectedFontLabel: String? = null,
        expectedDynamicColor: Boolean = false,
    ) {
        val previewNode =
            composeRule
                .onNodeWithTag(SettingsTestTags.SETTINGS_APPEARANCE_CHAT_PREVIEW)
                .assertIsDisplayed()
                .assertHasNoClickAction()
                .assertContentDescriptionContains(expectedThemeLabel, substring = true)
        if (expectedFontLabel != null) {
            previewNode.assertContentDescriptionContains(expectedFontLabel, substring = true)
        }
        if (expectedDynamicColor) {
            previewNode.assertContentDescriptionContains("dynamic colour", substring = true)
        }
        assertPreviewBubblesExistAndWithinContainer()
    }

    private fun assertFontScaleApplied(option: ChatFontSizeOption): Pair<Float, Float> {
        val incomingBodyLayout =
            composeRule
                .onNodeWithTag(SettingsTestTags.SETTINGS_APPEARANCE_PREVIEW_INCOMING_TEXT, useUnmergedTree = true)
                .getTextLayoutResult()
        val outgoingBodyLayout =
            composeRule
                .onNodeWithTag(SettingsTestTags.SETTINGS_APPEARANCE_PREVIEW_OUTGOING_TEXT, useUnmergedTree = true)
                .getTextLayoutResult()
        val incomingTimeLayout =
            composeRule
                .onNodeWithTag(SettingsTestTags.SETTINGS_APPEARANCE_PREVIEW_INCOMING_TIME, useUnmergedTree = true)
                .getTextLayoutResult()
        val outgoingTimeLayout =
            composeRule
                .onNodeWithTag(SettingsTestTags.SETTINGS_APPEARANCE_PREVIEW_OUTGOING_TIME, useUnmergedTree = true)
                .getTextLayoutResult()

        val bodySizeSp = incomingBodyLayout.layoutInput.style.fontSize.value
        val timeSizeSp = incomingTimeLayout.layoutInput.style.fontSize.value
        assertEquals(14f * option.scaleFactor, bodySizeSp, 0.05f)
        assertEquals(bodySizeSp, outgoingBodyLayout.layoutInput.style.fontSize.value, 0.01f)
        assertEquals(11f * option.scaleFactor, timeSizeSp, 0.05f)
        assertEquals(timeSizeSp, outgoingTimeLayout.layoutInput.style.fontSize.value, 0.01f)

        assertNoTextClipping("Incoming message ($option)", incomingBodyLayout)
        assertNoTextClipping("Outgoing message ($option)", outgoingBodyLayout)
        assertNoTextClipping("Incoming time ($option)", incomingTimeLayout)
        assertNoTextClipping("Outgoing time ($option)", outgoingTimeLayout)
        return bodySizeSp to timeSizeSp
    }

    private fun assertBubblesClampedAndWrapped() {
        val containerBounds =
            composeRule
                .onNodeWithTag(SettingsTestTags.SETTINGS_APPEARANCE_CHAT_PREVIEW)
                .assertIsDisplayed()
                .assertHasNoClickAction()
                .fetchSemanticsNode()
                .boundsInRoot
        val incomingBubbleBounds =
            composeRule
                .onNodeWithTag(SettingsTestTags.SETTINGS_APPEARANCE_PREVIEW_INCOMING_BUBBLE, useUnmergedTree = true)
                .fetchSemanticsNode()
                .boundsInRoot
        val outgoingBubbleBounds =
            composeRule
                .onNodeWithTag(SettingsTestTags.SETTINGS_APPEARANCE_PREVIEW_OUTGOING_BUBBLE, useUnmergedTree = true)
                .fetchSemanticsNode()
                .boundsInRoot

        val maxBubblePx = with(composeRule.density) { 260.dp.toPx() }
        assertTrue(incomingBubbleBounds.width <= maxBubblePx + 1f)
        assertTrue(outgoingBubbleBounds.width <= maxBubblePx + 1f)
        assertTrue(
            incomingBubbleBounds.right <= containerBounds.right + 1f &&
                incomingBubbleBounds.bottom <= containerBounds.bottom + 1f,
        )
        assertTrue(
            outgoingBubbleBounds.left >= containerBounds.left - 1f &&
                outgoingBubbleBounds.bottom <= containerBounds.bottom + 1f,
        )

        val incomingLayout =
            composeRule
                .onNodeWithTag(SettingsTestTags.SETTINGS_APPEARANCE_PREVIEW_INCOMING_TEXT, useUnmergedTree = true)
                .getTextLayoutResult()
        val outgoingLayout =
            composeRule
                .onNodeWithTag(SettingsTestTags.SETTINGS_APPEARANCE_PREVIEW_OUTGOING_TEXT, useUnmergedTree = true)
                .getTextLayoutResult()
        assertTrue("Expected incoming message to wrap across multiple lines", incomingLayout.lineCount > 1)
        assertTrue("Expected outgoing message to wrap across multiple lines", outgoingLayout.lineCount > 1)
        assertNoTextClipping("Incoming message (2x OS scale)", incomingLayout)
        assertNoTextClipping("Outgoing message (2x OS scale)", outgoingLayout)
    }

    private fun assertMergedTalkBackSemantics(
        expectedTheme: String,
        expectedFont: String,
    ) {
        val mergedNode =
            composeRule
                .onNodeWithTag(SettingsTestTags.SETTINGS_APPEARANCE_CHAT_PREVIEW)
                .fetchSemanticsNode()
        val mergedCd = mergedNode.config[SemanticsProperties.ContentDescription].joinToString(" ")
        assertTrue("Expected TalkBack description to mention $expectedTheme, got: $mergedCd", mergedCd.contains(expectedTheme))
        assertTrue("Expected TalkBack description to mention $expectedFont, got: $mergedCd", mergedCd.contains(expectedFont))
        assertTrue(
            "Expected merged preview node to have no merged children for concise TalkBack traversal",
            mergedNode.children.isEmpty(),
        )
    }

    private fun assertPreviewBubblesExistAndWithinContainer() {
        val containerBounds =
            composeRule
                .onNodeWithTag(SettingsTestTags.SETTINGS_APPEARANCE_CHAT_PREVIEW)
                .fetchSemanticsNode()
                .boundsInRoot
        val incomingBounds =
            composeRule
                .onNodeWithTag(SettingsTestTags.SETTINGS_APPEARANCE_PREVIEW_INCOMING_BUBBLE, useUnmergedTree = true)
                .fetchSemanticsNode()
                .boundsInRoot
        val outgoingBounds =
            composeRule
                .onNodeWithTag(SettingsTestTags.SETTINGS_APPEARANCE_PREVIEW_OUTGOING_BUBBLE, useUnmergedTree = true)
                .fetchSemanticsNode()
                .boundsInRoot

        assertTrue("Expected incoming bubble to have positive size", incomingBounds.width > 0f && incomingBounds.height > 0f)
        assertTrue("Expected outgoing bubble to have positive size", outgoingBounds.width > 0f && outgoingBounds.height > 0f)
        assertTrue("Expected incoming bubble left of outgoing bubble", incomingBounds.left < outgoingBounds.left)
        assertTrue("Expected outgoing bubble below incoming bubble", outgoingBounds.top >= incomingBounds.bottom - 1f)
        assertTrue(
            "Expected bubbles to remain inside preview container",
            incomingBounds.left >= containerBounds.left - 1f &&
                outgoingBounds.right <= containerBounds.right + 1f,
        )
    }

    private fun assertNoTextClipping(
        label: String,
        layout: TextLayoutResult,
    ) {
        assertFalse(
            "$label overflowed vertically: size=${layout.size}, multiParagraphHeight=${layout.multiParagraph.height}",
            layout.didOverflowHeight,
        )
        for (line in 0 until layout.lineCount) {
            assertFalse("$label was ellipsized on line $line", layout.isLineEllipsized(line))
            val lineRight = layout.getLineRight(line)
            assertTrue(
                "$label line $line right ($lineRight) exceeded measured width (${layout.size.width})",
                lineRight <= layout.size.width + 1f,
            )
        }
    }

    private fun SemanticsNodeInteraction.getTextLayoutResult(): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        val action = fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult]
        val succeeded = action.action?.invoke(results) == true
        assertTrue("Expected GetTextLayoutResult to succeed", succeeded && results.isNotEmpty())
        return results.first()
    }

    private fun captureScreenshot(path: String) {
        val file = File(path)
        file.parentFile?.mkdirs()
        composeRule.activityRule.scenario.onActivity { activity ->
            val view = activity.window.decorView
            if (view.width > 0 && view.height > 0) {
                val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(bitmap))
                FileOutputStream(file).use { stream ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
                }
            }
        }
    }
}
