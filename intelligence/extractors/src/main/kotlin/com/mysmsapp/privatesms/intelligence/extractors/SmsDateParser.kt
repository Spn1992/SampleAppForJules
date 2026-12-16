package com.mysmsapp.privatesms.intelligence.extractors

import java.time.LocalDate
import java.time.Month
import java.time.ZoneId
import java.util.Locale

internal object SmsDateParser {
    const val DEFAULT_YEAR_ROLLOVER_GRACE_DAYS = 14L
    private const val TWO_DIGIT_YEAR_CUTOFF = 100
    private const val CENTURY_BASE = 2000
    private const val MONTH_ABBREVIATION_LENGTH = 3

    val IST_ZONE: ZoneId = ZoneId.of("Asia/Kolkata")

    private val ISO_DATE_REGEX = Regex("""\b(20\d{2})-(\d{2})-(\d{2})\b""")
    private val DMY_NUMERIC_REGEX =
        Regex("""\b(0?[1-9]|[12]\d|3[01])[/\-](0?[1-9]|1[0-2])[/\-](20\d{2}|\d{2})\b""")
    private val DMY_ALPHA_REGEX =
        Regex(
            """(?i)\b(0?[1-9]|[12]\d|3[01])(?:st|nd|rd|th)?[\s\-]+(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)(?:[\s,\-]+(20\d{2}|\d{2}))?\b""",
        )
    private val MDY_ALPHA_REGEX =
        Regex(
            """(?i)\b(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)[\s\-]+(0?[1-9]|[12]\d|3[01])(?:st|nd|rd|th)?(?:[\s,\-]+(20\d{2}|\d{2}))?\b""",
        )

    private val MONTHS: Map<String, Month> =
        mapOf(
            "jan" to Month.JANUARY,
            "feb" to Month.FEBRUARY,
            "mar" to Month.MARCH,
            "apr" to Month.APRIL,
            "may" to Month.MAY,
            "jun" to Month.JUNE,
            "jul" to Month.JULY,
            "aug" to Month.AUGUST,
            "sep" to Month.SEPTEMBER,
            "oct" to Month.OCTOBER,
            "nov" to Month.NOVEMBER,
            "dec" to Month.DECEMBER,
        )

    fun parseIsoDate(text: String): LocalDate? {
        val match = ISO_DATE_REGEX.find(text) ?: return null
        val year = match.groupValues[1].toIntOrNull() ?: return null
        val month = match.groupValues[2].toIntOrNull() ?: return null
        val day = match.groupValues[3].toIntOrNull() ?: return null
        return runCatching { LocalDate.of(year, month, day) }.getOrNull()
    }

    fun parseNumericDmy(text: String): LocalDate? {
        val match = DMY_NUMERIC_REGEX.find(text) ?: return null
        val day = match.groupValues[1].toIntOrNull() ?: return null
        val month = match.groupValues[2].toIntOrNull() ?: return null
        val rawYear = match.groupValues[3].toIntOrNull() ?: return null
        val year = expandYear(rawYear)
        return runCatching { LocalDate.of(year, month, day) }.getOrNull()
    }

    fun parseAlphaDmy(
        text: String,
        anchorDate: LocalDate,
        rolloverGraceDays: Long = DEFAULT_YEAR_ROLLOVER_GRACE_DAYS,
    ): LocalDate? {
        val match = DMY_ALPHA_REGEX.find(text) ?: return null
        val day = match.groupValues[1].toIntOrNull() ?: return null
        val month = resolveMonth(match.groupValues[2]) ?: return null
        val rawYear = match.groupValues[3].toIntOrNull()
        val year = resolveYear(rawYear, month, day, anchorDate, rolloverGraceDays)
        return runCatching { LocalDate.of(year, month, day) }.getOrNull()
    }

    fun parseAlphaMdy(
        text: String,
        anchorDate: LocalDate,
        rolloverGraceDays: Long = DEFAULT_YEAR_ROLLOVER_GRACE_DAYS,
    ): LocalDate? {
        val match = MDY_ALPHA_REGEX.find(text) ?: return null
        val month = resolveMonth(match.groupValues[1]) ?: return null
        val day = match.groupValues[2].toIntOrNull() ?: return null
        val rawYear = match.groupValues[3].toIntOrNull()
        val year = resolveYear(rawYear, month, day, anchorDate, rolloverGraceDays)
        return runCatching { LocalDate.of(year, month, day) }.getOrNull()
    }

    internal fun resolveYear(
        rawYear: Int?,
        month: Month,
        day: Int,
        anchorDate: LocalDate,
        rolloverGraceDays: Long = DEFAULT_YEAR_ROLLOVER_GRACE_DAYS,
    ): Int {
        if (rawYear != null) {
            return expandYear(rawYear)
        }
        val candidate = runCatching { LocalDate.of(anchorDate.year, month, day) }.getOrNull()
        return if (candidate != null && candidate.isBefore(anchorDate.minusDays(rolloverGraceDays))) {
            anchorDate.year + 1
        } else {
            anchorDate.year
        }
    }

    private fun resolveMonth(token: String): Month? = MONTHS[token.lowercase(Locale.ROOT).take(MONTH_ABBREVIATION_LENGTH)]

    private fun expandYear(rawYear: Int): Int = if (rawYear < TWO_DIGIT_YEAR_CUTOFF) CENTURY_BASE + rawYear else rawYear
}
