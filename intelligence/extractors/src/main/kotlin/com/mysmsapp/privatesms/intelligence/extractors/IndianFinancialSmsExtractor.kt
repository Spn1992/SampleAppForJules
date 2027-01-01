package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.common.MerchantNormalizer
import com.mysmsapp.privatesms.core.common.OtpCodeExtractor
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.common.SmsInlineQuoteParser
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.AccountMaskValidator
import com.mysmsapp.privatesms.core.model.ExtractionMatchSource
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.SmsExtractionDiagnostic
import com.mysmsapp.privatesms.core.model.SmsExtractionRejectionReason
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.model.VerifiedAnchorType
import com.mysmsapp.privatesms.intelligence.rules.CompiledRulePack
import com.mysmsapp.privatesms.intelligence.rules.FailedTransactionGuardPolicy
import com.mysmsapp.privatesms.intelligence.rules.RulePackLoader
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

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
@Suppress("TooManyFunctions", "LargeClass")
class IndianFinancialSmsExtractor(
    private val rulePack: CompiledRulePack = RulePackLoader.loadDefault(),
) {
    private val normalizedMerchantCache = ConcurrentHashMap<String, String>()
    private val displayTitleCache = ConcurrentHashMap<String, String>()
    private val institutionSlugCache = ConcurrentHashMap<String, String>()
    private val scheduledDateCache = ConcurrentHashMap<String, Long>()
    private val otpAnchorRegexes: List<Regex> =
        rulePack.compiledPositiveAnchors
            .filter { it.rule.anchorType == VerifiedAnchorType.OTP }
            .map { it.regex }

    internal val activeRulePack: CompiledRulePack
        get() = rulePack

    internal fun isPureOtpForCustomRule(
        body: String,
        lower: String,
    ): Boolean = isPureOtpMessage(body, lower, SIGNAL_SCANNER.scanMask(lower))

    internal fun extractPrimaryLast4ForCustomRule(
        lower: String,
        kind: AccountKind,
    ): String? = extractPrimaryLast4(lower, kind)

    /**
     * Structured diagnostic evaluation mode returning either a parsed [FinancialTransaction] or
     * a typed [SmsExtractionRejectionReason] alongside detected numeric candidates.
     *
     * Invoked only by the offline parser tester and uncaptured-sender scan, leaving the hot-path
     * [extract] call untouched and sub-millisecond.
     */
    fun evaluateDiagnostic(sms: PassbookSmsRecord): SmsExtractionDiagnostic {
        val header = parseTraiHeader(sms.senderAddress)
        val trimmedBody = SmsInlineQuoteParser.stripInlineQuotePrefix(sms.body).trim()
        val lowerBody = trimmedBody.lowercase(Locale.ENGLISH)
        return evaluateDiagnostic(
            sms = sms,
            header = header,
            trimmedBody = trimmedBody,
            lowerBody = lowerBody,
        )
    }

    @Suppress("ReturnCount", "CyclomaticComplexMethod", "LongMethod")
    internal fun evaluateDiagnostic(
        sms: PassbookSmsRecord,
        header: TraiSenderHeader,
        trimmedBody: String,
        lowerBody: String,
        customCurrencyTokens: List<String> = emptyList(),
    ): SmsExtractionDiagnostic {
        if (header.isPromotional) {
            return SmsExtractionDiagnostic(
                transaction = null,
                rejectionReason = SmsExtractionRejectionReason.TRAI_PROMOTIONAL_SUFFIX,
                matchSource = ExtractionMatchSource.NONE,
                numericCandidates = NumericCandidateScanner.scan(trimmedBody, customCurrencyTokens),
                traiPrincipalCode = header.principalCode,
            )
        }
        if (trimmedBody.isEmpty()) {
            return SmsExtractionDiagnostic(
                transaction = null,
                rejectionReason = SmsExtractionRejectionReason.EMPTY_BODY,
                matchSource = ExtractionMatchSource.NONE,
                traiPrincipalCode = header.principalCode,
            )
        }
        val numericCandidates = NumericCandidateScanner.scan(trimmedBody, customCurrencyTokens)
        if (!hasCurrencyToken(lowerBody)) {
            return SmsExtractionDiagnostic(
                transaction = null,
                rejectionReason = SmsExtractionRejectionReason.MISSING_CURRENCY_TOKEN,
                matchSource = ExtractionMatchSource.NONE,
                numericCandidates = numericCandidates,
                traiPrincipalCode = header.principalCode,
            )
        }
        val signalMask = SIGNAL_SCANNER.scanMask(lowerBody)
        if (isPureOtpMessage(trimmedBody, lowerBody, signalMask)) {
            return SmsExtractionDiagnostic(
                transaction = null,
                rejectionReason = SmsExtractionRejectionReason.OTP_CHALLENGE,
                matchSource = ExtractionMatchSource.NONE,
                numericCandidates = numericCandidates,
                traiPrincipalCode = header.principalCode,
            )
        }
        val hasDebitVerb = hasDebitVerb(lowerBody, signalMask)
        if (isPromotionalCopy(lowerBody, hasDebitVerb, signalMask)) {
            return SmsExtractionDiagnostic(
                transaction = null,
                rejectionReason = SmsExtractionRejectionReason.PROMOTIONAL_COPY,
                matchSource = ExtractionMatchSource.NONE,
                numericCandidates = numericCandidates,
                traiPrincipalCode = header.principalCode,
            )
        }
        val failedGuardVerdict = FailedTransactionGuardPolicy.evaluateLower(lowerBody, rulePack)
        if (failedGuardVerdict.shouldBlockAsFailed) {
            return SmsExtractionDiagnostic(
                transaction = null,
                rejectionReason = SmsExtractionRejectionReason.FAILED_TRANSACTION_GUARD,
                matchSource = ExtractionMatchSource.NONE,
                numericCandidates = numericCandidates,
                traiPrincipalCode = header.principalCode,
            )
        }
        val isCompletedRefundOrReversal =
            failedGuardVerdict.isReversalAfterFailure ||
                FailedTransactionGuardPolicy.hasCompletedRefundOrReversalSignal(lowerBody, rulePack)
        val isMandateRegistration = isMandateRegistrationAlert(signalMask)
        val isUpcomingMandate = !isMandateRegistration && isUpcomingMandateAlert(lowerBody, signalMask)
        val isCardBillReceipt =
            !isCompletedRefundOrReversal &&
                !isMandateRegistration &&
                !isUpcomingMandate &&
                isCreditCardBillReceipt(signalMask)
        val isCardBillDebit =
            !isCompletedRefundOrReversal &&
                !isMandateRegistration &&
                !isUpcomingMandate &&
                !isCardBillReceipt &&
                isCreditCardBillDebit(lowerBody, hasDebitVerb, signalMask)
        val isWalletLoad =
            !isCompletedRefundOrReversal &&
                !isMandateRegistration &&
                !isUpcomingMandate &&
                !isCardBillReceipt &&
                !isCardBillDebit &&
                isBankToWalletLoad(lowerBody, signalMask)
        val isRuPayCardUpi =
            !isCompletedRefundOrReversal &&
                !isMandateRegistration &&
                !isUpcomingMandate &&
                !isCardBillReceipt &&
                !isCardBillDebit &&
                !isWalletLoad &&
                isRuPayCreditCardUpiAlert(signalMask)
        val isSpecializedState =
            isMandateRegistration ||
                isUpcomingMandate ||
                isCardBillReceipt ||
                isCardBillDebit ||
                isWalletLoad ||
                isRuPayCardUpi
        val hasCreditOnly =
            if (!isSpecializedState) isCompletedRefundOrReversal || hasCreditOnlyVerb(signalMask) else false
        if (!isSpecializedState && !hasDebitVerb && !hasCreditOnly) {
            return SmsExtractionDiagnostic(
                transaction = null,
                rejectionReason = SmsExtractionRejectionReason.MISSING_DEBIT_OR_CREDIT_VERB,
                matchSource = ExtractionMatchSource.NONE,
                numericCandidates = numericCandidates,
                traiPrincipalCode = header.principalCode,
            )
        }
        val extracted =
            extract(
                sms = sms,
                header = header,
                trimmedBody = trimmedBody,
                lowerBody = lowerBody,
            )
        return if (extracted != null) {
            SmsExtractionDiagnostic(
                transaction = extracted,
                rejectionReason = null,
                matchSource = ExtractionMatchSource.BUILT_IN,
                numericCandidates = numericCandidates,
                traiPrincipalCode = header.principalCode,
            )
        } else {
            SmsExtractionDiagnostic(
                transaction = null,
                rejectionReason = SmsExtractionRejectionReason.MISSING_PRIMARY_AMOUNT,
                matchSource = ExtractionMatchSource.NONE,
                numericCandidates = numericCandidates,
                traiPrincipalCode = header.principalCode,
            )
        }
    }

    private data class LabeledMoneyMatch(
        val paise: Long,
        val range: IntRange,
        val currencyCode: String,
    ) {
        val inrPaiseOrNull: Long?
            get() =
                if (currencyCode.equals(FinancialTransaction.DEFAULT_CURRENCY_CODE, ignoreCase = true)) {
                    paise
                } else {
                    null
                }
    }

    fun parseTraiHeader(rawSender: String): TraiSenderHeader {
        val cleaned = rawSender.trim().uppercase(Locale.ENGLISH)
        val fallback = TraiSenderHeader(dltPrefix = null, principalCode = cleaned, categorySuffix = null)
        val len = cleaned.length
        if (len < 6 || !hasDltOperatorPrefix(cleaned)) return fallback

        val hasSuffix = len >= 8 && cleaned[len - 2] == '-' && isTraiCategorySuffix(cleaned[len - 1])
        val principalEnd = if (hasSuffix) len - 2 else len
        if (principalEnd - 3 !in 3..10 || !isUpperAlphaNumRange(cleaned, 3, principalEnd)) {
            return fallback
        }
        return TraiSenderHeader(
            dltPrefix = cleaned.substring(0, 2),
            principalCode = cleaned.substring(3, principalEnd),
            categorySuffix = if (hasSuffix) cleaned[len - 1] else null,
        )
    }

    private fun hasDltOperatorPrefix(cleaned: String): Boolean = cleaned[0] in 'A'..'Z' && cleaned[1] in 'A'..'Z' && cleaned[2] == '-'

    private fun isTraiCategorySuffix(c: Char): Boolean = c == 'P' || c == 'S' || c == 'T' || c == 'G'

    private fun isUpperAlphaNumRange(
        value: String,
        start: Int,
        end: Int,
    ): Boolean {
        for (i in start until end) {
            val c = value[i]
            if (c !in 'A'..'Z' && c !in '0'..'9') return false
        }
        return true
    }

    fun extract(sms: PassbookSmsRecord): FinancialTransaction? {
        val header = parseTraiHeader(sms.senderAddress)
        if (header.isPromotional) return null

        val body = SmsInlineQuoteParser.stripInlineQuotePrefix(sms.body).trim()
        if (body.isEmpty()) return null
        val lower = body.lowercase(Locale.ENGLISH)
        return extract(
            sms = sms,
            header = header,
            trimmedBody = body,
            lowerBody = lower,
        )
    }

    @Suppress("CyclomaticComplexMethod", "LongMethod")
    internal fun extract(
        sms: PassbookSmsRecord,
        header: TraiSenderHeader,
        trimmedBody: String,
        lowerBody: String,
        currencyTokenVerified: Boolean = false,
    ): FinancialTransaction? {
        if (header.isPromotional) return null
        if (trimmedBody.isEmpty()) return null
        val body = trimmedBody
        val lower = lowerBody

        // Fast-path exit: all primary amount / max-cap extractors require a supported currency token.
        if (!currencyTokenVerified && !hasCurrencyToken(lower)) return null

        val signalMask = SIGNAL_SCANNER.scanMask(lower)

        // Reject OTP challenges and promotional discount spam
        if (isPureOtpMessage(body, lower, signalMask)) return null
        val hasDebitVerb = hasDebitVerb(lower, signalMask)
        if (isPromotionalCopy(lower, hasDebitVerb, signalMask)) return null

        // Reject failed, declined, unsuccessful, rejected, or timed-out attempts (SPEC.md Section 4.6)
        // while allowing completed refund, reversal, and account credit alerts through.
        val failedGuardVerdict = FailedTransactionGuardPolicy.evaluateLower(lower, rulePack)
        if (failedGuardVerdict.shouldBlockAsFailed) return null

        val isCompletedRefundOrReversal =
            failedGuardVerdict.isReversalAfterFailure ||
                FailedTransactionGuardPolicy.hasCompletedRefundOrReversalSignal(lower, rulePack)

        val isMandateRegistration = isMandateRegistrationAlert(signalMask)
        val isUpcomingMandate = !isMandateRegistration && isUpcomingMandateAlert(lower, signalMask)
        val isCardBillReceipt =
            !isCompletedRefundOrReversal &&
                !isMandateRegistration &&
                !isUpcomingMandate &&
                isCreditCardBillReceipt(signalMask)
        val isCardBillDebit =
            !isCompletedRefundOrReversal &&
                !isMandateRegistration &&
                !isUpcomingMandate &&
                !isCardBillReceipt &&
                isCreditCardBillDebit(lower, hasDebitVerb, signalMask)
        val isWalletLoad =
            !isCompletedRefundOrReversal &&
                !isMandateRegistration &&
                !isUpcomingMandate &&
                !isCardBillReceipt &&
                !isCardBillDebit &&
                isBankToWalletLoad(lower, signalMask)
        val isRuPayCardUpi =
            !isCompletedRefundOrReversal &&
                !isMandateRegistration &&
                !isUpcomingMandate &&
                !isCardBillReceipt &&
                !isCardBillDebit &&
                !isWalletLoad &&
                isRuPayCreditCardUpiAlert(signalMask)

        val isSpecializedState =
            isMandateRegistration ||
                isUpcomingMandate ||
                isCardBillReceipt ||
                isCardBillDebit ||
                isWalletLoad ||
                isRuPayCardUpi
        val hasCreditOnly =
            if (!isSpecializedState) isCompletedRefundOrReversal || hasCreditOnlyVerb(signalMask) else false
        // Reject non-financial informational messages that lack any debit/credit/mandate signal early
        if (!isSpecializedState && !hasDebitVerb && !hasCreditOnly) return null

        val isStandardCreditCard = !isSpecializedState && isCreditCardSpendAlert(signalMask)
        val isRuPayCard = isRuPayCardUpi || hasSignal(signalMask, FLAG_RUPAY)
        val accountKind =
            when {
                isRuPayCardUpi -> AccountKind.RUPAY_CREDIT_CARD
                isCardBillReceipt || isStandardCreditCard ->
                    if (isRuPayCard) AccountKind.RUPAY_CREDIT_CARD else AccountKind.CREDIT_CARD
                !isWalletLoad && isWalletSpendOnly(signalMask) -> AccountKind.WALLET
                else -> AccountKind.BANK_ACCOUNT
            }

        val institution = IndianInstitutionResolver.resolveInstitution(header, lower, accountKind, isRuPayCard)
        val last4 = extractPrimaryLast4(lower, accountKind) ?: defaultLast4ForAccountKind(accountKind)
        val counterpartyLast4 = if (isCardBillDebit) extractCounterpartyCardLast4(lower, last4) else null

        val balIdx = lower.indexOf("bal")
        val balanceMatch =
            if (balIdx >= 0) {
                extractLabeledMoneyWithRange(lower, AVL_BALANCE_REGEX, SmsFastTextScanners.findTokenWindowStart(lower, balIdx, 10))
            } else {
                null
            }
        val balanceAfterPaise = balanceMatch?.inrPaiseOrNull
        val limitIdx = lower.indexOf("limit")
        val limitMatch =
            if (limitIdx >= 0) {
                extractLabeledMoneyWithRange(lower, AVL_LIMIT_REGEX, SmsFastTextScanners.findTokenWindowStart(lower, limitIdx, 20))
            } else {
                null
            }
        val limitAfterPaise = limitMatch?.inrPaiseOrNull
        val totalLimitMatch =
            if (limitIdx >= 0) {
                extractTotalCreditLimitMatch(lower, limitMatch)
            } else {
                null
            }
        val totalLimitAfterPaise = totalLimitMatch?.inrPaiseOrNull
        val maxCapPaise =
            if (lower.contains("max") || SmsFastTextScanners.containsUpToToken(lower)) {
                extractLabeledMoneyPaise(lower, MAX_CAP_REGEX)
            } else {
                null
            }
        val primaryAmount =
            extractPrimaryTransactionAmount(lower, maxCapPaise, balanceMatch, limitMatch, totalLimitMatch)
                ?: return null
        val primaryAmountPaise = primaryAmount.amountMinorUnits
        val currencyCode = primaryAmount.currencyCode

        if (primaryAmountPaise <= 0L) return null

        val rrn = extractTwelveDigitRrn(lower)
        val umn = extractUmnOrMandateRef(body, lower)
        val scheduledEpoch =
            if (isUpcomingMandate) {
                extractScheduledDateEpoch(body, lower, sms.timestampEpochMillis)
                    ?: (sms.timestampEpochMillis + TWENTY_FOUR_HOURS_MS)
            } else {
                null
            }

        val cardBillIssuer =
            when {
                isCardBillDebit -> IndianInstitutionResolver.resolveCounterpartyCardIssuer(lower)
                isCardBillReceipt -> IndianInstitutionResolver.resolveCardReceiptIssuer(header, lower)
                else -> null
            }
        val walletLoadInstitution =
            if (isWalletLoad) {
                IndianInstitutionResolver.resolveWalletInstitution(header = null, lower = lower)
            } else {
                null
            }

        val rawMerchant =
            extractMerchant(
                body = body,
                lower = lower,
                isCompletedRefundOrReversal = isCompletedRefundOrReversal,
                isMandateRegistration = isMandateRegistration,
                isUpcomingMandate = isUpcomingMandate,
                isCardBillDebit = isCardBillDebit,
                isCardBillReceipt = isCardBillReceipt,
                isWalletLoad = isWalletLoad,
                cardBillIssuer = cardBillIssuer,
                walletLoadInstitution = walletLoadInstitution,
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
                val isCreditOnly = isCompletedRefundOrReversal || (hasCreditOnly && !hasDebitVerb)
                state = FinancialTransactionState.POSTED_EXPENSE
                mandateStatus = MandateLifecycleStatus.NONE
                direction = if (isCreditOnly) TransactionDirection.CREDIT else TransactionDirection.DEBIT
                paymentRail =
                    when {
                        accountKind == AccountKind.WALLET -> PaymentRail.WALLET
                        isStandardCreditCard -> PaymentRail.CARD
                        hasSignal(signalMask, FLAG_AUTOPAY) || umn != null -> PaymentRail.UPI_AUTOPAY
                        hasSignal(signalMask, FLAG_UPI) || rrn != null -> PaymentRail.UPI
                        hasSignal(signalMask, FLAG_IMPS) -> PaymentRail.IMPS
                        hasSignal(signalMask, FLAG_NEFT) -> PaymentRail.NEFT
                        else -> PaymentRail.CARD
                    }
            }
        }

        val accountId = buildAccountId(institution, accountKind, last4)
        val counterpartyAccountId =
            if (isCardBillDebit && counterpartyLast4 != null) {
                val isCounterpartyRuPay = hasSignal(signalMask, FLAG_RUPAY)
                val counterpartyCardInstitution =
                    IndianInstitutionResolver.formatCardInstitutionName(
                        issuer = cardBillIssuer,
                        isRuPay = isCounterpartyRuPay,
                    )
                val counterpartyKind =
                    if (isCounterpartyRuPay) AccountKind.RUPAY_CREDIT_CARD else AccountKind.CREDIT_CARD
                buildAccountId(counterpartyCardInstitution, counterpartyKind, counterpartyLast4)
            } else if (isWalletLoad) {
                val targetWallet = walletLoadInstitution ?: IndianInstitutionResolver.UNKNOWN_WALLET_LABEL
                buildAccountId(targetWallet, AccountKind.WALLET, UNKNOWN_LAST4)
            } else {
                null
            }

        val normalizedMerchant = normalizeMerchantCached(rawMerchant)
        val displayTitle =
            when {
                isCardBillDebit || isCardBillReceipt ->
                    IndianInstitutionResolver.formatCardBillSettlementTitle(cardBillIssuer)
                isWalletLoad -> "${walletLoadInstitution ?: IndianInstitutionResolver.UNKNOWN_WALLET_LABEL} Load"
                else -> toDisplayTitleCached(rawMerchant)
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
            merchantRaw = redactMerchantAccountRuns(rawMerchant),
            merchantNormalized = normalizedMerchant,
            merchantDisplayName = displayTitle,
            amountPaise = primaryAmountPaise,
            maxMandateCapPaise = maxCapPaise ?: if (isMandateRegistration) primaryAmountPaise else null,
            scheduledDebitEpochMillis = scheduledEpoch,
            occurredAtEpochMillis = sms.timestampEpochMillis,
            paymentRail = paymentRail,
            direction = direction,
            reportedBalanceAfterPaise = if (!accountKind.isCreditCard) balanceAfterPaise else null,
            availableLimitAfterPaise = if (accountKind.isCreditCard) limitAfterPaise else null,
            currencyCode = currencyCode,
            totalLimitAfterPaise = if (accountKind.isCreditCard) totalLimitAfterPaise else null,
        )
    }

    private fun hasCurrencyToken(lower: String): Boolean = SmsFastTextScanners.hasSupportedCurrencyToken(lower)

    private fun hasSignal(
        signalMask: Long,
        flag: Long,
    ): Boolean = (signalMask and flag) != 0L

    private fun hasDebitVerb(
        lower: String,
        signalMask: Long,
    ): Boolean =
        hasSignal(signalMask, FLAG_DEBIT_WORD) ||
            (hasSignal(signalMask, FLAG_USED_WORD) && SmsFastTextScanners.containsUsedForPhrase(lower))

    private fun hasCreditOnlyVerb(signalMask: Long): Boolean = hasSignal(signalMask, FLAG_CREDIT_ONLY_WORD)

    private fun isPureOtpMessage(
        body: String,
        lower: String,
        signalMask: Long,
    ): Boolean {
        if (!hasSignal(signalMask, FLAG_OTP_KEYWORD)) return false
        val matchesOtpAnchor = otpAnchorRegexes.any { it.containsMatchIn(lower) }
        if (!matchesOtpAnchor || !OtpCodeExtractor.isOtpMessage(body)) return false
        val hasMandateOrReceipt =
            isMandateRegistrationAlert(signalMask) ||
                isUpcomingMandateAlert(lower, signalMask) ||
                isCreditCardBillReceipt(signalMask)
        return !hasMandateOrReceipt
    }

    private fun isPromotionalCopy(
        lower: String,
        hasDebitVerb: Boolean,
        signalMask: Long,
    ): Boolean {
        if (hasDebitVerb || hasSignal(signalMask, FLAG_MANDATE)) return false
        return hasSignal(signalMask, FLAG_MAYBE_PROMO) && PROMO_REGEX.containsMatchIn(lower)
    }

    private fun isMandateRegistrationAlert(signalMask: Long): Boolean {
        val hasMandateToken = hasSignal(signalMask, FLAG_MANDATE or FLAG_AUTOPAY or FLAG_MANDATE_OTHER_TOKEN)
        val hasRegistrationSignal =
            hasSignal(signalMask, FLAG_MANDATE_REG_DIRECT) ||
                (hasSignal(signalMask, FLAG_AUTOPAY_MANDATE) && hasSignal(signalMask, FLAG_MANDATE_STATUS_WORD))
        val hasActualDebit =
            hasSignal(signalMask, FLAG_WILL_BE_DEBITED) ||
                (hasSignal(signalMask, FLAG_DEBITED_SUBSTR) && !hasSignal(signalMask, FLAG_NOT_DEBITED))
        return hasMandateToken && hasRegistrationSignal && !hasActualDebit
    }

    private fun isUpcomingMandateAlert(
        lower: String,
        signalMask: Long,
    ): Boolean =
        hasSignal(signalMask, FLAG_WILL_BE_DEBITED or FLAG_OTHER_FUTURE_DEBIT) &&
            FUTURE_DEBIT_REGEX.containsMatchIn(lower)

    private fun isRuPayCreditCardUpiAlert(signalMask: Long): Boolean {
        if (hasSignal(signalMask, FLAG_PAYMENT) && hasSignal(signalMask, FLAG_RECEIVED)) return false
        val hasUpi = hasSignal(signalMask, FLAG_UPI)
        val mentionsRuPayCard =
            hasSignal(signalMask, FLAG_RUPAY_CREDIT_CARD or FLAG_RUPAY_CARD) ||
                (hasUpi && hasSignal(signalMask, FLAG_RUPAY))
        val mentionsCreditCardOnUpi =
            hasUpi && hasSignal(signalMask, FLAG_CREDIT_CARD or FLAG_AVL_LIMIT_SIGNAL)
        return mentionsRuPayCard || mentionsCreditCardOnUpi
    }

    private fun isCreditCardSpendAlert(signalMask: Long): Boolean {
        if (hasSignal(signalMask, FLAG_DEBIT_OR_ATM_CARD)) return false
        return hasSignal(
            signalMask,
            FLAG_CREDIT_CARD or FLAG_RUPAY_CARD or FLAG_SBI_CARD or FLAG_OTHER_CREDIT_CARD_BRAND,
        ) ||
            (hasAvlLimitSignal(signalMask) && hasSignal(signalMask, FLAG_CARD or FLAG_CC_SPACE))
    }

    private fun hasAvlLimitSignal(signalMask: Long): Boolean = hasSignal(signalMask, FLAG_AVL_LIMIT_SIGNAL)

    private fun isCreditCardBillReceipt(signalMask: Long): Boolean {
        val mentionsCard = hasSignal(signalMask, FLAG_CREDIT_CARD or FLAG_RUPAY_CARD or FLAG_SBI_CARD)
        val mentionsReceipt =
            (hasSignal(signalMask, FLAG_PAYMENT) && hasSignal(signalMask, FLAG_RECEIVED)) ||
                hasSignal(signalMask, FLAG_CC_BILL_RECEIPT_PHRASE)
        return mentionsCard && mentionsReceipt
    }

    private fun isCreditCardBillDebit(
        lower: String,
        hasDebitVerb: Boolean,
        signalMask: Long,
    ): Boolean {
        if (!hasDebitVerb && !hasSignal(signalMask, FLAG_PAID_SUBSTR or FLAG_SENT_SUBSTR)) return false
        if (!hasSignal(signalMask, FLAG_BILL_SIGNAL_OTHER or FLAG_CCPAY_DOT)) return false
        val maybeCardBill = hasSignal(signalMask, FLAG_CARD or FLAG_CCPAY_DOT or FLAG_CRED_CLUB_AT)
        return maybeCardBill && ISSUER_CC_BILL_REGEX.containsMatchIn(lower)
    }

    private fun isBankToWalletLoad(
        lower: String,
        signalMask: Long,
    ): Boolean {
        if (!hasSignal(signalMask, FLAG_WALLET_LOAD_SIGNAL or FLAG_PAYTM_ADD_MONEY)) return false
        val maybeWalletLoad = hasSignal(signalMask, FLAG_WALLET or FLAG_PAYTM_ADD_MONEY)
        return maybeWalletLoad && WALLET_LOAD_REGEX.containsMatchIn(lower)
    }

    private fun isWalletSpendOnly(signalMask: Long): Boolean =
        hasSignal(signalMask, FLAG_WALLET or FLAG_AMAZON_PAY_BALANCE) &&
            hasSignal(signalMask, FLAG_PAID_SUBSTR or FLAG_DEBITED_SUBSTR or FLAG_SPENT_SUBSTR)

    private fun extractPrimaryLast4(
        lower: String,
        kind: AccountKind,
    ): String? {
        val specificStart =
            when (kind) {
                AccountKind.CREDIT_CARD,
                AccountKind.RUPAY_CREDIT_CARD,
                -> SmsFastTextScanners.minPositiveIndex(lower.indexOf("card"), lower.indexOf("cc"))
                AccountKind.WALLET -> lower.indexOf("wallet")
                AccountKind.BANK_ACCOUNT -> SmsFastTextScanners.minPositiveIndex(lower.indexOf("a/c"), lower.indexOf("ac"))
            }
        if (specificStart >= 0) {
            val specificRegex =
                when (kind) {
                    AccountKind.CREDIT_CARD,
                    AccountKind.RUPAY_CREDIT_CARD,
                    -> CARD_LAST4_REGEX
                    AccountKind.WALLET -> WALLET_LAST4_REGEX
                    AccountKind.BANK_ACCOUNT -> ACCOUNT_LAST4_REGEX
                }
            specificRegex.find(lower, specificStart)?.groups?.get(1)?.value?.let { token ->
                return safeLast4(token)
            }
        }
        if (hasGenericMaskedGuard(lower)) {
            GENERIC_MASKED_LAST4_REGEX.find(lower)?.groups?.get(1)?.value?.let { token ->
                return safeLast4(token)
            }
        }
        return null
    }

    private fun extractCounterpartyCardLast4(
        lower: String,
        primaryLast4: String,
    ): String? {
        if (lower.contains("card") && lower.contains("to")) {
            CARD_TARGET_LAST4_REGEX.findAll(lower).forEach { m ->
                val token = m.groups[1]?.value ?: return@forEach
                val candidate = safeLast4(token)
                if (candidate != primaryLast4) return candidate
            }
        }
        if (hasGenericMaskedGuard(lower)) {
            GENERIC_MASKED_LAST4_REGEX.findAll(lower).forEach { m ->
                val token = m.groups[1]?.value ?: return@forEach
                val candidate = safeLast4(token)
                if (candidate != primaryLast4) return candidate
            }
        }
        return null
    }

    private fun safeLast4(token: String): String = if (isFourAsciiDigits(token)) token else AccountMaskValidator.extractSafeLast4(token)

    private fun isFourAsciiDigits(value: String): Boolean =
        value.length == 4 &&
            value[0] in '0'..'9' &&
            value[1] in '0'..'9' &&
            value[2] in '0'..'9' &&
            value[3] in '0'..'9'

    private fun hasGenericMaskedGuard(lower: String): Boolean =
        'x' in lower || '*' in lower || lower.contains("··") || lower.contains("ending")

    private fun defaultLast4ForAccountKind(kind: AccountKind): String =
        when (kind) {
            AccountKind.WALLET,
            AccountKind.CREDIT_CARD,
            AccountKind.RUPAY_CREDIT_CARD,
            AccountKind.BANK_ACCOUNT,
            -> UNKNOWN_LAST4
        }

    private fun extractLabeledMoneyPaise(
        body: String,
        regex: Regex,
    ): Long? {
        val match = regex.find(body) ?: return null
        val currencyToken = match.groups[1]?.value ?: return null
        val numericText = match.groups[2]?.value ?: return null
        val currencyCode = SmsFastTextScanners.normalizeCurrencyToken(currencyToken)
        return SmsFastTextScanners.parseAmountToMinorUnits(numericText, currencyCode)
    }

    private fun extractLabeledMoneyWithRange(
        body: String,
        regex: Regex,
        startIndex: Int = 0,
    ): LabeledMoneyMatch? {
        val match = regex.find(body, startIndex) ?: return null
        val currencyToken = match.groups[1]?.value ?: return null
        val numericText = match.groups[2]?.value ?: return null
        val currencyCode = SmsFastTextScanners.normalizeCurrencyToken(currencyToken)
        val paise = SmsFastTextScanners.parseAmountToMinorUnits(numericText, currencyCode) ?: return null
        return LabeledMoneyMatch(paise = paise, range = match.range, currencyCode = currencyCode)
    }

    private fun extractTotalCreditLimitMatch(
        lower: String,
        avlLimitMatch: LabeledMoneyMatch?,
    ): LabeledMoneyMatch? {
        for (match in TOTAL_LIMIT_REGEX.findAll(lower)) {
            if (avlLimitMatch != null &&
                match.range.first <= avlLimitMatch.range.last &&
                match.range.last >= avlLimitMatch.range.first
            ) {
                continue
            }
            val currencyToken = match.groups[1]?.value ?: continue
            val numericText = match.groups[2]?.value ?: continue
            val currencyCode = SmsFastTextScanners.normalizeCurrencyToken(currencyToken)
            val paise = SmsFastTextScanners.parseAmountToMinorUnits(numericText, currencyCode) ?: continue
            if (paise > 0L) {
                return LabeledMoneyMatch(paise = paise, range = match.range, currencyCode = currencyCode)
            }
        }
        return null
    }

    private fun extractPrimaryTransactionAmount(
        lower: String,
        maxCapPaise: Long?,
        balanceMatch: LabeledMoneyMatch?,
        limitMatch: LabeledMoneyMatch?,
        totalLimitMatch: LabeledMoneyMatch? = null,
    ): CurrencyAmountMatch? {
        extractVerbAdjacentCurrencyAmount(lower)?.let { return it }

        val excludedRanges = collectExcludedAmountRanges(lower, balanceMatch, limitMatch, totalLimitMatch)
        for (match in CURRENCY_AMOUNT_REGEX.findAll(lower)) {
            val overlapsExcluded = excludedRanges.any { match.range.first >= it.first && match.range.last <= it.last }
            if (!overlapsExcluded) {
                val currToken = match.groups[1]?.value ?: continue
                val amtToken = match.groups[2]?.value ?: continue
                val code = SmsFastTextScanners.normalizeCurrencyToken(currToken)
                val parsed = SmsFastTextScanners.parseAmountToMinorUnits(amtToken, code)
                if (parsed != null && parsed > 0L) {
                    return CurrencyAmountMatch(currencyCode = code, amountMinorUnits = parsed)
                }
            }
        }
        return maxCapPaise?.let {
            CurrencyAmountMatch(
                currencyCode = FinancialTransaction.DEFAULT_CURRENCY_CODE,
                amountMinorUnits = it,
            )
        }
    }

    private fun extractVerbAdjacentCurrencyAmount(lower: String): CurrencyAmountMatch? {
        if (!hasVerbAmountSignal(lower)) return null
        SmsFastTextScanners.extractFastVerbAdjacentCurrencyAmount(lower)?.let { return it }
        val match = VERB_AMOUNT_REGEX.find(lower) ?: return null
        val currToken = match.groups[1]?.value ?: match.groups[3]?.value ?: return null
        val amtToken = match.groups[2]?.value ?: match.groups[4]?.value ?: return null
        val code = SmsFastTextScanners.normalizeCurrencyToken(currToken)
        val amount = SmsFastTextScanners.parseAmountToMinorUnits(amtToken, code) ?: return null
        return CurrencyAmountMatch(currencyCode = code, amountMinorUnits = amount)
    }

    private fun hasVerbAmountSignal(lower: String): Boolean {
        for (signal in VERB_AMOUNT_SIGNALS) {
            if (lower.contains(signal)) return true
        }
        return false
    }

    private fun collectExcludedAmountRanges(
        lower: String,
        balanceMatch: LabeledMoneyMatch?,
        limitMatch: LabeledMoneyMatch?,
        totalLimitMatch: LabeledMoneyMatch? = null,
    ): List<IntRange> =
        buildList {
            if (balanceMatch != null) {
                add(balanceMatch.range)
                val nextStart = balanceMatch.range.last + 1
                if (nextStart < lower.length && lower.indexOf("bal", nextStart) >= 0) {
                    AVL_BALANCE_REGEX.findAll(lower, nextStart).forEach { add(it.range) }
                }
            }
            if (limitMatch != null) {
                add(limitMatch.range)
                val nextStart = limitMatch.range.last + 1
                if (nextStart < lower.length && lower.indexOf("limit", nextStart) >= 0) {
                    AVL_LIMIT_REGEX.findAll(lower, nextStart).forEach { add(it.range) }
                }
            }
            if (totalLimitMatch != null) {
                add(totalLimitMatch.range)
            }
            if (lower.contains("due")) {
                MIN_DUE_REGEX.findAll(lower).forEach { add(it.range) }
            }
        }

    private fun extractTwelveDigitRrn(lower: String): String? = ReferenceCodeExtractor.extractTwelveDigitRrnFromLower(lower)

    private fun extractUmnOrMandateRef(
        body: String,
        lower: String,
    ): String? {
        if (!lower.contains("umn") && !lower.contains("mandate")) return null
        val token =
            if (lower.length == body.length) {
                val match = UMN_LOWER_REGEX.find(lower) ?: return null
                val group = match.groups[1] ?: match.groups[2] ?: return null
                body.substring(group.range.first, group.range.last + 1)
            } else {
                val match = UMN_REGEX.find(body) ?: return null
                match.groups[1]?.value ?: match.groups[2]?.value ?: return null
            }
        return token.trimEnd('.', ',', ';', ')')
    }

    private fun extractScheduledDateEpoch(
        body: String,
        lower: String,
        fallbackSmsTimestamp: Long,
    ): Long? {
        val rawDate =
            if (lower.length == body.length) {
                val group = SCHEDULED_DATE_LOWER_REGEX.find(lower)?.groups?.get(1)
                group?.let { body.substring(it.range.first, it.range.last + 1) }
            } else {
                SCHEDULED_DATE_REGEX
                    .find(body)
                    ?.groups
                    ?.get(1)
                    ?.value
            }
        if (rawDate != null) {
            val receiptDate =
                Instant
                    .ofEpochMilli(fallbackSmsTimestamp)
                    .atZone(INDIA_ZONE)
                    .toLocalDate()
            val cacheKey = "$rawDate|$receiptDate"
            scheduledDateCache[cacheKey]?.let { return it }
            SmsDateFormatter
                .parseIndianDateToEpochMillis(
                    dateToken = rawDate,
                    defaultYear = receiptDate.year,
                    referenceEpochMillis = fallbackSmsTimestamp,
                )?.let { epoch ->
                    if (scheduledDateCache.size < MAX_MERCHANT_CACHE_ENTRIES) {
                        scheduledDateCache.putIfAbsent(cacheKey, epoch)
                    }
                    return epoch
                }
        }
        return null
    }

    @Suppress("LongParameterList")
    private fun extractMerchant(
        body: String,
        lower: String,
        isCompletedRefundOrReversal: Boolean,
        isMandateRegistration: Boolean,
        isUpcomingMandate: Boolean,
        isCardBillDebit: Boolean,
        isCardBillReceipt: Boolean,
        isWalletLoad: Boolean,
        cardBillIssuer: String?,
        walletLoadInstitution: String?,
    ): String {
        if (isCardBillDebit || isCardBillReceipt) {
            return IndianInstitutionResolver.formatCardBillSettlementTitle(cardBillIssuer)
        }
        if (isWalletLoad) {
            return "${walletLoadInstitution ?: IndianInstitutionResolver.UNKNOWN_WALLET_LABEL} Load"
        }

        if (isMandateRegistration || isUpcomingMandate) {
            extractMandateMerchant(body, lower)?.let { return cleanMerchantToken(it) }
        }

        return extractBodyMerchant(body, lower, isCompletedRefundOrReversal) ?: "Merchant"
    }

    private fun extractBodyMerchant(
        body: String,
        lower: String,
        isCompletedRefundOrReversal: Boolean,
    ): String? {
        if (lower.contains("to") || lower.contains("at") || lower.contains("for")) {
            extractPrepositionMerchant(body, lower)?.let { return it }
        }
        if (isCompletedRefundOrReversal && lower.contains("from ")) {
            extractRefundFromMerchant(body, lower)?.let { return it }
        }
        return null
    }

    private fun extractMandateMerchant(
        body: String,
        lower: String,
    ): String? =
        if (lower.length == body.length) {
            MANDATE_MERCHANT_LOWER_REGEX
                .find(lower)
                ?.groups
                ?.get(1)
                ?.takeIf { it.value.isNotBlank() }
                ?.let { body.substring(it.range.first, it.range.last + 1) }
        } else {
            MANDATE_MERCHANT_REGEX
                .find(body)
                ?.groups
                ?.get(1)
                ?.value
                ?.takeIf { it.isNotBlank() }
        }

    private fun extractPrepositionMerchant(
        body: String,
        lower: String,
    ): String? {
        val matches =
            if (lower.length == body.length) {
                MERCHANT_TO_AT_FOR_LOWER_REGEX.findAll(lower)
            } else {
                MERCHANT_TO_AT_FOR_REGEX.findAll(body)
            }
        return selectFirstValidMerchantCandidate(body, lower.length == body.length, matches)
    }

    private fun extractRefundFromMerchant(
        body: String,
        lower: String,
    ): String? {
        val matches =
            if (lower.length == body.length) {
                MERCHANT_FROM_LOWER_REGEX.findAll(lower)
            } else {
                MERCHANT_FROM_REGEX.findAll(body)
            }
        return selectFirstValidMerchantCandidate(body, lower.length == body.length, matches)
    }

    private fun selectFirstValidMerchantCandidate(
        body: String,
        sliceFromBody: Boolean,
        matches: Sequence<MatchResult>,
    ): String? {
        for (match in matches) {
            val group = match.groups[1] ?: continue
            val rawSlice =
                if (sliceFromBody) {
                    body.substring(group.range.first, group.range.last + 1)
                } else {
                    group.value
                }
            val candidate = cleanMerchantToken(rawSlice)
            if (candidate.isBlank()) continue
            val candidateLower = candidate.lowercase(Locale.ENGLISH)
            val hasAmount = hasCurrencyToken(candidateLower) && CURRENCY_AMOUNT_REGEX.containsMatchIn(candidateLower)
            if (!hasAmount &&
                !IGNORE_MERCHANT_WORDS.contains(candidateLower) &&
                !isCardOrAccountDestinationPhrase(candidateLower)
            ) {
                return candidate
            }
        }
        return null
    }

    private fun isCardOrAccountDestinationPhrase(candidateLower: String): Boolean {
        val hasNamedCardOrAccount =
            candidateLower.contains("credit card") ||
                candidateLower.contains("debit card") ||
                candidateLower.contains("rupay card") ||
                candidateLower.contains("sbi card") ||
                candidateLower.contains("atm card") ||
                candidateLower.contains("a/c") ||
                candidateLower.contains("acct")
        if (hasNamedCardOrAccount) return true
        val hasYourAccountPhrase =
            candidateLower.startsWith("your ") &&
                (candidateLower.contains("card") || candidateLower.contains("account"))
        if (hasYourAccountPhrase) return true
        if (!containsAsciiDigit(candidateLower)) return false
        return CARD_LAST4_REGEX.containsMatchIn(candidateLower) ||
            ACCOUNT_LAST4_REGEX.containsMatchIn(candidateLower)
    }

    private fun containsAsciiDigit(text: String): Boolean {
        for (i in text.indices) {
            if (text[i] in '0'..'9') return true
        }
        return false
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
        val kindPrefix =
            when (kind) {
                AccountKind.BANK_ACCOUNT -> "bank_account_"
                AccountKind.CREDIT_CARD -> "credit_card_"
                AccountKind.RUPAY_CREDIT_CARD -> "rupay_credit_card_"
                AccountKind.WALLET -> "wallet_"
            }
        val slug = slugifyInstitutionCached(institution)
        return "$kindPrefix${slug}_$last4"
    }

    private fun slugifyInstitutionCached(institution: String): String {
        institutionSlugCache[institution]?.let { return it }
        val sb = StringBuilder(institution.length)
        var inNonAlnum = false
        for (i in institution.indices) {
            val raw = institution[i]
            val c = if (raw in 'A'..'Z') Char(raw.code + ASCII_CASE_DELTA) else raw.lowercaseChar()
            if ((c in 'a'..'z') || (c in '0'..'9')) {
                if (inNonAlnum) {
                    sb.append('_')
                    inNonAlnum = false
                }
                sb.append(c)
            } else {
                inNonAlnum = true
            }
        }
        if (inNonAlnum) {
            sb.append('_')
        }
        val slug = sb.toString()
        if (institutionSlugCache.size < MAX_MERCHANT_CACHE_ENTRIES) {
            institutionSlugCache.putIfAbsent(institution, slug)
        }
        return slug
    }

    private fun redactMerchantAccountRuns(rawMerchant: String): String {
        var digitRun = 0
        for (i in rawMerchant.indices) {
            if (rawMerchant[i] in '0'..'9') {
                digitRun++
                if (digitRun >= 6) return AccountMaskValidator.redactAccountRuns(rawMerchant)
            } else {
                digitRun = 0
            }
        }
        return rawMerchant
    }

    private fun normalizeMerchantCached(rawMerchant: String): String {
        normalizedMerchantCache[rawMerchant]?.let { return it }
        val normalized = MerchantNormalizer.normalize(rawMerchant)
        if (normalizedMerchantCache.size < MAX_MERCHANT_CACHE_ENTRIES) {
            normalizedMerchantCache.putIfAbsent(rawMerchant, normalized)
        }
        return normalized
    }

    private fun toDisplayTitleCached(rawMerchant: String): String {
        displayTitleCache[rawMerchant]?.let { return it }
        val title = MerchantNormalizer.toDisplayTitle(rawMerchant)
        if (displayTitleCache.size < MAX_MERCHANT_CACHE_ENTRIES) {
            displayTitleCache.putIfAbsent(rawMerchant, title)
        }
        return title
    }

    companion object {
        const val UNKNOWN_LAST4: String = "0000"
        private const val TWENTY_FOUR_HOURS_MS = 24L * 60L * 60L * 1000L
        private const val MAX_MERCHANT_CACHE_ENTRIES = 512
        private const val ASCII_CASE_DELTA = 32
        private val INDIA_ZONE: ZoneId = ZoneId.of("Asia/Kolkata")

        private const val BIT_DEBIT_WORD = 0
        private const val BIT_USED_WORD = 1
        private const val BIT_CREDIT_ONLY_WORD = 2
        private const val BIT_OTP_KEYWORD = 3
        private const val BIT_MANDATE = 4
        private const val BIT_MAYBE_PROMO = 5
        private const val BIT_AUTOPAY = 6
        private const val BIT_MANDATE_OTHER_TOKEN = 7
        private const val BIT_MANDATE_REG_DIRECT = 8
        private const val BIT_AUTOPAY_MANDATE = 9
        private const val BIT_MANDATE_STATUS_WORD = 10
        private const val BIT_WILL_BE_DEBITED = 11
        private const val BIT_DEBITED_SUBSTR = 12
        private const val BIT_NOT_DEBITED = 13
        private const val BIT_OTHER_FUTURE_DEBIT = 14
        private const val BIT_PAYMENT = 15
        private const val BIT_RECEIVED = 16
        private const val BIT_RUPAY_CREDIT_CARD = 17
        private const val BIT_RUPAY_CARD = 18
        private const val BIT_RUPAY = 19
        private const val BIT_UPI = 20
        private const val BIT_CREDIT_CARD = 21
        private const val BIT_AVL_LIMIT_SIGNAL = 22
        private const val BIT_DEBIT_OR_ATM_CARD = 23
        private const val BIT_SBI_CARD = 24
        private const val BIT_OTHER_CREDIT_CARD_BRAND = 25
        private const val BIT_CARD = 26
        private const val BIT_CC_SPACE = 27
        private const val BIT_CC_BILL_RECEIPT_PHRASE = 28
        private const val BIT_PAID_SUBSTR = 29
        private const val BIT_SENT_SUBSTR = 30
        private const val BIT_SPENT_SUBSTR = 31
        private const val BIT_BILL_SIGNAL_OTHER = 32
        private const val BIT_CCPAY_DOT = 33
        private const val BIT_CRED_CLUB_AT = 34
        private const val BIT_WALLET_LOAD_SIGNAL = 35
        private const val BIT_PAYTM_ADD_MONEY = 36
        private const val BIT_WALLET = 37
        private const val BIT_AMAZON_PAY_BALANCE = 38
        private const val BIT_IMPS = 39
        private const val BIT_NEFT = 40

        private const val FLAG_DEBIT_WORD = 1L shl BIT_DEBIT_WORD
        private const val FLAG_USED_WORD = 1L shl BIT_USED_WORD
        private const val FLAG_CREDIT_ONLY_WORD = 1L shl BIT_CREDIT_ONLY_WORD
        private const val FLAG_OTP_KEYWORD = 1L shl BIT_OTP_KEYWORD
        private const val FLAG_MANDATE = 1L shl BIT_MANDATE
        private const val FLAG_MAYBE_PROMO = 1L shl BIT_MAYBE_PROMO
        private const val FLAG_AUTOPAY = 1L shl BIT_AUTOPAY
        private const val FLAG_MANDATE_OTHER_TOKEN = 1L shl BIT_MANDATE_OTHER_TOKEN
        private const val FLAG_MANDATE_REG_DIRECT = 1L shl BIT_MANDATE_REG_DIRECT
        private const val FLAG_AUTOPAY_MANDATE = 1L shl BIT_AUTOPAY_MANDATE
        private const val FLAG_MANDATE_STATUS_WORD = 1L shl BIT_MANDATE_STATUS_WORD
        private const val FLAG_WILL_BE_DEBITED = 1L shl BIT_WILL_BE_DEBITED
        private const val FLAG_DEBITED_SUBSTR = 1L shl BIT_DEBITED_SUBSTR
        private const val FLAG_NOT_DEBITED = 1L shl BIT_NOT_DEBITED
        private const val FLAG_OTHER_FUTURE_DEBIT = 1L shl BIT_OTHER_FUTURE_DEBIT
        private const val FLAG_PAYMENT = 1L shl BIT_PAYMENT
        private const val FLAG_RECEIVED = 1L shl BIT_RECEIVED
        private const val FLAG_RUPAY_CREDIT_CARD = 1L shl BIT_RUPAY_CREDIT_CARD
        private const val FLAG_RUPAY_CARD = 1L shl BIT_RUPAY_CARD
        private const val FLAG_RUPAY = 1L shl BIT_RUPAY
        private const val FLAG_UPI = 1L shl BIT_UPI
        private const val FLAG_CREDIT_CARD = 1L shl BIT_CREDIT_CARD
        private const val FLAG_AVL_LIMIT_SIGNAL = 1L shl BIT_AVL_LIMIT_SIGNAL
        private const val FLAG_DEBIT_OR_ATM_CARD = 1L shl BIT_DEBIT_OR_ATM_CARD
        private const val FLAG_SBI_CARD = 1L shl BIT_SBI_CARD
        private const val FLAG_OTHER_CREDIT_CARD_BRAND = 1L shl BIT_OTHER_CREDIT_CARD_BRAND
        private const val FLAG_CARD = 1L shl BIT_CARD
        private const val FLAG_CC_SPACE = 1L shl BIT_CC_SPACE
        private const val FLAG_CC_BILL_RECEIPT_PHRASE = 1L shl BIT_CC_BILL_RECEIPT_PHRASE
        private const val FLAG_PAID_SUBSTR = 1L shl BIT_PAID_SUBSTR
        private const val FLAG_SENT_SUBSTR = 1L shl BIT_SENT_SUBSTR
        private const val FLAG_SPENT_SUBSTR = 1L shl BIT_SPENT_SUBSTR
        private const val FLAG_BILL_SIGNAL_OTHER = 1L shl BIT_BILL_SIGNAL_OTHER
        private const val FLAG_CCPAY_DOT = 1L shl BIT_CCPAY_DOT
        private const val FLAG_CRED_CLUB_AT = 1L shl BIT_CRED_CLUB_AT
        private const val FLAG_WALLET_LOAD_SIGNAL = 1L shl BIT_WALLET_LOAD_SIGNAL
        private const val FLAG_PAYTM_ADD_MONEY = 1L shl BIT_PAYTM_ADD_MONEY
        private const val FLAG_WALLET = 1L shl BIT_WALLET
        private const val FLAG_AMAZON_PAY_BALANCE = 1L shl BIT_AMAZON_PAY_BALANCE
        private const val FLAG_IMPS = 1L shl BIT_IMPS
        private const val FLAG_NEFT = 1L shl BIT_NEFT

        @Suppress("LongMethod")
        private val SIGNAL_SCANNER: AsciiAhoCorasickMatcher =
            AsciiAhoCorasickMatcher
                .Builder()
                .apply {
                    for (word in arrayOf("debited", "spent", "paid", "sent", "deducted", "charged", "withdrawn", "purchase")) {
                        addPattern(BIT_DEBIT_WORD, word, requireWordBoundary = true)
                    }
                    addPattern(BIT_USED_WORD, "used", requireWordBoundary = true)
                    for (word in arrayOf("credited", "refund", "refunded", "reversal", "reversed", "cashback")) {
                        addPattern(BIT_CREDIT_ONLY_WORD, word, requireWordBoundary = true)
                    }
                    for (word in arrayOf(
                        "otp",
                        "one time password",
                        "one-time password",
                        "verification code",
                        "login code",
                        "security code",
                        "auth code",
                        "authentication code",
                    )) {
                        addPattern(BIT_OTP_KEYWORD, word, requireWordBoundary = true)
                    }
                    addPattern(BIT_MANDATE, "mandate")
                    for (token in arrayOf("use code", "flat ", "cashback offer", "shop now", "t&c apply")) {
                        addPattern(BIT_MAYBE_PROMO, token)
                    }
                    addPattern(BIT_AUTOPAY, "autopay")
                    addPattern(BIT_MANDATE_OTHER_TOKEN, "umn")
                    addPattern(BIT_MANDATE_OTHER_TOKEN, "e-mandate")
                    for (token in arrayOf(
                        "mandate registered",
                        "mandate created",
                        "autopay setup",
                        "max amount",
                        "maximum limit",
                        "up to rs",
                        "up to inr",
                        "upto inr",
                        "upto rs",
                    )) {
                        addPattern(BIT_MANDATE_REG_DIRECT, token)
                    }
                    addPattern(BIT_AUTOPAY_MANDATE, "autopay mandate")
                    for (token in arrayOf("registered", "approved", "active")) {
                        addPattern(BIT_MANDATE_STATUS_WORD, token)
                    }
                    addPattern(BIT_WILL_BE_DEBITED, "will be debited")
                    addPattern(BIT_DEBITED_SUBSTR, "debited")
                    addPattern(BIT_NOT_DEBITED, "not debited")
                    for (token in arrayOf("shall be debited", "scheduled", "pre-debit")) {
                        addPattern(BIT_OTHER_FUTURE_DEBIT, token)
                    }
                    addPattern(BIT_PAYMENT, "payment")
                    addPattern(BIT_RECEIVED, "received")
                    addPattern(BIT_RUPAY_CREDIT_CARD, "rupay credit card")
                    addPattern(BIT_RUPAY_CARD, "rupay card")
                    addPattern(BIT_RUPAY, "rupay")
                    addPattern(BIT_UPI, "upi")
                    addPattern(BIT_CREDIT_CARD, "credit card")
                    for (token in arrayOf(
                        "avl limit",
                        "avl. limit",
                        "available limit",
                        "avl credit limit",
                        "available credit limit",
                    )) {
                        addPattern(BIT_AVL_LIMIT_SIGNAL, token)
                    }
                    addPattern(BIT_DEBIT_OR_ATM_CARD, "debit card")
                    addPattern(BIT_DEBIT_OR_ATM_CARD, "atm card")
                    addPattern(BIT_SBI_CARD, "sbi card")
                    for (token in arrayOf("amex card", "american express card", "visa card", "mastercard")) {
                        addPattern(BIT_OTHER_CREDIT_CARD_BRAND, token)
                    }
                    addPattern(BIT_CARD, "card")
                    addPattern(BIT_CC_SPACE, "cc ")
                    addPattern(BIT_CC_BILL_RECEIPT_PHRASE, "credited to your credit card")
                    addPattern(BIT_CC_BILL_RECEIPT_PHRASE, "bill payment received")
                    addPattern(BIT_PAID_SUBSTR, "paid")
                    addPattern(BIT_SENT_SUBSTR, "sent")
                    addPattern(BIT_SPENT_SUBSTR, "spent")
                    for (token in arrayOf("bill", "towards", "@")) {
                        addPattern(BIT_BILL_SIGNAL_OTHER, token)
                    }
                    addPattern(BIT_CCPAY_DOT, "ccpay.")
                    addPattern(BIT_CRED_CLUB_AT, "cred.club@")
                    for (token in arrayOf("load", "added", "top-up", "to ")) {
                        addPattern(BIT_WALLET_LOAD_SIGNAL, token)
                    }
                    addPattern(BIT_PAYTM_ADD_MONEY, "paytmaddmoney@")
                    addPattern(BIT_WALLET, "wallet")
                    addPattern(BIT_AMAZON_PAY_BALANCE, "amazon pay balance")
                    addPattern(BIT_IMPS, "imps")
                    addPattern(BIT_NEFT, "neft")
                }.build(enableBitmask = true)

        private val PROMO_REGEX = Regex("\\b(use code|flat \\d+% off|cashback offer|shop now|t&c apply)\\b")

        private val FUTURE_DEBIT_REGEX =
            Regex(
                "\\b(will be debited|shall be debited|scheduled to be debited|scheduled for auto-debit|pre-debit notification|auto-debit of .* scheduled)\\b",
            )

        private val ISSUER_CC_BILL_REGEX =
            Regex(
                "(sbicard@|ccpay\\.|cred\\.club@|hdfccard@|icicicard@|axiscard@|kotakcard@|amexcard@|idfccard@|rblcard@|credit card bill|card bill payment|sbi card bill|card bill settlement|towards [a-z0-9 ]{2,30}card|towards credit card|bill payment for .*card)",
            )

        private val WALLET_LOAD_REGEX =
            Regex(
                "(paytm wallet load|paytmaddmoney@|loaded to .*wallet|added to .*wallet|wallet load|wallet top-up|top-up of .*wallet|to paytm wallet|to amazon pay wallet|to phonepe wallet|to mobikwik wallet|to freecharge wallet)",
            )

        private val ACCOUNT_LAST4_REGEX =
            Regex("(?:a/c|ac|acct|account)\\s*(?:no\\.?|ending|xx+|\\*+|··)?\\s*[x*·\\d]*?(\\d{4})\\b")
        private val CARD_LAST4_REGEX =
            Regex("(?:card|cc)\\s*(?:no\\.?|ending|xx+|\\*+|··)?\\s*[x*·\\d]*?(\\d{4})\\b")
        private val CARD_TARGET_LAST4_REGEX =
            Regex("(?:towards|to)\\s+(?:[a-z0-9]+\\s+){0,3}(?:credit\\s+)?card\\s*(?:no\\.?|ending|xx+|\\*+|··)?\\s*[x*·\\d]*?(\\d{4})\\b")
        private val WALLET_LAST4_REGEX =
            Regex("wallet\\s*[x*·\\d]*?(\\d{4})\\b")
        private val GENERIC_MASKED_LAST4_REGEX =
            Regex("(?:[x*]{2,}|··|ending\\s+)(\\d{4})\\b")

        private const val CURRENCY_TOKEN_GROUP =
            "((?<![a-z0-9_])(?:inr|rs\\.?|usd|eur|gbp|aed|sgd|cad|aud|jpy|chf|thb|myr|nzd|hkd|sek|nok|dkk|zar|qar|sar|kwd|bhd|omr|krw|cny|php|idr|vnd|try|mxn|brl|pln)(?![a-z])|(?<![a-z0-9_])(?:us|nz|hk|s|a|c)\\\$|(?<![a-z0-9_\$])\\\$|[₹€£¥])"

        private val AVL_BALANCE_REGEX =
            Regex(
                "(?:avl\\.?\\s*bal(?:ance)?|available\\s*bal(?:ance)?|wallet\\s*bal(?:ance)?)\\s*(?:is|:|-)?\\s*$CURRENCY_TOKEN_GROUP\\s*([0-9,]+(?:\\.[0-9]{1,2})?)",
            )
        private val AVL_LIMIT_REGEX =
            Regex(
                "(?:avl\\.?\\s*(?:credit\\s*)?limit|available\\s*(?:credit\\s*)?limit)\\s*(?:is|:|-)?\\s*$CURRENCY_TOKEN_GROUP\\s*([0-9,]+(?:\\.[0-9]{1,2})?)",
            )
        private val TOTAL_LIMIT_REGEX =
            Regex(
                "(?:total\\s*(?:credit\\s*|card\\s*)?limit|sanctioned\\s*(?:credit\\s*)?limit|(?<!avl\\s)(?<!avl\\.\\s)(?<!available\\s)(?<!max\\s)(?<!maximum\\s)(?:credit|card)\\s*limit)\\s*(?:is|:|-)?\\s*$CURRENCY_TOKEN_GROUP\\s*([0-9,]+(?:\\.[0-9]{1,2})?)",
            )
        private val MAX_CAP_REGEX =
            Regex(
                "(?:max(?:imum)?\\s*(?:amount|limit)|up\\s*to|upto)\\s*(?:is|:|-)?\\s*$CURRENCY_TOKEN_GROUP\\s*([0-9,]+(?:\\.[0-9]{1,2})?)",
            )
        private val MIN_DUE_REGEX =
            Regex("(?:min(?:imum)?\\s*(?:amount\\s*)?due)\\s*(?:is|:|-)?\\s*$CURRENCY_TOKEN_GROUP\\s*([0-9,]+(?:\\.[0-9]{1,2})?)")

        private val VERB_AMOUNT_REGEX =
            Regex(
                "(?:$CURRENCY_TOKEN_GROUP\\s*([0-9,]+(?:\\.[0-9]{1,2})?)\\s*(?:will be debited|shall be debited|has been debited|is debited|debited|spent|paid|sent|received|credited|charged|deducted|withdrawn))|(?:(?:debited|spent|paid|charged|deducted|withdrawn|used\\s+for|payment of|auto-debit of|amount of|transaction of|purchase of)\\s*(?:by|for|with|of)?\\s*$CURRENCY_TOKEN_GROUP\\s*([0-9,]+(?:\\.[0-9]{1,2})?))",
            )
        private val CURRENCY_AMOUNT_REGEX =
            Regex("$CURRENCY_TOKEN_GROUP\\s*([0-9,]+(?:\\.[0-9]{1,2})?)")

        private val UMN_LOWER_REGEX =
            Regex(
                "(?:mandate\\s*ref(?:\\s*no\\.?)?|mandate\\s*id|mandate|umn)\\s*[:#-]\\s*([a-z0-9@.]{4,40})|(?:mandate\\s+)(umn[a-z0-9@.]{3,40})",
            )
        private val UMN_REGEX =
            Regex(
                "(?:mandate\\s*ref(?:\\s*no\\.?)?|mandate\\s*id|mandate|umn)\\s*[:#-]\\s*([A-Za-z0-9@.]{4,40})|(?:mandate\\s+)(umn[A-Za-z0-9@.]{3,40})",
                RegexOption.IGNORE_CASE,
            )
        private val SCHEDULED_DATE_LOWER_REGEX =
            Regex(
                "(?:will be debited on|debited on|scheduled (?:for|on)|on)\\s+(\\d{1,2}[/-][a-z]{3}(?:[/-](?:\\d{4}|\\d{2})(?!\\d))?|\\d{1,2}\\s+[a-z]{3}(?:\\s+(?:\\d{4}|\\d{2})(?!\\d))?|\\d{1,2}[/-]\\d{1,2}[/-](?:\\d{4}|\\d{2})(?!\\d))",
            )
        private val SCHEDULED_DATE_REGEX =
            Regex(
                "(?:will be debited on|debited on|scheduled (?:for|on)|on)\\s+(\\d{1,2}[/-][A-Za-z]{3}(?:[/-](?:\\d{4}|\\d{2})(?!\\d))?|\\d{1,2}\\s+[A-Za-z]{3}(?:\\s+(?:\\d{4}|\\d{2})(?!\\d))?|\\d{1,2}[/-]\\d{1,2}[/-](?:\\d{4}|\\d{2})(?!\\d))",
                RegexOption.IGNORE_CASE,
            )

        private val MANDATE_MERCHANT_LOWER_REGEX =
            Regex(
                "(?:for|towards|to|merchant)\\s+([a-z0-9 &._'-]{2,40}?)(?:\\s+(?:for|up\\s*to|upto|max|from|on|with|umn|mandate|will|has|is)|[.,;]|$)",
            )
        private val MANDATE_MERCHANT_REGEX =
            Regex(
                "(?:for|towards|to|merchant)\\s+([A-Za-z0-9 &._'-]{2,40}?)(?:\\s+(?:for|up\\s*to|upto|max|from|on|with|umn|mandate|will|has|is)|[.,;]|$)",
                RegexOption.IGNORE_CASE,
            )
        private val MERCHANT_TO_AT_FOR_LOWER_REGEX =
            Regex("\\b(?:to|at|towards|for)\\s+(?:vpa\\s+)?([a-z0-9@_.' &-]{2,40})")
        private val MERCHANT_TO_AT_FOR_REGEX =
            Regex(
                "\\b(?:to|at|towards|for)\\s+(?:vpa\\s+)?([A-Za-z0-9@_.' &-]{2,40})",
                RegexOption.IGNORE_CASE,
            )
        private val MERCHANT_FROM_LOWER_REGEX =
            Regex(
                "\\bfrom\\s+([a-z0-9@_.' &-]{2,40}?)(?:\\s+(?:credited|refunded|reversed|to|on|via|for|in|into|has|was|is|ref|upi|rrn|avl)|[.,;(]|$)",
            )
        private val MERCHANT_FROM_REGEX =
            Regex(
                "\\bfrom\\s+([A-Za-z0-9@_.' &-]{2,40}?)(?:\\s+(?:credited|refunded|reversed|to|on|via|for|in|into|has|was|is|ref|upi|rrn|avl)|[.,;(]|$)",
                RegexOption.IGNORE_CASE,
            )
        private val VERB_AMOUNT_SIGNALS =
            arrayOf(
                "debited",
                "spent",
                "paid",
                "sent",
                "received",
                "credited",
                "charged",
                "deducted",
                "withdrawn",
                "used",
                "payment of",
                "auto-debit of",
                "amount of",
                "transaction of",
                "purchase of",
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
                "usd",
                "eur",
                "gbp",
                "aed",
                "sgd",
                "cad",
                "aud",
                "jpy",
                "chf",
                "thb",
                "myr",
                "mandate",
                "autopay",
                "refund",
                "reversal",
                "a refund",
                "a reversal",
            )
    }
}
