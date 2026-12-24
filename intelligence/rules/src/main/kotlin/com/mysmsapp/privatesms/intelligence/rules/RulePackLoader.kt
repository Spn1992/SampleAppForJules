package com.mysmsapp.privatesms.intelligence.rules

import android.content.Context
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.core.model.VerifiedAnchorType
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class RulePackConfig(
    val version: String,
    val transactionThreshold: Double = 0.55,
    val promotionThreshold: Double = 0.50,
    val suffixPriors: Map<TraiSuffix, SuffixPriorRule>,
    val failedTransactionGuardPattern: String,
    val completedRefundReversalCreditPattern: String =
        FailedTransactionGuardPolicy.DEFAULT_COMPLETED_REFUND_REVERSAL_CREDIT_PATTERN,
    val negatedRefundReversalPattern: String =
        FailedTransactionGuardPolicy.DEFAULT_NEGATED_REFUND_REVERSAL_PATTERN,
    val conditionalOfferExclusionPattern: String,
    val positiveAnchors: List<PositiveAnchorRule>,
    val serviceUpdateRules: List<ServiceUpdateRule> = emptyList(),
    val bfsiSolicitationRules: List<WeightedPromoRule>,
    val generalPromotionalRules: List<WeightedPromoRule>,
    val promotionalHeaderPhishingRules: List<PhishingMismatchRule>,
)

@Serializable
data class SuffixPriorRule(
    val transactionPrior: Double,
    val promotionPrior: Double,
    val hardCapCategory: SmsCategory? = null,
    val autoLabels: List<MessageLabel> = emptyList(),
    val signalDescription: String,
)

@Serializable
data class PositiveAnchorRule(
    val id: String,
    val anchorType: VerifiedAnchorType,
    val pattern: String,
    val transactionWeight: Double,
    val labels: List<MessageLabel>,
    val summary: String,
)

@Serializable
data class ServiceUpdateRule(
    val id: String,
    val pattern: String,
    val transactionWeight: Double,
    val labels: List<MessageLabel>,
    val summary: String,
)

@Serializable
data class WeightedPromoRule(
    val id: String,
    val pattern: String,
    val promotionWeight: Double,
    val transactionPenalty: Double,
    val labels: List<MessageLabel>,
    val summary: String,
)

@Serializable
data class PhishingMismatchRule(
    val id: String,
    val pattern: String,
    val bannerTitle: String,
    val bannerDescription: String,
)

object RulePackLoader {
    const val DEFAULT_RESOURCE_PATH = "rule_packs/in_sms_rules_v1.json"

    private val json =
        Json {
            ignoreUnknownKeys = true
        }

    @Volatile
    private var cachedDefault: CompiledRulePack? = null

    fun loadDefault(context: Context? = null): CompiledRulePack {
        cachedDefault?.let { return it }
        synchronized(this) {
            cachedDefault?.let { return it }
            val rawJson = readJsonText(DEFAULT_RESOURCE_PATH, context)
            val compiled = CompiledRulePack.fromConfig(json.decodeFromString<RulePackConfig>(rawJson))
            cachedDefault = compiled
            return compiled
        }
    }

    private fun readJsonText(
        path: String,
        context: Context?,
    ): String {
        val classLoader = RulePackLoader::class.java.classLoader
        val stream =
            classLoader?.getResourceAsStream(path)
                ?: context?.assets?.open(path)
                ?: throw IllegalStateException("Unable to load SMS rule pack at $path")
        return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }
}

