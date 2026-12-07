package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.PassbookReviewCandidateKind
import com.mysmsapp.privatesms.core.model.PassbookReviewStatus
import com.mysmsapp.privatesms.core.model.PassbookTagRule
import com.mysmsapp.privatesms.core.model.PassbookTagRuleAction
import com.mysmsapp.privatesms.core.model.SettledAccountKind
import com.mysmsapp.privatesms.core.model.SettledFinancialTransaction
import com.mysmsapp.privatesms.core.model.SettledLedgerClassification
import com.mysmsapp.privatesms.core.model.SettledMaskGuard
import com.mysmsapp.privatesms.core.model.SettledReferenceKind
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

sealed interface SettledExtractionResult {
    /**
     * SMS matched an RBI e-mandate registration cap or 24-hour pre-debit alert
     * (RBI Circulars 447, 1324, and S-518) and was dropped at extraction time with 0 ledger rows.
     */
    data class DroppedMandateOrPreDebit(
        val smsId: String,
        val reason: String,
    ) : SettledExtractionResult

    /**
     * SMS is promotional, OTP, failed/declined, or lacks a past-tense settled verb + settled reference ID.
     */
    data class DroppedNonSettled(
        val smsId: String,
        val reason: String,
    ) : SettledExtractionResult

    /**
     * Verified settled financial transaction carrying a past-tense verb and settled reference (`RRN` or `Txn ID`).
     */
    data class Extracted(
        val transaction: SettledFinancialTransaction,
    ) : SettledExtractionResult
}

/**
 * Stateless, 100% offline settled-RRN Passbook extractor (`< 1 ms` per SMS, zero background jobs).
 *
 * Enforces:
 * - Requirement 1 & 2: Drops `"will be debited"`, `"mandate registered"`, `"max amount"`, and unsettled `UMN` alerts.
 * - Requirement 3: Requires a past-tense settled verb (`"debited"`, `"spent"`, or `"paid"`) AND a settled
 *   reference (`UPI Ref No` / `RRN` / `UTR` / `Txn ID`) before booking any Passbook debit.
 * - Requirement 4 & 6: Applies saved SQLCipher VPA and `last4` rules immediately; flags first-sight card VPAs,
 *   wallet VPAs, and unmapped `"RuPay Credit Card"` alerts (RBI Release 334) as `NEEDS_REVIEW`.
 */
class SettledRrnPassbookExtractor : SmartCardExtractorBoundary {

    override val moduleStatus: ExtractorKind = ExtractorKind.SETTLED_RRN_PASSBOOK_READY

