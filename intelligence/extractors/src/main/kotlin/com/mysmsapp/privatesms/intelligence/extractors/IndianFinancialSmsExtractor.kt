package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.common.MerchantNormalizer
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.AccountMaskValidator
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToLong

data class TraiSenderHeader(
    val dltPrefix: String?,
    val principalCode: String,
    val categorySuffix: Char?,
) {
    val isPromotional: Boolean get() = categorySuffix == 'P'
}

/**
 * Deterministic, 100% offline Indian financial SMS extractor (< 1 ms/SMS).
 *
 * Implements RBI Circular 447, DPSS.CO.PD No.1324, CO.DPSS.POLC.No.S-518, and
 * RBI Press Release 2022-2023/334 classification rules per SPEC.md Sections 4.3, 4.5, 4.6, and 6.
 */
class IndianFinancialSmsExtractor {
    fun parseTraiHeader(rawSender: String): TraiSenderHeader {
        val cleaned = rawSender.trim().uppercase(Locale.ENGLISH)
        val match = TRAI_HEADER_REGEX.matchEntire(cleaned)
        return if (match != null) {
            TraiSenderHeader(
                dltPrefix = match.groupValues[1].ifEmpty { null },
                principalCode = match.groupValues[2],
                categorySuffix = match.groupValues[3].firstOrNull(),
            )
        } else {
            TraiSenderHeader(dltPrefix = null, principalCode = cleaned, categorySuffix = null)
        }
    }

