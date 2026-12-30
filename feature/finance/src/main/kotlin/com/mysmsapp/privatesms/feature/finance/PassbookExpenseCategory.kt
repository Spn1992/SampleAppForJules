package com.mysmsapp.privatesms.feature.finance

import androidx.annotation.StringRes
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import java.util.Locale

enum class PassbookDirectionFilter(
    val label: String,
    @StringRes val labelResId: Int,
) {
    ALL("All", R.string.passbook_direction_all),
    DEBIT("Debits", R.string.passbook_direction_debit),
    CREDIT("Credits", R.string.passbook_direction_credit),
}

enum class PassbookActivitySortOrder(
    val label: String,
    @StringRes val labelResId: Int,
) {
    NEWEST_FIRST("Newest first", R.string.passbook_sort_newest_first),
    OLDEST_FIRST("Oldest first", R.string.passbook_sort_oldest_first),
    AMOUNT_HIGH_TO_LOW("Amount: high to low", R.string.passbook_sort_amount_high_to_low),
    AMOUNT_LOW_TO_HIGH("Amount: low to high", R.string.passbook_sort_amount_low_to_high),
    MERCHANT_A_TO_Z("Merchant: A to Z", R.string.passbook_sort_merchant_a_to_z),
    ;

    val isAmountSort: Boolean
        get() = this == AMOUNT_HIGH_TO_LOW || this == AMOUNT_LOW_TO_HIGH
}

private val PASSBOOK_NEWEST_FIRST_COMPARATOR: Comparator<FinancialTransaction> =
    compareByDescending<FinancialTransaction> { it.occurredAtEpochMillis }
        .thenBy { it.id }

private val PASSBOOK_OLDEST_FIRST_COMPARATOR: Comparator<FinancialTransaction> =
    compareBy<FinancialTransaction> { it.occurredAtEpochMillis }
        .thenBy { it.id }

internal fun effectivePassbookTransactionAmountPaise(txn: FinancialTransaction): Long =
    if (txn.state == FinancialTransactionState.MANDATE_REGISTRATION) {
        txn.maxMandateCapPaise ?: txn.amountPaise
    } else {
        txn.amountPaise
    }

internal fun resolveEffectivePassbookInrPaise(
    txn: FinancialTransaction,
    annotation: TransactionAnnotation? = null,
    offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
): Long? {
    val effectiveAmountPaise = effectivePassbookTransactionAmountPaise(txn)
    val effectiveTxn =
        if (effectiveAmountPaise == txn.amountPaise) {
            txn
        } else {
            txn.copy(amountPaise = effectiveAmountPaise)
        }
    return PassbookOfflineFxResolver.resolveInrPaise(
        transaction = effectiveTxn,
        annotation = annotation,
        offlineFxRates = offlineFxRates,
    )
}

internal fun shouldShowPassbookMultiCurrencySortNote(
    activitySortOrder: PassbookActivitySortOrder,
    selectedCurrencyCode: String?,
    visibleTransactions: List<FinancialTransaction>,
    transactionAnnotations: Map<String, TransactionAnnotation> = emptyMap(),
    offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
): Boolean {
    if (!activitySortOrder.isAmountSort || selectedCurrencyCode != null || visibleTransactions.isEmpty()) {
        return false
    }
    return visibleTransactions.any { txn ->
        resolveEffectivePassbookInrPaise(
            txn = txn,
            annotation = transactionAnnotations[txn.id],
            offlineFxRates = offlineFxRates,
        ) == null
    }
}

private class AmountSortEntry(
    val txn: FinancialTransaction,
    val hasResolvedInr: Boolean,
    val normalizedCurrencyCode: String,
    val sortAmountPaise: Long,
)

private class MerchantSortEntry(
    val txn: FinancialTransaction,
    val isBlankMerchant: Boolean,
    val normalizedMerchant: String,
)

