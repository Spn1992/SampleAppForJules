package com.mysmsapp.privatesms.core.database

import java.util.Locale

internal enum class CompiledBlockRuleKind {
    SENDER,
    HEADER,
    PREFIX,
    KEYWORD,
    WILDCARD,
    NON_NUMERIC,
    INTERNATIONAL_PREFIX,
    REGEX,
}

/**
 * Stateless primitives for compiling and evaluating extended block rules (`WILDCARD`,
 * `NON_NUMERIC`, `INTERNATIONAL_PREFIX`) without per-message regex compilation or UI dependencies.
 *
 * Strictly offline and privacy-safe: never logs sender addresses, patterns, or message bodies.
 */
@Suppress("TooManyFunctions")
internal object ExtendedBlockRuleSupport {
    const val NON_NUMERIC_PATTERN = "NON_NUMERIC_ALL"
    const val NON_LOCAL_INTERNATIONAL_INPUT = "*"
    const val DEFAULT_LOCAL_CALLING_CODE = "+91"
    const val NON_LOCAL_PREFIX = "NON_LOCAL:"
    const val NATIONAL_NUMBER_DIGITS = 10

    private const val MIN_WILDCARD_LITERAL_CHARS = 2
    private const val MAX_WILDCARD_PATTERN_LENGTH = 64
    private const val MAX_WILDCARD_CHARS = 16
    private const val MAX_COUNTRY_CODE_DIGITS = 4
    private const val SEPARATOR_CHARS = "-()."
    private const val PHONE_FORMAT_CHARS = "+-()."

    fun compileWildcardRule(
        rule: BlockRuleEntity,
        source: String,
    ): CompiledBlockRule? {
        val compact = normalizeWildcardCompact(source)
        if (!isValidWildcardCompact(compact)) return null
        val hasLetters = compact.any { it.isLetter() }
        val startsWithPlus = compact.startsWith("+")
        return CompiledBlockRule(
            entity = rule,
            type = CompiledBlockRuleKind.WILDCARD,
            normalizedPattern = compact,
            matchDigitsFallback = !hasLetters && !startsWithPlus,
        )
    }

    fun compileInternationalPrefixRule(
        rule: BlockRuleEntity,
        source: String,
        defaultLocalCallingCode: String,
    ): CompiledBlockRule? {
        val upper = source.trim().uppercase(Locale.ROOT)
        if (upper == NON_LOCAL_INTERNATIONAL_INPUT || upper == "NON_LOCAL") {
            return CompiledBlockRule(
                entity = rule,
                type = CompiledBlockRuleKind.INTERNATIONAL_PREFIX,
                normalizedPattern = "$NON_LOCAL_PREFIX$defaultLocalCallingCode",
                excludedLocalPrefix = defaultLocalCallingCode,
            )
        }
        if (upper.startsWith(NON_LOCAL_PREFIX)) {
            val excluded = normalizeCallingCode(upper.removePrefix(NON_LOCAL_PREFIX)) ?: return null
            return CompiledBlockRule(
                entity = rule,
                type = CompiledBlockRuleKind.INTERNATIONAL_PREFIX,
                normalizedPattern = "$NON_LOCAL_PREFIX$excluded",
                excludedLocalPrefix = excluded,
            )
        }
        if (upper.startsWith("!")) {
            val excluded = normalizeCallingCode(upper.removePrefix("!")) ?: return null
            return CompiledBlockRule(
                entity = rule,
                type = CompiledBlockRuleKind.INTERNATIONAL_PREFIX,
                normalizedPattern = "$NON_LOCAL_PREFIX$excluded",
                excludedLocalPrefix = excluded,
            )
        }
        val normalized = normalizeCallingCode(upper) ?: return null
        return CompiledBlockRule(
            entity = rule,
            type = CompiledBlockRuleKind.INTERNATIONAL_PREFIX,
            normalizedPattern = normalized,
            internationalPrefixWithPlus = normalized,
        )
    }

    fun matchesWildcard(
        rule: CompiledBlockRule,
        wildcardCompactSender: String,
        senderDigits: String,
    ): Boolean {
        if (wildcardCompactSender.isNotEmpty() && matchesGlob(rule.normalizedPattern, wildcardCompactSender)) {
            return true
        }
        if (!rule.matchDigitsFallback || senderDigits.isEmpty()) return false
        if (matchesGlob(rule.normalizedPattern, senderDigits)) return true
        return senderDigits.length > NATIONAL_NUMBER_DIGITS &&
            matchesGlob(rule.normalizedPattern, senderDigits.takeLast(NATIONAL_NUMBER_DIGITS))
    }

