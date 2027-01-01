package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.component.disclosureState
import com.mysmsapp.privatesms.core.designsystem.localizedLabel
import com.mysmsapp.privatesms.core.model.FolderRetentionWindow
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.OtpRetentionWindow
import com.mysmsapp.privatesms.core.model.RetentionPreferences
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPrivacyMode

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
    SettingsCardSurface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsTestTags.SETTINGS_DEFAULT_TAB_CARD),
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
                        label = tab.localizedLabel(),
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
    SettingsCardSurface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsTestTags.SETTINGS_CONTACTS_CARD),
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

            PrivateSmsPrimaryButton(
                onClick = onRequestContactsPermissionClick,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(SettingsTestTags.SETTINGS_CONTACTS_GRANT_BUTTON),
                shape = CircleShape,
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

    SettingsCardSurface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsTestTags.SETTINGS_HELP_CARD),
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

            PrivateSmsPrimaryButton(
                onClick = { showTroubleshootingDialog = true },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(SettingsTestTags.SETTINGS_HELP_TROUBLESHOOTING_BUTTON),
                shape = CircleShape,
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
@Suppress("LongParameterList", "LongMethod")
internal fun SettingsNotificationsCard(
    isNotificationsGranted: Boolean,
    channels: List<NotificationChannelStatus>,
    onOpenAppNotificationSettings: () -> Unit,
    onOpenChannelSettings: (String) -> Unit,
    modifier: Modifier = Modifier,
    notificationPreviewPrivacyMode: NotificationPreviewPrivacyMode = NotificationPreviewPrivacyMode.DEFAULT,
    onSelectNotificationPreviewPrivacyMode: (NotificationPreviewPrivacyMode) -> Unit = {},
) {
    SettingsCardSurface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsTestTags.SETTINGS_NOTIFICATIONS_CARD),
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

            SettingsNotificationPreviewPrivacySection(
                selectedMode = notificationPreviewPrivacyMode,
                onSelectMode = onSelectNotificationPreviewPrivacyMode,
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                channels.forEach { channel ->
                    SettingsNotificationChannelRow(
                        channel = channel,
                        onOpenChannelSettings = onOpenChannelSettings,
                    )
                }
            }

            PrivateSmsPrimaryButton(
                onClick = onOpenAppNotificationSettings,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(SettingsTestTags.SETTINGS_NOTIFICATIONS_ALL_CHANNELS_BUTTON),
                shape = CircleShape,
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
internal fun SettingsRepeatUnreadAlertsSection(
    selectedIntervalMinutes: Int,
    selectedMaxCount: Int,
    onSelectIntervalMinutes: (Int) -> Unit,
    onSelectMaxCount: (Int) -> Unit,
    modifier: Modifier = Modifier,
    showTitle: Boolean = true,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (showTitle) {
                Text(
                    text = stringResource(R.string.settings_repeat_unread_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text = stringResource(R.string.settings_repeat_unread_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = stringResource(R.string.settings_repeat_unread_interval_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            NotificationActionContract.REPEAT_UNREAD_INTERVAL_PRESET_MINUTES.forEach { minutes ->
                val label =
                    if (minutes <= 0) {
                        stringResource(R.string.settings_repeat_unread_interval_off)
                    } else {
                        pluralStringResource(R.plurals.settings_repeat_unread_interval_minutes_option, minutes, minutes)
                    }
                SettingsSelectablePill(
                    label = label,
                    selected = selectedIntervalMinutes == minutes,
                    onClick = { onSelectIntervalMinutes(minutes) },
                    testTag = SettingsTestTags.repeatUnreadIntervalOption(minutes),
                )
            }
        }
        if (selectedIntervalMinutes > 0) {
            Text(
                text = stringResource(R.string.settings_repeat_unread_max_count_label),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                NotificationActionContract.REPEAT_UNREAD_MAX_COUNT_PRESETS.forEach { count ->
                    SettingsSelectablePill(
                        label = stringResource(R.string.settings_repeat_unread_max_count_option_format, count),
                        selected = selectedMaxCount == count,
                        onClick = { onSelectMaxCount(count) },
                        testTag = SettingsTestTags.repeatUnreadMaxCountOption(count),
                    )
                }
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
    onToggleKeepUnreadRetention: (Boolean) -> Unit = {},
    showTitle: Boolean = true,
    onOpenRecycleBinRecovery: (() -> Unit)? = null,
) {
    var showRunCleanupConfirm by remember { mutableStateOf(false) }

    SettingsCardSurface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsTestTags.SETTINGS_AUTO_DELETE_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (showTitle) {
                    Text(
                        text = stringResource(R.string.settings_auto_delete_title),
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Text(
                    text = stringResource(R.string.settings_auto_delete_subtitle, preferences.recycleBin.days),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SettingsToggleRow(
                title = stringResource(R.string.settings_auto_delete_keep_unread_label),
                subtitle = stringResource(R.string.settings_auto_delete_keep_unread_subtitle),
                checked = preferences.keepUnread,
                onCheckedChange = onToggleKeepUnreadRetention,
                modifier = Modifier.testTag(SettingsTestTags.SETTINGS_AUTO_DELETE_KEEP_UNREAD_SWITCH),
            )

            SettingsSelectablePillRow(
                title = stringResource(R.string.settings_auto_delete_otp_label),
                options = OtpRetentionWindow.entries,
                selectedOption = preferences.otp,
                labelFor = { it.localizedLabel() },
                tagFor = SettingsTestTags::otpRetentionOption,
                onSelect = onSelectOtpRetention,
            )

            SettingsSelectablePillRow(
                title = stringResource(R.string.settings_auto_delete_promotions_label),
                options = FolderRetentionWindow.entries,
                selectedOption = preferences.promotions,
                labelFor = { it.localizedLabel() },
                tagFor = { SettingsTestTags.folderRetentionOption("promotions", it) },
                onSelect = onSelectPromotionsRetention,
            )

            SettingsSelectablePillRow(
                title = stringResource(R.string.settings_auto_delete_blocked_label),
                options = FolderRetentionWindow.entries,
                selectedOption = preferences.blocked,
                labelFor = { it.localizedLabel() },
                tagFor = { SettingsTestTags.folderRetentionOption("blocked", it) },
                onSelect = onSelectBlockedRetention,
            )

            SettingsSelectablePillRow(
                title = stringResource(R.string.settings_auto_delete_spam_label),
                options = FolderRetentionWindow.entries,
                selectedOption = preferences.spam,
                labelFor = { it.localizedLabel() },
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

            if (onOpenRecycleBinRecovery != null) {
                OutlinedButton(
                    onClick = onOpenRecycleBinRecovery,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag(SettingsTestTags.SETTINGS_AUTO_DELETE_RECYCLE_BIN_LINK),
                    shape = CircleShape,
                ) {
                    Text(
                        text =
                            stringResource(
                                R.string.settings_auto_delete_open_recycle_bin_cta,
                                preferences.recycleBin.days,
                            ),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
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
    onCreateCustomFolderWithStyle: ((name: String, iconKey: String?, accentColorKey: String?) -> Unit)? = null,
    onUpdateCustomFolder: (
        (
            folderId: String,
            oldName: String,
            newName: String,
            iconKey: String?,
            accentColorKey: String?,
        ) -> Unit
    )? = null,
    onMoveCustomFolder: (folderId: String, moveUp: Boolean) -> Unit = { _, _ -> },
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
    customFolderEditorState: CustomFolderEditorState? = null,
    onOpenCreateCustomFolderDialog: (() -> Unit)? = null,
    onOpenEditCustomFolderDialog: ((CustomFolderSummary) -> Unit)? = null,
    onDismissCustomFolderDialog: (() -> Unit)? = null,
    onClearCustomFolderEditorError: (() -> Unit)? = null,
    smartSortingEditorState: SmartSortingEditorUiState? = null,
    smartSortingEditorActions: SmartSortingEditorActions? = null,
    initialExpanded: Boolean = false,
    showCollapseToggle: Boolean = !initialExpanded,
    showTitle: Boolean = true,
) {
    val isSmartSortingManagedExternally =
        smartSortingEditorState != null && smartSortingEditorActions != null
    var localIsManagerExpanded by rememberSaveable(initialExpanded) { mutableStateOf(initialExpanded) }
    val isManagerExpanded =
        when {
            !showCollapseToggle -> true
            isSmartSortingManagedExternally -> smartSortingEditorState.isManagerExpanded
            else -> localIsManagerExpanded
        }
    val effectiveCustomFolderEditorState =
        if (isSmartSortingManagedExternally) {
            smartSortingEditorState.customFolderEditor
        } else {
            customFolderEditorState
        }
    val isFolderEditorManagedExternally =
        isSmartSortingManagedExternally ||
            customFolderEditorState != null ||
            onOpenCreateCustomFolderDialog != null ||
            onOpenEditCustomFolderDialog != null ||
            onDismissCustomFolderDialog != null
    var localShowCreateFolderDialog by rememberSaveable { mutableStateOf(false) }
    var localRenamingFolderId by rememberSaveable { mutableStateOf<String?>(null) }
    var localEditingMoveRuleId by rememberSaveable { mutableStateOf<String?>(null) }
    var localShowKeywordRuleEditor by rememberSaveable { mutableStateOf(false) }
    var localEditingKeywordRuleId by rememberSaveable { mutableStateOf<String?>(null) }
    var localPendingDeleteMoveRuleId by rememberSaveable { mutableStateOf<String?>(null) }
    var localPendingDeleteKeywordRuleId by rememberSaveable { mutableStateOf<String?>(null) }
    var localPendingDeleteFolderId by rememberSaveable { mutableStateOf<String?>(null) }

    val moveRuleToEdit =
        if (isSmartSortingManagedExternally) {
            smartSortingEditorState.moveRuleEditor?.ruleId?.let { targetId ->
                savedMoveRules.firstOrNull { it.ruleId == targetId }
            }
        } else {
            localEditingMoveRuleId?.let { targetId ->
                savedMoveRules.firstOrNull { it.ruleId == targetId }
            }
        }
    val showKeywordRuleEditor =
        if (isSmartSortingManagedExternally) {
            val draft = smartSortingEditorState.keywordRuleEditor
            draft != null && (draft.ruleId == null || savedKeywordRules.any { it.ruleId == draft.ruleId })
        } else {
            localShowKeywordRuleEditor &&
                (localEditingKeywordRuleId == null || savedKeywordRules.any { it.ruleId == localEditingKeywordRuleId })
        }
    val editingKeywordRule =
        if (isSmartSortingManagedExternally) {
            smartSortingEditorState.keywordRuleEditor?.ruleId?.let { targetId ->
                savedKeywordRules.firstOrNull { it.ruleId == targetId }
            }
        } else {
            localEditingKeywordRuleId?.let { targetId ->
                savedKeywordRules.firstOrNull { it.ruleId == targetId }
            }
        }
    val pendingDeleteMoveRule =
        (
            if (isSmartSortingManagedExternally) {
                smartSortingEditorState.pendingDeleteMoveRuleId
            } else {
                localPendingDeleteMoveRuleId
            }
        )?.let { targetId -> savedMoveRules.firstOrNull { it.ruleId == targetId } }
    val pendingDeleteKeywordRule =
        (
            if (isSmartSortingManagedExternally) {
                smartSortingEditorState.pendingDeleteKeywordRuleId
            } else {
                localPendingDeleteKeywordRuleId
            }
        )?.let { targetId -> savedKeywordRules.firstOrNull { it.ruleId == targetId } }
    val pendingDeleteFolder =
        (
            if (isSmartSortingManagedExternally) {
                smartSortingEditorState.pendingDeleteFolderId
            } else {
                localPendingDeleteFolderId
            }
        )?.let { targetId -> customFolders.firstOrNull { it.folderId == targetId } }

    SettingsCardSurface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsTestTags.SETTINGS_SMART_SORTING_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (showTitle) {
                    Text(
                        text = stringResource(R.string.settings_smart_sorting_title),
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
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

            if (showCollapseToggle) {
                OutlinedButton(
                    onClick = {
                        val nextExpanded = !isManagerExpanded
                        if (isSmartSortingManagedExternally) {
                            smartSortingEditorActions.onToggleExpanded(nextExpanded)
                        } else {
                            localIsManagerExpanded = nextExpanded
                        }
                    },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .disclosureState(isManagerExpanded)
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
            }

            if (isManagerExpanded) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                if (savedMoveRules.isEmpty()) {
                    AccessibleInlineStatusText(
                        text = stringResource(R.string.settings_smart_sorting_no_rules),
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
                                    onClick = {
                                        if (isSmartSortingManagedExternally) {
                                            smartSortingEditorActions.onOpenEditMoveRule(rule)
                                        } else {
                                            localEditingMoveRuleId = rule.ruleId
                                        }
                                    },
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
                                    onClick = {
                                        if (isSmartSortingManagedExternally) {
                                            smartSortingEditorActions.onRequestDeleteMoveRule(rule.ruleId)
                                        } else {
                                            localPendingDeleteMoveRuleId = rule.ruleId
                                        }
                                    },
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
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )

                if (savedKeywordRules.isEmpty()) {
                    AccessibleInlineStatusText(
                        text = stringResource(R.string.settings_smart_sorting_no_keyword_rules),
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
                                        if (isSmartSortingManagedExternally) {
                                            smartSortingEditorActions.onOpenEditKeywordRule(kwRule)
                                        } else {
                                            localEditingKeywordRuleId = kwRule.ruleId
                                            localShowKeywordRuleEditor = true
                                        }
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
                                    onClick = {
                                        if (isSmartSortingManagedExternally) {
                                            smartSortingEditorActions.onRequestDeleteKeywordRule(kwRule.ruleId)
                                        } else {
                                            localPendingDeleteKeywordRuleId = kwRule.ruleId
                                        }
                                    },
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
                        if (isSmartSortingManagedExternally) {
                            smartSortingEditorActions.onOpenCreateKeywordRule()
                        } else {
                            localEditingKeywordRuleId = null
                            localShowKeywordRuleEditor = true
                        }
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
                    AccessibleInlineStatusText(
                        text = stringResource(R.string.settings_smart_sorting_no_folders),
                    )
                } else {
                    val isDarkTheme = MaterialTheme.colorScheme.surface.luminance() < 0.5f
                    customFolders.forEachIndexed { index, folder ->
                        SettingsCustomFolderRow(
                            folder = folder,
                            canMoveUp = index > 0,
                            canMoveDown = index < customFolders.lastIndex,
                            isDarkTheme = isDarkTheme,
                            onMoveUp = { onMoveCustomFolder(folder.folderId, true) },
                            onMoveDown = { onMoveCustomFolder(folder.folderId, false) },
                            onEdit = {
                                when {
                                    isSmartSortingManagedExternally ->
                                        smartSortingEditorActions.onOpenEditFolder(folder)
                                    isFolderEditorManagedExternally ->
                                        onOpenEditCustomFolderDialog?.invoke(folder)
                                    else -> localRenamingFolderId = folder.folderId
                                }
                            },
                            onDelete = {
                                if (isSmartSortingManagedExternally) {
                                    smartSortingEditorActions.onRequestDeleteFolder(folder.folderId)
                                } else {
                                    localPendingDeleteFolderId = folder.folderId
                                }
                            },
                        )
                    }
                }

                OutlinedButton(
                    onClick = {
                        when {
                            isSmartSortingManagedExternally ->
                                smartSortingEditorActions.onOpenCreateFolder()
                            isFolderEditorManagedExternally ->
                                onOpenCreateCustomFolderDialog?.invoke()
                            else -> localShowCreateFolderDialog = true
                        }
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

            PrivateSmsPrimaryButton(
                onClick = onResortAllMessages,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(SettingsTestTags.SETTINGS_SMART_SORTING_RESORT_BUTTON),
                shape = CircleShape,
            ) {
                Text(
                    text = stringResource(R.string.settings_smart_sorting_resort_cta),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }

    if (isFolderEditorManagedExternally) {
        when (effectiveCustomFolderEditorState?.mode) {
            CustomFolderEditorMode.CREATE ->
                CreateCustomFolderDialog(
                    customFolders = customFolders,
                    onCreate = onCreateCustomFolder,
                    onCreateWithStyle = onCreateCustomFolderWithStyle,
                    onDismiss = {
                        if (isSmartSortingManagedExternally) {
                            smartSortingEditorActions.onDismissCustomFolderDialog()
                        } else {
                            onDismissCustomFolderDialog?.invoke()
                        }
                    },
                    isSaving = effectiveCustomFolderEditorState.isSaving,
                    errorMessage = effectiveCustomFolderEditorState.errorMessage,
                    onClearError = {
                        if (isSmartSortingManagedExternally) {
                            smartSortingEditorActions.onClearCustomFolderError()
                        } else {
                            onClearCustomFolderEditorError?.invoke()
                        }
                    },
                    draft = smartSortingEditorState?.customFolderDraft,
                    onDraftChange = smartSortingEditorActions?.onUpdateCustomFolderDraft,
                )
            CustomFolderEditorMode.EDIT -> {
                val targetFolder =
                    effectiveCustomFolderEditorState.targetFolder
                        ?: smartSortingEditorState?.customFolderTargetId?.let { targetId ->
                            customFolders.firstOrNull { it.folderId == targetId }
                        }
                if (targetFolder != null) {
                    RenameCustomFolderDialog(
                        folder = targetFolder,
                        customFolders = customFolders,
                        onRename = onRenameCustomFolder,
                        onUpdateFolder = onUpdateCustomFolder,
                        onDismiss = {
                            if (isSmartSortingManagedExternally) {
                                smartSortingEditorActions.onDismissCustomFolderDialog()
                            } else {
                                onDismissCustomFolderDialog?.invoke()
                            }
                        },
                        isSaving = effectiveCustomFolderEditorState.isSaving,
                        errorMessage = effectiveCustomFolderEditorState.errorMessage,
                        onClearError = {
                            if (isSmartSortingManagedExternally) {
                                smartSortingEditorActions.onClearCustomFolderError()
                            } else {
                                onClearCustomFolderEditorError?.invoke()
                            }
                        },
                        draft = smartSortingEditorState?.customFolderDraft,
                        onDraftChange = smartSortingEditorActions?.onUpdateCustomFolderDraft,
                    )
                }
            }
            null -> Unit
        }
    } else {
        if (localShowCreateFolderDialog) {
            CreateCustomFolderDialog(
                customFolders = customFolders,
                onCreate = { trimmed ->
                    onCreateCustomFolder(trimmed)
                    localShowCreateFolderDialog = false
                },
                onCreateWithStyle =
                    onCreateCustomFolderWithStyle?.let { handler ->
                        { trimmed, iconKey, accentColorKey ->
                            handler(trimmed, iconKey, accentColorKey)
                            localShowCreateFolderDialog = false
                        }
                    },
                onDismiss = { localShowCreateFolderDialog = false },
            )
        }

        val folderToRename = localRenamingFolderId?.let { id -> customFolders.firstOrNull { it.folderId == id } }
        if (folderToRename != null) {
            RenameCustomFolderDialog(
                folder = folderToRename,
                customFolders = customFolders,
                onRename = { oldName, newName ->
                    onRenameCustomFolder(oldName, newName)
                    localRenamingFolderId = null
                },
                onUpdateFolder =
                    onUpdateCustomFolder?.let { handler ->
                        { folderId, oldName, newName, iconKey, accentColorKey ->
                            handler(folderId, oldName, newName, iconKey, accentColorKey)
                            localRenamingFolderId = null
                        }
                    },
                onDismiss = { localRenamingFolderId = null },
            )
        }
    }

    if (moveRuleToEdit != null) {
        EditMoveRuleSheet(
            rule = moveRuleToEdit,
            customFolders = customFolders,
            onDismiss = {
                if (isSmartSortingManagedExternally) {
                    smartSortingEditorActions.onDismissMoveRuleEditor()
                } else {
                    localEditingMoveRuleId = null
                }
            },
            onSave = { ruleId, category, scope, customFolder ->
                if (isSmartSortingManagedExternally) {
                    smartSortingEditorActions.onDismissMoveRuleEditor()
                } else {
                    localEditingMoveRuleId = null
                }
                onUpdateMoveRule(ruleId, category, scope, customFolder)
            },
            draft = smartSortingEditorState?.moveRuleEditor,
            onDraftChange = smartSortingEditorActions?.onUpdateMoveRuleDraft,
        )
    }

    if (showKeywordRuleEditor) {
        KeywordRuleEditorSheet(
            editingRule = editingKeywordRule,
            customFolders = customFolders,
            onDismiss = {
                if (isSmartSortingManagedExternally) {
                    smartSortingEditorActions.onDismissKeywordRuleEditor()
                } else {
                    localShowKeywordRuleEditor = false
                    localEditingKeywordRuleId = null
                }
            },
            onSave = { ruleId, keyword, strategy, category, customFolder ->
                if (isSmartSortingManagedExternally) {
                    smartSortingEditorActions.onDismissKeywordRuleEditor()
                } else {
                    localShowKeywordRuleEditor = false
                    localEditingKeywordRuleId = null
                }
                onSaveKeywordRule(ruleId, keyword, strategy, category, customFolder)
            },
            draft = smartSortingEditorState?.keywordRuleEditor,
            onDraftChange = smartSortingEditorActions?.onUpdateKeywordRuleDraft,
        )
    }

    SmartSortingDeleteConfirmDialogs(
        pendingDeleteMoveRule = pendingDeleteMoveRule,
        pendingDeleteKeywordRule = pendingDeleteKeywordRule,
        pendingDeleteFolder = pendingDeleteFolder,
        onDismissMoveRule = {
            if (isSmartSortingManagedExternally) {
                smartSortingEditorActions.onDismissDeleteMoveRule()
            } else {
                localPendingDeleteMoveRuleId = null
            }
        },
        onConfirmDeleteMoveRule = { rule ->
            if (isSmartSortingManagedExternally) {
                smartSortingEditorActions.onDismissDeleteMoveRule()
            } else {
                localPendingDeleteMoveRuleId = null
            }
            onDeleteMoveRule(rule.ruleId)
        },
        onDismissKeywordRule = {
            if (isSmartSortingManagedExternally) {
                smartSortingEditorActions.onDismissDeleteKeywordRule()
            } else {
                localPendingDeleteKeywordRuleId = null
            }
        },
        onConfirmDeleteKeywordRule = { kwRule ->
            if (isSmartSortingManagedExternally) {
                smartSortingEditorActions.onDismissDeleteKeywordRule()
            } else {
                localPendingDeleteKeywordRuleId = null
            }
            onDeleteKeywordRule(kwRule.ruleId)
        },
        onDismissFolder = {
            if (isSmartSortingManagedExternally) {
                smartSortingEditorActions.onDismissDeleteFolder()
            } else {
                localPendingDeleteFolderId = null
            }
        },
        onConfirmDeleteFolder = { folder ->
            if (isSmartSortingManagedExternally) {
                smartSortingEditorActions.onDismissDeleteFolder()
            } else {
                localPendingDeleteFolderId = null
            }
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
