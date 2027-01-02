package com.mysmsapp.privatesms.feature.backup.ui

import android.content.res.Resources
import android.text.format.DateFormat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsNavigationCard
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.topOnly
import com.mysmsapp.privatesms.feature.backup.R
import java.util.Locale

internal enum class BackupSubScreen {
    HUB,
    CLOUD_SYNC_SCHEDULE,
    SECURITY_RECOVERY,
    CONTENT_SELECTION,
    IMPORT_EXPORT,
    ARCHIVE_VIEWER,
}

object BackupHubTestTags {
    const val TOP_BAR_BACK_BUTTON = "backup_top_bar_back_btn"
    const val TOP_BAR_TITLE = "backup_top_bar_title"
    const val RESTORE_CARD = "backup_restore_card"
    const val RESTORE_BACKUP_BTN = "restore_backup_btn"
    const val RESTORE_SOURCE_CHOOSER_SHEET = "restore_source_chooser_sheet"
    const val RESTORE_PROGRESS_STAGE_LABEL = "restore_progress_stage_label"
    const val BACKUP_PROGRESS_STAGE_LABEL = "backup_progress_stage_label"
    const val VERIFY_CREDENTIALS_ROW = "verify_credentials_row"
    const val HUB_CARD_CLOUD_SYNC_SCHEDULE = "backup_hub_card_cloud_sync_schedule"
    const val HUB_CARD_SECURITY_RECOVERY = "backup_hub_card_security_recovery"
    const val HUB_CARD_CONTENT_SELECTION = "backup_hub_card_content_selection"
    const val HUB_CARD_IMPORT_EXPORT = "backup_hub_card_import_export"
}

@Composable
internal fun BackupSubScreen.titleText(isDriveSupportedInFlavor: Boolean = true): String =
    when (this) {
        BackupSubScreen.HUB -> stringResource(R.string.backup_top_bar_title)
        BackupSubScreen.CLOUD_SYNC_SCHEDULE ->
            if (isDriveSupportedInFlavor) {
                stringResource(R.string.backup_hub_cloud_sync_schedule_title)
            } else {
                stringResource(R.string.backup_schedule_retention_header)
            }
        BackupSubScreen.SECURITY_RECOVERY -> stringResource(R.string.backup_hub_security_recovery_title)
        BackupSubScreen.CONTENT_SELECTION -> stringResource(R.string.backup_content_title)
        BackupSubScreen.IMPORT_EXPORT -> stringResource(R.string.backup_import_export_title)
        BackupSubScreen.ARCHIVE_VIEWER -> stringResource(R.string.backup_viewer_title)
    }

