@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.reminders

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.ReminderType
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

internal enum class ReminderTimePreset(
    val label: String,
    @StringRes val labelRes: Int,
) {
    KEEP_CURRENT("Current time", R.string.reminder_preset_keep_current),
    IN_ONE_HOUR("In 1 hour", R.string.reminder_preset_in_one_hour),
    TONIGHT_8_PM("Tonight, 8:00 PM", R.string.reminder_preset_tonight_8_pm),
    TOMORROW_9_AM("Tomorrow, 9:00 AM", R.string.reminder_preset_tomorrow_9_am),
    CUSTOM("Custom", R.string.reminder_preset_custom),
}

internal enum class SnoozeDurationOption(
    val label: String,
    @StringRes val labelRes: Int,
    val testTagSuffix: String,
    val durationMillis: Long?,
) {
    FIFTEEN_MINUTES("15 minutes", R.string.reminder_snooze_15m, "15m", 15L * 60_000L),
    ONE_HOUR("1 hour", R.string.reminder_snooze_1h, "1h", 60L * 60_000L),
    THREE_HOURS("3 hours", R.string.reminder_snooze_3h, "3h", 3L * 60L * 60_000L),
    TOMORROW_9_AM("Tomorrow, 9:00 AM", R.string.reminder_snooze_tomorrow_9am, "tomorrow_9am", null),
    CUSTOM("Custom time", R.string.reminder_snooze_custom, "custom", null),
}

private const val TRIGGER_TIME_PATTERN = "EEE, MMM d · h:mm a"

private val REMINDER_TRIGGER_TIME_FORMATTERS = ConcurrentHashMap<Locale, DateTimeFormatter>()

internal fun reminderTriggerTimeFormatter(locale: Locale = Locale.getDefault()): DateTimeFormatter =
    REMINDER_TRIGGER_TIME_FORMATTERS.computeIfAbsent(locale) {
        DateTimeFormatter.ofPattern(TRIGGER_TIME_PATTERN, it)
    }

internal fun formatReminderTriggerTimestamp(
    epochMillis: Long,
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String =
    Instant
        .ofEpochMilli(epochMillis)
        .atZone(zone)
        .format(reminderTriggerTimeFormatter(locale))

private const val ONE_HOUR_MILLIS = 3_600_000L
private const val ONE_MINUTE_MILLIS = 60_000L
private const val FIFTEEN_MINUTES_MILLIS = 15L * 60_000L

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
    ReminderEditorBottomSheet(
        sheetTitle = sheetTitle,
        initialTitle = initialTitle,
        initialType = initialType,
        initialEventEpochMillis = initialEventEpochMillis,
        initialRecurrenceRule = null,
        nowProvider = nowProvider,
        onDismiss = onDismiss,
        onSave = { title, type, triggerMillis, _ -> onSave(title, type, triggerMillis) },
    )
}

