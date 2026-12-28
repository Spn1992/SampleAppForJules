package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveStepperRow
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import java.time.DayOfWeek
import com.mysmsapp.privatesms.core.designsystem.R as DesignSystemR

internal const val SETTINGS_SCHEDULE_MINUTE_STEP = 15

internal enum class SettingsScheduleTimeTarget {
    START,
    END,
}

internal val SETTINGS_WEEKDAY_LABEL_ENTRIES: List<Pair<DayOfWeek, Int>> =
    listOf(
        DayOfWeek.MONDAY to R.string.settings_quiet_hours_day_mon,
        DayOfWeek.TUESDAY to R.string.settings_quiet_hours_day_tue,
        DayOfWeek.WEDNESDAY to R.string.settings_quiet_hours_day_wed,
        DayOfWeek.THURSDAY to R.string.settings_quiet_hours_day_thu,
        DayOfWeek.FRIDAY to R.string.settings_quiet_hours_day_fri,
        DayOfWeek.SATURDAY to R.string.settings_quiet_hours_day_sat,
        DayOfWeek.SUNDAY to R.string.settings_quiet_hours_day_sun,
    )

@Composable
internal fun SettingsScheduleTimeBoundaryButtons(
    editingTarget: SettingsScheduleTimeTarget?,
    startFormatted: String,
    endFormatted: String,
    startButtonTestTag: String,
    endButtonTestTag: String,
    onToggleTarget: (SettingsScheduleTimeTarget) -> Unit,
    modifier: Modifier = Modifier,
) {
    val expandedStateLabel = stringResource(DesignSystemR.string.unlock_state_expanded)
    val collapsedStateLabel = stringResource(DesignSystemR.string.unlock_state_collapsed)
    val startStateDescription =
        if (editingTarget == SettingsScheduleTimeTarget.START) expandedStateLabel else collapsedStateLabel
    val endStateDescription =
        if (editingTarget == SettingsScheduleTimeTarget.END) expandedStateLabel else collapsedStateLabel
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PrivateSmsOutlinedButton(
            onClick = { onToggleTarget(SettingsScheduleTimeTarget.START) },
            modifier =
                Modifier
                    .semantics { stateDescription = startStateDescription }
                    .testTag(startButtonTestTag),
        ) {
            Text(text = stringResource(R.string.settings_quiet_hours_start_label, startFormatted))
        }
        PrivateSmsOutlinedButton(
            onClick = { onToggleTarget(SettingsScheduleTimeTarget.END) },
            modifier =
                Modifier
                    .semantics { stateDescription = endStateDescription }
                    .testTag(endButtonTestTag),
        ) {
            Text(text = stringResource(R.string.settings_quiet_hours_end_label, endFormatted))
        }
    }
}

@Composable
internal fun SettingsScheduleInlineTimeEditor(
    target: SettingsScheduleTimeTarget,
    minuteOfDay: Int,
    editorTestTag: String,
    hourTagPrefix: String,
    minuteTagPrefix: String,
    doneButtonTestTag: String,
    onUpdateMinuteOfDay: (Int) -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hour = (minuteOfDay / 60).coerceIn(0, 23)
    val minute = (minuteOfDay % 60).coerceIn(0, 59)
    val headingRes =
        if (target == SettingsScheduleTimeTarget.START) {
            R.string.settings_quiet_hours_editor_start_title
        } else {
            R.string.settings_quiet_hours_editor_end_title
        }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(editorTestTag),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(headingRes),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            SettingsScheduleStepperRow(
                label = stringResource(R.string.settings_quiet_hours_hour_label),
                value = hour.toString().padStart(2, '0'),
                tagPrefix = hourTagPrefix,
                onDecrement = { onUpdateMinuteOfDay(((hour + 23) % 24) * 60 + minute) },
                onIncrement = { onUpdateMinuteOfDay(((hour + 1) % 24) * 60 + minute) },
            )
            SettingsScheduleStepperRow(
                label = stringResource(R.string.settings_quiet_hours_minute_label),
                value = minute.toString().padStart(2, '0'),
                tagPrefix = minuteTagPrefix,
                onDecrement = { onUpdateMinuteOfDay(hour * 60 + ((minute + 60 - SETTINGS_SCHEDULE_MINUTE_STEP) % 60)) },
                onIncrement = { onUpdateMinuteOfDay(hour * 60 + ((minute + SETTINGS_SCHEDULE_MINUTE_STEP) % 60)) },
            )
            Button(
                onClick = onDone,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(doneButtonTestTag),
            ) {
                Text(text = stringResource(R.string.settings_quiet_hours_editor_done))
            }
        }
    }
}

@Composable
private fun SettingsScheduleStepperRow(
    label: String,
    value: String,
    tagPrefix: String,
    onDecrement: () -> Unit,
    onIncrement: () -> Unit,
) {
    val decCd = stringResource(R.string.settings_quiet_hours_decrease_format, label)
    val incCd = stringResource(R.string.settings_quiet_hours_increase_format, label)
    AdaptiveStepperRow(
        label = label,
        value = value,
        onDecrement = onDecrement,
        onIncrement = onIncrement,
        decrementContentDescription = decCd,
        incrementContentDescription = incCd,
        testTagPrefix = tagPrefix,
    )
}

@Composable
internal fun SettingsScheduleWeekdaySelector(
    activeDays: Set<DayOfWeek>,
    dayTestTag: (DayOfWeek) -> String,
    onToggleDay: (DayOfWeek) -> Unit,
    modifier: Modifier = Modifier,
    minOneDayHintTestTag: String? = null,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_quiet_hours_days_heading),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { heading() },
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SETTINGS_WEEKDAY_LABEL_ENTRIES.forEach { (day, labelRes) ->
                val isSelected = day in activeDays
                PrivateSmsFilterChip(
                    selected = isSelected,
                    onClick = { onToggleDay(day) },
                    label = { Text(text = stringResource(labelRes)) },
                    enabled = !(isSelected && activeDays.size == 1),
                    modifier = Modifier.testTag(dayTestTag(day)),
                )
            }
        }
        if (activeDays.size == 1) {
            Text(
                text = stringResource(R.string.settings_schedule_min_one_day_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier =
                    Modifier
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .then(
                            if (minOneDayHintTestTag != null) {
                                Modifier.testTag(minOneDayHintTestTag)
                            } else {
                                Modifier
                            },
                        ),
            )
        }
    }
}
