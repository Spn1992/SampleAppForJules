package com.mysmsapp.privatesms.core.database

import java.util.Locale

/**
 * Canonical set of all eight block rule kinds supported across `:core:database`,
 * `:feature:blocking`, and `:feature:backup`.
 */
enum class CanonicalBlockRuleKind(
    val storageType: String,
    val legacyType: BlockRuleType,
    val isExtended: Boolean,
) {
    SENDER("SENDER", BlockRuleType.SENDER, isExtended = false),
    HEADER("HEADER", BlockRuleType.HEADER, isExtended = false),
    PREFIX("PREFIX", BlockRuleType.PREFIX, isExtended = false),
    KEYWORD("KEYWORD", BlockRuleType.KEYWORD, isExtended = false),
    WILDCARD("WILDCARD", BlockRuleType.PREFIX, isExtended = true),
    NON_NUMERIC("NON_NUMERIC", BlockRuleType.HEADER, isExtended = true),
    INTERNATIONAL_PREFIX("INTERNATIONAL_PREFIX", BlockRuleType.PREFIX, isExtended = true),
    REGEX("REGEX", BlockRuleType.KEYWORD, isExtended = true),
    ;

    companion object {
        fun fromStorageType(rawType: String): CanonicalBlockRuleKind? {
            val canonical = rawType.trim().uppercase(Locale.ROOT)
            return entries.firstOrNull { it.storageType == canonical }
        }
    }
}

/**
 * Validated and canonically normalized block rule ready for persistence or import preview.
 */
data class ValidatedBlockRule(
    val kind: CanonicalBlockRuleKind,
    val displayPattern: String,
    val normalizedPattern: String,
) {
    val ruleType: String
        get() = kind.storageType
}

/**
 * Single shared block rule validation and normalization entry point for all eight rule kinds.
 *
 * Enforces pattern length limits, control character rejection, keyword minimum length, letter or
 * digit checks, extended rule normalization, and ReDoS-safe regex validation.
 *
 * Strictly offline and privacy-safe: never logs sender addresses, patterns, or message bodies.
 */
object BlockRuleValidator {
    const val MAX_PATTERN_LENGTH: Int = 256
    const val MIN_KEYWORD_RULE_LENGTH: Int = 2

    fun validateAndNormalize(
        rawRuleType: String,
        rawPattern: String,
        defaultLocalCallingCode: String = BlockRuleMatcher.DEFAULT_LOCAL_CALLING_CODE,
    ): ValidatedBlockRule? {
        val kind = CanonicalBlockRuleKind.fromStorageType(rawRuleType) ?: return null
        return validateAndNormalize(
            kind = kind,
            rawPattern = rawPattern,
            defaultLocalCallingCode = defaultLocalCallingCode,
        )
    }

    @Suppress("ReturnCount")
    fun validateAndNormalize(
        kind: CanonicalBlockRuleKind,
        rawPattern: String,
        defaultLocalCallingCode: String = BlockRuleMatcher.DEFAULT_LOCAL_CALLING_CODE,
    ): ValidatedBlockRule? {
        val cleaned = rawPattern.trim()
        if (cleaned.length > MAX_PATTERN_LENGTH) return null
        if (cleaned.any { it.isISOControl() }) return null
        if (kind.isExtended) {
            return validateExtendedRule(
                kind = kind,
                cleaned = cleaned,
                defaultLocalCallingCode = defaultLocalCallingCode,
            )
        }
        return validateLegacyRule(kind = kind, cleaned = cleaned)
    }

    @Suppress("ReturnCount")
    private fun validateLegacyRule(
        kind: CanonicalBlockRuleKind,
        cleaned: String,
    ): ValidatedBlockRule? {
        if (cleaned.isEmpty()) return null
        if (kind == CanonicalBlockRuleKind.KEYWORD && cleaned.length < MIN_KEYWORD_RULE_LENGTH) {
            return null
        }
        if (!cleaned.any { it.isLetterOrDigit() }) return null
        val patternForNormalization =
            if ((kind == CanonicalBlockRuleKind.SENDER || kind == CanonicalBlockRuleKind.PREFIX) &&
                cleaned.none { it.isLetter() }
            ) {
                cleaned.replace("(", "").replace(")", "")
            } else {
                cleaned
            }
        val normalized = BlockRuleMatcher.normalizePattern(kind.legacyType, patternForNormalization)
        if (normalized.isEmpty()) return null
        return ValidatedBlockRule(
            kind = kind,
            displayPattern = cleaned,
            normalizedPattern = normalized,
        )
    }

