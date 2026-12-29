package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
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
class WaveN1074ReceiptParentTransactionIdQueryTest {
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        if (db.isOpen) {
            db.close()
        }
    }

    @Test
    fun passbookDao_getExistingTransactionIds_handlesEmptyDuplicatesMissingAndChunking() =
        runTest {
            val dao = db.passbookDao()
            val totalRows = 450
            seedSmsTransactions(dao, totalRows)

            assertTrue(dao.getExistingTransactionIds(emptyList()).isEmpty())
            assertTrue(dao.getExistingTransactionIds(listOf("missing_1", "missing_2")).isEmpty())

            val subsetQuery = listOf("txn_0", "txn_205", "txn_0", "missing_x", "txn_449")
            assertEquals(setOf("txn_0", "txn_205", "txn_449"), dao.getExistingTransactionIds(subsetQuery).toSet())

            val largeQuery =
                List(totalRows) { idx -> "txn_$idx" } +
                    List(30) { idx -> "missing_$idx" } +
                    listOf("txn_0", "txn_1", "txn_200", "txn_449")
            val matched = dao.getExistingTransactionIds(largeQuery)
            assertEquals(totalRows, matched.size)
            assertEquals((0 until totalRows).map { "txn_$it" }.toSet(), matched.toSet())

            val defaultImplDao =
                object : PassbookDao by dao {
                    override suspend fun getExistingTransactionIds(transactionIds: List<String>): List<String> =
                        super.getExistingTransactionIds(transactionIds)
                }
            assertEquals(
                setOf("txn_0", "txn_449"),
                defaultImplDao.getExistingTransactionIds(listOf("txn_0", "missing", "txn_449")).toSet(),
            )
        }

    @Test
    fun passbookCsvImportDao_getExistingTransactionIds_handlesEmptyDuplicatesMissingAndChunking() =
        runTest {
            val dao = db.passbookCsvImportDao()
            val totalRows = 450
            seedCsvTransactions(dao, totalRows)

            assertTrue(dao.getExistingTransactionIds(emptyList()).isEmpty())
            assertTrue(dao.getExistingTransactionIds(listOf("csv_missing_1")).isEmpty())

            val subsetQuery = listOf("csv_txn_0", "csv_txn_210", "csv_txn_0", "csv_missing", "csv_txn_449")
            assertEquals(
                setOf("csv_txn_0", "csv_txn_210", "csv_txn_449"),
                dao.getExistingTransactionIds(subsetQuery).toSet(),
            )

            val largeQuery =
                List(totalRows) { idx -> "csv_txn_$idx" } +
                    List(30) { idx -> "csv_missing_$idx" } +
                    listOf("csv_txn_0", "csv_txn_200", "csv_txn_449")
            val matched = dao.getExistingTransactionIds(largeQuery)
            assertEquals(totalRows, matched.size)
            assertEquals((0 until totalRows).map { "csv_txn_$it" }.toSet(), matched.toSet())

            val defaultImplCsvDao =
                object : PassbookCsvImportDao by dao {
                    override suspend fun getExistingTransactionIds(transactionIds: List<String>): List<String> =
                        super.getExistingTransactionIds(transactionIds)
                }
            assertEquals(
                setOf("csv_txn_0", "csv_txn_449"),
                defaultImplCsvDao.getExistingTransactionIds(listOf("csv_txn_0", "csv_missing", "csv_txn_449")).toSet(),
            )
        }

    @Test
    fun explainQueryPlan_getExistingTransactionIds_usesPrimaryKeySearchWithoutTempBTree() =
        runTest {
            seedSmsTransactions(db.passbookDao(), count = 10)
            seedCsvTransactions(db.passbookCsvImportDao(), count = 10)
            val sqliteDb = db.openHelper.writableDatabase

            val smsPlan =
                explainQueryPlan(
                    sqliteDb,
                    "SELECT id FROM financial_transactions WHERE id IN ('txn_0', 'txn_1', 'txn_2')",
                )
            assertPrimaryKeySearchWithoutTempBTree("financial_transactions", smsPlan)

            val csvPlan =
                explainQueryPlan(
                    sqliteDb,
                    "SELECT id FROM imported_financial_transactions WHERE id IN ('csv_txn_0', 'csv_txn_1', 'csv_txn_2')",
                )
            assertPrimaryKeySearchWithoutTempBTree("imported_financial_transactions", csvPlan)
        }

    private fun assertPrimaryKeySearchWithoutTempBTree(
        tableName: String,
        planLines: List<String>,
    ) {
        val joined = planLines.joinToString("\n")
        assertTrue(
            "Expected primary-key SEARCH on $tableName in EXPLAIN QUERY PLAN:\n$joined",
            joined.contains("SEARCH TABLE $tableName") || joined.contains("SEARCH $tableName"),
        )
        assertTrue(
            "Expected covering primary-key index lookup on $tableName in EXPLAIN QUERY PLAN:\n$joined",
            joined.contains("sqlite_autoindex_${tableName}_1") || joined.contains("PRIMARY KEY"),
        )
        assertFalse("Unexpected full table SCAN on $tableName:\n$joined", joined.contains("SCAN "))
        assertFalse("Unexpected TEMP B-TREE sort on $tableName:\n$joined", joined.contains("USE TEMP B-TREE FOR ORDER BY"))
    }

    private fun explainQueryPlan(
        sqliteDb: SupportSQLiteDatabase,
        sql: String,
    ): List<String> {
        val lines = ArrayList<String>()
        sqliteDb.query("EXPLAIN QUERY PLAN $sql").use { cursor ->
            val detailIdx = cursor.getColumnIndex("detail").takeIf { it >= 0 } ?: (cursor.columnCount - 1)
            while (cursor.moveToNext()) {
                lines.add(cursor.getString(detailIdx))
            }
        }
        return lines
    }

    private suspend fun seedSmsTransactions(
        dao: PassbookDao,
        count: Int,
    ) {
        val baseTs = 1_760_000_000_000L
        dao.insertSmsMessagesIgnore(
            listOf(
                SmsMessageMetaEntity(
                    smsId = "sms_n1074_1",
                    senderAddress = "AD-HDFCBK-T",
                    previewBody = "INR 500 debited",
                    timestampEpochMillis = baseTs,
                    simSlot = 0,
                    category = "Transactions",
                    createdAt = baseTs,
                    updatedAt = baseTs,
                ),
            ),
        )
        dao.upsertAccounts(
            listOf(
                FinancialAccountEntity(
                    accountId = "acct_n1074_1",
                    institution = "HDFC Bank",
                    displayName = "HDFC Bank ··1234",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "1234",
                    reportedBalancePaise = 100_000L,
                    availableCreditLimitPaise = null,
                    cycleUpiSpendPaise = 0L,
                    lastSmsTimestampMillis = baseTs,
                    lastSmsId = "sms_n1074_1",
                    createdAt = baseTs,
                    updatedAt = baseTs,
                ),
            ),
        )
        val rows = List(count) { idx -> buildSmsTransaction(idx = idx, baseTs = baseTs) }
        dao.upsertTransactions(rows)
    }

    private fun buildSmsTransaction(
        idx: Int,
        baseTs: Long,
    ): FinancialTransactionEntity =
        FinancialTransactionEntity(
            id = "txn_$idx",
            sourceSmsId = "sms_n1074_1",
            pairedSourceSmsId = null,
            accountId = "acct_n1074_1",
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
            rrn = null,
            merchantRaw = "MERCHANT_$idx",
            merchantNormalized = "merchant_$idx",
            merchantDisplayName = "Merchant $idx",
            amountPaise = 25_000L,
            maxMandateCapPaise = null,
            scheduledDebitEpochMillis = null,
            occurredAtEpochMillis = baseTs + idx,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
            reportedBalanceAfterPaise = 75_000L,
            availableLimitAfterPaise = null,
            confidence = 0.95f,
            userOverridden = false,
            createdAt = baseTs,
            updatedAt = baseTs,
        )

    private suspend fun seedCsvTransactions(
        dao: PassbookCsvImportDao,
        count: Int,
    ) {
        val baseTs = 1_760_000_000_000L
        val batch =
            ImportedStatementBatchEntity(
                batchId = "batch_n1074",
                fileName = "statement.csv",
                sourcePreset = "GENERIC",
                totalRows = count,
                importedCount = count,
                duplicateSkippedCount = 0,
                errorCount = 0,
                importedAtEpochMillis = baseTs,
            )
        val rows =
            List(count) { idx ->
                ImportedFinancialTransactionEntity(
                    id = "csv_txn_$idx",
                    batchId = "batch_n1074",
                    rowNumber = idx + 1,
                    accountId = "acct_n1074_1",
                    institution = "HDFC Bank",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "1234",
                    state = FinancialTransactionState.POSTED_EXPENSE,
                    rrn = null,
                    merchantRaw = "CSV_MERCHANT_$idx",
                    merchantNormalized = "csv_merchant_$idx",
                    merchantDisplayName = "CSV Merchant $idx",
                    amountPaise = 40_000L,
                    occurredAtEpochMillis = baseTs + idx,
                    paymentRail = PaymentRail.UPI,
                    direction = TransactionDirection.DEBIT,
                    currencyCode = "INR",
                    categoryName = null,
                    tagsSerialized = "",
                    note = null,
                    createdAtEpochMillis = baseTs,
                    updatedAtEpochMillis = baseTs,
                )
            }
        dao.commitBatch(batch, rows)
    }
}
