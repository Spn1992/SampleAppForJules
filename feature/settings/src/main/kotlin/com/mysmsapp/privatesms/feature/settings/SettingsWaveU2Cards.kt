package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal sealed interface OpenSourceLicensesUiState {
    data object Loading : OpenSourceLicensesUiState

    data class Loaded(
        val items: List<OpenSourceLicenseEntry>,
    ) : OpenSourceLicensesUiState

    data object Empty : OpenSourceLicensesUiState

    data object Error : OpenSourceLicensesUiState
}

object SettingsWaveU2TestTags {
    const val ROOT_TAMPER_BANNER = "settings_root_tamper_banner"
    const val ROOT_TAMPER_DISMISS_BUTTON = "settings_root_tamper_dismiss_button"
    const val WHOLE_APP_FLAG_SECURE_CARD = "settings_whole_app_flag_secure_card"
    const val WHOLE_APP_FLAG_SECURE_SWITCH = "settings_whole_app_flag_secure_switch"
    const val INCOGNITO_KEYBOARD_CARD = "settings_incognito_keyboard_card"
    const val INCOGNITO_KEYBOARD_SWITCH = "settings_incognito_keyboard_switch"
    const val DATA_MANAGEMENT_CARD = "settings_data_management_card"
    const val STORAGE_REFRESH_BUTTON = "settings_storage_refresh_button"
    const val DB_INTEGRITY_CHECK_BUTTON = "settings_db_integrity_check_button"
    const val DB_VACUUM_BUTTON = "settings_db_vacuum_button"
    const val DB_MAINTENANCE_STATUS = "settings_db_maintenance_status"
    const val DB_MAINTENANCE_PROGRESS_INDICATOR = "settings_db_maintenance_progress_indicator"
    const val DB_HEALTH_HEADER = "settings_db_health_header"
    const val ROUTINE_CLEANUP_HEADER = "settings_routine_cleanup_header"
    const val CLEAR_CACHES_BUTTON = "settings_clear_caches_button"
    const val SELECTIVE_CLEAR_BUTTON = "settings_selective_clear_button"
    const val DANGER_ZONE_CARD = "settings_danger_zone_card"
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
    const val OPEN_SOURCE_LICENSES_LOADING = "settings_open_source_licenses_loading"
    const val OPEN_SOURCE_LICENSES_EMPTY = "settings_open_source_licenses_empty"
    const val OPEN_SOURCE_LICENSES_ERROR = "settings_open_source_licenses_error"
}

@Composable
internal fun SettingsRootTamperWarningBanner(
    indicators: List<String>,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val indicatorSummary =
        indicators
            .map { indicator ->
                when (indicator) {
                    "su_binary_present" -> stringResource(R.string.settings_root_indicator_su_binary)
                    "test_keys_build" -> stringResource(R.string.settings_root_indicator_test_keys)
                    "debuggable_release_flag" -> stringResource(R.string.settings_root_indicator_debuggable)
                    else -> stringResource(R.string.settings_root_indicator_unknown)
                }
            }.distinct()
            .joinToString(", ")
    AccessibleStatusBanner(
        title = stringResource(R.string.settings_root_warning_title),
        message =
            stringResource(
                R.string.settings_root_warning_body,
                indicatorSummary,
            ),
        severity = AccessibleStatusBannerSeverity.Warning,
        leadingIcon = Icons.Filled.WarningAmber,
        iconTint = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.large,
        modifier = modifier.testTag(SettingsWaveU2TestTags.ROOT_TAMPER_BANNER),
        actionsContent = {
            TextButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(SettingsWaveU2TestTags.ROOT_TAMPER_DISMISS_BUTTON),
            ) {
                Text(
                    text = stringResource(R.string.settings_root_warning_dismiss_cta),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        },
    )
}

@Composable
internal fun SettingsWholeAppFlagSecureCard(
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val switchCd = stringResource(R.string.settings_whole_app_flag_secure_switch_cd)
    SettingsCardSurface(
        modifier = modifier.testTag(SettingsWaveU2TestTags.WHOLE_APP_FLAG_SECURE_CARD),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Security,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
            SettingsToggleRow(
                title = stringResource(R.string.settings_whole_app_flag_secure_title),
                subtitle = stringResource(R.string.settings_whole_app_flag_secure_body),
                checked = enabled,
                onCheckedChange = onToggle,
                modifier =
                    Modifier
                        .weight(1f)
                        .testTag(SettingsWaveU2TestTags.WHOLE_APP_FLAG_SECURE_SWITCH)
                        .semantics { contentDescription = switchCd },
            )
        }
    }
}

