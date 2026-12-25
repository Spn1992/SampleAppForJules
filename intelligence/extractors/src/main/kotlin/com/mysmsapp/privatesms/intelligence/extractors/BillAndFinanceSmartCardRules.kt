package com.mysmsapp.privatesms.intelligence.extractors

import java.time.LocalTime
import java.util.Locale

internal object BillAndFinanceSmartCardRules {
    private val DEFAULT_BILL_TIME: LocalTime = LocalTime.of(9, 0)

    fun extract(ctx: ExtractionContext): ExtractedSmartCard? {
        if (BILL_OR_FINANCE_CUES.none { ctx.lower.contains(it) }) return null
        if (isAlreadyPaidReceipt(ctx.lower)) return null
        return extractCreditCardBill(ctx)
            ?: extractLoanEmi(ctx)
            ?: extractInsuranceRenewal(ctx)
            ?: extractUtilityBill(ctx)
    }

    private fun isAlreadyPaidReceipt(lower: String): Boolean {
        if (ALREADY_PAID_TRIGGER_WORDS.none { lower.contains(it) }) return false
        if (FUTURE_DEBIT_PHRASES.any { lower.contains(it) }) return false
        var sanitized =
            if (lower.contains("if")) {
                CONDITIONAL_PAID_DISCLAIMER_REGEX.replace(lower, " ")
            } else {
                lower
            }
        if (SmartCardParsingSupport.DUE_DATE_CUE_REGEX.containsMatchIn(sanitized)) {
            sanitized = HISTORICAL_PAYMENT_REGEX.replace(sanitized, " ")
        }
        if (ALREADY_PAID_TRIGGER_WORDS.none { sanitized.contains(it) }) return false
        return ALREADY_PAID_PHRASES.any { sanitized.contains(it) } ||
            ALREADY_PAID_REGEXES.any { it.containsMatchIn(sanitized) }
    }

    private fun extractCreditCardBill(ctx: ExtractionContext): ExtractedSmartCard? {
        val hasCardCue = CARD_CUES.any { ctx.lower.contains(it) }
        val hasBillCue = BILL_CUES.any { ctx.lower.contains(it) }
        if (!hasCardCue || !hasBillCue) return null

        val amountPaise = SmartCardParsingSupport.extractAmountPaise(ctx.body)
        val eventMillis =
            SmartCardParsingSupport.parseEventEpochMillis(
                body = ctx.body,
                anchorMillis = ctx.anchorMillis,
                defaultTime = DEFAULT_BILL_TIME,
                zoneId = ctx.zoneId,
                preferredCueRegex = SmartCardParsingSupport.DUE_DATE_CUE_REGEX,
            ) ?: return null
        val provider =
            SmartCardParsingSupport.matchProvider(BANK_MATCHERS, ctx.lower, ctx.entityCode)
                ?: ctx.entityCode.ifBlank { "Bank" }
        val last4 = LAST4_REGEX.find(ctx.body)?.groupValues?.get(1)
        val hasDueDate = SmartCardParsingSupport.DUE_DATE_CUE_REGEX.containsMatchIn(ctx.lower)
        val confidence = if (amountPaise != null && hasDueDate) ExtractionConfidence.HIGH else ExtractionConfidence.MEDIUM
        return SmartCardParsingSupport.buildCard(
            ctx,
            SmartCardSpec(
                ruleId = "in_credit_card_bill_v1",
                category = SmartCardCategory.CREDIT_CARD_BILL,
                confidence = confidence,
                title = "$provider Credit Card Bill",
                providerName = provider,
                eventEpochMillis = eventMillis,
                amountPaise = amountPaise,
                referenceCode = last4?.let { "Card XX$it" },
            ),
        )
    }

