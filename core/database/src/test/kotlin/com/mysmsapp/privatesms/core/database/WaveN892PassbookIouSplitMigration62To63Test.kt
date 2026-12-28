package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
@Suppress("LongMethod")
class WaveN892PassbookIouSplitMigration62To63Test {
    private val dbName = "wave_n892_migration_62_63_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `MIGRATION_62_63 adds split columns and index, preserves legacy single IOU rows, and is idempotent`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            seedVersion62Database(context)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                val dao = migratedDb.passbookIouDao()

                // Legacy single-counterparty IOU row and settlement link are preserved with null split metadata
                val entries = dao.getAllEntriesSnapshot()
                assertEquals(1, entries.size)
                val legacy = entries.single()
                assertEquals("iou-v62-single", legacy.iouId)
                assertEquals("Asha Rao", legacy.counterpartyName)
                assertEquals("SMS-6201", legacy.sourceTransactionId)
                assertEquals(120_000L, legacy.principalAmountPaise)
                assertNull(legacy.splitGroupId)
                assertNull(legacy.splitMode)

                val settlements = dao.getAllSettlementLinksSnapshot()
                assertEquals(listOf("settle-v62-1"), settlements.map { it.settlementId })

                // Multi-person split batch sharing one sourceTransactionId and splitGroupId can be persisted atomically
                val splitRows =
                    listOf(
                        PassbookIouEntryEntity(
                            iouId = "iou-split-1",
                            counterpartyName = "Priya",
                            normalizedCounterpartyKey = "priya",
                            direction = "LENT",
                            principalAmountPaise = 50_000L,
                            currencyCode = "INR",
                            sourceTransactionId = "SMS-9001",
                            note = "Team dinner",
                            settlementStatus = "OPEN",
                            createdAtEpochMillis = 1_797_000_000_000L,
                            updatedAtEpochMillis = 1_797_000_000_000L,
                            splitGroupId = "split-batch-1",
                            splitMode = "EQUAL",
                        ),
                        PassbookIouEntryEntity(
                            iouId = "iou-split-2",
                            counterpartyName = "Rohan",
                            normalizedCounterpartyKey = "rohan",
                            direction = "LENT",
                            principalAmountPaise = 50_000L,
                            currencyCode = "INR",
                            sourceTransactionId = "SMS-9001",
                            note = "Team dinner",
                            settlementStatus = "OPEN",
                            createdAtEpochMillis = 1_797_000_000_000L,
                            updatedAtEpochMillis = 1_797_000_000_000L,
                            splitGroupId = "split-batch-1",
                            splitMode = "EQUAL",
                        ),
                    )
                dao.applySplitBatch(entriesToUpsert = splitRows, entryIdsToDelete = emptyList())

                val allAfterInsert = dao.getAllEntriesSnapshot()
                assertEquals(3, allAfterInsert.size)
                val batchRows = allAfterInsert.filter { it.sourceTransactionId == "SMS-9001" }
                assertEquals(2, batchRows.size)
                assertTrue(batchRows.all { it.splitGroupId == "split-batch-1" && it.splitMode == "EQUAL" })

                // Re-running MIGRATION_62_63 must be idempotent and preserve all rows
                DatabaseMigrations.MIGRATION_62_63.migrate(migratedDb.openHelper.writableDatabase)
                assertEquals(3, dao.getAllEntriesSnapshot().size)
                assertEquals(1, dao.getAllSettlementLinksSnapshot().size)

