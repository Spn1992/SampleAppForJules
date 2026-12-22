package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveStepperRow
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.notifications.QuietHoursConfig
import com.mysmsapp.privatesms.core.notifications.QuietHoursDeliveryMode
import java.time.DayOfWeek
import com.mysmsapp.privatesms.core.designsystem.R as DesignSystemR

private const val QUIET_HOURS_MINUTE_STEP = 15

private enum class QuietHoursTimeTarget {
    START,
    END,
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
@Suppress("LongMethod")
internal fun SettingsQuietHoursSection(
    config: QuietHoursConfig,
    onUpdateConfig: (QuietHoursConfig) -> Unit,
    modifier: Modifier = Modifier,
) {
    var editingTarget by remember { mutableStateOf<QuietHoursTimeTarget?>(null) }
    val startFormatted = formatMinuteOfDay(config.startMinutesOfDay)
    val endFormatted = formatMinuteOfDay(config.endMinutesOfDay)
    val modeLabel =
        stringResource(
            if (config.deliveryMode == QuietHoursDeliveryMode.SUPPRESS) {
                R.string.settings_quiet_hours_mode_suppress_title
            } else {
                R.string.settings_quiet_hours_mode_silent_title
            },
        )
    val summaryText =
        if (config.enabled) {
            stringResource(R.string.settings_quiet_hours_summary_active_format, startFormatted, endFormatted, modeLabel)
        } else {
            stringResource(R.string.settings_quiet_hours_summary_off)
        }

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsTestTags.SETTINGS_QUIET_HOURS_SECTION),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = stringResource(R.string.settings_quiet_hours_title),
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.settings_quiet_hours_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SettingsToggleRow(
            title = stringResource(R.string.settings_quiet_hours_enable_title),
            subtitle = stringResource(R.string.settings_quiet_hours_enable_subtitle),
            checked = config.enabled,
            onCheckedChange = { enabled ->
                if (!enabled) editingTarget = null
                onUpdateConfig(config.copy(enabled = enabled))
            },
            modifier = Modifier.testTag(SettingsTestTags.SETTINGS_QUIET_HOURS_SWITCH),
        )