    private fun extractLoanEmi(ctx: ExtractionContext): ExtractedSmartCard? {
        if (!EMI_WORD_REGEX.containsMatchIn(ctx.lower) || EMI_CUES.none { ctx.lower.contains(it) }) return null

        val amountPaise = SmartCardParsingSupport.extractAmountPaise(ctx.body)
        val eventMillis =
            SmartCardParsingSupport.parseEventEpochMillis(
                body = ctx.body,
                anchorMillis = ctx.anchorMillis,
                defaultTime = DEFAULT_BILL_TIME,
                zoneId = ctx.zoneId,
                preferredCueRegex = SmartCardParsingSupport.DUE_DATE_CUE_REGEX,
            ) ?: return null
        val provider =
            SmartCardParsingSupport.matchProvider(BANK_MATCHERS, ctx.lower, ctx.entityCode)
                ?: ctx.entityCode.ifBlank { "Bank" }
        val loanRef =
            SmartCardParsingSupport.ACCOUNT_OR_POLICY_REF_REGEX
                .find(ctx.body)
                ?.groupValues
                ?.get(1)
                ?.uppercase(Locale.ROOT)
        val hasDueDate = SmartCardParsingSupport.DUE_DATE_CUE_REGEX.containsMatchIn(ctx.lower)
        val confidence = if (amountPaise != null && hasDueDate) ExtractionConfidence.HIGH else ExtractionConfidence.MEDIUM
        return SmartCardParsingSupport.buildCard(
            ctx,
            SmartCardSpec(
                ruleId = "in_loan_emi_v1",
                category = SmartCardCategory.LOAN_EMI,
                confidence = confidence,
                title = "$provider Loan EMI",
                providerName = provider,
                eventEpochMillis = eventMillis,
                amountPaise = amountPaise,
                referenceCode = loanRef?.let { "Loan $it" },
            ),
        )
    }

    private fun extractInsuranceRenewal(ctx: ExtractionContext): ExtractedSmartCard? {
        val hasPolicyWord = ctx.lower.contains("insurance") || ctx.lower.contains("policy")
        if (!hasPolicyWord || INSURANCE_CUES.none { ctx.lower.contains(it) }) return null

        val amountPaise = SmartCardParsingSupport.extractAmountPaise(ctx.body)
        val eventMillis =
            SmartCardParsingSupport.parseEventEpochMillis(
                body = ctx.body,
                anchorMillis = ctx.anchorMillis,
                defaultTime = DEFAULT_BILL_TIME,
                zoneId = ctx.zoneId,
                preferredCueRegex = SmartCardParsingSupport.DUE_DATE_CUE_REGEX,
            ) ?: return null
        val provider =
            SmartCardParsingSupport.matchProvider(INSURANCE_MATCHERS, ctx.lower, ctx.entityCode)
                ?: ctx.entityCode.ifBlank { "Insurance" }
        val policyRef =
            SmartCardParsingSupport.ACCOUNT_OR_POLICY_REF_REGEX
                .find(ctx.body)
                ?.groupValues
                ?.get(1)
                ?.uppercase(Locale.ROOT)
        val hasCueOrRef = SmartCardParsingSupport.DUE_DATE_CUE_REGEX.containsMatchIn(ctx.lower) || policyRef != null
        val confidence = if (amountPaise != null && hasCueOrRef) ExtractionConfidence.HIGH else ExtractionConfidence.MEDIUM
        return SmartCardParsingSupport.buildCard(
            ctx,
            SmartCardSpec(
                ruleId = "in_insurance_renewal_v1",
                category = SmartCardCategory.INSURANCE_RENEWAL,
                confidence = confidence,
                title = "$provider Policy Renewal",
                providerName = provider,
                eventEpochMillis = eventMillis,
                amountPaise = amountPaise,
                referenceCode = policyRef?.let { "Policy $it" },
            ),
        )
    }

