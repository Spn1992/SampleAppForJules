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

enum class PassbookExpenseCategory(
    val label: String,
    @StringRes val labelResId: Int,
) {
    FOOD_AND_DINING("Food & Dining", R.string.passbook_category_food_and_dining),
    BILLS_AND_UTILITIES("Bills & Utilities", R.string.passbook_category_bills_and_utilities),
    SHOPPING("Shopping", R.string.passbook_category_shopping),
    TRAVEL("Travel", R.string.passbook_category_travel),
    SUBSCRIPTIONS("Subscriptions", R.string.passbook_category_subscriptions),
    EMI_AND_LOANS("EMI & Loans", R.string.passbook_category_emi_and_loans),
    SIP_AND_INVESTMENTS("SIP & Investments", R.string.passbook_category_sip_and_investments),
    TRANSFERS("Transfers", R.string.passbook_category_transfers),
    OTHER("Other", R.string.passbook_category_other),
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

    /**
     * Resolves a transaction's category key with strict deterministic precedence:
     * 1. Per-transaction override ([categoryOverrideKey])
     * 2. Exact normalized merchant rule ([merchantRules])
     * 3. Built-in transfer / keyword matching
     * 4. [PassbookExpenseCategory.OTHER] fallback (including when a referenced custom category was deleted)
     */
    fun categorizeKey(
        txn: FinancialTransaction,
        categoryOverrideKey: PassbookCategoryKey? = null,
        merchantRules: Map<String, PassbookCategoryKey> = emptyMap(),
        validCustomCategoryIds: Set<String>? = null,
    ): PassbookCategoryKey {
        if (categoryOverrideKey != null) {
            return resolveValidOrFallbackKey(categoryOverrideKey, validCustomCategoryIds)
        }
        val merchantKey = resolveMerchantRuleLookupKey(txn)
        if (merchantKey.isNotEmpty()) {
            val matchedRule = merchantRules[merchantKey]
            if (matchedRule != null) {
                return resolveValidOrFallbackKey(matchedRule, validCustomCategoryIds)
            }
        }
        return PassbookCategoryKey.of(categorize(txn, categoryOverride = null))
    }

    internal fun resolveMerchantRuleLookupKey(txn: FinancialTransaction): String =
        normalizeMerchantRuleKey(txn.merchantNormalized)
            .ifEmpty { normalizeMerchantRuleKey(txn.merchantDisplayName) }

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
