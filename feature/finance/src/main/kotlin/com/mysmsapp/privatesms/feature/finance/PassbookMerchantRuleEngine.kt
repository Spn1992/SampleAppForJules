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

class CompiledMerchantRuleIndex private constructor(
    internal val rawExactRules: Map<String, PassbookCategoryKey>,
    internal val exactRuleActions: Map<String, PassbookMerchantRuleActions>,
    internal val canonicalExactKeys: Set<String>,
    internal val containsRules: List<CompiledContainsRule>,
) {
    fun isEmpty(): Boolean = exactRuleActions.isEmpty() && containsRules.isEmpty()

    internal fun lookupExactActions(
        canonicalKey: String,
        normalizedMerchant: String,
    ): PassbookMerchantRuleActions? {
        if (exactRuleActions.isEmpty()) return null
        if (canonicalKey.isNotEmpty()) {
            exactRuleActions[canonicalKey]?.let { return it }
        }
        return if (normalizedMerchant.isNotEmpty() && normalizedMerchant != canonicalKey) {
            exactRuleActions[normalizedMerchant]
        } else {
            null
        }
    }

    /**
     * Resolves the winning multi-action bundle for [txn] anchored to original parsed statement text
     * (`merchantNormalized`, `merchantRaw`, `merchantDisplayName`).
     *
     * Precedence: exact rule match > longest-pattern contains rule (lexicographical tie-break).
     */
    internal fun resolveActions(txn: FinancialTransaction): PassbookMerchantRuleActions? {
        if (isEmpty()) return null
        val canonicalKey = PassbookExpenseCategorizer.resolveMerchantRuleLookupKey(txn)
        val normalizedMerchant = normalizeMerchantRuleKey(txn.merchantNormalized)
        if (canonicalKey.isNotEmpty() || normalizedMerchant.isNotEmpty()) {
            lookupExactActions(canonicalKey, normalizedMerchant)?.let { return it }
        }
        if (containsRules.isEmpty()) return null
        val normalizedDisplay = normalizeMerchantRuleKey(txn.merchantDisplayName)
        return findMatchingContainsRule(
            normalizedMerchant = normalizedMerchant,
            normalizedDisplay = normalizedDisplay,
            canonicalKey = canonicalKey,
            containsRules = containsRules,
        )?.actions
    }

    /**
     * Resolves the winning multi-action bundle for a normalized merchant key (such as
     * `RecurringCadenceDebitProjection.merchantKey`) using exact rules first and then
     * priority-sorted `CONTAINS` rules.
     */
    internal fun resolveActionsForMerchantKey(merchantKey: String): PassbookMerchantRuleActions? {
        if (isEmpty()) return null
        val normalizedMerchant = normalizeMerchantRuleKey(merchantKey)
        val canonicalKey = normalizeExactMerchantRuleKey(merchantKey)
        if (canonicalKey.isEmpty() && normalizedMerchant.isEmpty()) return null
        lookupExactActions(canonicalKey, normalizedMerchant)?.let { return it }
        if (containsRules.isEmpty()) return null
        return findMatchingContainsRule(
            normalizedMerchant = normalizedMerchant,
            normalizedDisplay = "",
            canonicalKey = canonicalKey,
            containsRules = containsRules,
        )?.actions
    }

    internal fun resolveCategoryKey(txn: FinancialTransaction): PassbookCategoryKey? = resolveActions(txn)?.effectiveCategoryKey

    internal fun findMatchingPatternRule(txn: FinancialTransaction): PassbookMerchantPatternRule? {
        if (containsRules.isEmpty()) return null
        val matched =
            findMatchingContainsRule(
                normalizedMerchant = normalizeMerchantRuleKey(txn.merchantNormalized),
                normalizedDisplay = normalizeMerchantRuleKey(txn.merchantDisplayName),
                canonicalKey = PassbookExpenseCategorizer.resolveMerchantRuleLookupKey(txn),
                containsRules = containsRules,
            )
        return matched?.takeIf { it.effectiveCategoryKey != null }
    }

    companion object {
        val EMPTY: CompiledMerchantRuleIndex =
            CompiledMerchantRuleIndex(
                rawExactRules = emptyMap(),
                exactRuleActions = emptyMap(),
                canonicalExactKeys = emptySet(),
                containsRules = emptyList(),
            )

        private val CONTAINS_PRIORITY_COMPARATOR =
            compareByDescending<CompiledContainsRule> { it.normalizedPattern.length }
                .thenBy { it.normalizedPattern }

        fun compile(
            exactRules: Map<String, PassbookCategoryKey> = emptyMap(),
            patternRules: List<PassbookMerchantPatternRule> = emptyList(),
            exactRuleActions: Map<String, PassbookMerchantRuleActions> = emptyMap(),
        ): CompiledMerchantRuleIndex {
            if (exactRules.isEmpty() && patternRules.isEmpty() && exactRuleActions.isEmpty()) return EMPTY
            val mergedExactActions = mergeExactRuleActions(exactRules, exactRuleActions)
            val compiledContains = compileContainsRules(patternRules)
            if (mergedExactActions.isEmpty() && compiledContains.isEmpty()) return EMPTY
            return CompiledMerchantRuleIndex(
                rawExactRules = exactRules,
                exactRuleActions = mergedExactActions,
                canonicalExactKeys = compileCanonicalExactKeys(mergedExactActions.keys),
                containsRules = compiledContains,
            )
        }

        private fun mergeExactRuleActions(
            exactRules: Map<String, PassbookCategoryKey>,
            exactRuleActions: Map<String, PassbookMerchantRuleActions>,
        ): Map<String, PassbookMerchantRuleActions> {
            if (exactRules.isEmpty() && exactRuleActions.isEmpty()) return emptyMap()
            val merged = LinkedHashMap<String, PassbookMerchantRuleActions>(exactRules.size + exactRuleActions.size)
            for ((rawKey, categoryKey) in exactRules) {
                val effectiveCat = categoryKey.targetOrNull ?: continue
                merged[rawKey] = PassbookMerchantRuleActions(categoryKey = effectiveCat)
            }
            for ((rawKey, rawActions) in exactRuleActions) {
                val normalized = rawActions.normalized()
                if (!normalized.hasAnyAction) continue
                val existing = merged[rawKey]
                val combined =
                    if (existing != null && normalized.effectiveCategoryKey == null) {
                        normalized.copy(categoryKey = existing.effectiveCategoryKey)
                    } else {
                        normalized
                    }
                merged[rawKey] = combined
            }
            return merged
        }

        private fun compileCanonicalExactKeys(exactKeys: Set<String>): Set<String> {
            if (exactKeys.isEmpty()) return emptySet()
            return HashSet<String>(exactKeys.size).apply {
                for (rawKey in exactKeys) {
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
            if (!rule.hasAnyAction) return null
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
    internal fun isExcludedByAnnotationOrRule(
        annotation: TransactionAnnotation?,
        actions: PassbookMerchantRuleActions?,
    ): Boolean =
        annotation?.excludedFromSpend == true ||
            (actions?.excludeFromSpend == true && annotation?.excludeFromSpendOverride != false)

    /**
     * Single-pass batch preview aggregator that assigns each transaction to its highest-precedence
     * winning rule (`O(1)` exact lookup, then first matching priority-sorted `CONTAINS` rule) and
     * accumulates [PassbookMerchantRuleMatchPreview] counts for every saved rule in [compiledRuleIndex].
     */
    fun computeBatchPreviews(
        preparedTransactions: PreparedMerchantRuleTransactions,
        categoryKeyOverrides: Map<String, PassbookCategoryKey>,
        compiledRuleIndex: CompiledMerchantRuleIndex,
        annotations: Map<String, TransactionAnnotation> = emptyMap(),
    ): PassbookMerchantRuleBatchPreviews {
        if (preparedTransactions.isEmpty() || compiledRuleIndex.isEmpty()) {
            return PassbookMerchantRuleBatchPreviews.EMPTY
        }
        val exactAccumulators =
            LinkedHashMap<String, MutableRulePreviewAccumulator>(compiledRuleIndex.exactRuleActions.size)
        val exactSlotsByCanonicalKey = HashMap<String, MutableList<MutableRulePreviewAccumulator>>()
        for ((rawKey, actions) in compiledRuleIndex.exactRuleActions) {
            val acc = MutableRulePreviewAccumulator(targetActions = actions)
            exactAccumulators[rawKey] = acc
            val canonicalKey = normalizeExactMerchantRuleKey(rawKey)
            if (canonicalKey.isNotEmpty()) {
                exactSlotsByCanonicalKey.getOrPut(canonicalKey) { ArrayList(1) }.add(acc)
            }
        }
        val containsAccumulators =
            Array(compiledRuleIndex.containsRules.size) { idx ->
                MutableRulePreviewAccumulator(targetActions = compiledRuleIndex.containsRules[idx].rule.actions)
            }

        accumulateBatchPreviewMatches(
            preparedTransactions = preparedTransactions,
            categoryKeyOverrides = categoryKeyOverrides,
            annotations = annotations,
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
        targetCategoryKey: PassbookCategoryKey = PassbookCategoryKey.KEEP_CURRENT,
        replacingPattern: String? = null,
        replacingMatchMode: PassbookMerchantRuleMatchMode? = null,
        annotations: Map<String, TransactionAnnotation> = emptyMap(),
        targetActions: PassbookMerchantRuleActions? = null,
    ): PassbookMerchantRuleMatchPreview {
        val candidatePattern = normalizePreviewCandidatePattern(pattern, matchMode)
        if (candidatePattern.isEmpty() || preparedTransactions.isEmpty()) {
            return PassbookMerchantRuleMatchPreview()
        }
        val resolvedActions =
            targetActions?.normalized()
                ?: PassbookMerchantRuleActions(categoryKey = targetCategoryKey.targetOrNull)
        return when (matchMode) {
            PassbookMerchantRuleMatchMode.EXACT ->
                computeExactRulePreview(
                    preparedTransactions = preparedTransactions,
                    categoryKeyOverrides = categoryKeyOverrides,
                    annotations = annotations,
                    canonicalPattern = candidatePattern,
                    targetActions = resolvedActions,
                )

            PassbookMerchantRuleMatchMode.CONTAINS ->
                computeContainsRulePreview(
                    preparedTransactions = preparedTransactions,
                    categoryKeyOverrides = categoryKeyOverrides,
                    annotations = annotations,
                    compiledRuleIndex = compiledRuleIndex,
                    candidatePattern = candidatePattern,
                    targetActions = resolvedActions,
                    replacingPattern = replacingPattern,
                    replacingMatchMode = replacingMatchMode,
                )
        }
    }
}

private class MutableRulePreviewAccumulator(
    val targetActions: PassbookMerchantRuleActions,
) {
    var totalMatchedCount: Int = 0
    val conflictingCategoryIds: LinkedHashSet<String> = LinkedHashSet()
    val conflictingExclusionIds: LinkedHashSet<String> = LinkedHashSet()
    var renameAffectedCount: Int = 0
    var tagAffectedCount: Int = 0
    var exclusionAffectedCount: Int = 0

    fun recordMatch(
        txnId: String,
        existingOverride: PassbookCategoryKey?,
        annotation: TransactionAnnotation?,
    ) {
        totalMatchedCount += 1
        val targetCategory = targetActions.effectiveCategoryKey
        if (targetCategory != null && existingOverride != null && existingOverride != targetCategory) {
            conflictingCategoryIds.add(txnId)
        }
        if (targetActions.normalizedRenameMerchantTo != null) {
            renameAffectedCount += 1
        }
        if (targetActions.normalizedTagsToAdd.isNotEmpty()) {
            tagAffectedCount += 1
        }
        if (targetActions.excludeFromSpend) {
            exclusionAffectedCount += 1
            if (annotation?.excludedFromSpend != true && annotation?.excludeFromSpendOverride == false) {
                conflictingExclusionIds.add(txnId)
            }
        }
    }

    fun toPreview(): PassbookMerchantRuleMatchPreview =
        if (totalMatchedCount == 0) {
            PassbookMerchantRuleMatchPreview()
        } else {
            val combinedConflictCount =
                if (conflictingExclusionIds.isEmpty()) {
                    conflictingCategoryIds.size
                } else if (conflictingCategoryIds.isEmpty()) {
                    conflictingExclusionIds.size
                } else {
                    (conflictingCategoryIds + conflictingExclusionIds).size
                }
            PassbookMerchantRuleMatchPreview(
                totalMatchedCount = totalMatchedCount,
                conflictingOverrideCount = combinedConflictCount,
                conflictingTransactionIds = conflictingCategoryIds,
                conflictingExclusionTransactionIds = conflictingExclusionIds,
                renameAffectedCount = renameAffectedCount,
                tagAffectedCount = tagAffectedCount,
                exclusionAffectedCount = exclusionAffectedCount,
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

@Suppress("LongParameterList")
private fun accumulateBatchPreviewMatches(
    preparedTransactions: PreparedMerchantRuleTransactions,
    categoryKeyOverrides: Map<String, PassbookCategoryKey>,
    annotations: Map<String, TransactionAnnotation>,
    compiledRuleIndex: CompiledMerchantRuleIndex,
    exactSlotsByCanonicalKey: Map<String, List<MutableRulePreviewAccumulator>>,
    containsAccumulators: Array<MutableRulePreviewAccumulator>,
) {
    val containsRules = compiledRuleIndex.containsRules
    val containsCount = containsRules.size
    for (txn in preparedTransactions.items) {
        val existingOverride = categoryKeyOverrides[txn.id]
        val annotation = annotations[txn.id]
        if (recordExactMatchIfPresent(txn, existingOverride, annotation, exactSlotsByCanonicalKey)) {
            continue
        }
        if (containsCount == 0) continue
        accumulateWinningContainsMatch(
            txn = txn,
            existingOverride = existingOverride,
            annotation = annotation,
            containsRules = containsRules,
            containsAccumulators = containsAccumulators,
        )
    }
}

private fun recordExactMatchIfPresent(
    txn: PreparedMerchantRuleTransaction,
    existingOverride: PassbookCategoryKey?,
    annotation: TransactionAnnotation?,
    exactSlotsByCanonicalKey: Map<String, List<MutableRulePreviewAccumulator>>,
): Boolean {
    val canonicalKey = txn.canonicalKey
    if (canonicalKey.isEmpty()) return false
    val exactSlots = exactSlotsByCanonicalKey[canonicalKey] ?: return false
    for (slot in exactSlots) {
        slot.recordMatch(txn.id, existingOverride, annotation)
    }
    return true
}

private fun accumulateWinningContainsMatch(
    txn: PreparedMerchantRuleTransaction,
    existingOverride: PassbookCategoryKey?,
    annotation: TransactionAnnotation?,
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
                containsAccumulators[idx].recordMatch(txn.id, existingOverride, annotation)
            }
            idx += 1
        }
        return
    }
}

private fun computeExactRulePreview(
    preparedTransactions: PreparedMerchantRuleTransactions,
    categoryKeyOverrides: Map<String, PassbookCategoryKey>,
    annotations: Map<String, TransactionAnnotation>,
    canonicalPattern: String,
    targetActions: PassbookMerchantRuleActions,
): PassbookMerchantRuleMatchPreview {
    val accumulator = MutableRulePreviewAccumulator(targetActions)
    for (txn in preparedTransactions.items) {
        if (txn.canonicalKey == canonicalPattern) {
            accumulator.recordMatch(txn.id, categoryKeyOverrides[txn.id], annotations[txn.id])
        }
    }
    return accumulator.toPreview()
}

@Suppress("LongParameterList")
private fun computeContainsRulePreview(
    preparedTransactions: PreparedMerchantRuleTransactions,
    categoryKeyOverrides: Map<String, PassbookCategoryKey>,
    annotations: Map<String, TransactionAnnotation>,
    compiledRuleIndex: CompiledMerchantRuleIndex,
    candidatePattern: String,
    targetActions: PassbookMerchantRuleActions,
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
    val accumulator = MutableRulePreviewAccumulator(targetActions)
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
        accumulator.recordMatch(txn.id, categoryKeyOverrides[txn.id], annotations[txn.id])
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
