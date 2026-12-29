package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset
import java.util.Locale

class WaveN1108SavingsGoalTagIndexTest {
    private val now = 1_796_500_000_000L
    private val utc = ZoneOffset.UTC

    private fun txn(
        id: String,
        amountPaise: Long,
        state: FinancialTransactionState = FinancialTransactionState.POSTED_EXPENSE,
        currencyCode: String = "INR",
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms-$id",
            accountId = "acct-1",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = state,
            merchantRaw = "SIP",
            merchantNormalized = "sip",
            merchantDisplayName = "SIP",
            amountPaise = amountPaise,
            occurredAtEpochMillis = now - 1_000L,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
            currencyCode = currencyCode,
        )

    private fun goal(
        id: String,
        name: String,
        targetPaise: Long = 10_000_000L,
        currencyCode: String = "INR",
    ): PassbookSavingsGoal =
        PassbookSavingsGoal(
            goalId = id,
            name = name,
            targetAmountPaise = targetPaise,
            currencyCode = currencyCode,
            createdAtEpochMillis = now - 5_000L,
            updatedAtEpochMillis = now,
        )

    private fun tagLink(
        id: String,
        goalId: String,
        targetId: String,
    ): PassbookSavingsGoalLink =
        PassbookSavingsGoalLink(
            linkId = id,
            goalId = goalId,
            linkType = PassbookSavingsGoalLinkType.TAG_RULE,
            targetId = targetId,
            createdAtEpochMillis = now,
            updatedAtEpochMillis = now,
        )

    @Test
    fun `deduplicates duplicate raw tags per transaction and normalizes case and whitespace`() {
        val travelGoal = goal(id = "g-travel", name = "Travel")
        val links = listOf(tagLink(id = "l-1", goalId = "g-travel", targetId = "  TrAvEl  "))
        val transactions = listOf(txn("t-1", 250_000L), txn("t-2", 150_000L))
        val annotations =
            mapOf(
                "t-1" to TransactionAnnotation(transactionId = "t-1", tags = listOf("Travel", " travel ", "TRAVEL")),
                "t-2" to TransactionAnnotation(transactionId = "t-2", tags = listOf("  travel\t")),
            )

        val fromAll =
            PassbookSavingsGoalCalculator
                .evaluateAll(
                    goals = listOf(travelGoal),
                    contributions = emptyList(),
                    referenceTimeMillis = now,
                    zoneId = utc,
                    links = links,
                    transactions = transactions,
                    transactionAnnotations = annotations,
                ).single()
        val fromSingle =
            PassbookSavingsGoalCalculator.evaluateGoal(
                goal = travelGoal,
                contributions = emptyList(),
                referenceTimeMillis = now,
                zoneId = utc,
                links = links,
                transactions = transactions,
                transactionAnnotations = annotations,
            )

        assertEquals(fromAll, fromSingle)
        assertEquals(400_000L, fromAll.taggedTransactionSavedPaise)
        val breakdown = fromAll.sourceBreakdowns.single()
        assertEquals("#  TrAvEl  ", breakdown.displayLabel)
        assertEquals(2, breakdown.matchedTransactionCount)
        assertEquals(400_000L, breakdown.rawAvailablePaise)
        assertEquals(400_000L, breakdown.contributedPaise)
    }

