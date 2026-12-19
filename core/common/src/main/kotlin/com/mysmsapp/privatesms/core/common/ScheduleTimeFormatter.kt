package com.mysmsapp.privatesms.core.common

import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * Shared schedule timestamp formatter used by `:feature:reminders` and `:feature:scheduler`.
 *
 * Intentionally separate from [SmsDateFormatter], which formats Passbook SMS dates in
 * `Asia/Kolkata` with day-month and month-year patterns.
 */
object ScheduleTimeFormatter {
    private const val TIME_PATTERN = "h:mm a"
    private const val DATE_TIME_PATTERN = "MMM d, h:mm a"
    internal val timeOnlyFormatters = LocaleDateTimeFormatterCache(TIME_PATTERN)
    internal val dateTimeFormatters = LocaleDateTimeFormatterCache(DATE_TIME_PATTERN)

    fun formatTimeOnly(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String =
        Instant
            .ofEpochMilli(epochMillis)
            .atZone(zoneId)
            .format(timeOnlyFormatters.forLocale(Locale.getDefault()))

    fun formatDateTime(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String =
        Instant
            .ofEpochMilli(epochMillis)
            .atZone(zoneId)
            .format(dateTimeFormatters.forLocale(Locale.getDefault()))
}
