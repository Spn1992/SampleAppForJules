package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1176PassbookCsvCompositeIndexesMigration70To71Test {
    private val dbName = "wave_n1176_migration_70_71_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `MIGRATION_70_71 replaces CSV indexes, preserves rows, is idempotent, and eliminates temp B-trees`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)
            seedVersion70Database(context, dbName)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                val sqliteDb = migratedDb.openHelper.writableDatabase
                sqliteDb.query("PRAGMA foreign_key_check").use { cursor ->
                    assertFalse("Expected zero foreign_key_check violations", cursor.moveToFirst())
                }
                assertCompositeIndexesInstalled(sqliteDb)
                assertPreservedRowOrder(migratedDb.passbookCsvImportDao())

                // Re-running MIGRATION_70_71 must be idempotent and preserve all rows and indexes.
                DatabaseMigrations.MIGRATION_70_71.migrate(sqliteDb)
                assertCompositeIndexesInstalled(sqliteDb)
                assertPreservedRowOrder(migratedDb.passbookCsvImportDao())

                assertAllCsvQueryPlansAvoidTempBTree(sqliteDb)
            } finally {
                migratedDb.close()
            }
        }

    @Test
    fun `benchmark compares Passbook CSV queries before and after v71 composite indexes`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val sqliteDb = db.openHelper.writableDatabase
                val baseTime = 1_800_000_000_000L
                val windowStart = baseTime + 500_000L
                val windowEnd = baseTime + 2_500_000L
                seedBenchmarkCsvDataset(sqliteDb, baseTime, batchCount = 120, txnsPerBatch = 50)

                val iterations = 15
                val v71Batches = readStringColumn(sqliteDb, SQL_RECENT_BATCHES, arrayOf(50), "batch_id")
                val v71Window =
                    readStringColumn(sqliteDb, SQL_WINDOW_TXNS, arrayOf(windowStart, windowEnd), "id")
                val v71AllTxns = readStringColumn(sqliteDb, SQL_ALL_TXNS, emptyArray(), "id")
                val v71ByBatch = readStringColumn(sqliteDb, SQL_BY_BATCH, arrayOf("bench-batch-042"), "id")

                val afterBatches = measureQueryMicros(sqliteDb, iterations, SQL_RECENT_BATCHES, arrayOf(50))
                val afterWindow =
                    measureQueryMicros(sqliteDb, iterations, SQL_WINDOW_TXNS, arrayOf(windowStart, windowEnd))
                val afterAllTxns = measureQueryMicros(sqliteDb, iterations, SQL_ALL_TXNS)
                val afterByBatch =
                    measureQueryMicros(sqliteDb, iterations, SQL_BY_BATCH, arrayOf("bench-batch-042"))

                // Revert to v70 single-column indexes on the exact same dataset.
                REVERT_TO_V70_INDEX_SQL.forEach(sqliteDb::execSQL)

                assertEquals(v71Batches, readStringColumn(sqliteDb, SQL_RECENT_BATCHES, arrayOf(50), "batch_id"))
                assertEquals(
                    v71Window,
                    readStringColumn(sqliteDb, SQL_WINDOW_TXNS, arrayOf(windowStart, windowEnd), "id"),
                )
                assertEquals(v71AllTxns, readStringColumn(sqliteDb, SQL_ALL_TXNS, emptyArray(), "id"))
                assertEquals(
                    v71ByBatch,
                    readStringColumn(sqliteDb, SQL_BY_BATCH, arrayOf("bench-batch-042"), "id"),
                )

                val beforeBatches = measureQueryMicros(sqliteDb, iterations, SQL_RECENT_BATCHES, arrayOf(50))
                val beforeWindow =
                    measureQueryMicros(sqliteDb, iterations, SQL_WINDOW_TXNS, arrayOf(windowStart, windowEnd))
                val beforeAllTxns = measureQueryMicros(sqliteDb, iterations, SQL_ALL_TXNS)
                val beforeByBatch =
                    measureQueryMicros(sqliteDb, iterations, SQL_BY_BATCH, arrayOf("bench-batch-042"))

                println(
                    "Room v71 Passbook CSV Composite Index Benchmark (120 batches / 6,000 txns, median/p95 us): " +
                        "recentBatches v70=$beforeBatches -> v71=$afterBatches | " +
                        "windowTxns v70=$beforeWindow -> v71=$afterWindow | " +
                        "allTxns v70=$beforeAllTxns -> v71=$afterAllTxns | " +
                        "byBatch v70=$beforeByBatch -> v71=$afterByBatch",
                )
                assertTrue(afterBatches.first >= 0L && afterWindow.first >= 0L)
                assertTrue(afterAllTxns.first >= 0L && afterByBatch.first >= 0L)
            } finally {
                db.close()
            }
        }
}

