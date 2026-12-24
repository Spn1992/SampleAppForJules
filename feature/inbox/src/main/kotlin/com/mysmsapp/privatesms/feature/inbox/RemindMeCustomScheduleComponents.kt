package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.DateTimeDeltaAdjusterControls
import com.mysmsapp.privatesms.core.designsystem.component.DateTimeDeltaAdjusterTestTags
import com.mysmsapp.privatesms.core.designsystem.component.DateTimePickerMath
import com.mysmsapp.privatesms.core.designsystem.component.MySmsDatePickerModal
import com.mysmsapp.privatesms.core.designsystem.component.MySmsTimePickerModal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

internal const val REMIND_ME_NOTE_MAX_LENGTH = 120
private const val REMIND_ME_CUSTOM_DEFAULT_OFFSET_MILLIS = 15L * 60L * 1000L

data class RemindMeScheduleRequest(
    val preset: RemindMePreset? = null,
    val customTargetEpochMillis: Long? = null,
    val customNote: String? = null,
) {
    init {
        require((preset != null) != (customTargetEpochMillis != null)) {
            "Provide either preset or customTargetEpochMillis"
        }
    }

    companion object {
        fun forPreset(
            preset: RemindMePreset,
            customNote: String? = null,
        ): RemindMeScheduleRequest =
            RemindMeScheduleRequest(
                preset = preset,
                customTargetEpochMillis = null,
                customNote = customNote,
            )

        fun forCustomTime(
            targetEpochMillis: Long,
            customNote: String? = null,
        ): RemindMeScheduleRequest =
            RemindMeScheduleRequest(
                preset = null,
                customTargetEpochMillis = targetEpochMillis,
                customNote = customNote,
            )
    }
}

internal fun sanitizeRemindMeNote(rawNote: String?): String? =
    rawNote
        ?.replace('\r', ' ')
        ?.replace('\n', ' ')
        ?.trim()
        ?.take(REMIND_ME_NOTE_MAX_LENGTH)
        ?.trimEnd()
        ?.takeIf { it.isNotEmpty() }

internal fun resolveRemindMeTargetEpochMillis(
    request: RemindMeScheduleRequest,
    nowMillis: Long = System.currentTimeMillis(),
    zoneId: ZoneId = ZoneId.systemDefault(),
): Long? =
    when {
        request.customTargetEpochMillis != null -> request.customTargetEpochMillis
        request.preset != null -> computeRemindMeEpochMillis(request.preset, nowMillis, zoneId)
        else -> null
    }

internal val RemindMeDateTimeDeltaAdjusterTestTags =
    DateTimeDeltaAdjusterTestTags(
        pickDateButton = "remind_me_pick_date_button",
        pickTimeButton = "remind_me_pick_time_button",
        minusDayButton = "remind_me_custom_minus_1d",
        plusDayButton = "remind_me_custom_plus_1d",
        minusHourButton = "remind_me_custom_minus_1h",
        plusHourButton = "remind_me_custom_plus_1h",
        minus15MinButton = "remind_me_custom_minus_15m",
        plus15MinButton = "remind_me_custom_plus_15m",
        minus1MinButton = "remind_me_custom_minus_1m",
        plus1MinButton = "remind_me_custom_plus_1m",
    )

@Composable
internal fun RemindMeCustomPickerSection(
    nowProvider: () -> Long,
    onConfirmEpochMillis: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val initialNowMillis = remember { nowProvider() }
    var validationNowMillis by remember { mutableLongStateOf(initialNowMillis) }
    val zone = remember { ZoneId.systemDefault() }
    val initialCustomZoned =
        remember(initialNowMillis, zone) {
            Instant
                .ofEpochMilli(initialNowMillis + REMIND_ME_CUSTOM_DEFAULT_OFFSET_MILLIS)
                .atZone(zone)
        }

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
            formatScheduleTargetTime(customTargetMillis, zone)
        }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        DateTimeDeltaAdjusterControls(
            onOpenDatePicker = { showDatePicker = true },
            onOpenTimePicker = { showTimePicker = true },
            onAdjustDelta = { deltaDays, deltaMinutes ->
                if (deltaDays != 0L) {
                    customEpochDay += deltaDays
                } else {
                    val adjusted =
                        DateTimePickerMath.adjustMinutes(
                            epochDay = customEpochDay,
                            hour = customHour,
                            minute = customMinute,
                            deltaMinutes = deltaMinutes.toInt(),
                        )
                    customEpochDay = adjusted.epochDay
                    customHour = adjusted.hour
                    customMinute = adjusted.minute
                }
            },
            testTags = RemindMeDateTimeDeltaAdjusterTestTags,
        )
        AccessibleInlineStatusText(
            text = stringResource(R.string.inbox_remind_me_custom_preview_format, formattedCustom),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("remind_me_custom_preview"),
        )
        if (!isCustomValid) {
            Text(
                text = stringResource(R.string.inbox_remind_me_past_time_error),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier =
                    Modifier
                        .semantics { liveRegion = LiveRegionMode.Assertive }
                        .testTag("remind_me_custom_past_error"),
            )
        }
        Button(
            onClick = {
                val confirmNowMillis = nowProvider()
                validationNowMillis = confirmNowMillis
                if (customTargetMillis > confirmNowMillis) {
                    onConfirmEpochMillis(customTargetMillis)
                }
            },
            enabled = isCustomValid,
            shape = CircleShape,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("remind_me_custom_confirm_button"),
        ) {
            Text(text = stringResource(R.string.inbox_remind_me_custom_confirm))
        }
    }

    if (showDatePicker) {
        MySmsDatePickerModal(
            initialEpochDay = customEpochDay,
            onDismiss = { showDatePicker = false },
            onConfirmEpochDay = { newDay ->
                customEpochDay = newDay
                showDatePicker = false
            },
            dialogTestTag = "remind_me_date_picker_dialog",
            confirmTestTag = "remind_me_date_picker_confirm",
        )
    }

    if (showTimePicker) {
        MySmsTimePickerModal(
            initialHour = customHour,
            initialMinute = customMinute,
            onDismiss = { showTimePicker = false },
            onConfirmTime = { hour, minute ->
                customHour = hour
                customMinute = minute
                showTimePicker = false
            },
            modalTestTag = "remind_me_time_picker_modal",
            confirmTestTag = "remind_me_time_picker_confirm",
        )
    }
}
