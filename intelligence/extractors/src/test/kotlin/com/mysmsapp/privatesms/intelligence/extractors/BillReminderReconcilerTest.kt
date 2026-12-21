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

class BillReminderReconcilerTest {
    private val reconciler = BillReminderReconciler()
    private val dayMs = 24L * 60L * 60L * 1000L
    private val billSmsTs = 1_795_000_000_000L
    private val dueDateTs = billSmsTs + 10L * dayMs

    @Test
    fun `matches CREDIT_CARD_BILL against INTERNAL_TRANSFER by masked card last4 and exact amount`() {
        val bill =
            OpenBillReminderCandidate(
                reminderId = "cc-bill-1",
                status = ReminderStatus.ACTIVE,
                title = "HDFC Bank Credit Card Bill",
                providerName = "HDFC Bank",
                referenceCode = "Card XX4821",
                amountPaise = 2_450_000L,
                eventEpochMillis = dueDateTs,
                billSmsTimestampEpochMillis = billSmsTs,
            )
        val settlement =
            settledPayment(
                id = "txn-cc-1",
                state = FinancialTransactionState.INTERNAL_TRANSFER,
                direction = TransactionDirection.NEUTRAL,
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "9012",
                counterpartyLast4 = "4821",
                merchantRaw = "HDFC Card Bill Settlement",
                merchantNormalized = "hdfccardbillsettlement",
                merchantDisplayName = "HDFC Card Bill Settlement",
                amountPaise = 2_450_000L,
                occurredAtEpochMillis = billSmsTs + 3L * dayMs,
            )

        val matches = reconciler.reconcile(listOf(bill), listOf(settlement))

        assertEquals(1, matches.size)
        assertEquals("cc-bill-1", matches.single().reminderId)
        assertEquals("txn-cc-1", matches.single().matchedTransactionId)
        assertEquals(BillReconciliationMatchReason.CARD_LAST4_AND_AMOUNT, matches.single().matchReason)
    }

    @Test
    fun `matches UTILITY_BILL against POSTED_EXPENSE debit by normalized provider`() {
        val bill =
            OpenBillReminderCandidate(
                reminderId = "util-bill-1",
                status = ReminderStatus.ACTIVE,
                title = "BESCOM Electricity Bill",
                providerName = "BESCOM",
                referenceCode = "CA 12345678",
                amountPaise = 184_000L,
                eventEpochMillis = dueDateTs,
                billSmsTimestampEpochMillis = billSmsTs,
            )
        val payment =
            settledPayment(
                id = "txn-util-1",
                state = FinancialTransactionState.POSTED_EXPENSE,
                direction = TransactionDirection.DEBIT,
                merchantRaw = "BESCOM BLR",
                merchantNormalized = "bescom",
                merchantDisplayName = "BESCOM Electricity",
                amountPaise = 184_000L,
                occurredAtEpochMillis = billSmsTs + 2L * dayMs,
            )

        val matches = reconciler.reconcile(listOf(bill), listOf(payment))

        assertEquals(1, matches.size)
        assertEquals("util-bill-1", matches.single().reminderId)
        assertEquals("txn-util-1", matches.single().matchedTransactionId)
        assertEquals(BillReconciliationMatchReason.PROVIDER_AND_AMOUNT, matches.single().matchReason)
    }

    @Test
    fun `matches LOAN_EMI against POSTED_EXPENSE debit including SUGGESTED bills`() {
        val bill =
            OpenBillReminderCandidate(
                reminderId = "emi-bill-1",
                status = ReminderStatus.SUGGESTED,
                title = "Bajaj Finserv Loan EMI",
                providerName = "Bajaj Finserv",
                referenceCode = "Loan LN88991",
                amountPaise = 850_000L,
                eventEpochMillis = dueDateTs,
                billSmsTimestampEpochMillis = billSmsTs,
            )
        val payment =
            settledPayment(
                id = "txn-emi-1",
                state = FinancialTransactionState.POSTED_EXPENSE,
                direction = TransactionDirection.DEBIT,
                merchantRaw = "Bajaj Finance EMI",
                merchantNormalized = "bajajfinanceemi",
                merchantDisplayName = "Bajaj Finance",
                amountPaise = 850_000L,
                occurredAtEpochMillis = dueDateTs,
            )

        val matches = reconciler.reconcile(listOf(bill), listOf(payment))

        assertEquals(1, matches.size)
        assertEquals("emi-bill-1", matches.single().reminderId)
        assertEquals("txn-emi-1", matches.single().matchedTransactionId)
    }

