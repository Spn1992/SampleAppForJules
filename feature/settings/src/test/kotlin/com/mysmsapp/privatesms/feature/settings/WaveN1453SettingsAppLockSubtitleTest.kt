package com.mysmsapp.privatesms.feature.settings

import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.DistributionFlavor
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveN1453SettingsAppLockSubtitleTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun privacySecuritySettings_displaysUpdatedAppLockSubtitleWithoutHardcodingImmediateLeaveLock() {
        val state =
            SettingsUiState(
                isSmsRoleHeld = true,
                isNotificationsGranted = true,
                isContactsGranted = true,
                rootTamperStatus = RootTamperStatus(indicators = emptyList()),
                installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
                distributionFlavor = DistributionFlavor.OFFLINE,
                appVersionLabel = "2.0.0 (20)",
            )

        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState = state,
                    onBackClick = {},
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onOpenAppLockClick = {},
                )
            }
        }

        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_PRIVACY_SECURITY)
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_OPEN_APP_LOCK_BUTTON).assertIsDisplayed()
        composeRule
            .onNodeWithText(
                "Require biometric or Vault PIN verification on launch with configurable inactivity and background auto-lock timing.",
            ).assertIsDisplayed()
        composeRule
            .onNodeWithText("automatically lock when leaving the app", substring = true)
            .assertDoesNotExist()
    }
}
