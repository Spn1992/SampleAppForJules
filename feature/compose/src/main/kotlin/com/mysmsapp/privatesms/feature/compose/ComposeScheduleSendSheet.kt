package com.mysmsapp.privatesms.feature.compose

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendTimeCalculator
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import com.mysmsapp.privatesms.core.designsystem.R as DesignSystemR

internal object ComposeSchedulePickerMath {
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
@Suppress("LongParameterList", "LongMethod")
internal fun ComposeScheduleSendModalSheet(
    selectedPreset: SchedulePresetOption,
    customScheduledEpochMillis: Long?,
    simAndPartSummary: String,
    canScheduleExactAlarms: Boolean,
    confirmButtonText: String,
    validationError: String?,
    onSelectPreset: (SchedulePresetOption) -> Unit,
    onAdjustCustomSchedule: (Long, Long) -> Unit,
    onSetCustomScheduleEpochMillis: (Long) -> Unit,
    onConfirmClick: () -> Unit,
    onCancelClick: () -> Unit,
) {
    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }
    val baseCustomMillis =
        customScheduledEpochMillis
            ?: SchedulePresetCalculator.computePresetEpochMillis(SchedulePresetOption.CUSTOM)

    if (showDatePicker) {
        val initialDateMillis =
            remember(baseCustomMillis) {
                ComposeSchedulePickerMath.toUtcDatePickerInitialMillis(baseCustomMillis)
            }
        val datePickerState = rememberDatePickerState(initialSelectedDateMillis = initialDateMillis)
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        datePickerState.selectedDateMillis?.let { pickedDateUtc ->
                            onSetCustomScheduleEpochMillis(
                                ComposeSchedulePickerMath.combinePickedDateUtcMillisWithTime(
                                    pickedUtcDateMillis = pickedDateUtc,
                                    baseEpochMillis = baseCustomMillis,
                                ),
                            )
                        }
                        showDatePicker = false
                    },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(ComposeTestTags.CUSTOM_DATE_PICKER_CONFIRM),
                ) {
                    Text(stringResource(R.string.compose_schedule_picker_ok))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showDatePicker = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.compose_cancel_action))
                }
            },
            modifier = Modifier.testTag(ComposeTestTags.CUSTOM_DATE_PICKER_DIALOG),
        ) {
            DatePicker(state = datePickerState)
        }
    }

    if (showTimePicker) {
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
            onDismissRequest = { showTimePicker = false },
            modifier = Modifier.testTag(ComposeTestTags.CUSTOM_TIME_PICKER_DIALOG),
            title = stringResource(R.string.compose_schedule_time_picker_title),
            text = {
                TimePicker(state = timePickerState)
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onSetCustomScheduleEpochMillis(
                            ComposeSchedulePickerMath.combineDateWithPickedTime(
                                baseEpochMillis = baseCustomMillis,
                                hour = timePickerState.hour,
                                minute = timePickerState.minute,
                            ),
                        )
                        showTimePicker = false
                    },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(ComposeTestTags.CUSTOM_TIME_PICKER_CONFIRM),
                ) {
                    Text(stringResource(R.string.compose_schedule_picker_ok))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showTimePicker = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.compose_cancel_action))
                }
            },
        )
    }

    MySmsModalBottomSheet(
        onDismissRequest = onCancelClick,
        containerColor = Color.Transparent,
        dragHandle = null,
    ) {
        ComposeScheduleSendSheetContent(
            selectedPreset = selectedPreset,
            customScheduledEpochMillis = customScheduledEpochMillis,
            simAndPartSummary = simAndPartSummary,
            canScheduleExactAlarms = canScheduleExactAlarms,
            confirmButtonText = confirmButtonText,
            validationError = validationError,
            onSelectPreset = onSelectPreset,
            onAdjustCustomSchedule = onAdjustCustomSchedule,
            onOpenDatePicker = { showDatePicker = true },
            onOpenTimePicker = { showTimePicker = true },
            onConfirmClick = onConfirmClick,
            onCancelClick = onCancelClick,
        )
    }
}

