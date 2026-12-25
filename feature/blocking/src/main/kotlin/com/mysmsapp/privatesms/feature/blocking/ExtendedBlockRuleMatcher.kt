package com.mysmsapp.privatesms.feature.blocking

import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.CompiledBlockRuleSet
import com.mysmsapp.privatesms.core.database.RegexRuleValidationError
import com.mysmsapp.privatesms.core.database.RegexRuleValidationResult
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
    REGEX("REGEX", BlockRuleType.KEYWORD, isExtended = true, fallbackDisplayLabel = "Advanced pattern"),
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

/**
 * Thin delegate over [CompiledBlockRuleSet] for extended blocking rules (`WILDCARD`,
 * `NON_NUMERIC`, `INTERNATIONAL_PREFIX`) evaluated by shared [BlockRuleMatcher].
 */
internal class CompiledExtendedBlockRules(
    private val compiledRules: CompiledBlockRuleSet,
) {
    val isEmpty: Boolean
        get() = compiledRules.isEmpty

    fun findMatchingRule(senderAddress: String?): BlockRuleEntity? =
        BlockRuleMatcher.findMatchingRule(
            compiledRules = compiledRules,
            senderAddress = senderAddress,
        )

    companion object {
        val EMPTY = CompiledExtendedBlockRules(CompiledBlockRuleSet.EMPTY)
    }
}

/**
 * UI validation and normalization helper for extended block rule kinds, delegating all
 * pattern primitives, compilation, and matching to [BlockRuleMatcher] in `:core:database`.
 */
@Suppress("TooManyFunctions")
internal object ExtendedBlockRuleMatcher {
    const val NON_NUMERIC_PATTERN = BlockRuleMatcher.NON_NUMERIC_PATTERN
    const val NON_LOCAL_INTERNATIONAL_INPUT = BlockRuleMatcher.NON_LOCAL_INTERNATIONAL_INPUT
    const val DEFAULT_LOCAL_CALLING_CODE = BlockRuleMatcher.DEFAULT_LOCAL_CALLING_CODE
    private const val NON_LOCAL_PREFIX = BlockRuleMatcher.NON_LOCAL_PREFIX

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

            BlockingRuleKind.REGEX -> validateRegex(rawPattern)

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
        val extendedRules =
            rules.filter { entity ->
                BlockingRuleKind.fromStorageType(entity.ruleType)?.isExtended == true
            }
        if (extendedRules.isEmpty()) return CompiledExtendedBlockRules.EMPTY
        val compiled = BlockRuleMatcher.compileRules(extendedRules, defaultLocalCallingCode)
        return if (compiled.isEmpty) CompiledExtendedBlockRules.EMPTY else CompiledExtendedBlockRules(compiled)
    }

    private fun validateWildcard(rawPattern: String): ExtendedRuleValidationResult {
        val cleaned = rawPattern.trim()
        if (cleaned.isEmpty()) {
            return ExtendedRuleValidationResult.Invalid(
                message = "Enter a value to block.",
                messageRes = BlockingTextResource.Plain(R.string.blocking_error_rule_value_empty),
            )
        }
        val compact = BlockRuleMatcher.normalizeWildcardCompact(cleaned)
        if (!BlockRuleMatcher.isValidWildcardCompact(compact)) {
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
            val excluded = BlockRuleMatcher.normalizeCallingCode(upper.removePrefix("!"))
            if (excluded != null) {
                return ExtendedRuleValidationResult.Valid(
                    NormalizedExtendedRule(
                        displayPattern = "!$excluded",
                        normalizedPattern = "$NON_LOCAL_PREFIX$excluded",
                    ),
                )
            }
        }
        val callingCode = BlockRuleMatcher.normalizeCallingCode(cleaned)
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

    private fun validateRegex(rawPattern: String): ExtendedRuleValidationResult =
        when (val validation = BlockRuleMatcher.validateRegexPattern(rawPattern)) {
            is RegexRuleValidationResult.Valid ->
                ExtendedRuleValidationResult.Valid(
                    NormalizedExtendedRule(
                        displayPattern = validation.pattern,
                        normalizedPattern = validation.pattern,
                    ),
                )

            is RegexRuleValidationResult.Invalid ->
                when (validation.error) {
                    RegexRuleValidationError.EMPTY ->
                        ExtendedRuleValidationResult.Invalid(
                            message = "Enter a value to block.",
                            messageRes = BlockingTextResource.Plain(R.string.blocking_error_rule_value_empty),
                        )

                    RegexRuleValidationError.TOO_LONG ->
                        ExtendedRuleValidationResult.Invalid(
                            message = "Pattern must be 120 characters or fewer.",
                            messageRes = BlockingTextResource.Plain(R.string.blocking_error_regex_too_long),
                        )

                    RegexRuleValidationError.UNSAFE_NESTED_QUANTIFIER,
                    RegexRuleValidationError.UNSAFE_BACKREFERENCE,
                    RegexRuleValidationError.UNSAFE_LOOKAROUND,
                    ->
                        ExtendedRuleValidationResult.Invalid(
                            message =
                                "This pattern is too complex to run safely. " +
                                    "Simplify repeated or grouped parts and try again.",
                            messageRes = BlockingTextResource.Plain(R.string.blocking_error_regex_unsafe),
                        )

                    RegexRuleValidationError.INVALID_SYNTAX ->
                        ExtendedRuleValidationResult.Invalid(
                            message =
                                "This pattern could not be understood. " +
                                    "Check for unmatched brackets or symbols and try again.",
                            messageRes = BlockingTextResource.Plain(R.string.blocking_error_regex_syntax),
                        )
                }
        }

    internal fun matchesGlob(
        pattern: String,
        text: String,
    ): Boolean = BlockRuleMatcher.matchesGlob(pattern, text)

    internal fun compactForWildcard(value: String): String = BlockRuleMatcher.compactForWildcard(value)

    internal fun extractDigits(value: String): String = BlockRuleMatcher.extractDigits(value)

    internal fun isNonNumericSender(senderAddress: String): Boolean = BlockRuleMatcher.isNonNumericSender(senderAddress)

    internal fun extractInternationalForm(senderAddress: String): String? = BlockRuleMatcher.extractInternationalForm(senderAddress)
}
