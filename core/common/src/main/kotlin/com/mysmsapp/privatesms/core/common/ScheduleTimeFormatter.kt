package com.mysmsapp.privatesms.core.common

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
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

    fun formatTimeOnly(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String =
        Instant
            .ofEpochMilli(epochMillis)
            .atZone(zoneId)
            .format(DateTimeFormatter.ofPattern(TIME_PATTERN, Locale.getDefault()))

    fun formatDateTime(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String =
        Instant
            .ofEpochMilli(epochMillis)
            .atZone(zoneId)
            .format(DateTimeFormatter.ofPattern(DATE_TIME_PATTERN, Locale.getDefault()))
}
