package com.mysmsapp.privatesms.core.common

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * Deterministic merchant canonicalizer used for 48-hour AutoPay notice -> settlement matching
 * and user merchant link overrides.
 */
object MerchantNormalizer {
    private val CORPORATE_TOKENS =
        setOf(
            "pvt",
            "ltd",
            "limited",
            "private",
            "india",
            "ind",
            "inc",
            "llp",
            "autopay",
            "emandate",
            "mandate",
            "services",
            "service",
            "payments",
            "payment",
            "online",
            "entertainment",
            "retail",
            "avenues",
            "supermarts",
            "supermart",
            "billdesk",
            "razorpay",
            "payu",
            "upi",
        )

    private val NON_ALPHANUM = Regex("[^a-z0-9 ]")
    private val MULTI_SPACE = Regex("\\s+")

    private val BRAND_ALIASES =
        mapOf(
            "netflixcom" to "netflix",
            "netflixentertainment" to "netflix",
            "bescomblr" to "bescom",
            "bangaloreelectricity" to "bescom",
            "bescomelectricity" to "bescom",
            "avenuesupermarts" to "dmart",
            "dmartindia" to "dmart",
            "innovativeretail" to "bigbasket",
            "bigbasketcom" to "bigbasket",
            "sbicardbill" to "sbicard",
            "sbicards" to "sbicard",
            "paytmwallet" to "paytmwallet",
            "one97paytm" to "paytmwallet",
            "cultfitgym" to "annualgymplan",
            "annualgym" to "annualgymplan",
        )

    fun normalize(rawMerchant: String): String {
        val withoutVpaDomain =
            rawMerchant
                .trim()
                .lowercase(Locale.ENGLISH)
                .substringBefore("@")
                .replace('.', ' ')
                .replace('-', ' ')
                .replace('_', ' ')

        val cleaned =
            NON_ALPHANUM
                .replace(withoutVpaDomain, " ")
                .replace(MULTI_SPACE, " ")
                .trim()

        if (cleaned.isEmpty()) return "unknown"

        val filteredTokens =
            cleaned
                .split(" ")
                .filter { it.isNotBlank() && it !in CORPORATE_TOKENS }

        val joined =
            (if (filteredTokens.isEmpty()) cleaned.split(" ") else filteredTokens)
                .joinToString("")

        return BRAND_ALIASES[joined] ?: joined
    }

    private const val MIN_SUBSTRING_MATCH_LENGTH = 5

    fun areNormalizedEquivalent(
        normalizedFirst: String,
        normalizedSecond: String,
    ): Boolean {
        if (normalizedFirst == normalizedSecond) return true
        return (
            normalizedFirst.length >= MIN_SUBSTRING_MATCH_LENGTH &&
                normalizedSecond.length >= MIN_SUBSTRING_MATCH_LENGTH
        ) &&
            (normalizedFirst.contains(normalizedSecond) || normalizedSecond.contains(normalizedFirst))
    }

    fun toDisplayTitle(rawMerchant: String): String {
        val trimmed = rawMerchant.trim()
        if (trimmed.isEmpty()) return "Unknown Merchant"
        val lower = trimmed.lowercase(Locale.ENGLISH)
        return when {
            lower.contains("netflix") -> "Netflix"
            lower.contains("bescom") -> "BESCOM Electricity"
            lower.contains("dmart") || lower.contains("d-mart") || lower.contains("avenue supermarts") -> "DMart"
            lower.contains("bigbasket") -> "BigBasket"
            lower.contains("annual gym") || lower.contains("gym plan") -> "Annual Gym Plan"
            lower.contains("sbicard") || lower.contains("sbi card") || lower.contains("sbi rupay") -> "SBI Card Bill Settlement"
            lower.contains("paytm wallet") || lower.contains("paytmaddmoney") || lower.contains("paytm") -> "Paytm Wallet Load"
            lower.contains("swiggy") -> "Swiggy"
            lower.contains("namma metro") || lower.contains("bmrc") || lower.contains("metro") -> "Namma Metro"
            else ->
                trimmed.split(MULTI_SPACE).joinToString(" ") { token ->
                    if (token.length <= 3 && token.all { it.isUpperCase() }) {
                        token
                    } else {
                        token.lowercase(Locale.ENGLISH).replaceFirstChar { it.titlecase(Locale.ENGLISH) }
                    }
                }
        }
    }
}

data class MaskedAmountDisplay(
    val visualText: String,
    val spokenText: String,
)

@Suppress("TooManyFunctions")
object InrCurrencyFormatter {
    const val DEFAULT_CURRENCY_CODE: String = "INR"

