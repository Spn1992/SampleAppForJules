package com.mysmsapp.privatesms.core.database

import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException

enum class RegexRuleValidationError {
    EMPTY,
    TOO_LONG,
    UNSAFE_NESTED_QUANTIFIER,
    UNSAFE_BACKREFERENCE,
    UNSAFE_LOOKAROUND,
    INVALID_SYNTAX,
}

sealed interface RegexRuleValidationResult {
    data class Valid(
        val pattern: String,
        val compiled: Pattern,
    ) : RegexRuleValidationResult

    data class Invalid(
        val error: RegexRuleValidationError,
    ) : RegexRuleValidationResult
}

/**
 * ReDoS-safe regex validation and bounded-step evaluation for user-defined `REGEX` block rules.
 *
 * Strictly offline and privacy-safe: never logs patterns, sender addresses, or message bodies.
 */
@Suppress("TooManyFunctions")
internal object SafeRegexRuleSupport {
    const val MAX_REGEX_PATTERN_LENGTH = 120
    const val DEFAULT_REGEX_MAX_STEPS = 10_000

    fun validate(rawPattern: String): RegexRuleValidationResult {
        val cleaned = rawPattern.trim()
        val preCheckError = preCheckPattern(cleaned)
        if (preCheckError != null) {
            return RegexRuleValidationResult.Invalid(preCheckError)
        }
        val compiled =
            try {
                Pattern.compile(cleaned, Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE)
            } catch (_: PatternSyntaxException) {
                return RegexRuleValidationResult.Invalid(RegexRuleValidationError.INVALID_SYNTAX)
            }
        return RegexRuleValidationResult.Valid(pattern = cleaned, compiled = compiled)
    }

    fun compileRule(
        rule: BlockRuleEntity,
        source: String,
    ): CompiledBlockRule? {
        val valid = validate(source) as? RegexRuleValidationResult.Valid ?: return null
        return CompiledBlockRule(
            entity = rule,
            type = CompiledBlockRuleKind.REGEX,
            normalizedPattern = valid.pattern,
            compiledRegex = valid.compiled,
        )
    }

    fun matchesSafely(
        pattern: Pattern,
        input: String,
        maxSteps: Int = DEFAULT_REGEX_MAX_STEPS,
    ): Boolean {
        if (input.isEmpty() || maxSteps <= 0) return false
        val budgeted = BudgetedCharSequence(delegate = input, counter = StepCounter(maxSteps))
        return try {
            pattern.matcher(budgeted).find()
        } catch (_: RegexStepBudgetExceededException) {
            false
        }
    }

    @Suppress("ReturnCount")
    private fun preCheckPattern(cleaned: String): RegexRuleValidationError? {
        if (cleaned.isEmpty()) return RegexRuleValidationError.EMPTY
        if (cleaned.length > MAX_REGEX_PATTERN_LENGTH) return RegexRuleValidationError.TOO_LONG
        if (cleaned.any { it.isISOControl() }) return RegexRuleValidationError.INVALID_SYNTAX
        return scanSafetyHazards(cleaned)
    }

    private data class GroupFrame(
        var hasQuantifier: Boolean = false,
    )

    private data class QuantifierToken(
        val nextIndex: Int,
        val isRepeating: Boolean,
        val isLazyModifier: Boolean = false,
    )

    private class HazardScanState {
        val groupStack = ArrayDeque<GroupFrame>()
        var inCharClass = false
        var lastTokenWasQuantifier = false
        var lastTokenWasLazy = false
        var lastClosedGroupHadQuantifier = false
        var lastTokenWasClosedGroup = false

        fun resetAtomState() {
            lastTokenWasQuantifier = false
            lastTokenWasLazy = false
            lastTokenWasClosedGroup = false
        }

        fun openCharClass(
            pattern: String,
            openIndex: Int,
        ): Int {
            inCharClass = true
            resetAtomState()
            var next = openIndex + 1
            if (next < pattern.length && pattern[next] == '^') next++
            if (next < pattern.length && pattern[next] == ']') next++
            return next
        }

        fun closeGroup() {
            val closed = if (groupStack.isNotEmpty()) groupStack.removeLast() else null
            val hadInnerQuantifier = closed?.hasQuantifier == true
            if (hadInnerQuantifier && groupStack.isNotEmpty()) {
                groupStack.last().hasQuantifier = true
            }
            lastClosedGroupHadQuantifier = hadInnerQuantifier
            lastTokenWasClosedGroup = true
            lastTokenWasQuantifier = false
            lastTokenWasLazy = false
        }

        fun consumeQuantifier(
            pattern: String,
            index: Int,
        ): EscapeScanResult {
            val quantifier = parseQuantifier(pattern, index, lastTokenWasQuantifier, lastTokenWasLazy)
            if (quantifier == null) {
                resetAtomState()
                return EscapeScanResult(nextIndex = index + 1)
            }
            if (quantifier.isLazyModifier) {
                lastTokenWasLazy = true
                return EscapeScanResult(nextIndex = quantifier.nextIndex)
            }
            val isNestedGroupQuantifier =
                lastTokenWasClosedGroup && lastClosedGroupHadQuantifier && quantifier.isRepeating
            if (lastTokenWasQuantifier || isNestedGroupQuantifier) {
                return EscapeScanResult(
                    nextIndex = quantifier.nextIndex,
                    error = RegexRuleValidationError.UNSAFE_NESTED_QUANTIFIER,
                )
            }
            if (groupStack.isNotEmpty()) {
                groupStack.last().hasQuantifier = true
            }
            lastTokenWasQuantifier = true
            lastTokenWasLazy = false
            lastTokenWasClosedGroup = false
            return EscapeScanResult(nextIndex = quantifier.nextIndex)
        }

