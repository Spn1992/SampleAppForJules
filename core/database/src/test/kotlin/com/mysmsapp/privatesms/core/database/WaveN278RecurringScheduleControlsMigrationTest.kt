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
class WaveN278RecurringScheduleControlsMigrationTest {
    private val dbName = "wave_n278_migration_39_40_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `MIGRATION_39_40 adds nullable recurrence end and count columns without data loss and round-trips paused schedules`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            seedVersion39Database(context)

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
                val legacy = dao.getWithParts("sched-v39-legacy-1")?.message
                assertNotNull(legacy)
                assertEquals("+15551234567", legacy?.recipientAddress)
                assertEquals("Legacy recurring SMS", legacy?.bodyText)
                assertEquals("FREQ=WEEKLY;INTERVAL=1", legacy?.recurrenceRule)
                assertNull(legacy?.recurrenceEndEpochMillis)
                assertNull(legacy?.recurrenceMaxOccurrences)
                assertNull(legacy?.recurrenceCompletedCount)

                // Verify idempotency: running MIGRATION_39_40 again must not fail
                DatabaseMigrations.MIGRATION_39_40.migrate(migratedDb.openHelper.writableDatabase)

                val now = 1_800_000_000_000L
                val endEpochMillis = now + 30L * 86_400_000L
                val pausedRecurring =
                    ScheduledMessageEntity(
                        scheduleUuid = "sched-v40-paused-1",
                        conversationId = 99L,
                        recipientAddress = "+15559876543",
                        recipientDisplayName = "Jordan",
                        bodyText = "Monthly rent reminder",
                        subId = 2,
                        simLabel = "SIM 2",
                        scheduledForEpochMillis = now + 86_400_000L,
                        exactAlarmGranted = true,
                        state = ScheduledMessageState.PAUSED.name,
                        attemptCount = 0,
                        recurrenceRule = "FREQ=MONTHLY;INTERVAL=1",
                        recurrenceEndEpochMillis = endEpochMillis,
                        recurrenceMaxOccurrences = 6,
                        recurrenceCompletedCount = 2,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    )
                dao.upsertMessage(pausedRecurring)

                val stored = dao.getWithParts("sched-v40-paused-1")?.message
                assertNotNull(stored)
                assertEquals(ScheduledMessageState.PAUSED.name, stored?.state)
                assertEquals(endEpochMillis, stored?.recurrenceEndEpochMillis)
                assertEquals(6, stored?.recurrenceMaxOccurrences)
                assertEquals(2, stored?.recurrenceCompletedCount)
            } finally {
                migratedDb.close()
            }
        }

    private fun seedVersion39Database(context: Context) {
        val pre40Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 39 }
        val v39Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(39) {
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
                            pre40Migrations.forEach { it.migrate(db) }
                            db.execSQL(
                                """
                                INSERT INTO `scheduled_messages` (
                                    `schedule_uuid`, `conversation_id`, `recipient_address`, `recipient_display_name`,
                                    `body_text`, `sub_id`, `sim_label`, `scheduled_for_epoch_millis`,
                                    `exact_alarm_granted`, `state`, `attempt_count`,
                                    `provider_message_uri`, `created_at_epoch_millis`, `updated_at_epoch_millis`,
                                    `recurrence_rule`, `is_mms`, `mms_subject`, `group_recipients_json`,
                                    `attachment_count`, `mms_transfer_id`, `provider_mms_id`
                                ) VALUES (
                                    'sched-v39-legacy-1', 12, '+15551234567', 'Sam',
                                    'Legacy recurring SMS', 1, 'SIM 1', 1800086400000,
                                    1, 'SCHEDULED', 0,
                                    NULL, 1800000000000, 1800000000000,
                                    'FREQ=WEEKLY;INTERVAL=1', 0, NULL, NULL,
                                    0, NULL, NULL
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
        FrameworkSQLiteOpenHelperFactory().create(v39Config).writableDatabase.close()
    }
}