    private val ZERO_DECIMAL_CURRENCIES: Set<String> =
        setOf("JPY", "KRW", "VND", "CLP", "ISK", "HUF", "TWD")

    fun normalizeCurrencyCode(currencyCode: String?): String =
        currencyCode?.trim()?.uppercase(Locale.ENGLISH)?.takeIf { it.isNotEmpty() } ?: DEFAULT_CURRENCY_CODE

    fun isZeroDecimalCurrency(currencyCode: String): Boolean = normalizeCurrencyCode(currencyCode) in ZERO_DECIMAL_CURRENCIES

    fun currencySymbolOrPrefix(currencyCode: String): String =
        when (val code = normalizeCurrencyCode(currencyCode)) {
            "INR" -> "₹"
            "USD" -> "$"
            "EUR" -> "€"
            "GBP" -> "£"
            "JPY" -> "¥"
            else -> "$code "
        }

    fun formatRupeesFromPaise(
        paise: Long,
        showNegativeSign: Boolean = false,
    ): String {
        val negative = paise < 0 || showNegativeSign
        val absPaise = abs(paise)
        val wholeRupees = absPaise / 100L
        val paisePart = absPaise % 100L
        val formattedWhole = formatIndianGrouping(wholeRupees)
        val suffix = if (paisePart == 0L) "" else ".${paisePart.toString().padStart(2, '0')}"
        val prefix = if (negative && absPaise > 0L) "-₹" else "₹"
        return "$prefix$formattedWhole$suffix"
    }

    /**
     * Formats a minor-unit amount for any ISO-4217 currency code.
     *
     * - `INR` retains `₹` and Indian digit grouping (`1,23,456.78`).
     * - Zero-decimal currencies such as `JPY` treat [amountMinorUnits] as whole units (`¥12,500`).
     * - Other foreign currencies use standard 3-digit grouping with two decimals (`$20.00`, `AED 1,250.50`).
     */
    fun formatAmount(
        amountMinorUnits: Long,
        currencyCode: String = DEFAULT_CURRENCY_CODE,
        showNegativeSign: Boolean = false,
    ): String {
        val code = normalizeCurrencyCode(currencyCode)
        if (code == DEFAULT_CURRENCY_CODE) {
            return formatRupeesFromPaise(amountMinorUnits, showNegativeSign = showNegativeSign)
        }
        val negative = amountMinorUnits < 0L || showNegativeSign
        val absMinor = abs(amountMinorUnits)
        val signPrefix = if (negative && absMinor > 0L) "-" else ""
        val symbolOrPrefix = currencySymbolOrPrefix(code)
        if (isZeroDecimalCurrency(code)) {
            val formattedWhole = formatStandardGrouping(absMinor)
            return "$signPrefix$symbolOrPrefix$formattedWhole"
        }
        val whole = absMinor / 100L
        val frac = absMinor % 100L
        val formattedWhole = formatStandardGrouping(whole)
        val fracText = frac.toString().padStart(2, '0')
        return "$signPrefix$symbolOrPrefix$formattedWhole.$fracText"
    }

    fun formatMaskedOrValue(
        paise: Long,
        hideBalances: Boolean,
        showNegativeSign: Boolean = false,
    ): String =
        formatMaskedOrValue(
            paise = paise,
            hideBalances = hideBalances,
            showNegativeSign = showNegativeSign,
            currencyCode = DEFAULT_CURRENCY_CODE,
        )

    fun formatMaskedOrValue(
        paise: Long,
        hideBalances: Boolean,
        showNegativeSign: Boolean = false,
        currencyCode: String,
    ): String {
        val code = normalizeCurrencyCode(currencyCode)
        if (hideBalances) {
            return "${currencySymbolOrPrefix(code)}•••••"
        }
        return formatAmount(
            amountMinorUnits = paise,
            currencyCode = code,
            showNegativeSign = showNegativeSign,
        )
    }

    fun formatMaskedAmountDisplay(
        paise: Long,
        hideBalances: Boolean,
        hiddenAmountLabel: String,
        showNegativeSign: Boolean = false,
        currencyCode: String = DEFAULT_CURRENCY_CODE,
    ): MaskedAmountDisplay {
        val code = normalizeCurrencyCode(currencyCode)
        return if (hideBalances) {
            MaskedAmountDisplay(
                visualText = "${currencySymbolOrPrefix(code)}•••••",
                spokenText = hiddenAmountLabel,
            )
        } else {
            val formatted =
                formatAmount(
                    amountMinorUnits = paise,
                    currencyCode = code,
                    showNegativeSign = showNegativeSign,
                )
            MaskedAmountDisplay(
                visualText = formatted,
                spokenText = formatted,
            )
        }
    }