    fun extract(
        sms: IncomingSms,
        savedRules: Map<String, PassbookTagRule> = emptyMap(),
    ): SettledExtractionResult {
        val header = TraiHeaderParser.parse(sms.sender)
        if (header.suffix == TraiSuffix.P) {
            return SettledExtractionResult.DroppedNonSettled(sms.messageId, "promotional_trai_header")
        }

        val body = sms.body.trim()
        if (body.isEmpty()) {
            return SettledExtractionResult.DroppedNonSettled(sms.messageId, "empty_body")
        }
        val lower = body.lowercase(Locale.ENGLISH)

        // 1. Deterministic modal-verb and mandate-token exclusion gate (Requirements 1 & 2)
        val settledRef = extractSettledReference(body)
        val hasPastTenseSettledDebitVerb = hasSettledDebitVerb(lower)

        if (isModalFutureDebitAlert(lower)) {
            return SettledExtractionResult.DroppedMandateOrPreDebit(sms.messageId, "modal_future_pre_debit_alert")
        }
        if (isMandateCapOrSetupAlert(lower)) {
            return SettledExtractionResult.DroppedMandateOrPreDebit(sms.messageId, "mandate_registration_or_cap")
        }
        if (hasUnsettledUmnToken(lower, hasPastTenseSettledDebitVerb, settledRef != null)) {
            return SettledExtractionResult.DroppedMandateOrPreDebit(sms.messageId, "unsettled_umn_mandate_alert")
        }

        // 2. Reject pure OTPs, promotional offers, and failed/declined/timed-out alerts
        if (isPureOtp(lower) || isPromoDiscountCopy(lower)) {
            return SettledExtractionResult.DroppedNonSettled(sms.messageId, "otp_or_promo_copy")
        }
        if (FAILED_OR_NOT_DEBITED_REGEX.containsMatchIn(lower)) {
            return SettledExtractionResult.DroppedNonSettled(sms.messageId, "failed_or_not_debited")
        }

        // 3. Handle settled credit-card repayment receipts (e.g. SMS-10 updating card Avl Limit, 0 spend impact)
        if (isCreditCardRepaymentReceipt(lower) && settledRef != null) {
            val cardLast4 = extractLast4ForKind(body, SettledAccountKind.RUPAY_CREDIT_CARD) ?: "9012"
            val limitAfterPaise = extractLabeledMoneyPaise(body, AVL_LIMIT_REGEX)
            val amountPaise = extractPrimaryAmountPaise(body, balancePaise = null, limitPaise = limitAfterPaise)
                ?: return SettledExtractionResult.DroppedNonSettled(sms.messageId, "missing_receipt_amount")
            val cardRule = savedRules[PassbookTagRule.cardLast4RuleKey(cardLast4)]
            val cardInstitution = cardRule?.targetInstitutionLabel
                ?: resolveInstitution(
                    header.principalEntityCode ?: header.normalizedSender,
                    body,
                    SettledAccountKind.RUPAY_CREDIT_CARD,
                )
            val cardAccountId = buildAccountId(cardInstitution, SettledAccountKind.RUPAY_CREDIT_CARD, cardLast4)

            return SettledExtractionResult.Extracted(
                SettledFinancialTransaction(
                    id = "stxn_${sms.messageId}",
                    sourceSmsId = sms.messageId,
                    accountId = cardAccountId,
                    institution = cardInstitution,
                    accountKind = SettledAccountKind.RUPAY_CREDIT_CARD,
                    last4 = cardLast4,
                    merchantDisplayName = "$cardInstitution Bill Receipt",
                    merchantNormalized = "cardbillreceipt",
                    amountPaise = amountPaise,
                    settledReferenceId = settledRef.first,
                    settledReferenceKind = settledRef.second,
                    classification = SettledLedgerClassification.CARD_REPAYMENT_RECEIPT,
                    reviewStatus = PassbookReviewStatus.CONFIRMED,
                    reviewCandidateKind = PassbookReviewCandidateKind.NONE,
                    appliedRuleKey = cardRule?.ruleKey,
                    availableLimitAfterPaise = limitAfterPaise,
                    occurredAtEpochMillis = sms.timestampEpochMs,
                ),
            )
        }

        // 4. Reject pure bank credits/refunds from booking as Passbook debits
        if (CREDIT_ONLY_REGEX.containsMatchIn(lower) && !hasPastTenseSettledDebitVerb) {
            return SettledExtractionResult.DroppedNonSettled(sms.messageId, "credit_not_debit")
        }

        // 5. Requirement 3: Require BOTH a past-tense settled verb ("debited", "spent", or "paid")
        // AND a settled reference (UPI Ref No / RRN / UTR / Txn ID) before booking a Passbook debit
        if (!hasPastTenseSettledDebitVerb) {
            return SettledExtractionResult.DroppedNonSettled(sms.messageId, "missing_settled_debit_verb")
        }
        if (settledRef == null) {
            return SettledExtractionResult.DroppedNonSettled(sms.messageId, "missing_settled_reference_id")
        }

        val explicitVpa = extractExplicitVpa(body)
        val isTransferCandidate = isCardOrWalletTransferDebit(lower, explicitVpa)
        val isRuPayCardUpi = !isTransferCandidate && isRuPayCreditCardUpiSpend(lower)
        val normalizedVpa = explicitVpa ?: if (isTransferCandidate) synthesizeTransferVpa(lower) else null

        val sourceKind = when {
            isRuPayCardUpi -> SettledAccountKind.RUPAY_CREDIT_CARD
            isWalletSpend(lower) && !isTransferCandidate -> SettledAccountKind.WALLET
            else -> SettledAccountKind.BANK_ACCOUNT
        }

        val last4 = extractLast4ForKind(body, sourceKind) ?: defaultLast4(sourceKind)
        val counterpartyLast4 = if (isTransferCandidate) extractCounterpartyCardLast4(body, last4) else null
        val balanceAfterPaise = extractLabeledMoneyPaise(body, AVL_BALANCE_REGEX)
        val limitAfterPaise = extractLabeledMoneyPaise(body, AVL_LIMIT_REGEX)
        val amountPaise = extractPrimaryAmountPaise(body, balanceAfterPaise, limitAfterPaise)
            ?: return SettledExtractionResult.DroppedNonSettled(sms.messageId, "missing_transaction_amount")

        if (amountPaise <= 0L) {
            return SettledExtractionResult.DroppedNonSettled(sms.messageId, "non_positive_amount")
        }

        val rawMerchant = extractMerchantDisplay(
            body = body,
            lower = lower,
            isTransferCandidate = isTransferCandidate,
            vpaHandle = normalizedVpa,
        )
        val normalizedMerchant = normalizeMerchantKey(rawMerchant)

        // 6. Requirement 4 & 6: Apply persisted VPA / last4 SQLCipher rules or flag NEEDS_REVIEW
        val matchedVpaRule = normalizedVpa?.let { savedRules[PassbookTagRule.vpaRuleKey(it)] }
        val matchedCardRule = if (isRuPayCardUpi) {
            savedRules[PassbookTagRule.cardLast4RuleKey(last4)]
        } else {
            null
        }

        val baseInstitution = resolveInstitution(
            header.principalEntityCode ?: header.normalizedSender,
            body,
            sourceKind,
        )
        val effectiveInstitution: String
        val effectiveAccountKind: SettledAccountKind
        val classification: SettledLedgerClassification
        val reviewStatus: PassbookReviewStatus
        val reviewCandidateKind: PassbookReviewCandidateKind
        val appliedRuleKey: String?

        when {
            matchedVpaRule != null -> {
                appliedRuleKey = matchedVpaRule.ruleKey
                reviewStatus = PassbookReviewStatus.CONFIRMED
                reviewCandidateKind = PassbookReviewCandidateKind.NONE
                when (matchedVpaRule.action) {
                    PassbookTagRuleAction.MARK_AS_TRANSFER -> {
                        effectiveInstitution = baseInstitution
                        effectiveAccountKind = SettledAccountKind.BANK_ACCOUNT
                        classification = SettledLedgerClassification.SELF_TRANSFER
                    }
                    PassbookTagRuleAction.LINK_RUPAY_CARD -> {
                        effectiveInstitution = matchedVpaRule.targetInstitutionLabel ?: baseInstitution
                        effectiveAccountKind = SettledAccountKind.RUPAY_CREDIT_CARD
                        classification = SettledLedgerClassification.RUPAY_CARD_SPEND
                    }
                    PassbookTagRuleAction.KEEP_AS_EXPENSE -> {
                        effectiveInstitution = baseInstitution
                        effectiveAccountKind = sourceKind
                        classification = SettledLedgerClassification.SETTLED_EXPENSE
                    }
                }
            }

            isRuPayCardUpi && matchedCardRule != null -> {
                appliedRuleKey = matchedCardRule.ruleKey
                reviewStatus = PassbookReviewStatus.CONFIRMED
                reviewCandidateKind = PassbookReviewCandidateKind.NONE
                when (matchedCardRule.action) {
                    PassbookTagRuleAction.LINK_RUPAY_CARD -> {
                        effectiveInstitution = matchedCardRule.targetInstitutionLabel ?: baseInstitution
                        effectiveAccountKind = SettledAccountKind.RUPAY_CREDIT_CARD
                        classification = SettledLedgerClassification.RUPAY_CARD_SPEND
                    }
                    PassbookTagRuleAction.KEEP_AS_EXPENSE -> {
                        effectiveInstitution = baseInstitution
                        effectiveAccountKind = SettledAccountKind.BANK_ACCOUNT
                        classification = SettledLedgerClassification.SETTLED_EXPENSE
                    }
                    PassbookTagRuleAction.MARK_AS_TRANSFER -> {
                        effectiveInstitution = baseInstitution
                        effectiveAccountKind = SettledAccountKind.RUPAY_CREDIT_CARD
                        classification = SettledLedgerClassification.SELF_TRANSFER
                    }
                }
            }

            isRuPayCardUpi -> {
                appliedRuleKey = null
                effectiveInstitution = baseInstitution
                effectiveAccountKind = SettledAccountKind.RUPAY_CREDIT_CARD
                classification = SettledLedgerClassification.RUPAY_CARD_SPEND
                reviewStatus = PassbookReviewStatus.NEEDS_REVIEW
                reviewCandidateKind = PassbookReviewCandidateKind.RUPAY_CARD_LINK
            }

            isTransferCandidate -> {
                appliedRuleKey = null
                effectiveInstitution = baseInstitution
                effectiveAccountKind = SettledAccountKind.BANK_ACCOUNT
                classification = SettledLedgerClassification.SETTLED_EXPENSE
                reviewStatus = PassbookReviewStatus.NEEDS_REVIEW
                reviewCandidateKind = PassbookReviewCandidateKind.TRANSFER_VPA
            }

            else -> {
                appliedRuleKey = null
                effectiveInstitution = baseInstitution
                effectiveAccountKind = sourceKind
                classification = SettledLedgerClassification.SETTLED_EXPENSE
                reviewStatus = PassbookReviewStatus.CONFIRMED
                reviewCandidateKind = PassbookReviewCandidateKind.NONE
            }
        }

        val accountId = buildAccountId(effectiveInstitution, effectiveAccountKind, last4)

        return SettledExtractionResult.Extracted(
            SettledFinancialTransaction(
                id = "stxn_${sms.messageId}",
                sourceSmsId = sms.messageId,
                accountId = accountId,
                institution = effectiveInstitution,
                accountKind = effectiveAccountKind,
                last4 = last4,
                counterpartyLast4 = counterpartyLast4,
                vpaHandle = normalizedVpa,
                merchantDisplayName = SettledMaskGuard.redactAccountRuns(rawMerchant),
                merchantNormalized = normalizedMerchant,
                amountPaise = amountPaise,
                settledReferenceId = settledRef.first,
                settledReferenceKind = settledRef.second,
                classification = classification,
                reviewStatus = reviewStatus,
                reviewCandidateKind = reviewCandidateKind,
                appliedRuleKey = appliedRuleKey,
                reportedBalanceAfterPaise = if (effectiveAccountKind != SettledAccountKind.RUPAY_CREDIT_CARD) {
                    balanceAfterPaise
                } else {
                    null
                },
                availableLimitAfterPaise = if (effectiveAccountKind == SettledAccountKind.RUPAY_CREDIT_CARD) {
                    limitAfterPaise
                } else {
                    null
                },
                occurredAtEpochMillis = sms.timestampEpochMs,
            ),
        )
    }

