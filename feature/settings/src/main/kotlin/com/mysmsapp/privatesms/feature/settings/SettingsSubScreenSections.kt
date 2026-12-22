@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.notifications.QuietHoursConfig

internal fun settingsSubScreenItemKeys(
    subScreen: SettingsSubScreen,
    uiState: SettingsUiState,
): List<String> =
    when (subScreen) {
        SettingsSubScreen.MESSAGING_APPEARANCE ->
            buildList {
                add("msg_default_sms")
                if (!uiState.isSmsRoleHeld && uiState.showRestrictedUnlockGuide) {
                    add("msg_restricted_unlock")
                }
                add("msg_appearance")
                add("msg_swipe_gestures")
                add("msg_default_tab")
                add("msg_inbox_experience")
                add("msg_delivery_reports")
                add("msg_simple_characters")
                add("msg_long_sms_to_mms")
                add("msg_sms_send_delay")
                add("msg_mms_auto_download")
                add("msg_drilldown_sms_signatures")
                add("msg_drilldown_quick_replies")
                add("msg_drilldown_auto_reply")
            }

        SettingsSubScreen.NOTIFICATIONS_PRIVACY ->
            buildList {
                add("np_notifications")
                add("np_battery_exemption")
                if (!uiState.isContactsGranted) {
                    add("np_contacts")
                }
                if (uiState.rootTamperStatus.isRiskDetected && !uiState.isRootWarningDismissed) {
                    add("np_root_warning")
                }
                add("np_flag_secure")
                add("np_otp_clipboard")
            }

        SettingsSubScreen.ADVANCED_MAINTENANCE ->
            listOf(
                "advanced_db_encryption",
                "advanced_data_management",
            )

        SettingsSubScreen.ABOUT_SUPPORT ->
            listOf(
                "about_legal",
                "about_diagnostics",
                "about_help_support",
            )

        SettingsSubScreen.HUB,
        SettingsSubScreen.BACKUP_STORAGE,
        SettingsSubScreen.SMS_SIGNATURES,
        SettingsSubScreen.QUICK_REPLIES,
        SettingsSubScreen.AUTO_REPLY,
        SettingsSubScreen.AUTO_DELETE_CLEANUP,
        SettingsSubScreen.SMART_SORTING_RULES,
        -> emptyList()
    }

