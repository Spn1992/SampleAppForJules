package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class BoundedSearchGroupingAndSortDaoTest {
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

    @Suppress("LongParameterList")
    private suspend fun insertMessage(
        threadId: Long,
        address: String,
        body: String,
        timestampMillis: Long,
        storageState: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
        isOutbound: Boolean = false,
    ): Long {
        val id =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = threadId,
                    address = address,
                    protocol = MessageProtocol.SMS,
                    providerMessageId = timestampMillis,
                    storageState = storageState,
                    timestampMillis = timestampMillis,
                    isRead = true,
                    isOutbound = isOutbound,
                    displayTitle = address,
                    previewSummary = body,
                    simSlot = 1,
                    subscriptionId = 1,
                    createdAtMillis = timestampMillis,
                    updatedAtMillis = timestampMillis,
                ),
            )
        db.vaultTrashDao().upsertFtsEntry(
            MessageSearchFtsEntity(
                rowId = id,
                senderAddress = address,
                displayTitle = address,
                searchableBody = body,
            ),
        )
        return id
    }

    @Test
    fun ascendingFlatFtsPagination_paginatesChronologicallyWithTieBreakingAndExcludesVaultTrash() =
        runTest {
            val base = 1_765_000_000_000L
            val id1 = insertMessage(10L, "Alice", "invoice alpha", base + 1_000L)
            val id2 = insertMessage(10L, "Alice", "invoice beta", base + 2_000L)
            val id3 = insertMessage(20L, "Bob", "invoice gamma", base + 2_000L)
            val id4 = insertMessage(30L, "Carol", "invoice delta", base + 3_000L)
            insertMessage(10L, "Alice", "invoice vault secret", base + 500L, storageState = MessageStorageState.VAULT_OWNED)
            insertMessage(20L, "Bob", "invoice trash secret", base + 2_500L, storageState = MessageStorageState.TRASH_OWNED)

            val boundedDao = db.boundedMessageQueryDao()
            val page1 =
                boundedDao.searchProviderBackedFtsWithBodyPageAsc(
                    ftsQuery = "invoice*",
                    minTimestampMillis = null,
                    maxTimestampMillis = null,
                    simSlot = null,
                    hasFallbackSubIds = false,
                    fallbackSubIds = listOf(-1),
                    attachmentsOnly = false,
                    imagesOnly = false,
                    unreadOnly = false,
                    contactFilterPattern = null,
                    category = null,
                    starredOnly = false,
                    cursorTimestampMillis = null,
                    cursorMessageMetaId = Long.MIN_VALUE,
                    limit = 2,
                )
            assertEquals(listOf(id1, id2), page1.map { it.meta.messageMetaId })

            val lastPage1 = page1.last().meta
            val page2 =
                boundedDao.searchProviderBackedFtsWithBodyPageAsc(
                    ftsQuery = "invoice*",
                    minTimestampMillis = null,
                    maxTimestampMillis = null,
                    simSlot = null,
                    hasFallbackSubIds = false,
                    fallbackSubIds = listOf(-1),
                    attachmentsOnly = false,
                    imagesOnly = false,
                    unreadOnly = false,
                    contactFilterPattern = null,
                    category = null,
                    starredOnly = false,
                    cursorTimestampMillis = lastPage1.timestampMillis,
                    cursorMessageMetaId = lastPage1.messageMetaId,
                    limit = 2,
                )
            assertEquals(listOf(id3, id4), page2.map { it.meta.messageMetaId })
            assertTrue((page1 + page2).all { it.meta.storageState == MessageStorageState.PROVIDER_BACKED })
        }

    @Test
    @Suppress("LongMethod")
    fun sqlConversationGroupedQueries_aggregateByThreadOrderDescAndAscAndExcludeVaultTrash() =
        runTest {
            val base = 1_765_000_000_000L
            // Thread 100: 4 PROVIDER_BACKED matches (noisy thread > pageSize=2) + 1 VAULT_OWNED + 1 TRASH_OWNED
            val t100Oldest = insertMessage(100L, "Bank", "receipt one", base + 1_000L)
            insertMessage(100L, "Bank", "receipt two", base + 2_000L)
            insertMessage(100L, "Bank", "receipt three", base + 3_000L)
            val t100Newest = insertMessage(100L, "Bank", "receipt four", base + 9_000L)
            insertMessage(100L, "Bank", "receipt vault", base + 10_000L, storageState = MessageStorageState.VAULT_OWNED)
            insertMessage(100L, "Bank", "receipt trash", base + 500L, storageState = MessageStorageState.TRASH_OWNED)

            // Thread 200: 2 PROVIDER_BACKED matches
            val t200Oldest = insertMessage(200L, "Store", "receipt store 1", base + 4_000L)
            val t200Newest = insertMessage(200L, "Store", "receipt store 2", base + 7_000L)

            // Thread 300: 1 PROVIDER_BACKED match
            val t300Only = insertMessage(300L, "Cafe", "receipt cafe", base + 5_000L)

            // Thread 400: ONLY VAULT_OWNED -> must never appear
            insertMessage(400L, "Hidden", "receipt secret", base + 11_000L, storageState = MessageStorageState.VAULT_OWNED)

            val boundedDao = db.boundedMessageQueryDao()

            // DESC grouped page 1 (limit 2): thread 100 (max=9000, count=4), thread 200 (max=7000, count=2)
            val descPage1 =
                boundedDao.searchProviderBackedFtsGroupedPageDesc(
                    ftsQuery = "receipt*",
                    minTimestampMillis = null,
                    maxTimestampMillis = null,
                    simSlot = null,
                    hasFallbackSubIds = false,
                    fallbackSubIds = listOf(-1),
                    attachmentsOnly = false,
                    imagesOnly = false,
                    unreadOnly = false,
                    contactFilterPattern = null,
                    category = null,
                    starredOnly = false,
                    cursorTimestampMillis = null,
                    cursorThreadId = Long.MAX_VALUE,
                    limit = 2,
                )
            assertEquals(listOf(100L, 200L), descPage1.map { it.representative.threadId })
            assertEquals(listOf(4, 2), descPage1.map { it.matchCount })
            assertEquals(listOf(t100Newest, t200Newest), descPage1.map { it.representative.messageMetaId })

            // DESC grouped page 2: thread 300 (max=5000, count=1)
            val descPage2 =
                boundedDao.searchProviderBackedFtsGroupedPageDesc(
                    ftsQuery = "receipt*",
                    minTimestampMillis = null,
                    maxTimestampMillis = null,
                    simSlot = null,
                    hasFallbackSubIds = false,
                    fallbackSubIds = listOf(-1),
                    attachmentsOnly = false,
                    imagesOnly = false,
                    unreadOnly = false,
                    contactFilterPattern = null,
                    category = null,
                    starredOnly = false,
                    cursorTimestampMillis = descPage1.last().groupTimestampMillis,
                    cursorThreadId = descPage1.last().representative.threadId,
                    limit = 2,
                )
            assertEquals(listOf(300L), descPage2.map { it.representative.threadId })
            assertEquals(listOf(1), descPage2.map { it.matchCount })
            assertEquals(listOf(t300Only), descPage2.map { it.representative.messageMetaId })

            // ASC grouped: thread 100 (min=1000), thread 200 (min=4000), thread 300 (min=5000)
            val ascPage1 =
                boundedDao.searchProviderBackedFtsGroupedPageAsc(
                    ftsQuery = "receipt*",
                    minTimestampMillis = null,
                    maxTimestampMillis = null,
                    simSlot = null,
                    hasFallbackSubIds = false,
                    fallbackSubIds = listOf(-1),
                    attachmentsOnly = false,
                    imagesOnly = false,
                    unreadOnly = false,
                    contactFilterPattern = null,
                    category = null,
                    starredOnly = false,
                    cursorTimestampMillis = null,
                    cursorThreadId = Long.MIN_VALUE,
                    limit = 2,
                )
            assertEquals(listOf(100L, 200L), ascPage1.map { it.representative.threadId })
            assertEquals(listOf(4, 2), ascPage1.map { it.matchCount })
            assertEquals(listOf(t100Oldest, t200Oldest), ascPage1.map { it.representative.messageMetaId })

            val ascPage2 =
                boundedDao.searchProviderBackedFtsGroupedPageAsc(
                    ftsQuery = "receipt*",
                    minTimestampMillis = null,
                    maxTimestampMillis = null,
                    simSlot = null,
                    hasFallbackSubIds = false,
                    fallbackSubIds = listOf(-1),
                    attachmentsOnly = false,
                    imagesOnly = false,
                    unreadOnly = false,
                    contactFilterPattern = null,
                    category = null,
                    starredOnly = false,
                    cursorTimestampMillis = ascPage1.last().groupTimestampMillis,
                    cursorThreadId = ascPage1.last().representative.threadId,
                    limit = 2,
                )
            assertEquals(listOf(300L), ascPage2.map { it.representative.threadId })
            assertEquals(listOf(t300Only), ascPage2.map { it.representative.messageMetaId })
        }

    @Test
    fun threadScopedQueriesAndVaultTrashDaoAsc_returnOnlyProviderBackedInRequestedOrder() =
        runTest {
            val base = 1_765_000_000_000L
            val m1 = insertMessage(55L, "Alice", "flight confirmation 1", base + 1_000L)
            val m2 = insertMessage(55L, "Alice", "flight confirmation 2", base + 3_000L)
            insertMessage(55L, "Alice", "flight vault", base + 2_000L, storageState = MessageStorageState.VAULT_OWNED)
            insertMessage(66L, "Bob", "flight other thread", base + 2_500L)

            val boundedDao = db.boundedMessageQueryDao()
            val threadDesc =
                boundedDao.searchProviderBackedThreadFtsWithBodyPageDesc(
                    threadId = 55L,
                    ftsQuery = "flight*",
                    minTimestampMillis = null,
                    maxTimestampMillis = null,
                    simSlot = null,
                    hasFallbackSubIds = false,
                    fallbackSubIds = listOf(-1),
                    attachmentsOnly = false,
                    imagesOnly = false,
                    unreadOnly = false,
                    contactFilterPattern = null,
                    category = null,
                    starredOnly = false,
                    isOutbound = null,
                    cursorTimestampMillis = null,
                    cursorMessageMetaId = Long.MAX_VALUE,
                    limit = 10,
                )
            assertEquals(listOf(m2, m1), threadDesc.map { it.meta.messageMetaId })

            val threadAsc =
                boundedDao.searchProviderBackedThreadFtsWithBodyPageAsc(
                    threadId = 55L,
                    ftsQuery = "flight*",
                    minTimestampMillis = null,
                    maxTimestampMillis = null,
                    simSlot = null,
                    hasFallbackSubIds = false,
                    fallbackSubIds = listOf(-1),
                    attachmentsOnly = false,
                    imagesOnly = false,
                    unreadOnly = false,
                    contactFilterPattern = null,
                    category = null,
                    starredOnly = false,
                    isOutbound = null,
                    cursorTimestampMillis = null,
                    cursorMessageMetaId = Long.MIN_VALUE,
                    limit = 10,
                )
            assertEquals(listOf(m1, m2), threadAsc.map { it.meta.messageMetaId })

            val unboundedAsc = db.vaultTrashDao().searchProviderBackedMessagesAsc("flight*")
            assertEquals(listOf(m1), unboundedAsc.take(1).map { it.messageMetaId })
            assertEquals(3, unboundedAsc.size)
            assertTrue(unboundedAsc.zipWithNext().all { (a, b) -> a.timestampMillis <= b.timestampMillis })

            val byStateAsc = db.vaultTrashDao().getMessagesByStateAsc(MessageStorageState.PROVIDER_BACKED)
            assertEquals(3, byStateAsc.size)
            assertTrue(byStateAsc.zipWithNext().all { (a, b) -> a.timestampMillis <= b.timestampMillis })
        }

    @Test
    fun explainQueryPlan_ascendingFilteredQueryReusesExistingStorageStateTimestampIndex() =
        runTest {
            val base = 1_765_000_000_000L
            insertMessage(1L, "Alice", "hello world", base + 1_000L, isOutbound = true)

            val explainSql =
                "EXPLAIN QUERY PLAN " +
                    BoundedMessageQueryDao.QUERY_PROVIDER_BACKED_FILTERED_PAGE_ASC_SQL
                        .replace(":minTimestampMillis", "NULL")
                        .replace(":maxTimestampMillis", "NULL")
                        .replace(":simSlot", "NULL")
                        .replace(":hasFallbackSubIds", "0")
                        .replace(":fallbackSubIds", "-1")
                        .replace(":attachmentsOnly", "0")
                        .replace(":imagesOnly", "0")
                        .replace(":unreadOnly", "0")
                        .replace(":contactFilterPattern", "NULL")
                        .replace(":category", "NULL")
                        .replace(":starredOnly", "0")
                        .replace(":cursorTimestampMillis", "NULL")
                        .replace(":cursorMessageMetaId", Long.MIN_VALUE.toString())
                        .replace(":limit", "50")

            val planDetails = mutableListOf<String>()
            db.openHelper.readableDatabase.query(SimpleSQLiteQuery(explainSql)).use { cursor ->
                val detailIndex = cursor.getColumnIndexOrThrow("detail")
                while (cursor.moveToNext()) {
                    planDetails += cursor.getString(detailIndex)
                }
            }
            assertTrue(
                "Expected ascending filtered query to use index_message_meta_storage_state_timestamp_millis, got: $planDetails",
                planDetails.any { it.contains("index_message_meta_storage_state_timestamp_millis") },
            )
            assertTrue(
                "Expected no USE TEMP B-TREE FOR ORDER BY for ascending filtered query, got: $planDetails",
                planDetails.none { it.contains("USE TEMP B-TREE FOR ORDER BY") },
            )
        }

    private fun explainSqlPlan(query: SimpleSQLiteQuery): List<String> {
        val explainQuery =
            object : androidx.sqlite.db.SupportSQLiteQuery {
                override val sql: String = "EXPLAIN QUERY PLAN ${query.sql}"
                override val argCount: Int = query.argCount

                override fun bindTo(statement: androidx.sqlite.db.SupportSQLiteProgram) {
                    query.bindTo(statement)
                }
            }
        val planDetails = mutableListOf<String>()
        db.openHelper.readableDatabase.query(explainQuery).use { cursor ->
            val detailIndex = cursor.getColumnIndexOrThrow("detail")
            while (cursor.moveToNext()) {
                planDetails += cursor.getString(detailIndex)
            }
        }
        return planDetails
    }

    @Test
    @Suppress("LongMethod")
    fun explainQueryPlan_twoPhaseGroupedQueriesUseExpectedIndexesAndOmitInactiveSubqueries() =
        runTest {
            val base = 1_765_000_000_000L
            insertMessage(1L, "Alice", "hello world", base + 1_000L, isOutbound = false)
            insertMessage(2L, "Bob", "sent message", base + 2_000L, isOutbound = true)

            val unreadSpec = GroupedFilterQuerySpec(unreadOnly = true)
            val outboundSpec = GroupedFilterQuerySpec(isOutbound = true)

            val phase1Plans =
                listOf(
                    Triple(
                        "DESC_P1_UNREAD",
                        "index_message_meta_storage_state_timestamp_millis",
                        explainSqlPlan(
                            GroupedFilterSearchSqlBuilder.buildCandidateScanQuery(
                                spec = unreadSpec,
                                cursor = GroupedCandidateScanCursor(isAsc = false, limit = 60),
                            ),
                        ),
                    ),
                    Triple(
                        "ASC_P1_UNREAD",
                        "index_message_meta_storage_state_timestamp_millis",
                        explainSqlPlan(
                            GroupedFilterSearchSqlBuilder.buildCandidateScanQuery(
                                spec = unreadSpec,
                                cursor = GroupedCandidateScanCursor(isAsc = true, limit = 60),
                            ),
                        ),
                    ),
                    Triple(
                        "DESC_P2_UNREAD",
                        "index_message_meta_storage_state_timestamp_millis",
                        explainSqlPlan(
                            GroupedFilterSearchSqlBuilder.buildCandidateScanQuery(
                                spec = unreadSpec,
                                cursor =
                                    GroupedCandidateScanCursor(
                                        isAsc = false,
                                        pageCursorTimestampMillis = base + 2_000L,
                                        pageCursorThreadId = 2L,
                                        limit = 60,
                                    ),
                            ),
                        ),
                    ),
                    Triple(
                        "OUTBOUND_DESC_P1",
                        "index_message_meta_storage_state_is_outbound_timestamp_millis",
                        explainSqlPlan(
                            GroupedFilterSearchSqlBuilder.buildCandidateScanQuery(
                                spec = outboundSpec,
                                cursor = GroupedCandidateScanCursor(isAsc = false, limit = 60),
                            ),
                        ),
                    ),
                    Triple(
                        "OUTBOUND_ASC_P2",
                        "index_message_meta_storage_state_is_outbound_timestamp_millis",
                        explainSqlPlan(
                            GroupedFilterSearchSqlBuilder.buildCandidateScanQuery(
                                spec = outboundSpec,
                                cursor =
                                    GroupedCandidateScanCursor(
                                        isAsc = true,
                                        pageCursorTimestampMillis = base + 1_000L,
                                        pageCursorThreadId = 1L,
                                        limit = 60,
                                    ),
                            ),
                        ),
                    ),
                )

            for ((label, expectedIndex, planDetails) in phase1Plans) {
                assertTrue(
                    "Expected $label Phase 1 plan to use $expectedIndex, got: $planDetails",
                    planDetails.any { it.contains(expectedIndex, ignoreCase = true) },
                )
                assertTrue(
                    "Expected $label Phase 1 plan to omit USE TEMP B-TREE FOR ORDER BY, got: $planDetails",
                    planDetails.none { it.contains("TEMP B-TREE FOR ORDER BY", ignoreCase = true) },
                )
                assertTrue(
                    "Expected $label metadata-only Phase 1 plan to avoid message_search_fts, got: $planDetails",
                    planDetails.none { it.contains("message_search_fts", ignoreCase = true) },
                )
                assertTrue(
                    "Expected $label Phase 1 plan to omit inactive optional subqueries, got: $planDetails",
                    planDetails.none { detail ->
                        detail.contains("single_message_overrides", ignoreCase = true) ||
                            detail.contains("classification_audit_records", ignoreCase = true) ||
                            detail.contains("starred_messages", ignoreCase = true)
                    },
                )
            }

            // Page 2 plans must use thread_id timestamp index for NOT EXISTS ahead check
            for (label in listOf("DESC_P2_UNREAD", "OUTBOUND_ASC_P2")) {
                val planDetails = phase1Plans.first { it.first == label }.third
                assertTrue(
                    "Expected $label Page 2 NOT EXISTS to use index_message_meta_storage_state_thread_id_timestamp_millis, got: $planDetails",
                    planDetails.any {
                        it.contains("index_message_meta_storage_state_thread_id_timestamp_millis", ignoreCase = true)
                    },
                )
            }

            // Phase 2 batched match count must use thread_id timestamp index scoped to candidate threads
            val phase2Plan =
                explainSqlPlan(
                    GroupedFilterSearchSqlBuilder.buildBatchedMatchCountQuery(
                        spec = unreadSpec,
                        threadIds = listOf(1L, 2L),
                    ),
                )
            assertTrue(
                "Expected Phase 2 batched count to use index_message_meta_storage_state_thread_id_timestamp_millis, got: $phase2Plan",
                phase2Plan.any {
                    it.contains("index_message_meta_storage_state_thread_id_timestamp_millis", ignoreCase = true)
                },
            )
            assertTrue(
                "Expected Phase 2 metadata-only count to avoid message_search_fts, got: $phase2Plan",
                phase2Plan.none { it.contains("message_search_fts", ignoreCase = true) },
            )
        }

    @Test
    @Suppress("LongMethod")
    fun twoPhaseGroupedQueries_preserveIsolationBodyFiltersAndSuppressDuplicatesAcrossPages() =
        runTest {
            val base = 1_765_000_000_000L
            insertMessage(10L, "Bank", "paid $50.00", base + 1_000L, isOutbound = false)
            insertMessage(10L, "Bank", "balance alert", base + 6_000L, isOutbound = true)
            insertMessage(10L, "Bank", "vault hidden", base + 9_000L, storageState = MessageStorageState.VAULT_OWNED)
            insertMessage(20L, "Shop", "visit https://shop.example.com", base + 3_000L, isOutbound = false)
            insertMessage(20L, "Shop", "order delivered", base + 5_000L, isOutbound = true)
            insertMessage(20L, "Shop", "trash hidden", base + 500L, storageState = MessageStorageState.TRASH_OWNED)
            insertMessage(30L, "Cafe", "coffee ready", base + 4_000L, isOutbound = false)
            insertMessage(40L, "Secret", "vault only", base + 10_000L, storageState = MessageStorageState.VAULT_OWNED)

            val dao = db.boundedMessageQueryDao()
            val allSpec = GroupedFilterQuerySpec()

            // Page 1 DESC: thread 10 (6000), thread 20 (5000)
            val page1Candidates =
                dao.queryProviderBackedGroupedCandidatesRaw(
                    GroupedFilterSearchSqlBuilder.buildCandidateScanQuery(
                        spec = allSpec,
                        cursor = GroupedCandidateScanCursor(isAsc = false, limit = 10),
                    ),
                )
            val page1Threads = page1Candidates.distinctBy { it.threadId }.take(2)
            assertEquals(listOf(10L, 20L), page1Threads.map { it.threadId })

            val page1Counts =
                dao
                    .countProviderBackedGroupedMatchesRaw(
                        GroupedFilterSearchSqlBuilder.buildBatchedMatchCountQuery(allSpec, page1Threads.map { it.threadId }),
                    ).associate { it.threadId to it.matchCount }
            assertEquals(mapOf(10L to 2, 20L to 2), page1Counts)

            // Page 2 DESC with cursor (5000, thread 20): thread 10 (at 1000) and thread 20 (at 3000) must be suppressed
            val page2Candidates =
                dao.queryProviderBackedGroupedCandidatesRaw(
                    GroupedFilterSearchSqlBuilder.buildCandidateScanQuery(
                        spec = allSpec,
                        cursor =
                            GroupedCandidateScanCursor(
                                isAsc = false,
                                pageCursorTimestampMillis = page1Threads.last().timestampMillis,
                                pageCursorThreadId = page1Threads.last().threadId,
                                limit = 10,
                            ),
                    ),
                )
            assertEquals(listOf(30L), page2Candidates.map { it.threadId })

            // Body filters
            val amountCandidates =
                dao.queryProviderBackedGroupedCandidatesRaw(
                    GroupedFilterSearchSqlBuilder.buildCandidateScanQuery(
                        spec = GroupedFilterQuerySpec(amountOnly = true),
                        cursor = GroupedCandidateScanCursor(isAsc = false, limit = 10),
                    ),
                )
            assertEquals(listOf(10L), amountCandidates.map { it.threadId })

            val linkCandidates =
                dao.queryProviderBackedGroupedCandidatesRaw(
                    GroupedFilterSearchSqlBuilder.buildCandidateScanQuery(
                        spec = GroupedFilterQuerySpec(linksOnly = true),
                        cursor = GroupedCandidateScanCursor(isAsc = false, limit = 10),
                    ),
                )
            assertEquals(listOf(20L), linkCandidates.map { it.threadId })
            assertTrue((page1Candidates + page2Candidates).all { it.storageState == MessageStorageState.PROVIDER_BACKED })
        }
}
