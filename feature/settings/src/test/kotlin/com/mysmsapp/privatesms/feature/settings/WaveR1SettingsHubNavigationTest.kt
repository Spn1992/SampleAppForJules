package com.mysmsapp.privatesms.feature.settings

import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.DistributionFlavor
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.notifications.NotificationActionSlotOption
import com.mysmsapp.privatesms.core.notifications.NotificationActionSlotsConfig
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPrivacyMode
import com.mysmsapp.privatesms.core.notifications.NotificationShadeMuteDuration
import com.mysmsapp.privatesms.core.notifications.QuietHoursConfig
import com.mysmsapp.privatesms.core.notifications.QuietHoursDeliveryMode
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

        // All 7 category hub cards are present
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_HUB_CARD_APPEARANCE_INBOX).assertIsDisplayed()
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_HUB_CARD_MESSAGING).assertIsDisplayed()
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_HUB_CARD_NOTIFICATIONS).assertIsDisplayed()
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_HUB_CARD_PRIVACY_SECURITY).assertIsDisplayed()
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_HUB_CARD_BACKUP_STORAGE).assertIsDisplayed()
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_HUB_CARD_ADVANCED).assertIsDisplayed()
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_HUB_CARD_ABOUT_SUPPORT).assertIsDisplayed()

        // 2-tap reachability: Hub -> Privacy & Security -> App Lock / Vault / Spam & Blocked
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_PRIVACY_SECURITY)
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

    @Test
    fun settingsSearch_scrollsLongSubScreensToMatchedCard_andResetsToTopOnBackOrCategoryTap() {
        val state =
            SettingsUiState(
                isSmsRoleHeld = true,
                isNotificationsGranted = true,
                isContactsGranted = true,
                rootTamperStatus = RootTamperStatus(indicators = emptyList()),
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

        // Tapping lower Messaging & Appearance search result displays MMS card without extra scrolling
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_SEARCH_INPUT).performTextInput("mms auto download")
        composeRule.scrollToSettingsTag(SettingsTestTags.searchResultItem("mms_auto_download")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.MMS_AUTO_DOWNLOAD_CARD).assertIsDisplayed()

        // Navigating back returns to Hub scrolled to index 0 (search bar visible without scrolling)
        composeRule.navigateBackSettingsSubScreen()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SEARCH_INPUT).assertIsDisplayed()

        // Tapping lower Notifications & Privacy search result displays OTP clipboard card without extra scrolling
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SEARCH_INPUT).performTextInput("otp clipboard")
        composeRule.scrollToSettingsTag(SettingsTestTags.searchResultItem("otp_clipboard")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.OTP_CLIPBOARD_AUTO_CLEAR_CARD).assertIsDisplayed()

        // Navigating back and opening a Hub category card still scrolls to index 0
        composeRule.navigateBackSettingsSubScreen()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SEARCH_INPUT).assertIsDisplayed()
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_MESSAGING)
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_DEFAULT_SMS_ROLE_CARD).assertIsDisplayed()

        composeRule.navigateBackSettingsSubScreen()
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_NOTIFICATIONS)
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATIONS_CARD).assertIsDisplayed()
    }

    @Test
    fun settingsSearch_accountsForConditionalCardsWhenScrollingToTargetCard() {
        val stateWithConditionalCards =
            SettingsUiState(
                isSmsRoleHeld = false,
                showRestrictedUnlockGuide = true,
                isNotificationsGranted = true,
                isContactsGranted = false,
                rootTamperStatus =
                    RootTamperStatus(
                        isRiskDetected = true,
                        indicators = listOf("su_binary"),
                    ),
                isRootWarningDismissed = false,
                installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
            )

        val messagingKeys =
            settingsSubScreenItemKeys(
                subScreen = SettingsSubScreen.MESSAGING_SIM,
                uiState = stateWithConditionalCards,
            )
        assertEquals(2, messagingKeys.indexOf(SettingsItemKeys.MSG_RESTRICTED_UNLOCK))
        assertEquals(9, messagingKeys.indexOf(SettingsItemKeys.MSG_ASK_SIM_EVERY_TIME))
        assertEquals(10, messagingKeys.indexOf(SettingsItemKeys.MSG_MMS_AUTO_DOWNLOAD))

        val privacyKeys =
            settingsSubScreenItemKeys(
                subScreen = SettingsSubScreen.PRIVACY_SECURITY,
                uiState = stateWithConditionalCards,
            )
        assertEquals(2, privacyKeys.indexOf("np_otp_clipboard"))
        assertEquals(5, privacyKeys.indexOf("np_root_warning"))
        assertEquals(6, privacyKeys.indexOf("np_contacts"))

        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState = stateWithConditionalCards,
                    onBackClick = {},
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                )
            }
        }

        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_SEARCH_INPUT).performTextInput("otp clipboard")
        composeRule.scrollToSettingsTag(SettingsTestTags.searchResultItem("otp_clipboard")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.OTP_CLIPBOARD_AUTO_CLEAR_CARD).assertIsDisplayed()

        composeRule.navigateBackSettingsSubScreen()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SEARCH_INPUT).performTextInput("mms auto download")
        composeRule.scrollToSettingsTag(SettingsTestTags.searchResultItem("mms_auto_download")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.MMS_AUTO_DOWNLOAD_CARD).assertIsDisplayed()
    }

    @Test
    fun notificationsPrivacy_drillsDownToNotificationChildSubScreensWithLiveSummariesAndBackStack() {
        assertNotificationChildSubScreenParents()
        val stateHolder = mutableStateOf(initialNotificationDrillDownState())
        setInteractiveNotificationSettingsContent(stateHolder)

        // Core Notifications card no longer embeds the four extracted sections inline
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_NOTIFICATIONS)
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATIONS_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_QUIET_HOURS_SECTION).assertDoesNotExist()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_SECTION).assertDoesNotExist()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_PER_SIM_NOTIFICATION_CHANNELS_SWITCH).assertDoesNotExist()
        composeRule.onNodeWithTag(SettingsTestTags.repeatUnreadIntervalOption(0)).assertDoesNotExist()

        assertDrillDownCardSummary(SettingsTestTags.SETTINGS_DRILLDOWN_REPEAT_UNREAD_ALERTS, "Off • No repeat reminders")
        assertDrillDownCardSummary(SettingsTestTags.SETTINGS_DRILLDOWN_NOTIFICATION_ACTION_BUTTONS, "Reply · Mark as read · Delete")
        assertDrillDownCardSummary(SettingsTestTags.SETTINGS_DRILLDOWN_QUIET_HOURS, "Quiet hours: Off")
        assertDrillDownCardSummary(SettingsTestTags.SETTINGS_DRILLDOWN_PER_SIM_NOTIFICATION_CHANNELS, "Per-SIM channels: Off")

        // Repeat Unread Alerts
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_REPEAT_UNREAD_ALERTS).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsTestTags.repeatUnreadIntervalOption(5)).performClick()
        composeRule.navigateBackSettingsSubScreen()
        assertDrillDownCardSummary(SettingsTestTags.SETTINGS_DRILLDOWN_REPEAT_UNREAD_ALERTS, "Every 5 min • Up to 3×")

        // Notification Action Buttons
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_NOTIFICATION_ACTION_BUTTONS).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_SECTION).assertIsDisplayed()
        stateHolder.value =
            stateHolder.value.copy(
                notificationActionSlots =
                    NotificationActionSlotsConfig(
                        slot1 = NotificationActionSlotOption.REPLY,
                        slot2 = NotificationActionSlotOption.MARK_AS_READ,
                        slot3 = NotificationActionSlotOption.MUTE,
                        defaultMuteDuration = NotificationShadeMuteDuration.TWO_HOURS,
                    ),
            )
        composeRule.navigateBackSettingsSubScreen()
        assertDrillDownCardSummary(
            SettingsTestTags.SETTINGS_DRILLDOWN_NOTIFICATION_ACTION_BUTTONS,
            "Reply · Mark as read · Mute • Mute: 2 hours",
        )

        // Quiet Hours
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_QUIET_HOURS).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_QUIET_HOURS_SWITCH).performClick()
        stateHolder.value =
            stateHolder.value.copy(
                quietHoursConfig = stateHolder.value.quietHoursConfig.copy(deliveryMode = QuietHoursDeliveryMode.SILENT),
            )
        composeRule.navigateBackSettingsSubScreen()
        assertDrillDownCardSummary(SettingsTestTags.SETTINGS_DRILLDOWN_QUIET_HOURS, "Active 22:00 – 07:00 (Deliver silently)")

        // Per-SIM Notification Channels
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_PER_SIM_NOTIFICATION_CHANNELS).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_PER_SIM_NOTIFICATION_CHANNELS_SWITCH).performClick()
        composeRule.navigateBackSettingsSubScreen()
        assertDrillDownCardSummary(SettingsTestTags.SETTINGS_DRILLDOWN_PER_SIM_NOTIFICATION_CHANNELS, "On • 1 SIM channel")
    }

    @Test
    fun notificationsPrivacy_updatesActionButtonsDrillDownSummaryAndSenderOnlyCopyAcrossPrivacyModes() {
        val stateHolder = mutableStateOf(initialNotificationDrillDownState())
        setInteractiveNotificationSettingsContent(stateHolder)

        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_NOTIFICATIONS)
        composeRule
            .scrollToSettingsTag(SettingsTestTags.notificationPreviewPrivacyModeOption(NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("quick actions, and bubbles.", substring = true)
            .assertIsDisplayed()

        // SHOW_FULL_PREVIEWS and HIDE_OTP_CODES show configured action slots without pause prefix
        stateHolder.value = stateHolder.value.copy(notificationPreviewPrivacyMode = NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS)
        composeRule.waitForIdle()
        assertDrillDownCardSummary(SettingsTestTags.SETTINGS_DRILLDOWN_NOTIFICATION_ACTION_BUTTONS, "Reply · Mark as read · Delete")

        stateHolder.value = stateHolder.value.copy(notificationPreviewPrivacyMode = NotificationPreviewPrivacyMode.HIDE_OTP_CODES)
        composeRule.waitForIdle()
        assertDrillDownCardSummary(SettingsTestTags.SETTINGS_DRILLDOWN_NOTIFICATION_ACTION_BUTTONS, "Reply · Mark as read · Delete")

        // SHOW_SENDER_ONLY pauses shade actions in summary
        stateHolder.value = stateHolder.value.copy(notificationPreviewPrivacyMode = NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY)
        composeRule.waitForIdle()
        assertDrillDownCardSummary(
            SettingsTestTags.SETTINGS_DRILLDOWN_NOTIFICATION_ACTION_BUTTONS,
            "Paused by Sender name only • Reply · Mark as read · Delete",
        )

        // HIDE_SENDER_AND_CONTENT pauses shade actions in summary (both with configured slots and empty slots)
        stateHolder.value = stateHolder.value.copy(notificationPreviewPrivacyMode = NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT)
        composeRule.waitForIdle()
        assertDrillDownCardSummary(
            SettingsTestTags.SETTINGS_DRILLDOWN_NOTIFICATION_ACTION_BUTTONS,
            "Paused by Hide sender and content • Reply · Mark as read · Delete",
        )

        stateHolder.value =
            stateHolder.value.copy(
                notificationActionSlots =
                    NotificationActionSlotsConfig(
                        slot1 = NotificationActionSlotOption.NONE,
                        slot2 = NotificationActionSlotOption.NONE,
                        slot3 = NotificationActionSlotOption.NONE,
                    ),
            )
        composeRule.waitForIdle()
        assertDrillDownCardSummary(
            SettingsTestTags.SETTINGS_DRILLDOWN_NOTIFICATION_ACTION_BUTTONS,
            "Paused by Hide sender and content",
        )
    }

    private fun assertNotificationChildSubScreenParents() {
        assertEquals(SettingsSubScreen.NOTIFICATIONS, SettingsSubScreen.REPEAT_UNREAD_ALERTS.defaultParent())
        assertEquals(SettingsSubScreen.NOTIFICATIONS, SettingsSubScreen.NOTIFICATION_ACTION_BUTTONS.defaultParent())
        assertEquals(SettingsSubScreen.NOTIFICATIONS, SettingsSubScreen.QUIET_HOURS.defaultParent())
        assertEquals(SettingsSubScreen.NOTIFICATIONS, SettingsSubScreen.PER_SIM_NOTIFICATION_CHANNELS.defaultParent())
    }

    private fun initialNotificationDrillDownState(): SettingsUiState =
        SettingsUiState(
            isSmsRoleHeld = true,
            isNotificationsGranted = true,
            isContactsGranted = true,
            installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
            repeatUnreadIntervalMinutes = 0,
            repeatUnreadMaxCount = 3,
            notificationActionSlots = NotificationActionSlotsConfig.DEFAULT,
            quietHoursConfig = QuietHoursConfig(enabled = false),
            perSimNotificationChannelsEnabled = false,
            simNotificationChannels =
                listOf(
                    NotificationChannelStatus(
                        channelId = "messages_sim_slot_1",
                        title = "SIM 1 · Jio",
                        statusLabel = "Alerting",
                        isMuted = false,
                    ),
                ),
        )

    private fun setInteractiveNotificationSettingsContent(stateHolder: androidx.compose.runtime.MutableState<SettingsUiState>) {
        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState = stateHolder.value,
                    onBackClick = {},
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onSelectRepeatUnreadIntervalMinutes = { stateHolder.value = stateHolder.value.copy(repeatUnreadIntervalMinutes = it) },
                    onSelectRepeatUnreadMaxCount = { stateHolder.value = stateHolder.value.copy(repeatUnreadMaxCount = it) },
                    onTogglePerSimNotificationChannels = {
                        stateHolder.value = stateHolder.value.copy(perSimNotificationChannelsEnabled = it)
                    },
                    onUpdateQuietHours = { stateHolder.value = stateHolder.value.copy(quietHoursConfig = it) },
                )
            }
        }
    }

    private fun assertDrillDownCardSummary(
        tag: String,
        expectedSummary: String,
    ) {
        composeRule.scrollToSettingsTag(tag).assertIsDisplayed()
        composeRule.onNodeWithText(expectedSummary).assertIsDisplayed()
    }
}
