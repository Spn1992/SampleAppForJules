package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import kotlin.math.abs

class PassbookPerformanceBenchmarkTest {
    private data class RefundBenchmarkFixture(
        val transactions: List<FinancialTransaction>,
        val existingLinks: List<RefundLink>,
        val targetRefund: FinancialTransaction,
    )

    @Test
    fun benchmarkCategorize5000TransactionsWith50CustomCategories() {
        val customCategories = buildCustomCategories()
        val merchantRules = buildMerchantRules()
        val transactions = buildCategorizationTransactions(count = 5_000)
        val overrides =
            mapOf(
                "txn-0" to PassbookCategoryKey.custom("custom-50"),
                "txn-1" to PassbookCategoryKey.custom("deleted-category"),
                "txn-2" to PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL),
            )

        val legacyResult = runLegacyCategorization(transactions, customCategories, merchantRules, overrides)
        val optimizedResult = runOptimizedCategorization(transactions, customCategories, merchantRules, overrides)
        assertEquals(legacyResult, optimizedResult)

        val iterations = 5
        val legacyTimesNs = LongArray(iterations)
        val optimizedTimesNs = LongArray(iterations)
        for (i in 0 until iterations) {
            val startLegacy = System.nanoTime()
            val legacy = runLegacyCategorization(transactions, customCategories, merchantRules, overrides)
            legacyTimesNs[i] = System.nanoTime() - startLegacy

            val startOpt = System.nanoTime()
            val opt = runOptimizedCategorization(transactions, customCategories, merchantRules, overrides)
            optimizedTimesNs[i] = System.nanoTime() - startOpt

            assertEquals(legacy.size, opt.size)
        }

