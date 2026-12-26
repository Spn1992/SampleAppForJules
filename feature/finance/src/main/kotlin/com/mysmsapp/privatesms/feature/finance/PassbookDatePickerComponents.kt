package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

internal fun toUtcDatePickerInitialMillis(
    epochMillis: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
): Long =
    Instant
        .ofEpochMilli(epochMillis)
        .atZone(zoneId)
        .toLocalDate()
        .atStartOfDay(ZoneOffset.UTC)
        .toInstant()
        .toEpochMilli()

internal fun fromUtcDatePickerStartOfDayMillis(
    utcMillis: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
): Long =
    Instant
        .ofEpochMilli(utcMillis)
        .atZone(ZoneOffset.UTC)
        .toLocalDate()
        .atStartOfDay(zoneId)
        .toInstant()
        .toEpochMilli()

internal fun fromUtcDatePickerEndOfDayMillis(
    utcMillis: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
): Long =
    localDateToEndOfDayMillis(
        date = Instant.ofEpochMilli(utcMillis).atZone(ZoneOffset.UTC).toLocalDate(),
        zoneId = zoneId,
    )

internal fun localDateToEndOfDayMillis(
    date: LocalDate,
    zoneId: ZoneId = ZoneId.systemDefault(),
): Long =
    date
        .plusDays(1)
        .atStartOfDay(zoneId)
        .toInstant()
        .toEpochMilli() - 1L

@Suppress("LongParameterList", "LongMethod")
@Composable
internal fun PassbookDateSelectorField(
    label: String,
    selectedEpochMillis: Long?,
    unsetPlaceholder: String,
    buttonContentDescription: String,
    onOpenDatePicker: () -> Unit,
    pickerButtonTestTag: String,
    valueTextTestTag: String,
    modifier: Modifier = Modifier,
    zoneId: ZoneId = ZoneId.systemDefault(),
    actionLabel: String = stringResource(R.string.passbook_cash_pick_date_button),
    clearLabel: String = stringResource(R.string.passbook_savings_goal_date_clear),
    clearContentDescription: String? = null,
    clearButtonTestTag: String? = null,
    onClearDate: (() -> Unit)? = null,
) {
    val locale = LocalLocale.current.platformLocale
    val displayText =
        remember(selectedEpochMillis, unsetPlaceholder, locale, zoneId) {
            selectedEpochMillis?.let { millis ->
                PassbookDateFormatters.formatCashDate(millis, locale = locale, zoneId = zoneId)
            } ?: unsetPlaceholder
        }
    val buttonBorder = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder)
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        SectionHeader(
            title = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(
            onClick = onOpenDatePicker,
            border = buttonBorder,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .semantics { contentDescription = buttonContentDescription }
                    .testTag(pickerButtonTestTag),
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(end = 8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.CalendarToday,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = displayText,
                        style = MaterialTheme.typography.bodyMedium,
                        color =
                            if (selectedEpochMillis != null) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        modifier = Modifier.testTag(valueTextTestTag),
                    )
                }
                Text(
                    text = actionLabel,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
        if (selectedEpochMillis != null && onClearDate != null) {
            TextButton(
                onClick = onClearDate,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .let { base ->
                            if (clearContentDescription != null) {
                                base.semantics { contentDescription = clearContentDescription }
                            } else {
                                base
                            }
                        }.let { base ->
                            if (clearButtonTestTag != null) {
                                base.testTag(clearButtonTestTag)
                            } else {
                                base
                            }
                        },
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(text = clearLabel)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PassbookDatePickerModal(
    initialEpochMillis: Long?,
    confirmButtonTestTag: String,
    cancelButtonTestTag: String,
    mapSelectedUtcMillis: (Long) -> Long,
    onDismiss: () -> Unit,
    onConfirmEpochMillis: (Long) -> Unit,
    zoneId: ZoneId = ZoneId.systemDefault(),
) {
    val initialUtcMillis =
        remember(initialEpochMillis, zoneId) {
            initialEpochMillis?.let { toUtcDatePickerInitialMillis(it, zoneId) }
        }
    val datePickerState = rememberDatePickerState(initialSelectedDateMillis = initialUtcMillis)
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = {
                    val selectedUtc = datePickerState.selectedDateMillis
                    if (selectedUtc != null) {
                        onConfirmEpochMillis(mapSelectedUtcMillis(selectedUtc))
                    } else {
                        onDismiss()
                    }
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(confirmButtonTestTag),
            ) {
                Text(stringResource(R.string.passbook_cash_date_picker_ok))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(cancelButtonTestTag),
            ) {
                Text(stringResource(R.string.passbook_cancel))
            }
        },
    ) {
        DatePicker(state = datePickerState)
    }
}
