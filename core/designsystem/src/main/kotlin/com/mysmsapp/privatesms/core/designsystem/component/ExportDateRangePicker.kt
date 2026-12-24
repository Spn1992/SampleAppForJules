package com.mysmsapp.privatesms.core.designsystem.component

import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.ExportDateRangeFilter
import com.mysmsapp.privatesms.core.common.ExportDateRangePreset
import com.mysmsapp.privatesms.core.designsystem.R
import java.time.ZoneId
import java.util.Locale

object ExportDateRangePickerTestTags {
    const val SECTION = "export_date_range_section"
    const val CHIP_PREFIX = "export_date_range_chip_"
    const val CUSTOM_SUMMARY = "export_date_range_custom_summary"
    const val CUSTOM_EDIT_BTN = "export_date_range_custom_edit_btn"
    const val CUSTOM_DIALOG = "export_date_range_custom_dialog"
    const val CUSTOM_PICKER = "export_date_range_custom_picker"
    const val CUSTOM_START_CHIP = "export_date_range_custom_start_chip"
    const val CUSTOM_END_CHIP = "export_date_range_custom_end_chip"
    const val CUSTOM_ERROR_TEXT = "export_date_range_custom_error_text"
    const val CUSTOM_HELPER_TEXT = "export_date_range_custom_helper_text"
    const val CUSTOM_ALL_BTN = "export_date_range_custom_all_btn"
    const val CUSTOM_CANCEL_BTN = "export_date_range_custom_cancel_btn"
    const val CUSTOM_APPLY_BTN = "export_date_range_custom_apply_btn"
}

/**
 * Reusable Material 3 date-range selector supporting preset chips (All messages, Last 30 days,
 * Last 90 days, Last year, Custom) and an interactive Material 3 [DateRangePicker] dialog for
 * custom inclusive `[startEpochMs, endEpochMs]` windows.
 */
@Composable
fun ExportDateRangeSelector(
    selectedFilter: ExportDateRangeFilter,
    onFilterChange: (ExportDateRangeFilter) -> Unit,
    modifier: Modifier = Modifier,
    title: String = stringResource(R.string.export_date_range_title),
    showHeadingSemantics: Boolean = false,
    nowEpochMsProvider: () -> Long = { System.currentTimeMillis() },
    chipTestTagPrefix: String = ExportDateRangePickerTestTags.CHIP_PREFIX,
) {
    val locale = LocalLocale.current.platformLocale
    var showCustomDialog by remember { mutableStateOf(false) }

    Column(
        modifier = modifier.fillMaxWidth().testTag(ExportDateRangePickerTestTags.SECTION),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier =
                if (showHeadingSemantics) {
                    Modifier.semantics { heading() }
                } else {
                    Modifier
                },
        )
        PrivateSmsSingleSelectChipGroup(
            layout = SingleSelectChipLayout.FlowWrap,
            horizontalSpacing = 8.dp,
            verticalSpacing = 4.dp,
        ) {
            ExportDateRangePreset.entries.forEach { preset ->
                RadioChip(
                    selected = selectedFilter.preset == preset,
                    onClick = {
                        if (preset == ExportDateRangePreset.CUSTOM) {
                            showCustomDialog = true
                        } else {
                            onFilterChange(
                                ExportDateRangeFilter.fromPreset(
                                    preset = preset,
                                    nowEpochMs = nowEpochMsProvider(),
                                ),
                            )
                        }
                    },
                    label = { Text(text = exportDateRangePresetLabel(preset)) },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(chipTestTagPrefix + preset.name.lowercase(Locale.ROOT)),
                )
            }
        }
        if (selectedFilter.preset == ExportDateRangePreset.CUSTOM) {
            val openBound = stringResource(R.string.export_date_range_custom_open_bound)
            val (startMs, endMs) = selectedFilter.normalizedBounds
            val startText = startMs?.let { ExportDateRangeFilter.formatDate(it, locale) } ?: openBound
            val endText = endMs?.let { ExportDateRangeFilter.formatDate(it, locale) } ?: openBound
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.export_date_range_custom_summary, startText, endText),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier =
                        Modifier
                            .weight(1f)
                            .testTag(ExportDateRangePickerTestTags.CUSTOM_SUMMARY),
                )
                TextButton(
                    onClick = { showCustomDialog = true },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(ExportDateRangePickerTestTags.CUSTOM_EDIT_BTN),
                ) {
                    Text(text = stringResource(R.string.export_date_range_custom_edit))
                }
            }
        }
    }

    if (showCustomDialog) {
        ExportCustomDateRangeDialog(
            initialStartEpochMs = selectedFilter.startEpochMs,
            initialEndEpochMs = selectedFilter.endEpochMs,
            onDismiss = { showCustomDialog = false },
            onSelectAllMessages = {
                showCustomDialog = false
                onFilterChange(ExportDateRangeFilter.allMessages())
            },
            onApply = { startMs, endMs ->
                showCustomDialog = false
                onFilterChange(ExportDateRangeFilter.custom(startMs, endMs))
            },
        )
    }
}

