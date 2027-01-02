package com.mysmsapp.privatesms.feature.backup.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SimCard
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsToggleRow
import com.mysmsapp.privatesms.core.designsystem.component.SelectableRadioRow
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.RestoreSimRemappingReport
import com.mysmsapp.privatesms.feature.backup.RestoreSimRemappingState
import com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.RestoreSelectionMessageEstimate

internal const val RESTORE_PREVIEW_PROTECTED_VAULT_NOTICE_TAG = "restore_preview_protected_vault_notice"
internal const val RESTORE_PREVIEW_UNLOCK_VAULT_BTN_TAG = "restore_preview_unlock_vault_btn"
internal const val RESTORE_PREVIEW_AUTH_ERROR_BANNER_TAG = "restore_preview_auth_error_banner"
internal const val RESTORE_PREVIEW_AUTH_ERROR_DISMISS_BTN_TAG = "restore_preview_auth_error_dismiss_btn"
internal const val RESTORE_PREVIEW_SETUP_VAULT_PIN_BTN_TAG = "restore_preview_setup_vault_pin_btn"
internal const val RESTORE_PREVIEW_VIEWER_ERROR_BANNER_TAG = "restore_preview_viewer_error_banner"
internal const val RESTORE_PREVIEW_VIEWER_ERROR_DISMISS_BTN_TAG = "restore_preview_viewer_error_dismiss_btn"

