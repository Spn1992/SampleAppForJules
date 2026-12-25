package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.FinancialAccountEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN557BackupRestorePassbookBalanceRecencyTest {
    private lateinit var application: Application
    private lateinit var database: PrivateSmsDatabase
    private lateinit var store: PersistentSmsRestoreStore
    private lateinit var fullSnapshotCalls: AtomicInteger

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor { it.run() }
                .setTransactionExecutor { it.run() }
                .build()
        fullSnapshotCalls = AtomicInteger(0)
        val realDao = database.passbookDao()
        val guardingDao =
            object : PassbookDao by realDao {
                override suspend fun getTransactionsSnapshot(): List<FinancialTransactionEntity> {
                    fullSnapshotCalls.incrementAndGet()
                    throw AssertionError("replaceFinanceTransactionsWithSourceLinks must not call getTransactionsSnapshot()")
                }
            }
        store =
            PersistentSmsRestoreStore(
                context = application,
                databaseProvider = Provider { database },
                smsRoleController = AlwaysDefaultSmsRoleController,
                logger = PrivacySafeLogger(),
                scheduleCoordinatorProvider = null,
                dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
                providerGateway = null,
                attachmentCrypto = null,
                externalPreferencesContributors = emptySet(),
                passbookDaoProvider = { guardingDao },
            )
    }

    @After
    fun tearDown() {
        if (database.isOpen) {
            database.close()
        }
    }

    @Test
    fun olderBackupRestore_preservesNewerBalancesCreditLimitsAndLastSmsId() =
        runBlocking {
            val newerTs = 1_775_000_000_000L
            val olderTs = 1_774_000_000_000L
            val dao = database.passbookDao()
            dao.upsertAccounts(
                listOf(
                    bankAccount(ts = newerTs, balancePaise = 5_000_000L, lastSmsId = "sms_bank_newer"),
                    creditCardAccount(ts = newerTs, availableLimitPaise = 12_000_000L, lastSmsId = "sms_cc_newer"),
                ),
            )

            val inserted =
                store.replaceFinanceTransactionsWithSourceLinks(
                    listOf(
                        bankTxn(id = "txn_bank_old", sourceId = "sms_bank_old", ts = olderTs, balancePaise = 3_500_000L),
                        creditCardTxn(id = "txn_cc_old", sourceId = "sms_cc_old", ts = olderTs, availableLimitPaise = 9_000_000L),
                    ),
                ) { null }

            assertEquals(2, inserted)
            assertEquals(0, fullSnapshotCalls.get())
            val accountsById = dao.getAccountsSnapshot().associateBy { it.accountId }
            val bank = accountsById.getValue(BANK_ACCOUNT_ID)
            assertEquals(5_000_000L, bank.reportedBalancePaise)
            assertEquals(newerTs, bank.lastSmsTimestampMillis)
            assertEquals("sms_bank_newer", bank.lastSmsId)

            val card = accountsById.getValue(CARD_ACCOUNT_ID)
            assertEquals(12_000_000L, card.availableCreditLimitPaise)
            assertEquals(newerTs, card.lastSmsTimestampMillis)
            assertEquals("sms_cc_newer", card.lastSmsId)
        }

    @Test
    fun equalAndNewerBackupRestore_updatesBalancesCreditLimitsTimestampAndLastSmsId() =
        runBlocking {
            val baseTs = 1_775_000_000_000L
            val newerTs = 1_776_000_000_000L
            val dao = database.passbookDao()
            dao.upsertAccounts(
                listOf(
                    bankAccount(ts = baseTs, balancePaise = 5_000_000L, lastSmsId = "sms_bank_base"),
                    creditCardAccount(ts = baseTs, availableLimitPaise = 12_000_000L, lastSmsId = "sms_cc_base"),
                ),
            )

            val equalInserted =
                store.replaceFinanceTransactionsWithSourceLinks(
                    listOf(
                        bankTxn(id = "txn_bank_eq", sourceId = "sms_bank_eq", ts = baseTs, balancePaise = 5_200_000L),
                        creditCardTxn(id = "txn_cc_eq", sourceId = "sms_cc_eq", ts = baseTs, availableLimitPaise = 12_500_000L),
                    ),
                ) { null }
            assertEquals(2, equalInserted)

            val afterEqual = dao.getAccountsSnapshot().associateBy { it.accountId }
            assertEquals(5_200_000L, afterEqual.getValue(BANK_ACCOUNT_ID).reportedBalancePaise)
            assertEquals(baseTs, afterEqual.getValue(BANK_ACCOUNT_ID).lastSmsTimestampMillis)
            assertEquals("sms_bank_eq", afterEqual.getValue(BANK_ACCOUNT_ID).lastSmsId)
            assertEquals(12_500_000L, afterEqual.getValue(CARD_ACCOUNT_ID).availableCreditLimitPaise)
            assertEquals(baseTs, afterEqual.getValue(CARD_ACCOUNT_ID).lastSmsTimestampMillis)
            assertEquals("sms_cc_eq", afterEqual.getValue(CARD_ACCOUNT_ID).lastSmsId)

            val newerInserted =
                store.replaceFinanceTransactionsWithSourceLinks(
                    listOf(
                        bankTxn(id = "txn_bank_new", sourceId = "sms_bank_new", ts = newerTs, balancePaise = 6_100_000L),
                        creditCardTxn(id = "txn_cc_new", sourceId = "sms_cc_new", ts = newerTs, availableLimitPaise = 13_100_000L),
                    ),
                ) { null }
            assertEquals(2, newerInserted)
            assertEquals(0, fullSnapshotCalls.get())

            val afterNewer = dao.getAccountsSnapshot().associateBy { it.accountId }
            assertEquals(6_100_000L, afterNewer.getValue(BANK_ACCOUNT_ID).reportedBalancePaise)
            assertEquals(newerTs, afterNewer.getValue(BANK_ACCOUNT_ID).lastSmsTimestampMillis)
            assertEquals("sms_bank_new", afterNewer.getValue(BANK_ACCOUNT_ID).lastSmsId)
            assertEquals(13_100_000L, afterNewer.getValue(CARD_ACCOUNT_ID).availableCreditLimitPaise)
            assertEquals(newerTs, afterNewer.getValue(CARD_ACCOUNT_ID).lastSmsTimestampMillis)
            assertEquals("sms_cc_new", afterNewer.getValue(CARD_ACCOUNT_ID).lastSmsId)
        }

    @Test
    fun olderBackupRestore_backfillsNullBalanceAndCreditLimitWhilePreservingNewerAnchor() =
        runBlocking {
            val newerTs = 1_775_000_000_000L
            val olderTs = 1_774_000_000_000L
            val dao = database.passbookDao()
            dao.upsertAccounts(
                listOf(
                    bankAccount(ts = newerTs, balancePaise = null, lastSmsId = "sms_bank_newer"),
                    creditCardAccount(ts = newerTs, availableLimitPaise = null, lastSmsId = "sms_cc_newer"),
                ),
            )

            val inserted =
                store.replaceFinanceTransactionsWithSourceLinks(
                    listOf(
                        bankTxn(id = "txn_bank_backfill", sourceId = "sms_bank_old", ts = olderTs, balancePaise = 4_250_000L),
                        creditCardTxn(id = "txn_cc_backfill", sourceId = "sms_cc_old", ts = olderTs, availableLimitPaise = 11_400_000L),
                    ),
                ) { null }

            assertEquals(2, inserted)
            assertEquals(0, fullSnapshotCalls.get())
            val accountsById = dao.getAccountsSnapshot().associateBy { it.accountId }
            val bank = accountsById.getValue(BANK_ACCOUNT_ID)
            assertEquals(4_250_000L, bank.reportedBalancePaise)
            assertEquals(newerTs, bank.lastSmsTimestampMillis)
            assertEquals("sms_bank_newer", bank.lastSmsId)

            val card = accountsById.getValue(CARD_ACCOUNT_ID)
            assertEquals(11_400_000L, card.availableCreditLimitPaise)
            assertEquals(newerTs, card.lastSmsTimestampMillis)
            assertEquals("sms_cc_newer", card.lastSmsId)
        }

    private companion object {
        const val BANK_ACCOUNT_ID = "bank_account_hdfc bank_1234"
        const val CARD_ACCOUNT_ID = "credit_card_hdfc credit card_4821"
    }
}