@Suppress("LongParameterList")
internal fun LazyListScope.messagingAppearanceSubScreenItems(
    uiState: SettingsUiState,
    summaries: SettingsHubSummaryTexts,
    showDynamicColorToggle: Boolean,
    onRestoreDefaultSmsClick: () -> Unit,
    onToggleOemGuide: () -> Unit,
    onSelectOemSkin: (OemSkin) -> Unit,
    onOpenAppInfoClick: () -> Unit,
    onRetryRolePromptClick: () -> Unit,
    onSelectThemePreference: (ThemePreference) -> Unit,
    onSelectChatFontSize: (ChatFontSizeOption) -> Unit,
    onToggleDynamicColor: (Boolean) -> Unit,
    onSelectLeftSwipeOption: (SwipeActionUiOption) -> Unit,
    onSelectRightSwipeOption: (SwipeActionUiOption) -> Unit,
    onSelectDefaultInboxTab: (InboxFilterTab) -> Unit,
    onSelectInboxPreviewLineDensity: (InboxPreviewLineDensityOption) -> Unit,
    onToggleShowIphoneReactionsAsEmoji: (Boolean) -> Unit,
    onToggleUnansweredNudges: (Boolean) -> Unit,
    onToggleSmsDeliveryReports: (Boolean) -> Unit,
    onToggleSimpleCharacters: (Boolean) -> Unit,
    onSelectLongSmsToMmsMode: (LongSmsToMmsModeOption) -> Unit,
    onSelectLongSmsToMmsCustomThreshold: (Int) -> Unit,
    onSelectSmsSendDelay: (SmsSendDelayOption) -> Unit,
    onToggleAskSimEveryTime: (Boolean) -> Unit = {},
    onToggleAutoDownloadMms: (Boolean) -> Unit,
    onToggleAutoDownloadMmsWhenRoaming: (Boolean) -> Unit,
    onToggleGroupMmsDefault: (Boolean) -> Unit,
    onOpenSmsSignatures: () -> Unit,
    onOpenQuickReplies: () -> Unit,
    onOpenAutoReply: () -> Unit,
) {
    item(key = "msg_default_sms") {
        SettingsDefaultSmsRoleCard(
            uiState = uiState,
            onRestoreDefaultSmsClick = onRestoreDefaultSmsClick,
        )
    }
    if (!uiState.isSmsRoleHeld && uiState.showRestrictedUnlockGuide) {
        item(key = "msg_restricted_unlock") {
            SettingsRestrictedUnlockChecklistCard(
                uiState = uiState,
                onToggleOemGuide = onToggleOemGuide,
                onSelectOemSkin = onSelectOemSkin,
                onOpenAppInfoClick = onOpenAppInfoClick,
                onRetryRolePromptClick = onRetryRolePromptClick,
            )
        }
    }
    item(key = "msg_appearance") {
        SettingsAppearanceCard(
            selectedPreference = uiState.themePreference,
            selectedChatFontSize = uiState.chatFontSize,
            dynamicColor = uiState.dynamicColor,
            showDynamicColorToggle = showDynamicColorToggle,
            onSelectThemePreference = onSelectThemePreference,
            onSelectChatFontSize = onSelectChatFontSize,
            onToggleDynamicColor = onToggleDynamicColor,
        )
    }
    item(key = "msg_swipe_gestures") {
        SettingsSwipeGesturesCard(
            leftSwipeOption = uiState.leftSwipeOption,
            rightSwipeOption = uiState.rightSwipeOption,
            onSelectLeftSwipeOption = onSelectLeftSwipeOption,
            onSelectRightSwipeOption = onSelectRightSwipeOption,
        )
    }
    messagingDeliveryAndShortcutsItems(
        uiState = uiState,
        summaries = summaries,
        onSelectDefaultInboxTab = onSelectDefaultInboxTab,
        onSelectInboxPreviewLineDensity = onSelectInboxPreviewLineDensity,
        onToggleShowIphoneReactionsAsEmoji = onToggleShowIphoneReactionsAsEmoji,
        onToggleUnansweredNudges = onToggleUnansweredNudges,
        onToggleSmsDeliveryReports = onToggleSmsDeliveryReports,
        onToggleSimpleCharacters = onToggleSimpleCharacters,
        onSelectLongSmsToMmsMode = onSelectLongSmsToMmsMode,
        onSelectLongSmsToMmsCustomThreshold = onSelectLongSmsToMmsCustomThreshold,
        onSelectSmsSendDelay = onSelectSmsSendDelay,
        onToggleAskSimEveryTime = onToggleAskSimEveryTime,
        onToggleAutoDownloadMms = onToggleAutoDownloadMms,
        onToggleAutoDownloadMmsWhenRoaming = onToggleAutoDownloadMmsWhenRoaming,
        onToggleGroupMmsDefault = onToggleGroupMmsDefault,
        onOpenSmsSignatures = onOpenSmsSignatures,
        onOpenQuickReplies = onOpenQuickReplies,
        onOpenAutoReply = onOpenAutoReply,
    )
}

