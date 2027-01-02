package com.mysmsapp.privatesms.feature.backup.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.ExportDateRangeFilter
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveHeaderRow
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationSummary
import java.util.Locale

@Composable
@Suppress("LongMethod")
internal fun RestorePreviewMessageFiltersSection(
    preview: RestoreArchivePreview,
    selection: RestoreContentSelection,
    enabled: Boolean,
    onOpenConversationPicker: () -> Unit,
    onOpenDateRangePicker: () -> Unit,
    onClearFilters: () -> Unit,
    isVaultUnlocked: Boolean = false,
    isPreviewAlreadyGated: Boolean = false,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val locale = LocalLocale.current.platformLocale
    val effectivePreview =
        remember(preview, isVaultUnlocked, isPreviewAlreadyGated) {
            if (isPreviewAlreadyGated) preview else preview.withProtectedVaultGating(includeProtected = isVaultUnlocked)
        }
    val visibleKeys =
        remember(effectivePreview.conversations) {
            effectivePreview.conversations.mapTo(HashSet(effectivePreview.conversations.size)) { it.conversationKey }
        }
    val selectedConversations =
        remember(selection.selectedConversationKeys, visibleKeys) {
            selection.selectedConversationKeys.count { it in visibleKeys }
        }
    val filteredEstimate =
        remember(
            effectivePreview,
            selection.includeSms,
            selection.selectedConversationKeys,
            selection.dateRangeStartEpochMs,
            selection.dateRangeEndEpochMs,
        ) {
            if (selection.hasMessageFilter) {
                effectivePreview.estimateSelectedMessageCounts(selection, includeProtected = true)
            } else {
                null
            }
        }

    HorizontalDivider(
        modifier = Modifier.padding(vertical = 4.dp),
        color = extendedColors.cardBorder,
    )
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("restore_preview_filters_section"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AdaptiveHeaderRow(
            titleContent = { titleModifier ->
                Text(
                    text = stringResource(R.string.backup_restore_preview_filters_heading),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = titleModifier.semantics { heading() },
                )
            },
            trailingContent = {
                if (selection.hasMessageFilter) {
                    TextButton(
                        onClick = onClearFilters,
                        enabled = enabled,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("restore_preview_clear_filters_btn"),
                    ) {
                        Text(stringResource(R.string.backup_restore_preview_clear_filters_btn))
                    }
                }
            },
        )

        if (effectivePreview.conversations.isNotEmpty()) {
            val totalConversations = effectivePreview.conversations.size
            val conversationSummary =
                if (selectedConversations == 0) {
                    stringResource(R.string.backup_restore_preview_conversations_all, totalConversations)
                } else {
                    stringResource(
                        R.string.backup_restore_preview_conversations_selected,
                        selectedConversations,
                        totalConversations,
                    )
                }
            ConversationFilterSummaryRow(
                title = stringResource(R.string.backup_restore_preview_conversations_title),
                subtitle = conversationSummary,
                buttonLabel = stringResource(R.string.backup_restore_preview_conversations_choose_btn),
                buttonTestTag = "restore_preview_conversations_btn",
                onClick = onOpenConversationPicker,
                enabled = enabled,
            )
        }

        if (effectivePreview.earliestTimestampEpochMs != null && effectivePreview.latestTimestampEpochMs != null) {
            val openBound = stringResource(R.string.backup_scope_custom_date_open_bound)
            val currentRangeSummary =
                if (!selection.hasDateRangeFilter) {
                    stringResource(R.string.backup_restore_preview_date_range_all)
                } else {
                    val startLabel =
                        selection.dateRangeStartEpochMs?.let {
                            ExportDateRangeFilter.formatDate(it, locale)
                        } ?: openBound
                    val endLabel =
                        selection.dateRangeEndEpochMs?.let {
                            ExportDateRangeFilter.formatDate(it, locale)
                        } ?: openBound
                    stringResource(R.string.backup_scope_custom_date_summary, startLabel, endLabel)
                }
            val archiveBoundsSummary =
                stringResource(
                    R.string.backup_restore_preview_date_range_archive_bounds,
                    ExportDateRangeFilter.formatDate(effectivePreview.earliestTimestampEpochMs, locale),
                    ExportDateRangeFilter.formatDate(effectivePreview.latestTimestampEpochMs, locale),
                )
            ConversationFilterSummaryRow(
                title = stringResource(R.string.backup_restore_preview_date_range_title),
                subtitle = "$currentRangeSummary · $archiveBoundsSummary",
                buttonLabel = stringResource(R.string.backup_restore_preview_date_range_choose_btn),
                buttonTestTag = "restore_preview_date_range_btn",
                onClick = onOpenDateRangePicker,
                enabled = enabled,
            )
        }

        if (filteredEstimate != null) {
            RestorePreviewFilteredSummaryBlock(
                filteredEstimate = filteredEstimate,
                effectivePreview = effectivePreview,
                hasDateRangeFilter = selection.hasDateRangeFilter,
            )
        }
    }
}

