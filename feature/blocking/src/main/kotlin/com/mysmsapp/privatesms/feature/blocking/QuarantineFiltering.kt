package com.mysmsapp.privatesms.feature.blocking

enum class QuarantineReasonFilter {
    ALL,
    SPAM,
    UNKNOWN_SENDER,
    BLOCKED_RULE,
}

private val QUARANTINE_SEARCH_TOKEN_SPLIT = Regex("\\s+")

/**
 * Filters quarantined messages locally in memory by [reasonFilter] and case-insensitive
 * whitespace-delimited search [query] tokens matching `senderAddress`, `body`, and
 * blocked rule `pattern`.
 */
internal fun filterQuarantinedMessages(
    messages: List<QuarantinedMessageItem>,
    query: String,
    reasonFilter: QuarantineReasonFilter,
): List<QuarantinedMessageItem> {
    val trimmedQuery = query.trim()
    val tokens =
        if (trimmedQuery.isEmpty()) {
            emptyList()
        } else {
            trimmedQuery.split(QUARANTINE_SEARCH_TOKEN_SPLIT)
        }
    if (reasonFilter == QuarantineReasonFilter.ALL && tokens.isEmpty()) {
        return messages
    }
    val result = ArrayList<QuarantinedMessageItem>()
    for (item in messages) {
        if (!matchesReasonFilter(item.reason, reasonFilter)) continue
        if (tokens.isNotEmpty() && !matchesAllTokens(item, tokens)) continue
        result.add(item)
    }
    return result
}

private fun matchesReasonFilter(
    reason: QuarantineReason,
    reasonFilter: QuarantineReasonFilter,
): Boolean =
    when (reasonFilter) {
        QuarantineReasonFilter.ALL -> true
        QuarantineReasonFilter.SPAM -> reason is QuarantineReason.Spam
        QuarantineReasonFilter.UNKNOWN_SENDER -> reason is QuarantineReason.UnknownSender
        QuarantineReasonFilter.BLOCKED_RULE -> reason is QuarantineReason.BlockedRule
    }

private fun matchesAllTokens(
    item: QuarantinedMessageItem,
    tokens: List<String>,
): Boolean {
    val rulePattern = (item.reason as? QuarantineReason.BlockedRule)?.pattern
    for (token in tokens) {
        val matched =
            item.senderAddress.contains(token, ignoreCase = true) ||
                item.body.contains(token, ignoreCase = true) ||
                (rulePattern != null && rulePattern.contains(token, ignoreCase = true))
        if (!matched) return false
    }
    return true
}
