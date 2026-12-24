package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class OfflinePassbookRepositoryDeduplicationTest {
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `identical dao emissions produce single downstream emission and changes propagate across all deduplicated flows`() =
        runBlocking {
            val repository = OfflinePassbookRepository(buildControlledDao())

            assertAccountsAndTransactionsDeduplicated(repository)
            assertMandatesRemindersAndOverridesDeduplicated(repository)
        }

    private fun buildControlledDao(): ControlledPassbookDao =
        ControlledPassbookDao(
            delegate = database.passbookDao(),
            flows =
                ControlledDaoFlows(
                    accounts =
                        flowOf(
                            listOf(sampleAccountEntity(balancePaise = 100_000L)),
                            listOf(sampleAccountEntity(balancePaise = 100_000L)),
                            listOf(sampleAccountEntity(balancePaise = 100_000L)),
                            listOf(sampleAccountEntity(balancePaise = 250_000L)),
                        ),
                    windowTxns =
                        flowOf(
                            listOf(sampleTxnEntity(id = "txn_1", amountPaise = 10_000L)),
                            listOf(sampleTxnEntity(id = "txn_1", amountPaise = 10_000L)),
                            listOf(sampleTxnEntity(id = "txn_1", amountPaise = 10_000L)),
                            listOf(sampleTxnEntity(id = "txn_1", amountPaise = 15_000L)),
                        ),
                    cycleTxns =
                        flowOf(
                            listOf(sampleTxnEntity(id = "cc_1", amountPaise = 30_000L)),
                            listOf(sampleTxnEntity(id = "cc_1", amountPaise = 30_000L)),
                            listOf(sampleTxnEntity(id = "cc_1", amountPaise = 30_000L)),
                            listOf(sampleTxnEntity(id = "cc_1", amountPaise = 42_000L)),
                        ),
                    mandates =
                        flowOf(
                            listOf(sampleMandateEntity(amountPaise = 49_900L)),
                            listOf(sampleMandateEntity(amountPaise = 49_900L)),
                            listOf(sampleMandateEntity(amountPaise = 49_900L)),
                            listOf(sampleMandateEntity(amountPaise = 59_900L)),
                        ),
                    reminders =
                        flowOf(
                            listOf(sampleReminderEntity(title = "Netflix AutoPay")),
                            listOf(sampleReminderEntity(title = "Netflix AutoPay")),
                            listOf(sampleReminderEntity(title = "Netflix AutoPay")),
                            listOf(sampleReminderEntity(title = "Netflix Premium AutoPay")),
                        ),
                    overrides =
                        flowOf(
                            listOf(sampleOverrideEntity(merchant = "Groceries")),
                            listOf(sampleOverrideEntity(merchant = "Groceries")),
                            listOf(sampleOverrideEntity(merchant = "Groceries")),
                            listOf(sampleOverrideEntity(merchant = "Organic Market")),
                        ),
                ),
        )

    private suspend fun assertAccountsAndTransactionsDeduplicated(repository: OfflinePassbookRepository) {
        val accounts = repository.observeAccounts().toList()
        assertEquals(2, accounts.size)
        assertEquals(100_000L, accounts[0].single().reportedBalancePaise)
        assertEquals(250_000L, accounts[1].single().reportedBalancePaise)

        val windowTxns = repository.observeTransactionsInWindow(0L, Long.MAX_VALUE).toList()
        assertEquals(2, windowTxns.size)
        assertEquals(10_000L, windowTxns[0].single().amountPaise)
        assertEquals(15_000L, windowTxns[1].single().amountPaise)

        val cycleTxns = repository.observeCreditCardCycleTransactionsInWindow(0L, Long.MAX_VALUE).toList()
        assertEquals(2, cycleTxns.size)
        assertEquals(30_000L, cycleTxns[0].single().amountPaise)
        assertEquals(42_000L, cycleTxns[1].single().amountPaise)
    }

    private suspend fun assertMandatesRemindersAndOverridesDeduplicated(repository: OfflinePassbookRepository) {
        val mandates = repository.observeActiveMandates().toList()
        assertEquals(2, mandates.size)
        assertEquals(49_900L, mandates[0].single().amountPaise)
        assertEquals(59_900L, mandates[1].single().amountPaise)

        val reminders = repository.observeReminders().toList()
        assertEquals(2, reminders.size)
        assertEquals("Netflix AutoPay", reminders[0].single().title)
        assertEquals("Netflix Premium AutoPay", reminders[1].single().title)

        val overrides = repository.observeUserOverrides().toList()
        assertEquals(2, overrides.size)
        assertEquals("Groceries", overrides[0]["txn_1"]?.overriddenMerchantName)
        assertEquals("Organic Market", overrides[1]["txn_1"]?.overriddenMerchantName)
    }

    @Test
    fun `out-of-window room inserts do not cause duplicate repository window emissions`() =
        runBlocking {
            val rawDao = database.passbookDao()
            val rawDaoEmissions = AtomicInteger(0)
            val countingDao =
                object : PassbookDao by rawDao {
                    override fun observeTransactionsInWindow(
                        startInclusiveMillis: Long,
                        endExclusiveMillis: Long,
                    ): Flow<List<FinancialTransactionEntity>> =
                        rawDao
                            .observeTransactionsInWindow(startInclusiveMillis, endExclusiveMillis)
                            .onEach { rawDaoEmissions.incrementAndGet() }
                }
            val repository = OfflinePassbookRepository(countingDao)

            val windowStart = 1_761_955_200_000L // Nov 1, 2025
            val windowEnd = 1_764_547_200_000L // Dec 1, 2025
            val inWindowTs = 1_763_000_000_000L
            val outOfWindowBaseTs = 1_740_000_000_000L

            seedSmsAndTxn(rawDao, id = "txn_in_1", ts = inWindowTs, amountPaise = 50_000L)
            seedSmsAndTxn(rawDao, id = "txn_old_0", ts = outOfWindowBaseTs, amountPaise = 10_000L)

            val repoEmissions = CopyOnWriteArrayList<List<FinancialTransaction>>()
            val collectJob =
                launch(Dispatchers.IO) {
                    repository.observeTransactionsInWindow(windowStart, windowEnd).collect { list ->
                        repoEmissions.add(list)
                    }
                }

            try {
                waitUntil { repoEmissions.size == 1 }
                val rawBeforeBurst = rawDaoEmissions.get()

                for (i in 1..5) {
                    seedSmsAndTxn(
                        rawDao,
                        id = "txn_old_burst_$i",
                        ts = outOfWindowBaseTs + i * 60_000L,
                        amountPaise = 20_000L + i * 1_000L,
                    )
                }

                waitUntil { rawDaoEmissions.get() > rawBeforeBurst }
                Thread.sleep(100L)

                assertEquals(
                    "Out-of-window inserts must not emit duplicate repository window snapshots",
                    1,
                    repoEmissions.size,
                )

                seedSmsAndTxn(rawDao, id = "txn_in_2", ts = inWindowTs + 120_000L, amountPaise = 75_000L)
                waitUntil { repoEmissions.size == 2 }
                assertEquals(2, repoEmissions.last().size)
            } finally {
                collectJob.cancel()
            }
        }

    private suspend fun seedSmsAndTxn(
        dao: PassbookDao,
        id: String,
        ts: Long,
        amountPaise: Long,
    ) {
        val smsId = "sms_$id"
        dao.upsertSmsMessages(
            listOf(
                SmsMessageMetaEntity(
                    smsId = smsId,
                    senderAddress = "AD-HDFCBK-T",
                    previewBody = "INR debited",
                    timestampEpochMillis = ts,
                    simSlot = 0,
                    category = "TRANSACTIONS",
                    createdAt = ts,
                    updatedAt = ts,
                ),
            ),
        )
        dao.upsertTransactions(listOf(sampleTxnEntity(id = id, sourceSmsId = smsId, ts = ts, amountPaise = amountPaise)))
    }

    private fun waitUntil(
        timeoutMillis: Long = 3_000L,
        predicate: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (!predicate()) {
            assertTrue("Timed out waiting for condition", System.currentTimeMillis() < deadline)
            Thread.sleep(15L)
        }
    }

    private fun sampleAccountEntity(balancePaise: Long): FinancialAccountEntity =
        FinancialAccountEntity(
            accountId = "bank_hdfc_1234",
            institution = "HDFC Bank",
            displayName = "HDFC Bank ··1234",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            reportedBalancePaise = balancePaise,
            availableCreditLimitPaise = null,
            cycleUpiSpendPaise = 0L,
            lastSmsTimestampMillis = 1_763_000_000_000L,
            lastSmsId = "sms_1",
            createdAt = 1_763_000_000_000L,
            updatedAt = 1_763_000_000_000L,
        )

    private fun sampleTxnEntity(
        id: String,
        sourceSmsId: String = "sms_$id",
        ts: Long = 1_763_000_000_000L,
        amountPaise: Long,
    ): FinancialTransactionEntity =
        FinancialTransactionEntity(
            id = id,
            sourceSmsId = sourceSmsId,
            pairedSourceSmsId = null,
            accountId = "bank_hdfc_1234",
            counterpartyAccountId = null,
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            counterpartyLast4 = null,
            state = FinancialTransactionState.POSTED_EXPENSE,
            mandateStatus = MandateLifecycleStatus.NONE,
            supersededByTransactionId = null,
            matchedMandateId = null,
            umnOrMandateRef = null,
            rrn = "rrn_$id",
            merchantRaw = "SWIGGY",
            merchantNormalized = "swiggy",
            merchantDisplayName = "Swiggy",
            amountPaise = amountPaise,
            maxMandateCapPaise = null,
            scheduledDebitEpochMillis = null,
            occurredAtEpochMillis = ts,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
            reportedBalanceAfterPaise = 400_000L,
            availableLimitAfterPaise = null,
            confidence = 0.95f,
            userOverridden = false,
            createdAt = ts,
            updatedAt = ts,
        )

    private fun sampleMandateEntity(amountPaise: Long): FinancialTransactionEntity =
        sampleTxnEntity(id = "mandate_1", amountPaise = amountPaise).copy(
            state = FinancialTransactionState.UPCOMING_MANDATE,
            mandateStatus = MandateLifecycleStatus.OPEN,
            direction = TransactionDirection.NOTICE,
            paymentRail = PaymentRail.UPI_AUTOPAY,
            scheduledDebitEpochMillis = 1_763_100_000_000L,
        )

    private fun sampleReminderEntity(title: String): SmartReminderEntity =
        SmartReminderEntity(
            reminderId = "rem_1",
            sourceSmsId = "sms_mandate_1",
            linkedTransactionId = "mandate_1",
            title = title,
            provider = "HDFC Bank ··1234",
            amountPaise = 49_900L,
            dueAtEpochMillis = 1_763_100_000_000L,
            umnOrMandateRef = "UMN123",
            accountLast4 = "1234",
            state = ReminderLifecycleState.ACTIVE,
            createdAt = 1_763_000_000_000L,
            updatedAt = 1_763_000_000_000L,
        )

    private fun sampleOverrideEntity(merchant: String): UserTransactionOverrideEntity =
        UserTransactionOverrideEntity(
            transactionId = "txn_1",
            overriddenState = FinancialTransactionState.POSTED_EXPENSE,
            overriddenMerchantName = merchant,
            updatedAtEpochMillis = 1_763_000_000_000L,
        )
}

