package com.mysmsapp.privatesms.intelligence.rules

import com.mysmsapp.privatesms.core.model.SenderKind
import com.mysmsapp.privatesms.core.model.TraiHeaderInfo
import com.mysmsapp.privatesms.core.model.TraiSuffix
import java.util.Locale

/**
 * Deterministic parser for Indian TRAI TCCCPR DLT headers (e.g. AX-HDFCBK-S, VM-SBIINB-T,
 * GJ-MEESHO-P, AD-UIDAIG-G), legacy alphanumeric headers, 140xxxx telemarketing numbers,
 * carrier shortcodes, and personal 10-digit/+91 mobile numbers.
 */
object TraiHeaderParser {
    // Matches standard DLT header: 2-char operator+circle, hyphen (optional space), 3-9 alnum entity, optional -P/-S/-T/-G suffix
    private val DLT_WITH_SUFFIX_REGEX =
        Regex("^([A-Z]{2})[-\\s]?([A-Z0-9]{3,9})-([PSTG])$")

    // Legacy alphanumeric header without suffix (e.g. VM-HDFCBK, AD-IRCTCi)
    private val DLT_LEGACY_REGEX =
        Regex("^([A-Z]{2})-([A-Z0-9]{3,9})$")

    // Plain alpha/alphanumeric brand header without operator prefix (e.g. HDFCBK, INDIGO)
    private val ALPHA_SENDER_REGEX =
        Regex("^[A-Z][A-Z0-9]{2,10}$")

    // TRAI 140-series promotional / telemarketing numbering
    private val PROMO_140_REGEX =
        Regex("^(?:\\+?91[-\\s]?)?(140\\d{7})$")

    // Indian / international personal phone numbers (10-13 digits, starting 6-9 in India)
    private val PERSONAL_PHONE_REGEX =
        Regex("^(?:\\+?91[-\\s]?|0)?([6-9]\\d{9})$")

    // 5-6 digit carrier/service shortcodes (e.g. 567676, 1909)
    private val SHORT_CODE_REGEX =
        Regex("^\\d{3,6}$")

    // Characters stripped from numeric phone / shortcode senders
    private val PHONE_STRIP_REGEX =
        Regex("[\\s()-]")

    fun parse(rawSender: String): TraiHeaderInfo {
        val trimmed = rawSender.trim()
        val upper = trimmed.uppercase(Locale.ROOT)

        DLT_WITH_SUFFIX_REGEX.matchEntire(upper)?.let { match ->
            val prefix = match.groupValues[1]
            val entity = match.groupValues[2]
            val suffixChar = match.groupValues[3]
            val suffix =
                when (suffixChar) {
                    "P" -> TraiSuffix.P
                    "S" -> TraiSuffix.S
                    "T" -> TraiSuffix.T
                    "G" -> TraiSuffix.G
                    else -> TraiSuffix.NONE
                }
            val canonical = "$prefix-$entity-${suffix.name}"
            return TraiHeaderInfo(
                rawSender = trimmed,
                normalizedSender = canonical,
                operatorCirclePrefix = prefix,
                principalEntityCode = entity,
                suffix = suffix,
                senderKind = SenderKind.DLT_HEADER,
                displaySubtitle = suffix.subtitle,
            )
        }

        val compactPhone = trimmed.replace(PHONE_STRIP_REGEX, "")

        PROMO_140_REGEX.matchEntire(compactPhone)?.let { match ->
            return TraiHeaderInfo(
                rawSender = trimmed,
                normalizedSender = match.groupValues[1],
                suffix = TraiSuffix.P,
                senderKind = SenderKind.PROMO_NUMERIC_140,
                displaySubtitle = TraiSuffix.P.subtitle,
            )
        }

        PERSONAL_PHONE_REGEX.matchEntire(compactPhone)?.let { match ->
            return TraiHeaderInfo(
                rawSender = trimmed,
                normalizedSender = "+91${match.groupValues[1]}",
                suffix = TraiSuffix.NONE,
                senderKind = SenderKind.PERSONAL_NUMBER,
                displaySubtitle = "Personal number",
            )
        }

        DLT_LEGACY_REGEX.matchEntire(upper)?.let { match ->
            val prefix = match.groupValues[1]
            val entity = match.groupValues[2]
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
}
