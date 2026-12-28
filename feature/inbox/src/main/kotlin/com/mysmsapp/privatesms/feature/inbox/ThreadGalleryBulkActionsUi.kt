package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveEqualButtonRow
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveHeaderRow
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors

@Composable
internal fun ThreadGalleryStorageSummaryCard(
    summary: ThreadGalleryStorageSummary,
    sortOrder: ThreadGallerySortOrder,
    onToggleSortOrder: () -> Unit,
    modifier: Modifier = Modifier,
    isEnrichingSizes: Boolean = false,
) {
    if (summary.totalAttachmentCount <= 0) return
    val colors = MaterialTheme.colorScheme
    val locale = LocalLocale.current.platformLocale
    val totalFormatted = ThreadGalleryStorageHelpers.formatByteSize(summary.totalBytes, locale)

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .testTag("thread_gallery_storage_summary"),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AdaptiveHeaderRow(
                modifier = Modifier.fillMaxWidth(),
                titleContent = { titleModifier ->
                    Row(
                        modifier = titleModifier,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.inbox_gallery_storage_total_format, totalFormatted),
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.onSurface,
                            modifier =
                                Modifier
                                    .weight(1f, fill = false)
                                    .semantics { heading() },
                        )
                        if (isEnrichingSizes) {
                            AccessibleProgressIndicator(
                                contentDescription = stringResource(R.string.inbox_gallery_storage_enriching_cd),
                                variant = AccessibleProgressIndicatorVariant.Circular,
                                strokeWidth = 2.dp,
                                color = colors.primary,
                                modifier =
                                    Modifier
                                        .size(16.dp)
                                        .testTag("thread_gallery_storage_enriching"),
                            )
                        }
                    }
                },
                trailingContent = {
                    val sortLabel =
                        stringResource(
                            if (sortOrder == ThreadGallerySortOrder.LARGEST_FIRST) {
                                R.string.inbox_gallery_sort_largest
                            } else {
                                R.string.inbox_gallery_sort_newest
                            },
                        )
                    val toggleSortActionLabel =
                        stringResource(
                            if (sortOrder == ThreadGallerySortOrder.LARGEST_FIRST) {
                                R.string.inbox_gallery_sort_switch_to_newest_action
                            } else {
                                R.string.inbox_gallery_sort_switch_to_largest_action
                            },
                        )
                    PrivateSmsOutlinedButton(
                        onClick = onToggleSortOrder,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier =
                            Modifier
                                .semantics {
                                    onClick(label = toggleSortActionLabel, action = null)
                                }.testTag("thread_gallery_sort_toggle"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.Sort,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(text = sortLabel)
                    }
                },
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (summary.photosCount > 0) {
                    StorageBreakdownPill(
                        label =
                            stringResource(
                                R.string.inbox_gallery_storage_photos_format,
                                summary.photosCount,
                                ThreadGalleryStorageHelpers.formatByteSize(summary.photosBytes, locale),
                            ),
                        testTag = "thread_gallery_storage_photos",
                    )
                }
                if (summary.videosCount > 0) {
                    StorageBreakdownPill(
                        label =
                            stringResource(
                                R.string.inbox_gallery_storage_videos_format,
                                summary.videosCount,
                                ThreadGalleryStorageHelpers.formatByteSize(summary.videosBytes, locale),
                            ),
                        testTag = "thread_gallery_storage_videos",
                    )
                }
                if (summary.audioCount > 0) {
                    StorageBreakdownPill(
                        label =
                            stringResource(
                                R.string.inbox_gallery_storage_audio_format,
                                summary.audioCount,
                                ThreadGalleryStorageHelpers.formatByteSize(summary.audioBytes, locale),
                            ),
                        testTag = "thread_gallery_storage_audio",
                    )
                }
                if (summary.filesCount > 0) {
                    StorageBreakdownPill(
                        label =
                            stringResource(
                                R.string.inbox_gallery_storage_files_format,
                                summary.filesCount,
                                ThreadGalleryStorageHelpers.formatByteSize(summary.filesBytes, locale),
                            ),
                        testTag = "thread_gallery_storage_files",
                    )
                }
            }
        }
    }
}

