package com.mysmsapp.privatesms.intelligence.extractors

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

internal object CouponExpiryParser {
    private const val EXPIRY_WINDOW_CHARS = 48
    private const val MAX_RELATIVE_DAYS = 90L

    private val END_OF_DAY_TIME: LocalTime = LocalTime.of(23, 59, 59)

    private val TONIGHT_OR_TODAY_REGEX =
        Regex(
            """\b(?:(?:valid\s+(?:till|until|for)|expires?(?:\s+(?:by|on))?|ends?(?:\s+(?:by|on))?|till|until)\s+(?:tonight|today)(?:\s+only)?|(?:today|tonight)\s+only|midnight\s+tonight)\b""",
        )
    private val TOMORROW_REGEX =
        Regex(
            """\b(?:(?:valid\s+(?:till|until|for)|expires?(?:\s+(?:by|on))?|ends?(?:\s+(?:by|on))?|till|until)\s+tomorrow(?:\s+only)?|tomorrow\s+only)\b""",
        )
    private val VALID_FOR_DAYS_REGEX =
        Regex("""\b(?:valid|expires?)\s+(?:for|in)\s+(?:next\s+)?(\d{1,2})\s+days?\b""")
    private val EXPIRY_CUE_REGEX =
        Regex(
            """(?i)\b(?:valid\s+(?:till|until|thru|through|up\s*to)|expires?\s*(?:on|by)?|exp(?:\.|iry)?\s*(?:on|by|:)?|ends?\s*(?:on|by)?|offer\s+till|till|until)\b""",
        )
    private val TRAILING_TIME_REGEX =
        Regex("""^(?:[\s,]+(?:at\s+)?)([01]?\d|2[0-3]):([0-5]\d)(?:\s*(?:AM|PM|hrs))?\b""", RegexOption.IGNORE_CASE)

    private data class ResolvedExpiry(
        val date: LocalDate,
        val zoneId: ZoneId,
    )

    fun parseExpiryEpochMillis(
        body: String,
        lower: String,
        anchorEpochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long? {
        val resolved =
            parseAnchoredExplicitDate(body, anchorEpochMillis, zoneId)
                ?: parseRelativeExpiryDate(lower, anchorEpochMillis, zoneId)
                ?: return null
        return resolved.date
            .atTime(END_OF_DAY_TIME)
            .atZone(resolved.zoneId)
            .toInstant()
            .toEpochMilli()
    }

    private fun parseRelativeExpiryDate(
        lower: String,
        anchorEpochMillis: Long,
        defaultZoneId: ZoneId,
    ): ResolvedExpiry? {
        VALID_FOR_DAYS_REGEX.find(lower)?.let { match ->
            val days = match.groupValues[1].toLongOrNull()
            if (days != null && days in 1L..MAX_RELATIVE_DAYS) {
                val resolvedZone = SmsDateParser.parseAdjacentZoneId(lower, match.range.last + 1) ?: defaultZoneId
                val anchorDate = Instant.ofEpochMilli(anchorEpochMillis).atZone(resolvedZone).toLocalDate()
                return ResolvedExpiry(date = anchorDate.plusDays(days), zoneId = resolvedZone)
            }
        }
        TONIGHT_OR_TODAY_REGEX.find(lower)?.let { match ->
            val resolvedZone = SmsDateParser.parseAdjacentZoneId(lower, match.range.last + 1) ?: defaultZoneId
            val anchorDate = Instant.ofEpochMilli(anchorEpochMillis).atZone(resolvedZone).toLocalDate()
            return ResolvedExpiry(date = anchorDate, zoneId = resolvedZone)
        }
        TOMORROW_REGEX.find(lower)?.let { match ->
            val resolvedZone = SmsDateParser.parseAdjacentZoneId(lower, match.range.last + 1) ?: defaultZoneId
            val anchorDate = Instant.ofEpochMilli(anchorEpochMillis).atZone(resolvedZone).toLocalDate()
            return ResolvedExpiry(date = anchorDate.plusDays(1), zoneId = resolvedZone)
        }
        return null
    }

    private fun parseAnchoredExplicitDate(
        body: String,
        anchorEpochMillis: Long,
        defaultZoneId: ZoneId,
    ): ResolvedExpiry? {
        for (cueMatch in EXPIRY_CUE_REGEX.findAll(body)) {
            val start = cueMatch.range.first
            val end = (cueMatch.range.last + EXPIRY_WINDOW_CHARS).coerceAtMost(body.length)
            parseExplicitDate(body.substring(start, end), anchorEpochMillis, defaultZoneId)?.let { return it }
        }
        return parseExplicitDate(body, anchorEpochMillis, defaultZoneId)
    }

    private fun parseExplicitDate(
        text: String,
        anchorEpochMillis: Long,
        defaultZoneId: ZoneId,
    ): ResolvedExpiry? {
        val defaultAnchorDate = Instant.ofEpochMilli(anchorEpochMillis).atZone(defaultZoneId).toLocalDate()
        val match = findExplicitDateMatch(text, defaultAnchorDate) ?: return null
        val explicitZone = parseZoneAfterDate(text, match.range.last + 1)
        val resolvedZone = explicitZone ?: defaultZoneId
        val resolvedDate =
            if (explicitZone != null && explicitZone != defaultZoneId) {
                val explicitAnchorDate = Instant.ofEpochMilli(anchorEpochMillis).atZone(explicitZone).toLocalDate()
                findExplicitDateMatch(text, explicitAnchorDate)?.date ?: match.date
            } else {
                match.date
            }
        return ResolvedExpiry(date = resolvedDate, zoneId = resolvedZone)
    }

    private fun findExplicitDateMatch(
        text: String,
        anchorDate: LocalDate,
    ): ParsedDateMatch? =
        SmsDateParser.parseNumericDmyMatch(text)
            ?: SmsDateParser.parseAlphaDmyMatch(text, anchorDate)
            ?: SmsDateParser.parseAlphaMdyMatch(text, anchorDate)

    private fun parseZoneAfterDate(
        text: String,
        afterDateIndex: Int,
    ): ZoneId? {
        SmsDateParser.parseAdjacentZoneId(text, afterDateIndex)?.let { return it }
        if (afterDateIndex >= text.length) return null
        val trailingTime = TRAILING_TIME_REGEX.find(text.substring(afterDateIndex)) ?: return null
        return SmsDateParser.parseAdjacentZoneId(text, afterDateIndex + trailingTime.range.last + 1)
    }
}
