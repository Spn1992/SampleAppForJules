package com.mysmsapp.privatesms.feature.settings

import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsNavigationCard
import com.mysmsapp.privatesms.core.designsystem.labelRes
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.notifications.NotificationActionSlotOption
import com.mysmsapp.privatesms.core.notifications.QuietHoursDeliveryMode
import java.time.ZoneId

internal enum class SettingsSubScreen(
    @StringRes val titleRes: Int,
) {
    HUB(R.string.settings_screen_title),
    APPEARANCE_INBOX(R.string.settings_section_appearance_inbox),
    MESSAGING_SIM(R.string.settings_section_messaging),
    NOTIFICATIONS(R.string.settings_section_notifications),
    PRIVACY_SECURITY(R.string.settings_section_privacy_security),
    BACKUP_STORAGE(R.string.settings_section_backup_storage),
    ADVANCED_MAINTENANCE(R.string.settings_section_advanced),
    ABOUT_SUPPORT(R.string.settings_section_about_support),
    AUTO_DELETE_CLEANUP(R.string.settings_auto_delete_title),
    SMART_SORTING_RULES(R.string.settings_smart_sorting_title),
    SMS_SIGNATURES(R.string.settings_sms_signature_title),
    QUICK_REPLIES(R.string.settings_quick_replies_title),
    AUTO_REPLY(R.string.settings_auto_reply_title),
    REPEAT_UNREAD_ALERTS(R.string.settings_repeat_unread_title),
    NOTIFICATION_ACTION_BUTTONS(R.string.settings_notification_actions_title),
    QUIET_HOURS(R.string.settings_quiet_hours_title),
    PER_SIM_NOTIFICATION_CHANNELS(R.string.settings_notifications_per_sim_title),
    PROMO_OPT_OUTS(R.string.settings_promo_opt_outs_title),
}

internal fun SettingsSubScreen.defaultParent(): SettingsSubScreen =
    when (this) {
        SettingsSubScreen.HUB -> SettingsSubScreen.HUB
        SettingsSubScreen.APPEARANCE_INBOX,
        SettingsSubScreen.MESSAGING_SIM,
        SettingsSubScreen.NOTIFICATIONS,
        SettingsSubScreen.PRIVACY_SECURITY,
        SettingsSubScreen.BACKUP_STORAGE,
        SettingsSubScreen.ADVANCED_MAINTENANCE,
        SettingsSubScreen.ABOUT_SUPPORT,
        -> SettingsSubScreen.HUB
        SettingsSubScreen.SMART_SORTING_RULES -> SettingsSubScreen.APPEARANCE_INBOX
        SettingsSubScreen.SMS_SIGNATURES,
        SettingsSubScreen.QUICK_REPLIES,
        SettingsSubScreen.AUTO_REPLY,
        -> SettingsSubScreen.MESSAGING_SIM
        SettingsSubScreen.REPEAT_UNREAD_ALERTS,
        SettingsSubScreen.NOTIFICATION_ACTION_BUTTONS,
        SettingsSubScreen.QUIET_HOURS,
        SettingsSubScreen.PER_SIM_NOTIFICATION_CHANNELS,
        SettingsSubScreen.PROMO_OPT_OUTS,
        -> SettingsSubScreen.NOTIFICATIONS
        SettingsSubScreen.AUTO_DELETE_CLEANUP -> SettingsSubScreen.BACKUP_STORAGE
    }

@Composable
internal fun SettingsSubScreen.titleText(): String = stringResource(titleRes)

@Composable
internal fun SettingsHubCategoryCard(
    title: String,
    summary: String,
    icon: ImageVector,
    cardTestTag: String,
    headingTestTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailingContent: (@Composable () -> Unit)? = null,
) {
    val openCd = stringResource(R.string.settings_hub_open_chevron_cd, title)
    PrivateSmsNavigationCard(
        title = title,
        summary = summary,
        onClickLabel = openCd,
        onClick = onClick,
        modifier = modifier.testTag(cardTestTag),
        leadingIcon = icon,
        titleModifier = Modifier.testTag(headingTestTag),
        titleStyle = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        shape = MaterialTheme.shapes.large,
        minHeight = 68.dp,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        trailingContent = trailingContent,
    )
}

