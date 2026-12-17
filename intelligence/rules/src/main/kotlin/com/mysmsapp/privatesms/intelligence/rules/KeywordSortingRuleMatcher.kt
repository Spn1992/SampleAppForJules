package com.mysmsapp.privatesms.intelligence.rules

import com.mysmsapp.privatesms.core.model.SmsCategory
import java.util.Locale

/**
 * Matching strategy for cross-sender keyword sorting rules.
 */
enum class KeywordMatchMode {
    /** Case-insensitive substring match against normalized SMS body. */
    CONTAINS,

    /** Case-insensitive whole-word boundary match against normalized SMS body. */
    WHOLE_WORD,
}

/**
 * Cross-sender keyword sorting rule specification evaluated by [JointSmsScorer] after
 * single-message overrides and sender-scoped rules (`SIMILAR_MESSAGES`, `ALL_NON_OTP`).
 *
 * Keyword patterns must contain at least [MIN_KEYWORD_LENGTH] characters after trimming.
 * Higher [priority] values are evaluated first; ties preserve original declaration order.
 */
data class KeywordRuleMatchSpec(
    val ruleId: String,
    val keyword: String,
    val targetCategory: SmsCategory,
    val customFolderName: String? = null,
    val matchMode: KeywordMatchMode = KeywordMatchMode.CONTAINS,
    val isEnabled: Boolean = true,
    val priority: Int = 0,
) {
    init {
        require(ruleId.isNotBlank()) { "KeywordRuleMatchSpec ruleId must not be blank." }
        require(isValidKeyword(keyword)) {
            "KeywordRuleMatchSpec keyword must be at least $MIN_KEYWORD_LENGTH characters after trimming."
        }
    }

    companion object {
        const val MIN_KEYWORD_LENGTH: Int = 2

        fun isValidKeyword(rawKeyword: String): Boolean = rawKeyword.trim().length >= MIN_KEYWORD_LENGTH
    }
}

/**
 * Pre-normalized, priority-ordered keyword rule matcher reused across all messages in a batch.
 *
 * Raw SMS text and user keyword patterns are never logged.
 */
class CompiledKeywordRuleMatcher internal constructor(
    private val rules: List<CompiledKeywordRule>,
) {
    internal data class CompiledKeywordRule(
        val spec: KeywordRuleMatchSpec,
        val normalizedKeyword: String,
    )

    val isEmpty: Boolean
        get() = rules.isEmpty()

    /**
     * Returns the highest-priority matching [KeywordRuleMatchSpec] for a pre-lowercased SMS body,
     * or `null` when no enabled rule matches.
     */
    fun findFirstMatchLower(lowerBody: String): KeywordRuleMatchSpec? {
        if (rules.isEmpty() || lowerBody.isEmpty()) return null
        for (rule in rules) {
            val matched =
                when (rule.spec.matchMode) {
                    KeywordMatchMode.CONTAINS -> lowerBody.contains(rule.normalizedKeyword)
                    KeywordMatchMode.WHOLE_WORD -> containsWholeWord(lowerBody, rule.normalizedKeyword)
                }
            if (matched) return rule.spec
        }
        return null
    }

    /**
     * Convenience wrapper that lowercases [body] before evaluating rules.
     */
    fun findFirstMatch(body: String): KeywordRuleMatchSpec? = findFirstMatchLower(body.lowercase(Locale.ROOT))

    private fun containsWholeWord(
        lowerBody: String,
        normalizedKeyword: String,
    ): Boolean {
        val keywordLen = normalizedKeyword.length
        val bodyLen = lowerBody.length
        var startIdx = lowerBody.indexOf(normalizedKeyword, startIndex = 0)
        while (startIdx >= 0) {
            val endIdx = startIdx + keywordLen
            val leftOk = startIdx == 0 || !isWordChar(lowerBody[startIdx - 1])
            val rightOk = endIdx == bodyLen || !isWordChar(lowerBody[endIdx])
            if (leftOk && rightOk) return true
            startIdx = lowerBody.indexOf(normalizedKeyword, startIndex = startIdx + 1)
        }
        return false
    }

    private fun isWordChar(ch: Char): Boolean = ch.isLetterOrDigit() || ch == '_'

    companion object {
        val EMPTY: CompiledKeywordRuleMatcher = CompiledKeywordRuleMatcher(emptyList())
    }
}

/**
 * Factory for compiling [KeywordRuleMatchSpec] lists once per classification batch.
 */
object KeywordSortingRuleMatcher {
    private data class IndexedCompiledRule(
        val originalIndex: Int,
        val compiled: CompiledKeywordRuleMatcher.CompiledKeywordRule,
    )

    fun compile(rules: List<KeywordRuleMatchSpec>): CompiledKeywordRuleMatcher {
        if (rules.isEmpty()) return CompiledKeywordRuleMatcher.EMPTY
        val indexed =
            rules.mapIndexedNotNull { index, spec ->
                if (!spec.isEnabled) return@mapIndexedNotNull null
                val normalized = spec.keyword.trim().lowercase(Locale.ROOT)
                if (normalized.length < KeywordRuleMatchSpec.MIN_KEYWORD_LENGTH) return@mapIndexedNotNull null
                IndexedCompiledRule(
                    originalIndex = index,
                    compiled = CompiledKeywordRuleMatcher.CompiledKeywordRule(spec = spec, normalizedKeyword = normalized),
                )
            }
        if (indexed.isEmpty()) return CompiledKeywordRuleMatcher.EMPTY
        val ordered =
            indexed
                .sortedWith(compareByDescending<IndexedCompiledRule> { it.compiled.spec.priority }.thenBy { it.originalIndex })
                .map { it.compiled }
        return CompiledKeywordRuleMatcher(ordered)
    }
}
