package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@Suppress("TooManyFunctions")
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
    fun `matches partial payments for bills with amountPaise and skips bills with missing amountPaise`() {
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

        assertEquals(1, matches.size)
        val match = matches.single()
        assertEquals("cc-partial-1", match.reminderId)
        assertEquals("txn-partial-1", match.matchedTransactionId)
        assertEquals(500_000L, match.matchedAmountPaise)
        assertTrue(match.isPartialPayment)
    }

    @Test
    fun `matches sequential partial payments until cumulative payments settle the remaining balance`() {
        val bill =
            OpenBillReminderCandidate(
                reminderId = "cc-split-1",
                status = ReminderStatus.ACTIVE,
                title = "HDFC Bank Credit Card Bill",
                providerName = "HDFC Bank",
                referenceCode = "Card XX4821",
                amountPaise = 500_000L,
                eventEpochMillis = dueDateTs,
                billSmsTimestampEpochMillis = billSmsTs,
            )
        val firstPartial =
            settledPayment(
                id = "txn-split-1",
                state = FinancialTransactionState.INTERNAL_TRANSFER,
                direction = TransactionDirection.NEUTRAL,
                counterpartyLast4 = "4821",
                merchantRaw = "HDFC Card Bill Settlement",
                merchantNormalized = "hdfccardbillsettlement",
                merchantDisplayName = "HDFC Card Bill Settlement",
                amountPaise = 200_000L,
                occurredAtEpochMillis = billSmsTs + dayMs,
            )
        val secondSettling =
            firstPartial.copy(
                id = "txn-split-2",
                amountPaise = 300_000L,
                occurredAtEpochMillis = billSmsTs + 2L * dayMs,
            )
        val excessAfterSettled =
            firstPartial.copy(
                id = "txn-split-3",
                amountPaise = 50_000L,
                occurredAtEpochMillis = billSmsTs + 3L * dayMs,
            )

        val matches = reconciler.reconcile(listOf(bill), listOf(firstPartial, secondSettling, excessAfterSettled))

        assertEquals(2, matches.size)
        assertEquals("txn-split-1", matches[0].matchedTransactionId)
        assertEquals(200_000L, matches[0].matchedAmountPaise)
        assertTrue(matches[0].isPartialPayment)
        assertEquals("txn-split-2", matches[1].matchedTransactionId)
        assertEquals(300_000L, matches[1].matchedAmountPaise)
        assertFalse(matches[1].isPartialPayment)
    }

    @Test
    fun `skips already reconciled transaction IDs and payments exceeding remaining balance`() {
        val bill =
            OpenBillReminderCandidate(
                reminderId = "cc-dedup-1",
                status = ReminderStatus.ACTIVE,
                title = "HDFC Bank Credit Card Bill",
                providerName = "HDFC Bank",
                referenceCode = "Card XX4821",
                amountPaise = 500_000L,
                paidAmountPaise = 300_000L,
                reconciledTransactionIds = setOf("txn-already-logged"),
                eventEpochMillis = dueDateTs,
                billSmsTimestampEpochMillis = billSmsTs,
            )
        val duplicateTxn =
            settledPayment(
                id = "txn-already-logged",
                state = FinancialTransactionState.INTERNAL_TRANSFER,
                direction = TransactionDirection.NEUTRAL,
                counterpartyLast4 = "4821",
                merchantRaw = "HDFC Card Bill Settlement",
                merchantNormalized = "hdfccardbillsettlement",
                merchantDisplayName = "HDFC Card Bill Settlement",
                amountPaise = 200_000L,
                occurredAtEpochMillis = billSmsTs + dayMs,
            )
        val exceedsRemainingTxn =
            duplicateTxn.copy(
                id = "txn-too-large",
                amountPaise = 250_000L,
            )

        val matches = reconciler.reconcile(listOf(bill), listOf(duplicateTxn, exceedsRemainingTxn))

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

    @Test
    fun `treats overridden bill as ambiguous tie when another open bill also matches`() {
        val overriddenBill =
            OpenBillReminderCandidate(
                reminderId = "tie-override-1",
                status = ReminderStatus.ACTIVE,
                title = "BESCOM Electricity Bill Home",
                providerName = "BESCOM",
                amountPaise = 184_000L,
                eventEpochMillis = dueDateTs,
                billSmsTimestampEpochMillis = billSmsTs,
                userModifiedAtEpochMillis = billSmsTs + 5L * dayMs,
            )
        val openBill =
            OpenBillReminderCandidate(
                reminderId = "tie-override-2",
                status = ReminderStatus.ACTIVE,
                title = "BESCOM Electricity Bill Office",
                providerName = "BESCOM",
                amountPaise = 184_000L,
                eventEpochMillis = dueDateTs + dayMs,
                billSmsTimestampEpochMillis = billSmsTs,
            )
        val payment =
            settledPayment(
                id = "txn-tie-override",
                state = FinancialTransactionState.POSTED_EXPENSE,
                direction = TransactionDirection.DEBIT,
                merchantRaw = "BESCOM",
                merchantNormalized = "bescom",
                merchantDisplayName = "BESCOM",
                amountPaise = 184_000L,
                occurredAtEpochMillis = billSmsTs + 2L * dayMs,
            )

        val matches = reconciler.reconcile(listOf(overriddenBill, openBill), listOf(payment))

        assertTrue(matches.isEmpty())
    }

    @Test
    fun `prefers CARD_LAST4_AND_AMOUNT over PROVIDER_AND_AMOUNT including RuPay card last4`() {
        val rupayBill =
            OpenBillReminderCandidate(
                reminderId = "rupay-precedence-1",
                status = ReminderStatus.ACTIVE,
                title = "ICICI RuPay Credit Card Bill",
                providerName = "ICICI Bank",
                referenceCode = "Card XX7744",
                amountPaise = 420_000L,
                eventEpochMillis = dueDateTs,
                billSmsTimestampEpochMillis = billSmsTs,
            )
        val rupaySettlement =
            settledPayment(
                id = "txn-rupay-1",
                state = FinancialTransactionState.INTERNAL_TRANSFER,
                direction = TransactionDirection.NEUTRAL,
                accountKind = AccountKind.RUPAY_CREDIT_CARD,
                last4 = "7744",
                counterpartyLast4 = null,
                institution = "ICICI Bank",
                merchantRaw = "ICICI Bank Credit Card Bill",
                merchantNormalized = "icicibankcreditcardbill",
                merchantDisplayName = "ICICI Bank",
                amountPaise = 420_000L,
                occurredAtEpochMillis = billSmsTs + dayMs,
            )

        val matches = reconciler.reconcile(listOf(rupayBill), listOf(rupaySettlement))

        assertEquals(1, matches.size)
        assertEquals("rupay-precedence-1", matches.single().reminderId)
        assertEquals("txn-rupay-1", matches.single().matchedTransactionId)
        assertEquals(BillReconciliationMatchReason.CARD_LAST4_AND_AMOUNT, matches.single().matchReason)
    }

    @Test
    fun `orders competing payments deterministically by timestamp then id and skips matched bills`() {
        val billOne =
            OpenBillReminderCandidate(
                reminderId = "order-bill-1",
                status = ReminderStatus.ACTIVE,
                title = "HDFC Card Bill",
                providerName = "HDFC Bank",
                referenceCode = "Card XX1111",
                amountPaise = 300_000L,
                eventEpochMillis = dueDateTs,
                billSmsTimestampEpochMillis = billSmsTs,
            )
        val billTwo =
            billOne.copy(
                reminderId = "order-bill-2",
                title = "HDFC Card Bill 2",
                referenceCode = "Card XX2222",
            )
        val laterById =
            settledPayment(
                id = "txn-b",
                state = FinancialTransactionState.INTERNAL_TRANSFER,
                direction = TransactionDirection.NEUTRAL,
                counterpartyLast4 = "2222",
                merchantRaw = "Card Bill Settlement",
                merchantNormalized = "cardbillsettlement",
                merchantDisplayName = "Card Bill Settlement",
                amountPaise = 300_000L,
                occurredAtEpochMillis = billSmsTs + 2L * dayMs,
            )
        val earlierById =
            laterById.copy(
                id = "txn-a",
                counterpartyLast4 = "1111",
            )
        val duplicateLaterPayment =
            earlierById.copy(
                id = "txn-c",
                occurredAtEpochMillis = billSmsTs + 3L * dayMs,
            )

        val matches =
            reconciler.reconcile(
                openReminders = listOf(billOne, billTwo),
                transactions = listOf(duplicateLaterPayment, laterById, earlierById),
            )

        assertEquals(listOf("order-bill-1", "order-bill-2"), matches.map { it.reminderId })
        assertEquals(listOf("txn-a", "txn-b"), matches.map { it.matchedTransactionId })
    }

    @Test
    fun `reconciles large shared-amount batch accurately`() {
        val sharedAmountPaise = 199_900L
        val billCount = 200
        val paymentCount = 2_000

        val bills =
            (0 until billCount).map { index ->
                val padded = index.toString().padStart(3, '0')
                val last4 = (1000 + index).toString()
                OpenBillReminderCandidate(
                    reminderId = "shared-bill-$index",
                    status = ReminderStatus.ACTIVE,
                    title = "Provider$padded Credit Card Bill",
                    providerName = "Provider$padded Bank",
                    referenceCode = "Card XX$last4",
                    amountPaise = sharedAmountPaise,
                    eventEpochMillis = dueDateTs,
                    billSmsTimestampEpochMillis = billSmsTs,
                )
            }

        val payments =
            (0 until paymentCount).map { index ->
                val isMatching = index < billCount
                val padded = index.toString().padStart(3, '0')
                val last4 = if (isMatching) (1000 + index).toString() else "9999"
                val provider = if (isMatching) "Provider$padded" else "OtherMerchant$padded"
                settledPayment(
                    id = "txn-batch-${index.toString().padStart(4, '0')}",
                    state = FinancialTransactionState.INTERNAL_TRANSFER,
                    direction = TransactionDirection.NEUTRAL,
                    counterpartyLast4 = last4,
                    merchantRaw = "$provider Card Settlement",
                    merchantNormalized = provider.lowercase(),
                    merchantDisplayName = provider,
                    amountPaise = sharedAmountPaise,
                    occurredAtEpochMillis = billSmsTs + dayMs + index * 1_000L,
                )
            }

        val matches = reconciler.reconcile(bills, payments.reversed())

        assertEquals(billCount, matches.size)
        assertEquals((0 until billCount).map { "shared-bill-$it" }, matches.map { it.reminderId })
        assertTrue(matches.all { it.matchReason == BillReconciliationMatchReason.CARD_LAST4_AND_AMOUNT })
    }
}

