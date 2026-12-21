package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN75ScheduledMmsMigrationTest {
    private val dbName = "wave_n75_migration_28_29_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    @Suppress("LongMethod")
    fun `MIGRATION_28_29 preserves existing rows including recurrence_rule and round-trips scheduled MMS metadata`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            seedVersion28Database(context)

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
                val legacyBundle = dao.getWithParts("sched-v28-recurring-legacy")
                assertNotNull(legacyBundle)
                val legacy = legacyBundle!!.message
                assertEquals("+15551234567", legacy.recipientAddress)
                assertEquals("Weekly recurring SMS", legacy.bodyText)
                assertEquals("FREQ=WEEKLY;INTERVAL=1", legacy.recurrenceRule)
                assertFalse(legacy.isMms)
                assertNull(legacy.mmsSubject)
                assertNull(legacy.groupRecipientsJson)
                assertEquals(0, legacy.attachmentCount)
                assertNull(legacy.mmsTransferId)
                assertNull(legacy.providerMmsId)
                assertEquals(1, legacyBundle.parts.size)
                assertTrue(legacyBundle.attachments.isEmpty())

                // Verify idempotency: running MIGRATION_28_29 again must not fail
                DatabaseMigrations.MIGRATION_28_29.migrate(migratedDb.openHelper.writableDatabase)

                val now = 1_800_000_000_000L
                val groupRecipients = listOf("+15551112222", "+15553334444", "+15556667777")
                val mmsEntity =
                    ScheduledMessageEntity(
                        scheduleUuid = "sched-v29-mms-group-1",
                        conversationId = 99L,
                        recipientAddress = groupRecipients.first(),
                        recipientDisplayName = "Team Group",
                        bodyText = "See attached deck",
                        subId = 2,
                        simLabel = "SIM 2",
                        scheduledForEpochMillis = now + 3_600_000L,
                        exactAlarmGranted = true,
                        state = ScheduledMessageState.SCHEDULED.name,
                        attemptCount = 0,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                        isMms = true,
                        mmsSubject = "Quarterly Review",
                        groupRecipientsJson = ScheduledMessageRecipientsCodec.encode(groupRecipients),
                        attachmentCount = 2,
                        mmsTransferId = "tx-sched-1",
                        providerMmsId = 4201L,
                    )
                val part =
                    ScheduledMessagePartEntity(
                        scheduleUuid = mmsEntity.scheduleUuid,
                        partIndex = 0,
                        totalParts = 1,
                        charStartOffset = 0,
                        charEndOffset = mmsEntity.bodyText.length,
                        state = ScheduledMessagePartState.QUEUED.name,
                        requestCode = 9001,
                        attemptCount = 0,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    )
                val attachments =
                    listOf(
                        ScheduledMessageAttachmentEntity(
                            attachmentUuid = "att-2",
                            scheduleUuid = mmsEntity.scheduleUuid,
                            sortOrder = 1,
                            contentType = "application/pdf",
                            displayName = "deck.pdf",
                            relativeFilePath = "scheduled_mms_attachments/sched_att-2.tink",
                            plaintextSha256 = "aaaa",
                            ciphertextSha256 = "bbbb",
                            plaintextByteSize = 2048L,
                            associatedData = "aad-2",
                            createdAtEpochMillis = now,
                        ),
                        ScheduledMessageAttachmentEntity(
                            attachmentUuid = "att-1",
                            scheduleUuid = mmsEntity.scheduleUuid,
                            sortOrder = 0,
                            contentType = "image/jpeg",
                            displayName = "photo.jpg",
                            relativeFilePath = "scheduled_mms_attachments/sched_att-1.tink",
                            plaintextSha256 = "cccc",
                            ciphertextSha256 = "dddd",
                            plaintextByteSize = 1024L,
                            associatedData = "aad-1",
                            createdAtEpochMillis = now,
                        ),
                    )
                dao.insertScheduledMessageWithPartsAndAttachments(mmsEntity, listOf(part), attachments)

                val loaded = dao.getWithPartsByProviderMmsId(4201L)
                assertNotNull(loaded)
                assertEquals(mmsEntity.scheduleUuid, loaded!!.message.scheduleUuid)
                assertTrue(loaded.message.isMms)
                assertEquals("Quarterly Review", loaded.message.mmsSubject)
                assertEquals(groupRecipients, loaded.message.resolvedRecipients())
                assertEquals(2, loaded.message.attachmentCount)
                assertEquals(listOf("att-1", "att-2"), loaded.orderedAttachments.map { it.attachmentUuid })

                // CASCADE delete removes child attachment rows when scheduled_messages row is deleted
                dao.deleteScheduledMessage(mmsEntity.scheduleUuid)
                assertTrue(dao.getAttachmentsForMessage(mmsEntity.scheduleUuid).isEmpty())
            } finally {
                migratedDb.close()
            }
        }

    private fun seedVersion28Database(context: Context) {
        val pre29Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 28 }
        val v28Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(28) {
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
                            pre29Migrations.forEach { it.migrate(db) }
                            db.execSQL(
                                """
                                INSERT INTO `scheduled_messages` (
                                    `schedule_uuid`, `conversation_id`, `recipient_address`, `recipient_display_name`,
                                    `body_text`, `sub_id`, `sim_label`, `scheduled_for_epoch_millis`,
                                    `exact_alarm_granted`, `state`, `attempt_count`,
                                    `provider_message_uri`, `created_at_epoch_millis`, `updated_at_epoch_millis`,
                                    `recurrence_rule`
                                ) VALUES (
                                    'sched-v28-recurring-legacy', 55, '+15551234567', 'Pat',
                                    'Weekly recurring SMS', 1, 'SIM 1', 1800000100000,
                                    1, 'SCHEDULED', 0, NULL, 1800000000000, 1800000000000,
                                    'FREQ=WEEKLY;INTERVAL=1'
                                )
                                """.trimIndent(),
                            )
                            db.execSQL(
                                """
                                INSERT INTO `scheduled_message_parts` (
                                    `schedule_uuid`, `part_index`, `total_parts`, `char_start_offset`, `char_end_offset`,
                                    `state`, `request_code`, `attempt_count`, `dispatched_at_epoch_millis`,
                                    `completed_at_epoch_millis`, `radio_result_code`, `failure_reason`,
                                    `created_at_epoch_millis`, `updated_at_epoch_millis`
                                ) VALUES (
                                    'sched-v28-recurring-legacy', 0, 1, 0, 20,
                                    'QUEUED', 12345, 0, NULL, NULL, NULL, NULL,
                                    1800000000000, 1800000000000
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
        FrameworkSQLiteOpenHelperFactory().create(v28Config).use { helper ->
            helper.writableDatabase.version
        }
    }
}
