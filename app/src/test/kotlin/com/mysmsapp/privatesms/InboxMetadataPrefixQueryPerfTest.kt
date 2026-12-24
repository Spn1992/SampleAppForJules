package com.mysmsapp.privatesms

import android.content.Context
import android.os.Build
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.computeMetadataPrefixUpperBound
import com.mysmsapp.privatesms.feature.inbox.normalizeCustomGroupName
import kotlinx.coroutines.runBlocking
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
class InboxMetadataPrefixQueryPerfTest {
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
    fun explainQueryPlan_verifiesPrimaryKeySearchForAllInboxMetadataPrefixes() {
        val sqliteDb = db.openHelper.readableDatabase

        val prefixes = listOf("reply_draft:", "group_custom_name:", "custom_group_name:")
        for (prefix in prefixes) {
            val upperBound = computeMetadataPrefixUpperBound(prefix)
            val indexedPlan =
                queryPlanLines(
                    sqliteDb = sqliteDb,
                    sql =
                        "SELECT * FROM app_metadata " +
                            "WHERE metadata_key >= ? AND metadata_key < ? " +
                            "ORDER BY metadata_key ASC",
                    bindArgs = arrayOf(prefix, upperBound),
                )
            assertTrue(
                "Expected primary-key SEARCH app_metadata for prefix '$prefix', got:\n${indexedPlan.joinToString("\n")}",
                indexedPlan.any {
                    it.contains("SEARCH", ignoreCase = true) && it.contains("app_metadata", ignoreCase = true)
                },
            )
            assertFalse(
                "Expected zero SCAN app_metadata steps for prefix '$prefix', got:\n${indexedPlan.joinToString("\n")}",
                indexedPlan.any {
                    it.contains("SCAN", ignoreCase = true) && it.contains("app_metadata", ignoreCase = true)
                },
            )
        }

        // Confirm legacy raw LIKE SQL forced full-table scans on app_metadata.
        val legacyDraftLikePlan =
            queryPlanLines(
                sqliteDb = sqliteDb,
                sql = "SELECT metadata_key, metadata_value FROM app_metadata WHERE metadata_key LIKE 'reply_draft:%'",
                bindArgs = emptyArray(),
            )
        assertTrue(
            "Expected legacy reply_draft LIKE query to SCAN app_metadata, got:\n${legacyDraftLikePlan.joinToString("\n")}",
            legacyDraftLikePlan.any {
                it.contains("SCAN", ignoreCase = true) && it.contains("app_metadata", ignoreCase = true)
            },
        )

        val legacyGroupLikePlan =
            queryPlanLines(
                sqliteDb = sqliteDb,
                sql =
                    "SELECT metadata_key, metadata_value FROM app_metadata " +
                        "WHERE metadata_key LIKE 'group_custom_name:%' " +
                        "OR metadata_key LIKE 'custom_group_name:%'",
                bindArgs = emptyArray(),
            )
        assertTrue(
            "Expected legacy custom group LIKE query to SCAN app_metadata, got:\n${legacyGroupLikePlan.joinToString("\n")}",
            legacyGroupLikePlan.any {
                it.contains("SCAN", ignoreCase = true) && it.contains("app_metadata", ignoreCase = true)
            },
        )
    }

    @Test
    fun benchmark_indexedPrefixQueriesOutperformRawLikeScansWith5000UnrelatedRows() =
        runBlocking {
            seedMetadataTable(
                unrelatedCount = 5_000,
                draftCount = 20,
                primaryGroupCount = 15,
                legacyGroupCount = 10,
            )

            val sqliteDb = db.openHelper.readableDatabase
            verifyParityAndWarmUp(sqliteDb)

            val dao = db.appMetadataDao()
            val legacyDraftNanos = measureNanos(BENCHMARK_ITERATIONS) { queryLegacyDraftsLike(sqliteDb) }
            val indexedSqlDraftNanos = measureNanos(BENCHMARK_ITERATIONS) { queryIndexedDraftsRange(sqliteDb) }
            val indexedDaoDraftNanos =
                measureNanos(BENCHMARK_ITERATIONS) {
                    filterFallbackReplyDrafts(dao.getByKeyPrefix("reply_draft:"))
                }

            val legacyGroupNanos = measureNanos(BENCHMARK_ITERATIONS) { queryLegacyCustomGroupNamesLike(sqliteDb) }
            val indexedSqlGroupNanos = measureNanos(BENCHMARK_ITERATIONS) { queryIndexedCustomGroupNamesRange(sqliteDb) }
            val indexedDaoGroupNanos = measureNanos(BENCHMARK_ITERATIONS) { loadCustomGroupNamesViaDao(db) }

            println(
                "InboxMetadataPrefixQueryPerfTest (5000 unrelated rows, $BENCHMARK_ITERATIONS iters): " +
                    "drafts LIKE=${legacyDraftNanos / 1_000_000.0}ms vs rangeSQL=${indexedSqlDraftNanos / 1_000_000.0}ms " +
                    "vs dao=${indexedDaoDraftNanos / 1_000_000.0}ms; " +
                    "groupNames LIKE=${legacyGroupNanos / 1_000_000.0}ms vs rangeSQL=${indexedSqlGroupNanos / 1_000_000.0}ms " +
                    "vs dao=${indexedDaoGroupNanos / 1_000_000.0}ms",
            )

            assertTrue(
                "Expected indexed reply_draft range query (${indexedSqlDraftNanos}ns) to outperform raw LIKE scan (${legacyDraftNanos}ns)",
                indexedSqlDraftNanos < legacyDraftNanos,
            )
            assertTrue(
                "Expected indexed custom group name range queries (${indexedSqlGroupNanos}ns) to outperform raw LIKE scan (${legacyGroupNanos}ns)",
                indexedSqlGroupNanos < legacyGroupNanos,
            )
        }

