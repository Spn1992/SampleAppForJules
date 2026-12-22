package com.mysmsapp.privatesms.feature.inbox

import android.util.LruCache
import androidx.compose.runtime.Immutable
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.Month
import java.time.ZoneId
import java.util.Locale

@Immutable
internal data class ExtractedCalendarEvent(
    val startEpochMillis: Long,
    val endEpochMillis: Long,
    val title: String,
    val description: String,
    val matchedText: String,
)

@Immutable
internal data class ExtractedStreetAddress(
    val query: String,
    val matchedText: String,
)

@Immutable
internal data class MessageActionChipCandidates(
    val calendarEvent: ExtractedCalendarEvent? = null,
    val streetAddress: ExtractedStreetAddress? = null,
) {
    val isEmpty: Boolean
        get() = calendarEvent == null && streetAddress == null
}

private data class ParsedDateCandidate(
    val date: LocalDate,
    val range: IntRange,
    val rawText: String,
)

private data class ParsedTimeCandidate(
    val time: LocalTime,
    val range: IntRange,
    val rawText: String,
    val hasMinutes: Boolean,
)

private data class ExtractionCacheKey(
    val body: String,
    val messageTimestampEpochMs: Long,
    val isOtpMessage: Boolean,
    val isSpamThread: Boolean,
    val hasPhishingBanner: Boolean,
    val defaultEventTitle: String,
    val zoneId: ZoneId,
)

/**
 * Offline, deterministic extractor for actionable dates/times and street addresses in message bubbles.
 *
 * Reuses the ISO / DMY / MDY date parsing rules from `:intelligence:extractors` `SmsDateParser`
 * without performing any network calls, logging message content, or mutating stored SMS/MMS text.
 */
internal object ConversationDateAddressExtractor {
    private const val DEFAULT_EVENT_HOUR = 9
    private const val ONE_HOUR_MILLIS = 3_600_000L
    private const val MAX_TITLE_LENGTH = 60
    private const val DEFAULT_EVENT_TITLE = "Message event"
    private const val MAX_CACHE_ENTRIES = 256

    private val EMPTY_CANDIDATES = MessageActionChipCandidates()
    private val WHITESPACE_REGEX = Regex("""\s+""")
    private val extractionCache = LruCache<ExtractionCacheKey, MessageActionChipCandidates>(MAX_CACHE_ENTRIES)

    private val SCHEDULING_PREPOSITION_REGEX = Regex("""(?i)(?:\b(?:at|by|from)\s+|@\s*)$""")
    private val STREET_ADDRESS_REGEX =
        Regex(
            """(?i)\b(\d{1,5}[A-Za-z]?(?:[-/]\d{1,4}[A-Za-z]?)?)\s+""" +
                """((?:[A-Za-z0-9][A-Za-z0-9.'&-]*\s+){1,4})""" +
                """(street|st\.?|road|rd\.?|avenue|ave\.?|boulevard|blvd\.?|lane|ln\.?|drive|dr\.?|""" +
                """court|ct\.?|circle|cir\.?|parkway|pkwy\.?|terrace|ter\.?|highway|hwy\.?|""" +
                """marg|nagar|colony|enclave|plaza|square|sq\.?)\b""" +
                """((?:,\s*(?!\b(?:at|on|by|from|for|tomorrow|today)\b)[A-Za-z][A-Za-z.'-]*""" +
                """(?:\s+(?!\b(?:at|on|by|from|for|tomorrow|today)\b)[A-Za-z][A-Za-z.'-]*){0,3}""" +
                """(?:\s+\d{5,6}(?:-\d{4})?)?){0,2})""",
        )
    private val CURRENCY_PREFIX_REGEX = Regex("""(?i)(?:rs\.?|inr|usd|eur|gbp|[₹$€£])\s*$""")