class ExactBalancePrecedenceBillReminderReconcilerTest {
    private val reconciler = BillReminderReconciler()
    private val dayMs = 24L * 60L * 60L * 1000L
    private val billSmsTs = 1_795_000_000_000L
    private val dueDateTs = billSmsTs + 10L * dayMs

    @Test
    fun `prefers unique exact-balance match over larger open bills regardless of bill order`() {
        val exactBill =
            OpenBillReminderCandidate(
                reminderId = "bescom-exact",
                status = ReminderStatus.ACTIVE,
                title = "BESCOM Electricity Bill 1",
                providerName = "BESCOM",
                amountPaise = 100_100L,
                eventEpochMillis = dueDateTs,
                billSmsTimestampEpochMillis = billSmsTs,
            )
        val largerBillOne =
            exactBill.copy(
                reminderId = "bescom-larger-1",
                title = "BESCOM Electricity Bill 2",
                amountPaise = 100_200L,
            )
        val largerBillTwo =
            exactBill.copy(
                reminderId = "bescom-larger-2",
                title = "BESCOM Electricity Bill 3",
                amountPaise = 100_300L,
            )
        val payment =
            settledPayment(
                id = "txn-bescom-exact",
                state = FinancialTransactionState.POSTED_EXPENSE,
                direction = TransactionDirection.DEBIT,
                merchantRaw = "BESCOM",
                merchantNormalized = "bescom",
                merchantDisplayName = "BESCOM",
                amountPaise = 100_100L,
                occurredAtEpochMillis = billSmsTs + dayMs,
            )

        val exactFirstMatches = reconciler.reconcile(listOf(exactBill, largerBillOne, largerBillTwo), listOf(payment))
        val exactLastMatches = reconciler.reconcile(listOf(largerBillOne, largerBillTwo, exactBill), listOf(payment))

        for (matches in listOf(exactFirstMatches, exactLastMatches)) {
            assertEquals(1, matches.size)
            val match = matches.single()
            assertEquals("bescom-exact", match.reminderId)
            assertEquals("txn-bescom-exact", match.matchedTransactionId)
            assertEquals(100_100L, match.matchedAmountPaise)
            assertFalse(match.isPartialPayment)
            assertEquals(BillReconciliationMatchReason.PROVIDER_AND_AMOUNT, match.matchReason)
        }
    }

