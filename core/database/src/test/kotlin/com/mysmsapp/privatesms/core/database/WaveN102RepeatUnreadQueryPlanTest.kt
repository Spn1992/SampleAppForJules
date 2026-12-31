package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN102RepeatUnreadQueryPlanTest {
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
    fun `EXPLAIN QUERY PLAN confirms findUnreadStatusByThreadId uses index_inbox_thread_summaries_thread_id_timestamp_epoch_ms`() =
        runBlocking {
            val dao = db.inboxThreadSummaryDao()
            dao.upsertInChunks(
                (1..200).map { i ->
                    sampleSummary(
                        threadKey = "thread:$i",
                        threadId = i.toLong(),
                        senderAddress = "+1555000${i.toString().padStart(4, '0')}",
                        timestampEpochMs = 1_760_000_000_000L + i * 1_000L,
                        unreadCount = if (i % 5 == 0) 1 else 0,
                        latestMessageIsRead = i % 5 != 0,
                    )
                },
            )

            val plan =
                queryPlanFor(
                    sqliteDb = db.openHelper.writableDatabase,
                    sql =
                        "SELECT unread_count, latest_message_is_read " +
                            "FROM inbox_thread_summaries " +
                            "WHERE thread_id = 42 " +
                            "ORDER BY timestamp_epoch_ms DESC " +
                            "LIMIT 1",
                )
            assertTrue(
                "Expected index_inbox_thread_summaries_thread_id_timestamp_epoch_ms in query plan, got: $plan",
                plan.contains("index_inbox_thread_summaries_thread_id_timestamp_epoch_ms"),
            )
            assertFalse(
                "Must not use TEMP B-TREE for ORDER BY, got: $plan",
                plan.contains("USE TEMP B-TREE", ignoreCase = true),
            )
            assertFalse(
                "Must not full-scan inbox_thread_summaries, got: $plan",
                plan.contains("SCAN inbox_thread_summaries"),
            )
        }

    @Test
    fun `targeted unread status queries return latest projection by threadId and case-insensitive senderAddress`() =
        runBlocking {
            val dao = db.inboxThreadSummaryDao()
            dao.upsertAll(
                listOf(
                    sampleSummary(
                        threadKey = "thread:42:old",
                        threadId = 42L,
                        senderAddress = "Alert-Bank@Example.com",
                        timestampEpochMs = 1_000L,
                        unreadCount = 0,
                        latestMessageIsRead = true,
                    ),
                    sampleSummary(
                        threadKey = "thread:42:new",
                        threadId = 42L,
                        senderAddress = "Alert-Bank@Example.com",
                        timestampEpochMs = 2_000L,
                        unreadCount = 3,
                        latestMessageIsRead = false,
                    ),
                    sampleSummary(
                        threadKey = "sender:mixed:old",
                        threadId = 0L,
                        senderAddress = "MixedCaseSender",
                        timestampEpochMs = 3_000L,
                        unreadCount = 2,
                        latestMessageIsRead = false,
                    ),
                    sampleSummary(
                        threadKey = "sender:mixed:new",
                        threadId = 0L,
                        senderAddress = "mixedcasesender",
                        timestampEpochMs = 4_000L,
                        unreadCount = 0,
                        latestMessageIsRead = true,
                    ),
                ),
            )

            val byThread = dao.findUnreadStatusByThreadId(42L)
            assertEquals(ThreadUnreadStatusProjection(unreadCount = 3, latestMessageIsRead = false), byThread)
            assertNull(dao.findUnreadStatusByThreadId(999_999L))

            val bySenderUpper = dao.findUnreadStatusBySenderAddress("MIXEDCASESENDER")
            assertEquals(ThreadUnreadStatusProjection(unreadCount = 0, latestMessageIsRead = true), bySenderUpper)

            val bySenderLower = dao.findUnreadStatusBySenderAddress("alert-bank@example.com")
            assertEquals(ThreadUnreadStatusProjection(unreadCount = 3, latestMessageIsRead = false), bySenderLower)

            assertNull(dao.findUnreadStatusBySenderAddress("unknown-sender"))
        }

    @Test
    fun `InboxThreadSummaryDao default fallback methods preserve test fake compatibility`() =
        runBlocking {
            val rows =
                listOf(
                    sampleSummary(
                        threadKey = "thread:7:old",
                        threadId = 7L,
                        senderAddress = "Alice@Example.com",
                        timestampEpochMs = 1_000L,
                        unreadCount = 0,
                        latestMessageIsRead = true,
                    ),
                    sampleSummary(
                        threadKey = "thread:7:new",
                        threadId = 7L,
                        senderAddress = "Alice@Example.com",
                        timestampEpochMs = 5_000L,
                        unreadCount = 1,
                        latestMessageIsRead = false,
                    ),
                )
            val fakeDao =
                object : InboxThreadSummaryDao {
                    override suspend fun getAll(): List<InboxThreadSummaryEntity> = rows

                    override suspend fun countAll(): Int = rows.size

                    override suspend fun upsertAll(summaries: List<InboxThreadSummaryEntity>) = Unit

                    override suspend fun updateUnreadCount(
                        threadKey: String,
                        unreadCount: Int,
                        updatedAtEpochMs: Long,
                    ) = Unit

                    override suspend fun clearAll() = Unit
                }

            assertEquals(
                ThreadUnreadStatusProjection(unreadCount = 1, latestMessageIsRead = false),
                fakeDao.findUnreadStatusByThreadId(7L),
            )
            assertEquals(
                ThreadUnreadStatusProjection(unreadCount = 1, latestMessageIsRead = false),
                fakeDao.findUnreadStatusBySenderAddress("  alice@example.com  "),
            )
            assertNull(fakeDao.findUnreadStatusBySenderAddress("   "))
            assertNull(fakeDao.findUnreadStatusByThreadId(88L))
        }

    @Test
    @Suppress("LongMethod")
    fun `before-and-after benchmark at 2000 thread summaries verifies indexed lookup beats getAll and never calls getAll`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val sqlCount = AtomicInteger(0)
            val dmlPrefixes = listOf("SELECT", "INSERT", "UPDATE", "DELETE")
            val countingDb =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .setQueryCallback(
                        { sql, _ ->
                            val normalized = sql.trim().uppercase()
                            if (dmlPrefixes.any { normalized.startsWith(it) }) {
                                sqlCount.incrementAndGet()
                            }
                        },
                        Runnable::run,
                    ).build()
            try {
                val baseTime = 1_760_000_000_000L
                val seededSummaries =
                    (1..2_000).map { i ->
                        sampleSummary(
                            threadKey = "thread:$i",
                            threadId = i.toLong(),
                            senderAddress = "+1555100${i.toString().padStart(4, '0')}",
                            timestampEpochMs = baseTime + i * 1_000L,
                            unreadCount = if (i == 1_337) 2 else 0,
                            latestMessageIsRead = i != 1_337,
                        )
                    }
                val realDao = countingDb.inboxThreadSummaryDao()
                realDao.upsertInChunks(seededSummaries)

                val noGetAllDao =
                    object : InboxThreadSummaryDao by realDao {
                        override suspend fun getAll(): List<InboxThreadSummaryEntity> =
                            throw AssertionError("Post-fix repeat unread check must not call inboxThreadSummaryDao.getAll()")

                        override suspend fun findUnreadStatusByThreadId(threadId: Long): ThreadUnreadStatusProjection? =
                            realDao.findUnreadStatusByThreadId(threadId)

                        override suspend fun findUnreadStatusBySenderAddress(senderAddress: String): ThreadUnreadStatusProjection? =
                            realDao.findUnreadStatusBySenderAddress(senderAddress)
                    }

                val targetThreadId = 1_337L
                val iterations = 25

                // Warm up both paths.
                assertNotNull(realDao.getAll().firstOrNull { it.threadId == targetThreadId })
                assertNotNull(noGetAllDao.findUnreadStatusByThreadId(targetThreadId))

                // Baseline: getAll() full-table scan.
                sqlCount.set(0)
                val baselineStartNanos = System.nanoTime()
                repeat(iterations) {
                    val match = realDao.getAll().firstOrNull { it.threadId == targetThreadId }
                    assertNotNull(match)
                    assertTrue(match!!.unreadCount > 0 || !match.latestMessageIsRead)
                }
                val baselineElapsedNanos = System.nanoTime() - baselineStartNanos
                val baselineQueries = sqlCount.get()

                // Post-fix: indexed 2-column projection lookup without getAll().
                sqlCount.set(0)
                val optimizedStartNanos = System.nanoTime()
                repeat(iterations) {
                    val projection = noGetAllDao.findUnreadStatusByThreadId(targetThreadId)
                    assertNotNull(projection)
                    assertTrue(projection!!.unreadCount > 0 || !projection.latestMessageIsRead)
                }
                val optimizedElapsedNanos = System.nanoTime() - optimizedStartNanos
                val optimizedQueries = sqlCount.get()

                assertEquals("Expected 1 SQL query per baseline iteration", iterations, baselineQueries)
                assertEquals("Expected 1 SQL query per optimized iteration", iterations, optimizedQueries)
                assertTrue(
                    "Expected indexed findUnreadStatusByThreadId (${optimizedElapsedNanos}ns) to be faster than " +
                        "getAll() scan (${baselineElapsedNanos}ns) across 2,000 rows",
                    optimizedElapsedNanos < baselineElapsedNanos,
                )
            } finally {
                countingDb.close()
            }
        }

    private fun queryPlanFor(
        sqliteDb: SupportSQLiteDatabase,
        sql: String,
    ): String {
        val lines = mutableListOf<String>()
        sqliteDb.query("EXPLAIN QUERY PLAN $sql").use { cursor ->
            while (cursor.moveToNext()) {
                val detailIndex = cursor.getColumnIndex("detail")
                val detail =
                    if (detailIndex >= 0) {
                        cursor.getString(detailIndex)
                    } else {
                        cursor.getString(cursor.columnCount - 1)
                    }
                lines += detail.orEmpty()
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
    ): InboxThreadSummaryEntity =
        InboxThreadSummaryEntity(
            threadKey = threadKey,
            threadId = threadId,
            latestMessageRowId = threadId * 10L + 1L,
            latestMessageIsMms = false,
            senderAddress = senderAddress,
            snippet = "Sample message snippet for $threadKey",
            timestampEpochMs = timestampEpochMs,
            latestMessageIsRead = latestMessageIsRead,
            subId = 1,
            mmsDownloadState = "DOWNLOADED",
            unreadCount = unreadCount,
            isOtp = false,
            hasAutoPayNotice = false,
            category = "PERSONAL",
            updatedAtEpochMs = timestampEpochMs,
        )
}