    fun matchesInternationalPrefix(
        rule: CompiledBlockRule,
        internationalForm: String?,
    ): Boolean {
        if (internationalForm == null) return false
        val excludedLocal = rule.excludedLocalPrefix
        if (excludedLocal != null) {
            return !internationalForm.startsWith(excludedLocal)
        }
        val targetPrefix = rule.internationalPrefixWithPlus ?: return false
        return internationalForm.startsWith(targetPrefix)
    }

    fun normalizeWildcardCompact(value: String): String {
        val compact = compactForWildcard(value)
        if ('*' !in compact) return compact
        val sb = StringBuilder(compact.length)
        var previousWasStar = false
        for (ch in compact) {
            if (ch == '*') {
                if (!previousWasStar) {
                    sb.append(ch)
                    previousWasStar = true
                }
            } else {
                sb.append(ch)
                previousWasStar = false
            }
        }
        return sb.toString()
    }

    fun isValidWildcardCompact(compact: String): Boolean {
        if (compact.length > MAX_WILDCARD_PATTERN_LENGTH) return false
        var wildcardCount = 0
        var literalCount = 0
        for (ch in compact) {
            if (ch == '*' || ch == '?') {
                wildcardCount++
                if (wildcardCount > MAX_WILDCARD_CHARS) return false
            } else {
                literalCount++
            }
        }
        return wildcardCount > 0 && literalCount >= MIN_WILDCARD_LITERAL_CHARS
    }

    fun matchesGlob(
        pattern: String,
        text: String,
    ): Boolean {
        var patternIndex = 0
        var textIndex = 0
        var starPatternIndex = -1
        var starMatchTextIndex = 0

        while (textIndex < text.length) {
            when {
                patternIndex < pattern.length &&
                    (pattern[patternIndex] == '?' || pattern[patternIndex] == text[textIndex]) -> {
                    patternIndex++
                    textIndex++
                }

                patternIndex < pattern.length && pattern[patternIndex] == '*' -> {
                    starPatternIndex = patternIndex
                    starMatchTextIndex = textIndex
                    patternIndex++
                }

                starPatternIndex != -1 -> {
                    patternIndex = starPatternIndex + 1
                    starMatchTextIndex++
                    textIndex = starMatchTextIndex
                }

                else -> return false
            }
        }

        while (patternIndex < pattern.length && pattern[patternIndex] == '*') {
            patternIndex++
        }
        return patternIndex == pattern.length
    }

    fun normalizeCallingCode(raw: String): String? {
        val stripped = stripPhoneFormatting(raw.trim())
        if (stripped.isEmpty()) return null
        val digits =
            when {
                stripped.startsWith("+") -> stripped.substring(1)
                stripped.startsWith("00") -> stripped.substring(2)
                else -> stripped
            }
        if (digits.isEmpty() || digits.length > MAX_COUNTRY_CODE_DIGITS) return null
        if (!digits.all { it.isDigit() }) return null
        return "+$digits"
    }

    fun compactForWildcard(value: String): String {
        val sb = StringBuilder(value.length)
        for (ch in value) {
            if (ch in SEPARATOR_CHARS || ch.isWhitespace()) continue
            sb.append(ch)
        }
        return sb.toString().uppercase(Locale.ROOT)
    }

    fun isNonNumericSender(senderAddress: String): Boolean {
        val trimmed = senderAddress.trim()
        if (trimmed.isEmpty()) return false
        var hasDigit = false
        for (ch in trimmed) {
            if (ch.isLetter()) return true
            if (ch.isDigit()) {
                hasDigit = true
            } else if (!isPhoneFormattingChar(ch)) {
                return true
            }
        }
        return !hasDigit
    }

    fun extractInternationalForm(senderAddress: String): String? {
        val stripped = stripPhoneFormatting(senderAddress.trim())
        if (stripped.isEmpty()) return null
        val digits =
            when {
                stripped.startsWith("+") -> stripped.substring(1)
                stripped.startsWith("00") -> stripped.substring(2)
                else -> return null
            }
        if (digits.isEmpty() || !digits.all { it.isDigit() }) return null
        return "+$digits"
    }

    private fun stripPhoneFormatting(value: String): String {
        val sb = StringBuilder(value.length)
        for (ch in value) {
            if (ch in SEPARATOR_CHARS || ch.isWhitespace()) continue
            sb.append(ch)
        }
        return sb.toString()
    }

    private fun isPhoneFormattingChar(ch: Char): Boolean = ch in PHONE_FORMAT_CHARS || ch.isWhitespace()
}