    @Test
    fun `skips auto-reconciliation on exact-balance ties even when larger open bills also exist`() {
        val exactBillOne =
            OpenBillReminderCandidate(
                reminderId = "bescom-exact-tie-1",
                status = ReminderStatus.ACTIVE,
                title = "BESCOM Electricity Bill 1",
                providerName = "BESCOM",
                amountPaise = 100_100L,
                eventEpochMillis = dueDateTs,
                billSmsTimestampEpochMillis = billSmsTs,
            )
        val exactBillTwo =
            exactBillOne.copy(
                reminderId = "bescom-exact-tie-2",
                title = "BESCOM Electricity Bill 2",
            )
        val largerBill =
            exactBillOne.copy(
                reminderId = "bescom-larger",
                title = "BESCOM Electricity Bill 3",
                amountPaise = 150_000L,
            )
        val payment =
            settledPayment(
                id = "txn-exact-tie",
                state = FinancialTransactionState.POSTED_EXPENSE,
                direction = TransactionDirection.DEBIT,
                merchantRaw = "BESCOM",
                merchantNormalized = "bescom",
                merchantDisplayName = "BESCOM",
                amountPaise = 100_100L,
                occurredAtEpochMillis = billSmsTs + dayMs,
            )

        val matches = reconciler.reconcile(listOf(largerBill, exactBillOne, exactBillTwo), listOf(payment))

        assertTrue(matches.isEmpty())
    }

    @Test
    fun `skips auto-reconciliation on partial-balance ties when no exact-balance match exists`() {
        val largerBillOne =
            OpenBillReminderCandidate(
                reminderId = "bescom-partial-tie-1",
                status = ReminderStatus.ACTIVE,
                title = "BESCOM Electricity Bill 1",
                providerName = "BESCOM",
                amountPaise = 200_000L,
                eventEpochMillis = dueDateTs,
                billSmsTimestampEpochMillis = billSmsTs,
            )
        val largerBillTwo =
            largerBillOne.copy(
                reminderId = "bescom-partial-tie-2",
                title = "BESCOM Electricity Bill 2",
                amountPaise = 300_000L,
            )
        val payment =
            settledPayment(
                id = "txn-partial-tie",
                state = FinancialTransactionState.POSTED_EXPENSE,
                direction = TransactionDirection.DEBIT,
                merchantRaw = "BESCOM",
                merchantNormalized = "bescom",
                merchantDisplayName = "BESCOM",
                amountPaise = 100_000L,
                occurredAtEpochMillis = billSmsTs + dayMs,
            )

        val matches = reconciler.reconcile(listOf(largerBillOne, largerBillTwo), listOf(payment))

        assertTrue(matches.isEmpty())
    }

    @Test
    fun `matches unique partial-balance bill when no exact-balance match exists`() {
        val smallerBill =
            OpenBillReminderCandidate(
                reminderId = "bescom-smaller",
                status = ReminderStatus.ACTIVE,
                title = "BESCOM Electricity Bill Small",
                providerName = "BESCOM",
                amountPaise = 50_000L,
                eventEpochMillis = dueDateTs,
                billSmsTimestampEpochMillis = billSmsTs,
            )
        val largerBill =
            smallerBill.copy(
                reminderId = "bescom-unique-partial",
                title = "BESCOM Electricity Bill Large",
                amountPaise = 250_000L,
            )
        val payment =
            settledPayment(
                id = "txn-unique-partial",
                state = FinancialTransactionState.POSTED_EXPENSE,
                direction = TransactionDirection.DEBIT,
                merchantRaw = "BESCOM",
                merchantNormalized = "bescom",
                merchantDisplayName = "BESCOM",
                amountPaise = 100_000L,
                occurredAtEpochMillis = billSmsTs + dayMs,
            )

        val matches = reconciler.reconcile(listOf(smallerBill, largerBill), listOf(payment))

        assertEquals(1, matches.size)
        val match = matches.single()
        assertEquals("bescom-unique-partial", match.reminderId)
        assertEquals("txn-unique-partial", match.matchedTransactionId)
        assertEquals(100_000L, match.matchedAmountPaise)
        assertTrue(match.isPartialPayment)
    }

