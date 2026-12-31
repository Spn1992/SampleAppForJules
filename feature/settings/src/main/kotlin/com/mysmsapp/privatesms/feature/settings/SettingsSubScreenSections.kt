@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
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
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.ConversationDoubleTapAction
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxSortMode
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPrivacyMode

internal enum class SettingsListContentType {
    SECTION_HEADER,
    SEARCH_BAR,
    SEARCH_EMPTY_STATE,
    DRILL_DOWN_CARD,
    DEFAULT_SMS_ROLE_CARD,
    RESTRICTED_UNLOCK_CARD,
    ROOT_WARNING_BANNER,
    CONTACTS_CARD,
    HUB_CATEGORY_CARD,
    APPEARANCE_CARD,
    SWIPE_GESTURES_CARD,
    CONVERSATION_GESTURES_CARD,
    DEFAULT_INBOX_TAB_CARD,
    INBOX_EXPERIENCE_CARD,
    TOGGLE_SETTING_CARD,
    LONG_SMS_TO_MMS_CARD,
    SMS_SEND_DELAY_CARD,
    MMS_AUTO_DOWNLOAD_CARD,
    NOTIFICATIONS_CARD,
    BATTERY_EXEMPTION_CARD,
    OTP_CLIPBOARD_CARD,
    DB_ENCRYPTION_CARD,
    DATA_MANAGEMENT_CARD,
    ABOUT_LEGAL_CARD,
    DIAGNOSTICS_CARD,
    HELP_SUPPORT_CARD,
    SUBSCREEN_DETAIL_CARD,
}

internal fun settingsSubScreenItemKeys(
    subScreen: SettingsSubScreen,
    uiState: SettingsUiState,
    callbacks: SettingsCallbackAvailability = SettingsCallbackAvailability(),
): List<String> = SettingsItemRegistry.itemKeysFor(subScreen, uiState, callbacks)

private fun LazyListScope.settingsSectionHeaderItem(group: SettingsSectionGroup) {
    item(
        key = group.headerKey,
        contentType = SettingsListContentType.SECTION_HEADER,
    ) {
        SectionHeader(
            title = stringResource(group.titleRes),
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.primary,
            modifier =
                Modifier
                    .padding(top = 4.dp)
                    .testTag(SettingsTestTags.sectionGroupHeader(group.headerKey)),
        )
    }
}

