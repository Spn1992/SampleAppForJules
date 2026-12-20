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
    val byReason =
        when (reasonFilter) {
            QuarantineReasonFilter.ALL -> messages
            QuarantineReasonFilter.SPAM -> messages.filter { it.reason is QuarantineReason.Spam }
            QuarantineReasonFilter.UNKNOWN_SENDER ->
                messages.filter { it.reason is QuarantineReason.UnknownSender }
            QuarantineReasonFilter.BLOCKED_RULE ->
                messages.filter { it.reason is QuarantineReason.BlockedRule }
        }
    val tokens =
        query
            .trim()
            .split(QUARANTINE_SEARCH_TOKEN_SPLIT)
            .filter { it.isNotEmpty() }
    if (tokens.isEmpty()) return byReason
    return byReason.filter { item ->
        val rulePattern = (item.reason as? QuarantineReason.BlockedRule)?.pattern.orEmpty()
        val haystack = "${item.senderAddress} ${item.body} $rulePattern"
        tokens.all { token -> haystack.contains(token, ignoreCase = true) }
    }
}
