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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.model.RestoreSummary

@Composable
internal fun RestoreSummaryCard(
    summary: RestoreSummary,
    modifier: Modifier = Modifier,
) {
    val mediaLabel =
        if (summary.attachmentsRestored == 1) "1 media attachment" else "${summary.attachmentsRestored} media attachments"
    val primarySummaryText =
        buildString {
            append("Restored ${summary.messagesInserted} SMS")
            if (summary.mmsMessagesInserted > 0 || summary.attachmentsRestored > 0) {
                append(", ${summary.mmsMessagesInserted} MMS")
                append(", $mediaLabel")
            }
            if (summary.vaultItemsRestored > 0) {
                append(" · ${summary.vaultItemsRestored} Vault")
            }
            if (summary.trashItemsRestored > 0) {
                append(" · ${summary.trashItemsRestored} Trash")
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
                            text = "${summary.duplicatesSkipped} duplicate messages skipped",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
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
                                if (summary.missingAttachments == 1) {
                                    "1 attachment missing from blobs/ folder"
                                } else {
                                    "${summary.missingAttachments} attachments missing from blobs/ folder"
                                }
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