    private fun validateExtendedRule(
        kind: CanonicalBlockRuleKind,
        cleaned: String,
        defaultLocalCallingCode: String,
    ): ValidatedBlockRule? =
        when (kind) {
            CanonicalBlockRuleKind.WILDCARD -> validateWildcard(cleaned)
            CanonicalBlockRuleKind.NON_NUMERIC ->
                ValidatedBlockRule(
                    kind = CanonicalBlockRuleKind.NON_NUMERIC,
                    displayPattern = ExtendedBlockRuleSupport.NON_NUMERIC_PATTERN,
                    normalizedPattern = ExtendedBlockRuleSupport.NON_NUMERIC_PATTERN,
                )
            CanonicalBlockRuleKind.INTERNATIONAL_PREFIX ->
                validateInternationalPrefix(cleaned, defaultLocalCallingCode)
            CanonicalBlockRuleKind.REGEX -> validateRegex(cleaned)
            else -> null
        }

    private fun validateWildcard(cleaned: String): ValidatedBlockRule? {
        if (cleaned.isEmpty()) return null
        val compact = ExtendedBlockRuleSupport.normalizeWildcardCompact(cleaned)
        if (!ExtendedBlockRuleSupport.isValidWildcardCompact(compact)) return null
        return ValidatedBlockRule(
            kind = CanonicalBlockRuleKind.WILDCARD,
            displayPattern = cleaned,
            normalizedPattern = compact,
        )
    }

    @Suppress("ReturnCount")
    private fun validateInternationalPrefix(
        cleaned: String,
        defaultLocalCallingCode: String,
    ): ValidatedBlockRule? {
        if (cleaned.isEmpty()) return null
        val upper = cleaned.uppercase(Locale.ROOT)
        if (upper == ExtendedBlockRuleSupport.NON_LOCAL_INTERNATIONAL_INPUT || upper == "NON_LOCAL") {
            return ValidatedBlockRule(
                kind = CanonicalBlockRuleKind.INTERNATIONAL_PREFIX,
                displayPattern = ExtendedBlockRuleSupport.NON_LOCAL_INTERNATIONAL_INPUT,
                normalizedPattern = "${ExtendedBlockRuleSupport.NON_LOCAL_PREFIX}$defaultLocalCallingCode",
            )
        }
        if (upper.startsWith(ExtendedBlockRuleSupport.NON_LOCAL_PREFIX)) {
            val excluded =
                ExtendedBlockRuleSupport.normalizeCallingCode(
                    upper.removePrefix(ExtendedBlockRuleSupport.NON_LOCAL_PREFIX),
                ) ?: return null
            return ValidatedBlockRule(
                kind = CanonicalBlockRuleKind.INTERNATIONAL_PREFIX,
                displayPattern = "!$excluded",
                normalizedPattern = "${ExtendedBlockRuleSupport.NON_LOCAL_PREFIX}$excluded",
            )
        }
        if (upper.startsWith("!")) {
            val excluded =
                ExtendedBlockRuleSupport.normalizeCallingCode(upper.removePrefix("!"))
                    ?: return null
            return ValidatedBlockRule(
                kind = CanonicalBlockRuleKind.INTERNATIONAL_PREFIX,
                displayPattern = "!$excluded",
                normalizedPattern = "${ExtendedBlockRuleSupport.NON_LOCAL_PREFIX}$excluded",
            )
        }
        val callingCode = ExtendedBlockRuleSupport.normalizeCallingCode(cleaned) ?: return null
        return ValidatedBlockRule(
            kind = CanonicalBlockRuleKind.INTERNATIONAL_PREFIX,
            displayPattern = callingCode,
            normalizedPattern = callingCode,
        )
    }

    private fun validateRegex(cleaned: String): ValidatedBlockRule? {
        val valid = SafeRegexRuleSupport.validate(cleaned) as? RegexRuleValidationResult.Valid ?: return null
        return ValidatedBlockRule(
            kind = CanonicalBlockRuleKind.REGEX,
            displayPattern = valid.pattern,
            normalizedPattern = valid.pattern,
        )
    }
}
