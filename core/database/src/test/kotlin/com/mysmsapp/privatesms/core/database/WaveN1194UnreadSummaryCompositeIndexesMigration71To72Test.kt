package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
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
class WaveN1194UnreadSummaryCompositeIndexesMigration71To72Test {
    private val dbName = "wave_n1194_migration_71_72_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `MIGRATION_71_72 backfills has_unread, replaces indexes, is idempotent, and eliminates temp B-trees`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)
            seedVersion71Database(context, dbName)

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
                assertCompositeIndexesInstalled(sqliteDb)
                assertBackfilledHasUnreadAndPaging(migratedDb.inboxThreadSummaryDao())

                // Re-running MIGRATION_71_72 must be idempotent and preserve all rows and indexes.
                DatabaseMigrations.MIGRATION_71_72.migrate(sqliteDb)
                assertCompositeIndexesInstalled(sqliteDb)
                assertBackfilledHasUnreadAndPaging(migratedDb.inboxThreadSummaryDao())

                assertAllTargetQueryPlansAvoidTempBTree(sqliteDb)
            } finally {
                migratedDb.close()
            }
        }

    @Test
    fun `upsertAll and updateUnreadCount keep has_unread synchronized with unread_count`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val dao = db.inboxThreadSummaryDao()
                // Intentionally pass mismatched hasUnread values (e.g., from .copy(unreadCount = ...)).
                dao.upsertAll(
                    listOf(
                        sampleSummary(
                            threadKey = "thread:mismatch-unread",
                            threadId = 10L,
                            senderAddress = "+15551110010",
                            timestampEpochMs = 1_800_000_010_000L,
                            unreadCount = 3,
                            hasUnread = false,
                        ),
                        sampleSummary(
                            threadKey = "thread:mismatch-read",
                            threadId = 11L,
                            senderAddress = "+15551110011",
                            timestampEpochMs = 1_800_000_011_000L,
                            unreadCount = 0,
                            hasUnread = true,
                        ),
                    ),
                )

                val persisted = dao.getAll().associateBy { it.threadKey }
                assertTrue(persisted.getValue("thread:mismatch-unread").hasUnread)
                assertFalse(persisted.getValue("thread:mismatch-read").hasUnread)
                assertEquals(listOf("thread:mismatch-unread"), dao.getUnreadSummaries().map { it.threadKey })

                // Flip unread -> read and read -> unread via updateUnreadCount.
                dao.updateUnreadCount("thread:mismatch-unread", unreadCount = 0, updatedAtEpochMs = 1_800_000_020_000L)
                dao.updateUnreadCount("thread:mismatch-read", unreadCount = 2, updatedAtEpochMs = 1_800_000_020_000L)

                val updated = dao.getAll().associateBy { it.threadKey }
                assertFalse(updated.getValue("thread:mismatch-unread").hasUnread)
                assertTrue(updated.getValue("thread:mismatch-read").hasUnread)
                assertEquals(listOf("thread:mismatch-read"), dao.getUnreadSummaries().map { it.threadKey })
            } finally {
                db.close()
            }
        }

    @Test
    fun `benchmark compares unread summary and repeat-alert queries before and after v72 composite indexes`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val sqliteDb = db.openHelper.writableDatabase
                val baseTime = 1_800_000_000_000L
                seedBenchmarkSummaries(sqliteDb, baseTime, totalRows = 2_000, unreadRows = 400)

                val iterations = 15
                val v72Page = readStringColumn(sqliteDb, SQL_UNREAD_PAGE, arrayOf(128), "thread_key")
                val v72Keyset =
                    readStringColumn(
                        sqliteDb,
                        SQL_UNREAD_KEYSET,
                        arrayOf(baseTime + 300_000L, baseTime + 300_000L, "thread:0300", 128),
                        "thread_key",
                    )
                val v72Repeat =
                    readIntColumn(sqliteDb, SQL_FIND_BY_THREAD_ID, arrayOf(42L), "unread_count")

                val afterPage = measureQueryMicros(sqliteDb, iterations, SQL_UNREAD_PAGE, arrayOf(128))
                val afterKeyset =
                    measureQueryMicros(
                        sqliteDb,
                        iterations,
                        SQL_UNREAD_KEYSET,
                        arrayOf(baseTime + 300_000L, baseTime + 300_000L, "thread:0300", 128),
                    )
                val afterRepeat =
                    measureQueryMicros(sqliteDb, iterations, SQL_FIND_BY_THREAD_ID, arrayOf(42L))

                // Revert to v71 indexes on the exact same dataset.
                REVERT_TO_V71_INDEX_SQL.forEach(sqliteDb::execSQL)

                val beforeAll = measureQueryMicros(sqliteDb, iterations, SQL_V71_UNREAD_ALL)
                val beforeRepeat =
                    measureQueryMicros(sqliteDb, iterations, SQL_FIND_BY_THREAD_ID, arrayOf(42L))

                assertEquals(128, v72Page.size)
                assertTrue(v72Keyset.isNotEmpty())
                assertEquals(v72Repeat, readIntColumn(sqliteDb, SQL_FIND_BY_THREAD_ID, arrayOf(42L), "unread_count"))

                println(
                    "Room v72 Unread Summary Composite Index Benchmark (2,000 rows / 400 unread, median/p95 us): " +
                        "unread v71All=$beforeAll -> v72Page128=$afterPage v72Keyset128=$afterKeyset | " +
                        "findByThreadId v71=$beforeRepeat -> v72=$afterRepeat",
                )
                assertTrue(afterPage.first >= 0L && afterKeyset.first >= 0L && afterRepeat.first >= 0L)
            } finally {
                db.close()
            }
        }
}

