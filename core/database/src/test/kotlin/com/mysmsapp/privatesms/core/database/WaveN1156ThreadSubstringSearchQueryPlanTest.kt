package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1156ThreadSubstringSearchQueryPlanTest {
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `EXPLAIN QUERY PLAN uses thread composite timestamp index without temp B-tree across variants`() =
        runTest {
            val sqliteDb = db.openHelper.writableDatabase

            // Verify query plans both with empty sqlite_stat1 and after ANALYZE on multi-thread data.
            assertAllVariantsUseCompositeIndexWithoutTempBTree(sqliteDb, phase = "empty_stat1")

            seedMultiThreadData(baseTs = 1_860_000_000_000L)
            sqliteDb.execSQL("ANALYZE")

            assertAllVariantsUseCompositeIndexWithoutTempBTree(sqliteDb, phase = "post_analyze")
        }

    @Test
    fun `thread substring search preserves timestamp DESC and messageMetaId DESC ordering and cursor pagination`() =
        runTest {
            val baseTs = 1_860_100_000_000L
            val threadId = 42L
            val alice = "+15551110001"
            val bob = "+15551110002"

            // Insert out of timestamp order with three rows sharing the exact same timestamp.
            val idOld = seedMessage(threadId, alice, 1L, baseTs + 1_000L, "Receipt #9901 oldest")
            val idNewest = seedMessage(threadId, bob, 2L, baseTs + 5_000L, "Receipt #9901 newest")
            val idTie1 = seedMessage(threadId, alice, 3L, baseTs + 3_000L, "Receipt #9901 tie first")
            val idTie2 = seedMessage(threadId, alice, 4L, baseTs + 3_000L, "Receipt #9901 tie second")
            val idTie3 = seedMessage(threadId, bob, 5L, baseTs + 3_000L, "Receipt #9901 tie third")
            val idMid = seedMessage(threadId, alice, 6L, baseTs + 2_000L, "Receipt #9901 mid")

            val expectedOrder = listOf(idNewest, idTie3, idTie2, idTie1, idMid, idOld)
            val dao = db.boundedMessageQueryDao()
            val pattern = BoundedMessageQueryDao.buildEscapedLikePattern("9901")

            // Full page returns exact (timestamp_millis DESC, message_meta_id DESC) order.
            val fullPage =
                dao.searchProviderBackedFilteredSubstringForThreadIdPage(
                    likePattern = pattern,
                    threadId = threadId,
                    limit = 20,
                )
            assertEquals(expectedOrder, fullPage.map { it.meta.messageMetaId })

            // Paginate by limit = 2 across the tied-timestamp boundary without duplicates or skips.
            assertEquals(expectedOrder, collectAllPagedIds(dao, pattern, threadId, limit = 2))

            // Filtered pagination with sender + date bounds also preserves deterministic tie-breaking.
            val alicePage1 =
                dao.searchProviderBackedFilteredSubstringForThreadIdPage(
                    likePattern = pattern,
                    threadId = threadId,
                    senderNormalizedAddress = alice,
                    minTimestampMillis = baseTs + 2_000L,
                    maxTimestampMillis = baseTs + 4_000L,
                    limit = 2,
                )
            assertEquals(listOf(idTie2, idTie1), alicePage1.map { it.meta.messageMetaId })

            val alicePage2 =
                dao.searchProviderBackedFilteredSubstringForThreadIdPage(
                    likePattern = pattern,
                    threadId = threadId,
                    senderNormalizedAddress = alice,
                    minTimestampMillis = baseTs + 2_000L,
                    maxTimestampMillis = baseTs + 4_000L,
                    cursorTimestampMillis = alicePage1.last().meta.timestampMillis,
                    cursorMessageMetaId = alicePage1.last().meta.messageMetaId,
                    limit = 2,
                )
            assertEquals(listOf(idMid), alicePage2.map { it.meta.messageMetaId })
        }

    private suspend fun collectAllPagedIds(
        dao: BoundedMessageQueryDao,
        likePattern: String,
        threadId: Long,
        limit: Int,
    ): List<Long> {
        val collectedIds = mutableListOf<Long>()
        var cursorTs: Long? = null
        var cursorId = Long.MAX_VALUE
        while (true) {
            val page =
                dao.searchProviderBackedFilteredSubstringForThreadIdPage(
                    likePattern = likePattern,
                    threadId = threadId,
                    cursorTimestampMillis = cursorTs,
                    cursorMessageMetaId = cursorId,
                    limit = limit,
                )
            if (page.isEmpty()) break
            collectedIds += page.map { it.meta.messageMetaId }
            val last = page.last().meta
            cursorTs = last.timestampMillis
            cursorId = last.messageMetaId
        }
        return collectedIds
    }

    private fun assertAllVariantsUseCompositeIndexWithoutTempBTree(
        sqliteDb: SupportSQLiteDatabase,
        phase: String,
    ) {
        val variants =
            listOf(
                PlanVariant(label = "default_substring"),
                PlanVariant(label = "filter_only_null_like", likePattern = "NULL"),
                PlanVariant(
                    label = "cursor_paginated",
                    cursorTimestampMillis = "1860000005000",
                    cursorMessageMetaId = "42",
                ),
                PlanVariant(label = "filtered_outbound", isOutbound = "1"),
                PlanVariant(label = "filtered_sender", senderNormalizedAddress = "'+15551110001'"),
                PlanVariant(
                    label = "filtered_date_range",
                    minTimestampMillis = "1860000001000",
                    maxTimestampMillis = "1860000010000",
                ),
                PlanVariant(
                    label = "filtered_and_cursor_paginated",
                    isOutbound = "0",
                    senderNormalizedAddress = "'+15551110001'",
                    minTimestampMillis = "1860000001000",
                    maxTimestampMillis = "1860000010000",
                    cursorTimestampMillis = "1860000005000",
                    cursorMessageMetaId = "42",
                ),
            )

        for (variant in variants) {
            val plan = explainQueryPlan(sqliteDb, bindPlanSql(variant))
            val planText = plan.joinToString(" | ")
            val contextLabel = "${variant.label} [$phase]"
            assertTrue(
                "Expected $contextLabel to SEARCH message_meta using $THREAD_COMPOSITE_INDEX " +
                    "on (storage_state=? AND thread_id=?), got: $planText",
                plan.any { line ->
                    line.contains("SEARCH", ignoreCase = true) &&
                        line.contains(THREAD_COMPOSITE_INDEX, ignoreCase = true) &&
                        line.contains("storage_state=?", ignoreCase = true) &&
                        line.contains("thread_id=?", ignoreCase = true)
                },
            )
            assertFalse(
                "Expected no USE TEMP B-TREE for $contextLabel, got: $planText",
                plan.any { it.contains("TEMP B-TREE", ignoreCase = true) },
            )
            assertFalse(
                "Expected no full table SCAN on message_meta for $contextLabel, got: $planText",
                plan.any { it.contains("SCAN m", ignoreCase = true) || it.contains("SCAN message_meta", ignoreCase = true) },
            )
        }
    }

    private suspend fun seedMultiThreadData(baseTs: Long) {
        for (t in 1L..5L) {
            for (i in 1..20) {
                val providerId = t * 100L + i
                seedMessage(
                    threadId = if (t == 1L) 42L else t * 10L,
                    address = if (i % 2 == 0) "+15551110001" else "+15551110002",
                    providerId = providerId,
                    timestampMillis = baseTs + i * 1_000L,
                    body = "Sample message $providerId invoice",
                    isOutbound = i % 3 == 0,
                )
            }
        }
    }

    @Suppress("LongParameterList")
    private suspend fun seedMessage(
        threadId: Long,
        address: String,
        providerId: Long,
        timestampMillis: Long,
        body: String,
        isOutbound: Boolean = false,
    ): Long {
        val vaultDao = db.vaultTrashDao()
        val rowId =
            vaultDao.insertMessageMeta(
                MessageMetaEntity(
                    threadId = threadId,
                    address = address,
                    protocol = MessageProtocol.SMS,
                    providerMessageId = providerId,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = timestampMillis,
                    isRead = true,
                    displayTitle = address,
                    previewSummary = body,
                    createdAtMillis = timestampMillis,
                    updatedAtMillis = timestampMillis,
                    isOutbound = isOutbound,
                ),
            )
        vaultDao.upsertFtsEntry(
            MessageSearchFtsEntity(
                rowId = rowId,
                senderAddress = address,
                displayTitle = address,
                searchableBody = body,
            ),
        )
        return rowId
    }

    private fun bindPlanSql(variant: PlanVariant): String =
        BoundedMessageQueryDao.SEARCH_PROVIDER_BACKED_FILTERED_SUBSTRING_FOR_THREAD_ID_PAGE_SQL
            .replace(":threadId", "42")
            .replace(":likePattern", variant.likePattern)
            .replace(":isOutbound", variant.isOutbound)
            .replace(":senderNormalizedAddress", variant.senderNormalizedAddress)
            .replace(":minTimestampMillis", variant.minTimestampMillis)
            .replace(":maxTimestampMillis", variant.maxTimestampMillis)
            .replace(":cursorTimestampMillis", variant.cursorTimestampMillis)
            .replace(":cursorMessageMetaId", variant.cursorMessageMetaId)
            .replace(":limit", "50")

    private fun explainQueryPlan(
        sqliteDb: SupportSQLiteDatabase,
        sql: String,
    ): List<String> {
        val details = mutableListOf<String>()
        sqliteDb.query(SimpleSQLiteQuery("EXPLAIN QUERY PLAN $sql")).use { cursor ->
            val detailIndex = cursor.getColumnIndexOrThrow("detail")
            while (cursor.moveToNext()) {
                details += cursor.getString(detailIndex)
            }
        }
        return details
    }

    private data class PlanVariant(
        val label: String,
        val likePattern: String = "'%invoice%'",
        val isOutbound: String = "NULL",
        val senderNormalizedAddress: String = "NULL",
        val minTimestampMillis: String = "NULL",
        val maxTimestampMillis: String = "NULL",
        val cursorTimestampMillis: String = "NULL",
        val cursorMessageMetaId: String = Long.MAX_VALUE.toString(),
    )

    companion object {
        private const val THREAD_COMPOSITE_INDEX = "index_message_meta_storage_state_thread_id_timestamp_millis"
    }
}
