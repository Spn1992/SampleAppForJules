package com.mysmsapp.privatesms.feature.reminders

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.model.ReminderType
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

internal enum class ReminderTimePreset(
    val label: String,
) {
    KEEP_CURRENT("Current time"),
    IN_ONE_HOUR("In 1 hour"),
    TONIGHT_8_PM("Tonight, 8:00 PM"),
    TOMORROW_9_AM("Tomorrow, 9:00 AM"),
    CUSTOM("Custom"),
}

internal enum class SnoozeDurationOption(
    val label: String,
    val testTagSuffix: String,
    val durationMillis: Long?,
) {
    FIFTEEN_MINUTES("15 minutes", "15m", 15L * 60_000L),
    ONE_HOUR("1 hour", "1h", 60L * 60_000L),
    THREE_HOURS("3 hours", "3h", 3L * 60L * 60_000L),
    TOMORROW_9_AM("Tomorrow, 9:00 AM", "tomorrow_9am", null),
    CUSTOM("Custom time", "custom", null),
}

private val TRIGGER_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("EEE, MMM d · h:mm a", Locale.US)

private const val ONE_HOUR_MILLIS = 3_600_000L
private const val ONE_MINUTE_MILLIS = 60_000L
private const val FIFTEEN_MINUTES_MILLIS = 15L * 60_000L

