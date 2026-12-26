@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveStepperRow
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModePreset
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeReplyDeliveryOutcome
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeReplyLogEntry
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeScheduleRule
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeSettings
import java.time.DayOfWeek
import java.util.UUID
import com.mysmsapp.privatesms.core.designsystem.R as DesignSystemR

private const val SCHEDULE_MINUTE_STEP = 15

private enum class ScheduleTimeTarget {
    START,
    END,
}

@Composable
@Suppress("LongMethod")
internal fun AwayModeRecurringSchedulesSection(
    scheduleRules: List<AwayModeScheduleRule>,
    onAddScheduleClick: () -> Unit,
    onEditScheduleClick: (AwayModeScheduleRule) -> Unit,
    onToggleScheduleEnabled: (ruleId: String, enabled: Boolean) -> Unit,
    onDeleteSchedule: (ruleId: String) -> Unit,
) {
    val canAddMore = scheduleRules.size < AwayModeSettings.MAX_SCHEDULE_RULES
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(AwayModeTestTags.SCHEDULES_SECTION),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = stringResource(R.string.settings_auto_reply_schedules_header),
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.settings_auto_reply_schedules_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (scheduleRules.isEmpty()) {
            Text(
                text = stringResource(R.string.settings_auto_reply_schedules_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(AwayModeTestTags.SCHEDULES_EMPTY),
            )
        } else {
            scheduleRules.forEach { rule ->
                AwayModeScheduleRuleRow(
                    rule = rule,
                    onEdit = { onEditScheduleClick(rule) },
                    onToggleEnabled = { enabled -> onToggleScheduleEnabled(rule.id, enabled) },
                    onDelete = { onDeleteSchedule(rule.id) },
                )
            }
        }

        PrivateSmsOutlinedButton(
            onClick = onAddScheduleClick,
            enabled = canAddMore,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag(AwayModeTestTags.SCHEDULE_ADD_BUTTON),
        ) {
            Text(text = stringResource(R.string.settings_auto_reply_schedules_add_cta))
        }

        if (!canAddMore) {
            Text(
                text = stringResource(R.string.settings_auto_reply_schedules_limit_reached),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier =
                    Modifier
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag(AwayModeTestTags.SCHEDULES_LIMIT_NOTICE),
            )
        }
    }
}

@Composable
@Suppress("LongMethod")
private fun AwayModeScheduleRuleRow(
    rule: AwayModeScheduleRule,
    onEdit: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    val presetLabel = awayModePresetLabel(rule.preset)
    val displayTitle = rule.label.trim().ifEmpty { presetLabel }
    val startFormatted = formatMinuteOfDay(rule.normalizedStartMinutes)
    val endFormatted = formatMinuteOfDay(rule.normalizedEndMinutes)
    val windowText =
        if (rule.crossesMidnight) {
            stringResource(R.string.settings_auto_reply_schedules_window_overnight_format, startFormatted, endFormatted)
        } else {
            stringResource(R.string.settings_auto_reply_schedules_window_format, startFormatted, endFormatted)
        }
    val daysSummary = formatScheduleDaysSummary(rule.activeDays)
    val toggleCd = stringResource(R.string.settings_auto_reply_schedules_toggle_cd, displayTitle)
    val editCd = stringResource(R.string.settings_auto_reply_schedules_edit_cd, displayTitle)
    val deleteCd = stringResource(R.string.settings_auto_reply_schedules_delete_cd, displayTitle)

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(AwayModeTestTags.scheduleRow(rule.id)),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = displayTitle,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "$presetLabel · $daysSummary",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = windowText,
                        style = MaterialTheme.typography.bodySmall,
                        color =
                            if (rule.enabled) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                    )
                }
                Switch(
                    checked = rule.enabled,
                    onCheckedChange = onToggleEnabled,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = toggleCd }
                            .testTag(AwayModeTestTags.scheduleToggle(rule.id)),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onEdit,
                    modifier = Modifier.testTag(AwayModeTestTags.scheduleEditButton(rule.id)),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Edit,
                        contentDescription = editCd,
                    )
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.testTag(AwayModeTestTags.scheduleDeleteButton(rule.id)),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = deleteCd,
                    )
                }
            }
        }
    }
}

