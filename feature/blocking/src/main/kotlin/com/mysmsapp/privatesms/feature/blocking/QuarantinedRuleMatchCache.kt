package com.mysmsapp.privatesms.feature.blocking

import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.CompiledBlockRuleSet
import com.mysmsapp.privatesms.core.database.QuarantineCandidateMessageProjection
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

internal data class QuarantinedScanConfig(
    val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    val maxMessagesToScan: Int = QuarantinedRuleMatchCache.DEFAULT_MAX_MESSAGES_TO_SCAN,
    val maxQuarantinedResults: Int = QuarantinedRuleMatchCache.DEFAULT_MAX_QUARANTINED_RESULTS,
    val onCandidatesEvaluated: () -> Unit = {},
)

/**
 * Bounded, rule-versioned cache for evaluating block rules against stored SMS metadata.
 *
 * Designed to be confined to a single background coroutine/dispatcher (via `flowOn`):
 * - Bounds the scan to at most [maxMessagesToScan] messages and [maxQuarantinedResults] matches.
 * - Short-circuits rule matching when there are no active rules.
 * - Memoizes per-message matches (and per-sender matches when no keyword rules exist) across
 *   emissions with unchanged rules, pruning stale entries outside the active scan window.
 */
internal class QuarantinedRuleMatchCache(
    private val maxMessagesToScan: Int = DEFAULT_MAX_MESSAGES_TO_SCAN,
    private val maxQuarantinedResults: Int = DEFAULT_MAX_QUARANTINED_RESULTS,
) {
    init {
        require(maxMessagesToScan > 0) { "maxMessagesToScan must be positive" }
        require(maxQuarantinedResults > 0) { "maxQuarantinedResults must be positive" }
    }

    private data class RuleSignature(
        val ruleId: String,
        val ruleType: String,
        val pattern: String,
        val normalizedPattern: String,
        val isEnabled: Boolean,
    )

    private data class MessageMatchKey(
        val smsId: String,
        val senderAddress: String,
        val previewBody: String,
        val isSavedContact: Boolean = false,
    )

    private data class CachedRuleMatch(
        val matchedRule: BlockRuleEntity?,
    )

    private var cachedRuleSignatures: List<RuleSignature>? = null
    private var compiledRules: CompiledBlockRuleSet = CompiledBlockRuleSet.EMPTY
    private var hasBodyDependentRules: Boolean = false
    private val messageMatchCache = HashMap<MessageMatchKey, CachedRuleMatch>()
    private val senderMatchCache = HashMap<String, CachedRuleMatch>()

    fun evaluate(
        messages: List<SmsMessageMetaEntity>,
        rules: List<BlockRuleEntity>,
        matcher: BlockRuleMatcher,
        isUnknownSender: (String) -> Boolean = { false },
        savedContactStatusBySender: Map<String, Boolean> = emptyMap(),
    ): List<QuarantinedMessageItem> =
        evaluateCandidates(
            messages =
                messages.map { entity ->
                    QuarantineCandidateMessageProjection(
                        smsId = entity.smsId,
                        senderAddress = entity.senderAddress,
                        previewBody = entity.previewBody,
                        timestampEpochMillis = entity.timestampEpochMillis,
                        category = entity.category,
                    )
                },
            rules = rules,
            matcher = matcher,
            isUnknownSenderMessage = { sender, _ -> isUnknownSender(sender) },
            savedContactStatusBySender = savedContactStatusBySender,
        )

    fun evaluateCandidates(
        messages: List<QuarantineCandidateMessageProjection>,
        rules: List<BlockRuleEntity>,
        matcher: BlockRuleMatcher,
        isUnknownSender: (String) -> Boolean = { false },
        savedContactStatusBySender: Map<String, Boolean> = emptyMap(),
    ): List<QuarantinedMessageItem> =
        evaluateCandidates(
            messages = messages,
            rules = rules,
            matcher = matcher,
            isUnknownSenderMessage = { sender, _ -> isUnknownSender(sender) },
            savedContactStatusBySender = savedContactStatusBySender,
        )

    fun evaluateCandidates(
        messages: List<QuarantineCandidateMessageProjection>,
        rules: List<BlockRuleEntity>,
        matcher: BlockRuleMatcher,
        isUnknownSenderMessage: (senderAddress: String, messageBody: String) -> Boolean,
        savedContactStatusBySender: Map<String, Boolean> = emptyMap(),
    ): List<QuarantinedMessageItem> {
        syncRuleVersion(rules, matcher)

        val scanWindow =
            if (messages.size > maxMessagesToScan) {
                messages.subList(0, maxMessagesToScan)
            } else {
                messages
            }

        val results = ArrayList<QuarantinedMessageItem>(minOf(scanWindow.size, maxQuarantinedResults))
        val activeMessageKeys = HashSet<MessageMatchKey>(scanWindow.size)

        for (message in scanWindow) {
            val matchedRule =
                if (compiledRules.isEmpty) {
                    null
                } else {
                    val isSavedContact =
                        hasBodyDependentRules && savedContactStatusBySender[message.senderAddress] == true
                    val key =
                        MessageMatchKey(
                            smsId = message.smsId,
                            senderAddress = message.senderAddress,
                            previewBody = message.previewBody,
                            isSavedContact = isSavedContact,
                        )
                    activeMessageKeys.add(key)
                    resolveMatchedRule(key, message, compiledRules, matcher)
                }

            val reason = buildReason(matchedRule, message, isUnknownSenderMessage) ?: continue
            results.add(
                QuarantinedMessageItem(
                    smsId = message.smsId,
                    senderAddress = message.senderAddress,
                    body = message.previewBody,
                    timestampEpochMillis = message.timestampEpochMillis,
                    reason = reason,
                    simSlot = message.simSlot,
                ),
            )
            if (results.size >= maxQuarantinedResults) {
                break
            }
        }

        pruneStaleCacheEntries(activeMessageKeys)
        results.sortByDescending { it.timestampEpochMillis }
        return results
    }

    private fun syncRuleVersion(
        rules: List<BlockRuleEntity>,
        matcher: BlockRuleMatcher,
    ) {
        val signatures =
            rules.map { rule ->
                RuleSignature(
                    ruleId = rule.ruleId,
                    ruleType = rule.ruleType,
                    pattern = rule.pattern,
                    normalizedPattern = rule.normalizedPattern,
                    isEnabled = rule.isEnabled,
                )
            }
        if (signatures != cachedRuleSignatures) {
            cachedRuleSignatures = signatures
            compiledRules =
                if (rules.isEmpty()) {
                    CompiledBlockRuleSet.EMPTY
                } else {
                    matcher.compile(rules)
                }
            hasBodyDependentRules = compiledRules.hasBodyRules
            messageMatchCache.clear()
            senderMatchCache.clear()
        }
    }

    private fun resolveMatchedRule(
        key: MessageMatchKey,
        message: QuarantineCandidateMessageProjection,
        compiledRules: CompiledBlockRuleSet,
        matcher: BlockRuleMatcher,
    ): BlockRuleEntity? {
        messageMatchCache[key]?.let { return it.matchedRule }

        if (!hasBodyDependentRules) {
            senderMatchCache[message.senderAddress]?.let { cached ->
                messageMatchCache[key] = cached
                return cached.matchedRule
            }
        }

        val matched =
            matcher.findMatchingRule(
                compiledRules = compiledRules,
                senderAddress = message.senderAddress,
                messageBody = message.previewBody,
                isSavedContact = key.isSavedContact,
            )
        val cached = CachedRuleMatch(matched)
        messageMatchCache[key] = cached
        if (!hasBodyDependentRules) {
            senderMatchCache[message.senderAddress] = cached
        }
        return matched
    }

    private fun buildReason(
        matchedRule: BlockRuleEntity?,
        message: QuarantineCandidateMessageProjection,
        isUnknownSenderMessage: (senderAddress: String, messageBody: String) -> Boolean,
    ): QuarantineReason? =
        when {
            matchedRule != null -> {
                val parsedKind =
                    BlockingRuleKind.fromStorageType(matchedRule.ruleType)
                        ?: BlockingRuleKind.SENDER
                QuarantineReason.BlockedRule(
                    ruleId = matchedRule.ruleId,
                    ruleType = parsedKind.legacyType,
                    pattern = matchedRule.pattern,
                    ruleKind = parsedKind,
                )
            }

            message.category.equals(SmsCategory.SPAM.name, ignoreCase = true) -> {
                QuarantineReason.Spam
            }

            isUnknownSenderMessage(message.senderAddress, message.previewBody) -> {
                QuarantineReason.UnknownSender
            }

            else -> null
        }

    private fun pruneStaleCacheEntries(activeMessageKeys: Set<MessageMatchKey>) {
        if (messageMatchCache.size > maxMessagesToScan) {
            messageMatchCache.keys.retainAll(activeMessageKeys)
        }
        if (senderMatchCache.size > maxMessagesToScan) {
            senderMatchCache.clear()
        }
    }

    companion object {
        const val DEFAULT_MAX_MESSAGES_TO_SCAN = 500
        const val DEFAULT_MAX_QUARANTINED_RESULTS = 200
    }
}