@Suppress("LongParameterList")
@Composable
internal fun RestorePreviewBottomSheet(
    pending: PendingRestorePreview,
    isRestoring: Boolean,
    onSelectionChange: (RestoreContentSelection) -> Unit,
    onConflictPolicyChange: (Boolean) -> Unit,
    onConfirmRestore: () -> Unit,
    onDismiss: () -> Unit,
    onRequestPhoneStatePermission: (() -> Unit)? = null,
    onViewBackup: (() -> Unit)? = null,
    onRequestUnlockVault: (() -> Unit)? = null,
    isVaultUnlocked: Boolean = false,
    showProtectedVaultNotice: Boolean = true,
    vaultAuthError: String? = null,
    onSetupVaultPinForRecovery: (() -> Unit)? = null,
    onDismissVaultAuthError: (() -> Unit)? = null,
    onDismissViewerError: (() -> Unit)? = null,
) {
    val preview =
        remember(pending.preview, isVaultUnlocked) {
            pending.preview.withProtectedVaultGating(includeProtected = isVaultUnlocked)
        }
    val selection = pending.selection
    var showConversationPicker by rememberSaveable { mutableStateOf(false) }
    var showDateRangeDialog by rememberSaveable { mutableStateOf(false) }
    var viewerErrorDismissed by rememberSaveable(pending.viewerErrorMessage) { mutableStateOf(false) }

    MySmsModalBottomSheet(
        onDismissRequest = { if (!isRestoring) onDismiss() },
        allowScrimDismiss = !isRestoring,
        testTag = "restore_preview_sheet",
        containerColor = MaterialTheme.colorScheme.surface,
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.backup_restore_preview_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.backup_restore_preview_subtitle, pending.displayName),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(modifier = Modifier.height(4.dp))

            RestorePreviewDatasetToggles(
                preview = preview,
                selection = selection,
                isRestoring = isRestoring,
                onSelectionChange = onSelectionChange,
            )

            RestorePreviewOptionalSections(
                preview = preview,
                selection = selection,
                overwriteExistingConflicts = pending.overwriteExistingConflicts,
                isRestoring = isRestoring,
                isVaultUnlocked = isVaultUnlocked,
                showProtectedVaultNotice = showProtectedVaultNotice,
                onOpenConversationPicker = { showConversationPicker = true },
                onOpenDateRangePicker = { showDateRangeDialog = true },
                onClearFilters = { onSelectionChange(selection.clearMessageFilters()) },
                onConflictPolicyChange = onConflictPolicyChange,
                onRequestPhoneStatePermission = onRequestPhoneStatePermission,
                onRequestUnlockVault = onRequestUnlockVault,
            )

            if (!vaultAuthError.isNullOrBlank()) {
                BackupRecoveryAuthErrorBanner(
                    errorMessage = vaultAuthError,
                    modifier = Modifier.padding(top = 4.dp),
                    onSetupVaultPinForRecovery = onSetupVaultPinForRecovery,
                    onDismiss = onDismissVaultAuthError,
                    bannerTestTag = RESTORE_PREVIEW_AUTH_ERROR_BANNER_TAG,
                    setupVaultPinButtonTestTag = RESTORE_PREVIEW_SETUP_VAULT_PIN_BTN_TAG,
                    dismissButtonTestTag = RESTORE_PREVIEW_AUTH_ERROR_DISMISS_BTN_TAG,
                )
            }

            if (!pending.viewerErrorMessage.isNullOrBlank() && !viewerErrorDismissed) {
                RestorePreviewViewerErrorBanner(
                    errorMessage = pending.viewerErrorMessage,
                    onDismiss = {
                        viewerErrorDismissed = true
                        onDismissViewerError?.invoke()
                    },
                )
            }

            if (!selection.hasAnySelection) {
                Text(
                    text = stringResource(R.string.backup_restore_preview_no_selection_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier =
                        Modifier
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("restore_preview_no_selection_hint"),
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            if (onViewBackup != null && preview.totalMessageCount > 0) {
                PrivateSmsOutlinedButton(
                    onClick = onViewBackup,
                    enabled = !isRestoring,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("restore_preview_view_backup_btn"),
                ) {
                    Text(stringResource(R.string.backup_view_backup_btn))
                }
            }

            RestorePreviewActionButtons(
                isRestoring = isRestoring,
                hasAnySelection = selection.hasAnySelection,
                onDismiss = onDismiss,
                onConfirmRestore = onConfirmRestore,
            )
            Spacer(modifier = Modifier.height(8.dp))
        }
    }

    RestorePreviewFilterOverlays(
        preview = preview,
        selection = selection,
        showConversationPicker = showConversationPicker,
        showDateRangeDialog = showDateRangeDialog,
        onDismissConversationPicker = { showConversationPicker = false },
        onDismissDateRangeDialog = { showDateRangeDialog = false },
        onSelectionChange = onSelectionChange,
        isVaultUnlocked = isVaultUnlocked,
        isPreviewAlreadyGated = true,
    )
}

@Composable
private fun RestorePreviewViewerErrorBanner(
    errorMessage: String,
    onDismiss: () -> Unit,
) {
    AccessibleStatusBanner(
        message = errorMessage,
        severity = AccessibleStatusBannerSeverity.Error,
        leadingIcon = Icons.Filled.Warning,
        modifier =
            Modifier
                .padding(top = 4.dp)
                .testTag(RESTORE_PREVIEW_VIEWER_ERROR_BANNER_TAG),
        actionsContent = {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                TextButton(
                    onClick = onDismiss,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(RESTORE_PREVIEW_VIEWER_ERROR_DISMISS_BTN_TAG),
                ) {
                    Text(
                        text = stringResource(R.string.backup_status_dismiss),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }
        },
    )
}

@Composable
private fun RestorePreviewOptionalSections(
    preview: RestoreArchivePreview,
    selection: RestoreContentSelection,
    overwriteExistingConflicts: Boolean,
    isRestoring: Boolean,
    isVaultUnlocked: Boolean,
    showProtectedVaultNotice: Boolean,
    onOpenConversationPicker: () -> Unit,
    onOpenDateRangePicker: () -> Unit,
    onClearFilters: () -> Unit,
    onConflictPolicyChange: (Boolean) -> Unit,
    onRequestPhoneStatePermission: (() -> Unit)?,
    onRequestUnlockVault: (() -> Unit)? = null,
) {
    if (!isVaultUnlocked && showProtectedVaultNotice && preview.protectedVaultCount > 0) {
        BackupVaultLockedBanner(
            message =
                pluralStringResource(
                    R.plurals.backup_restore_preview_protected_vault_hidden_notice,
                    preview.protectedVaultCount,
                    preview.protectedVaultCount,
                ),
            modifier = Modifier.padding(top = 4.dp),
            onRequestUnlockVault = onRequestUnlockVault,
            unlockEnabled = !isRestoring,
            bannerTestTag = RESTORE_PREVIEW_PROTECTED_VAULT_NOTICE_TAG,
            unlockButtonTestTag = RESTORE_PREVIEW_UNLOCK_VAULT_BTN_TAG,
        )
    }

    val hasFilterableMessages =
        preview.conversations.isNotEmpty() || preview.earliestTimestampEpochMs != null
    if (selection.includeSms && preview.totalMessageCount > 0 && hasFilterableMessages) {
        RestorePreviewMessageFiltersSection(
            preview = preview,
            selection = selection,
            enabled = !isRestoring,
            onOpenConversationPicker = onOpenConversationPicker,
            onOpenDateRangePicker = onOpenDateRangePicker,
            onClearFilters = onClearFilters,
            isVaultUnlocked = isVaultUnlocked,
            isPreviewAlreadyGated = true,
        )
    }

    if (preview.simRemappingReport.isRelevant && (selection.includeSms || selection.includeSettings)) {
        RestorePreviewSimRemappingCard(
            report = preview.simRemappingReport,
            enabled = !isRestoring,
            onRequestPhoneStatePermission = onRequestPhoneStatePermission,
        )
    }

    if (preview.conflictingMessageCount > 0 && selection.includeSms) {
        RestorePreviewConflictsSection(
            conflictingMessageCount = preview.conflictingMessageCount,
            overwriteExistingConflicts = overwriteExistingConflicts,
            enabled = !isRestoring,
            onConflictPolicyChange = onConflictPolicyChange,
        )
    }
}

@Composable
private fun RestorePreviewDatasetToggles(
    preview: com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview,
    selection: RestoreContentSelection,
    isRestoring: Boolean,
    onSelectionChange: (RestoreContentSelection) -> Unit,
) {
    val smsEstimate =
        remember(
            preview,
            selection.includeSms,
            selection.selectedConversationKeys,
            selection.dateRangeStartEpochMs,
            selection.dateRangeEndEpochMs,
        ) {
            if (preview.totalMessageCount > 0 && preview.hasDuplicateClassification) {
                if (selection.hasMessageFilter) {
                    preview.estimateSelectedMessageCounts(selection, includeProtected = true)
                } else {
                    RestoreSelectionMessageEstimate(
                        totalMessageCount = preview.totalMessageCount,
                        newMessageCount = preview.newMessageCount,
                        duplicateMessageCount = preview.duplicateMessageCount,
                    )
                }
            } else {
                null
            }
        }
    val smsSubtitleOverride =
        smsEstimate?.let { estimate ->
            stringResource(
                R.string.backup_restore_preview_sms_breakdown,
                estimate.totalMessageCount,
                estimate.newMessageCount,
                estimate.duplicateMessageCount,
            )
        }
    RestorePreviewDatasetToggleRow(
        title = stringResource(R.string.backup_restore_preview_sms_title),
        count = preview.totalMessageCount,
        subtitleOverride = smsSubtitleOverride,
        checked = selection.includeSms,
        enabled = !isRestoring && preview.totalMessageCount > 0,
        testTag = "restore_preview_toggle_sms",
        onCheckedChange = { checked ->
            onSelectionChange(
                selection.copy(
                    includeSms = checked,
                    includeMmsAttachments = if (checked) selection.includeMmsAttachments else false,
                ),
            )
        },
    )
    RestorePreviewDatasetToggleRow(
        title = stringResource(R.string.backup_restore_preview_attachments_title),
        count = preview.attachmentCount,
        checked = selection.includeMmsAttachments,
        enabled = !isRestoring && preview.attachmentCount > 0 && selection.includeSms,
        testTag = "restore_preview_toggle_mms_attachments",
        onCheckedChange = { checked ->
            onSelectionChange(selection.copy(includeMmsAttachments = checked))
        },
    )
    RestorePreviewDatasetToggleRow(
        title = stringResource(R.string.backup_restore_preview_rules_title),
        count = preview.rulesCount,
        checked = selection.includeRules,
        enabled = !isRestoring && preview.rulesCount > 0,
        testTag = "restore_preview_toggle_rules",
        onCheckedChange = { checked ->
            onSelectionChange(selection.copy(includeRules = checked))
        },
    )
    RestorePreviewDatasetToggleRow(
        title = stringResource(R.string.backup_restore_preview_reminders_title),
        count = preview.remindersCount,
        checked = selection.includeReminders,
        enabled = !isRestoring && preview.remindersCount > 0,
        testTag = "restore_preview_toggle_reminders",
        onCheckedChange = { checked ->
            onSelectionChange(selection.copy(includeReminders = checked))
        },
    )
    RestorePreviewDatasetToggleRow(
        title = stringResource(R.string.backup_restore_preview_finance_title),
        count = preview.financeCount,
        checked = selection.includeFinance,
        enabled = !isRestoring && preview.financeCount > 0,
        testTag = "restore_preview_toggle_finance",
        onCheckedChange = { checked ->
            onSelectionChange(selection.copy(includeFinance = checked))
        },
    )
    RestorePreviewDatasetToggleRow(
        title = stringResource(R.string.backup_restore_preview_settings_title),
        count = preview.settingsCount,
        checked = selection.includeSettings,
        enabled = !isRestoring && preview.settingsCount > 0,
        testTag = "restore_preview_toggle_settings",
        onCheckedChange = { checked ->
            onSelectionChange(selection.copy(includeSettings = checked))
        },
    )
}

@Composable
private fun RestorePreviewConflictsSection(
    conflictingMessageCount: Int,
    overwriteExistingConflicts: Boolean,
    enabled: Boolean,
    onConflictPolicyChange: (Boolean) -> Unit,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    HorizontalDivider(
        modifier = Modifier.padding(vertical = 4.dp),
        color = extendedColors.cardBorder,
    )
    Text(
        text =
            pluralStringResource(
                R.plurals.backup_restore_preview_conflicts_header_plural,
                conflictingMessageCount,
                conflictingMessageCount,
            ),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.error,
        fontWeight = FontWeight.SemiBold,
        modifier =
            Modifier
                .semantics {
                    heading()
                    liveRegion = LiveRegionMode.Polite
                }.testTag("restore_preview_conflicts_banner"),
    )
    Column(
        modifier = Modifier.selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        SelectableRadioRow(
            title = stringResource(R.string.backup_restore_preview_conflict_keep),
            subtitle = stringResource(R.string.backup_restore_preview_conflict_keep_subtitle),
            selected = !overwriteExistingConflicts,
            enabled = enabled,
            onClick = { onConflictPolicyChange(false) },
            modifier = Modifier.testTag("restore_preview_conflict_keep"),
        )
        SelectableRadioRow(
            title = stringResource(R.string.backup_restore_preview_conflict_overwrite),
            subtitle = stringResource(R.string.backup_restore_preview_conflict_overwrite_subtitle),
            selected = overwriteExistingConflicts,
            enabled = enabled,
            onClick = { onConflictPolicyChange(true) },
            modifier = Modifier.testTag("restore_preview_conflict_overwrite"),
        )
    }
}

@Composable
private fun RestorePreviewSimRemappingCard(
    report: RestoreSimRemappingReport,
    enabled: Boolean,
    onRequestPhoneStatePermission: (() -> Unit)?,
) {
    if (report.state == RestoreSimRemappingState.SKIPPED_MISSING_PERMISSION) {
        RestorePreviewSimPermissionNotice(
            enabled = enabled,
            onRequestPhoneStatePermission = onRequestPhoneStatePermission,
        )
        return
    }
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val isFallback = report.isFallbackOrSkipped
    val containerColor =
        if (isFallback) {
            MaterialTheme.colorScheme.tertiaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        }
    val contentColor =
        if (isFallback) {
            MaterialTheme.colorScheme.onTertiaryContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        }
    val secondaryColor =
        if (isFallback) {
            MaterialTheme.colorScheme.onTertiaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        }
    Surface(
        color = containerColor,
        shape = MaterialTheme.shapes.medium,
        border = if (isFallback) null else BorderStroke(1.dp, extendedColors.cardBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(top = 4.dp)
                .testTag("restore_preview_sim_remapping_card"),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = if (isFallback) Icons.Filled.Warning else Icons.Filled.SimCard,
                    contentDescription = null,
                    tint = if (isFallback) contentColor else extendedColors.accentForeground,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.backup_restore_sim_preview_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = contentColor,
                    modifier = Modifier.semantics { heading() },
                )
            }
            Text(
                text = formatSimRemappingPreviewSummary(report),
                style = MaterialTheme.typography.bodySmall,
                color = secondaryColor,
                modifier = Modifier.testTag("restore_preview_sim_remapping_summary"),
            )
            if (report.state == RestoreSimRemappingState.REMAPPED) {
                report.mappings.forEach { entry ->
                    val target = entry.targetSim
                    val line =
                        if (target != null) {
                            stringResource(
                                R.string.backup_restore_sim_mapping_arrow,
                                entry.sourceSim.chipLabel,
                                target.chipLabel,
                            )
                        } else {
                            stringResource(
                                R.string.backup_restore_sim_mapping_kept_original,
                                entry.sourceSim.chipLabel,
                            )
                        }
                    Text(
                        text = line,
                        style = MaterialTheme.typography.labelMedium,
                        color = contentColor,
                    )
                }
            }
            if (report.unmatchedSimCount > 0 && !isFallback) {
                Text(
                    text =
                        pluralStringResource(
                            R.plurals.backup_restore_sim_preview_unmatched_note,
                            report.unmatchedSimCount,
                            report.unmatchedSimCount,
                        ),
                    style = MaterialTheme.typography.bodySmall,
                    color = secondaryColor,
                )
            }
        }
    }
}

