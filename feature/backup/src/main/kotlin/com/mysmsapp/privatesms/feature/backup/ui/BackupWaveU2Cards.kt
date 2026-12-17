package com.mysmsapp.privatesms.feature.backup.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSwitch
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.feature.backup.export.PlaintextExportFormat
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection

object BackupWaveU2TestTags {
    const val SCHEDULE_CHARGING_ONLY_SWITCH = "schedule_charging_only_switch"
    const val CONTENT_SELECTION_CARD = "backup_content_selection_card"
    const val CONTENT_MMS_ATTACHMENTS_SWITCH = "backup_content_mms_attachments_switch"
    const val CONTENT_RULES_SWITCH = "backup_content_rules_switch"
    const val CONTENT_REMINDERS_SWITCH = "backup_content_reminders_switch"
    const val CONTENT_FINANCE_SWITCH = "backup_content_finance_switch"
    const val CONTENT_SETTINGS_SWITCH = "backup_content_settings_switch"
    const val DELETE_ALL_CLOUD_BACKUPS_BTN = "backup_delete_all_cloud_btn"
    const val DELETE_ALL_CLOUD_CONFIRM_DIALOG = "backup_delete_all_cloud_dialog"
    const val DELETE_ALL_CLOUD_CONFIRM_BTN = "backup_delete_all_cloud_confirm_btn"
    const val IMPORT_EXPORT_CARD = "backup_import_export_card"
    const val IMPORT_XML_BTN = "backup_import_xml_btn"
    const val EXPORT_PLAINTEXT_BTN = "backup_export_plaintext_btn"
    const val EXPORT_PLAINTEXT_CANCEL_BTN = "backup_export_plaintext_cancel_btn"
    const val EXPORT_PLAINTEXT_DIALOG = "backup_export_plaintext_dialog"
    const val EXPORT_PLAINTEXT_INCLUDE_VAULT_CHECKBOX = "backup_export_plaintext_include_vault_checkbox"
    const val EXPORT_PLAINTEXT_CONFIRM_BTN = "backup_export_plaintext_confirm_btn"
}

@Composable
internal fun BackupContentSelectionCard(
    selection: BackupContentSelection,
    onUpdateSelection: (BackupContentSelection) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(12.dp),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(BackupWaveU2TestTags.CONTENT_SELECTION_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Backup content",
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text =
                    "SMS messages are always included to preserve messaging integrity. " +
                        "Choose optional datasets to include in new encrypted backups.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            ContentToggleRow(
                title = "MMS attachments",
                subtitle = "Encrypt and back up photo/video/file sidecar blobs",
                checked = selection.includeMmsAttachments,
                onCheckedChange = { onUpdateSelection(selection.copy(includeMmsAttachments = it)) },
                testTag = BackupWaveU2TestTags.CONTENT_MMS_ATTACHMENTS_SWITCH,
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHigh)
            ContentToggleRow(
                title = "Smart-sorting rules",
                subtitle = "Saved sender move rules and custom categories",
                checked = selection.includeRules,
                onCheckedChange = { onUpdateSelection(selection.copy(includeRules = it)) },
                testTag = BackupWaveU2TestTags.CONTENT_RULES_SWITCH,
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHigh)
            ContentToggleRow(
                title = "Reminders",
                subtitle = "Scheduled bill, OTP, and travel reminders",
                checked = selection.includeReminders,
                onCheckedChange = { onUpdateSelection(selection.copy(includeReminders = it)) },
                testTag = BackupWaveU2TestTags.CONTENT_REMINDERS_SWITCH,
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHigh)
            ContentToggleRow(
                title = "Finance passbook",
                subtitle = "Extracted transaction records and categories",
                checked = selection.includeFinance,
                onCheckedChange = { onUpdateSelection(selection.copy(includeFinance = it)) },
                testTag = BackupWaveU2TestTags.CONTENT_FINANCE_SWITCH,
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHigh)
            ContentToggleRow(
                title = "App settings",
                subtitle = "Backup preferences and configuration metadata",
                checked = selection.includeSettings,
                onCheckedChange = { onUpdateSelection(selection.copy(includeSettings = it)) },
                testTag = BackupWaveU2TestTags.CONTENT_SETTINGS_SWITCH,
            )
        }
    }
}

@Composable
private fun ContentToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        PrivateSmsSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag),
        )
    }
}

