@file:Suppress("LongMethod")

package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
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
class WaveN717PassbookCsvImportMigration57To58Test {
    private val dbName = "wave_n717_migration_57_58_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `MIGRATION_57_58 creates csv import tables and indices, preserves v57 Passbook data, and is idempotent`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            seedVersion57Database(context)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                // Existing v57 SMS-derived Passbook rows and manual net worth accounts remain intact.
                val existingSms = migratedDb.passbookDao().getSmsById("sms:v57:1")
                assertEquals("HDFCBK", existingSms?.senderAddress)
                val existingTxn = migratedDb.passbookDao().getTransactionById("txn:v57:1")
                assertEquals(250_00L, existingTxn?.amountPaise)
                val existingManual = migratedDb.passbookNetWorthDao().getAllManualAccountsSnapshot()
                assertEquals(listOf("manual-v57-1"), existingManual.map { it.accountId })

                val csvDao = migratedDb.passbookCsvImportDao()
                val batch =
                    ImportedStatementBatchEntity(
                        batchId = "batch-1",
                        fileName = "hdfc_statement_2026.csv",
                        sourcePreset = "CUSTOM_CSV",
                        totalRows = 2,
                        importedCount = 1,
                        duplicateSkippedCount = 1,
                        errorCount = 0,
                        importedAtEpochMillis = 1_796_100_000_000L,
                    )
                val importedTxn =
                    ImportedFinancialTransactionEntity(
                        id = "csv_import:batch-1:2",
                        batchId = "batch-1",
                        rowNumber = 2,
                        accountId = "bank_account_hdfc_bank_1234",
                        institution = "HDFC Bank",
                        accountKind = AccountKind.BANK_ACCOUNT,
                        last4 = "1234",
                        state = FinancialTransactionState.POSTED_EXPENSE,
                        rrn = "612345678901",
                        merchantRaw = "Swiggy",
                        merchantNormalized = "swiggy",
                        merchantDisplayName = "Swiggy",
                        amountPaise = 499_00L,
                        occurredAtEpochMillis = 1_796_050_000_000L,
                        paymentRail = PaymentRail.UPI,
                        direction = TransactionDirection.DEBIT,
                        currencyCode = "INR",
                        categoryName = "FOOD_AND_DINING",
                        tagsSerialized = "lunch|office",
                        note = "Team lunch",
                        createdAtEpochMillis = 1_796_100_000_000L,
                        updatedAtEpochMillis = 1_796_100_000_000L,
                    )
                csvDao.commitBatch(batch, listOf(importedTxn))

                assertEquals(listOf("batch-1"), csvDao.getRecentBatchesSnapshot().map { it.batchId })
                assertEquals(listOf("csv_import:batch-1:2"), csvDao.getAllTransactionsSnapshot().map { it.id })
                assertEquals(
                    listOf("csv_import:batch-1:2"),
                    csvDao.observeTransactionsInWindow(1_796_000_000_000L, 1_796_200_000_000L).first().map { it.id },
                )

                // Verify expected indices exist after upgrading through allMigrations (v57 -> v71).
                val batchIndices = readIndexNames(migratedDb, "imported_statement_batches")
                assertTrue(
                    "index_imported_statement_batches_imported_at_epoch_millis_batch_id" in batchIndices,
                )

                val txnIndices = readIndexNames(migratedDb, "imported_financial_transactions")
                assertTrue("index_imported_financial_transactions_batch_id_row_number" in txnIndices)
                assertTrue("index_imported_financial_transactions_occurred_at_epoch_millis_id" in txnIndices)
                assertTrue("index_imported_financial_transactions_account_id_occurred_at_epoch_millis" in txnIndices)
                assertTrue(
                    "index_imported_financial_transactions_last4_merchant_normalized_amount_paise_occurred_at_epoch_millis" in
                        txnIndices,
                )
                assertTrue("index_imported_financial_transactions_rrn" in txnIndices)

                // Re-running MIGRATION_57_58 must be idempotent and preserve rows.
                DatabaseMigrations.MIGRATION_57_58.migrate(migratedDb.openHelper.writableDatabase)
                assertEquals(listOf("batch-1"), csvDao.observeRecentBatches().first().map { it.batchId })
                assertEquals(listOf("csv_import:batch-1:2"), csvDao.observeAllTransactions().first().map { it.id })

