package com.mysmsapp.privatesms.core.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PassbookIncomeExclusionTest {
    @Test
    fun countsTowardMonthlyIncome_excludesReimbursementAndCashbackReversalCredits() {
        assertFalse(creditTransaction(merchantRaw = "ACME REIMBURSEMENT").countsTowardMonthlyIncome)
        assertFalse(creditTransaction(merchantRaw = "TRAVEL REIMBURSED").countsTowardMonthlyIncome)
        assertFalse(creditTransaction(merchantRaw = "EXPENSE REIMBURSE").countsTowardMonthlyIncome)
        assertFalse(creditTransaction(merchantRaw = "HDFC CASHBACK REVERSAL").countsTowardMonthlyIncome)
        assertFalse(creditTransaction(merchantRaw = "AMAZON REFUND").countsTowardMonthlyIncome)
    }

    @Test
    fun countsTowardMonthlyIncome_stillExcludesRenamedRefundWhenMerchantRawPreserved() {
        val renamedRefund =
            creditTransaction(
                merchantRaw = "Amazon Refund",
                merchantDisplayName = "Amazon",
                merchantNormalized = "amazon",
            )

        assertFalse(renamedRefund.countsTowardMonthlyIncome)
    }

    @Test
    fun countsTowardMonthlyIncome_continuesCountingRegularIncomeCredits() {
        assertTrue(creditTransaction(merchantRaw = "ACME CORP SALARY").countsTowardMonthlyIncome)
        assertTrue(creditTransaction(merchantRaw = "NEFT TRANSFER FROM RAHUL").countsTowardMonthlyIncome)
        assertTrue(creditTransaction(merchantRaw = "SAVINGS INTEREST CREDIT").countsTowardMonthlyIncome)
        assertTrue(creditTransaction(merchantRaw = "INFOSYS DIVIDEND").countsTowardMonthlyIncome)
    }

    private fun creditTransaction(
        merchantRaw: String,
        merchantDisplayName: String = merchantRaw,
        merchantNormalized: String = merchantRaw.lowercase(),
    ): FinancialTransaction =
        FinancialTransaction(
            id = "txn_credit_1",
            sourceSmsId = "sms_credit_1",
            accountId = "hdfc_4321",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "4321",
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = merchantRaw,
            merchantNormalized = merchantNormalized,
            merchantDisplayName = merchantDisplayName,
            amountPaise = 250_000L,
            occurredAtEpochMillis = 1_700_000_000_000L,
            paymentRail = PaymentRail.NEFT,
            direction = TransactionDirection.CREDIT,
        )
}
