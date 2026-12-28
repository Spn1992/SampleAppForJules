package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.model.FinancialTransaction

internal data class CompiledContainsRule(
    val rule: PassbookMerchantPatternRule,
    val normalizedPattern: String,
    val alnumPattern: String,
) {
    val meetsPreviewMinLength: Boolean
        get() = alnumPattern.length >= MIN_CONTAINS_RULE_ALPHANUMERIC_LENGTH
}

internal class CompiledMerchantRuleIndex private constructor(
    internal val rawExactRules: Map<String, PassbookCategoryKey>,
    internal val canonicalExactKeys: Set<String>,
    internal val containsRules: List<CompiledContainsRule>,
) {
    fun isEmpty(): Boolean = rawExactRules.isEmpty() && containsRules.isEmpty()

    internal fun lookupExact(
        canonicalKey: String,
        normalizedMerchant: String,
    ): PassbookCategoryKey? {
        if (rawExactRules.isEmpty()) return null
        if (canonicalKey.isNotEmpty()) {
            rawExactRules[canonicalKey]?.let { return it }
        }
        return if (normalizedMerchant.isNotEmpty() && normalizedMerchant != canonicalKey) {
            rawExactRules[normalizedMerchant]
        } else {
            null
        }
    }

    internal fun resolveCategoryKey(txn: FinancialTransaction): PassbookCategoryKey? {
        if (isEmpty()) return null
        val canonicalKey = PassbookExpenseCategorizer.resolveMerchantRuleLookupKey(txn)
        val normalizedMerchant = normalizeMerchantRuleKey(txn.merchantNormalized)
        if (canonicalKey.isNotEmpty() || normalizedMerchant.isNotEmpty()) {
            lookupExact(canonicalKey, normalizedMerchant)?.let { return it }
        }
        if (containsRules.isEmpty()) return null
        val normalizedDisplay = normalizeMerchantRuleKey(txn.merchantDisplayName)
        return findMatchingContainsRule(
            normalizedMerchant = normalizedMerchant,
            normalizedDisplay = normalizedDisplay,
            canonicalKey = canonicalKey,
            containsRules = containsRules,
        )?.categoryKey
    }

    internal fun findMatchingPatternRule(txn: FinancialTransaction): PassbookMerchantPatternRule? {
        if (containsRules.isEmpty()) return null
        return findMatchingContainsRule(
            normalizedMerchant = normalizeMerchantRuleKey(txn.merchantNormalized),
            normalizedDisplay = normalizeMerchantRuleKey(txn.merchantDisplayName),
            canonicalKey = PassbookExpenseCategorizer.resolveMerchantRuleLookupKey(txn),
            containsRules = containsRules,
        )
    }

    companion object {
        val EMPTY: CompiledMerchantRuleIndex =
            CompiledMerchantRuleIndex(
                rawExactRules = emptyMap(),
                canonicalExactKeys = emptySet(),
                containsRules = emptyList(),
            )

        private val CONTAINS_PRIORITY_COMPARATOR =
            compareByDescending<CompiledContainsRule> { it.normalizedPattern.length }
                .thenBy { it.normalizedPattern }

        fun compile(
            exactRules: Map<String, PassbookCategoryKey> = emptyMap(),
            patternRules: List<PassbookMerchantPatternRule> = emptyList(),
        ): CompiledMerchantRuleIndex {
            if (exactRules.isEmpty() && patternRules.isEmpty()) return EMPTY
            return CompiledMerchantRuleIndex(
                rawExactRules = exactRules,
                canonicalExactKeys = compileCanonicalExactKeys(exactRules),
                containsRules = compileContainsRules(patternRules),
            )
        }

        private fun compileCanonicalExactKeys(exactRules: Map<String, PassbookCategoryKey>): Set<String> {
            if (exactRules.isEmpty()) return emptySet()
            return HashSet<String>(exactRules.size).apply {
                for (rawKey in exactRules.keys) {
                    val canonical = normalizeExactMerchantRuleKey(rawKey)
                    if (canonical.isNotEmpty()) {
                        add(canonical)
                    }
                }
            }
        }

        private fun compileContainsRules(patternRules: List<PassbookMerchantPatternRule>): List<CompiledContainsRule> {
            if (patternRules.isEmpty()) return emptyList()
            return ArrayList<CompiledContainsRule>(patternRules.size).apply {
                for (rule in patternRules) {
                    compileSingleContainsRule(rule)?.let(::add)
                }
                sortWith(CONTAINS_PRIORITY_COMPARATOR)
            }
        }

        private fun compileSingleContainsRule(rule: PassbookMerchantPatternRule): CompiledContainsRule? {
            if (rule.matchMode != PassbookMerchantRuleMatchMode.CONTAINS) return null
            val normalized = normalizeMerchantRuleKey(rule.pattern)
            if (normalized.isEmpty()) return null
            val alnum = extractMerchantRuleAlphanumericKey(normalized)
            if (alnum.isEmpty()) return null
            return CompiledContainsRule(
                rule = rule,
                normalizedPattern = normalized,
                alnumPattern = alnum,
            )
        }
    }
}