    /**
     * Formats minor-unit amounts as unambiguous plain decimal numbers for CSV exports.
     */
    fun formatDecimalForCsv(
        amountMinorUnits: Long,
        currencyCode: String = DEFAULT_CURRENCY_CODE,
    ): String {
        val code = normalizeCurrencyCode(currencyCode)
        val sign = if (amountMinorUnits < 0L) "-" else ""
        val absMinor = abs(amountMinorUnits)
        if (isZeroDecimalCurrency(code)) {
            return "$sign$absMinor"
        }
        val whole = absMinor / 100L
        val fraction = absMinor % 100L
        return if (fraction < 10L) {
            "$sign$whole.0$fraction"
        } else {
            "$sign$whole.$fraction"
        }
    }

    private fun formatIndianGrouping(number: Long): String {
        val digits = number.toString()
        if (digits.length <= 3) return digits
        val lastThree = digits.takeLast(3)
        var remaining = digits.dropLast(3)
        val groups = mutableListOf<String>()
        while (remaining.length > 2) {
            groups.add(0, remaining.takeLast(2))
            remaining = remaining.dropLast(2)
        }
        if (remaining.isNotEmpty()) {
            groups.add(0, remaining)
        }
        return groups.joinToString(",") + "," + lastThree
    }

    private fun formatStandardGrouping(number: Long): String {
        val digits = number.toString()
        if (digits.length <= 3) return digits
        val sb = StringBuilder(digits.length + digits.length / 3)
        val firstGroupLen = digits.length % 3
        if (firstGroupLen > 0) {
            sb.append(digits, 0, firstGroupLen)
        }
        var idx = firstGroupLen
        while (idx < digits.length) {
            if (sb.isNotEmpty()) sb.append(',')
            sb.append(digits, idx, idx + 3)
            idx += 3
        }
        return sb.toString()
    }
}

internal class LocaleDateTimeFormatterCache(
    private val pattern: String,
    initialEntries: Map<Locale, DateTimeFormatter> = emptyMap(),
) {
    private val cache = ConcurrentHashMap<Locale, DateTimeFormatter>(initialEntries)

    fun forLocale(locale: Locale = Locale.getDefault()): DateTimeFormatter =
        cache.computeIfAbsent(locale) { DateTimeFormatter.ofPattern(pattern, it) }
}

