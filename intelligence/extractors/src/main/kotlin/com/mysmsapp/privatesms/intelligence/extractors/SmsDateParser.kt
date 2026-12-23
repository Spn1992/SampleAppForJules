package com.mysmsapp.privatesms.intelligence.extractors

import java.time.LocalDate
import java.time.Month
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

data class ParsedDateMatch(
    val date: LocalDate,
    val range: IntRange,
)

@Suppress("TooManyFunctions")
object SmsDateParser {
    const val DEFAULT_YEAR_ROLLOVER_GRACE_DAYS = 14L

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

    // Matches an explicit, bounded timezone abbreviation or numeric UTC offset immediately following a date/time.
    // Excludes single-letter tokens and common English words.
    private val ADJACENT_ZONE_REGEX =
        Regex(
            """^([\s,]*\(?\s*)(?:(?:UTC|GMT)\s*([+-])(\d{1,2})(?::?([0-5]\d))?|([+-])(\d{1,2}):([0-5]\d)(?!\s*(?:AM|PM)\b)|([+-])(\d{2})([0-5]\d)(?!\s*(?:AM|PM)\b)|(IST|UTC|GMT|PST|PDT|MST|MDT|CST|CDT|EST|EDT|BST|CET|CEST|SGT|JST|AEST|AEDT|NZST|NZDT))(?:\s*\))?(?![A-Za-z0-9%])""",
            RegexOption.IGNORE_CASE,
        )

    private val EXPLICIT_TIMEZONE_TOKENS: Map<String, ZoneId> =
        mapOf(
            "IST" to ZoneId.of("Asia/Kolkata"),
            "UTC" to ZoneOffset.UTC,
            "GMT" to ZoneOffset.UTC,
            "PST" to ZoneOffset.ofHours(-8),
            "PDT" to ZoneOffset.ofHours(-7),
            "MST" to ZoneOffset.ofHours(-7),
            "MDT" to ZoneOffset.ofHours(-6),
            "CST" to ZoneOffset.ofHours(-6),
            "CDT" to ZoneOffset.ofHours(-5),
            "EST" to ZoneOffset.ofHours(-5),
            "EDT" to ZoneOffset.ofHours(-4),
            "BST" to ZoneOffset.ofHours(1),
            "CET" to ZoneOffset.ofHours(1),
            "CEST" to ZoneOffset.ofHours(2),
            "SGT" to ZoneId.of("Asia/Singapore"),
            "JST" to ZoneId.of("Asia/Tokyo"),
            "AEST" to ZoneOffset.ofHours(10),
            "AEDT" to ZoneOffset.ofHours(11),
            "NZST" to ZoneOffset.ofHours(12),
            "NZDT" to ZoneOffset.ofHours(13),
        )

    fun parseIsoDate(text: String): LocalDate? = parseIsoDateMatch(text)?.date

    fun parseIsoDateMatch(text: String): ParsedDateMatch? = ISO_DATE_REGEX.find(text)?.let(::toIsoDateMatch)

    fun findIsoDateMatches(text: String): Sequence<ParsedDateMatch> = ISO_DATE_REGEX.findAll(text).mapNotNull(::toIsoDateMatch)

    fun parseNumericDmy(text: String): LocalDate? = parseNumericDmyMatch(text)?.date

    fun parseNumericDmyMatch(text: String): ParsedDateMatch? = DMY_NUMERIC_REGEX.find(text)?.let(::toNumericDmyMatch)

    fun findNumericDmyMatches(text: String): Sequence<ParsedDateMatch> = DMY_NUMERIC_REGEX.findAll(text).mapNotNull(::toNumericDmyMatch)

    fun parseAlphaDmy(
        text: String,
        anchorDate: LocalDate,
        rolloverGraceDays: Long = DEFAULT_YEAR_ROLLOVER_GRACE_DAYS,
    ): LocalDate? = parseAlphaDmyMatch(text, anchorDate, rolloverGraceDays)?.date

    fun parseAlphaDmyMatch(
        text: String,
        anchorDate: LocalDate,
        rolloverGraceDays: Long = DEFAULT_YEAR_ROLLOVER_GRACE_DAYS,
    ): ParsedDateMatch? =
        DMY_ALPHA_REGEX.find(text)?.let { match ->
            toAlphaDmyMatch(match, anchorDate, rolloverGraceDays)
        }

    fun findAlphaDmyMatches(
        text: String,
        anchorDate: LocalDate,
        rolloverGraceDays: Long = DEFAULT_YEAR_ROLLOVER_GRACE_DAYS,
    ): Sequence<ParsedDateMatch> =
        DMY_ALPHA_REGEX.findAll(text).mapNotNull { match ->
            toAlphaDmyMatch(match, anchorDate, rolloverGraceDays)
        }

    fun parseAlphaMdy(
        text: String,
        anchorDate: LocalDate,
        rolloverGraceDays: Long = DEFAULT_YEAR_ROLLOVER_GRACE_DAYS,
    ): LocalDate? = parseAlphaMdyMatch(text, anchorDate, rolloverGraceDays)?.date

    fun parseAlphaMdyMatch(
        text: String,
        anchorDate: LocalDate,
        rolloverGraceDays: Long = DEFAULT_YEAR_ROLLOVER_GRACE_DAYS,
    ): ParsedDateMatch? =
        MDY_ALPHA_REGEX.find(text)?.let { match ->
            toAlphaMdyMatch(match, anchorDate, rolloverGraceDays)
        }

