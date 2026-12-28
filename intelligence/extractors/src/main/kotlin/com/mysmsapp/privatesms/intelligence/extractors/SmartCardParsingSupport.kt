package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.DeliveryStage
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale

internal data class ExtractionContext(
    val input: SmartCardInput,
    val body: String,
    val lower: String,
    val entityCode: String,
    val anchorMillis: Long,
    val numericSmsId: Long?,
    val zoneId: ZoneId,
)

internal data class SmartCardSpec(
    val ruleId: String,
    val category: SmartCardCategory,
    val confidence: ExtractionConfidence,
    val title: String,
    val providerName: String,
    val eventEpochMillis: Long,
    val amountPaise: Long? = null,
    val referenceCode: String? = null,
    val shipmentGroupingKey: String? = null,
    val deliveryStage: DeliveryStage? = null,
)

internal data class ProviderMatcher<T>(
    val bodyTokens: List<String> = emptyList(),
    val entityTokens: List<String> = emptyList(),
    val requiredBodyToken: String? = null,
    val value: T,
) {
    fun matches(
        lower: String,
        entityCode: String,
    ): Boolean {
        val tokenMatch =
            bodyTokens.any { lower.contains(it) } ||
                entityTokens.any { entityCode.contains(it) }
        val requiredOk = requiredBodyToken == null || lower.contains(requiredBodyToken)
        return tokenMatch && requiredOk
    }
}

internal object SmartCardParsingSupport {
    private const val ONE_HOUR_MILLIS = 3_600_000L
    private const val MORNING_ALERT_HOUR = 9
    private const val MORNING_ALERT_MINUTE = 0
    private const val CUE_LOOKAHEAD_CHARS = 48

    val BOOKING_REF_REGEX =
        Regex("(?i)\\b(?:booking|ticket|ref|order|appointment|id|pnr)(?:\\s*(?:no|id|ref|#|:|-))?\\s*([A-Z0-9]{5,14})\\b")
    val ACCOUNT_OR_POLICY_REF_REGEX =
        Regex("(?i)\\b(?:ca|consumer|account|a/c|policy|loan)(?:\\s*(?:no|number|id|#|:|-))?\\s*([A-Z0-9X]{4,16})\\b")
    val DUE_DATE_CUE_REGEX =
        Regex("(?i)\\b(due\\s*(?:date|by|on)|due(?=\\s+(?:today|tomorrow)\\b)|pay\\s*by|last\\s*date|payable\\s*by)\\b")
    val ROUTE_TO_REGEX =
        Regex("(?i)\\bfrom\\s+([A-Za-z]{3,16}(?:\\s+[A-Za-z]{2,12})?)\\s+to\\s+([A-Za-z]{3,16}(?:\\s+[A-Za-z]{2,12})?)\\b")

    private val AMOUNT_REGEX = Regex("(?i)(?:rs\\.?|inr|₹)\\s*([0-9][0-9,]*(?:\\.\\d{1,2})?)")
    private val TIME_12H_REGEX = Regex("(?i)\\b(\\d{1,2}):(\\d{2})\\s*(AM|PM)\\b")
    private val TIME_24H_REGEX = Regex("(?i)\\b([01]?\\d|2[0-3]):([0-5]\\d)(?:\\s*hrs)?\\b")
    private val TOMORROW_WORD_REGEX = Regex("(?i)\\btomorrow\\b")
    private val TODAY_WORD_REGEX = Regex("(?i)\\btoday\\b")

    private data class ParsedTimeMatch(
        val time: LocalTime,
        val range: IntRange,
    )

    fun buildCard(
        ctx: ExtractionContext,
        spec: SmartCardSpec,
    ): ExtractedSmartCard =
        ExtractedSmartCard(
            ruleId = spec.ruleId,
            category = spec.category,
            reminderType = spec.category.reminderType,
            confidence = spec.confidence,
            title = spec.title,
            providerName = spec.providerName,
            eventEpochMillis = spec.eventEpochMillis,
            amountPaise = spec.amountPaise,
            referenceCode = spec.referenceCode,
            sourceSmsId = ctx.input.smsId,
            sourceMessageNumericId = ctx.numericSmsId,
            alertTriggerEpochMillis =
                computeAlertTriggers(
                    category = spec.category,
                    eventEpochMillis = spec.eventEpochMillis,
                    anchorMillis = ctx.anchorMillis,
                    zoneId = ctx.zoneId,
                ),
            shipmentGroupingKey = spec.shipmentGroupingKey,
            deliveryStage = spec.deliveryStage,
        )

