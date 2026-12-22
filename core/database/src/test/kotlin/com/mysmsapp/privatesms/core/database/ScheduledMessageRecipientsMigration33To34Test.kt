package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import kotlinx.coroutines.flow.first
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
class ScheduledMessageRecipientsMigration33To34Test {
    private val dbName = "scheduled_message_recipients_migration_33_34_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    @Suppress("LongMethod")
    fun `MIGRATION_33_34 backfills normalized recipients safely, enforces vault filtering, and uses indexed plans`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            val now = 1_800_000_000_000L
            seedVersion33Database(context, now)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                // Verify idempotency: running MIGRATION_33_34 a second time must succeed without duplicating rows.
                DatabaseMigrations.MIGRATION_33_34.migrate(migratedDb.openHelper.writableDatabase)

                val ledgerDao = migratedDb.scheduledMessageLedgerDao()

                // Verify backfilled recipient rows across formatted, group, null, empty, and malformed JSON cases.
                assertEquals(
                    listOf("+15550100123"),
                    ledgerDao.getRecipientsForMessage("v33-vaulted-formatted").map { it.normalizedAddressKey },
                )
                assertEquals(
                    listOf("+15550100123", "+15550199999"),
                    ledgerDao.getRecipientsForMessage("v33-vaulted-group-mms").map { it.normalizedAddressKey },
                )
                assertEquals(
                    listOf("+15550188888"),
                    ledgerDao.getRecipientsForMessage("v33-public-empty-json").map { it.normalizedAddressKey },
                )
                assertEquals(
                    listOf("+15550177777"),
                    ledgerDao.getRecipientsForMessage("v33-public-malformed-json").map { it.normalizedAddressKey },
                )

                // Verify vaulted formatted-address and vaulted group MMS rows are excluded by DAO queries after upgrade.
                val pendingUuids = ledgerDao.getPendingScheduledMessages().map { it.scheduleUuid }.toSet()
                assertEquals(
                    setOf("v33-public-empty-json", "v33-public-malformed-json"),
                    pendingUuids,
                )
                val allObservedUuids =
                    ledgerDao
                        .observeAllWithParts()
                        .first()
                        .map { it.message.scheduleUuid }
                        .toSet()
                assertEquals(
                    setOf("v33-public-empty-json", "v33-public-malformed-json"),
                    allObservedUuids,
                )

                // Verify EXPLAIN QUERY PLAN uses indexed lookups on both vaulted_thread_rule and scheduled_message_recipients.
                val planLines = mutableListOf<String>()
                migratedDb.openHelper.readableDatabase
                    .query(
                        """
                        EXPLAIN QUERY PLAN
                        SELECT sm.* FROM scheduled_messages sm
                        WHERE sm.state = 'SCHEDULED'
                          AND NOT EXISTS (
                            SELECT 1 FROM vaulted_thread_rule vtr
                            WHERE sm.conversation_id > 0
                              AND vtr.thread_id = sm.conversation_id
                          )
                          AND NOT EXISTS (
                            SELECT 1
                            FROM scheduled_message_recipients smr
                            INNER JOIN vaulted_thread_rule vtr
                              ON vtr.normalized_address_key = smr.normalized_address_key
                            WHERE smr.schedule_uuid = sm.schedule_uuid
                              AND vtr.normalized_address_key != ''
                          )
                        ORDER BY sm.scheduled_for_epoch_millis ASC
                        """.trimIndent(),
                    ).use { cursor ->
                        while (cursor.moveToNext()) {
                            planLines += cursor.getString(cursor.getColumnIndexOrThrow("detail"))
                        }
                    }
                val joinedPlan = planLines.joinToString("\n")
                assertFalse(
                    "Migrated DB plan must not full-scan vaulted_thread_rule:\n$joinedPlan",
                    joinedPlan.contains("SCAN vaulted_thread_rule", ignoreCase = true),
                )
                assertFalse(
                    "Migrated DB plan must not full-scan scheduled_message_recipients:\n$joinedPlan",
                    joinedPlan.contains("SCAN scheduled_message_recipients", ignoreCase = true),
                )
                assertTrue(
                    "Migrated DB plan must use index_vaulted_thread_rule_normalized_address_key:\n$joinedPlan",
                    joinedPlan.contains("index_vaulted_thread_rule_normalized_address_key", ignoreCase = true),
                )

