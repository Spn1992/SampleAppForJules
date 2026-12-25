package com.mysmsapp.privatesms.intelligence.rules

import com.mysmsapp.privatesms.core.model.SenderKind
import com.mysmsapp.privatesms.core.model.TraiHeaderInfo
import com.mysmsapp.privatesms.core.model.TraiSuffix
import java.util.Locale

/**
 * Deterministic parser for Indian TRAI TCCCPR DLT headers (e.g. AX-HDFCBK-S, VM-SBIINB-T,
 * GJ-MEESHO-P, AD-UIDAIG-G), legacy alphanumeric headers, 140xxxx telemarketing numbers,
 * 160xxxx transactional/service numbers, carrier shortcodes, personal Indian mobile/landline
 * numbers, and international E.164 numbers.
 */
object TraiHeaderParser {
    // Plain alpha/alphanumeric brand header without operator prefix (e.g. HDFCBK, INDIGO)
    private val ALPHA_SENDER_REGEX =
        Regex("^[A-Z][A-Z0-9]{2,10}$")

    // TRAI 140-series promotional / telemarketing numbering
    private val PROMO_140_REGEX =
        Regex("^(?:\\+?91[-\\s]?)?(140\\d{7})$")

    // TRAI 160-series transactional / service numbering
    private val SERVICE_160_REGEX =
        Regex("^(?:\\+?91[-\\s]?)?(160\\d{7})$")

    // Indian 10-digit mobile numbers (starting 6-9, with optional +91/91/0 prefix)
    private val PERSONAL_PHONE_REGEX =
        Regex("^(?:\\+?91[-\\s]?|0)?([6-9]\\d{9})$")

    // Indian STD landline numbers (+91 or 0 prefix followed by 10 digits, e.g. +912212345678, 022-12345678)
    private val INDIAN_LANDLINE_REGEX =
        Regex("^(?:\\+91|0)([1-9]\\d{9})$")

    // International E.164 phone numbers (+ or 00 prefix with 7-15 digits)
    private val INTERNATIONAL_E164_REGEX =
        Regex("^(?:\\+|00)([1-9]\\d{6,14})$")

    // 5-6 digit carrier/service shortcodes (e.g. 567676, 1909)
    private val SHORT_CODE_REGEX =
        Regex("^\\d{3,6}$")

    // Characters stripped from numeric phone / shortcode senders
    private val PHONE_STRIP_REGEX =
        Regex("[\\s()-]")

    private const val PERSONAL_NUMBER_SUBTITLE = "Personal number"
    private const val TRAI_NUMERIC_LENGTH = 10
    private const val INDIAN_TOLL_FREE_E164_MIN_LENGTH = 12
    private const val INDIAN_TOLL_FREE_E164_MAX_LENGTH = 13

    fun parse(rawSender: String): TraiHeaderInfo {
        val trimmed = rawSender.trim()
        val upper = trimmed.uppercase(Locale.ROOT)

        parseDltWithSuffixFast(trimmed, upper)?.let { return it }

        val compactPhone = trimmed.replace(PHONE_STRIP_REGEX, "")

        parseNumericTraiSeries(trimmed, compactPhone)?.let { return it }

        PERSONAL_PHONE_REGEX.matchEntire(compactPhone)?.let { match ->
            return TraiHeaderInfo(
                rawSender = trimmed,
                normalizedSender = "+91${match.groupValues[1]}",
                suffix = TraiSuffix.NONE,
                senderKind = SenderKind.PERSONAL_NUMBER,
                displaySubtitle = PERSONAL_NUMBER_SUBTITLE,
            )
        }

        parseInternationalOrLandlinePhone(trimmed, compactPhone)?.let { return it }

        parseDltLegacyFast(trimmed, upper)?.let { return it }

        if (SHORT_CODE_REGEX.matches(compactPhone)) {
            return TraiHeaderInfo(
                rawSender = trimmed,
                normalizedSender = compactPhone,
                suffix = TraiSuffix.NONE,
                senderKind = SenderKind.SHORT_CODE,
                displaySubtitle = "Shortcode",
            )
        }

        if (ALPHA_SENDER_REGEX.matches(upper)) {
            return TraiHeaderInfo(
                rawSender = trimmed,
                normalizedSender = upper,
                principalEntityCode = upper,
                suffix = TraiSuffix.NONE,
                senderKind = SenderKind.DLT_HEADER,
                displaySubtitle = "Standard Sender",
            )
        }

        return TraiHeaderInfo(
            rawSender = trimmed,
            normalizedSender = upper,
            suffix = TraiSuffix.NONE,
            senderKind = SenderKind.UNKNOWN,
            displaySubtitle = TraiSuffix.NONE.subtitle,
        )
    }