private val PASSBOOK_AMOUNT_HIGH_TO_LOW_ENTRY_COMPARATOR: Comparator<AmountSortEntry> =
    Comparator { a, b ->
        val inrCmp = b.hasResolvedInr.compareTo(a.hasResolvedInr)
        if (inrCmp != 0) return@Comparator inrCmp
        val currencyCmp = a.normalizedCurrencyCode.compareTo(b.normalizedCurrencyCode)
        if (currencyCmp != 0) return@Comparator currencyCmp
        val amountCmp = b.sortAmountPaise.compareTo(a.sortAmountPaise)
        if (amountCmp != 0) return@Comparator amountCmp
        val timeCmp = b.txn.occurredAtEpochMillis.compareTo(a.txn.occurredAtEpochMillis)
        if (timeCmp != 0) return@Comparator timeCmp
        a.txn.id.compareTo(b.txn.id)
    }

private val PASSBOOK_AMOUNT_LOW_TO_HIGH_ENTRY_COMPARATOR: Comparator<AmountSortEntry> =
    Comparator { a, b ->
        val inrCmp = b.hasResolvedInr.compareTo(a.hasResolvedInr)
        if (inrCmp != 0) return@Comparator inrCmp
        val currencyCmp = a.normalizedCurrencyCode.compareTo(b.normalizedCurrencyCode)
        if (currencyCmp != 0) return@Comparator currencyCmp
        val amountCmp = a.sortAmountPaise.compareTo(b.sortAmountPaise)
        if (amountCmp != 0) return@Comparator amountCmp
        val timeCmp = b.txn.occurredAtEpochMillis.compareTo(a.txn.occurredAtEpochMillis)
        if (timeCmp != 0) return@Comparator timeCmp
        a.txn.id.compareTo(b.txn.id)
    }

private val PASSBOOK_MERCHANT_A_TO_Z_ENTRY_COMPARATOR: Comparator<MerchantSortEntry> =
    Comparator { a, b ->
        val blankCmp = a.isBlankMerchant.compareTo(b.isBlankMerchant)
        if (blankCmp != 0) return@Comparator blankCmp
        val merchantCmp = a.normalizedMerchant.compareTo(b.normalizedMerchant)
        if (merchantCmp != 0) return@Comparator merchantCmp
        val timeCmp = b.txn.occurredAtEpochMillis.compareTo(a.txn.occurredAtEpochMillis)
        if (timeCmp != 0) return@Comparator timeCmp
        a.txn.id.compareTo(b.txn.id)
    }

private fun sortByPrecomputedAmount(
    transactions: List<FinancialTransaction>,
    comparator: Comparator<AmountSortEntry>,
    transactionAnnotations: Map<String, TransactionAnnotation>,
    offlineFxRates: Map<String, OfflineFxRate>,
): List<FinancialTransaction> {
    val entries =
        Array(transactions.size) { index ->
            val txn = transactions[index]
            val effectiveRawAmountPaise = effectivePassbookTransactionAmountPaise(txn)
            val resolvedInrPaise =
                resolveEffectivePassbookInrPaise(
                    txn = txn,
                    annotation = transactionAnnotations[txn.id],
                    offlineFxRates = offlineFxRates,
                )
            val hasResolvedInr = resolvedInrPaise != null
            val normalizedCurrencyCode =
                if (hasResolvedInr) {
                    FinancialTransaction.DEFAULT_CURRENCY_CODE
                } else {
                    txn.currencyCode.trim().uppercase(Locale.ROOT)
                }
            AmountSortEntry(
                txn = txn,
                hasResolvedInr = hasResolvedInr,
                normalizedCurrencyCode = normalizedCurrencyCode,
                sortAmountPaise = resolvedInrPaise ?: effectiveRawAmountPaise,
            )
        }
    entries.sortWith(comparator)
    return List(entries.size) { entries[it].txn }
}

private fun sortByPrecomputedMerchant(transactions: List<FinancialTransaction>): List<FinancialTransaction> {
    val entries =
        Array(transactions.size) { index ->
            val txn = transactions[index]
            val trimmed = txn.merchantDisplayName.trim()
            val isBlankMerchant = trimmed.isEmpty()
            val normalizedMerchant = if (isBlankMerchant) "" else trimmed.lowercase(Locale.ROOT)
            MerchantSortEntry(
                txn = txn,
                isBlankMerchant = isBlankMerchant,
                normalizedMerchant = normalizedMerchant,
            )
        }
    entries.sortWith(PASSBOOK_MERCHANT_A_TO_Z_ENTRY_COMPARATOR)
    return List(entries.size) { entries[it].txn }
}

