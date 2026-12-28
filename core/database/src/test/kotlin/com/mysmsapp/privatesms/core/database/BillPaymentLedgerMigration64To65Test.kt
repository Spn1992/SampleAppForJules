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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
@Suppress("LongMethod")
class BillPaymentLedgerMigration64To65Test {
    private val dbName = "bill_payment_ledger_migration_64_65_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `MIGRATION_64_65 creates reminder_payments with cascade, unique txn index, and preserves existing bills`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            val cycleDueEpoch = 1_799_000_000_000L
            seedVersion64Database(context, cycleDueEpoch)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                val dao = migratedDb.reminderScheduleDao()

                // Existing v64 bill reminder loads cleanly with 0 paid and full remaining due
                val initialBundle = dao.getReminderWithSchedules("rem-v64-bill")!!
                assertEquals(500_000L, initialBundle.reminder.amountPaise)
                assertEquals(0L, initialBundle.paidAmountPaise)
                assertEquals(500_000L, initialBundle.remainingAmountPaise)
                assertTrue(initialBundle.payments.isEmpty())

                // Insert manual payment of Rs 2,000 and auto-reconciled payment of Rs 1,000
                val manualPayment =
                    ReminderPaymentEntity(
                        paymentId = "pay-manual-1",
                        reminderId = "rem-v64-bill",
                        amountPaise = 200_000L,
                        paidAtEpochMillis = cycleDueEpoch - 200_000L,
                        sourceType = ReminderPaymentSource.MANUAL,
                        note = "UPI part payment",
                        linkedTransactionId = null,
                        cycleEventEpochMillis = cycleDueEpoch,
                        createdAtEpochMillis = cycleDueEpoch - 200_000L,
                    )
                val autoPayment =
                    ReminderPaymentEntity(
                        paymentId = "pay-auto-1",
                        reminderId = "rem-v64-bill",
                        amountPaise = 100_000L,
                        paidAtEpochMillis = cycleDueEpoch - 100_000L,
                        sourceType = ReminderPaymentSource.AUTO_RECONCILED,
                        note = null,
                        linkedTransactionId = "txn-hdfc-001",
                        cycleEventEpochMillis = cycleDueEpoch,
                        createdAtEpochMillis = cycleDueEpoch - 100_000L,
                    )
                // Duplicate linked_transaction_id for the same reminder must be ignored by unique index
                val duplicateAutoPayment =
                    autoPayment.copy(
                        paymentId = "pay-auto-dup",
                        amountPaise = 100_000L,
                    )
                // Prior-cycle payment must not count toward current cycle paidAmountPaise
                val priorCyclePayment =
                    ReminderPaymentEntity(
                        paymentId = "pay-prior-cycle",
                        reminderId = "rem-v64-bill",
                        amountPaise = 500_000L,
                        paidAtEpochMillis = cycleDueEpoch - 2_592_000_000L,
                        sourceType = ReminderPaymentSource.AUTO_RECONCILED,
                        note = null,
                        linkedTransactionId = "txn-prior-cycle",
                        cycleEventEpochMillis = cycleDueEpoch - 2_592_000_000L,
                        createdAtEpochMillis = cycleDueEpoch - 2_592_000_000L,
                    )

                assertTrue(dao.insertReminderPaymentIgnoreConflict(manualPayment) > 0L)
                assertTrue(dao.insertReminderPaymentIgnoreConflict(autoPayment) > 0L)
                assertEquals(-1L, dao.insertReminderPaymentIgnoreConflict(duplicateAutoPayment))
                assertTrue(dao.insertReminderPaymentIgnoreConflict(priorCyclePayment) > 0L)

                val updatedBundle = dao.getReminderWithSchedules("rem-v64-bill")!!
                assertEquals(2, updatedBundle.currentCyclePayments.size)
                assertEquals(300_000L, updatedBundle.paidAmountPaise)
                assertEquals(200_000L, updatedBundle.remainingAmountPaise)

                // Re-running MIGRATION_64_65 is idempotent and preserves ledger rows
                DatabaseMigrations.MIGRATION_64_65.migrate(migratedDb.openHelper.writableDatabase)
                assertEquals(3, dao.getPaymentsForReminder("rem-v64-bill").size)

                val indices = readIndexNames(migratedDb, "reminder_payments")
                assertTrue("idx_rem_pay_reminder_time" in indices)
                assertTrue("idx_rem_pay_reminder_txn" in indices)

                // Deleting parent reminder cascades to reminder_payments
                migratedDb.openHelper.writableDatabase.execSQL(
                    "DELETE FROM `reminders` WHERE `reminder_id` = 'rem-v64-bill'",
                )
                assertTrue(dao.getPaymentsForReminder("rem-v64-bill").isEmpty())
            } finally {
                migratedDb.close()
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

    private fun seedVersion64Database(
        context: Context,
        cycleDueEpoch: Long,
    ) {
        val pre65Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 64 }
        val v64Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(64) {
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
                            pre65Migrations.forEach { it.migrate(db) }
                            db.execSQL(
                                """
                                INSERT INTO `reminders` (
                                    `reminder_id`, `reminder_type`, `status`, `title`,
                                    `provider_name`, `amount_paise`, `event_epoch_millis`,
                                    `source_message_id`, `reference_code`, `recurrence_rule`,
                                    `created_at_epoch_millis`, `updated_at_epoch_millis`,
                                    `matched_transaction_id`, `user_modified_at_epoch_millis`
                                ) VALUES (
                                    'rem-v64-bill', 'BILL', 'ACTIVE', 'HDFC Credit Card Bill',
                                    'HDFC Bank', 500000, $cycleDueEpoch,
                                    NULL, 'Card XX4821', NULL,
                                    ${cycleDueEpoch - 86_400_000L}, ${cycleDueEpoch - 86_400_000L},
                                    NULL, NULL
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
        FrameworkSQLiteOpenHelperFactory().create(v64Config).use { helper ->
            helper.writableDatabase
        }
    }
}