    @Test
    fun `matches INSURANCE_RENEWAL against POSTED_EXPENSE debit`() {
        val bill =
            OpenBillReminderCandidate(
                reminderId = "ins-bill-1",
                status = ReminderStatus.ACTIVE,
                title = "LIC Policy Renewal",
                providerName = "LIC",
                referenceCode = "Policy 55667788",
                amountPaise = 1_200_000L,
                eventEpochMillis = dueDateTs,
                billSmsTimestampEpochMillis = billSmsTs,
            )
        val payment =
            settledPayment(
                id = "txn-ins-1",
                state = FinancialTransactionState.POSTED_EXPENSE,
                direction = TransactionDirection.DEBIT,
                merchantRaw = "LIC India Premium",
                merchantNormalized = "licpremium",
                merchantDisplayName = "LIC Premium",
                amountPaise = 1_200_000L,
                occurredAtEpochMillis = dueDateTs + 2L * dayMs,
            )

        val matches = reconciler.reconcile(listOf(bill), listOf(payment))

        assertEquals(1, matches.size)
        assertEquals("ins-bill-1", matches.single().reminderId)
        assertEquals("txn-ins-1", matches.single().matchedTransactionId)
    }

    @Test
    fun `skips partial payments and bills with missing amountPaise`() {
        val bill =
            OpenBillReminderCandidate(
                reminderId = "cc-partial-1",
                status = ReminderStatus.ACTIVE,
                title = "HDFC Bank Credit Card Bill",
                providerName = "HDFC Bank",
                referenceCode = "Card XX4821",
                amountPaise = 2_450_000L,
                eventEpochMillis = dueDateTs,
                billSmsTimestampEpochMillis = billSmsTs,
            )
        val billWithoutAmount =
            bill.copy(
                reminderId = "cc-no-amount",
                amountPaise = null,
            )
        val partialPayment =
            settledPayment(
                id = "txn-partial-1",
                state = FinancialTransactionState.INTERNAL_TRANSFER,
                direction = TransactionDirection.NEUTRAL,
                counterpartyLast4 = "4821",
                merchantRaw = "HDFC Card Bill Settlement",
                merchantNormalized = "hdfccardbillsettlement",
                merchantDisplayName = "HDFC Card Bill Settlement",
                amountPaise = 500_000L,
                occurredAtEpochMillis = billSmsTs + dayMs,
            )

        val matches = reconciler.reconcile(listOf(bill, billWithoutAmount), listOf(partialPayment))

        assertTrue(matches.isEmpty())
    }

    @Test
    fun `skips out-of-window payments before bill SMS or past grace window`() {
        val bill =
            OpenBillReminderCandidate(
                reminderId = "util-window-1",
                status = ReminderStatus.ACTIVE,
                title = "BESCOM Electricity Bill",
                providerName = "BESCOM",
                amountPaise = 184_000L,
                eventEpochMillis = dueDateTs,
                billSmsTimestampEpochMillis = billSmsTs,
            )
        val paymentBeforeBillSms =
            settledPayment(
                id = "txn-early",
                state = FinancialTransactionState.POSTED_EXPENSE,
                direction = TransactionDirection.DEBIT,
                merchantRaw = "BESCOM",
                merchantNormalized = "bescom",
                merchantDisplayName = "BESCOM",
                amountPaise = 184_000L,
                occurredAtEpochMillis = billSmsTs - 60_000L,
            )
        val paymentAfterGraceWindow =
            paymentBeforeBillSms.copy(
                id = "txn-late",
                occurredAtEpochMillis = dueDateTs + BillReminderReconciler.DEFAULT_POST_DUE_GRACE_WINDOW_MILLIS + 1L,
            )

        val matches = reconciler.reconcile(listOf(bill), listOf(paymentBeforeBillSms, paymentAfterGraceWindow))

        assertTrue(matches.isEmpty())
    }

    @Test
    fun `skips ambiguous multi-bill ties when one payment matches more than one open bill`() {
        val billOne =
            OpenBillReminderCandidate(
                reminderId = "util-tie-1",
                status = ReminderStatus.ACTIVE,
                title = "BESCOM Electricity Bill Home",
                providerName = "BESCOM",
                amountPaise = 184_000L,
                eventEpochMillis = dueDateTs,
                billSmsTimestampEpochMillis = billSmsTs,
            )
        val billTwo =
            OpenBillReminderCandidate(
                reminderId = "util-tie-2",
                status = ReminderStatus.ACTIVE,
                title = "BESCOM Electricity Bill Office",
                providerName = "BESCOM",
                amountPaise = 184_000L,
                eventEpochMillis = dueDateTs + dayMs,
                billSmsTimestampEpochMillis = billSmsTs,
            )
        val payment =
            settledPayment(
                id = "txn-tie-1",
                state = FinancialTransactionState.POSTED_EXPENSE,
                direction = TransactionDirection.DEBIT,
                merchantRaw = "BESCOM",
                merchantNormalized = "bescom",
                merchantDisplayName = "BESCOM",
                amountPaise = 184_000L,
                occurredAtEpochMillis = billSmsTs + 2L * dayMs,
            )

        val matches = reconciler.reconcile(listOf(billOne, billTwo), listOf(payment))

        assertTrue(matches.isEmpty())
    }

