package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Forward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalDialog
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors

/**
 * Pending undoable batch action performed during conversation thread multi-select.
 */
sealed interface ConversationUndoAction {
    val summaryMessage: String

    data class BatchStar(
        val messageIds: Set<String>,
        val appliedStarred: Boolean,
        override val summaryMessage: String,
    ) : ConversationUndoAction

    data class BatchDelete(
        val deletedMessages: List<EvaluatedSmsMessage>,
        override val summaryMessage: String,
    ) : ConversationUndoAction
}

internal data class MultiSelectBarCallbacks(
    val onClearSelection: () -> Unit,
    val onSelectAll: () -> Unit,
    val onBatchToggleStar: () -> Unit,
    val onBatchDeleteRequest: () -> Unit,
    val onBatchCopy: (() -> Unit)? = null,
    val onBatchForward: (() -> Unit)? = null,
    val onBlockSender: (() -> Unit)? = null,
    val onReportNotSpam: (() -> Unit)? = null,
)

@Composable
internal fun ConversationMultiSelectTopBar(
    selectedCount: Int,
    totalCount: Int,
    allSelectedStarred: Boolean,
    callbacks: MultiSelectBarCallbacks,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    val allSelected = totalCount > 0 && selectedCount >= totalCount

    Surface(
        color = colors.surfaceContainerLow,
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("conversation_multiselect_top_bar"),
    ) {
        Column(modifier = Modifier.statusBarsPadding()) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                IconButton(
                    onClick = callbacks.onClearSelection,
                    modifier =
                        Modifier
                            .size(48.dp)
                            .testTag("multiselect_clear_btn"),
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = stringResource(R.string.inbox_multiselect_clear_cd),
                        tint = colors.onSurface,
                    )
                }

                Text(
                    text = stringResource(R.string.inbox_multiselect_count_format, selectedCount),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onSurface,
                    modifier =
                        Modifier
                            .weight(1f)
                            .padding(horizontal = 8.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("multiselect_count_label"),
                )

                IconButton(
                    onClick = callbacks.onSelectAll,
                    modifier =
                        Modifier
                            .size(48.dp)
                            .testTag("multiselect_select_all_btn"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.SelectAll,
                        contentDescription =
                            stringResource(
                                if (allSelected) {
                                    R.string.inbox_multiselect_deselect_all_cd
                                } else {
                                    R.string.inbox_multiselect_select_all_cd
                                },
                            ),
                        tint = if (allSelected) colors.primary else colors.onSurface,
                    )
                }

                callbacks.onBatchCopy?.let { onCopy ->
                    IconButton(
                        onClick = onCopy,
                        modifier =
                            Modifier
                                .size(48.dp)
                                .testTag("multiselect_copy_btn"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ContentCopy,
                            contentDescription = stringResource(R.string.inbox_multiselect_copy_cd),
                            tint = colors.onSurface,
                        )
                    }
                }

                callbacks.onBatchForward?.let { onForward ->
                    IconButton(
                        onClick = onForward,
                        modifier =
                            Modifier
                                .size(48.dp)
                                .testTag("multiselect_forward_btn"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.Forward,
                            contentDescription = stringResource(R.string.inbox_multiselect_forward_cd),
                            tint = colors.onSurface,
                        )
                    }
                }

                IconButton(
                    onClick = callbacks.onBatchToggleStar,
                    modifier =
                        Modifier
                            .size(48.dp)
                            .testTag("multiselect_star_btn"),
                ) {
                    Icon(
                        imageVector = if (allSelectedStarred) Icons.Filled.Star else Icons.Outlined.StarOutline,
                        contentDescription =
                            stringResource(
                                if (allSelectedStarred) {
                                    R.string.inbox_multiselect_unstar_cd
                                } else {
                                    R.string.inbox_multiselect_star_cd
                                },
                            ),
                        tint = if (allSelectedStarred) extended.starAccent else colors.onSurface,
                    )
                }

                IconButton(
                    onClick = callbacks.onBatchDeleteRequest,
                    modifier =
                        Modifier
                            .size(48.dp)
                            .testTag("multiselect_delete_btn"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Delete,
                        contentDescription = stringResource(R.string.inbox_multiselect_delete_cd),
                        tint = colors.error,
                    )
                }
            }

            if (callbacks.onBlockSender != null || callbacks.onReportNotSpam != null) {
                FlowRow(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    callbacks.onBlockSender?.let { onBlock ->
                        TextButton(
                            onClick = onBlock,
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("multiselect_block_btn"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Block,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = colors.error,
                            )
                            Text(
                                text = stringResource(R.string.inbox_multiselect_block_action),
                                color = colors.error,
                                modifier = Modifier.padding(start = 6.dp),
                            )
                        }
                    }
                    callbacks.onReportNotSpam?.let { onNotSpam ->
                        TextButton(
                            onClick = onNotSpam,
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("multiselect_not_spam_btn"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.CheckCircle,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = colors.primary,
                            )
                            Text(
                                text = stringResource(R.string.inbox_multiselect_not_spam_action),
                                color = colors.primary,
                                modifier = Modifier.padding(start = 6.dp),
                            )
                        }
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

@Composable
internal fun ConversationBatchDeleteDialog(
    selectedCount: Int,
    onConfirmDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val titleText =
        if (selectedCount == 1) {
            stringResource(R.string.inbox_batch_delete_title_single)
        } else {
            stringResource(R.string.inbox_batch_delete_title_plural_format, selectedCount)
        }

    MySmsModalDialog(
        onDismissRequest = onDismiss,
        testTag = "conversation_batch_delete_dialog",
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionHeader(
                title = titleText,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
            )
            Text(
                text = stringResource(R.string.inbox_batch_delete_body),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    onClick = onDismiss,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("batch_delete_cancel_btn"),
                ) {
                    Text(text = stringResource(R.string.inbox_batch_delete_cancel))
                }
                Button(
                    onClick = onConfirmDelete,
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = colors.error,
                            contentColor = colors.onError,
                        ),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("batch_delete_confirm_btn"),
                ) {
                    Text(text = stringResource(R.string.inbox_batch_delete_confirm))
                }
            }
        }
    }
}

@Composable
internal fun ConversationUndoBanner(
    action: ConversationUndoAction,
    onUndo: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    AccessibleStatusBanner(
        message = action.summaryMessage,
        severity = AccessibleStatusBannerSeverity.Info,
        modifier = modifier.testTag("conversation_undo_banner"),
        trailingContent = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onUndo,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("conversation_undo_btn"),
                ) {
                    Text(
                        text = stringResource(R.string.inbox_undo_action),
                        color = colors.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                TextButton(
                    onClick = onDismiss,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("conversation_undo_dismiss_btn"),
                ) {
                    Text(
                        text = stringResource(R.string.inbox_undo_dismiss),
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        },
    )
}

@Composable
internal fun ConversationVaultLockConfirmDialog(
    onConfirmLock: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    MySmsModalDialog(
        onDismissRequest = onDismiss,
        testTag = "conversation_vault_lock_dialog",
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.inbox_vault_lock_confirm_title),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
            )
            Text(
                text = stringResource(R.string.inbox_vault_lock_confirm_body),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    onClick = onDismiss,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("vault_lock_cancel_btn"),
                ) {
                    Text(text = stringResource(R.string.inbox_vault_lock_cancel_cta))
                }
                Button(
                    onClick = onConfirmLock,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("vault_lock_confirm_btn"),
                ) {
                    Text(text = stringResource(R.string.inbox_vault_lock_confirm_cta))
                }
            }
        }
    }
}