@Immutable
data class CustomDateRangeDialogTags(
    val dialogTag: String,
    val pickerTag: String,
    val startChipTag: String,
    val endChipTag: String,
    val errorTextTag: String,
    val helperTextTag: String,
    val allButtonTag: String,
    val cancelButtonTag: String,
    val applyButtonTag: String,
)

@Immutable
data class CustomDateRangeDialogCopy(
    val title: String,
    val openBoundLabel: String,
    @StringRes val startChipFormatRes: Int,
    @StringRes val endChipFormatRes: Int,
    val clearStartContentDescription: String,
    val clearEndContentDescription: String,
    val invertedErrorText: String,
    val emptyHintText: String,
    val validHintText: String,
    val allButtonLabel: String,
    val cancelButtonLabel: String,
    val applyButtonLabel: String,
)

/**
 * Reusable Material 3 [DatePickerDialog] wrapping [DateRangePicker] with clearable start/end bound
 * chips, inverted-range validation, and 48.dp minimum touch targets.
 */
@Composable
fun ExportCustomDateRangeDialog(
    initialStartEpochMs: Long?,
    initialEndEpochMs: Long?,
    onDismiss: () -> Unit,
    onApply: (startEpochMs: Long?, endEpochMs: Long?) -> Unit,
    onSelectAllMessages: (() -> Unit)? = null,
) {
    CustomDateRangeDialog(
        initialStartEpochMs = initialStartEpochMs,
        initialEndEpochMs = initialEndEpochMs,
        onDismiss = onDismiss,
        onApply = onApply,
        onSelectAll = onSelectAllMessages,
        tags =
            CustomDateRangeDialogTags(
                dialogTag = ExportDateRangePickerTestTags.CUSTOM_DIALOG,
                pickerTag = ExportDateRangePickerTestTags.CUSTOM_PICKER,
                startChipTag = ExportDateRangePickerTestTags.CUSTOM_START_CHIP,
                endChipTag = ExportDateRangePickerTestTags.CUSTOM_END_CHIP,
                errorTextTag = ExportDateRangePickerTestTags.CUSTOM_ERROR_TEXT,
                helperTextTag = ExportDateRangePickerTestTags.CUSTOM_HELPER_TEXT,
                allButtonTag = ExportDateRangePickerTestTags.CUSTOM_ALL_BTN,
                cancelButtonTag = ExportDateRangePickerTestTags.CUSTOM_CANCEL_BTN,
                applyButtonTag = ExportDateRangePickerTestTags.CUSTOM_APPLY_BTN,
            ),
        copy =
            CustomDateRangeDialogCopy(
                title = stringResource(R.string.export_date_range_dialog_title),
                openBoundLabel = stringResource(R.string.export_date_range_custom_open_bound),
                startChipFormatRes = R.string.export_date_range_start_chip,
                endChipFormatRes = R.string.export_date_range_end_chip,
                clearStartContentDescription = stringResource(R.string.export_date_range_clear_start),
                clearEndContentDescription = stringResource(R.string.export_date_range_clear_end),
                invertedErrorText = stringResource(R.string.export_date_range_inverted_error),
                emptyHintText = stringResource(R.string.export_date_range_empty_hint),
                validHintText = stringResource(R.string.export_date_range_valid_hint),
                allButtonLabel = stringResource(R.string.export_date_range_all),
                cancelButtonLabel = stringResource(R.string.export_date_range_cancel),
                applyButtonLabel = stringResource(R.string.export_date_range_apply),
            ),
    )
}

