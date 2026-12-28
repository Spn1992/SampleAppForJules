package com.mysmsapp.privatesms.core.model

/**
 * Guardrail enforcing SPEC.md Section 4.6 & Section 5:
 * Never store full account or card numbers in SQLCipher, models, or logs;
 * retain strictly masked last4 digits.
 */
object AccountMaskValidator {
    private val EXACT_FOUR_DIGITS = Regex("^\\d{4}$")
    private val LONG_DIGIT_RUN = Regex("\\d{6,19}")

    /**
     * Extracts strictly the trailing 4 digits from an account/card token, discarding any prefix.
     * Throws [IllegalArgumentException] if 4 trailing digits cannot be safely isolated.
     */
    fun extractSafeLast4(rawToken: String): String {
        val digitsOnly = rawToken.filter { it.isDigit() }
        require(digitsOnly.length >= 4) {
            "Account reference does not contain at least 4 digits"
        }
        return digitsOnly.takeLast(4)
    }

    /**
     * Validates that a persisted `last4` value contains strictly 4 digits and never a full PAN/account.
     */
    fun requireMaskedLast4(last4: String): String {
        require(EXACT_FOUR_DIGITS.matches(last4)) {
            "Security violation: last4 must be strictly 4 digits, got length=${last4.length}"
        }
        return last4
    }

    private val RRN_LABEL_PREFIX = Regex("(?:upi\\s*ref(?:\\s*no\\.?)?|rrn|utr)\\s*[:#-]?\\s*$", RegexOption.IGNORE_CASE)

    /**
     * Redacts any 6-19 digit account or card sequences inside display metadata while preserving
     * explicit 12-digit UPI RRN / UTR reference numbers.
     */
    fun redactAccountRuns(input: String): String =
        LONG_DIGIT_RUN.replace(input) { match ->
            val preceding = input.substring(0, match.range.first)
            if (match.value.length == 12 && RRN_LABEL_PREFIX.containsMatchIn(preceding)) {
                match.value
            } else {
                "··" + match.value.takeLast(4)
            }
        }
}

data class PassbookSmsRecord(
    val smsId: String,
    val senderAddress: String,
    val body: String,
    val timestampEpochMillis: Long,
    val simSlot: Int = 1,
    val category: String = "Transactions",
)

data class FinancialAccountRef(
    val accountId: String,
    val institution: String,
    val displayName: String,
    val accountKind: AccountKind,
    val last4: String,
    val reportedBalancePaise: Long?,
    val availableCreditLimitPaise: Long?,
    val cycleUpiSpendPaise: Long = 0L,
    val lastSmsTimestampMillis: Long,
    val lastSmsId: String,
    val totalCreditLimitPaise: Long? = null,
    val cycleTotalSpendPaise: Long = 0L,
    val billingCycleDay: Int? = null,
) {
    init {
        AccountMaskValidator.requireMaskedLast4(last4)
        billingCycleDay?.let { day ->
            require(day in MIN_BILLING_CYCLE_DAY..MAX_BILLING_CYCLE_DAY) {
                "billingCycleDay must be in $MIN_BILLING_CYCLE_DAY..$MAX_BILLING_CYCLE_DAY, got $day"
            }
        }
    }

    companion object {
        const val MIN_BILLING_CYCLE_DAY: Int = 1
        const val MAX_BILLING_CYCLE_DAY: Int = 28
    }
}