private fun assertCompositeIndexesInstalled(db: SupportSQLiteDatabase) {
    val batchIndices = readIndexNames(db, "imported_statement_batches")
    assertFalse("Expected legacy batch index dropped: $batchIndices", LEGACY_BATCH_INDEX in batchIndices)
    assertTrue("Expected $BATCH_COMPOSITE_INDEX in $batchIndices", BATCH_COMPOSITE_INDEX in batchIndices)

    val txnIndices = readIndexNames(db, "imported_financial_transactions")
    assertFalse("Expected legacy batch_id index dropped: $txnIndices", LEGACY_TXN_BATCH_INDEX in txnIndices)
    assertFalse("Expected legacy occurred_at index dropped: $txnIndices", LEGACY_TXN_OCCURRED_INDEX in txnIndices)
    assertTrue("Expected $TXN_BATCH_ROW_INDEX in $txnIndices", TXN_BATCH_ROW_INDEX in txnIndices)
    assertTrue("Expected $TXN_OCCURRED_ID_INDEX in $txnIndices", TXN_OCCURRED_ID_INDEX in txnIndices)
    assertTrue("index_imported_financial_transactions_account_id_occurred_at_epoch_millis" in txnIndices)
    assertTrue(
        "index_imported_financial_transactions_last4_merchant_normalized_amount_paise_occurred_at_epoch_millis" in
            txnIndices,
    )
    assertTrue("index_imported_financial_transactions_rrn" in txnIndices)
}

private suspend fun assertPreservedRowOrder(csvDao: PassbookCsvImportDao) {
    val expectedBatchOrder = listOf("batch-v70-c", "batch-v70-b", "batch-v70-a")
    assertEquals(expectedBatchOrder, csvDao.observeRecentBatches().first().map { it.batchId })
    assertEquals(expectedBatchOrder, csvDao.getRecentBatchesSnapshot().map { it.batchId })
    assertEquals(expectedBatchOrder, csvDao.getAllBatchesSnapshot().map { it.batchId })

    val expectedTxnOrder = listOf("csv:v70:3", "csv:v70:2", "csv:v70:1")
    assertEquals(expectedTxnOrder, csvDao.observeAllTransactions().first().map { it.id })
    assertEquals(expectedTxnOrder, csvDao.getAllTransactionsSnapshot().map { it.id })
    assertEquals(
        listOf("csv:v70:2", "csv:v70:1"),
        csvDao.observeTransactionsInWindow(1_799_000_000_000L, 1_799_000_005_000L).first().map { it.id },
    )
    assertEquals(
        listOf("csv:v70:1", "csv:v70:2"),
        csvDao.getTransactionsByBatchId("batch-v70-a").map { it.id },
    )
}

private fun assertAllCsvQueryPlansAvoidTempBTree(db: SupportSQLiteDatabase) {
    assertPlanUsesIndexWithoutTempBTree(db, "observeRecentBatches", SQL_RECENT_BATCHES, arrayOf(50), BATCH_COMPOSITE_INDEX)
    assertPlanUsesIndexWithoutTempBTree(db, "getAllBatchesSnapshot", SQL_ALL_BATCHES, emptyArray(), BATCH_COMPOSITE_INDEX)
    assertPlanUsesIndexWithoutTempBTree(
        db = db,
        label = "observeTransactionsInWindow",
        sql = SQL_WINDOW_TXNS,
        bindArgs = arrayOf(1_799_000_000_000L, 1_799_000_020_000L),
        expectedIndex = TXN_OCCURRED_ID_INDEX,
    )
    assertPlanUsesIndexWithoutTempBTree(db, "observeAllTransactions", SQL_ALL_TXNS, emptyArray(), TXN_OCCURRED_ID_INDEX)
    assertPlanUsesIndexWithoutTempBTree(db, "getTransactionsByBatchId", SQL_BY_BATCH, arrayOf("batch-v70-a"), TXN_BATCH_ROW_INDEX)
    assertPlanUsesIndexWithoutTempBTree(
        db = db,
        label = "deleteTransactionsByBatchId",
        sql = "DELETE FROM imported_financial_transactions WHERE batch_id = ?",
        bindArgs = arrayOf("batch-v70-a"),
        expectedIndex = TXN_BATCH_ROW_INDEX,
    )
    assertPlanUsesIndexWithoutTempBTree(db, "observeTransactionTimeBounds", SQL_TIME_BOUNDS, emptyArray(), TXN_OCCURRED_ID_INDEX)
    assertPlanUsesIndexWithoutTempBTree(
        db = db,
        label = "observeDistinctTransactionYearMonths",
        sql = SQL_DISTINCT_MONTHS_CTE,
        bindArgs = emptyArray(),
        expectedIndex = TXN_OCCURRED_ID_INDEX,
    )
}