@Suppress("TooManyFunctions")
object SmsDateFormatter {
    private val INDIA_ZONE: ZoneId = ZoneId.of("Asia/Kolkata")
    private val MULTI_SPACE: Regex = Regex("\\s+")
    private const val SHORT_DAY_MONTH_PATTERN = "d MMM"
    private const val MONTH_YEAR_PATTERN = "MMM yyyy"
    private val MONTH_YEAR_ENGLISH_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern(MONTH_YEAR_PATTERN, Locale.ENGLISH)
    internal val dayMonthFormatters = LocaleDateTimeFormatterCache(SHORT_DAY_MONTH_PATTERN)
    internal val monthYearFormatters =
        LocaleDateTimeFormatterCache(
            pattern = MONTH_YEAR_PATTERN,
            initialEntries = mapOf(Locale.ENGLISH to MONTH_YEAR_ENGLISH_FMT),
        )
    private val DD_MM_YYYY_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd-MM-yyyy", Locale.ENGLISH)
    private val D_M_YYYY_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("d-M-yyyy", Locale.ENGLISH)
    private val DD_MM_YY_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd-MM-yy", Locale.ENGLISH)
    private val D_M_YY_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("d-M-yy", Locale.ENGLISH)
    private val DD_MMM_YYYY_FMT: DateTimeFormatter = caseInsensitiveFormatter("dd-MMM-yyyy")
    private val D_MMM_YYYY_FMT: DateTimeFormatter = caseInsensitiveFormatter("d-MMM-yyyy")
    private val DD_MMM_YY_FMT: DateTimeFormatter = caseInsensitiveFormatter("dd-MMM-yy")
    private val D_MMM_YY_FMT: DateTimeFormatter = caseInsensitiveFormatter("d-MMM-yy")
    private val DD_SPACE_MMM_YYYY_FMT: DateTimeFormatter = caseInsensitiveFormatter("dd MMM yyyy")
    private val D_SPACE_MMM_YYYY_FMT: DateTimeFormatter = caseInsensitiveFormatter("d MMM yyyy")
    private val DD_SPACE_MMM_YY_FMT: DateTimeFormatter = caseInsensitiveFormatter("dd MMM yy")
    private val D_SPACE_MMM_YY_FMT: DateTimeFormatter = caseInsensitiveFormatter("d MMM yy")
    private val YYYY_MM_DD_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ENGLISH)

    private fun caseInsensitiveFormatter(pattern: String): DateTimeFormatter =
        DateTimeFormatterBuilder()
            .parseCaseInsensitive()
            .appendPattern(pattern)
            .toFormatter(Locale.ENGLISH)

    fun formatDayMonth(epochMillis: Long): String =
        Instant
            .ofEpochMilli(epochMillis)
            .atZone(INDIA_ZONE)
            .format(dayMonthFormatters.forLocale(Locale.getDefault()))

    fun formatMonthYear(epochMillis: Long): String =
        Instant
            .ofEpochMilli(epochMillis)
            .atZone(INDIA_ZONE)
            .format(monthYearFormatters.forLocale(Locale.getDefault()))

    const val DEFAULT_FINANCIAL_MONTH_START_DAY: Int = 1
    const val MIN_FINANCIAL_MONTH_START_DAY: Int = 1
    const val MAX_FINANCIAL_MONTH_START_DAY: Int = 28

    fun normalizeFinancialMonthStartDay(startDay: Int): Int =
        startDay.coerceIn(MIN_FINANCIAL_MONTH_START_DAY, MAX_FINANCIAL_MONTH_START_DAY)

    fun yearMonthOf(epochMillis: Long): YearMonth = YearMonth.from(Instant.ofEpochMilli(epochMillis).atZone(INDIA_ZONE))

    fun financialCycleYearMonthOf(
        epochMillis: Long,
        startDay: Int = DEFAULT_FINANCIAL_MONTH_START_DAY,
        zoneId: ZoneId = INDIA_ZONE,
    ): YearMonth {
        val normalizedStartDay = normalizeFinancialMonthStartDay(startDay)
        val localDate = Instant.ofEpochMilli(epochMillis).atZone(zoneId).toLocalDate()
        val calendarYm = YearMonth.from(localDate)
        return if (normalizedStartDay == DEFAULT_FINANCIAL_MONTH_START_DAY || localDate.dayOfMonth >= normalizedStartDay) {
            calendarYm
        } else {
            calendarYm.minusMonths(1)
        }
    }

    fun financialCycleDateRange(
        cycleYearMonth: YearMonth,
        startDay: Int = DEFAULT_FINANCIAL_MONTH_START_DAY,
    ): Pair<LocalDate, LocalDate> {
        val normalizedStartDay = normalizeFinancialMonthStartDay(startDay)
        val startDate = cycleYearMonth.atDay(normalizedStartDay)
        val endInclusiveDate = cycleYearMonth.plusMonths(1).atDay(normalizedStartDay).minusDays(1)
        return startDate to endInclusiveDate
    }

    fun parseMonthYearOrNull(monthLabel: String): YearMonth? {
        val trimmed = monthLabel.trim()
        if (trimmed.isEmpty()) return null
        val locale = Locale.getDefault()
        val localeFormatter = monthYearFormatters.forLocale(locale)
        return runCatching { YearMonth.parse(trimmed, localeFormatter) }.getOrNull()
            ?: if (locale != Locale.ENGLISH) {
                runCatching { YearMonth.parse(trimmed, MONTH_YEAR_ENGLISH_FMT) }.getOrNull()
            } else {
                null
            }
    }

    fun monthEpochBounds(yearMonth: YearMonth): Pair<Long, Long> =
        financialCycleEpochBounds(
            cycleYearMonth = yearMonth,
            startDay = DEFAULT_FINANCIAL_MONTH_START_DAY,
            zoneId = INDIA_ZONE,
        )

    fun financialCycleEpochBounds(
        cycleYearMonth: YearMonth,
        startDay: Int = DEFAULT_FINANCIAL_MONTH_START_DAY,
        zoneId: ZoneId = INDIA_ZONE,
    ): Pair<Long, Long> {
        val normalizedStartDay = normalizeFinancialMonthStartDay(startDay)
        val startInclusive =
            cycleYearMonth
                .atDay(normalizedStartDay)
                .atStartOfDay(zoneId)
                .toInstant()
                .toEpochMilli()
        val endExclusive =
            cycleYearMonth
                .plusMonths(1)
                .atDay(normalizedStartDay)
                .atStartOfDay(zoneId)
                .toInstant()
                .toEpochMilli()
        return startInclusive to endExclusive
    }

    fun parseIndianDateToEpochMillis(
        dateToken: String,
        defaultYear: Int = 2026,
        referenceEpochMillis: Long? = null,
    ): Long? {
        val cleaned =
            dateToken
                .trim()
                .replace('/', '-')
                .replace(',', ' ')
                .replace(MULTI_SPACE, " ")
        if (cleaned.isEmpty()) return null

        val referenceDate =
            referenceEpochMillis?.let {
                Instant.ofEpochMilli(it).atZone(INDIA_ZONE).toLocalDate()
            }
        val localDate = parseIndianLocalDate(cleaned, defaultYear, referenceDate) ?: return null
        return localDate
            .atTime(9, 0)
            .atZone(INDIA_ZONE)
            .toInstant()
            .toEpochMilli()
    }

    private fun parseIndianLocalDate(
        cleaned: String,
        defaultYear: Int,
        referenceDate: LocalDate?,
    ): LocalDate? {
        val hasDash = '-' in cleaned
        val hasSpace = ' ' in cleaned
        if (hasDash && !hasSpace) {
            return parseDashDate(cleaned, defaultYear, referenceDate)
        }
        if (hasSpace && !hasDash) {
            return parseSpaceDate(cleaned, defaultYear, referenceDate)
        }
        return null
    }

    private fun parseDashDate(
        cleaned: String,
        defaultYear: Int,
        referenceDate: LocalDate?,
    ): LocalDate? {
        val parts = cleaned.split('-')
        return when (parts.size) {
            3 -> {
                val fmt = selectDashThreePartFormatter(parts[0], parts[1], parts[2])
                runCatching { LocalDate.parse(cleaned, fmt) }.getOrNull()
            }

            2 -> {
                val fmt = if (parts[0].length == 2) DD_MMM_YYYY_FMT else D_MMM_YYYY_FMT
                parseYearLessDate(cleaned, '-', defaultYear, referenceDate, fmt)
            }

            else -> null
        }
    }

    private fun selectDashThreePartFormatter(
        first: String,
        second: String,
        third: String,
    ): DateTimeFormatter {
        if (first.length == 4) return YYYY_MM_DD_FMT
        val isShortYear = third.length == 2
        val isNumericMonth = second.isNotEmpty() && second.all { it in '0'..'9' }
        return when {
            isNumericMonth && isShortYear ->
                if (first.length == 2 && second.length == 2) DD_MM_YY_FMT else D_M_YY_FMT
            isNumericMonth ->
                if (first.length == 2 && second.length == 2) DD_MM_YYYY_FMT else D_M_YYYY_FMT
            isShortYear ->
                if (first.length == 2) DD_MMM_YY_FMT else D_MMM_YY_FMT
            else ->
                if (first.length == 2) DD_MMM_YYYY_FMT else D_MMM_YYYY_FMT
        }
    }

    private fun parseSpaceDate(
        cleaned: String,
        defaultYear: Int,
        referenceDate: LocalDate?,
    ): LocalDate? {
        val parts = cleaned.split(' ')
        return when (parts.size) {
            3 -> {
                val isShortYear = parts[2].length == 2
                val fmt =
                    when {
                        isShortYear && parts[0].length == 2 -> DD_SPACE_MMM_YY_FMT
                        isShortYear -> D_SPACE_MMM_YY_FMT
                        parts[0].length == 2 -> DD_SPACE_MMM_YYYY_FMT
                        else -> D_SPACE_MMM_YYYY_FMT
                    }
                runCatching { LocalDate.parse(cleaned, fmt) }.getOrNull()
            }

            2 -> {
                val fmt = if (parts[0].length == 2) DD_SPACE_MMM_YYYY_FMT else D_SPACE_MMM_YYYY_FMT
                parseYearLessDate(cleaned, ' ', defaultYear, referenceDate, fmt)
            }

            else -> null
        }
    }

    private fun parseYearLessDate(
        cleaned: String,
        separator: Char,
        defaultYear: Int,
        referenceDate: LocalDate?,
        formatter: DateTimeFormatter,
    ): LocalDate? {
        val candidate =
            runCatching { LocalDate.parse("$cleaned$separator$defaultYear", formatter) }.getOrNull()
                ?: return null
        if (referenceDate != null && candidate.isBefore(referenceDate)) {
            return runCatching { LocalDate.parse("$cleaned$separator${defaultYear + 1}", formatter) }.getOrNull()
        }
        return candidate
    }
}