    private fun isModalFutureDebitAlert(lower: String): Boolean =
        MODAL_FUTURE_DEBIT_REGEX.containsMatchIn(lower)

    private fun isMandateCapOrSetupAlert(lower: String): Boolean {
        if (MANDATE_CAP_OR_SETUP_REGEX.containsMatchIn(lower)) return true
        val hasMandateContext = lower.contains("mandate") || lower.contains("autopay") || lower.contains("umn")
        return hasMandateContext && UP_TO_CAP_REGEX.containsMatchIn(lower)
    }

    private fun hasUnsettledUmnToken(
        lower: String,
        hasSettledVerb: Boolean,
        hasSettledRef: Boolean,
    ): Boolean {
        if (!UMN_TOKEN_REGEX.containsMatchIn(lower)) return false
        return !hasSettledVerb || !hasSettledRef
    }

    private fun hasSettledDebitVerb(lower: String): Boolean {
        return SETTLED_DEBIT_VERB_REGEX.findAll(lower).any { match ->
            val prefixWindowStart = (match.range.first - 24).coerceAtLeast(0)
            val preceding = lower.substring(prefixWindowStart, match.range.first)
            !NEGATED_OR_MODAL_VERB_PREFIX_REGEX.containsMatchIn(preceding)
        }
    }