fun sortPassbookTransactions(
    transactions: List<FinancialTransaction>,
    sortOrder: PassbookActivitySortOrder,
    transactionAnnotations: Map<String, TransactionAnnotation> = emptyMap(),
    offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
): List<FinancialTransaction> {
    if (transactions.size <= 1) return transactions
    return when (sortOrder) {
        PassbookActivitySortOrder.NEWEST_FIRST -> transactions.sortedWith(PASSBOOK_NEWEST_FIRST_COMPARATOR)
        PassbookActivitySortOrder.OLDEST_FIRST -> transactions.sortedWith(PASSBOOK_OLDEST_FIRST_COMPARATOR)
        PassbookActivitySortOrder.AMOUNT_HIGH_TO_LOW ->
            sortByPrecomputedAmount(
                transactions = transactions,
                comparator = PASSBOOK_AMOUNT_HIGH_TO_LOW_ENTRY_COMPARATOR,
                transactionAnnotations = transactionAnnotations,
                offlineFxRates = offlineFxRates,
            )
        PassbookActivitySortOrder.AMOUNT_LOW_TO_HIGH ->
            sortByPrecomputedAmount(
                transactions = transactions,
                comparator = PASSBOOK_AMOUNT_LOW_TO_HIGH_ENTRY_COMPARATOR,
                transactionAnnotations = transactionAnnotations,
                offlineFxRates = offlineFxRates,
            )
        PassbookActivitySortOrder.MERCHANT_A_TO_Z -> sortByPrecomputedMerchant(transactions)
    }
}

enum class PassbookExpenseCategory(
    val label: String,
    @StringRes val labelResId: Int,
    val defaultGroupId: String,
    val defaultIconKey: String,
    val defaultColorToken: String,
) {
    FOOD_AND_DINING(
        label = "Food & Dining",
        labelResId = R.string.passbook_category_food_and_dining,
        defaultGroupId = PassbookDefaultCategoryGroups.ESSENTIALS_ID,
        defaultIconKey = "restaurant",
        defaultColorToken = "amber",
    ),
    BILLS_AND_UTILITIES(
        label = "Bills & Utilities",
        labelResId = R.string.passbook_category_bills_and_utilities,
        defaultGroupId = PassbookDefaultCategoryGroups.ESSENTIALS_ID,
        defaultIconKey = "receipt_long",
        defaultColorToken = "teal",
    ),
    SHOPPING(
        label = "Shopping",
        labelResId = R.string.passbook_category_shopping,
        defaultGroupId = PassbookDefaultCategoryGroups.LIFESTYLE_ID,
        defaultIconKey = "shopping_bag",
        defaultColorToken = "purple",
    ),
    TRAVEL(
        label = "Travel",
        labelResId = R.string.passbook_category_travel,
        defaultGroupId = PassbookDefaultCategoryGroups.LIFESTYLE_ID,
        defaultIconKey = "flight",
        defaultColorToken = "blue",
    ),
    SUBSCRIPTIONS(
        label = "Subscriptions",
        labelResId = R.string.passbook_category_subscriptions,
        defaultGroupId = PassbookDefaultCategoryGroups.LIFESTYLE_ID,
        defaultIconKey = "autorenew",
        defaultColorToken = "rose",
    ),
    EMI_AND_LOANS(
        label = "EMI & Loans",
        labelResId = R.string.passbook_category_emi_and_loans,
        defaultGroupId = PassbookDefaultCategoryGroups.FINANCIAL_ID,
        defaultIconKey = "account_balance",
        defaultColorToken = "indigo",
    ),
    SIP_AND_INVESTMENTS(
        label = "SIP & Investments",
        labelResId = R.string.passbook_category_sip_and_investments,
        defaultGroupId = PassbookDefaultCategoryGroups.FINANCIAL_ID,
        defaultIconKey = "trending_up",
        defaultColorToken = "green",
    ),
    TRANSFERS(
        label = "Transfers",
        labelResId = R.string.passbook_category_transfers,
        defaultGroupId = PassbookDefaultCategoryGroups.FINANCIAL_ID,
        defaultIconKey = "swap_horiz",
        defaultColorToken = "blue",
    ),
    OTHER(
        label = "Other",
        labelResId = R.string.passbook_category_other,
        defaultGroupId = PassbookDefaultCategoryGroups.OTHER_ID,
        defaultIconKey = "category",
        defaultColorToken = "slate",
    ),
    ;

    companion object {
        fun fromPersistedNameOrNull(raw: String?): PassbookExpenseCategory? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }
        }
    }
}

