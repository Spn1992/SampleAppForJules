package com.mysmsapp.privatesms.feature.blocking

import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleType
import java.util.Locale

/**
 * Full set of block rule kinds supported by `:feature:blocking`, extending `:core:database`'s
 * [BlockRuleType] without modifying shared Room schema or core modules.
 */
enum class BlockingRuleKind(
    val storageType: String,
    val legacyType: BlockRuleType,
    val isExtended: Boolean,
    val fallbackDisplayLabel: String,
) {
    SENDER("SENDER", BlockRuleType.SENDER, isExtended = false, fallbackDisplayLabel = "Sender"),
    HEADER("HEADER", BlockRuleType.HEADER, isExtended = false, fallbackDisplayLabel = "Header"),
    PREFIX("PREFIX", BlockRuleType.PREFIX, isExtended = false, fallbackDisplayLabel = "Prefix"),
    KEYWORD("KEYWORD", BlockRuleType.KEYWORD, isExtended = false, fallbackDisplayLabel = "Keyword"),
    WILDCARD("WILDCARD", BlockRuleType.PREFIX, isExtended = true, fallbackDisplayLabel = "Wildcard"),
    NON_NUMERIC("NON_NUMERIC", BlockRuleType.HEADER, isExtended = true, fallbackDisplayLabel = "Non-numeric"),
    INTERNATIONAL_PREFIX("INTERNATIONAL_PREFIX", BlockRuleType.PREFIX, isExtended = true, fallbackDisplayLabel = "Intl prefix"),
    ;

    companion object {
        fun fromBlockRuleType(type: BlockRuleType): BlockingRuleKind =
            when (type) {
                BlockRuleType.SENDER -> SENDER
                BlockRuleType.HEADER -> HEADER
                BlockRuleType.PREFIX -> PREFIX
                BlockRuleType.KEYWORD -> KEYWORD
            }

        fun fromStorageType(rawType: String): BlockingRuleKind? = entries.firstOrNull { it.storageType == rawType }
    }
}

internal data class NormalizedExtendedRule(
    val displayPattern: String,
    val normalizedPattern: String,
)

internal sealed interface ExtendedRuleValidationResult {
    data class Valid(
        val rule: NormalizedExtendedRule,
    ) : ExtendedRuleValidationResult

    data class Invalid(
        val message: String,
        val messageRes: BlockingTextResource,
    ) : ExtendedRuleValidationResult
}

internal sealed interface CompiledExtendedRule {
    val entity: BlockRuleEntity

    data class Wildcard(
        override val entity: BlockRuleEntity,
        val pattern: String,
        val matchDigitsFallback: Boolean,
    ) : CompiledExtendedRule

    data class NonNumeric(
        override val entity: BlockRuleEntity,
    ) : CompiledExtendedRule

    data class InternationalPrefix(
        override val entity: BlockRuleEntity,
        val prefixWithPlus: String?,
        val excludedLocalPrefix: String?,
    ) : CompiledExtendedRule
}

/**
 * Immutable precompiled set of extended blocking rules (`WILDCARD`, `NON_NUMERIC`,
 * `INTERNATIONAL_PREFIX`) evaluated without per-message regex compilation.
 */
internal class CompiledExtendedBlockRules(
    private val rules: List<CompiledExtendedRule>,
) {
    val isEmpty: Boolean
        get() = rules.isEmpty()

    fun findMatchingRule(senderAddress: String?): BlockRuleEntity? {
        if (rules.isEmpty() || senderAddress.isNullOrBlank()) return null
        val trimmed = senderAddress.trim()
        if (trimmed.isEmpty()) return null
        val compactUpper = ExtendedBlockRuleMatcher.compactForWildcard(trimmed)
        val digitsOnly = ExtendedBlockRuleMatcher.extractDigits(trimmed)
        val internationalForm = ExtendedBlockRuleMatcher.extractInternationalForm(trimmed)
        val isNonNumeric = ExtendedBlockRuleMatcher.isNonNumericSender(trimmed)

        for (rule in rules) {
            val matched =
                when (rule) {
                    is CompiledExtendedRule.Wildcard ->
                        matchesWildcard(rule, compactUpper, digitsOnly)

                    is CompiledExtendedRule.NonNumeric ->
                        isNonNumeric

                    is CompiledExtendedRule.InternationalPrefix ->
                        matchesInternationalPrefix(rule, internationalForm)
                }
            if (matched) return rule.entity
        }
        return null
    }

    private fun matchesWildcard(
        rule: CompiledExtendedRule.Wildcard,
        compactUpper: String,
        digitsOnly: String,
    ): Boolean {
        if (compactUpper.isNotEmpty() && ExtendedBlockRuleMatcher.matchesGlob(rule.pattern, compactUpper)) return true
        if (!rule.matchDigitsFallback || digitsOnly.isEmpty()) return false
        if (ExtendedBlockRuleMatcher.matchesGlob(rule.pattern, digitsOnly)) return true
        return digitsOnly.length > NATIONAL_NUMBER_DIGITS &&
            ExtendedBlockRuleMatcher.matchesGlob(rule.pattern, digitsOnly.takeLast(NATIONAL_NUMBER_DIGITS))
    }

    private fun matchesInternationalPrefix(
        rule: CompiledExtendedRule.InternationalPrefix,
        internationalForm: String?,
    ): Boolean {
        if (internationalForm == null) return false
        val excludedLocal = rule.excludedLocalPrefix
        if (excludedLocal != null) {
            return !internationalForm.startsWith(excludedLocal)
        }
        val targetPrefix = rule.prefixWithPlus ?: return false
        return internationalForm.startsWith(targetPrefix)
    }

    companion object {
        val EMPTY = CompiledExtendedBlockRules(emptyList())
        private const val NATIONAL_NUMBER_DIGITS = 10
    }
}

