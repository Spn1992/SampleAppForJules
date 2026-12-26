package com.mysmsapp.privatesms.feature.search

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BoundedMessageQueryDao
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ProviderBackedConversationSearchRow
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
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

    @Suppress("TooManyFunctions")
    private class SpyGroupedDao(
        private val delegate: BoundedMessageQueryDao,
    ) : BoundedMessageQueryDao by delegate {
        var metadataGroupedCalls = 0
        var bodyGroupedCalls = 0

        override suspend fun queryProviderBackedFilteredGroupedPageDesc(
            minTimestampMillis: Long?,
            maxTimestampMillis: Long?,
            simSlot: Int?,
            hasFallbackSubIds: Boolean,
            fallbackSubIds: List<Int>,
            attachmentsOnly: Boolean,
            imagesOnly: Boolean,
            unreadOnly: Boolean,
            contactFilterPattern: String?,
            isOutbound: Boolean?,
            category: String?,
            customFolderName: String?,
            starredOnly: Boolean,
            cursorTimestampMillis: Long?,
            cursorThreadId: Long,
            limit: Int,
        ): List<ProviderBackedConversationSearchRow> {
            metadataGroupedCalls++
            return delegate.queryProviderBackedFilteredGroupedPageDesc(
                minTimestampMillis,
                maxTimestampMillis,
                simSlot,
                hasFallbackSubIds,
                fallbackSubIds,
                attachmentsOnly,
                imagesOnly,
                unreadOnly,
                contactFilterPattern,
                isOutbound,
                category,
                customFolderName,
                starredOnly,
                cursorTimestampMillis,
                cursorThreadId,
                limit,
            )
        }

        override suspend fun queryProviderBackedFilteredGroupedPageAsc(
            minTimestampMillis: Long?,
            maxTimestampMillis: Long?,
            simSlot: Int?,
            hasFallbackSubIds: Boolean,
            fallbackSubIds: List<Int>,
            attachmentsOnly: Boolean,
            imagesOnly: Boolean,
            unreadOnly: Boolean,
            contactFilterPattern: String?,
            isOutbound: Boolean?,
            category: String?,
            customFolderName: String?,
            starredOnly: Boolean,
            cursorTimestampMillis: Long?,
            cursorThreadId: Long,
            limit: Int,
        ): List<ProviderBackedConversationSearchRow> {
            metadataGroupedCalls++
            return delegate.queryProviderBackedFilteredGroupedPageAsc(
                minTimestampMillis,
                maxTimestampMillis,
                simSlot,
                hasFallbackSubIds,
                fallbackSubIds,
                attachmentsOnly,
                imagesOnly,
                unreadOnly,
                contactFilterPattern,
                isOutbound,
                category,
                customFolderName,
                starredOnly,
                cursorTimestampMillis,
                cursorThreadId,
                limit,
            )
        }

        override suspend fun queryProviderBackedOutboundFilteredGroupedPageDesc(
            isOutbound: Boolean,
            minTimestampMillis: Long?,
            maxTimestampMillis: Long?,
            simSlot: Int?,
            hasFallbackSubIds: Boolean,
            fallbackSubIds: List<Int>,
            attachmentsOnly: Boolean,
            imagesOnly: Boolean,
            unreadOnly: Boolean,
            contactFilterPattern: String?,
            category: String?,
            customFolderName: String?,
            starredOnly: Boolean,
            cursorTimestampMillis: Long?,
            cursorThreadId: Long,
            limit: Int,
        ): List<ProviderBackedConversationSearchRow> {
            metadataGroupedCalls++
            return delegate.queryProviderBackedOutboundFilteredGroupedPageDesc(
                isOutbound,
                minTimestampMillis,
                maxTimestampMillis,
                simSlot,
                hasFallbackSubIds,
                fallbackSubIds,
                attachmentsOnly,
                imagesOnly,
                unreadOnly,
                contactFilterPattern,
                category,
                customFolderName,
                starredOnly,
                cursorTimestampMillis,
                cursorThreadId,
                limit,
            )
        }

        override suspend fun queryProviderBackedOutboundFilteredGroupedPageAsc(
            isOutbound: Boolean,
            minTimestampMillis: Long?,
            maxTimestampMillis: Long?,
            simSlot: Int?,
            hasFallbackSubIds: Boolean,
            fallbackSubIds: List<Int>,
            attachmentsOnly: Boolean,
            imagesOnly: Boolean,
            unreadOnly: Boolean,
            contactFilterPattern: String?,
            category: String?,
            customFolderName: String?,
            starredOnly: Boolean,
            cursorTimestampMillis: Long?,
            cursorThreadId: Long,
            limit: Int,
        ): List<ProviderBackedConversationSearchRow> {
            metadataGroupedCalls++
            return delegate.queryProviderBackedOutboundFilteredGroupedPageAsc(
                isOutbound,
                minTimestampMillis,
                maxTimestampMillis,
                simSlot,
                hasFallbackSubIds,
                fallbackSubIds,
                attachmentsOnly,
                imagesOnly,
                unreadOnly,
                contactFilterPattern,
                category,
                customFolderName,
                starredOnly,
                cursorTimestampMillis,
                cursorThreadId,
                limit,
            )
        }

        override suspend fun queryProviderBackedFilteredWithBodyGroupedPageDesc(
            minTimestampMillis: Long?,
            maxTimestampMillis: Long?,
            simSlot: Int?,
            hasFallbackSubIds: Boolean,
            fallbackSubIds: List<Int>,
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
            cursorThreadId: Long,
            limit: Int,
        ): List<ProviderBackedConversationSearchRow> {
            bodyGroupedCalls++
            return delegate.queryProviderBackedFilteredWithBodyGroupedPageDesc(
                minTimestampMillis,
                maxTimestampMillis,
                simSlot,
                hasFallbackSubIds,
                fallbackSubIds,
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
                cursorThreadId,
                limit,
            )
        }

        override suspend fun queryProviderBackedFilteredWithBodyGroupedPageAsc(
            minTimestampMillis: Long?,
            maxTimestampMillis: Long?,
            simSlot: Int?,
            hasFallbackSubIds: Boolean,
            fallbackSubIds: List<Int>,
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
            cursorThreadId: Long,
            limit: Int,
        ): List<ProviderBackedConversationSearchRow> {
            bodyGroupedCalls++
            return delegate.queryProviderBackedFilteredWithBodyGroupedPageAsc(
                minTimestampMillis,
                maxTimestampMillis,
                simSlot,
                hasFallbackSubIds,
                fallbackSubIds,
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
                cursorThreadId,
                limit,
            )
        }

        override suspend fun queryProviderBackedOutboundFilteredWithBodyGroupedPageDesc(
            isOutbound: Boolean,
            minTimestampMillis: Long?,
            maxTimestampMillis: Long?,
            simSlot: Int?,
            hasFallbackSubIds: Boolean,
            fallbackSubIds: List<Int>,
            attachmentsOnly: Boolean,
            imagesOnly: Boolean,
            unreadOnly: Boolean,
            contactFilterPattern: String?,
            amountOnly: Boolean,
            linksOnly: Boolean,
            category: String?,
            customFolderName: String?,
            starredOnly: Boolean,
            cursorTimestampMillis: Long?,
            cursorThreadId: Long,
            limit: Int,
        ): List<ProviderBackedConversationSearchRow> {
            bodyGroupedCalls++
            return delegate.queryProviderBackedOutboundFilteredWithBodyGroupedPageDesc(
                isOutbound,
                minTimestampMillis,
                maxTimestampMillis,
                simSlot,
                hasFallbackSubIds,
                fallbackSubIds,
                attachmentsOnly,
                imagesOnly,
                unreadOnly,
                contactFilterPattern,
                amountOnly,
                linksOnly,
                category,
                customFolderName,
                starredOnly,
                cursorTimestampMillis,
                cursorThreadId,
                limit,
            )
        }

        override suspend fun queryProviderBackedOutboundFilteredWithBodyGroupedPageAsc(
            isOutbound: Boolean,
            minTimestampMillis: Long?,
            maxTimestampMillis: Long?,
            simSlot: Int?,
            hasFallbackSubIds: Boolean,
            fallbackSubIds: List<Int>,
            attachmentsOnly: Boolean,
            imagesOnly: Boolean,
            unreadOnly: Boolean,
            contactFilterPattern: String?,
            amountOnly: Boolean,
            linksOnly: Boolean,
            category: String?,
            customFolderName: String?,
            starredOnly: Boolean,
            cursorTimestampMillis: Long?,
            cursorThreadId: Long,
            limit: Int,
        ): List<ProviderBackedConversationSearchRow> {
            bodyGroupedCalls++
            return delegate.queryProviderBackedOutboundFilteredWithBodyGroupedPageAsc(
                isOutbound,
                minTimestampMillis,
                maxTimestampMillis,
                simSlot,
                hasFallbackSubIds,
                fallbackSubIds,
                attachmentsOnly,
                imagesOnly,
                unreadOnly,
                contactFilterPattern,
                amountOnly,
                linksOnly,
                category,
                customFolderName,
                starredOnly,
                cursorTimestampMillis,
                cursorThreadId,
                limit,
            )
        }
    }
}