internal data class PreparedMerchantRuleTransaction(
    val id: String,
    val canonicalKey: String,
    val normalizedMerchant: String,
    val normalizedDisplay: String,
)

internal class PreparedMerchantRuleTransactions private constructor(
    internal val items: List<PreparedMerchantRuleTransaction>,
    internal val merchantDisplayByCanonicalKey: Map<String, String>,
) {
    val size: Int
        get() = items.size

    fun isEmpty(): Boolean = items.isEmpty()

    companion object {
        val EMPTY: PreparedMerchantRuleTransactions =
            PreparedMerchantRuleTransactions(
                items = emptyList(),
                merchantDisplayByCanonicalKey = emptyMap(),
            )

        fun from(transactions: List<FinancialTransaction>): PreparedMerchantRuleTransactions {
            if (transactions.isEmpty()) return EMPTY
            val items = ArrayList<PreparedMerchantRuleTransaction>(transactions.size)
            val displayByCanonicalKey = HashMap<String, String>()
            for (txn in transactions) {
                val canonicalKey = PassbookExpenseCategorizer.resolveMerchantRuleLookupKey(txn)
                val normalizedMerchant = normalizeMerchantRuleKey(txn.merchantNormalized)
                val normalizedDisplay = normalizeMerchantRuleKey(txn.merchantDisplayName)
                items.add(
                    PreparedMerchantRuleTransaction(
                        id = txn.id,
                        canonicalKey = canonicalKey,
                        normalizedMerchant = normalizedMerchant,
                        normalizedDisplay = normalizedDisplay,
                    ),
                )
                if (canonicalKey.isNotEmpty() && canonicalKey !in displayByCanonicalKey) {
                    val display = normalizeMerchantRuleDisplayLabel(txn.merchantDisplayName)
                    if (display.isNotEmpty()) {
                        displayByCanonicalKey[canonicalKey] = display
                    }
                }
            }
            return PreparedMerchantRuleTransactions(
                items = items,
                merchantDisplayByCanonicalKey = displayByCanonicalKey,
            )
        }
    }
}

internal data class PassbookMerchantRuleBatchPreviews(
    val exactPreviews: Map<String, PassbookMerchantRuleMatchPreview> = emptyMap(),
    val containsPreviews: Map<String, PassbookMerchantRuleMatchPreview> = emptyMap(),
) {
    fun previewFor(
        matchMode: PassbookMerchantRuleMatchMode,
        pattern: String,
    ): PassbookMerchantRuleMatchPreview =
        when (matchMode) {
            PassbookMerchantRuleMatchMode.EXACT -> exactPreviews[pattern] ?: PassbookMerchantRuleMatchPreview()
            PassbookMerchantRuleMatchMode.CONTAINS -> containsPreviews[pattern] ?: PassbookMerchantRuleMatchPreview()
        }

    companion object {
        val EMPTY: PassbookMerchantRuleBatchPreviews = PassbookMerchantRuleBatchPreviews()
    }
}

