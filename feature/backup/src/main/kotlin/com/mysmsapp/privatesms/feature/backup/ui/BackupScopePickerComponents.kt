package com.mysmsapp.privatesms.feature.backup.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupConversationSummary
import com.mysmsapp.privatesms.feature.backup.worker.BackupDateRangePreset
import com.mysmsapp.privatesms.feature.backup.worker.BackupPreEstimate
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import java.util.Locale

object BackupScopeTestTags {
    const val ESTIMATE_SECTION = "backup_pre_estimate_section"
    const val ESTIMATE_LOADING = "backup_pre_estimate_loading"
    const val ESTIMATE_COUNTS_TEXT = "backup_pre_estimate_counts"
    const val ESTIMATE_TOTAL_SIZE_TEXT = "backup_pre_estimate_total_size"
    const val ESTIMATE_LOW_STORAGE_WARNING = "backup_pre_estimate_low_storage_warning"
    const val ESTIMATE_UNAVAILABLE_TEXT = "backup_pre_estimate_unavailable"
    const val DATE_RANGE_CHIP_PREFIX = "backup_date_range_"
    const val CONVERSATIONS_ROW = "backup_scope_conversations_row"
    const val CONVERSATIONS_CHOOSE_BTN = "backup_scope_conversations_choose_btn"
    const val CONVERSATION_PICKER_SHEET = "backup_conversation_picker_sheet"
    const val CONVERSATION_SEARCH_INPUT = "backup_conversation_search_input"
    const val CONVERSATION_ALL_BTN = "backup_conversation_all_btn"
    const val CONVERSATION_APPLY_BTN = "backup_conversation_apply_btn"
    const val CUSTOM_DATE_DIALOG = "backup_custom_date_dialog"
    const val CUSTOM_DATE_START_INPUT = "backup_custom_date_start_input"
    const val CUSTOM_DATE_END_INPUT = "backup_custom_date_end_input"
    const val CUSTOM_DATE_APPLY_BTN = "backup_custom_date_apply_btn"
}

