package com.mysmsapp.privatesms.feature.blocking

import com.mysmsapp.privatesms.core.database.BlockRuleMatcher

private val BLOCK_RULE_SEARCH_TOKEN_SPLIT = Regex("\\s+")

internal data class IndexedBlockRule(
    val rule: BlockRuleItem,
    val normalizedPattern: String,
    val patternDigits: String,
    val formattedLabel: String,
    val kindLabel: String,
)

internal class BlockRuleSearchIndex private constructor(
    val rules: List<BlockRuleItem>,
    val entries: List<IndexedBlockRule>,
) {
    companion object {
        val EMPTY = BlockRuleSearchIndex(emptyList(), emptyList())

        fun build(rules: List<BlockRuleItem>): BlockRuleSearchIndex {
            if (rules.isEmpty()) return EMPTY
            val entries =
                ArrayList<IndexedBlockRule>(rules.size).apply {
                    for (rule in rules) {
                        add(
                            IndexedBlockRule(
                                rule = rule,
                                normalizedPattern = normalizeBlockRulePatternForSearch(rule),
                                patternDigits = BlockRuleMatcher.extractDigits(rule.pattern),
                                formattedLabel = formatBlockRuleSummaryForSearch(rule.kind, rule.pattern),
                                kindLabel = ruleKindSearchLabel(rule.kind),
                            ),
                        )
                    }
                }
            return BlockRuleSearchIndex(rules = rules, entries = entries)
        }
    }
}

/**
 * Filters block rules locally in memory by optional [kindFilter] and case-insensitive
 * whitespace-delimited search [query] tokens matching raw patterns, normalized patterns,
 * formatted rule labels, and rule types.
 */
internal fun filterBlockRules(
    rules: List<BlockRuleItem>,
    query: String,
    kindFilter: BlockingRuleKind?,
): List<BlockRuleItem> {
    val tokens = tokenizeBlockRuleSearchQuery(query)
    if (kindFilter == null && tokens.isEmpty()) {
        return rules
    }
    return filterBlockRules(
        index = BlockRuleSearchIndex.build(rules),
        query = query,
        kindFilter = kindFilter,
    )
}

internal fun filterBlockRules(
    index: BlockRuleSearchIndex,
    query: String,
    kindFilter: BlockingRuleKind?,
): List<BlockRuleItem> {
    val tokens = tokenizeBlockRuleSearchQuery(query)
    if (kindFilter == null && tokens.isEmpty()) {
        return index.rules
    }
    val result = ArrayList<BlockRuleItem>()
    for (entry in index.entries) {
        if (kindFilter != null && entry.rule.kind != kindFilter) continue
        if (tokens.isNotEmpty() && !matchesAllBlockRuleTokens(entry, tokens)) continue
        result.add(entry.rule)
    }
    return result
}

private fun tokenizeBlockRuleSearchQuery(query: String): List<String> {
    val trimmedQuery = query.trim()
    return if (trimmedQuery.isEmpty()) {
        emptyList()
    } else {
        trimmedQuery.split(BLOCK_RULE_SEARCH_TOKEN_SPLIT)
    }
}

private fun matchesAllBlockRuleTokens(
    entry: IndexedBlockRule,
    tokens: List<String>,
): Boolean {
    val rule = entry.rule
    for (token in tokens) {
        val matched =
            rule.pattern.contains(token, ignoreCase = true) ||
                entry.normalizedPattern.contains(token, ignoreCase = true) ||
                (entry.patternDigits.isNotEmpty() && entry.patternDigits.contains(token, ignoreCase = true)) ||
                entry.formattedLabel.contains(token, ignoreCase = true) ||
                entry.kindLabel.contains(token, ignoreCase = true) ||
                rule.kind.name.contains(token, ignoreCase = true) ||
                rule.kind.storageType.contains(token, ignoreCase = true)
        if (!matched) return false
    }
    return true
}

internal fun normalizeBlockRulePatternForSearch(rule: BlockRuleItem): String =
    when {
        rule.kind == BlockingRuleKind.REGEX -> rule.pattern.trim()
        rule.kind.isExtended ->
            when (val validation = ExtendedBlockRuleMatcher.validateAndNormalize(rule.kind, rule.pattern)) {
                is ExtendedRuleValidationResult.Valid -> validation.rule.normalizedPattern
                is ExtendedRuleValidationResult.Invalid -> rule.pattern.trim()
            }

        else -> BlockRuleMatcher.normalizePattern(rule.type, rule.pattern)
    }

private fun formatBlockRuleSummaryForSearch(
    kind: BlockingRuleKind,
    pattern: String,
): String =
    when (kind) {
        BlockingRuleKind.NON_NUMERIC -> "All non-numeric / alphanumeric senders"
        BlockingRuleKind.INTERNATIONAL_PREFIX ->
            when {
                pattern == ExtendedBlockRuleMatcher.NON_LOCAL_INTERNATIONAL_INPUT ||
                    pattern.equals("NON_LOCAL", ignoreCase = true) ->
                    "All non-local international senders"

                pattern.startsWith("!") && pattern.length > 1 ->
                    "All international except ${pattern.substring(1)}"

                else -> pattern
            }

        else -> pattern
    }

private fun ruleKindSearchLabel(kind: BlockingRuleKind): String =
    when (kind) {
        BlockingRuleKind.SENDER -> "Sender"
        BlockingRuleKind.HEADER -> "Header"
        BlockingRuleKind.PREFIX -> "Prefix"
        BlockingRuleKind.KEYWORD -> "Keyword"
        BlockingRuleKind.WILDCARD -> "Wildcard"
        BlockingRuleKind.NON_NUMERIC -> "Non-numeric"
        BlockingRuleKind.INTERNATIONAL_PREFIX -> "Intl prefix international"
        BlockingRuleKind.REGEX -> "Advanced pattern regex"
    }
