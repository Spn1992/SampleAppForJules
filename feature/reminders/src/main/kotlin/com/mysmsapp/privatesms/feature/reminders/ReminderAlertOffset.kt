package com.mysmsapp.privatesms.feature.reminders

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import java.util.UUID

/**
 * Built-in lead-time alert offset presets for multi-alert reminders.
 */
enum class ReminderAlertOffsetPreset(
    val offsetMillis: Long,
    @StringRes val labelRes: Int,
    val testTagSuffix: String,
) {
    AT_EVENT(0L, R.string.reminder_alert_offset_at_event, "at_event"),
    FIFTEEN_MINUTES(15L * 60_000L, R.string.reminder_alert_offset_15m, "15m"),
    ONE_HOUR(60L * 60_000L, R.string.reminder_alert_offset_1h, "1h"),
    TWO_HOURS(2L * 60L * 60_000L, R.string.reminder_alert_offset_2h, "2h"),
    ONE_DAY(24L * 60L * 60_000L, R.string.reminder_alert_offset_1d, "1d"),
    ;

    companion object {
        val ALL_OFFSETS_MILLIS: Set<Long> = entries.mapTo(HashSet()) { it.offsetMillis }

        fun fromOffsetMillis(offsetMillis: Long): ReminderAlertOffsetPreset? = entries.firstOrNull { it.offsetMillis == offsetMillis }
    }
}

/**
 * Pure math helpers for normalizing, extracting, and serializing multi-alert reminder offsets.
 */
object ReminderAlertOffsetMath {
    internal const val ONE_MINUTE_MILLIS = 60_000L
    internal const val ONE_HOUR_MILLIS = 60L * ONE_MINUTE_MILLIS
    internal const val ONE_DAY_MILLIS = 24L * ONE_HOUR_MILLIS
    private const val MAX_CUSTOM_OFFSET_MINUTES = 30 * 24 * 60

    fun normalizeOffsets(offsetsMillis: List<Long>): List<Long> =
        offsetsMillis
            .filter { it >= 0L }
            .distinct()
            .sorted()
            .ifEmpty { listOf(0L) }

    fun extractOffsetsFromSchedules(
        eventEpochMillis: Long,
        triggerEpochMillisList: List<Long>,
    ): List<Long> {
        if (eventEpochMillis <= 0L || triggerEpochMillisList.isEmpty()) {
            return listOf(0L)
        }
        return triggerEpochMillisList
            .map { trigger -> (eventEpochMillis - trigger).coerceAtLeast(0L) }
            .distinct()
            .sorted()
            .ifEmpty { listOf(0L) }
    }

    fun computeTriggerEpochMillisList(
        eventEpochMillis: Long,
        offsetsMillis: List<Long>,
    ): List<Long> =
        normalizeOffsets(offsetsMillis)
            .map { offset -> (eventEpochMillis - offset).coerceAtLeast(1L) }
            .distinct()
            .sorted()

    fun deterministicScheduleId(
        reminderId: String,
        triggerEpochMillis: Long,
    ): String =
        UUID
            .nameUUIDFromBytes(
                "privatesms:rem-sched:${reminderId.lowercase()}:$triggerEpochMillis".toByteArray(),
            ).toString()
            .lowercase()

    fun parseCustomOffsetMinutes(rawInput: String): Long? {
        val minutes = rawInput.trim().toIntOrNull() ?: return null
        if (minutes !in 1..MAX_CUSTOM_OFFSET_MINUTES) return null
        return minutes.toLong() * ONE_MINUTE_MILLIS
    }

    fun serializeOffsets(offsetsMillis: List<Long>): String = normalizeOffsets(offsetsMillis).joinToString(",")

    fun deserializeOffsets(serialized: String): List<Long> {
        if (serialized.isBlank()) return listOf(0L)
        return normalizeOffsets(
            serialized
                .split(',')
                .mapNotNull { token -> token.trim().toLongOrNull() },
        )
    }
}

