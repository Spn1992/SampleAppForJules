package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1399AmountFilterOptimizationTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var repository: MessageSearchRepository

    @Before
    fun setUp() {
        Locale.setDefault(Locale.US)
        context = ApplicationProvider.getApplicationContext()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        val noOpSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit

                override fun refreshInboxIfAuthorized() = Unit
            }
        repository =
            MessageSearchRepository(
                dao = db.vaultTrashDao(),
                boundedQueryDao = db.boundedMessageQueryDao(),
                recentSearchQueryDao = db.recentSearchQueryDao(),
                classificationAuditDao = db.classificationAuditDao(),
                activeSimProvider = EmptyActiveSimProvider,
                starredMessageDao = db.starredMessageDao(),
                contactsResolver = EmptyContactsResolver,
                singleMessageOverrideDao = db.singleMessageOverrideDao(),
                appMetadataDao = db.appMetadataDao(),
                backgroundInboxSorter = noOpSorter,
                threadTriageStateDao = db.threadTriageStateDao(),
                database = db,
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun matchesPostFilters_shortCircuitsMetadataFiltersBeforeAmountEvaluation() {
        val baseRecord = createBaseRecord()
        val resolvedAmount = requireNotNull(resolveAmountFilter(SearchFilterCriteria(minAmount = 100.0, maxAmount = 500.0)))
        val cases =
            listOf(
                MetadataRejectionCase(SearchFilterCriteria(minAmount = 100.0, maxAmount = 500.0), minTs = baseRecord.timestampMillis + 1L),
                MetadataRejectionCase(SearchFilterCriteria(minAmount = 100.0, maxAmount = 500.0), maxTs = baseRecord.timestampMillis - 1L),
                MetadataRejectionCase(SearchFilterCriteria(directionFilter = SearchDirectionFilter.SENT, minAmount = 100.0)),
                MetadataRejectionCase(SearchFilterCriteria(archiveFilter = SearchArchiveFilter.ARCHIVED_ONLY, minAmount = 100.0)),
                MetadataRejectionCase(SearchFilterCriteria(unreadOnly = true, minAmount = 100.0)),
                MetadataRejectionCase(
                    SearchFilterCriteria(draftsOnly = true, minAmount = 100.0),
                    draftIndex = MessageSearchRepository.DraftThreadIndex(threadIds = setOf(999L)),
                ),
                MetadataRejectionCase(
                    SearchFilterCriteria(failedOnly = true, minAmount = 100.0),
                    failedIndex = MessageSearchRepository.FailedThreadIndex(threadIds = setOf(999L)),
                ),
                MetadataRejectionCase(SearchFilterCriteria(linksOnly = true, minAmount = 100.0)),
                MetadataRejectionCase(SearchFilterCriteria(mediaFilter = SearchMediaFilter.IMAGES, minAmount = 100.0)),
                MetadataRejectionCase(
                    SearchFilterCriteria(senderTypeFilter = SearchSenderTypeFilter.KNOWN, minAmount = 100.0),
                    savedStatus = mapOf(baseRecord.address to false),
                ),
                MetadataRejectionCase(SearchFilterCriteria(contactFilter = "Bob", minAmount = 100.0)),
                MetadataRejectionCase(SearchFilterCriteria(simFilter = SearchSimFilter.SIM_1, minAmount = 100.0)),
            )
        for (testCase in cases) {
            assertRejectedBeforeAmountEval(baseRecord, resolvedAmount, testCase)
        }
    }

    @Test
    fun matchesPostFilters_evaluatesAmountFilterOnlyWhenMetadataPassesAndFilterActive() {
        val baseRecord = createBaseRecord()
        val resolvedAmount = requireNotNull(resolveAmountFilter(SearchFilterCriteria(minAmount = 100.0, maxAmount = 500.0)))

        var passingCalls = 0
        val matchedWhenAllowed =
            repository.matchesPostFilters(
                record = baseRecord,
                candidateBody = baseRecord.previewSummary,
                filters = SearchFilterCriteria(contactFilter = "Alice", simFilter = SearchSimFilter.SIM_2, minAmount = 100.0),
                minTimestampMillis = null,
                maxTimestampMillis = null,
                slotBySubId = mapOf(2 to 2),
                resolvedAmountFilter = resolvedAmount,
                amountFilterEvaluator = { _, filter ->
                    passingCalls++
                    assertEquals(100.0, filter.minAmount)
                    assertEquals(500.0, filter.maxAmount)
                    true
                },
            )
        assertTrue(matchedWhenAllowed)
        assertEquals(1, passingCalls)

        var inactiveCalls = 0
        val matchedWithoutAmount =
            repository.matchesPostFilters(
                record = baseRecord,
                candidateBody = baseRecord.previewSummary,
                filters = SearchFilterCriteria(contactFilter = "Alice"),
                minTimestampMillis = null,
                maxTimestampMillis = null,
                slotBySubId = mapOf(2 to 2),
                resolvedAmountFilter = null,
                amountFilterEvaluator = { _, _ ->
                    inactiveCalls++
                    false
                },
            )
        assertTrue(matchedWithoutAmount)
        assertEquals(0, inactiveCalls)
    }

    @Test
    fun search_combinesMetadataAndReversedAmountCurrencyFiltersInFlatAndGroupedModes() =
        runTest {
            val baseTime = 1_767_200_000_000L
            seedCombinedAmountFixtures(db, baseTime)

            val filters =
                SearchFilterCriteria(
                    unreadOnly = true,
                    minAmount = 300.0,
                    maxAmount = 200.0,
                    currencyCode = "eur",
                )
            val flat =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = filters,
                    nowMillis = baseTime,
                    pageSize = 20,
                )
            assertEquals(listOf(1L), flat.records.map { it.providerMessageId })

            val grouped =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = filters.copy(resultGrouping = SearchResultGrouping.CONVERSATIONS),
                    nowMillis = baseTime,
                    pageSize = 20,
                )
            assertEquals(listOf(101L), grouped.conversationGroups.map { it.threadId })
        }

    private fun assertRejectedBeforeAmountEval(
        record: MessageMetaRecord,
        resolvedAmount: ResolvedAmountFilter,
        testCase: MetadataRejectionCase,
    ) {
        var amountEvalCalls = 0
        val matched =
            repository.matchesPostFilters(
                record = record,
                candidateBody = record.previewSummary,
                filters = testCase.filters,
                minTimestampMillis = testCase.minTs,
                maxTimestampMillis = testCase.maxTs,
                slotBySubId = mapOf(2 to 2),
                savedStatusByAddress = testCase.savedStatus,
                draftThreadIndex = testCase.draftIndex,
                failedThreadIndex = testCase.failedIndex,
                resolvedAmountFilter = resolvedAmount,
                amountFilterEvaluator = { _, _ ->
                    amountEvalCalls++
                    true
                },
            )
        assertFalse("Expected candidate to be rejected by metadata filter: ${testCase.filters}", matched)
        assertEquals("Amount filter should not run when metadata filter rejects: ${testCase.filters}", 0, amountEvalCalls)
    }

    private data class MetadataRejectionCase(
        val filters: SearchFilterCriteria,
        val minTs: Long? = null,
        val maxTs: Long? = null,
        val savedStatus: Map<String, Boolean> = emptyMap(),
        val draftIndex: MessageSearchRepository.DraftThreadIndex = MessageSearchRepository.DraftThreadIndex.Empty,
        val failedIndex: MessageSearchRepository.FailedThreadIndex = MessageSearchRepository.FailedThreadIndex.Empty,
    )

    private fun createBaseRecord(): MessageMetaRecord =
        MessageMetaRecord(
            messageMetaId = 1L,
            threadId = 10L,
            address = "+15551234567",
            protocol = MessageProtocol.SMS,
            providerMessageId = 100L,
            storageState = MessageStorageState.PROVIDER_BACKED,
            originBeforeTrash = null,
            timestampMillis = 1_767_200_000_000L,
            isRead = true,
            displayTitle = "Alice Bank",
            previewSummary = "Paid $250.00 at Store",
            attachmentCount = 0,
            mmsPhotoCount = 0,
            trashedAtMillis = null,
            purgeEligibleAtMillis = null,
            subscriptionId = 2,
            simSlot = 2,
            isOutbound = false,
        )
}

