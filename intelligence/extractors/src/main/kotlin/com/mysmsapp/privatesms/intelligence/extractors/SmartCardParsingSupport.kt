package com.mysmsapp.privatesms.intelligence.extractors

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
    const val RULE_VERSION = "smart-card-rules-v1"
    private const val ONE_HOUR_MILLIS = 3_600_000L
    private const val MORNING_ALERT_HOUR = 9
    private const val MORNING_ALERT_MINUTE = 0

    val BOOKING_REF_REGEX =
        Regex("(?i)\\b(?:booking|ticket|ref|order|appointment|id|pnr)(?:\\s*(?:no|id|ref|#|:|-))?\\s*([A-Z0-9]{5,14})\\b")
    val ACCOUNT_OR_POLICY_REF_REGEX =
        Regex("(?i)\\b(?:ca|consumer|account|a/c|policy|loan)(?:\\s*(?:no|number|id|#|:|-))?\\s*([A-Z0-9X]{4,16})\\b")
    val DUE_DATE_CUE_REGEX =
        Regex("\\b(due\\s*(?:date|by|on)|pay\\s*by|last\\s*date|payable\\s*by)\\b")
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
            ruleVersion = RULE_VERSION,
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
    ): Long? {
        val timeMatch = parseTimeMatch(body)
        val timeZone = timeMatch?.let { SmsDateParser.parseAdjacentZoneId(body, it.range.last + 1) }
        val initialZone = timeZone ?: zoneId
        val initialAnchorDate = Instant.ofEpochMilli(anchorMillis).atZone(initialZone).toLocalDate()
        val dateMatch = parseDateMatch(body, initialAnchorDate) ?: return null
        val explicitZone = timeZone ?: SmsDateParser.parseAdjacentZoneId(body, dateMatch.range.last + 1)
        val resolvedZone = explicitZone ?: zoneId
        val resolvedDate =
            if (timeZone == null && explicitZone != null && explicitZone != initialZone) {
                val explicitAnchorDate = Instant.ofEpochMilli(anchorMillis).atZone(explicitZone).toLocalDate()
                parseDateMatch(body, explicitAnchorDate)?.date ?: dateMatch.date
            } else {
                dateMatch.date
            }
        val parsedTime = timeMatch?.time ?: LocalTime.of(defaultHour, defaultMinute)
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
    ): ParsedDateMatch? {
        TOMORROW_WORD_REGEX.find(body)?.let { match ->
            return ParsedDateMatch(date = anchorDate.plusDays(1), range = match.range)
        }
        TODAY_WORD_REGEX.find(body)?.let { match ->
            return ParsedDateMatch(date = anchorDate, range = match.range)
        }
        return SmsDateParser.parseIsoDateMatch(body)
            ?: SmsDateParser.parseAlphaDmyMatch(body, anchorDate)
            ?: SmsDateParser.parseAlphaMdyMatch(body, anchorDate)
            ?: SmsDateParser.parseNumericDmyMatch(body)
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