    private suspend fun verifyParityAndWarmUp(sqliteDb: SupportSQLiteDatabase) {
        val dao = db.appMetadataDao()
        val legacyDrafts = queryLegacyDraftsLike(sqliteDb)
        val indexedDrafts = filterFallbackReplyDrafts(dao.getByKeyPrefix("reply_draft:"))
        assertEquals(20, indexedDrafts.size)
        assertEquals(legacyDrafts, indexedDrafts)
        assertEquals(legacyDrafts, queryIndexedDraftsRange(sqliteDb))

        val legacyGroupNames = queryLegacyCustomGroupNamesLike(sqliteDb)
        val indexedGroupNames = loadCustomGroupNamesViaDao(db)
        assertEquals(20, indexedGroupNames.size)
        assertEquals(legacyGroupNames, indexedGroupNames)
        assertEquals(legacyGroupNames, queryIndexedCustomGroupNamesRange(sqliteDb))

        repeat(WARMUP_ITERATIONS) {
            queryLegacyDraftsLike(sqliteDb)
            queryIndexedDraftsRange(sqliteDb)
            filterFallbackReplyDrafts(dao.getByKeyPrefix("reply_draft:"))
            queryLegacyCustomGroupNamesLike(sqliteDb)
            queryIndexedCustomGroupNamesRange(sqliteDb)
            loadCustomGroupNamesViaDao(db)
        }
    }

    private suspend fun loadCustomGroupNamesViaDao(database: PrivateSmsDatabase): Map<String, String> {
        val dao = database.appMetadataDao()
        val primaryRows = dao.getByKeyPrefix("group_custom_name:")
        val legacyRows = dao.getByKeyPrefix("custom_group_name:")
        return mapCustomGroupNamesByThreadKey(primaryRows = primaryRows, legacyRows = legacyRows)
    }

    private suspend fun seedMetadataTable(
        unrelatedCount: Int,
        draftCount: Int,
        primaryGroupCount: Int,
        legacyGroupCount: Int,
    ) {
        val rows = ArrayList<AppMetadataEntity>(unrelatedCount + draftCount + primaryGroupCount + legacyGroupCount + 3)
        for (i in 0 until unrelatedCount) {
            val key = "pref_thread_setting_${i.toString().padStart(5, '0')}"
            rows += AppMetadataEntity(key, "value_$i", 1_000L, 1_000L)
        }
        for (i in 1..draftCount) {
            rows += AppMetadataEntity("reply_draft:thread:$i", "Draft message $i", 2_000L, 2_000L)
        }
        // First 5 legacy group keys overlap with primary group keys to verify precedence.
        for (i in 1..primaryGroupCount) {
            rows += AppMetadataEntity("group_custom_name:thread:$i", "  Primary Group $i  ", 2_000L, 2_000L)
        }
        for (i in 1..legacyGroupCount) {
            val threadNum = if (i <= 5) i else primaryGroupCount + (i - 5)
            rows += AppMetadataEntity("custom_group_name:thread:$threadNum", "Legacy Group $threadNum", 2_000L, 2_000L)
        }
        // Boundary sentinel keys that must never match any prefix.
        rows += AppMetadataEntity("reply_draft;sentinel", "Not a draft", 2_000L, 2_000L)
        rows += AppMetadataEntity("group_custom_name;sentinel", "Not a group", 2_000L, 2_000L)
        rows += AppMetadataEntity("custom_group_name;sentinel", "Not a legacy group", 2_000L, 2_000L)

        db.appMetadataDao().upsertAll(rows)
    }