                // Verify foreign-key cascade deletes recipient index rows when parent scheduled message is deleted.
                ledgerDao.deleteScheduledMessage("v33-public-empty-json")
                assertTrue(ledgerDao.getRecipientsForMessage("v33-public-empty-json").isEmpty())
            } finally {
                migratedDb.close()
            }
        }

    private fun seedVersion33Database(
        context: Context,
        now: Long,
    ) {
        val pre34Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 33 }
        val v33Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(33) {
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
                            pre34Migrations.forEach { it.migrate(db) }
                            seedV33VaultAndScheduledRows(db, now)
                        }

                        override fun onUpgrade(
                            db: SupportSQLiteDatabase,
                            oldVersion: Int,
                            newVersion: Int,
                        ) = Unit
                    },
                ).build()
        FrameworkSQLiteOpenHelperFactory().create(v33Config).use { helper ->
            helper.writableDatabase.version
        }
    }

    private fun seedV33VaultAndScheduledRows(
        db: SupportSQLiteDatabase,
        now: Long,
    ) {
        db.execSQL(
            """
            INSERT INTO `vaulted_thread_rule` (`thread_id`, `normalized_address_key`, `locked_at_millis`)
            VALUES (42, '+15550100123', ?)
            """.trimIndent(),
            arrayOf<Any>(now),
        )
        val rows =
            listOf(
                V33SeedRow("v33-vaulted-formatted", 0L, "+1 (555) 010-0123", null, 0, now),
                V33SeedRow(
                    "v33-vaulted-group-mms",
                    77L,
                    "+15550199999",
                    "[\"+15550199999\",\"+1 (555) 010-0123\"]",
                    1,
                    now + 1_000L,
                ),
                V33SeedRow("v33-public-empty-json", 88L, "+1 (555) 018-8888", "", 0, now + 2_000L),
                V33SeedRow("v33-public-malformed-json", 89L, "+1 (555) 017-7777", "{not-a-json-array", 1, now + 3_000L),
            )
        rows.forEach { insertV33ScheduledMessage(db, it) }
    }

    private data class V33SeedRow(
        val scheduleUuid: String,
        val conversationId: Long,
        val recipientAddress: String,
        val groupRecipientsJson: String?,
        val isMms: Int,
        val now: Long,
    )

    private fun insertV33ScheduledMessage(
        db: SupportSQLiteDatabase,
        row: V33SeedRow,
    ) {
        db.execSQL(
            """
            INSERT INTO `scheduled_messages` (
                `schedule_uuid`, `conversation_id`, `recipient_address`, `recipient_display_name`,
                `body_text`, `sub_id`, `sim_label`, `scheduled_for_epoch_millis`,
                `exact_alarm_granted`, `state`, `attempt_count`, `provider_message_uri`,
                `created_at_epoch_millis`, `updated_at_epoch_millis`, `recurrence_rule`,
                `is_mms`, `mms_subject`, `group_recipients_json`, `attachment_count`,
                `mms_transfer_id`, `provider_mms_id`
            ) VALUES (?, ?, ?, ?, ?, NULL, NULL, ?, 1, ?, 0, NULL, ?, ?, NULL, ?, NULL, ?, 0, NULL, NULL)
            """.trimIndent(),
            arrayOf<Any?>(
                row.scheduleUuid,
                row.conversationId,
                row.recipientAddress,
                row.recipientAddress,
                "Body for ${row.scheduleUuid}",
                row.now + 60_000L,
                ScheduledMessageState.SCHEDULED.name,
                row.now,
                row.now,
                row.isMms,
                row.groupRecipientsJson,
            ),
        )
    }
}