private data class ControlledDaoFlows(
    val accounts: Flow<List<FinancialAccountEntity>>,
    val windowTxns: Flow<List<FinancialTransactionEntity>>,
    val cycleTxns: Flow<List<FinancialTransactionEntity>>,
    val mandates: Flow<List<FinancialTransactionEntity>>,
    val reminders: Flow<List<SmartReminderEntity>>,
    val overrides: Flow<List<UserTransactionOverrideEntity>>,
)

private class ControlledPassbookDao(
    delegate: PassbookDao,
    private val flows: ControlledDaoFlows,
) : PassbookDao by delegate {
    override fun observeAccounts(): Flow<List<FinancialAccountEntity>> = flows.accounts

    override fun observeTransactionsInWindow(
        startInclusiveMillis: Long,
        endExclusiveMillis: Long,
    ): Flow<List<FinancialTransactionEntity>> = flows.windowTxns

    override fun observeCreditCardCycleTransactionsInWindow(
        startInclusiveMillis: Long,
        endExclusiveMillis: Long,
    ): Flow<List<FinancialTransactionEntity>> = flows.cycleTxns

    override fun observeActiveMandates(): Flow<List<FinancialTransactionEntity>> = flows.mandates

    override fun observeReminders(): Flow<List<SmartReminderEntity>> = flows.reminders

    override fun observeUserOverrides(): Flow<List<UserTransactionOverrideEntity>> = flows.overrides
}