private fun assertCompositeIndexesInstalled(db: SupportSQLiteDatabase) {
    val indices = readIndexNames(db, "inbox_thread_summaries")
    assertFalse("Expected legacy thread_id index dropped: $indices", LEGACY_THREAD_ID_INDEX in indices)
    assertFalse("Expected legacy unread_count index dropped: $indices", LEGACY_UNREAD_INDEX in indices)
    assertTrue("Expected $THREAD_ID_COMPOSITE_INDEX in $indices", THREAD_ID_COMPOSITE_INDEX in indices)
    assertTrue("Expected $HAS_UNREAD_COMPOSITE_INDEX in $indices", HAS_UNREAD_COMPOSITE_INDEX in indices)
}

private suspend fun assertBackfilledHasUnreadAndPaging(dao: InboxThreadSummaryDao) {
    val allByKey = dao.getAll().associateBy { it.threadKey }
    assertTrue(allByKey.getValue("thread:v71:unread-new").hasUnread)
    assertTrue(allByKey.getValue("thread:v71:unread-tie-a").hasUnread)
    assertTrue(allByKey.getValue("thread:v71:unread-tie-b").hasUnread)
    assertTrue(allByKey.getValue("thread:v71:unread-blank").hasUnread)
    assertFalse(allByKey.getValue("thread:v71:read").hasUnread)

    val expectedOrder =
        listOf(
            "thread:v71:unread-new",
            "thread:v71:unread-tie-a",
            "thread:v71:unread-tie-b",
        )
    assertEquals(expectedOrder, dao.getUnreadSummaries().map { it.threadKey })

    // Verify keyset pagination walks ties deterministically by (timestamp_epoch_ms DESC, thread_key ASC).
    val page1 = dao.getUnreadSummaries(limit = 2)
    assertEquals(listOf("thread:v71:unread-new", "thread:v71:unread-tie-a"), page1.map { it.threadKey })

    val cursor = page1.last()
    val page2 =
        dao.getUnreadSummariesBefore(
            beforeTimestampEpochMs = cursor.timestampEpochMs,
            beforeThreadKey = cursor.threadKey,
            limit = 2,
        )
    assertEquals(listOf("thread:v71:unread-tie-b"), page2.map { it.threadKey })
}

private fun assertAllTargetQueryPlansAvoidTempBTree(db: SupportSQLiteDatabase) {
    assertPlanUsesIndexWithoutTempBTree(
        db = db,
        label = "getUnreadSummaries",
        sql = SQL_UNREAD_ALL,
        bindArgs = emptyArray(),
        expectedIndex = HAS_UNREAD_COMPOSITE_INDEX,
    )
    assertPlanUsesIndexWithoutTempBTree(
        db = db,
        label = "getUnreadSummaries(limit)",
        sql = SQL_UNREAD_PAGE,
        bindArgs = arrayOf(128),
        expectedIndex = HAS_UNREAD_COMPOSITE_INDEX,
    )
    assertPlanUsesIndexWithoutTempBTree(
        db = db,
        label = "getUnreadSummariesBefore",
        sql = SQL_UNREAD_KEYSET,
        bindArgs = arrayOf(1_799_000_000_000L, 1_799_000_000_000L, "thread:v71:unread-tie-a", 128),
        expectedIndex = HAS_UNREAD_COMPOSITE_INDEX,
    )
    assertPlanUsesIndexWithoutTempBTree(
        db = db,
        label = "findUnreadStatusByThreadId",
        sql = SQL_FIND_BY_THREAD_ID,
        bindArgs = arrayOf(101L),
        expectedIndex = THREAD_ID_COMPOSITE_INDEX,
    )
    assertPlanUsesIndexWithoutTempBTree(
        db = db,
        label = "hasOutboundParticipationByThreadId",
        sql = SQL_HAS_OUTBOUND_BY_THREAD_ID,
        bindArgs = arrayOf(101L),
        expectedIndex = THREAD_ID_COMPOSITE_INDEX,
    )
}

