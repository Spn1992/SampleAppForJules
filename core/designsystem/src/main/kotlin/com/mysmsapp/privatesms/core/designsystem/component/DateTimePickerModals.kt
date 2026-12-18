package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.R

/**
 * Shared accessible Material 3 date picker modal wrapping [DatePickerDialog] and [DatePicker]
 * with UTC epoch-day conversion, 48dp minimum action heights, configurable labels, and
 * optional dialog/confirm/dismiss test tags.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MySmsDatePickerModal(
    initialEpochDay: Long,
    onDismiss: () -> Unit,
    onConfirmEpochDay: (Long) -> Unit,
    modifier: Modifier = Modifier,
    confirmLabel: String = stringResource(R.string.date_time_picker_ok),
    dismissLabel: String = stringResource(R.string.date_time_picker_cancel),
    dialogTestTag: String? = null,
    confirmTestTag: String? = null,
    dismissTestTag: String? = null,
) {
    val initialUtcMillis =
        remember(initialEpochDay) {
            DateTimePickerMath.epochDayToUtcDatePickerMillis(initialEpochDay)
        }
    val datePickerState = rememberDatePickerState(initialSelectedDateMillis = initialUtcMillis)
    val dialogModifier = if (dialogTestTag != null) modifier.testTag(dialogTestTag) else modifier

    DatePickerDialog(
        onDismissRequest = onDismiss,
        modifier = dialogModifier,
        shape = MaterialTheme.shapes.extraLarge,
        confirmButton = {
            TextButton(
                onClick = {
                    val selectedMillis = datePickerState.selectedDateMillis
                    if (selectedMillis != null) {
                        onConfirmEpochDay(DateTimePickerMath.utcDatePickerMillisToEpochDay(selectedMillis))
                    } else {
                        onDismiss()
                    }
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .let { base -> if (confirmTestTag != null) base.testTag(confirmTestTag) else base },
            ) {
                Text(text = confirmLabel)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .let { base -> if (dismissTestTag != null) base.testTag(dismissTestTag) else base },
            ) {
                Text(text = dismissLabel)
            }
        },
    ) {
        DatePicker(state = datePickerState)
    }
}

/**
 * Shared accessible Material 3 time picker modal wrapping [TimePicker] inside [MySmsModalDialog]
 * with vertical scrolling, heading semantics on the title, focus capture, Escape/Back dismissal,
 * 48dp minimum confirm/dismiss action heights, configurable labels, and optional test tags.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MySmsTimePickerModal(
    initialHour: Int,
    initialMinute: Int,
    onDismiss: () -> Unit,
    onConfirmTime: (hour: Int, minute: Int) -> Unit,
    modifier: Modifier = Modifier,
    title: String = stringResource(R.string.date_time_picker_select_time),
    confirmLabel: String = stringResource(R.string.date_time_picker_ok),
    dismissLabel: String = stringResource(R.string.date_time_picker_cancel),
    modalTestTag: String? = null,
    confirmTestTag: String? = null,
    dismissTestTag: String? = null,
) {
    val timePickerState =
        rememberTimePickerState(
            initialHour = initialHour.coerceIn(0, 23),
            initialMinute = initialMinute.coerceIn(0, 59),
        )

    MySmsModalDialog(
        onDismissRequest = onDismiss,
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        testTag = modalTestTag,
    ) {
        Column(
            modifier =
                Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            TimePicker(state = timePickerState)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(
                    onClick = onDismiss,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .let { base -> if (dismissTestTag != null) base.testTag(dismissTestTag) else base },
                ) {
                    Text(text = dismissLabel)
                }
                TextButton(
                    onClick = { onConfirmTime(timePickerState.hour, timePickerState.minute) },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .let { base -> if (confirmTestTag != null) base.testTag(confirmTestTag) else base },
                ) {
                    Text(text = confirmLabel)
                }
            }
        }
    }
}