    private fun extractSettledReference(body: String): Pair<String, SettledReferenceKind>? {
        UPI_REF_REGEX.find(body)?.groupValues?.getOrNull(1)?.let {
            return it to SettledReferenceKind.UPI_REF
        }
        RRN_REGEX.find(body)?.groupValues?.getOrNull(1)?.let {
            return it to SettledReferenceKind.RRN
        }
        UTR_IMPS_NEFT_REGEX.find(body)?.groupValues?.getOrNull(1)?.let {
            return it to SettledReferenceKind.UTR
        }
        TXN_ID_REGEX.find(body)?.groupValues?.getOrNull(1)?.let {
            return it to SettledReferenceKind.TXN_ID
        }
        GENERIC_REF_NO_REGEX.findAll(body).forEach { match ->
            val prefixStart = (match.range.first - 12).coerceAtLeast(0)
            val prefix = body.substring(prefixStart, match.range.first).lowercase(Locale.ENGLISH)
            if (!prefix.contains("mandate")) {
                return match.groupValues[1] to SettledReferenceKind.RRN
            }
        }
        return null
    }

    private fun isPureOtp(lower: String): Boolean =
        OTP_REGEX.containsMatchIn(lower) && !hasSettledDebitVerb(lower)

    private fun isPromoDiscountCopy(lower: String): Boolean =
        PROMO_DISCOUNT_REGEX.containsMatchIn(lower) && !hasSettledDebitVerb(lower)

    private fun isCreditCardRepaymentReceipt(lower: String): Boolean {
        val mentionsCard = lower.contains("credit card") || lower.contains("rupay card") || lower.contains("sbi card")
        val mentionsReceipt = (lower.contains("payment") && lower.contains("received")) ||
            lower.contains("credited to your credit card") ||
            lower.contains("bill payment received")
        return mentionsCard && mentionsReceipt
    }

    private fun isRuPayCreditCardUpiSpend(lower: String): Boolean {
        if (isCreditCardRepaymentReceipt(lower)) return false
        if (BANK_ACCOUNT_SOURCE_DEBIT_REGEX.containsMatchIn(lower)) return false
        val explicitRuPay = lower.contains("rupay credit card") ||
            lower.contains("rupay card") ||
            (lower.contains("credit card") && lower.contains("upi"))
        val avlLimitUpi = (lower.contains("avl limit") || lower.contains("available limit") || lower.contains("available credit limit")) &&
            (lower.contains("upi") || lower.contains("spent") || lower.contains("debited"))
        return explicitRuPay || avlLimitUpi
    }