private fun assertPlanUsesIndexWithoutTempBTree(
    db: SupportSQLiteDatabase,
    label: String,
    sql: String,
    bindArgs: Array<Any>,
    expectedIndex: String,
) {
    val lines = mutableListOf<String>()
    db.query("EXPLAIN QUERY PLAN $sql", bindArgs).use { cursor ->
        val detailIdx = cursor.getColumnIndex("detail")
        while (cursor.moveToNext()) {
            lines += if (detailIdx >= 0) cursor.getString(detailIdx) else cursor.getString(cursor.columnCount - 1)
        }
    }
    val plan = lines.joinToString(" | ")
    assertTrue("Expected $label to use $expectedIndex, got: $plan", plan.contains(expectedIndex, ignoreCase = true))
    assertFalse("Expected no USE TEMP B-TREE for $label, got: $plan", plan.contains("USE TEMP B-TREE", ignoreCase = true))
}

private fun readIndexNames(
    db: SupportSQLiteDatabase,
    tableName: String,
): Set<String> =
    buildSet {
        db.query("PRAGMA index_list(`$tableName`)").use { cursor ->
            val nameIdx = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                if (nameIdx >= 0) add(cursor.getString(nameIdx))
            }
        }
    }

private fun seedVersion70Database(
    context: Context,
    dbName: String,
) {
    val pre71Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 70 }
    val v70Config =
        SupportSQLiteOpenHelper.Configuration
            .builder(context)
            .name(dbName)
            .callback(
                object : SupportSQLiteOpenHelper.Callback(70) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(SEED_APP_METADATA_TABLE_SQL)
                        db.execSQL(SEED_APP_METADATA_INDEX_SQL)
                        pre71Migrations.forEach { it.migrate(db) }
                        db.execSQL(SEED_V70_BATCHES_SQL)
                        db.execSQL(SEED_V70_TXNS_SQL)
                    }

                    override fun onUpgrade(
                        db: SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int,
                    ) = Unit
                },
            ).build()
    FrameworkSQLiteOpenHelperFactory().create(v70Config).use { helper ->
        helper.writableDatabase
    }
}

private fun seedBenchmarkCsvDataset(
    db: SupportSQLiteDatabase,
    baseTime: Long,
    batchCount: Int,
    txnsPerBatch: Int,
) {
    db.beginTransaction()
    try {
        val batchStmt = db.compileStatement(INSERT_BENCH_BATCH_SQL)
        val txnStmt = db.compileStatement(INSERT_BENCH_TXN_SQL)
        for (b in 0 until batchCount) {
            val batchId = "bench-batch-${b.toString().padStart(3, '0')}"
            val importedAt = baseTime + ((b / 3) * 10_000L)
            batchStmt.clearBindings()
            batchStmt.bindString(1, batchId)
            batchStmt.bindString(2, "$batchId.csv")
            batchStmt.bindLong(3, txnsPerBatch.toLong())
            batchStmt.bindLong(4, txnsPerBatch.toLong())
            batchStmt.bindLong(5, importedAt)
            batchStmt.executeInsert()

            for (r in 0 until txnsPerBatch) {
                val rowNum = txnsPerBatch - r
                val occurredAt = baseTime + (((b * txnsPerBatch + r) / 4) * 2_000L)
                txnStmt.clearBindings()
                txnStmt.bindString(1, "csv_bench_${b}_$r")
                txnStmt.bindString(2, batchId)
                txnStmt.bindLong(3, rowNum.toLong())
                txnStmt.bindString(4, "rrn_${b}_$r")
                txnStmt.bindLong(5, occurredAt)
                txnStmt.executeInsert()
            }
        }
        db.setTransactionSuccessful()
    } finally {
        db.endTransaction()
    }
}

private fun readStringColumn(
    db: SupportSQLiteDatabase,
    sql: String,
    bindArgs: Array<Any>,
    column: String,
): List<String> =
    buildList {
        db.query(sql, bindArgs).use { cursor ->
            val idx = cursor.getColumnIndexOrThrow(column)
            while (cursor.moveToNext()) {
                add(cursor.getString(idx))
            }
        }
    }