        Text(
            text = summaryText,
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
            color = if (config.enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier =
                Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag(SettingsTestTags.SETTINGS_QUIET_HOURS_SUMMARY),
        )

        if (config.enabled) {
            QuietHoursTimeBoundaryButtons(
                editingTarget = editingTarget,
                startFormatted = startFormatted,
                endFormatted = endFormatted,
                onToggleTarget = { target ->
                    editingTarget = if (editingTarget == target) null else target
                },
            )

            editingTarget?.let { target ->
                val currentMinuteOfDay =
                    if (target == QuietHoursTimeTarget.START) config.startMinutesOfDay else config.endMinutesOfDay
                QuietHoursInlineTimeEditor(
                    target = target,
                    minuteOfDay = currentMinuteOfDay,
                    onUpdateMinuteOfDay = { updated ->
                        onUpdateConfig(
                            if (target == QuietHoursTimeTarget.START) {
                                config.copy(startMinutesOfDay = updated)
                            } else {
                                config.copy(endMinutesOfDay = updated)
                            },
                        )
                    },
                    onDone = { editingTarget = null },
                )
            }

            QuietHoursWeekdaySelector(
                activeDays = config.activeDays,
                onToggleDay = { day ->
                    val updatedDays =
                        if (day in config.activeDays) {
                            config.activeDays - day
                        } else {
                            config.activeDays + day
                        }
                    if (updatedDays.isNotEmpty()) {
                        onUpdateConfig(config.copy(activeDays = updatedDays))
                    }
                },
            )

            QuietHoursDeliveryModeSelector(
                selectedMode = config.deliveryMode,
                onSelectMode = { mode -> onUpdateConfig(config.copy(deliveryMode = mode)) },
            )

            QuietHoursExceptionsSection(
                allowOtpExceptions = config.allowOtpExceptions,
                allowVipExceptions = config.allowVipExceptions,
                onToggleOtpExceptions = { allow -> onUpdateConfig(config.copy(allowOtpExceptions = allow)) },
                onToggleVipExceptions = { allow -> onUpdateConfig(config.copy(allowVipExceptions = allow)) },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuietHoursTimeBoundaryButtons(
    editingTarget: QuietHoursTimeTarget?,
    startFormatted: String,
    endFormatted: String,
    onToggleTarget: (QuietHoursTimeTarget) -> Unit,
) {
    val expandedStateLabel = stringResource(DesignSystemR.string.unlock_state_expanded)
    val collapsedStateLabel = stringResource(DesignSystemR.string.unlock_state_collapsed)
    val startStateDescription =
        if (editingTarget == QuietHoursTimeTarget.START) expandedStateLabel else collapsedStateLabel
    val endStateDescription =
        if (editingTarget == QuietHoursTimeTarget.END) expandedStateLabel else collapsedStateLabel
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PrivateSmsOutlinedButton(
            onClick = { onToggleTarget(QuietHoursTimeTarget.START) },
            modifier =
                Modifier
                    .semantics { stateDescription = startStateDescription }
                    .testTag(SettingsTestTags.SETTINGS_QUIET_HOURS_START_BUTTON),
        ) {
            Text(text = stringResource(R.string.settings_quiet_hours_start_label, startFormatted))
        }
        PrivateSmsOutlinedButton(
            onClick = { onToggleTarget(QuietHoursTimeTarget.END) },
            modifier =
                Modifier
                    .semantics { stateDescription = endStateDescription }
                    .testTag(SettingsTestTags.SETTINGS_QUIET_HOURS_END_BUTTON),
        ) {
            Text(text = stringResource(R.string.settings_quiet_hours_end_label, endFormatted))
        }
    }
}

@Composable
private fun QuietHoursInlineTimeEditor(
    target: QuietHoursTimeTarget,
    minuteOfDay: Int,
    onUpdateMinuteOfDay: (Int) -> Unit,
    onDone: () -> Unit,
) {
    val hour = (minuteOfDay / 60).coerceIn(0, 23)
    val minute = (minuteOfDay % 60).coerceIn(0, 59)
    val headingRes =
        if (target == QuietHoursTimeTarget.START) {
            R.string.settings_quiet_hours_editor_start_title
        } else {
            R.string.settings_quiet_hours_editor_end_title
        }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(SettingsTestTags.SETTINGS_QUIET_HOURS_TIME_EDITOR),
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
            QuietHoursStepperRow(
                label = stringResource(R.string.settings_quiet_hours_hour_label),
                value = hour.toString().padStart(2, '0'),
                tagPrefix = "settings_quiet_hours_hour",
                onDecrement = { onUpdateMinuteOfDay(((hour + 23) % 24) * 60 + minute) },
                onIncrement = { onUpdateMinuteOfDay(((hour + 1) % 24) * 60 + minute) },
            )
            QuietHoursStepperRow(
                label = stringResource(R.string.settings_quiet_hours_minute_label),
                value = minute.toString().padStart(2, '0'),
                tagPrefix = "settings_quiet_hours_minute",
                onDecrement = { onUpdateMinuteOfDay(hour * 60 + ((minute + 60 - QUIET_HOURS_MINUTE_STEP) % 60)) },
                onIncrement = { onUpdateMinuteOfDay(hour * 60 + ((minute + QUIET_HOURS_MINUTE_STEP) % 60)) },
            )
            Button(
                onClick = onDone,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(SettingsTestTags.SETTINGS_QUIET_HOURS_TIME_EDITOR_DONE),
            ) {
                Text(text = stringResource(R.string.settings_quiet_hours_editor_done))
            }
        }
    }
}

@Composable
private fun QuietHoursStepperRow(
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuietHoursWeekdaySelector(
    activeDays: Set<DayOfWeek>,
    onToggleDay: (DayOfWeek) -> Unit,
) {
    val dayEntries =
        listOf(
            DayOfWeek.MONDAY to R.string.settings_quiet_hours_day_mon,
            DayOfWeek.TUESDAY to R.string.settings_quiet_hours_day_tue,
            DayOfWeek.WEDNESDAY to R.string.settings_quiet_hours_day_wed,
            DayOfWeek.THURSDAY to R.string.settings_quiet_hours_day_thu,
            DayOfWeek.FRIDAY to R.string.settings_quiet_hours_day_fri,
            DayOfWeek.SATURDAY to R.string.settings_quiet_hours_day_sat,
            DayOfWeek.SUNDAY to R.string.settings_quiet_hours_day_sun,
        )
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
            dayEntries.forEach { (day, labelRes) ->
                val isSelected = day in activeDays
                PrivateSmsFilterChip(
                    selected = isSelected,
                    onClick = { onToggleDay(day) },
                    label = { Text(text = stringResource(labelRes)) },
                    enabled = !(isSelected && activeDays.size == 1),
                    modifier = Modifier.testTag("settings_quiet_hours_day_${day.value}"),
                )
            }
        }
    }
}