/**
 * Deterministic local-only expense categorizer for Finance Passbook transactions.
 * Derives a category strictly from local [FinancialTransaction] metadata with zero network calls.
 */
object PassbookExpenseCategorizer {
    private val FOOD_TOKENS =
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

    private val BILLS_TOKENS =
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

    private val SHOPPING_TOKENS =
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

    private val TRAVEL_TOKENS =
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

    private val SUBSCRIPTION_TOKENS =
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

    private val EMI_WORD_TOKENS =
        listOf(
            "emi",
            "loan",
            "nbfc",
            "mortgage",
        )

    private val EMI_PHRASE_TOKENS =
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

    private val SIP_WORD_TOKENS =
        listOf(
            "sip",
            "amc",
            "cams",
            "nps",
            "ppf",
            "iccl",
            "mf",
        )

    private val SIP_PHRASE_TOKENS =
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

    private val TRANSFER_TOKENS =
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

    private const val RANK_EMI_AND_LOANS = 0
    private const val RANK_SIP_AND_INVESTMENTS = 1
    private const val RANK_FOOD_AND_DINING = 2
    private const val RANK_BILLS_AND_UTILITIES = 3
    private const val RANK_SHOPPING = 4
    private const val RANK_TRAVEL = 5
    private const val RANK_SUBSCRIPTIONS = 6
    private const val RANK_TRANSFERS = 7
    private const val NO_MATCH_RANK = Int.MAX_VALUE
    private const val ASCII_TABLE_SIZE = 128

    private val RANK_CATEGORIES =
        arrayOf(
            PassbookExpenseCategory.EMI_AND_LOANS,
            PassbookExpenseCategory.SIP_AND_INVESTMENTS,
            PassbookExpenseCategory.FOOD_AND_DINING,
            PassbookExpenseCategory.BILLS_AND_UTILITIES,
            PassbookExpenseCategory.SHOPPING,
            PassbookExpenseCategory.TRAVEL,
            PassbookExpenseCategory.SUBSCRIPTIONS,
            PassbookExpenseCategory.TRANSFERS,
        )

