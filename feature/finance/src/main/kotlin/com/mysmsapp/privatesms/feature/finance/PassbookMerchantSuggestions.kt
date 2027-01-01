package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.model.FinancialTransaction
import java.util.Locale

internal const val DEFAULT_MERCHANT_SUGGESTION_LIMIT = 5

internal fun collectKnownMerchantNames(
    allTransactions: List<FinancialTransaction>,
    exactRuleActions: Map<String, PassbookMerchantRuleActions> = emptyMap(),
    patternRules: List<PassbookMerchantPatternRule> = emptyList(),
): List<String> {
    val byLower = LinkedHashMap<String, String>()
    allTransactions.forEach { txn ->
        val candidate = normalizeMerchantRenameTarget(txn.merchantDisplayName) ?: return@forEach
        byLower.putIfAbsent(candidate.lowercase(Locale.ROOT), candidate)
    }
    exactRuleActions.values.forEach { action ->
        val candidate = action.normalizedRenameMerchantTo ?: return@forEach
        byLower.putIfAbsent(candidate.lowercase(Locale.ROOT), candidate)
    }
    patternRules.forEach { rule ->
        val candidate = normalizeMerchantRenameTarget(rule.renameMerchantTo) ?: return@forEach
        byLower.putIfAbsent(candidate.lowercase(Locale.ROOT), candidate)
    }
    return byLower.values.sortedBy { it.lowercase(Locale.ROOT) }
}

internal fun filterKnownMerchantSuggestions(
    query: String,
    knownMerchantNames: List<String>,
    maxSuggestions: Int = DEFAULT_MERCHANT_SUGGESTION_LIMIT,
): List<String> {
    val trimmedQuery = query.trim()
    if (trimmedQuery.isEmpty() || maxSuggestions <= 0 || knownMerchantNames.isEmpty()) {
        return emptyList()
    }
    val deduped = LinkedHashMap<String, String>()
    knownMerchantNames.forEach { rawName ->
        val candidate = rawName.trim()
        if (candidate.isEmpty()) return@forEach
        deduped.putIfAbsent(candidate.lowercase(Locale.ROOT), candidate)
    }
    val normalizedQuery = trimmedQuery.lowercase(Locale.ROOT)
    if (deduped.containsKey(normalizedQuery)) {
        return emptyList()
    }
    val prefixMatches = mutableListOf<String>()
    val substringMatches = mutableListOf<String>()
    deduped.values.forEach { candidate ->
        when {
            candidate.startsWith(trimmedQuery, ignoreCase = true) -> prefixMatches.add(candidate)
            candidate.contains(trimmedQuery, ignoreCase = true) -> substringMatches.add(candidate)
        }
    }
    prefixMatches.sortBy { it.lowercase(Locale.ROOT) }
    substringMatches.sortBy { it.lowercase(Locale.ROOT) }
    return buildList(minOf(maxSuggestions, prefixMatches.size + substringMatches.size)) {
        for (match in prefixMatches) {
            if (size >= maxSuggestions) return@buildList
            add(match)
        }
        for (match in substringMatches) {
            if (size >= maxSuggestions) return@buildList
            add(match)
        }
    }
}
