package com.mysmsapp.privatesms.core.telephony

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Shared thread-safe time and date-time formatters for telephony schedule and reminder surfaces.
 */
object TelephonyTimeFormatters {
    private const val TIME_ONLY_PATTERN = "h:mm a"
    private const val DATE_TIME_PATTERN = "MMM d, h:mm a"

    fun formatTimeOnly(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String =
        DateTimeFormatter
            .ofPattern(TIME_ONLY_PATTERN, locale)
            .format(Instant.ofEpochMilli(epochMillis).atZone(zoneId))

    fun formatDateTime(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String =
        DateTimeFormatter
            .ofPattern(DATE_TIME_PATTERN, locale)
            .format(Instant.ofEpochMilli(epochMillis).atZone(zoneId))
}