    private val keywordAutomaton: KeywordAutomaton =
        KeywordAutomaton.compile(
            buildList {
                KeywordAutomaton.addTokenRules(this, EMI_PHRASE_TOKENS, RANK_EMI_AND_LOANS, requireWordBoundary = false)
                KeywordAutomaton.addTokenRules(this, EMI_WORD_TOKENS, RANK_EMI_AND_LOANS, requireWordBoundary = true)
                KeywordAutomaton.addTokenRules(
                    this,
                    SIP_PHRASE_TOKENS,
                    RANK_SIP_AND_INVESTMENTS,
                    requireWordBoundary = false,
                )
                KeywordAutomaton.addTokenRules(
                    this,
                    SIP_WORD_TOKENS,
                    RANK_SIP_AND_INVESTMENTS,
                    requireWordBoundary = true,
                )
                KeywordAutomaton.addTokenRules(this, FOOD_TOKENS, RANK_FOOD_AND_DINING, requireWordBoundary = false)
                KeywordAutomaton.addTokenRules(
                    this,
                    BILLS_TOKENS,
                    RANK_BILLS_AND_UTILITIES,
                    requireWordBoundary = false,
                )
                KeywordAutomaton.addTokenRules(this, SHOPPING_TOKENS, RANK_SHOPPING, requireWordBoundary = false)
                KeywordAutomaton.addTokenRules(this, TRAVEL_TOKENS, RANK_TRAVEL, requireWordBoundary = false)
                KeywordAutomaton.addTokenRules(
                    this,
                    SUBSCRIPTION_TOKENS,
                    RANK_SUBSCRIPTIONS,
                    requireWordBoundary = false,
                )
                KeywordAutomaton.addTokenRules(this, TRANSFER_TOKENS, RANK_TRANSFERS, requireWordBoundary = false)
            },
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
        val initialBestRank =
            if (txn.isAutoPayMatched || txn.state == FinancialTransactionState.MANDATE_REGISTRATION) {
                RANK_SUBSCRIPTIONS
            } else {
                NO_MATCH_RANK
            }
        val matchedRank = keywordAutomaton.matchBestRank(haystack, initialBestRank)
        return if (matchedRank == NO_MATCH_RANK) {
            PassbookExpenseCategory.OTHER
        } else {
            RANK_CATEGORIES[matchedRank]
        }
    }

    private class TokenRule(
        val token: String,
        val rank: Int,
        val requireWordBoundary: Boolean,
    )

    private class MatchOutput(
        val rank: Int,
        val tokenLength: Int,
        val requireWordBoundary: Boolean,
    )