@Suppress("LongParameterList", "LongMethod")
private fun LazyListScope.messagingDeliveryAndShortcutsItems(
    uiState: SettingsUiState,
    summaries: SettingsHubSummaryTexts,
    onSelectDefaultInboxTab: (InboxFilterTab) -> Unit,
    onSelectInboxPreviewLineDensity: (InboxPreviewLineDensityOption) -> Unit,
    onToggleShowIphoneReactionsAsEmoji: (Boolean) -> Unit,
    onToggleUnansweredNudges: (Boolean) -> Unit,
    onToggleSmsDeliveryReports: (Boolean) -> Unit,
    onToggleSimpleCharacters: (Boolean) -> Unit,
    onSelectLongSmsToMmsMode: (LongSmsToMmsModeOption) -> Unit,
    onSelectLongSmsToMmsCustomThreshold: (Int) -> Unit,
    onSelectSmsSendDelay: (SmsSendDelayOption) -> Unit,
    onToggleAskSimEveryTime: (Boolean) -> Unit = {},
    onToggleAutoDownloadMms: (Boolean) -> Unit,
    onToggleAutoDownloadMmsWhenRoaming: (Boolean) -> Unit,
    onToggleGroupMmsDefault: (Boolean) -> Unit,
    onOpenSmsSignatures: () -> Unit,
    onOpenQuickReplies: () -> Unit,
    onOpenAutoReply: () -> Unit,
) {
    item(key = "msg_default_tab") {
        SettingsDefaultInboxTabCard(
            selectedTab = uiState.defaultInboxTab,
            onSelectDefaultTab = onSelectDefaultInboxTab,
        )
    }
    item(key = "msg_inbox_experience") {
        SettingsInboxExperienceCard(
            selectedPreviewDensity = uiState.inboxPreviewLineDensity,
            showIphoneReactionsAsEmoji = uiState.showIphoneReactionsAsEmoji,
            unansweredNudgesEnabled = uiState.unansweredNudgesEnabled,
            onSelectPreviewDensity = onSelectInboxPreviewLineDensity,
            onToggleShowIphoneReactionsAsEmoji = onToggleShowIphoneReactionsAsEmoji,
            onToggleUnansweredNudges = onToggleUnansweredNudges,
        )
    }
    item(key = "msg_delivery_reports") {
        SettingsSmsDeliveryReportsCard(
            enabled = uiState.smsDeliveryReportsEnabled,
            onToggleEnabled = onToggleSmsDeliveryReports,
        )
    }
    item(key = "msg_simple_characters") {
        SettingsSimpleCharactersCard(
            enabled = uiState.simpleCharactersEnabled,
            onToggleEnabled = onToggleSimpleCharacters,
        )
    }
    item(key = "msg_long_sms_to_mms") {
        SettingsLongSmsToMmsCard(
            selectedMode = uiState.longSmsToMmsMode,
            customThreshold = uiState.longSmsToMmsCustomThreshold,
            onSelectMode = onSelectLongSmsToMmsMode,
            onSelectCustomThreshold = onSelectLongSmsToMmsCustomThreshold,
        )
    }
    item(key = "msg_sms_send_delay") {
        SettingsSmsSendDelayCard(
            selectedDelay = uiState.smsSendDelay,
            onSelectDelay = onSelectSmsSendDelay,
        )
    }
    item(key = "msg_ask_sim_every_time") {
        SettingsAskSimEveryTimeCard(
            enabled = uiState.askSimEveryTimeEnabled,
            onToggleEnabled = onToggleAskSimEveryTime,
        )
    }
    item(key = "msg_mms_auto_download") {
        SettingsMmsAutoDownloadCard(
            autoDownloadMms = uiState.autoDownloadMmsEnabled,
            autoDownloadMmsWhenRoaming = uiState.autoDownloadMmsWhenRoamingEnabled,
            onToggleAutoDownloadMms = onToggleAutoDownloadMms,
            onToggleAutoDownloadMmsWhenRoaming = onToggleAutoDownloadMmsWhenRoaming,
            groupMmsDefaultEnabled = uiState.groupMmsDefaultEnabled,
            onToggleGroupMmsDefault = onToggleGroupMmsDefault,
        )
    }
    messagingDrilldownShortcutItems(
        summaries = summaries,
        onOpenSmsSignatures = onOpenSmsSignatures,
        onOpenQuickReplies = onOpenQuickReplies,
        onOpenAutoReply = onOpenAutoReply,
    )
}

