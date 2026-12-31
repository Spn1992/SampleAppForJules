package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import kotlinx.coroutines.flow.first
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
class WaveN1281SnoozeReminderMigration75To76Test {
    private val dbName = "wave_n1281_migration_75_76_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `MIGRATION_75_76 adds nullable conversation columns and indexes, preserves rows, and is idempotent`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            seedVersion75Database(context, dbName)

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

                assertV76ColumnsAndIndexes(sqliteDb)
                val preserved = migratedDb.reminderScheduleDao().getReminderWithSchedules("legacy-rem-1")
                assertNotNull(preserved)
                assertEquals("Legacy custom reminder", preserved!!.reminder.title)
                assertNull(preserved.reminder.sourceThreadId)
                assertNull(preserved.reminder.normalizedSenderKey)
                assertNull(preserved.reminder.conversationSender)

                // Re-running MIGRATION_75_76 must be idempotent.
                DatabaseMigrations.MIGRATION_75_76.migrate(sqliteDb)
                assertV76ColumnsAndIndexes(sqliteDb)
                assertNotNull(migratedDb.reminderScheduleDao().getReminderWithSchedules("legacy-rem-1"))
            } finally {
                migratedDb.close()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `REMINDER_NOT_SUPPRESSED_SQL suppresses vaulted and blocked senders while preserving custom reminders`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            val now = 1_800_000_000_000L
            try {
                val reminderDao = db.reminderScheduleDao()
                val vaultDao = db.vaultTrashDao()
                val blockRuleDao = db.blockRuleDao()

                val normalSenderKey = SenderAddressNormalizer.DEFAULT.normalize("+15550000100")
                val vaultedSenderKey = SenderAddressNormalizer.DEFAULT.normalize("+15550000200")
                val blockedSenderKey = SenderAddressNormalizer.DEFAULT.normalize("+15550000300")
                val disabledBlockSenderKey = SenderAddressNormalizer.DEFAULT.normalize("+15550000400")

                fun insertSnooze(
                    id: String,
                    threadId: Long?,
                    senderKey: String?,
                    sender: String?,
                    sourceMsgId: Long? = null,
                ) = kotlinx.coroutines.runBlocking {
                    reminderDao.upsertReminderWithSchedule(
                        reminder =
                            ReminderEntity(
                                reminderId = id,
                                sourceMessageId = sourceMsgId,
                                reminderType = ReminderType.CUSTOM.name,
                                title = "Follow up $id",
                                eventEpochMillis = now + 3_600_000L,
                                status = ReminderStatus.ACTIVE.name,
                                createdAtEpochMillis = now,
                                updatedAtEpochMillis = now,
                                sourceThreadId = threadId,
                                normalizedSenderKey = senderKey,
                                conversationSender = sender,
                            ),
                        schedule =
                            ReminderScheduleEntity(
                                scheduleId = "sched-$id",
                                reminderId = id,
                                triggerEpochMillis = now + 3_600_000L,
                                exactAlarmGranted = true,
                                createdAtEpochMillis = now,
                                updatedAtEpochMillis = now,
                            ),
                    )
                }

                insertSnooze("rem-normal", threadId = 10L, senderKey = normalSenderKey, sender = "+15550000100")
                insertSnooze("rem-vault-thread", threadId = 20L, senderKey = "+15550000299", sender = "+15550000299")
                insertSnooze("rem-vault-sender", threadId = 21L, senderKey = vaultedSenderKey, sender = "+15550000200")
                insertSnooze("rem-blocked", threadId = 30L, senderKey = blockedSenderKey, sender = "+15550000300")
                insertSnooze(
                    "rem-disabled-block",
                    threadId = 40L,
                    senderKey = disabledBlockSenderKey,
                    sender = "+15550000400",
                )
                insertSnooze("rem-trashed-msg", threadId = 50L, senderKey = "+15550000500", sender = "+15550000500", sourceMsgId = 501L)
                insertSnooze("rem-manual-custom", threadId = null, senderKey = null, sender = null)

                vaultDao.upsertVaultedThread(
                    VaultedThreadEntity(
                        threadId = 20L,
                        normalizedAddressKey = "+15550000298",
                        lockedAtMillis = now,
                    ),
                )
                vaultDao.upsertVaultedThread(
                    VaultedThreadEntity(
                        threadId = 999L,
                        normalizedAddressKey = vaultedSenderKey,
                        lockedAtMillis = now,
                    ),
                )
                vaultDao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 50L,
                        address = "+15550000500",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 501L,
                        storageState = MessageStorageState.TRASH_OWNED,
                        timestampMillis = now,
                        isRead = false,
                        displayTitle = "+15550000500",
                        previewSummary = "Trashed",
                        createdAtMillis = now,
                        updatedAtMillis = now,
                    ),
                )
                blockRuleDao.upsertRule(
                    BlockRuleEntity(
                        ruleId = "rule-blocked",
                        ruleType = BlockRuleType.SENDER.name,
                        pattern = "+15550000300",
                        normalizedPattern = blockedSenderKey,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                        isEnabled = true,
                    ),
                )
                blockRuleDao.upsertRule(
                    BlockRuleEntity(
                        ruleId = "rule-disabled",
                        ruleType = BlockRuleType.SENDER.name,
                        pattern = "+15550000400",
                        normalizedPattern = disabledBlockSenderKey,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                        isEnabled = false,
                    ),
                )

                val visibleIds =
                    reminderDao
                        .observeAllRemindersWithSchedules()
                        .first()
                        .map { it.reminder.reminderId }
                        .toSet()
                assertEquals(
                    setOf("rem-normal", "rem-disabled-block", "rem-manual-custom"),
                    visibleIds,
                )
                val nonDismissedIds =
                    reminderDao
                        .observeNonDismissedRemindersWithSchedules()
                        .first()
                        .map { it.reminder.reminderId }
                        .toSet()
                assertEquals(visibleIds, nonDismissedIds)

                assertNull(reminderDao.getReminderWithSchedules("rem-vault-thread"))
                assertNull(reminderDao.getReminderWithSchedules("rem-vault-sender"))
                assertNull(reminderDao.getReminderWithSchedules("rem-blocked"))
                assertNull(reminderDao.getReminderWithSchedules("rem-trashed-msg"))
                assertNotNull(reminderDao.getReminderWithSchedules("rem-normal"))
                assertNotNull(reminderDao.getReminderWithSchedules("rem-disabled-block"))
                assertNotNull(reminderDao.getReminderWithSchedules("rem-manual-custom"))

                assertTrue(reminderDao.isThreadOrSenderSuppressed(sourceThreadId = 20L, normalizedSenderKey = null))
                assertTrue(
                    reminderDao.isThreadOrSenderSuppressed(
                        sourceThreadId = null,
                        normalizedSenderKey = vaultedSenderKey,
                    ),
                )
                assertTrue(
                    reminderDao.isThreadOrSenderSuppressed(
                        sourceThreadId = null,
                        normalizedSenderKey = blockedSenderKey,
                    ),
                )
                assertFalse(
                    reminderDao.isThreadOrSenderSuppressed(
                        sourceThreadId = 40L,
                        normalizedSenderKey = disabledBlockSenderKey,
                    ),
                )
                assertFalse(
                    reminderDao.isThreadOrSenderSuppressed(
                        sourceThreadId = 10L,
                        normalizedSenderKey = normalSenderKey,
                    ),
                )
            } finally {
                db.close()
            }
        }
}

