package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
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
class WaveN73RecurringScheduledSmsMigrationTest {
    private val dbName = "wave_n73_migration_27_28_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `MIGRATION_27_28 adds nullable recurrence_rule without data loss and round-trips recurring schedules`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            seedVersion27Database(context)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                val dao = migratedDb.scheduledMessageLedgerDao()
                val legacy = dao.getWithParts("sched-v27-legacy-1")?.message
                assertNotNull(legacy)
                assertEquals("+15551234567", legacy?.recipientAddress)
                assertEquals("Legacy one-time scheduled SMS", legacy?.bodyText)
                assertNull(legacy?.recurrenceRule)

                // Verify idempotency: running MIGRATION_27_28 again must not fail
                DatabaseMigrations.MIGRATION_27_28.migrate(migratedDb.openHelper.writableDatabase)

                val now = 1_800_000_000_000L
                val recurringEntity =
                    ScheduledMessageEntity(
                        scheduleUuid = "sched-v28-recurring-1",
                        conversationId = 77L,
                        recipientAddress = "+15557654321",
                        recipientDisplayName = "Alex",
                        bodyText = "Weekly rent reminder",
                        subId = 1,
                        simLabel = "SIM 1",
                        scheduledForEpochMillis = now + 86_400_000L,
                        exactAlarmGranted = true,
                        state = ScheduledMessageState.SCHEDULED.name,
                        attemptCount = 0,
                        recurrenceRule = "FREQ=WEEKLY;INTERVAL=1",
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    )
                dao.upsertMessage(recurringEntity)

                val stored = dao.getWithParts("sched-v28-recurring-1")?.message
                assertNotNull(stored)
                assertEquals("FREQ=WEEKLY;INTERVAL=1", stored?.recurrenceRule)
            } finally {
                migratedDb.close()
            }
        }

    private fun seedVersion27Database(context: Context) {
        val pre28Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 27 }
        val v27Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(27) {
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
                                "CREATE INDEX IF NOT EXISTS `index_app_metadata_updated_at_epoch_millis` ON `app_metadata` (`updated_at_epoch_millis`)",
                            )
                            pre28Migrations.forEach { it.migrate(db) }
                            db.execSQL(
                                """
                                INSERT INTO `scheduled_messages` (
                                    `schedule_uuid`, `conversation_id`, `recipient_address`, `recipient_display_name`,
                                    `body_text`, `sub_id`, `sim_label`, `scheduled_for_epoch_millis`,
                                    `exact_alarm_granted`, `state`, `attempt_count`,
                                    `provider_message_uri`, `created_at_epoch_millis`, `updated_at_epoch_millis`
                                ) VALUES (
                                    'sched-v27-legacy-1', 12, '+15551234567', 'Sam',
                                    'Legacy one-time scheduled SMS', 1, 'SIM 1', 1800086400000,
                                    1, 'SCHEDULED', 0,
                                    NULL, 1800000000000, 1800000000000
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
        FrameworkSQLiteOpenHelperFactory().create(v27Config).writableDatabase.close()
    }
}
