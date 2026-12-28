package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import com.mysmsapp.privatesms.core.model.UserTransactionOverride
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PassbookLedgerIndexingTest {
    private val extractor = IndianFinancialSmsExtractor()
    private val engine = PassbookLedgerEngine(extractor)

    @Test
    fun `duplicate debit merge advancing an earlier row timestamp re-sorts summary and updates account snapshot`() {
        val t1 = SamplePassbookCorpus.istEpochMillis(2026, 12, 5, 10, 0)
        val t2 = SamplePassbookCorpus.istEpochMillis(2026, 12, 5, 11, 0)
        val t3 = SamplePassbookCorpus.istEpochMillis(2026, 12, 5, 12, 0)
        val messages =
            listOf(
                PassbookSmsRecord(
                    smsId = "DUP-1-UPI",
                    senderAddress = "AD-HDFCBK-T",
                    body = "INR 500.00 debited from HDFC Bank A/c XX1234 to Swiggy via UPI. UPI Ref 634000112233.",
                    timestampEpochMillis = t1,
                ),
                hdfcDebitSms("MID-TXN", "250.00", "DMart", "634000112244", "40,000.00", t2),
                hdfcDebitSms("DUP-1-BANK", "500.00", "Swiggy", "634000112233", "39,500.00", t3),
            )

        val summary =
            engine.processCorpus(
                messages = messages,
                referenceTimeEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 5, 18, 0),
            )

        assertEquals(2, summary.allTransactions.size)
        assertEquals(listOf("DUP-1-UPI", "MID-TXN"), summary.allTransactions.map { it.sourceSmsId })
        assertEquals(listOf("DUP-1-UPI", "MID-TXN"), summary.settledActivity.map { it.sourceSmsId })
        assertEquals(t3, summary.allTransactions.first().occurredAtEpochMillis)
        assertEquals(75_000L, summary.netSpendPaise)
        val hdfc = summary.accounts.single()
        assertEquals(3_950_000L, hdfc.reportedBalancePaise)
        assertEquals(t3, hdfc.lastSmsTimestampMillis)
    }

    @Test
    fun `open mandate bucket preserves 5-char substring merchant equivalence and removes only matched notice`() {
        val noticeTime = SamplePassbookCorpus.istEpochMillis(2026, 12, 9, 9, 0)
        val debit1Time = SamplePassbookCorpus.istEpochMillis(2026, 12, 10, 9, 30)
        val debit2Time = SamplePassbookCorpus.istEpochMillis(2026, 12, 10, 10, 30)
        val refTime = SamplePassbookCorpus.istEpochMillis(2026, 12, 10, 12, 0)
        val messages =
            listOf(
                mandateNoticeSms("MAND-SPOTIFY", "649.00", "Spotify India", "UMN1001", noticeTime),
                mandateNoticeSms("MAND-CLOUD", "649.00", "CloudDrivePlus", "UMN1002", noticeTime + 60_000L),
                autoPayDebitSms("DEBIT-CLOUD", "649.00", "CloudDrive", "634500112233", "50,000.00", debit1Time),
            )

        val afterFirstDebit = engine.processCorpus(messages = messages, referenceTimeEpochMillis = refTime)
        assertEquals(1, afterFirstDebit.allTransactions.count { it.mandateStatus == MandateLifecycleStatus.SUPERSEDED })
        assertEquals(1, afterFirstDebit.openUpcomingMandates.size)
        assertEquals("MAND-SPOTIFY", afterFirstDebit.openUpcomingMandates.single().sourceSmsId)
        val cloudMandate = afterFirstDebit.allTransactions.first { it.sourceSmsId == "MAND-CLOUD" }
        assertEquals(MandateLifecycleStatus.SUPERSEDED, cloudMandate.mandateStatus)
        val cloudDebit = afterFirstDebit.allTransactions.first { it.sourceSmsId == "DEBIT-CLOUD" }
        assertTrue(cloudDebit.isAutoPayMatched)
        assertEquals(cloudMandate.id, cloudDebit.matchedMandateId)

        val secondDebit = autoPayDebitSms("DEBIT-SPOTIFY", "649.00", "Spotify", "634500112244", "49,351.00", debit2Time)
        val afterSecondDebit = engine.processCorpus(messages = messages + secondDebit, referenceTimeEpochMillis = refTime)
        assertEquals(2, afterSecondDebit.allTransactions.count { it.mandateStatus == MandateLifecycleStatus.SUPERSEDED })
        assertTrue(afterSecondDebit.openUpcomingMandates.isEmpty())
    }

    @Test
    fun `dual-key RuPay pairing selects latest bank transfer across rrn and counterpartyLast4`() {
        val t1 = SamplePassbookCorpus.istEpochMillis(2026, 12, 10, 10, 0)
        val t2 = SamplePassbookCorpus.istEpochMillis(2026, 12, 10, 14, 0)
        val t3 = SamplePassbookCorpus.istEpochMillis(2026, 12, 10, 15, 0)
        val messages =
            listOf(
                bankCardBillSms("BANK-RRN", "5,000.00", "635500001111", "45,000.00", null, t1),
                bankCardBillSms("BANK-CP", "5,000.00", "635500002222", "40,000.00", "9012", t2),
                cardBillReceiptSms("CARD-RECEIPT-BOTH", "5,000.00", "635500001111", "95,000.00", t3),
            )

        val summary = engine.processCorpus(messages, referenceTimeEpochMillis = t3)
        val bankRrnRow = summary.allTransactions.first { it.sourceSmsId == "BANK-RRN" }
        val bankCpRow = summary.allTransactions.first { it.sourceSmsId == "BANK-CP" }
        assertNull(bankRrnRow.pairedSourceSmsId)
        assertEquals("CARD-RECEIPT-BOTH", bankCpRow.pairedSourceSmsId)
    }

    @Test
    fun `dual-key RuPay pairing enforces 48h window only on counterpartyLast4 and not on rrn`() {
        val t1 = SamplePassbookCorpus.istEpochMillis(2026, 12, 10, 10, 0)
        val t2 = SamplePassbookCorpus.istEpochMillis(2026, 12, 10, 14, 0)
        val lateReceiptTime = t1 + PassbookLedgerEngine.FORTY_EIGHT_HOURS_MS + 24L * 60L * 60L * 1000L
        val messages =
            listOf(
                bankCardBillSms("BANK-RRN-OLD", "4,000.00", "635500003333", "46,000.00", null, t1),
                bankCardBillSms("BANK-CP-OLD", "4,000.00", "635500004444", "42,000.00", "9012", t2),
                cardBillReceiptSms("CARD-RECEIPT-LATE", "4,000.00", "635500003333", "96,000.00", lateReceiptTime),
            )

        val summary = engine.processCorpus(messages, referenceTimeEpochMillis = lateReceiptTime)
        val oldRrnRow = summary.allTransactions.first { it.sourceSmsId == "BANK-RRN-OLD" }
        val oldCpRow = summary.allTransactions.first { it.sourceSmsId == "BANK-CP-OLD" }
        assertEquals("CARD-RECEIPT-LATE", oldRrnRow.pairedSourceSmsId)
        assertNull(oldCpRow.pairedSourceSmsId)
    }

    @Test
    fun `buildSummaryFromPersistedRows handles descending and unsorted rows with exact tie-breaking`() {
        val tEarly = SamplePassbookCorpus.istEpochMillis(2026, 12, 10, 9, 0)
        val tTie = SamplePassbookCorpus.istEpochMillis(2026, 12, 12, 14, 0)
        val refTime = SamplePassbookCorpus.istEpochMillis(2026, 12, 15, 18, 0)

        val txEarly = extractor.extract(hdfcDebitSms("P-EARLY", "100.00", "Swiggy", "636000000001", "50,000.00", tEarly))!!
        val txTieFirst = extractor.extract(hdfcDebitSms("P-TIE-1", "200.00", "DMart", "636000000002", "49,800.00", tTie))!!
        val txTieSecond = extractor.extract(hdfcDebitSms("P-TIE-2", "300.00", "BigBasket", "636000000003", "49,500.00", tTie))!!

        val descendingSummary =
            engine.buildSummaryFromPersistedRows(
                transactions = listOf(txTieFirst, txTieSecond, txEarly),
                referenceTimeEpochMillis = refTime,
            )
        assertEquals(listOf("P-TIE-1", "P-TIE-2", "P-EARLY"), descendingSummary.allTransactions.map { it.sourceSmsId })
        assertEquals(60_000L, descendingSummary.netSpendPaise)
        assertEquals(3, descendingSummary.settledExpenseCount)
        assertEquals(4_950_000L, descendingSummary.accounts.single().reportedBalancePaise)
        assertEquals("P-TIE-2", descendingSummary.accounts.single().lastSmsId)

        val unsortedSummary =
            engine.buildSummaryFromPersistedRows(
                transactions = listOf(txTieFirst, txEarly, txTieSecond),
                referenceTimeEpochMillis = refTime,
            )
        assertEquals(listOf("P-TIE-1", "P-TIE-2", "P-EARLY"), unsortedSummary.allTransactions.map { it.sourceSmsId })
        assertEquals(60_000L, unsortedSummary.netSpendPaise)
        assertEquals(4_950_000L, unsortedSummary.accounts.single().reportedBalancePaise)
        assertEquals("P-TIE-2", unsortedSummary.accounts.single().lastSmsId)
    }

    @Test
    fun `buildSettledActivityFromPersistedRows matches summary without full summary rebuild`() {
        val t1 = SamplePassbookCorpus.istEpochMillis(2026, 12, 10, 9, 0)
        val t2 = SamplePassbookCorpus.istEpochMillis(2026, 12, 11, 10, 0)
        val t3 = SamplePassbookCorpus.istEpochMillis(2026, 12, 12, 14, 0)
        val refTime = SamplePassbookCorpus.istEpochMillis(2026, 12, 15, 18, 0)

        val posted = extractor.extract(hdfcDebitSms("SA-POSTED", "500.00", "Swiggy", "636100000001", "50,000.00", t1))!!
        val mandate = extractor.extract(mandateNoticeSms("SA-MANDATE", "649.00", "Spotify", "UMN2001", t2))!!
        val cardBill = extractor.extract(bankCardBillSms("SA-BILL", "5,000.00", "636100000002", "45,000.00", "9012", t3))!!
        val persistedRows = listOf(posted, mandate, cardBill)
        val overrides =
            mapOf(
                posted.id to
                    UserTransactionOverride(
                        transactionId = posted.id,
                        overriddenState = null,
                        overriddenMerchantName = "Swiggy Instamart",
                        overriddenAmountPaise = 55_000L,
                        updatedAtEpochMillis = refTime,
                    ),
                mandate.id to
                    UserTransactionOverride(
                        transactionId = mandate.id,
                        overriddenState = FinancialTransactionState.POSTED_EXPENSE,
                        overriddenMerchantName = null,
                        updatedAtEpochMillis = refTime,
                    ),
            )

        var summaryBuildCalls = 0
        val spyEngine =
            object : PassbookLedgerEngine(extractor) {
                override fun buildSummaryFromPersistedRows(
                    transactions: List<FinancialTransaction>,
                    accounts: List<FinancialAccountRef>,
                    reminders: List<SmartReminderItem>,
                    userOverrides: Map<String, UserTransactionOverride>,
                    referenceTimeEpochMillis: Long?,
                    monthLabelOverride: String?,
                ): MonthlyPassbookSummary {
                    summaryBuildCalls++
                    return super.buildSummaryFromPersistedRows(
                        transactions = transactions,
                        accounts = accounts,
                        reminders = reminders,
                        userOverrides = userOverrides,
                        referenceTimeEpochMillis = referenceTimeEpochMillis,
                        monthLabelOverride = monthLabelOverride,
                    )
                }
            }

        val settledActivity =
            spyEngine.buildSettledActivityFromPersistedRows(
                transactions = persistedRows,
                userOverrides = overrides,
            )
        assertEquals(0, summaryBuildCalls)

        val expectedSummary =
            engine.buildSummaryFromPersistedRows(
                transactions = persistedRows,
                userOverrides = overrides,
                referenceTimeEpochMillis = refTime,
            )
        assertEquals(expectedSummary.settledActivity, settledActivity)

        val withoutOverrides = spyEngine.buildSettledActivityFromPersistedRows(persistedRows)
        assertEquals(0, summaryBuildCalls)
        assertEquals(listOf("SA-BILL", "SA-POSTED"), withoutOverrides.map { it.sourceSmsId })
    }

    @Suppress("LongParameterList")
    private fun hdfcDebitSms(
        smsId: String,
        amount: String,
        merchant: String,
        rrn: String,
        balance: String,
        timestampEpochMillis: Long,
    ): PassbookSmsRecord =
        PassbookSmsRecord(
            smsId = smsId,
            senderAddress = "AD-HDFCBK-T",
            body = "INR $amount debited from HDFC Bank A/c XX1234 to $merchant via UPI. UPI Ref $rrn. Avl Bal: INR $balance.",
            timestampEpochMillis = timestampEpochMillis,
        )

    @Suppress("LongParameterList")
    private fun autoPayDebitSms(
        smsId: String,
        amount: String,
        merchant: String,
        rrn: String,
        balance: String,
        timestampEpochMillis: Long,
    ): PassbookSmsRecord =
        PassbookSmsRecord(
            smsId = smsId,
            senderAddress = "AD-HDFCBK-T",
            body =
                "INR $amount debited from HDFC Bank A/c XX1234 to $merchant " +
                    "via UPI AutoPay. UPI Ref $rrn. Avl Bal: INR $balance.",
            timestampEpochMillis = timestampEpochMillis,
        )

    private fun mandateNoticeSms(
        smsId: String,
        amount: String,
        merchant: String,
        umnPrefix: String,
        timestampEpochMillis: Long,
    ): PassbookSmsRecord =
        PassbookSmsRecord(
            smsId = smsId,
            senderAddress = "AD-HDFCBK-T",
            body =
                "Pre-debit notification: INR $amount will be debited on 10 Dec 2026 " +
                    "from HDFC Bank A/c XX1234 towards $merchant. Mandate Ref: $umnPrefix@okhdfcbank.",
            timestampEpochMillis = timestampEpochMillis,
        )

    @Suppress("LongParameterList")
    private fun bankCardBillSms(
        smsId: String,
        amount: String,
        rrn: String,
        balance: String,
        cardLast4: String?,
        timestampEpochMillis: Long,
    ): PassbookSmsRecord {
        val target =
            if (cardLast4 != null) {
                "towards SBI RuPay Credit Card XX$cardLast4 bill payment"
            } else {
                "to sbicard.bill@sbi for credit card bill payment"
            }
        return PassbookSmsRecord(
            smsId = smsId,
            senderAddress = "AD-HDFCBK-T",
            body = "INR $amount debited from HDFC Bank A/c XX1234 $target. UPI Ref $rrn. Avl Bal: INR $balance.",
            timestampEpochMillis = timestampEpochMillis,
        )
    }

    private fun cardBillReceiptSms(
        smsId: String,
        amount: String,
        rrn: String,
        limit: String,
        timestampEpochMillis: Long,
    ): PassbookSmsRecord =
        PassbookSmsRecord(
            smsId = smsId,
            senderAddress = "VM-SBICRD-T",
            body = "Payment of INR $amount received on SBI RuPay Credit Card XX9012. UPI Ref $rrn. Avl Limit: INR $limit.",
            timestampEpochMillis = timestampEpochMillis,
        )
}
