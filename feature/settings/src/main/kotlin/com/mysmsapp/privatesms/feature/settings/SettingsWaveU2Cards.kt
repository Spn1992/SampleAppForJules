package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

object SettingsWaveU2TestTags {
    const val ROOT_TAMPER_BANNER = "settings_root_tamper_banner"
    const val ROOT_TAMPER_DISMISS_BUTTON = "settings_root_tamper_dismiss_button"
    const val WHOLE_APP_FLAG_SECURE_CARD = "settings_whole_app_flag_secure_card"
    const val WHOLE_APP_FLAG_SECURE_SWITCH = "settings_whole_app_flag_secure_switch"
    const val DATA_MANAGEMENT_CARD = "settings_data_management_card"
    const val STORAGE_REFRESH_BUTTON = "settings_storage_refresh_button"
    const val DB_INTEGRITY_CHECK_BUTTON = "settings_db_integrity_check_button"
    const val DB_VACUUM_BUTTON = "settings_db_vacuum_button"
    const val DB_MAINTENANCE_STATUS = "settings_db_maintenance_status"
    const val CLEAR_CACHES_BUTTON = "settings_clear_caches_button"
    const val SELECTIVE_CLEAR_BUTTON = "settings_selective_clear_button"
    const val ERASE_ALL_DATA_BUTTON = "settings_erase_all_data_button"
    const val ERASE_ALL_CONFIRM_DIALOG = "settings_erase_all_confirm_dialog"
    const val ERASE_ALL_CONFIRM_BUTTON = "settings_erase_all_confirm_button"
    const val SELECTIVE_CLEAR_DIALOG = "settings_selective_clear_dialog"
    const val SELECTIVE_CLEAR_CONFIRM_BUTTON = "settings_selective_clear_confirm_button"
    const val EXPORT_DIAGNOSTICS_FILE_BUTTON = "settings_export_diagnostics_file_button"
    const val LEGAL_CARD = "settings_legal_card"
    const val PRIVACY_POLICY_BUTTON = "settings_privacy_policy_button"
    const val OPEN_SOURCE_LICENSES_BUTTON = "settings_open_source_licenses_button"
    const val PRIVACY_POLICY_DIALOG = "settings_privacy_policy_dialog"
    const val OPEN_SOURCE_LICENSES_DIALOG = "settings_open_source_licenses_dialog"
}

