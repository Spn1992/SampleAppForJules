package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class SearchScanCapAndAttachmentFilterTest {
    private lateinit var db: PrivateSmsDatabase

    private class RecordingContactsResolver(
        private val savedNumbers: Set<String>,
    ) : ContactsResolver {
        val requestedAddresses = mutableListOf<String>()
        var batchCallCount = 0

        override fun hasReadContactsPermission(): Boolean = true

        override fun lookupByPhoneNumber(address: String): ContactSummary? = null

        override fun resolveSavedContactStatus(addresses: Collection<String>): Map<String, Boolean> {
            batchCallCount++
            requestedAddresses += addresses
            return addresses.associateWith { it in savedNumbers }
        }

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> = emptyList()

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
    }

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
    fun executeBoundedSearch_stopsAtMaxScannedPages_andResumesWithoutDuplicatesOrSkippedRows() =
        runTest {
            val baseTime = 1_765_500_000_000L
            for (i in 1..60) {
                val body = if (i in 1..6 || i in 59..60) "Attached clip_$i.mp4" else "Regular attachment #$i"
                seedMessage(i.toLong(), baseTime + i * 1_000L, protocol = MessageProtocol.MMS, attachmentCount = 1, body = body)
            }
            seedMessage(
                900L,
                baseTime + 100_000L,
                protocol = MessageProtocol.MMS,
                storageState = MessageStorageState.VAULT_OWNED,
                attachmentCount = 1,
                body = "Vault clip.mp4",
            )
            seedMessage(
                901L,
                baseTime + 101_000L,
                protocol = MessageProtocol.MMS,
                storageState = MessageStorageState.TRASH_OWNED,
                attachmentCount = 1,
                body = "Trash clip.mp4",
            )

            var bodyPageCalls = 0
            val repo = createBoundedRepo(boundedDao = createCountingBodyDao { bodyPageCalls++ })
            val filters = SearchFilterCriteria(mediaFilter = SearchMediaFilter.VIDEOS)

            val firstBatch = repo.searchFilteredInboxMessagesWithMetadata("", filters, pageSize = 4)
            assertEquals(MessageSearchRepository.MAX_SCANNED_PAGES_PER_SEARCH, bodyPageCalls)
            assertEquals(listOf(60L, 59L), firstBatch.records.map { it.providerMessageId })
            assertTrue(firstBatch.hasMore)
            assertNotNull(firstBatch.nextCursorTimestampMillis)
            assertNotNull(firstBatch.nextCursorMessageMetaId)

            val allCollectedIds = firstBatch.records.map { it.providerMessageId }.toMutableList()
            var current = firstBatch
            var iterations = 0
            while (current.hasMore && iterations < 10) {
                iterations++
                current =
                    repo.searchFilteredInboxMessagesWithMetadata(
                        rawQuery = "",
                        filters = filters,
                        pageSize = 4,
                        cursorTimestampMillis = current.nextCursorTimestampMillis,
                        cursorMessageMetaId = current.nextCursorMessageMetaId ?: Long.MAX_VALUE,
                    )
                allCollectedIds += current.records.map { it.providerMessageId }
            }

            assertFalse(current.hasMore)
            assertNull(current.nextCursorTimestampMillis)
            assertEquals(listOf(60L, 59L, 6L, 5L, 4L, 3L, 2L, 1L), allCollectedIds)
            assertEquals(allCollectedIds.size, allCollectedIds.toSet().size)
        }

    @Test
    fun executeBoundedSearch_midPageSaturation_setsCursorAtLastProcessedRowWithoutSkipping() =
        runTest {
            val baseTime = 1_765_500_000_000L
            // 6 matching rows on identical/descending timestamps with pageSize = 4,
            // where row 6,5 match in page 1? Let's make page 1 have 2 matches (rows 10,9) and 2 non-matches (8,7),
            // and page 2 have 4 matches (rows 6,5,4,3) -> saturates mid-page at row 5 (index 1)!
            for (i in 1..10) {
                val isVideo = i !in 7..8
                seedMessage(
                    providerId = i.toLong(),
                    timestampMillis = baseTime + i * 1_000L,
                    protocol = MessageProtocol.MMS,
                    attachmentCount = 1,
                    body = if (isVideo) "MMS video #$i" else "Plain photo #$i",
                )
            }

            val repo = createBoundedRepo()
            val filters = SearchFilterCriteria(mediaFilter = SearchMediaFilter.VIDEOS)

            val batch1 = repo.searchFilteredInboxMessagesWithMetadata("", filters, pageSize = 4)
            assertEquals(listOf(10L, 9L, 6L, 5L), batch1.records.map { it.providerMessageId })
            assertTrue(batch1.hasMore)
            assertEquals(baseTime + 5_000L, batch1.nextCursorTimestampMillis)

            val batch2 =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = filters,
                    pageSize = 4,
                    cursorTimestampMillis = batch1.nextCursorTimestampMillis,
                    cursorMessageMetaId = batch1.nextCursorMessageMetaId ?: Long.MAX_VALUE,
                )
            assertEquals(listOf(4L, 3L, 2L, 1L), batch2.records.map { it.providerMessageId })
        }

    @Test
    fun executeBoundedSearch_deduplicatesContactsResolverLookupsAcrossPages() =
        runTest {
            val baseTime = 1_765_500_000_000L
            val addresses = listOf("+15550000001", "+15550000002", "+15550000003")
            // Seed 24 messages cycling across 3 addresses (pageSize = 4 -> 6 pages scanned)
            // Only +15550000001 is saved, and we put it only on the oldest 2 rows so multiple pages are scanned
            for (i in 1..24) {
                val address = if (i <= 2) addresses[0] else addresses[1 + (i % 2)]
                seedMessage(
                    providerId = i.toLong(),
                    timestampMillis = baseTime + i * 1_000L,
                    address = address,
                    body = "Message #$i",
                )
            }

            val recordingResolver = RecordingContactsResolver(savedNumbers = setOf(addresses[0]))
            val repo = createBoundedRepo(contactsResolver = recordingResolver)

            val result =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(senderTypeFilter = SearchSenderTypeFilter.KNOWN),
                    pageSize = 4,
                )

            assertEquals(listOf(2L, 1L), result.records.map { it.providerMessageId })
            // Every distinct address must be looked up at most once across all scanned pages
            assertEquals(recordingResolver.requestedAddresses.size, recordingResolver.requestedAddresses.toSet().size)
            assertEquals(addresses.toSet(), recordingResolver.requestedAddresses.toSet())
        }

    @Test
    fun attachmentsOnly_andMediaFilters_excludeZeroAttachmentMmsRows_inBoundedAndUnboundedSearch() =
        runTest {
            val baseTime = 1_765_500_000_000L
            seedMessage(
                1L,
                baseTime + 1_000L,
                protocol = MessageProtocol.MMS,
                attachmentCount = 0,
                mmsPhotoCount = 0,
                body = "MMS video deleted clip.mp4",
            )
            seedMessage(
                2L,
                baseTime + 2_000L,
                protocol = MessageProtocol.MMS,
                attachmentCount = 1,
                mmsPhotoCount = 0,
                body = "MMS video clip.mp4",
            )
            seedMessage(3L, baseTime + 3_000L, protocol = MessageProtocol.MMS, attachmentCount = 0, mmsPhotoCount = 2, body = "MMS photo")
            seedMessage(
                4L,
                baseTime + 4_000L,
                protocol = MessageProtocol.SMS,
                attachmentCount = 0,
                mmsPhotoCount = 0,
                body = "Plain SMS text",
            )

            val repos = listOf(createBoundedRepo(), MessageSearchRepository(db.vaultTrashDao()))
            for (repo in repos) {
                val attachmentsOnlyIds =
                    repo
                        .searchFilteredInboxMessagesWithMetadata(
                            "",
                            SearchFilterCriteria(attachmentsOnly = true),
                        ).records
                        .map { it.providerMessageId }
                assertEquals(listOf(3L, 2L), attachmentsOnlyIds)

                val mediaAttachmentsIds =
                    repo
                        .searchFilteredInboxMessagesWithMetadata(
                            "",
                            SearchFilterCriteria(mediaFilter = SearchMediaFilter.ATTACHMENTS),
                        ).records
                        .map {
                            it.providerMessageId
                        }
                assertEquals(listOf(3L, 2L), mediaAttachmentsIds)

                val videoIds =
                    repo
                        .searchFilteredInboxMessagesWithMetadata(
                            "",
                            SearchFilterCriteria(mediaFilter = SearchMediaFilter.VIDEOS),
                        ).records
                        .map {
                            it.providerMessageId
                        }
                assertEquals(listOf(2L), videoIds)
            }
        }

    private fun createCountingBodyDao(onBodyPageCall: () -> Unit): BoundedMessageQueryDao {
        val delegate = db.boundedMessageQueryDao()
        return object : BoundedMessageQueryDao by delegate {
            override suspend fun queryProviderBackedFilteredWithBodyPage(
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
                archiveFilterMode: Int,
                archivedThreadIds: List<Long>,
                cursorTimestampMillis: Long?,
                cursorMessageMetaId: Long,
                limit: Int,
            ): List<ProviderBackedSearchRow> {
                onBodyPageCall()
                return delegate.queryProviderBackedFilteredWithBodyPage(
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
                    archiveFilterMode,
                    archivedThreadIds,
                    cursorTimestampMillis,
                    cursorMessageMetaId,
                    limit,
                )
            }
        }
    }

    private fun createBoundedRepo(
        boundedDao: BoundedMessageQueryDao = db.boundedMessageQueryDao(),
        contactsResolver: ContactsResolver = com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver,
    ): MessageSearchRepository =
        MessageSearchRepository(
            dao = db.vaultTrashDao(),
            boundedQueryDao = boundedDao,
            recentSearchQueryDao = db.recentSearchQueryDao(),
            classificationAuditDao = db.classificationAuditDao(),
            activeSimProvider = EmptyActiveSimProvider,
            starredMessageDao = db.starredMessageDao(),
            contactsResolver = contactsResolver,
        )

    @Suppress("LongParameterList")
    private suspend fun seedMessage(
        providerId: Long,
        timestampMillis: Long,
        address: String = "+15551234567",
        protocol: MessageProtocol = MessageProtocol.SMS,
        storageState: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
        attachmentCount: Int = 0,
        mmsPhotoCount: Int = 0,
        body: String,
    ) {
        val id =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = providerId,
                    address = address,
                    protocol = protocol,
                    providerMessageId = providerId,
                    storageState = storageState,
                    timestampMillis = timestampMillis,
                    isRead = true,
                    displayTitle = address,
                    previewSummary = body.take(120),
                    attachmentCount = attachmentCount,
                    mmsPhotoCount = mmsPhotoCount,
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
    }
}