private suspend fun seedCombinedAmountFixtures(
    db: PrivateSmsDatabase,
    baseTime: Long,
) {
    val fixtures =
        listOf(
            Triple(1L, 101L, "Paid $25.00, refund €250,50, balance Rs. 1,25,000.50") to false,
            Triple(2L, 102L, "Paid $25.00, refund €250,50, balance Rs. 1,25,000.50") to true,
            Triple(3L, 103L, "Paid $250.00 at Store") to false,
            Triple(4L, 104L, "Your OTP is 250500") to false,
        )
    fixtures.forEachIndexed { index, (triple, isRead) ->
        val (providerId, threadId, body) = triple
        val ts = baseTime - index * 1_000L
        val address = "BANK-$providerId"
        val title = "Bank $providerId"
        val metaId =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = threadId,
                    address = address,
                    protocol = MessageProtocol.SMS,
                    providerMessageId = providerId,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = ts,
                    isRead = isRead,
                    displayTitle = title,
                    previewSummary = body,
                    createdAtMillis = ts,
                    updatedAtMillis = ts,
                ),
            )
        db.vaultTrashDao().upsertFtsEntry(
            MessageSearchFtsEntity(
                rowId = metaId,
                senderAddress = address,
                displayTitle = title,
                searchableBody = body,
            ),
        )
    }
}