private fun measureQueryMicros(
    db: SupportSQLiteDatabase,
    iterations: Int,
    sql: String,
    bindArgs: Array<Any> = emptyArray(),
): Pair<Long, Long> {
    // Warm up query plan cache before timing.
    db.query(sql, bindArgs).use { cursor ->
        while (cursor.moveToNext()) {
            // Drain cursor to measure full scan + row materialization.
        }
    }
    val samples =
        LongArray(iterations) {
            val start = System.nanoTime()
            db.query(sql, bindArgs).use { cursor ->
                while (cursor.moveToNext()) {
                    // Drain cursor.
                }
            }
            (System.nanoTime() - start) / 1_000L
        }
    samples.sort()
    val median = samples[samples.size / 2]
    val p95 = samples[((samples.size - 1) * 95) / 100]
    return median to p95
}

private const val LEGACY_BATCH_INDEX =
    "index_imported_statement_batches_imported_at_epoch_millis"
private const val LEGACY_TXN_BATCH_INDEX =
    "index_imported_financial_transactions_batch_id"
private const val LEGACY_TXN_OCCURRED_INDEX =
    "index_imported_financial_transactions_occurred_at_epoch_millis"

private const val BATCH_COMPOSITE_INDEX =
    "index_imported_statement_batches_imported_at_epoch_millis_batch_id"
private const val TXN_BATCH_ROW_INDEX =
    "index_imported_financial_transactions_batch_id_row_number"
private const val TXN_OCCURRED_ID_INDEX =
    "index_imported_financial_transactions_occurred_at_epoch_millis_id"

private const val SQL_RECENT_BATCHES =
    "SELECT * FROM imported_statement_batches ORDER BY imported_at_epoch_millis DESC, batch_id DESC LIMIT ?"
private const val SQL_ALL_BATCHES =
    "SELECT * FROM imported_statement_batches ORDER BY imported_at_epoch_millis DESC, batch_id DESC"
private const val SQL_WINDOW_TXNS =
    "SELECT * FROM imported_financial_transactions " +
        "WHERE occurred_at_epoch_millis >= ? AND occurred_at_epoch_millis < ? " +
        "ORDER BY occurred_at_epoch_millis DESC, id DESC"
private const val SQL_ALL_TXNS =
    "SELECT * FROM imported_financial_transactions ORDER BY occurred_at_epoch_millis DESC, id DESC"
private const val SQL_BY_BATCH =
    "SELECT * FROM imported_financial_transactions WHERE batch_id = ? ORDER BY row_number ASC"
private const val SQL_TIME_BOUNDS =
    "SELECT MIN(occurred_at_epoch_millis) AS minTimestampMillis, " +
        "MAX(occurred_at_epoch_millis) AS maxTimestampMillis " +
        "FROM imported_financial_transactions"
private const val SQL_DISTINCT_MONTHS_CTE =
    "WITH RECURSIVE distinct_months(ts) AS (" +
        "SELECT MIN(occurred_at_epoch_millis) FROM imported_financial_transactions " +
        "WHERE occurred_at_epoch_millis IS NOT NULL " +
        "UNION ALL " +
        "SELECT (" +
        "SELECT MIN(t.occurred_at_epoch_millis) FROM imported_financial_transactions t " +
        "WHERE t.occurred_at_epoch_millis >= (" +
        "CAST(strftime('%s', strftime('%Y-%m-01 00:00:00', (distinct_months.ts + 19800000) / 1000, 'unixepoch'), " +
        "'+1 month') AS INTEGER) * 1000 - 19800000)" +
        ") FROM distinct_months WHERE distinct_months.ts IS NOT NULL" +
        ") SELECT strftime('%Y-%m', (ts + 19800000) / 1000, 'unixepoch') FROM distinct_months WHERE ts IS NOT NULL"

private const val INSERT_BENCH_BATCH_SQL =
    "INSERT INTO imported_statement_batches (" +
        "batch_id, file_name, source_preset, total_rows, imported_count, " +
        "duplicate_skipped_count, error_count, imported_at_epoch_millis" +
        ") VALUES (?, ?, 'CUSTOM_CSV', ?, ?, 0, 0, ?)"
private const val INSERT_BENCH_TXN_SQL =
    "INSERT INTO imported_financial_transactions (" +
        "id, batch_id, row_number, account_id, institution, account_kind, last4, state, rrn, " +
        "merchant_raw, merchant_normalized, merchant_display_name, amount_paise, " +
        "occurred_at_epoch_millis, payment_rail, direction, currency_code, " +
        "created_at_epoch_millis, updated_at_epoch_millis" +
        ") VALUES (?, ?, ?, 'acct_1234', 'HDFC Bank', 'BANK_ACCOUNT', '1234', 'POSTED_EXPENSE', ?, " +
        "'Swiggy', 'swiggy', 'Swiggy', 25000, ?, 'UPI', 'DEBIT', 'INR', 1800000000000, 1800000000000)"

