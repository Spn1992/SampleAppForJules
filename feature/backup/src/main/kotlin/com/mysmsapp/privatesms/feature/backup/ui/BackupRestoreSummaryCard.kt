package com.mysmsapp.privatesms.feature.backup.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.model.RestoreSummary
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.RestoreSimRemappingReport
import com.mysmsapp.privatesms.feature.backup.RestoreSimRemappingState
import com.mysmsapp.privatesms.feature.backup.RestoredOrganizationCounts

@Composable
internal fun RestoreSummaryCard(
    summary: RestoreSummary,
    modifier: Modifier = Modifier,
    organizationCounts: RestoredOrganizationCounts? = null,
    simRemappingReport: RestoreSimRemappingReport? = null,
    onDismiss: (() -> Unit)? = null,
) {
    val primarySummaryText = formatRestorePrimarySummaryText(summary, organizationCounts)
    val simPositiveText = formatPositiveSimRemappingSummary(simRemappingReport)
    val simWarningText = formatFallbackSimRemappingWarning(simRemappingReport)
    val hasWarnings = summary.missingAttachments > 0 || summary.warnings.isNotEmpty() || simWarningText != null

    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = MaterialTheme.shapes.medium,
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("restore_summary_card"),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier =
                        Modifier
                            .padding(top = 2.dp)
                            .size(20.dp),
                )
                Column(
                    modifier =
                        Modifier
                            .weight(1f)
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("restore_summary_status_text"),
                ) {
                    Text(
                        text = primarySummaryText,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.testTag("restore_summary_counts_text"),
                    )
                    if (summary.duplicatesSkipped > 0) {
                        Text(
                            text =
                                stringResource(
                                    R.string.backup_restore_summary_duplicates_skipped,
                                    summary.duplicatesSkipped,
                                ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                    val orgDetail = formatRestoredDatasetDetails(summary, organizationCounts, LocalResources.current)
                    if (orgDetail != null) {
                        Text(
                            text = orgDetail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.testTag("restore_summary_org_counts_text"),
                        )
                    }
                    if (simPositiveText != null) {
                        Text(
                            text = simPositiveText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.testTag("restore_summary_sim_remapping_text"),
                        )
                    }
                }
                if (onDismiss != null) {
                    IconButton(
                        onClick = onDismiss,
                        modifier =
                            Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("restore_summary_dismiss_btn"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.backup_restore_summary_dismiss_cd),
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
            }

            if (hasWarnings) {
                RestoreSummaryWarningsBox(
                    summary = summary,
                    simWarningText = simWarningText,
                )
            }
        }
    }
}

@Composable
private fun formatRestorePrimarySummaryText(
    summary: RestoreSummary,
    organizationCounts: RestoredOrganizationCounts?,
): String {
    val nonMessageTotal = RestoreStatusFormatter.totalNonMessageRestoredItems(summary, organizationCounts)
    if (!RestoreStatusFormatter.hasMessageRestores(summary) && nonMessageTotal > 0) {
        return pluralStringResource(
            R.plurals.backup_restore_summary_items,
            nonMessageTotal,
            nonMessageTotal,
        )
    }
    val mediaLabel =
        pluralStringResource(
            R.plurals.backup_restore_summary_media_attachments,
            summary.attachmentsRestored,
            summary.attachmentsRestored,
        )
    val smsPart = stringResource(R.string.backup_restore_summary_sms, summary.messagesInserted)
    val mmsPart = stringResource(R.string.backup_restore_summary_mms, summary.mmsMessagesInserted)
    val vaultPart = stringResource(R.string.backup_restore_summary_vault, summary.vaultItemsRestored)
    val trashPart = stringResource(R.string.backup_restore_summary_trash, summary.trashItemsRestored)
    return buildString {
        append(smsPart)
        if (summary.mmsMessagesInserted > 0 || summary.attachmentsRestored > 0) {
            append(mmsPart)
            append(", ")
            append(mediaLabel)
        }
        if (summary.vaultItemsRestored > 0) {
            append(vaultPart)
        }
        if (summary.trashItemsRestored > 0) {
            append(trashPart)
        }
    }
}

@Composable
private fun formatPositiveSimRemappingSummary(report: RestoreSimRemappingReport?): String? {
    if (report == null || !report.isRelevant) return null
    return when (report.state) {
        RestoreSimRemappingState.REMAPPED ->
            if (report.unmatchedSimCount > 0) {
                pluralStringResource(
                    R.plurals.backup_restore_summary_sim_remapped_partial,
                    report.matchedSimCount,
                    report.matchedSimCount,
                    report.backupSimCount,
                )
            } else {
                pluralStringResource(
                    R.plurals.backup_restore_summary_sim_remapped,
                    report.matchedSimCount,
                    report.matchedSimCount,
                )
            }
        RestoreSimRemappingState.MATCHED_NO_REMAP_NEEDED ->
            pluralStringResource(
                R.plurals.backup_restore_summary_sim_already_matched,
                report.matchedSimCount,
                report.matchedSimCount,
            )
        else -> null
    }
}

@Composable
private fun formatFallbackSimRemappingWarning(report: RestoreSimRemappingReport?): String? {
    if (report == null || !report.isRelevant) return null
    return when (report.state) {
        RestoreSimRemappingState.SKIPPED_MISSING_PERMISSION ->
            stringResource(R.string.backup_restore_summary_sim_skipped_permission)
        RestoreSimRemappingState.FALLBACK_NO_ACTIVE_SIMS ->
            stringResource(R.string.backup_restore_summary_sim_fallback_no_active)
        RestoreSimRemappingState.FALLBACK_UNMATCHED ->
            stringResource(R.string.backup_restore_summary_sim_fallback_unmatched)
        else -> null
    }
}

@Composable
private fun RestoreSummaryWarningsBox(
    summary: RestoreSummary,
    simWarningText: String?,
) {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        shape = MaterialTheme.shapes.small,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("restore_summary_warnings_box"),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (simWarningText != null) {
                RestoreSummaryWarningRow(
                    text = simWarningText,
                    modifier = Modifier.testTag("restore_summary_sim_remapping_warning"),
                )
            }
            if (summary.missingAttachments > 0) {
                val missingLabel =
                    pluralStringResource(
                        R.plurals.backup_restore_summary_missing_attachments,
                        summary.missingAttachments,
                        summary.missingAttachments,
                    )
                RestoreSummaryWarningRow(text = missingLabel)
            }
            summary.warnings.forEach { warning ->
                RestoreSummaryWarningRow(text = warning)
            }
        }
    }
}

@Composable
private fun RestoreSummaryWarningRow(
    text: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Filled.Warning,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onTertiaryContainer,
            modifier =
                Modifier
                    .padding(top = 2.dp)
                    .size(16.dp),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onTertiaryContainer,
        )
    }
}