        fun consumeNormalChar(
            pattern: String,
            index: Int,
        ): EscapeScanResult =
            when (pattern[index]) {
                '[' -> EscapeScanResult(nextIndex = openCharClass(pattern, index))
                '(' -> {
                    if (isLookaroundStart(pattern, index)) {
                        EscapeScanResult(nextIndex = index + 1, error = RegexRuleValidationError.UNSAFE_LOOKAROUND)
                    } else {
                        groupStack.addLast(GroupFrame())
                        resetAtomState()
                        EscapeScanResult(nextIndex = index + 1)
                    }
                }
                ')' -> {
                    closeGroup()
                    EscapeScanResult(nextIndex = index + 1)
                }
                '*', '+', '?', '{' -> consumeQuantifier(pattern, index)
                else -> {
                    resetAtomState()
                    EscapeScanResult(nextIndex = index + 1)
                }
            }
    }

    @Suppress("ReturnCount")
    private fun scanSafetyHazards(pattern: String): RegexRuleValidationError? {
        val state = HazardScanState()
        var index = 0

        while (index < pattern.length) {
            val ch = pattern[index]
            if (ch == '\\') {
                val escapeResult = scanEscapeSequence(pattern, index, state.inCharClass)
                if (escapeResult.error != null) return escapeResult.error
                index = escapeResult.nextIndex
                state.resetAtomState()
            } else if (state.inCharClass) {
                if (ch == ']') state.inCharClass = false
                index++
            } else {
                val result = state.consumeNormalChar(pattern, index)
                if (result.error != null) return result.error
                index = result.nextIndex
            }
        }
        return null
    }

    private data class EscapeScanResult(
        val nextIndex: Int,
        val error: RegexRuleValidationError? = null,
    )

    private fun scanEscapeSequence(
        pattern: String,
        slashIndex: Int,
        inCharClass: Boolean,
    ): EscapeScanResult {
        val next = slashIndex + 1
        if (next >= pattern.length) {
            return EscapeScanResult(nextIndex = pattern.length)
        }
        val escaped = pattern[next]
        if (!inCharClass) {
            if (escaped in '1'..'9') {
                return EscapeScanResult(nextIndex = next + 1, error = RegexRuleValidationError.UNSAFE_BACKREFERENCE)
            }
            if (escaped == 'k' && next + 1 < pattern.length && pattern[next + 1] == '<') {
                return EscapeScanResult(nextIndex = next + 2, error = RegexRuleValidationError.UNSAFE_BACKREFERENCE)
            }
        }
        return EscapeScanResult(nextIndex = next + 1)
    }

    private fun isLookaroundStart(
        pattern: String,
        openParenIndex: Int,
    ): Boolean {
        if (openParenIndex + 2 >= pattern.length || pattern[openParenIndex + 1] != '?') return false
        return when (pattern[openParenIndex + 2]) {
            '=', '!' -> true
            '<' ->
                openParenIndex + 3 < pattern.length &&
                    (pattern[openParenIndex + 3] == '=' || pattern[openParenIndex + 3] == '!')
            else -> false
        }
    }

    @Suppress("ReturnCount")
    private fun parseQuantifier(
        pattern: String,
        index: Int,
        previousWasQuantifier: Boolean,
        previousWasLazy: Boolean,
    ): QuantifierToken? {
        val ch = pattern[index]
        return when (ch) {
            '*', '+' -> QuantifierToken(nextIndex = index + 1, isRepeating = true)
            '?' ->
                if (previousWasQuantifier && !previousWasLazy) {
                    QuantifierToken(nextIndex = index + 1, isRepeating = false, isLazyModifier = true)
                } else {
                    QuantifierToken(nextIndex = index + 1, isRepeating = false)
                }

            '{' -> parseBraceQuantifier(pattern, index)
            else -> null
        }
    }

    @Suppress("ReturnCount")
    private fun parseBraceQuantifier(
        pattern: String,
        startIndex: Int,
    ): QuantifierToken? {
        val closeIndex = pattern.indexOf('}', startIndex + 1)
        if (closeIndex < 0) return null
        val content = pattern.substring(startIndex + 1, closeIndex)
        if (content.isEmpty()) return null
        val commaIndex = content.indexOf(',')
        if (commaIndex < 0) {
            val exact = content.toIntOrNull() ?: return null
            return QuantifierToken(nextIndex = closeIndex + 1, isRepeating = exact > 1)
        }
        val minPart = content.substring(0, commaIndex)
        val maxPart = content.substring(commaIndex + 1)
        val minVal = minPart.toIntOrNull() ?: return null
        val maxVal = if (maxPart.isEmpty()) null else maxPart.toIntOrNull() ?: return null
        val isRepeating = maxVal == null || maxVal > 1 || minVal > 1
        return QuantifierToken(nextIndex = closeIndex + 1, isRepeating = isRepeating)
    }

    private class StepCounter(
        private val maxSteps: Int,
    ) {
        private var steps: Int = 0

        fun incrementOrThrow() {
            steps++
            if (steps > maxSteps) {
                throw RegexStepBudgetExceededException()
            }
        }
    }

    private class BudgetedCharSequence(
        private val delegate: CharSequence,
        private val counter: StepCounter,
    ) : CharSequence {
        override val length: Int
            get() = delegate.length

        override fun get(index: Int): Char {
            counter.incrementOrThrow()
            return delegate[index]
        }

        override fun subSequence(
            startIndex: Int,
            endIndex: Int,
        ): CharSequence = BudgetedCharSequence(delegate.subSequence(startIndex, endIndex), counter)

        override fun toString(): String = delegate.toString()
    }

    private class RegexStepBudgetExceededException : RuntimeException() {
        override fun fillInStackTrace(): Throwable = this
    }
}