@Composable
@Suppress("LongMethod")
internal fun AwayModeScheduleEditorDialog(
    initialRule: AwayModeScheduleRule?,
    onSave: (AwayModeScheduleRule) -> Unit,
    onDismiss: () -> Unit,
) {
    val isEditing = initialRule != null
    val stableId = remember(initialRule?.id) { initialRule?.id ?: UUID.randomUUID().toString() }
    var label by remember(initialRule?.id) { mutableStateOf(initialRule?.label.orEmpty()) }
    var preset by remember(initialRule?.id) { mutableStateOf(initialRule?.preset ?: AwayModePreset.DRIVING) }
    var activeDays by remember(initialRule?.id) {
        mutableStateOf(initialRule?.activeDays ?: AwayModeScheduleRule.WEEKDAYS)
    }
    var startMinutes by remember(initialRule?.id) {
        mutableIntStateOf(initialRule?.normalizedStartMinutes ?: AwayModeScheduleRule.DEFAULT_START_MINUTES)
    }
    var endMinutes by remember(initialRule?.id) {
        mutableIntStateOf(initialRule?.normalizedEndMinutes ?: AwayModeScheduleRule.DEFAULT_END_MINUTES)
    }
    var editingTimeTarget by remember { mutableStateOf<ScheduleTimeTarget?>(null) }

    PrivateSmsAlertDialog(
        onDismissRequest = onDismiss,
        title =
            stringResource(
                if (isEditing) {
                    R.string.settings_auto_reply_schedule_editor_edit_title
                } else {
                    R.string.settings_auto_reply_schedule_editor_add_title
                },
            ),
        modifier =
            Modifier
                .padding(horizontal = 24.dp)
                .testTag(AwayModeTestTags.SCHEDULE_EDITOR_DIALOG),
        scrollableBody = true,
        properties =
            DialogProperties(
                usePlatformDefaultWidth = false,
                securePolicy = SecureFlagPolicy.SecureOn,
            ),
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                PrivateSmsLabeledTextField(
                    value = label,
                    onValueChange = { label = it.take(AwayModeSettings.MAX_SCHEDULE_RULE_LABEL_LENGTH) },
                    label = stringResource(R.string.settings_auto_reply_schedule_editor_label_field),
                    placeholder = stringResource(R.string.settings_auto_reply_schedule_editor_label_placeholder),
                    singleLine = true,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(AwayModeTestTags.SCHEDULE_EDITOR_LABEL_INPUT),
                )

                Text(
                    text = stringResource(R.string.settings_auto_reply_schedule_editor_preset_heading),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { heading() },
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth().selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AwayModePreset.entries.forEach { option ->
                        SettingsSelectablePill(
                            label = awayModePresetLabel(option),
                            selected = preset == option,
                            onClick = { preset = option },
                            modifier = Modifier.testTag(AwayModeTestTags.scheduleEditorPreset(option)),
                        )
                    }
                }

                ScheduleTimeRangeSelector(
                    startMinutes = startMinutes,
                    endMinutes = endMinutes,
                    editingTimeTarget = editingTimeTarget,
                    onEditingTimeTargetChange = { editingTimeTarget = it },
                    onStartMinutesChange = { startMinutes = it },
                    onEndMinutesChange = { endMinutes = it },
                )

                ScheduleWeekdayChipSelector(
                    activeDays = activeDays,
                    onToggleDay = { day ->
                        val updatedDays = if (day in activeDays) activeDays - day else activeDays + day
                        if (updatedDays.isNotEmpty()) {
                            activeDays = updatedDays
                        }
                    },
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        AwayModeScheduleRule(
                            id = stableId,
                            label = label.trim(),
                            enabled = initialRule?.enabled ?: true,
                            activeDays = activeDays,
                            startMinutesOfDay = startMinutes,
                            endMinutesOfDay = endMinutes,
                            preset = preset,
                        ),
                    )
                },
                enabled = activeDays.isNotEmpty(),
                modifier = Modifier.testTag(AwayModeTestTags.SCHEDULE_EDITOR_SAVE_BUTTON),
            ) {
                Text(text = stringResource(R.string.settings_auto_reply_schedule_editor_save_cta))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag(AwayModeTestTags.SCHEDULE_EDITOR_CANCEL_BUTTON),
            ) {
                Text(text = stringResource(R.string.settings_auto_reply_cost_dialog_cancel))
            }
        },
    )
}

