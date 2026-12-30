package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class InboxThreadSummaryIndexesMigration41To42Test {
    private val migrationDbName = "inbox_thread_summary_indexes_migration_41_42_test.db"
    private lateinit var inMemoryDb: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        inMemoryDb = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        inMemoryDb.close()
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(migrationDbName)
    }

    @Test
    fun `MIGRATION_41_42 upgrades seeded v41 database with zero row loss, is idempotent, and creates all 9 indexes`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(migrationDbName)

            val baseTs = 1_820_000_000_000L
            seedVersion41Database(context, baseTs)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, migrationDbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                val sqliteDb = migratedDb.openHelper.writableDatabase
                assertMigratedV42RowsAndIndexes(migratedDb, sqliteDb, baseTs)

                // Verify idempotency: running MIGRATION_41_42 a second time preserves all rows and indexes.
                DatabaseMigrations.MIGRATION_41_42.migrate(sqliteDb)
                assertMigratedV42RowsAndIndexes(migratedDb, sqliteDb, baseTs)
            } finally {
                migratedDb.close()
            }
        }

    @Test
    fun `EXPLAIN QUERY PLAN confirms indexed SEARCH plans before and after ANALYZE for all target queries`() =
        runBlocking {
            val baseTs = 1_821_000_000_000L
            val dao = inMemoryDb.inboxThreadSummaryDao()
            val rows =
                (1..500).map { i ->
                    sampleSummary(
                        threadKey = "thread:$i",
                        threadId = i.toLong(),
                        senderAddress = if (i == 42) "Alert-Bank@Example.com" else "+1555200${i.toString().padStart(4, '0')}",
                        timestampEpochMs = baseTs + i * 1_000L,
                        unreadCount = if (i <= 10) 2 else 0,
                        latestMessageIsRead = i > 10,
                        hasOutboundMessage = if (i in 1..20) true else false,
                        latestMessageIsOutbound = if (i in 15..40) true else false,
                    )
                }
            dao.upsertInChunks(rows)

            val sqliteDb = inMemoryDb.openHelper.writableDatabase
            assertAllTargetQueryPlansIndexed(sqliteDb, phase = "before ANALYZE")
            sqliteDb.execSQL("ANALYZE")
            assertAllTargetQueryPlansIndexed(sqliteDb, phase = "after ANALYZE")
        }

    @Test
    fun `DAO queries preserve case-insensitive matching, blank-sender filtering, ordering, and reactive updates`() =
        runTest {
            val dao = inMemoryDb.inboxThreadSummaryDao()
            val baseTs = 1_822_000_000_000L
            dao.upsertAll(buildFunctionalParityFixture(baseTs))

            val unread = dao.getUnreadSummaries()
            assertEquals(listOf("thread:unread-newer", "thread:unread-older"), unread.map { it.threadKey })

            assertEquals(
                ThreadUnreadStatusProjection(unreadCount = 4, latestMessageIsRead = false),
                dao.findUnreadStatusBySenderAddress("MIXEDSENDER@EXAMPLE.COM"),
            )
            assertTrue(dao.hasOutboundParticipationBySenderAddress("MIXEDSENDER@EXAMPLE.COM"))
            assertTrue(dao.hasOutboundParticipationBySenderAddress("+15550004444"))
            assertFalse(dao.hasOutboundParticipationBySenderAddress("+15559999999"))

            val initialOutbound = dao.getOutboundParticipatedSenderAddresses().map { it.lowercase() }.toSet()
            assertEquals(setOf("mixedsender@example.com", "+15550004444"), initialOutbound)
            assertEquals(
                initialOutbound,
                dao
                    .observeOutboundParticipatedSenderAddresses()
                    .first()
                    .map { it.lowercase() }
                    .toSet(),
            )

            dao.upsertAll(
                listOf(
                    sampleSummary(
                        threadKey = "thread:new-outbound",
                        threadId = 5L,
                        senderAddress = "+15550005555",
                        timestampEpochMs = baseTs + 5_000L,
                        unreadCount = 0,
                        latestMessageIsRead = true,
                        hasOutboundMessage = true,
                        latestMessageIsOutbound = true,
                    ),
                ),
            )
            val updatedOutbound =
                dao
                    .observeOutboundParticipatedSenderAddresses()
                    .first()
                    .map { it.lowercase() }
                    .toSet()
            assertEquals(setOf("mixedsender@example.com", "+15550004444", "+15550005555"), updatedOutbound)
        }

    @Test
    fun `5000-row benchmark verifies indexed execution and latency improvement over getAll baseline`() =
        runBlocking {
            val baseTs = 1_823_000_000_000L
            val dao = inMemoryDb.inboxThreadSummaryDao()
            dao.upsertInChunks(buildBenchmarkFixture(baseTs))

            val sqliteDb = inMemoryDb.openHelper.writableDatabase
            sqliteDb.execSQL("ANALYZE")
            assertAllTargetQueryPlansIndexed(sqliteDb, phase = "5000-row ANALYZE")

            val targetSender = "+15553000015"
            assertEquals(20, dao.getUnreadSummaries().size)
            assertNotNull(dao.findUnreadStatusBySenderAddress(targetSender.uppercase()))
            assertTrue(dao.hasOutboundParticipationBySenderAddress(targetSender))
            assertEquals(200, dao.getOutboundParticipatedSenderAddresses().size)

            val iterations = 15
            val baselineNanos =
                measureAverageNanos(iterations) {
                    val all = dao.getAll()
                    assertEquals(20, all.count { it.unreadCount > 0 && it.senderAddress.isNotBlank() })
                }
            val unreadIndexedNanos = measureAverageNanos(iterations) { assertEquals(20, dao.getUnreadSummaries().size) }
            val senderStatusIndexedNanos =
                measureAverageNanos(iterations) { assertNotNull(dao.findUnreadStatusBySenderAddress(targetSender)) }
            val outboundExistsIndexedNanos =
                measureAverageNanos(iterations) { assertTrue(dao.hasOutboundParticipationBySenderAddress(targetSender)) }
            val outboundListIndexedNanos =
                measureAverageNanos(iterations) { assertEquals(200, dao.getOutboundParticipatedSenderAddresses().size) }

            assertTrue(
                "Expected indexed getUnreadSummaries (${unreadIndexedNanos}ns) < baseline (${baselineNanos}ns)",
                unreadIndexedNanos < baselineNanos,
            )
            assertTrue(
                "Expected indexed findUnreadStatusBySenderAddress (${senderStatusIndexedNanos}ns) < baseline (${baselineNanos}ns)",
                senderStatusIndexedNanos < baselineNanos,
            )
            assertTrue(
                "Expected indexed hasOutboundParticipationBySenderAddress (${outboundExistsIndexedNanos}ns) < baseline (${baselineNanos}ns)",
                outboundExistsIndexedNanos < baselineNanos,
            )
            assertTrue(
                "Expected indexed getOutboundParticipatedSenderAddresses (${outboundListIndexedNanos}ns) < baseline (${baselineNanos}ns)",
                outboundListIndexedNanos < baselineNanos,
            )
        }

    private fun buildFunctionalParityFixture(baseTs: Long): List<InboxThreadSummaryEntity> =
        listOf(
            sampleSummary(
                threadKey = "thread:unread-older",
                threadId = 1L,
                senderAddress = "MixedSender@Example.com",
                timestampEpochMs = baseTs + 1_000L,
                unreadCount = 1,
                latestMessageIsRead = false,
                hasOutboundMessage = true,
                latestMessageIsOutbound = false,
            ),
            sampleSummary(
                threadKey = "thread:unread-newer",
                threadId = 2L,
                senderAddress = "mixedsender@example.com",
                timestampEpochMs = baseTs + 2_000L,
                unreadCount = 4,
                latestMessageIsRead = false,
                hasOutboundMessage = false,
                latestMessageIsOutbound = false,
            ),
            sampleSummary(
                threadKey = "thread:blank-unread",
                threadId = 3L,
                senderAddress = "   ",
                timestampEpochMs = baseTs + 3_000L,
                unreadCount = 3,
                latestMessageIsRead = false,
                hasOutboundMessage = true,
                latestMessageIsOutbound = true,
            ),
            sampleSummary(
                threadKey = "thread:legacy-outbound",
                threadId = 4L,
                senderAddress = "+15550004444",
                timestampEpochMs = baseTs + 4_000L,
                unreadCount = 0,
                latestMessageIsRead = true,
                hasOutboundMessage = null,
                latestMessageIsOutbound = true,
            ),
        )

    private fun buildBenchmarkFixture(baseTs: Long): List<InboxThreadSummaryEntity> =
        (1..5_000).map { i ->
            val isUnread = i <= 20
            sampleSummary(
                threadKey = "thread:$i",
                threadId = i.toLong(),
                senderAddress = "+1555300${i.toString().padStart(4, '0')}",
                timestampEpochMs = baseTs + i * 1_000L,
                unreadCount = if (isUnread) (i % 3) + 1 else 0,
                latestMessageIsRead = !isUnread,
                hasOutboundMessage = i in 1..120,
                latestMessageIsOutbound = i in 101..200,
            )
        }

    private suspend fun assertMigratedV42RowsAndIndexes(
        db: PrivateSmsDatabase,
        sqliteDb: SupportSQLiteDatabase,
        baseTs: Long,
    ) {
        val rows = db.inboxThreadSummaryDao().getAll()
        assertEquals(3, rows.size)
        val byKey = rows.associateBy { it.threadKey }

        val row1 = byKey.getValue("thread:1")
        assertEquals(101L, row1.threadId)
        assertEquals(1001L, row1.latestMessageRowId)
        assertFalse(row1.latestMessageIsMms)
        assertEquals("Alert-Bank@Example.com", row1.senderAddress)
        assertEquals("OTP 123456", row1.snippet)
        assertEquals(baseTs + 1_000L, row1.timestampEpochMs)
        assertFalse(row1.latestMessageIsRead)
        assertEquals(2, row1.subId)
        assertEquals("NOT_APPLICABLE", row1.mmsDownloadState)
        assertEquals(2, row1.unreadCount)
        assertTrue(row1.isOtp)
        assertTrue(row1.hasAutoPayNotice)
        assertEquals("TRANSACTIONS", row1.category)
        assertEquals(baseTs + 1_500L, row1.updatedAtEpochMs)
        assertEquals("Banking", row1.customFolderName)
        assertEquals(false, row1.latestMessageIsOutbound)
        assertEquals(true, row1.hasOutboundMessage)

        val row2 = byKey.getValue("thread:2")
        assertEquals("alert-bank@example.com", row2.senderAddress)
        assertTrue(row2.latestMessageIsMms)
        assertEquals(true, row2.latestMessageIsOutbound)
        assertEquals(null, row2.hasOutboundMessage)

        val row3 = byKey.getValue("thread:3")
        assertEquals("   ", row3.senderAddress)
        assertEquals(null, row3.customFolderName)
        assertEquals(null, row3.latestMessageIsOutbound)
        assertEquals(false, row3.hasOutboundMessage)

        val indexNames = readIndexNames(sqliteDb, "inbox_thread_summaries")
        for (expectedIndex in EXPECTED_V42_INDEXES) {
            assertTrue(
                "Expected index $expectedIndex in PRAGMA index_list('inbox_thread_summaries'), found: $indexNames",
                expectedIndex in indexNames,
            )
        }
    }

    private fun assertAllTargetQueryPlansIndexed(
        sqliteDb: SupportSQLiteDatabase,
        phase: String,
    ) {
        val unreadPlan = explainQueryPlan(sqliteDb, UNREAD_SUMMARIES_SQL)
        assertTrue(
            "[$phase] getUnreadSummaries must use has_unread composite index, got:\n$unreadPlan",
            unreadPlan.contains(
                "SEARCH inbox_thread_summaries USING INDEX " +
                    "index_inbox_thread_summaries_has_unread_timestamp_epoch_ms_thread_key (has_unread=?)",
            ),
        )
        assertFalse(
            "[$phase] getUnreadSummaries must not temp-sort, got:\n$unreadPlan",
            unreadPlan.contains("USE TEMP B-TREE", ignoreCase = true),
        )
        assertNoFullTableOrTimestampScan(unreadPlan, "getUnreadSummaries", phase)

        val senderStatusPlan = explainQueryPlan(sqliteDb, FIND_UNREAD_STATUS_BY_SENDER_SQL)
        assertTrue(
            "[$phase] findUnreadStatusBySenderAddress must seek sender_address index, got:\n$senderStatusPlan",
            senderStatusPlan.contains(
                "SEARCH inbox_thread_summaries USING INDEX " +
                    "index_inbox_thread_summaries_sender_address_timestamp_epoch_ms (sender_address=?)",
            ),
        )
        assertNoFullTableOrTimestampScan(senderStatusPlan, "findUnreadStatusBySenderAddress", phase)

        val outboundExistsPlan = explainQueryPlan(sqliteDb, HAS_OUTBOUND_BY_SENDER_SQL)
        assertTrue(
            "[$phase] hasOutboundParticipationBySenderAddress must seek sender_address index, got:\n$outboundExistsPlan",
            outboundExistsPlan.contains(
                "SEARCH inbox_thread_summaries USING INDEX " +
                    "index_inbox_thread_summaries_sender_address_timestamp_epoch_ms (sender_address=?)",
            ),
        )
        assertNoFullTableOrTimestampScan(outboundExistsPlan, "hasOutboundParticipationBySenderAddress", phase)

        val outboundSendersPlan = explainQueryPlan(sqliteDb, OUTBOUND_PARTICIPATED_SENDERS_SQL)
        assertTrue(
            "[$phase] outbound sender UNION must use covering index on has_outbound_message, got:\n$outboundSendersPlan",
            outboundSendersPlan.contains(
                "SEARCH inbox_thread_summaries USING COVERING INDEX " +
                    "index_inbox_thread_summaries_has_outbound_message_sender_address (has_outbound_message=?)",
            ),
        )
        assertTrue(
            "[$phase] outbound sender UNION must use covering index on latest_message_is_outbound, got:\n$outboundSendersPlan",
            outboundSendersPlan.contains(
                "SEARCH inbox_thread_summaries USING COVERING INDEX " +
                    "index_inbox_thread_summaries_latest_message_is_outbound_sender_address (latest_message_is_outbound=?)",
            ),
        )
        assertNoFullTableOrTimestampScan(outboundSendersPlan, "getOutboundParticipatedSenderAddresses", phase)
    }

    private fun assertNoFullTableOrTimestampScan(
        plan: String,
        queryName: String,
        phase: String,
    ) {
        assertFalse(
            "[$phase] $queryName must not full-scan inbox_thread_summaries, got:\n$plan",
            plan.contains("SCAN inbox_thread_summaries"),
        )
        assertFalse(
            "[$phase] $queryName must not scan index_inbox_thread_summaries_timestamp_epoch_ms, got:\n$plan",
            plan.contains("index_inbox_thread_summaries_timestamp_epoch_ms"),
        )
    }

    private fun seedVersion41Database(
        context: Context,
        baseTs: Long,
    ) {
        val pre42Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 41 }
        val v41Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(migrationDbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(41) {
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
                            pre42Migrations.forEach { it.migrate(db) }
                            db.execSQL(
                                """
                                INSERT INTO `inbox_thread_summaries` (
                                    `thread_key`, `thread_id`, `latest_message_row_id`, `latest_message_is_mms`,
                                    `sender_address`, `snippet`, `timestamp_epoch_ms`, `latest_message_is_read`,
                                    `sub_id`, `mms_download_state`, `unread_count`, `is_otp`,
                                    `has_autopay_notice`, `category`, `updated_at_epoch_ms`,
                                    `custom_folder_name`, `latest_message_is_outbound`, `has_outbound_message`
                                ) VALUES
                                    ('thread:1', 101, 1001, 0, 'Alert-Bank@Example.com', 'OTP 123456', ?, 0, 2, 'NOT_APPLICABLE', 2, 1, 1, 'TRANSACTIONS', ?, 'Banking', 0, 1),
                                    ('thread:2', 102, 1002, 1, 'alert-bank@example.com', 'MMS Photo', ?, 1, 1, 'DOWNLOADED', 0, 0, 0, 'PERSONAL', ?, NULL, 1, NULL),
                                    ('thread:3', 103, 1003, 0, '   ', 'Blank sender', ?, 0, 1, 'NOT_APPLICABLE', 1, 0, 0, 'PERSONAL', ?, NULL, NULL, 0)
                                """.trimIndent(),
                                arrayOf<Any>(
                                    baseTs + 1_000L,
                                    baseTs + 1_500L,
                                    baseTs + 2_000L,
                                    baseTs + 2_500L,
                                    baseTs + 3_000L,
                                    baseTs + 3_500L,
                                ),
                            )
                        }

                        override fun onUpgrade(
                            db: SupportSQLiteDatabase,
                            oldVersion: Int,
                            newVersion: Int,
                        ) = Unit
                    },
                ).build()
        FrameworkSQLiteOpenHelperFactory().create(v41Config).use { helper ->
            helper.writableDatabase.version
        }
    }

    private suspend fun measureAverageNanos(
        iterations: Int,
        block: suspend () -> Unit,
    ): Long {
        block()
        val start = System.nanoTime()
        repeat(iterations) { block() }
        return (System.nanoTime() - start) / iterations
    }

    private fun readIndexNames(
        db: SupportSQLiteDatabase,
        tableName: String,
    ): Set<String> {
        val names = mutableSetOf<String>()
        db.query("PRAGMA index_list(`$tableName`)").use { cursor ->
            val nameIdx = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                if (nameIdx >= 0) names += cursor.getString(nameIdx)
            }
        }
        return names
    }

    private fun explainQueryPlan(
        db: SupportSQLiteDatabase,
        sql: String,
    ): String {
        val lines = mutableListOf<String>()
        db.query("EXPLAIN QUERY PLAN $sql").use { cursor ->
            val detailIdx = cursor.getColumnIndexOrThrow("detail")
            while (cursor.moveToNext()) {
                lines +=
                    cursor
                        .getString(detailIdx)
                        .replace("SEARCH TABLE ", "SEARCH ")
                        .replace("SCAN TABLE ", "SCAN ")
            }
        }
        return lines.joinToString("\n")
    }

    @Suppress("LongParameterList")
    private fun sampleSummary(
        threadKey: String,
        threadId: Long,
        senderAddress: String,
        timestampEpochMs: Long,
        unreadCount: Int,
        latestMessageIsRead: Boolean,
        hasOutboundMessage: Boolean?,
        latestMessageIsOutbound: Boolean?,
    ): InboxThreadSummaryEntity =
        InboxThreadSummaryEntity(
            threadKey = threadKey,
            threadId = threadId,
            latestMessageRowId = threadId * 10L + 1L,
            latestMessageIsMms = false,
            senderAddress = senderAddress,
            snippet = "Snippet for $threadKey",
            timestampEpochMs = timestampEpochMs,
            latestMessageIsRead = latestMessageIsRead,
            subId = 1,
            mmsDownloadState = "NOT_APPLICABLE",
            unreadCount = unreadCount,
            isOtp = false,
            hasAutoPayNotice = false,
            category = "PERSONAL",
            updatedAtEpochMs = timestampEpochMs,
            latestMessageIsOutbound = latestMessageIsOutbound,
            hasOutboundMessage = hasOutboundMessage,
        )

    private companion object {
        val EXPECTED_V42_INDEXES =
            listOf(
                "index_inbox_thread_summaries_thread_id_timestamp_epoch_ms",
                "index_inbox_thread_summaries_timestamp_epoch_ms",
                "index_inbox_thread_summaries_timestamp_epoch_ms_thread_key",
                "index_inbox_thread_summaries_category",
                "index_inbox_thread_summaries_custom_folder_name",
                "index_inbox_thread_summaries_has_unread_timestamp_epoch_ms_thread_key",
                "index_inbox_thread_summaries_sender_address_timestamp_epoch_ms",
                "index_inbox_thread_summaries_has_outbound_message_sender_address",
                "index_inbox_thread_summaries_latest_message_is_outbound_sender_address",
            )

        const val UNREAD_SUMMARIES_SQL =
            "SELECT thread_key, thread_id, latest_message_row_id, latest_message_is_mms, " +
                "sender_address, snippet, timestamp_epoch_ms, unread_count " +
                "FROM inbox_thread_summaries " +
                "WHERE has_unread = 1 AND unread_count > 0 AND TRIM(sender_address) != '' " +
                "ORDER BY timestamp_epoch_ms DESC, thread_key ASC"

        const val FIND_UNREAD_STATUS_BY_SENDER_SQL =
            "SELECT unread_count, latest_message_is_read " +
                "FROM inbox_thread_summaries " +
                "WHERE sender_address = 'alert-bank@example.com' COLLATE NOCASE " +
                "ORDER BY timestamp_epoch_ms DESC LIMIT 1"

        const val HAS_OUTBOUND_BY_SENDER_SQL =
            "SELECT EXISTS(" +
                "SELECT 1 FROM inbox_thread_summaries " +
                "WHERE sender_address = 'alert-bank@example.com' COLLATE NOCASE " +
                "AND (has_outbound_message = 1 OR latest_message_is_outbound = 1) LIMIT 1)"

        const val OUTBOUND_PARTICIPATED_SENDERS_SQL =
            "SELECT sender_address FROM inbox_thread_summaries " +
                "WHERE has_outbound_message = 1 AND TRIM(sender_address) != '' " +
                "UNION " +
                "SELECT sender_address FROM inbox_thread_summaries " +
                "WHERE latest_message_is_outbound = 1 AND TRIM(sender_address) != ''"
    }
}