    @Test
    fun `prefers reduced exact remaining balance after prior partial payment over larger open bill`() {
        val partiallyPaidBill =
            OpenBillReminderCandidate(
                reminderId = "bescom-reduced-exact",
                status = ReminderStatus.ACTIVE,
                title = "BESCOM Electricity Bill 1",
                providerName = "BESCOM",
                amountPaise = 500_000L,
                paidAmountPaise = 200_000L,
                eventEpochMillis = dueDateTs,
                billSmsTimestampEpochMillis = billSmsTs,
            )
        val largerOpenBill =
            OpenBillReminderCandidate(
                reminderId = "bescom-larger-open",
                status = ReminderStatus.ACTIVE,
                title = "BESCOM Electricity Bill 2",
                providerName = "BESCOM",
                amountPaise = 600_000L,
                eventEpochMillis = dueDateTs,
                billSmsTimestampEpochMillis = billSmsTs,
            )
        val settlingPayment =
            settledPayment(
                id = "txn-reduced-exact",
                state = FinancialTransactionState.POSTED_EXPENSE,
                direction = TransactionDirection.DEBIT,
                merchantRaw = "BESCOM",
                merchantNormalized = "bescom",
                merchantDisplayName = "BESCOM",
                amountPaise = 300_000L,
                occurredAtEpochMillis = billSmsTs + dayMs,
            )

        val matches = reconciler.reconcile(listOf(largerOpenBill, partiallyPaidBill), listOf(settlingPayment))

        assertEquals(1, matches.size)
        val match = matches.single()
        assertEquals("bescom-reduced-exact", match.reminderId)
        assertEquals("txn-reduced-exact", match.matchedTransactionId)
        assertEquals(300_000L, match.matchedAmountPaise)
        assertFalse(match.isPartialPayment)
    }
}

@Suppress("TooManyFunctions")
class IndexedBillReminderReconcilerTest {
    private val reconciler = BillReminderReconciler()
    private val dayMs = 24L * 60L * 60L * 1000L
    private val billSmsTs = 1_795_000_000_000L
    private val dueDateTs = billSmsTs + 10L * dayMs

    @Test
    fun `skips ambiguous multi-bill tie when two open bills match the same card last4`() {
        val billOne =
            OpenBillReminderCandidate(
                reminderId = "card-tie-1",
                status = ReminderStatus.ACTIVE,
                title = "HDFC Card Bill 1",
                providerName = "HDFC Bank",
                referenceCode = "Card XX4821",
                amountPaise = 250_000L,
                eventEpochMillis = dueDateTs,
                billSmsTimestampEpochMillis = billSmsTs,
            )
        val billTwo =
            billOne.copy(
                reminderId = "card-tie-2",
                title = "HDFC Card Bill 2",
                providerName = "Other Issuer",
                eventEpochMillis = dueDateTs + dayMs,
            )
        val payment =
            settledPayment(
                id = "txn-card-tie",
                state = FinancialTransactionState.INTERNAL_TRANSFER,
                direction = TransactionDirection.NEUTRAL,
                counterpartyLast4 = "4821",
                merchantRaw = "Card Bill Settlement",
                merchantNormalized = "cardbillsettlement",
                merchantDisplayName = "Card Bill Settlement",
                amountPaise = 250_000L,
                occurredAtEpochMillis = billSmsTs + dayMs,
            )

        val matches = reconciler.reconcile(listOf(billOne, billTwo), listOf(payment))

        assertTrue(matches.isEmpty())
    }

    @Test
    fun `skips ambiguous cross-index tie when one bill matches card last4 and another matches provider`() {
        val cardMatchedBill =
            OpenBillReminderCandidate(
                reminderId = "cross-tie-card",
                status = ReminderStatus.ACTIVE,
                title = "Axis Credit Card Bill",
                providerName = "Axis Bank",
                referenceCode = "Card XX4821",
                amountPaise = 250_000L,
                eventEpochMillis = dueDateTs,
                billSmsTimestampEpochMillis = billSmsTs,
            )
        val providerMatchedBill =
            OpenBillReminderCandidate(
                reminderId = "cross-tie-provider",
                status = ReminderStatus.ACTIVE,
                title = "HDFC Credit Card Bill",
                providerName = "HDFC Bank",
                referenceCode = "Card XX9999",
                amountPaise = 250_000L,
                eventEpochMillis = dueDateTs,
                billSmsTimestampEpochMillis = billSmsTs,
            )
        val payment =
            settledPayment(
                id = "txn-cross-tie",
                state = FinancialTransactionState.INTERNAL_TRANSFER,
                direction = TransactionDirection.NEUTRAL,
                counterpartyLast4 = "4821",
                merchantRaw = "HDFC Bank Card Settlement",
                merchantNormalized = "hdfc",
                merchantDisplayName = "HDFC Bank",
                amountPaise = 250_000L,
                occurredAtEpochMillis = billSmsTs + 2L * dayMs,
            )

        val matches = reconciler.reconcile(listOf(cardMatchedBill, providerMatchedBill), listOf(payment))

        assertTrue(matches.isEmpty())
    }