@Suppress("LongMethod")
@Composable
internal fun ReminderEditorBottomSheet(
    sheetTitle: String,
    initialTitle: String,
    initialType: ReminderType,
    initialEventEpochMillis: Long? = null,
    nowProvider: () -> Long = System::currentTimeMillis,
    onDismiss: () -> Unit,
    onSave: (String, ReminderType, Long) -> Unit,
) {
    val hasExistingTimestamp = initialEventEpochMillis != null && initialEventEpochMillis > 0L
    val baseNowMillis = remember { nowProvider() }
    val zone = remember { ZoneId.systemDefault() }
    val initialCustomZoned =
        remember(initialEventEpochMillis, baseNowMillis) {
            val seedMillis =
                if (hasExistingTimestamp) {
                    initialEventEpochMillis!!
                } else {
                    ReminderScheduleMath.computeTomorrowNineAmMillis(baseNowMillis, zone)
                }
            Instant.ofEpochMilli(seedMillis).atZone(zone)
        }

    var titleInput by rememberSaveable(initialTitle, initialEventEpochMillis) { mutableStateOf(initialTitle) }
    var selectedTypeName by rememberSaveable(initialType, initialEventEpochMillis) { mutableStateOf(initialType.name) }
    var selectedPresetName by rememberSaveable(initialEventEpochMillis) {
        mutableStateOf(
            if (hasExistingTimestamp) ReminderTimePreset.KEEP_CURRENT.name else ReminderTimePreset.TOMORROW_9_AM.name,
        )
    }
    var customEpochDay by rememberSaveable(initialEventEpochMillis) {
        mutableLongStateOf(initialCustomZoned.toLocalDate().toEpochDay())
    }
    var customHour by rememberSaveable(initialEventEpochMillis) { mutableIntStateOf(initialCustomZoned.hour) }
    var customMinute by rememberSaveable(initialEventEpochMillis) { mutableIntStateOf(initialCustomZoned.minute) }
    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }

    val selectedType = runCatching { ReminderType.valueOf(selectedTypeName) }.getOrDefault(ReminderType.CUSTOM)
    val selectedPreset =
        runCatching { ReminderTimePreset.valueOf(selectedPresetName) }
            .getOrDefault(if (hasExistingTimestamp) ReminderTimePreset.KEEP_CURRENT else ReminderTimePreset.TOMORROW_9_AM)
    val availablePresets =
        remember(hasExistingTimestamp) {
            if (hasExistingTimestamp) {
                ReminderTimePreset.entries
            } else {
                ReminderTimePreset.entries.filter { it != ReminderTimePreset.KEEP_CURRENT }
            }
        }

    val triggerMillis =
        ReminderScheduleMath.computeEditorTriggerMillis(
            selectedPreset = selectedPreset,
            initialEventEpochMillis = initialEventEpochMillis,
            customEpochDay = customEpochDay,
            customHour = customHour,
            customMinute = customMinute,
            nowMillis = baseNowMillis,
            zone = zone,
        )
    val isPreservingExistingTimestamp = selectedPreset == ReminderTimePreset.KEEP_CURRENT && hasExistingTimestamp
    val isFutureTimestamp = triggerMillis > baseNowMillis
    val isTimestampValid = isPreservingExistingTimestamp || isFutureTimestamp
    val formattedTrigger =
        remember(triggerMillis) {
            Instant.ofEpochMilli(triggerMillis).atZone(zone).format(TRIGGER_FORMATTER)
        }

    BackHandler(onBack = onDismiss)

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.45f))
                .clickable(onClick = onDismiss),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clickable(enabled = false, onClick = {})
                    .testTag("new_reminder_sheet"),
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .imePadding()
                        .navigationBarsPadding()
                        .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SheetHeaderRow(title = sheetTitle, closeTestTag = "new_reminder_close_button", onDismiss = onDismiss)

                OutlinedTextField(
                    value = titleInput,
                    onValueChange = { titleInput = it },
                    label = { Text("Reminder title") },
                    placeholder = { Text("e.g. Pay electricity bill") },
                    singleLine = true,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("new_reminder_title_input"),
                )

                ReminderTypeChipRow(
                    selectedType = selectedType,
                    onSelectType = { selectedTypeName = it.name },
                )

                ReminderPresetChipRow(
                    presets = availablePresets,
                    selectedPreset = selectedPreset,
                    onSelectPreset = { selectedPresetName = it.name },
                )

                if (selectedPreset == ReminderTimePreset.CUSTOM) {
                    CustomDateTimeControls(
                        customEpochDay = customEpochDay,
                        customHour = customHour,
                        customMinute = customMinute,
                        onUpdateDateTime = { epochDay, hour, minute ->
                            customEpochDay = epochDay
                            customHour = hour
                            customMinute = minute
                        },
                        onOpenDatePicker = { showDatePicker = true },
                        onOpenTimePicker = { showTimePicker = true },
                    )
                }

                Text(
                    text = "Rings at $formattedTrigger · Direct Boot ready",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("new_reminder_trigger_preview"),
                )

                if (!isTimestampValid) {
                    Text(
                        text = "Choose a future date and time to arm this reminder.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("new_reminder_past_time_error"),
                    )
                }

                Button(
                    onClick = { onSave(titleInput.trim(), selectedType, triggerMillis) },
                    enabled = titleInput.isNotBlank() && isTimestampValid,
                    shape = CircleShape,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("new_reminder_save_button"),
                ) {
                    Text("Save Reminder")
                }
            }
        }
    }

    if (showDatePicker) {
        ReminderDatePickerModal(
            initialEpochDay = customEpochDay,
            onDismiss = { showDatePicker = false },
            onConfirmEpochDay = { newDay ->
                customEpochDay = newDay
                showDatePicker = false
            },
        )
    }

    if (showTimePicker) {
        ReminderTimePickerModal(
            initialHour = customHour,
            initialMinute = customMinute,
            onDismiss = { showTimePicker = false },
            onConfirmTime = { hour, minute ->
                customHour = hour
                customMinute = minute
                showTimePicker = false
            },
        )
    }
}

