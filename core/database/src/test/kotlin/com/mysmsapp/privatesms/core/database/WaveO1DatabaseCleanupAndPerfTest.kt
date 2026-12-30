package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.FolderRetentionWindow
import com.mysmsapp.privatesms.core.model.InboxSwipeAction
import com.mysmsapp.privatesms.core.model.OtpRetentionWindow
import com.mysmsapp.privatesms.core.model.RetentionPreferences
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
@OptIn(ExperimentalCoroutinesApi::class)
class WaveO1DatabaseCleanupAndPerfTest {
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `EXPLAIN QUERY PLAN for metadata prefix range query uses primary key index search`() {
        val sqliteDb = db.openHelper.readableDatabase
        val planLines =
            queryPlanLines(
                sqliteDb,
                "SELECT * FROM app_metadata WHERE metadata_key >= ? AND metadata_key < ? ORDER BY metadata_key ASC",
                arrayOf("reply_draft:", "reply_draft;"),
            )
        val joined = planLines.joinToString("\n")
        assertTrue(
            "Expected primary-key index SEARCH on app_metadata, got:\n$joined",
            planLines.any { it.contains("SEARCH", ignoreCase = true) && it.contains("app_metadata", ignoreCase = true) },
        )
        assertFalse(
            "Expected no full table SCAN on app_metadata, got:\n$joined",
            planLines.any { it.contains("SCAN app_metadata", ignoreCase = true) },
        )
    }

    @Test
    fun `computeMetadataPrefixUpperBound and prefix range queries handle prefix boundaries accurately`() =
        runTest {
            assertEquals("group_custom_name;", computeMetadataPrefixUpperBound("group_custom_name:"))
            assertEquals("reply_draft;", computeMetadataPrefixUpperBound("reply_draft:"))
            assertEquals("nudge_suppressed;", computeMetadataPrefixUpperBound("nudge_suppressed:"))
            assertEquals("a\uE000", computeMetadataPrefixUpperBound("a\uD7FF"))
            assertEquals("b", computeMetadataPrefixUpperBound("a\uFFFF"))

            val dao = db.appMetadataDao()
            dao.upsertAll(
                listOf(
                    AppMetadataEntity("group_custom_name9", "before-colon", 1L, 1L),
                    AppMetadataEntity("group_custom_name:1", "Family", 1L, 1L),
                    AppMetadataEntity("group_custom_name:2", "Work", 1L, 1L),
                    AppMetadataEntity("group_custom_name;", "after-colon", 1L, 1L),
                    AppMetadataEntity("reply_draft:10", "On my way", 1L, 1L),
                    AppMetadataEntity("reply_draft;", "not-a-draft", 1L, 1L),
                    AppMetadataEntity("nudge_suppressed:thread:99", "1", 1L, 1L),
                    AppMetadataEntity("nudge_suppressed;", "not-suppressed", 1L, 1L),
                ),
            )

            assertEquals(
                listOf("group_custom_name:1", "group_custom_name:2"),
                dao.getByKeyPrefix("group_custom_name:").map { it.metadataKey },
            )
            assertEquals(
                listOf("reply_draft:10"),
                dao.observeByKeyPrefixIndexed("reply_draft:").first().map { it.metadataKey },
            )
            assertEquals(
                listOf("nudge_suppressed:thread:99"),
                dao.observeByKeyPrefixIndexed("nudge_suppressed:").first().map { it.metadataKey },
            )
            assertTrue(dao.getByKeyPrefix("").isEmpty())
            assertTrue(dao.observeByKeyPrefixIndexed("").first().isEmpty())
        }

