package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.LocalOffer
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.model.FolderRetentionWindow
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.OtpRetentionWindow
import com.mysmsapp.privatesms.core.model.RetentionPreferences
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory

private val DEFAULT_TAB_OPTIONS =
    listOf(
        InboxFilterTab.ALL_MESSAGES,
        InboxFilterTab.PERSONAL,
        InboxFilterTab.TRANSACTIONS,
        InboxFilterTab.PROMOTIONS,
        InboxFilterTab.STARRED,
    )

@Composable
internal fun SettingsDefaultInboxTabCard(
    selectedTab: InboxFilterTab,
    onSelectDefaultTab: (InboxFilterTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val groupCd = stringResource(R.string.settings_default_tab_group_cd)
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsTestTags.SETTINGS_DEFAULT_TAB_CARD),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.settings_default_tab_title),
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.settings_default_tab_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            FlowRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .selectableGroup()
                        .semantics { contentDescription = groupCd },
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DEFAULT_TAB_OPTIONS.forEach { tab ->
                    val isSelected = tab == selectedTab
                    SettingsSelectablePill(
                        label = tab.label,
                        selected = isSelected,
                        onClick = { onSelectDefaultTab(tab) },
                        testTag = SettingsTestTags.defaultInboxTabOption(tab),
                    )
                }
            }
        }
    }
}