    fun findAlphaMdyMatches(
        text: String,
        anchorDate: LocalDate,
        rolloverGraceDays: Long = DEFAULT_YEAR_ROLLOVER_GRACE_DAYS,
    ): Sequence<ParsedDateMatch> =
        MDY_ALPHA_REGEX.findAll(text).mapNotNull { match ->
            toAlphaMdyMatch(match, anchorDate, rolloverGraceDays)
        }

    fun parseAdjacentZoneId(
        text: String,
        afterIndex: Int,
    ): ZoneId? {
        if (afterIndex < 0 || afterIndex >= text.length) return null
        val match = ADJACENT_ZONE_REGEX.find(text.substring(afterIndex)) ?: return null
        val prefix = match.groupValues[1]

        val prefixedSign = match.groupValues[2]
        if (prefixedSign.isNotEmpty()) {
            return parseNumericOffset(
                sign = prefixedSign,
                hoursText = match.groupValues[3],
                minutesText = match.groupValues[4],
            )
        }

        val colonSign = match.groupValues[5]
        if (colonSign.isNotEmpty()) {
            // Avoid misinterpreting compact time ranges like "10:00-12:00" as a negative UTC offset.
            if (colonSign == "-" && prefix.isEmpty()) return null
            return parseNumericOffset(
                sign = colonSign,
                hoursText = match.groupValues[6],
                minutesText = match.groupValues[7],
            )
        }

        val compactSign = match.groupValues[8]
        if (compactSign.isNotEmpty()) {
            if (compactSign == "-" && prefix.isEmpty()) return null
            return parseNumericOffset(
                sign = compactSign,
                hoursText = match.groupValues[9],
                minutesText = match.groupValues[10],
            )
        }

        val token = match.groupValues[11].uppercase(Locale.ROOT)
        return EXPLICIT_TIMEZONE_TOKENS[token]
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
}

private const val TWO_DIGIT_YEAR_CUTOFF = 100
private const val CENTURY_BASE = 2000
private const val MONTH_ABBREVIATION_LENGTH = 3
private const val MINUTES_PER_HOUR = 60
private const val SECONDS_PER_MINUTE = 60
private const val MIN_UTC_OFFSET_MINUTES = -12 * MINUTES_PER_HOUR
private const val MAX_UTC_OFFSET_MINUTES = 14 * MINUTES_PER_HOUR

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

private fun toIsoDateMatch(match: MatchResult): ParsedDateMatch? {
    val year = match.groupValues[1].toIntOrNull() ?: return null
    val month = match.groupValues[2].toIntOrNull() ?: return null
    val day = match.groupValues[3].toIntOrNull() ?: return null
    val date = runCatching { LocalDate.of(year, month, day) }.getOrNull() ?: return null
    return ParsedDateMatch(date = date, range = match.range)
}

private fun toNumericDmyMatch(match: MatchResult): ParsedDateMatch? {
    val day = match.groupValues[1].toIntOrNull() ?: return null
    val month = match.groupValues[2].toIntOrNull() ?: return null
    val rawYear = match.groupValues[3].toIntOrNull() ?: return null
    val year = expandYear(rawYear)
    val date = runCatching { LocalDate.of(year, month, day) }.getOrNull() ?: return null
    return ParsedDateMatch(date = date, range = match.range)
}

private fun toAlphaDmyMatch(
    match: MatchResult,
    anchorDate: LocalDate,
    rolloverGraceDays: Long,
): ParsedDateMatch? {
    val day = match.groupValues[1].toIntOrNull() ?: return null
    val month = resolveMonth(match.groupValues[2]) ?: return null
    val rawYear = match.groupValues[3].toIntOrNull()
    val year = SmsDateParser.resolveYear(rawYear, month, day, anchorDate, rolloverGraceDays)
    val date = runCatching { LocalDate.of(year, month, day) }.getOrNull() ?: return null
    return ParsedDateMatch(date = date, range = match.range)
}

private fun toAlphaMdyMatch(
    match: MatchResult,
    anchorDate: LocalDate,
    rolloverGraceDays: Long,
): ParsedDateMatch? {
    val month = resolveMonth(match.groupValues[1]) ?: return null
    val day = match.groupValues[2].toIntOrNull() ?: return null
    val rawYear = match.groupValues[3].toIntOrNull()
    val year = SmsDateParser.resolveYear(rawYear, month, day, anchorDate, rolloverGraceDays)
    val date = runCatching { LocalDate.of(year, month, day) }.getOrNull() ?: return null
    return ParsedDateMatch(date = date, range = match.range)
}

private fun parseNumericOffset(
    sign: String,
    hoursText: String,
    minutesText: String,
): ZoneOffset? {
    val hours = hoursText.toIntOrNull() ?: return null
    val minutes = minutesText.ifEmpty { "0" }.toIntOrNull() ?: return null
    val multiplier = if (sign == "-") -1 else 1
    val totalMinutes = multiplier * (hours * MINUTES_PER_HOUR + minutes)
    if (totalMinutes !in MIN_UTC_OFFSET_MINUTES..MAX_UTC_OFFSET_MINUTES) return null
    return runCatching { ZoneOffset.ofTotalSeconds(totalMinutes * SECONDS_PER_MINUTE) }.getOrNull()
}

private fun resolveMonth(token: String): Month? = MONTHS[token.lowercase(Locale.ROOT).take(MONTH_ABBREVIATION_LENGTH)]

private fun expandYear(rawYear: Int): Int = if (rawYear < TWO_DIGIT_YEAR_CUTOFF) CENTURY_BASE + rawYear else rawYear