    private fun extractUtilityBill(ctx: ExtractionContext): ExtractedSmartCard? {
        if (UTILITY_DUE_WORDS.none { ctx.lower.contains(it) }) return null
        val detected = SmartCardParsingSupport.matchProvider(UTILITY_BILLER_MATCHERS, ctx.lower, ctx.entityCode)
        if (detected == null && UTILITY_KEYWORDS.none { ctx.lower.contains(it) }) return null

        val amountPaise = SmartCardParsingSupport.extractAmountPaise(ctx.body)
        val eventMillis =
            SmartCardParsingSupport.parseEventEpochMillis(
                body = ctx.body,
                anchorMillis = ctx.anchorMillis,
                defaultTime = DEFAULT_BILL_TIME,
                zoneId = ctx.zoneId,
                preferredCueRegex = SmartCardParsingSupport.DUE_DATE_CUE_REGEX,
            ) ?: return null
        val (provider, billLabel) = detected ?: (ctx.entityCode.ifBlank { "Utility" } to "Utility Bill")
        val consumerRef =
            SmartCardParsingSupport.ACCOUNT_OR_POLICY_REF_REGEX
                .find(ctx.body)
                ?.groupValues
                ?.get(1)
                ?.uppercase(Locale.ROOT)
        val hasDueDate = SmartCardParsingSupport.DUE_DATE_CUE_REGEX.containsMatchIn(ctx.lower)
        val confidence =
            if (amountPaise != null && hasDueDate && detected != null) {
                ExtractionConfidence.HIGH
            } else {
                ExtractionConfidence.MEDIUM
            }
        return SmartCardParsingSupport.buildCard(
            ctx,
            SmartCardSpec(
                ruleId = "in_utility_bill_v1",
                category = SmartCardCategory.UTILITY_BILL,
                confidence = confidence,
                title = "$provider $billLabel",
                providerName = provider,
                eventEpochMillis = eventMillis,
                amountPaise = amountPaise,
                referenceCode = consumerRef?.let { "CA $it" },
            ),
        )
    }

    private val EMI_WORD_REGEX = Regex("\\bemi\\b")
    private val LAST4_REGEX = Regex("(?i)\\b(?:xx|x{2,4}|ending(?:\\s+in)?)\\s*(\\d{4})\\b")

    private val BILL_OR_FINANCE_CUES = listOf("due", "bill", "statement", "recharge", "emi", "premium", "renewal")
    private val ALREADY_PAID_TRIGGER_WORDS = listOf("paid", "payment", "paying", "credited", "renewed")
    private val CARD_CUES = listOf("credit card", "card xx", "card ending")
    private val BILL_CUES = listOf("due", "statement", "bill")
    private val EMI_CUES = listOf("due", "payable", "loan")
    private val INSURANCE_CUES = listOf("premium", "renewal", "due")
    private val UTILITY_KEYWORDS = listOf("electricity", "broadband", "postpaid", "water bill", "gas bill", "dth", "bill")
    private val UTILITY_DUE_WORDS = listOf("bill", "due", "recharge")
    private val ALREADY_PAID_PHRASES =
        listOf(
            "bill paid",
            "payment received",
            "thank you for paying",
            "thank you for your payment",
            "credited to your credit card",
            "payment successful",
            "paid successfully",
            "successfully paid",
            "has been paid",
            "emi paid",
            "premium paid",
            "policy renewed",
        )
    private val FUTURE_DEBIT_PHRASES =
        listOf(
            "will be debited",
            "scheduled for debit",
            "to be debited",
        )
    private val CONDITIONAL_PAID_DISCLAIMER_REGEX =
        Regex(
            "\\b(?:(?:please|kindly)\\s+)?(?:ignore|disregard)\\s+(?:this\\s+(?:sms|message|reminder|alert)\\s+)?if\\b[^.!?;\\n]*|" +
                "\\bif\\s+(?:you\\s+have\\s+)?(?:already\\s+)?(?:paid|bill\\s+paid|emi\\s+paid|premium\\s+paid|" +
                "payment\\s+(?:is\\s+(?:not\\s+)?|has\\s+(?:not\\s+)?been\\s+|not\\s+)?(?:made|done|received))\\b[^.!?;\\n]*",
        )
    private val HISTORICAL_PAYMENT_REGEX =
        Regex(
            "\\b(?:last|previous|prev\\.?|prior)\\s+(?:bill\\s+|emi\\s+|premium\\s+)?(?:payment|bill\\s+paid)\\b[^.!?;\\n]*",
        )
    private val ALREADY_PAID_REGEXES =
        listOf(
            Regex("\\bpayment\\b[^.!?;\\n]{0,80}(?<!\\bnot\\s)(?<!\\bbe\\s)(?<!\\bnot\\sbeen\\s)\\breceived\\b"),
            Regex("(?<!\\bnot\\s)\\breceived\\b[^.!?;\\n]{0,40}\\bpayment\\b"),
            Regex("\\bcredited\\s+to\\s+(?:your\\s+)?(?:[a-z]+\\s+){0,3}credit\\s+card\\b"),
            Regex(
                "\\b(?:emi|premium|bill)\\b[^.!?;\\n]{0,48}(?:\\b(?:is|has\\s+been)\\s+)?" +
                    "(?<!\\bbe\\s)(?<!\\bnot\\s)(?<!\\bnot\\sbeen\\s)\\bpaid\\b",
            ),
            Regex(
                "\\bpolicy\\b[^.!?;\\n]{0,48}(?:\\b(?:is|has\\s+been)\\s+)?" +
                    "(?<!\\bbe\\s)(?<!\\bnot\\s)(?<!\\bnot\\sbeen\\s)\\brenewed\\b",
            ),
        )