private fun LazyListScope.messagingDrilldownShortcutItems(
    summaries: SettingsHubSummaryTexts,
    onOpenSmsSignatures: () -> Unit,
    onOpenQuickReplies: () -> Unit,
    onOpenAutoReply: () -> Unit,
) {
    item(key = "msg_drilldown_sms_signatures") {
        SettingsSubScreenDrillDownCard(
            title = stringResource(R.string.settings_sms_signature_title),
            summary = summaries.smsSignatures,
            testTag = SettingsTestTags.SETTINGS_DRILLDOWN_SMS_SIGNATURES,
            onClick = onOpenSmsSignatures,
        )
    }
    item(key = "msg_drilldown_quick_replies") {
        SettingsSubScreenDrillDownCard(
            title = stringResource(R.string.settings_quick_replies_title),
            summary = summaries.quickReplies,
            testTag = SettingsTestTags.SETTINGS_DRILLDOWN_QUICK_REPLIES,
            onClick = onOpenQuickReplies,
        )
    }
    item(key = "msg_drilldown_auto_reply") {
        SettingsSubScreenDrillDownCard(
            title = stringResource(R.string.settings_auto_reply_title),
            summary = summaries.autoReply,
            testTag = SettingsTestTags.SETTINGS_DRILLDOWN_AUTO_REPLY,
            onClick = onOpenAutoReply,
        )
    }
}

@Suppress("LongParameterList")
internal fun LazyListScope.notificationsPrivacySubScreenItems(
    uiState: SettingsUiState,
    onOpenAppNotificationSettings: () -> Unit,
    onOpenChannelSettings: (String) -> Unit,
    onToggleHideNotificationPreviews: (Boolean) -> Unit,
    onSelectRepeatUnreadIntervalMinutes: (Int) -> Unit = {},
    onSelectRepeatUnreadMaxCount: (Int) -> Unit = {},
    onTogglePerSimNotificationChannels: (Boolean) -> Unit = {},
    onUpdateQuietHours: (QuietHoursConfig) -> Unit = {},
    onSelectOemSkin: (OemSkin) -> Unit,
    onOpenBatteryOptimizationSettingsClick: () -> Unit,
    onRequestContactsPermissionClick: () -> Unit,
    onOpenContactsAppInfoClick: () -> Unit,
    onDismissRootWarning: () -> Unit,
    onToggleWholeAppFlagSecure: (Boolean) -> Unit,
    onSelectOtpClipboardAutoClearSeconds: (Int) -> Unit,
    onOpenAppLockClick: (() -> Unit)?,
    onOpenVaultAndRecycleBinClick: (() -> Unit)?,
    onOpenSpamAndBlockedClick: (() -> Unit)?,
) {
    item(key = "np_notifications") {
        SettingsNotificationsCard(
            isNotificationsGranted = uiState.isNotificationsGranted,
            channels = uiState.notificationChannels,
            onOpenAppNotificationSettings = onOpenAppNotificationSettings,
            onOpenChannelSettings = onOpenChannelSettings,
            hideNotificationPreviews = uiState.hideNotificationPreviews,
            onToggleHideNotificationPreviews = onToggleHideNotificationPreviews,
            repeatUnreadIntervalMinutes = uiState.repeatUnreadIntervalMinutes,
            repeatUnreadMaxCount = uiState.repeatUnreadMaxCount,
            onSelectRepeatUnreadIntervalMinutes = onSelectRepeatUnreadIntervalMinutes,
            onSelectRepeatUnreadMaxCount = onSelectRepeatUnreadMaxCount,
            perSimNotificationChannelsEnabled = uiState.perSimNotificationChannelsEnabled,
            simNotificationChannels = uiState.simNotificationChannels,
            onTogglePerSimNotificationChannels = onTogglePerSimNotificationChannels,
            quietHoursConfig = uiState.quietHoursConfig,
            onUpdateQuietHours = onUpdateQuietHours,
        )
    }
    item(key = "np_battery_exemption") {
        SettingsBatteryExemptionCard(
            status = uiState.batteryOptimizationStatus,
            selectedOemSkin = uiState.selectedOemSkin,
            onSelectOemSkin = onSelectOemSkin,
            onOpenBatteryOptimizationSettingsClick = onOpenBatteryOptimizationSettingsClick,
        )
    }
    if (!uiState.isContactsGranted) {
        item(key = "np_contacts") {
            SettingsContactsCard(
                hasRequestedContactsPermission = uiState.hasRequestedContactsPermission,
                onRequestContactsPermissionClick = onRequestContactsPermissionClick,
                onOpenContactsAppInfoClick = onOpenContactsAppInfoClick,
            )
        }
    }
    if (uiState.rootTamperStatus.isRiskDetected && !uiState.isRootWarningDismissed) {
        item(key = "np_root_warning") {
            SettingsRootTamperWarningBanner(
                indicators = uiState.rootTamperStatus.indicators,
                onDismiss = onDismissRootWarning,
            )
        }
    }
    notificationsPrivacySecurityItems(
        uiState = uiState,
        onToggleWholeAppFlagSecure = onToggleWholeAppFlagSecure,
        onSelectOtpClipboardAutoClearSeconds = onSelectOtpClipboardAutoClearSeconds,
        onOpenAppLockClick = onOpenAppLockClick,
        onOpenVaultAndRecycleBinClick = onOpenVaultAndRecycleBinClick,
        onOpenSpamAndBlockedClick = onOpenSpamAndBlockedClick,
    )
}

