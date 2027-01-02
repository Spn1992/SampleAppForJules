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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1459AskBeforeSendingMigration81To82Test {
    private val dbName = "wave_n1459_migration_81_82_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `MIGRATION_81_82 adds ask_before_sending defaulting to 0, preserves existing rows, and is idempotent`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)
            seedVersion81Database(context, dbName)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                val sqliteDb = migratedDb.openHelper.writableDatabase
                sqliteDb.query("PRAGMA foreign_key_check").use { cursor ->
                    assertFalse("Expected zero foreign_key_check violations", cursor.moveToFirst())
                }

                val dao = migratedDb.scheduledMessageLedgerDao()
                val existing = dao.getWithParts("v81-existing-schedule")
                assertNotNull(existing)
                assertEquals("Existing scheduled SMS", existing!!.message.bodyText)
                assertFalse(existing.message.askBeforeSending)

                // Re-running MIGRATION_81_82 must be idempotent and preserve existing rows.
                DatabaseMigrations.MIGRATION_81_82.migrate(sqliteDb)
                val afterIdempotentRun = dao.getWithParts("v81-existing-schedule")
                assertNotNull(afterIdempotentRun)
                assertFalse(afterIdempotentRun!!.message.askBeforeSending)

                // Inserting a new row with askBeforeSending = true persists cleanly.
                val now = 1_800_000_000_000L
                dao.insertScheduledMessageWithParts(
                    ScheduledMessageEntity(
                        scheduleUuid = "v82-confirm-schedule",
                        conversationId = 42L,
                        recipientAddress = "+15551234567",
                        recipientDisplayName = "Alex",
                        bodyText = "Ask before sending test",
                        subId = 1,
                        simLabel = "SIM 1",
                        scheduledForEpochMillis = now + 3_600_000L,
                        exactAlarmGranted = true,
                        state = ScheduledMessageState.SCHEDULED.name,
                        attemptCount = 0,
                        providerMessageUri = null,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                        recurrenceRule = "FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,WE,FR",
                        askBeforeSending = true,
                    ),
                    emptyList(),
                )
                val inserted = dao.getWithParts("v82-confirm-schedule")
                assertNotNull(inserted)
                assertTrue(inserted!!.message.askBeforeSending)
                assertEquals("FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,WE,FR", inserted.message.recurrenceRule)
            } finally {
                migratedDb.close()
            }
        }
}

private fun seedVersion81Database(
    context: Context,
    dbName: String,
) {
    val pre82Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 81 }
    val v81Config =
        SupportSQLiteOpenHelper.Configuration
            .builder(context)
            .name(dbName)
            .callback(
                object : SupportSQLiteOpenHelper.Callback(81) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `app_metadata` (" +
                                "`metadata_key` TEXT NOT NULL, `metadata_value` TEXT NOT NULL, " +
                                "`created_at_epoch_millis` INTEGER NOT NULL, `updated_at_epoch_millis` INTEGER NOT NULL, " +
                                "PRIMARY KEY(`metadata_key`))",
                        )
                        db.execSQL(
                            "CREATE INDEX IF NOT EXISTS `index_app_metadata_updated_at_epoch_millis` " +
                                "ON `app_metadata` (`updated_at_epoch_millis`)",
                        )
                        pre82Migrations.forEach { it.migrate(db) }
                        db.execSQL(
                            """
                            INSERT INTO scheduled_messages (
                                schedule_uuid, conversation_id, recipient_address, recipient_display_name,
                                body_text, sub_id, sim_label, scheduled_for_epoch_millis,
                                exact_alarm_granted, state, attempt_count, provider_message_uri,
                                created_at_epoch_millis, updated_at_epoch_millis, recurrence_rule
                            ) VALUES (
                                'v81-existing-schedule', 10, '+15550001111', 'Jordan',
                                'Existing scheduled SMS', 1, 'SIM 1', 1800003600000,
                                1, 'SCHEDULED', 0, NULL,
                                1800000000000, 1800000000000, 'FREQ=WEEKLY;INTERVAL=1'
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
    FrameworkSQLiteOpenHelperFactory().create(v81Config).use { helper ->
        helper.writableDatabase.close()
    }
}