data class FinancialTransaction(
    val id: String,
    val sourceSmsId: String,
    val pairedSourceSmsId: String? = null,
    val accountId: String,
    val counterpartyAccountId: String? = null,
    val institution: String,
    val accountKind: AccountKind,
    val last4: String,
    val counterpartyLast4: String? = null,
    val state: FinancialTransactionState,
    val mandateStatus: MandateLifecycleStatus = MandateLifecycleStatus.NONE,
    val supersededByTransactionId: String? = null,
    val matchedMandateId: String? = null,
    val umnOrMandateRef: String? = null,
    val rrn: String? = null,
    val merchantRaw: String,
    val merchantNormalized: String,
    val merchantDisplayName: String,
    val amountPaise: Long,
    val maxMandateCapPaise: Long? = null,
    val scheduledDebitEpochMillis: Long? = null,
    val occurredAtEpochMillis: Long,
    val paymentRail: PaymentRail,
    val direction: TransactionDirection,
    val reportedBalanceAfterPaise: Long? = null,
    val availableLimitAfterPaise: Long? = null,
    val confidence: Float = 0.98f,
    val userOverridden: Boolean = false,
    val currencyCode: String = DEFAULT_CURRENCY_CODE,
    val totalLimitAfterPaise: Long? = null,
    val parsedAmountPaise: Long? = null,
) {
    init {
        AccountMaskValidator.requireMaskedLast4(last4)
        counterpartyLast4?.let { AccountMaskValidator.requireMaskedLast4(it) }
    }

    val effectiveParsedAmountPaise: Long
        get() = parsedAmountPaise ?: amountPaise

    val hasAmountOverride: Boolean
        get() = parsedAmountPaise != null && parsedAmountPaise != amountPaise

    val isInr: Boolean
        get() = currencyCode.equals(DEFAULT_CURRENCY_CODE, ignoreCase = true)

    val isAutoPayMatched: Boolean
        get() = state == FinancialTransactionState.POSTED_EXPENSE && matchedMandateId != null

    val countsTowardMonthlySpend: Boolean
        get() = state.countsTowardNetSpend && direction == TransactionDirection.DEBIT

    /**
     * True for settled credit inflows (salary, transfers received, interest, dividends)
     * excluding internal transfers, mandates, and merchant refund/reversal credits.
     */
    val countsTowardMonthlyIncome: Boolean
        get() =
            state.countsTowardNetSpend &&
                direction == TransactionDirection.CREDIT &&
                amountPaise > 0L &&
                !isRefundOrReversalCredit()

    private fun isRefundOrReversalCredit(): Boolean {
        val haystack = "$merchantRaw $merchantDisplayName $merchantNormalized"
        return REFUND_OR_REVERSAL_REGEX.containsMatchIn(haystack)
    }

    companion object {
        const val DEFAULT_CURRENCY_CODE: String = "INR"

        private val REFUND_OR_REVERSAL_REGEX =
            Regex(
                "refund|reversal|reversed|chargeback|cashback\\s+reversal|reimburs\\w*|\\brev\\b",
                RegexOption.IGNORE_CASE,
            )
    }
}

data class UserTransactionOverride(
    val transactionId: String,
    val overriddenState: FinancialTransactionState?,
    val overriddenMerchantName: String?,
    val updatedAtEpochMillis: Long,
    val overriddenAmountPaise: Long? = null,
)

enum class ReminderLifecycleState {
    ACTIVE,
    COMPLETED,
    EXPIRED,
    DISMISSED,
}

data class SmartReminderItem(
    val reminderId: String,
    val sourceSmsId: String,
    val linkedTransactionId: String,
    val title: String,
    val provider: String,
    val amountPaise: Long,
    val dueAtEpochMillis: Long,
    val umnOrMandateRef: String?,
    val accountLast4: String,
    val state: ReminderLifecycleState,
    val paidAmountPaise: Long = 0L,
) {
    init {
        AccountMaskValidator.requireMaskedLast4(accountLast4)
    }

    val remainingAmountPaise: Long
        get() = (amountPaise - paidAmountPaise.coerceAtLeast(0L)).coerceAtLeast(0L)
}

data class SpendBreakdownBucket(
    val key: String,
    val label: String,
    val amountPaise: Long,
    val shareFraction: Float,
)

data class MonthlyPassbookSummary(
    val monthLabel: String,
    val netSpendPaise: Long,
    val settledExpenseCount: Int,
    val excludedInternalTransferPaise: Long,
    val excludedMandateCapPaise: Long,
    val expiredOptOutMandatePaise: Long,
    val supersededNoticeCount: Int,
    val expiredNoticeCount: Int,
    val accounts: List<FinancialAccountRef>,
    val openUpcomingMandates: List<FinancialTransaction>,
    val expiredMandates: List<FinancialTransaction>,
    val mandateRegistrations: List<FinancialTransaction>,
    val settledActivity: List<FinancialTransaction>,
    val allTransactions: List<FinancialTransaction>,
    val syncedReminders: List<SmartReminderItem>,
    val spendChartBuckets: List<SpendBreakdownBucket>,
    val totalIncomePaise: Long = 0L,
    val settledIncomeCount: Int = 0,
    val netCashflowPaise: Long = totalIncomePaise - netSpendPaise,
    val foreignCurrencySpendByCode: Map<String, Long> = emptyMap(),
)
