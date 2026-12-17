package com.mysmsapp.privatesms.intelligence.extractors

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime

internal object CouponExpiryParser {
    private const val EXPIRY_WINDOW_CHARS = 48
    private const val MAX_RELATIVE_DAYS = 90L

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

    fun parseExpiryEpochMillis(
        body: String,
        lower: String,
        anchorEpochMillis: Long,
    ): Long? {
        val anchorDate = Instant.ofEpochMilli(anchorEpochMillis).atZone(SmsDateParser.IST_ZONE).toLocalDate()
        val expiryDate =
            parseRelativeExpiryDate(lower, anchorDate)
                ?: parseAnchoredExplicitDate(body, anchorDate)
                ?: return null
        return expiryDate
            .atTime(END_OF_DAY_TIME)
            .atZone(SmsDateParser.IST_ZONE)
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

        return parseExplicitDate(searchWindow, anchorDate)
            ?: if (cueMatch != null) parseExplicitDate(body, anchorDate) else null
    }

    private fun parseExplicitDate(
        text: String,
        anchorDate: LocalDate,
    ): LocalDate? =
        SmsDateParser.parseNumericDmy(text)
            ?: SmsDateParser.parseAlphaDmy(text, anchorDate)
            ?: SmsDateParser.parseAlphaMdy(text, anchorDate)
}
