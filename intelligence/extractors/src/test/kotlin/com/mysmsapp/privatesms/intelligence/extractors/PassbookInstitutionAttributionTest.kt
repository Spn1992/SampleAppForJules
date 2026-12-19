package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PassbookInstitutionAttributionTest {
    private val extractor = IndianFinancialSmsExtractor()
    private val engine = PassbookLedgerEngine(extractor = extractor)

    @Test
    fun `non-top-5 banks and unknown senders isolate balances and suppress synthetic 0000 display suffix`() {
        val messages =
            listOf(
                PassbookSmsRecord(
                    smsId = "PNB-1",
                    senderAddress = "AD-PNBSMS-T",
                    body = "INR 1,200.00 debited from PNB A/c XX6712 to Swiggy via UPI Ref 641000000001. Avl Bal: INR 25,000.00.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 2, 10, 0),
                ),
                PassbookSmsRecord(
                    smsId = "CANARA-1",
                    senderAddress = "VM-CANBNK-T",
                    body = "Rs.800.00 debited from Canara Bank A/c XX8190 to Zomato via UPI Ref 641000000002. Avl Bal: INR 14,200.00.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 2, 11, 0),
                ),
                PassbookSmsRecord(
                    smsId = "IDFC-1",
                    senderAddress = "TM-IDFCFB-T",
                    body = "INR 650.00 debited from A/c to BigBasket via UPI Ref 641000000003. Avl Bal: INR 31,500.00.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 2, 12, 0),
                ),
                PassbookSmsRecord(
                    smsId = "CUSTOM-1",
                    senderAddress = "VK-COOPBK-T",
                    body = "INR 400.00 debited from A/c to Chai Point via UPI Ref 641000000004. Avl Bal: INR 9,600.00.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 2, 13, 0),
                ),
                PassbookSmsRecord(
                    smsId = "NOHDR-1",
                    senderAddress = "+919876543210",
                    body = "INR 300.00 debited from A/c to Local Store via UPI Ref 641000000005. Avl Bal: INR 5,100.00.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 2, 14, 0),
                ),
            )

        val summary =
            engine.processCorpus(
                messages = messages,
                referenceTimeEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 3, 12, 0),
            )

        assertEquals(5, summary.accounts.size)
        val byInst = summary.accounts.associateBy { it.institution }
        assertNull("Unrelated banks must never fall back to HDFC Bank", byInst["HDFC Bank"])
        assertEquals(2_500_000L, byInst.getValue("PNB Bank").reportedBalancePaise)
        assertEquals("PNB Bank ··6712", byInst.getValue("PNB Bank").displayName)
        assertEquals(1_420_000L, byInst.getValue("Canara Bank").reportedBalancePaise)
        assertEquals(3_150_000L, byInst.getValue("IDFC First Bank").reportedBalancePaise)
        assertEquals(IndianFinancialSmsExtractor.UNKNOWN_LAST4, byInst.getValue("IDFC First Bank").last4)
        assertEquals("IDFC First Bank", byInst.getValue("IDFC First Bank").displayName)
        assertEquals(960_000L, byInst.getValue("COOPBK").reportedBalancePaise)
        assertEquals("COOPBK", byInst.getValue("COOPBK").displayName)
        assertEquals(510_000L, byInst.getValue("Unknown Bank").reportedBalancePaise)
        assertEquals("Unknown Bank", byInst.getValue("Unknown Bank").displayName)
    }

    @Test
    fun `standard non-RuPay credit cards classify as POSTED_EXPENSE on CARD rail without inflating RuPay UPI metrics`() {
        val messages =
            listOf(
                PassbookSmsRecord(
                    smsId = "VISA-1",
                    senderAddress = "AX-HDFCBK-T",
                    body = "INR 5,000.00 spent on HDFC Visa Credit Card XX4821 at Amazon. Avl Limit: INR 1,95,000.00.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 4, 10, 0),
                ),
                PassbookSmsRecord(
                    smsId = "MC-1",
                    senderAddress = "BZ-ICICIB-T",
                    body = "Rs.3,200.00 spent on ICICI Mastercard Credit Card XX2290 at Croma. Available Credit Limit: INR 96,800.00.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 4, 11, 0),
                ),
                PassbookSmsRecord(
                    smsId = "AMEX-1",
                    senderAddress = "VM-AMEXIN-T",
                    body = "INR 8,400.00 spent on Amex Credit Card XX7701 at IndiGo. Avl Limit: INR 2,91,600.00.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 4, 12, 0),
                ),
            )

        val summary =
            engine.processCorpus(
                messages = messages,
                referenceTimeEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 5, 12, 0),
            )

        assertEquals(1_660_000L, summary.netSpendPaise)
        assertEquals(3, summary.settledExpenseCount)
        summary.allTransactions.forEach { txn ->
            assertEquals(FinancialTransactionState.POSTED_EXPENSE, txn.state)
            assertEquals(PaymentRail.CARD, txn.paymentRail)
            assertNotNull(txn.availableLimitAfterPaise)
        }
        val ruPayBucket = summary.spendChartBuckets.first { it.key == "rupay_credit_upi" }
        assertEquals(0L, ruPayBucket.amountPaise)
        summary.accounts.forEach { acc ->
            assertEquals(0L, acc.cycleUpiSpendPaise)
            assertNotNull(acc.availableCreditLimitPaise)
        }
        val institutions = summary.accounts.map { it.institution }.toSet()
        assertEquals(setOf("HDFC Credit Card", "ICICI Credit Card", "Amex Credit Card"), institutions)
    }

    @Test
    fun `dynamic transfer counterparties and display titles resolve across card issuers and wallets`() {
        val hdfcBillDebit =
            extractor.extract(
                PassbookSmsRecord(
                    smsId = "BILL-HDFC",
                    senderAddress = "BZ-ICICIB-T",
                    body =
                        "INR 14,000.00 debited from ICICI Bank A/c XX5678 to hdfccard@hdfcbank " +
                            "towards HDFC Credit Card XX4821 bill payment. UPI Ref 642000000001.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 6, 10, 0),
                ),
            )!!
        assertEquals(FinancialTransactionState.INTERNAL_TRANSFER, hdfcBillDebit.state)
        assertEquals("ICICI Bank", hdfcBillDebit.institution)
        assertEquals("rupay_credit_card_hdfc_credit_card_4821", hdfcBillDebit.counterpartyAccountId)
        assertEquals("HDFC Card Bill Settlement", hdfcBillDebit.merchantDisplayName)

        val credBillDebit =
            extractor.extract(
                PassbookSmsRecord(
                    smsId = "BILL-CRED",
                    senderAddress = "BZ-ICICIB-T",
                    body = "Rs.8,000.00 debited from ICICI A/c XX5678 to cred.club@axisb for Credit Card Bill payment. RRN 642000000002.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 6, 11, 0),
                ),
            )!!
        assertEquals(FinancialTransactionState.INTERNAL_TRANSFER, credBillDebit.state)
        assertEquals("ICICI Bank", credBillDebit.institution)
        assertEquals("Credit Card Bill Settlement", credBillDebit.merchantDisplayName)

        val amazonLoad =
            extractor.extract(
                PassbookSmsRecord(
                    smsId = "WL-AMZ",
                    senderAddress = "VK-AXISBK-T",
                    body = "INR 1,500.00 debited from Axis Bank A/c XX4321 to Amazon Pay Wallet top-up. UPI Ref 642000000003.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 6, 12, 0),
                ),
            )!!
        assertEquals("wallet_amazon_pay_wallet_0000", amazonLoad.counterpartyAccountId)
        assertEquals("Amazon Pay Wallet Load", amazonLoad.merchantDisplayName)

        val phonePeLoad =
            extractor.extract(
                PassbookSmsRecord(
                    smsId = "WL-PP",
                    senderAddress = "JM-KOTAKB-T",
                    body = "Rs.750.00 sent from Kotak A/c XX7788 for PhonePe Wallet load. RRN: 642000000004.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 6, 13, 0),
                ),
            )!!
        assertEquals("wallet_phonepe_wallet_0000", phonePeLoad.counterpartyAccountId)
        assertEquals("PhonePe Wallet Load", phonePeLoad.merchantDisplayName)
    }
}
