package com.mysmsapp.privatesms.feature.search

import java.text.DecimalFormatSymbols
import java.util.Locale

private const val MIN_INDIAN_GROUPING_DIGITS = 2
private const val MAX_GROUPING_DIGITS = 3

internal object SearchAmountParser {
    private const val MAX_DECIMAL_DIGITS = 2
    private const val SPACE_GROUPED_NUMBER_PATTERN = """\d{1,3}(?:[ \u00A0\u202F]\d{3})+(?:[.,]\d{1,2})?"""
    private const val COMPACT_NUMBER_PATTERN = """\d+(?:[.,]\d+)*"""
    private const val AMOUNT_NUMBER_PATTERN = """(?:$SPACE_GROUPED_NUMBER_PATTERN|$COMPACT_NUMBER_PATTERN)"""

    internal val AMOUNT_REGEX =
        Regex(
            pattern =
                "(?i)(?:(\\b(?:rs\\.?|inr|usd|eur|gbp)|₹|\\$|€|£)\\s*($AMOUNT_NUMBER_PATTERN)|" +
                    "\\b($AMOUNT_NUMBER_PATTERN)\\s*((?:inr|rs|rupees|usd|eur|gbp)\\b|rs\\.(?!\\w)|(?:₹|\\$|€|£)(?!\\d)))",
        )

    private val CURRENCY_DEFAULT_GROUPING_SEPARATORS: Map<String, Char> =
        mapOf(
            "EUR" to '.',
            "USD" to ',',
            "GBP" to ',',
            "INR" to ',',
        )

    fun parseBoundInput(
        raw: String,
        locale: Locale = Locale.getDefault(),
    ): AmountBoundInputResult {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return AmountBoundInputResult.Valid(null)
        val parsed = canonicalizeLocalizedAmount(trimmed, locale)?.toDoubleOrNull()
        return if (parsed != null && parsed.isFinite() && parsed >= 0.0) {
            AmountBoundInputResult.Valid(if (parsed == 0.0) 0.0 else parsed)
        } else {
            AmountBoundInputResult.Invalid
        }
    }

    fun hasMatchingCurrencyAmount(
        text: String,
        minAmount: Double? = null,
        maxAmount: Double? = null,
        requiredCurrencyCode: String? = null,
        locale: Locale = Locale.getDefault(),
    ): Boolean {
        if (text.isBlank()) return false
        for (match in AMOUNT_REGEX.findAll(text)) {
            if (matchesCurrencyAmount(match, minAmount, maxAmount, requiredCurrencyCode, locale)) {
                return true
            }
        }
        return false
    }

    private fun matchesCurrencyAmount(
        match: MatchResult,
        minAmount: Double?,
        maxAmount: Double?,
        requiredCurrencyCode: String?,
        locale: Locale,
    ): Boolean {
        val rawCurrency = extractMatchedCurrencyToken(match) ?: return false
        val currencyCode = normalizeMatchedCurrencyToken(rawCurrency) ?: return false
        if (requiredCurrencyCode != null && currencyCode != requiredCurrencyCode) return false
        val rawNumber = extractMatchedNumberToken(match) ?: return false
        val parsedValue = parseSmsAmountToken(rawNumber, currencyCode, locale) ?: return false
        if (!parsedValue.isFinite() || parsedValue < 0.0) return false
        val value = if (parsedValue == 0.0) 0.0 else parsedValue
        return isWithinAmountBounds(value, minAmount, maxAmount)
    }

    fun extractCurrencyAmountEntries(
        text: String,
        locale: Locale = Locale.getDefault(),
    ): List<CurrencyAmountMatch> {
        if (text.isBlank()) return emptyList()
        return AMOUNT_REGEX
            .findAll(text)
            .mapNotNull { match ->
                val rawCurrency = match.groupValues[1].ifEmpty { match.groupValues[4] }
                val rawNumber = match.groupValues[2].ifEmpty { match.groupValues[3] }
                val currencyCode = normalizeMatchedCurrencyToken(rawCurrency) ?: return@mapNotNull null
                val parsedValue =
                    parseSmsAmountToken(rawNumber, currencyCode, locale)
                        ?.takeIf { it.isFinite() && it >= 0.0 }
                        ?: return@mapNotNull null
                CurrencyAmountMatch(
                    value = if (parsedValue == 0.0) 0.0 else parsedValue,
                    currencyCode = currencyCode,
                )
            }.toList()
    }