private fun bankAccount(
    ts: Long,
    balancePaise: Long?,
    lastSmsId: String,
): FinancialAccountEntity =
    FinancialAccountEntity(
        accountId = "bank_account_hdfc bank_1234",
        institution = "HDFC Bank",
        displayName = "HDFC Bank ··1234",
        accountKind = AccountKind.BANK_ACCOUNT,
        last4 = "1234",
        reportedBalancePaise = balancePaise,
        availableCreditLimitPaise = null,
        cycleUpiSpendPaise = 0L,
        lastSmsTimestampMillis = ts,
        lastSmsId = lastSmsId,
        createdAt = ts,
        updatedAt = ts,
    )

private fun creditCardAccount(
    ts: Long,
    availableLimitPaise: Long?,
    lastSmsId: String,
): FinancialAccountEntity =
    FinancialAccountEntity(
        accountId = "credit_card_hdfc credit card_4821",
        institution = "HDFC Credit Card",
        displayName = "HDFC Credit Card ··4821",
        accountKind = AccountKind.CREDIT_CARD,
        last4 = "4821",
        reportedBalancePaise = null,
        availableCreditLimitPaise = availableLimitPaise,
        cycleUpiSpendPaise = 0L,
        lastSmsTimestampMillis = ts,
        lastSmsId = lastSmsId,
        createdAt = ts,
        updatedAt = ts,
        totalCreditLimitPaise = 15_000_000L,
        billingCycleDay = 15,
    )

private fun bankTxn(
    id: String,
    sourceId: String,
    ts: Long,
    balancePaise: Long?,
): FinanceTransactionRecord =
    FinanceTransactionRecord(
        id = id,
        institution = "HDFC Bank",
        isCredit = false,
        amountMinorUnits = 25_000L,
        maskedAccountLast4 = "1234",
        timestampEpochMs = ts,
        sourceMessageFingerprint = sourceId,
        merchantOrPayee = "Grocery Store",
        availableBalancePaise = balancePaise,
        accountKind = AccountKind.BANK_ACCOUNT.name,
        paymentRail = PaymentRail.UPI.name,
    )

private fun creditCardTxn(
    id: String,
    sourceId: String,
    ts: Long,
    availableLimitPaise: Long?,
): FinanceTransactionRecord =
    FinanceTransactionRecord(
        id = id,
        institution = "HDFC Credit Card",
        isCredit = false,
        amountMinorUnits = 50_000L,
        maskedAccountLast4 = "4821",
        timestampEpochMs = ts,
        sourceMessageFingerprint = sourceId,
        merchantOrPayee = "Online Store",
        availableLimitAfterPaise = availableLimitPaise,
        accountKind = AccountKind.CREDIT_CARD.name,
        paymentRail = PaymentRail.CARD.name,
        totalCreditLimitPaise = 15_000_000L,
        billingCycleDay = 15,
    )