@Suppress("LongParameterList")
private fun LazyListScope.notificationsPrivacySecurityItems(
    uiState: SettingsUiState,
    onToggleWholeAppFlagSecure: (Boolean) -> Unit,
    onSelectOtpClipboardAutoClearSeconds: (Int) -> Unit,
    onOpenAppLockClick: (() -> Unit)?,
    onOpenVaultAndRecycleBinClick: (() -> Unit)?,
    onOpenSpamAndBlockedClick: (() -> Unit)?,
) {
    item(key = "np_flag_secure") {
        SettingsWholeAppFlagSecureCard(
            enabled = uiState.wholeAppFlagSecureEnabled,
            onToggle = onToggleWholeAppFlagSecure,
        )
    }
    item(key = "np_otp_clipboard") {
        SettingsOtpClipboardAutoClearCard(
            selectedDelaySeconds = uiState.otpClipboardAutoClearSeconds,
            onSelectDelaySeconds = onSelectOtpClipboardAutoClearSeconds,
        )
    }
    if (onOpenAppLockClick != null) {
        item(key = "np_app_lock") {
            SettingsNavigationActionCard(
                title = stringResource(R.string.settings_app_lock_title),
                subtitle = stringResource(R.string.settings_app_lock_subtitle),
                ctaLabel = stringResource(R.string.settings_app_lock_cta),
                buttonTestTag = SettingsTestTags.SETTINGS_OPEN_APP_LOCK_BUTTON,
                onClick = onOpenAppLockClick,
            )
        }
    }
    if (onOpenVaultAndRecycleBinClick != null) {
        item(key = "np_vault_bin") {
            SettingsNavigationActionCard(
                title = stringResource(R.string.settings_vault_bin_card_title),
                subtitle = stringResource(R.string.settings_vault_bin_card_subtitle),
                ctaLabel = stringResource(R.string.settings_vault_bin_card_cta),
                buttonTestTag = "settings_open_vault_recycle_bin_button",
                onClick = onOpenVaultAndRecycleBinClick,
            )
        }
    }
    if (onOpenSpamAndBlockedClick != null) {
        item(key = "np_spam_and_blocked") {
            SettingsSpamAndBlockedCard(
                onOpenSpamAndBlockedClick = onOpenSpamAndBlockedClick,
            )
        }
    }
}