@Composable
@Suppress("LongParameterList", "LongMethod")
private fun ComposeScheduleSendSheetContent(
    selectedPreset: SchedulePresetOption,
    customScheduledEpochMillis: Long?,
    simAndPartSummary: String,
    canScheduleExactAlarms: Boolean,
    confirmButtonText: String,
    validationError: String?,
    onSelectPreset: (SchedulePresetOption) -> Unit,
    onAdjustCustomSchedule: (Long, Long) -> Unit,
    onOpenDatePicker: () -> Unit,
    onOpenTimePicker: () -> Unit,
    onConfirmClick: () -> Unit,
    onCancelClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(ComposeTestTags.SCHEDULE_SHEET),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        color = colors.surfaceContainerLowest,
        tonalElevation = 4.dp,
        shadowElevation = 10.dp,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.5f)),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val contentModifier =
                Modifier
                    .fillMaxWidth()
                    .let { base ->
                        if (constraints.hasBoundedHeight) base.verticalScroll(rememberScrollState()) else base
                    }.imePadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 12.dp)
            Column(
                modifier = contentModifier,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.CenterHorizontally)
                            .width(32.dp)
                            .height(4.dp)
                            .background(color = colors.outlineVariant, shape = CircleShape),
                )

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(DesignSystemR.string.schedule_send_title),
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.onSurface,
                        modifier = Modifier.semantics { heading() },
                    )
                    if (simAndPartSummary.isNotBlank()) {
                        Text(
                            text = simAndPartSummary,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }

                ComposeSchedulePresetsSection(
                    selectedPreset = selectedPreset,
                    customScheduledEpochMillis = customScheduledEpochMillis,
                    onSelectPreset = onSelectPreset,
                )

                if (selectedPreset == SchedulePresetOption.CUSTOM) {
                    ComposeScheduleCustomControls(
                        onOpenDatePicker = onOpenDatePicker,
                        onOpenTimePicker = onOpenTimePicker,
                        onAdjustCustomSchedule = onAdjustCustomSchedule,
                    )
                }

                if (!validationError.isNullOrBlank()) {
                    ComposeScheduleValidationBanner(validationError = validationError)
                }

                ComposeScheduleExactAlarmNotice(canScheduleExactAlarms = canScheduleExactAlarms)

                Spacer(modifier = Modifier.height(2.dp))

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    PrivateSmsPrimaryButton(
                        onClick = onConfirmClick,
                        enabled = validationError.isNullOrBlank(),
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag(ComposeTestTags.CONFIRM_SCHEDULE_BUTTON)
                                .semantics { contentDescription = confirmButtonText },
                        shape = CircleShape,
                    ) {
                        Text(
                            text = confirmButtonText,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }

                    val cancelSchedulingCd = stringResource(DesignSystemR.string.schedule_send_cancel_cd)
                    TextButton(
                        onClick = onCancelClick,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .semantics { contentDescription = cancelSchedulingCd },
                        shape = CircleShape,
                    ) {
                        Text(
                            text = stringResource(DesignSystemR.string.schedule_send_cancel_label),
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.primary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ComposeSchedulePresetsSection(
    selectedPreset: SchedulePresetOption,
    customScheduledEpochMillis: Long?,
    onSelectPreset: (SchedulePresetOption) -> Unit,
) {
    Column(
        modifier = Modifier.selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ComposeSchedulePresetRow(
            icon = Icons.Outlined.Schedule,
            label = stringResource(R.string.compose_schedule_tonight_label),
            trailingTime = "",
            selected = selectedPreset == SchedulePresetOption.TONIGHT,
            showChevron = false,
            onClick = { onSelectPreset(SchedulePresetOption.TONIGHT) },
            testTag = ComposeTestTags.SCHEDULE_PRESET_TONIGHT,
        )

        ComposeSchedulePresetRow(
            icon = Icons.Outlined.Schedule,
            label = stringResource(R.string.compose_schedule_tomorrow_label),
            trailingTime = "",
            selected = selectedPreset == SchedulePresetOption.TOMORROW_MORNING,
            showChevron = false,
            onClick = { onSelectPreset(SchedulePresetOption.TOMORROW_MORNING) },
            testTag = ComposeTestTags.SCHEDULE_PRESET_TOMORROW,
        )

        val customSummary =
            if (selectedPreset == SchedulePresetOption.CUSTOM && customScheduledEpochMillis != null) {
                ScheduleSendTimeCalculator.formatDateTime(customScheduledEpochMillis)
            } else {
                ""
            }
        ComposeSchedulePresetRow(
            icon = Icons.Outlined.CalendarToday,
            label = stringResource(DesignSystemR.string.schedule_send_pick_date_time),
            trailingTime = customSummary,
            selected = selectedPreset == SchedulePresetOption.CUSTOM,
            showChevron = selectedPreset != SchedulePresetOption.CUSTOM,
            onClick = { onSelectPreset(SchedulePresetOption.CUSTOM) },
            testTag = ComposeTestTags.SCHEDULE_PRESET_CUSTOM,
        )
    }
}

@Composable
private fun ComposeScheduleCustomControls(
    onOpenDatePicker: () -> Unit,
    onOpenTimePicker: () -> Unit,
    onAdjustCustomSchedule: (Long, Long) -> Unit,
) {
    val minusDayCd = stringResource(DesignSystemR.string.schedule_send_subtract_day_cd)
    val plusDayCd = stringResource(DesignSystemR.string.schedule_send_add_day_cd)
    val minus15MinCd = stringResource(DesignSystemR.string.schedule_send_subtract_15_min_cd)
    val plusHourCd = stringResource(DesignSystemR.string.schedule_send_add_hour_cd)
    val adjustPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)

    val fontScale = LocalDensity.current.fontScale
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val stackPickers = fontScale >= 1.5f || maxWidth < 340.dp
            if (stackPickers) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ComposeSchedulePickDateButton(
                        onClick = onOpenDatePicker,
                        contentPadding = adjustPadding,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    ComposeSchedulePickTimeButton(
                        onClick = onOpenTimePicker,
                        contentPadding = adjustPadding,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ComposeSchedulePickDateButton(
                        onClick = onOpenDatePicker,
                        contentPadding = adjustPadding,
                        modifier = Modifier.weight(1f),
                    )
                    ComposeSchedulePickTimeButton(
                        onClick = onOpenTimePicker,
                        contentPadding = adjustPadding,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PrivateSmsOutlinedButton(
                onClick = { onAdjustCustomSchedule(-1L, 0L) },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = minusDayCd },
                shape = RoundedCornerShape(12.dp),
                contentPadding = adjustPadding,
            ) {
                Text(
                    text = stringResource(DesignSystemR.string.schedule_send_subtract_day_label),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            PrivateSmsOutlinedButton(
                onClick = { onAdjustCustomSchedule(1L, 0L) },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(ComposeTestTags.CUSTOM_DATE_PLUS_DAY)
                        .semantics { contentDescription = plusDayCd },
                shape = RoundedCornerShape(12.dp),
                contentPadding = adjustPadding,
            ) {
                Text(
                    text = stringResource(DesignSystemR.string.schedule_send_add_day_label),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            PrivateSmsOutlinedButton(
                onClick = { onAdjustCustomSchedule(0L, -15L) },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = minus15MinCd },
                shape = RoundedCornerShape(12.dp),
                contentPadding = adjustPadding,
            ) {
                Text(
                    text = stringResource(DesignSystemR.string.schedule_send_subtract_15_min_label),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            PrivateSmsOutlinedButton(
                onClick = { onAdjustCustomSchedule(0L, 60L) },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(ComposeTestTags.CUSTOM_TIME_PLUS_HOUR)
                        .semantics { contentDescription = plusHourCd },
                shape = RoundedCornerShape(12.dp),
                contentPadding = adjustPadding,
            ) {
                Text(
                    text = stringResource(DesignSystemR.string.schedule_send_add_hour_label),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

@Composable
private fun ComposeSchedulePickDateButton(
    onClick: () -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    PrivateSmsOutlinedButton(
        onClick = onClick,
        modifier =
            modifier
                .heightIn(min = 48.dp)
                .testTag(ComposeTestTags.CUSTOM_PICK_DATE_BUTTON),
        shape = RoundedCornerShape(12.dp),
        contentPadding = contentPadding,
    ) {
        Icon(
            imageVector = Icons.Outlined.CalendarToday,
            contentDescription = null,
            modifier =
                Modifier
                    .padding(end = 6.dp)
                    .size(18.dp),
        )
        Text(
            text = stringResource(R.string.compose_schedule_pick_date_cta),
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

@Composable
private fun ComposeSchedulePickTimeButton(
    onClick: () -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    PrivateSmsOutlinedButton(
        onClick = onClick,
        modifier =
            modifier
                .heightIn(min = 48.dp)
                .testTag(ComposeTestTags.CUSTOM_PICK_TIME_BUTTON),
        shape = RoundedCornerShape(12.dp),
        contentPadding = contentPadding,
    ) {
        Icon(
            imageVector = Icons.Outlined.Schedule,
            contentDescription = null,
            modifier =
                Modifier
                    .padding(end = 6.dp)
                    .size(18.dp),
        )
        Text(
            text = stringResource(R.string.compose_schedule_pick_time_cta),
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

@Composable
private fun ComposeScheduleValidationBanner(validationError: String) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.errorContainer,
        modifier =
            Modifier
                .fillMaxWidth()
                .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.WarningAmber,
                contentDescription = null,
                tint = colors.error,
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

@Composable
private fun ComposeScheduleExactAlarmNotice(canScheduleExactAlarms: Boolean) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 2.dp)
                .semantics(mergeDescendants = true) {
                    liveRegion = LiveRegionMode.Polite
                },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!canScheduleExactAlarms) {
            Icon(
                imageVector = Icons.Outlined.WarningAmber,
                contentDescription = null,
                tint = colors.error,
                modifier = Modifier.size(16.dp),
            )
        }
        Text(
            text =
                if (canScheduleExactAlarms) {
                    stringResource(DesignSystemR.string.schedule_send_exact_timing_enabled)
                } else {
                    stringResource(DesignSystemR.string.schedule_send_approximate_timing_notice)
                },
            style = MaterialTheme.typography.labelSmall,
            color = if (canScheduleExactAlarms) colors.onSurfaceVariant else colors.error,
        )
    }
}

@Composable
private fun ComposeSchedulePresetRow(
    icon: ImageVector,
    label: String,
    trailingTime: String,
    selected: Boolean,
    showChevron: Boolean,
    onClick: () -> Unit,
    testTag: String,
) {
    val colors = MaterialTheme.colorScheme
    val backgroundColor = if (selected) colors.secondaryContainer else colors.surfaceContainerLowest
    val iconTint = if (selected) colors.primary else colors.onSurfaceVariant
    val selectedSuffix = stringResource(DesignSystemR.string.schedule_send_preset_selected_suffix)
    val description =
        buildString {
            append(label)
            if (trailingTime.isNotBlank()) {
                append(", ")
                append(trailingTime)
            }
            if (selected) {
                append(selectedSuffix)
            }
        }

    Surface(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .testTag(testTag)
                .selectable(
                    selected = selected,
                    onClick = onClick,
                    role = Role.RadioButton,
                ).semantics(mergeDescendants = true) {
                    contentDescription = description
                },
        shape = RoundedCornerShape(12.dp),
        color = backgroundColor,
    ) {
        val stackTrailingTime = LocalDensity.current.fontScale >= 1.3f
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(20.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = label,
                        style =
                            MaterialTheme.typography.bodyLarge.copy(
                                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                            ),
                        color = colors.onSurface,
                    )
                    if (stackTrailingTime && trailingTime.isNotBlank()) {
                        Text(
                            text = trailingTime,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (selected) colors.primary else colors.onSurfaceVariant,
                        )
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!stackTrailingTime && trailingTime.isNotBlank()) {
                    Text(
                        text = trailingTime,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (selected) colors.primary else colors.onSurfaceVariant,
                    )
                }
                when {
                    selected ->
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = null,
                            tint = colors.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    showChevron ->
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
}