    @Suppress("LongParameterList")
    fun lookupCached(
        body: String,
        messageTimestampEpochMs: Long,
        isOtpMessage: Boolean,
        isSpamThread: Boolean,
        hasPhishingBanner: Boolean,
        defaultEventTitle: String = DEFAULT_EVENT_TITLE,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): MessageActionChipCandidates? {
        if (shouldBypassExtraction(body, isOtpMessage, isSpamThread, hasPhishingBanner)) {
            return EMPTY_CANDIDATES
        }
        if (messageTimestampEpochMs <= 0L) return null
        val key =
            ExtractionCacheKey(
                body = body,
                messageTimestampEpochMs = messageTimestampEpochMs,
                isOtpMessage = isOtpMessage,
                isSpamThread = isSpamThread,
                hasPhishingBanner = hasPhishingBanner,
                defaultEventTitle = defaultEventTitle,
                zoneId = zoneId,
            )
        return extractionCache.get(key)
    }

    internal fun clearCacheForTesting() {
        extractionCache.evictAll()
    }

    @Suppress("LongParameterList")
    fun extract(
        body: String,
        messageTimestampEpochMs: Long,
        isOtpMessage: Boolean,
        isSpamThread: Boolean,
        hasPhishingBanner: Boolean,
        defaultEventTitle: String = DEFAULT_EVENT_TITLE,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): MessageActionChipCandidates {
        if (shouldBypassExtraction(body, isOtpMessage, isSpamThread, hasPhishingBanner)) {
            return EMPTY_CANDIDATES
        }

        val cacheKey =
            if (messageTimestampEpochMs > 0L) {
                ExtractionCacheKey(
                    body = body,
                    messageTimestampEpochMs = messageTimestampEpochMs,
                    isOtpMessage = isOtpMessage,
                    isSpamThread = isSpamThread,
                    hasPhishingBanner = hasPhishingBanner,
                    defaultEventTitle = defaultEventTitle,
                    zoneId = zoneId,
                )
            } else {
                null
            }
        if (cacheKey != null) {
            extractionCache.get(cacheKey)?.let { return it }
        }

        val excludedSpans = ConversationLinkDetector.detectLinks(body)
        val anchorZoned =
            if (messageTimestampEpochMs > 0L) {
                Instant.ofEpochMilli(messageTimestampEpochMs).atZone(zoneId)
            } else {
                Instant.now().atZone(zoneId)
            }

        val calendarEvent =
            extractCalendarEvent(
                body = body,
                excludedSpans = excludedSpans,
                anchorDate = anchorZoned.toLocalDate(),
                anchorTime = anchorZoned.toLocalTime(),
                defaultEventTitle = defaultEventTitle,
                zoneId = zoneId,
            )
        val streetAddress = extractStreetAddress(body = body, excludedSpans = excludedSpans)
        val result =
            if (calendarEvent == null && streetAddress == null) {
                EMPTY_CANDIDATES
            } else {
                MessageActionChipCandidates(
                    calendarEvent = calendarEvent,
                    streetAddress = streetAddress,
                )
            }
        if (cacheKey != null) {
            extractionCache.put(cacheKey, result)
        }
        return result
    }

    private fun shouldBypassExtraction(
        body: String,
        isOtpMessage: Boolean,
        isSpamThread: Boolean,
        hasPhishingBanner: Boolean,
    ): Boolean =
        body.isBlank() ||
            isOtpMessage ||
            isSpamThread ||
            hasPhishingBanner ||
            !body.any { ch -> ch in '0'..'9' }

