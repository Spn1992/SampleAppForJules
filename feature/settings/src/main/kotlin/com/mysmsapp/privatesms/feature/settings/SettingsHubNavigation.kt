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
import com.mysmsapp.privatesms.core.designsystem.localizedLabel
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference

internal enum class SettingsSubScreen {
    HUB,
    APPEARANCE_INBOX,
    MESSAGING_SIM,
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
        SettingsSubScreen.APPEARANCE_INBOX,
        SettingsSubScreen.MESSAGING_SIM,
        SettingsSubScreen.NOTIFICATIONS_PRIVACY,
        SettingsSubScreen.BACKUP_STORAGE,
        SettingsSubScreen.ADVANCED_MAINTENANCE,
        SettingsSubScreen.ABOUT_SUPPORT,
        -> SettingsSubScreen.HUB
        SettingsSubScreen.SMS_SIGNATURES,
        SettingsSubScreen.QUICK_REPLIES,
        SettingsSubScreen.AUTO_REPLY,
        -> SettingsSubScreen.MESSAGING_SIM
        SettingsSubScreen.AUTO_DELETE_CLEANUP,
        SettingsSubScreen.SMART_SORTING_RULES,
        -> SettingsSubScreen.BACKUP_STORAGE
    }

@Composable
internal fun SettingsSubScreen.titleText(): String =
    when (this) {
        SettingsSubScreen.HUB -> stringResource(R.string.settings_screen_title)
        SettingsSubScreen.APPEARANCE_INBOX -> stringResource(R.string.settings_section_appearance_inbox)
        SettingsSubScreen.MESSAGING_SIM -> stringResource(R.string.settings_section_messaging)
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
internal fun buildSettingsSearchResults(
    visibility: SettingsSearchVisibility,
    onOpenAppLockClick: (() -> Unit)?,
    onOpenVaultAndRecycleBinClick: (() -> Unit)?,
    onOpenSpamAndBlockedClick: (() -> Unit)?,
    onOpenBackupClick: (() -> Unit)?,
): List<SettingsSearchResultItem> =
    SettingsItemRegistry.entries
        .filter { entry -> visibility.isMatched(entry.itemKey) }
        .map { entry ->
            val directAction =
                when (entry.directAction) {
                    SettingsDirectAction.APP_LOCK -> onOpenAppLockClick
                    SettingsDirectAction.VAULT_AND_BIN -> onOpenVaultAndRecycleBinClick
                    SettingsDirectAction.SPAM_AND_BLOCKED -> onOpenSpamAndBlockedClick
                    SettingsDirectAction.BACKUP -> onOpenBackupClick
                    null -> null
                }
            SettingsSearchResultItem(
                key = entry.searchKey,
                title = stringResource(entry.titleRes),
                categoryTitle = entry.hostSubScreen.titleText(),
                targetSubScreen = entry.searchTargetSubScreen,
                directAction = directAction,
                targetItemKey = entry.searchTargetItemKey,
            )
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
    val fontSizeLabel = uiState.chatFontSize.localizedLabel()
    val tabLabel = uiState.defaultInboxTab.localizedLabel()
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

    val messagingShortcutsCount =
        SettingsItemRegistry.entries.count { entry ->
            entry.hostSubScreen == SettingsSubScreen.MESSAGING_SIM &&
                entry.searchTargetSubScreen != SettingsSubScreen.MESSAGING_SIM
        }
    val messagingShortcutsLabel =
        pluralStringResource(
            R.plurals.settings_hub_shortcuts_count,
            messagingShortcutsCount,
            messagingShortcutsCount,
        )

    return SettingsHubSummaryTexts(
        appearanceInbox =
            stringResource(
                R.string.settings_hub_appearance_inbox_summary_format,
                themeLabel,
                fontSizeLabel,
                tabLabel,
            ),
        messagingSim =
            stringResource(
                R.string.settings_hub_messaging_sim_summary_format,
                if (uiState.smsDeliveryReportsEnabled) onLabel else offLabel,
                if (uiState.askSimEveryTimeEnabled) onLabel else offLabel,
                messagingShortcutsLabel,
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
                uiState.retentionPreferences.otp.localizedLabel(),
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
                uiState.retentionPreferences.otp.localizedLabel(),
                uiState.retentionPreferences.promotions.localizedLabel(),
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
    val appearanceInbox: String,
    val messagingSim: String,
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
