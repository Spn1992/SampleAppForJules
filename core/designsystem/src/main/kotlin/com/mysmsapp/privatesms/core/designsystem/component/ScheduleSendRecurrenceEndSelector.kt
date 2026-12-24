package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.R
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import java.time.Instant
import java.time.ZoneId

enum class ScheduleSendRecurrenceEndMode(
    val labelRes: Int,
) {
    NEVER(R.string.schedule_send_ends_never),
    ON_DATE(R.string.schedule_send_ends_on_date),
    AFTER_COUNT(R.string.schedule_send_ends_after_count),
    ;

    companion object {
        fun fromValues(
            endEpochMillis: Long?,
            maxOccurrences: Int?,
        ): ScheduleSendRecurrenceEndMode =
            when {
                maxOccurrences != null && maxOccurrences > 0 -> AFTER_COUNT
                endEpochMillis != null && endEpochMillis > 0L -> ON_DATE
                else -> NEVER
            }
    }
}

private const val DEFAULT_END_DATE_OFFSET_DAYS = 30L
private const val DEFAULT_MAX_OCCURRENCES = 5
private const val MIN_MAX_OCCURRENCES = 1
private const val MAX_OCCURRENCES_CAP = 999

@Composable
@Suppress("LongParameterList")
fun ScheduleSendRecurrenceEndSelector(
    recurrenceEndEpochMillis: Long?,
    recurrenceMaxOccurrences: Int?,
    onSelectRecurrenceEndEpochMillis: (Long?) -> Unit,
    onSelectRecurrenceMaxOccurrences: (Int?) -> Unit,
    modifier: Modifier = Modifier,
    referenceEpochMillis: Long = System.currentTimeMillis(),
    pickerConfirmLabel: String = stringResource(R.string.date_time_picker_ok),
    pickerDismissLabel: String = stringResource(R.string.date_time_picker_cancel),
    testTags: ScheduleSendSheetTestTags = ScheduleSendSheetTestTags.Default,
) {
    val zoneId = remember { ZoneId.systemDefault() }
    val selectedMode =
        ScheduleSendRecurrenceEndMode.fromValues(
            endEpochMillis = recurrenceEndEpochMillis,
            maxOccurrences = recurrenceMaxOccurrences,
        )
    val selectedSuffix = stringResource(R.string.schedule_send_preset_selected_suffix)
    var showEndDatePicker by remember { mutableStateOf(false) }

    val defaultEndEpochMillis =
        remember(referenceEpochMillis, zoneId) {
            val epochDay =
                Instant
                    .ofEpochMilli(referenceEpochMillis)
                    .atZone(zoneId)
                    .toLocalDate()
                    .plusDays(DEFAULT_END_DATE_OFFSET_DAYS)
                    .toEpochDay()
            ScheduleSendTimeCalculator.endOfLocalDayEpochMillis(epochDay, zoneId)
        }

    if (showEndDatePicker) {
        val currentEndMillis = recurrenceEndEpochMillis ?: defaultEndEpochMillis
        val initialEpochDay =
            remember(currentEndMillis, zoneId) {
                Instant
                    .ofEpochMilli(currentEndMillis)
                    .atZone(zoneId)
                    .toLocalDate()
                    .toEpochDay()
            }
        MySmsDatePickerModal(
            initialEpochDay = initialEpochDay,
            onDismiss = { showEndDatePicker = false },
            onConfirmEpochDay = { pickedEpochDay ->
                onSelectRecurrenceMaxOccurrences(null)
                onSelectRecurrenceEndEpochMillis(
                    ScheduleSendTimeCalculator.endOfLocalDayEpochMillis(pickedEpochDay, zoneId),
                )
                showEndDatePicker = false
            },
            confirmLabel = pickerConfirmLabel,
            dismissLabel = pickerDismissLabel,
            dialogTestTag = testTags.repeatEndDatePickerDialog,
            confirmTestTag = testTags.repeatEndDatePickerConfirmButton,
        )
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.schedule_send_ends_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .selectableGroup()
                    .testTag(testTags.repeatEndGroup),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ScheduleSendRecurrenceEndMode.entries.forEach { mode ->
                RecurrenceEndModeChip(
                    mode = mode,
                    isSelected = mode == selectedMode,
                    selectedSuffix = selectedSuffix,
                    testTag = testTags.repeatEndTagFor(mode),
                    onClick = {
                        when (mode) {
                            ScheduleSendRecurrenceEndMode.NEVER -> {
                                onSelectRecurrenceEndEpochMillis(null)
                                onSelectRecurrenceMaxOccurrences(null)
                            }
                            ScheduleSendRecurrenceEndMode.ON_DATE -> {
                                onSelectRecurrenceMaxOccurrences(null)
                                onSelectRecurrenceEndEpochMillis(recurrenceEndEpochMillis ?: defaultEndEpochMillis)
                            }
                            ScheduleSendRecurrenceEndMode.AFTER_COUNT -> {
                                onSelectRecurrenceEndEpochMillis(null)
                                onSelectRecurrenceMaxOccurrences(
                                    (recurrenceMaxOccurrences ?: DEFAULT_MAX_OCCURRENCES)
                                        .coerceIn(MIN_MAX_OCCURRENCES, MAX_OCCURRENCES_CAP),
                                )
                            }
                        }
                    },
                )
            }
        }

        when (selectedMode) {
            ScheduleSendRecurrenceEndMode.NEVER -> Unit
            ScheduleSendRecurrenceEndMode.ON_DATE -> {
                val activeEndMillis = recurrenceEndEpochMillis ?: defaultEndEpochMillis
                RecurrenceEndDateButton(
                    endEpochMillis = activeEndMillis,
                    testTag = testTags.repeatEndPickDateButton,
                    onClick = { showEndDatePicker = true },
                )
            }
            ScheduleSendRecurrenceEndMode.AFTER_COUNT -> {
                val currentCount =
                    (recurrenceMaxOccurrences ?: DEFAULT_MAX_OCCURRENCES)
                        .coerceIn(MIN_MAX_OCCURRENCES, MAX_OCCURRENCES_CAP)
                RecurrenceEndCountStepper(
                    count = currentCount,
                    testTags = testTags,
                    onCountChange = { updated ->
                        onSelectRecurrenceEndEpochMillis(null)
                        onSelectRecurrenceMaxOccurrences(updated.coerceIn(MIN_MAX_OCCURRENCES, MAX_OCCURRENCES_CAP))
                    },
                )
            }
        }
    }
}

