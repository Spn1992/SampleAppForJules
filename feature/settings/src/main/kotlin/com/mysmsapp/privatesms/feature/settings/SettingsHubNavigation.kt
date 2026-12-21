package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference

internal enum class SettingsSubScreen {
    HUB,
    MESSAGING_APPEARANCE,
    NOTIFICATIONS_PRIVACY,
    BACKUP_STORAGE,
    ADVANCED_MAINTENANCE,
    ABOUT_SUPPORT,
    AUTO_DELETE_CLEANUP,
    SMART_SORTING_RULES,
    SMS_SIGNATURES,
    QUICK_REPLIES,
    AUTO_REPLY,
}

internal fun SettingsSubScreen.defaultParent(): SettingsSubScreen =
    when (this) {
        SettingsSubScreen.HUB -> SettingsSubScreen.HUB
        SettingsSubScreen.MESSAGING_APPEARANCE,
        SettingsSubScreen.NOTIFICATIONS_PRIVACY,
        SettingsSubScreen.BACKUP_STORAGE,
        SettingsSubScreen.ADVANCED_MAINTENANCE,
        SettingsSubScreen.ABOUT_SUPPORT,
        -> SettingsSubScreen.HUB
        SettingsSubScreen.SMS_SIGNATURES,
        SettingsSubScreen.QUICK_REPLIES,
        SettingsSubScreen.AUTO_REPLY,
        -> SettingsSubScreen.MESSAGING_APPEARANCE
        SettingsSubScreen.AUTO_DELETE_CLEANUP,
        SettingsSubScreen.SMART_SORTING_RULES,
        -> SettingsSubScreen.BACKUP_STORAGE
    }

@Composable
internal fun SettingsSubScreen.titleText(): String =
    when (this) {
        SettingsSubScreen.HUB -> stringResource(R.string.settings_screen_title)
        SettingsSubScreen.MESSAGING_APPEARANCE -> stringResource(R.string.settings_section_messaging)
        SettingsSubScreen.NOTIFICATIONS_PRIVACY -> stringResource(R.string.settings_section_notifications_privacy)
        SettingsSubScreen.BACKUP_STORAGE -> stringResource(R.string.settings_section_backup_storage)
        SettingsSubScreen.ADVANCED_MAINTENANCE -> stringResource(R.string.settings_section_advanced)
        SettingsSubScreen.ABOUT_SUPPORT -> stringResource(R.string.settings_section_about_support)
        SettingsSubScreen.AUTO_DELETE_CLEANUP -> stringResource(R.string.settings_auto_delete_title)
        SettingsSubScreen.SMART_SORTING_RULES -> stringResource(R.string.settings_smart_sorting_title)
        SettingsSubScreen.SMS_SIGNATURES -> stringResource(R.string.settings_sms_signature_title)
        SettingsSubScreen.QUICK_REPLIES -> stringResource(R.string.settings_quick_replies_title)
        SettingsSubScreen.AUTO_REPLY -> stringResource(R.string.settings_auto_reply_title)
    }

