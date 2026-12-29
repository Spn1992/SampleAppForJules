package com.mysmsapp.privatesms.feature.search

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteQuery
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BoundedMessageQueryDao
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ProviderBackedThreadMatchCount
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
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
@Config(sdk = [34])
class BoundedGroupedSearchMetadataRoutingTest {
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

    private suspend fun insertMessage(
        threadId: Long,
        address: String,
        body: String,
        timestampMillis: Long,
        isOutbound: Boolean = false,
    ): Long {
        val id =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = threadId,
                    address = address,
                    protocol = MessageProtocol.SMS,
                    providerMessageId = timestampMillis,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = timestampMillis,
                    isRead = false,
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

    private fun createRepository(boundedDao: BoundedMessageQueryDao): MessageSearchRepository =
        MessageSearchRepository(
            dao = db.vaultTrashDao(),
            boundedQueryDao = boundedDao,
            activeSimProvider = EmptyActiveSimProvider,
            appMetadataDao = db.appMetadataDao(),
            database = db,
        )

    @Test
    fun groupedSearch_routesMetadataOnlyFiltersAwayFromBodyJoinedDaoQueries() =
        runTest {
            val base = 1_765_000_000_000L
            insertMessage(10L, "Alice", "hello there", base + 1_000L, isOutbound = false)
            insertMessage(20L, "Bob", "sent update", base + 2_000L, isOutbound = true)

            val spyDao = SpyGroupedDao(db.boundedMessageQueryDao())
            val repo = createRepository(spyDao)

            val desc =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters =
                        SearchFilterCriteria(
                            unreadOnly = true,
                            resultGrouping = SearchResultGrouping.CONVERSATIONS,
                            sortOrder = SearchSortOrder.NEWEST_FIRST,
                        ),
                    pageSize = 10,
                )
            assertEquals(listOf(20L, 10L), desc.conversationGroups.map { it.threadId })

            val asc =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters =
                        SearchFilterCriteria(
                            unreadOnly = true,
                            resultGrouping = SearchResultGrouping.CONVERSATIONS,
                            sortOrder = SearchSortOrder.OLDEST_FIRST,
                        ),
                    pageSize = 10,
                )
            assertEquals(listOf(10L, 20L), asc.conversationGroups.map { it.threadId })

