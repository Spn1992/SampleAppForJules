package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteQuery
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BoundedMessageQueryDao
import com.mysmsapp.privatesms.core.database.ClassificationAuditEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ProviderBackedSearchRow
import com.mysmsapp.privatesms.core.database.StarredMessageEntity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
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
class BoundedSearchOutboundAndFolderFastPathTest {
    private lateinit var db: PrivateSmsDatabase

    private val dualSimProvider =
        object : ActiveSimProvider {
            override fun hasReadPhoneStatePermission(): Boolean = true

            override fun getActiveSims(): List<ActiveSimSlot> =
                listOf(
                    ActiveSimSlot(subscriptionId = 11, simSlotIndex = 0, carrierName = "Jio", displayName = "SIM 1"),
                    ActiveSimSlot(subscriptionId = 22, simSlotIndex = 1, carrierName = "Airtel", displayName = "SIM 2"),
                )

            override fun getDefaultSmsSubscriptionId(): Int = 11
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
    @Suppress("LongMethod")
    fun `outbound and folder filter-only searches use indexed fast paths while starred and FTS keep priority`() =
        runTest {
            val baseTs = 1_796_400_000_000L
            seedMessage(
                providerId = 1L,
                timestampMillis = baseTs + 1_000L,
                body = "Invoice Rs. 500 https://pay.example.com/1",
                isOutbound = true,
                customFolderName = "Receipts",
                starred = true,
            )
            seedMessage(
                providerId = 2L,
                timestampMillis = baseTs + 2_000L,
                body = "Invoice Rs. 750 https://pay.example.com/2",
                isOutbound = false,
                customFolderName = "Receipts",
                starred = false,
            )

            val spyDao = SpyBoundedMessageQueryDao(db.boundedMessageQueryDao())
            val repo =
                MessageSearchRepository(
                    dao = db.vaultTrashDao(),
                    boundedQueryDao = spyDao,
                    recentSearchQueryDao = db.recentSearchQueryDao(),
                    classificationAuditDao = db.classificationAuditDao(),
                    starredMessageDao = db.starredMessageDao(),
                    activeSimProvider = dualSimProvider,
                )

            // 1. Filter-only SENT (metadata-only) -> outbound metadata query, NOT generic filtered query
            spyDao.resetCounts()
            val sentMeta =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(directionFilter = SearchDirectionFilter.SENT),
                )
            assertEquals(listOf(1L), sentMeta.records.map { it.providerMessageId })
            assertEquals(1, spyDao.outboundMetaCalls)
            assertEquals(0, spyDao.genericMetaCalls)
            assertEquals(0, spyDao.outboundBodyCalls)
            assertEquals(0, spyDao.genericBodyCalls)

            // 2. Filter-only RECEIVED + amountOnly (full-body) -> outbound with-body query, NOT generic with-body query
            spyDao.resetCounts()
            val receivedBody =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(directionFilter = SearchDirectionFilter.RECEIVED, amountOnly = true),
                )
            assertEquals(listOf(2L), receivedBody.records.map { it.providerMessageId })
            assertEquals(1, spyDao.outboundBodyCalls)
            assertEquals(0, spyDao.genericBodyCalls)
            assertEquals(0, spyDao.outboundMetaCalls)
            assertEquals(0, spyDao.genericMetaCalls)