    @Test
    fun `isolates currencies and filters non-positive amounts, unsettled states, and empty tags`() {
        val inrGoal = goal(id = "g-inr", name = "INR Goal", currencyCode = " inr ")
        val usdGoal = goal(id = "g-usd", name = "USD Goal", currencyCode = "USD")
        val links =
            listOf(
                tagLink(id = "l-inr", goalId = "g-inr", targetId = "save"),
                tagLink(id = "l-usd", goalId = "g-usd", targetId = "save"),
            )
        val transactions =
            listOf(
                txn("t-posted", 100_000L, FinancialTransactionState.POSTED_EXPENSE, "INR"),
                txn("t-cc", 200_000L, FinancialTransactionState.CREDIT_CARD_UPI_SPEND, "inr"),
                txn("t-xfer", 300_000L, FinancialTransactionState.INTERNAL_TRANSFER, "INR"),
                txn("t-upcoming", 400_000L, FinancialTransactionState.UPCOMING_MANDATE, "INR"),
                txn("t-reg", 500_000L, FinancialTransactionState.MANDATE_REGISTRATION, "INR"),
                txn("t-zero", 0L, FinancialTransactionState.POSTED_EXPENSE, "INR"),
                txn("t-neg", -50_000L, FinancialTransactionState.POSTED_EXPENSE, "INR"),
                txn("t-empty-tags", 600_000L, FinancialTransactionState.POSTED_EXPENSE, "INR"),
                txn("t-blank-tags", 700_000L, FinancialTransactionState.POSTED_EXPENSE, "INR"),
                txn("t-usd", 800_000L, FinancialTransactionState.POSTED_EXPENSE, "usd"),
            )
        val annotations =
            mapOf(
                "t-posted" to TransactionAnnotation(transactionId = "t-posted", tags = listOf("save")),
                "t-cc" to TransactionAnnotation(transactionId = "t-cc", tags = listOf("SAVE")),
                "t-xfer" to TransactionAnnotation(transactionId = "t-xfer", tags = listOf(" save ")),
                "t-upcoming" to TransactionAnnotation(transactionId = "t-upcoming", tags = listOf("save")),
                "t-reg" to TransactionAnnotation(transactionId = "t-reg", tags = listOf("save")),
                "t-zero" to TransactionAnnotation(transactionId = "t-zero", tags = listOf("save")),
                "t-neg" to TransactionAnnotation(transactionId = "t-neg", tags = listOf("save")),
                "t-empty-tags" to TransactionAnnotation(transactionId = "t-empty-tags", tags = emptyList()),
                "t-blank-tags" to TransactionAnnotation(transactionId = "t-blank-tags", tags = listOf("", "   ")),
                "t-usd" to TransactionAnnotation(transactionId = "t-usd", tags = listOf("save")),
            )

        val results =
            PassbookSavingsGoalCalculator
                .evaluateAll(
                    goals = listOf(inrGoal, usdGoal),
                    contributions = emptyList(),
                    referenceTimeMillis = now,
                    zoneId = utc,
                    links = links,
                    transactions = transactions,
                    transactionAnnotations = annotations,
                ).associateBy { it.goal.goalId }

        val inrProgress = results.getValue("g-inr")
        assertEquals(600_000L, inrProgress.taggedTransactionSavedPaise)
        assertEquals(3, inrProgress.sourceBreakdowns.single().matchedTransactionCount)

        val usdProgress = results.getValue("g-usd")
        assertEquals(800_000L, usdProgress.taggedTransactionSavedPaise)
        assertEquals(1, usdProgress.sourceBreakdowns.single().matchedTransactionCount)
    }

    @Test
    fun `preserves first-link-claims-contribution semantics across sorted tag links and empty annotations`() {
        val g1 = goal(id = "g-1", name = "Trip")
        val links =
            listOf(
                tagLink(id = "l-z", goalId = "g-1", targetId = "vacation"),
                tagLink(id = "l-a", goalId = "g-1", targetId = "alpha"),
            )
        val transactions = listOf(txn("t-shared", 300_000L), txn("t-vac-only", 120_000L))
        val annotations =
            mapOf(
                "t-shared" to TransactionAnnotation(transactionId = "t-shared", tags = listOf("alpha", "vacation")),
                "t-vac-only" to TransactionAnnotation(transactionId = "t-vac-only", tags = listOf("vacation")),
            )

        val progress =
            PassbookSavingsGoalCalculator.evaluateGoal(
                goal = g1,
                contributions = emptyList(),
                referenceTimeMillis = now,
                zoneId = utc,
                links = links,
                transactions = transactions,
                transactionAnnotations = annotations,
            )

        assertEquals(420_000L, progress.taggedTransactionSavedPaise)
        assertEquals(2, progress.sourceBreakdowns.size)
        val first = progress.sourceBreakdowns[0]
        val second = progress.sourceBreakdowns[1]
        assertEquals("#alpha", first.displayLabel)
        assertEquals(1, first.matchedTransactionCount)
        assertEquals(300_000L, first.rawAvailablePaise)
        assertEquals(300_000L, first.contributedPaise)
        assertEquals("#vacation", second.displayLabel)
        assertEquals(2, second.matchedTransactionCount)
        assertEquals(420_000L, second.rawAvailablePaise)
        assertEquals(120_000L, second.contributedPaise)

        val emptyAnnotationsProgress =
            PassbookSavingsGoalCalculator.evaluateGoal(
                goal = g1,
                contributions = emptyList(),
                referenceTimeMillis = now,
                zoneId = utc,
                links = links,
                transactions = transactions,
                transactionAnnotations = emptyMap(),
            )
        assertEquals(0L, emptyAnnotationsProgress.taggedTransactionSavedPaise)
        assertEquals(listOf("#alpha", "#vacation"), emptyAnnotationsProgress.sourceBreakdowns.map { it.displayLabel })
        assertTrue(emptyAnnotationsProgress.sourceBreakdowns.all { it.matchedTransactionCount == 0 && it.rawAvailablePaise == 0L })
    }