@Composable
internal fun SettingsIncognitoKeyboardCard(
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val switchCd = stringResource(R.string.settings_incognito_keyboard_switch_cd)
    SettingsCardSurface(
        modifier = modifier.testTag(SettingsWaveU2TestTags.INCOGNITO_KEYBOARD_CARD),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Keyboard,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
            SettingsToggleRow(
                title = stringResource(R.string.settings_incognito_keyboard_title),
                subtitle = stringResource(R.string.settings_incognito_keyboard_body),
                checked = enabled,
                onCheckedChange = onToggle,
                modifier =
                    Modifier
                        .weight(1f)
                        .testTag(SettingsWaveU2TestTags.INCOGNITO_KEYBOARD_SWITCH)
                        .semantics { contentDescription = switchCd },
            )
        }
    }
}

@Composable
@Suppress("LongParameterList", "LongMethod")
internal fun SettingsDataManagementCard(
    storageBreakdown: LocalStorageBreakdown,
    maintenanceResult: DbMaintenanceResult,
    onRefreshStorage: () -> Unit,
    onRunIntegrityCheck: () -> Unit,
    onRunVacuum: () -> Unit,
    onClearCaches: () -> Unit,
    onSelectiveClear: (Set<SelectiveClearTarget>) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showSelectiveDialog by rememberSaveable { mutableStateOf(false) }
    val locale = LocalLocale.current.platformLocale

    SettingsCardSurface(
        modifier = modifier.testTag(SettingsWaveU2TestTags.DATA_MANAGEMENT_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(R.string.settings_data_management_title),
                    modifier =
                        Modifier
                            .align(Alignment.CenterVertically)
                            .semantics { heading() },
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
                    Text(stringResource(R.string.settings_data_management_refresh_cta))
                }
            }

            Text(
                text = stringResource(R.string.settings_data_management_storage_header),
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            StorageRow(
                stringResource(R.string.settings_storage_encrypted_database),
                formatStorageSize(storageBreakdown.databaseBytes, locale),
            )
            StorageRow(
                stringResource(R.string.settings_storage_vault_attachments),
                formatStorageSize(storageBreakdown.vaultAttachmentsBytes, locale),
            )
            StorageRow(
                stringResource(R.string.settings_storage_caches),
                formatStorageSize(storageBreakdown.cacheBytes, locale),
            )
            StorageRow(
                stringResource(R.string.settings_storage_total),
                formatStorageSize(storageBreakdown.totalBytes, locale),
                bold = true,
            )

            HorizontalDivider()

            Text(
                text = stringResource(R.string.settings_data_management_db_health_header),
                modifier =
                    Modifier
                        .testTag(SettingsWaveU2TestTags.DB_HEALTH_HEADER)
                        .semantics { heading() },
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )

            val isRunning = maintenanceResult.status == DbMaintenanceStatus.RUNNING
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onRunIntegrityCheck,
                    enabled = !isRunning,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(SettingsWaveU2TestTags.DB_INTEGRITY_CHECK_BUTTON),
                    shape = CircleShape,
                ) {
                    Text(stringResource(R.string.settings_db_integrity_check_cta))
                }
                OutlinedButton(
                    onClick = onRunVacuum,
                    enabled = !isRunning,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(SettingsWaveU2TestTags.DB_VACUUM_BUTTON),
                    shape = CircleShape,
                ) {
                    Text(stringResource(R.string.settings_db_compact_cta))
                }
            }

            DbMaintenanceStatusFeedback(maintenanceResult = maintenanceResult)

            HorizontalDivider()

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.settings_data_management_cleanup_header),
                    modifier =
                        Modifier
                            .testTag(SettingsWaveU2TestTags.ROUTINE_CLEANUP_HEADER)
                            .semantics { heading() },
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.settings_data_management_cleanup_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            OutlinedButton(
                onClick = onClearCaches,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(SettingsWaveU2TestTags.CLEAR_CACHES_BUTTON),
                shape = CircleShape,
            ) {
                Text(stringResource(R.string.settings_clear_caches_cta))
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
                Text(stringResource(R.string.settings_selective_clear_cta))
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
}

