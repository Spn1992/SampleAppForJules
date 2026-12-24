package com.mysmsapp.privatesms.core.common

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Date-range preset shared across full-database plaintext exports and single-chat exports.
 */
enum class ExportDateRangePreset {
    ALL_MESSAGES,
    LAST_30_DAYS,
    LAST_90_DAYS,
    LAST_YEAR,
    CUSTOM,
}

/**
 * Inclusive `[startEpochMs, endEpochMs]` date-range filter shared across backup and inbox exports.
 *
 * Either bound may be `null` to represent an open-ended boundary. When both bounds are present and
 * inverted (`startEpochMs > endEpochMs`), [normalizedBounds] swaps them defensively so matching
 * remains deterministic.
 */
data class ExportDateRangeFilter(
    val preset: ExportDateRangePreset = ExportDateRangePreset.ALL_MESSAGES,
    val startEpochMs: Long? = null,
    val endEpochMs: Long? = null,
) {
    val isUnfiltered: Boolean
        get() = startEpochMs == null && endEpochMs == null

    val normalizedBounds: Pair<Long?, Long?>
        get() =
            if (startEpochMs != null && endEpochMs != null && startEpochMs > endEpochMs) {
                endEpochMs to startEpochMs
            } else {
                startEpochMs to endEpochMs
            }

    fun matches(timestampEpochMs: Long): Boolean {
        val (start, end) = normalizedBounds
        val afterStart = start == null || timestampEpochMs >= start
        val beforeEnd = end == null || timestampEpochMs <= end
        return afterStart && beforeEnd
    }

    fun formatSummaryLabel(
        locale: Locale = Locale.US,
        openBoundLabel: String = "Any",
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String? {
        if (isUnfiltered) return null
        val (start, end) = normalizedBounds
        val startText = start?.let { formatDate(it, locale, zoneId) } ?: openBoundLabel
        val endText = end?.let { formatDate(it, locale, zoneId) } ?: openBoundLabel
        return "$startText – $endText"
    }

    @Suppress("TooManyFunctions")
    companion object {
        private const val MILLIS_PER_DAY = 24L * 60L * 60L * 1000L
        private const val UTC_DATE_PATTERN = "MMM d, yyyy"
        private val utcDateFormatters = ConcurrentHashMap<Locale, DateTimeFormatter>()
        const val DAYS_30_MS: Long = 30L * MILLIS_PER_DAY
        const val DAYS_90_MS: Long = 90L * MILLIS_PER_DAY
        const val DAYS_365_MS: Long = 365L * MILLIS_PER_DAY

        fun allMessages(): ExportDateRangeFilter =
            ExportDateRangeFilter(
                preset = ExportDateRangePreset.ALL_MESSAGES,
                startEpochMs = null,
                endEpochMs = null,
            )

        fun last30Days(nowEpochMs: Long): ExportDateRangeFilter =
            ExportDateRangeFilter(
                preset = ExportDateRangePreset.LAST_30_DAYS,
                startEpochMs = (nowEpochMs - DAYS_30_MS).coerceAtLeast(0L),
                endEpochMs = null,
            )

        fun last90Days(nowEpochMs: Long): ExportDateRangeFilter =
            ExportDateRangeFilter(
                preset = ExportDateRangePreset.LAST_90_DAYS,
                startEpochMs = (nowEpochMs - DAYS_90_MS).coerceAtLeast(0L),
                endEpochMs = null,
            )

        fun lastYear(nowEpochMs: Long): ExportDateRangeFilter =
            ExportDateRangeFilter(
                preset = ExportDateRangePreset.LAST_YEAR,
                startEpochMs = (nowEpochMs - DAYS_365_MS).coerceAtLeast(0L),
                endEpochMs = null,
            )

        fun custom(
            startEpochMs: Long?,
            endEpochMs: Long?,
        ): ExportDateRangeFilter {
            if (startEpochMs == null && endEpochMs == null) {
                return allMessages()
            }
            val (normalizedStart, normalizedEnd) =
                if (startEpochMs != null && endEpochMs != null && startEpochMs > endEpochMs) {
                    endEpochMs to startEpochMs
                } else {
                    startEpochMs to endEpochMs
                }
            return ExportDateRangeFilter(
                preset = ExportDateRangePreset.CUSTOM,
                startEpochMs = normalizedStart,
                endEpochMs = normalizedEnd,
            )
        }

        fun fromPreset(
            preset: ExportDateRangePreset,
            nowEpochMs: Long,
            customStartEpochMs: Long? = null,
            customEndEpochMs: Long? = null,
        ): ExportDateRangeFilter =
            when (preset) {
                ExportDateRangePreset.ALL_MESSAGES -> allMessages()
                ExportDateRangePreset.LAST_30_DAYS -> last30Days(nowEpochMs)
                ExportDateRangePreset.LAST_90_DAYS -> last90Days(nowEpochMs)
                ExportDateRangePreset.LAST_YEAR -> lastYear(nowEpochMs)
                ExportDateRangePreset.CUSTOM -> custom(customStartEpochMs, customEndEpochMs)
            }

        fun normalizeToUtcStartOfDay(epochMs: Long): Long =
            Instant
                .ofEpochMilli(epochMs)
                .atZone(ZoneOffset.UTC)
                .toLocalDate()
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli()

        fun toUtcEndOfDay(epochMs: Long): Long =
            Instant
                .ofEpochMilli(epochMs)
                .atZone(ZoneOffset.UTC)
                .toLocalDate()
                .plusDays(1)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli() - 1L

        fun pickerDayToLocalStartOfDay(
            pickerUtcDayMs: Long,
            zoneId: ZoneId = ZoneId.systemDefault(),
        ): Long =
            Instant
                .ofEpochMilli(pickerUtcDayMs)
                .atZone(ZoneOffset.UTC)
                .toLocalDate()
                .atStartOfDay(zoneId)
                .toInstant()
                .toEpochMilli()

        fun pickerDayToLocalEndOfDay(
            pickerUtcDayMs: Long,
            zoneId: ZoneId = ZoneId.systemDefault(),
        ): Long =
            Instant
                .ofEpochMilli(pickerUtcDayMs)
                .atZone(ZoneOffset.UTC)
                .toLocalDate()
                .plusDays(1)
                .atStartOfDay(zoneId)
                .toInstant()
                .toEpochMilli() - 1L

        internal fun utcDateFormatter(locale: Locale): DateTimeFormatter =
            utcDateFormatters.computeIfAbsent(locale) { DateTimeFormatter.ofPattern(UTC_DATE_PATTERN, it) }

        fun formatDate(
            epochMs: Long,
            locale: Locale = Locale.US,
            zoneId: ZoneId = ZoneId.systemDefault(),
        ): String =
            Instant
                .ofEpochMilli(epochMs)
                .atZone(zoneId)
                .toLocalDate()
                .format(utcDateFormatter(locale))

        fun formatUtcDate(
            epochMs: Long,
            locale: Locale = Locale.US,
        ): String = formatDate(epochMs, locale, ZoneOffset.UTC)
    }
}