    @Suppress("LongParameterList")
    private fun extractCalendarEvent(
        body: String,
        excludedSpans: List<DetectedLinkSpan>,
        anchorDate: LocalDate,
        anchorTime: LocalTime,
        defaultEventTitle: String,
        zoneId: ZoneId,
    ): ExtractedCalendarEvent? {
        val explicitDate = DateCandidateParser.findExplicitDate(body, excludedSpans, anchorDate)
        val explicitTime = TimeCandidateParser.findExplicitTime(body, excludedSpans)
        val resolved =
            resolveDateTime(
                body = body,
                excludedSpans = excludedSpans,
                anchorDate = anchorDate,
                anchorTime = anchorTime,
                explicitDate = explicitDate,
                explicitTime = explicitTime,
            ) ?: return null

        val (resolvedDateTime, matchedText) = resolved
        val startMillis = resolvedDateTime.atZone(zoneId).toInstant().toEpochMilli()
        return ExtractedCalendarEvent(
            startEpochMillis = startMillis,
            endEpochMillis = startMillis + ONE_HOUR_MILLIS,
            title = deriveEventTitle(body, defaultEventTitle),
            description = body.trim(),
            matchedText = matchedText.trim(),
        )
    }

    @Suppress("LongParameterList")
    private fun resolveDateTime(
        body: String,
        excludedSpans: List<DetectedLinkSpan>,
        anchorDate: LocalDate,
        anchorTime: LocalTime,
        explicitDate: ParsedDateCandidate?,
        explicitTime: ParsedTimeCandidate?,
    ): Pair<LocalDateTime, String>? {
        if (explicitDate != null) {
            val time = explicitTime?.time ?: LocalTime.of(DEFAULT_EVENT_HOUR, 0)
            val label =
                if (explicitTime != null) {
                    "${explicitDate.rawText} ${explicitTime.rawText}"
                } else {
                    explicitDate.rawText
                }
            return LocalDateTime.of(explicitDate.date, time) to label
        }
        if (explicitTime == null) return null

        val relativeDate = DateCandidateParser.findRelativeDate(body, excludedSpans, anchorDate)
        if (relativeDate != null) {
            return LocalDateTime.of(relativeDate.date, explicitTime.time) to
                "${relativeDate.rawText} ${explicitTime.rawText}"
        }
        if (explicitTime.hasMinutes && hasSchedulingCueBefore(body, explicitTime.range.first)) {
            val targetDate =
                if (explicitTime.time.isBefore(anchorTime)) {
                    anchorDate.plusDays(1)
                } else {
                    anchorDate
                }
            return LocalDateTime.of(targetDate, explicitTime.time) to explicitTime.rawText
        }
        return null
    }

    private fun hasSchedulingCueBefore(
        text: String,
        startIndex: Int,
    ): Boolean {
        if (startIndex <= 0) return false
        val prefix = text.substring((startIndex - 12).coerceAtLeast(0), startIndex)
        return SCHEDULING_PREPOSITION_REGEX.containsMatchIn(prefix)
    }

    private fun extractStreetAddress(
        body: String,
        excludedSpans: List<DetectedLinkSpan>,
    ): ExtractedStreetAddress? {
        for (match in STREET_ADDRESS_REGEX.findAll(body)) {
            if (overlapsExcluded(excludedSpans, match.range)) continue
            if (hasCurrencyPrefixBefore(body, match.range.first)) continue
            val cleaned =
                match.value
                    .trim()
                    .trimEnd('.', ',', ';', '!', '?', ')')
                    .replace(WHITESPACE_REGEX, " ")
            if (cleaned.length < 6) continue
            return ExtractedStreetAddress(
                query = cleaned,
                matchedText = cleaned,
            )
        }
        return null
    }

    private fun hasCurrencyPrefixBefore(
        text: String,
        startIndex: Int,
    ): Boolean {
        if (startIndex <= 0) return false
        val prefix = text.substring((startIndex - 8).coerceAtLeast(0), startIndex)
        return CURRENCY_PREFIX_REGEX.containsMatchIn(prefix)
    }

    private fun deriveEventTitle(
        body: String,
        fallbackTitle: String,
    ): String {
        val firstLine =
            body
                .lineSequence()
                .map(String::trim)
                .firstOrNull(String::isNotEmpty)
                ?.replace(WHITESPACE_REGEX, " ")
                .orEmpty()
        if (firstLine.isEmpty()) return fallbackTitle
        return if (firstLine.length <= MAX_TITLE_LENGTH) {
            firstLine
        } else {
            firstLine.take(MAX_TITLE_LENGTH - 1).trimEnd() + "…"
        }
    }
}