@Composable
private fun DbMaintenanceStatusFeedback(maintenanceResult: DbMaintenanceResult) {
    val isRunning = maintenanceResult.status == DbMaintenanceStatus.RUNNING
    val shouldShow =
        isRunning || (maintenanceResult.status != DbMaintenanceStatus.IDLE && maintenanceResult.message.isNotBlank())
    if (!shouldShow) return
    val badgeLabel =
        when (maintenanceResult.status) {
            DbMaintenanceStatus.RUNNING -> stringResource(R.string.settings_db_status_running)
            DbMaintenanceStatus.PASS -> stringResource(R.string.settings_db_status_passed)
            DbMaintenanceStatus.WARNING -> stringResource(R.string.settings_db_status_warning)
            DbMaintenanceStatus.ERROR -> stringResource(R.string.settings_db_status_error)
            DbMaintenanceStatus.IDLE -> ""
        }
    val statusText =
        if (maintenanceResult.message.isNotBlank()) {
            stringResource(R.string.settings_db_status_format, badgeLabel, maintenanceResult.message)
        } else {
            badgeLabel
        }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (isRunning) {
            AccessibleProgressIndicator(
                contentDescription =
                    maintenanceResult.message.ifBlank {
                        stringResource(R.string.settings_db_maintenance_in_progress_cd)
                    },
                variant = AccessibleProgressIndicatorVariant.Circular,
                modifier =
                    Modifier
                        .size(18.dp)
                        .testTag(SettingsWaveU2TestTags.DB_MAINTENANCE_PROGRESS_INDICATOR),
                strokeWidth = 2.dp,
            )
        }
        Text(
            text = statusText,
            modifier =
                Modifier
                    .weight(1f)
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
}

@Composable
internal fun SettingsDangerZoneCard(
    onEraseAllAppData: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showEraseAllDialog by rememberSaveable { mutableStateOf(false) }

    SettingsCardSurface(
        modifier = modifier.testTag(SettingsWaveU2TestTags.DANGER_ZONE_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.WarningAmber,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.settings_danger_zone_title),
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Text(
                text = stringResource(R.string.settings_danger_zone_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                onClick = { showEraseAllDialog = true },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(SettingsWaveU2TestTags.ERASE_ALL_DATA_BUTTON),
                shape = CircleShape,
                border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.destructiveControlBorder),
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ),
            ) {
                Text(stringResource(R.string.settings_erase_all_data_cta))
            }
        }
    }

    if (showEraseAllDialog) {
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.settings_erase_all_dialog_title),
            impactSummary = stringResource(R.string.settings_erase_all_dialog_body),
            confirmLabel = stringResource(R.string.settings_erase_all_dialog_confirm),
            cancelLabel = stringResource(R.string.settings_dialog_cancel),
            onConfirm = {
                showEraseAllDialog = false
                onEraseAllAppData()
            },
            onDismiss = { showEraseAllDialog = false },
            dialogTestTag = SettingsWaveU2TestTags.ERASE_ALL_CONFIRM_DIALOG,
            confirmTestTag = SettingsWaveU2TestTags.ERASE_ALL_CONFIRM_BUTTON,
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
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.End,
        )
    }
}

private val SelectiveClearTargetSetSaver: Saver<Set<SelectiveClearTarget>, Any> =
    listSaver(
        save = { targets -> targets.map { it.name } },
        restore = { saved ->
            saved
                .mapNotNull { name -> SelectiveClearTarget.entries.firstOrNull { it.name == name } }
                .toSet()
        },
    )

@Composable
private fun SelectiveClearDialog(
    onDismiss: () -> Unit,
    onConfirm: (Set<SelectiveClearTarget>) -> Unit,
) {
    var selected by rememberSaveable(stateSaver = SelectiveClearTargetSetSaver) {
        mutableStateOf(setOf(SelectiveClearTarget.CACHES))
    }
    PrivateSmsAlertDialog(
        modifier = Modifier.testTag(SettingsWaveU2TestTags.SELECTIVE_CLEAR_DIALOG),
        onDismissRequest = onDismiss,
        title = stringResource(R.string.settings_selective_clear_dialog_title),
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.settings_selective_clear_dialog_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SelectiveClearTarget.entries.forEach { target ->
                    val checked = target in selected
                    val targetLabel =
                        when (target) {
                            SelectiveClearTarget.CACHES ->
                                stringResource(R.string.settings_selective_clear_target_caches)
                            SelectiveClearTarget.SAVED_MOVE_RULES ->
                                stringResource(R.string.settings_selective_clear_target_move_rules)
                            SelectiveClearTarget.CUSTOM_FOLDERS ->
                                stringResource(R.string.settings_selective_clear_target_custom_folders)
                        }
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
                            text = targetLabel,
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
                Text(stringResource(R.string.settings_selective_clear_dialog_confirm))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.settings_dialog_cancel))
            }
        },
    )
}