    fun extractAmountPaise(body: String): Long? {
        val match = AMOUNT_REGEX.find(body) ?: return null
        val numeric = match.groupValues[1].replace(",", "")
        return runCatching { BigDecimal(numeric).movePointRight(2).longValueExact() }
            .getOrNull()
            ?.takeIf { it > 0L }
    }

    fun parseEventEpochMillis(
        body: String,
        anchorMillis: Long,
        defaultHour: Int,
        defaultMinute: Int,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long? =
        parseEventEpochMillis(
            body = body,
            anchorMillis = anchorMillis,
            defaultTime = LocalTime.of(defaultHour, defaultMinute),
            zoneId = zoneId,
        )

    fun parseEventEpochMillis(
        body: String,
        anchorMillis: Long,
        defaultTime: LocalTime,
        zoneId: ZoneId = ZoneId.systemDefault(),
        preferredCueRegex: Regex? = null,
    ): Long? {
        val timeMatch = parseTimeMatch(body)
        val timeZone = timeMatch?.let { SmsDateParser.parseAdjacentZoneId(body, it.range.last + 1) }
        val initialZone = timeZone ?: zoneId
        val initialAnchorDate = Instant.ofEpochMilli(anchorMillis).atZone(initialZone).toLocalDate()
        val dateMatch = parseDateMatch(body, initialAnchorDate, preferredCueRegex) ?: return null
        val explicitZone = timeZone ?: SmsDateParser.parseAdjacentZoneId(body, dateMatch.range.last + 1)
        val resolvedZone = explicitZone ?: zoneId
        val resolvedDate =
            if (timeZone == null && explicitZone != null && explicitZone != initialZone) {
                val explicitAnchorDate = Instant.ofEpochMilli(anchorMillis).atZone(explicitZone).toLocalDate()
                parseDateMatch(body, explicitAnchorDate, preferredCueRegex)?.date ?: dateMatch.date
            } else {
                dateMatch.date
            }
        val parsedTime = timeMatch?.time ?: defaultTime
        return resolvedDate
            .atTime(parsedTime)
            .atZone(resolvedZone)
            .toInstant()
            .toEpochMilli()
    }

    fun parseNumericSmsId(smsId: String): Long? =
        smsId
            .removePrefix("sms:")
            .removePrefix("mms:")
            .toLongOrNull()

    fun <T> matchProvider(
        matchers: List<ProviderMatcher<T>>,
        lower: String,
        entityCode: String,
    ): T? = matchers.firstOrNull { it.matches(lower, entityCode) }?.value

    private fun computeAlertTriggers(
        category: SmartCardCategory,
        eventEpochMillis: Long,
        anchorMillis: Long,
        zoneId: ZoneId,
    ): List<Long> {
        val eventZoned = Instant.ofEpochMilli(eventEpochMillis).atZone(zoneId)
        val candidates =
            when (category) {
                SmartCardCategory.UTILITY_BILL,
                SmartCardCategory.CREDIT_CARD_BILL,
                SmartCardCategory.LOAN_EMI,
                SmartCardCategory.INSURANCE_RENEWAL,
                ->
                    listOf(
                        atLocalMorning(eventZoned.toLocalDate().minusDays(3), zoneId),
                        atLocalMorning(eventZoned.toLocalDate(), zoneId),
                    )

                SmartCardCategory.TRAIN,
                SmartCardCategory.FLIGHT,
                SmartCardCategory.BUS,
                SmartCardCategory.HOTEL,
                ->
                    listOf(
                        atLocalMorning(eventZoned.toLocalDate().minusDays(1), zoneId),
                        eventEpochMillis - (3 * ONE_HOUR_MILLIS),
                    )

                SmartCardCategory.MOVIE,
                SmartCardCategory.APPOINTMENT,
                -> listOf(eventEpochMillis - (2 * ONE_HOUR_MILLIS))

                SmartCardCategory.PACKAGE_DELIVERY -> listOf(eventEpochMillis)
            }
        val futureTriggers = candidates.filter { it > anchorMillis }.distinct().sorted()
        return futureTriggers.ifEmpty { listOf(eventEpochMillis) }
    }

    private fun atLocalMorning(
        date: LocalDate,
        zoneId: ZoneId,
    ): Long =
        date
            .atTime(MORNING_ALERT_HOUR, MORNING_ALERT_MINUTE)
            .atZone(zoneId)
            .toInstant()
            .toEpochMilli()

    private fun parseDateMatch(
        body: String,
        anchorDate: LocalDate,
        preferredCueRegex: Regex? = null,
    ): ParsedDateMatch? {
        val candidates = collectDateCandidates(body, anchorDate, TOMORROW_WORD_REGEX, TODAY_WORD_REGEX)
        if (candidates.isEmpty()) return null
        if (preferredCueRegex != null) {
            selectCueAnchoredDate(body, candidates, preferredCueRegex, CUE_LOOKAHEAD_CHARS)?.let { return it }
            candidates
                .filter { it.source.isExplicit }
                .maxWithOrNull(compareBy<DateCandidate> { it.match.date }.thenBy { it.match.range.first })
                ?.let { return it.match }
        }
        return candidates
            .minWithOrNull(compareBy<DateCandidate> { it.source.priority }.thenBy { it.match.range.first })
            ?.match
    }

    private fun parseTimeMatch(body: String): ParsedTimeMatch? {
        TIME_12H_REGEX.find(body)?.let { match ->
            var hour = match.groupValues[1].toInt()
            val minute = match.groupValues[2].toInt()
            val meridiem = match.groupValues[3].uppercase(Locale.ROOT)
            if (meridiem == "PM" && hour < 12) hour += 12
            if (meridiem == "AM" && hour == 12) hour = 0
            val time = runCatching { LocalTime.of(hour, minute) }.getOrNull() ?: return null
            return ParsedTimeMatch(time = time, range = match.range)
        }
        TIME_24H_REGEX.find(body)?.let { match ->
            val time =
                runCatching {
                    LocalTime.of(match.groupValues[1].toInt(), match.groupValues[2].toInt())
                }.getOrNull() ?: return null
            return ParsedTimeMatch(time = time, range = match.range)
        }
        return null
    }
}

private enum class DateMatchSource(
    val priority: Int,
    val isExplicit: Boolean,
) {
    TOMORROW(priority = 0, isExplicit = false),
    TODAY(priority = 1, isExplicit = false),
    ISO(priority = 2, isExplicit = true),
    ALPHA_DMY(priority = 3, isExplicit = true),
    ALPHA_MDY(priority = 4, isExplicit = true),
    NUMERIC_DMY(priority = 5, isExplicit = true),
}

private data class DateCandidate(
    val match: ParsedDateMatch,
    val source: DateMatchSource,
)

private data class CueAnchoredCandidate(
    val candidate: DateCandidate,
    val distance: Int,
)

private val CUE_ANCHORED_COMPARATOR =
    compareByDescending<CueAnchoredCandidate> { it.candidate.source.isExplicit }
        .thenBy { it.distance }
        .thenBy { it.candidate.match.range.first }

private fun collectDateCandidates(
    body: String,
    anchorDate: LocalDate,
    tomorrowRegex: Regex,
    todayRegex: Regex,
): List<DateCandidate> {
    val rawCandidates =
        sequenceOf(
            SmsDateParser.findIsoDateMatches(body).map { DateCandidate(it, DateMatchSource.ISO) },
            SmsDateParser.findAlphaDmyMatches(body, anchorDate).map { DateCandidate(it, DateMatchSource.ALPHA_DMY) },
            SmsDateParser.findAlphaMdyMatches(body, anchorDate).map { DateCandidate(it, DateMatchSource.ALPHA_MDY) },
            SmsDateParser.findNumericDmyMatches(body).map { DateCandidate(it, DateMatchSource.NUMERIC_DMY) },
            tomorrowRegex.findAll(body).map { DateCandidate(ParsedDateMatch(anchorDate.plusDays(1), it.range), DateMatchSource.TOMORROW) },
            todayRegex.findAll(body).map { DateCandidate(ParsedDateMatch(anchorDate, it.range), DateMatchSource.TODAY) },
        ).flatten()
    val accepted = mutableListOf<DateCandidate>()
    for (candidate in rawCandidates) {
        val overlapsExisting =
            accepted.any { existing ->
                existing.match.range.first <= candidate.match.range.last &&
                    candidate.match.range.first <= existing.match.range.last
            }
        if (!overlapsExisting) {
            accepted.add(candidate)
        }
    }
    return accepted
}

private fun selectCueAnchoredDate(
    body: String,
    candidates: List<DateCandidate>,
    cueRegex: Regex,
    maxLookaheadChars: Int,
): ParsedDateMatch? =
    cueRegex
        .findAll(body)
        .flatMap { cue ->
            candidates.asSequence().mapNotNull { candidate ->
                val distance = candidate.match.range.first - cue.range.last - 1
                if (distance in 0..maxLookaheadChars) CueAnchoredCandidate(candidate, distance) else null
            }
        }.minWithOrNull(CUE_ANCHORED_COMPARATOR)
        ?.candidate
        ?.match
