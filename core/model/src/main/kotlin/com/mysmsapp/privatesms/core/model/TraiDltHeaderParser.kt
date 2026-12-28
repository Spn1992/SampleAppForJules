package com.mysmsapp.privatesms.core.model

import java.util.Locale

/**
 * Deterministic fast parser for Indian TRAI TCCCPR DLT alphanumeric sender headers:
 * - Suffixed DLT headers (e.g. `VM-SWIGGY-P`, `AD-HDFCBK-S`, `VM SWIGGY-P`, `VMSWIGGY-P`)
 * - Legacy prefixed DLT headers (e.g. `VM-SWIGGY`, `AD-HDFCBK`)
 * - Plain alphanumeric brand headers (e.g. `SWIGGY`, `HDFCBK`)
 *
 * Lives in `:core:model` so both `:intelligence:rules` and [PromoOptOutClassifier] share the same
 * canonical TRAI principal-entity code extraction without circular module dependencies.
 */
object TraiDltHeaderParser {
    private const val DLT_PREFIX_LENGTH = 2
    private const val DLT_MIN_ENTITY_LENGTH = 3
    private const val DLT_MAX_ENTITY_LENGTH = 9
    private const val DLT_WITH_SUFFIX_MIN_LENGTH = 7
    private const val DLT_WITH_SUFFIX_MAX_LENGTH = 14
    private const val DLT_LEGACY_MIN_LENGTH = 6
    private const val DLT_LEGACY_MAX_LENGTH = 12
    private const val ALPHA_SENDER_MIN_LENGTH = 3
    private const val ALPHA_SENDER_MAX_LENGTH = 11

    fun parseDltWithSuffix(
        trimmed: String,
        upper: String = trimmed.uppercase(Locale.ROOT),
    ): TraiHeaderInfo? {
        // Matches ^([A-Z]{2})[-\s]?([A-Z0-9]{3,9})-([PSTG])$
        val len = upper.length
        val isLengthValid = len in DLT_WITH_SUFFIX_MIN_LENGTH..DLT_WITH_SUFFIX_MAX_LENGTH
        if (!isLengthValid || !hasUpperPrefix(upper) || upper[len - DLT_PREFIX_LENGTH] != '-') {
            return null
        }
        val suffix = parseTraiSuffixChar(upper[len - 1]) ?: return null
        val sep = upper[DLT_PREFIX_LENGTH]
        val entityStart = if (sep == '-' || sep.isWhitespace()) DLT_PREFIX_LENGTH + 1 else DLT_PREFIX_LENGTH
        val entityEnd = len - DLT_PREFIX_LENGTH
        val entityLen = entityEnd - entityStart
        val isEntityValid =
            entityLen in DLT_MIN_ENTITY_LENGTH..DLT_MAX_ENTITY_LENGTH &&
                isUpperAlphaNumRange(upper, entityStart, entityEnd)
        if (!isEntityValid) return null
        val prefix = upper.substring(0, DLT_PREFIX_LENGTH)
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

    fun parseDltLegacy(
        trimmed: String,
        upper: String = trimmed.uppercase(Locale.ROOT),
    ): TraiHeaderInfo? {
        // Matches ^([A-Z]{2})-([A-Z0-9]{3,9})$
        val len = upper.length
        val isValid =
            len in DLT_LEGACY_MIN_LENGTH..DLT_LEGACY_MAX_LENGTH &&
                hasUpperPrefix(upper) &&
                upper[DLT_PREFIX_LENGTH] == '-' &&
                isUpperAlphaNumRange(upper, DLT_PREFIX_LENGTH + 1, len)
        if (!isValid) return null
        val prefix = upper.substring(0, DLT_PREFIX_LENGTH)
        val entity = upper.substring(DLT_PREFIX_LENGTH + 1, len)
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

    fun parseAlphaSender(
        trimmed: String,
        upper: String = trimmed.uppercase(Locale.ROOT),
    ): TraiHeaderInfo? {
        // Matches ^[A-Z][A-Z0-9]{2,10}$
        val len = upper.length
        val isValid =
            len in ALPHA_SENDER_MIN_LENGTH..ALPHA_SENDER_MAX_LENGTH &&
                upper[0] in 'A'..'Z' &&
                isUpperAlphaNumRange(upper, 1, len)
        if (!isValid) return null
        return TraiHeaderInfo(
            rawSender = trimmed,
            normalizedSender = upper,
            principalEntityCode = upper,
            suffix = TraiSuffix.NONE,
            senderKind = SenderKind.DLT_HEADER,
            displaySubtitle = "Standard Sender",
        )
    }

    /**
     * Extracts the canonical uppercase TRAI principal-entity code if [rawSender] is a TRAI DLT
     * header (suffixed, legacy prefixed, or plain alphanumeric brand header), or `null` otherwise.
     */
    fun extractPrincipalEntityCode(rawSender: String): String? {
        val trimmed = rawSender.trim()
        if (trimmed.isEmpty()) return null
        val upper = trimmed.uppercase(Locale.ROOT)
        val info =
            parseDltWithSuffix(trimmed, upper)
                ?: parseDltLegacy(trimmed, upper)
                ?: parseAlphaSender(trimmed, upper)
        return info?.principalEntityCode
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
}