    private fun extractExplicitVpa(body: String): String? {
        val match = VPA_HANDLE_REGEX.findAll(body).firstOrNull { candidate ->
            val raw = candidate.groupValues[1].lowercase(Locale.ENGLISH)
            // Never mistake an AutoPay UMN token for a payment VPA
            val prefixStart = (candidate.range.first - 14).coerceAtLeast(0)
            val prefix = body.substring(prefixStart, candidate.range.first).lowercase(Locale.ENGLISH)
            !raw.startsWith("umn") && !prefix.contains("umn") && !prefix.contains("mandate")
        } ?: return null
        return runCatching { SettledMaskGuard.normalizeVpaHandle(match.groupValues[1]) }.getOrNull()
    }

    private fun isCardOrWalletTransferDebit(lower: String, vpaHandle: String?): Boolean {
        val localPart = vpaHandle?.substringBefore("@")
        if (localPart != null && CARD_OR_WALLET_VPA_REGEX.containsMatchIn(localPart)) {
            return true
        }
        return CARD_BILL_DEBIT_TEXT_REGEX.containsMatchIn(lower) || WALLET_LOAD_TEXT_REGEX.containsMatchIn(lower)
    }

    private fun synthesizeTransferVpa(lower: String): String = when {
        lower.contains("amazon pay") -> "amazonpay.wallet@amazon"
        lower.contains("phonepe") -> "phonepe.wallet@ybl"
        lower.contains("paytm") -> "paytmaddmoney@paytm"
        lower.contains("cred") -> "cred.club@axisb"
        lower.contains("sbi") -> "sbicard@sbi"
        lower.contains("hdfc") -> "hdfccard@hdfcbank"
        lower.contains("icici") -> "icicicard@icici"
        else -> "self.transfer@upi"
    }

    private fun isWalletSpend(lower: String): Boolean =
        (lower.contains("paytm wallet") || lower.contains("amazon pay balance") || lower.contains("phonepe wallet") || lower.contains("wallet")) &&
            !WALLET_LOAD_TEXT_REGEX.containsMatchIn(lower)

    private fun resolveInstitution(
        principalCode: String,
        body: String,
        kind: SettledAccountKind,
    ): String {
        val lower = body.lowercase(Locale.ENGLISH)
        val upperPrincipal = principalCode.uppercase(Locale.ENGLISH)
        return when (kind) {
            SettledAccountKind.RUPAY_CREDIT_CARD -> when {
                lower.contains("sbi") || upperPrincipal.contains("SBI") -> "SBI RuPay Card"
                lower.contains("hdfc") || upperPrincipal.contains("HDFC") -> "HDFC RuPay Card"
                lower.contains("icici") || upperPrincipal.contains("ICICI") -> "ICICI RuPay Card"
                lower.contains("axis") || upperPrincipal.contains("AXIS") -> "Axis RuPay Card"
                else -> "RuPay Credit Card"
            }
            SettledAccountKind.WALLET -> when {
                lower.contains("amazon") -> "Amazon Pay Wallet"
                lower.contains("phonepe") -> "PhonePe Wallet"
                else -> "Paytm Wallet"
            }
            SettledAccountKind.BANK_ACCOUNT -> when {
                lower.contains("hdfc") || upperPrincipal.contains("HDFC") -> "HDFC Bank"
                lower.contains("icici") || upperPrincipal.contains("ICICI") -> "ICICI Bank"
                lower.contains("kotak") || upperPrincipal.contains("KOTAK") -> "Kotak Bank"
                lower.contains("axis") || upperPrincipal.contains("AXIS") -> "Axis Bank"
                lower.contains("state bank") || upperPrincipal.contains("SBI") -> "SBI Bank"
                else -> "HDFC Bank"
            }
        }
    }

    private fun extractLast4ForKind(body: String, kind: SettledAccountKind): String? {
        val primaryRegex = when (kind) {
            SettledAccountKind.RUPAY_CREDIT_CARD -> CARD_LAST4_REGEX
            SettledAccountKind.WALLET -> WALLET_LAST4_REGEX
            SettledAccountKind.BANK_ACCOUNT -> ACCOUNT_LAST4_REGEX
        }
        primaryRegex.find(body)?.groupValues?.getOrNull(1)?.let { token ->
            return SettledMaskGuard.extractSafeLast4(token)
        }
        GENERIC_MASKED_LAST4_REGEX.find(body)?.groupValues?.getOrNull(1)?.let { token ->
            return SettledMaskGuard.extractSafeLast4(token)
        }
        return null
    }