    @Test
    fun `RetentionPreferencesStore uses single observeByKeys query and suppresses unrelated metadata writes`() =
        runTest {
            val countingDao = CountingAppMetadataDao(db.appMetadataDao())
            val store = RetentionPreferencesStore(countingDao)
            val emissions = mutableListOf<RetentionPreferences>()

            val job =
                launch(UnconfinedTestDispatcher(testScheduler)) {
                    store.observePreferences().collect { emissions += it }
                }
            advanceUntilIdle()

            assertEquals(1, countingDao.observeByKeysCalls.get())
            assertEquals(0, countingDao.observeByKeyCalls.get())
            assertEquals(1, emissions.size)
            assertEquals(RetentionPreferences(), emissions.last())

            // Unrelated app_metadata writes must NOT emit duplicate RetentionPreferences values
            db.appMetadataDao().upsertValue("unrelated_key_1", "val1", 1_000L)
            db.appMetadataDao().upsertValue("unrelated_key_2", "val2", 2_000L)
            advanceUntilIdle()
            assertEquals(1, emissions.size)

            // Updating a tracked retention key emits the new state
            store.setOtpRetention(OtpRetentionWindow.DAYS_3, nowMillis = 3_000L)
            advanceUntilIdle()
            assertEquals(2, emissions.size)
            assertEquals(OtpRetentionWindow.DAYS_3, emissions.last().otp)
            assertEquals(FolderRetentionWindow.OFF, emissions.last().promotions)

            job.cancel()
        }

    @Test
    fun `SwipeGesturePreferencesStore uses single observeByKeys query and suppresses unrelated metadata writes`() =
        runTest {
            val countingDao = CountingAppMetadataDao(db.appMetadataDao())
            val store = SwipeGesturePreferencesStore(countingDao)
            val emissions = mutableListOf<SwipeGesturePreferences>()

            val job =
                launch(UnconfinedTestDispatcher(testScheduler)) {
                    store.observePreferences().collect { emissions += it }
                }
            advanceUntilIdle()

            assertEquals(1, countingDao.observeByKeysCalls.get())
            assertEquals(0, countingDao.observeByKeyCalls.get())
            assertEquals(1, emissions.size)
            assertEquals(SwipeGesturePreferences(), emissions.last())

            // Unrelated app_metadata writes must NOT trigger duplicate emissions
            db.appMetadataDao().upsertValue("reply_draft:42", "hello", 1_000L)
            advanceUntilIdle()
            assertEquals(1, emissions.size)

            // Updating swipe preference emits updated value
            store.setLeftSwipeAction(InboxSwipeAction.ARCHIVE, nowMillis = 2_000L)
            advanceUntilIdle()
            assertEquals(2, emissions.size)
            assertEquals(InboxSwipeAction.ARCHIVE, emissions.last().leftSwipeAction)
            assertEquals(InboxSwipeAction.DEFAULT_RIGHT, emissions.last().rightSwipeAction)

            job.cancel()
        }

    @Test
    @Suppress("LongMethod")
    fun `MIGRATION_19_20 creates idx_sched_state_conv_time without data loss`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val v19DbName = "migration_v19_to_v20_test.db"
            context.deleteDatabase(v19DbName)
            val dbFile = context.getDatabasePath(v19DbName)
            dbFile.parentFile?.mkdirs()