    private fun canonicalizeLocalizedAmount(
        trimmed: String,
        locale: Locale,
    ): String? {
        val symbols = DecimalFormatSymbols.getInstance(locale)
        val decimalSep = symbols.decimalSeparator
        val groupingSep = symbols.groupingSeparator
        val normalizedRaw =
            if (groupingSep.isWhitespace()) {
                trimmed
                    .replace(' ', groupingSep)
                    .replace('\u00A0', groupingSep)
                    .replace('\u202F', groupingSep)
            } else {
                trimmed
            }
        val decimalCount = normalizedRaw.count { it == decimalSep }
        if (decimalCount > 1) return null
        val decimalIndex = normalizedRaw.indexOf(decimalSep)
        val rawIntegerPart = if (decimalIndex >= 0) normalizedRaw.substring(0, decimalIndex) else normalizedRaw
        val rawFractionPart = if (decimalIndex >= 0) normalizedRaw.substring(decimalIndex + 1) else null
        val hasValidFraction =
            rawFractionPart == null || (rawFractionPart.isNotEmpty() && rawFractionPart.all { it in '0'..'9' })
        val cleanIntegerPart =
            if (hasValidFraction) {
                parseValidGroupedIntegerPart(rawIntegerPart, groupingSep, decimalSep)
            } else {
                null
            }
        return if (cleanIntegerPart != null && (cleanIntegerPart.isNotEmpty() || !rawFractionPart.isNullOrEmpty())) {
            if (rawFractionPart != null) {
                "${cleanIntegerPart.ifEmpty { "0" }}.$rawFractionPart"
            } else {
                cleanIntegerPart
            }
        } else {
            null
        }
    }

    private fun parseSmsAmountToken(
        rawNumber: String,
        currencyCode: String,
        locale: Locale,
    ): Double? {
        val normalized = rawNumber.replace('\u00A0', ' ').replace('\u202F', ' ')
        val hasSpace = normalized.contains(' ')
        val hasComma = normalized.contains(',')
        val hasDot = normalized.contains('.')
        return when {
            hasSpace -> parseSpaceGroupedToken(normalized)
            hasComma && hasDot -> parseMixedSeparatorToken(normalized)
            hasComma -> parseSingleSeparatorToken(normalized, ',', currencyCode, locale)
            hasDot -> parseSingleSeparatorToken(normalized, '.', currencyCode, locale)
            else -> normalized.takeIf { it.isNotEmpty() && it.all { ch -> ch in '0'..'9' } }?.toDoubleOrNull()
        }
    }

    private fun parseSpaceGroupedToken(normalized: String): Double? {
        val hasComma = normalized.contains(',')
        val hasDot = normalized.contains('.')
        if (hasComma && hasDot) return null
        val decimalSep =
            when {
                hasComma -> ','
                hasDot -> '.'
                else -> null
            }
        if (decimalSep == null) {
            return parseValidGroupedIntegerPart(normalized, groupingSep = ' ')?.toDoubleOrNull()
        }
        if (normalized.count { it == decimalSep } > 1) return null
        val sepIndex = normalized.indexOf(decimalSep)
        val rawInt = normalized.substring(0, sepIndex)
        val rawFrac = normalized.substring(sepIndex + 1)
        if (rawFrac.length !in 1..MAX_DECIMAL_DIGITS || !rawFrac.all { it in '0'..'9' }) return null
        val cleanInt = parseValidGroupedIntegerPart(rawInt, groupingSep = ' ', decimalSep = decimalSep) ?: return null
        return if (cleanInt.isNotEmpty()) "$cleanInt.$rawFrac".toDoubleOrNull() else null
    }

    private fun parseMixedSeparatorToken(normalized: String): Double? {
        val lastComma = normalized.lastIndexOf(',')
        val lastDot = normalized.lastIndexOf('.')
        val decimalSep = if (lastComma > lastDot) ',' else '.'
        val groupingSep = if (decimalSep == ',') '.' else ','
        if (normalized.count { it == decimalSep } > 1) return null
        val sepIndex = normalized.indexOf(decimalSep)
        val rawInt = normalized.substring(0, sepIndex)
        val rawFrac = normalized.substring(sepIndex + 1)
        if (rawFrac.length !in 1..MAX_DECIMAL_DIGITS || !rawFrac.all { it in '0'..'9' }) return null
        val cleanInt = parseValidGroupedIntegerPart(rawInt, groupingSep, decimalSep) ?: return null
        return if (cleanInt.isNotEmpty()) "$cleanInt.$rawFrac".toDoubleOrNull() else null
    }