@Composable
internal fun BackupRestoreCard(
    state: BackupSettingsUiState,
    onClickRestoreFile: () -> Unit,
    onClickRestoreFolder: () -> Unit,
    onClickRestoreDrive: () -> Unit,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    var showRestoreSourceSheet by rememberSaveable { mutableStateOf(false) }

    val activeRestoreLabel =
        state.restoreProgressLabel
            ?: when (state.activeRestoreSource) {
                ActiveRestoreSource.SAF_FOLDER -> stringResource(R.string.backup_restore_stage_restoring_folder)
                ActiveRestoreSource.GOOGLE_DRIVE -> stringResource(R.string.backup_restore_stage_restoring_drive)
                ActiveRestoreSource.FILE -> stringResource(R.string.backup_restore_stage_restoring_file)
                null -> stringResource(R.string.backup_restoring_archive)
            }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(BackupHubTestTags.RESTORE_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.backup_restore_card_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )

            Text(
                text =
                    if (state.isDriveSupportedInFlavor) {
                        stringResource(R.string.backup_restore_card_summary_with_drive)
                    } else {
                        stringResource(R.string.backup_restore_card_summary_local_only)
                    },
                style = MaterialTheme.typography.bodySmall,
                color = extendedColors.subtleText,
            )

            PrivateSmsOutlinedButton(
                onClick = { showRestoreSourceSheet = true },
                enabled = !state.isRestoring,
                shape = MaterialTheme.shapes.medium,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(BackupHubTestTags.RESTORE_BACKUP_BTN),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Restore,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text =
                        if (state.isRestoring) {
                            activeRestoreLabel
                        } else {
                            stringResource(R.string.backup_restore_button)
                        },
                    style = MaterialTheme.typography.labelLarge,
                )
            }

            if (state.isRestoring) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    AccessibleProgressIndicator(
                        contentDescription = stringResource(R.string.backup_restoring_progress_cd),
                        variant = AccessibleProgressIndicatorVariant.Linear,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag("restore_progress_indicator"),
                        color = extendedColors.accentForeground,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    )
                    Text(
                        text = activeRestoreLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier =
                            Modifier
                                .semantics { liveRegion = LiveRegionMode.Polite }
                                .testTag(BackupHubTestTags.RESTORE_PROGRESS_STAGE_LABEL),
                    )
                }
            }
        }
    }

    if (showRestoreSourceSheet && !state.isRestoring) {
        RestoreSourceChooserSheet(
            isDriveSupportedInFlavor = state.isDriveSupportedInFlavor,
            onDismiss = { showRestoreSourceSheet = false },
            onChooseFolder = {
                showRestoreSourceSheet = false
                onClickRestoreFolder()
            },
            onChooseFile = {
                showRestoreSourceSheet = false
                onClickRestoreFile()
            },
            onChooseDrive = {
                showRestoreSourceSheet = false
                onClickRestoreDrive()
            },
        )
    }
}

@Composable
private fun RestoreSourceChooserSheet(
    isDriveSupportedInFlavor: Boolean,
    onDismiss: () -> Unit,
    onChooseFolder: () -> Unit,
    onChooseFile: () -> Unit,
    onChooseDrive: () -> Unit,
) {
    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        testTag = BackupHubTestTags.RESTORE_SOURCE_CHOOSER_SHEET,
        shape = MaterialTheme.shapes.extraLarge.topOnly(),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SectionHeader(
                    title = stringResource(R.string.backup_restore_source_sheet_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.backup_restore_source_sheet_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            RestoreSourceOptionCard(
                title = stringResource(R.string.backup_restore_from_folder),
                subtitle = stringResource(R.string.backup_restore_source_folder_subtitle),
                icon = Icons.Outlined.Folder,
                testTag = "restore_saf_folder_btn",
                onClick = onChooseFolder,
            )

            RestoreSourceOptionCard(
                title = stringResource(R.string.backup_restore_from_file),
                subtitle = stringResource(R.string.backup_restore_source_file_subtitle),
                icon = Icons.Outlined.Restore,
                testTag = "restore_psmsbak_btn",
                onClick = onChooseFile,
            )

            if (isDriveSupportedInFlavor) {
                RestoreSourceOptionCard(
                    title = stringResource(R.string.backup_restore_from_drive),
                    subtitle = stringResource(R.string.backup_restore_source_drive_subtitle),
                    icon = Icons.Outlined.CloudDownload,
                    testTag = "restore_drive_btn",
                    onClick = onChooseDrive,
                )
            }
        }
    }
}

@Composable
private fun RestoreSourceOptionCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    testTag: String,
    onClick: () -> Unit,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    Surface(
        onClick = onClick,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, extendedColors.controlBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .semantics { role = Role.Button }
                .testTag(testTag),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = extendedColors.subtleText,
                )
            }
        }
    }
}