            val helper =
                FrameworkSQLiteOpenHelperFactory().create(
                    SupportSQLiteOpenHelper.Configuration
                        .builder(context)
                        .name(v19DbName)
                        .callback(
                            object : SupportSQLiteOpenHelper.Callback(19) {
                                override fun onCreate(db: SupportSQLiteDatabase) {
                                    DatabaseMigrations.MIGRATION_1_2.migrate(db)
                                    DatabaseMigrations.MIGRATION_2_3.migrate(db)
                                    DatabaseMigrations.MIGRATION_3_4.migrate(db)
                                    DatabaseMigrations.MIGRATION_4_5.migrate(db)
                                    DatabaseMigrations.MIGRATION_5_6.migrate(db)
                                    DatabaseMigrations.MIGRATION_6_7.migrate(db)
                                    DatabaseMigrations.MIGRATION_7_8.migrate(db)
                                    DatabaseMigrations.MIGRATION_8_9.migrate(db)
                                    DatabaseMigrations.MIGRATION_9_10.migrate(db)
                                    DatabaseMigrations.MIGRATION_10_11.migrate(db)
                                    DatabaseMigrations.MIGRATION_11_12.migrate(db)
                                    DatabaseMigrations.MIGRATION_12_13.migrate(db)
                                    DatabaseMigrations.MIGRATION_13_14.migrate(db)
                                    DatabaseMigrations.MIGRATION_14_15.migrate(db)
                                    DatabaseMigrations.MIGRATION_15_16.migrate(db)
                                    DatabaseMigrations.MIGRATION_16_17.migrate(db)
                                    DatabaseMigrations.MIGRATION_17_18.migrate(db)
                                    DatabaseMigrations.MIGRATION_18_19.migrate(db)
                                    db.execSQL(
                                        """
                                        INSERT INTO `scheduled_messages` (
                                            `schedule_uuid`, `conversation_id`, `recipient_address`, `recipient_display_name`,
                                            `body_text`, `sub_id`, `sim_label`, `scheduled_for_epoch_millis`,
                                            `exact_alarm_granted`, `state`, `attempt_count`, `provider_message_uri`,
                                            `created_at_epoch_millis`, `updated_at_epoch_millis`
                                        ) VALUES (
                                            'sched-v19-preserved', 77, '+919820144120', 'Aarav',
                                            'Preserved across v19->v20', 1, 'SIM 1', 1765500000000,
                                            1, 'SCHEDULED', 0, NULL,
                                            1765000000000, 1765000000000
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
                        ).build(),
                )
            helper.writableDatabase.close()
            helper.close()

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, v19DbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                val sqliteDb = migratedDb.openHelper.readableDatabase
                sqliteDb.query("PRAGMA foreign_key_check").use { cursor ->
                    assertFalse("Expected zero foreign_key_check violations", cursor.moveToFirst())
                }
                val indexNames =
                    buildSet {
                        sqliteDb
                            .query("SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = 'scheduled_messages'")
                            .use { cursor ->
                                while (cursor.moveToNext()) {
                                    add(cursor.getString(0))
                                }
                            }
                    }
                assertTrue(
                    "Expected idx_sched_state_conv_time after MIGRATION_19_20, found $indexNames",
                    "idx_sched_state_conv_time" in indexNames,
                )

                val loaded =
                    migratedDb
                        .scheduledMessageLedgerDao()
                        .observeScheduledMessagesForConversation(
                            state = ScheduledMessageState.SCHEDULED.name,
                            conversationId = 77L,
                            normalizedRecipientAddress = "+919820144120",
                        ).first()
                assertEquals(1, loaded.size)
                assertEquals("sched-v19-preserved", loaded.single().scheduleUuid)
                assertEquals("Preserved across v19->v20", loaded.single().bodyText)
            } finally {
                migratedDb.close()
                context.deleteDatabase(v19DbName)
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `MIGRATION_69_70 creates idx_rem_event_time and idx_sched_time without data loss and is idempotent`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val v69DbName = "migration_v69_to_v70_test.db"
            context.deleteDatabase(v69DbName)
            val dbFile = context.getDatabasePath(v69DbName)
            dbFile.parentFile?.mkdirs()

            val pre70Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 69 }
            val helper =
                FrameworkSQLiteOpenHelperFactory().create(
                    SupportSQLiteOpenHelper.Configuration
                        .builder(context)
                        .name(v69DbName)
                        .callback(
                            object : SupportSQLiteOpenHelper.Callback(69) {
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
                                    pre70Migrations.forEach { it.migrate(db) }
                                    db.execSQL(
                                        """
                                        INSERT INTO `reminders` (
                                            `reminder_id`, `source_message_id`, `reminder_type`, `title`, `provider_name`,
                                            `event_epoch_millis`, `amount_paise`, `reference_code`, `status`,
                                            `recurrence_rule`, `created_at_epoch_millis`, `updated_at_epoch_millis`,
                                            `user_modified_at_epoch_millis`, `matched_transaction_id`,
                                            `last_reconciled_payment_epoch_millis`, `last_reconciled_transaction_id`,
                                            `delivery_stage`
                                        ) VALUES (
                                            'rem-v69-preserved', NULL, 'BILL_DUE', 'Electricity Bill', 'BESCOM',
                                            1765600000000, 125000, 'REF-69', 'ACTIVE',
                                            NULL, 1765000000000, 1765000000000,
                                            NULL, NULL, NULL, NULL, NULL
                                        )
                                        """.trimIndent(),
                                    )
                                    db.execSQL(
                                        """
                                        INSERT INTO `scheduled_messages` (
                                            `schedule_uuid`, `conversation_id`, `recipient_address`, `recipient_display_name`,
                                            `body_text`, `sub_id`, `sim_label`, `scheduled_for_epoch_millis`,
                                            `exact_alarm_granted`, `state`, `attempt_count`, `provider_message_uri`,
                                            `created_at_epoch_millis`, `updated_at_epoch_millis`
                                        ) VALUES (
                                            'sched-v69-preserved', 77, '+919820144120', 'Aarav',
                                            'Preserved across v69->v70', 1, 'SIM 1', 1765500000000,
                                            1, 'SCHEDULED', 0, NULL,
                                            1765000000000, 1765000000000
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
                        ).build(),
                )
            helper.writableDatabase.close()
            helper.close()

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, v69DbName)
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

                val reminderIndexes =
                    buildSet {
                        sqliteDb
                            .query("SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = 'reminders'")
                            .use { cursor ->
                                while (cursor.moveToNext()) {
                                    add(cursor.getString(0))
                                }
                            }
                    }
                assertTrue(
                    "Expected idx_rem_event_time after MIGRATION_69_70, found $reminderIndexes",
                    "idx_rem_event_time" in reminderIndexes,
                )

                val scheduledIndexes =
                    buildSet {
                        sqliteDb
                            .query("SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = 'scheduled_messages'")
                            .use { cursor ->
                                while (cursor.moveToNext()) {
                                    add(cursor.getString(0))
                                }
                            }
                    }
                assertTrue(
                    "Expected idx_sched_time after MIGRATION_69_70, found $scheduledIndexes",
                    "idx_sched_time" in scheduledIndexes,
                )

                // Re-running MIGRATION_69_70 must be idempotent
                DatabaseMigrations.MIGRATION_69_70.migrate(sqliteDb)

                val reminders = migratedDb.reminderScheduleDao().observeAllRemindersWithSchedules().first()
                assertEquals(listOf("rem-v69-preserved"), reminders.map { it.reminder.reminderId })

                val scheduled = migratedDb.scheduledMessageLedgerDao().getAllWithParts()
                assertEquals(listOf("sched-v69-preserved"), scheduled.map { it.message.scheduleUuid })
            } finally {
                migratedDb.close()
                context.deleteDatabase(v69DbName)
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `EXPLAIN QUERY PLAN uses timestamp and recipient indexes without temp B-tree sorts`() {
        val sqliteDb = db.openHelper.readableDatabase

        val allWithPartsPlan =
            queryPlanLines(
                sqliteDb,
                """
                SELECT sm.* FROM scheduled_messages sm
                WHERE NOT EXISTS (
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
                emptyArray(),
            )
        assertTrue(
            "Expected idx_sched_time in observeAllWithParts plan, got:\n${allWithPartsPlan.joinToString("\n")}",
            allWithPartsPlan.any { it.contains("idx_sched_time", ignoreCase = true) },
        )
        assertFalse(
            "Expected no USE TEMP B-TREE FOR ORDER BY on observeAllWithParts, got:\n${allWithPartsPlan.joinToString("\n")}",
            allWithPartsPlan.any { it.contains("USE TEMP B-TREE FOR ORDER BY", ignoreCase = true) },
        )

        val allRemindersPlan =
            queryPlanLines(
                sqliteDb,
                """
                SELECT r.* FROM reminders r
                WHERE ${SuppressionSqlPredicates.REMINDER_NOT_SUPPRESSED_SQL}
                ORDER BY r.event_epoch_millis ASC
                """.trimIndent(),
                emptyArray(),
            )
        assertTrue(
            "Expected idx_rem_event_time in observeAllRemindersWithSchedules plan, got:\n${allRemindersPlan.joinToString("\n")}",
            allRemindersPlan.any { it.contains("idx_rem_event_time", ignoreCase = true) },
        )
        assertFalse(
            "Expected no USE TEMP B-TREE FOR ORDER BY on observeAllRemindersWithSchedules, got:\n${allRemindersPlan.joinToString("\n")}",
            allRemindersPlan.any { it.contains("USE TEMP B-TREE FOR ORDER BY", ignoreCase = true) },
        )

        val exactConvPlan =
            queryPlanLines(
                sqliteDb,
                "SELECT * FROM scheduled_messages WHERE state = ? AND conversation_id = ? ORDER BY scheduled_for_epoch_millis ASC",
                arrayOf(ScheduledMessageState.SCHEDULED.name, 42L),
            )
        assertTrue(
            "Expected idx_sched_state_conv_time in query plan, got:\n${exactConvPlan.joinToString("\n")}",
            exactConvPlan.any { it.contains("idx_sched_state_conv_time", ignoreCase = true) },
        )

        val scopedOrUnsetPlan =
            queryPlanLines(
                sqliteDb,
                """
                SELECT sm.* FROM (
                    SELECT * FROM scheduled_messages
                    WHERE state = ?
                      AND conversation_id = ?
                    UNION ALL
                    SELECT sm_unattached.*
                    FROM scheduled_message_recipients smr_match
                    CROSS JOIN scheduled_messages sm_unattached
                      ON sm_unattached.schedule_uuid = smr_match.schedule_uuid
                    WHERE ? != ''
                      AND smr_match.normalized_address_key = ?
                      AND sm_unattached.state = ?
                      AND sm_unattached.conversation_id <= 0
                      AND sm_unattached.conversation_id != ?
                ) sm
                ORDER BY sm.scheduled_for_epoch_millis ASC
                """.trimIndent(),
                arrayOf(
                    ScheduledMessageState.SCHEDULED.name,
                    42L,
                    "+919820144120",
                    "+919820144120",
                    ScheduledMessageState.SCHEDULED.name,
                    42L,
                ),
            )
        assertTrue(
            "Expected idx_sched_state_conv_time in conversation-or-unset query plan, got:\n${scopedOrUnsetPlan.joinToString("\n")}",
            scopedOrUnsetPlan.any { it.contains("idx_sched_state_conv_time", ignoreCase = true) },
        )
        assertTrue(
            "Expected idx_sched_recip_addr_uuid for recipient-scoped unattached branch, got:\n${scopedOrUnsetPlan.joinToString("\n")}",
            scopedOrUnsetPlan.any { it.contains("idx_sched_recip_addr_uuid", ignoreCase = true) },
        )
    }

    @Test
    @Suppress("LongMethod")
    fun `observeScheduledMessagesForConversation filters threads, scopes unset rows by recipient, and ignores parts-only writes`() =
        runTest {
            val ledgerDao = db.scheduledMessageLedgerDao()
            val now = 1_765_000_000_000L

            ledgerDao.upsertMessage(sampleScheduledMessage("sched-c42-late", 42L, ScheduledMessageState.SCHEDULED, now + 90_000L, now))
            ledgerDao.upsertMessage(sampleScheduledMessage("sched-c42-early", 42L, ScheduledMessageState.SCHEDULED, now + 30_000L, now))
            ledgerDao.upsertMessage(sampleScheduledMessage("sched-unset", 0L, ScheduledMessageState.SCHEDULED, now + 60_000L, now))
            ledgerDao.upsertMessage(
                sampleScheduledMessage("sched-unset-other-recipient", 0L, ScheduledMessageState.SCHEDULED, now + 45_000L, now)
                    .copy(recipientAddress = "+919999999999"),
            )
            ledgerDao.upsertMessage(sampleScheduledMessage("sched-other-conv", 99L, ScheduledMessageState.SCHEDULED, now + 10_000L, now))
            ledgerDao.upsertMessage(sampleScheduledMessage("sched-c42-sent", 42L, ScheduledMessageState.SENT, now + 5_000L, now))

            val byState = ledgerDao.observeScheduledMessagesByState(ScheduledMessageState.SCHEDULED.name).first()
            assertEquals(
                listOf("sched-other-conv", "sched-c42-early", "sched-unset-other-recipient", "sched-unset", "sched-c42-late"),
                byState.map { it.scheduleUuid },
            )

            // Empty normalizedRecipientAddress must match zero unattached rows so other recipients never leak
            val emptyRecipientRows =
                ledgerDao
                    .observeScheduledMessagesForConversation(
                        state = ScheduledMessageState.SCHEDULED.name,
                        conversationId = 42L,
                        normalizedRecipientAddress = "",
                    ).first()
            assertEquals(
                listOf("sched-c42-early", "sched-c42-late"),
                emptyRecipientRows.map { it.scheduleUuid },
            )

            // Recipient-scoped query returns only matching recipient rows and empty for blank address
            val byRecipient =
                ledgerDao
                    .observeScheduledMessagesForRecipient(
                        state = ScheduledMessageState.SCHEDULED.name,
                        normalizedRecipientAddress = "+919999999999",
                    ).first()
            assertEquals(listOf("sched-unset-other-recipient"), byRecipient.map { it.scheduleUuid })
            assertTrue(
                ledgerDao
                    .observeScheduledMessagesForRecipient(
                        state = ScheduledMessageState.SCHEDULED.name,
                        normalizedRecipientAddress = "",
                    ).first()
                    .isEmpty(),
            )

            val emissions = mutableListOf<List<String>>()
            val job =
                launch(UnconfinedTestDispatcher(testScheduler)) {
                    ledgerDao
                        .observeScheduledMessagesForConversation(
                            state = ScheduledMessageState.SCHEDULED.name,
                            conversationId = 42L,
                            normalizedRecipientAddress = "+919820144120",
                        ).collect { rows ->
                            emissions += rows.map { it.scheduleUuid }
                        }
                }
            advanceUntilIdle()

            assertEquals(1, emissions.size)
            assertEquals(
                listOf("sched-c42-early", "sched-unset", "sched-c42-late"),
                emissions.last(),
            )

            // Writes solely to scheduled_message_parts must NOT re-trigger parts-free observation
            ledgerDao.upsertParts(
                listOf(
                    ScheduledMessagePartEntity(
                        scheduleUuid = "sched-c42-early",
                        partIndex = 0,
                        totalParts = 1,
                        charStartOffset = 0,
                        charEndOffset = 5,
                        state = ScheduledMessagePartState.QUEUED.name,
                        requestCode = 4001,
                        attemptCount = 0,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                ),
            )
            advanceUntilIdle()
            assertEquals(
                "Parts-only writes must not trigger re-emission of scheduled_messages-only Flow",
                1,
                emissions.size,
            )

            // Writing a new scheduled_messages row DOES trigger re-emission
            ledgerDao.upsertMessage(sampleScheduledMessage("sched-c42-newest", 42L, ScheduledMessageState.SCHEDULED, now + 120_000L, now))
            advanceUntilIdle()
            assertEquals(2, emissions.size)
            assertEquals(
                listOf("sched-c42-early", "sched-unset", "sched-c42-late", "sched-c42-newest"),
                emissions.last(),
            )

            job.cancel()
        }

    private fun queryPlanLines(
        db: SupportSQLiteDatabase,
        sql: String,
        args: Array<Any>,
    ): List<String> =
        buildList {
            db.query("EXPLAIN QUERY PLAN $sql", args).use { cursor ->
                val detailIdx = cursor.getColumnIndex("detail")
                while (cursor.moveToNext()) {
                    if (detailIdx >= 0) {
                        add(cursor.getString(detailIdx))
                    } else {
                        add((0 until cursor.columnCount).joinToString(" | ") { cursor.getString(it).orEmpty() })
                    }
                }
            }
        }

    private fun sampleScheduledMessage(
        uuid: String,
        conversationId: Long,
        state: ScheduledMessageState,
        scheduledForMillis: Long,
        nowMillis: Long,
    ): ScheduledMessageEntity =
        ScheduledMessageEntity(
            scheduleUuid = uuid,
            conversationId = conversationId,
            recipientAddress = "+919820144120",
            recipientDisplayName = "Aarav",
            bodyText = "Hello",
            subId = 1,
            simLabel = "SIM 1",
            scheduledForEpochMillis = scheduledForMillis,
            exactAlarmGranted = true,
            state = state.name,
            attemptCount = 0,
            providerMessageUri = null,
            createdAtEpochMillis = nowMillis,
            updatedAtEpochMillis = nowMillis,
        )

    private class CountingAppMetadataDao(
        private val delegate: AppMetadataDao,
    ) : AppMetadataDao by delegate {
        val observeByKeyCalls = AtomicInteger(0)
        val observeByKeysCalls = AtomicInteger(0)

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> {
            observeByKeyCalls.incrementAndGet()
            return delegate.observeByKey(key)
        }

        override fun observeByKeys(keys: List<String>): Flow<List<AppMetadataEntity>> {
            observeByKeysCalls.incrementAndGet()
            return delegate.observeByKeys(keys)
        }
    }
}
