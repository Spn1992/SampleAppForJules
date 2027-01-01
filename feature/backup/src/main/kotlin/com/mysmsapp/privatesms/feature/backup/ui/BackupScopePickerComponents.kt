package com.mysmsapp.privatesms.feature.backup.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.CustomDateRangeDialog
import com.mysmsapp.privatesms.core.designsystem.component.CustomDateRangeDialogCopy
import com.mysmsapp.privatesms.core.designsystem.component.CustomDateRangeDialogTags
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsChipFlowRow
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import com.mysmsapp.privatesms.core.designsystem.component.decorativeSemantics
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupConversationSummary
import com.mysmsapp.privatesms.feature.backup.worker.BackupDateRangePreset
import com.mysmsapp.privatesms.feature.backup.worker.BackupPreEstimate
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

object BackupScopeTestTags {
    const val ESTIMATE_SECTION = "backup_pre_estimate_section"
    const val ESTIMATE_LOADING = "backup_pre_estimate_loading"
    const val ESTIMATE_COUNTS_TEXT = "backup_pre_estimate_counts"
    const val ESTIMATE_TOTAL_SIZE_TEXT = "backup_pre_estimate_total_size"
    const val ESTIMATE_LOW_STORAGE_WARNING = "backup_pre_estimate_low_storage_warning"
    const val ESTIMATE_UNAVAILABLE_TEXT = "backup_pre_estimate_unavailable"
    const val ESTIMATE_SCOPE_NOTE = "backup_pre_estimate_scope_note"
    const val SCOPE_FILTER_NOTE = "backup_scope_filter_note"
    const val DATE_RANGE_CHIP_PREFIX = "backup_date_range_"
    const val CLUTTER_EXCLUSION_GROUP = "backup_scope_clutter_exclusion_group"
    const val EXCLUDE_OTP_CHIP = "backup_scope_exclude_otp_chip"
    const val EXCLUDE_PROMOTIONS_CHIP = "backup_scope_exclude_promotions_chip"
    const val EXCLUDE_SPAM_CHIP = "backup_scope_exclude_spam_chip"
    const val CONVERSATIONS_ROW = "backup_scope_conversations_row"
    const val CONVERSATIONS_CHOOSE_BTN = "backup_scope_conversations_choose_btn"
    const val CONVERSATION_PICKER_SHEET = "backup_conversation_picker_sheet"
    const val CONVERSATION_SEARCH_INPUT = "backup_conversation_search_input"
    const val CONVERSATION_ALL_BTN = "backup_conversation_all_btn"
    const val CONVERSATION_APPLY_BTN = "backup_conversation_apply_btn"
    const val CONVERSATION_ERROR_BOX = "backup_conversation_error_box"
    const val CONVERSATION_RETRY_BTN = "backup_conversation_retry_btn"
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
            val calculatingLabel = stringResource(R.string.backup_estimate_calculating)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.backup_estimate_section_title),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
                if (isCalculating && estimate != null) {
                    AccessibleProgressIndicator(
                        contentDescription = calculatingLabel,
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
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .semantics(mergeDescendants = true) {
                                    liveRegion = LiveRegionMode.Polite
                                }.testTag(BackupScopeTestTags.ESTIMATE_LOADING),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AccessibleProgressIndicator(
                            contentDescription = calculatingLabel,
                            variant = AccessibleProgressIndicatorVariant.Circular,
                            strokeWidth = 2.dp,
                            modifier =
                                Modifier
                                    .size(14.dp)
                                    .decorativeSemantics(),
                        )
                        Text(
                            text = calculatingLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                estimate != null -> {
                    val attachmentBytesLabel = formatBackupEstimateBytes(estimate.estimatedAttachmentBytes, locale)
                    val totalSizeLabel = formatBackupEstimateBytes(estimate.estimatedTotalArchiveBytes, locale)
                    val availableBytes = estimate.availableStorageBytes
                    val availableLabel = availableBytes?.let { formatBackupEstimateBytes(it, locale) }
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .semantics(mergeDescendants = true) {
                                    liveRegion = LiveRegionMode.Polite
                                },
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text =
                                stringResource(
                                    R.string.backup_estimate_counts_summary,
                                    estimate.smsCount,
                                    estimate.mmsCount,
                                    estimate.mmsAttachmentCount,
                                    attachmentBytesLabel,
                                ),
                            modifier = Modifier.testTag(BackupScopeTestTags.ESTIMATE_COUNTS_TEXT),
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
                        if (estimate.isScopeFiltered) {
                            Text(
                                text = stringResource(R.string.backup_estimate_scoped_datasets_note),
                                modifier = Modifier.testTag(BackupScopeTestTags.ESTIMATE_SCOPE_NOTE),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (availableLabel != null) {
                            Text(
                                text = stringResource(R.string.backup_estimate_available_space, availableLabel),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (availableLabel != null && estimate.isLowStorageWarning) {
                        LowStorageWarningBanner(
                            estimatedSizeLabel = totalSizeLabel,
                            availableSizeLabel = availableLabel,
                        )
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
    AccessibleStatusBanner(
        title = stringResource(R.string.backup_estimate_low_storage_title),
        message =
            stringResource(
                R.string.backup_estimate_low_storage_body,
                estimatedSizeLabel,
                availableSizeLabel,
            ),
        severity = AccessibleStatusBannerSeverity.Warning,
        modifier =
            Modifier
                .padding(top = 4.dp)
                .testTag(BackupScopeTestTags.ESTIMATE_LOW_STORAGE_WARNING),
    )
}

@Composable
internal fun BackupScopeFilterSection(
    selection: BackupContentSelection,
    onSelectDateRangePreset: (BackupDateRangePreset) -> Unit,
    onOpenConversationPicker: () -> Unit,
    modifier: Modifier = Modifier,
    onUpdateSelection: (BackupContentSelection) -> Unit = {},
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
            val startText = selection.customDateRangeStartEpochMs?.let(::formatIsoDateLocal) ?: openBound
            val endText = selection.customDateRangeEndEpochMs?.let(::formatIsoDateLocal) ?: openBound
            Text(
                text = stringResource(R.string.backup_scope_custom_date_summary, startText, endText),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHigh)

        BackupClutterExclusionSection(
            selection = selection,
            onUpdateSelection = onUpdateSelection,
        )

        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHigh)

        BackupConversationFilterSummaryRow(
            selectedThreadIds = selection.includedThreadIds,
            buttonTestTag = BackupScopeTestTags.CONVERSATIONS_CHOOSE_BTN,
            rowTestTag = BackupScopeTestTags.CONVERSATIONS_ROW,
            onOpenConversationPicker = onOpenConversationPicker,
        )
        Text(
            text = stringResource(R.string.backup_scope_filter_applies_note),
            modifier = Modifier.testTag(BackupScopeTestTags.SCOPE_FILTER_NOTE),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun BackupClutterExclusionSection(
    selection: BackupContentSelection,
    onUpdateSelection: (BackupContentSelection) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(R.string.backup_scope_exclude_clutter_title),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = stringResource(R.string.backup_scope_exclude_clutter_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        PrivateSmsChipFlowRow(
            horizontalSpacing = 8.dp,
            verticalSpacing = 4.dp,
            selectableGroup = false,
            modifier = Modifier.testTag(BackupScopeTestTags.CLUTTER_EXCLUSION_GROUP),
        ) {
            PrivateSmsFilterChip(
                selected = selection.excludeOtp,
                onClick = { onUpdateSelection(selection.copy(excludeOtp = !selection.excludeOtp)) },
                label = { Text(text = stringResource(R.string.backup_scope_exclude_otp)) },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(BackupScopeTestTags.EXCLUDE_OTP_CHIP),
            )
            PrivateSmsFilterChip(
                selected = selection.excludePromotions,
                onClick = { onUpdateSelection(selection.copy(excludePromotions = !selection.excludePromotions)) },
                label = { Text(text = stringResource(R.string.backup_scope_exclude_promotions)) },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(BackupScopeTestTags.EXCLUDE_PROMOTIONS_CHIP),
            )
            PrivateSmsFilterChip(
                selected = selection.excludeSpam,
                onClick = { onUpdateSelection(selection.copy(excludeSpam = !selection.excludeSpam)) },
                label = { Text(text = stringResource(R.string.backup_scope_exclude_spam)) },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(BackupScopeTestTags.EXCLUDE_SPAM_CHIP),
            )
        }
    }
}

@Composable
internal fun BackupConversationFilterSummaryRow(
    selectedThreadIds: Set<Long>,
    buttonTestTag: String,
    rowTestTag: String,
    onOpenConversationPicker: () -> Unit,
) {
    val selectedCount = selectedThreadIds.size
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
        buttonTestTag = buttonTestTag,
        onClick = onOpenConversationPicker,
        modifier = Modifier.testTag(rowTestTag),
    )
}

private val BackupScopeConversationPickerTags =
    ConversationSelectionPickerTags(
        sheetTag = BackupScopeTestTags.CONVERSATION_PICKER_SHEET,
        searchInputTag = BackupScopeTestTags.CONVERSATION_SEARCH_INPUT,
        itemTagPrefix = "backup_conversation_item_",
        allButtonTag = BackupScopeTestTags.CONVERSATION_ALL_BTN,
        applyButtonTag = BackupScopeTestTags.CONVERSATION_APPLY_BTN,
        errorBoxTag = BackupScopeTestTags.CONVERSATION_ERROR_BOX,
        retryButtonTag = BackupScopeTestTags.CONVERSATION_RETRY_BTN,
    )

@Composable
internal fun BackupConversationPickerSheet(
    conversations: List<BackupConversationSummary>,
    selectedThreadIds: Set<Long>,
    searchQuery: String,
    isLoading: Boolean,
    onUpdateSearchQuery: (String) -> Unit,
    onApplySelection: (Set<Long>) -> Unit,
    onDismiss: () -> Unit,
    errorMessage: String? = null,
    onRetry: (() -> Unit)? = null,
    @StringRes subtitleRes: Int = R.string.backup_scope_conversation_picker_subtitle,
    tags: ConversationSelectionPickerTags = BackupScopeConversationPickerTags,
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
        tags = tags,
        copy =
            ConversationSelectionPickerCopy(
                title = stringResource(R.string.backup_scope_conversation_picker_title),
                subtitle = stringResource(subtitleRes),
                searchLabel = stringResource(R.string.backup_scope_conversation_search_label),
                emptyText = stringResource(R.string.backup_scope_conversation_empty),
                allButtonLabel = stringResource(R.string.backup_scope_conversation_all_btn),
                applyButtonLabel = stringResource(R.string.backup_scope_conversation_apply_btn),
                loadingText = stringResource(R.string.backup_scope_conversation_loading),
                retryButtonLabel = stringResource(R.string.backup_status_retry),
            ),
        isLoading = isLoading,
        errorMessage = errorMessage,
        onRetry = onRetry,
    )
}

@Composable
internal fun BackupCustomDateRangeDialog(
    initialStartEpochMs: Long?,
    initialEndEpochMs: Long?,
    onDismiss: () -> Unit,
    onApply: (startEpochMs: Long?, endEpochMs: Long?) -> Unit,
    onSelectAllTime: (() -> Unit)? = null,
) {
    CustomDateRangeDialog(
        initialStartEpochMs = initialStartEpochMs,
        initialEndEpochMs = initialEndEpochMs,
        onDismiss = onDismiss,
        onApply = onApply,
        onSelectAll = onSelectAllTime,
        tags =
            CustomDateRangeDialogTags(
                dialogTag = BackupScopeTestTags.CUSTOM_DATE_DIALOG,
                pickerTag = BackupScopeTestTags.CUSTOM_DATE_RANGE_PICKER,
                startChipTag = BackupScopeTestTags.CUSTOM_DATE_START_CHIP,
                endChipTag = BackupScopeTestTags.CUSTOM_DATE_END_CHIP,
                errorTextTag = BackupScopeTestTags.CUSTOM_DATE_ERROR_TEXT,
                helperTextTag = BackupScopeTestTags.CUSTOM_DATE_HELPER_TEXT,
                allButtonTag = BackupScopeTestTags.CUSTOM_DATE_ALL_TIME_BTN,
                cancelButtonTag = BackupScopeTestTags.CUSTOM_DATE_CANCEL_BTN,
                applyButtonTag = BackupScopeTestTags.CUSTOM_DATE_APPLY_BTN,
            ),
        copy =
            CustomDateRangeDialogCopy(
                title = stringResource(R.string.backup_scope_custom_date_dialog_title),
                openBoundLabel = stringResource(R.string.backup_scope_custom_date_open_bound),
                startChipFormatRes = R.string.backup_scope_custom_date_start_chip,
                endChipFormatRes = R.string.backup_scope_custom_date_end_chip,
                clearStartContentDescription = stringResource(R.string.backup_scope_custom_date_clear_start),
                clearEndContentDescription = stringResource(R.string.backup_scope_custom_date_clear_end),
                invertedErrorText = stringResource(R.string.backup_scope_custom_date_inverted_error),
                emptyHintText = stringResource(R.string.backup_scope_custom_date_empty_hint),
                validHintText = stringResource(R.string.backup_scope_custom_date_hint),
                allButtonLabel = stringResource(R.string.backup_scope_date_all_time),
                cancelButtonLabel = stringResource(R.string.backup_cancel),
                applyButtonLabel = stringResource(R.string.backup_scope_custom_date_apply),
            ),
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

private fun formatIsoDateLocal(epochMs: Long): String =
    Instant
        .ofEpochMilli(epochMs)
        .atZone(ZoneId.systemDefault())
        .toLocalDate()
        .toString()
