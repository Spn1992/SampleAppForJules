package com.mysmsapp.privatesms.feature.backup.ui

import android.content.res.Resources
import android.text.format.DateFormat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.feature.backup.R
import java.util.Locale

internal enum class BackupSubScreen {
    HUB,
    CLOUD_SYNC_SCHEDULE,
    SECURITY_RECOVERY,
    CONTENT_SELECTION,
    IMPORT_EXPORT,
}

object BackupHubTestTags {
    const val TOP_BAR_BACK_BUTTON = "backup_top_bar_back_btn"
    const val TOP_BAR_TITLE = "backup_top_bar_title"
    const val RESTORE_CARD = "backup_restore_card"
    const val HUB_CARD_CLOUD_SYNC_SCHEDULE = "backup_hub_card_cloud_sync_schedule"
    const val HUB_CARD_SECURITY_RECOVERY = "backup_hub_card_security_recovery"
    const val HUB_CARD_CONTENT_SELECTION = "backup_hub_card_content_selection"
    const val HUB_CARD_IMPORT_EXPORT = "backup_hub_card_import_export"
}

@Composable
internal fun BackupSubScreen.titleText(): String =
    when (this) {
        BackupSubScreen.HUB -> stringResource(R.string.backup_top_bar_title)
        BackupSubScreen.CLOUD_SYNC_SCHEDULE -> stringResource(R.string.backup_hub_cloud_sync_schedule_title)
        BackupSubScreen.SECURITY_RECOVERY -> stringResource(R.string.backup_hub_security_recovery_title)
        BackupSubScreen.CONTENT_SELECTION -> stringResource(R.string.backup_content_title)
        BackupSubScreen.IMPORT_EXPORT -> stringResource(R.string.backup_import_export_title)
    }

@Composable
internal fun BackupRestoreCard(
    state: BackupSettingsUiState,
    onClickRestoreFile: () -> Unit,
    onClickRestoreFolder: () -> Unit,
    onClickRestoreDrive: () -> Unit,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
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

            Button(
                onClick = onClickRestoreFile,
                enabled = !state.isRestoring,
                shape = MaterialTheme.shapes.medium,
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        contentColor = MaterialTheme.colorScheme.primary,
                    ),
                elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("restore_psmsbak_btn"),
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
                            stringResource(R.string.backup_restoring_archive)
                        } else {
                            stringResource(R.string.backup_restore_from_file)
                        },
                    style = MaterialTheme.typography.labelLarge,
                )
            }

            OutlinedButton(
                onClick = onClickRestoreFolder,
                enabled = !state.isRestoring,
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, extendedColors.controlBorder),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("restore_saf_folder_btn"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Folder,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.backup_restore_from_folder),
                    style = MaterialTheme.typography.labelLarge,
                )
            }

            if (state.isDriveSupportedInFlavor) {
                OutlinedButton(
                    onClick = onClickRestoreDrive,
                    enabled = !state.isRestoring,
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, extendedColors.controlBorder),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("restore_drive_btn"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.CloudDownload,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.backup_restore_from_drive),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }

            if (state.isRestoring) {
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
            title = stringResource(R.string.backup_hub_cloud_sync_schedule_title),
            summary = cloudSyncSummary,
            icon = Icons.Outlined.Cloud,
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
    val extendedColors = LocalPrivateSmsExtendedColors.current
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
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, extendedColors.cardBorder),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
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
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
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
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
internal fun BackupScheduleAndRetentionSection(
    state: BackupSettingsUiState,
    onClickSchedule: () -> Unit,
    onClickRetention: () -> Unit,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val is24Hour = DateFormat.is24HourFormat(LocalContext.current)
    val locale = LocalLocale.current.platformLocale
    val resources = LocalResources.current

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader(
            title = stringResource(R.string.backup_schedule_retention_header),
            style = MaterialTheme.typography.labelLarge,
            color = extendedColors.subtleText,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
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
                    label = stringResource(R.string.backup_retention_keep_last, state.scheduleConfig.keepLastN),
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
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader(
            title = stringResource(R.string.backup_security_recovery_header),
            style = MaterialTheme.typography.labelLarge,
            color = extendedColors.subtleText,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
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
            is24Hour = is24Hour,
            locale = locale,
            resources = resources,
        )
    if (!state.isDriveSupportedInFlavor) {
        val retentionSummary = resources.getString(R.string.backup_retention_keep_last, state.scheduleConfig.keepLastN)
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