class CompiledRulePack private constructor(
    val config: RulePackConfig,
    val failedTxnRegex: Regex,
    val conditionalOfferExclusionRegex: Regex,
    val compiledPositiveAnchors: List<CompiledPositiveAnchor>,
    val compiledServiceRules: List<CompiledServiceRule>,
    val compiledBfsiRules: List<CompiledPromoRule>,
    val compiledGeneralPromoRules: List<CompiledPromoRule>,
    val compiledPhishingRules: List<CompiledPhishingRule>,
) {
    val completedRefundReversalCreditRegex: Regex =
        Regex(config.completedRefundReversalCreditPattern, REGEX_OPTS)

    val negatedRefundReversalRegex: Regex =
        Regex(config.negatedRefundReversalPattern, REGEX_OPTS)

    internal val failedTxnMatcher: CompiledPatternMatcher =
        CompiledPatternMatcher.compile(config.failedTransactionGuardPattern, failedTxnRegex)

    internal val completedRefundReversalCreditMatcher: CompiledPatternMatcher =
        CompiledPatternMatcher.compile(
            config.completedRefundReversalCreditPattern,
            completedRefundReversalCreditRegex,
        )

    internal val negatedRefundReversalMatcher: CompiledPatternMatcher =
        CompiledPatternMatcher.compile(
            config.negatedRefundReversalPattern,
            negatedRefundReversalRegex,
        )

    internal val conditionalOfferExclusionMatcher: CompiledPatternMatcher =
        CompiledPatternMatcher.compile(config.conditionalOfferExclusionPattern, conditionalOfferExclusionRegex)

    internal fun hasGeneralPromoMatch(lowerBody: String): Boolean {
        for (rule in compiledGeneralPromoRules) {
            if (rule.matcher.matchesLower(lowerBody)) return true
        }
        return false
    }

    data class CompiledPositiveAnchor(
        val rule: PositiveAnchorRule,
        val regex: Regex,
    ) {
        internal val matcher: CompiledPatternMatcher = CompiledPatternMatcher.compile(rule.pattern, regex)
    }

    data class CompiledServiceRule(
        val rule: ServiceUpdateRule,
        val regex: Regex,
    ) {
        internal val matcher: CompiledPatternMatcher = CompiledPatternMatcher.compile(rule.pattern, regex)
    }

    data class CompiledPromoRule(
        val rule: WeightedPromoRule,
        val regex: Regex,
    ) {
        internal val matcher: CompiledPatternMatcher = CompiledPatternMatcher.compile(rule.pattern, regex)
    }

    data class CompiledPhishingRule(
        val rule: PhishingMismatchRule,
        val regex: Regex,
    ) {
        internal val matcher: CompiledPatternMatcher = CompiledPatternMatcher.compile(rule.pattern, regex)
    }

    companion object {
        private val REGEX_OPTS = setOf(RegexOption.IGNORE_CASE)

        fun fromConfig(config: RulePackConfig): CompiledRulePack =
            CompiledRulePack(
                config = config,
                failedTxnRegex = Regex(config.failedTransactionGuardPattern, REGEX_OPTS),
                conditionalOfferExclusionRegex = Regex(config.conditionalOfferExclusionPattern, REGEX_OPTS),
                compiledPositiveAnchors =
                    config.positiveAnchors.map {
                        CompiledPositiveAnchor(it, Regex(it.pattern, REGEX_OPTS))
                    },
                compiledServiceRules =
                    config.serviceUpdateRules.map {
                        CompiledServiceRule(it, Regex(it.pattern, REGEX_OPTS))
                    },
                compiledBfsiRules =
                    config.bfsiSolicitationRules.map {
                        CompiledPromoRule(it, Regex(it.pattern, REGEX_OPTS))
                    },
                compiledGeneralPromoRules =
                    config.generalPromotionalRules.map {
                        CompiledPromoRule(it, Regex(it.pattern, REGEX_OPTS))
                    },
                compiledPhishingRules =
                    config.promotionalHeaderPhishingRules.map {
                        CompiledPhishingRule(it, Regex(it.pattern, REGEX_OPTS))
                    },
            )
    }
}

/**
 * Compiles a rule regex into case-sensitive lowercase branch matchers guarded by sound
 * mandatory-literal and start-anchor pre-checks. Eliminates full-body case-insensitive
 * alternation scans on messages that lack required literal substrings.
 */
