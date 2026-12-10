package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.DeterministicPartRequestCode
import com.mysmsapp.privatesms.core.model.ReminderCategory
import com.mysmsapp.privatesms.core.model.ReminderRecordState
import com.mysmsapp.privatesms.core.model.ScheduleDeliveryTier
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.security.KeystoreDatabaseKeyManager
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScheduleMigrationAndLedgerTest {

    @Test
    fun `MIGRATION_1_2 upgrades v1 PrivateSmsDatabase non-destructively and validates v2 schema`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_1_2_verification.db"
        val dbFile: File = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) {
            dbFile.delete()
        }

        // Build an authentic version-1 database matching exported Room schema 1.json
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { rawV1 ->
            rawV1.execSQL(
                "CREATE TABLE IF NOT EXISTS `app_metadata` (`metadata_key` TEXT NOT NULL, `metadata_value` TEXT NOT NULL, `created_at_epoch_millis` INTEGER NOT NULL, `updated_at_epoch_millis` INTEGER NOT NULL, PRIMARY KEY(`metadata_key`))",
            )
            rawV1.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_app_metadata_updated_at_epoch_millis` ON `app_metadata` (`updated_at_epoch_millis`)",
            )
            rawV1.execSQL(
                "CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)",
            )
            rawV1.execSQL(
                "INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '3fab0d6bf1afad28469d04cc8596228a')",
            )
            rawV1.execSQL(
                "INSERT INTO `app_metadata` (`metadata_key`, `metadata_value`, `created_at_epoch_millis`, `updated_at_epoch_millis`) VALUES ('schema_seed', 'v1_preserved', 1700000000000, 1700000000000)",
            )
            rawV1.version = 1
        }

        val migratedDb = Room.databaseBuilder(
            context,
            PrivateSmsDatabase::class.java,
            dbName,
        )
            .addMigrations(*DatabaseMigrations.allMigrations)
            .build()

        try {
            // 1. Existing v1 row survived migration untouched
            val preservedMeta = migratedDb.appMetadataDao().getByKey("schema_seed")
            assertNotNull(preservedMeta)
            assertEquals("v1_preserved", preservedMeta?.metadataValue)

            // 2. New v2 schedule & per-segment ledger tables accept transactional writes and reads
            val dao = migratedDb.scheduleLedgerDao()
            val savedReminder = dao.insertReminderWithSchedule(
                reminder = AlarmOptInReminderEntity(
                    reminderId = "rem-irctc-12951",
                    sourceSmsId = "sms-irctc-1",
                    title = "IRCTC Train 12951 · Mumbai Rajdhani",
                    subtitle = "Departs 06:15 AM · Alert 90 min before",
                    formattedTimeLabel = "04:45 AM",
                    category = ReminderCategory.TRAVEL.name,
                    dueAtEpochMillis = 1_765_100_700_000L,
                    amountPaise = null,
                    pinAsAlarmClock = true,
                    state = ReminderRecordState.ACTIVE.name,
                    createdAtEpochMillis = 1_765_000_000_000L,
                    updatedAtEpochMillis = 1_765_000_000_000L,
                ),
                schedule = AlarmOptInReminderScheduleEntity(
                    scheduleId = "sched-irctc-12951",
                    reminderId = "rem-irctc-12951",
                    triggerEpochMillis = 1_765_095_300_000L,
                    pinAsAlarmClock = true,
                    deliveryTier = ScheduleDeliveryTier.ALARM_CLOCK.name,
                    exactAlarmGranted = false,
                    firedAtEpochMillis = null,
                    caughtUpAtEpochMillis = null,
                    snoozedUntilMillis = null,
                    createdAtEpochMillis = 1_765_000_000_000L,
                    updatedAtEpochMillis = 1_765_000_000_000L,
                ),
            )
            assertTrue(savedReminder.pinAsAlarmClock)
            assertEquals(ScheduleDeliveryTier.ALARM_CLOCK, savedReminder.deliveryTier)

            val scheduleUuid = "sms-maa-multipart-1"
            val savedSms = dao.insertScheduledMessageWithParts(
                message = AlarmOptInScheduledMessageEntity(
                    scheduleUuid = scheduleUuid,
                    conversationId = 101L,
                    recipientAddress = "+91 98201 44120",
                    recipientDisplayName = "Maa",
                    simLabel = "Airtel SIM 1",
                    subId = 1,
                    bodyText = "Part 1 text. Part 2 text. Part 3 text.",
                    scheduledForEpochMillis = 1_765_090_000_000L,
                    formattedScheduledTime = "07:00 AM",
                    pinAsAlarmClock = false,
                    deliveryTier = ScheduleDeliveryTier.INEXACT_WINDOW_AND_WORK.name,
                    state = ScheduledMessageState.SCHEDULED.name,
                    needsAttentionReason = null,
                    attemptCount = 0,
                    createdAtEpochMillis = 1_765_000_000_000L,
                    updatedAtEpochMillis = 1_765_000_000_000L,
                ),
                parts = listOf(0, 1, 2).map { idx ->
                    AlarmOptInScheduledMessagePartEntity(
                        scheduleUuid = scheduleUuid,
                        partIndex = idx,
                        totalParts = 3,
                        segmentText = "Segment $idx",
                        pendingIntentRequestCode = DeterministicPartRequestCode.forSegment(scheduleUuid, idx),
                        state = ScheduledMessagePartState.QUEUED.name,
                        lastRadioResultCode = null,
                        attemptCount = 0,
                        dispatchedAtEpochMillis = null,
                        completedAtEpochMillis = null,
                        createdAtEpochMillis = 1_765_000_000_000L,
                        updatedAtEpochMillis = 1_765_000_000_000L,
                    )
                },
            )
            assertEquals(3, savedSms.totalParts)
            assertEquals(0, savedSms.sentPartsCount)
        } finally {
            migratedDb.close()
            dbFile.delete()
        }
    }

    @Test
    fun `database and wrapping key providers reject device-protected Direct Boot storage contexts`() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val deviceProtectedContext = appContext.createDeviceProtectedStorageContext()
        assertTrue(deviceProtectedContext.isDeviceProtectedStorage)

        assertThrows(IllegalArgumentException::class.java) {
            DatabaseMigrations.requireCredentialEncryptedContext(deviceProtectedContext)
        }

        val keyManager = KeystoreDatabaseKeyManager(deviceProtectedContext)
        assertThrows(IllegalArgumentException::class.java) {
            keyManager.getOrCreateDatabaseKey()
        }
    }
}
