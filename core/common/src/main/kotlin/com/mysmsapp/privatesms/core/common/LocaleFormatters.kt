package com.mysmsapp.privatesms.core.common

import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Shared device-locale formatting helpers that always resolve [Locale.getDefault] dynamically
 * per call instead of caching static [DateTimeFormatter] or fixed US/English locales.
 */
object LocaleFormatters {
    private const val BYTES_PER_KB = 1_024.0
    private const val BYTES_PER_MB = BYTES_PER_KB * 1_024.0
    private const val BYTES_PER_GB = BYTES_PER_MB * 1_024.0
    private const val SAME_YEAR_DATE_PATTERN = "d MMM"
    private const val OTHER_YEAR_DATE_PATTERN = "d MMM yyyy"

    /**
     * Formats a byte count using the active device [locale] for number grouping and decimal
     * separators (e.g., `1.5 MB` in `Locale.US`, `1,5 MB` in `Locale.FRANCE` / `Locale.GERMANY`).
     */
    fun formatStorageSize(
        bytes: Long,
        locale: Locale = Locale.getDefault(),
    ): String {
        val safeBytes = bytes.coerceAtLeast(0L)
        return when {
            safeBytes < BYTES_PER_KB -> "$safeBytes B"
            safeBytes < BYTES_PER_MB -> "${formatDecimal(safeBytes / BYTES_PER_KB, 1, locale)} KB"
            safeBytes < BYTES_PER_GB -> "${formatDecimal(safeBytes / BYTES_PER_MB, 1, locale)} MB"
            else -> "${formatDecimal(safeBytes / BYTES_PER_GB, 2, locale)} GB"
        }
    }

    /**
     * Formats [epochMillis] using [pattern] and the active device [locale] resolved per call.
     */
    fun formatDate(
        epochMillis: Long,
        pattern: String,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String =
        Instant
            .ofEpochMilli(epochMillis)
            .atZone(zoneId)
            .format(DateTimeFormatter.ofPattern(pattern, locale))

    /**
     * Formats [date] using [pattern] and the active device [locale] resolved per call.
     */
    fun formatLocalDate(
        date: LocalDate,
        pattern: String,
        locale: Locale = Locale.getDefault(),
    ): String = date.format(DateTimeFormatter.ofPattern(pattern, locale))

    /**
     * Formats a conversation thread date separator using localized [todayLabel] / [yesterdayLabel]
     * or a device-locale month/day pattern (`d MMM` within the same year, `d MMM yyyy` otherwise).
     */
    @Suppress("LongParameterList")
    fun formatThreadDateSeparator(
        epochMillis: Long,
        nowEpochMillis: Long,
        todayLabel: String,
        yesterdayLabel: String,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String {
        val messageDate = Instant.ofEpochMilli(epochMillis).atZone(zoneId).toLocalDate()
        val todayDate = Instant.ofEpochMilli(nowEpochMillis).atZone(zoneId).toLocalDate()
        return when {
            messageDate == todayDate -> todayLabel
            messageDate == todayDate.minusDays(1) -> yesterdayLabel
            messageDate.year == todayDate.year -> formatLocalDate(messageDate, SAME_YEAR_DATE_PATTERN, locale)
            else -> formatLocalDate(messageDate, OTHER_YEAR_DATE_PATTERN, locale)
        }
    }

    private fun formatDecimal(
        value: Double,
        fractionDigits: Int,
        locale: Locale,
    ): String {
        val formatter =
            NumberFormat.getNumberInstance(locale).apply {
                isGroupingUsed = false
                minimumFractionDigits = fractionDigits
                maximumFractionDigits = fractionDigits
            }
        return formatter.format(value)
    }
}
