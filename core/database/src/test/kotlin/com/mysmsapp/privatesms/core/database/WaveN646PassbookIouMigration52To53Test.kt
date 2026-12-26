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
@Suppress("LongMethod")
class WaveN646PassbookIouMigration52To53Test {
    private val dbName = "wave_n646_migration_52_53_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `MIGRATION_52_53 creates IOU tables and indices, preserves v52 data, and is idempotent`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            seedVersion52Database(context)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                // Existing v52 savings goals rows are preserved
                val goals = migratedDb.passbookSavingsGoalDao().getAllGoalsSnapshot()
                assertEquals(listOf("goal-v52-1"), goals.map { it.goalId })

                // New IOU tables are usable immediately
                val dao = migratedDb.passbookIouDao()
                val iou =
                    PassbookIouEntryEntity(
                        iouId = "iou-dinner-1",
                        counterpartyName = "Rahul Sharma",
                        normalizedCounterpartyKey = "rahul sharma",
                        direction = "LENT",
                        principalAmountPaise = 150_000L,
                        currencyCode = "INR",
                        sourceTransactionId = "SMS-101",
                        dueDateEpochMillis = 1_820_000_000_000L,
                        note = "Group dinner split",
                        settlementStatus = "OPEN",
                        createdAtEpochMillis = 1_796_000_000_000L,
                        updatedAtEpochMillis = 1_796_000_000_000L,
                    )
                val settlement =
                    PassbookIouSettlementLinkEntity(
                        settlementId = "settle-1",
                        iouId = "iou-dinner-1",
                        repaymentTransactionId = "SMS-109",
                        amountPaise = 50_000L,
                        note = "Partial UPI repayment",
                        settledAtEpochMillis = 1_796_100_000_000L,
                        createdAtEpochMillis = 1_796_100_000_000L,
                        updatedAtEpochMillis = 1_796_100_000_000L,
                    )
                dao.upsertEntry(iou)
                dao.upsertSettlementLink(settlement)

                assertEquals(listOf("iou-dinner-1"), dao.getAllEntriesSnapshot().map { it.iouId })
                assertEquals(listOf("settle-1"), dao.getAllSettlementLinksSnapshot().map { it.settlementId })
                assertEquals(
                    "iou-dinner-1",
                    dao.getAllEntriesSnapshot().firstOrNull { it.sourceTransactionId == "SMS-101" }?.iouId,
                )

                // Re-running MIGRATION_52_53 must be idempotent and preserve rows
                DatabaseMigrations.MIGRATION_52_53.migrate(migratedDb.openHelper.writableDatabase)
                assertEquals(listOf("iou-dinner-1"), dao.getAllEntriesSnapshot().map { it.iouId })
                assertEquals(listOf("settle-1"), dao.getAllSettlementLinksSnapshot().map { it.settlementId })

                // Verify all expected indices exist
                val entryIndices = readIndexNames(migratedDb, "passbook_iou_entries")
                assertTrue("index_passbook_iou_entries_normalized_counterparty_key_updated_at_epoch_millis" in entryIndices)
                assertTrue("index_passbook_iou_entries_settlement_status_updated_at_epoch_millis" in entryIndices)
                assertTrue("index_passbook_iou_entries_source_transaction_id" in entryIndices)

                val settlementIndices = readIndexNames(migratedDb, "passbook_iou_settlement_links")
                assertTrue("index_passbook_iou_settlement_links_iou_id_settled_at_epoch_millis" in settlementIndices)
                assertTrue("index_passbook_iou_settlement_links_repayment_transaction_id" in settlementIndices)
                assertTrue("index_passbook_iou_settlement_links_updated_at_epoch_millis" in settlementIndices)
            } finally {
                migratedDb.close()
            }
        }

    @Test
    fun `deleting an IOU entry cascades cleanly to its settlement links without leaving orphaned rows`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val dao = db.passbookIouDao()
                val iou1 =
                    PassbookIouEntryEntity(
                        iouId = "iou-1",
                        counterpartyName = "Priya",
                        normalizedCounterpartyKey = "priya",
                        direction = "LENT",
                        principalAmountPaise = 200_000L,
                        createdAtEpochMillis = 1_000L,
                        updatedAtEpochMillis = 1_000L,
                    )
                val iou2 =
                    PassbookIouEntryEntity(
                        iouId = "iou-2",
                        counterpartyName = "Rohan",
                        normalizedCounterpartyKey = "rohan",
                        direction = "BORROWED",
                        principalAmountPaise = 80_000L,
                        createdAtEpochMillis = 2_000L,
                        updatedAtEpochMillis = 2_000L,
                    )
                dao.upsertEntries(listOf(iou1, iou2))
                dao.upsertSettlementLinks(
                    listOf(
                        PassbookIouSettlementLinkEntity(
                            settlementId = "s-1a",
                            iouId = "iou-1",
                            repaymentTransactionId = "SMS-200",
                            amountPaise = 100_000L,
                            settledAtEpochMillis = 1_100L,
                            createdAtEpochMillis = 1_100L,
                            updatedAtEpochMillis = 1_100L,
                        ),
                        PassbookIouSettlementLinkEntity(
                            settlementId = "s-1b",
                            iouId = "iou-1",
                            repaymentTransactionId = null,
                            amountPaise = 50_000L,
                            settledAtEpochMillis = 1_200L,
                            createdAtEpochMillis = 1_200L,
                            updatedAtEpochMillis = 1_200L,
                        ),
                        PassbookIouSettlementLinkEntity(
                            settlementId = "s-2a",
                            iouId = "iou-2",
                            repaymentTransactionId = null,
                            amountPaise = 80_000L,
                            settledAtEpochMillis = 2_100L,
                            createdAtEpochMillis = 2_100L,
                            updatedAtEpochMillis = 2_100L,
                        ),
                    ),
                )

                assertEquals(3, dao.observeAllSettlementLinks().first().size)

                dao.deleteEntryById("iou-1")

                assertEquals(listOf("iou-2"), dao.getAllEntriesSnapshot().map { it.iouId })
                assertEquals(
                    emptyList<String>(),
                    dao.getAllSettlementLinksSnapshot().filter { it.iouId == "iou-1" }.map { it.settlementId },
                )
                assertEquals(listOf("s-2a"), dao.getAllSettlementLinksSnapshot().map { it.settlementId })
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

    private fun seedVersion52Database(context: Context) {
        val pre53Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 52 }
        val v52Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(52) {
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
                            pre53Migrations.forEach { it.migrate(db) }
                            db.execSQL(
                                """
                                INSERT INTO `passbook_savings_goals` (
                                    `goal_id`, `name`, `target_amount_paise`, `currency_code`,
                                    `is_archived`, `created_at_epoch_millis`, `updated_at_epoch_millis`
                                ) VALUES (
                                    'goal-v52-1', 'Emergency Fund', 5000000, 'INR',
                                    0, 1796000000000, 1796000000000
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
        FrameworkSQLiteOpenHelperFactory().create(v52Config).use { helper ->
            helper.writableDatabase
        }
    }
}
