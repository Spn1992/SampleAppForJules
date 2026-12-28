package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PassbookMerchantRulesEngineTest {
    private data class RuleEngineFixture(
        val exactRules: Map<String, PassbookCategoryKey>,
        val patternRules: List<PassbookMerchantPatternRule>,
        val transactions: List<FinancialTransaction>,
        val overrides: Map<String, PassbookCategoryKey>,
    )

    @Test
    fun batchPreviews_matchLegacyReferenceBitForBitAcrossPrecedenceAndOverrides() {
        val fixture = buildPrecedenceFixture()
        val prepared = PreparedMerchantRuleTransactions.from(fixture.transactions)
        val compiled = CompiledMerchantRuleIndex.compile(fixture.exactRules, fixture.patternRules)
        val batchPreviews =
            PassbookMerchantRuleEngine.computeBatchPreviews(
                preparedTransactions = prepared,
                categoryKeyOverrides = fixture.overrides,
                compiledRuleIndex = compiled,
            )

        for ((rawKey, categoryKey) in fixture.exactRules) {
            val expected =
                referenceLegacyPreview(
                    fixture = fixture,
                    pattern = rawKey,
                    matchMode = PassbookMerchantRuleMatchMode.EXACT,
                    targetCategoryKey = categoryKey,
                )
            val actual = batchPreviews.previewFor(PassbookMerchantRuleMatchMode.EXACT, rawKey)
            assertEquals("Exact rule '$rawKey' mismatch", expected, actual)
        }

        for (rule in fixture.patternRules) {
            val expected =
                referenceLegacyPreview(
                    fixture = fixture,
                    pattern = rule.pattern,
                    matchMode = rule.matchMode,
                    targetCategoryKey = rule.categoryKey,
                )
            val actual = batchPreviews.previewFor(rule.matchMode, rule.pattern)
            assertEquals("Pattern rule '${rule.pattern}' mismatch", expected, actual)
        }
    }

    @Test
    fun draftPreview_matchesLegacyReferenceWithReplacingPatternAndMatchMode() {
        val food = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
        val travel = PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL)
        val shopping = PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING)
        val fixture =
            RuleEngineFixture(
                exactRules = mapOf("ubertrip" to food),
                patternRules =
                    listOf(
                        PassbookMerchantPatternRule("uber eats", food),
                        PassbookMerchantPatternRule("uber", travel),
                    ),
                transactions =
                    listOf(
                        sampleTxn("t1", "ubertrip", "Uber Trip"),
                        sampleTxn("t2", "ubereats", "Uber Eats"),
                        sampleTxn("t3", "uberauto", "Uber Auto"),
                    ),
                overrides = mapOf("t1" to shopping, "t2" to shopping, "t3" to shopping),
            )
        val prepared = PreparedMerchantRuleTransactions.from(fixture.transactions)
        val compiled = CompiledMerchantRuleIndex.compile(fixture.exactRules, fixture.patternRules)

        assertReplacingDraftMatchesLegacy(
            fixture = fixture,
            prepared = prepared,
            compiled = compiled,
            targetCategoryKey = travel,
            replacingPattern = "ubertrip",
            replacingMatchMode = PassbookMerchantRuleMatchMode.EXACT,
            expectedConflictingIds = setOf("t1", "t3"),
        )
        assertReplacingDraftMatchesLegacy(
            fixture = fixture,
            prepared = prepared,
            compiled = compiled,
            targetCategoryKey = travel,
            replacingPattern = "uber eats",
            replacingMatchMode = PassbookMerchantRuleMatchMode.CONTAINS,
            expectedConflictingIds = setOf("t2", "t3"),
        )
    }

    @Test
    fun compiledCategorizeKey_matchesLegacyOverloadAcrossAllPrecedenceTiers() {
        val food = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
        val travel = PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL)
        val shopping = PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING)
        val bills = PassbookCategoryKey.of(PassbookExpenseCategory.BILLS_AND_UTILITIES)
        val deletedCustom = PassbookCategoryKey.custom("deleted-id")

        val exactRules = mapOf("uber eats india" to shopping, "dmart" to deletedCustom)
        val patternRules =
            listOf(
                PassbookMerchantPatternRule("uber", travel),
                PassbookMerchantPatternRule("uber eats", food),
                PassbookMerchantPatternRule("beta", travel),
                PassbookMerchantPatternRule("alph", bills),
            )
        val compiled = CompiledMerchantRuleIndex.compile(exactRules, patternRules)
        val validCustomIds = setOf("active-id")
        val txns =
            listOf(
                sampleTxn("t1", "uber eats india", "Uber Eats India"),
                sampleTxn("t2", "uber eats express", "Uber Eats Express"),
                sampleTxn("t3", "uber moto", "Uber Moto"),
                sampleTxn("t4", "alpha beta mart", "Alpha Beta Mart"),
                sampleTxn("t5", "dmart", "D-Mart"),
                sampleTxn("t6", "zomato", "Zomato"),
            )

        for (txn in txns) {
            val legacyKey =
                PassbookExpenseCategorizer.categorizeKey(
                    txn = txn,
                    merchantRules = exactRules,
                    validCustomCategoryIds = validCustomIds,
                    merchantPatternRules = patternRules,
                )
            val compiledKey =
                PassbookExpenseCategorizer.categorizeKey(
                    txn = txn,
                    compiledRuleIndex = compiled,
                    validCustomCategoryIds = validCustomIds,
                )
            assertEquals("Mismatch for ${txn.id}", legacyKey, compiledKey)
            assertEquals(
                PassbookExpenseCategorizer.findMatchingPatternRule(txn, patternRules),
                PassbookExpenseCategorizer.findMatchingPatternRule(txn, compiled),
            )
        }
    }

    @Test
    fun singlePassBatchPreview_meetsPerformanceBoundsFor500RulesAnd5000Transactions() {
        val fixture = buildBenchmarkFixture()

        val startNanos = System.nanoTime()
        val prepared = PreparedMerchantRuleTransactions.from(fixture.transactions)
        val compiled = CompiledMerchantRuleIndex.compile(fixture.exactRules, fixture.patternRules)
        val batchPreviews =
            PassbookMerchantRuleEngine.computeBatchPreviews(
                preparedTransactions = prepared,
                categoryKeyOverrides = fixture.overrides,
                compiledRuleIndex = compiled,
            )
        val draftPreview =
            PassbookMerchantRuleEngine.computeMatchPreview(
                preparedTransactions = prepared,
                categoryKeyOverrides = fixture.overrides,
                compiledRuleIndex = compiled,
                pattern = "brand0",
                matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
                targetCategoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL),
            )
        val elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000L

        assertEquals(250, batchPreviews.exactPreviews.size)
        assertEquals(250, batchPreviews.containsPreviews.size)
        val totalMatchedAcrossAllRules =
            batchPreviews.exactPreviews.values.sumOf { it.totalMatchedCount } +
                batchPreviews.containsPreviews.values.sumOf { it.totalMatchedCount }
        assertTrue("Expected matched transactions across 500 rules", totalMatchedAcrossAllRules > 3_000)
        assertEquals(0, draftPreview.totalMatchedCount)
        assertTrue(
            "Expected 500 rules x 5,000 txns single-pass engine to complete under 2,500ms, took ${elapsedMillis}ms",
            elapsedMillis < 2_500L,
        )
    }

    @Suppress("LongParameterList")
    private fun assertReplacingDraftMatchesLegacy(
        fixture: RuleEngineFixture,
        prepared: PreparedMerchantRuleTransactions,
        compiled: CompiledMerchantRuleIndex,
        targetCategoryKey: PassbookCategoryKey,
        replacingPattern: String,
        replacingMatchMode: PassbookMerchantRuleMatchMode,
        expectedConflictingIds: Set<String>,
    ) {
        val expected =
            referenceLegacyPreview(
                fixture = fixture,
                pattern = "uber",
                matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
                targetCategoryKey = targetCategoryKey,
                replacingPattern = replacingPattern,
                replacingMatchMode = replacingMatchMode,
            )
        val actual =
            PassbookMerchantRuleEngine.computeMatchPreview(
                preparedTransactions = prepared,
                categoryKeyOverrides = fixture.overrides,
                compiledRuleIndex = compiled,
                pattern = "uber",
                matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
                targetCategoryKey = targetCategoryKey,
                replacingPattern = replacingPattern,
                replacingMatchMode = replacingMatchMode,
            )
        assertEquals(expected, actual)
        assertEquals(expectedConflictingIds.size, actual.totalMatchedCount)
        assertEquals(expectedConflictingIds, actual.conflictingTransactionIds)
    }

    private fun buildPrecedenceFixture(): RuleEngineFixture {
        val food = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
        val travel = PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL)
        val shopping = PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING)
        val bills = PassbookCategoryKey.of(PassbookExpenseCategory.BILLS_AND_UTILITIES)
        val customPets = PassbookCategoryKey.custom("pet-care")
        return RuleEngineFixture(
            exactRules =
                linkedMapOf(
                    "ubertrip" to travel,
                    "swiggy instamart" to shopping,
                    "dmart" to shopping,
                    "---" to bills,
                ),
            patternRules =
                listOf(
                    PassbookMerchantPatternRule("uber", travel),
                    PassbookMerchantPatternRule("uber eats", food),
                    PassbookMerchantPatternRule("beta", travel),
                    PassbookMerchantPatternRule("alph", bills),
                    PassbookMerchantPatternRule("swiggy", food),
                    PassbookMerchantPatternRule("pet", customPets),
                    PassbookMerchantPatternRule("ab", shopping),
                ),
            transactions =
                listOf(
                    sampleTxn("t1", "ubertrip", "Uber Trip"),
                    sampleTxn("t2", "ubereatsindia", "Uber Eats India"),
                    sampleTxn("t3", "uberauto", "Uber Auto"),
                    sampleTxn("t4", "swiggyinstamart", "Swiggy Instamart"),
                    sampleTxn("t5", "swiggyfood", "Swiggy Food"),
                    sampleTxn("t6", "alphabetamart", "Alpha Beta Mart"),
                    sampleTxn("t7", "dmart", "D-Mart"),
                    sampleTxn("t8", "petcomart", "Petco Mart"),
                    sampleTxn("t9", "abstore", "AB Store"),
                    sampleTxn("t10", "randomshop", "Random Shop"),
                ),
            overrides =
                mapOf(
                    "t1" to shopping,
                    "t2" to food,
                    "t3" to bills,
                    "t4" to food,
                    "t5" to travel,
                    "t6" to shopping,
                    "t8" to bills,
                ),
        )
    }

    private fun buildBenchmarkFixture(): RuleEngineFixture {
        val categories = PassbookExpenseCategory.entries.map(PassbookCategoryKey::of)
        val exactRules =
            LinkedHashMap<String, PassbookCategoryKey>(250).apply {
                for (i in 0 until 250) {
                    put("exactmerchant$i", categories[i % categories.size])
                }
            }
        val patternRules =
            List(250) { i ->
                PassbookMerchantPatternRule(
                    pattern = if (i % 5 == 0) "brand$i express" else "brand$i",
                    categoryKey = categories[(i + 1) % categories.size],
                )
            }
        val transactions =
            List(5_000) { i ->
                when (i % 3) {
                    0 -> sampleTxn("t$i", "exactmerchant${i % 250}", "Exact Merchant ${i % 250}")
                    1 -> sampleTxn("t$i", "brand${i % 250}expressstore", "Brand${i % 250} Express Store")
                    else -> sampleTxn("t$i", "unmatchedshop$i", "Unmatched Shop $i")
                }
            }
        val overrides =
            buildMap {
                for (i in 0 until 5_000 step 4) {
                    put("t$i", PassbookCategoryKey.of(PassbookExpenseCategory.OTHER))
                }
            }
        return RuleEngineFixture(exactRules, patternRules, transactions, overrides)
    }

    @Suppress("LongParameterList")
    private fun referenceLegacyPreview(
        fixture: RuleEngineFixture,
        pattern: String,
        matchMode: PassbookMerchantRuleMatchMode,
        targetCategoryKey: PassbookCategoryKey,
        replacingPattern: String? = null,
        replacingMatchMode: PassbookMerchantRuleMatchMode? = null,
    ): PassbookMerchantRuleMatchPreview {
        val candidatePattern = normalizePreviewCandidatePattern(pattern, matchMode)
        if (candidatePattern.isEmpty() || fixture.transactions.isEmpty()) {
            return PassbookMerchantRuleMatchPreview()
        }
        val effectiveExactKeys =
            if (matchMode == PassbookMerchantRuleMatchMode.CONTAINS) {
                buildEffectiveExactKeys(fixture.exactRules, replacingPattern, replacingMatchMode)
            } else {
                emptySet()
            }
        val competingContains =
            if (matchMode == PassbookMerchantRuleMatchMode.CONTAINS) {
                buildCompetingContainsPatterns(
                    patternRules = fixture.patternRules,
                    candidatePattern = candidatePattern,
                    replacingPattern = replacingPattern,
                    replacingMatchMode = replacingMatchMode,
                )
            } else {
                emptyList()
            }
        var totalMatched = 0
        val conflictingIds = LinkedHashSet<String>()
        for (txn in fixture.transactions) {
            if (!matchesLegacyMerchantRule(txn, candidatePattern, matchMode)) continue
            if (matchMode == PassbookMerchantRuleMatchMode.CONTAINS &&
                isShadowedInLegacyPreview(txn, candidatePattern, effectiveExactKeys, competingContains)
            ) {
                continue
            }
            totalMatched += 1
            val existingOverride = fixture.overrides[txn.id]
            if (existingOverride != null && existingOverride != targetCategoryKey) {
                conflictingIds.add(txn.id)
            }
        }
        return PassbookMerchantRuleMatchPreview(
            totalMatchedCount = totalMatched,
            conflictingOverrideCount = conflictingIds.size,
            conflictingTransactionIds = conflictingIds,
        )
    }

    private fun buildEffectiveExactKeys(
        existingExactRules: Map<String, PassbookCategoryKey>,
        replacingPattern: String?,
        replacingMatchMode: PassbookMerchantRuleMatchMode?,
    ): Set<String> {
        val replacingExactKey =
            if (replacingMatchMode == PassbookMerchantRuleMatchMode.EXACT) {
                replacingPattern?.let(::normalizeExactMerchantRuleKey)?.takeIf { it.isNotEmpty() }
            } else {
                null
            }
        return existingExactRules.keys
            .map(::normalizeExactMerchantRuleKey)
            .filter { it.isNotEmpty() && it != replacingExactKey }
            .toSet()
    }

    private fun buildCompetingContainsPatterns(
        patternRules: List<PassbookMerchantPatternRule>,
        candidatePattern: String,
        replacingPattern: String?,
        replacingMatchMode: PassbookMerchantRuleMatchMode?,
    ): List<String> {
        val replacingContains =
            if (replacingMatchMode == PassbookMerchantRuleMatchMode.CONTAINS) {
                replacingPattern?.let(::normalizeMerchantRuleKey)?.takeIf { it.isNotEmpty() }
            } else {
                null
            }
        return patternRules
            .asSequence()
            .filter { it.matchMode == PassbookMerchantRuleMatchMode.CONTAINS }
            .map { normalizeMerchantRuleKey(it.pattern) }
            .filter {
                it.isNotEmpty() &&
                    extractMerchantRuleAlphanumericKey(it).isNotEmpty() &&
                    it != replacingContains &&
                    it != candidatePattern
            }.toList()
    }

    private fun isShadowedInLegacyPreview(
        txn: FinancialTransaction,
        candidatePattern: String,
        effectiveExactKeys: Set<String>,
        competingContains: List<String>,
    ): Boolean {
        val canonicalKey = PassbookExpenseCategorizer.resolveMerchantRuleLookupKey(txn)
        if (canonicalKey.isNotEmpty() && canonicalKey in effectiveExactKeys) return true
        return competingContains.any { competing ->
            val higher =
                if (competing.length != candidatePattern.length) {
                    competing.length > candidatePattern.length
                } else {
                    competing < candidatePattern
                }
            higher &&
                matchesLegacyMerchantRule(
                    txn,
                    competing,
                    PassbookMerchantRuleMatchMode.CONTAINS,
                )
        }
    }

    private fun matchesLegacyMerchantRule(
        txn: FinancialTransaction,
        pattern: String,
        matchMode: PassbookMerchantRuleMatchMode,
    ): Boolean =
        when (matchMode) {
            PassbookMerchantRuleMatchMode.EXACT -> {
                val canonicalPattern = normalizeExactMerchantRuleKey(pattern)
                canonicalPattern.isNotEmpty() &&
                    PassbookExpenseCategorizer.resolveMerchantRuleLookupKey(txn) == canonicalPattern
            }

            PassbookMerchantRuleMatchMode.CONTAINS -> {
                val normalizedPattern = normalizeMerchantRuleKey(pattern)
                if (normalizedPattern.isEmpty()) {
                    false
                } else {
                    matchesContainsPattern(
                        normalizedMerchant = normalizeMerchantRuleKey(txn.merchantNormalized),
                        normalizedDisplay = normalizeMerchantRuleKey(txn.merchantDisplayName),
                        canonicalKey = PassbookExpenseCategorizer.resolveMerchantRuleLookupKey(txn),
                        normalizedPattern = normalizedPattern,
                        alnumPattern = extractMerchantRuleAlphanumericKey(normalizedPattern),
                    )
                }
            }
        }

    private fun sampleTxn(
        id: String,
        merchantNormalized: String,
        merchantDisplay: String,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms-$id",
            accountId = "acct-hdfc-1234",
            institution = "HDFC",
            last4 = "1234",
            accountKind = AccountKind.BANK_ACCOUNT,
            direction = TransactionDirection.DEBIT,
            amountPaise = 25_000L,
            merchantDisplayName = merchantDisplay,
            merchantNormalized = merchantNormalized,
            merchantRaw = merchantDisplay,
            paymentRail = PaymentRail.UPI,
            state = FinancialTransactionState.POSTED_EXPENSE,
            occurredAtEpochMillis = 1_794_652_800_000L,
        )
}