private val REVERT_TO_V70_INDEX_SQL =
    listOf(
        "DROP INDEX IF EXISTS `$BATCH_COMPOSITE_INDEX`",
        "DROP INDEX IF EXISTS `$TXN_BATCH_ROW_INDEX`",
        "DROP INDEX IF EXISTS `$TXN_OCCURRED_ID_INDEX`",
        "CREATE INDEX IF NOT EXISTS `$LEGACY_BATCH_INDEX` " +
            "ON `imported_statement_batches` (`imported_at_epoch_millis`)",
        "CREATE INDEX IF NOT EXISTS `$LEGACY_TXN_BATCH_INDEX` " +
            "ON `imported_financial_transactions` (`batch_id`)",
        "CREATE INDEX IF NOT EXISTS `$LEGACY_TXN_OCCURRED_INDEX` " +
            "ON `imported_financial_transactions` (`occurred_at_epoch_millis`)",
    )

private val SEED_APP_METADATA_TABLE_SQL =
    """
    CREATE TABLE IF NOT EXISTS `app_metadata` (
        `metadata_key` TEXT NOT NULL,
        `metadata_value` TEXT NOT NULL,
        `created_at_epoch_millis` INTEGER NOT NULL,
        `updated_at_epoch_millis` INTEGER NOT NULL,
        PRIMARY KEY(`metadata_key`)
    )
    """.trimIndent()

private const val SEED_APP_METADATA_INDEX_SQL =
    "CREATE INDEX IF NOT EXISTS `index_app_metadata_updated_at_epoch_millis` " +
        "ON `app_metadata` (`updated_at_epoch_millis`)"

private val SEED_V70_BATCHES_SQL =
    """
    INSERT INTO `imported_statement_batches` (
        `batch_id`, `file_name`, `source_preset`, `total_rows`,
        `imported_count`, `duplicate_skipped_count`, `error_count`,
        `imported_at_epoch_millis`
    ) VALUES
        ('batch-v70-a', 'a.csv', 'CUSTOM_CSV', 2, 2, 0, 0, 1799000000000),
        ('batch-v70-b', 'b.csv', 'CUSTOM_CSV', 1, 1, 0, 0, 1799000000000),
        ('batch-v70-c', 'c.csv', 'CUSTOM_CSV', 0, 0, 0, 0, 1799000010000)
    """.trimIndent()

private val SEED_V70_TXNS_SQL =
    """
    INSERT INTO `imported_financial_transactions` (
        `id`, `batch_id`, `row_number`, `account_id`, `institution`,
        `account_kind`, `last4`, `state`, `rrn`, `merchant_raw`,
        `merchant_normalized`, `merchant_display_name`, `amount_paise`,
        `occurred_at_epoch_millis`, `payment_rail`, `direction`,
        `currency_code`, `category_name`, `tags_serialized`, `note`,
        `created_at_epoch_millis`, `updated_at_epoch_millis`
    ) VALUES
        (
            'csv:v70:2', 'batch-v70-a', 2, 'acct_1234', 'HDFC Bank',
            'BANK_ACCOUNT', '1234', 'POSTED_EXPENSE', 'RRN2', 'Swiggy',
            'swiggy', 'Swiggy', 45000, 1799000000000, 'UPI', 'DEBIT',
            'INR', NULL, NULL, NULL, 1799000000000, 1799000000000
        ),
        (
            'csv:v70:1', 'batch-v70-a', 1, 'acct_1234', 'HDFC Bank',
            'BANK_ACCOUNT', '1234', 'POSTED_EXPENSE', 'RRN1', 'Zomato',
            'zomato', 'Zomato', 32000, 1799000000000, 'UPI', 'DEBIT',
            'INR', NULL, NULL, NULL, 1799000000000, 1799000000000
        ),
        (
            'csv:v70:3', 'batch-v70-b', 1, 'acct_5678', 'ICICI Bank',
            'BANK_ACCOUNT', '5678', 'POSTED_EXPENSE', 'RRN3', 'Metro',
            'metro', 'Metro', 12000, 1799000010000, 'CARD', 'DEBIT',
            'INR', NULL, NULL, NULL, 1799000010000, 1799000010000
        )
    """.trimIndent()