            val outboundDesc =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters =
                        SearchFilterCriteria(
                            directionFilter = SearchDirectionFilter.SENT,
                            resultGrouping = SearchResultGrouping.CONVERSATIONS,
                            sortOrder = SearchSortOrder.NEWEST_FIRST,
                        ),
                    pageSize = 10,
                )
            assertEquals(listOf(20L), outboundDesc.conversationGroups.map { it.threadId })

            val outboundAsc =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters =
                        SearchFilterCriteria(
                            directionFilter = SearchDirectionFilter.RECEIVED,
                            resultGrouping = SearchResultGrouping.CONVERSATIONS,
                            sortOrder = SearchSortOrder.OLDEST_FIRST,
                        ),
                    pageSize = 10,
                )
            assertEquals(listOf(10L), outboundAsc.conversationGroups.map { it.threadId })

            assertEquals(4, spyDao.metadataGroupedCalls)
            assertEquals(0, spyDao.bodyGroupedCalls)
        }

    @Test
    fun groupedSearch_routesAmountAndLinksFiltersToBodyJoinedDaoQueries() =
        runTest {
            val base = 1_765_000_000_000L
            insertMessage(10L, "Bank", "paid $45.00", base + 1_000L, isOutbound = false)
            insertMessage(20L, "Shop", "track https://shop.example.com", base + 2_000L, isOutbound = true)

            val spyDao = SpyGroupedDao(db.boundedMessageQueryDao())
            val repo = createRepository(spyDao)

            val amountResults =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters =
                        SearchFilterCriteria(
                            amountOnly = true,
                            resultGrouping = SearchResultGrouping.CONVERSATIONS,
                            sortOrder = SearchSortOrder.NEWEST_FIRST,
                        ),
                    pageSize = 10,
                )
            assertEquals(listOf(10L), amountResults.conversationGroups.map { it.threadId })

            val linkResults =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters =
                        SearchFilterCriteria(
                            linksOnly = true,
                            directionFilter = SearchDirectionFilter.SENT,
                            resultGrouping = SearchResultGrouping.CONVERSATIONS,
                            sortOrder = SearchSortOrder.OLDEST_FIRST,
                        ),
                    pageSize = 10,
                )
            assertEquals(listOf(20L), linkResults.conversationGroups.map { it.threadId })

            assertEquals(0, spyDao.metadataGroupedCalls)
            assertEquals(2, spyDao.bodyGroupedCalls)
        }

    @Test
    @Suppress("LongMethod")
    fun groupedSearch_paginatesExactMillisecondTiesAndSuppressesDuplicateThreadsDescAndAsc() =
        runTest {
            val base = 1_765_000_000_000L
            val tieTs = base + 5_000L
            // Insert 4 threads at the EXACT same timestamp in non-monotonic thread_id order
            // so message_meta_id order (10, 40, 20, 30) differs from thread_id DESC (40, 30, 20, 10)
            // and thread_id ASC (10, 20, 30, 40).
            val t10Tie = insertMessage(10L, "T10", "tie 10", tieTs)
            val t40Tie = insertMessage(40L, "T40", "tie 40", tieTs)
            val t20Tie = insertMessage(20L, "T20", "tie 20", tieTs)
            val t30Tie = insertMessage(30L, "T30", "tie 30", tieTs)
            // Add older messages for T40 and T30 that must NOT re-emit T40/T30 on later DESC pages
            insertMessage(40L, "T40", "older 40", base + 2_000L)
            insertMessage(30L, "T30", "older 30", base + 1_000L)
            // Add newer messages for T10 and T20 that must NOT re-emit T10/T20 on later ASC pages
            insertMessage(10L, "T10", "newer 10", base + 8_000L)
            insertMessage(20L, "T20", "newer 20", base + 9_000L)
            // Add one strictly older thread and one strictly newer thread
            val t5Oldest = insertMessage(5L, "T5", "oldest 5", base + 500L)
            val t99Newest = insertMessage(99L, "T99", "newest 99", base + 10_000L)

            val repo = createRepository(db.boundedMessageQueryDao())

            // DESC pagination (pageSize = 2):
            // Expected thread order: T99 (10000), T20 (9000), T10 (8000), T40 (5000), T30 (5000), T5 (500)
            val descThreads = mutableListOf<Long>()
            val descCounts = mutableMapOf<Long, Int>()
            val descReps = mutableMapOf<Long, Long>()
            var cursorTs: Long? = null
            var cursorTid = Long.MAX_VALUE
            var descPages = 0
            while (descPages++ < 5) {
                val page =
                    repo.searchFilteredInboxMessagesWithMetadata(
                        rawQuery = "",
                        filters =
                            SearchFilterCriteria(
                                unreadOnly = true,
                                resultGrouping = SearchResultGrouping.CONVERSATIONS,
                                sortOrder = SearchSortOrder.NEWEST_FIRST,
                            ),
                        pageSize = 2,
                        cursorTimestampMillis = cursorTs,
                        cursorThreadId = cursorTid,
                    )
                page.conversationGroups.forEach { group ->
                    descThreads += group.threadId
                    descCounts[group.threadId] = group.matchCount
                    descReps[group.threadId] = group.representative.messageMetaId
                }
                if (!page.hasMore) break
                cursorTs = page.nextCursorTimestampMillis
                cursorTid = page.nextCursorThreadId!!
            }
            assertEquals(listOf(99L, 20L, 10L, 40L, 30L, 5L), descThreads)
            assertEquals(mapOf(99L to 1, 20L to 2, 10L to 2, 40L to 2, 30L to 2, 5L to 1), descCounts)
            assertEquals(t99Newest, descReps[99L])
            assertEquals(t40Tie, descReps[40L])
            assertEquals(t30Tie, descReps[30L])
            assertEquals(t5Oldest, descReps[5L])

            // ASC pagination (pageSize = 2):
            // Expected thread order by MIN(ts) ASC, thread_id ASC:
            // T5 (500), T30 (1000), T40 (2000), T10 (5000), T20 (5000), T99 (10000)
            val ascThreads = mutableListOf<Long>()
            val ascReps = mutableMapOf<Long, Long>()
            cursorTs = null
            cursorTid = Long.MIN_VALUE
            var ascPages = 0
            while (ascPages++ < 5) {
                val page =
                    repo.searchFilteredInboxMessagesWithMetadata(
                        rawQuery = "",
                        filters =
                            SearchFilterCriteria(
                                unreadOnly = true,
                                resultGrouping = SearchResultGrouping.CONVERSATIONS,
                                sortOrder = SearchSortOrder.OLDEST_FIRST,
                            ),
                        pageSize = 2,
                        cursorTimestampMillis = cursorTs,
                        cursorThreadId = cursorTid,
                    )
                page.conversationGroups.forEach { group ->
                    ascThreads += group.threadId
                    ascReps[group.threadId] = group.representative.messageMetaId
                }
                if (!page.hasMore) break
                cursorTs = page.nextCursorTimestampMillis
                cursorTid = page.nextCursorThreadId!!
            }
            assertEquals(listOf(5L, 30L, 40L, 10L, 20L, 99L), ascThreads)
            assertEquals(t10Tie, ascReps[10L])
            assertEquals(t20Tie, ascReps[20L])
        }

    @Test
    fun groupedSearch_respectsMaxScannedPagesAndAdvancesCleanlyWithoutDuplicates() =
        runTest {
            val base = 1_765_000_000_000L
            // Thread 1 has 80 unread messages (exceeding min chunk size 60)
            for (i in 1..80) {
                insertMessage(1L, "Noisy", "msg $i", base + 100_000L + i * 1_000L)
            }
            // Thread 2 has 1 older unread message
            insertMessage(2L, "Quiet", "older msg", base + 1_000L)

            val repo = createRepository(db.boundedMessageQueryDao())
            val page1 =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters =
                        SearchFilterCriteria(
                            unreadOnly = true,
                            resultGrouping = SearchResultGrouping.CONVERSATIONS,
                            sortOrder = SearchSortOrder.NEWEST_FIRST,
                        ),
                    pageSize = 2,
                    maxScannedPages = 1,
                )
            assertEquals(listOf(1L), page1.conversationGroups.map { it.threadId })
            assertEquals(listOf(80), page1.conversationGroups.map { it.matchCount })
            assertTrue(page1.hasMore)

            val page2 =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters =
                        SearchFilterCriteria(
                            unreadOnly = true,
                            resultGrouping = SearchResultGrouping.CONVERSATIONS,
                            sortOrder = SearchSortOrder.NEWEST_FIRST,
                        ),
                    pageSize = 2,
                    cursorTimestampMillis = page1.nextCursorTimestampMillis,
                    cursorThreadId = page1.nextCursorThreadId!!,
                    maxScannedPages = 1,
                )
            assertEquals(listOf(2L), page2.conversationGroups.map { it.threadId })
            assertEquals(listOf(1), page2.conversationGroups.map { it.matchCount })
            assertFalse(page2.hasMore)
        }

    private class SpyGroupedDao(
        private val delegate: BoundedMessageQueryDao,
    ) : BoundedMessageQueryDao by delegate {
        var metadataGroupedCalls = 0
        var bodyGroupedCalls = 0

        override suspend fun queryProviderBackedGroupedCandidatesRaw(query: SupportSQLiteQuery): List<MessageMetaEntity> {
            if (query.sql.contains("message_search_fts", ignoreCase = true)) {
                bodyGroupedCalls++
            } else {
                metadataGroupedCalls++
            }
            return delegate.queryProviderBackedGroupedCandidatesRaw(query)
        }

        override suspend fun countProviderBackedGroupedMatchesRaw(query: SupportSQLiteQuery): List<ProviderBackedThreadMatchCount> =
            delegate.countProviderBackedGroupedMatchesRaw(query)
    }
}
