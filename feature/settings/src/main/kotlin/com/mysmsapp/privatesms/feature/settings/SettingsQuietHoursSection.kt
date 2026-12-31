package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.notifications.QuietHoursConfig
import com.mysmsapp.privatesms.core.notifications.QuietHoursDeliveryMode

private val SettingsScheduleTimeTargetSaver: Saver<SettingsScheduleTimeTarget?, String> =
    Saver(
        save = { it?.name.orEmpty() },
        restore = { saved ->
            if (saved.isEmpty()) {
                null
            } else {
                SettingsScheduleTimeTarget.entries.firstOrNull { it.name == saved }
            }
        },
    )

@Composable
@Suppress("LongMethod")
internal fun SettingsQuietHoursSection(
    config: QuietHoursConfig,
    onUpdateConfig: (QuietHoursConfig) -> Unit,
    modifier: Modifier = Modifier,
    showTitle: Boolean = true,
) {
    var editingTarget by rememberSaveable(stateSaver = SettingsScheduleTimeTargetSaver) {
        mutableStateOf<SettingsScheduleTimeTarget?>(null)
    }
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
            if (showTitle) {
                Text(
                    text = stringResource(R.string.settings_quiet_hours_title),
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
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
            SettingsScheduleTimeBoundaryButtons(
                editingTarget = editingTarget,
                startFormatted = startFormatted,
                endFormatted = endFormatted,
                startButtonTestTag = SettingsTestTags.SETTINGS_QUIET_HOURS_START_BUTTON,
                endButtonTestTag = SettingsTestTags.SETTINGS_QUIET_HOURS_END_BUTTON,
                onToggleTarget = { target ->
                    editingTarget = if (editingTarget == target) null else target
                },
            )

            editingTarget?.let { target ->
                val currentMinuteOfDay =
                    if (target == SettingsScheduleTimeTarget.START) config.startMinutesOfDay else config.endMinutesOfDay
                SettingsScheduleInlineTimeEditor(
                    target = target,
                    minuteOfDay = currentMinuteOfDay,
                    editorTestTag = SettingsTestTags.SETTINGS_QUIET_HOURS_TIME_EDITOR,
                    hourTagPrefix = "settings_quiet_hours_hour",
                    minuteTagPrefix = "settings_quiet_hours_minute",
                    doneButtonTestTag = SettingsTestTags.SETTINGS_QUIET_HOURS_TIME_EDITOR_DONE,
                    onUpdateMinuteOfDay = { updated ->
                        onUpdateConfig(
                            if (target == SettingsScheduleTimeTarget.START) {
                                config.copy(startMinutesOfDay = updated)
                            } else {
                                config.copy(endMinutesOfDay = updated)
                            },
                        )
                    },
                    onDone = { editingTarget = null },
                )
            }

            SettingsScheduleWeekdaySelector(
                activeDays = config.activeDays,
                dayTestTag = { day -> "settings_quiet_hours_day_${day.value}" },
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