                // Undoing batch removes only imported rows and leaves SMS-derived transactions untouched.
                val deleted = csvDao.undoBatch("batch-1")
                assertEquals(1, deleted)
                assertTrue(csvDao.getRecentBatchesSnapshot().isEmpty())
                assertTrue(csvDao.getAllTransactionsSnapshot().isEmpty())
                assertEquals("txn:v57:1", migratedDb.passbookDao().getTransactionById("txn:v57:1")?.id)
                assertTrue(csvDao.getTransactionsByBatchId("batch-1").isEmpty())
            } finally {
                migratedDb.close()
            }
        }

    @Test
    fun `clearAllTables wipes both imported_statement_batches and imported_financial_transactions cleanly`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val dao = db.passbookCsvImportDao()
                dao.commitBatch(
                    batch =
                        ImportedStatementBatchEntity(
                            batchId = "batch-wipe",
                            fileName = "bluecoins.csv",
                            sourcePreset = "BLUECOINS_STANDARD",
                            totalRows = 1,
                            importedCount = 1,
                            duplicateSkippedCount = 0,
                            errorCount = 0,
                            importedAtEpochMillis = 1_000L,
                        ),
                    transactions =
                        listOf(
                            ImportedFinancialTransactionEntity(
                                id = "csv_import:batch-wipe:2",
                                batchId = "batch-wipe",
                                rowNumber = 2,
                                accountId = "bank_account_sbi_5678",
                                institution = "SBI",
                                accountKind = AccountKind.BANK_ACCOUNT,
                                last4 = "5678",
                                state = FinancialTransactionState.POSTED_EXPENSE,
                                merchantRaw = "Coffee",
                                merchantNormalized = "coffee",
                                merchantDisplayName = "Coffee",
                                amountPaise = 120_00L,
                                occurredAtEpochMillis = 1_000L,
                                paymentRail = PaymentRail.CARD,
                                direction = TransactionDirection.DEBIT,
                                createdAtEpochMillis = 1_000L,
                                updatedAtEpochMillis = 1_000L,
                            ),
                        ),
                )
                assertEquals(1, dao.getRecentBatchesSnapshot().size)
                assertEquals(1, dao.getAllTransactionsSnapshot().size)

                db.clearAllTables()

                assertTrue(dao.getRecentBatchesSnapshot().isEmpty())
                assertTrue(dao.getAllTransactionsSnapshot().isEmpty())
            } finally {
                db.close()
            }
        }

    private fun readIndexNames(
        db: PrivateSmsDatabase,
        tableName: String,
    ): Set<String> {
        val indexNames = mutableSetOf<String>()
        db.openHelper.readableDatabase
            .query("PRAGMA index_list(`$tableName`)")
            .use { cursor ->
                val nameIdx = cursor.getColumnIndex("name")
                while (cursor.moveToNext()) {
                    if (nameIdx >= 0) indexNames += cursor.getString(nameIdx)
                }
            }
        return indexNames
    }

    private fun seedVersion57Database(context: Context) {
        val pre58Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 57 }
        val v57Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(57) {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            db.execSQL(
                                """
                                CREATE TABLE IF NOT EXISTS `app_metadata` (
                                    `metadata_key` TEXT NOT NULL,
                                    `metadata_value` TEXT NOT NULL,
                                    `created_at_epoch_millis` INTEGER NOT NULL,
                                    `updated_at_epoch_millis` INTEGER NOT NULL,
                                    PRIMARY KEY(`metadata_key`)
                                )
                                """.trimIndent(),
                            )
                            db.execSQL(
                                "CREATE INDEX IF NOT EXISTS `index_app_metadata_updated_at_epoch_millis` " +
                                    "ON `app_metadata` (`updated_at_epoch_millis`)",
                            )
                            pre58Migrations.forEach { it.migrate(db) }
                            db.execSQL(
                                """
                                INSERT INTO `sms_message_meta` (
                                    `smsId`, `senderAddress`, `previewBody`, `timestampEpochMillis`,
                                    `simSlot`, `category`, `createdAt`, `updatedAt`
                                ) VALUES (
                                    'sms:v57:1', 'HDFCBK', 'Rs 250 debited from A/c XX1234', 1796000000000,
                                    1, 'Transactions', 1796000000000, 1796000000000
                                )
                                """.trimIndent(),
                            )
                            db.execSQL(
                                """
                                INSERT INTO `financial_transactions` (
                                    `id`, `sourceSmsId`, `pairedSourceSmsId`, `accountId`, `counterpartyAccountId`,
                                    `institution`, `accountKind`, `last4`, `counterpartyLast4`, `state`,
                                    `mandateStatus`, `supersededByTransactionId`, `matchedMandateId`,
                                    `umnOrMandateRef`, `rrn`, `merchantRaw`, `merchantNormalized`,
                                    `merchantDisplayName`, `amountPaise`, `maxMandateCapPaise`,
                                    `scheduledDebitEpochMillis`, `occurredAtEpochMillis`, `paymentRail`,
                                    `direction`, `reportedBalanceAfterPaise`, `availableLimitAfterPaise`,
                                    `confidence`, `userOverridden`, `createdAt`, `updatedAt`, `currencyCode`,
                                    `parsedAmountPaise`
                                ) VALUES (
                                    'txn:v57:1', 'sms:v57:1', NULL, 'bank_account_hdfc_bank_1234', NULL,
                                    'HDFC Bank', 'BANK_ACCOUNT', '1234', NULL, 'POSTED_EXPENSE',
                                    'NONE', NULL, NULL, NULL, '611111111111', 'Zomato', 'zomato',
                                    'Zomato', 25000, NULL, NULL, 1796000000000, 'UPI', 'DEBIT',
                                    NULL, NULL, 0.98, 0, 1796000000000, 1796000000000, 'INR', NULL
                                )
                                """.trimIndent(),
                            )
                            db.execSQL(
                                """
                                INSERT INTO `passbook_manual_accounts` (
                                    `account_id`, `name`, `side`, `category`, `current_balance_paise`,
                                    `currency_code`, `note`, `is_hidden`, `created_at_epoch_millis`,
                                    `updated_at_epoch_millis`
                                ) VALUES (
                                    'manual-v57-1', 'PPF Account', 'ASSET', 'INVESTMENT', 5000000,
                                    'INR', NULL, 0, 1796000000000, 1796000000000
                                )
                                """.trimIndent(),
                            )
                        }

                        override fun onUpgrade(
                            db: SupportSQLiteDatabase,
                            oldVersion: Int,
                            newVersion: Int,
                        ) = Unit
                    },
                ).build()
        FrameworkSQLiteOpenHelperFactory().create(v57Config).use { helper ->
            helper.writableDatabase
        }
    }
}
