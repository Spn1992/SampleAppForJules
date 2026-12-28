package com.mysmsapp.privatesms.core.designsystem.component

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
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
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class WaveN902SignaturePreviewFontScaleTest {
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

    private val longSignaturePreview =
        "Sent via Private SMS secure offline messaging — please reply to my work number for urgent updates and confirmation receipts."

    private fun renderSignaturePreview(
        containerWidth: Dp,
        fontScale: Float,
        onDisableSignatureClick: (() -> Unit)? = null,
    ): TextLayoutResult {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = fontScale)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(containerWidth)) {
                        SignaturePreviewRow(
                            previewText = longSignaturePreview,
                            disableActionLabel = "Turn off",
                            previewTestTag = "sig_preview_row",
                            disableButtonTestTag = "sig_disable_btn",
                            onDisableSignatureClick = onDisableSignatureClick,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("sig_preview_row").assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        composeRule
            .onNodeWithText(longSignaturePreview)
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layouts)
        assertTrue("Expected TextLayoutResult for signature preview", layouts.isNotEmpty())
        return layouts.first()
    }

    @Test
    fun readOnlySignaturePreviewRow_preservesTwoLineCapAtStandardScaleAndWideWidth() {
        val layout = renderSignaturePreview(containerWidth = 390.dp, fontScale = 1.0f)
        assertTrue("Expected default 2-line cap at 1.0f / 390dp, got ${layout.lineCount}", layout.lineCount <= 2)
    }

    @Test
    fun readOnlySignaturePreviewRow_wrapsWithoutEllipsisAt150PercentFontScale() {
        val layout = renderSignaturePreview(containerWidth = 390.dp, fontScale = 1.5f)
        assertTrue("Expected > 2 lines at 1.5f fontScale, got ${layout.lineCount}", layout.lineCount > 2)
        assertFalse("Expected no visual overflow at 1.5f fontScale", layout.hasVisualOverflow)
        for (line in 0 until layout.lineCount) {
            assertFalse("Line $line should not be ellipsized at 1.5f fontScale", layout.isLineEllipsized(line))
        }
    }

    @Test
    fun readOnlySignaturePreviewRow_wrapsWithoutEllipsisAt200PercentFontScale() {
        val layout = renderSignaturePreview(containerWidth = 390.dp, fontScale = 2.0f)
        assertTrue("Expected > 2 lines at 2.0f fontScale, got ${layout.lineCount}", layout.lineCount > 2)
        assertFalse("Expected no visual overflow at 2.0f fontScale", layout.hasVisualOverflow)
        for (line in 0 until layout.lineCount) {
            assertFalse("Line $line should not be ellipsized at 2.0f fontScale", layout.isLineEllipsized(line))
        }
    }

    @Test
    fun readOnlySignaturePreviewRow_wrapsWithoutEllipsisAtNarrow320dpWidth() {
        val layout = renderSignaturePreview(containerWidth = 320.dp, fontScale = 1.0f)
        assertTrue("Expected > 2 lines at 320dp width, got ${layout.lineCount}", layout.lineCount > 2)
        assertFalse("Expected no visual overflow at 320dp width", layout.hasVisualOverflow)
        for (line in 0 until layout.lineCount) {
            assertFalse("Line $line should not be ellipsized at 320dp width", layout.isLineEllipsized(line))
        }
    }

    @Test
    fun interactiveSignaturePreviewRow_keepsDisableButton48dpAndWrapsTextAt200PercentFontScale() {
        val layout =
            renderSignaturePreview(
                containerWidth = 320.dp,
                fontScale = 2.0f,
                onDisableSignatureClick = {},
            )
        assertFalse("Expected no visual overflow with disable action at 2.0f fontScale", layout.hasVisualOverflow)
        composeRule
            .onNodeWithTag("sig_disable_btn")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
    }
}