@Composable
internal fun formatAlertOffsetLabel(offsetMillis: Long): String {
    val preset = ReminderAlertOffsetPreset.fromOffsetMillis(offsetMillis)
    if (preset != null) {
        return stringResource(preset.labelRes)
    }
    return when {
        offsetMillis <= 0L -> stringResource(R.string.reminder_alert_offset_at_event)
        offsetMillis % ReminderAlertOffsetMath.ONE_DAY_MILLIS == 0L ->
            stringResource(
                R.string.reminder_alert_offset_custom_days,
                (offsetMillis / ReminderAlertOffsetMath.ONE_DAY_MILLIS).toInt(),
            )
        offsetMillis % ReminderAlertOffsetMath.ONE_HOUR_MILLIS == 0L ->
            stringResource(
                R.string.reminder_alert_offset_custom_hours,
                (offsetMillis / ReminderAlertOffsetMath.ONE_HOUR_MILLIS).toInt(),
            )
        else -> {
            val minutes =
                ((offsetMillis + ReminderAlertOffsetMath.ONE_MINUTE_MILLIS - 1L) / ReminderAlertOffsetMath.ONE_MINUTE_MILLIS)
                    .toInt()
                    .coerceAtLeast(1)
            stringResource(R.string.reminder_alert_offset_custom_minutes, minutes)
        }
    }
}

@Composable
@Suppress("LongMethod")
internal fun ReminderAlertOffsetsSection(
    selectedOffsetsMillis: List<Long>,
    onToggleOffset: (Long) -> Unit,
    onAddCustomOffset: (Long) -> Unit,
) {
    val normalizedSelected = ReminderAlertOffsetMath.normalizeOffsets(selectedOffsetsMillis)
    val customOffsets =
        normalizedSelected.filter { it !in ReminderAlertOffsetPreset.ALL_OFFSETS_MILLIS }
    var showCustomInput by rememberSaveable { mutableStateOf(false) }
    var customMinutesInput by rememberSaveable { mutableStateOf("") }
    var customInputInvalid by rememberSaveable { mutableStateOf(false) }
    val extended = LocalPrivateSmsExtendedColors.current

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("new_reminder_alerts_section"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(R.string.reminder_alerts_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ReminderAlertOffsetPreset.entries.forEach { preset ->
                val isSelected = preset.offsetMillis in normalizedSelected
                PrivateSmsFilterChip(
                    selected = isSelected,
                    onClick = { onToggleOffset(preset.offsetMillis) },
                    label = { Text(stringResource(preset.labelRes)) },
                    modifier = Modifier.testTag("new_reminder_alert_offset_${preset.testTagSuffix}"),
                )
            }
            customOffsets.forEach { customOffset ->
                val label = formatAlertOffsetLabel(customOffset)
                PrivateSmsFilterChip(
                    selected = true,
                    onClick = { onToggleOffset(customOffset) },
                    label = { Text(label) },
                    trailingIcon =
                        if (normalizedSelected.size > 1) {
                            {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription =
                                        stringResource(R.string.reminder_alert_remove_custom_cd, label),
                                )
                            }
                        } else {
                            null
                        },
                    modifier = Modifier.testTag("new_reminder_alert_custom_$customOffset"),
                )
            }
            if (!showCustomInput) {
                OutlinedButton(
                    onClick = {
                        showCustomInput = true
                        customInputInvalid = false
                    },
                    shape = CircleShape,
                    border = BorderStroke(1.dp, extended.controlBorder),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("new_reminder_alert_add_custom_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = null,
                    )
                    Text(stringResource(R.string.reminder_alert_add_custom_cta))
                }
            }
        }
        if (showCustomInput) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PrivateSmsLabeledTextField(
                    value = customMinutesInput,
                    onValueChange = {
                        customMinutesInput = it.filter(Char::isDigit)
                        customInputInvalid = false
                    },
                    label = stringResource(R.string.reminder_alert_custom_minutes_label),
                    placeholder = stringResource(R.string.reminder_alert_custom_minutes_placeholder),
                    errorMessage =
                        if (customInputInvalid) {
                            stringResource(R.string.reminder_alert_custom_minutes_error)
                        } else {
                            null
                        },
                    errorTestTag = "new_reminder_alert_custom_error",
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("new_reminder_alert_custom_minutes_input"),
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = {
                            val parsed = ReminderAlertOffsetMath.parseCustomOffsetMinutes(customMinutesInput)
                            if (parsed == null) {
                                customInputInvalid = true
                            } else {
                                onAddCustomOffset(parsed)
                                customMinutesInput = ""
                                customInputInvalid = false
                                showCustomInput = false
                            }
                        },
                        shape = CircleShape,
                        border = BorderStroke(1.dp, extended.controlBorder),
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("new_reminder_alert_custom_add_confirm"),
                    ) {
                        Text(stringResource(R.string.reminder_alert_custom_add_confirm))
                    }
                    TextButton(
                        onClick = {
                            customMinutesInput = ""
                            customInputInvalid = false
                            showCustomInput = false
                        },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("new_reminder_alert_custom_cancel"),
                    ) {
                        Text(stringResource(R.string.reminder_dialog_cancel))
                    }
                }
            }
        }
    }
}