internal fun LazyListScope.backupStorageSubScreenItems(
    summaries: SettingsHubSummaryTexts,
    onOpenBackupClick: (() -> Unit)?,
    onOpenAutoDelete: () -> Unit,
    onOpenSmartSorting: () -> Unit,
) {
    if (onOpenBackupClick != null) {
        item(key = "bs_backup_restore") {
            SettingsNavigationActionCard(
                title = stringResource(R.string.settings_backup_card_title),
                subtitle = stringResource(R.string.settings_backup_card_subtitle),
                ctaLabel = stringResource(R.string.settings_backup_card_cta),
                buttonTestTag = SettingsTestTags.SETTINGS_OPEN_BACKUP_BUTTON,
                onClick = onOpenBackupClick,
            )
        }
    }
    item(key = "bs_drilldown_auto_delete") {
        SettingsSubScreenDrillDownCard(
            title = stringResource(R.string.settings_auto_delete_title),
            summary = summaries.autoDelete,
            testTag = SettingsTestTags.SETTINGS_DRILLDOWN_AUTO_DELETE,
            onClick = onOpenAutoDelete,
        )
    }
    item(key = "bs_drilldown_smart_sorting") {
        SettingsSubScreenDrillDownCard(
            title = stringResource(R.string.settings_smart_sorting_title),
            summary = summaries.smartSorting,
            testTag = SettingsTestTags.SETTINGS_DRILLDOWN_SMART_SORTING,
            onClick = onOpenSmartSorting,
        )
    }
}

@Composable
private fun SettingsNavigationActionCard(
    title: String,
    subtitle: String,
    ctaLabel: String,
    buttonTestTag: String,
    onClick: () -> Unit,
) {
    SettingsCardSurface {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = title,
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                onClick = onClick,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(buttonTestTag),
                shape = CircleShape,
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
            ) {
                Text(
                    text = ctaLabel,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@Composable
private fun SettingsSwipeGesturesCard(
    leftSwipeOption: SwipeActionUiOption,
    rightSwipeOption: SwipeActionUiOption,
    onSelectLeftSwipeOption: (SwipeActionUiOption) -> Unit,
    onSelectRightSwipeOption: (SwipeActionUiOption) -> Unit,
) {
    SettingsCardSurface(
        modifier = Modifier.testTag(SettingsTestTags.SETTINGS_SWIPE_GESTURES_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_swipe_gestures_title),
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.settings_swipe_gestures_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SwipeActionSelectorRow(
                title = stringResource(R.string.settings_swipe_left_title),
                selectedOption = leftSwipeOption,
                onSelectOption = onSelectLeftSwipeOption,
                tagForOption = SettingsTestTags::leftSwipeUiOption,
            )
            SwipeActionSelectorRow(
                title = stringResource(R.string.settings_swipe_right_title),
                selectedOption = rightSwipeOption,
                onSelectOption = onSelectRightSwipeOption,
                tagForOption = SettingsTestTags::rightSwipeUiOption,
            )
        }
    }
}

@Composable
private fun SwipeActionSelectorRow(
    title: String,
    selectedOption: SwipeActionUiOption,
    onSelectOption: (SwipeActionUiOption) -> Unit,
    tagForOption: (SwipeActionUiOption) -> String,
) {
    val selectedLabel = swipeActionUiLabel(selectedOption)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(R.string.settings_selector_header_format, title, selectedLabel),
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
        )
        FlowRow(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SwipeActionUiOption.entries.forEach { option ->
                val isSelected = option == selectedOption
                SettingsSelectablePill(
                    label = swipeActionUiLabel(option),
                    selected = isSelected,
                    onClick = { onSelectOption(option) },
                    testTag = tagForOption(option),
                )
            }
        }
    }
}

@Composable
private fun swipeActionUiLabel(option: SwipeActionUiOption): String = option.localizedLabel()
