package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.ReminderStatus
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN530RecurringBillWatermarkMigration45To46Test {
    private val dbName = "wave_n530_migration_45_46_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `MIGRATION_45_46 adds nullable watermark columns without data loss and is idempotent`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            seedVersion45Database(context)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                val reminderDao = migratedDb.reminderScheduleDao()
                val recurring = reminderDao.getReminderWithSchedules("rem-v45-recurring")?.reminder
                assertNotNull(recurring)
                assertEquals("Airtel Broadband Bill", recurring?.title)
                assertEquals("FREQ=MONTHLY;INTERVAL=1", recurring?.recurrenceRule)
                assertEquals(99_900L, recurring?.amountPaise)
                assertNull(recurring?.lastReconciledPaymentEpochMillis)
                assertNull(recurring?.lastReconciledTransactionId)

                val oneTime = reminderDao.getReminderWithSchedules("rem-v45-onetime")?.reminder
                assertNotNull(oneTime)
                assertEquals("txn-legacy-901", oneTime?.matchedTransactionId)
                assertNull(oneTime?.lastReconciledPaymentEpochMillis)
                assertNull(oneTime?.lastReconciledTransactionId)

                // Verify idempotency: running MIGRATION_45_46 again must succeed cleanly
                DatabaseMigrations.MIGRATION_45_46.migrate(migratedDb.openHelper.writableDatabase)

                // Verify persisting and reading watermark columns round-trips cleanly
                val watermarkTs = 1_796_000_000_000L
                val updatedRecurring =
                    recurring!!.copy(
                        eventEpochMillis = 1_798_500_000_000L,
                        matchedTransactionId = null,
                        lastReconciledPaymentEpochMillis = watermarkTs,
                        lastReconciledTransactionId = "txn-airtel-dec",
                        updatedAtEpochMillis = watermarkTs + 1_000L,
                    )
                reminderDao.upsertReminder(updatedRecurring)

                val reloaded = reminderDao.getReminderWithSchedules("rem-v45-recurring")?.reminder
                assertNotNull(reloaded)
                assertEquals(ReminderStatus.ACTIVE.name, reloaded?.status)
                assertNull(reloaded?.matchedTransactionId)
                assertEquals(watermarkTs, reloaded?.lastReconciledPaymentEpochMillis)
                assertEquals("txn-airtel-dec", reloaded?.lastReconciledTransactionId)
            } finally {
                migratedDb.close()
            }
        }

    private fun seedVersion45Database(context: Context) {
        val pre46Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 45 }
        val v45Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(45) {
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
                            pre46Migrations.forEach { it.migrate(db) }
                            db.execSQL(
                                """
                                INSERT INTO `reminders` (
                                    `reminder_id`, `source_message_id`, `reminder_type`, `title`,
                                    `provider_name`, `event_epoch_millis`, `amount_paise`, `reference_code`,
                                    `status`, `recurrence_rule`, `created_at_epoch_millis`,
                                    `updated_at_epoch_millis`, `user_modified_at_epoch_millis`,
                                    `matched_transaction_id`
                                ) VALUES
                                    (
                                        'rem-v45-recurring', 101, 'BILL', 'Airtel Broadband Bill',
                                        'Airtel', 1796500000000, 99900, 'ACCT 554433',
                                        'ACTIVE', 'FREQ=MONTHLY;INTERVAL=1', 1795000000000,
                                        1795000000000, NULL, NULL
                                    ),
                                    (
                                        'rem-v45-onetime', 102, 'BILL', 'BESCOM Electricity Bill',
                                        'BESCOM', 1796600000000, 184000, 'CA 123456',
                                        'COMPLETED', NULL, 1795100000000,
                                        1795200000000, NULL, 'txn-legacy-901'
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
        FrameworkSQLiteOpenHelperFactory().create(v45Config).use { helper ->
            helper.writableDatabase
        }
    }
}
