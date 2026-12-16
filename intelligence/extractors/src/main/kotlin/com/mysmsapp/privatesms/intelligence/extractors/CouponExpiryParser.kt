package com.mysmsapp.privatesms.intelligence.extractors

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.Month
import java.time.ZoneId
import java.util.Locale

internal object CouponExpiryParser {
    private const val EXPIRY_WINDOW_CHARS = 48
    private const val MAX_RELATIVE_DAYS = 90L
    private const val YEAR_ROLLOVER_GRACE_DAYS = 14L
    private const val CENTURY_BASE = 2000

    private val IST_ZONE: ZoneId = ZoneId.of("Asia/Kolkata")
    private val END_OF_DAY_TIME: LocalTime = LocalTime.of(23, 59, 59)

    private val TONIGHT_OR_TODAY_REGEX =
        Regex("""\b(?:valid\s+(?:till|until|for)\s+)?(?:tonight|today(?:\s+only)?|midnight\s+tonight|ends?\s+(?:tonight|today))\b""")
    private val TOMORROW_REGEX =
        Regex("""\b(?:valid\s+(?:till|until)\s+|expires?\s+|ends?\s+)?tomorrow\b""")
    private val VALID_FOR_DAYS_REGEX =
        Regex("""\b(?:valid|expires?)\s+(?:for|in)\s+(?:next\s+)?(\d{1,2})\s+days?\b""")
    private val EXPIRY_CUE_REGEX =
        Regex(
            """(?i)\b(?:valid\s+(?:till|until|thru|through|up\s*to)|expires?\s*(?:on|by)?|exp(?:\.|iry)?\s*(?:on|by|:)?|ends?\s*(?:on|by)?|offer\s+till|till|until)\b""",
        )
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

    fun parseExpiryEpochMillis(
        body: String,
        lower: String,
        anchorEpochMillis: Long,
    ): Long? {
        val anchorDate = Instant.ofEpochMilli(anchorEpochMillis).atZone(IST_ZONE).toLocalDate()
        val expiryDate =
            parseRelativeExpiryDate(lower, anchorDate)
                ?: parseAnchoredExplicitDate(body, anchorDate)
                ?: return null
        return expiryDate
            .atTime(END_OF_DAY_TIME)
            .atZone(IST_ZONE)
            .toInstant()
            .toEpochMilli()
    }

    private fun parseRelativeExpiryDate(
        lower: String,
        anchorDate: LocalDate,
    ): LocalDate? {
        if (TONIGHT_OR_TODAY_REGEX.containsMatchIn(lower)) return anchorDate
        if (TOMORROW_REGEX.containsMatchIn(lower)) return anchorDate.plusDays(1)
        VALID_FOR_DAYS_REGEX.find(lower)?.let { match ->
            val days = match.groupValues[1].toLongOrNull()
            if (days != null && days in 1L..MAX_RELATIVE_DAYS) {
                return anchorDate.plusDays(days)
            }
        }
        return null
    }

    private fun parseAnchoredExplicitDate(
        body: String,
        anchorDate: LocalDate,
    ): LocalDate? {
        val cueMatch = EXPIRY_CUE_REGEX.find(body)
        val searchWindow =
            if (cueMatch != null) {
                val start = cueMatch.range.first
                val end = (cueMatch.range.last + EXPIRY_WINDOW_CHARS).coerceAtMost(body.length)
                body.substring(start, end)
            } else {
                body
            }

        return parseNumericDmy(searchWindow)
            ?: parseAlphaDmy(searchWindow, anchorDate)
            ?: parseAlphaMdy(searchWindow, anchorDate)
            ?: if (cueMatch != null) {
                parseNumericDmy(body)
                    ?: parseAlphaDmy(body, anchorDate)
                    ?: parseAlphaMdy(body, anchorDate)
            } else {
                null
            }
    }

    private fun parseNumericDmy(text: String): LocalDate? {
        val match = DMY_NUMERIC_REGEX.find(text) ?: return null
        val day = match.groupValues[1].toIntOrNull() ?: return null
        val month = match.groupValues[2].toIntOrNull() ?: return null
        val rawYear = match.groupValues[3].toIntOrNull() ?: return null
        val year = if (rawYear < 100) CENTURY_BASE + rawYear else rawYear
        return runCatching { LocalDate.of(year, month, day) }.getOrNull()
    }

    private fun parseAlphaDmy(
        text: String,
        anchorDate: LocalDate,
    ): LocalDate? {
        val match = DMY_ALPHA_REGEX.find(text) ?: return null
        val day = match.groupValues[1].toIntOrNull() ?: return null
        val monthKey = match.groupValues[2].lowercase(Locale.ROOT).take(3)
        val month = MONTHS[monthKey] ?: return null
        val rawYear = match.groupValues[3].toIntOrNull()
        val year = resolveYear(rawYear, month, day, anchorDate)
        return runCatching { LocalDate.of(year, month, day) }.getOrNull()
    }

    private fun parseAlphaMdy(
        text: String,
        anchorDate: LocalDate,
    ): LocalDate? {
        val match = MDY_ALPHA_REGEX.find(text) ?: return null
        val monthKey = match.groupValues[1].lowercase(Locale.ROOT).take(3)
        val month = MONTHS[monthKey] ?: return null
        val day = match.groupValues[2].toIntOrNull() ?: return null
        val rawYear = match.groupValues[3].toIntOrNull()
        val year = resolveYear(rawYear, month, day, anchorDate)
        return runCatching { LocalDate.of(year, month, day) }.getOrNull()
    }

    private fun resolveYear(
        rawYear: Int?,
        month: Month,
        day: Int,
        anchorDate: LocalDate,
    ): Int {
        if (rawYear != null) {
            return if (rawYear < 100) CENTURY_BASE + rawYear else rawYear
        }
        val candidate = runCatching { LocalDate.of(anchorDate.year, month, day) }.getOrNull()
        return if (candidate != null && candidate.isBefore(anchorDate.minusDays(YEAR_ROLLOVER_GRACE_DAYS))) {
            anchorDate.year + 1
        } else {
            anchorDate.year
        }
    }
}