@Composable
internal fun SettingsSubScreenDrillDownCard(
    title: String,
    summary: String,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    trailingContent: (@Composable () -> Unit)? = null,
) {
    val openCd = stringResource(R.string.settings_hub_open_chevron_cd, title)
    val cardCd = stringResource(R.string.settings_subscreen_drilldown_cd_format, title, summary)
    PrivateSmsNavigationCard(
        title = title,
        summary = summary,
        onClickLabel = openCd,
        onClick = onClick,
        modifier = modifier.testTag(testTag),
        enabled = enabled,
        titleStyle = MaterialTheme.typography.titleMedium,
        shape = MaterialTheme.shapes.large,
        minHeight = 60.dp,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        contentDescription = cardCd,
        trailingContent = trailingContent,
    )
}

internal data class SettingsSearchResultItem(
    val key: String,
    val title: String,
    val categoryTitle: String,
    val targetSubScreen: SettingsSubScreen,
    val directAction: (() -> Unit)? = null,
    val targetItemKey: String? = null,
)

private val MessagingShortcutsCount: Int =
    SettingsItemRegistry.entries.count { entry ->
        entry.hostSubScreen == SettingsSubScreen.MESSAGING_SIM &&
            entry.searchTargetSubScreen != SettingsSubScreen.MESSAGING_SIM
    }

@Composable
internal fun buildSettingsSearchResults(
    visibility: SettingsSearchVisibility,
    onOpenAppLockClick: (() -> Unit)?,
    onOpenVaultAndRecycleBinClick: (() -> Unit)?,
    onOpenSpamAndBlockedClick: (() -> Unit)?,
    onOpenBackupClick: (() -> Unit)?,
    onOpenAppIconDisguiseClick: (() -> Unit)? = null,
): List<SettingsSearchResultItem> {
    val configuration = LocalConfiguration.current
    val resources = LocalResources.current
    return remember(
        configuration,
        resources,
        visibility,
        onOpenAppLockClick,
        onOpenVaultAndRecycleBinClick,
        onOpenSpamAndBlockedClick,
        onOpenBackupClick,
        onOpenAppIconDisguiseClick,
    ) {
        SettingsItemRegistry.entries
            .filter { entry -> visibility.isMatched(entry.itemKey) }
            .map { entry ->
                val directAction =
                    when (entry.directAction) {
                        SettingsDirectAction.APP_LOCK -> onOpenAppLockClick
                        SettingsDirectAction.APP_ICON_DISGUISE -> onOpenAppIconDisguiseClick
                        SettingsDirectAction.VAULT_AND_BIN -> onOpenVaultAndRecycleBinClick
                        SettingsDirectAction.SPAM_AND_BLOCKED -> onOpenSpamAndBlockedClick
                        SettingsDirectAction.BACKUP -> onOpenBackupClick
                        null -> null
                    }
                SettingsSearchResultItem(
                    key = entry.searchKey,
                    title = resources.getString(entry.titleRes),
                    categoryTitle = resources.getString(entry.hostSubScreen.titleRes),
                    targetSubScreen = entry.searchTargetSubScreen,
                    directAction = directAction,
                    targetItemKey = entry.searchTargetItemKey,
                )
            }
    }
}