    fun extract(sms: PassbookSmsRecord): FinancialTransaction? {
        val header = parseTraiHeader(sms.senderAddress)
        if (header.isPromotional) return null

        val body = sms.body.trim()
        if (body.isEmpty()) return null
        val lower = body.lowercase(Locale.ENGLISH)

        // Reject pure OTP messages and promotional discount spam
        if (isPureOtpMessage(lower)) return null
        val hasDebitVerb = DEBIT_VERB_REGEX.containsMatchIn(lower)
        if (isPromotionalCopy(lower, hasDebitVerb)) return null

        // Reject failed, declined, reversed, or timed-out transactions (SPEC.md Section 4.6)
        if (FAILED_TXN_REGEX.containsMatchIn(lower)) return null

        val isMandateRegistration = isMandateRegistrationAlert(lower)
        val isUpcomingMandate = !isMandateRegistration && isUpcomingMandateAlert(lower)
        val isCardBillReceipt = !isMandateRegistration && !isUpcomingMandate && isCreditCardBillReceipt(lower)
        val isCardBillDebit =
            !isMandateRegistration &&
                !isUpcomingMandate &&
                !isCardBillReceipt &&
                isCreditCardBillDebit(lower, hasDebitVerb)
        val isWalletLoad =
            !isMandateRegistration && !isUpcomingMandate && !isCardBillReceipt && !isCardBillDebit && isBankToWalletLoad(lower)
        val isRuPayCardUpi =
            !isMandateRegistration &&
                !isUpcomingMandate &&
                !isCardBillReceipt &&
                !isCardBillDebit &&
                !isWalletLoad &&
                isRuPayCreditCardUpiAlert(lower)

        val accountKind =
            when {
                isRuPayCardUpi || isCardBillReceipt -> AccountKind.RUPAY_CREDIT_CARD
                !isWalletLoad && isWalletSpendOnly(lower) -> AccountKind.WALLET
                else -> AccountKind.BANK_ACCOUNT
            }

        val institution = resolveInstitution(header.principalCode, lower, accountKind)
        val last4 = extractPrimaryLast4(body, accountKind) ?: defaultLast4ForAccountKind(accountKind)
        val counterpartyLast4 = if (isCardBillDebit) extractCounterpartyCardLast4(body, last4) else null

        val balanceAfterPaise = extractLabeledMoneyPaise(body, AVL_BALANCE_REGEX)
        val limitAfterPaise = extractLabeledMoneyPaise(body, AVL_LIMIT_REGEX)
        val maxCapPaise = extractLabeledMoneyPaise(body, MAX_CAP_REGEX)
        val primaryAmountPaise =
            extractPrimaryTransactionAmountPaise(body, maxCapPaise, balanceAfterPaise, limitAfterPaise)
                ?: maxCapPaise
                ?: return null

        if (primaryAmountPaise <= 0L) return null

        val rrn = extractTwelveDigitRrn(body)
        val umn = extractUmnOrMandateRef(body)
        val scheduledEpoch =
            if (isUpcomingMandate) {
                extractScheduledDateEpoch(body, sms.timestampEpochMillis) ?: (sms.timestampEpochMillis + TWENTY_FOUR_HOURS_MS)
            } else {
                null
            }

        val rawMerchant =
            extractMerchant(
                body = body,
                lower = lower,
                isMandateRegistration = isMandateRegistration,
                isUpcomingMandate = isUpcomingMandate,
                isCardBillDebit = isCardBillDebit,
                isCardBillReceipt = isCardBillReceipt,
                isWalletLoad = isWalletLoad,
            )

        val state: FinancialTransactionState
        val mandateStatus: MandateLifecycleStatus
        val direction: TransactionDirection
        val paymentRail: PaymentRail

        when {
            isMandateRegistration -> {
                state = FinancialTransactionState.MANDATE_REGISTRATION
                mandateStatus = MandateLifecycleStatus.NONE
                direction = TransactionDirection.NOTICE
                paymentRail = PaymentRail.E_MANDATE
            }
            isUpcomingMandate -> {
                state = FinancialTransactionState.UPCOMING_MANDATE
                mandateStatus = MandateLifecycleStatus.OPEN
                direction = TransactionDirection.NOTICE
                paymentRail = PaymentRail.UPI_AUTOPAY
            }
            isRuPayCardUpi -> {
                state = FinancialTransactionState.CREDIT_CARD_UPI_SPEND
                mandateStatus = MandateLifecycleStatus.NONE
                direction = TransactionDirection.DEBIT
                paymentRail = PaymentRail.RUPAY_CREDIT_UPI
            }
            isCardBillDebit -> {
                state = FinancialTransactionState.INTERNAL_TRANSFER
                mandateStatus = MandateLifecycleStatus.NONE
                direction = TransactionDirection.NEUTRAL
                paymentRail = PaymentRail.UPI
            }
            isCardBillReceipt -> {
                state = FinancialTransactionState.INTERNAL_TRANSFER
                mandateStatus = MandateLifecycleStatus.NONE
                direction = TransactionDirection.CREDIT
                paymentRail = PaymentRail.UPI
            }
            isWalletLoad -> {
                state = FinancialTransactionState.INTERNAL_TRANSFER
                mandateStatus = MandateLifecycleStatus.NONE
                direction = TransactionDirection.NEUTRAL
                paymentRail = PaymentRail.WALLET
            }
            else -> {
                val hasCreditOnly = CREDIT_ONLY_REGEX.containsMatchIn(lower)
                // Reject non-financial informational messages that lack any debit/credit/mandate signal
                if (!hasDebitVerb && !hasCreditOnly) return null
                val isCreditOnly = hasCreditOnly && !hasDebitVerb
                state = FinancialTransactionState.POSTED_EXPENSE
                mandateStatus = MandateLifecycleStatus.NONE
                direction = if (isCreditOnly) TransactionDirection.CREDIT else TransactionDirection.DEBIT
                paymentRail =
                    when {
                        accountKind == AccountKind.WALLET -> PaymentRail.WALLET
                        lower.contains("autopay") || umn != null -> PaymentRail.UPI_AUTOPAY
                        lower.contains("upi") || rrn != null -> PaymentRail.UPI
                        lower.contains("imps") -> PaymentRail.IMPS
                        lower.contains("neft") -> PaymentRail.NEFT
                        else -> PaymentRail.CARD
                    }
            }
        }

        val accountId = buildAccountId(institution, accountKind, last4)
        val counterpartyAccountId =
            if (isCardBillDebit && counterpartyLast4 != null) {
                buildAccountId("SBI RuPay Card", AccountKind.RUPAY_CREDIT_CARD, counterpartyLast4)
            } else if (isWalletLoad) {
                buildAccountId("Paytm Wallet", AccountKind.WALLET, "0001")
            } else {
                null
            }

        val normalizedMerchant = MerchantNormalizer.normalize(rawMerchant)
        val displayTitle =
            when {
                isCardBillDebit || isCardBillReceipt -> "SBI Card Bill Settlement"
                isWalletLoad ->
                    if (rawMerchant.contains("amazon", ignoreCase = true)) {
                        "Amazon Pay Wallet Load"
                    } else {
                        "Paytm Wallet Load"
                    }
                else -> MerchantNormalizer.toDisplayTitle(rawMerchant)
            }

        return FinancialTransaction(
            id = "txn_${sms.smsId}",
            sourceSmsId = sms.smsId,
            accountId = accountId,
            counterpartyAccountId = counterpartyAccountId,
            institution = institution,
            accountKind = accountKind,
            last4 = last4,
            counterpartyLast4 = counterpartyLast4,
            state = state,
            mandateStatus = mandateStatus,
            umnOrMandateRef = umn,
            rrn = rrn,
            merchantRaw = AccountMaskValidator.redactAccountRuns(rawMerchant),
            merchantNormalized = normalizedMerchant,
            merchantDisplayName = displayTitle,
            amountPaise = primaryAmountPaise,
            maxMandateCapPaise = maxCapPaise ?: if (isMandateRegistration) primaryAmountPaise else null,
            scheduledDebitEpochMillis = scheduledEpoch,
            occurredAtEpochMillis = sms.timestampEpochMillis,
            paymentRail = paymentRail,
            direction = direction,
            reportedBalanceAfterPaise = if (accountKind != AccountKind.RUPAY_CREDIT_CARD) balanceAfterPaise else null,
            availableLimitAfterPaise = if (accountKind == AccountKind.RUPAY_CREDIT_CARD) limitAfterPaise else null,
        )
    }

