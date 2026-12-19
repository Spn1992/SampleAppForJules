package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.R
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors

@Suppress("LongParameterList")
data class DateTimeDeltaAdjusterTestTags(
    val pickDateButton: String = "date_time_pick_date_button",
    val pickTimeButton: String = "date_time_pick_time_button",
    val minusDayButton: String = "date_time_adjust_minus_1d",
    val plusDayButton: String = "date_time_adjust_plus_1d",
    val minusHourButton: String = "date_time_adjust_minus_1h",
    val plusHourButton: String = "date_time_adjust_plus_1h",
    val minus15MinButton: String = "date_time_adjust_minus_15m",
    val plus15MinButton: String = "date_time_adjust_plus_15m",
    val minus1MinButton: String = "date_time_adjust_minus_1m",
    val plus1MinButton: String = "date_time_adjust_plus_1m",
) {
    companion object {
        val Default = DateTimeDeltaAdjusterTestTags()
    }
}

@Suppress("LongParameterList")
data class DateTimeDeltaAdjusterLabels(
    val pickDate: String,
    val pickTime: String,
    val minusDay: String,
    val plusDay: String,
    val minusHour: String,
    val plusHour: String,
    val minus15Min: String,
    val plus15Min: String,
    val minus1Min: String,
    val plus1Min: String,
)

@Composable
fun defaultDateTimeDeltaAdjusterLabels(): DateTimeDeltaAdjusterLabels =
    DateTimeDeltaAdjusterLabels(
        pickDate = stringResource(R.string.date_time_pick_date_label),
        pickTime = stringResource(R.string.date_time_pick_time_label),
        minusDay = stringResource(R.string.date_time_adjust_minus_1d),
        plusDay = stringResource(R.string.date_time_adjust_plus_1d),
        minusHour = stringResource(R.string.date_time_adjust_minus_1h),
        plusHour = stringResource(R.string.date_time_adjust_plus_1h),
        minus15Min = stringResource(R.string.date_time_adjust_minus_15m),
        plus15Min = stringResource(R.string.date_time_adjust_plus_15m),
        minus1Min = stringResource(R.string.date_time_adjust_minus_1m),
        plus1Min = stringResource(R.string.date_time_adjust_plus_1m),
    )

/**
 * Shared Pick Date, Pick Time, and eight-button delta adjuster controls
 * (`-1d`, `+1d`, `-1h`, `+1h`, `-15m`, `+15m`, `-1m`, `+1m`) with unified
 * [CircleShape], `controlBorder`, `labelMedium` typography, and >= 48dp heights.
 */
@Composable
fun DateTimeDeltaAdjusterControls(
    onOpenDatePicker: () -> Unit,
    onOpenTimePicker: () -> Unit,
    onAdjustDelta: (deltaDays: Long, deltaMinutes: Long) -> Unit,
    modifier: Modifier = Modifier,
    labels: DateTimeDeltaAdjusterLabels = defaultDateTimeDeltaAdjusterLabels(),
    testTags: DateTimeDeltaAdjusterTestTags = DateTimeDeltaAdjusterTestTags.Default,
) {
    val buttonBorder = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder)
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            OutlinedButton(
                onClick = onOpenDatePicker,
                shape = CircleShape,
                border = buttonBorder,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(testTags.pickDateButton),
            ) {
                Text(text = labels.pickDate, style = MaterialTheme.typography.labelMedium)
            }
            OutlinedButton(
                onClick = onOpenTimePicker,
                shape = CircleShape,
                border = buttonBorder,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(testTags.pickTimeButton),
            ) {
                Text(text = labels.pickTime, style = MaterialTheme.typography.labelMedium)
            }
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DeltaAdjustButton(
                label = labels.minusDay,
                testTag = testTags.minusDayButton,
                border = buttonBorder,
                onClick = { onAdjustDelta(-1L, 0L) },
            )
            DeltaAdjustButton(
                label = labels.plusDay,
                testTag = testTags.plusDayButton,
                border = buttonBorder,
                onClick = { onAdjustDelta(1L, 0L) },
            )
            DeltaAdjustButton(
                label = labels.minusHour,
                testTag = testTags.minusHourButton,
                border = buttonBorder,
                onClick = { onAdjustDelta(0L, -60L) },
            )
            DeltaAdjustButton(
                label = labels.plusHour,
                testTag = testTags.plusHourButton,
                border = buttonBorder,
                onClick = { onAdjustDelta(0L, 60L) },
            )
            DeltaAdjustButton(
                label = labels.minus15Min,
                testTag = testTags.minus15MinButton,
                border = buttonBorder,
                onClick = { onAdjustDelta(0L, -15L) },
            )
            DeltaAdjustButton(
                label = labels.plus15Min,
                testTag = testTags.plus15MinButton,
                border = buttonBorder,
                onClick = { onAdjustDelta(0L, 15L) },
            )
            DeltaAdjustButton(
                label = labels.minus1Min,
                testTag = testTags.minus1MinButton,
                border = buttonBorder,
                onClick = { onAdjustDelta(0L, -1L) },
            )
            DeltaAdjustButton(
                label = labels.plus1Min,
                testTag = testTags.plus1MinButton,
                border = buttonBorder,
                onClick = { onAdjustDelta(0L, 1L) },
            )
        }
    }
}

@Composable
private fun DeltaAdjustButton(
    label: String,
    testTag: String,
    border: BorderStroke,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        shape = CircleShape,
        border = border,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
        modifier =
            Modifier
                .heightIn(min = 48.dp)
                .testTag(testTag),
    ) {
        Text(text = label, style = MaterialTheme.typography.labelMedium)
    }
}