private fun assertV76ColumnsAndIndexes(db: SupportSQLiteDatabase) {
    val columns =
        buildSet {
            db.query("PRAGMA table_info(`reminders`)").use { cursor ->
                val nameIdx = cursor.getColumnIndex("name")
                while (cursor.moveToNext()) {
                    if (nameIdx >= 0) add(cursor.getString(nameIdx))
                }
            }
        }
    assertTrue("Expected source_thread_id column in $columns", "source_thread_id" in columns)
    assertTrue("Expected normalized_sender_key column in $columns", "normalized_sender_key" in columns)
    assertTrue("Expected conversation_sender column in $columns", "conversation_sender" in columns)

    val indexes =
        buildSet {
            db.query("PRAGMA index_list(`reminders`)").use { cursor ->
                val nameIdx = cursor.getColumnIndex("name")
                while (cursor.moveToNext()) {
                    if (nameIdx >= 0) add(cursor.getString(nameIdx))
                }
            }
        }
    assertTrue("Expected idx_rem_source_thread in $indexes", "idx_rem_source_thread" in indexes)
    assertTrue("Expected idx_rem_norm_sender in $indexes", "idx_rem_norm_sender" in indexes)
}

private fun seedVersion75Database(
    context: Context,
    dbName: String,
) {
    val pre76Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 75 }
    val v75Config =
        SupportSQLiteOpenHelper.Configuration
            .builder(context)
            .name(dbName)
            .callback(
                object : SupportSQLiteOpenHelper.Callback(75) {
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
                        pre76Migrations.forEach { it.migrate(db) }
                        db.execSQL(
                            """
                            INSERT INTO `reminders` (
                                `reminder_id`, `source_message_id`, `reminder_type`, `title`,
                                `provider_name`, `event_epoch_millis`, `amount_paise`, `reference_code`,
                                `status`, `recurrence_rule`, `created_at_epoch_millis`, `updated_at_epoch_millis`,
                                `user_modified_at_epoch_millis`, `matched_transaction_id`,
                                `last_reconciled_payment_epoch_millis`, `last_reconciled_transaction_id`,
                                `delivery_stage`
                            ) VALUES (
                                'legacy-rem-1', NULL, 'CUSTOM', 'Legacy custom reminder',
                                NULL, 1800003600000, NULL, NULL,
                                'ACTIVE', NULL, 1800000000000, 1800000000000,
                                NULL, NULL, NULL, NULL, NULL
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
    FrameworkSQLiteOpenHelperFactory().create(v75Config).use { helper ->
        helper.writableDatabase
    }
}