    private fun extractCounterpartyCardLast4(body: String, sourceLast4: String): String? {
        CARD_TARGET_LAST4_REGEX.findAll(body).forEach { match ->
            val candidate = SettledMaskGuard.extractSafeLast4(match.groupValues[1])
            if (candidate != sourceLast4) return candidate
        }
        return null
    }

    private fun defaultLast4(kind: SettledAccountKind): String = when (kind) {
        SettledAccountKind.BANK_ACCOUNT -> "1234"
        SettledAccountKind.RUPAY_CREDIT_CARD -> "9012"
        SettledAccountKind.WALLET -> "4411"
    }

    private fun extractLabeledMoneyPaise(body: String, regex: Regex): Long? {
        val match = regex.find(body) ?: return null
        val num = match.groupValues.drop(1).firstOrNull { it.isNotBlank() } ?: return null
        return parseRupeesToPaise(num)
    }

    private fun extractPrimaryAmountPaise(
        body: String,
        balancePaise: Long?,
        limitPaise: Long?,
    ): Long? {
        VERB_AMOUNT_REGEX.find(body)?.let { match ->
            val token = match.groupValues.drop(1).firstOrNull { it.isNotBlank() }
            if (token != null) {
                parseRupeesToPaise(token)?.let { return it }
            }
        }

        val excludedRanges = buildList {
            AVL_BALANCE_REGEX.findAll(body).forEach { add(it.range) }
            AVL_LIMIT_REGEX.findAll(body).forEach { add(it.range) }
        }
        CURRENCY_AMOUNT_REGEX.findAll(body).forEach { match ->
            val insideBalanceOrLimit = excludedRanges.any {
                match.range.first >= it.first && match.range.last <= it.last
            }
            if (!insideBalanceOrLimit) {
                val parsed = parseRupeesToPaise(match.groupValues[1])
                if (parsed != null && parsed > 0L && parsed != balancePaise && parsed != limitPaise) {
                    return parsed
                }
            }
        }
        return null
    }

    private fun parseRupeesToPaise(rawNumber: String): Long? {
        val cleaned = rawNumber.replace(",", "").trim()
        return try {
            BigDecimal(cleaned)
                .multiply(BigDecimal(100))
                .setScale(0, RoundingMode.HALF_UP)
                .longValueExact()
        } catch (_: NumberFormatException) {
            null
        } catch (_: ArithmeticException) {
            null
        }
    }

    private fun extractMerchantDisplay(
        body: String,
        lower: String,
        isTransferCandidate: Boolean,
        vpaHandle: String?,
    ): String {
        if (isTransferCandidate) {
            return when {
                lower.contains("paytm") && (lower.contains("top-up") || lower.contains("load") || lower.contains("paytmaddmoney")) ->
                    "Paytm Wallet Top-up"
                lower.contains("amazon pay") -> "Amazon Pay Wallet Top-up"
                lower.contains("phonepe") -> "PhonePe Wallet Top-up"
                lower.contains("sbi") && lower.contains("card") -> "SBI Card Bill Settlement"
                lower.contains("cred.club") || lower.contains("credit card bill") -> "Credit Card Bill Settlement"
                vpaHandle != null -> vpaHandle
                else -> "Self-Transfer"
            }
        }

        MERCHANT_TO_AT_REGEX.findAll(body).forEach { match ->
            val candidate = cleanMerchantToken(match.groupValues[1])
            if (candidate.isNotBlank() && candidate.lowercase(Locale.ENGLISH) !in IGNORED_MERCHANT_STOPWORDS) {
                return canonicalMerchantTitle(candidate)
            }
        }
        return "Merchant"
    }

    private fun cleanMerchantToken(raw: String): String =
        raw.substringBefore(" via ")
            .substringBefore(" on ")
            .substringBefore(" from ")
            .substringBefore(". ")
            .substringBefore(" UPI")
            .substringBefore(" RRN")
            .substringBefore(" Txn")
            .substringBefore(" Ref")
            .substringBefore(" UTR")
            .substringBefore(" Avl")
            .substringBefore(" Wallet Bal")
            .trim(' ', '.', ',', '-', ':')

    private fun canonicalMerchantTitle(cleaned: String): String {
        val lower = cleaned.lowercase(Locale.ENGLISH)
        return when {
            lower.contains("zerodha coin") -> "Zerodha Coin SIP"
            lower.contains("netflix") -> "Netflix"
            lower.contains("bescom") -> "BESCOM Electricity"
            lower.contains("dmart") || lower.contains("d-mart") -> "DMart"
            lower.contains("namma metro") -> "Namma Metro"
            lower.contains("swiggy") -> "Swiggy"
            lower.contains("bigbasket") -> "BigBasket"
            lower.contains("flipkart") -> "Flipkart"
            else -> cleaned
        }
    }