    @Test
    fun `deduplicates single bill matching both card last4 and multiple provider keys without false tie`() {
        val bill =
            OpenBillReminderCandidate(
                reminderId = "dedup-card-provider",
                status = ReminderStatus.ACTIVE,
                title = "HDFC Bank Credit Card Bill",
                providerName = "HDFC Bank",
                referenceCode = "Card XX4821",
                amountPaise = 310_000L,
                eventEpochMillis = dueDateTs,
                billSmsTimestampEpochMillis = billSmsTs,
            )
        val payment =
            settledPayment(
                id = "txn-dedup-both",
                state = FinancialTransactionState.INTERNAL_TRANSFER,
                direction = TransactionDirection.NEUTRAL,
                accountKind = AccountKind.CREDIT_CARD,
                last4 = "4821",
                counterpartyLast4 = "4821",
                institution = "HDFC Bank",
                merchantRaw = "HDFC Bank Card Settlement",
                merchantNormalized = "hdfcbank",
                merchantDisplayName = "HDFC",
                amountPaise = 310_000L,
                occurredAtEpochMillis = billSmsTs + dayMs,
            )

        val matches = reconciler.reconcile(listOf(bill), listOf(payment))

        assertEquals(1, matches.size)
        assertEquals("dedup-card-provider", matches.single().reminderId)
        assertEquals(BillReconciliationMatchReason.CARD_LAST4_AND_AMOUNT, matches.single().matchReason)
    }

    @Test
    fun `reconciles partial payments across indexed card and provider bills`() {
        val cardBill =
            openBill(
                reminderId = "partial-card-bill",
                title = "Axis Card Bill",
                providerName = "Axis Bank",
                referenceCode = "Card XX3344",
                amountPaise = 500_000L,
            )
        val providerBill =
            openBill(reminderId = "partial-provider-bill", title = "BESCOM Bill", providerName = "BESCOM", amountPaise = 200_000L)
        val cardFirst =
            settledPayment(
                id = "txn-p-card-1",
                state = FinancialTransactionState.INTERNAL_TRANSFER,
                direction = TransactionDirection.NEUTRAL,
                counterpartyLast4 = "3344",
                merchantRaw = "Card Settlement",
                merchantNormalized = "cardsettlement",
                merchantDisplayName = "Card Settlement",
                amountPaise = 200_000L,
                occurredAtEpochMillis = billSmsTs + dayMs,
            )
        val providerFirst =
            settledPayment(
                id = "txn-p-prov-1",
                state = FinancialTransactionState.POSTED_EXPENSE,
                direction = TransactionDirection.DEBIT,
                merchantRaw = "BESCOM Electricity",
                merchantNormalized = "bescom",
                merchantDisplayName = "BESCOM",
                amountPaise = 80_000L,
                occurredAtEpochMillis = billSmsTs + 2L * dayMs,
            )
        val cardSecond = cardFirst.copy(id = "txn-p-card-2", amountPaise = 300_000L, occurredAtEpochMillis = billSmsTs + 3L * dayMs)
        val providerSecond =
            providerFirst.copy(id = "txn-p-prov-2", amountPaise = 120_000L, occurredAtEpochMillis = billSmsTs + 4L * dayMs)

        val matches = reconciler.reconcile(listOf(cardBill, providerBill), listOf(cardFirst, providerFirst, cardSecond, providerSecond))

        assertEquals(4, matches.size)
        assertEquals(listOf(true, true, false, false), matches.map { it.isPartialPayment })
        assertEquals(
            listOf(
                BillReconciliationMatchReason.CARD_LAST4_AND_AMOUNT,
                BillReconciliationMatchReason.PROVIDER_AND_AMOUNT,
                BillReconciliationMatchReason.CARD_LAST4_AND_AMOUNT,
                BillReconciliationMatchReason.PROVIDER_AND_AMOUNT,
            ),
            matches.map { it.matchReason },
        )
    }

    @Test
    fun `prunes unmatchable bills and out-of-window payments before matching`() {
        val emptyWindowBill =
            openBill(
                reminderId = "empty-window-bill",
                title = "Stale BESCOM Bill",
                providerName = "BESCOM",
                amountPaise = 500_000L,
                billSmsTimestampEpochMillis = dueDateTs + BillReminderReconciler.DEFAULT_POST_DUE_GRACE_WINDOW_MILLIS + dayMs,
            )
        val keylessBill =
            openBill(
                reminderId = "keyless-bill",
                title = "Generic Utility Bill",
                providerName = "Bank Card Bill",
                referenceCode = "Ref 998877",
                amountPaise = 500_000L,
            )
        val validBill = openBill(reminderId = "valid-bill", title = "Airtel Postpaid", providerName = "Airtel", amountPaise = 99_900L)
        val basePayment =
            settledPayment(
                id = "txn-window-in",
                state = FinancialTransactionState.POSTED_EXPENSE,
                direction = TransactionDirection.DEBIT,
                merchantRaw = "Airtel Postpaid",
                merchantNormalized = "airtel",
                merchantDisplayName = "Airtel",
                amountPaise = 99_900L,
                occurredAtEpochMillis = billSmsTs + dayMs,
            )
        val tooEarly = basePayment.copy(id = "txn-window-early", occurredAtEpochMillis = billSmsTs - dayMs)
        val tooLate =
            basePayment.copy(
                id = "txn-window-late",
                occurredAtEpochMillis = dueDateTs + BillReminderReconciler.DEFAULT_POST_DUE_GRACE_WINDOW_MILLIS + dayMs,
            )

        val matches = reconciler.reconcile(listOf(emptyWindowBill, keylessBill, validBill), listOf(tooEarly, tooLate, basePayment))

        assertEquals(1, matches.size)
        assertEquals("valid-bill", matches.single().reminderId)
        assertEquals("txn-window-in", matches.single().matchedTransactionId)
    }