@Composable
internal fun SettingsRootTamperWarningBanner(
    indicators: List<String>,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsWaveU2TestTags.ROOT_TAMPER_BANNER)
                .semantics { liveRegion = LiveRegionMode.Polite },
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.errorContainer,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.WarningAmber,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "Rooted or modified device detected",
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
            Text(
                text =
                    "Local offline checks detected signs of a rooted or modified environment " +
                        "(${indicators.joinToString(", ")}). On rooted devices, privileged processes " +
                        "can read app memory or Android's system SMS provider. MySMSApp remains fully " +
                        "usable offline, and this check makes zero network calls.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            TextButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(SettingsWaveU2TestTags.ROOT_TAMPER_DISMISS_BUTTON),
            ) {
                Text(
                    text = "Dismiss warning",
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
internal fun SettingsWholeAppFlagSecureCard(
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsWaveU2TestTags.WHOLE_APP_FLAG_SECURE_CARD),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier.weight(1f).padding(end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Security,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Block screenshots app-wide",
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Text(
                    text =
                        "Applies Android FLAG_SECURE across all screens to block screenshots, " +
                            "screen recording, and Recents previews. Private Vault, Finance, and Backup " +
                            "recovery screens are always protected.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val switchCd = stringResource(R.string.settings_whole_app_flag_secure_switch_cd)
            Switch(
                checked = enabled,
                onCheckedChange = onToggle,
                colors =
                    SwitchDefaults.colors(
                        checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                        checkedTrackColor = MaterialTheme.colorScheme.primary,
                        uncheckedThumbColor = MaterialTheme.colorScheme.outline,
                        uncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    ),
                modifier =
                    Modifier
                        .testTag(SettingsWaveU2TestTags.WHOLE_APP_FLAG_SECURE_SWITCH)
                        .semantics { contentDescription = switchCd },
            )
        }
    }
}

@Composable
@Suppress("LongParameterList")
internal fun SettingsDataManagementCard(
    storageBreakdown: LocalStorageBreakdown,
    maintenanceResult: DbMaintenanceResult,
    onRefreshStorage: () -> Unit,
    onRunIntegrityCheck: () -> Unit,
    onRunVacuum: () -> Unit,
    onClearCaches: () -> Unit,
    onSelectiveClear: (Set<SelectiveClearTarget>) -> Unit,
    onEraseAllAppData: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showSelectiveDialog by remember { mutableStateOf(false) }
    var showEraseAllDialog by remember { mutableStateOf(false) }

    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsWaveU2TestTags.DATA_MANAGEMENT_CARD),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Data management & maintenance",
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                TextButton(
                    onClick = onRefreshStorage,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(SettingsWaveU2TestTags.STORAGE_REFRESH_BUTTON),
                ) {
                    Text("Refresh")
                }
            }

            Text(
                text = "Local storage usage (offline SQLCipher & caches)",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            StorageRow("Encrypted database", formatStorageSize(storageBreakdown.databaseBytes))
            StorageRow("Vault attachments", formatStorageSize(storageBreakdown.vaultAttachmentsBytes))
            StorageRow("App & contact caches", formatStorageSize(storageBreakdown.cacheBytes))
            StorageRow("Total app-managed storage", formatStorageSize(storageBreakdown.totalBytes), bold = true)

            HorizontalDivider()

            val isRunning = maintenanceResult.status == DbMaintenanceStatus.RUNNING
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onRunIntegrityCheck,
                    enabled = !isRunning,
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag(SettingsWaveU2TestTags.DB_INTEGRITY_CHECK_BUTTON),
                    shape = CircleShape,
                ) {
                    Text("Integrity check")
                }
                OutlinedButton(
                    onClick = onRunVacuum,
                    enabled = !isRunning,
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag(SettingsWaveU2TestTags.DB_VACUUM_BUTTON),
                    shape = CircleShape,
                ) {
                    Text("Compact DB")
                }
            }

            if (maintenanceResult.status != DbMaintenanceStatus.IDLE && maintenanceResult.message.isNotBlank()) {
                val badgeLabel =
                    when (maintenanceResult.status) {
                        DbMaintenanceStatus.RUNNING -> "Running"
                        DbMaintenanceStatus.PASS -> "Passed"
                        DbMaintenanceStatus.WARNING -> "Warning"
                        DbMaintenanceStatus.ERROR -> "Error"
                        DbMaintenanceStatus.IDLE -> ""
                    }
                Text(
                    text = "[$badgeLabel] ${maintenanceResult.message}",
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(SettingsWaveU2TestTags.DB_MAINTENANCE_STATUS)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall,
                    color =
                        when (maintenanceResult.status) {
                            DbMaintenanceStatus.ERROR -> MaterialTheme.colorScheme.error
                            DbMaintenanceStatus.WARNING -> MaterialTheme.colorScheme.tertiary
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                )
            }

            HorizontalDivider()

            OutlinedButton(
                onClick = onClearCaches,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(SettingsWaveU2TestTags.CLEAR_CACHES_BUTTON),
                shape = CircleShape,
            ) {
                Text("Clear contact & temp attachment caches")
            }

            OutlinedButton(
                onClick = { showSelectiveDialog = true },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(SettingsWaveU2TestTags.SELECTIVE_CLEAR_BUTTON),
                shape = CircleShape,
            ) {
                Text("Clear selective app data…")
            }

            Button(
                onClick = { showEraseAllDialog = true },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(SettingsWaveU2TestTags.ERASE_ALL_DATA_BUTTON),
                shape = CircleShape,
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ),
            ) {
                Text("Erase all app-managed data")
            }
        }
    }

    if (showSelectiveDialog) {
        SelectiveClearDialog(
            onDismiss = { showSelectiveDialog = false },
            onConfirm = { targets ->
                showSelectiveDialog = false
                onSelectiveClear(targets)
            },
        )
    }

    if (showEraseAllDialog) {
        AlertDialog(
            modifier = Modifier.testTag(SettingsWaveU2TestTags.ERASE_ALL_CONFIRM_DIALOG),
            onDismissRequest = { showEraseAllDialog = false },
            title = {
                Text(
                    text = "Erase all app-managed data?",
                    modifier = Modifier.semantics { heading() },
                )
            },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        "This permanently deletes all local app-managed data in SQLCipher (rules, custom folders, " +
                            "Private Vault copies, Recycle Bin, reminders, Passbook records, and caches). " +
                            "Your Android system TelephonyProvider SMS/MMS messages stay intact and will NOT be deleted.",
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showEraseAllDialog = false
                        onEraseAllAppData()
                    },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(SettingsWaveU2TestTags.ERASE_ALL_CONFIRM_BUTTON),
                ) {
                    Text(
                        text = "Erase app data",
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showEraseAllDialog = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun StorageRow(
    label: String,
    value: String,
    bold: Boolean = false,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun SelectiveClearDialog(
    onDismiss: () -> Unit,
    onConfirm: (Set<SelectiveClearTarget>) -> Unit,
) {
    var selected by remember { mutableStateOf(setOf(SelectiveClearTarget.CACHES)) }
    AlertDialog(
        modifier = Modifier.testTag(SettingsWaveU2TestTags.SELECTIVE_CLEAR_DIALOG),
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "Select app-managed data to clear",
                modifier = Modifier.semantics { heading() },
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Android system SMS/MMS messages are never modified or deleted.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SelectiveClearTarget.entries.forEach { target ->
                    val checked = target in selected
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .toggleable(
                                    value = checked,
                                    role = Role.Checkbox,
                                    onValueChange = { isChecked ->
                                        selected = if (isChecked) selected + target else selected - target
                                    },
                                ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = null,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = target.label,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(selected) },
                enabled = selected.isNotEmpty(),
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(SettingsWaveU2TestTags.SELECTIVE_CLEAR_CONFIRM_BUTTON),
            ) {
                Text("Clear selected")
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
internal fun SettingsAboutAndLegalCard(modifier: Modifier = Modifier) {
    var showPrivacyPolicy by remember { mutableStateOf(false) }
    var showLicenses by remember { mutableStateOf(false) }
    val context = LocalContext.current

    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsWaveU2TestTags.LEGAL_CARD),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "About & legal (Offline)",
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "Read the offline privacy disclosure and open-source software licenses without internet access.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(
                onClick = { showPrivacyPolicy = true },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(SettingsWaveU2TestTags.PRIVACY_POLICY_BUTTON),
                shape = CircleShape,
            ) {
                Text("Privacy Policy (Offline)")
            }
            OutlinedButton(
                onClick = { showLicenses = true },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(SettingsWaveU2TestTags.OPEN_SOURCE_LICENSES_BUTTON),
                shape = CircleShape,
            ) {
                Text("Open-Source Licenses")
            }
        }
    }

    if (showPrivacyPolicy) {
        val sections = remember { SettingsLegalContent.privacyPolicySections() }
        AlertDialog(
            modifier = Modifier.testTag(SettingsWaveU2TestTags.PRIVACY_POLICY_DIALOG),
            onDismissRequest = { showPrivacyPolicy = false },
            title = {
                Text(
                    text = "Privacy Policy (100% Offline)",
                    modifier = Modifier.semantics { heading() },
                )
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    sections.forEach { (heading, body) ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = heading,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = body,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { showPrivacyPolicy = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Close")
                }
            },
        )
    }

    if (showLicenses) {
        val licenses = remember(context) { SettingsLegalContent.loadOpenSourceLicenses(context) }
        AlertDialog(
            modifier = Modifier.testTag(SettingsWaveU2TestTags.OPEN_SOURCE_LICENSES_DIALOG),
            onDismissRequest = { showLicenses = false },
            title = {
                Text(
                    text = "Open-Source Licenses",
                    modifier = Modifier.semantics { heading() },
                )
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    licenses.forEach { entry ->
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = entry.name,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            if (entry.coordinate.isNotBlank()) {
                                Text(
                                    text = entry.coordinate,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text(
                                text = entry.license,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        HorizontalDivider()
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { showLicenses = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Close")
                }
            },
        )
    }
}