internal object PassbookMerchantRuleEngine {
    /**
     * Single-pass batch preview aggregator that assigns each transaction to its highest-precedence
     * winning rule (`O(1)` exact lookup, then first matching priority-sorted `CONTAINS` rule) and
     * accumulates [PassbookMerchantRuleMatchPreview] counts for every saved rule in [compiledRuleIndex].
     */
    fun computeBatchPreviews(
        preparedTransactions: PreparedMerchantRuleTransactions,
        categoryKeyOverrides: Map<String, PassbookCategoryKey>,
        compiledRuleIndex: CompiledMerchantRuleIndex,
    ): PassbookMerchantRuleBatchPreviews {
        if (preparedTransactions.isEmpty() || compiledRuleIndex.isEmpty()) {
            return PassbookMerchantRuleBatchPreviews.EMPTY
        }
        val exactAccumulators = LinkedHashMap<String, MutableRulePreviewAccumulator>(compiledRuleIndex.rawExactRules.size)
        val exactSlotsByCanonicalKey = HashMap<String, MutableList<MutableRulePreviewAccumulator>>()
        for ((rawKey, categoryKey) in compiledRuleIndex.rawExactRules) {
            val acc = MutableRulePreviewAccumulator(targetCategoryKey = categoryKey)
            exactAccumulators[rawKey] = acc
            val canonicalKey = normalizeExactMerchantRuleKey(rawKey)
            if (canonicalKey.isNotEmpty()) {
                exactSlotsByCanonicalKey.getOrPut(canonicalKey) { ArrayList(1) }.add(acc)
            }
        }
        val containsAccumulators =
            Array(compiledRuleIndex.containsRules.size) { idx ->
                MutableRulePreviewAccumulator(targetCategoryKey = compiledRuleIndex.containsRules[idx].rule.categoryKey)
            }

        accumulateBatchPreviewMatches(
            preparedTransactions = preparedTransactions,
            categoryKeyOverrides = categoryKeyOverrides,
            compiledRuleIndex = compiledRuleIndex,
            exactSlotsByCanonicalKey = exactSlotsByCanonicalKey,
            containsAccumulators = containsAccumulators,
        )

        val exactPreviews =
            LinkedHashMap<String, PassbookMerchantRuleMatchPreview>(exactAccumulators.size).apply {
                for ((rawKey, acc) in exactAccumulators) {
                    put(rawKey, acc.toPreview())
                }
            }
        val containsPreviews =
            LinkedHashMap<String, PassbookMerchantRuleMatchPreview>(compiledRuleIndex.containsRules.size).apply {
                for (i in compiledRuleIndex.containsRules.indices) {
                    val rule = compiledRuleIndex.containsRules[i].rule
                    if (rule.pattern !in this) {
                        put(rule.pattern, containsAccumulators[i].toPreview())
                    }
                }
            }
        return PassbookMerchantRuleBatchPreviews(
            exactPreviews = exactPreviews,
            containsPreviews = containsPreviews,
        )
    }

    @Suppress("LongParameterList")
    fun computeMatchPreview(
        preparedTransactions: PreparedMerchantRuleTransactions,
        categoryKeyOverrides: Map<String, PassbookCategoryKey>,
        compiledRuleIndex: CompiledMerchantRuleIndex,
        pattern: String,
        matchMode: PassbookMerchantRuleMatchMode,
        targetCategoryKey: PassbookCategoryKey,
        replacingPattern: String? = null,
        replacingMatchMode: PassbookMerchantRuleMatchMode? = null,
    ): PassbookMerchantRuleMatchPreview {
        val candidatePattern = normalizePreviewCandidatePattern(pattern, matchMode)
        if (candidatePattern.isEmpty() || preparedTransactions.isEmpty()) {
            return PassbookMerchantRuleMatchPreview()
        }
        return when (matchMode) {
            PassbookMerchantRuleMatchMode.EXACT ->
                computeExactRulePreview(
                    preparedTransactions = preparedTransactions,
                    categoryKeyOverrides = categoryKeyOverrides,
                    canonicalPattern = candidatePattern,
                    targetCategoryKey = targetCategoryKey,
                )

            PassbookMerchantRuleMatchMode.CONTAINS ->
                computeContainsRulePreview(
                    preparedTransactions = preparedTransactions,
                    categoryKeyOverrides = categoryKeyOverrides,
                    compiledRuleIndex = compiledRuleIndex,
                    candidatePattern = candidatePattern,
                    targetCategoryKey = targetCategoryKey,
                    replacingPattern = replacingPattern,
                    replacingMatchMode = replacingMatchMode,
                )
        }
    }
}