private fun assertPlanUsesIndexWithoutTempBTree(
    db: SupportSQLiteDatabase,
    label: String,
    sql: String,
    bindArgs: Array<Any>,
    expectedIndex: String,
) {
    val lines = mutableListOf<String>()
    db.query("EXPLAIN QUERY PLAN $sql", bindArgs).use { cursor ->
        val detailIdx = cursor.getColumnIndex("detail")
        while (cursor.moveToNext()) {
            lines += if (detailIdx >= 0) cursor.getString(detailIdx) else cursor.getString(cursor.columnCount - 1)
        }
    }
    val plan = lines.joinToString(" | ")
    assertTrue("Expected $label to use $expectedIndex, got: $plan", plan.contains(expectedIndex, ignoreCase = true))
    assertFalse("Expected no USE TEMP B-TREE for $label, got: $plan", plan.contains("USE TEMP B-TREE", ignoreCase = true))
    assertFalse("Expected no full table scan for $label, got: $plan", plan.contains("SCAN inbox_thread_summaries"))
}

private fun readIndexNames(
    db: SupportSQLiteDatabase,
    tableName: String,
): Set<String> =
    buildSet {
        db.query("PRAGMA index_list(`$tableName`)").use { cursor ->
            val nameIdx = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                if (nameIdx >= 0) add(cursor.getString(nameIdx))
            }
        }
    }

private fun seedVersion71Database(
    context: Context,
    dbName: String,
) {
    val pre72Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 71 }
    val v71Config =
        SupportSQLiteOpenHelper.Configuration
            .builder(context)
            .name(dbName)
            .callback(
                object : SupportSQLiteOpenHelper.Callback(71) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(SEED_APP_METADATA_TABLE_SQL)
                        db.execSQL(SEED_APP_METADATA_INDEX_SQL)
                        pre72Migrations.forEach { it.migrate(db) }
                        db.execSQL(SEED_V71_SUMMARIES_SQL)
                    }

                    override fun onUpgrade(
                        db: SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int,
                    ) = Unit
                },
            ).build()
    FrameworkSQLiteOpenHelperFactory().create(v71Config).use { helper ->
        helper.writableDatabase
    }
}

private fun seedBenchmarkSummaries(
    db: SupportSQLiteDatabase,
    baseTime: Long,
    totalRows: Int,
    unreadRows: Int,
) {
    db.beginTransaction()
    try {
        val stmt = db.compileStatement(INSERT_BENCH_SUMMARY_SQL)
        for (i in 1..totalRows) {
            val isUnread = i <= unreadRows
            val ts = baseTime + (i.toLong() * 1_000L)
            stmt.clearBindings()
            stmt.bindString(1, "thread:${i.toString().padStart(4, '0')}")
            stmt.bindLong(2, (i % 250).toLong() + 1L)
            stmt.bindLong(3, i.toLong() * 10L)
            stmt.bindString(4, "+1555000${i.toString().padStart(4, '0')}")
            stmt.bindString(5, "Snippet #$i")
            stmt.bindLong(6, ts)
            stmt.bindLong(7, if (isUnread) 0L else 1L)
            stmt.bindLong(8, if (isUnread) 2L else 0L)
            stmt.bindLong(9, ts)
            stmt.bindLong(10, if (isUnread) 1L else 0L)
            stmt.executeInsert()
        }
        db.setTransactionSuccessful()
    } finally {
        db.endTransaction()
    }
}

private fun readStringColumn(
    db: SupportSQLiteDatabase,
    sql: String,
    bindArgs: Array<Any>,
    column: String,
): List<String> =
    buildList {
        db.query(sql, bindArgs).use { cursor ->
            val idx = cursor.getColumnIndexOrThrow(column)
            while (cursor.moveToNext()) {
                add(cursor.getString(idx))
            }
        }
    }