    private fun parseNumericTraiSeries(
        trimmed: String,
        compactPhone: String,
    ): TraiHeaderInfo? {
        PROMO_140_REGEX.matchEntire(compactPhone)?.let { match ->
            return TraiHeaderInfo(
                rawSender = trimmed,
                normalizedSender = match.groupValues[1],
                suffix = TraiSuffix.P,
                senderKind = SenderKind.PROMO_NUMERIC_140,
                displaySubtitle = TraiSuffix.P.subtitle,
            )
        }

        SERVICE_160_REGEX.matchEntire(compactPhone)?.let { match ->
            return TraiHeaderInfo(
                rawSender = trimmed,
                normalizedSender = match.groupValues[1],
                suffix = TraiSuffix.S,
                senderKind = SenderKind.SERVICE_NUMERIC_160,
                displaySubtitle = TraiSuffix.S.subtitle,
            )
        }

        return null
    }

    private fun parseDltWithSuffixFast(
        trimmed: String,
        upper: String,
    ): TraiHeaderInfo? {
        // Matches ^([A-Z]{2})[-\s]?([A-Z0-9]{3,9})-([PSTG])$
        val len = upper.length
        if (len !in 7..14 || !hasUpperPrefix(upper) || upper[len - 2] != '-') return null
        val suffix = parseTraiSuffixChar(upper[len - 1]) ?: return null
        val sep = upper[2]
        val entityStart = if (sep == '-' || sep.isWhitespace()) 3 else 2
        val entityEnd = len - 2
        if (entityEnd - entityStart !in 3..9 || !isUpperAlphaNumRange(upper, entityStart, entityEnd)) return null
        val prefix = upper.substring(0, 2)
        val entity = upper.substring(entityStart, entityEnd)
        return TraiHeaderInfo(
            rawSender = trimmed,
            normalizedSender = "$prefix-$entity-${suffix.name}",
            operatorCirclePrefix = prefix,
            principalEntityCode = entity,
            suffix = suffix,
            senderKind = SenderKind.DLT_HEADER,
            displaySubtitle = suffix.subtitle,
        )
    }

    private fun parseDltLegacyFast(
        trimmed: String,
        upper: String,
    ): TraiHeaderInfo? {
        // Matches ^([A-Z]{2})-([A-Z0-9]{3,9})$
        val len = upper.length
        if (len !in 6..12 || !hasUpperPrefix(upper) || upper[2] != '-') return null
        if (!isUpperAlphaNumRange(upper, 3, len)) return null
        val prefix = upper.substring(0, 2)
        val entity = upper.substring(3, len)
        return TraiHeaderInfo(
            rawSender = trimmed,
            normalizedSender = "$prefix-$entity",
            operatorCirclePrefix = prefix,
            principalEntityCode = entity,
            suffix = TraiSuffix.NONE,
            senderKind = SenderKind.DLT_HEADER,
            displaySubtitle = "Legacy header",
        )
    }

    private fun hasUpperPrefix(upper: String): Boolean = upper[0] in 'A'..'Z' && upper[1] in 'A'..'Z'

    private fun parseTraiSuffixChar(c: Char): TraiSuffix? =
        when (c) {
            'P' -> TraiSuffix.P
            'S' -> TraiSuffix.S
            'T' -> TraiSuffix.T
            'G' -> TraiSuffix.G
            else -> null
        }

    private fun isUpperAlphaNumRange(
        value: String,
        start: Int,
        end: Int,
    ): Boolean {
        for (i in start until end) {
            val c = value[i]
            if (c !in 'A'..'Z' && c !in '0'..'9') return false
        }
        return true
    }

    private fun parseInternationalOrLandlinePhone(
        trimmed: String,
        compactPhone: String,
    ): TraiHeaderInfo? {
        val normalizedDigits =
            INDIAN_LANDLINE_REGEX.matchEntire(compactPhone)?.let { "91${it.groupValues[1]}" }
                ?: INTERNATIONAL_E164_REGEX.matchEntire(compactPhone)?.groupValues?.get(1)
                ?: return null
        if (isExcludedTraiSeries(normalizedDigits)) return null
        return TraiHeaderInfo(
            rawSender = trimmed,
            normalizedSender = "+$normalizedDigits",
            suffix = TraiSuffix.NONE,
            senderKind = SenderKind.PERSONAL_NUMBER,
            displaySubtitle = PERSONAL_NUMBER_SUBTITLE,
        )
    }

    private fun isExcludedTraiSeries(digits: String): Boolean =
        (digits.length == TRAI_NUMERIC_LENGTH && (digits.startsWith("140") || digits.startsWith("160"))) ||
            digits.startsWith("91140") ||
            digits.startsWith("91160") ||
            isIndianTollFreeE164Digits(digits)

    private fun isIndianTollFreeE164Digits(digits: String): Boolean =
        digits.length in INDIAN_TOLL_FREE_E164_MIN_LENGTH..INDIAN_TOLL_FREE_E164_MAX_LENGTH &&
            (digits.startsWith("911800") || digits.startsWith("911860"))
}