    @Test
    fun `excludes VAULT_OWNED and TRASH_OWNED bills and honors manual user overrides`() {
        val vaultedBill =
            OpenBillReminderCandidate(
                reminderId = "vault-bill-1",
                status = ReminderStatus.ACTIVE,
                title = "BESCOM Electricity Bill",
                providerName = "BESCOM",
                amountPaise = 184_000L,
                eventEpochMillis = dueDateTs,
                billSmsTimestampEpochMillis = billSmsTs,
                isVaultOrTrashOwned = true,
            )
        val reopenedBill =
            OpenBillReminderCandidate(
                reminderId = "reopened-bill-1",
                status = ReminderStatus.ACTIVE,
                title = "Airtel Postpaid Bill",
                providerName = "Airtel",
                amountPaise = 99_900L,
                eventEpochMillis = dueDateTs,
                billSmsTimestampEpochMillis = billSmsTs,
                userModifiedAtEpochMillis = billSmsTs + 5L * dayMs,
            )
        val bescomPayment =
            settledPayment(
                id = "txn-vault",
                state = FinancialTransactionState.POSTED_EXPENSE,
                direction = TransactionDirection.DEBIT,
                merchantRaw = "BESCOM",
                merchantNormalized = "bescom",
                merchantDisplayName = "BESCOM",
                amountPaise = 184_000L,
                occurredAtEpochMillis = billSmsTs + 2L * dayMs,
            )
        val airtelPayment =
            settledPayment(
                id = "txn-reopened",
                state = FinancialTransactionState.POSTED_EXPENSE,
                direction = TransactionDirection.DEBIT,
                merchantRaw = "Airtel Postpaid",
                merchantNormalized = "airtelpostpaid",
                merchantDisplayName = "Airtel Postpaid",
                amountPaise = 99_900L,
                occurredAtEpochMillis = billSmsTs + 3L * dayMs,
            )

        val matches =
            reconciler.reconcile(
                openReminders = listOf(vaultedBill, reopenedBill),
                transactions = listOf(bescomPayment, airtelPayment),
            )

        assertTrue(matches.isEmpty())
    }

    @Test
    fun `excludes wallet load internal transfers and credit refunds`() {
        val bill =
            OpenBillReminderCandidate(
                reminderId = "wallet-test-1",
                status = ReminderStatus.ACTIVE,
                title = "BESCOM Electricity Bill",
                providerName = "BESCOM",
                amountPaise = 184_000L,
                eventEpochMillis = dueDateTs,
                billSmsTimestampEpochMillis = billSmsTs,
            )
        val walletLoad =
            settledPayment(
                id = "txn-wallet",
                state = FinancialTransactionState.INTERNAL_TRANSFER,
                direction = TransactionDirection.NEUTRAL,
                paymentRail = PaymentRail.WALLET,
                accountKind = AccountKind.WALLET,
                merchantRaw = "BESCOM",
                merchantNormalized = "bescom",
                merchantDisplayName = "BESCOM",
                amountPaise = 184_000L,
                occurredAtEpochMillis = billSmsTs + dayMs,
            )
        val creditRefund =
            settledPayment(
                id = "txn-credit",
                state = FinancialTransactionState.POSTED_EXPENSE,
                direction = TransactionDirection.CREDIT,
                merchantRaw = "BESCOM",
                merchantNormalized = "bescom",
                merchantDisplayName = "BESCOM",
                amountPaise = 184_000L,
                occurredAtEpochMillis = billSmsTs + dayMs,
            )

        val matches = reconciler.reconcile(listOf(bill), listOf(walletLoad, creditRefund))

        assertTrue(matches.isEmpty())
    }

    @Suppress("LongParameterList")
    private fun settledPayment(
        id: String,
        state: FinancialTransactionState,
        direction: TransactionDirection,
        merchantRaw: String,
        merchantNormalized: String,
        merchantDisplayName: String,
        amountPaise: Long,
        occurredAtEpochMillis: Long,
        accountKind: AccountKind = AccountKind.BANK_ACCOUNT,
        paymentRail: PaymentRail = PaymentRail.UPI,
        last4: String = "1234",
        counterpartyLast4: String? = null,
        institution: String = "HDFC Bank",
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms:$id",
            accountId = "acct_$last4",
            institution = institution,
            accountKind = accountKind,
            last4 = last4,
            counterpartyLast4 = counterpartyLast4,
            state = state,
            merchantRaw = merchantRaw,
            merchantNormalized = merchantNormalized,
            merchantDisplayName = merchantDisplayName,
            amountPaise = amountPaise,
            occurredAtEpochMillis = occurredAtEpochMillis,
            paymentRail = paymentRail,
            direction = direction,
        )
}
