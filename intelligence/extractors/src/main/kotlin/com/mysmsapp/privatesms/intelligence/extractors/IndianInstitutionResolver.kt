package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.AccountKind

/**
 * Deterministic Indian bank, credit-card issuer, and digital wallet resolver backed by TRAI DLT
 * principal codes and SMS body signals.
 */
internal object IndianInstitutionResolver {
    const val UNKNOWN_BANK_LABEL: String = "Unknown Bank"
    const val UNKNOWN_WALLET_LABEL: String = "Digital Wallet"

    fun resolveInstitution(
        header: TraiSenderHeader,
        lower: String,
        kind: AccountKind,
        isRuPay: Boolean,
    ): String =
        when (kind) {
            AccountKind.CREDIT_CARD,
            AccountKind.RUPAY_CREDIT_CARD,
            -> {
                val issuer = resolveCardReceiptIssuer(header, lower)
                formatCardInstitutionName(issuer = issuer, isRuPay = isRuPay, header = header)
            }
            AccountKind.WALLET ->
                resolveWalletInstitution(header = header, lower = lower)
                    ?: formatSenderFallback(header, suffix = "Wallet", neutralFallback = UNKNOWN_WALLET_LABEL)
            AccountKind.BANK_ACCOUNT -> {
                val code = header.principalCode
                val resolvedBank =
                    if (code.isNotBlank()) {
                        EXACT_BANK_PRINCIPAL_CODES[code] ?: matchFirstToken(code, BANK_PRINCIPAL_PREFIXES)
                    } else {
                        null
                    } ?: resolveBankByText(lower)
                resolvedBank ?: formatSenderFallback(header, suffix = null, neutralFallback = UNKNOWN_BANK_LABEL)
            }
        }

    fun resolveCardReceiptIssuer(
        header: TraiSenderHeader,
        lower: String,
    ): String? {
        val code = header.principalCode
        if (code.isNotBlank()) {
            EXACT_CARD_ISSUER_CODES[code]?.let { return it }
            matchFirstToken(code, CARD_ISSUER_PRINCIPAL_PREFIXES)?.let { return it }
        }
        return resolveCardIssuerByText(lower)
    }

    fun resolveCounterpartyCardIssuer(lower: String): String? {
        matchFirstToken(lower, CARD_ISSUER_VPA_TOKENS)?.let { return it }
        if (lower.contains("card")) {
            CARD_TARGET_ISSUER_REGEX.find(lower)?.groupValues?.getOrNull(1)?.let { phrase ->
                resolveCardIssuerByText(phrase)?.let { return it }
            }
        }
        return null
    }

    fun formatCardInstitutionName(
        issuer: String?,
        isRuPay: Boolean,
        header: TraiSenderHeader? = null,
    ): String {
        val suffix = if (isRuPay) "RuPay Card" else "Credit Card"
        if (issuer != null) return "$issuer $suffix"
        val senderLabel = header?.takeIf { it.dltPrefix != null && it.principalCode.isNotBlank() }?.principalCode
        return if (senderLabel != null) {
            "$senderLabel $suffix"
        } else if (isRuPay) {
            "RuPay Credit Card"
        } else {
            "Credit Card"
        }
    }

    fun formatCardBillSettlementTitle(issuer: String?): String =
        if (issuer != null) "$issuer Card Bill Settlement" else "Credit Card Bill Settlement"

    fun resolveWalletInstitution(
        header: TraiSenderHeader?,
        lower: String,
    ): String? {
        matchFirstToken(lower, WALLET_TEXT_TOKENS)?.let { return it }
        val principalCode = header?.principalCode.orEmpty()
        return if (principalCode.isNotBlank()) matchFirstToken(principalCode, WALLET_PRINCIPAL_TOKENS) else null
    }

    private fun matchFirstToken(
        haystack: String,
        tokens: List<Pair<String, String>>,
    ): String? {
        for ((token, value) in tokens) {
            if (haystack.contains(token)) return value
        }
        return null
    }

