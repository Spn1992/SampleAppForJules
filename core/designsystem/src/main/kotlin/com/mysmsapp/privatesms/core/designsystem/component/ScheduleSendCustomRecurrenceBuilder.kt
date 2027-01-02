package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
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
import com.mysmsapp.privatesms.core.model.ParsedRecurrenceRule
import com.mysmsapp.privatesms.core.model.RecurrenceFrequency
import com.mysmsapp.privatesms.core.model.RecurrenceRuleParser
import com.mysmsapp.privatesms.core.model.RecurrenceWeekday
import java.time.Instant
import java.time.ZoneId

/**
 * Resolves the default [RecurrenceWeekday] from [referenceEpochMillis] in [zoneId].
 */
fun defaultRecurrenceWeekdayForEpochMillis(
    referenceEpochMillis: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
): RecurrenceWeekday {
    val dayOfWeek = Instant.ofEpochMilli(referenceEpochMillis).atZone(zoneId).dayOfWeek
    return RecurrenceWeekday.fromDayOfWeek(dayOfWeek)
}

/**
 * Inline custom recurrence builder supporting bounded multi-unit intervals (1..365 days,
 * 1..52 weeks, 1..120 months, 1..10 years) and canonical weekly `BYDAY` weekday toggle chips.
 *
 * All interactive controls maintain >= 48dp minimum touch target dimensions and TalkBack semantics.
 */
@Composable
fun ScheduleSendCustomRecurrenceBuilder(
    selectedRecurrenceRule: String?,
    onSelectRecurrenceRule: (String) -> Unit,
    referenceEpochMillis: Long,
    modifier: Modifier = Modifier,
    testTags: ScheduleSendSheetTestTags = ScheduleSendSheetTestTags.Default,
) {
    val zoneId = remember { ZoneId.systemDefault() }
    val defaultWeekday =
        remember(referenceEpochMillis, zoneId) {
            defaultRecurrenceWeekdayForEpochMillis(referenceEpochMillis, zoneId)
        }
    val parsed =
        remember(selectedRecurrenceRule) {
            RecurrenceRuleParser.parse(selectedRecurrenceRule)
                ?: ParsedRecurrenceRule(frequency = RecurrenceFrequency.WEEKLY, interval = 2)
        }
    val frequency = parsed.frequency
    val interval = parsed.interval.coerceIn(1, frequency.maxInterval)
    val selectedDays = parsed.byDays.toSet()

    val colors = MaterialTheme.colorScheme
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val selectedSuffix = stringResource(R.string.schedule_send_preset_selected_suffix)

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, extendedColors.controlBorder),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CustomIntervalStepperRow(
                interval = interval,
                maxInterval = frequency.maxInterval,
                testTags = testTags,
                onIntervalChange = { nextInterval ->
                    val clamped = nextInterval.coerceIn(1, frequency.maxInterval)
                    val updated =
                        ParsedRecurrenceRule(
                            frequency = frequency,
                            interval = clamped,
                            byDays = if (frequency == RecurrenceFrequency.WEEKLY) parsed.byDays else emptyList(),
                        )
                    onSelectRecurrenceRule(updated.canonicalRule)
                },
            )

            CustomFrequencyUnitRow(
                selectedFrequency = frequency,
                selectedSuffix = selectedSuffix,
                testTags = testTags,
                onSelectFrequency = { nextFrequency ->
                    val clampedInterval = interval.coerceIn(1, nextFrequency.maxInterval)
                    val nextByDays =
                        if (nextFrequency == RecurrenceFrequency.WEEKLY) {
                            parsed.byDays.ifEmpty { listOf(defaultWeekday) }
                        } else {
                            emptyList()
                        }
                    val updated =
                        ParsedRecurrenceRule(
                            frequency = nextFrequency,
                            interval = clampedInterval,
                            byDays = nextByDays,
                        )
                    onSelectRecurrenceRule(updated.canonicalRule)
                },
            )

            if (frequency == RecurrenceFrequency.WEEKLY) {
                CustomWeekdayChipsSection(
                    selectedDays = selectedDays,
                    defaultWeekday = defaultWeekday,
                    testTags = testTags,
                    onToggleWeekday = { toggled ->
                        val mutable = selectedDays.toMutableSet()
                        if (toggled in mutable) {
                            mutable.remove(toggled)
                        } else {
                            mutable.add(toggled)
                        }
                        val effectiveDays =
                            mutable
                                .ifEmpty { setOf(defaultWeekday) }
                                .sortedBy { it.ordinal }
                        val updated =
                            ParsedRecurrenceRule(
                                frequency = RecurrenceFrequency.WEEKLY,
                                interval = interval,
                                byDays = effectiveDays,
                            )
                        onSelectRecurrenceRule(updated.canonicalRule)
                    },
                )
            }
        }
    }
}