    @Test
    fun `exits early once all open bills settle and ignores trailing payments`() {
        val bill = openBill(reminderId = "early-exit-bill", title = "BESCOM Bill", providerName = "BESCOM", amountPaise = 150_000L)
        val settlingPayment =
            settledPayment(
                id = "txn-settle-000",
                state = FinancialTransactionState.POSTED_EXPENSE,
                direction = TransactionDirection.DEBIT,
                merchantRaw = "BESCOM",
                merchantNormalized = "bescom",
                merchantDisplayName = "BESCOM",
                amountPaise = 150_000L,
                occurredAtEpochMillis = billSmsTs + dayMs,
            )
        val trailingPayments =
            (1..200).map { idx ->
                settlingPayment.copy(id = "txn-trailing-$idx", occurredAtEpochMillis = billSmsTs + dayMs + idx * 60_000L)
            }

        val matches = reconciler.reconcile(listOf(bill), listOf(settlingPayment) + trailingPayments)

        assertEquals(1, matches.size)
        assertEquals("txn-settle-000", matches.single().matchedTransactionId)
    }

    @Test
    fun `scales efficiently across many open bills and routine debits`() {
        val billCount = 250
        val bills = buildScaleTestBills(billCount)
        val transactions =
            buildScaleTestDebits(count = 1_500, outOfWindow = true) +
                buildScaleTestDebits(count = 1_500, outOfWindow = false) +
                buildScaleTestMatchingPayments(billCount)

        val startNanos = System.nanoTime()
        val matches = reconciler.reconcile(bills, transactions)
        val elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000L

        assertEquals(billCount, matches.size)
        assertEquals((0 until billCount).map { "scale-bill-${it.toString().padStart(3, '0')}" }, matches.map { it.reminderId })
        assertTrue("Expected indexed reconciliation to finish well under 5000ms, took ${elapsedMillis}ms", elapsedMillis < 5_000L)
    }

    @Suppress("LongParameterList")
    private fun openBill(
        reminderId: String,
        title: String,
        providerName: String?,
        amountPaise: Long,
        referenceCode: String? = null,
        billSmsTimestampEpochMillis: Long = billSmsTs,
    ): OpenBillReminderCandidate =
        OpenBillReminderCandidate(
            reminderId = reminderId,
            status = ReminderStatus.ACTIVE,
            title = title,
            providerName = providerName,
            referenceCode = referenceCode,
            amountPaise = amountPaise,
            eventEpochMillis = dueDateTs,
            billSmsTimestampEpochMillis = billSmsTimestampEpochMillis,
        )

    private fun buildScaleTestBills(billCount: Int): List<OpenBillReminderCandidate> =
        (0 until billCount).map { index ->
            val padded = index.toString().padStart(3, '0')
            openBill(
                reminderId = "scale-bill-$padded",
                title = "Biller$padded Bill",
                providerName = "Biller$padded",
                referenceCode = if (index % 2 == 0) "Card XX${2000 + index}" else "CA $padded",
                amountPaise = if (index == 0) 5_000_000L else 100_000L + index * 100L,
            )
        }

    private fun buildScaleTestDebits(
        count: Int,
        outOfWindow: Boolean,
    ): List<FinancialTransaction> {
        val merchants = listOf("Swiggy", "Zomato", "Uber", "Amazon", "Blinkit", "BigBasket", "Zepto", "Metro")
        return (0 until count).map { idx ->
            val merchant = merchants[idx % merchants.size]
            settledPayment(
                id = if (outOfWindow) "txn-oow-$idx" else "txn-routine-$idx",
                state = FinancialTransactionState.POSTED_EXPENSE,
                direction = TransactionDirection.DEBIT,
                merchantRaw = if (outOfWindow) "$merchant India Pvt Ltd" else "$merchant Order #$idx",
                merchantNormalized = merchant.lowercase(),
                merchantDisplayName = merchant,
                amountPaise = if (outOfWindow) 25_000L else 35_000L,
                occurredAtEpochMillis = if (outOfWindow) billSmsTs - (idx + 1L) * 60_000L else billSmsTs + dayMs + idx * 1_000L,
            )
        }
    }

    private fun buildScaleTestMatchingPayments(billCount: Int): List<FinancialTransaction> =
        (0 until billCount).map { index ->
            val padded = index.toString().padStart(3, '0')
            val isCardBill = index % 2 == 0
            settledPayment(
                id = "txn-scale-match-$padded",
                state = if (isCardBill) FinancialTransactionState.INTERNAL_TRANSFER else FinancialTransactionState.POSTED_EXPENSE,
                direction = if (isCardBill) TransactionDirection.NEUTRAL else TransactionDirection.DEBIT,
                counterpartyLast4 = if (isCardBill) (2000 + index).toString() else null,
                merchantRaw = "Biller$padded Payment",
                merchantNormalized = "biller$padded",
                merchantDisplayName = "Biller$padded",
                amountPaise = if (index == 0) 5_000_000L else 100_000L + index * 100L,
                occurredAtEpochMillis = billSmsTs + 2L * dayMs + index * 1_000L,
            )
        }
}

class RuPayUpiBillReminderReconcilerTest {
    private val reconciler = BillReminderReconciler()
    private val dayMs = 24L * 60L * 60L * 1000L
    private val billSmsTs = 1_795_000_000_000L
    private val dueDateTs = billSmsTs + 10L * dayMs

