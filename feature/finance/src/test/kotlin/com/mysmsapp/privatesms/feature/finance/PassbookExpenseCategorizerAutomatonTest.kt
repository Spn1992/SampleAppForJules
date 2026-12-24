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
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class PassbookExpenseCategorizerAutomatonTest {
    @Test
    fun equivalence_all175TokensIndividuallyAndAcrossFields() {
        val allTokenGroups =
            listOf(
                LegacyReferenceCategorizer.FOOD_TOKENS,
                LegacyReferenceCategorizer.BILLS_TOKENS,
                LegacyReferenceCategorizer.SHOPPING_TOKENS,
                LegacyReferenceCategorizer.TRAVEL_TOKENS,
                LegacyReferenceCategorizer.SUBSCRIPTION_TOKENS,
                LegacyReferenceCategorizer.EMI_WORD_TOKENS,
                LegacyReferenceCategorizer.EMI_PHRASE_TOKENS,
                LegacyReferenceCategorizer.SIP_WORD_TOKENS,
                LegacyReferenceCategorizer.SIP_PHRASE_TOKENS,
                LegacyReferenceCategorizer.TRANSFER_TOKENS,
            )
        assertEquals(175, allTokenGroups.sumOf { it.size })

        allTokenGroups.flatten().forEachIndexed { idx, token ->
            val variants =
                listOf(
                    sampleTxn(id = "exact-$idx", display = token, normalized = "", raw = ""),
                    sampleTxn(
                        id = "upper-$idx",
                        display = "",
                        normalized = token.uppercase(Locale.ROOT),
                        raw = "",
                    ),
                    sampleTxn(id = "raw-$idx", display = "", normalized = "", raw = "UPI/$token/PAY"),
                    sampleTxn(id = "embedded-$idx", display = "xx${token}yy", normalized = "", raw = ""),
                    sampleTxn(id = "spaced-$idx", display = "pay $token merchant", normalized = "", raw = ""),
                )
            for (txn in variants) {
                assertParity(txn, "token='$token' id='${txn.id}'")
            }
        }
    }

    @Test
    fun equivalence_wordBoundaryEdgeCasesForEmiAndSipTokens() {
        val wordTokens = LegacyReferenceCategorizer.EMI_WORD_TOKENS + LegacyReferenceCategorizer.SIP_WORD_TOKENS
        val edgeCases =
            buildList {
                for (token in wordTokens) {
                    add(token)
                    add("pre$token")
                    add("${token}post")
                    add("pre${token}post")
                    add("1$token")
                    add("${token}2")
                    add("-$token-")
                    add("/$token.")
                    add("_${token}_")
                    add("₹$token!")
                    add("é$token")
                    add("${token}é")
                    add("pre$token $token")
                    add("pre${token}post/$token")
                    add("pre$token swiggy")
                }
                add("premium")
                add("gossip")
                add("camera")
                add("unpsf")
                add("cmf")
                add("reloaned")
                add("premium emi")
                add("gossip about sip")
                add("camera cams")
                add("hdfc mf123")
                add("nach emi123")
            }

        edgeCases.forEachIndexed { idx, merchant ->
            val txn = sampleTxn(id = "wb-$idx", display = merchant, normalized = merchant, raw = merchant)
            assertParity(txn, "word-boundary merchant='$merchant'")
        }
    }

    @Test
    fun equivalence_multiCategoryCollisionsAndShortCircuitPrecedence() {
        val representativeByRank =
            listOf(
                "bajaj finance",
                "emi",
                "zerodha",
                "sip",
                "swiggy",
                "bescom",
                "amazon",
                "uber",
                "netflix",
                "neft",
            )
        var pairIdx = 0
        for (a in representativeByRank) {
            for (b in representativeByRank) {
                val forward = sampleTxn(id = "col-f-$pairIdx", display = "$a $b", normalized = "", raw = "")
                val reverse = sampleTxn(id = "col-r-$pairIdx", display = "$b $a", normalized = "", raw = "")
                assertParity(forward, "collision forward '$a $b'")
                assertParity(reverse, "collision reverse '$b $a'")
                pairIdx++
            }
        }

        // Overlapping substring tokens across categories
        val overlapMerchants =
            listOf(
                "dmart",
                "instamart",
                "lic housing",
                "sbi home loan",
                "tata power",
                "tatapower",
                "tata cliq",
                "tata mf",
                "airtel",
                "air india",
                "angel one",
                "google one",
                "netflix uber emi",
                "neft amazon swiggy zerodha bajaj finserv",
            )
        overlapMerchants.forEachIndexed { idx, merchant ->
            assertParity(
                sampleTxn(id = "overlap-$idx", display = merchant, normalized = "", raw = ""),
                "overlap '$merchant'",
            )
        }
    }

    @Test
    fun equivalence_autoPayMandateInternalTransferOverridesAndOtherFallthroughs() {
        val merchants =
            listOf(
                "",
                "Sri Lakshmi Kirana",
                "Rahul Sharma UPI",
                "राहुल किराना ₹450",
                "neft settlement",
                "cred payment",
                "netflix",
                "uber ride",
                "amazon pay",
                "bescom utility",
                "swiggy order",
                "zerodha broking",
                "bajaj finserv",
                "monthly emi",
                "premium membership",
            )
        val states =
            listOf(
                FinancialTransactionState.POSTED_EXPENSE,
                FinancialTransactionState.UPCOMING_MANDATE,
                FinancialTransactionState.MANDATE_REGISTRATION,
                FinancialTransactionState.CREDIT_CARD_UPI_SPEND,
                FinancialTransactionState.INTERNAL_TRANSFER,
            )
        val autoPayFlags = listOf(false, true)
        val overrides = listOf(null, PassbookExpenseCategory.SHOPPING, PassbookExpenseCategory.OTHER)

        var idx = 0
        for (merchant in merchants) {
            for (state in states) {
                for (autoPay in autoPayFlags) {
                    val txn =
                        sampleMerchantTxn(
                            id = "combo-${idx++}",
                            merchant = merchant,
                            state = state,
                            isAutoPayMatched = autoPay,
                        )
                    assertParityForOverrides(
                        txn = txn,
                        label = "merchant='$merchant', state=$state, autoPay=$autoPay",
                        overrides = overrides,
                    )
                }
            }
        }
    }

    private fun assertParityForOverrides(
        txn: FinancialTransaction,
        label: String,
        overrides: List<PassbookExpenseCategory?>,
    ) {
        for (override in overrides) {
            val expected = LegacyReferenceCategorizer.categorize(txn, override)
            val actual = PassbookExpenseCategorizer.categorize(txn, override)
            assertEquals("Mismatch for $label, override=$override", expected, actual)
        }
    }

    @Test
    fun categorizeKey_preservesOverrideMerchantRuleAndDeletedCustomFallbackPrecedence() {
        val rules = mapOf("sri lakshmi kirana" to PassbookCategoryKey.custom("custom-groceries"))
        val txn = sampleTxn(id = "txn-key", display = "Sri Lakshmi Kirana", normalized = "Sri Lakshmi Kirana", raw = "")

        assertEquals(
            PassbookCategoryKey.custom("custom-groceries"),
            PassbookExpenseCategorizer.categorizeKey(
                txn = txn,
                merchantRules = rules,
                validCustomCategoryIds = setOf("custom-groceries"),
            ),
        )
        assertEquals(
            PassbookCategoryKey.of(PassbookExpenseCategory.OTHER),
            PassbookExpenseCategorizer.categorizeKey(
                txn = txn,
                merchantRules = rules,
                validCustomCategoryIds = emptySet(),
            ),
        )
        assertEquals(
            PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL),
            PassbookExpenseCategorizer.categorizeKey(
                txn = txn,
                categoryOverrideKey = PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL),
                merchantRules = rules,
                validCustomCategoryIds = setOf("custom-groceries"),
            ),
        )
    }

    @Test
    fun automaton_isThreadSafeUnderConcurrentReads() {
        val dataset = buildMixedTransactions(count = 500)
        val expected = dataset.map { LegacyReferenceCategorizer.categorize(it) }
        val pool = Executors.newFixedThreadPool(4)
        try {
            val tasks =
                (0 until 8).map {
                    Callable {
                        dataset.map { PassbookExpenseCategorizer.categorize(it) }
                    }
                }
            val results = pool.invokeAll(tasks).map { it.get() }
            for (actual in results) {
                assertEquals(expected, actual)
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun benchmark_5000OtherHeavyAndMixedTransactionsShowMeasurableSpeedup() {
        val otherHeavy = buildOtherHeavyTransactions(count = 5_000)
        val mixed = buildMixedTransactions(count = 5_000)

        // Verify 100% parity on both datasets before timing
        assertEquals(
            otherHeavy.map { LegacyReferenceCategorizer.categorize(it) },
            otherHeavy.map { PassbookExpenseCategorizer.categorize(it) },
        )
        assertEquals(
            mixed.map { LegacyReferenceCategorizer.categorize(it) },
            mixed.map { PassbookExpenseCategorizer.categorize(it) },
        )

        // Warmup JVM JIT for both code paths
        repeat(3) {
            runLegacyPass(otherHeavy)
            runAutomatonPass(otherHeavy)
            runLegacyPass(mixed)
            runAutomatonPass(mixed)
        }

        val iterations = 7
        val (otherLegacyMedianNs, otherAutomatonMedianNs) = measureMedianNs(otherHeavy, iterations)
        val (mixedLegacyMedianNs, mixedAutomatonMedianNs) = measureMedianNs(mixed, iterations)

        val otherSpeedup = otherLegacyMedianNs.toDouble() / otherAutomatonMedianNs.coerceAtLeast(1L).toDouble()
        val mixedSpeedup = mixedLegacyMedianNs.toDouble() / mixedAutomatonMedianNs.coerceAtLeast(1L).toDouble()
        println(
            "BENCHMARK AhoCorasick(5000 OTHER-heavy): " +
                "legacy_median_ms=${formatMs(otherLegacyMedianNs)}, " +
                "automaton_median_ms=${formatMs(otherAutomatonMedianNs)}, " +
                "speedup=${"%.2f".format(Locale.ROOT, otherSpeedup)}x",
        )
        println(
            "BENCHMARK AhoCorasick(5000 mixed): " +
                "legacy_median_ms=${formatMs(mixedLegacyMedianNs)}, " +
                "automaton_median_ms=${formatMs(mixedAutomatonMedianNs)}, " +
                "speedup=${"%.2f".format(Locale.ROOT, mixedSpeedup)}x",
        )

        assertTrue(
            "Expected Aho-Corasick automaton (${formatMs(otherAutomatonMedianNs)}ms) to be faster than " +
                "legacy 175-scan loop (${formatMs(otherLegacyMedianNs)}ms) on 5,000 OTHER-heavy transactions",
            otherAutomatonMedianNs < otherLegacyMedianNs,
        )
        assertTrue(
            "Expected Aho-Corasick automaton (${formatMs(mixedAutomatonMedianNs)}ms) to be faster than " +
                "legacy 175-scan loop (${formatMs(mixedLegacyMedianNs)}ms) on 5,000 mixed transactions",
            mixedAutomatonMedianNs < mixedLegacyMedianNs,
        )
    }

    private fun measureMedianNs(
        dataset: List<FinancialTransaction>,
        iterations: Int,
    ): Pair<Long, Long> {
        val legacyTimes = LongArray(iterations)
        val automatonTimes = LongArray(iterations)
        for (i in 0 until iterations) {
            val legacyStart = System.nanoTime()
            val legacyChecksum = runLegacyPass(dataset)
            legacyTimes[i] = System.nanoTime() - legacyStart

            val automatonStart = System.nanoTime()
            val automatonChecksum = runAutomatonPass(dataset)
            automatonTimes[i] = System.nanoTime() - automatonStart

            assertEquals(legacyChecksum, automatonChecksum)
        }
        return legacyTimes.sorted()[iterations / 2] to automatonTimes.sorted()[iterations / 2]
    }

    private fun runLegacyPass(dataset: List<FinancialTransaction>): Int {
        var checksum = 0
        for (txn in dataset) {
            checksum = 31 * checksum + LegacyReferenceCategorizer.categorize(txn).ordinal
        }
        return checksum
    }

    private fun runAutomatonPass(dataset: List<FinancialTransaction>): Int {
        var checksum = 0
        for (txn in dataset) {
            checksum = 31 * checksum + PassbookExpenseCategorizer.categorize(txn).ordinal
        }
        return checksum
    }

    private fun buildOtherHeavyTransactions(count: Int): List<FinancialTransaction> {
        val baseMerchants =
            listOf(
                "Sri Lakshmi Kirana",
                "Ramesh Kumar Verma",
                "Ananya Traders Pune",
                "Shree Ganesh Medicals",
                "Premium Hardware Emporium",
                "Gossip Salon Studio",
                "Camera World Electronics",
                "Local Vegetable Vendor",
                "Priya Tailoring Works",
                "Suresh Stationery Depot",
            )
        return (0 until count).map { idx ->
            val name = "${baseMerchants[idx % baseMerchants.size]} ${idx % 200}"
            sampleTxn(
                id = "other-$idx",
                display = name,
                normalized = name.lowercase(Locale.ROOT),
                raw = "UPI/P2P/${name.uppercase(Locale.ROOT)}/REF$idx",
            )
        }
    }

    private fun buildMixedTransactions(count: Int): List<FinancialTransaction> {
        val merchants =
            listOf(
                "Sri Lakshmi Kirana",
                "Ramesh Kumar UPI",
                "Shree Ganesh Medicals",
                "Premium Hardware Works",
                "Swiggy Instamart",
                "BESCOM Electricity",
                "Amazon Retail",
                "Uber India Trip",
                "Netflix Subscription",
                "Bajaj Finserv Loan",
                "Zerodha Coin SIP",
                "NEFT Self Settlement",
                "Ananya Traders Pune",
                "Local Dairy Booth",
                "Monthly EMI Debit",
                "Axis MF Investment",
            )
        return (0 until count).map { idx ->
            val name = "${merchants[idx % merchants.size]} ${idx % 100}"
            val state =
                when (idx % 25) {
                    0 -> FinancialTransactionState.MANDATE_REGISTRATION
                    1 -> FinancialTransactionState.INTERNAL_TRANSFER
                    else -> FinancialTransactionState.POSTED_EXPENSE
                }
            sampleMerchantTxn(
                id = "mixed-$idx",
                merchant = name,
                state = state,
                isAutoPayMatched = idx % 19 == 0,
                rawOverride = "UPI/${name.uppercase(Locale.ROOT)}/REF$idx",
            )
        }
    }

    private fun assertParity(
        txn: FinancialTransaction,
        label: String,
    ) {
        val expected = LegacyReferenceCategorizer.categorize(txn)
        val actual = PassbookExpenseCategorizer.categorize(txn)
        assertEquals("Parity mismatch for $label", expected, actual)
    }

    private fun formatMs(ns: Long): String = "%.2f".format(Locale.ROOT, ns / 1_000_000.0)

    private fun sampleTxn(
        id: String,
        display: String,
        normalized: String,
        raw: String,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms-$id",
            accountId = "acct-hdfc-4821",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "4821",
            state = FinancialTransactionState.POSTED_EXPENSE,
            rrn = null,
            merchantRaw = raw,
            merchantNormalized = normalized,
            merchantDisplayName = display,
            amountPaise = 50_000L,
            occurredAtEpochMillis = 1_794_652_800_000L,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
        )

    private fun sampleMerchantTxn(
        id: String,
        merchant: String,
        state: FinancialTransactionState = FinancialTransactionState.POSTED_EXPENSE,
        isAutoPayMatched: Boolean = false,
        rawOverride: String? = null,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms-$id",
            accountId = "acct-hdfc-4821",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "4821",
            state = state,
            rrn = null,
            merchantRaw = rawOverride ?: merchant.uppercase(Locale.ROOT),
            merchantNormalized = merchant.lowercase(Locale.ROOT),
            merchantDisplayName = merchant,
            amountPaise = 50_000L,
            occurredAtEpochMillis = 1_794_652_800_000L,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
            matchedMandateId = if (isAutoPayMatched) "mandate-$id" else null,
        )

    /**
     * Legacy 175-token linear-scan reference implementation used exclusively to verify
     * 100% behavioral parity and measure benchmark speedup against the Aho-Corasick automaton.
     */
    private object LegacyReferenceCategorizer {
        val FOOD_TOKENS =
            listOf(
                "swiggy",
                "zomato",
                "starbucks",
                "dominos",
                "pizza",
                "cafe",
                "coffee",
                "restaurant",
                "kfc",
                "mcdonald",
                "burger",
                "blinkit",
                "zepto",
                "instamart",
                "bigbasket",
                "dmart",
                "grocery",
                "bakery",
                "biryani",
                "dining",
                "food",
            )

        val BILLS_TOKENS =
            listOf(
                "bescom",
                "electricity",
                "power",
                "water",
                "gas",
                "broadband",
                "fiber",
                "airtel",
                "jio",
                "vodafone",
                "bsnl",
                "recharge",
                "bill",
                "insurance",
                "lic",
                "fastag",
                "postpaid",
                "tatapower",
                "adani",
                "utility",
            )

        val SHOPPING_TOKENS =
            listOf(
                "amazon",
                "flipkart",
                "myntra",
                "ajio",
                "nykaa",
                "meesho",
                "croma",
                "reliance",
                "tata cliq",
                "decathlon",
                "ikea",
                "mall",
                "mart",
                "store",
                "retail",
            )

        val TRAVEL_TOKENS =
            listOf(
                "uber",
                "ola",
                "rapido",
                "indigo",
                "air india",
                "vistara",
                "spicejet",
                "akasa",
                "irctc",
                "rail",
                "metro",
                "makemytrip",
                "goibibo",
                "redbus",
                "yatra",
                "hotel",
                "oyo",
                "airbnb",
                "petrol",
                "fuel",
                "hpcl",
                "bpcl",
                "iocl",
                "shell",
                "flight",
            )

        val SUBSCRIPTION_TOKENS =
            listOf(
                "netflix",
                "spotify",
                "prime",
                "hotstar",
                "youtube",
                "apple",
                "google one",
                "icloud",
                "adobe",
                "openai",
                "chatgpt",
                "gym",
                "cult",
                "membership",
                "autopay",
                "subscription",
            )

        val EMI_WORD_TOKENS =
            listOf(
                "emi",
                "loan",
                "nbfc",
                "mortgage",
            )

        val EMI_PHRASE_TOKENS =
            listOf(
                "bajaj finserv",
                "bajaj finance",
                "hdfc ltd",
                "home loan",
                "car loan",
                "personal loan",
                "auto loan",
                "education loan",
                "tata capital",
                "l&t finance",
                "mahindra finance",
                "muthoot",
                "manappuram",
                "shriram finance",
                "cholamandalam",
                "fullerton",
                "smfg india",
                "icici home finance",
                "sbi home loan",
                "lic housing",
                "pnb housing",
                "axis finance",
                "hdb financial",
                "nach emi",
                "ecs emi",
                "loan repayment",
                "installment",
            )

        val SIP_WORD_TOKENS =
            listOf(
                "sip",
                "amc",
                "cams",
                "nps",
                "ppf",
                "iccl",
                "mf",
            )

        val SIP_PHRASE_TOKENS =
            listOf(
                "mutual fund",
                "zerodha",
                "coin by zerodha",
                "groww",
                "kuvera",
                "paytm money",
                "etmoney",
                "et money",
                "kfintech",
                "hdfc mf",
                "sbi mf",
                "icici prudential",
                "nippon india",
                "axis mf",
                "kotak mf",
                "mirae asset",
                "parag parikh",
                "ppfas",
                "quant mf",
                "uti mf",
                "tata mf",
                "aditya birla sun life",
                "bse star",
                "nse mf",
                "indian clearing corp",
                "smallcase",
                "upstox",
                "angel one",
                "angelone",
                "dhan",
                "indmoney",
                "sovereign gold",
            )

        val TRANSFER_TOKENS =
            listOf(
                "neft",
                "imps",
                "rtgs",
                "transfer",
                "card bill",
                "cred",
                "wallet load",
                "self",
            )

        fun categorize(
            txn: FinancialTransaction,
            categoryOverride: PassbookExpenseCategory? = null,
        ): PassbookExpenseCategory {
            if (categoryOverride != null) {
                return categoryOverride
            }
            if (txn.state == FinancialTransactionState.INTERNAL_TRANSFER) {
                return PassbookExpenseCategory.TRANSFERS
            }
            val haystack =
                "${txn.merchantDisplayName} ${txn.merchantNormalized} ${txn.merchantRaw}"
                    .lowercase(Locale.ROOT)
            return when {
                isEmiOrLoan(haystack) -> PassbookExpenseCategory.EMI_AND_LOANS
                isSipOrInvestment(haystack) -> PassbookExpenseCategory.SIP_AND_INVESTMENTS
                FOOD_TOKENS.any { haystack.contains(it) } -> PassbookExpenseCategory.FOOD_AND_DINING
                BILLS_TOKENS.any { haystack.contains(it) } -> PassbookExpenseCategory.BILLS_AND_UTILITIES
                SHOPPING_TOKENS.any { haystack.contains(it) } -> PassbookExpenseCategory.SHOPPING
                TRAVEL_TOKENS.any { haystack.contains(it) } -> PassbookExpenseCategory.TRAVEL
                SUBSCRIPTION_TOKENS.any { haystack.contains(it) } ||
                    txn.isAutoPayMatched ||
                    txn.state == FinancialTransactionState.MANDATE_REGISTRATION ->
                    PassbookExpenseCategory.SUBSCRIPTIONS
                TRANSFER_TOKENS.any { haystack.contains(it) } -> PassbookExpenseCategory.TRANSFERS
                else -> PassbookExpenseCategory.OTHER
            }
        }

        private fun isEmiOrLoan(haystack: String): Boolean =
            EMI_PHRASE_TOKENS.any { haystack.contains(it) } ||
                EMI_WORD_TOKENS.any { containsWordToken(haystack, it) }

        private fun isSipOrInvestment(haystack: String): Boolean =
            SIP_PHRASE_TOKENS.any { haystack.contains(it) } ||
                SIP_WORD_TOKENS.any { containsWordToken(haystack, it) }

        private fun containsWordToken(
            haystack: String,
            token: String,
        ): Boolean {
            var searchIndex = 0
            while (searchIndex <= haystack.length - token.length) {
                val matchIndex = haystack.indexOf(token, startIndex = searchIndex)
                if (matchIndex < 0) return false
                val beforeOk = matchIndex == 0 || !haystack[matchIndex - 1].isLetterOrDigit()
                val afterIndex = matchIndex + token.length
                val afterOk = afterIndex == haystack.length || !haystack[afterIndex].isLetterOrDigit()
                if (beforeOk && afterOk) return true
                searchIndex = matchIndex + 1
            }
            return false
        }
    }
}