@Composable
private fun CustomIntervalStepperRow(
    interval: Int,
    maxInterval: Int,
    testTags: ScheduleSendSheetTestTags,
    onIntervalChange: (Int) -> Unit,
) {
    val decreaseLabel = stringResource(R.string.schedule_send_repeat_interval_decrease_label)
    val decreaseCd = stringResource(R.string.schedule_send_repeat_interval_decrease_cd)
    val increaseLabel = stringResource(R.string.schedule_send_repeat_interval_increase_label)
    val increaseCd = stringResource(R.string.schedule_send_repeat_interval_increase_cd)

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.schedule_send_repeat_every_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        PrivateSmsOutlinedButton(
            onClick = { onIntervalChange((interval - 1).coerceAtLeast(1)) },
            enabled = interval > 1,
            shape = CircleShape,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            modifier =
                Modifier
                    .widthIn(min = 48.dp)
                    .heightIn(min = 48.dp)
                    .testTag(testTags.repeatCustomIntervalMinus)
                    .semantics { contentDescription = decreaseCd },
        ) {
            Text(text = decreaseLabel)
        }
        Text(
            text = interval.toString(),
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.testTag(testTags.repeatCustomIntervalValue),
        )
        PrivateSmsOutlinedButton(
            onClick = { onIntervalChange((interval + 1).coerceAtMost(maxInterval)) },
            enabled = interval < maxInterval,
            shape = CircleShape,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            modifier =
                Modifier
                    .widthIn(min = 48.dp)
                    .heightIn(min = 48.dp)
                    .testTag(testTags.repeatCustomIntervalPlus)
                    .semantics { contentDescription = increaseCd },
        ) {
            Text(text = increaseLabel)
        }
    }
}

@Composable
private fun CustomFrequencyUnitRow(
    selectedFrequency: RecurrenceFrequency,
    selectedSuffix: String,
    testTags: ScheduleSendSheetTestTags,
    onSelectFrequency: (RecurrenceFrequency) -> Unit,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RecurrenceFrequency.entries.forEach { unit ->
            val isSelected = unit == selectedFrequency
            val label = stringResource(unitLabelRes(unit))
            val baseCd = stringResource(R.string.schedule_send_repeat_unit_cd_format, label)
            ScheduleSendRadioOptionChip(
                label = label,
                isSelected = isSelected,
                contentDescription = if (isSelected) "$baseCd$selectedSuffix" else baseCd,
                testTag = testTags.repeatCustomUnitTag(unit),
                onClick = { onSelectFrequency(unit) },
            )
        }
    }
}

