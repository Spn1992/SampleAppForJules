package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Thread-safe, locale-keyed [DateTimeFormatter] cache for Finance Passbook UI and ViewModel
 * formatting paths.
 *
 * Avoids per-item / per-row `DateTimeFormatter.ofPattern(...)` recompilations while still
 * reflecting runtime [Locale.setDefault] and [ZoneId] changes immediately.
 */
@Suppress("TooManyFunctions")
internal object PassbookDateFormatters {
    private val INDIA_ZONE: ZoneId = ZoneId.of("Asia/Kolkata")
    private const val SHORT_DAY_MONTH_PATTERN = "d MMM"
    private const val MONTH_YEAR_PATTERN = "MMM yyyy"
    private const val CASH_DATE_DISPLAY_PATTERN = "dd MMM yyyy"

    private val dayMonthCache = ConcurrentHashMap<Locale, DateTimeFormatter>()
    private val monthYearCache = ConcurrentHashMap<Locale, DateTimeFormatter>()
    private val cashDateCache = ConcurrentHashMap<Locale, DateTimeFormatter>()
    private val monthYearEnglishFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern(MONTH_YEAR_PATTERN, Locale.ENGLISH)

    fun dayMonthFormatter(locale: Locale = Locale.getDefault()): DateTimeFormatter =
        dayMonthCache.computeIfAbsent(locale) { targetLocale ->
            DateTimeFormatter.ofPattern(SHORT_DAY_MONTH_PATTERN, targetLocale)
        }

    fun monthYearFormatter(locale: Locale = Locale.getDefault()): DateTimeFormatter =
        monthYearCache.computeIfAbsent(locale) { targetLocale ->
            DateTimeFormatter.ofPattern(MONTH_YEAR_PATTERN, targetLocale)
        }

    fun cashDateFormatter(locale: Locale = Locale.getDefault()): DateTimeFormatter =
        cashDateCache.computeIfAbsent(locale) { targetLocale ->
            DateTimeFormatter.ofPattern(CASH_DATE_DISPLAY_PATTERN, targetLocale)
        }

    fun formatDayMonth(
        epochMillis: Long,
        locale: Locale = Locale.getDefault(),
        zoneId: ZoneId = INDIA_ZONE,
    ): String =
        Instant
            .ofEpochMilli(epochMillis)
            .atZone(zoneId)
            .format(dayMonthFormatter(locale))

    fun formatMonthYear(
        epochMillis: Long,
        locale: Locale = Locale.getDefault(),
        zoneId: ZoneId = INDIA_ZONE,
    ): String =
        Instant
            .ofEpochMilli(epochMillis)
            .atZone(zoneId)
            .format(monthYearFormatter(locale))

    fun formatAsPerLastSms(
        context: Context,
        epochMillis: Long,
        compactPrefix: Boolean = false,
        locale: Locale = Locale.getDefault(),
        zoneId: ZoneId = INDIA_ZONE,
    ): String {
        val dateText = formatDayMonth(epochMillis, locale = locale, zoneId = zoneId)
        val resId =
            if (compactPrefix) {
                R.string.passbook_as_per_sms_compact
            } else {
                R.string.passbook_as_per_last_sms
            }
        return context.getString(resId, dateText)
    }

    fun formatCashDate(
        epochMillis: Long,
        locale: Locale = Locale.getDefault(),
        zoneId: ZoneId = INDIA_ZONE,
    ): String =
        Instant
            .ofEpochMilli(epochMillis)
            .atZone(zoneId)
            .format(cashDateFormatter(locale))

    fun formatLocalDate(
        date: LocalDate,
        locale: Locale = Locale.getDefault(),
    ): String = date.format(cashDateFormatter(locale))

    fun formatDateRange(
        startDate: LocalDate,
        endDate: LocalDate,
        locale: Locale = Locale.getDefault(),
    ): String =
        when {
            startDate == endDate -> formatLocalDate(startDate, locale)
            startDate.year == endDate.year ->
                "${startDate.format(dayMonthFormatter(locale))} – ${endDate.format(cashDateFormatter(locale))}"
            else -> "${formatLocalDate(startDate, locale)} – ${formatLocalDate(endDate, locale)}"
        }

    fun formatFinancialCycleRange(
        cycleYearMonth: YearMonth,
        startDay: Int,
        locale: Locale = Locale.getDefault(),
    ): String {
        val (startDate, endDate) = SmsDateFormatter.financialCycleDateRange(cycleYearMonth, startDay)
        return formatDateRange(startDate, endDate, locale)
    }

    fun quarterOf(yearMonth: YearMonth): Int = ((yearMonth.monthValue - 1) / 3) + 1

    fun parseMonthYearOrNull(
        monthLabel: String,
        locale: Locale = Locale.getDefault(),
    ): YearMonth? {
        val trimmed = monthLabel.trim()
        if (trimmed.isEmpty()) return null
        val localeFormatter = monthYearFormatter(locale)
        return runCatching { YearMonth.parse(trimmed, localeFormatter) }.getOrNull()
            ?: runCatching { YearMonth.parse(trimmed, monthYearEnglishFormatter) }.getOrNull()
    }
}