    private val UTILITY_BILLER_MATCHERS =
        listOf(
            ProviderMatcher(listOf("bescom"), listOf("BESCOM"), value = "BESCOM" to "Electricity Bill"),
            ProviderMatcher(listOf("msedcl", "mahavitaran"), listOf("MSEDCL"), value = "MSEDCL" to "Electricity Bill"),
            ProviderMatcher(listOf("tata power"), listOf("TATAPW"), value = "Tata Power" to "Electricity Bill"),
            ProviderMatcher(listOf("adani electricity"), value = "Adani Electricity" to "Electricity Bill"),
            ProviderMatcher(listOf("bses"), listOf("BSES"), value = "BSES" to "Electricity Bill"),
            ProviderMatcher(listOf("act fibernet", "act broadband"), value = "ACT Fibernet" to "Broadband Bill"),
            ProviderMatcher(listOf("jiofiber"), value = "JioFiber" to "Broadband Bill"),
            ProviderMatcher(listOf("airtel"), requiredBodyToken = "broadband", value = "Airtel" to "Broadband Bill"),
            ProviderMatcher(listOf("airtel"), requiredBodyToken = "postpaid", value = "Airtel" to "Postpaid Bill"),
            ProviderMatcher(listOf("jio"), requiredBodyToken = "postpaid", value = "Jio" to "Postpaid Bill"),
            ProviderMatcher(listOf("vi "), requiredBodyToken = "postpaid", value = "Vi" to "Postpaid Bill"),
            ProviderMatcher(listOf("tata play", "tatasky"), value = "Tata Play" to "DTH Recharge"),
            ProviderMatcher(listOf("igl", "mgl"), value = "Gas Utility" to "Gas Bill"),
            ProviderMatcher(listOf("bwssb"), value = "BWSSB" to "Water Bill"),
        )

    private val BANK_MATCHERS =
        listOf(
            ProviderMatcher(listOf("hdfc"), listOf("HDFC"), value = "HDFC Bank"),
            ProviderMatcher(listOf("icici"), listOf("ICICI"), value = "ICICI Bank"),
            ProviderMatcher(listOf("sbi"), listOf("SBI"), value = "SBI"),
            ProviderMatcher(listOf("axis"), listOf("AXIS"), value = "Axis Bank"),
            ProviderMatcher(listOf("kotak"), listOf("KOTAK"), value = "Kotak Bank"),
            ProviderMatcher(listOf("bajaj"), listOf("BAJAJ"), value = "Bajaj Finserv"),
            ProviderMatcher(listOf("amex", "american express"), value = "Amex"),
            ProviderMatcher(listOf("idfc"), value = "IDFC FIRST"),
        )

    private val INSURANCE_MATCHERS =
        listOf(
            ProviderMatcher(listOf("lic"), listOf("LIC"), value = "LIC"),
            ProviderMatcher(listOf("hdfc life"), value = "HDFC Life"),
            ProviderMatcher(listOf("icici prudential"), value = "ICICI Prudential"),
            ProviderMatcher(listOf("star health"), value = "Star Health"),
            ProviderMatcher(listOf("acko"), value = "Acko"),
            ProviderMatcher(listOf("digit"), value = "Digit Insurance"),
        )
}