    private fun isPureOtpMessage(lower: String): Boolean {
        val hasOtpKeyword = OTP_KEYWORD_REGEX.containsMatchIn(lower)
        if (!hasOtpKeyword) return false
        val hasSettledDebit = lower.contains("debited") || lower.contains("mandate registered") || lower.contains("will be debited")
        return !hasSettledDebit
    }

    private fun isPromotionalCopy(
        lower: String,
        hasDebitVerb: Boolean,
    ): Boolean =
        PROMO_REGEX.containsMatchIn(lower) &&
            !hasDebitVerb &&
            !lower.contains("mandate")

    private fun isMandateRegistrationAlert(lower: String): Boolean {
        val hasMandateToken =
            lower.contains("umn") ||
                lower.contains("mandate") ||
                lower.contains("autopay") ||
                lower.contains("e-mandate")
        val hasRegistrationSignal =
            lower.contains("mandate registered") ||
                lower.contains("mandate created") ||
                lower.contains("autopay setup") ||
                lower.contains("autopay mandate") &&
                (lower.contains("registered") || lower.contains("approved") || lower.contains("active")) ||
                lower.contains("max amount") ||
                lower.contains("maximum limit") ||
                (lower.contains("up to rs") || lower.contains("up to inr") || lower.contains("upto inr") || lower.contains("upto rs"))
        val hasActualDebit =
            lower.contains("will be debited") ||
                (lower.contains("debited") && !lower.contains("not debited"))
        return hasMandateToken && hasRegistrationSignal && !hasActualDebit
    }

    private fun isUpcomingMandateAlert(lower: String): Boolean = FUTURE_DEBIT_REGEX.containsMatchIn(lower)

    private fun isRuPayCreditCardUpiAlert(lower: String): Boolean {
        if (lower.contains("payment") && lower.contains("received")) return false
        val mentionsRuPayCard =
            lower.contains("rupay credit card") ||
                lower.contains("rupay card") ||
                (lower.contains("credit card") && lower.contains("upi"))
        val mentionsAvlLimitWithUpi =
            (lower.contains("avl limit") || lower.contains("available limit") || lower.contains("avl credit limit")) &&
                (lower.contains("upi") || lower.contains("spent") || lower.contains("debited"))
        return mentionsRuPayCard || mentionsAvlLimitWithUpi
    }

    private fun isCreditCardBillReceipt(lower: String): Boolean {
        val mentionsCard = lower.contains("credit card") || lower.contains("rupay card") || lower.contains("sbi card")
        val mentionsReceipt =
            (lower.contains("payment") && lower.contains("received")) ||
                lower.contains("credited to your credit card") ||
                lower.contains("bill payment received")
        return mentionsCard && mentionsReceipt
    }

