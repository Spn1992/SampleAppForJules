package com.mysmsapp.privatesms.core.model

/**
 * Explicit five-state ledger model for Passbook transactions per SPEC.md Section 6.
 *
 * Eliminates phantom debits from RBI e-mandate registration caps (Circular 447 & S-518),
 * 24-hour pre-debit notices (Circular 447 & 1324), opted-out mandates, RuPay Credit Card
 * on UPI liability (Press Release 2022-2023/334), credit card bill settlements, and wallet loads.
 */
enum class FinancialTransactionState(
    val displayLabel: String,
    val countsTowardNetSpend: Boolean,
) {
    /** Settled bank or prepaid wallet expense counted toward net monthly spend. */
    POSTED_EXPENSE(
        displayLabel = "Posted Expense",
        countsTowardNetSpend = true,
    ),

    /**
     * Future-tense 24-hour RBI pre-debit notification ("will be debited").
     * Shown in "Upcoming AutoPay", synced to Smart Reminders, and never counted as posted spend.
     * Transitions from OPEN -> SUPERSEDED (when matched with 12-digit RRN within 48h)
     * or OPEN -> EXPIRED (48h after scheduled debit date when user opts out or pauses).
     */
    UPCOMING_MANDATE(
        displayLabel = "Upcoming AutoPay",
        countsTowardNetSpend = false,
    ),

    /**
     * Mandate registration / maximum cap metadata ("mandate registered", "max amount", "UMN").
     * Zero spend impact and zero balance impact.
     */
    MANDATE_REGISTRATION(
        displayLabel = "Mandate Cap",
        countsTowardNetSpend = false,
    ),

    /**
     * Settled purchase via RuPay Credit Card linked to UPI.
     * Counted toward net monthly spend and tracked under card liability (Available Limit),
     * leaving bank account balances unchanged.
     */
    CREDIT_CARD_UPI_SPEND(
        displayLabel = "RuPay Credit UPI",
        countsTowardNetSpend = true,
    ),

    /**
     * Neutral asset/liability movement (credit card bill repayment via issuer VPA / paired RRN
     * receipt, or bank-to-wallet load). Updates account balances and card limits, but excluded
     * from net spend totals and charts.
     */
    INTERNAL_TRANSFER(
        displayLabel = "Internal Transfer",
        countsTowardNetSpend = false,
    ),
    ;

    val isInternalTransfer: Boolean
        get() = this == INTERNAL_TRANSFER
}

/**
 * Lifecycle resolution sub-status for [FinancialTransactionState.UPCOMING_MANDATE] rows.
 */
enum class MandateLifecycleStatus {
    /** Not an upcoming pre-debit mandate notice. */
    NONE,

    /** Active 24-hour pre-debit notice awaiting settlement or 48-hour expiry. */
    OPEN,

    /** Matched to a settled [FinancialTransactionState.POSTED_EXPENSE] with 12-digit RRN within 48h. */
    SUPERSEDED,

    /** Unmatched 48 hours after the scheduled debit date (customer paused/cancelled mandate). */
    EXPIRED,
}

enum class AccountKind {
    BANK_ACCOUNT,
    CREDIT_CARD,
    RUPAY_CREDIT_CARD,
    WALLET,
    ;

    val isCreditCard: Boolean
        get() = this == CREDIT_CARD || this == RUPAY_CREDIT_CARD
}

enum class PaymentRail {
    UPI,
    UPI_AUTOPAY,
    RUPAY_CREDIT_UPI,
    E_MANDATE,
    WALLET,
    IMPS,
    NEFT,
    CARD,
}

enum class TransactionDirection {
    DEBIT,
    CREDIT,
    NEUTRAL,
    NOTICE,
    ;

    val isTransferDirection: Boolean
        get() = this == NEUTRAL
}
