package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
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
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendPreset
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendSheetTestTags
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendTimeCalculator
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import com.mysmsapp.privatesms.core.designsystem.R as DesignSystemR

/**
 * Pending scheduled message rendered inline inside a thread conversation view.
 */
data class InlineScheduledMessageUiModel(
    val scheduleUuid: String,
    val bodyText: String,
    val scheduledForEpochMillis: Long,
    val simLabel: String? = null,
    val exactAlarmGranted: Boolean = true,
)

internal object InboxSchedulePickerMath {
    fun combinePickedDateUtcMillisWithTime(
        pickedUtcDateMillis: Long,
        baseEpochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long {
        val pickedDate = Instant.ofEpochMilli(pickedUtcDateMillis).atZone(ZoneOffset.UTC).toLocalDate()
        val existingTime = Instant.ofEpochMilli(baseEpochMillis).atZone(zoneId).toLocalTime()
        return pickedDate
            .atTime(existingTime)
            .atZone(zoneId)
            .toInstant()
            .toEpochMilli()
    }

    fun combineDateWithPickedTime(
        baseEpochMillis: Long,
        hour: Int,
        minute: Int,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long {
        val existingDate = Instant.ofEpochMilli(baseEpochMillis).atZone(zoneId).toLocalDate()
        return existingDate
            .atTime(LocalTime.of(hour, minute))
            .atZone(zoneId)
            .toInstant()
            .toEpochMilli()
    }

    fun toUtcDatePickerInitialMillis(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long {
        val localDate = Instant.ofEpochMilli(epochMillis).atZone(zoneId).toLocalDate()
        return localDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
@Suppress("LongParameterList")
internal fun InboxScheduleSendModalSheet(
    selectedPreset: ScheduleSendPreset,
    customScheduledEpochMillis: Long?,
    simAndPartSummary: String,
    canScheduleExactAlarms: Boolean,
    validationError: String?,
    onSelectPreset: (ScheduleSendPreset) -> Unit,
    onAdjustCustomSchedule: (Long, Long) -> Unit,
    onSetCustomScheduleEpochMillis: (Long) -> Unit,
    onConfirmClick: () -> Unit,
    onCancelClick: () -> Unit,
    modalTestTag: String = "conversation_schedule_scrim",
    testTags: ScheduleSendSheetTestTags = ScheduleSendSheetTestTags.Default,
) {
    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }
    val baseCustomMillis =
        customScheduledEpochMillis
            ?: ScheduleSendTimeCalculator.computePresetEpochMillis(ScheduleSendPreset.CUSTOM)

    if (showDatePicker) {
        InboxScheduleDatePickerDialog(
            baseCustomMillis = baseCustomMillis,
            onPickedEpochMillis = { picked ->
                onSetCustomScheduleEpochMillis(picked)
                showDatePicker = false
            },
            onDismiss = { showDatePicker = false },
        )
    }

    if (showTimePicker) {
        InboxScheduleTimePickerDialog(
            baseCustomMillis = baseCustomMillis,
            onPickedEpochMillis = { picked ->
                onSetCustomScheduleEpochMillis(picked)
                showTimePicker = false
            },
            onDismiss = { showTimePicker = false },
        )
    }

    MySmsModalBottomSheet(
        onDismissRequest = onCancelClick,
        containerColor = Color.Transparent,
        dragHandle = null,
        testTag = modalTestTag,
    ) {
        InboxScheduleSendSheetContent(
            selectedPreset = selectedPreset,
            customScheduledEpochMillis = customScheduledEpochMillis,
            simAndPartSummary = simAndPartSummary,
            canScheduleExactAlarms = canScheduleExactAlarms,
            validationError = validationError,
            onSelectPreset = onSelectPreset,
            onAdjustCustomSchedule = onAdjustCustomSchedule,
            onOpenDatePicker = { showDatePicker = true },
            onOpenTimePicker = { showTimePicker = true },
            onConfirmClick = onConfirmClick,
            onCancelClick = onCancelClick,
            testTags = testTags,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InboxScheduleDatePickerDialog(
    baseCustomMillis: Long,
    onPickedEpochMillis: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val initialDateMillis =
        remember(baseCustomMillis) {
            InboxSchedulePickerMath.toUtcDatePickerInitialMillis(baseCustomMillis)
        }
    val datePickerState = rememberDatePickerState(initialSelectedDateMillis = initialDateMillis)
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = {
                    val picked =
                        datePickerState.selectedDateMillis?.let { pickedDateUtc ->
                            InboxSchedulePickerMath.combinePickedDateUtcMillisWithTime(
                                pickedUtcDateMillis = pickedDateUtc,
                                baseEpochMillis = baseCustomMillis,
                            )
                        } ?: baseCustomMillis
                    onPickedEpochMillis(picked)
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("inbox_schedule_date_picker_confirm"),
            ) {
                Text(stringResource(R.string.inbox_schedule_picker_ok))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(DesignSystemR.string.schedule_send_cancel_label))
            }
        },
        modifier = Modifier.testTag("inbox_schedule_date_picker_dialog"),
    ) {
        DatePicker(state = datePickerState)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InboxScheduleTimePickerDialog(
    baseCustomMillis: Long,
    onPickedEpochMillis: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val initialZdt =
        remember(baseCustomMillis) {
            Instant.ofEpochMilli(baseCustomMillis).atZone(ZoneId.systemDefault())
        }
    val timePickerState =
        rememberTimePickerState(
            initialHour = initialZdt.hour,
            initialMinute = initialZdt.minute,
        )
    PrivateSmsAlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("inbox_schedule_time_picker_dialog"),
        title = stringResource(R.string.inbox_schedule_time_picker_title),
        text = {
            TimePicker(state = timePickerState)
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onPickedEpochMillis(
                        InboxSchedulePickerMath.combineDateWithPickedTime(
                            baseEpochMillis = baseCustomMillis,
                            hour = timePickerState.hour,
                            minute = timePickerState.minute,
                        ),
                    )
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("inbox_schedule_time_picker_confirm"),
            ) {
                Text(stringResource(R.string.inbox_schedule_picker_ok))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(DesignSystemR.string.schedule_send_cancel_label))
            }
        },
    )
}

@Composable
@Suppress("LongParameterList")
private fun InboxScheduleSendSheetContent(
    selectedPreset: ScheduleSendPreset,
    customScheduledEpochMillis: Long?,
    simAndPartSummary: String,
    canScheduleExactAlarms: Boolean,
    validationError: String?,
    onSelectPreset: (ScheduleSendPreset) -> Unit,
    onAdjustCustomSchedule: (Long, Long) -> Unit,
    onOpenDatePicker: () -> Unit,
    onOpenTimePicker: () -> Unit,
    onConfirmClick: () -> Unit,
    onCancelClick: () -> Unit,
    testTags: ScheduleSendSheetTestTags,
) {
    val colors = MaterialTheme.colorScheme
    val scrollState = rememberScrollState()
    val customTimestamp =
        customScheduledEpochMillis
            ?: ScheduleSendTimeCalculator.computePresetEpochMillis(ScheduleSendPreset.CUSTOM)

    Surface(
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        color = colors.surfaceContainerLow,
        tonalElevation = 3.dp,
        shadowElevation = 8.dp,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(testTags.sheet),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
                    .verticalScroll(scrollState)
                    .padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier =
                    Modifier
                        .align(Alignment.CenterHorizontally)
                        .width(36.dp)
                        .height(4.dp)
                        .background(
                            color = colors.outline,
                            shape = RoundedCornerShape(999.dp),
                        ),
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(DesignSystemR.string.schedule_send_title),
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Medium),
                    color = colors.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = simAndPartSummary,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.testTag("schedule_sim_summary"),
                )
            }
            InboxSchedulePresetsSection(
                selectedPreset = selectedPreset,
                customTimestamp = customTimestamp,
                onSelectPreset = onSelectPreset,
                testTags = testTags,
            )
            if (selectedPreset == ScheduleSendPreset.CUSTOM) {
                InboxScheduleCustomControls(
                    customTimestamp = customTimestamp,
                    onAdjustCustomSchedule = onAdjustCustomSchedule,
                    onOpenDatePicker = onOpenDatePicker,
                    onOpenTimePicker = onOpenTimePicker,
                    testTags = testTags,
                )
            }
            if (!validationError.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.errorContainer,
                    border = BorderStroke(1.dp, colors.error),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag(testTags.validationError),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.WarningAmber,
                            contentDescription = null,
                            tint = colors.onErrorContainer,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = validationError,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onErrorContainer,
                        )
                    }
                }
            }
            InboxScheduleExactAlarmNotice(
                canScheduleExactAlarms = canScheduleExactAlarms,
                testTag = testTags.exactAlarmNotice,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PrivateSmsOutlinedButton(
                    onClick = onCancelClick,
                    shape = RoundedCornerShape(999.dp),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(testTags.cancelButton),
                ) {
                    Text(
                        text = stringResource(DesignSystemR.string.schedule_send_cancel_label),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                PrivateSmsPrimaryButton(
                    onClick = onConfirmClick,
                    shape = RoundedCornerShape(999.dp),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(testTags.confirmButton),
                ) {
                    Text(
                        text = stringResource(DesignSystemR.string.schedule_send_confirm_default),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

@Composable
private fun InboxSchedulePresetsSection(
    selectedPreset: ScheduleSendPreset,
    customTimestamp: Long,
    onSelectPreset: (ScheduleSendPreset) -> Unit,
    testTags: ScheduleSendSheetTestTags,
) {
    val laterTodayMillis =
        remember { ScheduleSendTimeCalculator.computePresetEpochMillis(ScheduleSendPreset.LATER_TODAY) }
    val tomorrowMillis =
        remember { ScheduleSendTimeCalculator.computePresetEpochMillis(ScheduleSendPreset.TOMORROW_MORNING) }
    val laterTodaySubtitle = remember(laterTodayMillis) { ScheduleSendTimeCalculator.formatDateTime(laterTodayMillis) }
    val tomorrowSubtitle = remember(tomorrowMillis) { ScheduleSendTimeCalculator.formatDateTime(tomorrowMillis) }
    val customSubtitle =
        remember(customTimestamp) { ScheduleSendTimeCalculator.formatDateTime(customTimestamp) }

    Column(
        modifier = Modifier.selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        InboxSchedulePresetRow(
            icon = Icons.Outlined.Schedule,
            title = stringResource(DesignSystemR.string.schedule_send_preset_later_today),
            subtitle = laterTodaySubtitle,
            selected = selectedPreset == ScheduleSendPreset.LATER_TODAY,
            onClick = { onSelectPreset(ScheduleSendPreset.LATER_TODAY) },
            testTag = testTags.presetLaterToday,
        )
        InboxSchedulePresetRow(
            icon = Icons.Outlined.CalendarToday,
            title = stringResource(DesignSystemR.string.schedule_send_preset_tomorrow_morning),
            subtitle = tomorrowSubtitle,
            selected = selectedPreset == ScheduleSendPreset.TOMORROW_MORNING,
            onClick = { onSelectPreset(ScheduleSendPreset.TOMORROW_MORNING) },
            testTag = testTags.presetTomorrowMorning,
        )
        InboxSchedulePresetRow(
            icon = Icons.Outlined.CalendarToday,
            title = stringResource(DesignSystemR.string.schedule_send_pick_date_time),
            subtitle = customSubtitle,
            selected = selectedPreset == ScheduleSendPreset.CUSTOM,
            onClick = { onSelectPreset(ScheduleSendPreset.CUSTOM) },
            testTag = testTags.presetCustom,
            showTrailingChevron = true,
        )
    }
}

@Composable
private fun InboxScheduleCustomControls(
    customTimestamp: Long,
    onAdjustCustomSchedule: (Long, Long) -> Unit,
    onOpenDatePicker: () -> Unit,
    onOpenTimePicker: () -> Unit,
    testTags: ScheduleSendSheetTestTags,
) {
    val colors = MaterialTheme.colorScheme
    val controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder
    val customSummary =
        remember(customTimestamp) { ScheduleSendTimeCalculator.formatDateTime(customTimestamp) }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.surfaceContainerHigh,
        border = BorderStroke(1.dp, controlBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = customSummary,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
                modifier = Modifier.testTag("schedule_custom_time_value"),
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PrivateSmsOutlinedButton(
                    onClick = onOpenDatePicker,
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("inbox_schedule_pick_date_btn"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.CalendarToday,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.inbox_schedule_pick_date_cta),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                PrivateSmsOutlinedButton(
                    onClick = onOpenTimePicker,
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("inbox_schedule_pick_time_btn"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Schedule,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.inbox_schedule_pick_time_cta),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PrivateSmsOutlinedButton(
                    onClick = { onAdjustCustomSchedule(1L, 0L) },
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(testTags.customPlusDay),
                ) {
                    Text(stringResource(DesignSystemR.string.schedule_send_add_day_label))
                }
                PrivateSmsOutlinedButton(
                    onClick = { onAdjustCustomSchedule(0L, 60L) },
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(testTags.customPlusHour),
                ) {
                    Text(stringResource(DesignSystemR.string.schedule_send_add_hour_label))
                }
                PrivateSmsOutlinedButton(
                    onClick = { onAdjustCustomSchedule(0L, -15L) },
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(testTags.customMinus15Min),
                ) {
                    Text(stringResource(DesignSystemR.string.schedule_send_subtract_15_min_label))
                }
            }
        }
    }
}

@Composable
private fun InboxScheduleExactAlarmNotice(
    canScheduleExactAlarms: Boolean,
    testTag: String,
) {
    val colors = MaterialTheme.colorScheme
    val controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (canScheduleExactAlarms) colors.surfaceContainerHigh else colors.tertiaryContainer,
        border = BorderStroke(1.dp, if (canScheduleExactAlarms) controlBorder else colors.tertiary),
        modifier =
            Modifier
                .fillMaxWidth()
                .semantics { liveRegion = LiveRegionMode.Polite }
                .testTag(testTag),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = if (canScheduleExactAlarms) Icons.Outlined.Schedule else Icons.Outlined.WarningAmber,
                contentDescription = null,
                tint = if (canScheduleExactAlarms) colors.primary else colors.onTertiaryContainer,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text =
                    if (canScheduleExactAlarms) {
                        stringResource(DesignSystemR.string.schedule_send_exact_timing_enabled)
                    } else {
                        stringResource(DesignSystemR.string.schedule_send_approximate_timing_notice)
                    },
                style = MaterialTheme.typography.bodySmall,
                color = if (canScheduleExactAlarms) colors.onSurfaceVariant else colors.onTertiaryContainer,
            )
        }
    }
}

@Composable
private fun InboxSchedulePresetRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String,
    showTrailingChevron: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder
    val rowDescription = "$title, $subtitle"

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (selected) colors.secondaryContainer else colors.surfaceContainerLowest,
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, if (selected) colors.primary else controlBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .semantics { contentDescription = rowDescription }
                .selectable(
                    selected = selected,
                    role = Role.RadioButton,
                    onClick = onClick,
                ).testTag(testTag),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier =
                    Modifier
                        .size(36.dp)
                        .background(
                            color = if (selected) colors.primaryContainer else colors.surfaceContainerHigh,
                            shape = CircleShape,
                        ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (selected) colors.onPrimaryContainer else colors.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    color = if (selected) colors.onSecondaryContainer else colors.onSurface,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant,
                )
            }
            if (selected) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(20.dp),
                )
            } else if (showTrailingChevron) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
