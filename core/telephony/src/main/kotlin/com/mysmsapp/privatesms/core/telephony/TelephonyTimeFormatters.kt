package com.mysmsapp.privatesms.core.telephony

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Shared thread-safe time and date-time formatters for telephony schedule and reminder surfaces.
 */
object TelephonyTimeFormatters {
    private const val TIME_ONLY_PATTERN = "h:mm a"
    private const val DATE_TIME_PATTERN = "MMM d, h:mm a"
    private const val DATE_ONLY_PATTERN = "MMM d, yyyy"
    private val timeOnlyFormatters = ConcurrentHashMap<Locale, DateTimeFormatter>()
    private val dateTimeFormatters = ConcurrentHashMap<Locale, DateTimeFormatter>()
    private val dateOnlyFormatters = ConcurrentHashMap<Locale, DateTimeFormatter>()

    fun formatTimeOnly(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String =
        timeOnlyFormatter(locale)
            .format(Instant.ofEpochMilli(epochMillis).atZone(zoneId))

    fun formatDateTime(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String =
        dateTimeFormatter(locale)
            .format(Instant.ofEpochMilli(epochMillis).atZone(zoneId))

    fun formatDateOnly(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String =
        dateOnlyFormatter(locale)
            .format(Instant.ofEpochMilli(epochMillis).atZone(zoneId))

    internal fun timeOnlyFormatter(locale: Locale): DateTimeFormatter =
        timeOnlyFormatters.computeIfAbsent(locale) { DateTimeFormatter.ofPattern(TIME_ONLY_PATTERN, it) }

    internal fun dateTimeFormatter(locale: Locale): DateTimeFormatter =
        dateTimeFormatters.computeIfAbsent(locale) { DateTimeFormatter.ofPattern(DATE_TIME_PATTERN, it) }

    internal fun dateOnlyFormatter(locale: Locale): DateTimeFormatter =
        dateOnlyFormatters.computeIfAbsent(locale) { DateTimeFormatter.ofPattern(DATE_ONLY_PATTERN, it) }
}