@Composable
internal fun BackupImportAndPlaintextExportCard(
    isImportingXml: Boolean,
    xmlImportProgressLabel: String?,
    isExportingPlaintext: Boolean,
    plaintextExportProgressLabel: String?,
    onClickImportXml: () -> Unit,
    onClickExportPlaintext: () -> Unit,
    onCancelPlaintextExport: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(12.dp),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(BackupWaveU2TestTags.IMPORT_EXPORT_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Import & plaintext export",
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text =
                    "Import messages from SMS Backup & Restore (.xml) with automatic deduplication, " +
                        "or export unencrypted TXT, CSV, JSON, or PDF archives with OTP codes redacted.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            OutlinedButton(
                onClick = onClickImportXml,
                enabled = !isImportingXml && !isExportingPlaintext,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(BackupWaveU2TestTags.IMPORT_XML_BTN),
                shape = CircleShape,
            ) {
                Text(
                    text = if (isImportingXml) "Importing XML…" else "Import SMS Backup & Restore (.xml)",
                    style = MaterialTheme.typography.labelLarge,
                )
            }

            if (!xmlImportProgressLabel.isNullOrBlank()) {
                Text(
                    text = xmlImportProgressLabel,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            OutlinedButton(
                onClick = onClickExportPlaintext,
                enabled = !isExportingPlaintext && !isImportingXml,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_BTN),
                shape = CircleShape,
            ) {
                Text(
                    text = if (isExportingPlaintext) "Exporting plaintext…" else "Export plaintext (TXT / CSV / JSON / PDF)",
                    style = MaterialTheme.typography.labelLarge,
                )
            }

            if (!plaintextExportProgressLabel.isNullOrBlank()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = plaintextExportProgressLabel,
                        modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (isExportingPlaintext) {
                        TextButton(
                            onClick = onCancelPlaintextExport,
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_CANCEL_BTN),
                        ) {
                            Text("Cancel")
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PlaintextExportConfirmationDialog(
    onDismiss: () -> Unit,
    onConfirm: (format: PlaintextExportFormat, includeVaultAndTrash: Boolean) -> Unit,
) {
    var selectedFormat by remember { mutableStateOf(PlaintextExportFormat.TXT) }
    var includeVaultAndTrash by remember { mutableStateOf(false) }

    AlertDialog(
        modifier = Modifier.testTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_DIALOG),
        onDismissRequest = onDismiss,
        title = { Text("Export unencrypted plaintext?") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text =
                        "Warning: Plaintext exports are NOT encrypted. Anyone with access to the saved " +
                            "file can read your messages. Detected OTP codes are automatically redacted as ••••••.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    fontWeight = FontWeight.Medium,
                )

                Column(
                    modifier = Modifier.selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    PlaintextExportFormat.entries.forEach { format ->
                        val selected = selectedFormat == format
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .selectable(
                                        selected = selected,
                                        role = Role.RadioButton,
                                        onClick = { selectedFormat = format },
                                    ).testTag("export_format_${format.name.lowercase()}"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = selected, onClick = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = format.displayName,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }

                HorizontalDivider()

                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = includeVaultAndTrash,
                        onCheckedChange = { includeVaultAndTrash = it },
                        modifier = Modifier.testTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_INCLUDE_VAULT_CHECKBOX),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Include Private Vault & Recycle Bin messages (excluded by default)",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(selectedFormat, includeVaultAndTrash) },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONFIRM_BTN),
            ) {
                Text("Export unencrypted")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Cancel")
            }
        },
    )
}

@Composable
internal fun DeleteAllCloudBackupsDialog(
    scopeMode: DriveSyncScopeMode,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val scopeLabel =
        when (scopeMode) {
            DriveSyncScopeMode.DRIVE_FILE_VISIBLE -> "PrivateSMS Backups (drive.file)"
            DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN -> "Hidden appDataFolder (drive.appdata)"
        }
    AlertDialog(
        modifier = Modifier.testTag(BackupWaveU2TestTags.DELETE_ALL_CLOUD_CONFIRM_DIALOG),
        onDismissRequest = onDismiss,
        title = { Text("Delete all cloud backups?") },
        text = {
            Text(
                "This permanently deletes all encrypted .psmsbak archives and sidecar attachment blobs " +
                    "in Google Drive ($scopeLabel). Local backups in your SAF folder and messages on this " +
                    "device are not affected.",
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(BackupWaveU2TestTags.DELETE_ALL_CLOUD_CONFIRM_BTN),
            ) {
                Text(
                    text = "Delete all",
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Cancel")
            }
        },
    )
}