    @Suppress("CyclomaticComplexMethod")
    private fun resolveBankByText(lower: String): String? =
        when {
            lower.contains("hdfc") -> "HDFC Bank"
            lower.contains("icici") -> "ICICI Bank"
            lower.contains("kotak") -> "Kotak Bank"
            lower.contains("axis") && !lower.contains("cred.club@axis") -> "Axis Bank"
            lower.contains("state bank") ||
                (lower.contains("sbi") && !lower.contains("sbicard@") && !lower.contains("sbi card")) -> "SBI Bank"
            lower.contains("punjab national") || (lower.contains("pnb") && PNB_WORD_REGEX.containsMatchIn(lower)) -> "PNB Bank"
            lower.contains("bank of baroda") || (lower.contains("bob") && BOB_WORD_REGEX.containsMatchIn(lower)) -> "Bank of Baroda"
            lower.contains("canara") -> "Canara Bank"
            lower.contains("union bank") -> "Union Bank of India"
            lower.contains("bank of india") -> "Bank of India"
            lower.contains("indian bank") -> "Indian Bank"
            lower.contains("central bank") -> "Central Bank of India"
            lower.contains("indian overseas") || (lower.contains("iob") && IOB_WORD_REGEX.containsMatchIn(lower)) -> "Indian Overseas Bank"
            lower.contains("uco bank") -> "UCO Bank"
            lower.contains("bank of maharashtra") -> "Bank of Maharashtra"
            lower.contains("indusind") -> "IndusInd Bank"
            lower.contains("yes bank") -> "Yes Bank"
            lower.contains("idfc") -> "IDFC First Bank"
            lower.contains("federal bank") -> "Federal Bank"
            lower.contains("rbl bank") -> "RBL Bank"
            lower.contains("bandhan") -> "Bandhan Bank"
            lower.contains("south indian bank") -> "South Indian Bank"
            lower.contains("karnataka bank") -> "Karnataka Bank"
            lower.contains("karur vysya") || (lower.contains("kvb") && KVB_WORD_REGEX.containsMatchIn(lower)) -> "Karur Vysya Bank"
            lower.contains("city union bank") -> "City Union Bank"
            lower.contains("idbi") -> "IDBI Bank"
            lower.contains("au small finance") || lower.contains("au bank") -> "AU Small Finance Bank"
            lower.contains("equitas") -> "Equitas Small Finance Bank"
            lower.contains("ujjivan") -> "Ujjivan Small Finance Bank"
            lower.contains("standard chartered") || lower.contains("stanchart") -> "Standard Chartered"
            lower.contains("hsbc") -> "HSBC"
            lower.contains("citibank") || lower.contains("citi bank") -> "Citibank"
            lower.contains("dbs bank") || lower.contains("digibank") -> "DBS Bank"
            lower.contains("airtel payments bank") -> "Airtel Payments Bank"
            lower.contains("jio payments bank") -> "Jio Payments Bank"
            lower.contains("paytm payments bank") -> "Paytm Payments Bank"
            lower.contains("india post payments") || lower.contains("ippb") -> "India Post Payments Bank"
            else -> null
        }

    @Suppress("CyclomaticComplexMethod")
    private fun resolveCardIssuerByText(lower: String): String? =
        when {
            lower.contains("sbi") || lower.contains("state bank") -> "SBI"
            lower.contains("hdfc") -> "HDFC"
            lower.contains("icici") -> "ICICI"
            lower.contains("axis") && !lower.contains("cred.club@axis") -> "Axis"
            lower.contains("kotak") -> "Kotak"
            lower.contains("amex") || lower.contains("american express") -> "Amex"
            lower.contains("idfc") -> "IDFC First"
            lower.contains("indusind") -> "IndusInd"
            lower.contains("yes bank") -> "Yes Bank"
            lower.contains("rbl") -> "RBL"
            lower.contains("federal") -> "Federal Bank"
            lower.contains("pnb") || lower.contains("punjab national") -> "PNB"
            lower.contains("bank of baroda") || (lower.contains("bob") && BOB_WORD_REGEX.containsMatchIn(lower)) -> "Bank of Baroda"
            lower.contains("canara") -> "Canara Bank"
            lower.contains("union bank") -> "Union Bank"
            lower.contains("au bank") || lower.contains("au small finance") -> "AU Bank"
            lower.contains("standard chartered") || lower.contains("stanchart") -> "Standard Chartered"
            lower.contains("hsbc") -> "HSBC"
            lower.contains("citibank") || lower.contains("citi ") -> "Citibank"
            lower.contains("onecard") || lower.contains("one card") -> "OneCard"
            lower.contains("bajaj finserv") -> "Bajaj Finserv"
            else -> null
        }