@Composable
internal fun ReminderEditorBottomSheet(
    sheetTitle: String,
    initialTitle: String,
    initialType: ReminderType,
    initialEventEpochMillis: Long? = null,
    initialRecurrenceRule: String? = null,
    nowProvider: () -> Long = System::currentTimeMillis,
    onDismiss: () -> Unit,
    onSave: (String, ReminderType, Long, String?) -> Unit,
) {
    ReminderEditorBottomSheet(
        sheetTitle = sheetTitle,
        initialTitle = initialTitle,
        initialType = initialType,
        initialEventEpochMillis = initialEventEpochMillis,
        initialRecurrenceRule = initialRecurrenceRule,
        initialAlertOffsetsMillis = listOf(0L),
        nowProvider = nowProvider,
        onDismiss = onDismiss,
        onSave = { title, type, triggerMillis, recurrenceRule, _ ->
            onSave(title, type, triggerMillis, recurrenceRule)
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Suppress("LongMethod", "CyclomaticComplexMethod", "LongParameterList")
@Composable
internal fun ReminderEditorBottomSheet(
    sheetTitle: String,
    initialTitle: String,
    initialType: ReminderType,
    initialEventEpochMillis: Long? = null,
    initialRecurrenceRule: String? = null,
    initialAlertOffsetsMillis: List<Long> = listOf(0L),
    nowProvider: () -> Long = System::currentTimeMillis,
    onDismiss: () -> Unit,
    onSave: (String, ReminderType, Long, String?, List<Long>) -> Unit,
) {
    val hasExistingTimestamp = initialEventEpochMillis != null && initialEventEpochMillis > 0L
    val normalizedInitialRecurrence =
        remember(initialRecurrenceRule) { ReminderRecurrencePreset.normalizeRule(initialRecurrenceRule) }
    val initialRecurrencePreset =
        remember(normalizedInitialRecurrence) { ReminderRecurrencePreset.fromRecurrenceRule(normalizedInitialRecurrence) }
    val normalizedInitialAlertsKey =
        remember(initialAlertOffsetsMillis) { ReminderAlertOffsetMath.serializeOffsets(initialAlertOffsetsMillis) }
    val initialNowMillis = remember { nowProvider() }
    var validationNowMillis by remember { mutableLongStateOf(initialNowMillis) }
    val zone = remember { ZoneId.systemDefault() }
    val initialCustomZoned =
        remember(initialEventEpochMillis, initialNowMillis) {
            val seedMillis =
                if (hasExistingTimestamp) {
                    initialEventEpochMillis!!
                } else {
                    ReminderScheduleMath.computeTomorrowNineAmMillis(initialNowMillis, zone)
                }
            Instant.ofEpochMilli(seedMillis).atZone(zone)
        }

    var titleInput by rememberSaveable(initialTitle, initialEventEpochMillis) { mutableStateOf(initialTitle) }
    var titleDirty by rememberSaveable(initialTitle, initialEventEpochMillis) { mutableStateOf(false) }
    var submitAttempted by rememberSaveable(initialTitle, initialEventEpochMillis) { mutableStateOf(false) }
    var selectedTypeName by rememberSaveable(initialType, initialEventEpochMillis) { mutableStateOf(initialType.name) }
    var selectedPresetName by rememberSaveable(initialEventEpochMillis) {
        mutableStateOf(
            if (hasExistingTimestamp) ReminderTimePreset.KEEP_CURRENT.name else ReminderTimePreset.TOMORROW_9_AM.name,
        )
    }
    var selectedRecurrenceName by rememberSaveable(normalizedInitialRecurrence, initialEventEpochMillis) {
        mutableStateOf(initialRecurrencePreset?.name)
    }
    var serializedAlertOffsets by rememberSaveable(normalizedInitialAlertsKey, initialEventEpochMillis) {
        mutableStateOf(normalizedInitialAlertsKey)
    }
    var customEpochDay by rememberSaveable(initialEventEpochMillis) {
        mutableLongStateOf(initialCustomZoned.toLocalDate().toEpochDay())
    }
    var customHour by rememberSaveable(initialEventEpochMillis) { mutableIntStateOf(initialCustomZoned.hour) }
    var customMinute by rememberSaveable(initialEventEpochMillis) { mutableIntStateOf(initialCustomZoned.minute) }
    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }

    val selectedAlertOffsetsMillis =
        remember(serializedAlertOffsets) {
            ReminderAlertOffsetMath.deserializeOffsets(serializedAlertOffsets)
        }

    val selectedType = runCatching { ReminderType.valueOf(selectedTypeName) }.getOrDefault(ReminderType.CUSTOM)
    val selectedPreset =
        runCatching { ReminderTimePreset.valueOf(selectedPresetName) }
            .getOrDefault(if (hasExistingTimestamp) ReminderTimePreset.KEEP_CURRENT else ReminderTimePreset.TOMORROW_9_AM)
    val selectedRecurrencePreset =
        selectedRecurrenceName?.let { name ->
            runCatching { ReminderRecurrencePreset.valueOf(name) }.getOrNull()
        }
    val resolvedRecurrenceRule =
        if (selectedRecurrencePreset != null) {
            selectedRecurrencePreset.rrule
        } else {
            normalizedInitialRecurrence
        }
    val availablePresets =
        remember(hasExistingTimestamp) {
            if (hasExistingTimestamp) {
                ReminderTimePreset.entries
            } else {
                ReminderTimePreset.entries.filter { it != ReminderTimePreset.KEEP_CURRENT }
            }
        }

    val effectiveNowMillis = maxOf(validationNowMillis, nowProvider())
    val triggerMillis =
        ReminderScheduleMath.computeEditorTriggerMillis(
            selectedPreset = selectedPreset,
            initialEventEpochMillis = initialEventEpochMillis,
            customEpochDay = customEpochDay,
            customHour = customHour,
            customMinute = customMinute,
            nowMillis = effectiveNowMillis,
            zone = zone,
        )
    val resolvedAlertTriggers =
        remember(triggerMillis, selectedAlertOffsetsMillis) {
            ReminderAlertOffsetMath.computeTriggerEpochMillisList(triggerMillis, selectedAlertOffsetsMillis)
        }
    val upcomingAlertTriggers =
        remember(resolvedAlertTriggers, effectiveNowMillis) {
            resolvedAlertTriggers.filter { it > effectiveNowMillis }
        }
    val pastAlertCount = resolvedAlertTriggers.size - upcomingAlertTriggers.size
    val hasFutureAlertTrigger = upcomingAlertTriggers.isNotEmpty()
    val isPreservingExistingTimestamp = selectedPreset == ReminderTimePreset.KEEP_CURRENT && hasExistingTimestamp
    val alertsUnchanged = serializedAlertOffsets == normalizedInitialAlertsKey
    val isTimestampValid =
        (isPreservingExistingTimestamp && alertsUnchanged) ||
            (triggerMillis > effectiveNowMillis && hasFutureAlertTrigger)

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        testTag = "new_reminder_sheet",
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SheetHeaderRow(title = sheetTitle, closeTestTag = "new_reminder_close_button", onDismiss = onDismiss)

            val showTitleError = (titleDirty || submitAttempted) && titleInput.isBlank()
            val titleErrorMessage =
                if (showTitleError) {
                    stringResource(R.string.reminder_sheet_title_required_error)
                } else {
                    null
                }
            PrivateSmsLabeledTextField(
                value = titleInput,
                onValueChange = {
                    titleInput = it
                    titleDirty = true
                },
                label = stringResource(R.string.reminder_sheet_title_label),
                placeholder = stringResource(R.string.reminder_sheet_title_placeholder),
                errorMessage = titleErrorMessage,
                errorTestTag = "new_reminder_title_error",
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

            ReminderRecurrenceChipRow(
                selectedPreset = selectedRecurrencePreset,
                onSelectPreset = { selectedRecurrenceName = it.name },
            )

            ReminderAlertOffsetsSection(
                selectedOffsetsMillis = selectedAlertOffsetsMillis,
                onToggleOffset = { offsetMillis ->
                    val current = ReminderAlertOffsetMath.deserializeOffsets(serializedAlertOffsets)
                    val updated =
                        if (offsetMillis in current) {
                            if (current.size > 1) current - offsetMillis else current
                        } else {
                            current + offsetMillis
                        }
                    serializedAlertOffsets = ReminderAlertOffsetMath.serializeOffsets(updated)
                },
                onAddCustomOffset = { customOffsetMillis ->
                    val current = ReminderAlertOffsetMath.deserializeOffsets(serializedAlertOffsets)
                    serializedAlertOffsets =
                        ReminderAlertOffsetMath.serializeOffsets(current + customOffsetMillis)
                },
            )

            val nextUpcomingAlertFormatted =
                remember(upcomingAlertTriggers, zone) {
                    upcomingAlertTriggers.firstOrNull()?.let { formatReminderTriggerTimestamp(it, zone) }
                }
            val previewText =
                when {
                    nextUpcomingAlertFormatted == null ->
                        stringResource(R.string.reminder_sheet_all_alerts_past_preview)
                    upcomingAlertTriggers.size > 1 && pastAlertCount > 0 ->
                        stringResource(
                            R.string.reminder_sheet_multi_upcoming_with_past_format,
                            upcomingAlertTriggers.size,
                            nextUpcomingAlertFormatted,
                            pastAlertCount,
                        )
                    upcomingAlertTriggers.size > 1 ->
                        stringResource(
                            R.string.reminder_sheet_multi_alerts_format,
                            upcomingAlertTriggers.size,
                            nextUpcomingAlertFormatted,
                        )
                    pastAlertCount > 0 ->
                        stringResource(
                            R.string.reminder_sheet_single_upcoming_with_past_format,
                            nextUpcomingAlertFormatted,
                            pastAlertCount,
                        )
                    else ->
                        stringResource(R.string.reminder_sheet_rings_at_format, nextUpcomingAlertFormatted)
                }
            Text(
                text = previewText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("new_reminder_trigger_preview"),
            )

            if (!isTimestampValid) {
                Text(
                    text = stringResource(R.string.reminder_sheet_past_time_error),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier =
                        Modifier
                            .semantics { liveRegion = LiveRegionMode.Assertive }
                            .testTag("new_reminder_past_time_error"),
                )
            }

            Button(
                onClick = {
                    submitAttempted = true
                    if (titleInput.isBlank()) return@Button
                    val saveNowMillis = nowProvider()
                    validationNowMillis = saveNowMillis
                    val resolvedTriggerMillis =
                        ReminderScheduleMath.computeEditorTriggerMillis(
                            selectedPreset = selectedPreset,
                            initialEventEpochMillis = initialEventEpochMillis,
                            customEpochDay = customEpochDay,
                            customHour = customHour,
                            customMinute = customMinute,
                            nowMillis = saveNowMillis,
                            zone = zone,
                        )
                    val preserveExisting = isPreservingExistingTimestamp && alertsUnchanged
                    val saveAlertTriggers =
                        ReminderAlertOffsetMath.computeTriggerEpochMillisList(
                            eventEpochMillis = resolvedTriggerMillis,
                            offsetsMillis = selectedAlertOffsetsMillis,
                        )
                    val hasFutureSaveTrigger =
                        resolvedTriggerMillis > saveNowMillis && saveAlertTriggers.any { it > saveNowMillis }
                    if (preserveExisting || hasFutureSaveTrigger) {
                        onSave(
                            titleInput.trim(),
                            selectedType,
                            resolvedTriggerMillis,
                            resolvedRecurrenceRule,
                            selectedAlertOffsetsMillis,
                        )
                    }
                },
                enabled = isTimestampValid,
                shape = CircleShape,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("new_reminder_save_button"),
            ) {
                Text(stringResource(R.string.reminder_sheet_save_cta))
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SnoozeDurationBottomSheet(
    reminderTitle: String,
    nowProvider: () -> Long = System::currentTimeMillis,
    onDismiss: () -> Unit,
    onSelectSnooze: (durationMillis: Long, summaryLabel: String) -> Unit,
) {
    val initialNowMillis = remember { nowProvider() }
    var validationNowMillis by remember { mutableLongStateOf(initialNowMillis) }
    val zone = remember { ZoneId.systemDefault() }
    val initialCustomZoned =
        remember(initialNowMillis) {
            Instant.ofEpochMilli(initialNowMillis + FIFTEEN_MINUTES_MILLIS).atZone(zone)
        }

    var showCustomPicker by rememberSaveable { mutableStateOf(false) }
    var customEpochDay by rememberSaveable { mutableLongStateOf(initialCustomZoned.toLocalDate().toEpochDay()) }
    var customHour by rememberSaveable { mutableIntStateOf(initialCustomZoned.hour) }
    var customMinute by rememberSaveable { mutableIntStateOf(initialCustomZoned.minute) }
    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }

    val effectiveNowMillis = maxOf(validationNowMillis, nowProvider())
    val customTargetMillis =
        LocalDate
            .ofEpochDay(customEpochDay)
            .atTime(LocalTime.of(customHour.coerceIn(0, 23), customMinute.coerceIn(0, 59)))
            .atZone(zone)
            .toInstant()
            .toEpochMilli()
    val isCustomValid = customTargetMillis > effectiveNowMillis
    val formattedCustom =
        remember(customTargetMillis, zone) {
            formatReminderTriggerTimestamp(customTargetMillis, zone)
        }

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        testTag = "snooze_duration_sheet",
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SheetHeaderRow(
                title = stringResource(R.string.reminder_snooze_title),
                closeTestTag = "snooze_sheet_close_button",
                onDismiss = onDismiss,
            )
            Text(
                text = reminderTitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            val extended = LocalPrivateSmsExtendedColors.current
            SnoozeDurationOption.entries.forEach { option ->
                val optionLabel = stringResource(option.labelRes)
                OutlinedButton(
                    onClick = {
                        when (option) {
                            SnoozeDurationOption.CUSTOM -> showCustomPicker = !showCustomPicker
                            SnoozeDurationOption.TOMORROW_9_AM -> {
                                val nowMillis = nowProvider()
                                val target = ReminderScheduleMath.computeTomorrowNineAmMillis(nowMillis, zone)
                                val duration = (target - nowMillis).coerceAtLeast(ONE_MINUTE_MILLIS)
                                onSelectSnooze(duration, optionLabel)
                            }
                            else -> onSelectSnooze(option.durationMillis ?: ONE_HOUR_MILLIS, optionLabel)
                        }
                    },
                    shape = CircleShape,
                    border = BorderStroke(1.dp, extended.controlBorder),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("snooze_option_${option.testTagSuffix}"),
                ) {
                    Text(optionLabel, style = MaterialTheme.typography.labelLarge)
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
                    text = stringResource(R.string.reminder_snooze_until_format, formattedCustom),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("snooze_custom_preview"),
                )
                if (!isCustomValid) {
                    Text(
                        text = stringResource(R.string.reminder_snooze_past_error),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier =
                            Modifier
                                .semantics { liveRegion = LiveRegionMode.Assertive }
                                .testTag("snooze_custom_past_error"),
                    )
                }
                Button(
                    onClick = {
                        val nowMillis = nowProvider()
                        validationNowMillis = nowMillis
                        if (customTargetMillis > nowMillis) {
                            val duration = (customTargetMillis - nowMillis).coerceAtLeast(ONE_MINUTE_MILLIS)
                            onSelectSnooze(duration, formattedCustom)
                        }
                    },
                    enabled = isCustomValid,
                    shape = CircleShape,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("snooze_custom_confirm_button"),
                ) {
                    Text(stringResource(R.string.reminder_snooze_custom_confirm))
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
                contentDescription = stringResource(R.string.reminder_sheet_close_cd_format, title),
            )
        }
    }
}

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
            ReminderType.CUSTOM to R.string.reminder_type_custom,
            ReminderType.BILL to R.string.reminder_type_bill,
            ReminderType.TRAVEL to R.string.reminder_type_travel,
            ReminderType.APPOINTMENT to R.string.reminder_type_appointment,
        ).forEach { (type, labelRes) ->
            val selected = selectedType == type
            ReminderOptionFilterChip(
                selected = selected,
                onClick = { onSelectType(type) },
                label = stringResource(labelRes),
                testTag = "new_reminder_type_${type.name}",
            )
        }
    }
}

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
            val selected = selectedPreset == preset
            ReminderOptionFilterChip(
                selected = selected,
                onClick = { onSelectPreset(preset) },
                label = stringResource(preset.labelRes),
                testTag = "new_reminder_preset_${preset.name}",
            )
        }
    }
}