/**
 * Shared Material 3 [DatePickerDialog] wrapping [DateRangePicker] with configurable copy and test
 * tags, clearable tonal bound chips, detached-end-date sync, inverted-range validation, and
 * adaptive action-row reflow.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomDateRangeDialog(
    initialStartEpochMs: Long?,
    initialEndEpochMs: Long?,
    onDismiss: () -> Unit,
    onApply: (startEpochMs: Long?, endEpochMs: Long?) -> Unit,
    copy: CustomDateRangeDialogCopy,
    tags: CustomDateRangeDialogTags,
    onSelectAll: (() -> Unit)? = null,
) {
    val locale = LocalLocale.current.platformLocale
    val zoneId = ZoneId.systemDefault()
    val initialState =
        remember(initialStartEpochMs, initialEndEpochMs, zoneId) {
            CustomDateRangeHelper.resolveInitialState(initialStartEpochMs, initialEndEpochMs, zoneId)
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
        remember(effectiveStartDayUtcMs, effectiveEndDayUtcMs, zoneId) {
            CustomDateRangeHelper.validate(effectiveStartDayUtcMs, effectiveEndDayUtcMs, zoneId)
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
        modifier = Modifier.testTag(tags.dialogTag),
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        colors = pickerColors,
        confirmButton = {
            AdaptiveActionRow(
                modifier = Modifier.padding(horizontal = 8.dp),
                leadingContent = {
                    TextButton(
                        onClick = { onSelectAll?.invoke() ?: onApply(null, null) },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(tags.allButtonTag),
                    ) {
                        Text(copy.allButtonLabel)
                    }
                },
                trailingContent = {
                    TextButton(
                        onClick = onDismiss,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(tags.cancelButtonTag),
                    ) {
                        Text(copy.cancelButtonLabel)
                    }
                    PrivateSmsPrimaryButton(
                        onClick = {
                            if (validation is CustomDateRangeValidation.Valid) {
                                onApply(validation.startEpochMs, validation.endEpochMs)
                            }
                        },
                        enabled = validation is CustomDateRangeValidation.Valid,
                        shape = CircleShape,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(tags.applyButtonTag),
                    ) {
                        Text(copy.applyButtonLabel)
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
                    .testTag(tags.pickerTag),
            colors = pickerColors,
            showModeToggle = true,
            title = {
                Text(
                    text = copy.title,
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
                    copy = copy,
                    tags = tags,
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

@VisibleForTesting
@Composable
internal fun CustomDateRangeDialogHeadline(
    startDayUtcMs: Long?,
    endDayUtcMs: Long?,
    validation: CustomDateRangeValidation,
    locale: Locale,
    copy: CustomDateRangeDialogCopy,
    tags: CustomDateRangeDialogTags,
    onClearStart: () -> Unit,
    onClearEnd: () -> Unit,
) {
    val startLabel =
        stringResource(
            copy.startChipFormatRes,
            startDayUtcMs?.let { ExportDateRangeFilter.formatUtcDate(it, locale) } ?: copy.openBoundLabel,
        )
    val endLabel =
        stringResource(
            copy.endChipFormatRes,
            endDayUtcMs?.let { ExportDateRangeFilter.formatUtcDate(it, locale) } ?: copy.openBoundLabel,
        )

    Column(
        modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AdaptiveEqualButtonRow(
            horizontalSpacing = 8.dp,
            verticalSpacing = 8.dp,
            minWidthForInline = 300.dp,
            maxFontScaleForInline = AdaptiveLayoutDefaults.REFLOW_FONT_SCALE,
            reverseOrderWhenStacked = false,
            firstButton = { chipModifier, _ ->
                CustomDateBoundChip(
                    label = startLabel,
                    clearContentDescription = copy.clearStartContentDescription,
                    isClearable = startDayUtcMs != null,
                    onClear = onClearStart,
                    modifier = chipModifier.testTag(tags.startChipTag),
                )
            },
            secondButton = { chipModifier, _ ->
                CustomDateBoundChip(
                    label = endLabel,
                    clearContentDescription = copy.clearEndContentDescription,
                    isClearable = endDayUtcMs != null,
                    onClear = onClearEnd,
                    modifier = chipModifier.testTag(tags.endChipTag),
                )
            },
        )
        when (validation) {
            CustomDateRangeValidation.Inverted -> {
                Text(
                    text = copy.invertedErrorText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier =
                        Modifier
                            .semantics { liveRegion = LiveRegionMode.Assertive }
                            .testTag(tags.errorTextTag),
                )
            }
            CustomDateRangeValidation.Empty -> {
                Text(
                    text = copy.emptyHintText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag(tags.helperTextTag),
                )
            }
            is CustomDateRangeValidation.Valid -> {
                Text(
                    text = copy.validHintText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag(tags.helperTextTag),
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
        role = if (isClearable) Role.Button else null,
        modifier =
            modifier
                .semantics {
                    if (isClearable) {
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
                maxLines = 2,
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

@Composable
private fun exportDateRangePresetLabel(preset: ExportDateRangePreset): String =
    when (preset) {
        ExportDateRangePreset.ALL_MESSAGES -> stringResource(R.string.export_date_range_all)
        ExportDateRangePreset.LAST_30_DAYS -> stringResource(R.string.export_date_range_30_days)
        ExportDateRangePreset.LAST_90_DAYS -> stringResource(R.string.export_date_range_90_days)
        ExportDateRangePreset.LAST_YEAR -> stringResource(R.string.export_date_range_year)
        ExportDateRangePreset.CUSTOM -> stringResource(R.string.export_date_range_custom)
    }

sealed interface CustomDateRangeValidation {
    data object Empty : CustomDateRangeValidation

    data object Inverted : CustomDateRangeValidation

    data class Valid(
        val startEpochMs: Long?,
        val endEpochMs: Long?,
    ) : CustomDateRangeValidation
}

data class CustomDateRangeInitialState(
    val pickerStartDayUtcMs: Long?,
    val pickerEndDayUtcMs: Long?,
    val detachedEndDayUtcMs: Long?,
    val displayedMonthUtcMs: Long?,
)

object CustomDateRangeHelper {
    fun resolveInitialState(
        initialStartEpochMs: Long?,
        initialEndEpochMs: Long?,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): CustomDateRangeInitialState {
        val startDay = initialStartEpochMs?.let { DateTimePickerMath.toUtcDatePickerInitialMillis(it, zoneId) }
        val endDay = initialEndEpochMs?.let { DateTimePickerMath.toUtcDatePickerInitialMillis(it, zoneId) }
        val isInverted = startDay != null && endDay != null && startDay > endDay
        val detachEnd = startDay == null || isInverted
        return CustomDateRangeInitialState(
            pickerStartDayUtcMs = startDay,
            pickerEndDayUtcMs = if (detachEnd) null else endDay,
            detachedEndDayUtcMs = if (detachEnd) endDay else null,
            displayedMonthUtcMs = startDay ?: endDay,
        )
    }

    fun validate(
        startDayUtcMs: Long?,
        endDayUtcMs: Long?,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): CustomDateRangeValidation {
        val normalizedStart = startDayUtcMs?.let(ExportDateRangeFilter::normalizeToUtcStartOfDay)
        val normalizedEnd = endDayUtcMs?.let(ExportDateRangeFilter::normalizeToUtcStartOfDay)
        return when {
            normalizedStart == null && normalizedEnd == null -> CustomDateRangeValidation.Empty
            normalizedStart != null && normalizedEnd != null && normalizedStart > normalizedEnd ->
                CustomDateRangeValidation.Inverted
            else ->
                CustomDateRangeValidation.Valid(
                    startEpochMs =
                        normalizedStart?.let {
                            ExportDateRangeFilter.pickerDayToLocalStartOfDay(it, zoneId)
                        },
                    endEpochMs =
                        normalizedEnd?.let {
                            ExportDateRangeFilter.pickerDayToLocalEndOfDay(it, zoneId)
                        },
                )
        }
    }
}