                // Verify expected split_group_id index exists
                val entryIndices = readIndexNames(migratedDb, "passbook_iou_entries")
                assertTrue("index_passbook_iou_entries_split_group_id" in entryIndices)
            } finally {
                migratedDb.close()
            }
        }

    @Test
    fun `applySplitBatch atomically updates participants while preserving settlement links on retained rows`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val dao = db.passbookIouDao()
                val priya =
                    PassbookIouEntryEntity(
                        iouId = "iou-priya",
                        counterpartyName = "Priya",
                        normalizedCounterpartyKey = "priya",
                        direction = "LENT",
                        principalAmountPaise = 60_000L,
                        sourceTransactionId = "SMS-9100",
                        settlementStatus = "OPEN",
                        createdAtEpochMillis = 1_000L,
                        updatedAtEpochMillis = 1_000L,
                        splitGroupId = "split-9100",
                        splitMode = "EXACT",
                    )
                val rohan =
                    PassbookIouEntryEntity(
                        iouId = "iou-rohan",
                        counterpartyName = "Rohan",
                        normalizedCounterpartyKey = "rohan",
                        direction = "LENT",
                        principalAmountPaise = 40_000L,
                        sourceTransactionId = "SMS-9100",
                        settlementStatus = "OPEN",
                        createdAtEpochMillis = 1_000L,
                        updatedAtEpochMillis = 1_000L,
                        splitGroupId = "split-9100",
                        splitMode = "EXACT",
                    )
                dao.applySplitBatch(entriesToUpsert = listOf(priya, rohan), entryIdsToDelete = emptyList())
                dao.upsertSettlementLink(
                    PassbookIouSettlementLinkEntity(
                        settlementId = "settle-priya-1",
                        iouId = "iou-priya",
                        repaymentTransactionId = "SMS-9105",
                        amountPaise = 20_000L,
                        settledAtEpochMillis = 1_500L,
                        createdAtEpochMillis = 1_500L,
                        updatedAtEpochMillis = 1_500L,
                    ),
                )

                // Update Priya's share and remove Rohan in one atomic transaction
                val updatedPriya = priya.copy(principalAmountPaise = 70_000L, updatedAtEpochMillis = 2_000L)
                val meera =
                    PassbookIouEntryEntity(
                        iouId = "iou-meera",
                        counterpartyName = "Meera",
                        normalizedCounterpartyKey = "meera",
                        direction = "LENT",
                        principalAmountPaise = 30_000L,
                        sourceTransactionId = "SMS-9100",
                        settlementStatus = "OPEN",
                        createdAtEpochMillis = 2_000L,
                        updatedAtEpochMillis = 2_000L,
                        splitGroupId = "split-9100",
                        splitMode = "EXACT",
                    )
                dao.applySplitBatch(
                    entriesToUpsert = listOf(updatedPriya, meera),
                    entryIdsToDelete = listOf("iou-rohan"),
                )

                val remaining = dao.getAllEntriesSnapshot().associateBy { it.iouId }
                assertEquals(setOf("iou-priya", "iou-meera"), remaining.keys)
                assertEquals(70_000L, remaining.getValue("iou-priya").principalAmountPaise)
                // Critical invariant: @Upsert updates Priya in place without triggering ON DELETE CASCADE
                val links = dao.getAllSettlementLinksSnapshot()
                assertEquals(listOf("settle-priya-1"), links.map { it.settlementId })
                assertEquals(20_000L, links.single().amountPaise)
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

    private fun seedVersion62Database(context: Context) {
        val pre63Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 62 }
        val v62Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(62) {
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
                            pre63Migrations.forEach { it.migrate(db) }
                            db.execSQL(
                                """
                                INSERT INTO `passbook_iou_entries` (
                                    `iou_id`, `counterparty_name`, `normalized_counterparty_key`,
                                    `direction`, `principal_amount_paise`, `currency_code`,
                                    `source_transaction_id`, `due_date_epoch_millis`, `note`,
                                    `settlement_status`, `created_at_epoch_millis`, `updated_at_epoch_millis`
                                ) VALUES (
                                    'iou-v62-single', 'Asha Rao', 'asha rao',
                                    'LENT', 120000, 'INR',
                                    'SMS-6201', NULL, 'Legacy single IOU',
                                    'OPEN', 1796500000000, 1796500000000
                                )
                                """.trimIndent(),
                            )
                            db.execSQL(
                                """
                                INSERT INTO `passbook_iou_settlement_links` (
                                    `settlement_id`, `iou_id`, `repayment_transaction_id`,
                                    `amount_paise`, `note`, `settled_at_epoch_millis`,
                                    `created_at_epoch_millis`, `updated_at_epoch_millis`
                                ) VALUES (
                                    'settle-v62-1', 'iou-v62-single', 'SMS-6205',
                                    40000, 'Partial UPI', 1796510000000,
                                    1796510000000, 1796510000000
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
        FrameworkSQLiteOpenHelperFactory().create(v62Config).use { helper ->
            helper.writableDatabase
        }
    }
}
