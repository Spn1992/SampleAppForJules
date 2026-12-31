package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class InboxThreadSummaryMigrationTest {
    @Test
    @Suppress("LongMethod")
    fun `MIGRATION_7_8 creates inbox_thread_summaries without losing existing v7 rows and persists summaries across reopen`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            val v7DbName = "migration_v7_to_v8_test.db"
            context.deleteDatabase(v7DbName)
            val dbFile = context.getDatabasePath(v7DbName)
            dbFile.parentFile?.mkdirs()

            val factory = FrameworkSQLiteOpenHelperFactory()
            val helper =
                factory.create(
                    SupportSQLiteOpenHelper.Configuration
                        .builder(context)
                        .name(v7DbName)
                        .callback(
                            object : SupportSQLiteOpenHelper.Callback(7) {
                                override fun onCreate(db: SupportSQLiteDatabase) {
                                    DatabaseMigrations.MIGRATION_1_2.migrate(db)
                                    DatabaseMigrations.MIGRATION_2_3.migrate(db)
                                    DatabaseMigrations.MIGRATION_3_4.migrate(db)
                                    DatabaseMigrations.MIGRATION_4_5.migrate(db)
                                    DatabaseMigrations.MIGRATION_5_6.migrate(db)
                                    DatabaseMigrations.MIGRATION_6_7.migrate(db)
                                    db.execSQL(
                                        """
                                        INSERT INTO `app_metadata` (
                                            `metadata_key`, `metadata_value`, `created_at_epoch_millis`, `updated_at_epoch_millis`
                                        ) VALUES (
                                            'preserved_v7_key', 'preserved_v7_value', 1765000000000, 1765000000000
                                        )
                                        """.trimIndent(),
                                    )
                                    db.execSQL(
                                        """
                                        INSERT INTO `thread_triage_state` (
                                            `thread_key`, `is_pinned`, `pinned_at_millis`, `is_starred`, `is_archived`, `updated_at_millis`
                                        ) VALUES (
                                            'thread:42', 1, 1765100000000, 0, 0, 1765100000000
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
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, v7DbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                assertEquals("preserved_v7_value", migratedDb.appMetadataDao().getByKey("preserved_v7_key")?.metadataValue)
                assertTrue(migratedDb.threadTriageStateDao().getByThreadKey("thread:42")?.isPinned == true)

                val summaryDao = migratedDb.inboxThreadSummaryDao()
                assertEquals(0, summaryDao.countAll())
                summaryDao.upsertInChunks(
                    listOf(
                        InboxThreadSummaryEntity(
                            threadKey = "thread:42",
                            threadId = 42L,
                            latestMessageRowId = 101L,
                            latestMessageIsMms = false,
                            senderAddress = "AX-HDFCBK-S",
                            snippet = "INR 500 debited",
                            timestampEpochMs = 1_765_200_000_000L,
                            latestMessageIsRead = false,
                            subId = 1,
                            mmsDownloadState = "NOT_APPLICABLE",
                            unreadCount = 2,
                            isOtp = false,
                            hasAutoPayNotice = false,
                            category = SmsCategory.TRANSACTIONS.name,
                            updatedAtEpochMs = 1_765_200_001_000L,
                        ),
                    ),
                )
                assertEquals(1, summaryDao.countAll())
                summaryDao.updateUnreadCount("thread:42", 0, 1_765_200_002_000L)
            } finally {
                migratedDb.close()
            }

            val reopenedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, v7DbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                val persisted = reopenedDb.inboxThreadSummaryDao().getAll()
                assertEquals(1, persisted.size)
                assertEquals("thread:42", persisted.single().threadKey)
                assertEquals(0, persisted.single().unreadCount)
                assertTrue(persisted.single().latestMessageIsRead)
                assertEquals(SmsCategory.TRANSACTIONS.name, persisted.single().category)

                reopenedDb.inboxThreadSummaryDao().replaceAll(emptyList())
                assertEquals(0, reopenedDb.inboxThreadSummaryDao().countAll())
            } finally {
                reopenedDb.close()
                context.deleteDatabase(v7DbName)
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `MIGRATION_18_19 adds nullable latest_message_is_outbound and observeByKeyPrefix emits suppressions`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val v18DbName = "migration_v18_to_v19_test.db"
            context.deleteDatabase(v18DbName)
            val dbFile = context.getDatabasePath(v18DbName)
            dbFile.parentFile?.mkdirs()

            val factory = FrameworkSQLiteOpenHelperFactory()
            val helper =
                factory.create(
                    SupportSQLiteOpenHelper.Configuration
                        .builder(context)
                        .name(v18DbName)
                        .callback(
                            object : SupportSQLiteOpenHelper.Callback(18) {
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
                                    db.execSQL(
                                        """
                                        INSERT INTO `inbox_thread_summaries` (
                                            `thread_key`, `thread_id`, `latest_message_row_id`, `latest_message_is_mms`,
                                            `sender_address`, `snippet`, `timestamp_epoch_ms`, `latest_message_is_read`,
                                            `sub_id`, `mms_download_state`, `unread_count`, `is_otp`,
                                            `has_autopay_notice`, `category`, `updated_at_epoch_ms`, `custom_folder_name`
                                        ) VALUES (
                                            'thread:legacy', 18, 500, 0,
                                            '+919820144120', 'Legacy row before v19', 1765200000000, 1,
                                            1, 'NOT_APPLICABLE', 0, 0,
                                            0, 'PERSONAL', 1765200001000, NULL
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
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, v18DbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                val legacyRows = migratedDb.inboxThreadSummaryDao().getAll()
                assertEquals(1, legacyRows.size)
                assertEquals("thread:legacy", legacyRows.single().threadKey)
                assertNull(
                    "Legacy v18 rows must default latestMessageIsOutbound to null",
                    legacyRows.single().latestMessageIsOutbound,
                )

                migratedDb.inboxThreadSummaryDao().upsertAll(
                    listOf(
                        InboxThreadSummaryEntity(
                            threadKey = "thread:outbound",
                            threadId = 19L,
                            latestMessageRowId = 601L,
                            latestMessageIsMms = false,
                            senderAddress = "+919820144121",
                            snippet = "Sent from me",
                            timestampEpochMs = 1_765_300_000_000L,
                            latestMessageIsRead = true,
                            subId = 1,
                            mmsDownloadState = "NOT_APPLICABLE",
                            unreadCount = 0,
                            isOtp = false,
                            hasAutoPayNotice = false,
                            category = SmsCategory.PERSONAL.name,
                            updatedAtEpochMs = 1_765_300_001_000L,
                            latestMessageIsOutbound = true,
                        ),
                        InboxThreadSummaryEntity(
                            threadKey = "thread:inbound",
                            threadId = 20L,
                            latestMessageRowId = 602L,
                            latestMessageIsMms = true,
                            senderAddress = "+919820144122",
                            snippet = "Photo from friend",
                            timestampEpochMs = 1_765_400_000_000L,
                            latestMessageIsRead = false,
                            subId = 1,
                            mmsDownloadState = "DOWNLOADED",
                            unreadCount = 1,
                            isOtp = false,
                            hasAutoPayNotice = false,
                            category = SmsCategory.PERSONAL.name,
                            updatedAtEpochMs = 1_765_400_001_000L,
                            latestMessageIsOutbound = false,
                        ),
                    ),
                )

                val metadataDao = migratedDb.appMetadataDao()
                assertTrue(metadataDao.observeByKeyPrefix("unanswered_nudge_state:%").first().isEmpty())
                metadataDao.upsertValue("other_key", "ignored", 1_000L)
                metadataDao.upsertValue("unanswered_nudge_state:thread:20", "DISMISSED|mms:602", 1_000L)
                val matched = metadataDao.observeByKeyPrefix("unanswered_nudge_state:%").first()
                assertEquals(1, matched.size)
                assertEquals("unanswered_nudge_state:thread:20", matched.single().metadataKey)
                assertEquals("DISMISSED|mms:602", matched.single().metadataValue)
            } finally {
                migratedDb.close()
            }

            val reopenedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, v18DbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                val byKey = reopenedDb.inboxThreadSummaryDao().getAll().associateBy { it.threadKey }
                assertNull(byKey["thread:legacy"]?.latestMessageIsOutbound)
                assertEquals(true, byKey["thread:outbound"]?.latestMessageIsOutbound)
                assertEquals(false, byKey["thread:inbound"]?.latestMessageIsOutbound)
            } finally {
                reopenedDb.close()
                context.deleteDatabase(v18DbName)
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `MIGRATION_23_24 creates unread_count composite index without data loss and serves narrow unread projection`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            val v23DbName = "migration_v23_to_v24_test.db"
            context.deleteDatabase(v23DbName)

            val factory = FrameworkSQLiteOpenHelperFactory()
            val helper =
                factory.create(
                    SupportSQLiteOpenHelper.Configuration
                        .builder(context)
                        .name(v23DbName)
                        .callback(
                            object : SupportSQLiteOpenHelper.Callback(23) {
                                override fun onCreate(db: SupportSQLiteDatabase) {
                                    DatabaseMigrations.allMigrations
                                        .filter { it.endVersion <= 23 }
                                        .forEach { it.migrate(db) }
                                    db.execSQL(
                                        """
                                        INSERT INTO `inbox_thread_summaries` (
                                            `thread_key`, `thread_id`, `latest_message_row_id`, `latest_message_is_mms`,
                                            `sender_address`, `snippet`, `timestamp_epoch_ms`, `latest_message_is_read`,
                                            `sub_id`, `mms_download_state`, `unread_count`, `is_otp`,
                                            `has_autopay_notice`, `category`, `updated_at_epoch_ms`,
                                            `custom_folder_name`, `latest_message_is_outbound`
                                        ) VALUES
                                            ('thread:1', 1, 101, 0, '+15550000001', 'Read thread', 1765500000000, 1, 1, 'NOT_APPLICABLE', 0, 0, 0, 'PERSONAL', 1765500000000, NULL, 0),
                                            ('thread:2', 2, 102, 0, '+15550000002', 'Older unread', 1765500001000, 0, 1, 'NOT_APPLICABLE', 1, 0, 0, 'PERSONAL', 1765500001000, NULL, 0),
                                            ('thread:3', 3, 103, 1, '+15550000003', 'Newer unread MMS', 1765500002000, 0, 1, 'DOWNLOADED', 3, 0, 0, 'PERSONAL', 1765500002000, NULL, 0),
                                            ('thread:4', 4, 104, 0, '   ', 'Blank sender unread', 1765500003000, 0, 1, 'NOT_APPLICABLE', 2, 0, 0, 'PERSONAL', 1765500003000, NULL, 0)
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
            helper.writableDatabase.use { v23Db ->
                DatabaseMigrations.MIGRATION_23_24.migrate(v23Db)
                DatabaseMigrations.MIGRATION_23_24.migrate(v23Db)
                val v24IndexNames = mutableSetOf<String>()
                v23Db.query("PRAGMA index_list(`inbox_thread_summaries`)").use { cursor ->
                    val nameIdx = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIdx >= 0) v24IndexNames += cursor.getString(nameIdx)
                    }
                }
                assertTrue(
                    "Expected index_inbox_thread_summaries_unread_count_timestamp_epoch_ms at v24, found: $v24IndexNames",
                    "index_inbox_thread_summaries_unread_count_timestamp_epoch_ms" in v24IndexNames,
                )
            }
            helper.close()

            context.deleteDatabase(v23DbName)
            val freshV23Helper =
                factory.create(
                    SupportSQLiteOpenHelper.Configuration
                        .builder(context)
                        .name(v23DbName)
                        .callback(
                            object : SupportSQLiteOpenHelper.Callback(23) {
                                override fun onCreate(db: SupportSQLiteDatabase) {
                                    DatabaseMigrations.allMigrations
                                        .filter { it.endVersion <= 23 }
                                        .forEach { it.migrate(db) }
                                    db.execSQL(
                                        """
                                        INSERT INTO `inbox_thread_summaries` (
                                            `thread_key`, `thread_id`, `latest_message_row_id`, `latest_message_is_mms`,
                                            `sender_address`, `snippet`, `timestamp_epoch_ms`, `latest_message_is_read`,
                                            `sub_id`, `mms_download_state`, `unread_count`, `is_otp`,
                                            `has_autopay_notice`, `category`, `updated_at_epoch_ms`,
                                            `custom_folder_name`, `latest_message_is_outbound`
                                        ) VALUES
                                            ('thread:1', 1, 101, 0, '+15550000001', 'Read thread', 1765500000000, 1, 1, 'NOT_APPLICABLE', 0, 0, 0, 'PERSONAL', 1765500000000, NULL, 0),
                                            ('thread:2', 2, 102, 0, '+15550000002', 'Older unread', 1765500001000, 0, 1, 'NOT_APPLICABLE', 1, 0, 0, 'PERSONAL', 1765500001000, NULL, 0),
                                            ('thread:3', 3, 103, 1, '+15550000003', 'Newer unread MMS', 1765500002000, 0, 1, 'DOWNLOADED', 3, 0, 0, 'PERSONAL', 1765500002000, NULL, 0),
                                            ('thread:4', 4, 104, 0, '   ', 'Blank sender unread', 1765500003000, 0, 1, 'NOT_APPLICABLE', 2, 0, 0, 'PERSONAL', 1765500003000, NULL, 0)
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
            freshV23Helper.writableDatabase.close()
            freshV23Helper.close()

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, v23DbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                val indexNames = mutableSetOf<String>()
                migratedDb.openHelper.readableDatabase
                    .query("PRAGMA index_list(`inbox_thread_summaries`)")
                    .use { cursor ->
                        val nameIdx = cursor.getColumnIndex("name")
                        while (cursor.moveToNext()) {
                            if (nameIdx >= 0) indexNames += cursor.getString(nameIdx)
                        }
                    }
                assertTrue(
                    "Expected index_inbox_thread_summaries_has_unread_timestamp_epoch_ms_thread_key, found: $indexNames",
                    "index_inbox_thread_summaries_has_unread_timestamp_epoch_ms_thread_key" in indexNames,
                )

                assertEquals(4, migratedDb.inboxThreadSummaryDao().countAll())
                val unread = migratedDb.inboxThreadSummaryDao().getUnreadSummaries()
                assertEquals(listOf("thread:3", "thread:2"), unread.map { it.threadKey })
                assertEquals(listOf(3L, 2L), unread.map { it.threadId })
                assertEquals(listOf(103L, 102L), unread.map { it.latestMessageRowId })
                assertEquals(listOf(true, false), unread.map { it.latestMessageIsMms })
                assertEquals(listOf(3, 1), unread.map { it.unreadCount })
            } finally {
                migratedDb.close()
                context.deleteDatabase(v23DbName)
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `MIGRATION_35_36 adds nullable has_outbound_message without data loss and queries outbound-participated senders`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            val v35DbName = "migration_v35_to_v36_test.db"
            context.deleteDatabase(v35DbName)

            val factory = FrameworkSQLiteOpenHelperFactory()

            fun createV35Database() {
                context.deleteDatabase(v35DbName)
                val helper =
                    factory.create(
                        SupportSQLiteOpenHelper.Configuration
                            .builder(context)
                            .name(v35DbName)
                            .callback(
                                object : SupportSQLiteOpenHelper.Callback(35) {
                                    override fun onCreate(db: SupportSQLiteDatabase) {
                                        DatabaseMigrations.allMigrations
                                            .filter { it.endVersion <= 35 }
                                            .forEach { it.migrate(db) }
                                        db.execSQL(
                                            """
                                            INSERT INTO `inbox_thread_summaries` (
                                                `thread_key`, `thread_id`, `latest_message_row_id`, `latest_message_is_mms`,
                                                `sender_address`, `snippet`, `timestamp_epoch_ms`, `latest_message_is_read`,
                                                `sub_id`, `mms_download_state`, `unread_count`, `is_otp`,
                                                `has_autopay_notice`, `category`, `updated_at_epoch_ms`,
                                                `custom_folder_name`, `latest_message_is_outbound`
                                            ) VALUES
                                                ('thread:legacy-outbound', 351, 901, 0, '+919820144201', 'Legacy sent msg', 1765600000000, 1, 1, 'NOT_APPLICABLE', 0, 0, 0, 'PERSONAL', 1765600000000, NULL, 1),
                                                ('thread:legacy-inbound', 352, 902, 0, '+919820144202', 'Legacy inbound msg', 1765600001000, 0, 1, 'NOT_APPLICABLE', 1, 0, 0, 'PERSONAL', 1765600001000, NULL, 0),
                                                ('thread:legacy-unknown', 353, 903, 0, '+919820144203', 'Legacy unknown dir', 1765600002000, 1, 1, 'NOT_APPLICABLE', 0, 0, 0, 'PERSONAL', 1765600002000, NULL, NULL)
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
            }

            // Verify idempotency: running MIGRATION_35_36 twice on a v35 DB succeeds cleanly
            createV35Database()
            val idempotencyHelper =
                factory.create(
                    SupportSQLiteOpenHelper.Configuration
                        .builder(context)
                        .name(v35DbName)
                        .callback(
                            object : SupportSQLiteOpenHelper.Callback(35) {
                                override fun onCreate(db: SupportSQLiteDatabase) = Unit

                                override fun onUpgrade(
                                    db: SupportSQLiteDatabase,
                                    oldVersion: Int,
                                    newVersion: Int,
                                ) = Unit
                            },
                        ).build(),
                )
            idempotencyHelper.writableDatabase.use { db ->
                DatabaseMigrations.MIGRATION_35_36.migrate(db)
                DatabaseMigrations.MIGRATION_35_36.migrate(db)
            }
            idempotencyHelper.close()

            createV35Database()
            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, v35DbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                val summaryDao = migratedDb.inboxThreadSummaryDao()
                val legacyByKey = summaryDao.getAll().associateBy { it.threadKey }
                assertEquals(3, legacyByKey.size)
                assertNull(legacyByKey["thread:legacy-outbound"]?.hasOutboundMessage)
                assertEquals(true, legacyByKey["thread:legacy-outbound"]?.latestMessageIsOutbound)
                assertNull(legacyByKey["thread:legacy-inbound"]?.hasOutboundMessage)
                assertEquals(false, legacyByKey["thread:legacy-inbound"]?.latestMessageIsOutbound)
                assertNull(legacyByKey["thread:legacy-unknown"]?.hasOutboundMessage)
                assertNull(legacyByKey["thread:legacy-unknown"]?.latestMessageIsOutbound)

                // Pre-v36 fallback treats latest_message_is_outbound = 1 as outbound participation immediately
                assertEquals(
                    setOf("+919820144201"),
                    summaryDao.getOutboundParticipatedSenderAddresses().toSet(),
                )
                assertEquals(
                    setOf("+919820144201"),
                    summaryDao.observeOutboundParticipatedSenderAddresses().first().toSet(),
                )

                summaryDao.upsertAll(
                    listOf(
                        InboxThreadSummaryEntity(
                            threadKey = "thread:replied-then-inbound",
                            threadId = 354L,
                            latestMessageRowId = 904L,
                            latestMessageIsMms = false,
                            senderAddress = "+919820144204",
                            snippet = "Recipient replied",
                            timestampEpochMs = 1_765_600_003_000L,
                            latestMessageIsRead = false,
                            subId = 1,
                            mmsDownloadState = "NOT_APPLICABLE",
                            unreadCount = 1,
                            isOtp = false,
                            hasAutoPayNotice = false,
                            category = SmsCategory.PERSONAL.name,
                            updatedAtEpochMs = 1_765_600_003_000L,
                            latestMessageIsOutbound = false,
                            hasOutboundMessage = true,
                        ),
                        InboxThreadSummaryEntity(
                            threadKey = "thread:inbound-only",
                            threadId = 355L,
                            latestMessageRowId = 905L,
                            latestMessageIsMms = false,
                            senderAddress = "+919820144205",
                            snippet = "Unsolicited inbound",
                            timestampEpochMs = 1_765_600_004_000L,
                            latestMessageIsRead = false,
                            subId = 1,
                            mmsDownloadState = "NOT_APPLICABLE",
                            unreadCount = 1,
                            isOtp = false,
                            hasAutoPayNotice = false,
                            category = SmsCategory.PERSONAL.name,
                            updatedAtEpochMs = 1_765_600_004_000L,
                            latestMessageIsOutbound = false,
                            hasOutboundMessage = false,
                        ),
                        InboxThreadSummaryEntity(
                            threadKey = "thread:blank-outbound",
                            threadId = 356L,
                            latestMessageRowId = 906L,
                            latestMessageIsMms = false,
                            senderAddress = "   ",
                            snippet = "Blank sender",
                            timestampEpochMs = 1_765_600_005_000L,
                            latestMessageIsRead = true,
                            subId = 1,
                            mmsDownloadState = "NOT_APPLICABLE",
                            unreadCount = 0,
                            isOtp = false,
                            hasAutoPayNotice = false,
                            category = SmsCategory.PERSONAL.name,
                            updatedAtEpochMs = 1_765_600_005_000L,
                            latestMessageIsOutbound = true,
                            hasOutboundMessage = true,
                        ),
                    ),
                )
            } finally {
                migratedDb.close()
            }

            val reopenedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, v35DbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                val summaryDao = reopenedDb.inboxThreadSummaryDao()
                val byKey = summaryDao.getAll().associateBy { it.threadKey }
                assertNull(byKey["thread:legacy-outbound"]?.hasOutboundMessage)
                assertEquals(true, byKey["thread:replied-then-inbound"]?.hasOutboundMessage)
                assertEquals(false, byKey["thread:replied-then-inbound"]?.latestMessageIsOutbound)
                assertEquals(false, byKey["thread:inbound-only"]?.hasOutboundMessage)

                val expectedOutboundSenders = setOf("+919820144201", "+919820144204")
                assertEquals(
                    expectedOutboundSenders,
                    summaryDao.getOutboundParticipatedSenderAddresses().toSet(),
                )
                assertEquals(
                    expectedOutboundSenders,
                    summaryDao.observeOutboundParticipatedSenderAddresses().first().toSet(),
                )
            } finally {
                reopenedDb.close()
                context.deleteDatabase(v35DbName)
            }
        }
}