@Composable
internal fun SettingsAboutAndLegalCard(
    modifier: Modifier = Modifier,
    loadLicenses: suspend (Context) -> List<OpenSourceLicenseEntry> = { ctx ->
        withContext(Dispatchers.IO) { SettingsLegalContent.loadOpenSourceLicenses(ctx) }
    },
) {
    var showPrivacyPolicy by rememberSaveable { mutableStateOf(false) }
    var showLicenses by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current

    SettingsCardSurface(
        modifier = modifier.testTag(SettingsWaveU2TestTags.LEGAL_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_about_legal_title),
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.settings_about_legal_subtitle),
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
                Text(stringResource(R.string.settings_privacy_policy_cta))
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
                Text(stringResource(R.string.settings_open_source_licenses_cta))
            }
        }
    }

    if (showPrivacyPolicy) {
        val sections = remember(context) { SettingsLegalContent.privacyPolicySections(context) }
        PrivateSmsAlertDialog(
            modifier = Modifier.testTag(SettingsWaveU2TestTags.PRIVACY_POLICY_DIALOG),
            onDismissRequest = { showPrivacyPolicy = false },
            title = stringResource(R.string.settings_privacy_policy_dialog_title),
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    sections.forEach { (heading, body) ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = heading,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.semantics { heading() },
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
                    Text(stringResource(R.string.settings_dialog_close))
                }
            },
        )
    }

    if (showLicenses) {
        OpenSourceLicensesDialog(
            context = context,
            loadLicenses = loadLicenses,
            onDismiss = { showLicenses = false },
        )
    }
}

@Composable
private fun OpenSourceLicensesDialog(
    context: Context,
    loadLicenses: suspend (Context) -> List<OpenSourceLicenseEntry>,
    onDismiss: () -> Unit,
) {
    val licensesState by produceState<OpenSourceLicensesUiState>(
        initialValue = OpenSourceLicensesUiState.Loading,
        key1 = context,
        key2 = loadLicenses,
    ) {
        value =
            try {
                val items = loadLicenses(context)
                if (items.isEmpty()) {
                    OpenSourceLicensesUiState.Empty
                } else {
                    OpenSourceLicensesUiState.Loaded(items)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (
                @Suppress("TooGenericExceptionCaught")
                _: Exception,
            ) {
                OpenSourceLicensesUiState.Error
            }
    }

    PrivateSmsAlertDialog(
        modifier = Modifier.testTag(SettingsWaveU2TestTags.OPEN_SOURCE_LICENSES_DIALOG),
        onDismissRequest = onDismiss,
        title = stringResource(R.string.settings_open_source_licenses_dialog_title),
        text = {
            when (val state = licensesState) {
                OpenSourceLicensesUiState.Loading -> {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp)
                                .testTag(SettingsWaveU2TestTags.OPEN_SOURCE_LICENSES_LOADING)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        AccessibleProgressIndicator(
                            contentDescription = stringResource(R.string.settings_open_source_licenses_loading),
                            variant = AccessibleProgressIndicatorVariant.Circular,
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                        )
                        Text(
                            text = stringResource(R.string.settings_open_source_licenses_loading),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                OpenSourceLicensesUiState.Empty -> {
                    Text(
                        text = stringResource(R.string.settings_open_source_licenses_empty),
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag(SettingsWaveU2TestTags.OPEN_SOURCE_LICENSES_EMPTY)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                OpenSourceLicensesUiState.Error -> {
                    Text(
                        text = stringResource(R.string.settings_open_source_licenses_error),
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag(SettingsWaveU2TestTags.OPEN_SOURCE_LICENSES_ERROR)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                is OpenSourceLicensesUiState.Loaded -> {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        state.items.forEach { entry ->
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = entry.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.semantics { heading() },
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
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.settings_dialog_close))
            }
        },
    )
}