    /**
     * Immutable, thread-safe Aho-Corasick DFA compiled once at initialization for O(L) scanning.
     */
    private class KeywordAutomaton private constructor(
        private val charToSymbol: IntArray,
        private val alphabetSize: Int,
        private val transitions: IntArray,
        private val outputsByState: Array<Array<MatchOutput>?>,
    ) {
        fun matchBestRank(
            haystack: String,
            initialBestRank: Int,
        ): Int {
            var state = 0
            var bestRank = initialBestRank
            val charTable = charToSymbol
            val transitionTable = transitions
            val outputsTable = outputsByState
            val width = alphabetSize
            for (i in 0 until haystack.length) {
                val code = haystack[i].code
                val symbol = if (code < ASCII_TABLE_SIZE) charTable[code] else -1
                state = if (symbol < 0) 0 else transitionTable[state * width + symbol]
                val matches = outputsTable[state] ?: continue
                bestRank = evaluateMatches(haystack, i, matches, bestRank)
                if (bestRank == RANK_EMI_AND_LOANS) {
                    return RANK_EMI_AND_LOANS
                }
            }
            return bestRank
        }

        private fun evaluateMatches(
            haystack: String,
            endIndex: Int,
            matches: Array<MatchOutput>,
            currentBestRank: Int,
        ): Int {
            var bestRank = currentBestRank
            for (match in matches) {
                if (match.rank >= bestRank) {
                    break
                }
                if (!match.requireWordBoundary || matchesWordBoundary(haystack, endIndex, match.tokenLength)) {
                    bestRank = match.rank
                    break
                }
            }
            return bestRank
        }

        private fun matchesWordBoundary(
            haystack: String,
            endIndex: Int,
            tokenLength: Int,
        ): Boolean {
            val startIndex = endIndex - tokenLength + 1
            val beforeOk = startIndex == 0 || !haystack[startIndex - 1].isLetterOrDigit()
            val afterIndex = endIndex + 1
            val afterOk = afterIndex == haystack.length || !haystack[afterIndex].isLetterOrDigit()
            return beforeOk && afterOk
        }

        private class TrieNode(
            alphabetSize: Int,
        ) {
            val next = IntArray(alphabetSize) { -1 }
            var fail = 0
            val outputs = ArrayList<MatchOutput>()
        }

        companion object {
            fun addTokenRules(
                target: MutableList<TokenRule>,
                tokens: List<String>,
                rank: Int,
                requireWordBoundary: Boolean,
            ) {
                for (token in tokens) {
                    target.add(TokenRule(token = token, rank = rank, requireWordBoundary = requireWordBoundary))
                }
            }

            fun compile(rules: List<TokenRule>): KeywordAutomaton {
                val (charToSymbol, alphabetSize) = buildAlphabet(rules)
                val nodes = buildTrie(rules, charToSymbol, alphabetSize)
                buildFailureLinksAndGotoTable(nodes, alphabetSize)
                val flatTransitions = IntArray(nodes.size * alphabetSize)
                val outputsByState = arrayOfNulls<Array<MatchOutput>>(nodes.size)
                for (state in nodes.indices) {
                    nodes[state].next.copyInto(flatTransitions, destinationOffset = state * alphabetSize)
                    outputsByState[state] = pruneAndSortOutputs(nodes[state].outputs)
                }
                return KeywordAutomaton(
                    charToSymbol = charToSymbol,
                    alphabetSize = alphabetSize,
                    transitions = flatTransitions,
                    outputsByState = outputsByState,
                )
            }

            private fun buildAlphabet(rules: List<TokenRule>): Pair<IntArray, Int> {
                val charToSymbol = IntArray(ASCII_TABLE_SIZE) { -1 }
                var nextSymbol = 0
                for (rule in rules) {
                    for (ch in rule.token) {
                        val code = ch.code
                        require(code < ASCII_TABLE_SIZE) { "Non-ASCII token character: $ch" }
                        if (charToSymbol[code] < 0) {
                            charToSymbol[code] = nextSymbol++
                        }
                    }
                }
                return charToSymbol to nextSymbol
            }

            private fun buildTrie(
                rules: List<TokenRule>,
                charToSymbol: IntArray,
                alphabetSize: Int,
            ): MutableList<TrieNode> {
                val nodes = mutableListOf(TrieNode(alphabetSize))
                for (rule in rules) {
                    var state = 0
                    for (ch in rule.token) {
                        val symbol = charToSymbol[ch.code]
                        var nextState = nodes[state].next[symbol]
                        if (nextState < 0) {
                            nextState = nodes.size
                            nodes.add(TrieNode(alphabetSize))
                            nodes[state].next[symbol] = nextState
                        }
                        state = nextState
                    }
                    nodes[state].outputs.add(
                        MatchOutput(
                            rank = rule.rank,
                            tokenLength = rule.token.length,
                            requireWordBoundary = rule.requireWordBoundary,
                        ),
                    )
                }
                return nodes
            }

            private fun buildFailureLinksAndGotoTable(
                nodes: MutableList<TrieNode>,
                alphabetSize: Int,
            ) {
                val queue = ArrayDeque<Int>()
                val root = nodes[0]
                for (symbol in 0 until alphabetSize) {
                    val child = root.next[symbol]
                    if (child >= 0) {
                        nodes[child].fail = 0
                        queue.addLast(child)
                    } else {
                        root.next[symbol] = 0
                    }
                }
                while (queue.isNotEmpty()) {
                    val current = queue.removeFirst()
                    val currentNode = nodes[current]
                    val failNode = nodes[currentNode.fail]
                    for (symbol in 0 until alphabetSize) {
                        val child = currentNode.next[symbol]
                        if (child >= 0) {
                            val childFail = failNode.next[symbol]
                            nodes[child].fail = childFail
                            nodes[child].outputs.addAll(nodes[childFail].outputs)
                            queue.addLast(child)
                        } else {
                            currentNode.next[symbol] = failNode.next[symbol]
                        }
                    }
                }
            }

            private fun pruneAndSortOutputs(rawOutputs: List<MatchOutput>): Array<MatchOutput>? {
                if (rawOutputs.isEmpty()) {
                    return null
                }
                val sorted =
                    rawOutputs.sortedWith(
                        compareBy<MatchOutput>({ it.rank }, { it.requireWordBoundary }),
                    )
                val pruned = ArrayList<MatchOutput>(sorted.size)
                for (output in sorted) {
                    pruned.add(output)
                    if (!output.requireWordBoundary) {
                        break
                    }
                }
                return pruned.toTypedArray()
            }
        }
    }