    @Test
    fun `matches utility bill against CREDIT_CARD_UPI_SPEND debit by normalized provider`() {
        val utilityBill =
            OpenBillReminderCandidate(
                reminderId = "rupay-util-bill-1",
                status = ReminderStatus.ACTIVE,
                title = "BESCOM Electricity Bill",
                providerName = "BESCOM",
                referenceCode = "CA 12345678",
                amountPaise = 184_000L,
                eventEpochMillis = dueDateTs,
                billSmsTimestampEpochMillis = billSmsTs,
            )
        val utilityPayment =
            settledPayment(
                id = "txn-rupay-util-1",
                state = FinancialTransactionState.CREDIT_CARD_UPI_SPEND,
                direction = TransactionDirection.DEBIT,
                accountKind = AccountKind.RUPAY_CREDIT_CARD,
                paymentRail = PaymentRail.RUPAY_CREDIT_UPI,
                last4 = "7744",
                institution = "ICICI Bank",
                merchantRaw = "BESCOM BLR",
                merchantNormalized = "bescom",
                merchantDisplayName = "BESCOM Electricity",
                amountPaise = 184_000L,
                occurredAtEpochMillis = billSmsTs + 2L * dayMs,
            )

        val matches = reconciler.reconcile(listOf(utilityBill), listOf(utilityPayment))

        assertEquals(1, matches.size)
        assertEquals("rupay-util-bill-1", matches.single().reminderId)
        assertEquals("txn-rupay-util-1", matches.single().matchedTransactionId)
        assertEquals(BillReconciliationMatchReason.PROVIDER_AND_AMOUNT, matches.single().matchReason)
    }

    @Test
    fun `matches suggested broadband bill against CREDIT_CARD_UPI_SPEND debit by normalized provider`() {
        val broadbandBill =
            OpenBillReminderCandidate(
                reminderId = "rupay-broadband-bill-1",
                status = ReminderStatus.SUGGESTED,
                title = "ACT Fibernet Broadband Bill",
                providerName = "ACT Fibernet",
                referenceCode = "AC 99887766",
                amountPaise = 117_900L,
                eventEpochMillis = dueDateTs,
                billSmsTimestampEpochMillis = billSmsTs,
            )
        val broadbandPayment =
            settledPayment(
                id = "txn-rupay-broadband-1",
                state = FinancialTransactionState.CREDIT_CARD_UPI_SPEND,
                direction = TransactionDirection.DEBIT,
                accountKind = AccountKind.RUPAY_CREDIT_CARD,
                paymentRail = PaymentRail.RUPAY_CREDIT_UPI,
                last4 = "7744",
                institution = "ICICI Bank",
                merchantRaw = "ACT Fibernet",
                merchantNormalized = "actfibernet",
                merchantDisplayName = "ACT Fibernet",
                amountPaise = 117_900L,
                occurredAtEpochMillis = billSmsTs + 3L * dayMs,
            )

        val matches = reconciler.reconcile(listOf(broadbandBill), listOf(broadbandPayment))

        assertEquals(1, matches.size)
        assertEquals("rupay-broadband-bill-1", matches.single().reminderId)
        assertEquals("txn-rupay-broadband-1", matches.single().matchedTransactionId)
        assertEquals(BillReconciliationMatchReason.PROVIDER_AND_AMOUNT, matches.single().matchReason)
    }

    @Test
    fun `rejects non-debit CREDIT_CARD_UPI_SPEND rows such as credit reversals`() {
        val bill =
            OpenBillReminderCandidate(
                reminderId = "rupay-reversal-bill-1",
                status = ReminderStatus.ACTIVE,
                title = "LIC Policy Renewal",
                providerName = "LIC",
                referenceCode = "Policy 55667788",
                amountPaise = 1_200_000L,
                eventEpochMillis = dueDateTs,
                billSmsTimestampEpochMillis = billSmsTs,
            )
        val creditReversal =
            settledPayment(
                id = "txn-rupay-credit-1",
                state = FinancialTransactionState.CREDIT_CARD_UPI_SPEND,
                direction = TransactionDirection.CREDIT,
                accountKind = AccountKind.RUPAY_CREDIT_CARD,
                paymentRail = PaymentRail.RUPAY_CREDIT_UPI,
                last4 = "7744",
                institution = "ICICI Bank",
                merchantRaw = "LIC India Premium",
                merchantNormalized = "licpremium",
                merchantDisplayName = "LIC Premium",
                amountPaise = 1_200_000L,
                occurredAtEpochMillis = billSmsTs + 2L * dayMs,
            )
        val neutralRow =
            creditReversal.copy(
                id = "txn-rupay-neutral-1",
                direction = TransactionDirection.NEUTRAL,
            )

        val matches = reconciler.reconcile(listOf(bill), listOf(creditReversal, neutralRow))

        assertTrue(matches.isEmpty())
    }

    @Test
    fun `rejects same-card bill self-reconciliation for CREDIT_CARD_UPI_SPEND on RUPAY_CREDIT_CARD`() {
        val rupayCardBill =
            OpenBillReminderCandidate(
                reminderId = "rupay-self-bill-1",
                status = ReminderStatus.ACTIVE,
                title = "ICICI RuPay Credit Card Bill",
                providerName = "ICICI Bank",
                referenceCode = "Card XX7744",
                amountPaise = 420_000L,
                eventEpochMillis = dueDateTs,
                billSmsTimestampEpochMillis = billSmsTs,
            )
        val sameCardUpiSpend =
            settledPayment(
                id = "txn-rupay-self-spend-1",
                state = FinancialTransactionState.CREDIT_CARD_UPI_SPEND,
                direction = TransactionDirection.DEBIT,
                accountKind = AccountKind.RUPAY_CREDIT_CARD,
                paymentRail = PaymentRail.RUPAY_CREDIT_UPI,
                last4 = "7744",
                counterpartyLast4 = null,
                institution = "ICICI Bank",
                merchantRaw = "BigBasket UPI",
                merchantNormalized = "bigbasket",
                merchantDisplayName = "BigBasket",
                amountPaise = 420_000L,
                occurredAtEpochMillis = billSmsTs + dayMs,
            )

        val matches = reconciler.reconcile(listOf(rupayCardBill), listOf(sameCardUpiSpend))

        assertTrue(matches.isEmpty())
    }
}

