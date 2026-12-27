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
class ManualRecurringTemplatesMigration59To60Test {
    private val dbName = "manual_recurring_templates_migration_59_60_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `MIGRATION_59_60 creates manual recurring tables and preserves existing recurring commitments`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)
            seedVersion59Database(context)

            val migratedDb = openMigratedDatabase(context)
            try {
                // Existing v59 passbook_recurring_commitments rows remain intact
                val existingOverride =
                    migratedDb.passbookRecurringCommitmentDao().getByMerchantKeys(listOf("netflix")).singleOrNull()
                assertEquals("PAUSED", existingOverride?.lifecycleState)
                assertEquals(6, existingOverride?.remainingInstallments)

                val dao = migratedDb.passbookManualRecurringTemplateDao()
                val template = sampleTemplateEntity()
                val occurrence = sampleOccurrenceEntity()
                dao.upsertTemplate(template)
                dao.upsertOccurrences(listOf(occurrence))

                assertEquals(listOf("mrt-rent-1"), dao.getAllTemplatesSnapshot().map { it.id })
                assertEquals(listOf("mrt-rent-1:2026-12-01"), dao.getAllOccurrencesSnapshot().map { it.occurrenceKey })

                // Re-running MIGRATION_59_60 must be idempotent and preserve rows
                DatabaseMigrations.MIGRATION_59_60.migrate(migratedDb.openHelper.writableDatabase)
                assertEquals(listOf("mrt-rent-1"), dao.observeAllTemplates().first().map { it.id })
                assertEquals(
                    listOf("mrt-rent-1:2026-12-01"),
                    dao.observeAllOccurrences().first().map { it.occurrenceKey },
                )

                val templateIndices = readIndexNames(migratedDb, "passbook_manual_recurring_templates")
                assertTrue("index_passbook_manual_recurring_templates_lifecycle_state_direction" in templateIndices)
                assertTrue("index_passbook_manual_recurring_templates_updated_at_epoch_millis" in templateIndices)

                val occurrenceIndices = readIndexNames(migratedDb, "passbook_manual_recurring_occurrences")
                assertTrue(
                    "index_passbook_manual_recurring_occurrences_template_id_due_local_date_iso" in occurrenceIndices,
                )
            } finally {
                migratedDb.close()
            }
        }

    @Test
    fun `clearAllTables wipes passbook_manual_recurring_templates and occurrences cleanly`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val dao = db.passbookManualRecurringTemplateDao()
                dao.upsertTemplate(sampleTemplateEntity())
                dao.upsertOccurrences(listOf(sampleOccurrenceEntity()))
                assertEquals(1, dao.getAllTemplatesSnapshot().size)
                assertEquals(1, dao.getAllOccurrencesSnapshot().size)

                db.clearAllTables()

                assertTrue(dao.getAllTemplatesSnapshot().isEmpty())
                assertTrue(dao.getAllOccurrencesSnapshot().isEmpty())
            } finally {
                db.close()
            }
        }

    private fun openMigratedDatabase(context: Context): PrivateSmsDatabase =
        Room
            .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
            .addMigrations(*DatabaseMigrations.allMigrations)
            .allowMainThreadQueries()
            .setQueryExecutor(Runnable::run)
            .setTransactionExecutor(Runnable::run)
            .build()

    private fun sampleTemplateEntity(): PassbookManualRecurringTemplateEntity =
        PassbookManualRecurringTemplateEntity(
            id = "mrt-rent-1",
            direction = "DEBIT",
            merchantName = "House Rent",
            amountPaise = 2_500_000L,
            categoryKey = "BILLS_AND_UTILITIES",
            cadence = "MONTHLY",
            startDateIso = "2026-12-01",
            endDateIso = "2027-11-01",
            remainingCount = 12,
            postingMode = "CONFIRM_ON_DUE",
            lifecycleState = "ACTIVE",
            note = "Paid in cash",
            tagsJson = "[\"housing\",\"rent\"]",
            lastProcessedDueDateIso = "2026-12-01",
            createdAtEpochMillis = 1_796_000_000_000L,
            updatedAtEpochMillis = 1_796_000_000_000L,
        )

    private fun sampleOccurrenceEntity(): PassbookManualRecurringOccurrenceEntity =
        PassbookManualRecurringOccurrenceEntity(
            occurrenceKey = "mrt-rent-1:2026-12-01",
            templateId = "mrt-rent-1",
            dueLocalDateIso = "2026-12-01",
            status = "POSTED",
            postedExpenseId = "cash_rec_mrt-rent-1_2026-12-01",
            processedAtEpochMillis = 1_796_000_000_000L,
        )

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

    private fun seedVersion59Database(context: Context) {
        val pre60Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 59 }
        val v59Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(59) {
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
                            pre60Migrations.forEach { it.migrate(db) }
                            db.execSQL(
                                """
                                INSERT INTO `passbook_recurring_commitments` (
                                    `merchant_key`, `lifecycle_state`, `remaining_installments`,
                                    `cadence_override`, `commitment_kind_override`, `updated_at_epoch_millis`
                                ) VALUES (
                                    'netflix', 'PAUSED', 6,
                                    'MONTHLY', 'SUBSCRIPTION', 1796000000000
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
        FrameworkSQLiteOpenHelperFactory().create(v59Config).use { helper ->
            helper.writableDatabase
        }
    }
}