private fun readIntColumn(
    db: SupportSQLiteDatabase,
    sql: String,
    bindArgs: Array<Any>,
    column: String,
): List<Int> =
    buildList {
        db.query(sql, bindArgs).use { cursor ->
            val idx = cursor.getColumnIndexOrThrow(column)
            while (cursor.moveToNext()) {
                add(cursor.getInt(idx))
            }
        }
    }

private fun measureQueryMicros(
    db: SupportSQLiteDatabase,
    iterations: Int,
    sql: String,
    bindArgs: Array<Any> = emptyArray(),
): Pair<Long, Long> {
    db.query(sql, bindArgs).use { cursor ->
        while (cursor.moveToNext()) {
            // Warm up query plan cache.
        }
    }
    val samples =
        LongArray(iterations) {
            val start = System.nanoTime()
            db.query(sql, bindArgs).use { cursor ->
                while (cursor.moveToNext()) {
                    // Drain cursor.
                }
            }
            (System.nanoTime() - start) / 1_000L
        }
    samples.sort()
    val median = samples[samples.size / 2]
    val p95 = samples[((samples.size - 1) * 95) / 100]
    return median to p95
}

@Suppress("LongParameterList")
private fun sampleSummary(
    threadKey: String,
    threadId: Long,
    senderAddress: String,
    timestampEpochMs: Long,
    unreadCount: Int,
    hasUnread: Boolean,
): InboxThreadSummaryEntity =
    InboxThreadSummaryEntity(
        threadKey = threadKey,
        threadId = threadId,
        latestMessageRowId = threadId * 10L + 1L,
        latestMessageIsMms = false,
        senderAddress = senderAddress,
        snippet = "Snippet for $threadKey",
        timestampEpochMs = timestampEpochMs,
        latestMessageIsRead = unreadCount == 0,
        subId = 1,
        mmsDownloadState = "NOT_APPLICABLE",
        unreadCount = unreadCount,
        isOtp = false,
        hasAutoPayNotice = false,
        category = "PERSONAL",
        updatedAtEpochMs = timestampEpochMs,
        hasUnread = hasUnread,
    )

private const val LEGACY_THREAD_ID_INDEX = "index_inbox_thread_summaries_thread_id"
private const val LEGACY_UNREAD_INDEX = "index_inbox_thread_summaries_unread_count_timestamp_epoch_ms"
private const val THREAD_ID_COMPOSITE_INDEX = "index_inbox_thread_summaries_thread_id_timestamp_epoch_ms"
private const val HAS_UNREAD_COMPOSITE_INDEX =
    "index_inbox_thread_summaries_has_unread_timestamp_epoch_ms_thread_key"

private const val SQL_UNREAD_ALL =
    "SELECT thread_key, thread_id, latest_message_row_id, latest_message_is_mms, " +
        "sender_address, snippet, timestamp_epoch_ms, unread_count " +
        "FROM inbox_thread_summaries " +
        "WHERE has_unread = 1 AND unread_count > 0 AND TRIM(sender_address) != '' " +
        "ORDER BY timestamp_epoch_ms DESC, thread_key ASC"

private const val SQL_UNREAD_PAGE = "$SQL_UNREAD_ALL LIMIT ?"

private const val SQL_UNREAD_KEYSET =
    "SELECT thread_key, thread_id, latest_message_row_id, latest_message_is_mms, " +
        "sender_address, snippet, timestamp_epoch_ms, unread_count " +
        "FROM inbox_thread_summaries " +
        "WHERE has_unread = 1 AND unread_count > 0 AND TRIM(sender_address) != '' " +
        "AND timestamp_epoch_ms <= ? " +
        "AND (timestamp_epoch_ms < ? OR thread_key > ?) " +
        "ORDER BY timestamp_epoch_ms DESC, thread_key ASC " +
        "LIMIT ?"

private const val SQL_V71_UNREAD_ALL =
    "SELECT thread_key, thread_id, latest_message_row_id, latest_message_is_mms, " +
        "sender_address, snippet, timestamp_epoch_ms, unread_count " +
        "FROM inbox_thread_summaries " +
        "WHERE unread_count > 0 AND TRIM(sender_address) != '' " +
        "ORDER BY +timestamp_epoch_ms DESC"

private const val SQL_FIND_BY_THREAD_ID =
    "SELECT unread_count, latest_message_is_read " +
        "FROM inbox_thread_summaries " +
        "WHERE thread_id = ? " +
        "ORDER BY timestamp_epoch_ms DESC " +
        "LIMIT 1"