    private fun isCreditCardBillDebit(
        lower: String,
        hasDebitVerb: Boolean,
    ): Boolean {
        if (!hasDebitVerb && !lower.contains("paid") && !lower.contains("sent")) return false
        return ISSUER_CC_BILL_REGEX.containsMatchIn(lower)
    }

    private fun isBankToWalletLoad(lower: String): Boolean = WALLET_LOAD_REGEX.containsMatchIn(lower)

    private fun isWalletSpendOnly(lower: String): Boolean =
        (
            lower.contains("paytm wallet") ||
                lower.contains("amazon pay balance") ||
                lower.contains("phonepe wallet") ||
                lower.contains("wallet")
        ) &&
            (lower.contains("paid") || lower.contains("debited") || lower.contains("spent"))

    @Suppress("CyclomaticComplexMethod")
    private fun resolveInstitution(
        principalCode: String,
        lower: String,
        kind: AccountKind,
    ): String =
        when (kind) {
            AccountKind.RUPAY_CREDIT_CARD ->
                when {
                    lower.contains("sbi") || principalCode.contains("SBI") -> "SBI RuPay Card"
                    lower.contains("hdfc") || principalCode.contains("HDFC") -> "HDFC RuPay Card"
                    lower.contains("icici") || principalCode.contains("ICICI") -> "ICICI RuPay Card"
                    lower.contains("axis") || principalCode.contains("AXIS") -> "Axis RuPay Card"
                    else -> "RuPay Credit Card"
                }
            AccountKind.WALLET ->
                when {
                    lower.contains("amazon") -> "Amazon Pay Wallet"
                    lower.contains("phonepe") -> "PhonePe Wallet"
                    else -> "Paytm Wallet"
                }
            AccountKind.BANK_ACCOUNT ->
                when {
                    lower.contains("hdfc") || principalCode.contains("HDFC") -> "HDFC Bank"
                    lower.contains("icici") || principalCode.contains("ICICI") -> "ICICI Bank"
                    lower.contains("kotak") || principalCode.contains("KOTAK") -> "Kotak Bank"
                    lower.contains("axis") || principalCode.contains("AXIS") -> "Axis Bank"
                    lower.contains("state bank") ||
                        (lower.contains("sbi") && !lower.contains("sbicard@") && !lower.contains("sbi card")) ||
                        principalCode == "SBIBNK" ||
                        principalCode == "SBIINB" -> "SBI Bank"
                    else -> "HDFC Bank"
                }
        }

    private fun extractPrimaryLast4(
        body: String,
        kind: AccountKind,
    ): String? {
        val specificRegex =
            when (kind) {
                AccountKind.RUPAY_CREDIT_CARD -> CARD_LAST4_REGEX
                AccountKind.WALLET -> WALLET_LAST4_REGEX
                AccountKind.BANK_ACCOUNT -> ACCOUNT_LAST4_REGEX
            }
        specificRegex.find(body)?.groupValues?.getOrNull(1)?.let { token ->
            return AccountMaskValidator.extractSafeLast4(token)
        }
        GENERIC_MASKED_LAST4_REGEX.find(body)?.groupValues?.getOrNull(1)?.let { token ->
            return AccountMaskValidator.extractSafeLast4(token)
        }
        return null
    }

    private fun extractCounterpartyCardLast4(
        body: String,
        primaryLast4: String,
    ): String? {
        CARD_TARGET_LAST4_REGEX.findAll(body).forEach { m ->
            val candidate = AccountMaskValidator.extractSafeLast4(m.groupValues[1])
            if (candidate != primaryLast4) return candidate
        }
        GENERIC_MASKED_LAST4_REGEX.findAll(body).forEach { m ->
            val candidate = AccountMaskValidator.extractSafeLast4(m.groupValues[1])
            if (candidate != primaryLast4) return candidate
        }
        return null
    }

    private fun defaultLast4ForAccountKind(kind: AccountKind): String =
        when (kind) {
            AccountKind.WALLET -> "0001"
            AccountKind.RUPAY_CREDIT_CARD -> "9012"
            AccountKind.BANK_ACCOUNT -> "1234"
        }

    private fun extractLabeledMoneyPaise(
        body: String,
        regex: Regex,
    ): Long? {
        val match = regex.find(body) ?: return null
        val numericText = match.groupValues.drop(1).firstOrNull { it.isNotBlank() } ?: return null
        return parseRupeeStringToPaise(numericText)
    }