@Composable
private fun QuietHoursDeliveryModeSelector(
    selectedMode: QuietHoursDeliveryMode,
    onSelectMode: (QuietHoursDeliveryMode) -> Unit,
) {
    val modes =
        listOf(
            Triple(
                QuietHoursDeliveryMode.SILENT,
                R.string.settings_quiet_hours_mode_silent_title,
                R.string.settings_quiet_hours_mode_silent_subtitle,
            ),
            Triple(
                QuietHoursDeliveryMode.SUPPRESS,
                R.string.settings_quiet_hours_mode_suppress_title,
                R.string.settings_quiet_hours_mode_suppress_subtitle,
            ),
        )
    Column(
        modifier = Modifier.selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_quiet_hours_mode_heading),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { heading() },
        )
        modes.forEach { (mode, titleRes, subtitleRes) ->
            val selected = selectedMode == mode
            Surface(
                shape = MaterialTheme.shapes.medium,
                color =
                    if (selected) {
                        MaterialTheme.colorScheme.secondaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerLow
                    },
                border =
                    BorderStroke(
                        if (selected) 1.5.dp else 1.dp,
                        if (selected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            LocalPrivateSmsExtendedColors.current.controlBorder
                        },
                    ),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .selectable(
                            selected = selected,
                            role = Role.RadioButton,
                            onClick = { onSelectMode(mode) },
                        ).testTag("settings_quiet_hours_mode_${mode.name}"),
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    RadioButton(selected = selected, onClick = null)
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = stringResource(titleRes),
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = stringResource(subtitleRes),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QuietHoursExceptionsSection(
    allowOtpExceptions: Boolean,
    allowVipExceptions: Boolean,
    onToggleOtpExceptions: (Boolean) -> Unit,
    onToggleVipExceptions: (Boolean) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(R.string.settings_quiet_hours_exceptions_heading),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { heading() },
        )
        SettingsToggleRow(
            title = stringResource(R.string.settings_quiet_hours_allow_otp_title),
            subtitle = stringResource(R.string.settings_quiet_hours_allow_otp_subtitle),
            checked = allowOtpExceptions,
            onCheckedChange = onToggleOtpExceptions,
            modifier = Modifier.testTag(SettingsTestTags.SETTINGS_QUIET_HOURS_ALLOW_OTP_SWITCH),
        )
        SettingsToggleRow(
            title = stringResource(R.string.settings_quiet_hours_allow_vip_title),
            subtitle = stringResource(R.string.settings_quiet_hours_allow_vip_subtitle),
            checked = allowVipExceptions,
            onCheckedChange = onToggleVipExceptions,
            modifier = Modifier.testTag(SettingsTestTags.SETTINGS_QUIET_HOURS_ALLOW_VIP_SWITCH),
        )
    }
}

internal fun formatMinuteOfDay(minuteOfDay: Int): String {
    val clamped = minuteOfDay.coerceIn(0, 1439)
    val hour = (clamped / 60).toString().padStart(2, '0')
    val minute = (clamped % 60).toString().padStart(2, '0')
    return "$hour:$minute"
}
