package com.mysmsapp.privatesms.feature.backup.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveActionRow
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.component.accessibleLabelWithContext
import com.mysmsapp.privatesms.core.designsystem.component.mergedSemanticGroup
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
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val locale = LocalLocale.current.platformLocale
    val estimatedCount = preview.estimatedSelectedMessageCount(selection)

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
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.backup_restore_preview_filters_heading),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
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
        }

        if (preview.conversations.isNotEmpty()) {
            val totalConversations = preview.conversations.size
            val selectedConversations = selection.selectedConversationKeys.size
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
            RestorePreviewFilterRow(
                title = stringResource(R.string.backup_restore_preview_conversations_title),
                subtitle = conversationSummary,
                buttonLabel = stringResource(R.string.backup_restore_preview_conversations_choose_btn),
                enabled = enabled,
                buttonTestTag = "restore_preview_conversations_btn",
                onClick = onOpenConversationPicker,
            )
        }

        if (preview.earliestTimestampEpochMs != null && preview.latestTimestampEpochMs != null) {
            val openBound = stringResource(R.string.backup_scope_custom_date_open_bound)
            val currentRangeSummary =
                if (!selection.hasDateRangeFilter) {
                    stringResource(R.string.backup_restore_preview_date_range_all)
                } else {
                    val startLabel =
                        selection.dateRangeStartEpochMs?.let {
                            BackupCustomDateRangeHelper.formatChipDateUtc(it, locale)
                        } ?: openBound
                    val endLabel =
                        selection.dateRangeEndEpochMs?.let {
                            BackupCustomDateRangeHelper.formatChipDateUtc(it, locale)
                        } ?: openBound
                    stringResource(R.string.backup_scope_custom_date_summary, startLabel, endLabel)
                }
            val archiveBoundsSummary =
                stringResource(
                    R.string.backup_restore_preview_date_range_archive_bounds,
                    BackupCustomDateRangeHelper.formatChipDateUtc(preview.earliestTimestampEpochMs, locale),
                    BackupCustomDateRangeHelper.formatChipDateUtc(preview.latestTimestampEpochMs, locale),
                )
            RestorePreviewFilterRow(
                title = stringResource(R.string.backup_restore_preview_date_range_title),
                subtitle = "$currentRangeSummary · $archiveBoundsSummary",
                buttonLabel = stringResource(R.string.backup_restore_preview_date_range_choose_btn),
                enabled = enabled,
                buttonTestTag = "restore_preview_date_range_btn",
                onClick = onOpenDateRangePicker,
            )
        }

        if (selection.hasMessageFilter) {
            val estimateText =
                if (selection.hasDateRangeFilter) {
                    stringResource(
                        R.string.backup_restore_preview_filtered_count_up_to,
                        estimatedCount,
                        preview.totalMessageCount,
                    )
                } else {
                    stringResource(
                        R.string.backup_restore_preview_filtered_count,
                        estimatedCount,
                        preview.totalMessageCount,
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
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun RestorePreviewFilterRow(
    title: String,
    subtitle: String,
    buttonLabel: String,
    enabled: Boolean,
    buttonTestTag: String,
    onClick: () -> Unit,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier =
                Modifier
                    .weight(1f)
                    .padding(end = 12.dp)
                    .mergedSemanticGroup(),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        OutlinedButton(
            onClick = onClick,
            enabled = enabled,
            border = BorderStroke(1.dp, extendedColors.controlBorder),
            shape = CircleShape,
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .accessibleLabelWithContext(
                        visibleLabel = buttonLabel,
                        supplementalContext = title,
                    ).testTag(buttonTestTag),
        ) {
            Text(text = buttonLabel)
        }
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
) {
    if (showConversationPicker) {
        RestoreConversationPickerSheet(
            conversations = preview.conversations,
            selectedConversationKeys = selection.selectedConversationKeys,
            onApplySelection = { selectedKeys ->
                onDismissConversationPicker()
                onSelectionChange(selection.copy(selectedConversationKeys = selectedKeys))
            },
            onDismiss = onDismissConversationPicker,
        )
    }

    if (showDateRangeDialog) {
        BackupCustomDateRangeDialog(
            initialStartEpochMs = selection.dateRangeStartEpochMs ?: preview.earliestTimestampEpochMs,
            initialEndEpochMs = selection.dateRangeEndEpochMs ?: preview.latestTimestampEpochMs,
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
@Suppress("LongMethod")
internal fun RestoreConversationPickerSheet(
    conversations: List<RestoreConversationSummary>,
    selectedConversationKeys: Set<String>,
    onApplySelection: (Set<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    var draftSelected by remember(selectedConversationKeys) { mutableStateOf(selectedConversationKeys) }
    var searchQuery by remember { mutableStateOf("") }
    val normalizedQuery = searchQuery.trim().lowercase(Locale.ROOT)
    val filteredConversations =
        remember(conversations, normalizedQuery) {
            if (normalizedQuery.isEmpty()) {
                conversations
            } else {
                conversations.filter { item ->
                    item.displayLabel.lowercase(Locale.ROOT).contains(normalizedQuery) ||
                        item.conversationKey.lowercase(Locale.ROOT).contains(normalizedQuery) ||
                        item.latestSnippet.lowercase(Locale.ROOT).contains(normalizedQuery)
                }
            }
        }

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        testTag = "restore_conversation_picker_sheet",
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.backup_restore_preview_conversation_picker_title),
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.backup_restore_preview_conversation_picker_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                singleLine = true,
                label = { Text(stringResource(R.string.backup_restore_preview_conversation_search_label)) },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("restore_conversation_search_input"),
            )
            if (filteredConversations.isEmpty()) {
                Text(
                    text = stringResource(R.string.backup_restore_preview_conversation_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier =
                        Modifier
                            .padding(vertical = 12.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                )
            } else {
                LazyColumn(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(filteredConversations, key = { it.conversationKey }) { conversation ->
                        val isSelected = conversation.conversationKey in draftSelected
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clip(MaterialTheme.shapes.small)
                                    .toggleable(
                                        value = isSelected,
                                        role = Role.Checkbox,
                                        onValueChange = { checked ->
                                            draftSelected =
                                                if (checked) {
                                                    draftSelected + conversation.conversationKey
                                                } else {
                                                    draftSelected - conversation.conversationKey
                                                }
                                        },
                                    ).padding(horizontal = 4.dp, vertical = 6.dp)
                                    .testTag("restore_conversation_item_${conversation.conversationKey}"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = isSelected,
                                onCheckedChange = null,
                                colors =
                                    CheckboxDefaults.colors(
                                        checkedColor = extendedColors.primaryAction.container,
                                        checkmarkColor = extendedColors.primaryAction.content,
                                        uncheckedColor = extendedColors.controlBorder,
                                    ),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = conversation.displayLabel,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val countLabel =
                                    pluralStringResource(
                                        R.plurals.backup_scope_conversation_message_count,
                                        conversation.messageCount,
                                        conversation.messageCount,
                                    )
                                val detail =
                                    if (conversation.latestSnippet.isNotBlank()) {
                                        "$countLabel · ${conversation.latestSnippet}"
                                    } else {
                                        countLabel
                                    }
                                Text(
                                    text = detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
            AdaptiveActionRow(
                modifier = Modifier.padding(bottom = 12.dp),
                leadingContent = {
                    TextButton(
                        onClick = { onApplySelection(emptySet()) },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("restore_conversation_all_btn"),
                    ) {
                        Text(stringResource(R.string.backup_scope_conversation_all_btn))
                    }
                },
                trailingContent = {
                    PrivateSmsPrimaryButton(
                        onClick = { onApplySelection(draftSelected) },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("restore_conversation_apply_btn"),
                    ) {
                        Text(stringResource(R.string.backup_scope_conversation_apply_btn))
                    }
                },
            )
        }
    }
}
