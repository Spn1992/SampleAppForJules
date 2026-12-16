package com.mysmsapp.privatesms.intelligence.extractors

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.Month
import java.time.ZoneId
import java.util.Locale

internal data class ExtractionContext(
    val input: SmartCardInput,
    val body: String,
    val lower: String,
    val entityCode: String,
    val anchorMillis: Long,
    val numericSmsId: Long?,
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
    val IST_ZONE: ZoneId = ZoneId.of("Asia/Kolkata")

    val BOOKING_REF_REGEX =
        Regex("(?i)\\b(?:booking|ticket|ref|order|appointment|id|pnr)(?:\\s*(?:no|id|ref|#|:|-))?\\s*([A-Z0-9]{5,14})\\b")
    val ACCOUNT_OR_POLICY_REF_REGEX =
        Regex("(?i)\\b(?:ca|consumer|account|a/c|policy|loan)(?:\\s*(?:no|number|id|#|:|-))?\\s*([A-Z0-9X]{4,16})\\b")
    val DUE_DATE_CUE_REGEX =
        Regex("\\b(due\\s*(?:date|by|on)|pay\\s*by|last\\s*date|payable\\s*by)\\b")
    val ROUTE_TO_REGEX =
        Regex("(?i)\\bfrom\\s+([A-Za-z]{3,16}(?:\\s+[A-Za-z]{2,12})?)\\s+to\\s+([A-Za-z]{3,16}(?:\\s+[A-Za-z]{2,12})?)\\b")

    private val AMOUNT_REGEX = Regex("(?i)(?:rs\\.?|inr|₹)\\s*([0-9][0-9,]*(?:\\.\\d{1,2})?)")
    private val ISO_DATE_REGEX = Regex("\\b(20\\d{2})-(\\d{2})-(\\d{2})\\b")
    private val DMY_ALPHA_REGEX =
        Regex("(?i)\\b(\\d{1,2})[-\\s](Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)[a-z]*(?:[-\\s,]+(\\d{2,4}))?\\b")
    private val MDY_ALPHA_REGEX =
        Regex(
            "(?i)\\b(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)[a-z]*\\s+(\\d{1,2})(?:st|nd|rd|th)?(?:[,\\s]+(\\d{2,4}))?\\b",
        )
    private val DMY_NUMERIC_REGEX = Regex("\\b(\\d{1,2})[-/](\\d{1,2})[-/](\\d{2,4})\\b")
    private val TIME_12H_REGEX = Regex("(?i)\\b(\\d{1,2}):(\\d{2})\\s*(AM|PM)\\b")
    private val TIME_24H_REGEX = Regex("(?i)\\b([01]?\\d|2[0-3]):([0-5]\\d)(?:\\s*hrs)?\\b")

    private val MONTHS =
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
            alertTriggerEpochMillis = computeAlertTriggers(spec.category, spec.eventEpochMillis, ctx.anchorMillis),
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
    ): Long? {
        val anchorDate = Instant.ofEpochMilli(anchorMillis).atZone(IST_ZONE).toLocalDate()
        val parsedDate = parseDate(body, anchorDate) ?: return null
        val parsedTime = parseTime(body) ?: LocalTime.of(defaultHour, defaultMinute)
        return parsedDate
            .atTime(parsedTime)
            .atZone(IST_ZONE)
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
    ): List<Long> {
        val eventZoned = Instant.ofEpochMilli(eventEpochMillis).atZone(IST_ZONE)
        val candidates =
            when (category) {
                SmartCardCategory.UTILITY_BILL,
                SmartCardCategory.CREDIT_CARD_BILL,
                SmartCardCategory.LOAN_EMI,
                SmartCardCategory.INSURANCE_RENEWAL,
                ->
                    listOf(
                        atIstMorning(eventZoned.toLocalDate().minusDays(3)),
                        atIstMorning(eventZoned.toLocalDate()),
                    )

                SmartCardCategory.TRAIN,
                SmartCardCategory.FLIGHT,
                SmartCardCategory.BUS,
                SmartCardCategory.HOTEL,
                ->
                    listOf(
                        atIstMorning(eventZoned.toLocalDate().minusDays(1)),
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

    private fun atIstMorning(date: LocalDate): Long =
        date
            .atTime(9, 0)
            .atZone(IST_ZONE)
            .toInstant()
            .toEpochMilli()

    private fun parseDate(
        body: String,
        anchorDate: LocalDate,
    ): LocalDate? {
        val lower = body.lowercase(Locale.ROOT)
        if (lower.contains("tomorrow")) return anchorDate.plusDays(1)
        if (lower.contains("today")) return anchorDate
        return parseIsoDate(body, ISO_DATE_REGEX)
            ?: parseAlphaDmyDate(body, anchorDate, DMY_ALPHA_REGEX, MONTHS)
            ?: parseAlphaMdyDate(body, anchorDate, MDY_ALPHA_REGEX, MONTHS)
            ?: parseNumericDmyDate(body, DMY_NUMERIC_REGEX)
    }

    private fun parseTime(body: String): LocalTime? {
        TIME_12H_REGEX.find(body)?.let { match ->
            var hour = match.groupValues[1].toInt()
            val minute = match.groupValues[2].toInt()
            val meridiem = match.groupValues[3].uppercase(Locale.ROOT)
            if (meridiem == "PM" && hour < 12) hour += 12
            if (meridiem == "AM" && hour == 12) hour = 0
            return runCatching { LocalTime.of(hour, minute) }.getOrNull()
        }
        TIME_24H_REGEX.find(body)?.let { match ->
            return runCatching {
                LocalTime.of(match.groupValues[1].toInt(), match.groupValues[2].toInt())
            }.getOrNull()
        }
        return null
    }
}

private fun parseIsoDate(
    body: String,
    regex: Regex,
): LocalDate? =
    regex.find(body)?.let { match ->
        runCatching {
            LocalDate.of(match.groupValues[1].toInt(), match.groupValues[2].toInt(), match.groupValues[3].toInt())
        }.getOrNull()
    }

private fun parseAlphaDmyDate(
    body: String,
    anchorDate: LocalDate,
    regex: Regex,
    months: Map<String, Month>,
): LocalDate? =
    regex.find(body)?.let { match ->
        val day = match.groupValues[1].toInt()
        val month = months[match.groupValues[2].take(3).lowercase(Locale.ROOT)] ?: return null
        val year = resolveSmartCardYear(match.groupValues[3], month, day, anchorDate)
        runCatching { LocalDate.of(year, month, day) }.getOrNull()
    }

private fun parseAlphaMdyDate(
    body: String,
    anchorDate: LocalDate,
    regex: Regex,
    months: Map<String, Month>,
): LocalDate? =
    regex.find(body)?.let { match ->
        val month = months[match.groupValues[1].take(3).lowercase(Locale.ROOT)] ?: return null
        val day = match.groupValues[2].toInt()
        val year = resolveSmartCardYear(match.groupValues[3], month, day, anchorDate)
        runCatching { LocalDate.of(year, month, day) }.getOrNull()
    }

private fun parseNumericDmyDate(
    body: String,
    regex: Regex,
): LocalDate? =
    regex.find(body)?.let { match ->
        val day = match.groupValues[1].toInt()
        val month = match.groupValues[2].toInt()
        val yearRaw = match.groupValues[3]
        val year = if (yearRaw.length == 2) 2000 + yearRaw.toInt() else yearRaw.toInt()
        runCatching { LocalDate.of(year, month, day) }.getOrNull()
    }

private fun resolveSmartCardYear(
    yearRaw: String,
    month: Month,
    day: Int,
    anchorDate: LocalDate,
): Int {
    if (yearRaw.isNotBlank()) {
        val parsed = yearRaw.toInt()
        return if (yearRaw.length == 2) 2000 + parsed else parsed
    }
    val thisYear = runCatching { LocalDate.of(anchorDate.year, month, day) }.getOrNull()
    return if (thisYear != null && thisYear.isBefore(anchorDate.minusDays(7))) {
        anchorDate.year + 1
    } else {
        anchorDate.year
    }
}