@Composable
internal fun SnoozeDurationBottomSheet(
    reminderTitle: String,
    nowProvider: () -> Long = System::currentTimeMillis,
    onDismiss: () -> Unit,
    onSelectSnooze: (durationMillis: Long, summaryLabel: String) -> Unit,
) {
    val baseNowMillis = remember { nowProvider() }
    val zone = remember { ZoneId.systemDefault() }
    val initialCustomZoned =
        remember(baseNowMillis) {
            Instant.ofEpochMilli(baseNowMillis + FIFTEEN_MINUTES_MILLIS).atZone(zone)
        }

    var showCustomPicker by rememberSaveable { mutableStateOf(false) }
    var customEpochDay by rememberSaveable { mutableLongStateOf(initialCustomZoned.toLocalDate().toEpochDay()) }
    var customHour by rememberSaveable { mutableIntStateOf(initialCustomZoned.hour) }
    var customMinute by rememberSaveable { mutableIntStateOf(initialCustomZoned.minute) }
    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }

    val customTargetMillis =
        LocalDate
            .ofEpochDay(customEpochDay)
            .atTime(LocalTime.of(customHour.coerceIn(0, 23), customMinute.coerceIn(0, 59)))
            .atZone(zone)
            .toInstant()
            .toEpochMilli()
    val isCustomValid = customTargetMillis > baseNowMillis
    val formattedCustom =
        remember(customTargetMillis) {
            Instant.ofEpochMilli(customTargetMillis).atZone(zone).format(TRIGGER_FORMATTER)
        }

    BackHandler(onBack = onDismiss)

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.45f))
                .clickable(onClick = onDismiss),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clickable(enabled = false, onClick = {})
                    .testTag("snooze_duration_sheet"),
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .navigationBarsPadding()
                        .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SheetHeaderRow(title = "Snooze reminder", closeTestTag = "snooze_sheet_close_button", onDismiss = onDismiss)
                Text(
                    text = reminderTitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                SnoozeDurationOption.entries.forEach { option ->
                    OutlinedButton(
                        onClick = {
                            when (option) {
                                SnoozeDurationOption.CUSTOM -> showCustomPicker = !showCustomPicker
                                SnoozeDurationOption.TOMORROW_9_AM -> {
                                    val nowMillis = nowProvider()
                                    val target = ReminderScheduleMath.computeTomorrowNineAmMillis(nowMillis, zone)
                                    val duration = (target - nowMillis).coerceAtLeast(ONE_MINUTE_MILLIS)
                                    onSelectSnooze(duration, option.label)
                                }
                                else -> onSelectSnooze(option.durationMillis ?: ONE_HOUR_MILLIS, option.label)
                            }
                        },
                        shape = CircleShape,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("snooze_option_${option.testTagSuffix}"),
                    ) {
                        Text(option.label, style = MaterialTheme.typography.labelLarge)
                    }
                }

                if (showCustomPicker) {
                    CustomDateTimeControls(
                        customEpochDay = customEpochDay,
                        customHour = customHour,
                        customMinute = customMinute,
                        onUpdateDateTime = { epochDay, hour, minute ->
                            customEpochDay = epochDay
                            customHour = hour
                            customMinute = minute
                        },
                        onOpenDatePicker = { showDatePicker = true },
                        onOpenTimePicker = { showTimePicker = true },
                    )
                    Text(
                        text = "Snooze until $formattedCustom",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("snooze_custom_preview"),
                    )
                    if (!isCustomValid) {
                        Text(
                            text = "Choose a future snooze time.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("snooze_custom_past_error"),
                        )
                    }
                    Button(
                        onClick = {
                            val nowMillis = nowProvider()
                            val duration = (customTargetMillis - nowMillis).coerceAtLeast(ONE_MINUTE_MILLIS)
                            onSelectSnooze(duration, formattedCustom)
                        },
                        enabled = isCustomValid,
                        shape = CircleShape,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("snooze_custom_confirm_button"),
                    ) {
                        Text("Snooze to custom time")
                    }
                }
            }
        }
    }

    if (showDatePicker) {
        ReminderDatePickerModal(
            initialEpochDay = customEpochDay,
            onDismiss = { showDatePicker = false },
            onConfirmEpochDay = { newDay ->
                customEpochDay = newDay
                showDatePicker = false
            },
        )
    }

    if (showTimePicker) {
        ReminderTimePickerModal(
            initialHour = customHour,
            initialMinute = customMinute,
            onDismiss = { showTimePicker = false },
            onConfirmTime = { hour, minute ->
                customHour = hour
                customMinute = minute
                showTimePicker = false
            },
        )
    }
}