@Composable
internal fun SettingsHubSummaries(
    uiState: SettingsUiState,
    nowEpochMillis: Long = remember(uiState.awayModeSettings) { System.currentTimeMillis() },
    zoneId: ZoneId = ZoneId.systemDefault(),
): SettingsHubSummaryTexts {
    val configuration = LocalConfiguration.current
    val resources = LocalResources.current
    val locale = LocalLocale.current.platformLocale

    return remember(configuration, resources, locale, uiState, nowEpochMillis, zoneId) {
        val themeLabel =
            when (uiState.themePreference) {
                ThemePreference.SYSTEM -> resources.getString(R.string.settings_appearance_mode_system)
                ThemePreference.LIGHT -> resources.getString(R.string.settings_appearance_mode_light)
                ThemePreference.DARK -> resources.getString(R.string.settings_appearance_mode_dark)
                ThemePreference.AMOLED -> resources.getString(R.string.settings_appearance_mode_amoled)
            }
        val fontSizeLabel = resources.getString(uiState.chatFontSize.labelRes())
        val tabLabel = resources.getString(uiState.defaultInboxTab.labelRes())
        val onLabel = resources.getString(R.string.settings_hub_status_on)
        val offLabel = resources.getString(R.string.settings_hub_status_off)
        val versionDisplay =
            uiState.appVersionLabel.ifBlank {
                resources.getString(R.string.settings_summary_version_unknown)
            }
        val totalRules = uiState.savedMoveRules.size + uiState.savedKeywordRules.size
        val rulesCountLabel =
            resources.getQuantityString(R.plurals.settings_rules_count, totalRules, totalRules)
        val customFoldersCountLabel =
            resources.getQuantityString(
                R.plurals.settings_custom_folders_count,
                uiState.customFolders.size,
                uiState.customFolders.size,
            )
        val messagingShortcutsLabel =
            resources.getQuantityString(
                R.plurals.settings_hub_shortcuts_count,
                MessagingShortcutsCount,
                MessagingShortcutsCount,
            )
        val quietHoursSummary = quietHoursSummaryText(uiState = uiState, resources = resources)
        val recycleBinDaysLabel =
            resources.getQuantityString(
                R.plurals.settings_recycle_bin_days_count,
                uiState.retentionPreferences.recycleBin.days,
                uiState.retentionPreferences.recycleBin.days,
            )
        val otpRetentionLabel = resources.getString(uiState.retentionPreferences.otp.labelRes())
        val promotionsRetentionLabel =
            resources.getString(uiState.retentionPreferences.promotions.labelRes())

        SettingsHubSummaryTexts(
            appearanceInbox =
                resources.getString(
                    R.string.settings_hub_appearance_inbox_summary_format,
                    themeLabel,
                    fontSizeLabel,
                    tabLabel,
                    rulesCountLabel,
                ),
            messagingSim =
                resources.getString(
                    R.string.settings_hub_messaging_sim_summary_format,
                    if (uiState.smsDeliveryReportsEnabled) onLabel else offLabel,
                    if (uiState.askSimEveryTimeEnabled) onLabel else offLabel,
                    messagingShortcutsLabel,
                ),
            notifications =
                resources.getString(
                    R.string.settings_hub_notifications_summary_format,
                    if (uiState.isNotificationsGranted) onLabel else offLabel,
                    quietHoursSummary,
                ),
            privacySecurity =
                resources.getString(
                    R.string.settings_hub_privacy_security_summary_format,
                    if (uiState.wholeAppFlagSecureEnabled) onLabel else offLabel,
                    if (uiState.incognitoKeyboardEnabled) onLabel else offLabel,
                ),
            backupStorage =
                resources.getString(
                    R.string.settings_hub_backup_summary_format,
                    otpRetentionLabel,
                    recycleBinDaysLabel,
                ),
            advanced = resources.getString(R.string.settings_hub_advanced_summary),
            aboutSupport = resources.getString(R.string.settings_hub_about_summary_format, versionDisplay),
            smsSignatures =
                if (uiState.isSmsSignatureEnabled) {
                    resources.getString(R.string.settings_subscreen_sms_signatures_summary_on)
                } else {
                    resources.getString(R.string.settings_subscreen_sms_signatures_summary_off)
                },
            quickReplies =
                resources.getQuantityString(
                    R.plurals.settings_quick_replies_count_format,
                    uiState.quickReplyTemplates.size,
                    uiState.quickReplyTemplates.size,
                ),
            autoReply =
                awayModeSummaryText(
                    settings = uiState.awayModeSettings,
                    nowEpochMillis = nowEpochMillis,
                    zoneId = zoneId,
                    resources = resources,
                    locale = locale,
                ),
            autoDelete =
                resources.getString(
                    R.string.settings_subscreen_auto_delete_summary_format,
                    otpRetentionLabel,
                    promotionsRetentionLabel,
                ),
            smartSorting =
                resources.getString(
                    R.string.settings_subscreen_smart_sorting_summary_plural_format,
                    rulesCountLabel,
                    customFoldersCountLabel,
                ),
            repeatUnreadAlerts = repeatUnreadAlertsSummaryText(uiState = uiState, resources = resources),
            notificationActionButtons =
                notificationActionButtonsSummaryText(uiState = uiState, resources = resources),
            quietHours = quietHoursSummary,
            perSimNotificationChannels =
                perSimNotificationChannelsSummaryText(uiState = uiState, resources = resources),
            promoOptOuts = promoOptOutsSummaryText(uiState = uiState, resources = resources),
        )
    }
}

private fun repeatUnreadAlertsSummaryText(
    uiState: SettingsUiState,
    resources: Resources,
): String =
    if (uiState.repeatUnreadIntervalMinutes <= 0) {
        resources.getString(R.string.settings_subscreen_repeat_unread_summary_off)
    } else {
        val intervalLabel =
            resources.getQuantityString(
                R.plurals.settings_repeat_unread_interval_minutes_option,
                uiState.repeatUnreadIntervalMinutes,
                uiState.repeatUnreadIntervalMinutes,
            )
        resources.getString(
            R.string.settings_subscreen_repeat_unread_summary_on_format,
            intervalLabel,
            uiState.repeatUnreadMaxCount,
        )
    }