internal fun InlineScheduledMessageCard(
    scheduled: InlineScheduledMessageUiModel,
    onEditClick: () -> Unit,
    onSendNowClick: () -> Unit,
    onCancelClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder
    val formattedTime =
        remember(scheduled.scheduledForEpochMillis) {
            ScheduleSendTimeCalculator.formatDateTime(scheduled.scheduledForEpochMillis)
        }
    val subtitleText =
        if (!scheduled.simLabel.isNullOrBlank()) {
            stringResource(R.string.inbox_inline_scheduled_meta_with_sim, formattedTime, scheduled.simLabel)
        } else {
            stringResource(R.string.inbox_inline_scheduled_meta, formattedTime)
        }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.secondaryContainer.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("inline_scheduled_message_${scheduled.scheduleUuid}"),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Schedule,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = subtitleText,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onSecondaryContainer,
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                text = scheduled.bodyText,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurface,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("inline_scheduled_body_${scheduled.scheduleUuid}"),
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                PrivateSmsOutlinedButton(
                    onClick = onEditClick,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("inline_scheduled_edit_${scheduled.scheduleUuid}"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Edit,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(text = stringResource(R.string.inbox_inline_scheduled_edit_cta))
                }
                PrivateSmsOutlinedButton(
                    onClick = onSendNowClick,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("inline_scheduled_send_now_${scheduled.scheduleUuid}"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(text = stringResource(R.string.inbox_inline_scheduled_send_now_cta))
                }
                TextButton(
                    onClick = onCancelClick,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("inline_scheduled_cancel_${scheduled.scheduleUuid}"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = null,
                        tint = colors.error,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.inbox_inline_scheduled_cancel_cta),
                        color = colors.error,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditScheduledMessageDialog(
    scheduled: InlineScheduledMessageUiModel,
    onConfirmEdit: (updatedBody: String, updatedEpochMillis: Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var bodyText by remember(scheduled.scheduleUuid) { mutableStateOf(scheduled.bodyText) }
    var targetEpochMillis by remember(scheduled.scheduleUuid) { mutableStateOf(scheduled.scheduledForEpochMillis) }
    var validationError by remember(scheduled.scheduleUuid) { mutableStateOf<String?>(null) }
    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }
    val emptyBodyError = stringResource(R.string.inbox_inline_scheduled_edit_empty_error)
    val pastTimeError = stringResource(R.string.inbox_schedule_future_time_error)

    if (showDatePicker) {
        InboxScheduleDatePickerDialog(
            baseCustomMillis = targetEpochMillis,
            onPickedEpochMillis = { picked ->
                targetEpochMillis = picked
                validationError = null
                showDatePicker = false
            },
            onDismiss = { showDatePicker = false },
        )
    }

    if (showTimePicker) {
        InboxScheduleTimePickerDialog(
            baseCustomMillis = targetEpochMillis,
            onPickedEpochMillis = { picked ->
                targetEpochMillis = picked
                validationError = null
                showTimePicker = false
            },
            onDismiss = { showTimePicker = false },
        )
    }

    val formattedTime =
        remember(targetEpochMillis) {
            ScheduleSendTimeCalculator.formatDateTime(targetEpochMillis)
        }

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("inline_scheduled_edit_dialog"),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.inbox_inline_scheduled_edit_title),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            OutlinedTextField(
                value = bodyText,
                onValueChange = {
                    bodyText = it
                    validationError = null
                },
                label = { Text(stringResource(R.string.inbox_inline_scheduled_edit_message_label)) },
                minLines = 2,
                maxLines = 4,
                colors =
                    OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.primary,
                        unfocusedBorderColor = colors.outline,
                    ),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("inline_scheduled_edit_body_field"),
            )
            Text(
                text = formattedTime,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                color = colors.onSurface,
                modifier = Modifier.testTag("inline_scheduled_edit_time_value"),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PrivateSmsOutlinedButton(
                    onClick = { showDatePicker = true },
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("inline_scheduled_edit_date_btn"),
                ) {
                    Text(
                        text = stringResource(R.string.inbox_schedule_pick_date_cta),
                        maxLines = 2,
                    )
                }
                PrivateSmsOutlinedButton(
                    onClick = { showTimePicker = true },
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("inline_scheduled_edit_time_btn"),
                ) {
                    Text(
                        text = stringResource(R.string.inbox_schedule_pick_time_cta),
                        maxLines = 2,
                    )
                }
            }
            if (!validationError.isNullOrBlank()) {
                Text(
                    text = validationError.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.error,
                    modifier =
                        Modifier
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("inline_scheduled_edit_error"),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PrivateSmsOutlinedButton(
                    onClick = onDismiss,
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                ) {
                    Text(stringResource(DesignSystemR.string.schedule_send_cancel_label))
                }
                PrivateSmsPrimaryButton(
                    onClick = {
                        val trimmed = bodyText.trim()
                        when {
                            trimmed.isEmpty() -> validationError = emptyBodyError
                            !ScheduleSendTimeCalculator.isFutureTimestamp(targetEpochMillis, System.currentTimeMillis()) ->
                                validationError = pastTimeError
                            else -> onConfirmEdit(trimmed, targetEpochMillis)
                        }
                    },
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("inline_scheduled_edit_save_btn"),
                ) {
                    Text(stringResource(R.string.inbox_inline_scheduled_save_cta))
                }
            }
        }
    }
}