@Composable
internal fun BackupHubNavigationSection(
    state: BackupSettingsUiState,
    onNavigateToSubScreen: (BackupSubScreen) -> Unit,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val is24Hour = DateFormat.is24HourFormat(LocalContext.current)
    val locale = LocalLocale.current.platformLocale
    val resources = LocalResources.current

    val cloudSyncSummary =
        formatCloudSyncHubSummary(
            state = state,
            is24Hour = is24Hour,
            locale = locale,
            resources = resources,
        )
    val securitySummary =
        if (state.credentialRecoveryNotice != null) {
            stringResource(R.string.backup_hub_security_recovery_reset_summary)
        } else {
            stringResource(R.string.backup_hub_security_recovery_summary)
        }
    val contentSummary = formatBackupContentHubSummary(state = state, resources = resources)
    val importExportSummary =
        when {
            state.isImportingXml -> state.xmlImportProgressLabel ?: stringResource(R.string.backup_importing_xml_btn)
            state.isExportingPlaintext ->
                state.plaintextExportProgressLabel ?: stringResource(R.string.backup_exporting_plaintext_btn)
            else -> stringResource(R.string.backup_hub_import_export_summary)
        }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeader(
            title = stringResource(R.string.backup_hub_settings_section_title),
            style = MaterialTheme.typography.labelLarge,
            color = extendedColors.subtleText,
            modifier = Modifier.padding(horizontal = 4.dp),
        )

        BackupHubCategoryCard(
            title =
                if (state.isDriveSupportedInFlavor) {
                    stringResource(R.string.backup_hub_cloud_sync_schedule_title)
                } else {
                    stringResource(R.string.backup_schedule_retention_header)
                },
            summary = cloudSyncSummary,
            icon = if (state.isDriveSupportedInFlavor) Icons.Outlined.Cloud else Icons.Outlined.Schedule,
            cardTestTag = BackupHubTestTags.HUB_CARD_CLOUD_SYNC_SCHEDULE,
            onClick = { onNavigateToSubScreen(BackupSubScreen.CLOUD_SYNC_SCHEDULE) },
        )

        BackupHubCategoryCard(
            title = stringResource(R.string.backup_hub_security_recovery_title),
            summary = securitySummary,
            icon = Icons.Outlined.Lock,
            cardTestTag = BackupHubTestTags.HUB_CARD_SECURITY_RECOVERY,
            onClick = { onNavigateToSubScreen(BackupSubScreen.SECURITY_RECOVERY) },
        )

        BackupHubCategoryCard(
            title = stringResource(R.string.backup_content_title),
            summary = contentSummary,
            icon = Icons.Outlined.Checklist,
            cardTestTag = BackupHubTestTags.HUB_CARD_CONTENT_SELECTION,
            onClick = { onNavigateToSubScreen(BackupSubScreen.CONTENT_SELECTION) },
        )

        BackupHubCategoryCard(
            title = stringResource(R.string.backup_import_export_title),
            summary = importExportSummary,
            icon = Icons.Outlined.SwapHoriz,
            cardTestTag = BackupHubTestTags.HUB_CARD_IMPORT_EXPORT,
            onClick = { onNavigateToSubScreen(BackupSubScreen.IMPORT_EXPORT) },
        )
    }
}

@Composable
internal fun BackupHubCategoryCard(
    title: String,
    summary: String,
    icon: ImageVector,
    cardTestTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val openCd = stringResource(R.string.backup_hub_open_chevron_cd, title)
    PrivateSmsNavigationCard(
        title = title,
        summary = summary,
        onClickLabel = openCd,
        onClick = onClick,
        modifier = modifier.testTag(cardTestTag),
        leadingIcon = icon,
        titleStyle = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        shape = MaterialTheme.shapes.medium,
        minHeight = 64.dp,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    )
}

