package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.PendingIntentRequestCodes
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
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
class PrivateSmsDatabaseMigrationTest {

    @Test
    fun `MIGRATION_1_2 preserves existing v1 app_metadata and creates reminders and scheduled_message_parts without destructive fallback`() = runBlocking {
        assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_1_2_verification.db"
        context.deleteDatabase(dbName)

        // 1. Create a genuine v1 SQLite database matching schemas/.../1.json and seed app_metadata
        val v1Config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(
                object : SupportSQLiteOpenHelper.Callback(1) {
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
                        db.execSQL(
                            "INSERT INTO `app_metadata` VALUES ('schema_seed', 'v1_preserved', 1764000000000, 1764000000000)",
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                },
            )
            .build()
        FrameworkSQLiteOpenHelperFactory().create(v1Config).use { helper ->
            helper.writableDatabase.close()
        }

        // 2. Open with Room PrivateSmsDatabase v2 using ONLY explicit MIGRATION_1_2 (no destructive migration)
        val migratedDb = Room.databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
            .addMigrations(*DatabaseMigrations.allMigrations)
            .allowMainThreadQueries()
            .build()

        try {
            // Verify v1 row survived intact
            migratedDb.openHelper.readableDatabase.query(
                "SELECT metadata_value FROM app_metadata WHERE metadata_key = 'schema_seed'",
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("v1_preserved", cursor.getString(0))
            }

            // Verify v2 reminders + reminder_schedules CRUD
            val reminderId = "11111111-2222-4333-8444-555555555555"
            val scheduleId = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
            migratedDb.reminderScheduleDao().upsertReminderWithSchedule(
                reminder = ReminderEntity(
                    reminderId = reminderId,
                    reminderType = ReminderType.TRAVEL.name,
                    title = "Shatabdi Express 12009",
                    providerName = "IRCTC",
                    eventEpochMillis = 1_765_010_000_000L,
                    referenceCode = "8421904412",
                    status = ReminderStatus.ACTIVE.name,
                    createdAtEpochMillis = 1_765_000_000_000L,
                    updatedAtEpochMillis = 1_765_000_000_000L,
                ),
                schedule = ReminderScheduleEntity(
                    scheduleId = scheduleId,
                    reminderId = reminderId,
                    triggerEpochMillis = 1_765_006_400_000L,
                    exactAlarmGranted = true,
                    createdAtEpochMillis = 1_765_000_000_000L,
                    updatedAtEpochMillis = 1_765_000_000_000L,
                ),
            )
            assertEquals(1, migratedDb.reminderScheduleDao().getPendingActiveSchedules().size)

            // Verify v2 scheduled_messages + scheduled_message_parts ledger CRUD
            val smsUuid = "22222222-3333-4444-8555-666666666666"
            val req0 = PendingIntentRequestCodes.forSmsSegment(smsUuid, 0)
            val req1 = PendingIntentRequestCodes.forSmsSegment(smsUuid, 1)
            migratedDb.scheduledMessageLedgerDao().upsertMessageWithParts(
                message = ScheduledMessageEntity(
                    scheduleUuid = smsUuid,
                    conversationId = 42L,
                    recipientAddress = "+919820144120",
                    recipientDisplayName = "Maa",
                    bodyText = "Part one text. Part two text.",
                    simLabel = "Airtel SIM 1",
                    scheduledForEpochMillis = 1_765_020_000_000L,
                    exactAlarmGranted = true,
                    state = ScheduledMessageState.SCHEDULED.name,
                    attemptCount = 0,
                    createdAtEpochMillis = 1_765_000_000_000L,
                    updatedAtEpochMillis = 1_765_000_000_000L,
                ),
                parts = listOf(
                    ScheduledMessagePartEntity(
                        scheduleUuid = smsUuid,
                        partIndex = 0,
                        totalParts = 2,
                        charStartOffset = 0,
                        charEndOffset = 14,
                        state = ScheduledMessagePartState.QUEUED.name,
                        requestCode = req0,
                        attemptCount = 0,
                        createdAtEpochMillis = 1_765_000_000_000L,
                        updatedAtEpochMillis = 1_765_000_000_000L,
                    ),
                    ScheduledMessagePartEntity(
                        scheduleUuid = smsUuid,
                        partIndex = 1,
                        totalParts = 2,
                        charStartOffset = 14,
                        charEndOffset = 29,
                        state = ScheduledMessagePartState.QUEUED.name,
                        requestCode = req1,
                        attemptCount = 0,
                        createdAtEpochMillis = 1_765_000_000_000L,
                        updatedAtEpochMillis = 1_765_000_000_000L,
                    ),
                ),
            )

            val loaded = migratedDb.scheduledMessageLedgerDao().getMessageWithParts(smsUuid)
            assertNotNull(loaded)
            assertEquals(2, loaded!!.orderedParts.size)
            assertEquals(req0, loaded.orderedParts[0].requestCode)
            assertEquals(req1, loaded.orderedParts[1].requestCode)

            // Verify ReminderDao CRUD survives database reopen
            migratedDb.reminderDao().upsert(
                ReminderEntity(
                    reminderId = "rem-dao-reopen-1",
                    reminderType = ReminderType.BILL.name,
                    title = "Pay BESCOM Electricity Bill",
                    eventEpochMillis = 1_765_030_000_000L,
                    amountPaise = 245_000L,
                    referenceCode = "fp-bescom-1",
                    status = ReminderStatus.ACTIVE.name,
                    createdAtEpochMillis = 1_765_000_000_000L,
                    updatedAtEpochMillis = 1_765_000_000_000L,
                ),
            )
        } finally {
            migratedDb.close()
        }

        val reopenedDb = Room.databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
            .addMigrations(*DatabaseMigrations.allMigrations)
            .allowMainThreadQueries()
            .build()
        try {
            val allReminders = reopenedDb.reminderDao().getAllReminders()
            val persisted = allReminders.firstOrNull { it.reminderId == "rem-dao-reopen-1" }
            assertNotNull(persisted)
            assertEquals("Pay BESCOM Electricity Bill", persisted!!.title)
            assertEquals(245_000L, persisted.amountPaise)
            assertEquals("fp-bescom-1", persisted.referenceCode)
        } finally {
            reopenedDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun `MIGRATION_3_4 adds nullable provider_message_uri without losing existing scheduled_messages rows`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val v3DbName = "migration_v3_to_v4_test.db"
        context.deleteDatabase(v3DbName)
        val dbFile = context.getDatabasePath(v3DbName)
        dbFile.parentFile?.mkdirs()

        val existingUuid = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
        val factory = FrameworkSQLiteOpenHelperFactory()
        val helper = factory.create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(v3DbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(3) {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            DatabaseMigrations.MIGRATION_1_2.migrate(db)
                            DatabaseMigrations.MIGRATION_2_3.migrate(db)
                            db.execSQL(
                                """
                                INSERT INTO `scheduled_messages` (
                                    `schedule_uuid`, `conversation_id`, `recipient_address`, `recipient_display_name`,
                                    `body_text`, `sub_id`, `sim_label`, `scheduled_for_epoch_millis`,
                                    `exact_alarm_granted`, `state`, `attempt_count`,
                                    `created_at_epoch_millis`, `updated_at_epoch_millis`
                                ) VALUES (
                                    '$existingUuid', 99, '+919820144120', 'Maa',
                                    'Reached safely', 1, 'Airtel SIM 1', 1765090000000,
                                    1, 'SCHEDULED', 0,
                                    1765000000000, 1765000000000
                                )
                                """.trimIndent(),
                            )
                        }

                        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                    },
                )
                .build(),
        )
        helper.writableDatabase.close()
        helper.close()

        val migratedDb = Room.databaseBuilder(context, PrivateSmsDatabase::class.java, v3DbName)
            .addMigrations(*DatabaseMigrations.allMigrations)
            .allowMainThreadQueries()
            .setQueryExecutor(Runnable::run)
            .setTransactionExecutor(Runnable::run)
            .build()
        try {
            val loaded = migratedDb.scheduledMessageLedgerDao().getWithParts(existingUuid)
            assertNotNull(loaded)
            assertEquals("Reached safely", loaded!!.message.bodyText)
            assertEquals(null, loaded.message.providerMessageUri)

            migratedDb.scheduledMessageLedgerDao().updateProviderMessageUri(
                scheduleUuid = existingUuid,
                providerMessageUri = "content://sms/42",
                updatedAtEpochMillis = 1_765_091_000_000L,
            )
            val updated = migratedDb.scheduledMessageLedgerDao().getWithParts(existingUuid)
            assertEquals("content://sms/42", updated!!.message.providerMessageUri)
        } finally {
            migratedDb.close()
            context.deleteDatabase(v3DbName)
        }
    }
}