@Composable
private fun CustomDateTimeControls(
    customEpochDay: Long,
    customHour: Int,
    customMinute: Int,
    onUpdateDateTime: (epochDay: Long, hour: Int, minute: Int) -> Unit,
    onOpenDatePicker: () -> Unit,
    onOpenTimePicker: () -> Unit,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    val buttonBorder = BorderStroke(1.dp, extended.controlBorder)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onOpenDatePicker,
                border = buttonBorder,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("reminder_pick_date_button"),
            ) {
                Text(stringResource(R.string.reminder_pick_date))
            }
            OutlinedButton(
                onClick = onOpenTimePicker,
                border = buttonBorder,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("reminder_pick_time_button"),
            ) {
                Text(stringResource(R.string.reminder_pick_time))
            }
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = { onUpdateDateTime(customEpochDay - 1L, customHour, customMinute) },
                border = buttonBorder,
                modifier = Modifier.heightIn(min = 48.dp).testTag("reminder_custom_minus_1d"),
            ) { Text(stringResource(R.string.reminder_adjust_minus_1d)) }
            OutlinedButton(
                onClick = { onUpdateDateTime(customEpochDay + 1L, customHour, customMinute) },
                border = buttonBorder,
                modifier = Modifier.heightIn(min = 48.dp).testTag("reminder_custom_plus_1d"),
            ) { Text(stringResource(R.string.reminder_adjust_plus_1d)) }
            OutlinedButton(
                onClick = { ReminderScheduleMath.adjustMinutes(customEpochDay, customHour, customMinute, -60, onUpdateDateTime) },
                border = buttonBorder,
                modifier = Modifier.heightIn(min = 48.dp).testTag("reminder_custom_minus_1h"),
            ) { Text(stringResource(R.string.reminder_adjust_minus_1h)) }
            OutlinedButton(
                onClick = { ReminderScheduleMath.adjustMinutes(customEpochDay, customHour, customMinute, 60, onUpdateDateTime) },
                border = buttonBorder,
                modifier = Modifier.heightIn(min = 48.dp).testTag("reminder_custom_plus_1h"),
            ) { Text(stringResource(R.string.reminder_adjust_plus_1h)) }
            OutlinedButton(
                onClick = { ReminderScheduleMath.adjustMinutes(customEpochDay, customHour, customMinute, -15, onUpdateDateTime) },
                border = buttonBorder,
                modifier = Modifier.heightIn(min = 48.dp).testTag("reminder_custom_minus_15m"),
            ) { Text(stringResource(R.string.reminder_adjust_minus_15m)) }
            OutlinedButton(
                onClick = { ReminderScheduleMath.adjustMinutes(customEpochDay, customHour, customMinute, 15, onUpdateDateTime) },
                border = buttonBorder,
                modifier = Modifier.heightIn(min = 48.dp).testTag("reminder_custom_plus_15m"),
            ) { Text(stringResource(R.string.reminder_adjust_plus_15m)) }
            OutlinedButton(
                onClick = { ReminderScheduleMath.adjustMinutes(customEpochDay, customHour, customMinute, -1, onUpdateDateTime) },
                border = buttonBorder,
                modifier = Modifier.heightIn(min = 48.dp).testTag("reminder_custom_minus_1m"),
            ) { Text(stringResource(R.string.reminder_adjust_minus_1m)) }
            OutlinedButton(
                onClick = { ReminderScheduleMath.adjustMinutes(customEpochDay, customHour, customMinute, 1, onUpdateDateTime) },
                border = buttonBorder,
                modifier = Modifier.heightIn(min = 48.dp).testTag("reminder_custom_plus_1m"),
            ) { Text(stringResource(R.string.reminder_adjust_plus_1m)) }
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
                Text(stringResource(R.string.reminder_dialog_ok))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.reminder_dialog_cancel))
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
    MySmsModalDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        testTag = "reminder_time_picker_modal",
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
                text = stringResource(R.string.reminder_select_time),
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
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.reminder_dialog_cancel))
                }
                TextButton(
                    onClick = { onConfirmTime(timePickerState.hour, timePickerState.minute) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("reminder_time_picker_confirm"),
                ) {
                    Text(stringResource(R.string.reminder_dialog_ok))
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