private object DateCandidateParser {
    private const val DEFAULT_YEAR_ROLLOVER_GRACE_DAYS = 14L
    private const val MONTH_ABBREVIATION_LENGTH = 3

    private val ISO_DATE_REGEX = Regex("""\b(20\d{2})-(\d{2})-(\d{2})\b""")
    private val DMY_NUMERIC_REGEX =
        Regex("""\b(0?[1-9]|[12]\d|3[01])[/\-](0?[1-9]|1[0-2])[/\-](20\d{2}|\d{2})\b""")
    private val DMY_ALPHA_REGEX =
        Regex(
            """(?i)\b(0?[1-9]|[12]\d|3[01])(?:st|nd|rd|th)?[\s\-]+""" +
                """(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|""" +
                """aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)""" +
                """(?:[\s,\-]+(20\d{2}|\d{2}))?\b""",
        )
    private val MDY_ALPHA_REGEX =
        Regex(
            """(?i)\b(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|""" +
                """aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)[\s\-]+""" +
                """(0?[1-9]|[12]\d|3[01])(?:st|nd|rd|th)?(?:[\s,\-]+(20\d{2}|\d{2}))?\b""",
        )
    private val RELATIVE_DAY_REGEX = Regex("""(?i)\b(today|tomorrow|tonight)\b""")
    private val WEEKDAY_REGEX =
        Regex(
            """(?i)\b(?:(next|this)\s+)?(monday|tuesday|wednesday|thursday|friday|saturday|sunday|""" +
                """mon|tue|tues|wed|thu|thur|thurs|fri|sat|sun)\b""",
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

    private val WEEKDAYS: Map<String, DayOfWeek> =
        mapOf(
            "mon" to DayOfWeek.MONDAY,
            "monday" to DayOfWeek.MONDAY,
            "tue" to DayOfWeek.TUESDAY,
            "tues" to DayOfWeek.TUESDAY,
            "tuesday" to DayOfWeek.TUESDAY,
            "wed" to DayOfWeek.WEDNESDAY,
            "wednesday" to DayOfWeek.WEDNESDAY,
            "thu" to DayOfWeek.THURSDAY,
            "thur" to DayOfWeek.THURSDAY,
            "thurs" to DayOfWeek.THURSDAY,
            "thursday" to DayOfWeek.THURSDAY,
            "fri" to DayOfWeek.FRIDAY,
            "friday" to DayOfWeek.FRIDAY,
            "sat" to DayOfWeek.SATURDAY,
            "saturday" to DayOfWeek.SATURDAY,
            "sun" to DayOfWeek.SUNDAY,
            "sunday" to DayOfWeek.SUNDAY,
        )

    fun findExplicitDate(
        text: String,
        excludedSpans: List<DetectedLinkSpan>,
        anchorDate: LocalDate,
    ): ParsedDateCandidate? =
        findIsoDate(text, excludedSpans)
            ?: findNumericDmy(text, excludedSpans)
            ?: findAlphaDmy(text, excludedSpans, anchorDate)
            ?: findAlphaMdy(text, excludedSpans, anchorDate)

    fun findRelativeDate(
        text: String,
        excludedSpans: List<DetectedLinkSpan>,
        anchorDate: LocalDate,
    ): ParsedDateCandidate? =
        findRelativeKeywordDate(text, excludedSpans, anchorDate)
            ?: findWeekdayDate(text, excludedSpans, anchorDate)

    private fun findIsoDate(
        text: String,
        excludedSpans: List<DetectedLinkSpan>,
    ): ParsedDateCandidate? {
        for (match in ISO_DATE_REGEX.findAll(text)) {
            if (overlapsExcluded(excludedSpans, match.range)) continue
            val year = match.groupValues[1].toIntOrNull() ?: continue
            val month = match.groupValues[2].toIntOrNull() ?: continue
            val day = match.groupValues[3].toIntOrNull() ?: continue
            val date = runCatching { LocalDate.of(year, month, day) }.getOrNull() ?: continue
            return ParsedDateCandidate(date = date, range = match.range, rawText = match.value)
        }
        return null
    }

    private fun findNumericDmy(
        text: String,
        excludedSpans: List<DetectedLinkSpan>,
    ): ParsedDateCandidate? {
        for (match in DMY_NUMERIC_REGEX.findAll(text)) {
            if (overlapsExcluded(excludedSpans, match.range)) continue
            val day = match.groupValues[1].toIntOrNull() ?: continue
            val month = match.groupValues[2].toIntOrNull() ?: continue
            val rawYear = match.groupValues[3].toIntOrNull() ?: continue
            val date = runCatching { LocalDate.of(expandYear(rawYear), month, day) }.getOrNull() ?: continue
            return ParsedDateCandidate(date = date, range = match.range, rawText = match.value)
        }
        return null
    }

    private fun findAlphaDmy(
        text: String,
        excludedSpans: List<DetectedLinkSpan>,
        anchorDate: LocalDate,
    ): ParsedDateCandidate? {
        for (match in DMY_ALPHA_REGEX.findAll(text)) {
            if (overlapsExcluded(excludedSpans, match.range)) continue
            val day = match.groupValues[1].toIntOrNull() ?: continue
            val month = resolveMonth(match.groupValues[2]) ?: continue
            val year = resolveYear(match.groupValues[3].toIntOrNull(), month, day, anchorDate)
            val date = runCatching { LocalDate.of(year, month, day) }.getOrNull() ?: continue
            return ParsedDateCandidate(date = date, range = match.range, rawText = match.value)
        }
        return null
    }

    private fun findAlphaMdy(
        text: String,
        excludedSpans: List<DetectedLinkSpan>,
        anchorDate: LocalDate,
    ): ParsedDateCandidate? {
        for (match in MDY_ALPHA_REGEX.findAll(text)) {
            if (overlapsExcluded(excludedSpans, match.range)) continue
            val month = resolveMonth(match.groupValues[1]) ?: continue
            val day = match.groupValues[2].toIntOrNull() ?: continue
            val year = resolveYear(match.groupValues[3].toIntOrNull(), month, day, anchorDate)
            val date = runCatching { LocalDate.of(year, month, day) }.getOrNull() ?: continue
            return ParsedDateCandidate(date = date, range = match.range, rawText = match.value)
        }
        return null
    }

    private fun findRelativeKeywordDate(
        text: String,
        excludedSpans: List<DetectedLinkSpan>,
        anchorDate: LocalDate,
    ): ParsedDateCandidate? {
        for (match in RELATIVE_DAY_REGEX.findAll(text)) {
            if (overlapsExcluded(excludedSpans, match.range)) continue
            val date =
                if (match.groupValues[1].equals("tomorrow", ignoreCase = true)) {
                    anchorDate.plusDays(1)
                } else {
                    anchorDate
                }
            return ParsedDateCandidate(date = date, range = match.range, rawText = match.value)
        }
        return null
    }

    private fun findWeekdayDate(
        text: String,
        excludedSpans: List<DetectedLinkSpan>,
        anchorDate: LocalDate,
    ): ParsedDateCandidate? {
        for (match in WEEKDAY_REGEX.findAll(text)) {
            if (overlapsExcluded(excludedSpans, match.range)) continue
            val qualifier = match.groupValues[1].lowercase(Locale.ROOT)
            val targetDay = WEEKDAYS[match.groupValues[2].lowercase(Locale.ROOT)] ?: continue
            val delta = ((targetDay.value - anchorDate.dayOfWeek.value) + 7) % 7
            val daysToAdd =
                when {
                    delta == 0 && qualifier == "this" -> 0L
                    delta == 0 -> 7L
                    qualifier == "next" && delta <= 2 -> (delta + 7).toLong()
                    else -> delta.toLong()
                }
            return ParsedDateCandidate(
                date = anchorDate.plusDays(daysToAdd),
                range = match.range,
                rawText = match.value,
            )
        }
        return null
    }

    private fun resolveYear(
        rawYear: Int?,
        month: Month,
        day: Int,
        anchorDate: LocalDate,
    ): Int {
        if (rawYear != null) return expandYear(rawYear)
        val candidate = runCatching { LocalDate.of(anchorDate.year, month, day) }.getOrNull()
        return if (candidate != null && candidate.isBefore(anchorDate.minusDays(DEFAULT_YEAR_ROLLOVER_GRACE_DAYS))) {
            anchorDate.year + 1
        } else {
            anchorDate.year
        }
    }

    private fun resolveMonth(token: String): Month? = MONTHS[token.lowercase(Locale.ROOT).take(MONTH_ABBREVIATION_LENGTH)]
}

private fun expandYear(rawYear: Int): Int = if (rawYear < 100) 2000 + rawYear else rawYear

private object TimeCandidateParser {
    private val TIME_12H_REGEX =
        Regex("""(?i)(?<![:\d])(1[0-2]|0?[1-9])(?::([0-5]\d))?\s*(a\.?m\.?|p\.?m\.?)\b""")
    private val TIME_24H_REGEX =
        Regex("""(?<![:\d.])([01]?\d|2[0-3]):([0-5]\d)(?![:\d])""")

