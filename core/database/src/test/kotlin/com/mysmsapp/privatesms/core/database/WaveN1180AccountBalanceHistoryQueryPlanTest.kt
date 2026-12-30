package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.model.UserTransactionOverride
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1180AccountBalanceHistoryQueryPlanTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var repository: OfflinePassbookRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = OfflinePassbookRepository(db.passbookDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `EXPLAIN QUERY PLAN confirms account-scoped SMS, CSV, and override queries use existing indexes`() =
        runTest {
            seedMultiAccountData()
            val sqliteDb = db.openHelper.writableDatabase

            val smsPlan =
                explainQueryPlan(
                    sqliteDb,
                    "SELECT * FROM financial_transactions WHERE accountId IN ('acct-target')",
                )
            assertTrue(
                "Expected index_financial_transactions_accountId in SMS plan: $smsPlan",
                smsPlan.contains("SEARCH ") && smsPlan.contains("index_financial_transactions_accountId"),
            )
            assertFalse("Must not full-scan financial_transactions: $smsPlan", smsPlan.contains("SCAN financial_transactions"))

            val csvPlan =
                explainQueryPlan(
                    sqliteDb,
                    "SELECT * FROM imported_financial_transactions " +
                        "WHERE account_id = 'acct-target' " +
                        "ORDER BY occurred_at_epoch_millis DESC, id DESC",
                )
            assertTrue(
                "Expected composite account_id/occurred_at_epoch_millis index in CSV plan: $csvPlan",
                csvPlan.contains("SEARCH ") &&
                    csvPlan.contains("index_imported_financial_transactions_account_id_occurred_at_epoch_millis"),
            )
            assertFalse(
                "Must not full-scan imported_financial_transactions: $csvPlan",
                csvPlan.contains("SCAN imported_financial_transactions"),
            )

            val overridePlan =
                explainQueryPlan(
                    sqliteDb,
                    "SELECT * FROM user_transaction_overrides WHERE transactionId IN ('txn-1', 'txn-2')",
                )
            assertTrue(
                "Expected primary-key SEARCH in overrides plan: $overridePlan",
                overridePlan.contains("SEARCH ") && overridePlan.contains("user_transaction_overrides"),
            )
            assertFalse(
                "Must not full-scan user_transaction_overrides: $overridePlan",
                overridePlan.contains("SCAN user_transaction_overrides"),
            )
        }

    @Test
    fun `getTransactionsByAccountId filters to target account and sorts descending by timestamp then id`() =
        runTest {
            seedMultiAccountData()
            val csvDao = db.passbookCsvImportDao()

            val targetRows = csvDao.getTransactionsByAccountId("acct-target")
            assertEquals(listOf("csv-t3", "csv-t2-b", "csv-t2-a", "csv-t1"), targetRows.map { it.id })
            assertTrue(targetRows.all { it.accountId == "acct-target" })

            val otherRows = csvDao.getTransactionsByAccountId("acct-other")
            assertEquals(listOf("csv-other-1"), otherRows.map { it.id })

            assertTrue(csvDao.getTransactionsByAccountId("acct-missing").isEmpty())
        }

    @Test
    fun `getUserOverridesByTransactionIds returns only requested overrides and chunks large collections`() =
        runTest {
            val baseTime = 1_770_000_000_000L
            val dao = db.passbookDao()
            val totalOverrides = 230
            for (i in 1..totalOverrides) {
                dao.upsertUserOverride(
                    UserTransactionOverrideEntity(
                        transactionId = "txn-override-$i",
                        overriddenState = FinancialTransactionState.INTERNAL_TRANSFER,
                        overriddenMerchantName = "Merchant $i",
                        updatedAtEpochMillis = baseTime + i,
                    ),
                )
            }

            assertTrue(repository.getUserOverridesByTransactionIds(emptyList()).isEmpty())
            assertTrue(repository.getUserOverridesByTransactionIds(listOf("", "   ")).isEmpty())

            val requestedIds = (1..210).map { "txn-override-$it" } + listOf("txn-override-1", "txn-nonexistent")
            val overrides: Map<String, UserTransactionOverride> =
                repository.getUserOverridesByTransactionIds(requestedIds)

            assertEquals(210, overrides.size)
            assertEquals("Merchant 1", overrides["txn-override-1"]?.overriddenMerchantName)
            assertEquals("Merchant 210", overrides["txn-override-210"]?.overriddenMerchantName)
            assertFalse(overrides.containsKey("txn-override-211"))
            assertFalse(overrides.containsKey("txn-nonexistent"))
        }

    private suspend fun seedMultiAccountData() {
        val baseTime = 1_770_000_000_000L
        val csvDao = db.passbookCsvImportDao()
        val batch =
            ImportedStatementBatchEntity(
                batchId = "batch-1",
                fileName = "statement.csv",
                sourcePreset = "GENERIC",
                totalRows = 5,
                importedCount = 5,
                duplicateSkippedCount = 0,
                errorCount = 0,
                importedAtEpochMillis = baseTime,
            )
        val importedTxns =
            listOf(
                makeImportedTxn("csv-t1", "acct-target", 1, baseTime + 1_000L),
                makeImportedTxn("csv-t2-a", "acct-target", 2, baseTime + 2_000L),
                makeImportedTxn("csv-t2-b", "acct-target", 3, baseTime + 2_000L),
                makeImportedTxn("csv-t3", "acct-target", 4, baseTime + 3_000L),
                makeImportedTxn("csv-other-1", "acct-other", 5, baseTime + 4_000L),
            )
        csvDao.commitBatch(batch = batch, transactions = importedTxns)
    }

    private fun makeImportedTxn(
        id: String,
        accountId: String,
        rowNumber: Int,
        occurredAt: Long,
    ): ImportedFinancialTransactionEntity =
        ImportedFinancialTransactionEntity(
            id = id,
            batchId = "batch-1",
            rowNumber = rowNumber,
            accountId = accountId,
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = FinancialTransactionState.POSTED_EXPENSE,
            rrn = null,
            merchantRaw = "MERCHANT $id",
            merchantNormalized = "merchant-$id",
            merchantDisplayName = "Merchant $id",
            amountPaise = 10_000L,
            occurredAtEpochMillis = occurredAt,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
            currencyCode = "INR",
            categoryName = null,
            tagsSerialized = null,
            note = null,
            createdAtEpochMillis = occurredAt,
            updatedAtEpochMillis = occurredAt,
        )

    private fun explainQueryPlan(
        sqliteDb: SupportSQLiteDatabase,
        sql: String,
    ): String {
        val details = mutableListOf<String>()
        sqliteDb.query("EXPLAIN QUERY PLAN $sql").use { cursor ->
            val detailCol = cursor.getColumnIndex("detail")
            val index = if (detailCol >= 0) detailCol else cursor.columnCount - 1
            while (cursor.moveToNext()) {
                details += cursor.getString(index)
            }
        }
        return details.joinToString(" | ")
    }
}
