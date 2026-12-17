package com.mysmsapp.privatesms.feature.backup.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.model.RestoreSummary
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.RestoredOrganizationCounts

@Composable
internal fun RestoreSummaryCard(
    summary: RestoreSummary,
    modifier: Modifier = Modifier,
    organizationCounts: RestoredOrganizationCounts? = null,
) {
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
    val primarySummaryText =
        buildString {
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
    val hasWarnings = summary.missingAttachments > 0 || summary.warnings.isNotEmpty()

    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(14.dp),
        modifier =
            modifier
                .fillMaxWidth()
                .semantics { liveRegion = LiveRegionMode.Polite }
                .testTag("restore_summary_card"),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(20.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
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
                            color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                        )
                    }
                    val orgDetail = formatOrganizationCountsDetail(organizationCounts)
                    if (orgDetail != null) {
                        Text(
                            text = orgDetail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                            modifier = Modifier.testTag("restore_summary_org_counts_text"),
                        )
                    }
                }
            }

            if (hasWarnings) {
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("restore_summary_warnings_box"),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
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
        }
    }
}

@Composable
private fun RestoreSummaryWarningRow(text: String) {
    Row(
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