@Suppress("LongParameterList")
internal fun LazyListScope.appearanceInboxSubScreenItems(
    uiState: SettingsUiState,
    summaries: SettingsHubSummaryTexts,
    showDynamicColorToggle: Boolean,
    onSelectThemePreference: (ThemePreference) -> Unit,
    onSelectChatFontSize: (ChatFontSizeOption) -> Unit,
    onToggleDynamicColor: (Boolean) -> Unit,
    onSelectLeftSwipeOption: (SwipeActionUiOption) -> Unit,
    onSelectRightSwipeOption: (SwipeActionUiOption) -> Unit,
    onSelectDoubleTapMessageAction: (ConversationDoubleTapAction) -> Unit = {},
    onSelectDefaultInboxTab: (InboxFilterTab) -> Unit,
    onSelectInboxPreviewLineDensity: (InboxPreviewLineDensityOption) -> Unit,
    onSelectInboxSortMode: (InboxSortMode) -> Unit = {},
    onToggleShowIphoneReactionsAsEmoji: (Boolean) -> Unit,
    onToggleUnansweredNudges: (Boolean) -> Unit,
    onToggleKeepArchivedChatsArchived: (Boolean) -> Unit = {},
    onOpenSmartSorting: () -> Unit,
) {
    settingsSectionHeaderItem(SettingsSectionGroup.APPEARANCE)
    item(
        key = SettingsItemKeys.MSG_APPEARANCE,
        contentType = SettingsListContentType.APPEARANCE_CARD,
    ) {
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
    settingsSectionHeaderItem(SettingsSectionGroup.INBOX_ORGANIZATION)
    appearanceInboxOrganizationItems(
        uiState = uiState,
        summaries = summaries,
        onSelectLeftSwipeOption = onSelectLeftSwipeOption,
        onSelectRightSwipeOption = onSelectRightSwipeOption,
        onSelectDefaultInboxTab = onSelectDefaultInboxTab,
        onSelectInboxPreviewLineDensity = onSelectInboxPreviewLineDensity,
        onSelectInboxSortMode = onSelectInboxSortMode,
        onToggleShowIphoneReactionsAsEmoji = onToggleShowIphoneReactionsAsEmoji,
        onToggleUnansweredNudges = onToggleUnansweredNudges,
        onToggleKeepArchivedChatsArchived = onToggleKeepArchivedChatsArchived,
        onOpenSmartSorting = onOpenSmartSorting,
    )
    settingsSectionHeaderItem(SettingsSectionGroup.CONVERSATIONS)
    item(
        key = SettingsItemKeys.MSG_CONVERSATION_GESTURES,
        contentType = SettingsListContentType.CONVERSATION_GESTURES_CARD,
    ) {
        SettingsConversationGesturesCard(
            doubleTapMessageAction = uiState.doubleTapMessageAction,
            onSelectDoubleTapMessageAction = onSelectDoubleTapMessageAction,
        )
    }
}

@Suppress("LongParameterList")
private fun LazyListScope.appearanceInboxOrganizationItems(
    uiState: SettingsUiState,
    summaries: SettingsHubSummaryTexts,
    onSelectLeftSwipeOption: (SwipeActionUiOption) -> Unit,
    onSelectRightSwipeOption: (SwipeActionUiOption) -> Unit,
    onSelectDefaultInboxTab: (InboxFilterTab) -> Unit,
    onSelectInboxPreviewLineDensity: (InboxPreviewLineDensityOption) -> Unit,
    onSelectInboxSortMode: (InboxSortMode) -> Unit = {},
    onToggleShowIphoneReactionsAsEmoji: (Boolean) -> Unit,
    onToggleUnansweredNudges: (Boolean) -> Unit,
    onToggleKeepArchivedChatsArchived: (Boolean) -> Unit = {},
    onOpenSmartSorting: () -> Unit,
) {
    item(
        key = SettingsItemKeys.MSG_SWIPE_GESTURES,
        contentType = SettingsListContentType.SWIPE_GESTURES_CARD,
    ) {
        SettingsSwipeGesturesCard(
            leftSwipeOption = uiState.leftSwipeOption,
            rightSwipeOption = uiState.rightSwipeOption,
            onSelectLeftSwipeOption = onSelectLeftSwipeOption,
            onSelectRightSwipeOption = onSelectRightSwipeOption,
        )
    }
    item(
        key = SettingsItemKeys.MSG_DEFAULT_TAB,
        contentType = SettingsListContentType.DEFAULT_INBOX_TAB_CARD,
    ) {
        SettingsDefaultInboxTabCard(
            selectedTab = uiState.defaultInboxTab,
            onSelectDefaultTab = onSelectDefaultInboxTab,
        )
    }
    item(
        key = SettingsItemKeys.MSG_INBOX_EXPERIENCE,
        contentType = SettingsListContentType.INBOX_EXPERIENCE_CARD,
    ) {
        SettingsInboxExperienceCard(
            selectedPreviewDensity = uiState.inboxPreviewLineDensity,
            selectedSortMode = uiState.inboxSortMode,
            showIphoneReactionsAsEmoji = uiState.showIphoneReactionsAsEmoji,
            unansweredNudgesEnabled = uiState.unansweredNudgesEnabled,
            keepArchivedChatsArchived = uiState.keepArchivedChatsArchived,
            onSelectPreviewDensity = onSelectInboxPreviewLineDensity,
            onSelectSortMode = onSelectInboxSortMode,
            onToggleShowIphoneReactionsAsEmoji = onToggleShowIphoneReactionsAsEmoji,
            onToggleUnansweredNudges = onToggleUnansweredNudges,
            onToggleKeepArchivedChatsArchived = onToggleKeepArchivedChatsArchived,
        )
    }
    item(
        key = SettingsItemKeys.BS_DRILLDOWN_SMART_SORTING,
        contentType = SettingsListContentType.DRILL_DOWN_CARD,
    ) {
        SettingsSubScreenDrillDownCard(
            title = stringResource(R.string.settings_smart_sorting_title),
            summary = summaries.smartSorting,
            testTag = SettingsTestTags.SETTINGS_DRILLDOWN_SMART_SORTING,
            onClick = onOpenSmartSorting,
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
    onToggleEnterKeySendsMessage: (Boolean) -> Unit = {},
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
    settingsSectionHeaderItem(SettingsSectionGroup.DEFAULT_SMS)
    item(
        key = SettingsItemKeys.MSG_DEFAULT_SMS,
        contentType = SettingsListContentType.DEFAULT_SMS_ROLE_CARD,
    ) {
        SettingsDefaultSmsRoleCard(
            uiState = uiState,
            onRestoreDefaultSmsClick = onRestoreDefaultSmsClick,
        )
    }
    if (!uiState.isSmsRoleHeld && uiState.showRestrictedUnlockGuide) {
        item(
            key = SettingsItemKeys.MSG_RESTRICTED_UNLOCK,
            contentType = SettingsListContentType.RESTRICTED_UNLOCK_CARD,
        ) {
            SettingsRestrictedUnlockChecklistCard(
                uiState = uiState,
                onToggleOemGuide = onToggleOemGuide,
                onSelectOemSkin = onSelectOemSkin,
                onOpenAppInfoClick = onOpenAppInfoClick,
                onRetryRolePromptClick = onRetryRolePromptClick,
            )
        }
    }
    messagingDeliveryEncodingItems(
        uiState = uiState,
        onToggleSmsDeliveryReports = onToggleSmsDeliveryReports,
        onToggleSimpleCharacters = onToggleSimpleCharacters,
        onSelectLongSmsToMmsMode = onSelectLongSmsToMmsMode,
        onSelectLongSmsToMmsCustomThreshold = onSelectLongSmsToMmsCustomThreshold,
        onSelectSmsSendDelay = onSelectSmsSendDelay,
    )
    messagingSimAndMmsItems(
        uiState = uiState,
        onToggleAskSimEveryTime = onToggleAskSimEveryTime,
        onToggleAutoDownloadMms = onToggleAutoDownloadMms,
        onToggleAutoDownloadMmsWhenRoaming = onToggleAutoDownloadMmsWhenRoaming,
        onToggleGroupMmsDefault = onToggleGroupMmsDefault,
    )
    settingsSectionHeaderItem(SettingsSectionGroup.COMPOSE_REPLIES)
    item(
        key = SettingsItemKeys.MSG_ENTER_KEY_SENDS,
        contentType = SettingsListContentType.TOGGLE_SETTING_CARD,
    ) {
        SettingsEnterKeySendsCard(
            enabled = uiState.enterKeySendsMessage,
            onToggleEnabled = onToggleEnterKeySendsMessage,
        )
    }
    messagingDrilldownShortcutItems(
        summaries = summaries,
        onOpenSmsSignatures = onOpenSmsSignatures,
        onOpenQuickReplies = onOpenQuickReplies,
        onOpenAutoReply = onOpenAutoReply,
    )
}

@Suppress("LongParameterList")
private fun LazyListScope.messagingDeliveryEncodingItems(
    uiState: SettingsUiState,
    onToggleSmsDeliveryReports: (Boolean) -> Unit,
    onToggleSimpleCharacters: (Boolean) -> Unit,
    onSelectLongSmsToMmsMode: (LongSmsToMmsModeOption) -> Unit,
    onSelectLongSmsToMmsCustomThreshold: (Int) -> Unit,
    onSelectSmsSendDelay: (SmsSendDelayOption) -> Unit,
) {
    settingsSectionHeaderItem(SettingsSectionGroup.DELIVERY_ENCODING)
    item(
        key = SettingsItemKeys.MSG_DELIVERY_REPORTS,
        contentType = SettingsListContentType.TOGGLE_SETTING_CARD,
    ) {
        SettingsSmsDeliveryReportsCard(
            enabled = uiState.smsDeliveryReportsEnabled,
            onToggleEnabled = onToggleSmsDeliveryReports,
        )
    }
    item(
        key = SettingsItemKeys.MSG_SIMPLE_CHARACTERS,
        contentType = SettingsListContentType.TOGGLE_SETTING_CARD,
    ) {
        SettingsSimpleCharactersCard(
            enabled = uiState.simpleCharactersEnabled,
            onToggleEnabled = onToggleSimpleCharacters,
        )
    }
    item(
        key = SettingsItemKeys.MSG_LONG_SMS_TO_MMS,
        contentType = SettingsListContentType.LONG_SMS_TO_MMS_CARD,
    ) {
        SettingsLongSmsToMmsCard(
            selectedMode = uiState.longSmsToMmsMode,
            customThreshold = uiState.longSmsToMmsCustomThreshold,
            onSelectMode = onSelectLongSmsToMmsMode,
            onSelectCustomThreshold = onSelectLongSmsToMmsCustomThreshold,
        )
    }
    item(
        key = SettingsItemKeys.MSG_SMS_SEND_DELAY,
        contentType = SettingsListContentType.SMS_SEND_DELAY_CARD,
    ) {
        SettingsSmsSendDelayCard(
            selectedDelay = uiState.smsSendDelay,
            onSelectDelay = onSelectSmsSendDelay,
        )
    }
}

private fun LazyListScope.messagingSimAndMmsItems(
    uiState: SettingsUiState,
    onToggleAskSimEveryTime: (Boolean) -> Unit,
    onToggleAutoDownloadMms: (Boolean) -> Unit,
    onToggleAutoDownloadMmsWhenRoaming: (Boolean) -> Unit,
    onToggleGroupMmsDefault: (Boolean) -> Unit,
) {
    settingsSectionHeaderItem(SettingsSectionGroup.SIM_MMS)
    item(
        key = SettingsItemKeys.MSG_ASK_SIM_EVERY_TIME,
        contentType = SettingsListContentType.TOGGLE_SETTING_CARD,
    ) {
        SettingsAskSimEveryTimeCard(
            enabled = uiState.askSimEveryTimeEnabled,
            onToggleEnabled = onToggleAskSimEveryTime,
        )
    }
    item(
        key = SettingsItemKeys.MSG_MMS_AUTO_DOWNLOAD,
        contentType = SettingsListContentType.MMS_AUTO_DOWNLOAD_CARD,
    ) {
        SettingsMmsAutoDownloadCard(
            autoDownloadMms = uiState.autoDownloadMmsEnabled,
            autoDownloadMmsWhenRoaming = uiState.autoDownloadMmsWhenRoamingEnabled,
            onToggleAutoDownloadMms = onToggleAutoDownloadMms,
            onToggleAutoDownloadMmsWhenRoaming = onToggleAutoDownloadMmsWhenRoaming,
            groupMmsDefaultEnabled = uiState.groupMmsDefaultEnabled,
            onToggleGroupMmsDefault = onToggleGroupMmsDefault,
        )
    }
}

private fun LazyListScope.messagingDrilldownShortcutItems(
    summaries: SettingsHubSummaryTexts,
    onOpenSmsSignatures: () -> Unit,
    onOpenQuickReplies: () -> Unit,
    onOpenAutoReply: () -> Unit,
) {
    item(
        key = SettingsItemKeys.MSG_DRILLDOWN_SMS_SIGNATURES,
        contentType = SettingsListContentType.DRILL_DOWN_CARD,
    ) {
        SettingsSubScreenDrillDownCard(
            title = stringResource(R.string.settings_sms_signature_title),
            summary = summaries.smsSignatures,
            testTag = SettingsTestTags.SETTINGS_DRILLDOWN_SMS_SIGNATURES,
            onClick = onOpenSmsSignatures,
        )
    }
    item(
        key = SettingsItemKeys.MSG_DRILLDOWN_QUICK_REPLIES,
        contentType = SettingsListContentType.DRILL_DOWN_CARD,
    ) {
        SettingsSubScreenDrillDownCard(
            title = stringResource(R.string.settings_quick_replies_title),
            summary = summaries.quickReplies,
            testTag = SettingsTestTags.SETTINGS_DRILLDOWN_QUICK_REPLIES,
            onClick = onOpenQuickReplies,
        )
    }
    item(
        key = SettingsItemKeys.MSG_DRILLDOWN_AUTO_REPLY,
        contentType = SettingsListContentType.DRILL_DOWN_CARD,
    ) {
        SettingsSubScreenDrillDownCard(
            title = stringResource(R.string.settings_auto_reply_title),
            summary = summaries.autoReply,
            testTag = SettingsTestTags.SETTINGS_DRILLDOWN_AUTO_REPLY,
            onClick = onOpenAutoReply,
        )
    }
}

@Suppress("LongParameterList")
internal fun LazyListScope.notificationsSubScreenItems(
    uiState: SettingsUiState,
    summaries: SettingsHubSummaryTexts,
    onOpenAppNotificationSettings: () -> Unit,
    onOpenChannelSettings: (String) -> Unit,
    onToggleHideNotificationPreviews: (Boolean) -> Unit = {},
    onSelectNotificationPreviewPrivacyMode: (NotificationPreviewPrivacyMode) -> Unit = { mode ->
        onToggleHideNotificationPreviews(mode == NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT)
    },
    onOpenRepeatUnreadAlerts: () -> Unit,
    onOpenNotificationActionButtons: () -> Unit,
    onOpenQuietHours: () -> Unit,
    onOpenPerSimNotificationChannels: () -> Unit,
    onOpenPromoOptOuts: () -> Unit = {},
    onSelectOemSkin: (OemSkin) -> Unit,
    onOpenBatteryOptimizationSettingsClick: () -> Unit,
) {
    settingsSectionHeaderItem(SettingsSectionGroup.ALERTS_CHANNELS)
    item(
        key = SettingsItemKeys.NP_NOTIFICATIONS,
        contentType = SettingsListContentType.NOTIFICATIONS_CARD,
    ) {
        SettingsNotificationsCard(
            isNotificationsGranted = uiState.isNotificationsGranted,
            channels = uiState.notificationChannels,
            onOpenAppNotificationSettings = onOpenAppNotificationSettings,
            onOpenChannelSettings = onOpenChannelSettings,
            notificationPreviewPrivacyMode = uiState.notificationPreviewPrivacyMode,
            onSelectNotificationPreviewPrivacyMode = onSelectNotificationPreviewPrivacyMode,
        )
    }
    notificationsAlertsDrilldownItems(
        summaries = summaries,
        onOpenNotificationActionButtons = onOpenNotificationActionButtons,
        onOpenQuietHours = onOpenQuietHours,
        onOpenPerSimNotificationChannels = onOpenPerSimNotificationChannels,
    )
    settingsSectionHeaderItem(SettingsSectionGroup.PROMOTIONAL_CONTROLS)
    item(
        key = SettingsItemKeys.NP_DRILLDOWN_PROMO_OPT_OUTS,
        contentType = SettingsListContentType.DRILL_DOWN_CARD,
    ) {
        SettingsSubScreenDrillDownCard(
            title = stringResource(R.string.settings_promo_opt_outs_title),
            summary = summaries.promoOptOuts,
            testTag = SettingsTestTags.SETTINGS_DRILLDOWN_PROMO_OPT_OUTS,
            onClick = onOpenPromoOptOuts,
        )
    }
    settingsSectionHeaderItem(SettingsSectionGroup.DELIVERY_RELIABILITY)
    item(
        key = SettingsItemKeys.NP_DRILLDOWN_REPEAT_UNREAD_ALERTS,
        contentType = SettingsListContentType.DRILL_DOWN_CARD,
    ) {
        SettingsSubScreenDrillDownCard(
            title = stringResource(R.string.settings_repeat_unread_title),
            summary = summaries.repeatUnreadAlerts,
            testTag = SettingsTestTags.SETTINGS_DRILLDOWN_REPEAT_UNREAD_ALERTS,
            onClick = onOpenRepeatUnreadAlerts,
        )
    }
    item(
        key = SettingsItemKeys.NP_BATTERY_EXEMPTION,
        contentType = SettingsListContentType.BATTERY_EXEMPTION_CARD,
    ) {
        SettingsBatteryExemptionCard(
            status = uiState.batteryOptimizationStatus,
            selectedOemSkin = uiState.selectedOemSkin,
            onSelectOemSkin = onSelectOemSkin,
            onOpenBatteryOptimizationSettingsClick = onOpenBatteryOptimizationSettingsClick,
        )
    }
}

private fun LazyListScope.notificationsAlertsDrilldownItems(
    summaries: SettingsHubSummaryTexts,
    onOpenNotificationActionButtons: () -> Unit,
    onOpenQuietHours: () -> Unit,
    onOpenPerSimNotificationChannels: () -> Unit,
) {
    item(
        key = SettingsItemKeys.NP_DRILLDOWN_NOTIFICATION_ACTION_BUTTONS,
        contentType = SettingsListContentType.DRILL_DOWN_CARD,
    ) {
        SettingsSubScreenDrillDownCard(
            title = stringResource(R.string.settings_notification_actions_title),
            summary = summaries.notificationActionButtons,
            testTag = SettingsTestTags.SETTINGS_DRILLDOWN_NOTIFICATION_ACTION_BUTTONS,
            onClick = onOpenNotificationActionButtons,
        )
    }
    item(
        key = SettingsItemKeys.NP_DRILLDOWN_QUIET_HOURS,
        contentType = SettingsListContentType.DRILL_DOWN_CARD,
    ) {
        SettingsSubScreenDrillDownCard(
            title = stringResource(R.string.settings_quiet_hours_title),
            summary = summaries.quietHours,
            testTag = SettingsTestTags.SETTINGS_DRILLDOWN_QUIET_HOURS,
            onClick = onOpenQuietHours,
        )
    }
    item(
        key = SettingsItemKeys.NP_DRILLDOWN_PER_SIM_NOTIFICATION_CHANNELS,
        contentType = SettingsListContentType.DRILL_DOWN_CARD,
    ) {
        SettingsSubScreenDrillDownCard(
            title = stringResource(R.string.settings_notifications_per_sim_title),
            summary = summaries.perSimNotificationChannels,
            testTag = SettingsTestTags.SETTINGS_DRILLDOWN_PER_SIM_NOTIFICATION_CHANNELS,
            onClick = onOpenPerSimNotificationChannels,
        )
    }
}

@Suppress("LongParameterList")
internal fun LazyListScope.privacySecuritySubScreenItems(
    uiState: SettingsUiState,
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
    privacyDirectActionItems(
        recycleBinRetentionDays = uiState.retentionPreferences.recycleBin.days,
        onOpenVaultAndRecycleBinClick = onOpenVaultAndRecycleBinClick,
        onOpenSpamAndBlockedClick = onOpenSpamAndBlockedClick,
        onOpenAppLockClick = onOpenAppLockClick,
        onOpenAppIconDisguiseClick = onOpenAppIconDisguiseClick,
    )
    privacyDeviceHardeningItems(
        uiState = uiState,
        onToggleWholeAppFlagSecure = onToggleWholeAppFlagSecure,
        onSelectOtpClipboardAutoClearSeconds = onSelectOtpClipboardAutoClearSeconds,
        onToggleIncognitoKeyboard = onToggleIncognitoKeyboard,
    )
    privacyOptionalNoticeItems(
        uiState = uiState,
        onDismissRootWarning = onDismissRootWarning,
        onRequestContactsPermissionClick = onRequestContactsPermissionClick,
        onOpenContactsAppInfoClick = onOpenContactsAppInfoClick,
    )
}

private fun LazyListScope.drillDownActionItem(
    key: String,
    @StringRes titleRes: Int,
    @StringRes summaryRes: Int,
    testTag: String,
    onClick: (() -> Unit)?,
) {
    if (onClick == null) return
    item(key = key, contentType = SettingsListContentType.DRILL_DOWN_CARD) {
        SettingsSubScreenDrillDownCard(
            title = stringResource(titleRes),
            summary = stringResource(summaryRes),
            testTag = testTag,
            onClick = onClick,
        )
    }
}

private fun LazyListScope.privacyDirectActionItems(
    recycleBinRetentionDays: Int,
    onOpenVaultAndRecycleBinClick: (() -> Unit)?,
    onOpenSpamAndBlockedClick: (() -> Unit)?,
    onOpenAppLockClick: (() -> Unit)?,
    onOpenAppIconDisguiseClick: (() -> Unit)?,
) {
    val hasAnyDirectAction =
        onOpenVaultAndRecycleBinClick != null ||
            onOpenSpamAndBlockedClick != null ||
            onOpenAppLockClick != null ||
            onOpenAppIconDisguiseClick != null
    if (!hasAnyDirectAction) return
    settingsSectionHeaderItem(SettingsSectionGroup.VAULT_SPAM_ACCESS)
    if (onOpenVaultAndRecycleBinClick != null) {
        item(key = SettingsItemKeys.NP_VAULT_BIN, contentType = SettingsListContentType.DRILL_DOWN_CARD) {
            SettingsSubScreenDrillDownCard(
                title = stringResource(R.string.settings_vault_bin_card_title),
                summary = stringResource(R.string.settings_vault_bin_card_subtitle, recycleBinRetentionDays),
                testTag = "settings_open_vault_recycle_bin_button",
                onClick = onOpenVaultAndRecycleBinClick,
            )
        }
    }
    drillDownActionItem(
        key = SettingsItemKeys.NP_SPAM_AND_BLOCKED,
        titleRes = R.string.settings_spam_and_blocked_title,
        summaryRes = R.string.settings_spam_and_blocked_subtitle,
        testTag = SettingsTestTags.SETTINGS_OPEN_SPAM_AND_BLOCKED_BUTTON,
        onClick = onOpenSpamAndBlockedClick,
    )
    drillDownActionItem(
        key = SettingsItemKeys.NP_APP_LOCK,
        titleRes = R.string.settings_app_lock_title,
        summaryRes = R.string.settings_app_lock_subtitle,
        testTag = SettingsTestTags.SETTINGS_OPEN_APP_LOCK_BUTTON,
        onClick = onOpenAppLockClick,
    )
    drillDownActionItem(
        key = SettingsItemKeys.NP_APP_ICON_DISGUISE,
        titleRes = R.string.vault_icon_disguise_title,
        summaryRes = R.string.vault_icon_disguise_subtitle,
        testTag = SettingsTestTags.SETTINGS_OPEN_APP_ICON_DISGUISE_BUTTON,
        onClick = onOpenAppIconDisguiseClick,
    )
}

private fun LazyListScope.privacyDeviceHardeningItems(
    uiState: SettingsUiState,
    onToggleWholeAppFlagSecure: (Boolean) -> Unit,
    onSelectOtpClipboardAutoClearSeconds: (Int) -> Unit,
    onToggleIncognitoKeyboard: (Boolean) -> Unit,
) {
    settingsSectionHeaderItem(SettingsSectionGroup.DEVICE_HARDENING)
    item(
        key = SettingsItemKeys.NP_FLAG_SECURE,
        contentType = SettingsListContentType.TOGGLE_SETTING_CARD,
    ) {
        SettingsWholeAppFlagSecureCard(
            enabled = uiState.wholeAppFlagSecureEnabled,
            onToggle = onToggleWholeAppFlagSecure,
        )
    }
    item(
        key = SettingsItemKeys.NP_OTP_CLIPBOARD,
        contentType = SettingsListContentType.OTP_CLIPBOARD_CARD,
    ) {
        SettingsOtpClipboardAutoClearCard(
            selectedDelaySeconds = uiState.otpClipboardAutoClearSeconds,
            onSelectDelaySeconds = onSelectOtpClipboardAutoClearSeconds,
        )
    }
    item(
        key = SettingsItemKeys.NP_INCOGNITO_KEYBOARD,
        contentType = SettingsListContentType.TOGGLE_SETTING_CARD,
    ) {
        SettingsIncognitoKeyboardCard(
            enabled = uiState.incognitoKeyboardEnabled,
            onToggle = onToggleIncognitoKeyboard,
        )
    }
}

private fun LazyListScope.privacyOptionalNoticeItems(
    uiState: SettingsUiState,
    onDismissRootWarning: () -> Unit,
    onRequestContactsPermissionClick: () -> Unit,
    onOpenContactsAppInfoClick: () -> Unit,
) {
    val showRootWarning = uiState.rootTamperStatus.isRiskDetected && !uiState.isRootWarningDismissed
    val showContacts = !uiState.isContactsGranted
    if (!showRootWarning && !showContacts) return
    settingsSectionHeaderItem(SettingsSectionGroup.SECURITY_NOTICES)
    if (showRootWarning) {
        item(
            key = SettingsItemKeys.NP_ROOT_WARNING,
            contentType = SettingsListContentType.ROOT_WARNING_BANNER,
        ) {
            SettingsRootTamperWarningBanner(
                indicators = uiState.rootTamperStatus.indicators,
                onDismiss = onDismissRootWarning,
            )
        }
    }
    if (showContacts) {
        item(
            key = SettingsItemKeys.NP_CONTACTS,
            contentType = SettingsListContentType.CONTACTS_CARD,
        ) {
            SettingsContactsCard(
                hasRequestedContactsPermission = uiState.hasRequestedContactsPermission,
                onRequestContactsPermissionClick = onRequestContactsPermissionClick,
                onOpenContactsAppInfoClick = onOpenContactsAppInfoClick,
            )
        }
    }
}

private fun settingsTransferProgressTrailing(inProgress: Boolean): (@Composable () -> Unit)? =
    if (inProgress) {
        {
            AccessibleProgressIndicator(
                contentDescription = stringResource(R.string.settings_transfer_in_progress_cd),
                variant = AccessibleProgressIndicatorVariant.Circular,
                modifier =
                    Modifier
                        .size(18.dp)
                        .testTag(SettingsTestTags.SETTINGS_TRANSFER_PROGRESS_INDICATOR),
                strokeWidth = 2.dp,
            )
        }
    } else {
        null
    }

@Suppress("LongParameterList")
internal fun LazyListScope.backupStorageSubScreenItems(
    summaries: SettingsHubSummaryTexts,
    onOpenBackupClick: (() -> Unit)?,
    onOpenAutoDelete: () -> Unit,
    onExportSettingsAndRulesClick: (() -> Unit)? = null,
    onImportSettingsAndRulesClick: (() -> Unit)? = null,
    isSettingsRulesTransferInProgress: Boolean = false,
) {
    if (onOpenBackupClick != null) {
        item(
            key = SettingsItemKeys.BS_BACKUP_RESTORE,
            contentType = SettingsListContentType.DRILL_DOWN_CARD,
        ) {
            SettingsSubScreenDrillDownCard(
                title = stringResource(R.string.settings_backup_card_title),
                summary = stringResource(R.string.settings_backup_card_subtitle),
                testTag = SettingsTestTags.SETTINGS_OPEN_BACKUP_BUTTON,
                onClick = onOpenBackupClick,
            )
        }
    }
    val transferProgressTrailing = settingsTransferProgressTrailing(isSettingsRulesTransferInProgress)
    if (onExportSettingsAndRulesClick != null) {
        item(
            key = SettingsItemKeys.BS_EXPORT_SETTINGS_RULES,
            contentType = SettingsListContentType.DRILL_DOWN_CARD,
        ) {
            SettingsSubScreenDrillDownCard(
                title = stringResource(R.string.settings_export_settings_rules_title),
                summary = stringResource(R.string.settings_export_settings_rules_subtitle),
                testTag = SettingsTestTags.SETTINGS_EXPORT_SETTINGS_RULES_BUTTON,
                onClick = onExportSettingsAndRulesClick,
                enabled = !isSettingsRulesTransferInProgress,
                trailingContent = transferProgressTrailing,
            )
        }
    }
    if (onImportSettingsAndRulesClick != null) {
        item(
            key = SettingsItemKeys.BS_IMPORT_SETTINGS_RULES,
            contentType = SettingsListContentType.DRILL_DOWN_CARD,
        ) {
            SettingsSubScreenDrillDownCard(
                title = stringResource(R.string.settings_import_settings_rules_title),
                summary = stringResource(R.string.settings_import_settings_rules_subtitle),
                testTag = SettingsTestTags.SETTINGS_IMPORT_SETTINGS_RULES_BUTTON,
                onClick = onImportSettingsAndRulesClick,
                enabled = !isSettingsRulesTransferInProgress,
                trailingContent = transferProgressTrailing,
            )
        }
    }
    item(
        key = SettingsItemKeys.BS_DRILLDOWN_AUTO_DELETE,
        contentType = SettingsListContentType.DRILL_DOWN_CARD,
    ) {
        SettingsSubScreenDrillDownCard(
            title = stringResource(R.string.settings_auto_delete_title),
            summary = summaries.autoDelete,
            testTag = SettingsTestTags.SETTINGS_DRILLDOWN_AUTO_DELETE,
            onClick = onOpenAutoDelete,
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
    item(
        key = SettingsItemKeys.ADVANCED_DB_ENCRYPTION,
        contentType = SettingsListContentType.DB_ENCRYPTION_CARD,
    ) {
        SettingsDatabaseEncryptionCard(
            encryptionState = uiState.databaseEncryptionState,
            onRefreshStatus = onRefreshDatabaseEncryptionStatus,
            onRotateWrappingKeyClick = onRotateWrappingKeyClick,
            onRekeyDatabaseClick = onRekeySqlCipherDatabaseClick,
        )
    }
    item(
        key = SettingsItemKeys.ADVANCED_DATA_MANAGEMENT,
        contentType = SettingsListContentType.DATA_MANAGEMENT_CARD,
    ) {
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
    onOpenSmsParserTesterClick: (() -> Unit)? = null,
) {
    item(
        key = SettingsItemKeys.ABOUT_LEGAL,
        contentType = SettingsListContentType.ABOUT_LEGAL_CARD,
    ) {
        SettingsAboutAndLegalCard()
    }
    item(
        key = SettingsItemKeys.ABOUT_DIAGNOSTICS,
        contentType = SettingsListContentType.DIAGNOSTICS_CARD,
    ) {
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
            onOpenSmsParserTesterClick = onOpenSmsParserTesterClick,
        )
    }
    item(
        key = SettingsItemKeys.ABOUT_HELP_SUPPORT,
        contentType = SettingsListContentType.HELP_SUPPORT_CARD,
    ) {
        SettingsHelpAndSupportCard(
            onShareDiagnosticsClick = onShareDiagnosticsClick,
            showShareDiagnosticsButton = false,
        )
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
            SettingsSelectablePillRow(
                title = stringResource(R.string.settings_swipe_left_title),
                options = SwipeActionUiOption.entries,
                selectedOption = leftSwipeOption,
                labelFor = { it.localizedLabel() },
                tagFor = SettingsTestTags::leftSwipeUiOption,
                onSelect = onSelectLeftSwipeOption,
            )
            SettingsSelectablePillRow(
                title = stringResource(R.string.settings_swipe_right_title),
                options = SwipeActionUiOption.entries,
                selectedOption = rightSwipeOption,
                labelFor = { it.localizedLabel() },
                tagFor = SettingsTestTags::rightSwipeUiOption,
                onSelect = onSelectRightSwipeOption,
            )
        }
    }
}

@Composable
private fun SettingsConversationGesturesCard(
    doubleTapMessageAction: ConversationDoubleTapAction,
    onSelectDoubleTapMessageAction: (ConversationDoubleTapAction) -> Unit,
) {
    SettingsCardSurface(
        modifier = Modifier.testTag(SettingsTestTags.SETTINGS_CONVERSATION_GESTURES_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_conversation_gestures_title),
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.settings_conversation_gestures_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SettingsSelectablePillRow(
                title = stringResource(R.string.settings_double_tap_message_title),
                options = ConversationDoubleTapAction.entries,
                selectedOption = doubleTapMessageAction,
                labelFor = { stringResource(it.labelRes()) },
                tagFor = SettingsTestTags::doubleTapMessageActionOption,
                onSelect = onSelectDoubleTapMessageAction,
            )
            Text(
                text = stringResource(R.string.settings_double_tap_quick_react_sms_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(SettingsTestTags.SETTINGS_DOUBLE_TAP_QUICK_REACT_NOTE),
            )
        }
    }
}

@StringRes
internal fun ConversationDoubleTapAction.labelRes(): Int =
    when (this) {
        ConversationDoubleTapAction.OFF -> R.string.settings_double_tap_action_off
        ConversationDoubleTapAction.STAR -> R.string.settings_double_tap_action_star
        ConversationDoubleTapAction.COPY -> R.string.settings_double_tap_action_copy
        ConversationDoubleTapAction.QUICK_REACT -> R.string.settings_double_tap_action_quick_react
        ConversationDoubleTapAction.REPLY -> R.string.settings_double_tap_action_reply
    }
