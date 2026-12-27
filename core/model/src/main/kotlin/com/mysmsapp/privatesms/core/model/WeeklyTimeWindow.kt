package com.mysmsapp.privatesms.core.model

import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * Immutable recurring weekly time window evaluated in a given [ZoneId].
 *
 * Times are represented as minutes since midnight (`0..1439`). When
 * [normalizedStartMinutes] > [normalizedEndMinutes] (e.g., `22:00` to `07:00`),
 * the window crosses midnight and attributes the post-midnight segment
 * (`00:00..normalizedEndMinutes`) to the preceding weekday (`dayOfWeek.minus(1)`).
 * When [normalizedStartMinutes] == [normalizedEndMinutes], the window covers the
 * entire 24-hour day for each weekday in [activeDays].
 */
data class WeeklyTimeWindow(
    val startMinutesOfDay: Int,
    val endMinutesOfDay: Int,
    val activeDays: Set<DayOfWeek>,
) {
    val normalizedStartMinutes: Int
        get() = normalizeMinutesOfDay(startMinutesOfDay)

    val normalizedEndMinutes: Int
        get() = normalizeMinutesOfDay(endMinutesOfDay)

    val crossesMidnight: Boolean
        get() = normalizedStartMinutes > normalizedEndMinutes

    fun isActiveAt(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Boolean {
        if (activeDays.isEmpty()) return false
        val zoned = Instant.ofEpochMilli(epochMillis).atZone(zoneId)
        val dayOfWeek = zoned.dayOfWeek
        val minuteOfDay = zoned.hour * MINUTES_PER_HOUR + zoned.minute
        val start = normalizedStartMinutes
        val end = normalizedEndMinutes
        return when {
            start == end -> dayOfWeek in activeDays
            start < end -> dayOfWeek in activeDays && minuteOfDay in start until end
            else -> {
                val inEveningSegment = minuteOfDay >= start && dayOfWeek in activeDays
                val inMorningRolloverSegment = minuteOfDay < end && dayOfWeek.minus(1) in activeDays
                inEveningSegment || inMorningRolloverSegment
            }
        }
    }

    companion object {
        const val MINUTES_PER_HOUR: Int = 60
        const val MINUTES_PER_DAY: Int = 24 * MINUTES_PER_HOUR

        fun normalizeMinutesOfDay(minutes: Int): Int {
            val mod = minutes % MINUTES_PER_DAY
            return if (mod < 0) mod + MINUTES_PER_DAY else mod
        }

        fun serializeDays(days: Set<DayOfWeek>): String =
            DayOfWeek.entries
                .filter { it in days }
                .joinToString(separator = ",") { it.name }

        fun parseDays(
            raw: String?,
            defaultWhenNull: Set<DayOfWeek> = emptySet(),
        ): Set<DayOfWeek> {
            if (raw == null) return defaultWhenNull
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return emptySet()
            return trimmed
                .split(',')
                .mapNotNull { token ->
                    val normalized = token.trim().uppercase(Locale.ROOT)
                    DayOfWeek.entries.firstOrNull { it.name == normalized }
                }.toSet()
        }
    }
}