    fun findExplicitTime(
        text: String,
        excludedSpans: List<DetectedLinkSpan>,
    ): ParsedTimeCandidate? = find12HourTime(text, excludedSpans) ?: find24HourTime(text, excludedSpans)

    private fun find12HourTime(
        text: String,
        excludedSpans: List<DetectedLinkSpan>,
    ): ParsedTimeCandidate? {
        for (match in TIME_12H_REGEX.findAll(text)) {
            if (overlapsExcluded(excludedSpans, match.range)) continue
            val rawHour = match.groupValues[1].toIntOrNull() ?: continue
            val minuteText = match.groupValues[2]
            val minute = minuteText.toIntOrNull() ?: 0
            val hour24 = to24Hour(rawHour, match.groupValues[3])
            val parsed = runCatching { LocalTime.of(hour24, minute) }.getOrNull() ?: continue
            return ParsedTimeCandidate(
                time = parsed,
                range = match.range,
                rawText = match.value.trim(),
                hasMinutes = minuteText.isNotEmpty(),
            )
        }
        return null
    }

    private fun find24HourTime(
        text: String,
        excludedSpans: List<DetectedLinkSpan>,
    ): ParsedTimeCandidate? {
        for (match in TIME_24H_REGEX.findAll(text)) {
            if (overlapsExcluded(excludedSpans, match.range)) continue
            val hour = match.groupValues[1].toIntOrNull() ?: continue
            val minute = match.groupValues[2].toIntOrNull() ?: continue
            val parsed = runCatching { LocalTime.of(hour, minute) }.getOrNull() ?: continue
            return ParsedTimeCandidate(
                time = parsed,
                range = match.range,
                rawText = match.value.trim(),
                hasMinutes = true,
            )
        }
        return null
    }

    private fun to24Hour(
        rawHour: Int,
        meridiem: String,
    ): Int =
        if (meridiem.lowercase(Locale.ROOT).startsWith("a")) {
            if (rawHour == 12) 0 else rawHour
        } else {
            if (rawHour == 12) 12 else rawHour + 12
        }
}

private fun overlapsExcluded(
    excludedSpans: List<DetectedLinkSpan>,
    range: IntRange,
): Boolean {
    val start = range.first
    val end = range.last + 1
    return excludedSpans.any { span -> start < span.end && end > span.start }
}