    private fun formatSenderFallback(
        header: TraiSenderHeader,
        suffix: String?,
        neutralFallback: String,
    ): String {
        if (header.dltPrefix == null || header.principalCode.isBlank()) {
            return neutralFallback
        }
        return if (suffix != null) "${header.principalCode} $suffix" else header.principalCode
    }

    private val WALLET_TEXT_TOKENS =
        listOf(
            "amazon" to "Amazon Pay Wallet",
            "phonepe" to "PhonePe Wallet",
            "paytm" to "Paytm Wallet",
            "mobikwik" to "MobiKwik Wallet",
            "freecharge" to "Freecharge Wallet",
            "airtel money" to "Airtel Money Wallet",
            "jiomoney" to "JioMoney Wallet",
            "jio money" to "JioMoney Wallet",
            "ola money" to "Ola Money Wallet",
            "olamoney" to "Ola Money Wallet",
        )

    private val WALLET_PRINCIPAL_TOKENS =
        listOf(
            "AMZPAY" to "Amazon Pay Wallet",
            "AMAZON" to "Amazon Pay Wallet",
            "PHONPE" to "PhonePe Wallet",
            "PHONEPE" to "PhonePe Wallet",
            "PAYTM" to "Paytm Wallet",
            "MOBIKW" to "MobiKwik Wallet",
            "MBKWIK" to "MobiKwik Wallet",
            "FREECH" to "Freecharge Wallet",
            "FRCHRG" to "Freecharge Wallet",
            "AIRMNY" to "Airtel Money Wallet",
            "JIOMNY" to "JioMoney Wallet",
            "OLAMNY" to "Ola Money Wallet",
        )

    private val EXACT_BANK_PRINCIPAL_CODES =
        mapOf(
            "HDFCBK" to "HDFC Bank",
            "ICICIB" to "ICICI Bank",
            "KOTAKB" to "Kotak Bank",
            "AXISBK" to "Axis Bank",
            "SBIBNK" to "SBI Bank",
            "SBIINB" to "SBI Bank",
            "SBINB" to "SBI Bank",
            "CBSSBI" to "SBI Bank",
            "SBIUPI" to "SBI Bank",
            "ATMSBI" to "SBI Bank",
            "SBIPSG" to "SBI Bank",
            "PNBSMS" to "PNB Bank",
            "PNBBNK" to "PNB Bank",
            "BOBSMS" to "Bank of Baroda",
            "BOBTXN" to "Bank of Baroda",
            "BOBBNK" to "Bank of Baroda",
            "CANBNK" to "Canara Bank",
            "UNIONB" to "Union Bank of India",
            "UBOI" to "Union Bank of India",
            "BOIIND" to "Bank of India",
            "BOIBNK" to "Bank of India",
            "INDBNK" to "Indian Bank",
            "INDIBK" to "Indian Bank",
            "CBIBNK" to "Central Bank of India",
            "CENTBK" to "Central Bank of India",
            "IOBCHN" to "Indian Overseas Bank",
            "IOBBNK" to "Indian Overseas Bank",
            "UCOBNK" to "UCO Bank",
            "MAHABK" to "Bank of Maharashtra",
            "BOMBNK" to "Bank of Maharashtra",
            "INDUSB" to "IndusInd Bank",
            "YESBNK" to "Yes Bank",
            "IDFCFB" to "IDFC First Bank",
            "IDFCBK" to "IDFC First Bank",
            "FEDBNK" to "Federal Bank",
            "RBLBNK" to "RBL Bank",
            "BANDHN" to "Bandhan Bank",
            "SIBSMS" to "South Indian Bank",
            "SIBBNK" to "South Indian Bank",
            "KBLBNK" to "Karnataka Bank",
            "KTKBNK" to "Karnataka Bank",
            "KVBBNK" to "Karur Vysya Bank",
            "KVBSMS" to "Karur Vysya Bank",
            "CUBANK" to "City Union Bank",
            "CUBSMS" to "City Union Bank",
            "IDBIBK" to "IDBI Bank",
            "AUBANK" to "AU Small Finance Bank",
            "AUSFB" to "AU Small Finance Bank",
            "EQUTAS" to "Equitas Small Finance Bank",
            "EQUITB" to "Equitas Small Finance Bank",
            "UJJIVN" to "Ujjivan Small Finance Bank",
            "SCBANK" to "Standard Chartered",
            "HSBCIN" to "HSBC",
            "CITIBK" to "Citibank",
            "DBSBK" to "DBS Bank",
            "DBSIND" to "DBS Bank",
            "AIRBNK" to "Airtel Payments Bank",
            "JIOBNK" to "Jio Payments Bank",
            "PPBL" to "Paytm Payments Bank",
            "IPPB" to "India Post Payments Bank",
        )

