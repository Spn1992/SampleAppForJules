package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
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
class WaveN301BackupRestoreTransactionIdQueryTest {
    private lateinit var application: Application
    private lateinit var database: PrivateSmsDatabase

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
    }

    @After
    fun tearDown() {
        if (database.isOpen) {
            database.close()
        }
    }

    @Test
    fun replaceFinanceTransactionsWithSourceLinks_usesTransactionIdsSnapshotWithoutFullSnapshot() =
        runBlocking {
            val realDao = database.passbookDao()
            val fullSnapshotCalls = AtomicInteger(0)
            val idSnapshotCalls = AtomicInteger(0)
            val countingDao =
                object : PassbookDao by realDao {
                    override suspend fun getTransactionsSnapshot(): List<FinancialTransactionEntity> {
                        fullSnapshotCalls.incrementAndGet()
                        throw AssertionError("replaceFinanceTransactionsWithSourceLinks must not call getTransactionsSnapshot()")
                    }

                    override suspend fun getTransactionIdsSnapshot(): List<String> {
                        idSnapshotCalls.incrementAndGet()
                        return realDao.getTransactionIdsSnapshot()
                    }
                }

            val store =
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
                    passbookDaoProvider = { countingDao },
                )

            val existing =
                sampleManualFinance(id = "txn_manual_1", merchant = "Coffee", amountMinorUnits = 15_000L, ts = 1_765_000_001_000L)
            val duplicate =
                sampleManualFinance(id = "txn_manual_1", merchant = "Coffee Dup", amountMinorUnits = 15_000L, ts = 1_765_000_001_000L)
            val fresh =
                sampleManualFinance(id = "txn_manual_2", merchant = "Groceries", amountMinorUnits = 85_000L, ts = 1_765_000_002_000L)

            val firstInserted = store.replaceFinanceTransactionsWithSourceLinks(listOf(existing)) { null }
            val secondInserted = store.replaceFinanceTransactionsWithSourceLinks(listOf(duplicate, fresh)) { null }

            assertEquals(1, firstInserted)
            assertEquals(1, secondInserted)
            assertEquals(0, fullSnapshotCalls.get())
            assertEquals(2, idSnapshotCalls.get())
            assertEquals(setOf("txn_manual_1", "txn_manual_2"), realDao.getTransactionIdsSnapshot().toSet())
        }

    private fun sampleManualFinance(
        id: String,
        merchant: String,
        amountMinorUnits: Long,
        ts: Long,
    ): FinanceTransactionRecord =
        FinanceTransactionRecord(
            id = id,
            institution = "HDFC Bank",
            isCredit = false,
            amountMinorUnits = amountMinorUnits,
            maskedAccountLast4 = "1234",
            timestampEpochMs = ts,
            sourceMessageFingerprint = "manual_$id",
            merchantOrPayee = merchant,
        )
}
