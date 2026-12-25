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
                        EXACT_BANK_PRINCIPAL_CODES[code] ?: BANK_PRINCIPAL_PREFIX_AUTOMATON.findFirstMatch(code)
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
            CARD_ISSUER_PRINCIPAL_PREFIX_AUTOMATON.findFirstMatch(code)?.let { return it }
        }
        return resolveCardIssuerByText(lower)
    }

    fun resolveCounterpartyCardIssuer(lower: String): String? {
        CARD_ISSUER_VPA_AUTOMATON.findFirstMatch(lower)?.let { return it }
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
        WALLET_TEXT_AUTOMATON.findFirstMatch(lower)?.let { return it }
        val principalCode = header?.principalCode.orEmpty()
        return if (principalCode.isNotBlank()) WALLET_PRINCIPAL_AUTOMATON.findFirstMatch(principalCode) else null
    }

    private fun resolveBankByText(lower: String): String? = BANK_TEXT_AUTOMATON.findFirstMatch(lower)

    private fun resolveCardIssuerByText(lower: String): String? = CARD_ISSUER_TEXT_AUTOMATON.findFirstMatch(lower)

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

    private val BANK_TEXT_AUTOMATON: AsciiAhoCorasickMatcher =
        AsciiAhoCorasickMatcher
            .Builder()
            .apply {
                addPatterns("HDFC Bank", "hdfc")
                addPatterns("ICICI Bank", "icici")
                addPatterns("Kotak Bank", "kotak")
                addGuardedPattern("Axis Bank", "axis", "cred.club@axis")
                val sbi = addValue("SBI Bank")
                addPattern(sbi, "state bank")
                addGuardedPattern(sbi, "sbi", "sbicard@", "sbi card")
                val pnb = addValue("PNB Bank")
                addPattern(pnb, "punjab national")
                addPattern(pnb, "pnb", requireWordBoundary = true)
                val bob = addValue("Bank of Baroda")
                addPattern(bob, "bank of baroda")
                addPattern(bob, "bob", requireWordBoundary = true)
                addPatterns("Canara Bank", "canara")
                addPatterns("Union Bank of India", "union bank")
                addPatterns("Bank of India", "bank of india")
                addPatterns("Indian Bank", "indian bank")
                addPatterns("Central Bank of India", "central bank")
                val iob = addValue("Indian Overseas Bank")
                addPattern(iob, "indian overseas")
                addPattern(iob, "iob", requireWordBoundary = true)
                addPatterns("UCO Bank", "uco bank")
                addPatterns("Bank of Maharashtra", "bank of maharashtra")
                addPatterns("IndusInd Bank", "indusind")
                addPatterns("Yes Bank", "yes bank")
                addPatterns("IDFC First Bank", "idfc")
                addPatterns("Federal Bank", "federal bank")
                addPatterns("RBL Bank", "rbl bank")
                addPatterns("Bandhan Bank", "bandhan")
                addPatterns("South Indian Bank", "south indian bank")
                addPatterns("Karnataka Bank", "karnataka bank")
                val kvb = addValue("Karur Vysya Bank")
                addPattern(kvb, "karur vysya")
                addPattern(kvb, "kvb", requireWordBoundary = true)
                addPatterns("City Union Bank", "city union bank")
                addPatterns("IDBI Bank", "idbi")
                addPatterns("AU Small Finance Bank", "au small finance", "au bank")
                addPatterns("Equitas Small Finance Bank", "equitas")
                addPatterns("Ujjivan Small Finance Bank", "ujjivan")
                addPatterns("Standard Chartered", "standard chartered", "stanchart")
                addPatterns("HSBC", "hsbc")
                addPatterns("Citibank", "citibank", "citi bank")
                addPatterns("DBS Bank", "dbs bank", "digibank")
                addPatterns("Airtel Payments Bank", "airtel payments bank")
                addPatterns("Jio Payments Bank", "jio payments bank")
                addPatterns("Paytm Payments Bank", "paytm payments bank")
                addPatterns("India Post Payments Bank", "india post payments", "ippb")
            }.build()

    private val CARD_ISSUER_TEXT_AUTOMATON: AsciiAhoCorasickMatcher =
        AsciiAhoCorasickMatcher
            .Builder()
            .apply {
                addPatterns("SBI", "sbi", "state bank")
                addPatterns("HDFC", "hdfc")
                addPatterns("ICICI", "icici")
                addGuardedPattern("Axis", "axis", "cred.club@axis")
                addPatterns("Kotak", "kotak")
                addPatterns("Amex", "amex", "american express")
                addPatterns("IDFC First", "idfc")
                addPatterns("IndusInd", "indusind")
                addPatterns("Yes Bank", "yes bank")
                addPatterns("RBL", "rbl")
                addPatterns("Federal Bank", "federal")
                addPatterns("PNB", "pnb", "punjab national")
                val bob = addValue("Bank of Baroda")
                addPattern(bob, "bank of baroda")
                addPattern(bob, "bob", requireWordBoundary = true)
                addPatterns("Canara Bank", "canara")
                addPatterns("Union Bank", "union bank")
                addPatterns("AU Bank", "au bank", "au small finance")
                addPatterns("Standard Chartered", "standard chartered", "stanchart")
                addPatterns("HSBC", "hsbc")
                addPatterns("Citibank", "citibank", "citi ")
                addPatterns("OneCard", "onecard", "one card")
                addPatterns("Bajaj Finserv", "bajaj finserv")
            }.build()

    private val WALLET_TEXT_AUTOMATON: AsciiAhoCorasickMatcher =
        AsciiAhoCorasickMatcher.fromTokenPairs(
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

    private val WALLET_PRINCIPAL_AUTOMATON: AsciiAhoCorasickMatcher =
        AsciiAhoCorasickMatcher.fromTokenPairs(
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

    private val BANK_PRINCIPAL_PREFIX_AUTOMATON: AsciiAhoCorasickMatcher =
        AsciiAhoCorasickMatcher.fromTokenPairs(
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

    private val CARD_ISSUER_PRINCIPAL_PREFIX_AUTOMATON: AsciiAhoCorasickMatcher =
        AsciiAhoCorasickMatcher.fromTokenPairs(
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

    private val CARD_ISSUER_VPA_AUTOMATON: AsciiAhoCorasickMatcher =
        AsciiAhoCorasickMatcher.fromTokenPairs(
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

    private val CARD_TARGET_ISSUER_REGEX =
        Regex("(?:towards|for|to)\\s+(?:your\\s+)?([a-z0-9 ]{2,30}?)\\s*(?:rupay\\s+)?(?:credit\\s+)?card\\b")
}