    private fun queryLegacyDraftsLike(sqliteDb: SupportSQLiteDatabase): Map<String, String> =
        buildMap {
            sqliteDb
                .query(
                    "SELECT metadata_key, metadata_value FROM app_metadata WHERE metadata_key LIKE 'reply_draft:%'",
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val key = cursor.getString(0)
                        val value = cursor.getString(1)
                        if (!key.isNullOrBlank() && !value.isNullOrBlank()) {
                            put(key, value)
                        }
                    }
                }
        }

    private fun queryIndexedDraftsRange(sqliteDb: SupportSQLiteDatabase): Map<String, String> {
        val prefix = "reply_draft:"
        val upperBound = computeMetadataPrefixUpperBound(prefix)
        return buildMap {
            sqliteDb
                .query(
                    "SELECT metadata_key, metadata_value FROM app_metadata " +
                        "WHERE metadata_key >= ? AND metadata_key < ? ORDER BY metadata_key ASC",
                    arrayOf(prefix, upperBound),
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val key = cursor.getString(0)
                        val value = cursor.getString(1)
                        if (!key.isNullOrBlank() && !value.isNullOrBlank()) {
                            put(key, value)
                        }
                    }
                }
        }
    }

    private fun queryIndexedCustomGroupNamesRange(sqliteDb: SupportSQLiteDatabase): Map<String, String> {
        val primary = LinkedHashMap<String, String>()
        val fallback = LinkedHashMap<String, String>()
        val primaryPrefix = "group_custom_name:"
        val legacyPrefix = "custom_group_name:"
        sqliteDb
            .query(
                "SELECT metadata_key, metadata_value FROM app_metadata " +
                    "WHERE metadata_key >= ? AND metadata_key < ? ORDER BY metadata_key ASC",
                arrayOf(primaryPrefix, computeMetadataPrefixUpperBound(primaryPrefix)),
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val key = cursor.getString(0)?.trim().orEmpty()
                    val normalizedName = normalizeCustomGroupName(cursor.getString(1)) ?: continue
                    val threadKey = key.removePrefix(primaryPrefix).trim()
                    if (threadKey.isNotEmpty()) primary[threadKey] = normalizedName
                }
            }
        sqliteDb
            .query(
                "SELECT metadata_key, metadata_value FROM app_metadata " +
                    "WHERE metadata_key >= ? AND metadata_key < ? ORDER BY metadata_key ASC",
                arrayOf(legacyPrefix, computeMetadataPrefixUpperBound(legacyPrefix)),
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val key = cursor.getString(0)?.trim().orEmpty()
                    val normalizedName = normalizeCustomGroupName(cursor.getString(1)) ?: continue
                    val threadKey = key.removePrefix(legacyPrefix).trim()
                    if (threadKey.isNotEmpty()) fallback[threadKey] = normalizedName
                }
            }
        return buildMap(fallback.size + primary.size) {
            putAll(fallback)
            putAll(primary)
        }
    }

    private fun queryLegacyCustomGroupNamesLike(sqliteDb: SupportSQLiteDatabase): Map<String, String> {
        val primary = LinkedHashMap<String, String>()
        val fallback = LinkedHashMap<String, String>()
        sqliteDb
            .query(
                "SELECT metadata_key, metadata_value FROM app_metadata " +
                    "WHERE metadata_key LIKE 'group_custom_name:%' " +
                    "OR metadata_key LIKE 'custom_group_name:%'",
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    recordLegacyGroupNameRow(
                        rawKey = cursor.getString(0),
                        rawValue = cursor.getString(1),
                        primary = primary,
                        fallback = fallback,
                    )
                }
            }
        return buildMap(fallback.size + primary.size) {
            putAll(fallback)
            putAll(primary)
        }
    }

    private fun recordLegacyGroupNameRow(
        rawKey: String?,
        rawValue: String?,
        primary: MutableMap<String, String>,
        fallback: MutableMap<String, String>,
    ) {
        val key = rawKey?.trim().orEmpty()
        val normalizedName = normalizeCustomGroupName(rawValue) ?: return
        when {
            key.startsWith("group_custom_name:") -> {
                val threadKey = key.removePrefix("group_custom_name:").trim()
                if (threadKey.isNotEmpty()) primary[threadKey] = normalizedName
            }
            key.startsWith("custom_group_name:") -> {
                val threadKey = key.removePrefix("custom_group_name:").trim()
                if (threadKey.isNotEmpty()) fallback[threadKey] = normalizedName
            }
        }
    }

    private suspend inline fun measureNanos(
        iterations: Int,
        block: suspend () -> Unit,
    ): Long {
        val start = System.nanoTime()
        repeat(iterations) {
            block()
        }
        return System.nanoTime() - start
    }

    private fun queryPlanLines(
        sqliteDb: SupportSQLiteDatabase,
        sql: String,
        bindArgs: Array<Any>,
    ): List<String> {
        val lines = mutableListOf<String>()
        sqliteDb.query("EXPLAIN QUERY PLAN $sql", bindArgs).use { cursor ->
            val detailColumnIndex = cursor.getColumnIndex("detail").takeIf { it >= 0 } ?: (cursor.columnCount - 1)
            while (cursor.moveToNext()) {
                lines += cursor.getString(detailColumnIndex)
            }
        }
        return lines
    }

    private companion object {
        const val WARMUP_ITERATIONS: Int = 10
        const val BENCHMARK_ITERATIONS: Int = 50
    }
}