@Composable
private fun CustomWeekdayChipsSection(
    selectedDays: Set<RecurrenceWeekday>,
    defaultWeekday: RecurrenceWeekday,
    testTags: ScheduleSendSheetTestTags,
    onToggleWeekday: (RecurrenceWeekday) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val effectiveSelected = selectedDays.ifEmpty { setOf(defaultWeekday) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(R.string.schedule_send_repeat_on_days_label),
            style = MaterialTheme.typography.labelMedium,
            color = colors.onSurfaceVariant,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            RecurrenceWeekday.entries.forEach { weekday ->
                val isChecked = weekday in effectiveSelected
                val initial = stringResource(weekdayInitialRes(weekday))
                val fullName = stringResource(weekdayFullNameRes(weekday))
                Surface(
                    shape = CircleShape,
                    color = if (isChecked) colors.primaryContainer else colors.surfaceContainerLowest,
                    border =
                        BorderStroke(
                            width = 1.dp,
                            color = if (isChecked) colors.primary else extendedColors.controlBorder,
                        ),
                    modifier =
                        Modifier
                            .widthIn(min = 48.dp)
                            .heightIn(min = 48.dp)
                            .testTag(testTags.repeatCustomWeekdayTag(weekday))
                            .toggleable(
                                value = isChecked,
                                role = Role.Checkbox,
                                onValueChange = { onToggleWeekday(weekday) },
                            ).semantics(mergeDescendants = true) {
                                contentDescription = fullName
                            },
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                    ) {
                        Text(
                            text = initial,
                            style =
                                MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = if (isChecked) FontWeight.SemiBold else FontWeight.Medium,
                                ),
                            color = if (isChecked) colors.onPrimaryContainer else colors.onSurface,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Accessible >= 48dp toggle row for per-message "Ask before sending" confirmation.
 */
@Composable
fun ScheduleSendAskBeforeSendingRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    rowTestTag: String = ScheduleSendSheetTestTags.Default.askBeforeSendingRow,
    switchTestTag: String = ScheduleSendSheetTestTags.Default.askBeforeSendingSwitch,
) {
    val colors = MaterialTheme.colorScheme
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val title = stringResource(R.string.schedule_send_ask_before_sending_title)
    val subtitle = stringResource(R.string.schedule_send_ask_before_sending_subtitle)
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, extendedColors.controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag(rowTestTag)
                .toggleable(
                    value = checked,
                    role = Role.Switch,
                    onValueChange = onCheckedChange,
                ).semantics(mergeDescendants = true) {
                    contentDescription = "$title, $subtitle"
                },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = colors.onSurface,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
            Switch(
                checked = checked,
                onCheckedChange = null,
                modifier = Modifier.testTag(switchTestTag),
            )
        }
    }
}

private fun unitLabelRes(frequency: RecurrenceFrequency): Int =
    when (frequency) {
        RecurrenceFrequency.DAILY -> R.string.schedule_send_repeat_unit_days
        RecurrenceFrequency.WEEKLY -> R.string.schedule_send_repeat_unit_weeks
        RecurrenceFrequency.MONTHLY -> R.string.schedule_send_repeat_unit_months
        RecurrenceFrequency.YEARLY -> R.string.schedule_send_repeat_unit_years
    }

private fun weekdayInitialRes(weekday: RecurrenceWeekday): Int =
    when (weekday) {
        RecurrenceWeekday.MO -> R.string.schedule_send_weekday_initial_mon
        RecurrenceWeekday.TU -> R.string.schedule_send_weekday_initial_tue
        RecurrenceWeekday.WE -> R.string.schedule_send_weekday_initial_wed
        RecurrenceWeekday.TH -> R.string.schedule_send_weekday_initial_thu
        RecurrenceWeekday.FR -> R.string.schedule_send_weekday_initial_fri
        RecurrenceWeekday.SA -> R.string.schedule_send_weekday_initial_sat
        RecurrenceWeekday.SU -> R.string.schedule_send_weekday_initial_sun
    }

private fun weekdayFullNameRes(weekday: RecurrenceWeekday): Int =
    when (weekday) {
        RecurrenceWeekday.MO -> R.string.schedule_send_weekday_full_mon
        RecurrenceWeekday.TU -> R.string.schedule_send_weekday_full_tue
        RecurrenceWeekday.WE -> R.string.schedule_send_weekday_full_wed
        RecurrenceWeekday.TH -> R.string.schedule_send_weekday_full_thu
        RecurrenceWeekday.FR -> R.string.schedule_send_weekday_full_fri
        RecurrenceWeekday.SA -> R.string.schedule_send_weekday_full_sat
        RecurrenceWeekday.SU -> R.string.schedule_send_weekday_full_sun
    }

@Composable
fun ScheduleSendRecurrenceSelector(
    selectedOption: ScheduleSendRecurrenceOption,
    onSelectOption: (ScheduleSendRecurrenceOption) -> Unit,
    modifier: Modifier = Modifier,
    testTags: ScheduleSendSheetTestTags = ScheduleSendSheetTestTags.Default,
) {
    ScheduleSendRecurrenceSelector(
        selectedRecurrenceRule = selectedOption.rfc5545Rule,
        onSelectRecurrenceRule = { rule ->
            onSelectOption(ScheduleSendRecurrenceOption.fromRule(rule))
        },
        modifier = modifier,
        testTags = testTags,
    )
}
