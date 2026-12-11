package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OfflinePassbookRepositoryTest {

    private lateinit var database: PrivateSmsDatabase
    private lateinit var repository: OfflinePassbookRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = OfflinePassbookRepository(database.passbookDao())
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `persists messages, multi-state transactions, reminders, and local overrides cleanly`() = runTest {
        val sms = PassbookSmsRecord(
            smsId = "SMS-06",
            senderAddress = "AD-HDFCBK-T",
            body = "Pre-debit notice: INR 1,499.00 will be debited on 15 Nov 2026 from HDFC Bank A/c XX1234",
            timestampEpochMillis = 1_763_100_000_000L
        )
        val account = FinancialAccountRef(
            accountId = "bank_hdfc_1234",
            institution = "HDFC Bank",
            displayName = "HDFC Bank ··1234",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            reportedBalancePaise = 4_085_100L,
            availableCreditLimitPaise = null,
            lastSmsTimestampMillis = 1_763_100_000_000L,
            lastSmsId = "SMS-06"
        )
        val txn = FinancialTransaction(
            id = "txn_SMS-06",
            sourceSmsId = "SMS-06",
            accountId = "bank_hdfc_1234",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = FinancialTransactionState.UPCOMING_MANDATE,
            mandateStatus = MandateLifecycleStatus.OPEN,
            umnOrMandateRef = "UMN5544",
            merchantRaw = "Annual Gym Plan",
            merchantNormalized = "annualgymplan",
            merchantDisplayName = "Annual Gym Plan",
            amountPaise = 149_900L,
            scheduledDebitEpochMillis = 1_763_186_400_000L,
            occurredAtEpochMillis = 1_763_100_000_000L,
            paymentRail = PaymentRail.UPI_AUTOPAY,
            direction = TransactionDirection.NOTICE
        )
        val reminder = SmartReminderItem(
            reminderId = "rem_txn_SMS-06",
            sourceSmsId = "SMS-06",
            linkedTransactionId = "txn_SMS-06",
            title = "Annual Gym Plan AutoPay",
            provider = "HDFC Bank ··1234",
            amountPaise = 149_900L,
            dueAtEpochMillis = 1_763_186_400_000L,
            umnOrMandateRef = "UMN5544",
            accountLast4 = "1234",
            state = ReminderLifecycleState.ACTIVE
        )

        val summary = MonthlyPassbookSummary(
            monthLabel = "Nov 2026",
            netSpendPaise = 0L,
            settledExpenseCount = 0,
            excludedInternalTransferPaise = 0L,
            excludedMandateCapPaise = 0L,
            expiredOptOutMandatePaise = 0L,
            supersededNoticeCount = 0,
            expiredNoticeCount = 0,
            accounts = listOf(account),
            openUpcomingMandates = listOf(txn),
            expiredMandates = emptyList(),
            mandateRegistrations = emptyList(),
            settledActivity = emptyList(),
            allTransactions = listOf(txn),
            syncedReminders = listOf(reminder),
            spendChartBuckets = emptyList()
        )

        repository.persistComputedLedger(listOf(sms), summary, nowMillis = 1_763_100_000_000L)
        repository.saveUserOverride(
            transactionId = "txn_SMS-06",
            newState = FinancialTransactionState.MANDATE_REGISTRATION,
            newMerchantName = "CultFit Gym",
            nowMillis = 1_763_100_100_000L
        )

        val storedMessages = repository.observeAllMessages().first()
        val storedOverrides = repository.observeUserOverrides().first()
        val storedTxns = database.passbookDao().getTransactionsSnapshot()

        assertEquals(1, storedMessages.size)
        assertEquals("SMS-06", storedMessages.single().smsId)
        assertEquals(1, storedTxns.size)
        assertEquals(FinancialTransactionState.UPCOMING_MANDATE, storedTxns.single().state)
        assertEquals(
            FinancialTransactionState.MANDATE_REGISTRATION,
            storedOverrides["txn_SMS-06"]?.overriddenState
        )
        assertEquals("CultFit Gym", storedOverrides["txn_SMS-06"]?.overriddenMerchantName)

        // Ensure unmasked PAN throws immediately at entity boundary
        assertThrows(IllegalArgumentException::class.java) {
            FinancialAccountEntity(
                accountId = "bad",
                institution = "SBI",
                displayName = "SBI",
                accountKind = AccountKind.RUPAY_CREDIT_CARD,
                last4 = "4321876509879012",
                reportedBalancePaise = null,
                availableCreditLimitPaise = 94_000_00L,
                cycleUpiSpendPaise = 0L,
                lastSmsTimestampMillis = 0L,
                lastSmsId = "SMS-08",
                createdAt = 0L,
                updatedAt = 0L
            )
        }
    }

    @Test
    fun `offline FTS4 search indexes and retrieves messages by sender, body, amount, RRN, UMN, and category`() = runTest {
        val sms1 = PassbookSmsRecord(
            smsId = "fts-1",
            senderAddress = "VM-HDFCBK-T",
            body = "Rs. 1,450.00 debited from A/c XX4821 via UPI to Metro Mart. RRN 412345678901.",
            timestampEpochMillis = 1_765_000_000_000L,
            category = "Transactions"
        )
        val sms2 = PassbookSmsRecord(
            smsId = "fts-2",
            senderAddress = "AD-HDFCBK-T",
            body = "Pre-debit notice: Rs. 649.00 for Netflix AutoPay UMN99887766.",
            timestampEpochMillis = 1_765_000_100_000L,
            category = "Transactions"
        )
        val txn1 = FinancialTransaction(
            id = "txn_fts_1",
            sourceSmsId = "fts-1",
            accountId = "bank_hdfc_4821",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "4821",
            state = FinancialTransactionState.POSTED_EXPENSE,
            rrn = "412345678901",
            merchantRaw = "Metro Mart",
            merchantNormalized = "metromart",
            merchantDisplayName = "Metro Mart",
            amountPaise = 145_000L,
            occurredAtEpochMillis = 1_765_000_000_000L,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT
        )
        val txn2 = FinancialTransaction(
            id = "txn_fts_2",
            sourceSmsId = "fts-2",
            accountId = "bank_hdfc_4821",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "4821",
            state = FinancialTransactionState.UPCOMING_MANDATE,
            mandateStatus = MandateLifecycleStatus.OPEN,
            umnOrMandateRef = "UMN99887766",
            merchantRaw = "Netflix",
            merchantNormalized = "netflix",
            merchantDisplayName = "Netflix",
            amountPaise = 64_900L,
            occurredAtEpochMillis = 1_765_000_100_000L,
            paymentRail = PaymentRail.UPI_AUTOPAY,
            direction = TransactionDirection.NOTICE
        )
        val summary = MonthlyPassbookSummary(
            monthLabel = "Dec 2026",
            netSpendPaise = 145_000L,
            settledExpenseCount = 1,
            excludedInternalTransferPaise = 0L,
            excludedMandateCapPaise = 0L,
            expiredOptOutMandatePaise = 0L,
            supersededNoticeCount = 0,
            expiredNoticeCount = 0,
            accounts = emptyList(),
            openUpcomingMandates = listOf(txn2),
            expiredMandates = emptyList(),
            mandateRegistrations = emptyList(),
            settledActivity = listOf(txn1),
            allTransactions = listOf(txn1, txn2),
            syncedReminders = emptyList(),
            spendChartBuckets = emptyList()
        )

        repository.persistComputedLedger(listOf(sms1, sms2), summary, nowMillis = 1_765_000_200_000L)

        assertEquals(listOf("fts-1"), repository.searchMessagesFts("412345678901").map { it.smsId })
        assertEquals(listOf("fts-2"), repository.searchMessagesFts("UMN99887766").map { it.smsId })
        assertEquals(listOf("fts-1"), repository.searchMessagesFts("Metro").map { it.smsId })
        assertEquals(listOf("fts-1"), repository.searchMessagesFts("1,450.00").map { it.smsId })
        assertEquals(2, repository.searchMessagesFts("Transactions").size)
    }

    @Test
    fun `pruneMissingTelephonyIds deletes missing SMS and MMS rows across sms_message_meta, transactions, accounts, and reminders`() = runTest {
        val financialSms = PassbookSmsRecord(
            smsId = "sms:101",
            senderAddress = "AD-HDFCBK-T",
            body = "Pre-debit notice: INR 1,499.00 will be debited on 15 Nov 2026 from HDFC Bank A/c XX1234",
            timestampEpochMillis = 1_763_100_000_000L,
            category = "TRANSACTIONS",
        )
        val personalSms = PassbookSmsRecord(
            smsId = "sms:102",
            senderAddress = "+919876543210",
            body = "See you at dinner tonight!",
            timestampEpochMillis = 1_763_100_050_000L,
            category = "PERSONAL",
        )
        val mmsRow = PassbookSmsRecord(
            smsId = "mms:201",
            senderAddress = "+919800001111",
            body = "MMS photo · Receipt",
            timestampEpochMillis = 1_763_100_060_000L,
            category = "PERSONAL",
        )
        val account = FinancialAccountRef(
            accountId = "bank_hdfc_1234",
            institution = "HDFC Bank",
            displayName = "HDFC Bank ··1234",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            reportedBalancePaise = 4_085_100L,
            availableCreditLimitPaise = null,
            lastSmsTimestampMillis = 1_763_100_000_000L,
            lastSmsId = "sms:101",
        )
        val txn = FinancialTransaction(
            id = "txn_sms_101",
            sourceSmsId = "sms:101",
            accountId = "bank_hdfc_1234",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = FinancialTransactionState.UPCOMING_MANDATE,
            mandateStatus = MandateLifecycleStatus.OPEN,
            umnOrMandateRef = "UMN5544",
            merchantRaw = "Annual Gym Plan",
            merchantNormalized = "annualgymplan",
            merchantDisplayName = "Annual Gym Plan",
            amountPaise = 149_900L,
            scheduledDebitEpochMillis = 1_763_186_400_000L,
            occurredAtEpochMillis = 1_763_100_000_000L,
            paymentRail = PaymentRail.UPI_AUTOPAY,
            direction = TransactionDirection.NOTICE,
        )
        val reminder = SmartReminderItem(
            reminderId = "rem_txn_sms_101",
            sourceSmsId = "sms:101",
            linkedTransactionId = "txn_sms_101",
            title = "Annual Gym Plan AutoPay",
            provider = "HDFC Bank ··1234",
            amountPaise = 149_900L,
            dueAtEpochMillis = 1_763_186_400_000L,
            umnOrMandateRef = "UMN5544",
            accountLast4 = "1234",
            state = ReminderLifecycleState.ACTIVE,
        )
        val summary = MonthlyPassbookSummary(
            monthLabel = "Nov 2026",
            netSpendPaise = 0L,
            settledExpenseCount = 0,
            excludedInternalTransferPaise = 0L,
            excludedMandateCapPaise = 0L,
            expiredOptOutMandatePaise = 0L,
            supersededNoticeCount = 0,
            expiredNoticeCount = 0,
            accounts = listOf(account),
            openUpcomingMandates = listOf(txn),
            expiredMandates = emptyList(),
            mandateRegistrations = emptyList(),
            settledActivity = emptyList(),
            allTransactions = listOf(txn),
            syncedReminders = listOf(reminder),
            spendChartBuckets = emptyList(),
        )

        repository.persistComputedLedger(
            messages = listOf(financialSms, personalSms, mmsRow),
            summary = summary,
            nowMillis = 1_763_100_000_000L,
        )

        // Filtered financial snapshot returns only TRANSACTIONS messages
        val financialOnly = repository.getFinancialMessagesSnapshot()
        assertEquals(listOf("sms:101"), financialOnly.map { it.smsId })

        // Simulate external deletion of sms:101 (financial) and mms:201 (MMS), keeping sms:102
        val observedChunks = mutableListOf<List<String>>()
        val result = repository.pruneMissingTelephonyIds(pageSize = 2) { chunk ->
            observedChunks += chunk
            chunk.filter { it == "sms:102" }.toSet()
        }

        assertEquals(2, result.prunedMessageCount)
        assertEquals(1, result.prunedFinancialCount)
        assertEquals(setOf("sms:101", "mms:201"), result.prunedIds)
        assertEquals(2, observedChunks.size)

        // Verify sms:101 & mms:201 are gone from sms_message_meta and derived tables
        val remainingMessages = repository.getAllMessagesSnapshot()
        assertEquals(listOf("sms:102"), remainingMessages.map { it.smsId })
        assertEquals(0, database.passbookDao().getTransactionsSnapshot().size)
        assertEquals(0, database.passbookDao().getAccountsSnapshot().size)
        assertEquals(0, database.passbookDao().getRemindersSnapshot().size)
    }
}