@Composable
private fun ScheduleTimeRangeSelector(
    startMinutes: Int,
    endMinutes: Int,
    editingTimeTarget: ScheduleTimeTarget?,
    onEditingTimeTargetChange: (ScheduleTimeTarget?) -> Unit,
    onStartMinutesChange: (Int) -> Unit,
    onEndMinutesChange: (Int) -> Unit,
) {
    val startFormatted = formatMinuteOfDay(startMinutes)
    val endFormatted = formatMinuteOfDay(endMinutes)
    val crossesMidnight = startMinutes > endMinutes
    val expandedStateLabel = stringResource(DesignSystemR.string.unlock_state_expanded)
    val collapsedStateLabel = stringResource(DesignSystemR.string.unlock_state_collapsed)

    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val startStateDescription =
            if (editingTimeTarget == ScheduleTimeTarget.START) expandedStateLabel else collapsedStateLabel
        val endStateDescription =
            if (editingTimeTarget == ScheduleTimeTarget.END) expandedStateLabel else collapsedStateLabel
        PrivateSmsOutlinedButton(
            onClick = {
                onEditingTimeTargetChange(
                    if (editingTimeTarget == ScheduleTimeTarget.START) null else ScheduleTimeTarget.START,
                )
            },
            modifier =
                Modifier
                    .semantics { stateDescription = startStateDescription }
                    .testTag(AwayModeTestTags.SCHEDULE_EDITOR_START_BUTTON),
        ) {
            Text(text = stringResource(R.string.settings_quiet_hours_start_label, startFormatted))
        }
        PrivateSmsOutlinedButton(
            onClick = {
                onEditingTimeTargetChange(
                    if (editingTimeTarget == ScheduleTimeTarget.END) null else ScheduleTimeTarget.END,
                )
            },
            modifier =
                Modifier
                    .semantics { stateDescription = endStateDescription }
                    .testTag(AwayModeTestTags.SCHEDULE_EDITOR_END_BUTTON),
        ) {
            Text(text = stringResource(R.string.settings_quiet_hours_end_label, endFormatted))
        }
    }

    if (crossesMidnight) {
        Text(
            text = stringResource(R.string.settings_auto_reply_schedule_editor_overnight_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }

    editingTimeTarget?.let { target ->
        val currentMinute = if (target == ScheduleTimeTarget.START) startMinutes else endMinutes
        ScheduleInlineTimeStepper(
            target = target,
            minuteOfDay = currentMinute,
            onUpdateMinuteOfDay = { updated ->
                if (target == ScheduleTimeTarget.START) {
                    onStartMinutesChange(updated)
                } else {
                    onEndMinutesChange(updated)
                }
            },
            onDone = { onEditingTimeTargetChange(null) },
        )
    }
}

@Composable
private fun ScheduleInlineTimeStepper(
    target: ScheduleTimeTarget,
    minuteOfDay: Int,
    onUpdateMinuteOfDay: (Int) -> Unit,
    onDone: () -> Unit,
) {
    val hour = (minuteOfDay / 60).coerceIn(0, 23)
    val minute = (minuteOfDay % 60).coerceIn(0, 59)
    val headingRes =
        if (target == ScheduleTimeTarget.START) {
            R.string.settings_quiet_hours_editor_start_title
        } else {
            R.string.settings_quiet_hours_editor_end_title
        }
    val hourLabel = stringResource(R.string.settings_quiet_hours_hour_label)
    val minuteLabel = stringResource(R.string.settings_quiet_hours_minute_label)

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(AwayModeTestTags.SCHEDULE_EDITOR_TIME_PANEL),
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
            AdaptiveStepperRow(
                label = hourLabel,
                value = hour.toString().padStart(2, '0'),
                onDecrement = { onUpdateMinuteOfDay(((hour + 23) % 24) * 60 + minute) },
                onIncrement = { onUpdateMinuteOfDay(((hour + 1) % 24) * 60 + minute) },
                decrementContentDescription = stringResource(R.string.settings_quiet_hours_decrease_format, hourLabel),
                incrementContentDescription = stringResource(R.string.settings_quiet_hours_increase_format, hourLabel),
                testTagPrefix = "settings_away_mode_schedule_hour",
            )
            AdaptiveStepperRow(
                label = minuteLabel,
                value = minute.toString().padStart(2, '0'),
                onDecrement = { onUpdateMinuteOfDay(hour * 60 + ((minute + 60 - SCHEDULE_MINUTE_STEP) % 60)) },
                onIncrement = { onUpdateMinuteOfDay(hour * 60 + ((minute + SCHEDULE_MINUTE_STEP) % 60)) },
                decrementContentDescription =
                    stringResource(R.string.settings_quiet_hours_decrease_format, minuteLabel),
                incrementContentDescription =
                    stringResource(R.string.settings_quiet_hours_increase_format, minuteLabel),
                testTagPrefix = "settings_away_mode_schedule_minute",
            )
            Button(
                onClick = onDone,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(AwayModeTestTags.SCHEDULE_EDITOR_TIME_DONE_BUTTON),
            ) {
                Text(text = stringResource(R.string.settings_quiet_hours_editor_done))
            }
        }
    }
}

@Composable
private fun ScheduleWeekdayChipSelector(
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
                    modifier = Modifier.testTag(AwayModeTestTags.scheduleEditorDay(day)),
                )
            }
        }
    }
}