        val legacyMedianMs = legacyTimesNs.sorted()[iterations / 2] / 1_000_000.0
        val optimizedMedianMs = optimizedTimesNs.sorted()[iterations / 2] / 1_000_000.0
        println(
            "BENCHMARK categorize(5000 txns, 50 custom categories): " +
                "legacy_median_ms=${"%.2f".format(Locale.ROOT, legacyMedianMs)}, " +
                "optimized_median_ms=${"%.2f".format(Locale.ROOT, optimizedMedianMs)}",
        )
        assertTrue("Expected optimized categorization to complete", optimizedMedianMs >= 0.0)
    }

    @Test
    fun benchmarkRefundRanking2000TransactionsWith500Links() {
        val fixture = buildRefundBenchmarkFixture(txnCount = 2_000, linkCount = 500)
        verifyRefundBenchmarkCorrectness(fixture)

        val iterations = 10
        val legacyTimesNs = LongArray(iterations)
        val optimizedRankTimesNs = LongArray(iterations)
        val optimizedManualTimesNs = LongArray(iterations)
        for (i in 0 until iterations) {
            val startLegacy = System.nanoTime()
            val legacy = runLegacyManualCandidateScan(fixture)
            legacyTimesNs[i] = System.nanoTime() - startLegacy

            val startRank = System.nanoTime()
            val ranked =
                PassbookRefundMatchRanker.rankCandidateDebitsForRefund(
                    refund = fixture.targetRefund,
                    allTransactions = fixture.transactions,
                    existingLinks = fixture.existingLinks,
                )
            optimizedRankTimesNs[i] = System.nanoTime() - startRank

            val startManual = System.nanoTime()
            val manual =
                PassbookRefundMatchRanker.eligibleManualPickerCandidates(
                    target = fixture.targetRefund,
                    allTransactions = fixture.transactions,
                    existingLinks = fixture.existingLinks,
                )
            optimizedManualTimesNs[i] = System.nanoTime() - startManual

            assertEquals(legacy.size, manual.size)
            assertTrue(ranked.isNotEmpty())
        }

        val p95Idx = ((iterations * 95) / 100).coerceAtMost(iterations - 1)
        val legacyP95Ms = legacyTimesNs.sorted()[p95Idx] / 1_000_000.0
        val optimizedRankP95Ms = optimizedRankTimesNs.sorted()[p95Idx] / 1_000_000.0
        val optimizedManualP95Ms = optimizedManualTimesNs.sorted()[p95Idx] / 1_000_000.0
        println(
            "BENCHMARK refundRanking(2000 txns, 500 links): " +
                "legacy_p95_ms=${"%.2f".format(Locale.ROOT, legacyP95Ms)}, " +
                "optimized_rank_p95_ms=${"%.2f".format(Locale.ROOT, optimizedRankP95Ms)}, " +
                "optimized_manual_p95_ms=${"%.2f".format(Locale.ROOT, optimizedManualP95Ms)}",
        )
        assertTrue("Expected optimized ranking to complete", optimizedRankP95Ms >= 0.0)
    }

    private fun verifyRefundBenchmarkCorrectness(fixture: RefundBenchmarkFixture) {
        val legacyRemainingById = runLegacyManualCandidateScan(fixture).toMap()
        val optimizedRanked =
            PassbookRefundMatchRanker.rankCandidateDebitsForRefund(
                refund = fixture.targetRefund,
                allTransactions = fixture.transactions,
                existingLinks = fixture.existingLinks,
                maxSuggestions = 10,
            )
        val optimizedManual =
            PassbookRefundMatchRanker.eligibleManualPickerCandidates(
                target = fixture.targetRefund,
                allTransactions = fixture.transactions,
                existingLinks = fixture.existingLinks,
            )
        assertTrue(optimizedRanked.isNotEmpty())
        assertEquals(legacyRemainingById.size, optimizedManual.size)
        optimizedManual.forEach { candidate ->
            assertEquals(legacyRemainingById[candidate.transaction.id], candidate.remainingDebitPaise)
        }
        assertRankedOrdering(optimizedRanked)
    }

    private fun buildCustomCategories(): List<PassbookCustomCategory> =
        (1..MAX_CUSTOM_CATEGORIES).map { idx ->
            PassbookCustomCategory(
                id = "custom-$idx",
                label = "Custom Category $idx",
                createdAtEpochMillis = 1_700_000_000_000L + idx,
            )
        }

    private fun buildMerchantRules(): Map<String, PassbookCategoryKey> =
        (0 until 100).associate { idx ->
            "merchant brand $idx" to PassbookCategoryKey.custom("custom-${(idx % MAX_CUSTOM_CATEGORIES) + 1}")
        }

    private fun buildCategorizationTransactions(count: Int): List<FinancialTransaction> =
        (0 until count).map { idx ->
            val merchant = "Merchant   Brand ${idx % 120}"
            FinancialTransaction(
                id = "txn-$idx",
                sourceSmsId = "sms-$idx",
                accountId = "acct-hdfc-4821",
                institution = "HDFC Bank",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "4821",
                state = FinancialTransactionState.POSTED_EXPENSE,
                rrn = null,
                merchantRaw = merchant.uppercase(Locale.ROOT),
                merchantNormalized = merchant,
                merchantDisplayName = merchant,
                amountPaise = 25_000L + (idx % 500) * 100L,
                occurredAtEpochMillis = 1_710_000_000_000L + idx * 60_000L,
                paymentRail = PaymentRail.UPI,
                direction = TransactionDirection.DEBIT,
            )
        }

    private fun runLegacyCategorization(
        transactions: List<FinancialTransaction>,
        customCategories: List<PassbookCustomCategory>,
        merchantRules: Map<String, PassbookCategoryKey>,
        overrides: Map<String, PassbookCategoryKey>,
    ): List<PassbookResolvedCategory> =
        transactions.map { txn ->
            val validIds = customCategories.mapTo(hashSetOf()) { it.id }
            val key = resolveLegacyCategoryKey(txn, overrides[txn.id], merchantRules, validIds)
            resolvePassbookCategory(key, customCategories)
        }

    private fun resolveLegacyCategoryKey(
        txn: FinancialTransaction,
        overrideKey: PassbookCategoryKey?,
        merchantRules: Map<String, PassbookCategoryKey>,
        validIds: Set<String>,
    ): PassbookCategoryKey {
        val candidate =
            overrideKey ?: merchantRules[
                txn.merchantNormalized
                    .trim()
                    .replace(Regex("\\s+"), " ")
                    .lowercase(Locale.ROOT),
            ]
        if (candidate != null) {
            return if (candidate.builtInOrNull != null || candidate.customIdOrNull in validIds) {
                candidate
            } else {
                PassbookCategoryKey.of(PassbookExpenseCategory.OTHER)
            }
        }
        return PassbookCategoryKey.of(PassbookExpenseCategorizer.categorize(txn))
    }

    private fun runOptimizedCategorization(
        transactions: List<FinancialTransaction>,
        customCategories: List<PassbookCustomCategory>,
        merchantRules: Map<String, PassbookCategoryKey>,
        overrides: Map<String, PassbookCategoryKey>,
    ): List<PassbookResolvedCategory> {
        val customCategoriesById = customCategories.associateBy { it.id }
        val validIds = customCategoriesById.keys
        return transactions.map { txn ->
            val resolvedKey =
                PassbookExpenseCategorizer.categorizeKey(
                    txn = txn,
                    categoryOverrideKey = overrides[txn.id],
                    merchantRules = merchantRules,
                    validCustomCategoryIds = validIds,
                )
            resolvePassbookCategory(resolvedKey, customCategoriesById)
        }
    }

    private fun buildRefundBenchmarkFixture(
        txnCount: Int,
        linkCount: Int,
    ): RefundBenchmarkFixture {
        val baseMillis = 1_773_500_000_000L
        val transactions =
            (0 until txnCount).map { idx ->
                val isDebit = idx % 4 != 0
                val dayOffset = (idx % 40).toLong()
                FinancialTransaction(
                    id = if (isDebit) "debit-$idx" else "credit-$idx",
                    sourceSmsId = "sms-$idx",
                    accountId = "acct-hdfc-${1000 + (idx % 5)}",
                    institution = "HDFC Bank",
                    accountKind = AccountKind.RUPAY_CREDIT_CARD,
                    last4 = (1000 + (idx % 5)).toString(),
                    state = FinancialTransactionState.POSTED_EXPENSE,
                    rrn = "607400${idx.toString().padStart(6, '0')}",
                    merchantRaw = "SWIGGY INSTAMART ORDER ${idx % 25}",
                    merchantNormalized = "swiggy instamart ${idx % 25}",
                    merchantDisplayName = "Swiggy Instamart ${idx % 25}",
                    amountPaise = 45_000L + (idx % 10) * 5_000L,
                    occurredAtEpochMillis = baseMillis - dayOffset * PassbookRefundMatchRanker.MILLIS_PER_DAY,
                    paymentRail = PaymentRail.CARD,
                    direction = if (isDebit) TransactionDirection.DEBIT else TransactionDirection.CREDIT,
                )
            }
        val debits = transactions.filter { it.direction == TransactionDirection.DEBIT }
        val existingLinks =
            (0 until linkCount).map { idx ->
                RefundLink(
                    refundTransactionId = "historical-refund-$idx",
                    debitTransactionId = debits[idx % debits.size].id,
                    appliedAmountPaise = 10_000L,
                    updatedAtEpochMillis = baseMillis,
                )
            }
        val targetRefund =
            FinancialTransaction(
                id = "refund-target",
                sourceSmsId = "sms-refund-target",
                accountId = "acct-hdfc-1000",
                institution = "HDFC Bank",
                accountKind = AccountKind.RUPAY_CREDIT_CARD,
                last4 = "1000",
                state = FinancialTransactionState.POSTED_EXPENSE,
                rrn = "607499999999",
                merchantRaw = "REFUND SWIGGY INSTAMART 0",
                merchantNormalized = "swiggy instamart 0",
                merchantDisplayName = "Swiggy Instamart 0",
                amountPaise = 35_000L,
                occurredAtEpochMillis = baseMillis + PassbookRefundMatchRanker.MILLIS_PER_DAY,
                paymentRail = PaymentRail.CARD,
                direction = TransactionDirection.CREDIT,
            )
        return RefundBenchmarkFixture(transactions, existingLinks, targetRefund)
    }

    private fun runLegacyManualCandidateScan(fixture: RefundBenchmarkFixture): List<Pair<String, Long>> {
        val alreadyLinked =
            fixture.existingLinks.firstOrNull { it.refundTransactionId == fixture.targetRefund.id }?.debitTransactionId
        return fixture.transactions.mapNotNull { debit ->
            if (!PassbookRefundMatchRanker.isEligibleRefundDebit(debit) ||
                debit.id == fixture.targetRefund.id ||
                debit.id == alreadyLinked
            ) {
                return@mapNotNull null
            }
            val remaining =
                PassbookRefundMatchRanker.remainingUnrefundedPaise(
                    debit = debit,
                    refundLinks = fixture.existingLinks,
                    excludingRefundId = fixture.targetRefund.id,
                )
            if (remaining <= 0L) return@mapNotNull null
            val targetTokens = PassbookRefundMatchRanker.normalizeMerchantTokens(fixture.targetRefund)
            val debitTokens = PassbookRefundMatchRanker.normalizeMerchantTokens(debit)
            if (targetTokens.isEmpty() && debitTokens.isEmpty()) return@mapNotNull null
            debit.id to remaining
        }
    }

    private fun assertRankedOrdering(ranked: List<RefundMatchCandidate>) {
        for (i in 0 until ranked.lastIndex) {
            val a = ranked[i]
            val b = ranked[i + 1]
            val aRrn = RefundMatchReason.EXACT_RRN in a.reasons
            val bRrn = RefundMatchReason.EXACT_RRN in b.reasons
            assertTrue(aRrn || !bRrn)
            if (aRrn == bRrn) {
                assertTrue(a.score > b.score || (a.score == b.score && abs(a.daysApart) <= abs(b.daysApart)))
            }
        }
    }
}