@Composable
internal fun SettingsHubCategoryCard(
    title: String,
    summary: String,
    icon: ImageVector,
    cardTestTag: String,
    headingTestTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val openCd = stringResource(R.string.settings_hub_open_chevron_cd, title)
    val extended = LocalPrivateSmsExtendedColors.current
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(cardTestTag)
                .clickable(
                    role = Role.Button,
                    onClickLabel = openCd,
                    onClick = onClick,
                ),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, extended.cardBorder),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 68.dp)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = title,
                    modifier =
                        Modifier
                            .testTag(headingTestTag)
                            .semantics { heading() },
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun SettingsSubScreenDrillDownCard(
    title: String,
    summary: String,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val openCd = stringResource(R.string.settings_hub_open_chevron_cd, title)
    val cardCd = stringResource(R.string.settings_subscreen_drilldown_cd_format, title, summary)
    val extended = LocalPrivateSmsExtendedColors.current
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(testTag)
                .semantics { contentDescription = cardCd }
                .clickable(
                    role = Role.Button,
                    onClickLabel = openCd,
                    onClick = onClick,
                ),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, extended.cardBorder),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 60.dp)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier.weight(1f).padding(end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = title,
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

internal data class SettingsSearchResultItem(
    val key: String,
    val title: String,
    val categoryTitle: String,
    val targetSubScreen: SettingsSubScreen,
    val directAction: (() -> Unit)? = null,
    val targetItemKey: String? = null,
)

@Composable
@Suppress("LongMethod", "CyclomaticComplexMethod")
internal fun buildSettingsSearchResults(
    visibility: SettingsSearchVisibility,
    onOpenAppLockClick: (() -> Unit)?,
    onOpenVaultAndRecycleBinClick: (() -> Unit)?,
    onOpenSpamAndBlockedClick: (() -> Unit)?,
    onOpenBackupClick: (() -> Unit)?,
): List<SettingsSearchResultItem> {
    val messagingCat = stringResource(R.string.settings_section_messaging)
    val notificationsCat = stringResource(R.string.settings_section_notifications_privacy)
    val backupCat = stringResource(R.string.settings_section_backup_storage)
    val advancedCat = stringResource(R.string.settings_section_advanced)
    val aboutCat = stringResource(R.string.settings_section_about_support)

    return buildList {
        if (visibility.showDefaultSms) {
            add(
                SettingsSearchResultItem(
                    key = "default_sms",
                    title = stringResource(R.string.settings_default_sms_active_title),
                    categoryTitle = messagingCat,
                    targetSubScreen = SettingsSubScreen.MESSAGING_APPEARANCE,
                    targetItemKey = "msg_default_sms",
                ),
            )
        }
        if (visibility.showAppearance) {
            add(
                SettingsSearchResultItem(
                    key = "appearance",
                    title = stringResource(R.string.settings_appearance_title),
                    categoryTitle = messagingCat,
                    targetSubScreen = SettingsSubScreen.MESSAGING_APPEARANCE,
                    targetItemKey = "msg_appearance",
                ),
            )
        }
        if (visibility.showSwipeGestures) {
            add(
                SettingsSearchResultItem(
                    key = "swipe_gestures",
                    title = stringResource(R.string.settings_swipe_gestures_title),
                    categoryTitle = messagingCat,
                    targetSubScreen = SettingsSubScreen.MESSAGING_APPEARANCE,
                    targetItemKey = "msg_swipe_gestures",
                ),
            )
        }
        if (visibility.showDefaultTab) {
            add(
                SettingsSearchResultItem(
                    key = "default_tab",
                    title = stringResource(R.string.settings_default_tab_title),
                    categoryTitle = messagingCat,
                    targetSubScreen = SettingsSubScreen.MESSAGING_APPEARANCE,
                    targetItemKey = "msg_default_tab",
                ),
            )
        }
        if (visibility.showInboxExperience) {
            add(
                SettingsSearchResultItem(
                    key = "inbox_experience",
                    title = stringResource(R.string.settings_inbox_experience_title),
                    categoryTitle = messagingCat,
                    targetSubScreen = SettingsSubScreen.MESSAGING_APPEARANCE,
                    targetItemKey = "msg_inbox_experience",
                ),
            )
        }
        if (visibility.showDeliveryReports) {
            add(
                SettingsSearchResultItem(
                    key = "delivery_reports",
                    title = stringResource(R.string.settings_delivery_reports_title),
                    categoryTitle = messagingCat,
                    targetSubScreen = SettingsSubScreen.MESSAGING_APPEARANCE,
                    targetItemKey = "msg_delivery_reports",
                ),
            )
        }
        if (visibility.showSimpleCharacters) {
            add(
                SettingsSearchResultItem(
                    key = "simple_characters",
                    title = stringResource(R.string.settings_simple_characters_title),
                    categoryTitle = messagingCat,
                    targetSubScreen = SettingsSubScreen.MESSAGING_APPEARANCE,
                    targetItemKey = "msg_simple_characters",
                ),
            )
        }
        if (visibility.showLongSmsToMms) {
            add(
                SettingsSearchResultItem(
                    key = "long_sms_to_mms",
                    title = stringResource(R.string.settings_long_sms_to_mms_title),
                    categoryTitle = messagingCat,
                    targetSubScreen = SettingsSubScreen.MESSAGING_APPEARANCE,
                    targetItemKey = "msg_long_sms_to_mms",
                ),
            )
        }
        if (visibility.showSmsSendDelay) {
            add(
                SettingsSearchResultItem(
                    key = "sms_send_delay",
                    title = stringResource(R.string.settings_sms_send_delay_title),
                    categoryTitle = messagingCat,
                    targetSubScreen = SettingsSubScreen.MESSAGING_APPEARANCE,
                    targetItemKey = "msg_sms_send_delay",
                ),
            )
        }
        if (visibility.showMmsAutoDownload) {
            add(
                SettingsSearchResultItem(
                    key = "mms_auto_download",
                    title = stringResource(R.string.settings_mms_card_title),
                    categoryTitle = messagingCat,
                    targetSubScreen = SettingsSubScreen.MESSAGING_APPEARANCE,
                    targetItemKey = "msg_mms_auto_download",
                ),
            )
        }
        if (visibility.showSmsSignature) {
            add(
                SettingsSearchResultItem(
                    key = "sms_signature",
                    title = stringResource(R.string.settings_sms_signature_title),
                    categoryTitle = messagingCat,
                    targetSubScreen = SettingsSubScreen.SMS_SIGNATURES,
                ),
            )
        }
        if (visibility.showQuickReplies) {
            add(
                SettingsSearchResultItem(
                    key = "quick_replies",
                    title = stringResource(R.string.settings_quick_replies_title),
                    categoryTitle = messagingCat,
                    targetSubScreen = SettingsSubScreen.QUICK_REPLIES,
                ),
            )
        }
        if (visibility.showAutoReply) {
            add(
                SettingsSearchResultItem(
                    key = "auto_reply",
                    title = stringResource(R.string.settings_auto_reply_title),
                    categoryTitle = messagingCat,
                    targetSubScreen = SettingsSubScreen.AUTO_REPLY,
                ),
            )
        }
        if (visibility.showNotifications) {
            add(
                SettingsSearchResultItem(
                    key = "notifications",
                    title = stringResource(R.string.settings_notifications_title),
                    categoryTitle = notificationsCat,
                    targetSubScreen = SettingsSubScreen.NOTIFICATIONS_PRIVACY,
                    targetItemKey = "np_notifications",
                ),
            )
        }
        if (visibility.showBatteryExemption) {
            add(
                SettingsSearchResultItem(
                    key = "battery_exemption",
                    title = stringResource(R.string.settings_battery_exemption_title),
                    categoryTitle = notificationsCat,
                    targetSubScreen = SettingsSubScreen.NOTIFICATIONS_PRIVACY,
                    targetItemKey = "np_battery_exemption",
                ),
            )
        }
        if (visibility.showContacts) {
            add(
                SettingsSearchResultItem(
                    key = "contacts",
                    title = stringResource(R.string.settings_contacts_title),
                    categoryTitle = notificationsCat,
                    targetSubScreen = SettingsSubScreen.NOTIFICATIONS_PRIVACY,
                    targetItemKey = "np_contacts",
                ),
            )
        }
        if (visibility.showRootWarning) {
            add(
                SettingsSearchResultItem(
                    key = "root_warning",
                    title = stringResource(R.string.settings_root_warning_title),
                    categoryTitle = notificationsCat,
                    targetSubScreen = SettingsSubScreen.NOTIFICATIONS_PRIVACY,
                    targetItemKey = "np_root_warning",
                ),
            )
        }
        if (visibility.showFlagSecure) {
            add(
                SettingsSearchResultItem(
                    key = "flag_secure",
                    title = stringResource(R.string.settings_whole_app_flag_secure_title),
                    categoryTitle = notificationsCat,
                    targetSubScreen = SettingsSubScreen.NOTIFICATIONS_PRIVACY,
                    targetItemKey = "np_flag_secure",
                ),
            )
        }
        if (visibility.showOtpClipboard) {
            add(
                SettingsSearchResultItem(
                    key = "otp_clipboard",
                    title = stringResource(R.string.settings_otp_clipboard_title),
                    categoryTitle = notificationsCat,
                    targetSubScreen = SettingsSubScreen.NOTIFICATIONS_PRIVACY,
                    targetItemKey = "np_otp_clipboard",
                ),
            )
        }
        if (visibility.showAppLock) {
            add(
                SettingsSearchResultItem(
                    key = "app_lock",
                    title = stringResource(R.string.settings_app_lock_title),
                    categoryTitle = notificationsCat,
                    targetSubScreen = SettingsSubScreen.NOTIFICATIONS_PRIVACY,
                    directAction = onOpenAppLockClick,
                ),
            )
        }
        if (visibility.showVaultAndBin) {
            add(
                SettingsSearchResultItem(
                    key = "vault_and_bin",
                    title = stringResource(R.string.settings_vault_bin_card_title),
                    categoryTitle = notificationsCat,
                    targetSubScreen = SettingsSubScreen.NOTIFICATIONS_PRIVACY,
                    directAction = onOpenVaultAndRecycleBinClick,
                ),
            )
        }
        if (visibility.showSpamAndBlocked) {
            add(
                SettingsSearchResultItem(
                    key = "spam_and_blocked",
                    title = stringResource(R.string.settings_spam_and_blocked_title),
                    categoryTitle = notificationsCat,
                    targetSubScreen = SettingsSubScreen.NOTIFICATIONS_PRIVACY,
                    directAction = onOpenSpamAndBlockedClick,
                ),
            )
        }
        if (visibility.showBackup) {
            add(
                SettingsSearchResultItem(
                    key = "backup",
                    title = stringResource(R.string.settings_backup_card_title),
                    categoryTitle = backupCat,
                    targetSubScreen = SettingsSubScreen.BACKUP_STORAGE,
                    directAction = onOpenBackupClick,
                ),
            )
        }
        if (visibility.showAutoDelete) {
            add(
                SettingsSearchResultItem(
                    key = "auto_delete",
                    title = stringResource(R.string.settings_auto_delete_title),
                    categoryTitle = backupCat,
                    targetSubScreen = SettingsSubScreen.AUTO_DELETE_CLEANUP,
                ),
            )
        }
        if (visibility.showSmartSorting) {
            add(
                SettingsSearchResultItem(
                    key = "smart_sorting",
                    title = stringResource(R.string.settings_smart_sorting_title),
                    categoryTitle = backupCat,
                    targetSubScreen = SettingsSubScreen.SMART_SORTING_RULES,
                ),
            )
        }
        if (visibility.showDbEncryption) {
            add(
                SettingsSearchResultItem(
                    key = "db_encryption",
                    title = stringResource(R.string.settings_db_encryption_title),
                    categoryTitle = advancedCat,
                    targetSubScreen = SettingsSubScreen.ADVANCED_MAINTENANCE,
                    targetItemKey = "advanced_db_encryption",
                ),
            )
        }
        if (visibility.showDataManagement) {
            add(
                SettingsSearchResultItem(
                    key = "data_management",
                    title = stringResource(R.string.settings_data_management_title),
                    categoryTitle = advancedCat,
                    targetSubScreen = SettingsSubScreen.ADVANCED_MAINTENANCE,
                    targetItemKey = "advanced_data_management",
                ),
            )
        }
        if (visibility.showAboutLegal) {
            add(
                SettingsSearchResultItem(
                    key = "about_legal",
                    title = stringResource(R.string.settings_about_legal_title),
                    categoryTitle = aboutCat,
                    targetSubScreen = SettingsSubScreen.ABOUT_SUPPORT,
                    targetItemKey = "about_legal",
                ),
            )
        }
        if (visibility.showInstallSummary) {
            add(
                SettingsSearchResultItem(
                    key = "install_summary",
                    title = stringResource(R.string.settings_summary_title),
                    categoryTitle = aboutCat,
                    targetSubScreen = SettingsSubScreen.ABOUT_SUPPORT,
                    targetItemKey = "about_diagnostics",
                ),
            )
        }
        if (visibility.showHelpSupport) {
            add(
                SettingsSearchResultItem(
                    key = "help_support",
                    title = stringResource(R.string.settings_help_title),
                    categoryTitle = aboutCat,
                    targetSubScreen = SettingsSubScreen.ABOUT_SUPPORT,
                    targetItemKey = "about_help_support",
                ),
            )
        }
    }
}

@Composable
internal fun SettingsHubSummaries(uiState: SettingsUiState): SettingsHubSummaryTexts {
    val themeLabel =
        when (uiState.themePreference) {
            ThemePreference.SYSTEM -> stringResource(R.string.settings_appearance_mode_system)
            ThemePreference.LIGHT -> stringResource(R.string.settings_appearance_mode_light)
            ThemePreference.DARK -> stringResource(R.string.settings_appearance_mode_dark)
            ThemePreference.AMOLED -> stringResource(R.string.settings_appearance_mode_amoled)
        }
    val fontSizeLabel =
        when (uiState.chatFontSize) {
            ChatFontSizeOption.SMALL -> stringResource(R.string.settings_chat_font_size_small)
            ChatFontSizeOption.NORMAL -> stringResource(R.string.settings_chat_font_size_normal)
            ChatFontSizeOption.LARGE -> stringResource(R.string.settings_chat_font_size_large)
            ChatFontSizeOption.EXTRA_LARGE -> stringResource(R.string.settings_chat_font_size_extra_large)
        }
    val tabLabel = uiState.defaultInboxTab.label
    val onLabel = stringResource(R.string.settings_hub_status_on)
    val offLabel = stringResource(R.string.settings_hub_status_off)
    val versionDisplay =
        uiState.appVersionLabel.ifBlank {
            stringResource(R.string.settings_summary_version_unknown)
        }
    val totalRules = uiState.savedMoveRules.size + uiState.savedKeywordRules.size
    val rulesCountLabel = pluralStringResource(R.plurals.settings_rules_count, totalRules, totalRules)
    val customFoldersCountLabel =
        pluralStringResource(
            R.plurals.settings_custom_folders_count,
            uiState.customFolders.size,
            uiState.customFolders.size,
        )

    return SettingsHubSummaryTexts(
        messaging =
            stringResource(
                R.string.settings_hub_messaging_summary_format,
                themeLabel,
                fontSizeLabel,
                tabLabel,
            ),
        notificationsPrivacy =
            stringResource(
                R.string.settings_hub_notifications_summary_format,
                if (uiState.isNotificationsGranted) onLabel else offLabel,
                if (uiState.wholeAppFlagSecureEnabled) onLabel else offLabel,
            ),
        backupStorage =
            stringResource(
                R.string.settings_hub_backup_summary_plural_format,
                uiState.retentionPreferences.otp.label,
                rulesCountLabel,
            ),
        advanced = stringResource(R.string.settings_hub_advanced_summary),
        aboutSupport = stringResource(R.string.settings_hub_about_summary_format, versionDisplay),
        smsSignatures =
            if (uiState.isSmsSignatureEnabled) {
                stringResource(R.string.settings_subscreen_sms_signatures_summary_on)
            } else {
                stringResource(R.string.settings_subscreen_sms_signatures_summary_off)
            },
        quickReplies =
            pluralStringResource(
                R.plurals.settings_quick_replies_count_format,
                uiState.quickReplyTemplates.size,
                uiState.quickReplyTemplates.size,
            ),
        autoReply =
            if (uiState.awayModeSettings.isEnabled) {
                stringResource(
                    R.string.settings_subscreen_auto_reply_summary_on_format,
                    awayModePresetLabel(uiState.awayModeSettings.activePreset),
                )
            } else {
                stringResource(R.string.settings_subscreen_auto_reply_summary_off)
            },
        autoDelete =
            stringResource(
                R.string.settings_subscreen_auto_delete_summary_format,
                uiState.retentionPreferences.otp.label,
                uiState.retentionPreferences.promotions.label,
            ),
        smartSorting =
            stringResource(
                R.string.settings_subscreen_smart_sorting_summary_plural_format,
                rulesCountLabel,
                customFoldersCountLabel,
            ),
    )
}

internal data class SettingsHubSummaryTexts(
    val messaging: String,
    val notificationsPrivacy: String,
    val backupStorage: String,
    val advanced: String,
    val aboutSupport: String,
    val smsSignatures: String,
    val quickReplies: String,
    val autoReply: String,
    val autoDelete: String,
    val smartSorting: String,
)