@Composable
@Suppress("LongMethod")
internal fun AwayModeReplyLogSection(
    replyLog: List<AwayModeReplyLogEntry>,
    activeSims: List<ActiveSimSlot>,
    onClearReplyLog: () -> Unit,
) {
    val simBySubId = remember(activeSims) { activeSims.associateBy { it.subscriptionId } }
    val showSimLabel = activeSims.size > 1
    val locale = LocalLocale.current.platformLocale

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(AwayModeTestTags.REPLY_LOG_SECTION),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(R.string.settings_auto_reply_reply_log_header),
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.settings_auto_reply_reply_log_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (replyLog.isNotEmpty()) {
                TextButton(
                    onClick = onClearReplyLog,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(AwayModeTestTags.REPLY_LOG_CLEAR_BUTTON),
                ) {
                    Text(text = stringResource(R.string.settings_auto_reply_reply_log_clear_cta))
                }
            }
        }

        if (replyLog.isEmpty()) {
            Text(
                text = stringResource(R.string.settings_auto_reply_reply_log_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier =
                    Modifier
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag(AwayModeTestTags.REPLY_LOG_EMPTY),
            )
        } else {
            replyLog.forEachIndexed { index, entry ->
                val maskedSender = remember(entry.normalizedSender) { maskReplyLogSender(entry.normalizedSender) }
                val formattedTime =
                    remember(entry.sentAtEpochMillis, locale) {
                        formatAwayModeTimestamp(entry.sentAtEpochMillis, locale)
                    }
                val presetLabel = awayModePresetLabel(entry.preset)
                val sourceSummary =
                    if (!entry.ruleLabel.isNullOrBlank()) {
                        stringResource(
                            R.string.settings_auto_reply_reply_log_preset_and_rule_format,
                            presetLabel,
                            entry.ruleLabel.orEmpty(),
                        )
                    } else {
                        presetLabel
                    }
                val simSuffix =
                    if (showSimLabel && AwayModeSettings.isValidSubscriptionId(entry.subscriptionId)) {
                        val simLabel =
                            simBySubId[entry.subscriptionId]?.chipLabel
                                ?: stringResource(
                                    R.string.settings_auto_reply_reply_log_sim_fallback_format,
                                    entry.subscriptionId,
                                )
                        " · $simLabel"
                    } else {
                        ""
                    }
                val statusLabel =
                    stringResource(
                        if (entry.outcome == AwayModeReplyDeliveryOutcome.SENT) {
                            R.string.settings_auto_reply_reply_log_status_sent
                        } else {
                            R.string.settings_auto_reply_reply_log_status_failed
                        },
                    )
                val statusColor =
                    if (entry.outcome == AwayModeReplyDeliveryOutcome.SENT) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.error
                    }

                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .semantics(mergeDescendants = true) {}
                            .testTag(AwayModeTestTags.replyLogEntry(index)),
                ) {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = maskedSender,
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "$sourceSummary$simSuffix",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = formattedTime,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = statusColor,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun formatScheduleDaysSummary(activeDays: Set<DayOfWeek>): String {
    if (activeDays.size == DayOfWeek.entries.size) {
        return stringResource(R.string.settings_auto_reply_schedules_days_every_day)
    }
    if (activeDays == AwayModeScheduleRule.WEEKDAYS) {
        return stringResource(R.string.settings_auto_reply_schedules_days_weekdays)
    }
    if (activeDays == setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)) {
        return stringResource(R.string.settings_auto_reply_schedules_days_weekends)
    }
    val ordered =
        listOf(
            DayOfWeek.MONDAY to R.string.settings_quiet_hours_day_mon,
            DayOfWeek.TUESDAY to R.string.settings_quiet_hours_day_tue,
            DayOfWeek.WEDNESDAY to R.string.settings_quiet_hours_day_wed,
            DayOfWeek.THURSDAY to R.string.settings_quiet_hours_day_thu,
            DayOfWeek.FRIDAY to R.string.settings_quiet_hours_day_fri,
            DayOfWeek.SATURDAY to R.string.settings_quiet_hours_day_sat,
            DayOfWeek.SUNDAY to R.string.settings_quiet_hours_day_sun,
        )
    return ordered
        .filter { (day, _) -> day in activeDays }
        .map { (_, resId) -> stringResource(resId) }
        .joinToString(separator = ", ")
}

internal fun maskReplyLogSender(normalizedSender: String): String {
    val trimmed = normalizedSender.trim()
    if (trimmed.length <= 4) return trimmed
    val suffix = trimmed.takeLast(4)
    val prefix = if (trimmed.startsWith("+") && trimmed.length >= 8) trimmed.take(3) else ""
    return "$prefix••••$suffix"
}
