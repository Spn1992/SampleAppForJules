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
class WaveN1240RecurringRenewalMigration73To74Test {
    private val dbName = "wave_n1240_migration_73_74_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `MIGRATION_73_74 adds reminder columns, preserves existing rows, is idempotent, and supports round-trip updates`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            seedVersion73Database(context)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                val writableDb = migratedDb.openHelper.writableDatabase
                val templateColumns = readColumnNames(writableDb, "passbook_manual_recurring_templates")
                val commitmentColumns = readColumnNames(writableDb, "passbook_recurring_commitments")

                assertTrue("reminder_enabled" in templateColumns)
                assertTrue("reminder_lead_days" in templateColumns)
                assertTrue("reminder_enabled" in commitmentColumns)
                assertTrue("reminder_lead_days" in commitmentColumns)

                val templateDao = migratedDb.passbookManualRecurringTemplateDao()
                val commitmentDao = migratedDb.passbookRecurringCommitmentDao()

                val migratedTemplate = templateDao.getAllTemplatesSnapshot().single()
                assertEquals("tpl-v73-rent", migratedTemplate.id)
                assertEquals("House Rent", migratedTemplate.merchantName)
                assertEquals(1_500_000L, migratedTemplate.amountPaise)
                assertTrue(migratedTemplate.reminderEnabled)
                assertNull(migratedTemplate.reminderLeadDays)

                val migratedCommitment = commitmentDao.getAllSnapshot().single()
                assertEquals("netflix", migratedCommitment.merchantKey)
                assertEquals("ACTIVE", migratedCommitment.lifecycleState)
                assertTrue(migratedCommitment.reminderEnabled)
                assertNull(migratedCommitment.reminderLeadDays)

                // Re-running MIGRATION_73_74 must be idempotent and preserve all rows.
                DatabaseMigrations.MIGRATION_73_74.migrate(writableDb)
                assertEquals(1, templateDao.getAllTemplatesSnapshot().size)
                assertEquals(1, commitmentDao.getAllSnapshot().size)

                // Round-trip persistence of custom reminderEnabled and reminderLeadDays values.
                templateDao.upsertTemplate(
                    migratedTemplate.copy(
                        reminderEnabled = false,
                        reminderLeadDays = 7,
                        updatedAtEpochMillis = 1_800_000_010_000L,
                    ),
                )
                commitmentDao.upsert(
                    migratedCommitment.copy(
                        reminderEnabled = true,
                        reminderLeadDays = 1,
                        updatedAtEpochMillis = 1_800_000_010_000L,
                    ),
                )

                val updatedTemplate = templateDao.getAllTemplatesSnapshot().single()
                assertFalse(updatedTemplate.reminderEnabled)
                assertEquals(7, updatedTemplate.reminderLeadDays)

                val updatedCommitment = commitmentDao.getAllSnapshot().single()
                assertTrue(updatedCommitment.reminderEnabled)
                assertEquals(1, updatedCommitment.reminderLeadDays)
            } finally {
                migratedDb.close()
            }
        }

    private fun readColumnNames(
        db: SupportSQLiteDatabase,
        tableName: String,
    ): Set<String> {
        val columns = LinkedHashSet<String>()
        db.query("PRAGMA table_info(`$tableName`)").use { cursor ->
            val nameIdx = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                if (nameIdx >= 0) {
                    columns += cursor.getString(nameIdx)
                }
            }
        }
        return columns
    }

    private fun seedVersion73Database(context: Context) {
        val pre74Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 73 }
        val v73Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(73) {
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
                            pre74Migrations.forEach { it.migrate(db) }
                            db.execSQL(
                                """
                                INSERT INTO `passbook_manual_recurring_templates` (
                                    `id`, `direction`, `merchant_name`, `amount_paise`,
                                    `category_key`, `cadence`, `start_date_iso`, `end_date_iso`,
                                    `remaining_count`, `posting_mode`, `lifecycle_state`, `note`,
                                    `tags_json`, `last_processed_due_date_iso`,
                                    `created_at_epoch_millis`, `updated_at_epoch_millis`
                                ) VALUES (
                                    'tpl-v73-rent', 'DEBIT', 'House Rent', 1500000,
                                    'BILLS_AND_UTILITIES', 'MONTHLY', '2026-01-05', NULL,
                                    NULL, 'CONFIRM_ON_DUE', 'ACTIVE', '',
                                    '[]', NULL,
                                    1800000000000, 1800000000000
                                )
                                """.trimIndent(),
                            )
                            db.execSQL(
                                """
                                INSERT INTO `passbook_recurring_commitments` (
                                    `merchant_key`, `lifecycle_state`, `remaining_installments`,
                                    `cadence_override`, `commitment_kind_override`, `updated_at_epoch_millis`
                                ) VALUES (
                                    'netflix', 'ACTIVE', NULL,
                                    'MONTHLY', 'SUBSCRIPTION', 1800000000000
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
        FrameworkSQLiteOpenHelperFactory().create(v73Config).use { helper ->
            helper.writableDatabase
        }
    }
}