    /**
     * Resolves a transaction's category key with strict deterministic precedence:
     * 1. Per-transaction override ([categoryOverrideKey])
     * 2. Exact normalized merchant rule ([merchantRules])
     * 3. Longest matching contains rule ([merchantPatternRules]) with lexicographical tie-breaking
     * 4. Built-in transfer / keyword matching
     * 5. [PassbookExpenseCategory.OTHER] fallback (including when a referenced custom category was deleted)
     */
    fun categorizeKey(
        txn: FinancialTransaction,
        categoryOverrideKey: PassbookCategoryKey? = null,
        merchantRules: Map<String, PassbookCategoryKey> = emptyMap(),
        validCustomCategoryIds: Set<String>? = null,
        merchantPatternRules: List<PassbookMerchantPatternRule> = emptyList(),
    ): PassbookCategoryKey {
        if (categoryOverrideKey != null) {
            return resolveValidOrFallbackKey(categoryOverrideKey, validCustomCategoryIds)
        }
        val merchantKey = resolveMerchantRuleLookupKey(txn)
        if (merchantKey.isNotEmpty()) {
            val matchedRule = lookupExactMerchantRule(txn, merchantKey, merchantRules)
            if (matchedRule != null) {
                return resolveValidOrFallbackKey(matchedRule, validCustomCategoryIds)
            }
        }
        val matchedPatternRule = findMatchingPatternRule(txn, merchantPatternRules)
        if (matchedPatternRule != null) {
            return resolveValidOrFallbackKey(matchedPatternRule.categoryKey, validCustomCategoryIds)
        }
        return PassbookCategoryKey.of(categorize(txn, categoryOverride = null))
    }

    internal fun categorizeKey(
        txn: FinancialTransaction,
        categoryOverrideKey: PassbookCategoryKey? = null,
        compiledRuleIndex: CompiledMerchantRuleIndex,
        validCustomCategoryIds: Set<String>? = null,
    ): PassbookCategoryKey {
        if (categoryOverrideKey != null) {
            return resolveValidOrFallbackKey(categoryOverrideKey, validCustomCategoryIds)
        }
        val matchedRuleKey = compiledRuleIndex.resolveCategoryKey(txn)
        if (matchedRuleKey != null) {
            return resolveValidOrFallbackKey(matchedRuleKey, validCustomCategoryIds)
        }
        return PassbookCategoryKey.of(categorize(txn, categoryOverride = null))
    }

    internal fun findMatchingPatternRule(
        txn: FinancialTransaction,
        merchantPatternRules: List<PassbookMerchantPatternRule>,
    ): PassbookMerchantPatternRule? {
        if (merchantPatternRules.isEmpty()) return null
        return CompiledMerchantRuleIndex
            .compile(patternRules = merchantPatternRules)
            .findMatchingPatternRule(txn)
    }

    internal fun findMatchingPatternRule(
        txn: FinancialTransaction,
        compiledRuleIndex: CompiledMerchantRuleIndex,
    ): PassbookMerchantPatternRule? = compiledRuleIndex.findMatchingPatternRule(txn)

    internal fun computeMerchantRuleMatchPreview(
        transactions: List<FinancialTransaction>,
        categoryKeyOverrides: Map<String, PassbookCategoryKey>,
        pattern: String,
        matchMode: PassbookMerchantRuleMatchMode,
        targetCategoryKey: PassbookCategoryKey,
    ): PassbookMerchantRuleMatchPreview =
        computeMerchantRuleMatchPreview(
            transactions = transactions,
            categoryKeyOverrides = categoryKeyOverrides,
            request =
                PassbookMerchantRulePreviewRequest(
                    pattern = pattern,
                    matchMode = matchMode,
                    targetCategoryKey = targetCategoryKey,
                ),
        )

