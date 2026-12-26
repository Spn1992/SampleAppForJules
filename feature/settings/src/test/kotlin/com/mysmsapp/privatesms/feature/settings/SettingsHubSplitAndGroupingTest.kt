package com.mysmsapp.privatesms.feature.settings

import android.os.Build
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class SettingsHubSplitAndGroupingTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun registryGrouping_neverExceedsFourCardsPerGroupOrEightUngroupedCards() {
        val groupedEntries = SettingsItemRegistry.entries.filter { it.sectionGroup != null }
        val countsByGroup = groupedEntries.groupingBy { it.sectionGroup!! }.eachCount()
        countsByGroup.forEach { (group, count) ->
            assertTrue("Group $group stacks $count cards (max 4)", count <= 4)
        }

        val ungroupedBySubScreen =
            SettingsItemRegistry.entries
                .filter { it.sectionGroup == null }
                .groupBy { it.hostSubScreen }
        ungroupedBySubScreen.forEach { (subScreen, entries) ->
            assertTrue("SubScreen $subScreen has ${entries.size} ungrouped cards (max 8)", entries.size <= 8)
        }
    }

    @Test
    fun smartSorting_livesUnderAppearanceInbox_andReturnsToAppearanceInboxOnBack() {
        assertEquals(SettingsSubScreen.APPEARANCE_INBOX, SettingsSubScreen.SMART_SORTING_RULES.defaultParent())

        val state = healthyState()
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
                    onOpenBackupClick = {},
                )
            }
        }

        // Backup & Storage no longer lists Smart Sorting
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_BACKUP_STORAGE)
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_DRILLDOWN_SMART_SORTING).assertDoesNotExist()
        composeRule.navigateBackSettingsSubScreen()

        // Appearance & Inbox lists Smart Sorting & Rules under Inbox & Organization and returns there on back
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_APPEARANCE_INBOX)
        composeRule
            .scrollToSettingsTag(SettingsTestTags.sectionGroupHeader(SettingsSectionGroup.APPEARANCE.headerKey))
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .scrollToSettingsTag(SettingsTestTags.sectionGroupHeader(SettingsSectionGroup.INBOX_ORGANIZATION.headerKey))
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_SMART_SORTING).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Smart Sorting & Rules").assertIsDisplayed()

        composeRule.navigateBackSettingsSubScreen()
        composeRule.onNodeWithText("Appearance & Inbox").assertIsDisplayed()
    }

    @Test
    fun privacySecurity_rendersVaultSpamLockDisguiseAtTopAsUniformDrillDownCards_withSemanticHeaders() {
        val state = healthyState()
        setSettingsScreenWithDirectActions(state)

        val allCallbacks =
            SettingsCallbackAvailability(
                hasVaultAndBin = true,
                hasSpamAndBlocked = true,
                hasAppLock = true,
                hasAppIconDisguise = true,
            )
        assertEquals(
            listOf(
                SettingsSectionGroup.VAULT_SPAM_ACCESS.headerKey,
                SettingsItemKeys.NP_VAULT_BIN,
                SettingsItemKeys.NP_SPAM_AND_BLOCKED,
                SettingsItemKeys.NP_APP_LOCK,
                SettingsItemKeys.NP_APP_ICON_DISGUISE,
                SettingsSectionGroup.DEVICE_HARDENING.headerKey,
                SettingsItemKeys.NP_FLAG_SECURE,
                SettingsItemKeys.NP_OTP_CLIPBOARD,
                SettingsItemKeys.NP_INCOGNITO_KEYBOARD,
            ),
            settingsSubScreenItemKeys(
                subScreen = SettingsSubScreen.PRIVACY_SECURITY,
                uiState = state,
                callbacks = allCallbacks,
            ),
        )

        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_PRIVACY_SECURITY)
        composeRule
            .onNodeWithTag(SettingsTestTags.sectionGroupHeader(SettingsSectionGroup.VAULT_SPAM_ACCESS.headerKey))
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        val isButton = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        listOf(
            "settings_open_vault_recycle_bin_button",
            SettingsTestTags.SETTINGS_OPEN_SPAM_AND_BLOCKED_BUTTON,
            SettingsTestTags.SETTINGS_OPEN_APP_LOCK_BUTTON,
            SettingsTestTags.SETTINGS_OPEN_APP_ICON_DISGUISE_BUTTON,
        ).forEach { tag ->
            composeRule
                .scrollToSettingsTag(tag)
                .assertIsDisplayed()
                .assert(isButton)
        }
    }

    private fun setSettingsScreenWithDirectActions(state: SettingsUiState) {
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
                    onOpenVaultAndRecycleBinClick = {},
                    onOpenSpamAndBlockedClick = {},
                    onOpenAppLockClick = {},
                    onOpenAppIconDisguiseClick = {},
                )
            }
        }
    }

    @Test
    fun settingsSearch_showsUpdatedCategoryLabels_andScrollsPastSectionHeadersToTarget() {
        val state = healthyState()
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
                    onOpenVaultAndRecycleBinClick = {},
                    onOpenSpamAndBlockedClick = {},
                    onOpenAppLockClick = {},
                    onOpenAppIconDisguiseClick = {},
                )
            }
        }

        // Incognito keyboard appears under Privacy & Security and jumps straight to its card past section headers
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SEARCH_INPUT).performTextInput("incognito keyboard")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Privacy & Security").assertIsDisplayed()
        composeRule.scrollToSettingsTag(SettingsTestTags.searchResultItem("incognito_keyboard")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsWaveU2TestTags.INCOGNITO_KEYBOARD_CARD).assertIsDisplayed()

        // Smart Sorting appears under Appearance & Inbox
        composeRule.navigateBackSettingsSubScreen()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SEARCH_INPUT).performTextInput("smart sorting")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Appearance & Inbox").assertIsDisplayed()
    }

    private fun healthyState(): SettingsUiState =
        SettingsUiState(
            isSmsRoleHeld = true,
            isNotificationsGranted = true,
            isContactsGranted = true,
            rootTamperStatus = RootTamperStatus(indicators = emptyList()),
            installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
        )
}
