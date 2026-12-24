package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

const val DEFAULT_CUSTOM_DATE_TIME_OFFSET_MILLIS: Long = 15L * 60L * 1000L

private const val MIN_HOUR = 0
private const val MAX_HOUR = 23
private const val MIN_MINUTE = 0
private const val MAX_MINUTE = 59

/**
 * Shared Compose state holder for custom date and time selection, delta adjustments,
 * past-time validation, confirm re-validation, and date/time picker modal visibility.
 */
@Stable
class CustomDateTimePickerState(
    initialEpochDay: Long,
    initialHour: Int,
    initialMinute: Int,
    initialValidationNowMillis: Long = 0L,
) {
    var epochDay: Long by mutableLongStateOf(initialEpochDay)
    var hour: Int by mutableIntStateOf(initialHour.coerceIn(MIN_HOUR, MAX_HOUR))
    var minute: Int by mutableIntStateOf(initialMinute.coerceIn(MIN_MINUTE, MAX_MINUTE))
    var showDatePicker: Boolean by mutableStateOf(false)
    var showTimePicker: Boolean by mutableStateOf(false)
    var validationNowMillis: Long by mutableLongStateOf(initialValidationNowMillis)
        private set

    val hasOpenModal: Boolean
        get() = showDatePicker || showTimePicker

    fun targetEpochMillis(zone: ZoneId = ZoneId.systemDefault()): Long =
        LocalDate
            .ofEpochDay(epochDay)
            .atTime(LocalTime.of(hour.coerceIn(MIN_HOUR, MAX_HOUR), minute.coerceIn(MIN_MINUTE, MAX_MINUTE)))
            .atZone(zone)
            .toInstant()
            .toEpochMilli()

    fun isValid(
        nowProvider: () -> Long = System::currentTimeMillis,
        zone: ZoneId = ZoneId.systemDefault(),
        externalValidationNowMillis: Long = 0L,
    ): Boolean {
        val effectiveNowMillis = maxOf(validationNowMillis, externalValidationNowMillis, nowProvider())
        return targetEpochMillis(zone) > effectiveNowMillis
    }

    fun adjustDelta(
        deltaDays: Long,
        deltaMinutes: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ) {
        if (deltaDays != 0L) {
            epochDay += deltaDays
        }
        if (deltaMinutes != 0L) {
            val adjusted =
                DateTimePickerMath.adjustMinutes(
                    epochDay = epochDay,
                    hour = hour,
                    minute = minute,
                    deltaMinutes = deltaMinutes.toInt(),
                    zoneId = zone,
                )
            epochDay = adjusted.epochDay
            hour = adjusted.hour
            minute = adjusted.minute
        }
    }

    /**
     * Re-validates the current target timestamp against a fresh [nowProvider] call, updating
     * [validationNowMillis] so the UI reflects elapsed time. Invokes [onConfirmed] with
     * `(targetEpochMillis, confirmNowMillis)` and returns `true` when the target remains in
     * the future; otherwise returns `false`.
     */
    fun confirmIfValid(
        zone: ZoneId = ZoneId.systemDefault(),
        nowProvider: () -> Long = System::currentTimeMillis,
        externalValidationNowMillis: Long = 0L,
        onConfirmed: (targetEpochMillis: Long, confirmNowMillis: Long) -> Unit = { _, _ -> },
    ): Boolean {
        val confirmNowMillis = maxOf(validationNowMillis, externalValidationNowMillis, nowProvider())
        validationNowMillis = confirmNowMillis
        val targetMillis = targetEpochMillis(zone)
        return if (targetMillis > confirmNowMillis) {
            onConfirmed(targetMillis, confirmNowMillis)
            true
        } else {
            false
        }
    }

    companion object {
        fun saver(initialValidationNowMillis: Long): Saver<CustomDateTimePickerState, Any> =
            listSaver(
                save = { listOf(it.epochDay, it.hour, it.minute) },
                restore = { saved ->
                    CustomDateTimePickerState(
                        initialEpochDay = saved[0] as Long,
                        initialHour = saved[1] as Int,
                        initialMinute = saved[2] as Int,
                        initialValidationNowMillis = initialValidationNowMillis,
                    )
                },
            )
    }
}

/**
 * Remembers a saveable [CustomDateTimePickerState] keyed on [key], initialized from
 * [initialSeedEpochMillis] when provided or from `nowProvider() + defaultOffsetMillis`.
 */
@Composable
fun rememberCustomDateTimePickerState(
    key: Any? = Unit,
    initialSeedEpochMillis: Long? = null,
    defaultOffsetMillis: Long = DEFAULT_CUSTOM_DATE_TIME_OFFSET_MILLIS,
    nowProvider: () -> Long = System::currentTimeMillis,
    zone: ZoneId = remember { ZoneId.systemDefault() },
): CustomDateTimePickerState {
    val initialNowMillis = remember { nowProvider() }
    val initialZoned =
        remember(key, initialSeedEpochMillis, defaultOffsetMillis, initialNowMillis, zone) {
            val seedMillis = initialSeedEpochMillis ?: (initialNowMillis + defaultOffsetMillis)
            Instant.ofEpochMilli(seedMillis).atZone(zone)
        }
    return rememberSaveable(
        key,
        saver = CustomDateTimePickerState.saver(initialValidationNowMillis = initialNowMillis),
    ) {
        CustomDateTimePickerState(
            initialEpochDay = initialZoned.toLocalDate().toEpochDay(),
            initialHour = initialZoned.hour,
            initialMinute = initialZoned.minute,
            initialValidationNowMillis = initialNowMillis,
        )
    }
}