    @Test
    fun `matches naive reference implementation bit-for-bit across diverse multi-goal inputs`() {
        val goals = listOf("INR", " inr ", "USD", "EUR").mapIndexed { i, c -> goal("g-${i + 1}", "G$i", currencyCode = c) }
        val specs = listOf("g-1:travel", "g-1:Holiday", "g-2:  travel  ", "g-2:sip", "g-3:travel", "g-4:none")
        val links = specs.mapIndexed { i, s -> tagLink("l-$i", s.substringBefore(':'), s.substringAfter(':')) }
        val currencies = listOf("INR", "inr", "USD", "EUR", "   ")
        val states = FinancialTransactionState.entries
        val tagPool = listOf("Travel", " travel ", "Holiday", "SIP", "bonus", "other", "")
        val txns =
            (0 until 120).map { i ->
                val amount = if (i % 17 == 0) 0L else (if (i % 19 == 0) -100L else (i + 1) * 1_000L)
                txn("t-$i", amount, states[i % states.size], currencies[i % currencies.size])
            }
        val anns =
            txns
                .mapIndexedNotNull { i, t ->
                    if (i % 7 == 0) return@mapIndexedNotNull null
                    t.id to TransactionAnnotation(t.id, tags = listOf(tagPool[i % tagPool.size], tagPool[(i * 3 + 1) % tagPool.size]))
                }.toMap()

        val actual =
            PassbookSavingsGoalCalculator.evaluateAll(
                goals,
                emptyList(),
                now,
                utc,
                links,
                transactions = txns,
                transactionAnnotations = anns,
            )
        for (progress in actual) {
            val gLinks =
                links
                    .filter { it.goalId == progress.goal.goalId }
                    .sortedWith(compareBy<PassbookSavingsGoalLink> { it.targetId.lowercase(Locale.ROOT) }.thenBy { it.linkId })
            val cur = PassbookSavingsGoalCalculator.normalizeCurrencyCode(progress.goal.currencyCode)
            val (expectedTotal, expectedBreakdowns) = naiveEvaluateTagLinks(cur, gLinks, txns, anns)
            assertEquals(expectedTotal, progress.taggedTransactionSavedPaise)
            assertEquals(expectedBreakdowns, progress.sourceBreakdowns)
            val single =
                PassbookSavingsGoalCalculator.evaluateGoal(
                    progress.goal,
                    emptyList(),
                    now,
                    utc,
                    links,
                    transactions = txns,
                    transactionAnnotations = anns,
                )
            assertEquals(progress, single)
        }
    }