private class MutableRulePreviewAccumulator(
    val targetCategoryKey: PassbookCategoryKey,
) {
    var totalMatchedCount: Int = 0
    val conflictingIds: LinkedHashSet<String> = LinkedHashSet()

    fun recordMatch(
        txnId: String,
        existingOverride: PassbookCategoryKey?,
    ) {
        totalMatchedCount += 1
        if (existingOverride != null && existingOverride != targetCategoryKey) {
            conflictingIds.add(txnId)
        }
    }

    fun toPreview(): PassbookMerchantRuleMatchPreview =
        if (totalMatchedCount == 0) {
            PassbookMerchantRuleMatchPreview()
        } else {
            PassbookMerchantRuleMatchPreview(
                totalMatchedCount = totalMatchedCount,
                conflictingOverrideCount = conflictingIds.size,
                conflictingTransactionIds = conflictingIds,
            )
        }
}

private fun findMatchingContainsRule(
    normalizedMerchant: String,
    normalizedDisplay: String,
    canonicalKey: String,
    containsRules: List<CompiledContainsRule>,
): PassbookMerchantPatternRule? {
    if (normalizedMerchant.isEmpty() && normalizedDisplay.isEmpty() && canonicalKey.isEmpty()) return null
    for (compiled in containsRules) {
        if (
            matchesContainsPattern(
                normalizedMerchant = normalizedMerchant,
                normalizedDisplay = normalizedDisplay,
                canonicalKey = canonicalKey,
                normalizedPattern = compiled.normalizedPattern,
                alnumPattern = compiled.alnumPattern,
            )
        ) {
            return compiled.rule
        }
    }
    return null
}

private fun accumulateBatchPreviewMatches(
    preparedTransactions: PreparedMerchantRuleTransactions,
    categoryKeyOverrides: Map<String, PassbookCategoryKey>,
    compiledRuleIndex: CompiledMerchantRuleIndex,
    exactSlotsByCanonicalKey: Map<String, List<MutableRulePreviewAccumulator>>,
    containsAccumulators: Array<MutableRulePreviewAccumulator>,
) {
    val containsRules = compiledRuleIndex.containsRules
    val containsCount = containsRules.size
    for (txn in preparedTransactions.items) {
        val existingOverride = categoryKeyOverrides[txn.id]
        if (recordExactMatchIfPresent(txn, existingOverride, exactSlotsByCanonicalKey)) {
            continue
        }
        if (containsCount == 0) continue
        accumulateWinningContainsMatch(
            txn = txn,
            existingOverride = existingOverride,
            containsRules = containsRules,
            containsAccumulators = containsAccumulators,
        )
    }
}

private fun recordExactMatchIfPresent(
    txn: PreparedMerchantRuleTransaction,
    existingOverride: PassbookCategoryKey?,
    exactSlotsByCanonicalKey: Map<String, List<MutableRulePreviewAccumulator>>,
): Boolean {
    val canonicalKey = txn.canonicalKey
    if (canonicalKey.isEmpty()) return false
    val exactSlots = exactSlotsByCanonicalKey[canonicalKey] ?: return false
    for (slot in exactSlots) {
        slot.recordMatch(txn.id, existingOverride)
    }
    return true
}

private fun accumulateWinningContainsMatch(
    txn: PreparedMerchantRuleTransaction,
    existingOverride: PassbookCategoryKey?,
    containsRules: List<CompiledContainsRule>,
    containsAccumulators: Array<MutableRulePreviewAccumulator>,
) {
    val containsCount = containsRules.size
    for (i in 0 until containsCount) {
        val compiled = containsRules[i]
        if (
            !matchesContainsPattern(
                normalizedMerchant = txn.normalizedMerchant,
                normalizedDisplay = txn.normalizedDisplay,
                canonicalKey = txn.canonicalKey,
                normalizedPattern = compiled.normalizedPattern,
                alnumPattern = compiled.alnumPattern,
            )
        ) {
            continue
        }
        val winningPattern = compiled.normalizedPattern
        var idx = i
        while (idx < containsCount && containsRules[idx].normalizedPattern == winningPattern) {
            if (containsRules[idx].meetsPreviewMinLength) {
                containsAccumulators[idx].recordMatch(txn.id, existingOverride)
            }
            idx += 1
        }
        return
    }
}