@Composable
private fun RestorePreviewFilteredSummaryBlock(
    filteredEstimate: com.mysmsapp.privatesms.feature.backup.restore.RestoreSelectionMessageEstimate,
    effectivePreview: RestoreArchivePreview,
    hasDateRangeFilter: Boolean,
) {
    val estimatedCount = filteredEstimate.totalMessageCount
    val estimateText =
        if (hasDateRangeFilter) {
            stringResource(
                R.string.backup_restore_preview_filtered_count_up_to,
                estimatedCount,
                effectivePreview.totalMessageCount,
            )
        } else {
            stringResource(
                R.string.backup_restore_preview_filtered_count,
                estimatedCount,
                effectivePreview.totalMessageCount,
            )
        }
    Text(
        text = estimateText,
        style = MaterialTheme.typography.bodySmall,
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.primary,
        modifier =
            Modifier
                .semantics { liveRegion = LiveRegionMode.Polite }
                .testTag("restore_preview_filtered_count"),
    )
    if (effectivePreview.hasDuplicateClassification) {
        Text(
            text =
                stringResource(
                    R.string.backup_restore_preview_filtered_breakdown,
                    filteredEstimate.newMessageCount,
                    filteredEstimate.duplicateMessageCount,
                ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier =
                Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("restore_preview_filtered_duplicate_breakdown"),
        )
    }
}

@Composable
internal fun RestorePreviewFilterOverlays(
    preview: RestoreArchivePreview,
    selection: RestoreContentSelection,
    showConversationPicker: Boolean,
    showDateRangeDialog: Boolean,
    onDismissConversationPicker: () -> Unit,
    onDismissDateRangeDialog: () -> Unit,
    onSelectionChange: (RestoreContentSelection) -> Unit,
    isVaultUnlocked: Boolean = false,
    isPreviewAlreadyGated: Boolean = false,
) {
    if (!showConversationPicker && !showDateRangeDialog) return
    val effectivePreview =
        remember(preview, isVaultUnlocked, isPreviewAlreadyGated) {
            if (isPreviewAlreadyGated) preview else preview.withProtectedVaultGating(includeProtected = isVaultUnlocked)
        }
    if (showConversationPicker) {
        RestoreConversationPickerSheet(
            conversations = effectivePreview.conversations,
            selectedConversationKeys = selection.selectedConversationKeys,
            onApplySelection = { selectedKeys ->
                onDismissConversationPicker()
                onSelectionChange(selection.copy(selectedConversationKeys = selectedKeys))
            },
            onDismiss = onDismissConversationPicker,
            isVaultUnlocked = isVaultUnlocked,
        )
    }

    if (showDateRangeDialog) {
        BackupCustomDateRangeDialog(
            initialStartEpochMs = selection.dateRangeStartEpochMs ?: effectivePreview.earliestTimestampEpochMs,
            initialEndEpochMs = selection.dateRangeEndEpochMs ?: effectivePreview.latestTimestampEpochMs,
            onDismiss = onDismissDateRangeDialog,
            onApply = { startMs, endMs ->
                onDismissDateRangeDialog()
                onSelectionChange(
                    selection.copy(
                        dateRangeStartEpochMs = startMs,
                        dateRangeEndEpochMs = endMs,
                    ),
                )
            },
            onSelectAllTime = {
                onDismissDateRangeDialog()
                onSelectionChange(
                    selection.copy(
                        dateRangeStartEpochMs = null,
                        dateRangeEndEpochMs = null,
                    ),
                )
            },
        )
    }
}

@Composable
internal fun RestoreConversationPickerSheet(
    conversations: List<RestoreConversationSummary>,
    selectedConversationKeys: Set<String>,
    onApplySelection: (Set<String>) -> Unit,
    onDismiss: () -> Unit,
    isVaultUnlocked: Boolean = false,
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val visibleConversations =
        remember(conversations, isVaultUnlocked) {
            if (isVaultUnlocked) conversations else conversations.filterNot { it.isProtected }
        }
    ConversationSelectionPickerSheet(
        items = visibleConversations,
        selectedKeys = selectedConversationKeys,
        itemKey = { it.conversationKey },
        matchesQuery = { item, query ->
            item.displayLabel.lowercase(Locale.ROOT).contains(query) ||
                item.conversationKey.lowercase(Locale.ROOT).contains(query) ||
                item.latestSnippet.lowercase(Locale.ROOT).contains(query)
        },
        itemTitle = { it.displayLabel },
        itemDetail = { conversation ->
            val countLabel =
                pluralStringResource(
                    R.plurals.backup_scope_conversation_message_count,
                    conversation.messageCount,
                    conversation.messageCount,
                )
            if (conversation.latestSnippet.isNotBlank()) {
                "$countLabel · ${conversation.latestSnippet}"
            } else {
                countLabel
            }
        },
        searchQuery = searchQuery,
        onUpdateSearchQuery = { searchQuery = it },
        onApplySelection = onApplySelection,
        onDismiss = onDismiss,
        tags =
            ConversationSelectionPickerTags(
                sheetTag = "restore_conversation_picker_sheet",
                searchInputTag = "restore_conversation_search_input",
                itemTagPrefix = "restore_conversation_item_",
                allButtonTag = "restore_conversation_all_btn",
                applyButtonTag = "restore_conversation_apply_btn",
            ),
        copy =
            ConversationSelectionPickerCopy(
                title = stringResource(R.string.backup_restore_preview_conversation_picker_title),
                subtitle = stringResource(R.string.backup_restore_preview_conversation_picker_subtitle),
                searchLabel = stringResource(R.string.backup_restore_preview_conversation_search_label),
                emptyText = stringResource(R.string.backup_restore_preview_conversation_empty),
                allButtonLabel = stringResource(R.string.backup_scope_conversation_all_btn),
                applyButtonLabel = stringResource(R.string.backup_scope_conversation_apply_btn),
            ),
        containerColor = MaterialTheme.colorScheme.surface,
        applyNavigationBarsPadding = true,
        truncateItemText = true,
        itemVerticalPadding = 6.dp,
    )
}