@Composable
internal fun SettingsContactsCard(
    hasRequestedContactsPermission: Boolean,
    onRequestContactsPermissionClick: () -> Unit,
    onOpenContactsAppInfoClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsTestTags.SETTINGS_CONTACTS_CARD),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.settings_contacts_title),
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.settings_contacts_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Text(
                text =
                    if (hasRequestedContactsPermission) {
                        stringResource(R.string.settings_contacts_denied_hint)
                    } else {
                        stringResource(R.string.settings_contacts_status_not_granted)
                    },
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Button(
                onClick = onRequestContactsPermissionClick,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(SettingsTestTags.SETTINGS_CONTACTS_GRANT_BUTTON),
                shape = CircleShape,
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
            ) {
                Text(
                    text = stringResource(R.string.settings_contacts_grant_cta),
                    style = MaterialTheme.typography.labelLarge,
                )
            }

            if (hasRequestedContactsPermission) {
                OutlinedButton(
                    onClick = onOpenContactsAppInfoClick,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag(SettingsTestTags.SETTINGS_CONTACTS_APP_INFO_BUTTON),
                    shape = CircleShape,
                ) {
                    Text(
                        text = stringResource(R.string.settings_contacts_app_info_cta),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun SettingsHelpAndSupportCard(
    onShareDiagnosticsClick: () -> Unit,
    modifier: Modifier = Modifier,
    showShareDiagnosticsButton: Boolean = false,
) {
    var showTroubleshootingDialog by remember { mutableStateOf(false) }

    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsTestTags.SETTINGS_HELP_CARD),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.settings_help_title),
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.settings_help_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Button(
                onClick = { showTroubleshootingDialog = true },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(SettingsTestTags.SETTINGS_HELP_TROUBLESHOOTING_BUTTON),
                shape = CircleShape,
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
            ) {
                Text(
                    text = stringResource(R.string.settings_help_troubleshooting_cta),
                    style = MaterialTheme.typography.labelLarge,
                )
            }

            if (showShareDiagnosticsButton) {
                OutlinedButton(
                    onClick = onShareDiagnosticsClick,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag(SettingsTestTags.SETTINGS_HELP_SHARE_DIAGNOSTICS_BUTTON),
                    shape = CircleShape,
                ) {
                    Text(
                        text = stringResource(R.string.settings_help_share_diagnostics_cta),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }

    if (showTroubleshootingDialog) {
        SettingsOfflineTroubleshootingDialog(
            onDismiss = { showTroubleshootingDialog = false },
        )
    }
}

@Composable
private fun SettingsOfflineTroubleshootingDialog(onDismiss: () -> Unit) {
    val faqEntries =
        listOf(
            R.string.settings_help_faq_default_sms_title to R.string.settings_help_faq_default_sms_body,
            R.string.settings_help_faq_contacts_title to R.string.settings_help_faq_contacts_body,
            R.string.settings_help_faq_notifications_title to R.string.settings_help_faq_notifications_body,
            R.string.settings_help_faq_backup_title to R.string.settings_help_faq_backup_body,
        )
    PrivateSmsAlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(SettingsTestTags.SETTINGS_HELP_DIALOG),
        title = stringResource(R.string.settings_help_dialog_title),
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                faqEntries.forEachIndexed { index, (titleRes, bodyRes) ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = stringResource(titleRes),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = stringResource(bodyRes),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (index < faqEntries.lastIndex) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(R.string.settings_help_dialog_close))
            }
        },
    )
}

@Composable
internal fun SettingsNotificationsCard(
    isNotificationsGranted: Boolean,
    channels: List<NotificationChannelStatus>,
    onOpenAppNotificationSettings: () -> Unit,
    onOpenChannelSettings: (String) -> Unit,
    modifier: Modifier = Modifier,
    hideNotificationPreviews: Boolean = false,
    onToggleHideNotificationPreviews: (Boolean) -> Unit = {},
) {
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsTestTags.SETTINGS_NOTIFICATIONS_CARD),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.settings_notifications_title),
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.settings_notifications_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            FlowRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(
                    modifier = Modifier.align(Alignment.CenterVertically),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.settings_notifications_permission_label),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text =
                            if (isNotificationsGranted) {
                                stringResource(R.string.settings_notifications_permission_granted)
                            } else {
                                stringResource(R.string.settings_notifications_permission_not_granted)
                            },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedButton(
                    onClick = onOpenAppNotificationSettings,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(SettingsTestTags.SETTINGS_NOTIFICATIONS_SYSTEM_BUTTON),
                    shape = CircleShape,
                ) {
                    Text(
                        text = stringResource(R.string.settings_notifications_system_settings_cta),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            SettingsToggleRow(
                title = stringResource(R.string.settings_notifications_hide_previews_title),
                subtitle = stringResource(R.string.settings_notifications_hide_previews_subtitle),
                checked = hideNotificationPreviews,
                onCheckedChange = onToggleHideNotificationPreviews,
                modifier = Modifier.testTag(SettingsTestTags.SETTINGS_HIDE_NOTIFICATION_PREVIEWS_SWITCH),
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                channels.forEach { channel ->
                    val openCd = stringResource(R.string.settings_notifications_channel_open_cd, channel.title)
                    val channelIcon =
                        when (channel.channelId) {
                            NotificationChannelStatusReader.CHANNEL_PERSONAL -> Icons.Filled.Person
                            NotificationChannelStatusReader.CHANNEL_TRANSACTIONS -> Icons.Filled.AccountBalance
                            NotificationChannelStatusReader.CHANNEL_OTP -> Icons.Filled.Lock
                            else -> Icons.Filled.LocalOffer
                        }
                    val channelRowCd =
                        stringResource(
                            R.string.settings_notifications_channel_row_cd,
                            openCd,
                            channel.statusLabel,
                        )
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .clip(MaterialTheme.shapes.small)
                                .clickable(role = Role.Button, onClick = { onOpenChannelSettings(channel.channelId) })
                                .padding(horizontal = 4.dp, vertical = 6.dp)
                                .testTag(SettingsTestTags.notificationChannelRow(channel.channelId))
                                .semantics { contentDescription = channelRowCd },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                imageVector = channelIcon,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = channel.title,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = channel.statusLabel,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            Button(
                onClick = onOpenAppNotificationSettings,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(SettingsTestTags.SETTINGS_NOTIFICATIONS_ALL_CHANNELS_BUTTON),
                shape = CircleShape,
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
            ) {
                Text(
                    text = stringResource(R.string.settings_notifications_all_channels_cta),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@Composable
internal fun SettingsAutoDeleteCard(
    preferences: RetentionPreferences,
    onSelectOtpRetention: (OtpRetentionWindow) -> Unit,
    onSelectPromotionsRetention: (FolderRetentionWindow) -> Unit,
    onSelectBlockedRetention: (FolderRetentionWindow) -> Unit,
    onSelectSpamRetention: (FolderRetentionWindow) -> Unit,
    onRunCleanupNow: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showRunCleanupConfirm by remember { mutableStateOf(false) }

    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsTestTags.SETTINGS_AUTO_DELETE_CARD),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.settings_auto_delete_title),
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.settings_auto_delete_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            RetentionSelectorRow(
                title = stringResource(R.string.settings_auto_delete_otp_label),
                selectedLabel = preferences.otp.label,
                options = OtpRetentionWindow.entries,
                selectedOption = preferences.otp,
                labelFor = { it.label },
                tagFor = SettingsTestTags::otpRetentionOption,
                onSelect = onSelectOtpRetention,
            )

            RetentionSelectorRow(
                title = stringResource(R.string.settings_auto_delete_promotions_label),
                selectedLabel = preferences.promotions.label,
                options = FolderRetentionWindow.entries,
                selectedOption = preferences.promotions,
                labelFor = { it.label },
                tagFor = { SettingsTestTags.folderRetentionOption("promotions", it) },
                onSelect = onSelectPromotionsRetention,
            )

            RetentionSelectorRow(
                title = stringResource(R.string.settings_auto_delete_blocked_label),
                selectedLabel = preferences.blocked.label,
                options = FolderRetentionWindow.entries,
                selectedOption = preferences.blocked,
                labelFor = { it.label },
                tagFor = { SettingsTestTags.folderRetentionOption("blocked", it) },
                onSelect = onSelectBlockedRetention,
            )

            RetentionSelectorRow(
                title = stringResource(R.string.settings_auto_delete_spam_label),
                selectedLabel = preferences.spam.label,
                options = FolderRetentionWindow.entries,
                selectedOption = preferences.spam,
                labelFor = { it.label },
                tagFor = { SettingsTestTags.folderRetentionOption("spam", it) },
                onSelect = onSelectSpamRetention,
            )

            OutlinedButton(
                onClick = { showRunCleanupConfirm = true },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(SettingsTestTags.SETTINGS_AUTO_DELETE_RUN_NOW_BUTTON),
                shape = CircleShape,
            ) {
                Text(
                    text = stringResource(R.string.settings_auto_delete_run_now_cta),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }

    if (showRunCleanupConfirm) {
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.settings_auto_delete_run_now_confirm_title),
            impactSummary = stringResource(R.string.settings_auto_delete_run_now_confirm_body),
            confirmLabel = stringResource(R.string.settings_auto_delete_run_now_confirm_cta),
            cancelLabel = stringResource(R.string.settings_dialog_cancel),
            dialogTestTag = SettingsTestTags.SETTINGS_AUTO_DELETE_RUN_NOW_CONFIRM_DIALOG,
            confirmTestTag = SettingsTestTags.SETTINGS_AUTO_DELETE_RUN_NOW_CONFIRM_BUTTON,
            dismissTestTag = SettingsTestTags.SETTINGS_AUTO_DELETE_RUN_NOW_DISMISS_BUTTON,
            onConfirm = {
                showRunCleanupConfirm = false
                onRunCleanupNow()
            },
            onDismiss = { showRunCleanupConfirm = false },
        )
    }
}

@Composable
@Suppress("LongParameterList", "CyclomaticComplexMethod")
internal fun SettingsSmartSortingCard(
    savedMoveRules: List<SavedMoveRuleSummary>,
    customFolders: List<CustomFolderSummary>,
    onDeleteMoveRule: (String) -> Unit,
    onDeleteCustomFolder: (folderId: String, folderName: String) -> Unit,
    onRenameCustomFolder: (oldName: String, newName: String) -> Unit,
    onResortAllMessages: () -> Unit,
    modifier: Modifier = Modifier,
    onCreateCustomFolder: (String) -> Unit = {},
    savedKeywordRules: List<SavedKeywordRuleSummary> = emptyList(),
    onUpdateMoveRule: (
        ruleId: String,
        destinationCategory: SmsCategory,
        scope: RuleScope,
        customFolderName: String?,
    ) -> Unit = { _, _, _, _ -> },
    onSaveKeywordRule: (
        ruleId: String?,
        keyword: String,
        matchStrategy: KeywordRuleMatchStrategy,
        destinationCategory: SmsCategory,
        customFolderName: String?,
    ) -> Unit = { _, _, _, _, _ -> },
    onToggleKeywordRuleEnabled: (String, Boolean) -> Unit = { _, _ -> },
    onDeleteKeywordRule: (String) -> Unit = {},
) {
    var isManagerExpanded by remember { mutableStateOf(false) }
    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var createFolderInput by remember { mutableStateOf("") }
    var renamingFolder by remember { mutableStateOf<CustomFolderSummary?>(null) }
    var renameInput by remember { mutableStateOf("") }
    var editingMoveRule by remember { mutableStateOf<SavedMoveRuleSummary?>(null) }
    var showKeywordRuleEditor by remember { mutableStateOf(false) }
    var editingKeywordRule by remember { mutableStateOf<SavedKeywordRuleSummary?>(null) }
    var pendingDeleteMoveRule by remember { mutableStateOf<SavedMoveRuleSummary?>(null) }
    var pendingDeleteKeywordRule by remember { mutableStateOf<SavedKeywordRuleSummary?>(null) }
    var pendingDeleteFolder by remember { mutableStateOf<CustomFolderSummary?>(null) }

    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsTestTags.SETTINGS_SMART_SORTING_CARD),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.settings_smart_sorting_title),
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.settings_smart_sorting_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            val totalSavedRules = savedMoveRules.size + savedKeywordRules.size
            val savedRulesLabel =
                pluralStringResource(
                    R.plurals.settings_saved_rules_count,
                    totalSavedRules,
                    totalSavedRules,
                )
            val customFoldersLabel =
                pluralStringResource(
                    R.plurals.settings_custom_folders_count,
                    customFolders.size,
                    customFolders.size,
                )
            Text(
                text =
                    stringResource(
                        R.string.settings_smart_sorting_counts_plural_format,
                        savedRulesLabel,
                        customFoldersLabel,
                    ),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )

            OutlinedButton(
                onClick = { isManagerExpanded = !isManagerExpanded },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(SettingsTestTags.SETTINGS_SMART_SORTING_MANAGE_BUTTON),
                shape = CircleShape,
            ) {
                Text(
                    text =
                        if (isManagerExpanded) {
                            stringResource(R.string.settings_smart_sorting_hide_cta)
                        } else {
                            stringResource(R.string.settings_smart_sorting_manage_cta)
                        },
                    style = MaterialTheme.typography.labelLarge,
                )
            }

            if (isManagerExpanded) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                if (savedMoveRules.isEmpty()) {
                    Text(
                        text = stringResource(R.string.settings_smart_sorting_no_rules),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    savedMoveRules.forEach { rule ->
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text =
                                        stringResource(
                                            R.string.settings_rule_mapping_format,
                                            rule.sender,
                                            rule.destinationLabel,
                                        ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text =
                                        when (rule.scope) {
                                            RuleScope.SIMILAR_MESSAGES ->
                                                stringResource(R.string.settings_rule_scope_similar)
                                            RuleScope.ALL_NON_OTP ->
                                                stringResource(R.string.settings_rule_scope_all_non_otp)
                                            RuleScope.JUST_THIS_MESSAGE ->
                                                stringResource(R.string.settings_rule_scope_just_this)
                                        },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = { editingMoveRule = rule },
                                    modifier =
                                        Modifier
                                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                            .testTag(SettingsWaveAm1TestTags.editMoveRuleButton(rule.ruleId)),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Edit,
                                        contentDescription =
                                            stringResource(
                                                R.string.settings_smart_sorting_edit_rule_cd,
                                                rule.sender,
                                            ),
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                }
                                IconButton(
                                    onClick = { pendingDeleteMoveRule = rule },
                                    modifier =
                                        Modifier
                                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                            .testTag(SettingsTestTags.deleteMoveRuleButton(rule.ruleId)),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Delete,
                                        contentDescription =
                                            stringResource(
                                                R.string.settings_smart_sorting_delete_rule_cd,
                                                rule.sender,
                                            ),
                                        tint = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Text(
                    text = stringResource(R.string.settings_smart_sorting_keyword_section_title),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )

                if (savedKeywordRules.isEmpty()) {
                    Text(
                        text = stringResource(R.string.settings_smart_sorting_no_keyword_rules),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    savedKeywordRules.forEach { kwRule ->
                        val toggleCd =
                            stringResource(
                                R.string.settings_smart_sorting_toggle_keyword_rule_cd,
                                kwRule.keyword,
                            )
                        val matchLabel =
                            when (kwRule.matchStrategy) {
                                KeywordRuleMatchStrategy.CONTAINS ->
                                    stringResource(R.string.settings_keyword_match_contains)
                                KeywordRuleMatchStrategy.WHOLE_WORD ->
                                    stringResource(R.string.settings_keyword_match_whole_word)
                            }
                        val subtitleText =
                            if (kwRule.isEnabled) {
                                matchLabel
                            } else {
                                stringResource(
                                    R.string.settings_selector_header_format,
                                    matchLabel,
                                    stringResource(R.string.settings_keyword_rule_paused_badge),
                                )
                            }
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text =
                                        stringResource(
                                            R.string.settings_keyword_rule_mapping_format,
                                            kwRule.keyword,
                                            kwRule.destinationLabel,
                                        ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color =
                                        if (kwRule.isEnabled) {
                                            MaterialTheme.colorScheme.onSurface
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = subtitleText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Switch(
                                    checked = kwRule.isEnabled,
                                    onCheckedChange = { enabled ->
                                        onToggleKeywordRuleEnabled(kwRule.ruleId, enabled)
                                    },
                                    colors =
                                        SwitchDefaults.colors(
                                            checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                                            checkedTrackColor = MaterialTheme.colorScheme.primary,
                                            uncheckedThumbColor = MaterialTheme.colorScheme.outline,
                                            uncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                        ),
                                    modifier =
                                        Modifier
                                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                            .testTag(SettingsWaveAm1TestTags.toggleKeywordRuleSwitch(kwRule.ruleId))
                                            .semantics { contentDescription = toggleCd },
                                )
                                IconButton(
                                    onClick = {
                                        editingKeywordRule = kwRule
                                        showKeywordRuleEditor = true
                                    },
                                    modifier =
                                        Modifier
                                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                            .testTag(SettingsWaveAm1TestTags.editKeywordRuleButton(kwRule.ruleId)),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Edit,
                                        contentDescription =
                                            stringResource(
                                                R.string.settings_smart_sorting_edit_keyword_rule_cd,
                                                kwRule.keyword,
                                            ),
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                }
                                IconButton(
                                    onClick = { pendingDeleteKeywordRule = kwRule },
                                    modifier =
                                        Modifier
                                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                            .testTag(SettingsWaveAm1TestTags.deleteKeywordRuleButton(kwRule.ruleId)),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Delete,
                                        contentDescription =
                                            stringResource(
                                                R.string.settings_smart_sorting_delete_keyword_rule_cd,
                                                kwRule.keyword,
                                            ),
                                        tint = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        }
                    }
                }

                OutlinedButton(
                    onClick = {
                        editingKeywordRule = null
                        showKeywordRuleEditor = true
                    },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag(SettingsWaveAm1TestTags.ADD_KEYWORD_RULE_BUTTON),
                    shape = CircleShape,
                ) {
                    Text(
                        text = stringResource(R.string.settings_smart_sorting_add_keyword_cta),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                if (customFolders.isEmpty()) {
                    Text(
                        text = stringResource(R.string.settings_smart_sorting_no_folders),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    customFolders.forEach { folder ->
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = folder.displayName,
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = {
                                        renamingFolder = folder
                                        renameInput = folder.displayName
                                    },
                                    modifier =
                                        Modifier
                                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                            .testTag(SettingsTestTags.renameFolderButton(folder.folderId)),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Edit,
                                        contentDescription =
                                            stringResource(
                                                R.string.settings_smart_sorting_rename_folder_cd,
                                                folder.displayName,
                                            ),
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                }
                                IconButton(
                                    onClick = { pendingDeleteFolder = folder },
                                    modifier =
                                        Modifier
                                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                            .testTag(SettingsTestTags.deleteFolderButton(folder.folderId)),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Delete,
                                        contentDescription =
                                            stringResource(
                                                R.string.settings_smart_sorting_delete_folder_cd,
                                                folder.displayName,
                                            ),
                                        tint = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        }
                    }
                }

                OutlinedButton(
                    onClick = {
                        createFolderInput = ""
                        showCreateFolderDialog = true
                    },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag(SettingsTestTags.SETTINGS_SMART_SORTING_CREATE_FOLDER_BUTTON),
                    shape = CircleShape,
                ) {
                    Text(
                        text = stringResource(R.string.settings_smart_sorting_create_folder_cta),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }

            Button(
                onClick = onResortAllMessages,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(SettingsTestTags.SETTINGS_SMART_SORTING_RESORT_BUTTON),
                shape = CircleShape,
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
            ) {
                Text(
                    text = stringResource(R.string.settings_smart_sorting_resort_cta),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }

    if (showCreateFolderDialog) {
        var createValidationError by remember { mutableStateOf<String?>(null) }
        val emptyError = stringResource(R.string.settings_smart_sorting_create_folder_empty_error)
        val duplicateError = stringResource(R.string.settings_smart_sorting_create_folder_duplicate_error)
        PrivateSmsAlertDialog(
            onDismissRequest = { showCreateFolderDialog = false },
            title = stringResource(R.string.settings_smart_sorting_create_folder_dialog_title),
            modifier = Modifier.padding(horizontal = 24.dp),
            properties = DialogProperties(usePlatformDefaultWidth = false),
            text = {
                Column(modifier = Modifier.imePadding()) {
                    PrivateSmsLabeledTextField(
                        value = createFolderInput,
                        onValueChange = {
                            createFolderInput = it
                            createValidationError = null
                        },
                        label = stringResource(R.string.settings_smart_sorting_create_folder_input_label),
                        placeholder = stringResource(R.string.settings_smart_sorting_create_folder_input_placeholder),
                        errorMessage = createValidationError,
                        singleLine = true,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_INPUT),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val trimmed = createFolderInput.trim()
                        when {
                            trimmed.isEmpty() -> createValidationError = emptyError
                            customFolders.any { it.displayName.trim().equals(trimmed, ignoreCase = true) } ->
                                createValidationError = duplicateError
                            else -> {
                                onCreateCustomFolder(trimmed)
                                showCreateFolderDialog = false
                            }
                        }
                    },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_CONFIRM_BUTTON),
                ) {
                    Text(text = stringResource(R.string.settings_smart_sorting_create_folder_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showCreateFolderDialog = false },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_CANCEL_BUTTON),
                ) {
                    Text(text = stringResource(R.string.settings_smart_sorting_rename_cancel))
                }
            },
        )
    }

    val folderToRename = renamingFolder
    if (folderToRename != null) {
        var renameValidationError by remember(folderToRename.folderId) { mutableStateOf<String?>(null) }
        val renameEmptyError = stringResource(R.string.settings_smart_sorting_rename_empty_error)
        PrivateSmsAlertDialog(
            onDismissRequest = { renamingFolder = null },
            title = stringResource(R.string.settings_smart_sorting_rename_dialog_title),
            text = {
                Column(
                    modifier = Modifier.imePadding(),
                ) {
                    PrivateSmsLabeledTextField(
                        value = renameInput,
                        onValueChange = {
                            renameInput = it
                            renameValidationError = null
                        },
                        label = stringResource(R.string.settings_smart_sorting_rename_dialog_title),
                        errorMessage = renameValidationError,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val trimmed = renameInput.trim()
                        if (trimmed.isEmpty()) {
                            renameValidationError = renameEmptyError
                            return@TextButton
                        }
                        if (!trimmed.equals(folderToRename.displayName, ignoreCase = true)) {
                            onRenameCustomFolder(folderToRename.displayName, trimmed)
                        }
                        renamingFolder = null
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(text = stringResource(R.string.settings_smart_sorting_rename_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { renamingFolder = null },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(text = stringResource(R.string.settings_smart_sorting_rename_cancel))
                }
            },
        )
    }

    val moveRuleToEdit = editingMoveRule
    if (moveRuleToEdit != null) {
        EditMoveRuleSheet(
            rule = moveRuleToEdit,
            customFolders = customFolders,
            onDismiss = { editingMoveRule = null },
            onSave = { ruleId, category, scope, customFolder ->
                editingMoveRule = null
                onUpdateMoveRule(ruleId, category, scope, customFolder)
            },
        )
    }

    if (showKeywordRuleEditor) {
        KeywordRuleEditorSheet(
            editingRule = editingKeywordRule,
            customFolders = customFolders,
            onDismiss = {
                showKeywordRuleEditor = false
                editingKeywordRule = null
            },
            onSave = { ruleId, keyword, strategy, category, customFolder ->
                showKeywordRuleEditor = false
                editingKeywordRule = null
                onSaveKeywordRule(ruleId, keyword, strategy, category, customFolder)
            },
        )
    }

    SmartSortingDeleteConfirmDialogs(
        pendingDeleteMoveRule = pendingDeleteMoveRule,
        pendingDeleteKeywordRule = pendingDeleteKeywordRule,
        pendingDeleteFolder = pendingDeleteFolder,
        onDismissMoveRule = { pendingDeleteMoveRule = null },
        onConfirmDeleteMoveRule = { rule ->
            pendingDeleteMoveRule = null
            onDeleteMoveRule(rule.ruleId)
        },
        onDismissKeywordRule = { pendingDeleteKeywordRule = null },
        onConfirmDeleteKeywordRule = { kwRule ->
            pendingDeleteKeywordRule = null
            onDeleteKeywordRule(kwRule.ruleId)
        },
        onDismissFolder = { pendingDeleteFolder = null },
        onConfirmDeleteFolder = { folder ->
            pendingDeleteFolder = null
            onDeleteCustomFolder(folder.folderId, folder.displayName)
        },
    )
}

@Composable
@Suppress("LongParameterList")
private fun SmartSortingDeleteConfirmDialogs(
    pendingDeleteMoveRule: SavedMoveRuleSummary?,
    pendingDeleteKeywordRule: SavedKeywordRuleSummary?,
    pendingDeleteFolder: CustomFolderSummary?,
    onDismissMoveRule: () -> Unit,
    onConfirmDeleteMoveRule: (SavedMoveRuleSummary) -> Unit,
    onDismissKeywordRule: () -> Unit,
    onConfirmDeleteKeywordRule: (SavedKeywordRuleSummary) -> Unit,
    onDismissFolder: () -> Unit,
    onConfirmDeleteFolder: (CustomFolderSummary) -> Unit,
) {
    if (pendingDeleteMoveRule != null) {
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.settings_smart_sorting_delete_rule_confirm_title),
            impactSummary =
                stringResource(
                    R.string.settings_smart_sorting_delete_rule_confirm_body,
                    pendingDeleteMoveRule.sender,
                ),
            confirmLabel = stringResource(R.string.settings_smart_sorting_delete_rule_confirm_cta),
            cancelLabel = stringResource(R.string.settings_dialog_cancel),
            dialogTestTag = SettingsTestTags.SETTINGS_DELETE_MOVE_RULE_CONFIRM_DIALOG,
            confirmTestTag = SettingsTestTags.SETTINGS_DELETE_MOVE_RULE_CONFIRM_BUTTON,
            dismissTestTag = SettingsTestTags.SETTINGS_DELETE_MOVE_RULE_DISMISS_BUTTON,
            onConfirm = { onConfirmDeleteMoveRule(pendingDeleteMoveRule) },
            onDismiss = onDismissMoveRule,
        )
    }

    if (pendingDeleteKeywordRule != null) {
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.settings_smart_sorting_delete_keyword_confirm_title),
            impactSummary =
                stringResource(
                    R.string.settings_smart_sorting_delete_keyword_confirm_body,
                    pendingDeleteKeywordRule.keyword,
                ),
            confirmLabel = stringResource(R.string.settings_smart_sorting_delete_keyword_confirm_cta),
            cancelLabel = stringResource(R.string.settings_dialog_cancel),
            dialogTestTag = SettingsTestTags.SETTINGS_DELETE_KEYWORD_RULE_CONFIRM_DIALOG,
            confirmTestTag = SettingsTestTags.SETTINGS_DELETE_KEYWORD_RULE_CONFIRM_BUTTON,
            dismissTestTag = SettingsTestTags.SETTINGS_DELETE_KEYWORD_RULE_DISMISS_BUTTON,
            onConfirm = { onConfirmDeleteKeywordRule(pendingDeleteKeywordRule) },
            onDismiss = onDismissKeywordRule,
        )
    }

    if (pendingDeleteFolder != null) {
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.settings_smart_sorting_delete_folder_confirm_title),
            impactSummary =
                stringResource(
                    R.string.settings_smart_sorting_delete_folder_confirm_body,
                    pendingDeleteFolder.displayName,
                ),
            confirmLabel = stringResource(R.string.settings_smart_sorting_delete_folder_confirm_cta),
            cancelLabel = stringResource(R.string.settings_dialog_cancel),
            dialogTestTag = SettingsTestTags.SETTINGS_DELETE_FOLDER_CONFIRM_DIALOG,
            confirmTestTag = SettingsTestTags.SETTINGS_DELETE_FOLDER_CONFIRM_BUTTON,
            dismissTestTag = SettingsTestTags.SETTINGS_DELETE_FOLDER_DISMISS_BUTTON,
            onConfirm = { onConfirmDeleteFolder(pendingDeleteFolder) },
            onDismiss = onDismissFolder,
        )
    }
}

@Composable
private fun <T> RetentionSelectorRow(
    title: String,
    selectedLabel: String,
    options: List<T>,
    selectedOption: T,
    labelFor: (T) -> String,
    tagFor: (T) -> String,
    onSelect: (T) -> Unit,
) {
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
            options.forEach { option ->
                val isSelected = option == selectedOption
                SettingsSelectablePill(
                    label = labelFor(option),
                    selected = isSelected,
                    onClick = { onSelect(option) },
                    testTag = tagFor(option),
                )
            }
        }
    }
}