private fun computeExactRulePreview(
    preparedTransactions: PreparedMerchantRuleTransactions,
    categoryKeyOverrides: Map<String, PassbookCategoryKey>,
    canonicalPattern: String,
    targetCategoryKey: PassbookCategoryKey,
): PassbookMerchantRuleMatchPreview {
    val accumulator = MutableRulePreviewAccumulator(targetCategoryKey)
    for (txn in preparedTransactions.items) {
        if (txn.canonicalKey == canonicalPattern) {
            accumulator.recordMatch(txn.id, categoryKeyOverrides[txn.id])
        }
    }
    return accumulator.toPreview()
}

@Suppress("LongParameterList")
private fun computeContainsRulePreview(
    preparedTransactions: PreparedMerchantRuleTransactions,
    categoryKeyOverrides: Map<String, PassbookCategoryKey>,
    compiledRuleIndex: CompiledMerchantRuleIndex,
    candidatePattern: String,
    targetCategoryKey: PassbookCategoryKey,
    replacingPattern: String?,
    replacingMatchMode: PassbookMerchantRuleMatchMode?,
): PassbookMerchantRuleMatchPreview {
    val candidateAlnum = extractMerchantRuleAlphanumericKey(candidatePattern)
    if (candidateAlnum.isEmpty()) return PassbookMerchantRuleMatchPreview()
    val replacingExactKey =
        if (replacingMatchMode == PassbookMerchantRuleMatchMode.EXACT) {
            replacingPattern?.let(::normalizeExactMerchantRuleKey)?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
    val replacingContainsPattern =
        if (replacingMatchMode == PassbookMerchantRuleMatchMode.CONTAINS) {
            replacingPattern?.let(::normalizeMerchantRuleKey)?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
    val higherPriorityContains =
        selectHigherPriorityContainsRules(
            containsRules = compiledRuleIndex.containsRules,
            candidatePattern = candidatePattern,
            replacingContainsPattern = replacingContainsPattern,
        )
    val exactKeys = compiledRuleIndex.canonicalExactKeys
    val accumulator = MutableRulePreviewAccumulator(targetCategoryKey)
    for (txn in preparedTransactions.items) {
        val canonicalKey = txn.canonicalKey
        if (canonicalKey.isNotEmpty() && canonicalKey != replacingExactKey && canonicalKey in exactKeys) {
            continue
        }
        if (
            !matchesContainsPattern(
                normalizedMerchant = txn.normalizedMerchant,
                normalizedDisplay = txn.normalizedDisplay,
                canonicalKey = canonicalKey,
                normalizedPattern = candidatePattern,
                alnumPattern = candidateAlnum,
            )
        ) {
            continue
        }
        if (matchesAnyCompiledContainsRule(txn, higherPriorityContains)) {
            continue
        }
        accumulator.recordMatch(txn.id, categoryKeyOverrides[txn.id])
    }
    return accumulator.toPreview()
}

private fun selectHigherPriorityContainsRules(
    containsRules: List<CompiledContainsRule>,
    candidatePattern: String,
    replacingContainsPattern: String?,
): List<CompiledContainsRule> {
    if (containsRules.isEmpty()) return emptyList()
    return buildList {
        for (compiled in containsRules) {
            val pattern = compiled.normalizedPattern
            if (pattern == replacingContainsPattern || pattern == candidatePattern) {
                continue
            }
            if (isHigherPriorityContainsPattern(pattern, candidatePattern, hasBest = true)) {
                add(compiled)
            } else {
                break
            }
        }
    }
}

private fun matchesAnyCompiledContainsRule(
    txn: PreparedMerchantRuleTransaction,
    rules: List<CompiledContainsRule>,
): Boolean {
    for (compiled in rules) {
        if (
            matchesContainsPattern(
                normalizedMerchant = txn.normalizedMerchant,
                normalizedDisplay = txn.normalizedDisplay,
                canonicalKey = txn.canonicalKey,
                normalizedPattern = compiled.normalizedPattern,
                alnumPattern = compiled.alnumPattern,
            )
        ) {
            return true
        }
    }
    return false
}
