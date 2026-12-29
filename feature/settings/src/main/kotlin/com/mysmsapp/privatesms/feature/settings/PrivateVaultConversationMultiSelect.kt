package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveMaxLines
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveTextOverflow
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import java.time.ZoneId
import java.util.Locale

internal data class VaultConversationMultiSelectCallbacks(
    val onClose: () -> Unit,
    val onToggleSelectAll: () -> Unit,
    val onCopySelected: () -> Unit,
    val onExportSelected: (() -> Unit)? = null,
    val onUnvaultSelected: (() -> Unit)? = null,
    val onMoveSelectedToTrash: (() -> Unit)? = null,
)

/**
 * Contextual top bar replacing [VaultTopBar] when multi-select mode is active inside
 * [PrivateVaultConversationScreen]. Provides Close, live-region selected count, Select All /
 * Deselect All, Copy, Export, Restore to Inbox, and Move to Recycle Bin actions with >= 48dp
 * touch targets and responsive action wrapping.
 */
@Composable
internal fun PrivateVaultConversationMultiSelectTopBar(
    selectedCount: Int,
    totalCount: Int,
    callbacks: VaultConversationMultiSelectCallbacks,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    val allSelected = totalCount > 0 && selectedCount >= totalCount
    val hasSelection = selectedCount > 0
    val countLabel =
        pluralStringResource(
            id = R.plurals.private_vault_multiselect_count,
            count = selectedCount,
            selectedCount,
        )

    Surface(
        color = colors.surfaceContainerLow,
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("private_vault_multiselect_top_bar"),
    ) {
        BoxWithConstraints(modifier = Modifier.statusBarsPadding()) {
            val countMaxLines = adaptiveMaxLines(standardMaxLines = 1, availableWidth = maxWidth)
            val countOverflow = adaptiveTextOverflow(availableWidth = maxWidth)
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    IconButton(
                        onClick = callbacks.onClose,
                        modifier =
                            Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("vault_multiselect_close_btn"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = stringResource(R.string.private_vault_multiselect_close_cd),
                            tint = colors.onSurface,
                        )
                    }

                    Text(
                        text = countLabel,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.onSurface,
                        maxLines = countMaxLines,
                        overflow = countOverflow,
                        modifier =
                            Modifier
                                .weight(1f)
                                .padding(horizontal = 4.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite }
                                .testTag("vault_multiselect_count_label"),
                    )

                    IconButton(
                        onClick = callbacks.onToggleSelectAll,
                        enabled = totalCount > 0,
                        modifier =
                            Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("vault_multiselect_select_all_btn"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.SelectAll,
                            contentDescription =
                                stringResource(
                                    if (allSelected) {
                                        R.string.private_vault_multiselect_deselect_all_cd
                                    } else {
                                        R.string.private_vault_multiselect_select_all_cd
                                    },
                                ),
                            tint = if (allSelected) colors.primary else colors.onSurface,
                        )
                    }
                }

                FlowRow(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 4.dp, end = 4.dp, bottom = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = callbacks.onCopySelected,
                        enabled = hasSelection,
                        modifier =
                            Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("vault_multiselect_copy_btn"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ContentCopy,
                            contentDescription = stringResource(R.string.private_vault_multiselect_copy_cd),
                            tint = if (hasSelection) colors.onSurface else colors.onSurface.copy(alpha = 0.38f),
                        )
                    }

                    callbacks.onExportSelected?.let { onExport ->
                        IconButton(
                            onClick = onExport,
                            enabled = hasSelection,
                            modifier =
                                Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("vault_multiselect_export_btn"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Download,
                                contentDescription = stringResource(R.string.private_vault_multiselect_export_cd),
                                tint = if (hasSelection) colors.onSurface else colors.onSurface.copy(alpha = 0.38f),
                            )
                        }
                    }

                    callbacks.onUnvaultSelected?.let { onUnvault ->
                        IconButton(
                            onClick = onUnvault,
                            enabled = hasSelection,
                            modifier =
                                Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("vault_multiselect_unvault_btn"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Restore,
                                contentDescription = stringResource(R.string.private_vault_multiselect_unvault_cd),
                                tint = if (hasSelection) colors.onSurface else colors.onSurface.copy(alpha = 0.38f),
                            )
                        }
                    }

                    callbacks.onMoveSelectedToTrash?.let { onTrash ->
                        IconButton(
                            onClick = onTrash,
                            enabled = hasSelection,
                            modifier =
                                Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("vault_multiselect_trash_btn"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Delete,
                                contentDescription = stringResource(R.string.private_vault_multiselect_trash_cd),
                                tint = if (hasSelection) colors.error else colors.onSurface.copy(alpha = 0.38f),
                            )
                        }
                    }
                }

                HorizontalDivider(
                    thickness = 1.dp,
                    color = extended.cardBorder,
                )
            }
        }
    }
}

/**
 * Formats selected vaulted messages in chronological order with sender and timestamp headers
 * for sensitive clipboard copy.
 */
internal fun formatVaultMessagesForClipboard(
    messages: List<PrivateVaultConversationItem>,
    youLabel: String,
    formatTimestamp: (Long) -> String,
): String {
    val chronological =
        messages.sortedWith(
            compareBy<PrivateVaultConversationItem> { it.timestampMillis }
                .thenBy { it.meta.messageMetaId },
        )
    return chronological.joinToString(separator = "\n\n") { item ->
        val sender =
            if (item.isOutbound) {
                youLabel
            } else {
                item.meta.displayTitle
                    .ifBlank { item.meta.address }
                    .ifBlank { "Unknown" }
            }
        val timestamp = formatTimestamp(item.timestampMillis)
        buildString {
            append(sender)
            append(" · ")
            append(timestamp)
            val subject = item.subject?.trim().orEmpty()
            if (subject.isNotEmpty()) {
                append('\n')
                append("Subject: ")
                append(subject)
            }
            val body = item.bodyText.trim()
            if (body.isNotEmpty()) {
                append('\n')
                append(body)
            }
            item.attachments.forEach { attachment ->
                append('\n')
                append(formatVaultAttachmentPlaceholder(attachment))
            }
        }
    }
}

internal fun formatVaultMessagesForClipboard(
    context: Context,
    messages: List<PrivateVaultConversationItem>,
    youLabel: String,
    locale: Locale = Locale.getDefault(),
    zoneId: ZoneId = ZoneId.systemDefault(),
): String =
    formatVaultMessagesForClipboard(
        messages = messages,
        youLabel = youLabel,
        formatTimestamp = { timestampMillis ->
            formatVaultReaderTimestamp(
                context = context,
                timestampMillis = timestampMillis,
                locale = locale,
                zoneId = zoneId,
            )
        },
    )