@Suppress("TooManyFunctions", "CyclomaticComplexMethod")
internal class CompiledPatternMatcher private constructor(
    private val branches: Array<CompiledBranch>,
    private val fallbackRegex: Regex?,
) {
    private class CompiledBranch(
        val regex: Regex,
        val startPrefixes: Array<String>,
        val requiredAll: Array<String>,
        val requiredAnyGroups: Array<Array<String>>,
    ) {
        fun matchesLower(lowerBody: String): Boolean {
            if (startPrefixes.isNotEmpty() && !matchesStartPrefix(lowerBody, startPrefixes)) {
                return false
            }
            for (lit in requiredAll) {
                if (lowerBody.indexOf(lit) < 0) return false
            }
            for (group in requiredAnyGroups) {
                var foundAny = false
                for (lit in group) {
                    if (lowerBody.indexOf(lit) >= 0) {
                        foundAny = true
                        break
                    }
                }
                if (!foundAny) return false
            }
            return regex.containsMatchIn(lowerBody)
        }
    }

    fun matchesLower(lowerBody: String): Boolean {
        if (fallbackRegex != null) {
            return fallbackRegex.containsMatchIn(lowerBody)
        }
        for (branch in branches) {
            if (branch.matchesLower(lowerBody)) return true
        }
        return false
    }

    companion object {
        fun compile(
            pattern: String,
            fallbackIgnoreCaseRegex: Regex,
        ): CompiledPatternMatcher {
            if (!canSafelyLowercase(pattern)) {
                return CompiledPatternMatcher(emptyArray(), fallbackIgnoreCaseRegex)
            }
            val lowerPattern = lowercaseRegexPattern(pattern)
            val rawBranches = splitTopLevelAlternations(unwrapOuterNonCapturingGroup(lowerPattern))
            val compiledBranches =
                Array(rawBranches.size) { idx ->
                    val branch = rawBranches[idx]
                    val analysis = analyzeBranch(branch)
                    CompiledBranch(
                        regex = Regex(branch),
                        startPrefixes = analysis.startPrefixes,
                        requiredAll = analysis.requiredAll,
                        requiredAnyGroups = analysis.requiredAnyGroups,
                    )
                }
            return CompiledPatternMatcher(compiledBranches, fallbackRegex = null)
        }

        private class BranchAnalysis(
            val startPrefixes: Array<String>,
            val requiredAll: Array<String>,
            val requiredAnyGroups: Array<Array<String>>,
        )

        private fun matchesStartPrefix(
            lowerBody: String,
            prefixes: Array<String>,
        ): Boolean {
            var offset = 0
            val len = lowerBody.length
            while (offset < len && isRegexWhitespace(lowerBody[offset])) {
                offset++
            }
            for (prefix in prefixes) {
                if (lowerBody.startsWith(prefix, offset)) return true
            }
            return false
        }

        private fun isRegexWhitespace(c: Char): Boolean = c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000B' || c == '\u000C'

        private fun canSafelyLowercase(pattern: String): Boolean {
            var i = 0
            val n = pattern.length
            while (i < n) {
                val c = pattern[i]
                if (c == '\\') {
                    if (i + 1 >= n || isUnsafeLowercaseEscape(pattern[i + 1])) return false
                    i += 2
                    continue
                }
                if (c.code > 127 && c.isUpperCase()) return false
                i++
            }
            return true
        }

        private fun isUnsafeLowercaseEscape(next: Char): Boolean =
            when (next) {
                'p', 'P', 'Q', 'x', 'u', 'N', 'k', in '1'..'9' -> true
                else -> false
            }

        private fun lowercaseRegexPattern(pattern: String): String {
            val sb = StringBuilder(pattern.length)
            var i = 0
            val n = pattern.length
            while (i < n) {
                val c = pattern[i]
                if (c == '\\' && i + 1 < n) {
                    sb.append(c)
                    sb.append(pattern[i + 1])
                    i += 2
                } else {
                    sb.append(if (c in 'A'..'Z') (c.code + 32).toChar() else c)
                    i++
                }
            }
            return sb.toString()
        }

        private fun unwrapOuterNonCapturingGroup(pattern: String): String {
            var current = pattern
            while (current.startsWith("(?:") && current.endsWith(")")) {
                val closeIdx = findMatchingParen(current, 0)
                if (closeIdx == current.length - 1) {
                    current = current.substring(3, current.length - 1)
                } else {
                    break
                }
            }
            return current
        }

        private fun splitTopLevelAlternations(pattern: String): List<String> {
            val parts = mutableListOf<String>()
            var depth = 0
            var inCharClass = false
            var start = 0
            var i = 0
            val n = pattern.length
            while (i < n) {
                val c = pattern[i]
                if (c == '\\' && i + 1 < n) {
                    i += 2
                    continue
                }
                if (inCharClass) {
                    if (c == ']') inCharClass = false
                    i++
                    continue
                }
                when (c) {
                    '[' -> inCharClass = true
                    '(' -> depth++
                    ')' -> if (depth > 0) depth--
                    '|' ->
                        if (depth == 0) {
                            parts.add(pattern.substring(start, i))
                            start = i + 1
                        }
                }
                i++
            }
            parts.add(pattern.substring(start))
            return parts
        }

        private fun analyzeBranch(branch: String): BranchAnalysis {
            val requiredAll = LinkedHashSet<String>()
            val anyOfCandidates = mutableListOf<List<String>>()
            val startPrefixes = extractStartAnchorPrefixes(branch)

            extractMandatoryGuards(branch, requiredAll, anyOfCandidates)

            val sortedAll = requiredAll.sortedByDescending { it.length }.toTypedArray()
            val sortedAnyGroups =
                anyOfCandidates
                    .filter { group -> group.none { lit -> lit in requiredAll } }
                    .sortedWith(
                        compareByDescending<List<String>> { group -> group.minOf { it.length } }
                            .thenBy { it.size },
                    ).map { it.toTypedArray() }
                    .toTypedArray()

            return BranchAnalysis(
                startPrefixes = startPrefixes,
                requiredAll = sortedAll,
                requiredAnyGroups = sortedAnyGroups,
            )
        }

        private fun extractStartAnchorPrefixes(branch: String): Array<String> {
            var idx = 0
            val n = branch.length
            if (idx >= n || branch[idx] != '^') return emptyArray()
            idx++
            if (branch.startsWith("\\s*", idx)) idx += 3
            if (branch.startsWith("\\b", idx)) idx += 2
            if (idx >= n) return emptyArray()

            if (branch[idx] == '(') {
                val closeIdx = findMatchingParen(branch, idx)
                if (closeIdx < 0) return emptyArray()
                val after = skipQuantifierIfOptional(branch, closeIdx + 1)
                if (after != closeIdx + 1) return emptyArray()
                val inner = stripGroupHeader(branch.substring(idx + 1, closeIdx)) ?: return emptyArray()
                val alts = splitTopLevelAlternations(inner)
                val prefixes = LinkedHashSet<String>()
                for (alt in alts) {
                    val p = extractLeadingMandatoryLiteral(alt) ?: return emptyArray()
                    if (p.length < 2) return emptyArray()
                    prefixes.add(p)
                }
                return prefixes.toTypedArray()
            }

            val single = extractLeadingMandatoryLiteral(branch.substring(idx)) ?: return emptyArray()
            return if (single.length >= 2) arrayOf(single) else emptyArray()
        }

        private fun extractLeadingMandatoryLiteral(fragment: String): String? {
            val sb = StringBuilder()
            var i = 0
            val n = fragment.length
            while (i < n) {
                val c = fragment[i]
                if (c == '\\') {
                    if (i + 1 >= n) break
                    val next = fragment[i + 1]
                    if (next == 'b' || next == 'B') {
                        i += 2
                        continue
                    }
                    if (!isEscapedLiteral(next)) break
                    val qEnd = skipQuantifierIfOptional(fragment, i + 2)
                    if (qEnd != i + 2) break
                    sb.append(next)
                    i = skipMandatoryQuantifier(fragment, i + 2)
                    if (i != i + 2) break
                } else if (isRegexMetaChar(c)) {
                    break
                } else {
                    val qEnd = skipQuantifierIfOptional(fragment, i + 1)
                    if (qEnd != i + 1) break
                    sb.append(c)
                    val mEnd = skipMandatoryQuantifier(fragment, i + 1)
                    if (mEnd != i + 1) break
                    i++
                }
            }
            return sb.toString().ifEmpty { null }
        }

        private fun extractMandatoryGuards(
            branch: String,
            requiredAll: MutableSet<String>,
            anyOfCandidates: MutableList<List<String>>,
        ) {
            val currentRun = StringBuilder()
            var i = 0
            val n = branch.length
            while (i < n) {
                val c = branch[i]
                i =
                    when {
                        c == '\\' && i + 1 < n ->
                            consumeEscapedToken(branch, i, currentRun, requiredAll)
                        c == '[' -> {
                            flushLiteralRun(currentRun, requiredAll)
                            val closeIdx = findCharClassEnd(branch, i)
                            skipAnyQuantifier(branch, if (closeIdx >= 0) closeIdx + 1 else n)
                        }
                        c == '(' -> {
                            flushLiteralRun(currentRun, requiredAll)
                            consumeGroupToken(branch, i, requiredAll, anyOfCandidates)
                        }
                        isRegexMetaChar(c) -> {
                            flushLiteralRun(currentRun, requiredAll)
                            skipAnyQuantifier(branch, i + 1)
                        }
                        else -> consumeLiteralChar(branch, i, c, currentRun, requiredAll)
                    }
            }
            flushLiteralRun(currentRun, requiredAll)
        }

        private fun flushLiteralRun(
            currentRun: StringBuilder,
            requiredAll: MutableSet<String>,
        ) {
            if (isUsefulLiteralRun(currentRun)) {
                requiredAll.add(currentRun.toString())
            }
            currentRun.setLength(0)
        }

        private fun isUsefulLiteralRun(run: StringBuilder): Boolean =
            run.length >= 2 || (run.length == 1 && (run[0] == '%' || run[0] == '₹'))

        private fun consumeEscapedToken(
            branch: String,
            index: Int,
            currentRun: StringBuilder,
            requiredAll: MutableSet<String>,
        ): Int {
            val next = branch[index + 1]
            val nextIdx = index + 2
            if (!isEscapedLiteral(next)) {
                flushLiteralRun(currentRun, requiredAll)
                return skipAnyQuantifier(branch, nextIdx)
            }
            return consumeLiteralChar(branch, index + 1, next, currentRun, requiredAll)
        }

        private fun consumeLiteralChar(
            branch: String,
            charIndex: Int,
            ch: Char,
            currentRun: StringBuilder,
            requiredAll: MutableSet<String>,
        ): Int {
            val nextIdx = charIndex + 1
            val optEnd = skipQuantifierIfOptional(branch, nextIdx)
            if (optEnd != nextIdx) {
                flushLiteralRun(currentRun, requiredAll)
                return optEnd
            }
            currentRun.append(ch)
            val mandEnd = skipMandatoryQuantifier(branch, nextIdx)
            if (mandEnd != nextIdx) {
                flushLiteralRun(currentRun, requiredAll)
                return mandEnd
            }
            return nextIdx
        }

        private fun consumeGroupToken(
            branch: String,
            openIdx: Int,
            requiredAll: MutableSet<String>,
            anyOfCandidates: MutableList<List<String>>,
        ): Int {
            val closeIdx = findMatchingParen(branch, openIdx)
            if (closeIdx < 0) return branch.length
            val after = closeIdx + 1
            val optEnd = skipQuantifierIfOptional(branch, after)
            if (optEnd != after) return optEnd

            val inner = stripGroupHeader(branch.substring(openIdx + 1, closeIdx))
            if (inner != null) {
                val alts = splitTopLevelAlternations(inner)
                if (alts.size == 1) {
                    extractMandatoryGuards(alts[0], requiredAll, anyOfCandidates)
                } else {
                    extractOneLiteralPerAlt(alts)?.let { anyOfCandidates.add(it) }
                }
            }
            return skipMandatoryQuantifier(branch, after)
        }

        private fun skipAnyQuantifier(
            branch: String,
            idx: Int,
        ): Int {
            val optEnd = skipQuantifierIfOptional(branch, idx)
            return if (optEnd != idx) optEnd else skipMandatoryQuantifier(branch, idx)
        }

        private fun extractOneLiteralPerAlt(alts: List<String>): List<String>? {
            val result = LinkedHashSet<String>()
            for (alt in alts) {
                val altAll = LinkedHashSet<String>()
                val altAny = mutableListOf<List<String>>()
                extractMandatoryGuards(alt, altAll, altAny)
                val best = altAll.maxByOrNull { it.length }
                if (best != null) {
                    result.add(best)
                } else {
                    val nestedAny = altAny.minByOrNull { it.size } ?: return null
                    result.addAll(nestedAny)
                }
            }
            return if (result.isNotEmpty()) result.toList() else null
        }

        private fun stripGroupHeader(groupBody: String): String? =
            when {
                groupBody.startsWith("?:") -> groupBody.substring(2)
                groupBody.startsWith("?") -> null // lookaround or inline flags: skip safely
                else -> groupBody
            }

        private fun findMatchingParen(
            pattern: String,
            openIdx: Int,
        ): Int {
            var depth = 0
            var inCharClass = false
            var i = openIdx
            val n = pattern.length
            while (i < n) {
                val c = pattern[i]
                if (c == '\\' && i + 1 < n) {
                    i += 2
                    continue
                }
                if (inCharClass) {
                    if (c == ']') inCharClass = false
                    i++
                    continue
                }
                when (c) {
                    '[' -> inCharClass = true
                    '(' -> depth++
                    ')' -> {
                        depth--
                        if (depth == 0) return i
                    }
                }
                i++
            }
            return -1
        }

        private fun findCharClassEnd(
            pattern: String,
            openIdx: Int,
        ): Int {
            var i = openIdx + 1
            val n = pattern.length
            if (i < n && pattern[i] == '^') i++
            if (i < n && pattern[i] == ']') i++
            while (i < n) {
                val c = pattern[i]
                if (c == '\\' && i + 1 < n) {
                    i += 2
                    continue
                }
                if (c == ']') return i
                i++
            }
            return -1
        }

        private fun skipQuantifierIfOptional(
            pattern: String,
            idx: Int,
        ): Int {
            if (idx >= pattern.length) return idx
            return when (pattern[idx]) {
                '?', '*' -> skipLazyOrPossessive(pattern, idx + 1)
                '{' -> {
                    val closeIdx = pattern.indexOf('}', idx + 1)
                    if (closeIdx < 0) return idx
                    val body = pattern.substring(idx + 1, closeIdx)
                    val minStr = body.substringBefore(',')
                    val minVal = minStr.toIntOrNull() ?: return idx
                    if (minVal == 0) skipLazyOrPossessive(pattern, closeIdx + 1) else idx
                }
                else -> idx
            }
        }

        private fun skipMandatoryQuantifier(
            pattern: String,
            idx: Int,
        ): Int {
            if (idx >= pattern.length) return idx
            return when (pattern[idx]) {
                '+' -> skipLazyOrPossessive(pattern, idx + 1)
                '{' -> {
                    val closeIdx = pattern.indexOf('}', idx + 1)
                    if (closeIdx < 0) return idx
                    val body = pattern.substring(idx + 1, closeIdx)
                    val minStr = body.substringBefore(',')
                    val minVal = minStr.toIntOrNull() ?: return idx
                    if (minVal >= 1) skipLazyOrPossessive(pattern, closeIdx + 1) else idx
                }
                else -> idx
            }
        }

        private fun skipLazyOrPossessive(
            pattern: String,
            idx: Int,
        ): Int =
            if (idx < pattern.length && (pattern[idx] == '?' || pattern[idx] == '+')) {
                idx + 1
            } else {
                idx
            }

        private fun isEscapedLiteral(c: Char): Boolean =
            c == '.' || c == '*' || c == '+' || c == '?' || c == '-' || c == '/' || c == '$' || c == '^' || c == '(' || c == ')'

        private fun isRegexMetaChar(c: Char): Boolean =
            c == '.' || c == '^' || c == '$' || c == '*' || c == '+' || c == '?' || c == '{' || c == '}' || c == '|'
    }
}
