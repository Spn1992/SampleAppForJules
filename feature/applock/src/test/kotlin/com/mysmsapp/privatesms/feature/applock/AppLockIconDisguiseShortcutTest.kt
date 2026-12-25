package com.mysmsapp.privatesms.feature.applock

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.LauncherIconPreset
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class AppLockIconDisguiseShortcutTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun appLockScreen_showsAccessibleIconDisguiseShortcutRowAndInvokesCallback() {
        var clicks = 0

        composeRule.setContent {
            MySmsTheme {
                AppLockScreen(
                    isAppLockEnabled = false,
                    isPinConfigured = true,
                    feedbackMessage = null,
                    onBackClick = {},
                    onToggleAppLock = {},
                    onSetupPinClick = {},
                    selectedLauncherIconPreset = LauncherIconPreset.CALCULATOR,
                    onOpenAppIconDisguiseClick = { clicks++ },
                )
            }
        }

        val shortcut = composeRule.onNodeWithTag(AppLockTestTags.ICON_DISGUISE_SHORTCUT_ROW)
        shortcut
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertContentDescriptionEquals(
                "App Icon Disguise, currently Calculator. Open App Icon Disguise to change.",
            )
        composeRule
            .onNodeWithText("Current icon: Calculator · Open App Icon Disguise to change", useUnmergedTree = true)
            .assertIsDisplayed()

        shortcut.performClick()

        assertEquals(1, clicks)
    }

    @Test
    fun appLockScreen_defaultPresetUsesInjectedAppName() {
        composeRule.setContent {
            MySmsTheme {
                AppLockScreen(
                    isAppLockEnabled = false,
                    isPinConfigured = true,
                    feedbackMessage = null,
                    onBackClick = {},
                    onToggleAppLock = {},
                    onSetupPinClick = {},
                    selectedLauncherIconPreset = LauncherIconPreset.DEFAULT,
                    onOpenAppIconDisguiseClick = {},
                    appName = "AcmeSMS",
                )
            }
        }

        val shortcut = composeRule.onNodeWithTag(AppLockTestTags.ICON_DISGUISE_SHORTCUT_ROW)
        shortcut
            .performScrollTo()
            .assertIsDisplayed()
            .assertContentDescriptionEquals(
                "App Icon Disguise, currently Default (AcmeSMS). Open App Icon Disguise to change.",
            )
        composeRule
            .onNodeWithText("Current icon: Default (AcmeSMS) · Open App Icon Disguise to change", useUnmergedTree = true)
            .assertIsDisplayed()
    }
}
