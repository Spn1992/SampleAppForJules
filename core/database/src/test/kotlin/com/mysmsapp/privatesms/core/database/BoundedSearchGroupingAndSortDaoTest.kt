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

    private fun explainGroupedQueryPlan(
        sql: String,
        isOutbound: String = "NULL",
        cursorThreadId: Long = Long.MAX_VALUE,
    ): List<String> {
        val explainSql =
            "EXPLAIN QUERY PLAN " +
                sql
                    .replace(":minTimestampMillis", "NULL")
                    .replace(":maxTimestampMillis", "NULL")
                    .replace(":simSlot", "NULL")
                    .replace(":hasFallbackSubIds", "0")
                    .replace(":fallbackSubIds", "-1")
                    .replace(":attachmentsOnly", "0")
                    .replace(":imagesOnly", "0")
                    .replace(":unreadOnly", "0")
                    .replace(":contactFilterPattern", "NULL")
                    .replace(":isOutbound", isOutbound)
                    .replace(":category", "NULL")
                    .replace(":customFolderName", "NULL")
                    .replace(":starredOnly", "0")
                    .replace(":cursorTimestampMillis", "NULL")
                    .replace(":cursorThreadId", cursorThreadId.toString())
                    .replace(":limit", "50")
        val planDetails = mutableListOf<String>()
        db.openHelper.readableDatabase.query(SimpleSQLiteQuery(explainSql)).use { cursor ->
            val detailIndex = cursor.getColumnIndexOrThrow("detail")
            while (cursor.moveToNext()) {
                planDetails += cursor.getString(detailIndex)
            }
        }
        return planDetails
    }

    @Test
    fun explainQueryPlan_metadataOnlyGroupedQueriesDoNotReferenceFtsTable() =
        runTest {
            val base = 1_765_000_000_000L
            insertMessage(1L, "Alice", "hello world", base + 1_000L, isOutbound = false)
            insertMessage(2L, "Bob", "sent message", base + 2_000L, isOutbound = true)

            val metadataQueries =
                listOf(
                    "DESC" to
                        explainGroupedQueryPlan(
                            BoundedMessageQueryDao.QUERY_PROVIDER_BACKED_FILTERED_GROUPED_PAGE_DESC_SQL,
                            cursorThreadId = Long.MAX_VALUE,
                        ),
                    "ASC" to
                        explainGroupedQueryPlan(
                            BoundedMessageQueryDao.QUERY_PROVIDER_BACKED_FILTERED_GROUPED_PAGE_ASC_SQL,
                            cursorThreadId = Long.MIN_VALUE,
                        ),
                    "OUTBOUND_DESC" to
                        explainGroupedQueryPlan(
                            BoundedMessageQueryDao.QUERY_PROVIDER_BACKED_OUTBOUND_FILTERED_GROUPED_PAGE_DESC_SQL,
                            isOutbound = "1",
                            cursorThreadId = Long.MAX_VALUE,
                        ),
                    "OUTBOUND_ASC" to
                        explainGroupedQueryPlan(
                            BoundedMessageQueryDao.QUERY_PROVIDER_BACKED_OUTBOUND_FILTERED_GROUPED_PAGE_ASC_SQL,
                            isOutbound = "1",
                            cursorThreadId = Long.MIN_VALUE,
                        ),
                )

            for ((label, planDetails) in metadataQueries) {
                assertTrue(
                    "Expected $label metadata-only grouped query plan to avoid message_search_fts, got: $planDetails",
                    planDetails.none { it.contains("message_search_fts", ignoreCase = true) },
                )
            }
        }

    @Test
    @Suppress("LongMethod")
    fun metadataOnlyGroupedQueries_matchBodyFilteredParityAndPreserveIsolationAndBodyFilters() =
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

            val metaDesc1 = dao.queryProviderBackedFilteredGroupedPageDesc(limit = 2)
            val bodyDesc1 = dao.queryProviderBackedFilteredWithBodyGroupedPageDesc(limit = 2)
            assertEquals(bodyDesc1, metaDesc1)
            assertEquals(listOf(10L, 20L), metaDesc1.map { it.representative.threadId })

            val metaDesc2 =
                dao.queryProviderBackedFilteredGroupedPageDesc(
                    cursorTimestampMillis = metaDesc1.last().groupTimestampMillis,
                    cursorThreadId = metaDesc1.last().representative.threadId,
                    limit = 2,
                )
            val bodyDesc2 =
                dao.queryProviderBackedFilteredWithBodyGroupedPageDesc(
                    cursorTimestampMillis = bodyDesc1.last().groupTimestampMillis,
                    cursorThreadId = bodyDesc1.last().representative.threadId,
                    limit = 2,
                )
            assertEquals(bodyDesc2, metaDesc2)
            assertEquals(listOf(30L), metaDesc2.map { it.representative.threadId })

            assertEquals(
                dao.queryProviderBackedFilteredWithBodyGroupedPageAsc(limit = 5),
                dao.queryProviderBackedFilteredGroupedPageAsc(limit = 5),
            )
            assertEquals(
                dao.queryProviderBackedOutboundFilteredWithBodyGroupedPageDesc(isOutbound = true, limit = 5),
                dao.queryProviderBackedOutboundFilteredGroupedPageDesc(isOutbound = true, limit = 5),
            )
            assertEquals(
                dao.queryProviderBackedOutboundFilteredWithBodyGroupedPageAsc(isOutbound = false, limit = 5),
                dao.queryProviderBackedOutboundFilteredGroupedPageAsc(isOutbound = false, limit = 5),
            )

            val amountRows = dao.queryProviderBackedFilteredWithBodyGroupedPageDesc(amountOnly = true, limit = 5)
            assertEquals(listOf(10L), amountRows.map { it.representative.threadId })
            val linkRows = dao.queryProviderBackedFilteredWithBodyGroupedPageDesc(linksOnly = true, limit = 5)
            assertEquals(listOf(20L), linkRows.map { it.representative.threadId })
            assertTrue((metaDesc1 + metaDesc2).all { it.representative.storageState == MessageStorageState.PROVIDER_BACKED })
        }
}