/**
 * Validation, normalization, and precompilation helper for extended block rule kinds.
 */
@Suppress("TooManyFunctions")
internal object ExtendedBlockRuleMatcher {
    const val NON_NUMERIC_PATTERN = "NON_NUMERIC_ALL"
    const val NON_LOCAL_INTERNATIONAL_INPUT = "*"
    const val DEFAULT_LOCAL_CALLING_CODE = "+91"
    private const val NON_LOCAL_PREFIX = "NON_LOCAL:"
    private const val MIN_WILDCARD_LITERAL_CHARS = 2
    private const val MAX_WILDCARD_PATTERN_LENGTH = 64
    private const val MAX_WILDCARD_CHARS = 16
    private const val MAX_COUNTRY_CODE_DIGITS = 4
    private const val SEPARATOR_CHARS = "-()."
    private const val PHONE_FORMAT_CHARS = "+-()."

    fun validateAndNormalize(
        kind: BlockingRuleKind,
        rawPattern: String,
        defaultLocalCallingCode: String = DEFAULT_LOCAL_CALLING_CODE,
    ): ExtendedRuleValidationResult =
        when (kind) {
            BlockingRuleKind.WILDCARD -> validateWildcard(rawPattern)
            BlockingRuleKind.NON_NUMERIC ->
                ExtendedRuleValidationResult.Valid(
                    NormalizedExtendedRule(
                        displayPattern = NON_NUMERIC_PATTERN,
                        normalizedPattern = NON_NUMERIC_PATTERN,
                    ),
                )

            BlockingRuleKind.INTERNATIONAL_PREFIX ->
                validateInternationalPrefix(rawPattern, defaultLocalCallingCode)

            else ->
                ExtendedRuleValidationResult.Invalid(
                    message = "Unsupported extended rule type.",
                    messageRes = BlockingTextResource.Plain(R.string.blocking_error_save_rule),
                )
        }

    fun compile(
        rules: List<BlockRuleEntity>,
        defaultLocalCallingCode: String = DEFAULT_LOCAL_CALLING_CODE,
    ): CompiledExtendedBlockRules {
        if (rules.isEmpty()) return CompiledExtendedBlockRules.EMPTY
        val compiled = ArrayList<CompiledExtendedRule>()
        for (entity in rules) {
            val kind = BlockingRuleKind.fromStorageType(entity.ruleType) ?: continue
            if (!kind.isExtended) continue
            compileSingle(entity, kind, defaultLocalCallingCode)?.let { compiled.add(it) }
        }
        return if (compiled.isEmpty()) CompiledExtendedBlockRules.EMPTY else CompiledExtendedBlockRules(compiled)
    }

    private fun compileSingle(
        entity: BlockRuleEntity,
        kind: BlockingRuleKind,
        defaultLocalCallingCode: String,
    ): CompiledExtendedRule? {
        val source = entity.normalizedPattern.ifBlank { entity.pattern }
        return when (kind) {
            BlockingRuleKind.WILDCARD -> {
                val compact = normalizeWildcardCompact(source)
                if (!isValidWildcardCompact(compact)) return null
                val hasLetters = compact.any { it.isLetter() }
                val startsWithPlus = compact.startsWith("+")
                CompiledExtendedRule.Wildcard(
                    entity = entity,
                    pattern = compact,
                    matchDigitsFallback = !hasLetters && !startsWithPlus,
                )
            }

            BlockingRuleKind.NON_NUMERIC ->
                CompiledExtendedRule.NonNumeric(entity = entity)

            BlockingRuleKind.INTERNATIONAL_PREFIX ->
                compileInternationalPrefix(entity, source, defaultLocalCallingCode)

            else -> null
        }
    }