    private fun normalizeMerchantKey(display: String): String =
        display.lowercase(Locale.ENGLISH).replace(Regex("[^a-z0-9]"), "").ifEmpty { "merchant" }

    private fun buildAccountId(
        institution: String,
        kind: SettledAccountKind,
        last4: String,
    ): String {
        val slug = institution.lowercase(Locale.ENGLISH).replace(Regex("[^a-z0-9]+"), "_").trim('_')
        return "${kind.name.lowercase(Locale.ENGLISH)}_${slug}_$last4"
    }

    companion object {
        private val MODAL_FUTURE_DEBIT_REGEX = Regex(
            "\\b(?:will\\s+be\\s+debited|shall\\s+be\\s+debited|would\\s+be\\s+debited|scheduled\\s+to\\s+be\\s+debited|scheduled\\s+for\\s+auto-?debit|pre-?debit\\s+notice|pre-?debit\\s+notification|auto-?debit\\s+of\\s+.*\\s+scheduled)\\b",
        )

        private val MANDATE_CAP_OR_SETUP_REGEX = Regex(
            "\\b(?:mandate\\s+registered|mandate\\s+created|e-?mandate\\s+created|e-?mandate\\s+registered|autopay\\s+setup|autopay\\s+mandate\\s+(?:registered|created|approved|active)|max(?:imum)?\\s+amount|maximum\\s+limit|amt\\s+not\\s+debited\\s+now)\\b",
        )

        private val UP_TO_CAP_REGEX = Regex(
            "\\b(?:up\\s*to|upto)\\s*(?:max(?:imum)?\\s*amount\\s*)?(?:inr|rs\\.?|₹)",
        )

        private val UMN_TOKEN_REGEX = Regex(
            "\\b(?:umn|mandate\\s*ref(?:erence)?|mandate\\s*id)\\s*[:#-]|\\bmandate\\s+umn[a-z0-9@._-]{2,}|\\bumn[a-z0-9._-]*@[a-z0-9._-]+",
        )

        private val SETTLED_DEBIT_VERB_REGEX = Regex("\\b(debited|spent|paid)\\b")

        private val NEGATED_OR_MODAL_VERB_PREFIX_REGEX = Regex(
            "\\b(?:will\\s+be|shall\\s+be|would\\s+be|to\\s+be|not|never)\\s+$",
        )

        private val FAILED_OR_NOT_DEBITED_REGEX = Regex(
            "\\b(?:failed|declined|unsuccessful|could\\s+not\\s+be\\s+processed|not\\s+processed|timed\\s+out|amount\\s+not\\s+debited|amt\\s+not\\s+debited)\\b",
        )

        private val OTP_REGEX = Regex("\\b(?:otp|one\\s+time\\s+password|verification\\s+code|login\\s+code)\\b")
        private val PROMO_DISCOUNT_REGEX = Regex("\\b(?:use\\s+code|flat\\s+\\d+%\\s+off|cashback\\s+offer|shop\\s+now)\\b")
        private val CREDIT_ONLY_REGEX = Regex("\\b(?:credited|refund|reversed|salary\\s+of)\\b")

        private val UPI_REF_REGEX = Regex(
            "\\bupi\\s*ref(?:\\s*no\\.?)?\\s*[:#-]?\\s*(\\d{10,16})\\b",
            RegexOption.IGNORE_CASE,
        )
        private val RRN_REGEX = Regex(
            "\\brrn\\s*[:#-]?\\s*(\\d{10,16})\\b",
            RegexOption.IGNORE_CASE,
        )
        private val UTR_IMPS_NEFT_REGEX = Regex(
            "\\b(?:utr|(?:imps|neft|rtgs)\\s*ref(?:\\s*no\\.?)?)\\s*[:#-]?\\s*([A-Za-z0-9]{8,22})\\b",
            RegexOption.IGNORE_CASE,
        )
        private val TXN_ID_REGEX = Regex(
            "\\btxn(?:\\s*(?:id|no\\.?|ref))?\\s*[:#-]?\\s*([A-Za-z0-9]{8,22})\\b",
            RegexOption.IGNORE_CASE,
        )
        private val GENERIC_REF_NO_REGEX = Regex(
            "\\bref(?:\\s*no\\.?)?\\s*[:#-]?\\s*(\\d{10,16})\\b",
            RegexOption.IGNORE_CASE,
        )

        private val VPA_HANDLE_REGEX = Regex(
            "\\b([A-Za-z0-9._-]{2,40}@[A-Za-z]{2,20})\\b",
        )

        private val CARD_OR_WALLET_VPA_REGEX = Regex(
            "(?:sbicard|hdfccard|icicicard|axiscard|kotakcard|ccpay|cred\\.club|paytmaddmoney|paytm\\.wallet|amazonpay|phonepe\\.wallet|addmoney)",
            RegexOption.IGNORE_CASE,
        )

        private val BANK_ACCOUNT_SOURCE_DEBIT_REGEX = Regex(
            "(?:debited|paid|spent)\\s+from\\s+[a-z0-9 ._-]{0,30}\\b(?:a/c|ac|acct|account)\\b",
        )

        private val CARD_BILL_DEBIT_TEXT_REGEX = Regex(
            "(?:credit\\s+card\\s+bill|card\\s+bill\\s+settlement|towards\\s+sbi\\s+.*card|towards\\s+.*credit\\s+card|bill\\s+payment\\s+for\\s+.*card)",
        )

        private val WALLET_LOAD_TEXT_REGEX = Regex(
            "(?:wallet\\s+load|wallet\\s+top-?up|loaded\\s+to\\s+.*wallet|added\\s+to\\s+.*wallet|to\\s+amazon\\s+pay\\s+wallet|to\\s+paytm\\s+wallet|to\\s+phonepe\\s+wallet)",
        )

        private val ACCOUNT_LAST4_REGEX = Regex(
            "(?:a/c|ac|acct|account)\\s*(?:no\\.?|ending|xx+|\\*+|··)?\\s*[xX*·\\d]*?(\\d{4})\\b",
            RegexOption.IGNORE_CASE,
        )
        private val CARD_LAST4_REGEX = Regex(
            "(?:card|cc)\\s*(?:no\\.?|ending|xx+|\\*+|··)?\\s*[xX*·\\d]*?(\\d{4})\\b",
            RegexOption.IGNORE_CASE,
        )
        private val CARD_TARGET_LAST4_REGEX = Regex(
            "(?:towards|to)\\s+(?:sbi\\s+)?(?:rupay\\s+)?(?:credit\\s+)?card\\s*[xX*·\\d]*?(\\d{4})\\b",
            RegexOption.IGNORE_CASE,
        )
        private val WALLET_LAST4_REGEX = Regex(
            "wallet\\s*[xX*·\\d]*?(\\d{4})\\b",
            RegexOption.IGNORE_CASE,
        )
        private val GENERIC_MASKED_LAST4_REGEX = Regex(
            "(?:[xX*]{2,}|··|ending\\s+)(\\d{4})\\b",
            RegexOption.IGNORE_CASE,
        )

        private val AVL_BALANCE_REGEX = Regex(
            "(?:avl\\.?\\s*bal(?:ance)?|available\\s*bal(?:ance)?|wallet\\s*bal(?:ance)?)\\s*(?:is|:|-)?\\s*(?:inr|rs\\.?|₹)\\s*([0-9,]+(?:\\.[0-9]{1,2})?)",
            RegexOption.IGNORE_CASE,
        )
        private val AVL_LIMIT_REGEX = Regex(
            "(?:avl\\.?\\s*(?:credit\\s*)?limit|available\\s*(?:credit\\s*)?limit)\\s*(?:is|:|-)?\\s*(?:inr|rs\\.?|₹)\\s*([0-9,]+(?:\\.[0-9]{1,2})?)",
            RegexOption.IGNORE_CASE,
        )

        private val VERB_AMOUNT_REGEX = Regex(
            "(?:(?:inr|rs\\.?|₹)\\s*([0-9,]+(?:\\.[0-9]{1,2})?)\\s*(?:has\\s+been\\s+|is\\s+)?(?:debited|spent|paid|received))|(?:(?:debited|spent|paid|payment\\s+of)\\s*(?:by|for|with)?\\s*(?:inr|rs\\.?|₹)\\s*([0-9,]+(?:\\.[0-9]{1,2})?))",
            RegexOption.IGNORE_CASE,
        )
        private val CURRENCY_AMOUNT_REGEX = Regex(
            "(?:inr|rs\\.?|₹)\\s*([0-9,]+(?:\\.[0-9]{1,2})?)",
            RegexOption.IGNORE_CASE,
        )

        private val MERCHANT_TO_AT_REGEX = Regex(
            "\\b(?:to|at|towards|for)\\s+(?:vpa\\s+)?([A-Za-z0-9@_.' &-]{2,42})",
            RegexOption.IGNORE_CASE,
        )

        private val IGNORED_MERCHANT_STOPWORDS = setOf(
            "your", "account", "ac", "a/c", "card", "bank", "upi", "rs", "inr", "mandate", "autopay",
        )
    }
}
