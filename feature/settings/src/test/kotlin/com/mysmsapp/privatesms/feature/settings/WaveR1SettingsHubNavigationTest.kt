package com.mysmsapp.privatesms.feature.settings

import android.os.Build
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.DistributionFlavor
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveR1SettingsHubNavigationTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun settingsHub_hidesHealthyBanners_andExposes5CategoryCardsAnd2TapReachability() {
        var appLockClicks = 0
        var vaultClicks = 0
        var backupClicks = 0
        var spamClicks = 0

        val healthyState =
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
                    uiState = healthyState,
                    onBackClick = {},
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onOpenAppLockClick = { appLockClicks++ },
                    onOpenVaultAndRecycleBinClick = { vaultClicks++ },
                    onOpenBackupClick = { backupClicks++ },
                    onOpenSpamAndBlockedClick = { spamClicks++ },
                )
            }
        }

        // Healthy state hides all conditional urgent banners on the Hub
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_DEFAULT_SMS_ROLE_CARD).assertDoesNotExist()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CONTACTS_CARD).assertDoesNotExist()

        // All 5 category hub cards are present
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_HUB_CARD_MESSAGING).assertIsDisplayed()
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_HUB_CARD_NOTIFICATIONS_PRIVACY).assertIsDisplayed()
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_HUB_CARD_BACKUP_STORAGE).assertIsDisplayed()
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_HUB_CARD_ADVANCED).assertIsDisplayed()
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_HUB_CARD_ABOUT_SUPPORT).assertIsDisplayed()

        // 2-tap reachability: Hub -> Notifications & Privacy -> App Lock / Vault / Spam & Blocked
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_NOTIFICATIONS_PRIVACY)
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_OPEN_APP_LOCK_BUTTON).performClick()
        composeRule.scrollToSettingsTag("settings_open_vault_recycle_bin_button").performClick()
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_OPEN_SPAM_AND_BLOCKED_BUTTON).performClick()
        assertEquals(1, appLockClicks)
        assertEquals(1, vaultClicks)
        assertEquals(1, spamClicks)

        // 2-tap reachability: Hub -> Backup & Storage -> Backup & Restore
        composeRule.navigateBackSettingsSubScreen()
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_BACKUP_STORAGE)
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_OPEN_BACKUP_BUTTON).performClick()
        assertEquals(1, backupClicks)
    }

    @Test
    fun settingsHub_dedicatedSubScreensAndUnifiedDiagnosticsWithoutDuplicates() {
        val state =
            SettingsUiState(
                isSmsRoleHeld = true,
                isNotificationsGranted = true,
                isContactsGranted = true,
                installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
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
                )
            }
        }

        // Messaging & Appearance -> SMS Signatures & Quick Replies dedicated sub-screens
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_MESSAGING)
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.SMS_SIGNATURE_CARD).assertDoesNotExist()
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_CARD).assertDoesNotExist()

        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_SMS_SIGNATURES).performClick()
        composeRule.waitForIdle()
        composeRule.scrollToSettingsTag(SettingsWaveAj1TestTags.SMS_SIGNATURE_CARD).assertIsDisplayed()
        composeRule.navigateBackSettingsSubScreen()

        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_QUICK_REPLIES).performClick()
        composeRule.waitForIdle()
        composeRule.scrollToSettingsTag(SettingsWaveD9TestTags.QUICK_REPLIES_CARD).assertIsDisplayed()
        composeRule.navigateBackSettingsSubScreen()
        composeRule.navigateBackSettingsSubScreen()

        // About & Support -> Unified Diagnostics has Copy, Export, and exactly ONE Share Diagnostics button
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_ABOUT_SUPPORT)
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_COPY_DIAGNOSTICS_BUTTON).assertIsDisplayed()
        composeRule.scrollToSettingsTag(SettingsWaveU2TestTags.EXPORT_DIAGNOSTICS_FILE_BUTTON).assertIsDisplayed()
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_HELP_SHARE_DIAGNOSTICS_BUTTON).assertIsDisplayed()
        composeRule
            .onAllNodesWithTag(SettingsTestTags.SETTINGS_HELP_SHARE_DIAGNOSTICS_BUTTON)
            .assertCountEquals(1)
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_HELP_CARD).assertIsDisplayed()
    }

    @Test
    fun settingsHub_globalSearchNavigatesDirectlyToSubScreenOrExternalRoute() {
        var backupClicks = 0
        val state =
            SettingsUiState(
                isSmsRoleHeld = true,
                isNotificationsGranted = true,
                isContactsGranted = true,
                installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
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
                    onOpenBackupClick = { backupClicks++ },
                )
            }
        }

        // Direct route callback from search
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_SEARCH_INPUT).performTextInput("backup")
        composeRule.scrollToSettingsTag(SettingsTestTags.searchResultItem("backup")).performClick()
        composeRule.waitForIdle()
        assertEquals(1, backupClicks)

        // Sub-screen navigation from search
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_SEARCH_INPUT).performTextInput("signature")
        composeRule.scrollToSettingsTag(SettingsTestTags.searchResultItem("sms_signature")).performClick()
        composeRule.waitForIdle()
        composeRule.scrollToSettingsTag(SettingsWaveAj1TestTags.SMS_SIGNATURE_CARD).assertIsDisplayed()
    }
}
