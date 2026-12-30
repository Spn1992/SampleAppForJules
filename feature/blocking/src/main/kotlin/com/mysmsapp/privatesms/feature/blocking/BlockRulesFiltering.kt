package com.mysmsapp.privatesms.feature.blocking

import com.mysmsapp.privatesms.core.database.BlockRuleMatcher

private val BLOCK_RULE_SEARCH_TOKEN_SPLIT = Regex("\\s+")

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
    val trimmedQuery = query.trim()
    val tokens =
        if (trimmedQuery.isEmpty()) {
            emptyList()
        } else {
            trimmedQuery.split(BLOCK_RULE_SEARCH_TOKEN_SPLIT)
        }
    if (kindFilter == null && tokens.isEmpty()) {
        return rules
    }
    val result = ArrayList<BlockRuleItem>()
    for (rule in rules) {
        if (kindFilter != null && rule.kind != kindFilter) continue
        if (tokens.isNotEmpty() && !matchesAllBlockRuleTokens(rule, tokens)) continue
        result.add(rule)
    }
    return result
}

private fun matchesAllBlockRuleTokens(
    rule: BlockRuleItem,
    tokens: List<String>,
): Boolean {
    val normalizedPattern = normalizeBlockRulePatternForSearch(rule)
    val patternDigits = BlockRuleMatcher.extractDigits(rule.pattern)
    val formattedLabel = formatBlockRuleSummaryForSearch(rule.kind, rule.pattern)
    val kindLabel = ruleKindSearchLabel(rule.kind)
    for (token in tokens) {
        val matched =
            rule.pattern.contains(token, ignoreCase = true) ||
                normalizedPattern.contains(token, ignoreCase = true) ||
                (patternDigits.isNotEmpty() && patternDigits.contains(token, ignoreCase = true)) ||
                formattedLabel.contains(token, ignoreCase = true) ||
                kindLabel.contains(token, ignoreCase = true) ||
                rule.kind.name.contains(token, ignoreCase = true) ||
                rule.kind.storageType.contains(token, ignoreCase = true)
        if (!matched) return false
    }
    return true
}

private fun normalizeBlockRulePatternForSearch(rule: BlockRuleItem): String =
    if (rule.kind.isExtended) {
        when (val validation = ExtendedBlockRuleMatcher.validateAndNormalize(rule.kind, rule.pattern)) {
            is ExtendedRuleValidationResult.Valid -> validation.rule.normalizedPattern
            is ExtendedRuleValidationResult.Invalid -> rule.pattern.trim()
        }
    } else {
        BlockRuleMatcher.normalizePattern(rule.type, rule.pattern)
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
