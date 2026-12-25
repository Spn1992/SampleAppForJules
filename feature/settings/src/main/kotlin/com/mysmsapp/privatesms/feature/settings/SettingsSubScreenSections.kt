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
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.OemSkin

internal fun settingsSubScreenItemKeys(
    subScreen: SettingsSubScreen,
    uiState: SettingsUiState,
    callbacks: SettingsCallbackAvailability = SettingsCallbackAvailability(),
): List<String> = SettingsItemRegistry.itemKeysFor(subScreen, uiState, callbacks)

@Suppress("LongParameterList")
internal fun LazyListScope.appearanceInboxSubScreenItems(
    uiState: SettingsUiState,
    showDynamicColorToggle: Boolean,
    onSelectThemePreference: (ThemePreference) -> Unit,
    onSelectChatFontSize: (ChatFontSizeOption) -> Unit,
    onToggleDynamicColor: (Boolean) -> Unit,
    onSelectLeftSwipeOption: (SwipeActionUiOption) -> Unit,
    onSelectRightSwipeOption: (SwipeActionUiOption) -> Unit,
    onSelectDefaultInboxTab: (InboxFilterTab) -> Unit,
    onSelectInboxPreviewLineDensity: (InboxPreviewLineDensityOption) -> Unit,
    onToggleShowIphoneReactionsAsEmoji: (Boolean) -> Unit,
    onToggleUnansweredNudges: (Boolean) -> Unit,
) {
    item(key = SettingsItemKeys.MSG_APPEARANCE) {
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
    item(key = SettingsItemKeys.MSG_SWIPE_GESTURES) {
        SettingsSwipeGesturesCard(
            leftSwipeOption = uiState.leftSwipeOption,
            rightSwipeOption = uiState.rightSwipeOption,
            onSelectLeftSwipeOption = onSelectLeftSwipeOption,
            onSelectRightSwipeOption = onSelectRightSwipeOption,
        )
    }
    item(key = SettingsItemKeys.MSG_DEFAULT_TAB) {
        SettingsDefaultInboxTabCard(
            selectedTab = uiState.defaultInboxTab,
            onSelectDefaultTab = onSelectDefaultInboxTab,
        )
    }
    item(key = SettingsItemKeys.MSG_INBOX_EXPERIENCE) {
        SettingsInboxExperienceCard(
            selectedPreviewDensity = uiState.inboxPreviewLineDensity,
            showIphoneReactionsAsEmoji = uiState.showIphoneReactionsAsEmoji,
            unansweredNudgesEnabled = uiState.unansweredNudgesEnabled,
            onSelectPreviewDensity = onSelectInboxPreviewLineDensity,
            onToggleShowIphoneReactionsAsEmoji = onToggleShowIphoneReactionsAsEmoji,
            onToggleUnansweredNudges = onToggleUnansweredNudges,
        )
    }
}

@Suppress("LongParameterList")
internal fun LazyListScope.messagingSimSubScreenItems(
    uiState: SettingsUiState,
    summaries: SettingsHubSummaryTexts,
    onRestoreDefaultSmsClick: () -> Unit,
    onToggleOemGuide: () -> Unit,
    onSelectOemSkin: (OemSkin) -> Unit,
    onOpenAppInfoClick: () -> Unit,
    onRetryRolePromptClick: () -> Unit,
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
    item(key = SettingsItemKeys.MSG_DEFAULT_SMS) {
        SettingsDefaultSmsRoleCard(
            uiState = uiState,
            onRestoreDefaultSmsClick = onRestoreDefaultSmsClick,
        )
    }
    if (!uiState.isSmsRoleHeld && uiState.showRestrictedUnlockGuide) {
        item(key = SettingsItemKeys.MSG_RESTRICTED_UNLOCK) {
            SettingsRestrictedUnlockChecklistCard(
                uiState = uiState,
                onToggleOemGuide = onToggleOemGuide,
                onSelectOemSkin = onSelectOemSkin,
                onOpenAppInfoClick = onOpenAppInfoClick,
                onRetryRolePromptClick = onRetryRolePromptClick,
            )
        }
    }
    messagingDeliveryAndShortcutsItems(
        uiState = uiState,
        summaries = summaries,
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
    item(key = SettingsItemKeys.MSG_DELIVERY_REPORTS) {
        SettingsSmsDeliveryReportsCard(
            enabled = uiState.smsDeliveryReportsEnabled,
            onToggleEnabled = onToggleSmsDeliveryReports,
        )
    }
    item(key = SettingsItemKeys.MSG_SIMPLE_CHARACTERS) {
        SettingsSimpleCharactersCard(
            enabled = uiState.simpleCharactersEnabled,
            onToggleEnabled = onToggleSimpleCharacters,
        )
    }
    item(key = SettingsItemKeys.MSG_LONG_SMS_TO_MMS) {
        SettingsLongSmsToMmsCard(
            selectedMode = uiState.longSmsToMmsMode,
            customThreshold = uiState.longSmsToMmsCustomThreshold,
            onSelectMode = onSelectLongSmsToMmsMode,
            onSelectCustomThreshold = onSelectLongSmsToMmsCustomThreshold,
        )
    }
    item(key = SettingsItemKeys.MSG_SMS_SEND_DELAY) {
        SettingsSmsSendDelayCard(
            selectedDelay = uiState.smsSendDelay,
            onSelectDelay = onSelectSmsSendDelay,
        )
    }
    item(key = SettingsItemKeys.MSG_ASK_SIM_EVERY_TIME) {
        SettingsAskSimEveryTimeCard(
            enabled = uiState.askSimEveryTimeEnabled,
            onToggleEnabled = onToggleAskSimEveryTime,
        )
    }
    item(key = SettingsItemKeys.MSG_MMS_AUTO_DOWNLOAD) {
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
    item(key = SettingsItemKeys.MSG_DRILLDOWN_SMS_SIGNATURES) {
        SettingsSubScreenDrillDownCard(
            title = stringResource(R.string.settings_sms_signature_title),
            summary = summaries.smsSignatures,
            testTag = SettingsTestTags.SETTINGS_DRILLDOWN_SMS_SIGNATURES,
            onClick = onOpenSmsSignatures,
        )
    }
    item(key = SettingsItemKeys.MSG_DRILLDOWN_QUICK_REPLIES) {
        SettingsSubScreenDrillDownCard(
            title = stringResource(R.string.settings_quick_replies_title),
            summary = summaries.quickReplies,
            testTag = SettingsTestTags.SETTINGS_DRILLDOWN_QUICK_REPLIES,
            onClick = onOpenQuickReplies,
        )
    }
    item(key = SettingsItemKeys.MSG_DRILLDOWN_AUTO_REPLY) {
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
    summaries: SettingsHubSummaryTexts,
    onOpenAppNotificationSettings: () -> Unit,
    onOpenChannelSettings: (String) -> Unit,
    onToggleHideNotificationPreviews: (Boolean) -> Unit,
    onOpenRepeatUnreadAlerts: () -> Unit,
    onOpenNotificationActionButtons: () -> Unit,
    onOpenQuietHours: () -> Unit,
    onOpenPerSimNotificationChannels: () -> Unit,
    onSelectOemSkin: (OemSkin) -> Unit,
    onOpenBatteryOptimizationSettingsClick: () -> Unit,
    onRequestContactsPermissionClick: () -> Unit,
    onOpenContactsAppInfoClick: () -> Unit,
    onDismissRootWarning: () -> Unit,
    onToggleWholeAppFlagSecure: (Boolean) -> Unit,
    onToggleIncognitoKeyboard: (Boolean) -> Unit = {},
    onSelectOtpClipboardAutoClearSeconds: (Int) -> Unit,
    onOpenAppLockClick: (() -> Unit)?,
    onOpenVaultAndRecycleBinClick: (() -> Unit)?,
    onOpenSpamAndBlockedClick: (() -> Unit)?,
    onOpenAppIconDisguiseClick: (() -> Unit)? = null,
) {
    item(key = SettingsItemKeys.NP_NOTIFICATIONS) {
        SettingsNotificationsCard(
            isNotificationsGranted = uiState.isNotificationsGranted,
            channels = uiState.notificationChannels,
            onOpenAppNotificationSettings = onOpenAppNotificationSettings,
            onOpenChannelSettings = onOpenChannelSettings,
            hideNotificationPreviews = uiState.hideNotificationPreviews,
            onToggleHideNotificationPreviews = onToggleHideNotificationPreviews,
        )
    }
    notificationsDrilldownShortcutItems(
        summaries = summaries,
        onOpenRepeatUnreadAlerts = onOpenRepeatUnreadAlerts,
        onOpenNotificationActionButtons = onOpenNotificationActionButtons,
        onOpenQuietHours = onOpenQuietHours,
        onOpenPerSimNotificationChannels = onOpenPerSimNotificationChannels,
    )
    item(key = SettingsItemKeys.NP_BATTERY_EXEMPTION) {
        SettingsBatteryExemptionCard(
            status = uiState.batteryOptimizationStatus,
            selectedOemSkin = uiState.selectedOemSkin,
            onSelectOemSkin = onSelectOemSkin,
            onOpenBatteryOptimizationSettingsClick = onOpenBatteryOptimizationSettingsClick,
        )
    }
    notificationsPrivacyOptionalNoticeItems(
        uiState = uiState,
        onRequestContactsPermissionClick = onRequestContactsPermissionClick,
        onOpenContactsAppInfoClick = onOpenContactsAppInfoClick,
        onDismissRootWarning = onDismissRootWarning,
    )
    notificationsPrivacySecurityItems(
        uiState = uiState,
        onToggleWholeAppFlagSecure = onToggleWholeAppFlagSecure,
        onToggleIncognitoKeyboard = onToggleIncognitoKeyboard,
        onSelectOtpClipboardAutoClearSeconds = onSelectOtpClipboardAutoClearSeconds,
        onOpenAppLockClick = onOpenAppLockClick,
        onOpenAppIconDisguiseClick = onOpenAppIconDisguiseClick,
        onOpenVaultAndRecycleBinClick = onOpenVaultAndRecycleBinClick,
        onOpenSpamAndBlockedClick = onOpenSpamAndBlockedClick,
    )
}

private fun LazyListScope.notificationsDrilldownShortcutItems(
    summaries: SettingsHubSummaryTexts,
    onOpenRepeatUnreadAlerts: () -> Unit,
    onOpenNotificationActionButtons: () -> Unit,
    onOpenQuietHours: () -> Unit,
    onOpenPerSimNotificationChannels: () -> Unit,
) {
    item(key = SettingsItemKeys.NP_DRILLDOWN_REPEAT_UNREAD_ALERTS) {
        SettingsSubScreenDrillDownCard(
            title = stringResource(R.string.settings_repeat_unread_title),
            summary = summaries.repeatUnreadAlerts,
            testTag = SettingsTestTags.SETTINGS_DRILLDOWN_REPEAT_UNREAD_ALERTS,
            onClick = onOpenRepeatUnreadAlerts,
        )
    }
    item(key = SettingsItemKeys.NP_DRILLDOWN_NOTIFICATION_ACTION_BUTTONS) {
        SettingsSubScreenDrillDownCard(
            title = stringResource(R.string.settings_notification_actions_title),
            summary = summaries.notificationActionButtons,
            testTag = SettingsTestTags.SETTINGS_DRILLDOWN_NOTIFICATION_ACTION_BUTTONS,
            onClick = onOpenNotificationActionButtons,
        )
    }
    item(key = SettingsItemKeys.NP_DRILLDOWN_QUIET_HOURS) {
        SettingsSubScreenDrillDownCard(
            title = stringResource(R.string.settings_quiet_hours_title),
            summary = summaries.quietHours,
            testTag = SettingsTestTags.SETTINGS_DRILLDOWN_QUIET_HOURS,
            onClick = onOpenQuietHours,
        )
    }
    item(key = SettingsItemKeys.NP_DRILLDOWN_PER_SIM_NOTIFICATION_CHANNELS) {
        SettingsSubScreenDrillDownCard(
            title = stringResource(R.string.settings_notifications_per_sim_title),
            summary = summaries.perSimNotificationChannels,
            testTag = SettingsTestTags.SETTINGS_DRILLDOWN_PER_SIM_NOTIFICATION_CHANNELS,
            onClick = onOpenPerSimNotificationChannels,
        )
    }
}

private fun LazyListScope.notificationsPrivacyOptionalNoticeItems(
    uiState: SettingsUiState,
    onRequestContactsPermissionClick: () -> Unit,
    onOpenContactsAppInfoClick: () -> Unit,
    onDismissRootWarning: () -> Unit,
) {
    if (!uiState.isContactsGranted) {
        item(key = SettingsItemKeys.NP_CONTACTS) {
            SettingsContactsCard(
                hasRequestedContactsPermission = uiState.hasRequestedContactsPermission,
                onRequestContactsPermissionClick = onRequestContactsPermissionClick,
                onOpenContactsAppInfoClick = onOpenContactsAppInfoClick,
            )
        }
    }
    if (uiState.rootTamperStatus.isRiskDetected && !uiState.isRootWarningDismissed) {
        item(key = SettingsItemKeys.NP_ROOT_WARNING) {
            SettingsRootTamperWarningBanner(
                indicators = uiState.rootTamperStatus.indicators,
                onDismiss = onDismissRootWarning,
            )
        }
    }
}

@Suppress("LongParameterList")
private fun LazyListScope.notificationsPrivacySecurityItems(
    uiState: SettingsUiState,
    onToggleWholeAppFlagSecure: (Boolean) -> Unit,
    onToggleIncognitoKeyboard: (Boolean) -> Unit = {},
    onSelectOtpClipboardAutoClearSeconds: (Int) -> Unit,
    onOpenAppLockClick: (() -> Unit)?,
    onOpenAppIconDisguiseClick: (() -> Unit)? = null,
    onOpenVaultAndRecycleBinClick: (() -> Unit)?,
    onOpenSpamAndBlockedClick: (() -> Unit)?,
) {
    item(key = SettingsItemKeys.NP_FLAG_SECURE) {
        SettingsWholeAppFlagSecureCard(
            enabled = uiState.wholeAppFlagSecureEnabled,
            onToggle = onToggleWholeAppFlagSecure,
        )
    }
    item(key = SettingsItemKeys.NP_OTP_CLIPBOARD) {
        SettingsOtpClipboardAutoClearCard(
            selectedDelaySeconds = uiState.otpClipboardAutoClearSeconds,
            onSelectDelaySeconds = onSelectOtpClipboardAutoClearSeconds,
        )
    }
    item(key = SettingsItemKeys.NP_INCOGNITO_KEYBOARD) {
        SettingsIncognitoKeyboardCard(
            enabled = uiState.incognitoKeyboardEnabled,
            onToggle = onToggleIncognitoKeyboard,
        )
    }
    notificationsPrivacyDirectActionItems(
        recycleBinRetentionDays = uiState.retentionPreferences.recycleBin.days,
        onOpenAppLockClick = onOpenAppLockClick,
        onOpenAppIconDisguiseClick = onOpenAppIconDisguiseClick,
        onOpenVaultAndRecycleBinClick = onOpenVaultAndRecycleBinClick,
        onOpenSpamAndBlockedClick = onOpenSpamAndBlockedClick,
    )
}

private fun LazyListScope.notificationsPrivacyDirectActionItems(
    recycleBinRetentionDays: Int,
    onOpenAppLockClick: (() -> Unit)?,
    onOpenAppIconDisguiseClick: (() -> Unit)?,
    onOpenVaultAndRecycleBinClick: (() -> Unit)?,
    onOpenSpamAndBlockedClick: (() -> Unit)?,
) {
    if (onOpenAppLockClick != null) {
        item(key = SettingsItemKeys.NP_APP_LOCK) {
            SettingsNavigationActionCard(
                title = stringResource(R.string.settings_app_lock_title),
                subtitle = stringResource(R.string.settings_app_lock_subtitle),
                ctaLabel = stringResource(R.string.settings_app_lock_cta),
                buttonTestTag = SettingsTestTags.SETTINGS_OPEN_APP_LOCK_BUTTON,
                onClick = onOpenAppLockClick,
            )
        }
    }
    if (onOpenAppIconDisguiseClick != null) {
        item(key = SettingsItemKeys.NP_APP_ICON_DISGUISE) {
            SettingsNavigationActionCard(
                title = stringResource(R.string.vault_icon_disguise_title),
                subtitle = stringResource(R.string.vault_icon_disguise_subtitle),
                ctaLabel = stringResource(R.string.settings_app_icon_disguise_cta),
                buttonTestTag = SettingsTestTags.SETTINGS_OPEN_APP_ICON_DISGUISE_BUTTON,
                onClick = onOpenAppIconDisguiseClick,
            )
        }
    }
    if (onOpenVaultAndRecycleBinClick != null) {
        item(key = SettingsItemKeys.NP_VAULT_BIN) {
            SettingsNavigationActionCard(
                title = stringResource(R.string.settings_vault_bin_card_title),
                subtitle =
                    stringResource(
                        R.string.settings_vault_bin_card_subtitle,
                        recycleBinRetentionDays,
                    ),
                ctaLabel = stringResource(R.string.settings_vault_bin_card_cta),
                buttonTestTag = "settings_open_vault_recycle_bin_button",
                onClick = onOpenVaultAndRecycleBinClick,
            )
        }
    }
    if (onOpenSpamAndBlockedClick != null) {
        item(key = SettingsItemKeys.NP_SPAM_AND_BLOCKED) {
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
        item(key = SettingsItemKeys.BS_BACKUP_RESTORE) {
            SettingsNavigationActionCard(
                title = stringResource(R.string.settings_backup_card_title),
                subtitle = stringResource(R.string.settings_backup_card_subtitle),
                ctaLabel = stringResource(R.string.settings_backup_card_cta),
                buttonTestTag = SettingsTestTags.SETTINGS_OPEN_BACKUP_BUTTON,
                onClick = onOpenBackupClick,
            )
        }
    }
    item(key = SettingsItemKeys.BS_DRILLDOWN_AUTO_DELETE) {
        SettingsSubScreenDrillDownCard(
            title = stringResource(R.string.settings_auto_delete_title),
            summary = summaries.autoDelete,
            testTag = SettingsTestTags.SETTINGS_DRILLDOWN_AUTO_DELETE,
            onClick = onOpenAutoDelete,
        )
    }
    item(key = SettingsItemKeys.BS_DRILLDOWN_SMART_SORTING) {
        SettingsSubScreenDrillDownCard(
            title = stringResource(R.string.settings_smart_sorting_title),
            summary = summaries.smartSorting,
            testTag = SettingsTestTags.SETTINGS_DRILLDOWN_SMART_SORTING,
            onClick = onOpenSmartSorting,
        )
    }
}

@Suppress("LongParameterList")
internal fun LazyListScope.advancedMaintenanceSubScreenItems(
    uiState: SettingsUiState,
    onRefreshDatabaseEncryptionStatus: () -> Unit,
    onRotateWrappingKeyClick: () -> Unit,
    onRekeySqlCipherDatabaseClick: () -> Unit,
    onRefreshStorageUsage: () -> Unit,
    onRunDatabaseIntegrityCheck: () -> Unit,
    onRunDatabaseVacuum: () -> Unit,
    onClearCaches: () -> Unit,
    onClearSelectiveData: (Set<SelectiveClearTarget>) -> Unit,
    onEraseAllAppData: () -> Unit,
) {
    item(key = SettingsItemKeys.ADVANCED_DB_ENCRYPTION) {
        SettingsDatabaseEncryptionCard(
            encryptionState = uiState.databaseEncryptionState,
            onRefreshStatus = onRefreshDatabaseEncryptionStatus,
            onRotateWrappingKeyClick = onRotateWrappingKeyClick,
            onRekeyDatabaseClick = onRekeySqlCipherDatabaseClick,
        )
    }
    item(key = SettingsItemKeys.ADVANCED_DATA_MANAGEMENT) {
        SettingsDataManagementCard(
            storageBreakdown = uiState.storageBreakdown,
            maintenanceResult = uiState.dbMaintenanceResult,
            onRefreshStorage = onRefreshStorageUsage,
            onRunIntegrityCheck = onRunDatabaseIntegrityCheck,
            onRunVacuum = onRunDatabaseVacuum,
            onClearCaches = onClearCaches,
            onSelectiveClear = onClearSelectiveData,
            onEraseAllAppData = onEraseAllAppData,
        )
    }
}

@Suppress("LongParameterList")
internal fun LazyListScope.aboutSupportSubScreenItems(
    uiState: SettingsUiState,
    onCopyDiagnosticsClick: () -> Unit,
    onExportDiagnosticsFileClick: () -> Unit,
    onShareDiagnosticsClick: () -> Unit,
    onRefreshSystemHealthClick: () -> Unit = {},
    onRestoreDefaultSmsClick: () -> Unit = {},
    onOpenAppNotificationSettings: () -> Unit = {},
    onOpenChannelSettings: (String) -> Unit = {},
    onOpenBatteryOptimizationSettingsClick: () -> Unit = {},
    onOpenExactAlarmSettingsClick: () -> Unit = {},
    onRequestContactsPermissionClick: () -> Unit = {},
    onOpenContactsAppInfoClick: () -> Unit = {},
    onOpenBackupClick: (() -> Unit)? = null,
) {
    item(key = SettingsItemKeys.ABOUT_LEGAL) {
        SettingsAboutAndLegalCard()
    }
    item(key = SettingsItemKeys.ABOUT_DIAGNOSTICS) {
        SettingsUnifiedDiagnosticsCard(
            uiState = uiState,
            onCopyDiagnosticsClick = onCopyDiagnosticsClick,
            onExportDiagnosticsFileClick = onExportDiagnosticsFileClick,
            onShareDiagnosticsClick = onShareDiagnosticsClick,
            onRefreshSystemHealthClick = onRefreshSystemHealthClick,
            onRestoreDefaultSmsClick = onRestoreDefaultSmsClick,
            onOpenAppNotificationSettings = onOpenAppNotificationSettings,
            onOpenChannelSettings = onOpenChannelSettings,
            onOpenBatteryOptimizationSettingsClick = onOpenBatteryOptimizationSettingsClick,
            onOpenExactAlarmSettingsClick = onOpenExactAlarmSettingsClick,
            onRequestContactsPermissionClick = onRequestContactsPermissionClick,
            onOpenContactsAppInfoClick = onOpenContactsAppInfoClick,
            onOpenBackupClick = onOpenBackupClick,
        )
    }
    item(key = SettingsItemKeys.ABOUT_HELP_SUPPORT) {
        SettingsHelpAndSupportCard(
            onShareDiagnosticsClick = onShareDiagnosticsClick,
            showShareDiagnosticsButton = false,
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
            PrivateSmsPrimaryButton(
                onClick = onClick,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(buttonTestTag),
                shape = CircleShape,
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