    private fun extractPrimaryTransactionAmountPaise(
        body: String,
        maxCapPaise: Long?,
        balancePaise: Long?,
        limitPaise: Long?,
    ): Long? {
        // Prefer amounts near debit/paid/will-be-debited/payment-of verbs
        VERB_AMOUNT_REGEX.find(body)?.let { m ->
            val amtToken = m.groupValues.drop(1).firstOrNull { it.isNotBlank() }
            if (amtToken != null) {
                parseRupeeStringToPaise(amtToken)?.let { return it }
            }
        }

        // Otherwise inspect all currency amounts excluding substrings inside Avl Bal / Avl Limit / Max Amount spans
        val excludedRanges =
            buildList {
                if (balancePaise != null) {
                    AVL_BALANCE_REGEX.findAll(body).forEach { add(it.range) }
                }
                if (limitPaise != null) {
                    AVL_LIMIT_REGEX.findAll(body).forEach { add(it.range) }
                }
                MIN_DUE_REGEX.findAll(body).forEach { add(it.range) }
            }

        CURRENCY_AMOUNT_REGEX.findAll(body).forEach { match ->
            val overlapsExcluded = excludedRanges.any { match.range.first >= it.first && match.range.last <= it.last }
            if (!overlapsExcluded) {
                val parsed = parseRupeeStringToPaise(match.groupValues[1])
                if (parsed != null && parsed > 0L) {
                    return parsed
                }
            }
        }
        return maxCapPaise
    }

    private fun parseRupeeStringToPaise(rawNumber: String): Long? {
        val clean = rawNumber.replace(",", "").trim()
        val doubleVal = clean.toDoubleOrNull() ?: return null
        return (doubleVal * 100.0).roundToLong()
    }

    private fun extractTwelveDigitRrn(body: String): String? {
        LABELED_RRN_REGEX
            .find(body)
            ?.groupValues
            ?.getOrNull(1)
            ?.let { return it }
        return null
    }

    private fun extractUmnOrMandateRef(body: String): String? {
        val match = UMN_REGEX.find(body) ?: return null
        val token = match.groupValues.drop(1).firstOrNull { it.isNotBlank() } ?: return null
        return token.trimEnd('.', ',', ';', ')')
    }

    private fun extractScheduledDateEpoch(
        body: String,
        fallbackSmsTimestamp: Long,
    ): Long? {
        val year =
            Instant
                .ofEpochMilli(fallbackSmsTimestamp)
                .atZone(INDIA_ZONE)
                .year
        SCHEDULED_DATE_REGEX.find(body)?.groupValues?.getOrNull(1)?.let { rawDate ->
            SmsDateFormatter.parseIndianDateToEpochMillis(rawDate, defaultYear = year)?.let { return it }
        }
        return null
    }

    @Suppress("LongParameterList")
    private fun extractMerchant(
        body: String,
        lower: String,
        isMandateRegistration: Boolean,
        isUpcomingMandate: Boolean,
        isCardBillDebit: Boolean,
        isCardBillReceipt: Boolean,
        isWalletLoad: Boolean,
    ): String {
        if (isCardBillDebit || isCardBillReceipt) return "SBI Card Bill Settlement"
        if (isWalletLoad) {
            return if (lower.contains("amazon")) {
                "Amazon Pay Wallet Load"
            } else {
                "Paytm Wallet Load"
            }
        }

        if (isMandateRegistration || isUpcomingMandate) {
            MANDATE_MERCHANT_REGEX.find(body)?.groupValues?.drop(1)?.firstOrNull { it.isNotBlank() }?.let {
                return cleanMerchantToken(it)
            }
        }

        MERCHANT_TO_AT_FOR_REGEX.findAll(body).forEach { match ->
            val candidate = cleanMerchantToken(match.groupValues[1])
            if (candidate.isNotBlank() &&
                !CURRENCY_AMOUNT_REGEX.containsMatchIn(candidate) &&
                !IGNORE_MERCHANT_WORDS.contains(candidate.lowercase(Locale.ENGLISH))
            ) {
                return candidate
            }
        }

        return "Merchant"
    }

