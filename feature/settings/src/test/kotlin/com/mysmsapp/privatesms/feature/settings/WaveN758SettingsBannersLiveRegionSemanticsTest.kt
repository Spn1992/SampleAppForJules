package com.mysmsapp.privatesms.feature.settings

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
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
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN758SettingsBannersLiveRegionSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun lostDefaultSmsBanner_isolatesLiveRegionFromRestoreButton() {
        var restoreClicks = 0
        composeRule.setContent {
            MySmsTheme {
                LostDefaultSmsBanner(
                    appName = "MySMSApp",
                    onRestoreClick = { restoreClicks += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(SettingsTestTags.LOST_ROLE_BANNER)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))

        val liveNode =
            composeRule
                .onNode(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .assertIsDisplayed()
                .assertHasNoClickAction()
                .fetchSemanticsNode()
        assertTrue(liveNode.hasNoClickableDescendants())

        composeRule
            .onNodeWithTag(SettingsTestTags.BANNER_RESTORE_BUTTON)
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()
        assertEquals(1, restoreClicks)
    }

    @Test
    fun settingsDefaultSmsRoleCard_whenInactive_isolatesLiveRegionFromRestoreButton() {
        var restoreClicks = 0
        composeRule.setContent {
            MySmsTheme {
                SettingsDefaultSmsRoleCard(
                    uiState =
                        SettingsUiState(
                            appName = "MySMSApp",
                            isSmsRoleHeld = false,
                            showRestrictedUnlockGuide = false,
                            installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
                        ),
                    onRestoreDefaultSmsClick = { restoreClicks += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_DEFAULT_SMS_ROLE_CARD)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))

        val liveNode =
            composeRule
                .onNode(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .assertIsDisplayed()
                .assertHasNoClickAction()
                .fetchSemanticsNode()
        assertTrue(liveNode.hasNoClickableDescendants())

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_RESTORE_ROLE_BUTTON)
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()
        assertEquals(1, restoreClicks)
    }

    @Test
    fun rootTamperWarningBanner_isolatesLiveRegionFromDismissButton() {
        var dismissClicks = 0
        composeRule.setContent {
            MySmsTheme {
                SettingsRootTamperWarningBanner(
                    indicators = listOf("su_binary_present"),
                    onDismiss = { dismissClicks += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(SettingsWaveU2TestTags.ROOT_TAMPER_BANNER)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))

        val liveNode =
            composeRule
                .onNode(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .assertIsDisplayed()
                .assertHasNoClickAction()
                .fetchSemanticsNode()
        assertTrue(liveNode.hasNoClickableDescendants())

        composeRule
            .onNodeWithTag(SettingsWaveU2TestTags.ROOT_TAMPER_DISMISS_BUTTON)
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()
        assertEquals(1, dismissClicks)
    }

    private fun SemanticsNode.hasNoClickableDescendants(): Boolean =
        children.all { child ->
            SemanticsActions.OnClick !in child.config && child.hasNoClickableDescendants()
        }
}