    private val BANK_PRINCIPAL_PREFIXES =
        listOf(
            "HDFC" to "HDFC Bank",
            "ICICI" to "ICICI Bank",
            "KOTAK" to "Kotak Bank",
            "AXIS" to "Axis Bank",
            "PNB" to "PNB Bank",
            "CANARA" to "Canara Bank",
            "IDFC" to "IDFC First Bank",
            "INDUS" to "IndusInd Bank",
            "YESB" to "Yes Bank",
            "FEDB" to "Federal Bank",
            "RBL" to "RBL Bank",
            "IDBI" to "IDBI Bank",
            "HSBC" to "HSBC",
            "CITI" to "Citibank",
        )

    private val EXACT_CARD_ISSUER_CODES =
        mapOf(
            "SBICRD" to "SBI",
            "SBIBNK" to "SBI",
            "HDFCBK" to "HDFC",
            "HDFCCC" to "HDFC",
            "ICICIB" to "ICICI",
            "AXISBK" to "Axis",
            "KOTAKB" to "Kotak",
            "AMEXIN" to "Amex",
            "IDFCFB" to "IDFC First",
            "IDFCBK" to "IDFC First",
            "INDUSB" to "IndusInd",
            "YESBNK" to "Yes Bank",
            "RBLCRD" to "RBL",
            "RBLBNK" to "RBL",
            "FEDBNK" to "Federal Bank",
            "PNBSMS" to "PNB",
            "BOBCRD" to "Bank of Baroda",
            "BOBSMS" to "Bank of Baroda",
            "CANBNK" to "Canara Bank",
            "UNIONB" to "Union Bank",
            "AUBANK" to "AU Bank",
            "SCBANK" to "Standard Chartered",
            "HSBCIN" to "HSBC",
            "CITIBK" to "Citibank",
            "ONECRD" to "OneCard",
            "FPLONE" to "OneCard",
            "BAJAJF" to "Bajaj Finserv",
        )

    private val CARD_ISSUER_PRINCIPAL_PREFIXES =
        listOf(
            "SBI" to "SBI",
            "HDFC" to "HDFC",
            "ICICI" to "ICICI",
            "AXIS" to "Axis",
            "KOTAK" to "Kotak",
            "AMEX" to "Amex",
            "IDFC" to "IDFC First",
            "INDUS" to "IndusInd",
            "YESB" to "Yes Bank",
            "RBL" to "RBL",
            "PNB" to "PNB",
            "BOB" to "Bank of Baroda",
            "CANARA" to "Canara Bank",
            "HSBC" to "HSBC",
            "CITI" to "Citibank",
        )

    private val CARD_ISSUER_VPA_TOKENS =
        listOf(
            "sbicard@" to "SBI",
            "hdfccard@" to "HDFC",
            "icicicard@" to "ICICI",
            "axiscard@" to "Axis",
            "kotakcard@" to "Kotak",
            "amex@" to "Amex",
            "amexcard@" to "Amex",
            "idfccard@" to "IDFC First",
            "rblcard@" to "RBL",
            "induscard@" to "IndusInd",
            "yescard@" to "Yes Bank",
            "bobcard@" to "Bank of Baroda",
            "pnbcard@" to "PNB",
        )

    private val PNB_WORD_REGEX = Regex("\\bpnb\\b")
    private val BOB_WORD_REGEX = Regex("\\bbob\\b")
    private val IOB_WORD_REGEX = Regex("\\biob\\b")
    private val KVB_WORD_REGEX = Regex("\\bkvb\\b")

    private val CARD_TARGET_ISSUER_REGEX =
        Regex("(?:towards|for|to)\\s+(?:your\\s+)?([a-z0-9 ]{2,30}?)\\s*(?:rupay\\s+)?(?:credit\\s+)?card\\b")
}
