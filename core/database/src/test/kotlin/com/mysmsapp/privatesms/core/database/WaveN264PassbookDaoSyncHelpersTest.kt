package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WaveN264PassbookDaoSyncHelpersTest {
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
    @Suppress("LongMethod")
    fun `syncDerivedDelta skips unchanged rows preserves createdAt on changed rows and upserts in order`() =
        runTest {
            val t0 = 1_764_000_000_000L
            val t1 = t0 + 60_000L
            val t2 = t1 + 60_000L
            database.passbookDao().upsertSmsMessages(
                listOf(smsMeta("sms:1", t0), smsMeta("sms:2", t0 + 1_000L)),
            )

            val acctUnchanged = sampleAccount("acct_1", "1234", balancePaise = 500_000L, lastSmsId = "sms:1", ts = t0)
            val acctChanged = sampleAccount("acct_2", "5678", balancePaise = 800_000L, lastSmsId = "sms:2", ts = t0)
            val txnUnchanged = sampleTxn("txn_1", "sms:1", "acct_1", occurredAt = t0)
            val txnChanged = sampleTxn("txn_2", "sms:2", "acct_2", last4 = "5678", occurredAt = t0 + 1_000L)
            val remUnchanged = sampleReminder("rem_1", "sms:1", "txn_1", dueAt = t0 + 86_400_000L)
            val remChanged = sampleReminder("rem_2", "sms:2", "txn_2", dueAt = t0 + 172_800_000L)

            repository.persistDerivedLedgerDelta(
                accounts = listOf(acctUnchanged, acctChanged),
                transactions = listOf(txnUnchanged, txnChanged),
                reminders = listOf(remUnchanged, remChanged),
                nowMillis = t0,
                pruneHiddenSuppressed = false,
            )

            val upsertOrder = mutableListOf<String>()
            val upsertedAccountIds = mutableListOf<String>()
            val upsertedTransactionIds = mutableListOf<String>()
            val upsertedReminderIds = mutableListOf<String>()
            val realDao = database.passbookDao()
            val spyDao =
                object : PassbookDao by realDao {
                    override suspend fun syncDerivedDelta(
                        accounts: List<FinancialAccountEntity>,
                        transactions: List<FinancialTransactionEntity>,
                        reminders: List<SmartReminderEntity>,
                        deletedTransactionIds: List<String>,
                        deletedAccountIds: List<String>,
                        deletedReminderIds: List<String>,
                        obsoleteReminderLinkedTransactionIds: List<String>,
                        pruneHiddenSuppressed: Boolean,
                    ) {
                        super.syncDerivedDelta(
                            accounts = accounts,
                            transactions = transactions,
                            reminders = reminders,
                            deletedTransactionIds = deletedTransactionIds,
                            deletedAccountIds = deletedAccountIds,
                            deletedReminderIds = deletedReminderIds,
                            obsoleteReminderLinkedTransactionIds = obsoleteReminderLinkedTransactionIds,
                            pruneHiddenSuppressed = pruneHiddenSuppressed,
                        )
                    }

                    override suspend fun upsertAccounts(accounts: List<FinancialAccountEntity>) {
                        upsertOrder += "accounts"
                        upsertedAccountIds += accounts.map { it.accountId }
                        realDao.upsertAccounts(accounts)
                    }

                    override suspend fun upsertTransactions(transactions: List<FinancialTransactionEntity>) {
                        upsertOrder += "transactions"
                        upsertedTransactionIds += transactions.map { it.id }
                        realDao.upsertTransactions(transactions)
                    }

                    override suspend fun upsertReminders(reminders: List<SmartReminderEntity>) {
                        upsertOrder += "reminders"
                        upsertedReminderIds += reminders.map { it.reminderId }
                        realDao.upsertReminders(reminders)
                    }
                }
            val spyRepo = OfflinePassbookRepository(spyDao)

            val updatedAcct2 = acctChanged.copy(reportedBalancePaise = 790_000L)
            val updatedTxn2 = txnChanged.copy(merchantDisplayName = "Updated Merchant")
            val updatedRem2 = remChanged.copy(title = "Updated AutoPay ₹100")

            spyRepo.persistDerivedLedgerDelta(
                accounts = listOf(acctUnchanged, updatedAcct2),
                transactions = listOf(txnUnchanged, updatedTxn2),
                reminders = listOf(remUnchanged, updatedRem2),
                nowMillis = t1,
                pruneHiddenSuppressed = false,
            )

            assertEquals(listOf("accounts", "transactions", "reminders"), upsertOrder)
            assertEquals(listOf("acct_2"), upsertedAccountIds)
            assertEquals(listOf("txn_2"), upsertedTransactionIds)
            assertEquals(listOf("rem_2"), upsertedReminderIds)

            val persistedAcct1 = realDao.getAccountsByIds(listOf("acct_1")).single()
            val persistedAcct2 = realDao.getAccountsByIds(listOf("acct_2")).single()
            assertEquals(t0, persistedAcct1.createdAt)
            assertEquals(t0, persistedAcct1.updatedAt)
            assertEquals(t0, persistedAcct2.createdAt)
            assertEquals(t1, persistedAcct2.updatedAt)
            assertEquals(790_000L, persistedAcct2.reportedBalancePaise)

            val persistedTxn1 = realDao.getTransactionsByIds(listOf("txn_1")).single()
            val persistedTxn2 = realDao.getTransactionsByIds(listOf("txn_2")).single()
            assertEquals(t0, persistedTxn1.createdAt)
            assertEquals(t0, persistedTxn1.updatedAt)
            assertEquals(t0, persistedTxn2.createdAt)
            assertEquals(t1, persistedTxn2.updatedAt)
            assertEquals("Updated Merchant", persistedTxn2.merchantDisplayName)

            val persistedRem1 = realDao.getRemindersByIds(listOf("rem_1")).single()
            val persistedRem2 = realDao.getRemindersByIds(listOf("rem_2")).single()
            assertEquals(t0, persistedRem1.createdAt)
            assertEquals(t0, persistedRem1.updatedAt)
            assertEquals(t0, persistedRem2.createdAt)
            assertEquals(t1, persistedRem2.updatedAt)
            assertEquals("Updated AutoPay ₹100", persistedRem2.title)

            // Re-syncing with all unchanged rows must skip all upserts completely
            upsertOrder.clear()
            spyRepo.persistDerivedLedgerDelta(
                accounts = listOf(acctUnchanged, updatedAcct2),
                transactions = listOf(txnUnchanged, updatedTxn2),
                reminders = listOf(remUnchanged, updatedRem2),
                nowMillis = t2,
                pruneHiddenSuppressed = false,
            )
            assertEquals(emptyList<String>(), upsertOrder)
        }

    private fun smsMeta(
        smsId: String,
        timestampMillis: Long,
    ): SmsMessageMetaEntity =
        SmsMessageMetaEntity(
            smsId = smsId,
            senderAddress = "AD-HDFCBK-T",
            previewBody = "Alert for $smsId",
            timestampEpochMillis = timestampMillis,
            simSlot = 0,
            category = "TRANSACTIONS",
            createdAt = timestampMillis,
            updatedAt = timestampMillis,
        )

    private fun sampleAccount(
        accountId: String,
        last4: String,
        balancePaise: Long,
        lastSmsId: String,
        ts: Long,
    ): FinancialAccountRef =
        FinancialAccountRef(
            accountId = accountId,
            institution = "HDFC Bank",
            displayName = "HDFC Bank ··$last4",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = last4,
            reportedBalancePaise = balancePaise,
            availableCreditLimitPaise = null,
            lastSmsTimestampMillis = ts,
            lastSmsId = lastSmsId,
        )

    private fun sampleTxn(
        id: String,
        sourceSmsId: String,
        accountId: String,
        last4: String = "1234",
        occurredAt: Long = 1_764_000_000_000L,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = sourceSmsId,
            accountId = accountId,
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = last4,
            counterpartyLast4 = null,
            state = FinancialTransactionState.POSTED_EXPENSE,
            mandateStatus = MandateLifecycleStatus.NONE,
            rrn = null,
            merchantRaw = "MERCHANT",
            merchantNormalized = "merchant",
            merchantDisplayName = "Merchant",
            amountPaise = 10_000L,
            occurredAtEpochMillis = occurredAt,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
            confidence = 0.95f,
        )

    private fun sampleReminder(
        reminderId: String,
        sourceSmsId: String,
        linkedTransactionId: String,
        dueAt: Long,
    ): SmartReminderItem =
        SmartReminderItem(
            reminderId = reminderId,
            sourceSmsId = sourceSmsId,
            linkedTransactionId = linkedTransactionId,
            title = "AutoPay ₹100",
            provider = "Netflix",
            amountPaise = 10_000L,
            dueAtEpochMillis = dueAt,
            umnOrMandateRef = "UMN123",
            accountLast4 = "1234",
            state = ReminderLifecycleState.ACTIVE,
        )
}