@Composable
internal fun PreBackupEstimateSection(
    estimate: BackupPreEstimate?,
    isCalculating: Boolean,
    hasError: Boolean,
    modifier: Modifier = Modifier,
) {
    val locale = LocalLocale.current.platformLocale
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.small,
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(BackupScopeTestTags.ESTIMATE_SECTION),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.backup_estimate_section_title),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (isCalculating) {
                    CircularProgressIndicator(
                        modifier =
                            Modifier
                                .size(14.dp)
                                .testTag(BackupScopeTestTags.ESTIMATE_LOADING),
                        strokeWidth = 2.dp,
                    )
                }
            }
            when {
                isCalculating && estimate == null -> {
                    Text(
                        text = stringResource(R.string.backup_estimate_calculating),
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                estimate != null -> {
                    val attachmentBytesLabel = formatBackupEstimateBytes(estimate.estimatedAttachmentBytes, locale)
                    val totalSizeLabel = formatBackupEstimateBytes(estimate.estimatedTotalArchiveBytes, locale)
                    Text(
                        text =
                            stringResource(
                                R.string.backup_estimate_counts_summary,
                                estimate.smsCount,
                                estimate.mmsCount,
                                estimate.mmsAttachmentCount,
                                attachmentBytesLabel,
                            ),
                        modifier =
                            Modifier
                                .semantics { liveRegion = LiveRegionMode.Polite }
                                .testTag(BackupScopeTestTags.ESTIMATE_COUNTS_TEXT),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.backup_estimate_total_size, totalSizeLabel),
                        modifier = Modifier.testTag(BackupScopeTestTags.ESTIMATE_TOTAL_SIZE_TEXT),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    val availableBytes = estimate.availableStorageBytes
                    if (availableBytes != null) {
                        val availableLabel = formatBackupEstimateBytes(availableBytes, locale)
                        Text(
                            text = stringResource(R.string.backup_estimate_available_space, availableLabel),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (estimate.isLowStorageWarning) {
                            LowStorageWarningBanner(
                                estimatedSizeLabel = totalSizeLabel,
                                availableSizeLabel = availableLabel,
                            )
                        }
                    }
                }
                hasError -> {
                    Text(
                        text = stringResource(R.string.backup_estimate_unavailable),
                        modifier = Modifier.testTag(BackupScopeTestTags.ESTIMATE_UNAVAILABLE_TEXT),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun LowStorageWarningBanner(
    estimatedSizeLabel: String,
    availableSizeLabel: String,
) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = MaterialTheme.shapes.small,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(top = 4.dp)
                .testTag(BackupScopeTestTags.ESTIMATE_LOW_STORAGE_WARNING),
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = stringResource(R.string.backup_estimate_low_storage_title),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Text(
                text =
                    stringResource(
                        R.string.backup_estimate_low_storage_body,
                        estimatedSizeLabel,
                        availableSizeLabel,
                    ),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BackupScopeFilterSection(
    selection: BackupContentSelection,
    onSelectDateRangePreset: (BackupDateRangePreset) -> Unit,
    onOpenConversationPicker: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.backup_scope_date_range_title),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            BackupDateRangePreset.entries.forEach { preset ->
                val selected = selection.dateRangePreset == preset
                FilterChip(
                    selected = selected,
                    onClick = { onSelectDateRangePreset(preset) },
                    label = { Text(text = dateRangePresetLabel(preset)) },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(
                                BackupScopeTestTags.DATE_RANGE_CHIP_PREFIX + preset.name.lowercase(Locale.ROOT),
                            ),
                )
            }
        }
        if (selection.dateRangePreset == BackupDateRangePreset.CUSTOM) {
            val openBound = stringResource(R.string.backup_scope_custom_date_open_bound)
            val startText = selection.customDateRangeStartEpochMs?.let(::formatIsoDateUtc) ?: openBound
            val endText = selection.customDateRangeEndEpochMs?.let(::formatIsoDateUtc) ?: openBound
            Text(
                text = stringResource(R.string.backup_scope_custom_date_summary, startText, endText),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHigh)

        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag(BackupScopeTestTags.CONVERSATIONS_ROW),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(
                    text = stringResource(R.string.backup_scope_conversations_title),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                val selectedCount = selection.includedThreadIds.size
                Text(
                    text =
                        if (selectedCount == 0) {
                            stringResource(R.string.backup_scope_conversations_all)
                        } else {
                            pluralStringResource(
                                R.plurals.backup_scope_conversations_selected,
                                selectedCount,
                                selectedCount,
                            )
                        },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedButton(
                onClick = onOpenConversationPicker,
                border = BorderStroke(1.dp, extendedColors.controlBorder),
                shape = CircleShape,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(BackupScopeTestTags.CONVERSATIONS_CHOOSE_BTN),
            ) {
                Text(text = stringResource(R.string.backup_scope_conversations_choose_btn))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BackupConversationPickerSheet(
    conversations: List<BackupConversationSummary>,
    selectedThreadIds: Set<Long>,
    searchQuery: String,
    isLoading: Boolean,
    onUpdateSearchQuery: (String) -> Unit,
    onApplySelection: (Set<Long>) -> Unit,
    onDismiss: () -> Unit,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    var draftSelected by remember(selectedThreadIds) { mutableStateOf(selectedThreadIds) }
    val normalizedQuery = searchQuery.trim().lowercase(Locale.ROOT)
    val filteredConversations =
        remember(conversations, normalizedQuery) {
            if (normalizedQuery.isEmpty()) {
                conversations
            } else {
                conversations.filter { item ->
                    item.displayLabel.lowercase(Locale.ROOT).contains(normalizedQuery) ||
                        item.address.lowercase(Locale.ROOT).contains(normalizedQuery)
                }
            }
        }

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(BackupScopeTestTags.CONVERSATION_PICKER_SHEET),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.backup_scope_conversation_picker_title),
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.backup_scope_conversation_picker_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = searchQuery,
                onValueChange = onUpdateSearchQuery,
                singleLine = true,
                label = { Text(stringResource(R.string.backup_scope_conversation_search_label)) },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(BackupScopeTestTags.CONVERSATION_SEARCH_INPUT),
            )
            when {
                isLoading -> {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text(
                            text = stringResource(R.string.backup_scope_conversation_loading),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                filteredConversations.isEmpty() -> {
                    Text(
                        text = stringResource(R.string.backup_scope_conversation_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                }
                else -> {
                    LazyColumn(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(filteredConversations, key = { it.threadId }) { conversation ->
                            val isSelected = conversation.threadId in draftSelected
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
                                                        draftSelected + conversation.threadId
                                                    } else {
                                                        draftSelected - conversation.threadId
                                                    }
                                            },
                                        ).padding(horizontal = 4.dp, vertical = 4.dp)
                                        .testTag("backup_conversation_item_${conversation.threadId}"),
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
                                    )
                                    Text(
                                        text =
                                            pluralStringResource(
                                                R.plurals.backup_scope_conversation_message_count,
                                                conversation.messageCount,
                                                conversation.messageCount,
                                            ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = { onApplySelection(emptySet()) },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(BackupScopeTestTags.CONVERSATION_ALL_BTN),
                ) {
                    Text(stringResource(R.string.backup_scope_conversation_all_btn))
                }
                PrivateSmsPrimaryButton(
                    onClick = { onApplySelection(draftSelected) },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(BackupScopeTestTags.CONVERSATION_APPLY_BTN),
                ) {
                    Text(stringResource(R.string.backup_scope_conversation_apply_btn))
                }
            }
        }
    }
}

@Composable
internal fun BackupCustomDateRangeDialog(
    initialStartEpochMs: Long?,
    initialEndEpochMs: Long?,
    onDismiss: () -> Unit,
    onApply: (startEpochMs: Long?, endEpochMs: Long?) -> Unit,
) {
    var startInput by remember(initialStartEpochMs) {
        mutableStateOf(initialStartEpochMs?.let(::formatIsoDateUtc).orEmpty())
    }
    var endInput by remember(initialEndEpochMs) {
        mutableStateOf(initialEndEpochMs?.let(::formatIsoDateUtc).orEmpty())
    }
    var hasParseError by remember { mutableStateOf(false) }

    PrivateSmsAlertDialog(
        modifier = Modifier.testTag(BackupScopeTestTags.CUSTOM_DATE_DIALOG),
        onDismissRequest = onDismiss,
        title = stringResource(R.string.backup_scope_custom_date_dialog_title),
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.backup_scope_custom_date_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = startInput,
                    onValueChange = {
                        startInput = it
                        hasParseError = false
                    },
                    singleLine = true,
                    label = { Text(stringResource(R.string.backup_scope_custom_date_start_label)) },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(BackupScopeTestTags.CUSTOM_DATE_START_INPUT),
                )
                OutlinedTextField(
                    value = endInput,
                    onValueChange = {
                        endInput = it
                        hasParseError = false
                    },
                    singleLine = true,
                    label = { Text(stringResource(R.string.backup_scope_custom_date_end_label)) },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(BackupScopeTestTags.CUSTOM_DATE_END_INPUT),
                )
                if (hasParseError) {
                    Text(
                        text = stringResource(R.string.backup_scope_custom_date_invalid),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val parsedStart = parseIsoDateStartUtc(startInput)
                    val parsedEnd = parseIsoDateEndUtc(endInput)
                    val invalidStart = startInput.isNotBlank() && parsedStart == null
                    val invalidEnd = endInput.isNotBlank() && parsedEnd == null
                    if (invalidStart || invalidEnd) {
                        hasParseError = true
                    } else {
                        onApply(parsedStart, parsedEnd)
                    }
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(BackupScopeTestTags.CUSTOM_DATE_APPLY_BTN),
            ) {
                Text(stringResource(R.string.backup_scope_custom_date_apply))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.backup_cancel))
            }
        },
    )
}

@Composable
private fun dateRangePresetLabel(preset: BackupDateRangePreset): String =
    when (preset) {
        BackupDateRangePreset.ALL_TIME -> stringResource(R.string.backup_scope_date_all_time)
        BackupDateRangePreset.LAST_30_DAYS -> stringResource(R.string.backup_scope_date_30_days)
        BackupDateRangePreset.LAST_90_DAYS -> stringResource(R.string.backup_scope_date_90_days)
        BackupDateRangePreset.LAST_YEAR -> stringResource(R.string.backup_scope_date_year)
        BackupDateRangePreset.CUSTOM -> stringResource(R.string.backup_scope_date_custom)
    }

internal fun formatBackupEstimateBytes(
    bytes: Long,
    locale: Locale = Locale.ROOT,
): String {
    val safeBytes = bytes.coerceAtLeast(0L)
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        safeBytes >= gb -> String.format(locale, "%.2f GB", safeBytes / gb)
        safeBytes >= mb * 0.1 -> String.format(locale, "%.1f MB", safeBytes / mb)
        safeBytes >= kb -> String.format(locale, "%.1f KB", safeBytes / kb)
        else -> String.format(locale, "%d B", safeBytes)
    }
}

private fun formatIsoDateUtc(epochMs: Long): String =
    Instant
        .ofEpochMilli(epochMs)
        .atZone(ZoneOffset.UTC)
        .toLocalDate()
        .toString()

private fun parseIsoDateStartUtc(raw: String): Long? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    return try {
        LocalDate
            .parse(trimmed)
            .atStartOfDay(ZoneOffset.UTC)
            .toInstant()
            .toEpochMilli()
    } catch (_: DateTimeParseException) {
        null
    }
}

private fun parseIsoDateEndUtc(raw: String): Long? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    return try {
        LocalDate
            .parse(trimmed)
            .plusDays(1)
            .atStartOfDay(ZoneOffset.UTC)
            .toInstant()
            .toEpochMilli() - 1L
    } catch (_: DateTimeParseException) {
        null
    }
}