    private fun parseSingleSeparatorToken(
        normalized: String,
        sep: Char,
        currencyCode: String,
        locale: Locale,
    ): Double? {
        val parts = normalized.split(sep)
        if (parts.size > 2) {
            return parseValidGroupedIntegerPart(normalized, groupingSep = sep)?.toDoubleOrNull()
        }
        val intPart = parts[0]
        val tailPart = parts[1]
        val hasValidInt = intPart.isNotEmpty() && intPart.all { it in '0'..'9' }
        val hasValidTail = tailPart.isNotEmpty() && tailPart.all { it in '0'..'9' }
        if (!hasValidInt || !hasValidTail) return null
        return when (tailPart.length) {
            in 1..MAX_DECIMAL_DIGITS -> "$intPart.$tailPart".toDoubleOrNull()
            MAX_GROUPING_DIGITS -> resolveThreeDigitSeparatorToken(intPart, tailPart, sep, currencyCode, locale)
            else -> null
        }
    }

    private fun resolveThreeDigitSeparatorToken(
        intPart: String,
        tailPart: String,
        sep: Char,
        currencyCode: String,
        locale: Locale,
    ): Double? {
        val symbols = DecimalFormatSymbols.getInstance(locale)
        val isGroupingCandidate = intPart.length in 1..MAX_GROUPING_DIGITS
        val currencyGroupingSep = CURRENCY_DEFAULT_GROUPING_SEPARATORS[currencyCode]
        val treatAsGrouping =
            isGroupingCandidate &&
                (sep == symbols.groupingSeparator || sep == currencyGroupingSep)
        return when {
            treatAsGrouping -> "$intPart$tailPart".toDoubleOrNull()
            sep == symbols.decimalSeparator -> "$intPart.$tailPart".toDoubleOrNull()
            isGroupingCandidate -> "$intPart$tailPart".toDoubleOrNull()
            else -> null
        }
    }
}

private fun parseValidGroupedIntegerPart(
    rawIntegerPart: String,
    groupingSep: Char,
    decimalSep: Char? = null,
): String? {
    if (rawIntegerPart.isEmpty()) return ""
    val hasGrouping = groupingSep != decimalSep && rawIntegerPart.contains(groupingSep)
    if (!hasGrouping) {
        return rawIntegerPart.takeIf { it.all { ch -> ch in '0'..'9' } }
    }
    val groups = rawIntegerPart.split(groupingSep)
    val allDigits = groups.all { it.isNotEmpty() && it.all { ch -> ch in '0'..'9' } }
    val firstGroupLen = groups.firstOrNull()?.length ?: 0
    val lastGroupLen = groups.lastOrNull()?.length ?: 0
    val middleGroups = groups.drop(1).dropLast(1)
    val isValidGrouping =
        allDigits &&
            firstGroupLen in 1..MAX_GROUPING_DIGITS &&
            lastGroupLen == MAX_GROUPING_DIGITS &&
            middleGroups.all { it.length == MIN_INDIAN_GROUPING_DIGITS || it.length == MAX_GROUPING_DIGITS }
    return if (isValidGrouping) groups.joinToString(separator = "") else null
}

private fun extractMatchedCurrencyToken(match: MatchResult): String? = match.groups[1]?.value?.ifEmpty { null } ?: match.groups[4]?.value

private fun extractMatchedNumberToken(match: MatchResult): String? = match.groups[2]?.value?.ifEmpty { null } ?: match.groups[3]?.value

private fun normalizeMatchedCurrencyToken(token: String): String? =
    when (token.trim().lowercase(Locale.ROOT).removeSuffix(".")) {
        "₹", "rs", "inr", "rupees" -> "INR"
        "$", "usd" -> "USD"
        "€", "eur" -> "EUR"
        "£", "gbp" -> "GBP"
        else -> null
    }

private fun isWithinAmountBounds(
    value: Double,
    minAmount: Double?,
    maxAmount: Double?,
): Boolean {
    if (minAmount != null && value < minAmount) return false
    if (maxAmount != null && value > maxAmount) return false
    return true
}
