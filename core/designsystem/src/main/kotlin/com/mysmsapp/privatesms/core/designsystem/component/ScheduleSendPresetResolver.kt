package com.mysmsapp.privatesms.core.designsystem.component

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import com.mysmsapp.privatesms.core.designsystem.R
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

@Immutable
data class ResolvedSchedulePreset(
    val preset: ScheduleSendPreset,
    @param:StringRes val labelRes: Int,
    val formattedTime: String,
    val epochMillis: Long,
    val isRolledOver: Boolean,
)

/**
 * Single source of truth for Schedule Send quick presets, cutoff rollover, and locale/clock-aware
 * time formatting across Compose, Inbox, and Scheduler surfaces.
 */
object ScheduleSendPresetResolver {
    const val LATER_TODAY_HOUR: Int = 18
    const val LATER_TODAY_MINUTE: Int = 0
    const val TOMORROW_MORNING_HOUR: Int = 8
    const val TOMORROW_MORNING_MINUTE: Int = 0

    private const val PATTERN_12H = "h:mm a"
    private const val PATTERN_24H = "HH:mm"
    private val formatters = ConcurrentHashMap<Pair<Locale, Boolean>, DateTimeFormatter>()

    fun formatPresetTime(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
        is24Hour: Boolean = false,
    ): String {
        val formatter =
            formatters.computeIfAbsent(locale to is24Hour) { (loc, use24h) ->
                DateTimeFormatter.ofPattern(if (use24h) PATTERN_24H else PATTERN_12H, loc)
            }
        return Instant.ofEpochMilli(epochMillis).atZone(zoneId).format(formatter)
    }

    @Suppress("LongParameterList")
    fun resolvePreset(
        preset: ScheduleSendPreset,
        nowEpochMillis: Long = System.currentTimeMillis(),
        customEpochMillis: Long? = null,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
        is24Hour: Boolean = false,
    ): ResolvedSchedulePreset {
        val nowZdt = Instant.ofEpochMilli(nowEpochMillis).atZone(zoneId)
        return when (preset) {
            ScheduleSendPreset.LATER_TODAY -> resolveLaterTodayPreset(nowZdt, zoneId, locale, is24Hour)
            ScheduleSendPreset.TOMORROW_MORNING -> resolveTomorrowMorningPreset(nowZdt, zoneId, locale, is24Hour)
            ScheduleSendPreset.CUSTOM -> {
                val epochMillis =
                    ScheduleSendTimeCalculator.computePresetEpochMillis(
                        preset = ScheduleSendPreset.CUSTOM,
                        nowEpochMillis = nowEpochMillis,
                        customEpochMillis = customEpochMillis,
                        zoneId = zoneId,
                    )
                ResolvedSchedulePreset(
                    preset = ScheduleSendPreset.CUSTOM,
                    labelRes = R.string.schedule_send_pick_date_time,
                    formattedTime = "",
                    epochMillis = epochMillis,
                    isRolledOver = false,
                )
            }
        }
    }

    private fun resolveLaterTodayPreset(
        nowZdt: java.time.ZonedDateTime,
        zoneId: ZoneId,
        locale: Locale,
        is24Hour: Boolean,
    ): ResolvedSchedulePreset {
        val todayTarget = nowZdt.toLocalDate().atTime(LocalTime.of(LATER_TODAY_HOUR, LATER_TODAY_MINUTE)).atZone(zoneId)
        val isRolledOver = !todayTarget.isAfter(nowZdt.plusMinutes(1))
        val target =
            if (isRolledOver) {
                nowZdt
                    .toLocalDate()
                    .plusDays(1)
                    .atTime(LocalTime.of(LATER_TODAY_HOUR, LATER_TODAY_MINUTE))
                    .atZone(zoneId)
            } else {
                todayTarget
            }
        val epochMillis = target.toInstant().toEpochMilli()
        return ResolvedSchedulePreset(
            preset = ScheduleSendPreset.LATER_TODAY,
            labelRes = if (isRolledOver) R.string.schedule_send_preset_tomorrow_evening else R.string.schedule_send_preset_later_today,
            formattedTime = formatPresetTime(epochMillis, zoneId, locale, is24Hour),
            epochMillis = epochMillis,
            isRolledOver = isRolledOver,
        )
    }

    private fun resolveTomorrowMorningPreset(
        nowZdt: java.time.ZonedDateTime,
        zoneId: ZoneId,
        locale: Locale,
        is24Hour: Boolean,
    ): ResolvedSchedulePreset {
        val epochMillis =
            nowZdt
                .toLocalDate()
                .plusDays(1)
                .atTime(LocalTime.of(TOMORROW_MORNING_HOUR, TOMORROW_MORNING_MINUTE))
                .atZone(zoneId)
                .toInstant()
                .toEpochMilli()
        return ResolvedSchedulePreset(
            preset = ScheduleSendPreset.TOMORROW_MORNING,
            labelRes = R.string.schedule_send_preset_tomorrow_morning,
            formattedTime = formatPresetTime(epochMillis, zoneId, locale, is24Hour),
            epochMillis = epochMillis,
            isRolledOver = false,
        )
    }

    fun resolvePresets(
        nowEpochMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
        is24Hour: Boolean = false,
    ): List<ResolvedSchedulePreset> =
        listOf(
            resolvePreset(
                preset = ScheduleSendPreset.LATER_TODAY,
                nowEpochMillis = nowEpochMillis,
                zoneId = zoneId,
                locale = locale,
                is24Hour = is24Hour,
            ),
            resolvePreset(
                preset = ScheduleSendPreset.TOMORROW_MORNING,
                nowEpochMillis = nowEpochMillis,
                zoneId = zoneId,
                locale = locale,
                is24Hour = is24Hour,
            ),
        )
}