@Composable
private fun SheetHeaderRow(
    title: String,
    closeTestTag: String,
    onDismiss: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() },
        )
        IconButton(
            onClick = onDismiss,
            modifier =
                Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag(closeTestTag),
        ) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = "Close $title",
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReminderTypeChipRow(
    selectedType: ReminderType,
    onSelectType: (ReminderType) -> Unit,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        listOf(
            ReminderType.CUSTOM to "Custom",
            ReminderType.BILL to "Bill",
            ReminderType.TRAVEL to "Travel",
            ReminderType.APPOINTMENT to "Appointment",
        ).forEach { (type, label) ->
            FilterChip(
                selected = selectedType == type,
                onClick = { onSelectType(type) },
                label = { Text(label) },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("new_reminder_type_${type.name}"),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReminderPresetChipRow(
    presets: List<ReminderTimePreset>,
    selectedPreset: ReminderTimePreset,
    onSelectPreset: (ReminderTimePreset) -> Unit,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        presets.forEach { preset ->
            FilterChip(
                selected = selectedPreset == preset,
                onClick = { onSelectPreset(preset) },
                label = { Text(preset.label) },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("new_reminder_preset_${preset.name}"),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CustomDateTimeControls(
    customEpochDay: Long,
    customHour: Int,
    customMinute: Int,
    onUpdateDateTime: (epochDay: Long, hour: Int, minute: Int) -> Unit,
    onOpenDatePicker: () -> Unit,
    onOpenTimePicker: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onOpenDatePicker,
                modifier =
                    Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("reminder_pick_date_button"),
            ) {
                Text("Pick date")
            }
            OutlinedButton(
                onClick = onOpenTimePicker,
                modifier =
                    Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("reminder_pick_time_button"),
            ) {
                Text("Pick time")
            }
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = { onUpdateDateTime(customEpochDay - 1L, customHour, customMinute) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("reminder_custom_minus_1d"),
            ) { Text("-1d") }
            OutlinedButton(
                onClick = { onUpdateDateTime(customEpochDay + 1L, customHour, customMinute) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("reminder_custom_plus_1d"),
            ) { Text("+1d") }
            OutlinedButton(
                onClick = { ReminderScheduleMath.adjustMinutes(customEpochDay, customHour, customMinute, -60, onUpdateDateTime) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("reminder_custom_minus_1h"),
            ) { Text("-1h") }
            OutlinedButton(
                onClick = { ReminderScheduleMath.adjustMinutes(customEpochDay, customHour, customMinute, 60, onUpdateDateTime) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("reminder_custom_plus_1h"),
            ) { Text("+1h") }
            OutlinedButton(
                onClick = { ReminderScheduleMath.adjustMinutes(customEpochDay, customHour, customMinute, -15, onUpdateDateTime) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("reminder_custom_minus_15m"),
            ) { Text("-15m") }
            OutlinedButton(
                onClick = { ReminderScheduleMath.adjustMinutes(customEpochDay, customHour, customMinute, 15, onUpdateDateTime) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("reminder_custom_plus_15m"),
            ) { Text("+15m") }
            OutlinedButton(
                onClick = { ReminderScheduleMath.adjustMinutes(customEpochDay, customHour, customMinute, -1, onUpdateDateTime) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("reminder_custom_minus_1m"),
            ) { Text("-1m") }
            OutlinedButton(
                onClick = { ReminderScheduleMath.adjustMinutes(customEpochDay, customHour, customMinute, 1, onUpdateDateTime) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("reminder_custom_plus_1m"),
            ) { Text("+1m") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReminderDatePickerModal(
    initialEpochDay: Long,
    onDismiss: () -> Unit,
    onConfirmEpochDay: (Long) -> Unit,
) {
    val initialUtcMillis =
        remember(initialEpochDay) {
            LocalDate
                .ofEpochDay(initialEpochDay)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli()
        }
    val datePickerState = rememberDatePickerState(initialSelectedDateMillis = initialUtcMillis)
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = {
                    val selectedMillis = datePickerState.selectedDateMillis
                    if (selectedMillis != null) {
                        val selectedDay =
                            Instant
                                .ofEpochMilli(selectedMillis)
                                .atZone(ZoneOffset.UTC)
                                .toLocalDate()
                                .toEpochDay()
                        onConfirmEpochDay(selectedDay)
                    } else {
                        onDismiss()
                    }
                },
                modifier = Modifier.heightIn(min = 48.dp).testTag("reminder_date_picker_confirm"),
            ) {
                Text("OK")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Cancel")
            }
        },
    ) {
        DatePicker(state = datePickerState)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReminderTimePickerModal(
    initialHour: Int,
    initialMinute: Int,
    onDismiss: () -> Unit,
    onConfirmTime: (Int, Int) -> Unit,
) {
    val timePickerState = rememberTimePickerState(initialHour = initialHour, initialMinute = initialMinute)
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.5f))
                .clickable(onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier =
                Modifier
                    .padding(24.dp)
                    .clickable(enabled = false, onClick = {})
                    .testTag("reminder_time_picker_modal"),
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Select time",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                TimePicker(state = timePickerState)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Cancel")
                    }
                    TextButton(
                        onClick = { onConfirmTime(timePickerState.hour, timePickerState.minute) },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("reminder_time_picker_confirm"),
                    ) {
                        Text("OK")
                    }
                }
            }
        }
    }
}

private object ReminderScheduleMath {
    fun adjustMinutes(
        epochDay: Long,
        hour: Int,
        minute: Int,
        deltaMinutes: Int,
        onUpdate: (Long, Int, Int) -> Unit,
    ) {
        val updated =
            LocalDate
                .ofEpochDay(epochDay)
                .atTime(LocalTime.of(hour.coerceIn(0, 23), minute.coerceIn(0, 59)))
                .plusMinutes(deltaMinutes.toLong())
        onUpdate(updated.toLocalDate().toEpochDay(), updated.hour, updated.minute)
    }

    @Suppress("LongParameterList")
    fun computeEditorTriggerMillis(
        selectedPreset: ReminderTimePreset,
        initialEventEpochMillis: Long?,
        customEpochDay: Long,
        customHour: Int,
        customMinute: Int,
        nowMillis: Long,
        zone: ZoneId,
    ): Long {
        val nowZoned = Instant.ofEpochMilli(nowMillis).atZone(zone)
        return when (selectedPreset) {
            ReminderTimePreset.KEEP_CURRENT -> initialEventEpochMillis ?: computeTomorrowNineAmMillis(nowMillis, zone)
            ReminderTimePreset.IN_ONE_HOUR -> nowMillis + ONE_HOUR_MILLIS
            ReminderTimePreset.TONIGHT_8_PM -> {
                val tonight = nowZoned.toLocalDate().atTime(20, 0).atZone(zone)
                if (tonight.toInstant().toEpochMilli() > nowMillis + ONE_MINUTE_MILLIS) {
                    tonight.toInstant().toEpochMilli()
                } else {
                    tonight.plusDays(1).toInstant().toEpochMilli()
                }
            }
            ReminderTimePreset.TOMORROW_9_AM -> computeTomorrowNineAmMillis(nowMillis, zone)
            ReminderTimePreset.CUSTOM ->
                LocalDate
                    .ofEpochDay(customEpochDay)
                    .atTime(LocalTime.of(customHour.coerceIn(0, 23), customMinute.coerceIn(0, 59)))
                    .atZone(zone)
                    .toInstant()
                    .toEpochMilli()
        }
    }

    fun computeTomorrowNineAmMillis(
        nowMillis: Long,
        zone: ZoneId,
    ): Long =
        Instant
            .ofEpochMilli(nowMillis)
            .atZone(zone)
            .toLocalDate()
            .plusDays(1)
            .atTime(9, 0)
            .atZone(zone)
            .toInstant()
            .toEpochMilli()
}
