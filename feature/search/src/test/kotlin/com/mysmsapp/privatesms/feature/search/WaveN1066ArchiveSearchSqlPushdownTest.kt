package com.mysmsapp.privatesms.feature.search

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteQuery
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BoundedMessageQueryDao
import com.mysmsapp.privatesms.core.database.GroupedCandidateScanCursor
import com.mysmsapp.privatesms.core.database.GroupedFilterQuerySpec
import com.mysmsapp.privatesms.core.database.GroupedFilterSearchSqlBuilder
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ProviderBackedSearchRow
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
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
@Config(sdk = [34])
class WaveN1066ArchiveSearchSqlPushdownTest {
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
    fun explainQueryPlan_usesIndexesForArchivedKeysAndArchiveSqlPushdown() {
        val triagePlan =
            explainPlan(
                SimpleSQLiteQuery("SELECT thread_key FROM thread_triage_state WHERE is_archived = 1"),
            )
        assertTrue(
            "Expected getArchivedThreadKeys to use index_thread_triage_state_is_archived, got:\n$triagePlan",
            triagePlan.contains("index_thread_triage_state_is_archived", ignoreCase = true),
        )

        val archivedRowSql =
            BoundedMessageQueryDao.QUERY_PROVIDER_BACKED_ARCHIVED_THREADS_FILTERED_PAGE_SQL
                .replace(":archivedThreadIds", "?, ?")
                .replace(":fallbackSubIds", "?")
                .replace(":excludedVaultAddresses", "?")
                .replace(Regex(":[a-zA-Z0-9_]+"), "?")
        val placeholderCount = archivedRowSql.count { it == '?' }
        val archivedRowArgs = arrayOfNulls<Any?>(placeholderCount)
        archivedRowArgs[0] = 100L
        archivedRowArgs[1] = 200L
        archivedRowArgs[placeholderCount - 1] = 50
        val archivedRowPlan = explainPlan(SimpleSQLiteQuery(archivedRowSql, archivedRowArgs))
        assertTrue(
            "Expected archived-threads row query to use index_message_meta_storage_state_thread_id_timestamp_millis, got:\n$archivedRowPlan",
            archivedRowPlan.contains("index_message_meta_storage_state_thread_id_timestamp_millis", ignoreCase = true),
        )

        val groupedQuery =
            GroupedFilterSearchSqlBuilder.buildCandidateScanQuery(
                spec =
                    GroupedFilterQuerySpec(
                        archiveFilterMode = BoundedMessageQueryDao.ARCHIVE_FILTER_ARCHIVED_ONLY_THREAD_IDS,
                        archivedThreadIds = listOf(100L, 200L),
                    ),
                cursor = GroupedCandidateScanCursor(isAsc = false, limit = 100),
            )
        val groupedPlan = explainPlan(groupedQuery)
        assertTrue(
            "Expected grouped ARCHIVED_ONLY candidate scan to use index_message_meta_storage_state_thread_id_timestamp_millis, got:\n$groupedPlan",
            groupedPlan.contains("index_message_meta_storage_state_thread_id_timestamp_millis", ignoreCase = true),
        )
    }

    @Test
    fun archiveSearch_neverReadsFullTriageTableAndSkipsNonArchivedRows() =
        runTest {
            val guardedTriageDao = ForbidFullTriageScanDao(db.threadTriageStateDao())
            val activeId = seedMessage(id = 1L, threadId = 10L, timestampMillis = 1_000_000L, address = "+15550000010")
            val archivedId = seedMessage(id = 2L, threadId = 20L, timestampMillis = 2_000_000L, address = "+15550000020")
            db.threadTriageStateDao().upsert(
                ThreadTriageStateEntity(
                    threadKey = "thread:10",
                    isArchived = false,
                    isPinned = true,
                    updatedAtMillis = 1_000_000L,
                ),
            )
            db.threadTriageStateDao().upsert(
                ThreadTriageStateEntity(
                    threadKey = "thread:20",
                    isArchived = true,
                    updatedAtMillis = 2_000_000L,
                ),
            )

            assertEquals(listOf("thread:20"), guardedTriageDao.getArchivedThreadKeys())
            assertEquals(listOf("thread:20"), guardedTriageDao.observeArchivedThreadKeys().first())

            val repo =
                MessageSearchRepository(
                    dao = db.vaultTrashDao(),
                    boundedQueryDao = db.boundedMessageQueryDao(),
                    threadTriageStateDao = guardedTriageDao,
                    database = db,
                )

            val archived =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(archiveFilter = SearchArchiveFilter.ARCHIVED_ONLY),
                    pageSize = 20,
                )
            assertEquals(listOf(archivedId), archived.records.map { it.messageMetaId })

