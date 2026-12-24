package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.common.MerchantNormalizer
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.model.UserTransactionOverride
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PassbookRefundIncomeExclusionTest {
    private val engine = PassbookLedgerEngine(IndianFinancialSmsExtractor())

    @Test
    fun processCorpus_annotatesReimbursementAndCashbackReversalCreditsAsNonIncome() {
        val reimbursementSms =
            PassbookSmsRecord(
                smsId = "SMS-REIMB-1",
                senderAddress = "AD-HDFCBK-T",
                body = "Rs.1800.00 credited to A/c XX4821 on 12 Nov 26 by NEFT from ACME Travel Reimbursement.",
                timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 12, 11, 0),
            )
        val cashbackReversalSms =
            PassbookSmsRecord(
                smsId = "SMS-CBREV-1",
                senderAddress = "AD-HDFCBK-T",
                body = "Rs.250.00 credited to A/c XX4821 on 13 Nov 26 towards Cashback Reversal from Flipkart.",
                timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 13, 14, 0),
            )
        val salarySms =
            PassbookSmsRecord(
                smsId = "SMS-SAL-1",
                senderAddress = "AD-HDFCBK-T",
                body = "Rs.50000.00 credited to A/c XX4821 on 14 Nov 26 by NEFT from ACME Payroll Salary.",
                timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 14, 9, 0),
            )

        val summary =
            engine.processCorpus(
                messages = listOf(reimbursementSms, cashbackReversalSms, salarySms),
                referenceTimeEpochMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
                monthLabelOverride = "Nov 2026",
            )

        val reimbTxn = summary.allTransactions.first { it.sourceSmsId == "SMS-REIMB-1" }
        val cbRevTxn = summary.allTransactions.first { it.sourceSmsId == "SMS-CBREV-1" }
        val salaryTxn = summary.allTransactions.first { it.sourceSmsId == "SMS-SAL-1" }

        assertEquals(TransactionDirection.CREDIT, reimbTxn.direction)
        assertFalse(reimbTxn.countsTowardMonthlyIncome)
        assertFalse(cbRevTxn.countsTowardMonthlyIncome)
        assertTrue(salaryTxn.countsTowardMonthlyIncome)
    }

    @Test
    fun applyUserOverrides_renamingRefundMerchantPreservesMerchantRawAndExcludesIncome() {
        val refundSms =
            PassbookSmsRecord(
                smsId = "SMS-REF-RENAME-1",
                senderAddress = "AD-HDFCBK-T",
                body = "Rs.1299.00 credited to A/c XX4821 on 15 Nov 26 as refund from Amazon India.",
                timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 15, 16, 0),
            )

        val baseline =
            engine.processCorpus(
                messages = listOf(refundSms),
                referenceTimeEpochMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
                monthLabelOverride = "Nov 2026",
            )
        val refundTxn = baseline.allTransactions.single { it.sourceSmsId == "SMS-REF-RENAME-1" }
        val originalRaw = refundTxn.merchantRaw
        assertFalse(refundTxn.countsTowardMonthlyIncome)

        val renamedSummary =
            engine.processCorpus(
                messages = listOf(refundSms),
                userOverrides =
                    mapOf(
                        refundTxn.id to
                            UserTransactionOverride(
                                transactionId = refundTxn.id,
                                overriddenState = FinancialTransactionState.POSTED_EXPENSE,
                                overriddenMerchantName = "Amazon",
                                updatedAtEpochMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
                            ),
                    ),
                referenceTimeEpochMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
                monthLabelOverride = "Nov 2026",
            )
        val renamedTxn = renamedSummary.allTransactions.single { it.id == refundTxn.id }

        assertEquals("Amazon", renamedTxn.merchantDisplayName)
        assertEquals(MerchantNormalizer.normalize("Amazon"), renamedTxn.merchantNormalized)
        assertEquals(originalRaw, renamedTxn.merchantRaw)
        assertFalse(renamedTxn.countsTowardMonthlyIncome)
    }
}