private const val SQL_HAS_OUTBOUND_BY_THREAD_ID =
    "SELECT EXISTS(" +
        "SELECT 1 FROM inbox_thread_summaries " +
        "WHERE thread_id = ? AND (has_outbound_message = 1 OR latest_message_is_outbound = 1) " +
        "LIMIT 1)"

private const val INSERT_BENCH_SUMMARY_SQL =
    "INSERT INTO inbox_thread_summaries (" +
        "thread_key, thread_id, latest_message_row_id, latest_message_is_mms, sender_address, " +
        "snippet, timestamp_epoch_ms, latest_message_is_read, sub_id, mms_download_state, " +
        "unread_count, is_otp, has_autopay_notice, category, updated_at_epoch_ms, " +
        "failed_message_count, has_unread" +
        ") VALUES (?, ?, ?, 0, ?, ?, ?, ?, 1, 'NOT_APPLICABLE', ?, 0, 0, 'PERSONAL', ?, 0, ?)"

private val REVERT_TO_V71_INDEX_SQL =
    listOf(
        "DROP INDEX IF EXISTS `$THREAD_ID_COMPOSITE_INDEX`",
        "DROP INDEX IF EXISTS `$HAS_UNREAD_COMPOSITE_INDEX`",
        "CREATE INDEX IF NOT EXISTS `$LEGACY_THREAD_ID_INDEX` " +
            "ON `inbox_thread_summaries` (`thread_id`)",
        "CREATE INDEX IF NOT EXISTS `$LEGACY_UNREAD_INDEX` " +
            "ON `inbox_thread_summaries` (`unread_count`, `timestamp_epoch_ms`)",
    )

private val SEED_APP_METADATA_TABLE_SQL =
    """
    CREATE TABLE IF NOT EXISTS `app_metadata` (
        `metadata_key` TEXT NOT NULL,
        `metadata_value` TEXT NOT NULL,
        `created_at_epoch_millis` INTEGER NOT NULL,
        `updated_at_epoch_millis` INTEGER NOT NULL,
        PRIMARY KEY(`metadata_key`)
    )
    """.trimIndent()

private const val SEED_APP_METADATA_INDEX_SQL =
    "CREATE INDEX IF NOT EXISTS `index_app_metadata_updated_at_epoch_millis` " +
        "ON `app_metadata` (`updated_at_epoch_millis`)"

private val SEED_V71_SUMMARIES_SQL =
    """
    INSERT INTO `inbox_thread_summaries` (
        `thread_key`, `thread_id`, `latest_message_row_id`, `latest_message_is_mms`,
        `sender_address`, `snippet`, `timestamp_epoch_ms`, `latest_message_is_read`,
        `sub_id`, `mms_download_state`, `unread_count`, `is_otp`, `has_autopay_notice`,
        `category`, `updated_at_epoch_ms`, `custom_folder_name`,
        `latest_message_is_outbound`, `has_outbound_message`, `failed_message_count`
    ) VALUES
        (
            'thread:v71:unread-new', 101, 1001, 0, '+15550001001', 'Newest unread',
            1799000010000, 0, 1, 'NOT_APPLICABLE', 2, 0, 0, 'PERSONAL', 1799000010000,
            NULL, 0, 1, 0
        ),
        (
            'thread:v71:unread-tie-b', 102, 1002, 0, '+15550001002', 'Tied unread B',
            1799000000000, 0, 1, 'NOT_APPLICABLE', 1, 0, 0, 'PERSONAL', 1799000000000,
            NULL, 0, 0, 0
        ),
        (
            'thread:v71:unread-tie-a', 103, 1003, 0, '+15550001003', 'Tied unread A',
            1799000000000, 0, 1, 'NOT_APPLICABLE', 4, 0, 0, 'PERSONAL', 1799000000000,
            NULL, 0, 0, 0
        ),
        (
            'thread:v71:unread-blank', 104, 1004, 0, '   ', 'Blank sender unread',
            1799000020000, 0, 1, 'NOT_APPLICABLE', 1, 0, 0, 'PERSONAL', 1799000020000,
            NULL, 0, 0, 0
        ),
        (
            'thread:v71:read', 105, 1005, 0, '+15550001005', 'Read thread',
            1799000030000, 1, 1, 'NOT_APPLICABLE', 0, 0, 0, 'PERSONAL', 1799000030000,
            NULL, 1, 1, 0
        )
    """.trimIndent()