@Composable
internal fun RestorePreviewSimPermissionNotice(
    enabled: Boolean,
    onRequestPhoneStatePermission: (() -> Unit)?,
) {
    val containerColor = MaterialTheme.colorScheme.tertiaryContainer
    val contentColor = MaterialTheme.colorScheme.onTertiaryContainer
    AccessibleStatusBanner(
        title = stringResource(R.string.backup_restore_sim_permission_title),
        message = stringResource(R.string.backup_restore_sim_permission_body),
        severity = AccessibleStatusBannerSeverity.Warning,
        leadingIcon = Icons.Filled.Warning,
        containerColor = containerColor,
        contentColor = contentColor,
        iconTint = contentColor,
        modifier =
            Modifier
                .padding(top = 4.dp)
                .testTag("restore_preview_sim_permission_notice"),
        actionsContent =
            onRequestPhoneStatePermission?.let { onRequest ->
                {
                    PrivateSmsOutlinedButton(
                        onClick = onRequest,
                        enabled = enabled,
                        border = BorderStroke(1.dp, contentColor),
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag("restore_preview_grant_phone_permission_btn"),
                    ) {
                        Text(
                            text = stringResource(R.string.backup_restore_sim_permission_action),
                            color = contentColor,
                        )
                    }
                }
            },
    )
}