@Composable
private fun StorageBreakdownPill(
    label: String,
    testTag: String,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.small,
        color = colors.surfaceContainerHigh,
        modifier = Modifier.testTag(testTag),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = colors.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

@Composable
internal fun ThreadGallerySelectionTopBar(
    selectedCount: Int,
    selectedBytes: Long,
    allVisibleSelected: Boolean,
    onExitSelection: () -> Unit,
    onToggleSelectAll: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val locale = LocalLocale.current.platformLocale
    val formattedBytes = ThreadGalleryStorageHelpers.formatByteSize(selectedBytes, locale)

    Surface(
        color = colors.secondaryContainer,
        modifier = Modifier.fillMaxWidth().testTag("thread_gallery_selection_top_bar"),
    ) {
        AdaptiveHeaderRow(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 4.dp, vertical = 6.dp),
            titleContent = { titleModifier ->
                Row(
                    modifier = titleModifier,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = onExitSelection,
                        modifier =
                            Modifier
                                .size(48.dp)
                                .testTag("thread_gallery_exit_selection"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.inbox_gallery_close_selection_cd),
                            tint = colors.onSecondaryContainer,
                        )
                    }
                    Text(
                        text = stringResource(R.string.inbox_gallery_selected_summary_format, selectedCount, formattedBytes),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.onSecondaryContainer,
                        modifier =
                            Modifier
                                .weight(1f, fill = false)
                                .padding(horizontal = 8.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite }
                                .testTag("thread_gallery_selection_summary"),
                    )
                }
            },
            trailingContent = {
                TextButton(
                    onClick = onToggleSelectAll,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("thread_gallery_select_all"),
                ) {
                    Text(
                        text =
                            stringResource(
                                if (allVisibleSelected) {
                                    R.string.inbox_gallery_deselect_all
                                } else {
                                    R.string.inbox_gallery_select_all
                                },
                            ),
                        color = colors.onSecondaryContainer,
                    )
                }
            },
        )
    }
}

@Composable
internal fun ThreadGalleryBulkActionBar(
    selectedCount: Int,
    isBusy: Boolean,
    isSmsRoleHeld: Boolean,
    canDelete: Boolean,
    onExportSelected: () -> Unit,
    onDeleteSelected: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth().testTag("thread_gallery_bulk_action_bar"),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider(thickness = 1.dp, color = LocalPrivateSmsExtendedColors.current.cardBorder)
            if (!isSmsRoleHeld) {
                Text(
                    text = stringResource(R.string.inbox_gallery_readonly_delete_notice),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("thread_gallery_readonly_notice"),
                )
            }
            AdaptiveEqualButtonRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalSpacing = 10.dp,
                firstButton = { buttonModifier, _ ->
                    OutlinedButton(
                        onClick = onExportSelected,
                        enabled = selectedCount > 0 && !isBusy,
                        modifier =
                            buttonModifier
                                .heightIn(min = 48.dp)
                                .testTag("thread_gallery_bulk_export"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Download,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.inbox_gallery_bulk_export_cta),
                            modifier = Modifier.padding(start = 6.dp),
                        )
                    }
                },
                secondButton = { buttonModifier, _ ->
                    OutlinedButton(
                        onClick = onDeleteSelected,
                        enabled = selectedCount > 0 && !isBusy && isSmsRoleHeld && canDelete,
                        colors =
                            ButtonDefaults.outlinedButtonColors(
                                contentColor = colors.error,
                            ),
                        modifier =
                            buttonModifier
                                .heightIn(min = 48.dp)
                                .testTag("thread_gallery_bulk_delete"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.inbox_gallery_bulk_delete_cta),
                            modifier = Modifier.padding(start = 6.dp),
                        )
                    }
                },
            )
        }
    }
}

