package com.mysmsapp.privatesms.feature.settings

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.notifications.NotificationActionSlotOption
import com.mysmsapp.privatesms.core.notifications.NotificationActionSlotsConfig
import org.junit.Assert.assertEquals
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
@Config(sdk = [34], qualifiers = "w412dp-h920dp-xxhdpi")
class WaveN902NotificationActionSlotsFontScaleTest {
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

    private fun renderSection(
        containerWidth: Dp,
        fontScale: Float,
    ) {
        val config =
            NotificationActionSlotsConfig(
                slot1 = NotificationActionSlotOption.REPLY,
                slot2 = NotificationActionSlotOption.MARK_AS_READ,
                slot3 = NotificationActionSlotOption.ARCHIVE,
            )
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = fontScale)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(containerWidth)) {
                        Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                            SettingsNotificationActionSlotsSection(
                                config = config,
                                onSelectSlotAction = { _, _ -> },
                                onSelectShadeMuteDuration = {},
                                onResetToDefaults = {},
                            )
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun extractLayoutByTag(tag: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        composeRule
            .onNodeWithTag(tag, useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layouts)
        assertTrue("Expected TextLayoutResult for tag '$tag'", layouts.isNotEmpty())
        return layouts.first()
    }

    private fun assertRelaxedFullLayout(
        label: String,
        layout: TextLayoutResult,
        scale: Float,
    ) {
        assertEquals("Expected relaxed maxLines on $label at ${scale}x", Int.MAX_VALUE, layout.layoutInput.maxLines)
        assertFalse("Expected $label not to overflow height at ${scale}x", layout.didOverflowHeight)
        assertEquals(
            "Expected all characters of $label to be laid out at ${scale}x",
            layout.layoutInput.text.length,
            layout.getLineEnd(layout.lineCount - 1),
        )
        for (line in 0 until layout.lineCount) {
            assertFalse("Expected $label line $line not to be ellipsized at ${scale}x", layout.isLineEllipsized(line))
        }
    }

    private fun extractLayoutByText(text: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        composeRule
            .onNodeWithText(text, useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layouts)
        assertTrue("Expected TextLayoutResult for '$text'", layouts.isNotEmpty())
        return layouts.first()
    }

    @Test
    fun notificationShadePreview_relaxesSenderAndActionLabelsAt150And200PercentFontScale() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val senderText = context.getString(R.string.settings_notification_actions_preview_sender)
        val config =
            NotificationActionSlotsConfig(
                slot1 = NotificationActionSlotOption.REPLY,
                slot2 = NotificationActionSlotOption.MARK_AS_READ,
                slot3 = NotificationActionSlotOption.ARCHIVE,
            )
        var activeFontScale by mutableStateOf(1.5f)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = activeFontScale)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                            SettingsNotificationActionSlotsSection(
                                config = config,
                                onSelectSlotAction = { _, _ -> },
                                onSelectShadeMuteDuration = {},
                                onResetToDefaults = {},
                            )
                        }
                    }
                }
            }
        }

        val previewTags =
            listOf(
                SettingsTestTags.notificationActionPreviewButton(0, NotificationActionSlotOption.REPLY),
                SettingsTestTags.notificationActionPreviewButton(1, NotificationActionSlotOption.MARK_AS_READ),
                SettingsTestTags.notificationActionPreviewButton(2, NotificationActionSlotOption.ARCHIVE),
            )
        for (scale in listOf(1.5f, 2.0f)) {
            activeFontScale = scale
            composeRule.waitForIdle()

            composeRule
                .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_PREVIEW_CARD)
                .performScrollTo()
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

            assertRelaxedFullLayout("preview sender", extractLayoutByText(senderText), scale)
            previewTags.forEach { tag ->
                assertRelaxedFullLayout(tag, extractLayoutByTag(tag), scale)
            }
        }
    }

    @Test
    fun notificationShadePreview_preservesSingleLineCapsAtStandardFontScale() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val senderText = context.getString(R.string.settings_notification_actions_preview_sender)

        renderSection(containerWidth = 390.dp, fontScale = 1.0f)

        val senderLayouts = mutableListOf<TextLayoutResult>()
        composeRule
            .onNodeWithText(senderText, useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(senderLayouts)
        assertTrue("Expected sender layout at 1.0x", senderLayouts.isNotEmpty())
        assertEquals(1, senderLayouts.first().layoutInput.maxLines)

        val actionLayout =
            extractLayoutByTag(
                SettingsTestTags.notificationActionPreviewButton(1, NotificationActionSlotOption.MARK_AS_READ),
            )
        assertEquals(1, actionLayout.layoutInput.maxLines)
    }
}