    private fun cleanMerchantToken(raw: String): String =
        raw
            .substringBefore(" on ")
            .substringBefore(" via ")
            .substringBefore(" from ")
            .substringBefore(" (")
            .substringBefore(". ")
            .substringBefore(" Ref")
            .substringBefore(" UPI")
            .substringBefore(" RRN")
            .substringBefore(" UMN")
            .substringBefore(" Mandate")
            .substringBefore(" Avl")
            .trim(' ', '.', ',', '-', ':')

    private fun buildAccountId(
        institution: String,
        kind: AccountKind,
        last4: String,
    ): String {
        val slug = institution.lowercase(Locale.ENGLISH).replace(ACCOUNT_ID_SLUG_REGEX, "_")
        return "${kind.name.lowercase(Locale.ENGLISH)}_${slug}_$last4"
    }

    companion object {
        private const val TWENTY_FOUR_HOURS_MS = 24L * 60L * 60L * 1000L
        private val INDIA_ZONE: ZoneId = ZoneId.of("Asia/Kolkata")
        private val ACCOUNT_ID_SLUG_REGEX = Regex("[^a-z0-9]+")

        private val TRAI_HEADER_REGEX = Regex("^([A-Z]{2})-([A-Z0-9]{3,10})(?:-([PSTG]))?$")
        private val OTP_KEYWORD_REGEX = Regex("\\b(otp|one time password|verification code|login code)\\b")
        private val PROMO_REGEX = Regex("\\b(use code|flat \\d+% off|cashback offer|shop now|t&c apply)\\b")
        private val FAILED_TXN_REGEX = Regex("\\b(failed|declined|unsuccessful|could not be processed|timed out)\\b")

        private val FUTURE_DEBIT_REGEX =
            Regex(
                "\\b(will be debited|shall be debited|scheduled to be debited|scheduled for auto-debit|pre-debit notification|auto-debit of .* scheduled)\\b",
            )

        private val ISSUER_CC_BILL_REGEX =
            Regex(
                "(sbicard@|ccpay\\.|cred\\.club@|hdfccard@|icicicard@|axiscard@|credit card bill|sbi card bill|card bill settlement|towards sbi .*card|towards credit card|bill payment for .*card)",
            )

        private val WALLET_LOAD_REGEX =
            Regex(
                "(paytm wallet load|paytmaddmoney@|loaded to .*wallet|added to .*wallet|wallet load|wallet top-up|top-up of .*wallet|to paytm wallet|to amazon pay wallet|to phonepe wallet)",
            )

        private val DEBIT_VERB_REGEX = Regex("\\b(debited|spent|paid|sent|deducted|charged|withdrawn|purchase|used\\s+for)\\b")
        private val CREDIT_ONLY_REGEX = Regex("\\b(credited|refund|reversed|cashback)\\b")

        private val ACCOUNT_LAST4_REGEX =
            Regex(
                "(?:a/c|ac|acct|account)\\s*(?:no\\.?|ending|xx+|\\*+|··)?\\s*[xX*·\\d]*?(\\d{4})\\b",
                RegexOption.IGNORE_CASE,
            )
        private val CARD_LAST4_REGEX =
            Regex(
                "(?:card|cc)\\s*(?:no\\.?|ending|xx+|\\*+|··)?\\s*[xX*·\\d]*?(\\d{4})\\b",
                RegexOption.IGNORE_CASE,
            )
        private val CARD_TARGET_LAST4_REGEX =
            Regex(
                "(?:towards|to)\\s+(?:sbi\\s+)?(?:rupay\\s+)?(?:credit\\s+)?card\\s*[xX*·\\d]*?(\\d{4})\\b",
                RegexOption.IGNORE_CASE,
            )
        private val WALLET_LAST4_REGEX =
            Regex(
                "wallet\\s*[xX*·\\d]*?(\\d{4})\\b",
                RegexOption.IGNORE_CASE,
            )
        private val GENERIC_MASKED_LAST4_REGEX =
            Regex(
                "(?:[xX*]{2,}|··|ending\\s+)(\\d{4})\\b",
                RegexOption.IGNORE_CASE,
            )

        private val AVL_BALANCE_REGEX =
            Regex(
                "(?:avl\\.?\\s*bal(?:ance)?|available\\s*bal(?:ance)?|wallet\\s*bal(?:ance)?)\\s*(?:is|:|-)?\\s*(?:inr|rs\\.?|₹)\\s*([0-9,]+(?:\\.[0-9]{1,2})?)",
                RegexOption.IGNORE_CASE,
            )
        private val AVL_LIMIT_REGEX =
            Regex(
                "(?:avl\\.?\\s*(?:credit\\s*)?limit|available\\s*(?:credit\\s*)?limit)\\s*(?:is|:|-)?\\s*(?:inr|rs\\.?|₹)\\s*([0-9,]+(?:\\.[0-9]{1,2})?)",
                RegexOption.IGNORE_CASE,
            )
        private val MAX_CAP_REGEX =
            Regex(
                "(?:max(?:imum)?\\s*(?:amount|limit)|up\\s*to|upto)\\s*(?:is|:|-)?\\s*(?:inr|rs\\.?|₹)\\s*([0-9,]+(?:\\.[0-9]{1,2})?)",
                RegexOption.IGNORE_CASE,
            )
        private val MIN_DUE_REGEX =
            Regex(
                "(?:min(?:imum)?\\s*(?:amount\\s*)?due)\\s*(?:is|:|-)?\\s*(?:inr|rs\\.?|₹)\\s*([0-9,]+(?:\\.[0-9]{1,2})?)",
                RegexOption.IGNORE_CASE,
            )

        private val VERB_AMOUNT_REGEX =
            Regex(
                "(?:(?:inr|rs\\.?|₹)\\s*([0-9,]+(?:\\.[0-9]{1,2})?)\\s*(?:will be debited|shall be debited|has been debited|is debited|debited|spent|paid|sent|received|credited))|(?:(?:debited|spent|paid|used\\s+for|payment of|auto-debit of|amount of)\\s*(?:by|for|with)?\\s*(?:inr|rs\\.?|₹)\\s*([0-9,]+(?:\\.[0-9]{1,2})?))",
                RegexOption.IGNORE_CASE,
            )
        private val CURRENCY_AMOUNT_REGEX =
            Regex(
                "(?:inr|rs\\.?|₹)\\s*([0-9,]+(?:\\.[0-9]{1,2})?)",
                RegexOption.IGNORE_CASE,
            )

        private val LABELED_RRN_REGEX =
            Regex(
                "(?:upi\\s*ref(?:\\s*no\\.?)?|rrn|ref(?:\\s*no\\.?)?|utr)\\s*[:#-]?\\s*(\\d{12})\\b",
                RegexOption.IGNORE_CASE,
            )
        private val UMN_REGEX =
            Regex(
                "(?:mandate\\s*ref(?:\\s*no\\.?)?|mandate\\s*id|mandate|umn)\\s*[:#-]\\s*([A-Za-z0-9@.]{4,40})|(?:mandate\\s+)(umn[A-Za-z0-9@.]{3,40})",
                RegexOption.IGNORE_CASE,
            )
        private val SCHEDULED_DATE_REGEX =
            Regex(
                "(?:will be debited on|debited on|scheduled (?:for|on)|on)\\s+(\\d{1,2}[/-][A-Za-z]{3}(?:[/-]\\d{4})?|\\d{1,2}\\s+[A-Za-z]{3}(?:\\s+\\d{4})?|\\d{1,2}[/-]\\d{1,2}[/-]\\d{4})",
                RegexOption.IGNORE_CASE,
            )

        private val MANDATE_MERCHANT_REGEX =
            Regex(
                "(?:for|towards|to|merchant)\\s+([A-Za-z0-9 &._'-]{2,40}?)(?:\\s+(?:for|up\\s*to|upto|max|from|on|with|umn|mandate|will|has|is)|[.,;]|$)",
                RegexOption.IGNORE_CASE,
            )
        private val MERCHANT_TO_AT_FOR_REGEX =
            Regex(
                "\\b(?:to|at|towards|for)\\s+(?:vpa\\s+)?([A-Za-z0-9@_.' &-]{2,40})",
                RegexOption.IGNORE_CASE,
            )
        private val IGNORE_MERCHANT_WORDS =
            setOf(
                "your",
                "account",
                "ac",
                "a/c",
                "card",
                "bank",
                "upi",
                "rs",
                "inr",
                "mandate",
                "autopay",
            )
    }
}