            val active =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(archiveFilter = SearchArchiveFilter.ACTIVE_ONLY),
                    pageSize = 20,
                )
            assertEquals(listOf(activeId), active.records.map { it.messageMetaId })
        }

    @Test
    fun archivedOnly_behindMoreThan500NewerActiveMessages_returnsPage1InSingleScanForRowAndGrouped() =
        runTest {
            val olderArchivedId =
                seedMessage(
                    id = 1L,
                    threadId = 999L,
                    timestampMillis = 1_000_000L,
                    address = "+15559990001",
                    preview = "Older archived invoice",
                )
            db.threadTriageStateDao().upsert(
                ThreadTriageStateEntity(
                    threadKey = "thread:999",
                    isArchived = true,
                    updatedAtMillis = 1_000_000L,
                ),
            )

            bulkInsertProviderBackedMessages(count = 600, startId = 101L, startThreadId = 1001L, startTimestamp = 2_000_000L)

            val countingDao = CountingBoundedDao(db.boundedMessageQueryDao())
            val repo =
                MessageSearchRepository(
                    dao = db.vaultTrashDao(),
                    boundedQueryDao = countingDao,
                    threadTriageStateDao = ForbidFullTriageScanDao(db.threadTriageStateDao()),
                    database = db,
                )

            val rowResult =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(archiveFilter = SearchArchiveFilter.ARCHIVED_ONLY),
                    pageSize = 25,
                )
            assertEquals(listOf(olderArchivedId), rowResult.records.map { it.messageMetaId })
            assertEquals("Expected 1 archived-threads page query", 1, countingDao.archivedThreadsPageCalls.get())
            assertEquals("Expected 0 unfiltered inbox-wide page queries", 0, countingDao.generalFilteredPageCalls.get())

            countingDao.reset()

            val groupedResult =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters =
                        SearchFilterCriteria(
                            archiveFilter = SearchArchiveFilter.ARCHIVED_ONLY,
                            resultGrouping = SearchResultGrouping.CONVERSATIONS,
                        ),
                    pageSize = 25,
                )
            assertEquals(listOf(999L), groupedResult.conversationGroups.map { it.threadId })
            assertEquals("Expected 1 grouped candidate scan query", 1, countingDao.groupedRawScanCalls.get())
        }

    @Test
    fun archivedOnly_exceeding500ArchivedThreads_fallsBackToExistsWithoutBindOverflow() =
        runTest {
            bulkInsertTriageStates(count = 505, startThreadId = 2001L, isArchived = true)

            val archivedMatchId =
                seedMessage(
                    id = 5001L,
                    threadId = 2505L,
                    timestampMillis = 3_000_000L,
                    address = "+15552505000",
                    preview = "Archived thread 505",
                )
            seedMessage(
                id = 5002L,
                threadId = 9001L,
                timestampMillis = 4_000_000L,
                address = "+15559001000",
                preview = "Active thread",
            )

            val countingDao = CountingBoundedDao(db.boundedMessageQueryDao())
            val repo =
                MessageSearchRepository(
                    dao = db.vaultTrashDao(),
                    boundedQueryDao = countingDao,
                    threadTriageStateDao = ForbidFullTriageScanDao(db.threadTriageStateDao()),
                    database = db,
                )

            val rowResult =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(archiveFilter = SearchArchiveFilter.ARCHIVED_ONLY),
                    pageSize = 25,
                )
            assertEquals(listOf(archivedMatchId), rowResult.records.map { it.messageMetaId })
            assertEquals(0, countingDao.archivedThreadsPageCalls.get())
            assertTrue(countingDao.generalFilteredPageCalls.get() >= 1)

            val groupedResult =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters =
                        SearchFilterCriteria(
                            archiveFilter = SearchArchiveFilter.ARCHIVED_ONLY,
                            resultGrouping = SearchResultGrouping.CONVERSATIONS,
                        ),
                    pageSize = 25,
                )
            assertEquals(listOf(2505L), groupedResult.conversationGroups.map { it.threadId })
        }

    @Test
    fun archivedOnly_withLegacySenderKey_preservesLegacyMatchesAcrossRowAndGrouped() =
        runTest {
            val activeId = seedMessage(id = 11L, threadId = 101L, timestampMillis = 3_000_000L, address = "+15550001011")
            val threadArchivedId = seedMessage(id = 12L, threadId = 102L, timestampMillis = 2_000_000L, address = "+15550001012")
            val senderArchivedId = seedMessage(id = 13L, threadId = 103L, timestampMillis = 1_000_000L, address = "+1-555-000-1013")

            db.threadTriageStateDao().upsert(
                ThreadTriageStateEntity(threadKey = "thread:102", isArchived = true, updatedAtMillis = 2_000_000L),
            )
            db.threadTriageStateDao().upsert(
                ThreadTriageStateEntity(threadKey = "sender:5550001013", isArchived = true, updatedAtMillis = 1_000_000L),
            )

            val repo =
                MessageSearchRepository(
                    dao = db.vaultTrashDao(),
                    boundedQueryDao = db.boundedMessageQueryDao(),
                    threadTriageStateDao = ForbidFullTriageScanDao(db.threadTriageStateDao()),
                    database = db,
                )

            val archivedRows =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(archiveFilter = SearchArchiveFilter.ARCHIVED_ONLY),
                    pageSize = 25,
                )
            assertEquals(listOf(threadArchivedId, senderArchivedId), archivedRows.records.map { it.messageMetaId })

            val archivedGroups =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters =
                        SearchFilterCriteria(
                            archiveFilter = SearchArchiveFilter.ARCHIVED_ONLY,
                            resultGrouping = SearchResultGrouping.CONVERSATIONS,
                        ),
                    pageSize = 25,
                )
            assertEquals(listOf(102L, 103L), archivedGroups.conversationGroups.map { it.threadId })

            val activeRows =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(archiveFilter = SearchArchiveFilter.ACTIVE_ONLY),
                    pageSize = 25,
                )
            assertEquals(listOf(activeId), activeRows.records.map { it.messageMetaId })
        }

    @Test
    @Suppress("LongMethod")
    fun benchmark_archiveSearchWith5000NonArchivedTriageRowsAnd2000ActiveMessages() =
        runTest {
            bulkInsertTriageStates(count = 5_000, startThreadId = 10_001L, isArchived = false)
            bulkInsertTriageStates(count = 5, startThreadId = 90_001L, isArchived = true)

            for (i in 1..5) {
                seedMessage(
                    id = i.toLong(),
                    threadId = 90_000L + i,
                    timestampMillis = 1_000_000L + i * 1_000L,
                    address = "+1555900000$i",
                    preview = "Archived message $i",
                )
            }
            bulkInsertProviderBackedMessages(
                count = 2_000,
                startId = 101L,
                startThreadId = 10_001L,
                startTimestamp = 2_000_000L,
            )

            val countingDao = CountingBoundedDao(db.boundedMessageQueryDao())
            val repo =
                MessageSearchRepository(
                    dao = db.vaultTrashDao(),
                    boundedQueryDao = countingDao,
                    threadTriageStateDao = ForbidFullTriageScanDao(db.threadTriageStateDao()),
                    database = db,
                )

            val allStart = System.nanoTime()
            val allRes =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters =
                        SearchFilterCriteria(
                            contactFilter = "+1555",
                            archiveFilter = SearchArchiveFilter.ALL,
                        ),
                    pageSize = 25,
                )
            val allMs = (System.nanoTime() - allStart) / 1_000_000.0
            val allQueries = countingDao.totalPageQueries()

            countingDao.reset()
            val activeStart = System.nanoTime()
            val activeRes =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(archiveFilter = SearchArchiveFilter.ACTIVE_ONLY),
                    pageSize = 25,
                )
            val activeMs = (System.nanoTime() - activeStart) / 1_000_000.0
            val activeQueries = countingDao.totalPageQueries()

            countingDao.reset()
            val archivedStart = System.nanoTime()
            val archivedRes =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(archiveFilter = SearchArchiveFilter.ARCHIVED_ONLY),
                    pageSize = 25,
                )
            val archivedMs = (System.nanoTime() - archivedStart) / 1_000_000.0
            val archivedQueries = countingDao.totalPageQueries()

            println(
                "WaveN1066 Archive Benchmark (5000 triage rows, 2000 active msgs, 5 archived msgs): " +
                    "ALL=${allQueries}q/${"%.2f".format(allMs)}ms, " +
                    "ACTIVE_ONLY=${activeQueries}q/${"%.2f".format(activeMs)}ms, " +
                    "ARCHIVED_ONLY=${archivedQueries}q/${"%.2f".format(archivedMs)}ms",
            )

            assertEquals(25, allRes.records.size)
            assertEquals(25, activeRes.records.size)
            assertEquals(5, archivedRes.records.size)
            assertFalse(archivedRes.records.any { it.threadId < 90_000L })
            assertEquals(1, allQueries)
            assertEquals(1, activeQueries)
            assertEquals(1, archivedQueries)
        }

    private suspend fun bulkInsertTriageStates(
        count: Int,
        startThreadId: Long,
        isArchived: Boolean,
    ) {
        val triageDao = db.threadTriageStateDao()
        for (i in 0 until count) {
            triageDao.upsert(
                ThreadTriageStateEntity(
                    threadKey = "thread:${startThreadId + i}",
                    isArchived = isArchived,
                    updatedAtMillis = 1_000_000L + i,
                ),
            )
        }
    }

    private suspend fun bulkInsertProviderBackedMessages(
        count: Int,
        startId: Long,
        startThreadId: Long,
        startTimestamp: Long,
    ) {
        val vaultTrashDao = db.vaultTrashDao()
        for (i in 0 until count) {
            val id = startId + i
            val threadId = startThreadId + i
            val ts = startTimestamp + i * 1_000L
            val address = "+1555${(1_000_000 + i).toString().padStart(7, '0')}"
            vaultTrashDao.insertMessageMeta(
                MessageMetaEntity(
                    messageMetaId = id,
                    threadId = threadId,
                    address = address,
                    protocol = MessageProtocol.SMS,
                    providerMessageId = id,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = ts,
                    isRead = true,
                    displayTitle = address,
                    previewSummary = "Active message $i",
                    createdAtMillis = ts,
                    updatedAtMillis = ts,
                    isOutbound = false,
                ),
            )
        }
    }

    private fun explainPlan(query: SupportSQLiteQuery): String =
        buildString {
            db.openHelper.readableDatabase
                .query(
                    SimpleSQLiteQuery("EXPLAIN QUERY PLAN ${query.sql}", extractArgs(query)),
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        appendLine((0 until cursor.columnCount).joinToString(" | ") { cursor.getString(it).orEmpty() })
                    }
                }
        }

    private fun extractArgs(query: SupportSQLiteQuery): Array<Any?> {
        val args = arrayOfNulls<Any?>(query.argCount)
        query.bindTo(
            object : androidx.sqlite.db.SupportSQLiteProgram {
                override fun bindNull(index: Int) {
                    args[index - 1] = null
                }

                override fun bindLong(
                    index: Int,
                    value: Long,
                ) {
                    args[index - 1] = value
                }

                override fun bindDouble(
                    index: Int,
                    value: Double,
                ) {
                    args[index - 1] = value
                }

                override fun bindString(
                    index: Int,
                    value: String,
                ) {
                    args[index - 1] = value
                }

                override fun bindBlob(
                    index: Int,
                    value: ByteArray,
                ) {
                    args[index - 1] = value
                }

                override fun clearBindings() = Unit

                override fun close() = Unit
            },
        )
        return args
    }

    private suspend fun seedMessage(
        id: Long,
        threadId: Long,
        timestampMillis: Long,
        address: String,
        preview: String = "Message $id",
    ): Long {
        db.vaultTrashDao().insertMessageMeta(
            MessageMetaEntity(
                messageMetaId = id,
                threadId = threadId,
                address = address,
                protocol = MessageProtocol.SMS,
                providerMessageId = id,
                storageState = MessageStorageState.PROVIDER_BACKED,
                timestampMillis = timestampMillis,
                isRead = true,
                displayTitle = address,
                previewSummary = preview,
                createdAtMillis = timestampMillis,
                updatedAtMillis = timestampMillis,
                isOutbound = false,
            ),
        )
        return id
    }

    private class ForbidFullTriageScanDao(
        private val delegate: ThreadTriageStateDao,
    ) : ThreadTriageStateDao by delegate {
        override suspend fun getAll(): List<ThreadTriageStateEntity> =
            throw AssertionError("Full thread_triage_state scan via getAll() must not be invoked during archive search")

        override fun observeAll(): Flow<List<ThreadTriageStateEntity>> =
            throw AssertionError("Full thread_triage_state observation via observeAll() must not be invoked during archive search")
    }

    private class CountingBoundedDao(
        private val delegate: BoundedMessageQueryDao,
    ) : BoundedMessageQueryDao by delegate {
        val archivedThreadsPageCalls = AtomicInteger(0)
        val generalFilteredPageCalls = AtomicInteger(0)
        val groupedRawScanCalls = AtomicInteger(0)

        fun reset() {
            archivedThreadsPageCalls.set(0)
            generalFilteredPageCalls.set(0)
            groupedRawScanCalls.set(0)
        }

        fun totalPageQueries(): Int = archivedThreadsPageCalls.get() + generalFilteredPageCalls.get()

        override suspend fun queryProviderBackedArchivedThreadsFilteredPage(
            archivedThreadIds: List<Long>,
            minTimestampMillis: Long?,
            maxTimestampMillis: Long?,
            simSlot: Int?,
            hasFallbackSubIds: Boolean,
            fallbackSubIds: List<Int>,
            hasExcludedVaultAddresses: Boolean,
            excludedVaultAddresses: List<String>,
            attachmentsOnly: Boolean,
            imagesOnly: Boolean,
            unreadOnly: Boolean,
            contactFilterPattern: String?,
            isOutbound: Boolean?,
            category: String?,
            customFolderName: String?,
            starredOnly: Boolean,
            cursorTimestampMillis: Long?,
            cursorMessageMetaId: Long,
            limit: Int,
        ): List<MessageMetaEntity> {
            archivedThreadsPageCalls.incrementAndGet()
            return delegate.queryProviderBackedArchivedThreadsFilteredPage(
                archivedThreadIds = archivedThreadIds,
                minTimestampMillis = minTimestampMillis,
                maxTimestampMillis = maxTimestampMillis,
                simSlot = simSlot,
                hasFallbackSubIds = hasFallbackSubIds,
                fallbackSubIds = fallbackSubIds,
                hasExcludedVaultAddresses = hasExcludedVaultAddresses,
                excludedVaultAddresses = excludedVaultAddresses,
                attachmentsOnly = attachmentsOnly,
                imagesOnly = imagesOnly,
                unreadOnly = unreadOnly,
                contactFilterPattern = contactFilterPattern,
                isOutbound = isOutbound,
                category = category,
                customFolderName = customFolderName,
                starredOnly = starredOnly,
                cursorTimestampMillis = cursorTimestampMillis,
                cursorMessageMetaId = cursorMessageMetaId,
                limit = limit,
            )
        }

        override suspend fun queryProviderBackedArchivedThreadsFilteredWithBodyPage(
            archivedThreadIds: List<Long>,
            minTimestampMillis: Long?,
            maxTimestampMillis: Long?,
            simSlot: Int?,
            hasFallbackSubIds: Boolean,
            fallbackSubIds: List<Int>,
            hasExcludedVaultAddresses: Boolean,
            excludedVaultAddresses: List<String>,
            attachmentsOnly: Boolean,
            imagesOnly: Boolean,
            unreadOnly: Boolean,
            contactFilterPattern: String?,
            isOutbound: Boolean?,
            amountOnly: Boolean,
            linksOnly: Boolean,
            category: String?,
            customFolderName: String?,
            starredOnly: Boolean,
            cursorTimestampMillis: Long?,
            cursorMessageMetaId: Long,
            limit: Int,
        ): List<ProviderBackedSearchRow> {
            archivedThreadsPageCalls.incrementAndGet()
            return delegate.queryProviderBackedArchivedThreadsFilteredWithBodyPage(
                archivedThreadIds = archivedThreadIds,
                minTimestampMillis = minTimestampMillis,
                maxTimestampMillis = maxTimestampMillis,
                simSlot = simSlot,
                hasFallbackSubIds = hasFallbackSubIds,
                fallbackSubIds = fallbackSubIds,
                hasExcludedVaultAddresses = hasExcludedVaultAddresses,
                excludedVaultAddresses = excludedVaultAddresses,
                attachmentsOnly = attachmentsOnly,
                imagesOnly = imagesOnly,
                unreadOnly = unreadOnly,
                contactFilterPattern = contactFilterPattern,
                isOutbound = isOutbound,
                amountOnly = amountOnly,
                linksOnly = linksOnly,
                category = category,
                customFolderName = customFolderName,
                starredOnly = starredOnly,
                cursorTimestampMillis = cursorTimestampMillis,
                cursorMessageMetaId = cursorMessageMetaId,
                limit = limit,
            )
        }

        override suspend fun queryProviderBackedFilteredPage(
            minTimestampMillis: Long?,
            maxTimestampMillis: Long?,
            simSlot: Int?,
            hasFallbackSubIds: Boolean,
            fallbackSubIds: List<Int>,
            hasExcludedVaultAddresses: Boolean,
            excludedVaultAddresses: List<String>,
            attachmentsOnly: Boolean,
            imagesOnly: Boolean,
            unreadOnly: Boolean,
            contactFilterPattern: String?,
            isOutbound: Boolean?,
            category: String?,
            customFolderName: String?,
            starredOnly: Boolean,
            archiveFilterMode: Int,
            archivedThreadIds: List<Long>,
            cursorTimestampMillis: Long?,
            cursorMessageMetaId: Long,
            limit: Int,
        ): List<MessageMetaEntity> {
            generalFilteredPageCalls.incrementAndGet()
            return delegate.queryProviderBackedFilteredPage(
                minTimestampMillis = minTimestampMillis,
                maxTimestampMillis = maxTimestampMillis,
                simSlot = simSlot,
                hasFallbackSubIds = hasFallbackSubIds,
                fallbackSubIds = fallbackSubIds,
                hasExcludedVaultAddresses = hasExcludedVaultAddresses,
                excludedVaultAddresses = excludedVaultAddresses,
                attachmentsOnly = attachmentsOnly,
                imagesOnly = imagesOnly,
                unreadOnly = unreadOnly,
                contactFilterPattern = contactFilterPattern,
                isOutbound = isOutbound,
                category = category,
                customFolderName = customFolderName,
                starredOnly = starredOnly,
                archiveFilterMode = archiveFilterMode,
                archivedThreadIds = archivedThreadIds,
                cursorTimestampMillis = cursorTimestampMillis,
                cursorMessageMetaId = cursorMessageMetaId,
                limit = limit,
            )
        }

        override suspend fun queryProviderBackedGroupedCandidatesRaw(query: SupportSQLiteQuery): List<MessageMetaEntity> {
            groupedRawScanCalls.incrementAndGet()
            return delegate.queryProviderBackedGroupedCandidatesRaw(query)
        }
    }
}