class CurrencyGuardBillReminderReconcilerTest {
    private val reconciler = BillReminderReconciler()
    private val dayMs = 24L * 60L * 60L * 1000L
    private val billSmsTs = 1_795_000_000_000L
    private val dueDateTs = billSmsTs + 10L * dayMs

    @Test
    fun `rejects USD, EUR, and JPY debits against INR bill reminders`() {
        val cardBill =
            OpenBillReminderCandidate(
                reminderId = "fx-cc-bill-1",
                status = ReminderStatus.ACTIVE,
                title = "HDFC Bank Credit Card Bill",
                providerName = "HDFC Bank",
                referenceCode = "Card XX4821",
                amountPaise = 100_000L,
                eventEpochMillis = dueDateTs,
                billSmsTimestampEpochMillis = billSmsTs,
            )
        val utilityBill =
            OpenBillReminderCandidate(
                reminderId = "fx-util-bill-1",
                status = ReminderStatus.ACTIVE,
                title = "BESCOM Electricity Bill",
                providerName = "BESCOM",
                amountPaise = 100_000L,
                eventEpochMillis = dueDateTs,
                billSmsTimestampEpochMillis = billSmsTs,
            )
        val foreignTransactions =
            listOf(
                settledPayment(
                    id = "txn-usd-1",
                    state = FinancialTransactionState.INTERNAL_TRANSFER,
                    direction = TransactionDirection.NEUTRAL,
                    counterpartyLast4 = "4821",
                    merchantRaw = "HDFC Card Bill Settlement",
                    merchantNormalized = "hdfccardbillsettlement",
                    merchantDisplayName = "HDFC Card Bill Settlement",
                    amountPaise = 100_000L,
                    occurredAtEpochMillis = billSmsTs + dayMs,
                    currencyCode = "USD",
                ),
                bescomDebit(id = "txn-eur-1", occurredAtEpochMillis = billSmsTs + 2L * dayMs, currencyCode = "EUR"),
                bescomDebit(
                    id = "txn-jpy-1",
                    occurredAtEpochMillis = billSmsTs + 3L * dayMs,
                    currencyCode = "JPY",
                    state = FinancialTransactionState.CREDIT_CARD_UPI_SPEND,
                    accountKind = AccountKind.RUPAY_CREDIT_CARD,
                ),
            )

        val matches = reconciler.reconcile(listOf(cardBill, utilityBill), foreignTransactions)

        assertTrue(matches.isEmpty())
    }

    private fun bescomDebit(
        id: String,
        occurredAtEpochMillis: Long,
        currencyCode: String,
        state: FinancialTransactionState = FinancialTransactionState.POSTED_EXPENSE,
        accountKind: AccountKind = AccountKind.BANK_ACCOUNT,
    ): FinancialTransaction =
        settledPayment(
            id = id,
            state = state,
            direction = TransactionDirection.DEBIT,
            accountKind = accountKind,
            paymentRail =
                if (accountKind == AccountKind.RUPAY_CREDIT_CARD) {
                    PaymentRail.RUPAY_CREDIT_UPI
                } else {
                    PaymentRail.UPI
                },
            merchantRaw = "BESCOM",
            merchantNormalized = "bescom",
            merchantDisplayName = "BESCOM",
            amountPaise = 100_000L,
            occurredAtEpochMillis = occurredAtEpochMillis,
            currencyCode = currencyCode,
        )

    @Test
    fun `matches INR, lowercase inr, whitespace-padded inr, and blank currency codes`() {
        val variants = listOf("INR", "inr", "  inr  ", "", "   ")
        variants.forEachIndexed { index, currencyCode ->
            val bill =
                OpenBillReminderCandidate(
                    reminderId = "inr-variant-bill-$index",
                    status = ReminderStatus.ACTIVE,
                    title = "BESCOM Electricity Bill",
                    providerName = "BESCOM",
                    amountPaise = 184_000L,
                    eventEpochMillis = dueDateTs,
                    billSmsTimestampEpochMillis = billSmsTs,
                )
            val payment =
                settledPayment(
                    id = "txn-inr-variant-$index",
                    state = FinancialTransactionState.POSTED_EXPENSE,
                    direction = TransactionDirection.DEBIT,
                    merchantRaw = "BESCOM",
                    merchantNormalized = "bescom",
                    merchantDisplayName = "BESCOM",
                    amountPaise = 184_000L,
                    occurredAtEpochMillis = billSmsTs + dayMs,
                    currencyCode = currencyCode,
                )

            val matches = reconciler.reconcile(listOf(bill), listOf(payment))

            assertEquals("Expected currencyCode='$currencyCode' to match", 1, matches.size)
            assertEquals("inr-variant-bill-$index", matches.single().reminderId)
            assertEquals("txn-inr-variant-$index", matches.single().matchedTransactionId)
        }
    }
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
    currencyCode: String = FinancialTransaction.DEFAULT_CURRENCY_CODE,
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
        currencyCode = currencyCode,
    )
