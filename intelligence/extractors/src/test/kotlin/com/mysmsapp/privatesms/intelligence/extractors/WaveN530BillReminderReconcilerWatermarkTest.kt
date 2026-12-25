package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WaveN530BillReminderReconcilerWatermarkTest {
    private val reconciler = BillReminderReconciler()
    private val dayMs = 24L * 60L * 60L * 1000L
    private val billSmsTs = 1_795_000_000_000L
    private val dueDateTs = billSmsTs + 10L * dayMs

    @Test
    fun `ignores payment matching lastReconciledTransactionId watermark`() {
        val nextDueTs = dueDateTs + 30L * dayMs
        val bill =
            OpenBillReminderCandidate(
                reminderId = "rec-bill-txn-wm",
                status = ReminderStatus.ACTIVE,
                title = "Airtel Broadband Bill",
                providerName = "Airtel",
                amountPaise = 99_900L,
                eventEpochMillis = nextDueTs,
                billSmsTimestampEpochMillis = billSmsTs,
                lastReconciledPaymentEpochMillis = null,
                lastReconciledTransactionId = "txn-airtel-dec",
            )
        val replayedPayment =
            settledPayment(
                id = "txn-airtel-dec",
                occurredAtEpochMillis = dueDateTs - 5L * dayMs,
            )

        val matches = reconciler.reconcile(listOf(bill), listOf(replayedPayment))

        assertTrue(matches.isEmpty())
    }

    @Test
    fun `ignores payments at or before lastReconciledPaymentEpochMillis watermark`() {
        val watermarkTs = billSmsTs + 5L * dayMs
        val nextDueTs = dueDateTs + 30L * dayMs
        val bill =
            OpenBillReminderCandidate(
                reminderId = "rec-bill-ts-wm",
                status = ReminderStatus.ACTIVE,
                title = "Airtel Broadband Bill",
                providerName = "Airtel",
                amountPaise = 99_900L,
                eventEpochMillis = nextDueTs,
                billSmsTimestampEpochMillis = billSmsTs,
                lastReconciledPaymentEpochMillis = watermarkTs,
                lastReconciledTransactionId = "txn-airtel-dec",
            )
        val earlierPayment =
            settledPayment(
                id = "txn-airtel-earlier",
                occurredAtEpochMillis = watermarkTs - 1_000L,
            )
        val equalTimestampPayment =
            settledPayment(
                id = "txn-airtel-same-ts",
                occurredAtEpochMillis = watermarkTs,
            )

        val matches = reconciler.reconcile(listOf(bill), listOf(earlierPayment, equalTimestampPayment))

        assertTrue(matches.isEmpty())
    }

    @Test
    fun `matches newer payment with distinct transactionId after watermark for advanced cycle`() {
        val watermarkTs = billSmsTs + 5L * dayMs
        val nextDueTs = dueDateTs + 30L * dayMs
        val bill =
            OpenBillReminderCandidate(
                reminderId = "rec-bill-next-cycle",
                status = ReminderStatus.ACTIVE,
                title = "Airtel Broadband Bill",
                providerName = "Airtel",
                amountPaise = 99_900L,
                eventEpochMillis = nextDueTs,
                billSmsTimestampEpochMillis = billSmsTs,
                lastReconciledPaymentEpochMillis = watermarkTs,
                lastReconciledTransactionId = "txn-airtel-dec",
            )
        val replayedPriorPayment =
            settledPayment(
                id = "txn-airtel-dec",
                occurredAtEpochMillis = watermarkTs,
            )
        val nextCyclePayment =
            settledPayment(
                id = "txn-airtel-jan",
                occurredAtEpochMillis = nextDueTs - 5L * dayMs,
            )

        val matches = reconciler.reconcile(listOf(bill), listOf(replayedPriorPayment, nextCyclePayment))

        assertEquals(1, matches.size)
        assertEquals("rec-bill-next-cycle", matches.single().reminderId)
        assertEquals("txn-airtel-jan", matches.single().matchedTransactionId)
        assertEquals(nextDueTs - 5L * dayMs, matches.single().matchedPaymentEpochMillis)
    }

    @Test
    fun `watermark-rejected bill does not cause ambiguous tie with another eligible bill`() {
        val paymentTs = billSmsTs + 3L * dayMs
        val alreadyReconciledBill =
            OpenBillReminderCandidate(
                reminderId = "bill-reconciled",
                status = ReminderStatus.ACTIVE,
                title = "Airtel Home",
                providerName = "Airtel",
                amountPaise = 99_900L,
                eventEpochMillis = dueDateTs + 30L * dayMs,
                billSmsTimestampEpochMillis = billSmsTs,
                lastReconciledPaymentEpochMillis = paymentTs,
                lastReconciledTransactionId = "txn-airtel-1",
            )
        val openBill =
            OpenBillReminderCandidate(
                reminderId = "bill-open",
                status = ReminderStatus.ACTIVE,
                title = "Airtel Office",
                providerName = "Airtel",
                amountPaise = 99_900L,
                eventEpochMillis = dueDateTs,
                billSmsTimestampEpochMillis = billSmsTs,
            )
        val payment =
            settledPayment(
                id = "txn-airtel-2",
                occurredAtEpochMillis = paymentTs,
            )

        val matches = reconciler.reconcile(listOf(alreadyReconciledBill, openBill), listOf(payment))

        assertEquals(1, matches.size)
        assertEquals("bill-open", matches.single().reminderId)
        assertEquals("txn-airtel-2", matches.single().matchedTransactionId)
    }

    private fun settledPayment(
        id: String,
        occurredAtEpochMillis: Long,
        amountPaise: Long = 99_900L,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms:$id",
            accountId = "acct_1234",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = "Airtel Broadband",
            merchantNormalized = "airtel",
            merchantDisplayName = "Airtel",
            amountPaise = amountPaise,
            occurredAtEpochMillis = occurredAtEpochMillis,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
        )
}