@Composable
internal fun BackupScheduleAndRetentionSection(
    state: BackupSettingsUiState,
    onClickSchedule: () -> Unit,
    onClickRetention: () -> Unit,
    showTitle: Boolean = true,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val is24Hour = DateFormat.is24HourFormat(LocalContext.current)
    val locale = LocalLocale.current.platformLocale
    val resources = LocalResources.current

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (showTitle) {
            SectionHeader(
                title = stringResource(R.string.backup_schedule_retention_header),
                style = MaterialTheme.typography.labelLarge,
                color = extendedColors.subtleText,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column {
                SettingsActionRow(
                    icon = Icons.Outlined.Schedule,
                    label =
                        formatBackupScheduleSummary(
                            config = state.scheduleConfig,
                            isDriveSupportedInFlavor = state.isDriveSupportedInFlavor,
                            isDriveSyncEnabled = state.driveStatus.enabled,
                            is24Hour = is24Hour,
                            locale = locale,
                            resources = resources,
                        ),
                    onClick = onClickSchedule,
                    testTag = "schedule_row",
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHigh)
                SettingsActionRow(
                    icon = Icons.Outlined.Inventory2,
                    label = formatBackupRetentionSummary(state.scheduleConfig, resources),
                    onClick = onClickRetention,
                    testTag = "retention_row",
                )
            }
        }
    }
}

@Composable
internal fun BackupSecurityAndRecoverySection(
    onClickSetPassphrase: () -> Unit,
    onClickRecoveryKey: () -> Unit,
    onClickVerifyCredentials: () -> Unit = {},
    showTitle: Boolean = true,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (showTitle) {
            SectionHeader(
                title = stringResource(R.string.backup_security_recovery_header),
                style = MaterialTheme.typography.labelLarge,
                color = extendedColors.subtleText,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column {
                SettingsActionRow(
                    icon = Icons.Outlined.Lock,
                    label = stringResource(R.string.backup_set_passphrase_row),
                    onClick = onClickSetPassphrase,
                    testTag = "set_passphrase_row",
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHigh)
                SettingsActionRow(
                    icon = Icons.Outlined.Key,
                    label = stringResource(R.string.backup_view_recovery_key_row),
                    onClick = onClickRecoveryKey,
                    testTag = "recovery_key_row",
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHigh)
                SettingsActionRow(
                    icon = Icons.Outlined.VerifiedUser,
                    label = stringResource(R.string.backup_verify_credentials_row),
                    onClick = onClickVerifyCredentials,
                    testTag = BackupHubTestTags.VERIFY_CREDENTIALS_ROW,
                )
            }
        }
    }
}

internal fun formatCloudSyncHubSummary(
    state: BackupSettingsUiState,
    is24Hour: Boolean,
    locale: Locale,
    resources: Resources,
): String {
    val scheduleSummary =
        formatBackupScheduleSummary(
            config = state.scheduleConfig,
            isDriveSupportedInFlavor = state.isDriveSupportedInFlavor,
            isDriveSyncEnabled = state.driveStatus.enabled,
            is24Hour = is24Hour,
            locale = locale,
            resources = resources,
        )
    if (!state.isDriveSupportedInFlavor) {
        val retentionSummary = formatBackupRetentionSummary(state.scheduleConfig, resources)
        return resources.getString(R.string.backup_hub_summary_join, scheduleSummary, retentionSummary)
    }
    val driveSummary =
        when {
            state.driveStatus.enabled && state.driveBannerAlert != null ->
                resources.getString(R.string.backup_hub_drive_status_attention)
            state.driveStatus.enabled -> resources.getString(R.string.backup_hub_drive_status_on)
            else -> resources.getString(R.string.backup_hub_drive_status_off)
        }
    return resources.getString(R.string.backup_hub_summary_join, scheduleSummary, driveSummary)
}

internal fun formatBackupContentHubSummary(
    state: BackupSettingsUiState,
    resources: Resources,
): String {
    val base = state.contentSelection.summaryLabel(resources)
    return if (state.contentSelection.hasScopeFilters) {
        resources.getString(
            R.string.backup_hub_summary_join,
            base,
            resources.getString(R.string.backup_hub_content_filtered_suffix),
        )
    } else {
        base
    }
}