    @Test
    fun `evaluates 10 goals with 5 tag links each across 5000 tagged transactions with linear scaling`() {
        val goals = (1..10).map { g -> goal("g-$g", "Goal $g", targetPaise = 100_000_000L) }
        val links =
            goals.flatMap { g ->
                (1..5).map { l ->
                    tagLink("l-${g.goalId}-$l", g.goalId, "tag-${(l + g.goalId.hashCode().and(7)) % 20}")
                }
            }
        val (smallTxns, smallAnn) = buildTaggedDataset(prefix = "s", count = 1_000)
        val (largeTxns, largeAnn) = buildTaggedDataset(prefix = "l", count = 5_000)

        repeat(3) {
            PassbookSavingsGoalCalculator.evaluateAll(
                goals,
                emptyList(),
                now,
                utc,
                links,
                transactions = smallTxns,
                transactionAnnotations = smallAnn,
            )
        }

        val largeResults =
            PassbookSavingsGoalCalculator.evaluateAll(
                goals,
                emptyList(),
                now,
                utc,
                links,
                transactions = largeTxns,
                transactionAnnotations = largeAnn,
            )
        assertEquals(10, largeResults.size)
        assertTrue(largeResults.all { it.taggedTransactionSavedPaise == 12_500_000L })

        val samples = 5
        val largeDurationsNs =
            LongArray(samples) {
                val start = System.nanoTime()
                PassbookSavingsGoalCalculator.evaluateAll(
                    goals,
                    emptyList(),
                    now,
                    utc,
                    links,
                    transactions = largeTxns,
                    transactionAnnotations = largeAnn,
                )
                System.nanoTime() - start
            }.sortedArray()
        val medianMs = largeDurationsNs[samples / 2] / 1_000_000.0
        assertTrue("Expected 5000-txn evaluation median ($medianMs ms) to stay well under 2000 ms", medianMs < 2_000.0)
    }

    private fun buildTaggedDataset(
        prefix: String,
        count: Int,
    ): Pair<List<FinancialTransaction>, Map<String, TransactionAnnotation>> {
        val transactions = (0 until count).map { i -> txn("$prefix-$i", 10_000L) }
        val annotations =
            transactions
                .mapIndexed { idx, t ->
                    t.id to TransactionAnnotation(transactionId = t.id, tags = listOf("Tag-${idx % 20}", " extra-${idx % 50} "))
                }.toMap()
        return transactions to annotations
    }

    private fun naiveEvaluateTagLinks(
        goalCurrency: String,
        tagLinks: List<PassbookSavingsGoalLink>,
        transactions: List<FinancialTransaction>,
        transactionAnnotations: Map<String, TransactionAnnotation>,
    ): Pair<Long, List<PassbookSavingsGoalSourceBreakdown>> {
        if (tagLinks.isEmpty()) return 0L to emptyList()
        val settledInCurrency =
            transactions.filter { txn ->
                txn.state in
                    setOf(
                        FinancialTransactionState.POSTED_EXPENSE,
                        FinancialTransactionState.CREDIT_CARD_UPI_SPEND,
                        FinancialTransactionState.INTERNAL_TRANSFER,
                    ) &&
                    PassbookSavingsGoalCalculator.normalizeCurrencyCode(txn.currencyCode) == goalCurrency &&
                    txn.amountPaise > 0L
            }
        val counted = HashSet<String>()
        var total = 0L
        val breakdowns = ArrayList<PassbookSavingsGoalSourceBreakdown>(tagLinks.size)
        for (link in tagLinks) {
            val targetKey = link.targetId.trim().lowercase(Locale.ROOT)
            var rawSum = 0L
            var countedSum = 0L
            var matched = 0
            for (txn in settledInCurrency) {
                val tags = transactionAnnotations[txn.id]?.tags.orEmpty()
                if (!tags.any { it.trim().lowercase(Locale.ROOT) == targetKey }) continue
                matched++
                rawSum += txn.amountPaise
                if (counted.add(txn.id)) {
                    countedSum += txn.amountPaise
                    total += txn.amountPaise
                }
            }
            breakdowns +=
                PassbookSavingsGoalSourceBreakdown(
                    link = link,
                    displayLabel = "#${link.targetId}",
                    contributedPaise = countedSum,
                    rawAvailablePaise = rawSum,
                    isOverAllocated = false,
                    matchedTransactionCount = matched,
                )
        }
        return total to breakdowns
    }
}
