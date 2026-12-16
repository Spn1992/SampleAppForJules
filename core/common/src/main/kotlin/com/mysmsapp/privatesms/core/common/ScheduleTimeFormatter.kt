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
    private val timeFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("h:mm a", Locale.US)
    private val dateTimeFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("MMM d, h:mm a", Locale.US)

    fun formatTimeOnly(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String =
        Instant
            .ofEpochMilli(epochMillis)
            .atZone(zoneId)
            .format(timeFormatter)

    fun formatDateTime(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String =
        Instant
            .ofEpochMilli(epochMillis)
            .atZone(zoneId)
            .format(dateTimeFormatter)
}
