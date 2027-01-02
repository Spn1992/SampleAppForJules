@file:Suppress("LongMethod")

package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteQuery
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.BoundedMessageQueryDao
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ProviderBackedSearchRow
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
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
class BatchedGroupedReconciliationTest {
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
        displayTitle: String = address,
        attachmentCount: Int = 0,
        mmsPhotoCount: Int = 0,
        protocol: MessageProtocol = MessageProtocol.SMS,
    ): Long {
        val id =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = threadId,
                    address = address,
                    protocol = protocol,
                    providerMessageId = timestampMillis,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = timestampMillis,
                    isRead = true,
                    displayTitle = displayTitle,
                    previewSummary = body,
                    attachmentCount = attachmentCount,
                    mmsPhotoCount = mmsPhotoCount,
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
                displayTitle = displayTitle,
                searchableBody = body,
            ),
        )
        return id
    }

    private fun createRepository(
        boundedDao: BoundedMessageQueryDao = db.boundedMessageQueryDao(),
        contactsResolver: ContactsResolver? = null,
    ): MessageSearchRepository =
        if (contactsResolver != null) {
            MessageSearchRepository(
                dao = db.vaultTrashDao(),
                boundedQueryDao = boundedDao,
                recentSearchQueryDao = db.recentSearchQueryDao(),
                classificationAuditDao = db.classificationAuditDao(),
                activeSimProvider = EmptyActiveSimProvider,
                starredMessageDao = db.starredMessageDao(),
                contactsResolver = contactsResolver,
                singleMessageOverrideDao = db.singleMessageOverrideDao(),
            )
        } else {
            MessageSearchRepository(
                dao = db.vaultTrashDao(),
                boundedQueryDao = boundedDao,
                activeSimProvider = EmptyActiveSimProvider,
                appMetadataDao = db.appMetadataDao(),
                database = db,
            )
        }

    @Test
    fun groupedReconciliation_amountAndLinksFilters_matchExactCountsRepresentativesAndPagination() =
        runTest {
            val base = 1_770_000_000_000L
            // Thread 10: 1 valid amount + 1 false-positive SQL substring ("rs" without digits)
            val t10Amt = insertMessage(10L, "Bank", "alert paid Rs 250.00", base + 1_000L)
            insertMessage(10L, "Bank", "alert orders processed", base + 5_000L)

            // Thread 20: 2 valid amounts
            val t20Old = insertMessage(20L, "Card", "alert spent $19.99", base + 2_000L)
            val t20New = insertMessage(20L, "Card", "alert spent $89.50", base + 6_000L)

            // Thread 30: only link, no valid amount
            val t30Link = insertMessage(30L, "Shop", "alert track https://shop.example.com/order", base + 7_000L)
            insertMessage(30L, "Shop", "alert order.complain not a link", base + 8_000L)

            val spyDao = SpyReconciliationDao(db.boundedMessageQueryDao())
            val repo = createRepository(boundedDao = spyDao)

            // Amount DESC pagination (pageSize = 1)
            val amtDescP1 =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "alert",
                    filters =
                        SearchFilterCriteria(
                            amountOnly = true,
                            resultGrouping = SearchResultGrouping.CONVERSATIONS,
                            sortOrder = SearchSortOrder.NEWEST_FIRST,
                        ),
                    pageSize = 1,
                )
            assertEquals(listOf(20L), amtDescP1.conversationGroups.map { it.threadId })
            assertEquals(
                t20New,
                amtDescP1.conversationGroups
                    .single()
                    .representative.messageMetaId,
            )
            assertEquals(2, amtDescP1.conversationGroups.single().matchCount)
            assertTrue(amtDescP1.hasMore)

            val amtDescP2 =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "alert",
                    filters =
                        SearchFilterCriteria(
                            amountOnly = true,
                            resultGrouping = SearchResultGrouping.CONVERSATIONS,
                            sortOrder = SearchSortOrder.NEWEST_FIRST,
                        ),
                    pageSize = 1,
                    cursorTimestampMillis = amtDescP1.nextCursorTimestampMillis,
                    cursorThreadId = amtDescP1.nextCursorThreadId!!,
                )
            assertEquals(listOf(10L), amtDescP2.conversationGroups.map { it.threadId })
            assertEquals(
                t10Amt,
                amtDescP2.conversationGroups
                    .single()
                    .representative.messageMetaId,
            )
            assertEquals(1, amtDescP2.conversationGroups.single().matchCount)

            // Amount ASC
            val amtAsc =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "alert",
                    filters =
                        SearchFilterCriteria(
                            amountOnly = true,
                            resultGrouping = SearchResultGrouping.CONVERSATIONS,
                            sortOrder = SearchSortOrder.OLDEST_FIRST,
                        ),
                    pageSize = 10,
                )
            assertEquals(listOf(10L, 20L), amtAsc.conversationGroups.map { it.threadId })
            assertEquals(t20Old, amtAsc.conversationGroups[1].representative.messageMetaId)
            assertEquals(2, amtAsc.conversationGroups[1].matchCount)

            // Links DESC
            val linksDesc =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "alert",
                    filters =
                        SearchFilterCriteria(
                            linksOnly = true,
                            resultGrouping = SearchResultGrouping.CONVERSATIONS,
                            sortOrder = SearchSortOrder.NEWEST_FIRST,
                        ),
                    pageSize = 10,
                )
            assertEquals(listOf(30L), linksDesc.conversationGroups.map { it.threadId })
            assertEquals(
                t30Link,
                linksDesc.conversationGroups
                    .single()
                    .representative.messageMetaId,
            )
            assertEquals(1, linksDesc.conversationGroups.single().matchCount)

            assertEquals(0, spyDao.singleThreadCalls)
            assertTrue(spyDao.batchedThreadCalls > 0)
        }

    @Test
    fun groupedReconciliation_videosAndNonSqlContactFilter_reconcileAccuratelyAcrossSortOrders() =
        runTest {
            val base = 1_770_000_000_000L
            // Video MMS vs non-video attachment
            val t10VidOld =
                insertMessage(
                    threadId = 10L,
                    address = "+15550001010",
                    displayTitle = "José García",
                    body = "holiday clip.mp4",
                    timestampMillis = base + 1_000L,
                    attachmentCount = 1,
                    protocol = MessageProtocol.MMS,
                )
            val t10VidNew =
                insertMessage(
                    threadId = 10L,
                    address = "+15550001010",
                    displayTitle = "José García",
                    body = "mms video attached",
                    timestampMillis = base + 4_000L,
                    attachmentCount = 1,
                    protocol = MessageProtocol.MMS,
                )
            insertMessage(
                threadId = 20L,
                address = "+15550002020",
                displayTitle = "Alice",
                body = "pdf invoice attached",
                timestampMillis = base + 5_000L,
                attachmentCount = 1,
                protocol = MessageProtocol.MMS,
            )
            val t30Contact =
                insertMessage(
                    threadId = 30L,
                    address = "+15550003030",
                    displayTitle = "José Morales",
                    body = "plain text note",
                    timestampMillis = base + 6_000L,
                )

            val spyDao = SpyReconciliationDao(db.boundedMessageQueryDao())
            val repo = createRepository(boundedDao = spyDao)

            // VIDEOS DESC & ASC
            val videosDesc =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters =
                        SearchFilterCriteria(
                            mediaFilter = SearchMediaFilter.VIDEOS,
                            resultGrouping = SearchResultGrouping.CONVERSATIONS,
                            sortOrder = SearchSortOrder.NEWEST_FIRST,
                        ),
                    pageSize = 10,
                )
            assertEquals(listOf(10L), videosDesc.conversationGroups.map { it.threadId })
            assertEquals(
                t10VidNew,
                videosDesc.conversationGroups
                    .single()
                    .representative.messageMetaId,
            )
            assertEquals(2, videosDesc.conversationGroups.single().matchCount)

            val videosAsc =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters =
                        SearchFilterCriteria(
                            mediaFilter = SearchMediaFilter.VIDEOS,
                            resultGrouping = SearchResultGrouping.CONVERSATIONS,
                            sortOrder = SearchSortOrder.OLDEST_FIRST,
                        ),
                    pageSize = 10,
                )
            assertEquals(listOf(10L), videosAsc.conversationGroups.map { it.threadId })
            assertEquals(
                t10VidOld,
                videosAsc.conversationGroups
                    .single()
                    .representative.messageMetaId,
            )
            assertEquals(2, videosAsc.conversationGroups.single().matchCount)

            // Non-SQL contactFilter (non-ASCII -> params.contactFilterPattern == null)
            val contactDesc =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters =
                        SearchFilterCriteria(
                            contactFilter = "José",
                            resultGrouping = SearchResultGrouping.CONVERSATIONS,
                            sortOrder = SearchSortOrder.NEWEST_FIRST,
                        ),
                    pageSize = 10,
                )
            assertEquals(listOf(30L, 10L), contactDesc.conversationGroups.map { it.threadId })
            assertEquals(t30Contact, contactDesc.conversationGroups[0].representative.messageMetaId)
            assertEquals(1, contactDesc.conversationGroups[0].matchCount)
            assertEquals(t10VidNew, contactDesc.conversationGroups[1].representative.messageMetaId)
            assertEquals(2, contactDesc.conversationGroups[1].matchCount)

            assertEquals(0, spyDao.singleThreadCalls)
        }

    @Test
    fun groupedReconciliation_senderTypeFilter_resolvesSavedContactsOncePerBatch() =
        runTest {
            val base = 1_770_000_000_000L
            val savedAddresses = mutableSetOf<String>()
            for (i in 1..12) {
                val addr = "+1555100${i.toString().padStart(4, '0')}"
                if (i % 2 == 0) savedAddresses += addr
                insertMessage(i.toLong(), addr, "ping $i", base + i * 1_000L)
            }

            val countingResolver = CountingContactsResolver(savedAddresses)
            val spyDao = SpyReconciliationDao(db.boundedMessageQueryDao())
            val repo = createRepository(boundedDao = spyDao, contactsResolver = countingResolver)

            val savedResults =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters =
                        SearchFilterCriteria(
                            senderTypeFilter = SearchSenderTypeFilter.KNOWN,
                            resultGrouping = SearchResultGrouping.CONVERSATIONS,
                            sortOrder = SearchSortOrder.NEWEST_FIRST,
                        ),
                    pageSize = 20,
                )
            assertEquals(listOf(12L, 10L, 8L, 6L, 4L, 2L), savedResults.conversationGroups.map { it.threadId })
            assertEquals(
                "Expected a single batched saved-contact lookup across all unseen addresses",
                1,
                countingResolver.batchLookupCalls,
            )
            assertEquals(12, countingResolver.lastBatchSize)
            assertEquals(1, spyDao.batchedThreadCalls)
            assertEquals(0, spyDao.singleThreadCalls)

            countingResolver.batchLookupCalls = 0
            val unknownResults =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters =
                        SearchFilterCriteria(
                            senderTypeFilter = SearchSenderTypeFilter.UNKNOWN,
                            resultGrouping = SearchResultGrouping.CONVERSATIONS,
                            sortOrder = SearchSortOrder.OLDEST_FIRST,
                        ),
                    pageSize = 20,
                )
            assertEquals(listOf(1L, 3L, 5L, 7L, 9L, 11L), unknownResults.conversationGroups.map { it.threadId })
            assertEquals(1, countingResolver.batchLookupCalls)
        }

    @Test
    fun groupedReconciliation_draftsOnly_excludesIneligibleThreadsBeforeQueryingCandidates() =
        runTest {
            val base = 1_770_000_000_000L
            for (i in 1..10) {
                insertMessage(i.toLong(), "+1555200${i.toString().padStart(4, '0')}", "msg $i", base + i * 1_000L)
            }
            // Only thread 3 and thread 7 have active reply drafts.
            db.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = "reply_draft:thread:3",
                    metadataValue = "draft for 3",
                    createdAtEpochMillis = base,
                    updatedAtEpochMillis = base,
                ),
            )
            db.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = "reply_draft:thread:7",
                    metadataValue = "draft for 7",
                    createdAtEpochMillis = base,
                    updatedAtEpochMillis = base,
                ),
            )

            val spyDao = SpyReconciliationDao(db.boundedMessageQueryDao())
            val repo = createRepository(boundedDao = spyDao)

            val draftResults =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters =
                        SearchFilterCriteria(
                            draftsOnly = true,
                            resultGrouping = SearchResultGrouping.CONVERSATIONS,
                            sortOrder = SearchSortOrder.NEWEST_FIRST,
                        ),
                    pageSize = 20,
                )
            assertEquals(listOf(7L, 3L), draftResults.conversationGroups.map { it.threadId })
            assertEquals(1, spyDao.batchedThreadCalls)
            assertEquals(0, spyDao.singleThreadCalls)
            assertEquals(
                "Expected only draft-eligible thread IDs to be queried",
                setOf(3L, 7L),
                spyDao.queriedBatchedThreadIds.toSet(),
            )
        }

    @Test
    fun groupedReconciliation_highVolumeThread_continuesReconcilingAcrossMultiplePagesForExactCounts() =
        runTest {
            val base = 1_770_000_000_000L
            // Thread 100: 230 candidate messages (> DEFAULT_PAGE_LIMIT = 200).
            // Messages 1..25 (oldest) and 226..230 (newest) contain valid amounts; 26..225 only contain "rs" false positive.
            var oldestAmountId = 0L
            var newestAmountId = 0L
            for (i in 1..230) {
                val ts = base + i * 1_000L
                val isValidAmount = i <= 25 || i > 225
                val body = if (isValidAmount) "billing paid Rs $i" else "billing orders update $i"
                val id = insertMessage(100L, "HighVolBank", body, ts)
                if (i == 1) oldestAmountId = id
                if (i == 230) newestAmountId = id
            }
            // Thread 200: standard low-volume thread with 1 valid amount
            val t200Id = insertMessage(200L, "SmallBank", "billing paid Rs 50", base + 500_000L)

            val spyDao = SpyReconciliationDao(db.boundedMessageQueryDao())
            val repo = createRepository(boundedDao = spyDao)

            val desc =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "billing",
                    filters =
                        SearchFilterCriteria(
                            amountOnly = true,
                            resultGrouping = SearchResultGrouping.CONVERSATIONS,
                            sortOrder = SearchSortOrder.NEWEST_FIRST,
                        ),
                    pageSize = 10,
                )
            assertEquals(listOf(200L, 100L), desc.conversationGroups.map { it.threadId })
            assertEquals(t200Id, desc.conversationGroups[0].representative.messageMetaId)
            assertEquals(1, desc.conversationGroups[0].matchCount)
            assertEquals(newestAmountId, desc.conversationGroups[1].representative.messageMetaId)
            assertEquals(30, desc.conversationGroups[1].matchCount)

            val asc =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "billing",
                    filters =
                        SearchFilterCriteria(
                            amountOnly = true,
                            resultGrouping = SearchResultGrouping.CONVERSATIONS,
                            sortOrder = SearchSortOrder.OLDEST_FIRST,
                        ),
                    pageSize = 10,
                )
            assertEquals(listOf(100L, 200L), asc.conversationGroups.map { it.threadId })
            assertEquals(oldestAmountId, asc.conversationGroups[0].representative.messageMetaId)
            assertEquals(30, asc.conversationGroups[0].matchCount)
            assertEquals(t200Id, asc.conversationGroups[1].representative.messageMetaId)
            assertEquals(1, asc.conversationGroups[1].matchCount)
        }

    @Test
    fun groupedReconciliation_fiftyGroups_keepsBatchedQueryCountBoundedForBothNonFtsAndFts() =
        runTest {
            val base = 1_770_000_000_000L
            for (group in 1..50) {
                val threadId = group.toLong()
                insertMessage(threadId, "Vendor$group", "receipt paid $group.00 Rs $group", base + group * 2_000L)
                insertMessage(threadId, "Vendor$group", "receipt orders note", base + group * 2_000L + 500L)
            }

            // Non-FTS filtered grouped reconciliation
            val nonFtsSpy = SpyReconciliationDao(db.boundedMessageQueryDao())
            val nonFtsRepo = createRepository(boundedDao = nonFtsSpy)
            val nonFtsResults =
                nonFtsRepo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters =
                        SearchFilterCriteria(
                            amountOnly = true,
                            resultGrouping = SearchResultGrouping.CONVERSATIONS,
                            sortOrder = SearchSortOrder.NEWEST_FIRST,
                        ),
                    pageSize = 50,
                )
            assertEquals(50, nonFtsResults.conversationGroups.size)
            assertTrue(nonFtsResults.conversationGroups.all { it.matchCount == 1 })
            assertEquals(0, nonFtsSpy.singleThreadCalls)
            assertEquals(1, nonFtsSpy.batchedThreadCalls)

            // FTS filtered grouped reconciliation
            val ftsSpy = SpyReconciliationDao(db.boundedMessageQueryDao())
            val ftsRepo = createRepository(boundedDao = ftsSpy)
            val ftsResults =
                ftsRepo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "receipt",
                    filters =
                        SearchFilterCriteria(
                            amountOnly = true,
                            resultGrouping = SearchResultGrouping.CONVERSATIONS,
                            sortOrder = SearchSortOrder.NEWEST_FIRST,
                        ),
                    pageSize = 50,
                )
            assertEquals(50, ftsResults.conversationGroups.size)
            assertTrue(ftsResults.conversationGroups.all { it.matchCount == 1 })
            assertEquals(0, ftsSpy.singleThreadCalls)
            assertEquals(1, ftsSpy.batchedThreadCalls)

            val ftsExhausted =
                ftsRepo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "receipt",
                    filters =
                        SearchFilterCriteria(
                            amountOnly = true,
                            resultGrouping = SearchResultGrouping.CONVERSATIONS,
                            sortOrder = SearchSortOrder.NEWEST_FIRST,
                        ),
                    pageSize = 60,
                )
            assertEquals(50, ftsExhausted.conversationGroups.size)
            assertFalse(ftsExhausted.hasMore)
            assertEquals(0, ftsSpy.singleThreadCalls)
            assertEquals(2, ftsSpy.batchedThreadCalls)
        }

    private class CountingContactsResolver(
        private val savedAddresses: Set<String>,
    ) : ContactsResolver {
        var batchLookupCalls = 0
        var lastBatchSize = 0

        override fun hasReadContactsPermission(): Boolean = true

        override fun lookupByPhoneNumber(address: String): ContactSummary? = null

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> = emptyList()

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()

        override fun resolveSavedContactStatus(addresses: Collection<String>): Map<String, Boolean> {
            batchLookupCalls++
            lastBatchSize = addresses.size
            return addresses.associateWith { it in savedAddresses }
        }
    }

    @Suppress("TooManyFunctions", "LongParameterList")
    private class SpyReconciliationDao(
        private val delegate: BoundedMessageQueryDao,
    ) : BoundedMessageQueryDao by delegate {
        var singleThreadCalls = 0
        var batchedThreadCalls = 0
        val queriedBatchedThreadIds = mutableListOf<Long>()

        override suspend fun searchProviderBackedThreadFtsWithBodyRaw(query: SupportSQLiteQuery): List<ProviderBackedSearchRow> {
            singleThreadCalls++
            return delegate.searchProviderBackedThreadFtsWithBodyRaw(query)
        }

        override suspend fun searchProviderBackedThreadsFtsWithBodyRaw(query: SupportSQLiteQuery): List<ProviderBackedSearchRow> {
            batchedThreadCalls++
            queriedBatchedThreadIds += extractBatchedThreadIds(query)
            return delegate.searchProviderBackedThreadsFtsWithBodyRaw(query)
        }

        override suspend fun searchProviderBackedThreadFtsWithBodyPageDesc(
            threadId: Long,
            ftsQuery: String,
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
            singleThreadCalls++
            return delegate.searchProviderBackedThreadFtsWithBodyPageDesc(
                threadId,
                ftsQuery,
                minTimestampMillis,
                maxTimestampMillis,
                simSlot,
                hasFallbackSubIds,
                fallbackSubIds,
                hasExcludedVaultAddresses,
                excludedVaultAddresses,
                attachmentsOnly,
                imagesOnly,
                unreadOnly,
                contactFilterPattern,
                isOutbound,
                amountOnly,
                linksOnly,
                category,
                customFolderName,
                starredOnly,
                cursorTimestampMillis,
                cursorMessageMetaId,
                limit,
            )
        }

        override suspend fun searchProviderBackedThreadFtsWithBodyPageAsc(
            threadId: Long,
            ftsQuery: String,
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
            singleThreadCalls++
            return delegate.searchProviderBackedThreadFtsWithBodyPageAsc(
                threadId,
                ftsQuery,
                minTimestampMillis,
                maxTimestampMillis,
                simSlot,
                hasFallbackSubIds,
                fallbackSubIds,
                hasExcludedVaultAddresses,
                excludedVaultAddresses,
                attachmentsOnly,
                imagesOnly,
                unreadOnly,
                contactFilterPattern,
                isOutbound,
                amountOnly,
                linksOnly,
                category,
                customFolderName,
                starredOnly,
                cursorTimestampMillis,
                cursorMessageMetaId,
                limit,
            )
        }

        override suspend fun queryProviderBackedThreadFilteredWithBodyPageDesc(
            threadId: Long,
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
            singleThreadCalls++
            return delegate.queryProviderBackedThreadFilteredWithBodyPageDesc(
                threadId,
                minTimestampMillis,
                maxTimestampMillis,
                simSlot,
                hasFallbackSubIds,
                fallbackSubIds,
                hasExcludedVaultAddresses,
                excludedVaultAddresses,
                attachmentsOnly,
                imagesOnly,
                unreadOnly,
                contactFilterPattern,
                isOutbound,
                amountOnly,
                linksOnly,
                category,
                customFolderName,
                starredOnly,
                cursorTimestampMillis,
                cursorMessageMetaId,
                limit,
            )
        }

        override suspend fun queryProviderBackedThreadFilteredWithBodyPageAsc(
            threadId: Long,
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
            singleThreadCalls++
            return delegate.queryProviderBackedThreadFilteredWithBodyPageAsc(
                threadId,
                minTimestampMillis,
                maxTimestampMillis,
                simSlot,
                hasFallbackSubIds,
                fallbackSubIds,
                hasExcludedVaultAddresses,
                excludedVaultAddresses,
                attachmentsOnly,
                imagesOnly,
                unreadOnly,
                contactFilterPattern,
                isOutbound,
                amountOnly,
                linksOnly,
                category,
                customFolderName,
                starredOnly,
                cursorTimestampMillis,
                cursorMessageMetaId,
                limit,
            )
        }

        override suspend fun searchProviderBackedThreadsFtsWithBodyDesc(
            threadIds: List<Long>,
            ftsQuery: String,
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
            limit: Int,
        ): List<ProviderBackedSearchRow> {
            batchedThreadCalls++
            queriedBatchedThreadIds += threadIds
            return delegate.searchProviderBackedThreadsFtsWithBodyDesc(
                threadIds,
                ftsQuery,
                minTimestampMillis,
                maxTimestampMillis,
                simSlot,
                hasFallbackSubIds,
                fallbackSubIds,
                hasExcludedVaultAddresses,
                excludedVaultAddresses,
                attachmentsOnly,
                imagesOnly,
                unreadOnly,
                contactFilterPattern,
                isOutbound,
                amountOnly,
                linksOnly,
                category,
                customFolderName,
                starredOnly,
                limit,
            )
        }

        override suspend fun searchProviderBackedThreadsFtsWithBodyAsc(
            threadIds: List<Long>,
            ftsQuery: String,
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
            limit: Int,
        ): List<ProviderBackedSearchRow> {
            batchedThreadCalls++
            queriedBatchedThreadIds += threadIds
            return delegate.searchProviderBackedThreadsFtsWithBodyAsc(
                threadIds,
                ftsQuery,
                minTimestampMillis,
                maxTimestampMillis,
                simSlot,
                hasFallbackSubIds,
                fallbackSubIds,
                hasExcludedVaultAddresses,
                excludedVaultAddresses,
                attachmentsOnly,
                imagesOnly,
                unreadOnly,
                contactFilterPattern,
                isOutbound,
                amountOnly,
                linksOnly,
                category,
                customFolderName,
                starredOnly,
                limit,
            )
        }

        override suspend fun queryProviderBackedThreadsFilteredWithBodyDesc(
            threadIds: List<Long>,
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
            limit: Int,
        ): List<ProviderBackedSearchRow> {
            batchedThreadCalls++
            queriedBatchedThreadIds += threadIds
            return delegate.queryProviderBackedThreadsFilteredWithBodyDesc(
                threadIds,
                minTimestampMillis,
                maxTimestampMillis,
                simSlot,
                hasFallbackSubIds,
                fallbackSubIds,
                hasExcludedVaultAddresses,
                excludedVaultAddresses,
                attachmentsOnly,
                imagesOnly,
                unreadOnly,
                contactFilterPattern,
                isOutbound,
                amountOnly,
                linksOnly,
                category,
                customFolderName,
                starredOnly,
                limit,
            )
        }

        override suspend fun queryProviderBackedThreadsFilteredWithBodyAsc(
            threadIds: List<Long>,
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
            limit: Int,
        ): List<ProviderBackedSearchRow> {
            batchedThreadCalls++
            queriedBatchedThreadIds += threadIds
            return delegate.queryProviderBackedThreadsFilteredWithBodyAsc(
                threadIds,
                minTimestampMillis,
                maxTimestampMillis,
                simSlot,
                hasFallbackSubIds,
                fallbackSubIds,
                hasExcludedVaultAddresses,
                excludedVaultAddresses,
                attachmentsOnly,
                imagesOnly,
                unreadOnly,
                contactFilterPattern,
                isOutbound,
                amountOnly,
                linksOnly,
                category,
                customFolderName,
                starredOnly,
                limit,
            )
        }
    }
}