    private fun compileInternationalPrefix(
        entity: BlockRuleEntity,
        source: String,
        defaultLocalCallingCode: String,
    ): CompiledExtendedRule.InternationalPrefix? {
        val upper = source.trim().uppercase(Locale.ROOT)
        if (upper == NON_LOCAL_INTERNATIONAL_INPUT || upper == "NON_LOCAL") {
            return CompiledExtendedRule.InternationalPrefix(
                entity = entity,
                prefixWithPlus = null,
                excludedLocalPrefix = defaultLocalCallingCode,
            )
        }
        if (upper.startsWith(NON_LOCAL_PREFIX)) {
            val excluded = normalizeCallingCode(upper.removePrefix(NON_LOCAL_PREFIX)) ?: return null
            return CompiledExtendedRule.InternationalPrefix(
                entity = entity,
                prefixWithPlus = null,
                excludedLocalPrefix = excluded,
            )
        }
        if (upper.startsWith("!")) {
            val excluded = normalizeCallingCode(upper.removePrefix("!")) ?: return null
            return CompiledExtendedRule.InternationalPrefix(
                entity = entity,
                prefixWithPlus = null,
                excludedLocalPrefix = excluded,
            )
        }
        val normalized = normalizeCallingCode(upper) ?: return null
        return CompiledExtendedRule.InternationalPrefix(
            entity = entity,
            prefixWithPlus = normalized,
            excludedLocalPrefix = null,
        )
    }

    private fun validateWildcard(rawPattern: String): ExtendedRuleValidationResult {
        val cleaned = rawPattern.trim()
        if (cleaned.isEmpty()) {
            return ExtendedRuleValidationResult.Invalid(
                message = "Enter a value to block.",
                messageRes = BlockingTextResource.Plain(R.string.blocking_error_rule_value_empty),
            )
        }
        val compact = normalizeWildcardCompact(cleaned)
        if (!isValidWildcardCompact(compact)) {
            return ExtendedRuleValidationResult.Invalid(
                message = "Include * or ? with at least 2 characters (e.g., +1800* or 98765????0).",
                messageRes = BlockingTextResource.Plain(R.string.blocking_error_wildcard_invalid),
            )
        }
        return ExtendedRuleValidationResult.Valid(
            NormalizedExtendedRule(
                displayPattern = cleaned,
                normalizedPattern = compact,
            ),
        )
    }

    private fun validateInternationalPrefix(
        rawPattern: String,
        defaultLocalCallingCode: String,
    ): ExtendedRuleValidationResult {
        val cleaned = rawPattern.trim()
        if (cleaned.isEmpty()) {
            return ExtendedRuleValidationResult.Invalid(
                message = "Enter an international prefix (e.g., +44) or * for all non-local senders.",
                messageRes = BlockingTextResource.Plain(R.string.blocking_error_intl_prefix_invalid),
            )
        }
        val upper = cleaned.uppercase(Locale.ROOT)
        if (upper == NON_LOCAL_INTERNATIONAL_INPUT || upper == "NON_LOCAL") {
            return ExtendedRuleValidationResult.Valid(
                NormalizedExtendedRule(
                    displayPattern = NON_LOCAL_INTERNATIONAL_INPUT,
                    normalizedPattern = "$NON_LOCAL_PREFIX$defaultLocalCallingCode",
                ),
            )
        }
        if (upper.startsWith("!")) {
            val excluded = normalizeCallingCode(upper.removePrefix("!"))
            if (excluded != null) {
                return ExtendedRuleValidationResult.Valid(
                    NormalizedExtendedRule(
                        displayPattern = "!$excluded",
                        normalizedPattern = "$NON_LOCAL_PREFIX$excluded",
                    ),
                )
            }
        }
        val callingCode = normalizeCallingCode(cleaned)
        if (callingCode == null) {
            return ExtendedRuleValidationResult.Invalid(
                message = "Enter an international prefix (e.g., +44) or * for all non-local senders.",
                messageRes = BlockingTextResource.Plain(R.string.blocking_error_intl_prefix_invalid),
            )
        }
        return ExtendedRuleValidationResult.Valid(
            NormalizedExtendedRule(
                displayPattern = callingCode,
                normalizedPattern = callingCode,
            ),
        )
    }

    private fun normalizeWildcardCompact(value: String): String {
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

    private fun isValidWildcardCompact(compact: String): Boolean {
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

    internal fun matchesGlob(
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

    private fun normalizeCallingCode(raw: String): String? {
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

    internal fun compactForWildcard(value: String): String {
        val sb = StringBuilder(value.length)
        for (ch in value) {
            if (ch in SEPARATOR_CHARS || ch.isWhitespace()) continue
            sb.append(ch)
        }
        return sb.toString().uppercase(Locale.ROOT)
    }

    internal fun extractDigits(value: String): String {
        val sb = StringBuilder(value.length)
        for (ch in value) {
            if (ch.isDigit()) sb.append(ch)
        }
        return sb.toString()
    }

    internal fun isNonNumericSender(senderAddress: String): Boolean {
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

    internal fun extractInternationalForm(senderAddress: String): String? {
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
