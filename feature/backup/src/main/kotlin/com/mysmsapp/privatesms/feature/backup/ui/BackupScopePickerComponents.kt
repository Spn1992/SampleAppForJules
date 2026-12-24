package com.mysmsapp.privatesms.feature.backup.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveActionRow
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsInteractiveSurfaceDefaults
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsInteractiveTonalSurface
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupConversationSummary
import com.mysmsapp.privatesms.feature.backup.worker.BackupDateRangePreset
import com.mysmsapp.privatesms.feature.backup.worker.BackupPreEstimate
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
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
    const val CUSTOM_DATE_RANGE_PICKER = "backup_custom_date_range_picker"
    const val CUSTOM_DATE_START_CHIP = "backup_custom_date_start_chip"
    const val CUSTOM_DATE_END_CHIP = "backup_custom_date_end_chip"
    const val CUSTOM_DATE_ERROR_TEXT = "backup_custom_date_error_text"
    const val CUSTOM_DATE_HELPER_TEXT = "backup_custom_date_helper_text"
    const val CUSTOM_DATE_ALL_TIME_BTN = "backup_custom_date_all_time_btn"
    const val CUSTOM_DATE_CANCEL_BTN = "backup_custom_date_cancel_btn"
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
                    AccessibleProgressIndicator(
                        contentDescription = stringResource(R.string.backup_estimate_calculating),
                        variant = AccessibleProgressIndicatorVariant.Circular,
                        strokeWidth = 2.dp,
                        modifier =
                            Modifier
                                .size(14.dp)
                                .testTag(BackupScopeTestTags.ESTIMATE_LOADING),
                    )
                }
            }
            when {
                isCalculating && estimate == null -> {
                    Text(
                        text = stringResource(R.string.backup_estimate_calculating),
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
                        modifier =
                            Modifier
                                .semantics { liveRegion = LiveRegionMode.Polite }
                                .testTag(BackupScopeTestTags.ESTIMATE_UNAVAILABLE_TEXT),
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

@Composable
internal fun BackupScopeFilterSection(
    selection: BackupContentSelection,
    onSelectDateRangePreset: (BackupDateRangePreset) -> Unit,
    onOpenConversationPicker: () -> Unit,
    modifier: Modifier = Modifier,
) {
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
        PrivateSmsSingleSelectChipGroup(
            layout = SingleSelectChipLayout.FlowWrap,
            horizontalSpacing = 8.dp,
            verticalSpacing = 4.dp,
        ) {
            BackupDateRangePreset.entries.forEach { preset ->
                RadioChip(
                    selected = selection.dateRangePreset == preset,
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

        val selectedCount = selection.includedThreadIds.size
        val conversationsSubtitle =
            if (selectedCount == 0) {
                stringResource(R.string.backup_scope_conversations_all)
            } else {
                pluralStringResource(
                    R.plurals.backup_scope_conversations_selected,
                    selectedCount,
                    selectedCount,
                )
            }
        ConversationFilterSummaryRow(
            title = stringResource(R.string.backup_scope_conversations_title),
            subtitle = conversationsSubtitle,
            buttonLabel = stringResource(R.string.backup_scope_conversations_choose_btn),
            buttonTestTag = BackupScopeTestTags.CONVERSATIONS_CHOOSE_BTN,
            onClick = onOpenConversationPicker,
            modifier = Modifier.testTag(BackupScopeTestTags.CONVERSATIONS_ROW),
        )
    }
}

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
    ConversationSelectionPickerSheet(
        items = conversations,
        selectedKeys = selectedThreadIds,
        itemKey = { it.threadId },
        matchesQuery = { item, query ->
            item.displayLabel.lowercase(Locale.ROOT).contains(query) ||
                item.address.lowercase(Locale.ROOT).contains(query)
        },
        itemTitle = { it.displayLabel },
        itemDetail = { conversation ->
            pluralStringResource(
                R.plurals.backup_scope_conversation_message_count,
                conversation.messageCount,
                conversation.messageCount,
            )
        },
        searchQuery = searchQuery,
        onUpdateSearchQuery = onUpdateSearchQuery,
        onApplySelection = onApplySelection,
        onDismiss = onDismiss,
        tags =
            ConversationSelectionPickerTags(
                sheetTag = BackupScopeTestTags.CONVERSATION_PICKER_SHEET,
                searchInputTag = BackupScopeTestTags.CONVERSATION_SEARCH_INPUT,
                itemTagPrefix = "backup_conversation_item_",
                allButtonTag = BackupScopeTestTags.CONVERSATION_ALL_BTN,
                applyButtonTag = BackupScopeTestTags.CONVERSATION_APPLY_BTN,
            ),
        copy =
            ConversationSelectionPickerCopy(
                title = stringResource(R.string.backup_scope_conversation_picker_title),
                subtitle = stringResource(R.string.backup_scope_conversation_picker_subtitle),
                searchLabel = stringResource(R.string.backup_scope_conversation_search_label),
                emptyText = stringResource(R.string.backup_scope_conversation_empty),
                allButtonLabel = stringResource(R.string.backup_scope_conversation_all_btn),
                applyButtonLabel = stringResource(R.string.backup_scope_conversation_apply_btn),
                loadingText = stringResource(R.string.backup_scope_conversation_loading),
            ),
        isLoading = isLoading,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BackupCustomDateRangeDialog(
    initialStartEpochMs: Long?,
    initialEndEpochMs: Long?,
    onDismiss: () -> Unit,
    onApply: (startEpochMs: Long?, endEpochMs: Long?) -> Unit,
    onSelectAllTime: (() -> Unit)? = null,
) {
    val locale = LocalLocale.current.platformLocale
    val initialState =
        remember(initialStartEpochMs, initialEndEpochMs) {
            BackupCustomDateRangeHelper.resolveInitialState(initialStartEpochMs, initialEndEpochMs)
        }

    val dateRangePickerState =
        rememberDateRangePickerState(
            initialSelectedStartDateMillis = initialState.pickerStartDayUtcMs,
            initialSelectedEndDateMillis = initialState.pickerEndDayUtcMs,
            initialDisplayedMonthMillis = initialState.displayedMonthUtcMs,
        )
    var detachedEndDayUtcMs by remember(initialStartEpochMs, initialEndEpochMs) {
        mutableStateOf(initialState.detachedEndDayUtcMs)
    }

    LaunchedEffect(dateRangePickerState.selectedStartDateMillis, dateRangePickerState.selectedEndDateMillis) {
        val currentDetachedEnd = detachedEndDayUtcMs ?: return@LaunchedEffect
        val pickedStart = dateRangePickerState.selectedStartDateMillis
        val pickedEnd = dateRangePickerState.selectedEndDateMillis
        when {
            pickedEnd != null -> detachedEndDayUtcMs = null
            pickedStart != null && pickedStart <= currentDetachedEnd -> {
                detachedEndDayUtcMs = null
                dateRangePickerState.setSelection(pickedStart, currentDetachedEnd)
            }
        }
    }

    val effectiveStartDayUtcMs = dateRangePickerState.selectedStartDateMillis
    val effectiveEndDayUtcMs = dateRangePickerState.selectedEndDateMillis ?: detachedEndDayUtcMs
    val validation =
        remember(effectiveStartDayUtcMs, effectiveEndDayUtcMs) {
            BackupCustomDateRangeHelper.validate(effectiveStartDayUtcMs, effectiveEndDayUtcMs)
        }
    val pickerColors =
        DatePickerDefaults.colors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            headlineContentColor = MaterialTheme.colorScheme.onSurface,
            weekdayContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            subheadContentColor = MaterialTheme.colorScheme.onSurface,
            navigationContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            selectedDayContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedDayContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            dayInSelectionRangeContainerColor = MaterialTheme.colorScheme.secondaryContainer,
            dayInSelectionRangeContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            todayDateBorderColor = MaterialTheme.colorScheme.primary,
            todayContentColor = MaterialTheme.colorScheme.primary,
        )

    DatePickerDialog(
        modifier = Modifier.testTag(BackupScopeTestTags.CUSTOM_DATE_DIALOG),
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        colors = pickerColors,
        confirmButton = {
            AdaptiveActionRow(
                modifier = Modifier.padding(horizontal = 8.dp),
                leadingContent = {
                    TextButton(
                        onClick = { onSelectAllTime?.invoke() ?: onApply(null, null) },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(BackupScopeTestTags.CUSTOM_DATE_ALL_TIME_BTN),
                    ) {
                        Text(stringResource(R.string.backup_scope_date_all_time))
                    }
                },
                trailingContent = {
                    TextButton(
                        onClick = onDismiss,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(BackupScopeTestTags.CUSTOM_DATE_CANCEL_BTN),
                    ) {
                        Text(stringResource(R.string.backup_cancel))
                    }
                    PrivateSmsPrimaryButton(
                        onClick = {
                            if (validation is BackupCustomDateRangeValidation.Valid) {
                                onApply(validation.startEpochMs, validation.endEpochMs)
                            }
                        },
                        enabled = validation is BackupCustomDateRangeValidation.Valid,
                        shape = CircleShape,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(BackupScopeTestTags.CUSTOM_DATE_APPLY_BTN),
                    ) {
                        Text(stringResource(R.string.backup_scope_custom_date_apply))
                    }
                },
            )
        },
        dismissButton = null,
    ) {
        DateRangePicker(
            state = dateRangePickerState,
            modifier =
                Modifier
                    .weight(1f, fill = false)
                    .testTag(BackupScopeTestTags.CUSTOM_DATE_RANGE_PICKER),
            colors = pickerColors,
            showModeToggle = true,
            title = {
                Text(
                    text = stringResource(R.string.backup_scope_custom_date_dialog_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier =
                        Modifier
                            .padding(start = 24.dp, end = 12.dp, top = 16.dp)
                            .semantics { heading() },
                )
            },
            headline = {
                CustomDateRangeDialogHeadline(
                    startDayUtcMs = effectiveStartDayUtcMs,
                    endDayUtcMs = effectiveEndDayUtcMs,
                    validation = validation,
                    locale = locale,
                    onClearStart = {
                        detachedEndDayUtcMs = effectiveEndDayUtcMs
                        dateRangePickerState.setSelection(null, null)
                    },
                    onClearEnd = {
                        detachedEndDayUtcMs = null
                        dateRangePickerState.setSelection(effectiveStartDayUtcMs, null)
                    },
                )
            },
        )
    }
}

@Composable
private fun CustomDateRangeDialogHeadline(
    startDayUtcMs: Long?,
    endDayUtcMs: Long?,
    validation: BackupCustomDateRangeValidation,
    locale: Locale,
    onClearStart: () -> Unit,
    onClearEnd: () -> Unit,
) {
    val openBound = stringResource(R.string.backup_scope_custom_date_open_bound)
    val startLabel =
        stringResource(
            R.string.backup_scope_custom_date_start_chip,
            startDayUtcMs?.let { BackupCustomDateRangeHelper.formatChipDateUtc(it, locale) } ?: openBound,
        )
    val endLabel =
        stringResource(
            R.string.backup_scope_custom_date_end_chip,
            endDayUtcMs?.let { BackupCustomDateRangeHelper.formatChipDateUtc(it, locale) } ?: openBound,
        )

    Column(
        modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CustomDateBoundChip(
                label = startLabel,
                clearContentDescription = stringResource(R.string.backup_scope_custom_date_clear_start),
                isClearable = startDayUtcMs != null,
                onClear = onClearStart,
                modifier =
                    Modifier
                        .weight(1f)
                        .testTag(BackupScopeTestTags.CUSTOM_DATE_START_CHIP),
            )
            CustomDateBoundChip(
                label = endLabel,
                clearContentDescription = stringResource(R.string.backup_scope_custom_date_clear_end),
                isClearable = endDayUtcMs != null,
                onClear = onClearEnd,
                modifier =
                    Modifier
                        .weight(1f)
                        .testTag(BackupScopeTestTags.CUSTOM_DATE_END_CHIP),
            )
        }
        when (validation) {
            BackupCustomDateRangeValidation.Inverted -> {
                Text(
                    text = stringResource(R.string.backup_scope_custom_date_inverted_error),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier =
                        Modifier
                            .semantics { liveRegion = LiveRegionMode.Assertive }
                            .testTag(BackupScopeTestTags.CUSTOM_DATE_ERROR_TEXT),
                )
            }
            BackupCustomDateRangeValidation.Empty -> {
                Text(
                    text = stringResource(R.string.backup_scope_custom_date_empty_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag(BackupScopeTestTags.CUSTOM_DATE_HELPER_TEXT),
                )
            }
            is BackupCustomDateRangeValidation.Valid -> {
                Text(
                    text = stringResource(R.string.backup_scope_custom_date_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag(BackupScopeTestTags.CUSTOM_DATE_HELPER_TEXT),
                )
            }
        }
    }
}

@Composable
private fun CustomDateBoundChip(
    label: String,
    clearContentDescription: String,
    isClearable: Boolean,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val containerColor =
        if (isClearable) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        }
    val contentColor =
        if (isClearable) {
            MaterialTheme.colorScheme.onSecondaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        }
    val border =
        if (isClearable) {
            PrivateSmsInteractiveSurfaceDefaults.tonalBorder()
        } else {
            PrivateSmsInteractiveSurfaceDefaults.border()
        }
    PrivateSmsInteractiveTonalSurface(
        onClick = onClear,
        enabled = isClearable,
        shape = RoundedCornerShape(8.dp),
        color = containerColor,
        contentColor = contentColor,
        border = border,
        modifier =
            modifier
                .semantics {
                    if (isClearable) {
                        role = Role.Button
                        contentDescription = "$label. $clearContentDescription"
                    }
                },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (isClearable) {
                Spacer(modifier = Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

internal sealed interface BackupCustomDateRangeValidation {
    data object Empty : BackupCustomDateRangeValidation

    data object Inverted : BackupCustomDateRangeValidation

    data class Valid(
        val startEpochMs: Long?,
        val endEpochMs: Long?,
    ) : BackupCustomDateRangeValidation
}

internal data class BackupCustomDateRangeInitialState(
    val pickerStartDayUtcMs: Long?,
    val pickerEndDayUtcMs: Long?,
    val detachedEndDayUtcMs: Long?,
    val displayedMonthUtcMs: Long?,
)

internal object BackupCustomDateRangeHelper {
    fun resolveInitialState(
        initialStartEpochMs: Long?,
        initialEndEpochMs: Long?,
    ): BackupCustomDateRangeInitialState {
        val startDay = initialStartEpochMs?.let(::normalizeToUtcStartOfDay)
        val endDay = initialEndEpochMs?.let(::normalizeToUtcStartOfDay)
        val isInverted = startDay != null && endDay != null && startDay > endDay
        val detachEnd = startDay == null || isInverted
        return BackupCustomDateRangeInitialState(
            pickerStartDayUtcMs = startDay,
            pickerEndDayUtcMs = if (detachEnd) null else endDay,
            detachedEndDayUtcMs = if (detachEnd) endDay else null,
            displayedMonthUtcMs = startDay ?: endDay,
        )
    }

    fun normalizeToUtcStartOfDay(epochMs: Long): Long =
        Instant
            .ofEpochMilli(epochMs)
            .atZone(ZoneOffset.UTC)
            .toLocalDate()
            .atStartOfDay(ZoneOffset.UTC)
            .toInstant()
            .toEpochMilli()

    fun toUtcEndOfDay(epochMs: Long): Long =
        Instant
            .ofEpochMilli(epochMs)
            .atZone(ZoneOffset.UTC)
            .toLocalDate()
            .plusDays(1)
            .atStartOfDay(ZoneOffset.UTC)
            .toInstant()
            .toEpochMilli() - 1L

    fun formatChipDateUtc(
        epochMs: Long,
        locale: Locale = Locale.US,
    ): String =
        Instant
            .ofEpochMilli(epochMs)
            .atZone(ZoneOffset.UTC)
            .toLocalDate()
            .format(DateTimeFormatter.ofPattern("MMM d, yyyy", locale))

    fun validate(
        startDayUtcMs: Long?,
        endDayUtcMs: Long?,
    ): BackupCustomDateRangeValidation {
        val normalizedStart = startDayUtcMs?.let(::normalizeToUtcStartOfDay)
        val normalizedEnd = endDayUtcMs?.let(::normalizeToUtcStartOfDay)
        return when {
            normalizedStart == null && normalizedEnd == null -> BackupCustomDateRangeValidation.Empty
            normalizedStart != null && normalizedEnd != null && normalizedStart > normalizedEnd ->
                BackupCustomDateRangeValidation.Inverted
            else ->
                BackupCustomDateRangeValidation.Valid(
                    startEpochMs = normalizedStart,
                    endEpochMs = normalizedEnd?.let(::toUtcEndOfDay),
                )
        }
    }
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