            // 3. Filter-only custom folder (metadata-only) -> audit folder index + provider ID lookup, ZERO message_meta scans
            spyDao.resetCounts()
            val folderMeta =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(customFolderName = "receipts"),
                )
            assertEquals(listOf(2L, 1L), folderMeta.records.map { it.providerMessageId })
            assertEquals(1, spyDao.auditFolderPageCalls)
            assertEquals(1, spyDao.providerIdsMetaCalls)
            assertEquals(0, spyDao.genericMetaCalls)
            assertEquals(0, spyDao.outboundMetaCalls)
            assertEquals(0, spyDao.genericBodyCalls)
            assertEquals(0, spyDao.outboundBodyCalls)

            // 4. Filter-only custom folder + linksOnly (full-body) -> audit folder index + with-body provider ID lookup
            spyDao.resetCounts()
            val folderWithBody =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(customFolderName = "RECEIPTS", linksOnly = true),
                )
            assertEquals(listOf(2L, 1L), folderWithBody.records.map { it.providerMessageId })
            assertEquals(1, spyDao.auditFolderPageCalls)
            assertEquals(1, spyDao.providerIdsBodyCalls)
            assertEquals(0, spyDao.genericBodyCalls)
            assertEquals(0, spyDao.outboundBodyCalls)

            // 5. Combined starredOnly + customFolderName -> starred fast path stays ahead of custom folder fast path
            spyDao.resetCounts()
            val starredFolder =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(starredOnly = true, customFolderName = "Receipts"),
                )
            assertEquals(listOf(1L), starredFolder.records.map { it.providerMessageId })
            assertEquals(0, spyDao.auditFolderPageCalls)
            assertEquals(1, spyDao.providerIdsMetaCalls)

            // 6. Full-text search + direction / custom folder -> continues to use FTS path
            spyDao.resetCounts()
            val ftsSentFolder =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "Invoice",
                    filters = SearchFilterCriteria(directionFilter = SearchDirectionFilter.SENT, customFolderName = "Receipts"),
                )
            assertEquals(listOf(1L), ftsSentFolder.records.map { it.providerMessageId })
            assertEquals(1, spyDao.ftsMetaCalls)
            assertEquals(0, spyDao.outboundMetaCalls)
            assertEquals(0, spyDao.auditFolderPageCalls)
        }

    @Test
    @Suppress("LongMethod")
    fun `bounded fast paths match unbounded reference across multi-page pagination, SIM enrichment, ties, and privacy isolation`() =
        runTest {
            val baseTs = 1_796_500_000_000L
            // Mix of SMS, MMS, equal-timestamp ties, fallback SIM subId enrichment, categories, and Vault/Trash rows
            seedMessage(
                providerId = 10L,
                protocol = MessageProtocol.SMS,
                timestampMillis = baseTs + 1_000L,
                body = "Receipt #10 Rs. 100",
                isOutbound = true,
                simSlot = null,
                subscriptionId = 11,
                category = SmsCategory.TRANSACTIONS,
                customFolderName = "Receipts",
            )
            seedMessage(
                providerId = 11L,
                protocol = MessageProtocol.MMS,
                timestampMillis = baseTs + 2_000L,
                body = "Receipt #11 photo https://example.com/11",
                isOutbound = true,
                simSlot = 2,
                subscriptionId = 22,
                category = SmsCategory.PERSONAL,
                customFolderName = "Receipts",
            )
            seedMessage(
                providerId = 12L,
                protocol = MessageProtocol.SMS,
                timestampMillis = baseTs + 2_000L,
                body = "Receipt #12 tie Rs. 200 https://example.com/12",
                isOutbound = false,
                simSlot = null,
                subscriptionId = 11,
                category = SmsCategory.TRANSACTIONS,
                customFolderName = "Receipts",
            )
            seedMessage(
                providerId = 13L,
                protocol = MessageProtocol.SMS,
                timestampMillis = baseTs + 3_000L,
                body = "Receipt #13 Rs. 300",
                isOutbound = true,
                simSlot = 1,
                subscriptionId = 11,
                category = SmsCategory.TRANSACTIONS,
                customFolderName = "Receipts",
            )
            seedMessage(
                providerId = 14L,
                protocol = MessageProtocol.SMS,
                timestampMillis = baseTs + 4_000L,
                body = "Other folder sent Rs. 400",
                isOutbound = true,
                simSlot = 1,
                subscriptionId = 11,
                category = SmsCategory.TRANSACTIONS,
                customFolderName = "Travel",
            )
            seedMessage(
                providerId = 15L,
                protocol = MessageProtocol.SMS,
                timestampMillis = baseTs + 5_000L,
                body = "Legacy unknown direction in Receipts",
                isOutbound = null,
                simSlot = 1,
                subscriptionId = 11,
                category = SmsCategory.PERSONAL,
                customFolderName = "Receipts",
            )
            // Must never be returned
            seedMessage(
                providerId = 90L,
                protocol = MessageProtocol.SMS,
                timestampMillis = baseTs + 9_000L,
                body = "Vault receipt Rs. 999",
                isOutbound = true,
                customFolderName = "Receipts",
                storageState = MessageStorageState.VAULT_OWNED,
            )
            seedMessage(
                providerId = 91L,
                protocol = MessageProtocol.MMS,
                timestampMillis = baseTs + 10_000L,
                body = "Trash receipt Rs. 888",
                isOutbound = false,
                customFolderName = "Receipts",
                storageState = MessageStorageState.TRASH_OWNED,
            )

            val boundedRepo =
                MessageSearchRepository(
                    dao = db.vaultTrashDao(),
                    boundedQueryDao = db.boundedMessageQueryDao(),
                    recentSearchQueryDao = db.recentSearchQueryDao(),
                    classificationAuditDao = db.classificationAuditDao(),
                    starredMessageDao = db.starredMessageDao(),
                    activeSimProvider = dualSimProvider,
                )
            val unboundedRepo =
                MessageSearchRepository(
                    dao = db.vaultTrashDao(),
                    recentSearchQueryDao = db.recentSearchQueryDao(),
                    classificationAuditDao = db.classificationAuditDao(),
                    activeSimProvider = dualSimProvider,
                    starredMessageDao = db.starredMessageDao(),
                )

            val filterCases =
                listOf(
                    SearchFilterCriteria(directionFilter = SearchDirectionFilter.SENT),
                    SearchFilterCriteria(directionFilter = SearchDirectionFilter.RECEIVED),
                    SearchFilterCriteria(directionFilter = SearchDirectionFilter.SENT, amountOnly = true),
                    SearchFilterCriteria(directionFilter = SearchDirectionFilter.SENT, simFilter = SearchSimFilter.SIM_1),
                    SearchFilterCriteria(customFolderName = "receipts"),
                    SearchFilterCriteria(customFolderName = "RECEIPTS", directionFilter = SearchDirectionFilter.SENT),
                    SearchFilterCriteria(customFolderName = "Receipts", simFilter = SearchSimFilter.SIM_1),
                    SearchFilterCriteria(customFolderName = "Receipts", linksOnly = true),
                    SearchFilterCriteria(
                        customFolderName = "Receipts",
                        customStartMillis = baseTs + 1_500L,
                        customEndMillis = baseTs + 3_500L,
                    ),
                )

            for (criteria in filterCases) {
                val boundedAll = collectAllPages(boundedRepo, criteria, pageSize = 2)
                val unboundedAll = collectAllPages(unboundedRepo, criteria, pageSize = 2)
                assertEquals("Parity mismatch for $criteria", unboundedAll, boundedAll)
                assertTrue(
                    "Non-PROVIDER_BACKED row leaked for $criteria",
                    boundedAll.all { it.storageState == MessageStorageState.PROVIDER_BACKED },
                )
            }

            // Verify SIM slot enrichment on fallback subId row in custom folder fast path
            val folderSim1 =
                boundedRepo
                    .searchFilteredInboxMessagesWithMetadata(
                        rawQuery = "",
                        filters = SearchFilterCriteria(customFolderName = "Receipts", simFilter = SearchSimFilter.SIM_1),
                    ).records
            assertTrue(folderSim1.all { it.simSlot == 1 })

            // Verify custom folder fast path still works when classificationAuditDao is null on repository
            val repoWithoutAuditDao =
                MessageSearchRepository(
                    dao = db.vaultTrashDao(),
                    boundedQueryDao = db.boundedMessageQueryDao(),
                    appMetadataDao = null,
                    backgroundInboxSorter = null,
                )
            val withoutAuditDaoResults =
                collectAllPages(repoWithoutAuditDao, SearchFilterCriteria(customFolderName = "receipts"), pageSize = 2)
            val referenceResults =
                collectAllPages(unboundedRepo, SearchFilterCriteria(customFolderName = "receipts"), pageSize = 2)
            assertEquals(referenceResults.map { it.messageMetaId }, withoutAuditDaoResults.map { it.messageMetaId })
        }

    @Test
    fun `custom folder fast path paginates audit IDs beyond DEFAULT_PAGE_LIMIT and returns exact multi-page results`() =
        runTest {
            val baseTs = 1_796_600_000_000L
            val totalFolderMessages = BoundedMessageQueryDao.DEFAULT_PAGE_LIMIT + 15
            for (index in 1..totalFolderMessages) {
                seedMessage(
                    providerId = index.toLong(),
                    timestampMillis = baseTs + index * 1_000L,
                    body = "Receipt item #$index",
                    isOutbound = index % 2 == 0,
                    customFolderName = "Receipts",
                )
            }

            val spyDao = SpyBoundedMessageQueryDao(db.boundedMessageQueryDao())
            val repo =
                MessageSearchRepository(
                    dao = db.vaultTrashDao(),
                    boundedQueryDao = spyDao,
                    recentSearchQueryDao = db.recentSearchQueryDao(),
                    classificationAuditDao = db.classificationAuditDao(),
                    activeSimProvider = dualSimProvider,
                )

            val allResults = collectAllPages(repo, SearchFilterCriteria(customFolderName = "Receipts"), pageSize = 50)
            assertEquals(totalFolderMessages, allResults.size)
            assertEquals(
                (totalFolderMessages downTo 1).map { it.toLong() },
                allResults.map { it.providerMessageId },
            )
            assertTrue(
                "Expected multiple bounded audit ID pages, got ${spyDao.auditFolderPageCalls}",
                spyDao.auditFolderPageCalls >= 2,
            )
            assertEquals(0, spyDao.genericMetaCalls)
        }

    private suspend fun collectAllPages(
        repo: MessageSearchRepository,
        criteria: SearchFilterCriteria,
        pageSize: Int,
    ): List<com.mysmsapp.privatesms.core.model.MessageMetaRecord> {
        val collected = mutableListOf<com.mysmsapp.privatesms.core.model.MessageMetaRecord>()
        var cursorTs: Long? = null
        var cursorId = Long.MAX_VALUE
        var guard = 0
        while (guard++ < 100) {
            val page =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = criteria,
                    pageSize = pageSize,
                    cursorTimestampMillis = cursorTs,
                    cursorMessageMetaId = cursorId,
                )
            collected += page.records
            if (!page.hasMore) break
            cursorTs = page.nextCursorTimestampMillis
            cursorId = page.nextCursorMessageMetaId ?: Long.MAX_VALUE
        }
        return collected
    }

    @Suppress("LongParameterList", "LongMethod")
    private suspend fun seedMessage(
        providerId: Long,
        timestampMillis: Long,
        body: String,
        protocol: MessageProtocol = MessageProtocol.SMS,
        isOutbound: Boolean? = false,
        simSlot: Int? = 1,
        subscriptionId: Int? = 11,
        category: SmsCategory = SmsCategory.PERSONAL,
        customFolderName: String? = null,
        starred: Boolean = false,
        storageState: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
    ): Long {
        val id =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = providerId,
                    address = "+1555000$providerId",
                    protocol = protocol,
                    providerMessageId = providerId,
                    storageState = storageState,
                    timestampMillis = timestampMillis,
                    isRead = true,
                    simSlot = simSlot,
                    subscriptionId = subscriptionId,
                    displayTitle = "Sender $providerId",
                    previewSummary = body.take(24),
                    isOutbound = isOutbound,
                    createdAtMillis = timestampMillis,
                    updatedAtMillis = timestampMillis,
                ),
            )
        db.vaultTrashDao().upsertFtsEntry(
            MessageSearchFtsEntity(
                rowId = id,
                senderAddress = "+1555000$providerId",
                displayTitle = "Sender $providerId",
                searchableBody = body,
            ),
        )
        val canonicalId =
            when (protocol) {
                MessageProtocol.SMS -> "sms:$providerId"
                MessageProtocol.MMS -> "mms:$providerId"
            }
        db.classificationAuditDao().upsertAll(
            listOf(
                ClassificationAuditEntity(
                    messageId = canonicalId,
                    category = category.name,
                    customFolderName = customFolderName,
                    labelsCsv = "",
                    transactionScore = 0.0,
                    promotionScore = 0.0,
                    confidence = 1.0,
                    traiSuffix = "",
                    traiPriorWeight = 0.0,
                    winningRuleId = "test",
                    rulePackVersion = "v1",
                    normalizedTemplateHash = "h-$providerId",
                    phishingFlagged = false,
                    passbookEligible = false,
                    visibleInAllMessages = true,
                    evaluatedAtEpochMs = timestampMillis,
                ),
            ),
        )
        if (starred) {
            db.starredMessageDao().star(
                StarredMessageEntity(
                    messageId = canonicalId,
                    starredAtEpochMillis = timestampMillis,
                ),
            )
        }
        return id
    }

    private class SpyBoundedMessageQueryDao(
        private val delegate: BoundedMessageQueryDao,
    ) : BoundedMessageQueryDao by delegate {
        var genericMetaCalls = 0
        var outboundMetaCalls = 0
        var genericBodyCalls = 0
        var outboundBodyCalls = 0
        var ftsMetaCalls = 0
        var auditFolderPageCalls = 0
        var providerIdsMetaCalls = 0
        var providerIdsBodyCalls = 0

        fun resetCounts() {
            genericMetaCalls = 0
            outboundMetaCalls = 0
            genericBodyCalls = 0
            outboundBodyCalls = 0
            ftsMetaCalls = 0
            auditFolderPageCalls = 0
            providerIdsMetaCalls = 0
            providerIdsBodyCalls = 0
        }

        override suspend fun searchProviderBackedFtsMetadataRaw(query: SupportSQLiteQuery): List<MessageMetaEntity> {
            ftsMetaCalls++
            return delegate.searchProviderBackedFtsMetadataRaw(query)
        }

        override suspend fun searchProviderBackedFtsPage(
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
            category: String?,
            customFolderName: String?,
            starredOnly: Boolean,
            archiveFilterMode: Int,
            archivedThreadIds: List<Long>,
            cursorTimestampMillis: Long?,
            cursorMessageMetaId: Long,
            limit: Int,
        ): List<MessageMetaEntity> {
            ftsMetaCalls++
            return delegate.searchProviderBackedFtsPage(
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
            genericMetaCalls++
            return delegate.queryProviderBackedFilteredPage(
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

        override suspend fun queryProviderBackedOutboundFilteredPage(
            isOutbound: Boolean,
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
            category: String?,
            customFolderName: String?,
            starredOnly: Boolean,
            archiveFilterMode: Int,
            archivedThreadIds: List<Long>,
            cursorTimestampMillis: Long?,
            cursorMessageMetaId: Long,
            limit: Int,
        ): List<MessageMetaEntity> {
            outboundMetaCalls++
            return delegate.queryProviderBackedOutboundFilteredPage(
                isOutbound,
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
            genericBodyCalls++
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

        override suspend fun queryProviderBackedOutboundFilteredWithBodyPage(
            isOutbound: Boolean,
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
            outboundBodyCalls++
            return delegate.queryProviderBackedOutboundFilteredWithBodyPage(
                isOutbound,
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

        override suspend fun getAuditMessageIdsByCustomFolderNamePage(
            customFolderName: String,
            afterMessageId: String,
            limit: Int,
        ): List<String> {
            auditFolderPageCalls++
            return delegate.getAuditMessageIdsByCustomFolderNamePage(customFolderName, afterMessageId, limit)
        }

        override suspend fun getProviderBackedByProtocolAndProviderIds(
            protocol: MessageProtocol,
            providerIds: List<Long>,
        ): List<MessageMetaEntity> {
            providerIdsMetaCalls++
            return delegate.getProviderBackedByProtocolAndProviderIds(protocol, providerIds)
        }

        override suspend fun getProviderBackedWithBodyByProtocolAndProviderIds(
            protocol: MessageProtocol,
            providerIds: List<Long>,
        ): List<ProviderBackedSearchRow> {
            providerIdsBodyCalls++
            return delegate.getProviderBackedWithBodyByProtocolAndProviderIds(protocol, providerIds)
        }
    }
}