@Composable
private fun formatSimRemappingPreviewSummary(report: RestoreSimRemappingReport): String =
    when (report.state) {
        RestoreSimRemappingState.REMAPPED ->
            pluralStringResource(
                R.plurals.backup_restore_sim_preview_remapped_summary,
                report.matchedSimCount,
                report.matchedSimCount,
            )
        RestoreSimRemappingState.MATCHED_NO_REMAP_NEEDED ->
            pluralStringResource(
                R.plurals.backup_restore_sim_preview_matched_summary,
                report.matchedSimCount,
                report.matchedSimCount,
            )
        RestoreSimRemappingState.FALLBACK_NO_ACTIVE_SIMS ->
            stringResource(R.string.backup_restore_sim_preview_no_active_sims)
        RestoreSimRemappingState.FALLBACK_UNMATCHED ->
            stringResource(R.string.backup_restore_sim_preview_fallback_unmatched)
        RestoreSimRemappingState.SKIPPED_MISSING_PERMISSION ->
            stringResource(R.string.backup_restore_sim_permission_body)
        RestoreSimRemappingState.NOT_APPLICABLE -> ""
    }

@Composable
private fun RestorePreviewActionButtons(
    isRestoring: Boolean,
    hasAnySelection: Boolean,
    onDismiss: () -> Unit,
    onConfirmRestore: () -> Unit,
) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val stackVertically = maxWidth < 360.dp || fontScale >= 1.3f
        if (stackVertically) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PrivateSmsPrimaryButton(
                    onClick = onConfirmRestore,
                    enabled = !isRestoring && hasAnySelection,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("restore_preview_confirm_btn"),
                ) {
                    Text(stringResource(R.string.backup_restore_preview_confirm_btn))
                }
                PrivateSmsOutlinedButton(
                    onClick = onDismiss,
                    enabled = !isRestoring,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("restore_preview_cancel_btn"),
                ) {
                    Text(stringResource(R.string.backup_restore_preview_cancel_btn))
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PrivateSmsOutlinedButton(
                    onClick = onDismiss,
                    enabled = !isRestoring,
                    modifier =
                        Modifier
                            .weight(1f)
                            .testTag("restore_preview_cancel_btn"),
                ) {
                    Text(stringResource(R.string.backup_restore_preview_cancel_btn))
                }
                PrivateSmsPrimaryButton(
                    onClick = onConfirmRestore,
                    enabled = !isRestoring && hasAnySelection,
                    modifier =
                        Modifier
                            .weight(1f)
                            .testTag("restore_preview_confirm_btn"),
                ) {
                    Text(stringResource(R.string.backup_restore_preview_confirm_btn))
                }
            }
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun RestorePreviewDatasetToggleRow(
    title: String,
    count: Int,
    checked: Boolean,
    enabled: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit,
    subtitleOverride: String? = null,
) {
    val subtitle =
        subtitleOverride
            ?: if (count > 0) {
                stringResource(R.string.backup_restore_preview_item_count, count)
            } else {
                stringResource(R.string.backup_restore_preview_empty_count)
            }
    PrivateSmsToggleRow(
        title = title,
        subtitle = subtitle,
        checked = checked,
        onCheckedChange = onCheckedChange,
        enabled = enabled,
        modifier = Modifier.testTag(testTag),
    )
}