private fun notificationActionButtonsSummaryText(
    uiState: SettingsUiState,
    resources: Resources,
): String {
    val normalized = uiState.notificationActionSlots.normalize()
    val activeLabels =
        normalized.orderedSlots
            .filter { it != NotificationActionSlotOption.NONE }
            .map { resources.getString(it.labelRes()) }
    val privacyMode = uiState.notificationPreviewPrivacyMode
    if (activeLabels.isEmpty()) {
        return if (privacyMode.hidesMessageContent) {
            resources.getString(
                R.string.settings_subscreen_notification_actions_summary_paused_empty_format,
                resources.getString(privacyMode.labelRes()),
            )
        } else {
            resources.getString(R.string.settings_notification_actions_preview_no_actions)
        }
    }
    val separator = resources.getString(R.string.settings_subscreen_notification_actions_separator)
    val actionsList = activeLabels.joinToString(separator = separator)
    val configuredSummary =
        when {
            normalized.hasMuteAction && normalized.hasSnoozeAction ->
                resources.getString(
                    R.string.settings_subscreen_notification_actions_summary_with_mute_and_snooze_format,
                    actionsList,
                    resources.getString(normalized.defaultMuteDuration.labelRes()),
                    resources.getString(normalized.defaultSnoozeDuration.labelRes()),
                )
            normalized.hasMuteAction ->
                resources.getString(
                    R.string.settings_subscreen_notification_actions_summary_with_mute_format,
                    actionsList,
                    resources.getString(normalized.defaultMuteDuration.labelRes()),
                )
            normalized.hasSnoozeAction ->
                resources.getString(
                    R.string.settings_subscreen_notification_actions_summary_with_snooze_format,
                    actionsList,
                    resources.getString(normalized.defaultSnoozeDuration.labelRes()),
                )
            else -> actionsList
        }
    return if (privacyMode.hidesMessageContent) {
        resources.getString(
            R.string.settings_subscreen_notification_actions_summary_paused_format,
            resources.getString(privacyMode.labelRes()),
            configuredSummary,
        )
    } else {
        configuredSummary
    }
}

private fun quietHoursSummaryText(
    uiState: SettingsUiState,
    resources: Resources,
): String {
    val config = uiState.quietHoursConfig
    if (!config.enabled) {
        return resources.getString(R.string.settings_subscreen_quiet_hours_summary_off)
    }
    val modeLabel =
        resources.getString(
            if (config.deliveryMode == QuietHoursDeliveryMode.SUPPRESS) {
                R.string.settings_quiet_hours_mode_suppress_title
            } else {
                R.string.settings_quiet_hours_mode_silent_title
            },
        )
    return resources.getString(
        R.string.settings_quiet_hours_summary_active_format,
        formatMinuteOfDay(config.startMinutesOfDay),
        formatMinuteOfDay(config.endMinutesOfDay),
        modeLabel,
    )
}

private fun perSimNotificationChannelsSummaryText(
    uiState: SettingsUiState,
    resources: Resources,
): String =
    when {
        !uiState.perSimNotificationChannelsEnabled ->
            resources.getString(R.string.settings_subscreen_per_sim_channels_summary_off)
        uiState.simNotificationChannels.isEmpty() ->
            resources.getString(R.string.settings_subscreen_per_sim_channels_summary_on_empty)
        else ->
            resources.getQuantityString(
                R.plurals.settings_subscreen_per_sim_channels_summary_on_count,
                uiState.simNotificationChannels.size,
                uiState.simNotificationChannels.size,
            )
    }

internal data class SettingsHubSummaryTexts(
    val appearanceInbox: String,
    val messagingSim: String,
    val notifications: String,
    val privacySecurity: String,
    val backupStorage: String,
    val advanced: String,
    val aboutSupport: String,
    val smsSignatures: String,
    val quickReplies: String,
    val autoReply: String,
    val autoDelete: String,
    val smartSorting: String,
    val repeatUnreadAlerts: String = "",
    val notificationActionButtons: String = "",
    val quietHours: String = "",
    val perSimNotificationChannels: String = "",
    val promoOptOuts: String = "",
)
