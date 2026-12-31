package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.DistributionFlavor
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.notifications.QuietHoursConfig
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeSettings
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class SettingsSubScreenHeaderAndRestorationTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun notificationSubScreens_doNotDuplicateTopBarTitlesAndKeepSubtitles() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState =
                        SettingsUiState(
                            isSmsRoleHeld = true,
                            isNotificationsGranted = true,
                            isContactsGranted = true,
                            rootTamperStatus = RootTamperStatus(indicators = emptyList()),
                            installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
                            distributionFlavor = DistributionFlavor.OFFLINE,
                            appVersionLabel = "2.0.0 (20)",
                        ),
                    onBackClick = null,
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_NOTIFICATIONS)

        // Repeat unread alerts
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_REPEAT_UNREAD_ALERTS).performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText(context.getString(R.string.settings_repeat_unread_title)).assertCountEquals(1)
        composeRule.onNodeWithText(context.getString(R.string.settings_repeat_unread_subtitle)).assertIsDisplayed()
        composeRule.navigateBackSettingsSubScreen()

        // Notification action buttons
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_NOTIFICATION_ACTION_BUTTONS).performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText(context.getString(R.string.settings_notification_actions_title)).assertCountEquals(1)
        composeRule.onNodeWithText(context.getString(R.string.settings_notification_actions_subtitle)).assertIsDisplayed()
        composeRule.navigateBackSettingsSubScreen()

        // Quiet hours
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_QUIET_HOURS).performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText(context.getString(R.string.settings_quiet_hours_title)).assertCountEquals(1)
        composeRule.onNodeWithText(context.getString(R.string.settings_quiet_hours_subtitle)).assertIsDisplayed()
        composeRule.navigateBackSettingsSubScreen()

        // Per-SIM notification channels
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_PER_SIM_NOTIFICATION_CHANNELS).performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText(context.getString(R.string.settings_notifications_per_sim_title)).assertCountEquals(1)
        composeRule.onNodeWithText(context.getString(R.string.settings_notifications_per_sim_enable_title)).assertIsDisplayed()
    }

    @Test
    fun settingsQuietHoursSection_preservesInlineTimeEditorAcrossRecreation() {
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            MySmsTheme {
                SettingsQuietHoursSection(
                    config = QuietHoursConfig(enabled = true),
                    onUpdateConfig = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_QUIET_HOURS_START_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_QUIET_HOURS_TIME_EDITOR).assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_QUIET_HOURS_TIME_EDITOR).assertIsDisplayed()
    }

    @Test
    fun settingsAwayModeCard_preservesDraftsErrorAndExpandedStateAcrossRecreation() {
        val restorationTester = StateRestorationTester(composeRule)
        var lastUnsaved = false

        restorationTester.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsAwayModeCard(
                        settings = AwayModeSettings(isEnabled = false, carrierCostAcknowledged = true),
                        activeSims = emptyList(),
                        onToggleEnabled = {},
                        onConfirmCarrierCostAndEnable = {},
                        onSelectPreset = {},
                        onSavePresetMessage = { _, _ -> },
                        onSetExpiryDurationMinutes = {},
                        onSelectAudienceScope = {},
                        onAddDoNotReplyExclusion = {},
                        onRemoveDoNotReplyExclusion = {},
                        onSelectCooldownMinutes = {},
                        onTogglePauseWhileRoaming = {},
                        onToggleSimEnabled = { _, _ -> },
                        onUnsavedChangesChanged = { lastUnsaved = it },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AwayModeTestTags.CONFIG_DISCLOSURE_TOGGLE).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AwayModeTestTags.MESSAGE_INPUT).performScrollTo().performTextClearance()
        composeRule.onNodeWithTag(AwayModeTestTags.MESSAGE_INPUT).performScrollTo().performTextInput("Driving back soon")
        composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_INPUT).performScrollTo().performTextInput("invalid")
        composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_ADD_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_ERROR, useUnmergedTree = true).performScrollTo().assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AwayModeTestTags.MESSAGE_INPUT).performScrollTo().assertTextContains("Driving back soon")
        composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_INPUT).performScrollTo().assertTextContains("invalid")
        composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_ERROR, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        assertTrue(lastUnsaved)
    }
}