@Composable
internal fun ThreadGalleryDeleteConfirmDialog(
    selectedCount: Int,
    selectedBytes: Long,
    affectedAttachmentOnlyMmsCount: Int,
    onDismiss: () -> Unit,
    onConfirmDelete: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val locale = LocalLocale.current.platformLocale
    val formattedSize = ThreadGalleryStorageHelpers.formatByteSize(selectedBytes, locale)

    DestructiveActionConfirmDialog(
        title = stringResource(R.string.inbox_gallery_delete_dialog_title),
        impactSummary =
            pluralStringResource(
                R.plurals.inbox_gallery_delete_dialog_body,
                selectedCount,
                selectedCount,
                formattedSize,
            ),
        confirmLabel = stringResource(R.string.inbox_gallery_delete_confirm_cta),
        cancelLabel = stringResource(R.string.inbox_batch_delete_cancel),
        onConfirm = onConfirmDelete,
        onDismiss = onDismiss,
        confirmTestTag = "thread_gallery_delete_confirm_btn",
        extraContent =
            if (affectedAttachmentOnlyMmsCount > 0) {
                {
                    Text(
                        text =
                            pluralStringResource(
                                R.plurals.inbox_gallery_delete_attachment_only_warning,
                                affectedAttachmentOnlyMmsCount,
                                affectedAttachmentOnlyMmsCount,
                            ),
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = colors.error,
                        modifier = Modifier.testTag("thread_gallery_delete_attachment_only_warning"),
                    )
                }
            } else {
                null
            },
    )
}

@Composable
internal fun ThreadGalleryFileLeadingIcon(
    index: Int,
    isSelectionMode: Boolean,
    isSelected: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val icon =
        when {
            !isSelectionMode -> Icons.Outlined.AttachFile
            isSelected -> Icons.Filled.CheckCircle
            else -> Icons.Outlined.RadioButtonUnchecked
        }
    val iconModifier =
        Modifier
            .size(22.dp)
            .then(if (isSelectionMode) Modifier.testTag("thread_gallery_file_checkbox_$index") else Modifier)
    Icon(
        imageVector = icon,
        contentDescription = null,
        tint = if (isSelectionMode && isSelected) colors.primary else colors.onSurfaceVariant,
        modifier = iconModifier,
    )
}

internal fun formatThreadGalleryFileSubtitle(
    item: ThreadGalleryFileItem,
    resolvedTypeLabel: String,
    locale: java.util.Locale,
): String {
    val dateText = ThreadGalleryExtractor.formatShortDate(item.timestampEpochMs, locale = locale)
    val sizeText =
        item.sizeBytes?.takeIf { it > 0L }?.let {
            ThreadGalleryStorageHelpers.formatByteSize(it, locale)
        }
    return listOfNotNull(
        resolvedTypeLabel.takeIf { it.isNotBlank() },
        sizeText,
        dateText.takeIf { it.isNotBlank() },
    ).joinToString(" · ")
}

@Composable
internal fun ThreadGalleryStackedFileActions(showInChatButton: @Composable () -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        showInChatButton()
    }
}

@Composable
internal fun ThreadGalleryFileItemCardBody(
    index: Int,
    displayName: String,
    subtitle: String,
    isSelectionMode: Boolean,
    isSelected: Boolean,
    allowFullWrap: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val textMaxLines = if (allowFullWrap) Int.MAX_VALUE else 1
    val textOverflow = if (allowFullWrap) TextOverflow.Clip else TextOverflow.Ellipsis
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = if (allowFullWrap) Alignment.Top else Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ThreadGalleryFileLeadingIcon(
            index = index,
            isSelectionMode = isSelectionMode,
            isSelected = isSelected,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = displayName,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = colors.onSurface,
                maxLines = textMaxLines,
                overflow = textOverflow,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
                maxLines = textMaxLines,
                overflow = textOverflow,
            )
        }
    }
}