@Composable
private fun RecurrenceEndModeChip(
    mode: ScheduleSendRecurrenceEndMode,
    isSelected: Boolean,
    selectedSuffix: String,
    testTag: String,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val label = stringResource(mode.labelRes)
    val baseCd = stringResource(R.string.schedule_send_ends_option_cd_format, label)
    val fullCd = if (isSelected) "$baseCd$selectedSuffix" else baseCd
    Surface(
        shape = CircleShape,
        color = if (isSelected) colors.primaryContainer else colors.surfaceContainerLow,
        border =
            BorderStroke(
                width = 1.dp,
                color = if (isSelected) colors.primary else extendedColors.controlBorder,
            ),
        modifier =
            Modifier
                .heightIn(min = 48.dp)
                .testTag(testTag)
                .selectable(
                    selected = isSelected,
                    onClick = onClick,
                    role = Role.RadioButton,
                ).semantics(mergeDescendants = true) {
                    contentDescription = fullCd
                },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isSelected) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = colors.onPrimaryContainer,
                    modifier = Modifier.size(16.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = if (isSelected) colors.onPrimaryContainer else colors.onSurface,
            )
        }
    }
}

@Composable
private fun RecurrenceEndDateButton(
    endEpochMillis: Long,
    testTag: String,
    onClick: () -> Unit,
) {
    val formattedDate = ScheduleSendTimeCalculator.formatDateOnly(endEpochMillis)
    val label = stringResource(R.string.schedule_send_ends_date_button_format, formattedDate)
    val cd = stringResource(R.string.schedule_send_ends_pick_date_cd)
    OutlinedButton(
        onClick = onClick,
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag(testTag)
                .accessibleLabelWithContext(
                    visibleLabel = label,
                    supplementalContext = cd,
                ),
        shape = MaterialTheme.shapes.medium,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Icon(
            imageVector = Icons.Outlined.CalendarToday,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}

@Composable
private fun RecurrenceEndCountStepper(
    count: Int,
    testTags: ScheduleSendSheetTestTags,
    onCountChange: (Int) -> Unit,
) {
    val decreaseCd = stringResource(R.string.schedule_send_ends_count_decrease_cd)
    val increaseCd = stringResource(R.string.schedule_send_ends_count_increase_cd)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedButton(
            onClick = { onCountChange(count - 1) },
            enabled = count > MIN_MAX_OCCURRENCES,
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag(testTags.repeatEndCountMinusButton)
                    .semantics { contentDescription = decreaseCd },
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Text(
                text = stringResource(R.string.schedule_send_ends_count_decrease_label),
                style = MaterialTheme.typography.labelLarge,
            )
        }
        AccessibleInlineStatusText(
            text = stringResource(R.string.schedule_send_ends_count_summary_format, count),
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onSurface,
            modifier =
                Modifier
                    .weight(1f)
                    .testTag(testTags.repeatEndCountValue),
        )
        OutlinedButton(
            onClick = { onCountChange(count + 1) },
            enabled = count < MAX_OCCURRENCES_CAP,
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag(testTags.repeatEndCountPlusButton)
                    .semantics { contentDescription = increaseCd },
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Text(
                text = stringResource(R.string.schedule_send_ends_count_increase_label),
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}
