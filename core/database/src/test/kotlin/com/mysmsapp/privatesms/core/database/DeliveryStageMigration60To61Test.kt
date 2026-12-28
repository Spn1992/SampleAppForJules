package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.DeliveryStage
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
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
class DeliveryStageMigration60To61Test {
    private val dbName = "delivery_stage_migration_60_61_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `MIGRATION_60_61 adds nullable delivery_stage column without data loss and is idempotent`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            seedVersion60Database(context)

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
                val legacyDelivery = reminderDao.getReminderWithSchedules("rem-v60-delivery")?.reminder
                assertNotNull(legacyDelivery)
                assertEquals(ReminderType.DELIVERY.name, legacyDelivery?.reminderType)
                assertEquals("Amazon Package Delivery · Out for delivery", legacyDelivery?.title)
                assertEquals("Track AWB12345", legacyDelivery?.referenceCode)
                assertNull(legacyDelivery?.deliveryStage)

                val legacyBill = reminderDao.getReminderWithSchedules("rem-v60-bill")?.reminder
                assertNotNull(legacyBill)
                assertEquals(ReminderType.BILL.name, legacyBill?.reminderType)
                assertEquals(184_000L, legacyBill?.amountPaise)
                assertNull(legacyBill?.deliveryStage)

                // Verify idempotency: running MIGRATION_60_61 again must succeed cleanly
                DatabaseMigrations.MIGRATION_60_61.migrate(migratedDb.openHelper.writableDatabase)

                // Verify persisting and reading delivery_stage round-trips cleanly
                val updatedDelivery =
                    legacyDelivery!!.copy(
                        title = "Amazon Package Delivery",
                        deliveryStage = DeliveryStage.OUT_FOR_DELIVERY.name,
                        updatedAtEpochMillis = 1_796_200_000_000L,
                    )
                reminderDao.upsertReminder(updatedDelivery)

                val reloaded = reminderDao.getReminderWithSchedules("rem-v60-delivery")?.reminder
                assertNotNull(reloaded)
                assertEquals("Amazon Package Delivery", reloaded?.title)
                assertEquals(DeliveryStage.OUT_FOR_DELIVERY.name, reloaded?.deliveryStage)
                assertEquals(ReminderStatus.ACTIVE.name, reloaded?.status)
            } finally {
                migratedDb.close()
            }
        }

    private fun seedVersion60Database(context: Context) {
        val pre61Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 60 }
        val v60Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(60) {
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
                            pre61Migrations.forEach { it.migrate(db) }
                            db.execSQL(
                                """
                                INSERT INTO `reminders` (
                                    `reminder_id`, `source_message_id`, `reminder_type`, `title`,
                                    `provider_name`, `event_epoch_millis`, `amount_paise`, `reference_code`,
                                    `status`, `recurrence_rule`, `created_at_epoch_millis`,
                                    `updated_at_epoch_millis`, `user_modified_at_epoch_millis`,
                                    `matched_transaction_id`, `last_reconciled_payment_epoch_millis`,
                                    `last_reconciled_transaction_id`
                                ) VALUES
                                    (
                                        'rem-v60-delivery', 201, 'DELIVERY', 'Amazon Package Delivery · Out for delivery',
                                        'Amazon', 1796500000000, NULL, 'Track AWB12345',
                                        'ACTIVE', NULL, 1796000000000,
                                        1796000000000, NULL, NULL, NULL, NULL
                                    ),
                                    (
                                        'rem-v60-bill', 202, 'BILL', 'BESCOM Electricity Bill',
                                        'BESCOM', 1796600000000, 184000, 'CA 123456',
                                        'ACTIVE', NULL, 1796100000000,
                                        1796100000000, NULL, NULL, NULL, NULL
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
        FrameworkSQLiteOpenHelperFactory().create(v60Config).use { helper ->
            helper.writableDatabase
        }
    }
}