    internal fun computeMerchantRuleMatchPreview(
        transactions: List<FinancialTransaction>,
        categoryKeyOverrides: Map<String, PassbookCategoryKey>,
        request: PassbookMerchantRulePreviewRequest,
    ): PassbookMerchantRuleMatchPreview {
        val candidatePattern = normalizePreviewCandidatePattern(request.pattern, request.matchMode)
        if (candidatePattern.isEmpty() || transactions.isEmpty()) {
            return PassbookMerchantRuleMatchPreview()
        }
        val compiledIndex =
            CompiledMerchantRuleIndex.compile(
                exactRules = request.existingExactRules,
                patternRules = request.existingPatternRules,
            )
        val preparedTransactions = PreparedMerchantRuleTransactions.from(transactions)
        return PassbookMerchantRuleEngine.computeMatchPreview(
            preparedTransactions = preparedTransactions,
            categoryKeyOverrides = categoryKeyOverrides,
            compiledRuleIndex = compiledIndex,
            pattern = request.pattern,
            matchMode = request.matchMode,
            targetCategoryKey = request.targetCategoryKey,
            replacingPattern = request.replacingPattern,
            replacingMatchMode = request.replacingMatchMode,
        )
    }

    internal fun resolveMerchantRuleLookupKey(txn: FinancialTransaction): String =
        normalizeExactMerchantRuleKey(txn.merchantNormalized)
            .ifEmpty { normalizeExactMerchantRuleKey(txn.merchantDisplayName) }

    private fun resolveValidOrFallbackKey(
        key: PassbookCategoryKey,
        validCustomCategoryIds: Set<String>?,
    ): PassbookCategoryKey {
        if (key.builtInOrNull != null) return key
        val customId = key.customIdOrNull
        if (customId != null && (validCustomCategoryIds == null || customId in validCustomCategoryIds)) {
            return key
        }
        return PassbookCategoryKey.of(PassbookExpenseCategory.OTHER)
    }
}

internal data class PassbookMerchantRulePreviewRequest(
    val pattern: String,
    val matchMode: PassbookMerchantRuleMatchMode,
    val targetCategoryKey: PassbookCategoryKey,
    val existingExactRules: Map<String, PassbookCategoryKey> = emptyMap(),
    val existingPatternRules: List<PassbookMerchantPatternRule> = emptyList(),
    val replacingPattern: String? = null,
    val replacingMatchMode: PassbookMerchantRuleMatchMode? = null,
)

private fun lookupExactMerchantRule(
    txn: FinancialTransaction,
    canonicalKey: String,
    merchantRules: Map<String, PassbookCategoryKey>,
): PassbookCategoryKey? {
    merchantRules[canonicalKey]?.let { return it }
    val legacyKey = normalizeMerchantRuleKey(txn.merchantNormalized)
    return if (legacyKey.isNotEmpty() && legacyKey != canonicalKey) {
        merchantRules[legacyKey]
    } else {
        null
    }
}

internal fun normalizePreviewCandidatePattern(
    rawPattern: String,
    matchMode: PassbookMerchantRuleMatchMode,
): String =
    when (matchMode) {
        PassbookMerchantRuleMatchMode.EXACT -> normalizeExactMerchantRuleKey(rawPattern)
        PassbookMerchantRuleMatchMode.CONTAINS -> {
            val normalized = normalizeMerchantRuleKey(rawPattern)
            if (countMerchantRuleAlphanumericChars(normalized) < MIN_CONTAINS_RULE_ALPHANUMERIC_LENGTH) {
                ""
            } else {
                normalized
            }
        }
    }

internal fun isHigherPriorityContainsPattern(
    candidate: String,
    currentBest: String,
    hasBest: Boolean,
): Boolean {
    if (!hasBest) return true
    if (candidate.length != currentBest.length) {
        return candidate.length > currentBest.length
    }
    return candidate < currentBest
}

internal fun matchesContainsPattern(
    normalizedMerchant: String,
    normalizedDisplay: String,
    canonicalKey: String,
    normalizedPattern: String,
    alnumPattern: String,
): Boolean {
    if (alnumPattern.isEmpty()) return false
    return (normalizedDisplay.isNotEmpty() && normalizedDisplay.contains(normalizedPattern)) ||
        (normalizedMerchant.isNotEmpty() && normalizedMerchant.contains(normalizedPattern)) ||
        (canonicalKey.isNotEmpty() && canonicalKey.contains(alnumPattern))
}
