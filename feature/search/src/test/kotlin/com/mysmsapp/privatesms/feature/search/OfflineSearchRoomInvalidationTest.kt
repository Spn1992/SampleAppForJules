package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.BoundedMessageQueryDao
import com.mysmsapp.privatesms.core.database.ClassificationAuditEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideEntity
import com.mysmsapp.privatesms.core.database.StarredMessageEntity
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class OfflineSearchRoomInvalidationTest {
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
    fun roomInvalidation_refreshesActiveSearchAfterDeleteTrashVaultAndInsert() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val baseTime = 1_766_000_000_000L
                val msg1Id = seedMessage(providerId = 1L, body = "Invoice alpha payment", timestampMillis = baseTime + 1_000L)
                val msg2Id = seedMessage(providerId = 2L, body = "Invoice beta payment", timestampMillis = baseTime + 2_000L)
                val repo = MessageSearchRepository(dao = db.vaultTrashDao(), database = db)
                val vm = OfflineSearchViewModel(repo, ioDispatcher = dispatcher, debounceMillis = 0L, invalidationDebounceMillis = 50L)
                val resultIds = {
                    vm.uiState.value.results
                        .map { it.messageMetaId }
                }

                vm.onQueryChange("Invoice")
                advanceUntilIdle()
                assertEquals(listOf(msg2Id, msg1Id), resultIds())

                // Trash msg2 and remove its FTS entry (mirrors move-to-trash transition).
                val msg2Entity = db.vaultTrashDao().getMessageMetaById(msg2Id)!!
                db.vaultTrashDao().updateMessageMeta(
                    msg2Entity.copy(
                        storageState = MessageStorageState.TRASH_OWNED,
                        originBeforeTrash = MessageStorageState.PROVIDER_BACKED,
                        trashedAtMillis = baseTime + 5_000L,
                        purgeEligibleAtMillis = baseTime + 99_000L,
                        updatedAtMillis = baseTime + 5_000L,
                    ),
                )
                db.vaultTrashDao().deleteFtsEntry(msg2Id)
                advanceTimeBy(60L)
                advanceUntilIdle()
                assertEquals(listOf(msg1Id), resultIds())

                // Vault a new message -> must never appear in search results.
                val vaultedId = seedMessage(3L, "Invoice vaulted secret", baseTime + 3_000L, MessageStorageState.VAULT_OWNED)
                // Insert a new PROVIDER_BACKED matching message -> must appear automatically.
                val msg4Id = seedMessage(providerId = 4L, body = "Invoice gamma payment", timestampMillis = baseTime + 4_000L)
                advanceTimeBy(60L)
                advanceUntilIdle()

                val ids = resultIds()
                assertEquals(listOf(msg4Id, msg1Id), ids)
                assertFalse(vaultedId in ids)
                assertFalse(msg2Id in ids)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun roomInvalidation_refreshesActiveSearchOnStarOverrideAuditAndDraftWrites() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val baseTime = 1_766_100_000_000L
                val msgId = seedMessage(providerId = 10L, body = "Receipt from merchant", timestampMillis = baseTime)
                val msg2Id = seedMessage(providerId = 11L, body = "Promo discount code", timestampMillis = baseTime + 4_000L)
                val repo = MessageSearchRepository(dao = db.vaultTrashDao(), database = db)
                val vm = OfflineSearchViewModel(repo, ioDispatcher = dispatcher, debounceMillis = 0L, invalidationDebounceMillis = 50L)
                val resultIds = {
                    vm.uiState.value.results
                        .map { it.messageMetaId }
                }

                // 1. Starred filter updates when starred_messages changes.
                vm.toggleStarredOnly()
                advanceUntilIdle()
                assertTrue(resultIds().isEmpty())
                db.starredMessageDao().star(StarredMessageEntity(messageId = "sms:10", starredAtEpochMillis = baseTime + 1_000L))
                advanceTimeBy(60L)
                advanceUntilIdle()
                assertEquals(listOf(msgId), resultIds())

                // 2. Category filter updates when single_message_overrides changes.
                vm.clearFilters()
                vm.toggleCategoryFilter(SmsCategory.TRANSACTIONS)
                advanceUntilIdle()
                assertTrue(resultIds().isEmpty())
                db.singleMessageOverrideDao().upsertOverride(
                    SingleMessageOverrideEntity("sms:10", SmsCategory.TRANSACTIONS.name, null, baseTime + 2_000L),
                )
                advanceTimeBy(60L)
                advanceUntilIdle()
                assertEquals(listOf(msgId), resultIds())

                // 3. Drafts filter updates when app_metadata draft entry is written.
                vm.clearFilters()
                vm.toggleDraftsOnly()
                advanceUntilIdle()
                assertTrue(resultIds().isEmpty())
                db.appMetadataDao().upsert(
                    AppMetadataEntity("reply_draft:thread:10", "Pending reply text", baseTime + 3_000L, baseTime + 3_000L),
                )
                advanceTimeBy(60L)
                advanceUntilIdle()
                assertEquals(listOf(msgId), resultIds())

                // 4. Classification audit updates category metadata for active search.
                vm.clearFilters()
                vm.toggleCategoryFilter(SmsCategory.PROMOTIONS)
                advanceUntilIdle()
                assertTrue(resultIds().isEmpty())
                db.classificationAuditDao().upsertAll(listOf(auditEntity(11L, SmsCategory.PROMOTIONS, baseTime)))
                advanceTimeBy(60L)
                advanceUntilIdle()
                assertEquals(listOf(msg2Id), resultIds())
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun invalidation_coalescesBurstWritesWithDebounce() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                var queryCount = 0
                val invalidations = MutableSharedFlow<Unit>(extraBufferCapacity = 64)
                val countingDao = createCountingVaultDao { queryCount++ }
                val repo = MessageSearchRepository(dao = countingDao, searchInvalidations = invalidations)
                val vm =
                    OfflineSearchViewModel(
                        repository = repo,
                        ioDispatcher = dispatcher,
                        debounceMillis = 0L,
                        invalidationDebounceMillis = 150L,
                    )

                vm.onQueryChange("invoice")
                advanceUntilIdle()
                assertEquals(1, queryCount)

                // Emit a burst of 20 rapid invalidations within 100ms.
                repeat(20) {
                    invalidations.tryEmit(Unit)
                    advanceTimeBy(5L)
                }
                assertEquals(1, queryCount)

                // Advance past the 150ms debounce window: only 1 coalesced refresh should execute.
                advanceTimeBy(160L)
                advanceUntilIdle()
                assertEquals(2, queryCount)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun invalidation_isNoOpWhenSearchIsIdle() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                var queryCount = 0
                val invalidations = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
                val countingDao = createCountingVaultDao { queryCount++ }
                val repo = MessageSearchRepository(dao = countingDao, searchInvalidations = invalidations)
                val vm =
                    OfflineSearchViewModel(
                        repository = repo,
                        ioDispatcher = dispatcher,
                        debounceMillis = 0L,
                        invalidationDebounceMillis = 50L,
                    )
                advanceUntilIdle()

                // Idle state: blank query and no active filters -> zero queries on invalidation.
                repeat(5) { invalidations.tryEmit(Unit) }
                advanceTimeBy(200L)
                advanceUntilIdle()
                assertEquals(0, queryCount)

                // Activate then clear back to idle -> subsequent invalidations still trigger zero queries.
                vm.onQueryChange("otp")
                advanceUntilIdle()
                assertEquals(1, queryCount)

                vm.clearQuery()
                advanceUntilIdle()
                repeat(5) { invalidations.tryEmit(Unit) }
                advanceTimeBy(200L)
                advanceUntilIdle()
                assertEquals(1, queryCount)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun silentRefresh_preservesVisibleResultsWithoutLoadingFlashOrDuplicateRecentHistory() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val baseTime = 1_766_200_000_000L
                val msg1Id = seedMessage(providerId = 20L, body = "Statement ready", timestampMillis = baseTime + 1_000L)
                val repo = MessageSearchRepository(dao = db.vaultTrashDao(), database = db)
                val vm =
                    OfflineSearchViewModel(
                        repository = repo,
                        ioDispatcher = dispatcher,
                        debounceMillis = 0L,
                        invalidationDebounceMillis = 50L,
                    )

                vm.onQueryChange("Statement")
                vm.submitSearch()
                advanceUntilIdle()
                assertEquals(
                    listOf(msg1Id),
                    vm.uiState.value.results
                        .map { it.messageMetaId },
                )
                assertEquals(listOf("Statement"), vm.uiState.value.recentQueries)

                val observedStates = mutableListOf<OfflineSearchUiState>()
                val collectorJob = backgroundScope.launch(dispatcher) { vm.uiState.collect { observedStates += it } }
                advanceUntilIdle()
                observedStates.clear()

                val msg2Id = seedMessage(providerId = 21L, body = "Statement updated", timestampMillis = baseTime + 2_000L)
                advanceTimeBy(60L)
                advanceUntilIdle()

                assertEquals(
                    listOf(msg2Id, msg1Id),
                    vm.uiState.value.results
                        .map { it.messageMetaId },
                )
                assertTrue(observedStates.none { it.isLoading })
                assertTrue(observedStates.all { it.results.isNotEmpty() })
                assertEquals(listOf("Statement"), vm.uiState.value.recentQueries)
                assertEquals(listOf("Statement"), repo.observeRecentQueries().first())
                collectorJob.cancel()
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun silentRefresh_refreshesLoadedPagesAndPaginationCursorWithoutDuplicates() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val baseTime = 1_766_300_000_000L
                val totalRows = MessageSearchRepository.DEFAULT_SEARCH_PAGE_LIMIT + 10
                val seededIds = (1..totalRows).map { idx -> seedMessage(idx.toLong(), "Ledger entry #$idx", baseTime + idx * 1_000L) }
                val repo = MessageSearchRepository(dao = db.vaultTrashDao(), database = db)
                val vm = OfflineSearchViewModel(repo, ioDispatcher = dispatcher, debounceMillis = 0L, invalidationDebounceMillis = 50L)
                val resultIds = {
                    vm.uiState.value.results
                        .map { it.messageMetaId }
                }

                vm.onQueryChange("Ledger")
                advanceUntilIdle()
                assertEquals(MessageSearchRepository.DEFAULT_SEARCH_PAGE_LIMIT, vm.uiState.value.results.size)
                assertTrue(vm.uiState.value.hasMore)

                // Delete the newest row while on page 1 -> silent refresh updates page 1 and cursor cleanly.
                val newestId = seededIds.last()
                val newestEntity = db.vaultTrashDao().getMessageMetaById(newestId)!!
                db.vaultTrashDao().updateMessageMeta(
                    newestEntity.copy(
                        storageState = MessageStorageState.TRASH_OWNED,
                        originBeforeTrash = MessageStorageState.PROVIDER_BACKED,
                        trashedAtMillis = baseTime + 900_000L,
                        purgeEligibleAtMillis = baseTime + 999_000L,
                        updatedAtMillis = baseTime + 900_000L,
                    ),
                )
                db.vaultTrashDao().deleteFtsEntry(newestId)
                advanceTimeBy(60L)
                advanceUntilIdle()

                assertEquals(MessageSearchRepository.DEFAULT_SEARCH_PAGE_LIMIT, vm.uiState.value.results.size)
                assertFalse(newestId in resultIds())
                assertTrue(vm.uiState.value.hasMore)

                // Loading more after silent refresh must return the exact remaining rows with zero duplicates.
                vm.loadMoreResults()
                advanceUntilIdle()
                val loadedIds = resultIds()
                assertEquals(totalRows - 1, loadedIds.size)
                assertEquals(totalRows - 1, loadedIds.toSet().size)
                assertFalse(newestId in loadedIds)
                assertFalse(vm.uiState.value.hasMore)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun fallbackWithoutDatabase_returnsEmptyInvalidationFlowAndKeepsSearchWorking() =
        runTest {
            val baseTime = 1_766_400_000_000L
            val msgId = seedMessage(providerId = 99L, body = "Fallback check message", timestampMillis = baseTime)
            val legacyRepo = MessageSearchRepository(dao = db.vaultTrashDao())

            assertEquals(emptyList<Unit>(), legacyRepo.observeSearchInvalidations().toList())

            val results = legacyRepo.searchFilteredInboxMessagesWithMetadata("Fallback")
            assertEquals(listOf(msgId), results.records.map { it.messageMetaId })
        }

    @Test
    fun unrelatedAppMetadataWrites_triggerZeroSilentRefreshesWhenDraftsOnlyDisabled() =
        runTest {
            assertFalse(
                "app_metadata must not be unconditionally watched in SEARCH_INVALIDATION_TABLES",
                "app_metadata" in MessageSearchRepository.SEARCH_INVALIDATION_TABLES,
            )
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val baseTime = 1_766_500_000_000L
                val msg1Id = seedMessage(providerId = 10L, body = "Invoice alpha payment", timestampMillis = baseTime + 1_000L)
                val msg2Id = seedMessage(providerId = 11L, body = "Invoice beta payment", timestampMillis = baseTime + 2_000L)
                val harness = createCountingSearchHarness(dispatcher)

                harness.vm.onQueryChange("Invoice")
                advanceUntilIdle()
                assertEquals(listOf(msg2Id, msg1Id), harness.resultIds())
                assertEquals(1, harness.simLookupCount)
                assertEquals(1, harness.boundedQueryCount)

                harness.vm.setSearchHistoryEnabled(false)
                harness.vm.saveCurrentSearch("Invoices preset")
                db.appMetadataDao().upsert(
                    AppMetadataEntity("unrelated_pref_key", "value-1", baseTime + 3_000L, baseTime + 3_000L),
                )
                db.appMetadataDao().upsert(
                    AppMetadataEntity("reply_draft:thread:10", "Pending reply", baseTime + 4_000L, baseTime + 4_000L),
                )
                advanceTimeBy(100L)
                advanceUntilIdle()
                assertEquals(1, harness.simLookupCount)
                assertEquals(1, harness.boundedQueryCount)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun unrelatedAppMetadataWrites_triggerZeroSilentRefreshesWhenDraftsOnlyEnabled_whileDraftChangesRefresh() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val baseTime = 1_766_550_000_000L
                val msg1Id = seedMessage(providerId = 10L, body = "Invoice alpha payment", timestampMillis = baseTime + 1_000L)
                val msg2Id = seedMessage(providerId = 11L, body = "Invoice beta payment", timestampMillis = baseTime + 2_000L)
                db.appMetadataDao().upsert(
                    AppMetadataEntity("reply_draft:thread:10", "Pending reply", baseTime + 3_000L, baseTime + 3_000L),
                )
                val harness = createCountingSearchHarness(dispatcher)

                harness.vm.toggleDraftsOnly()
                advanceUntilIdle()
                assertEquals(listOf(msg1Id), harness.resultIds())
                assertEquals(1, harness.simLookupCount)
                assertEquals(1, harness.boundedQueryCount)

                // Unrelated app_metadata writes and in-place non-blank draft edits trigger zero silent refreshes.
                harness.vm.setSearchHistoryEnabled(false)
                harness.vm.saveCurrentSearch("Drafts preset")
                db.appMetadataDao().upsert(
                    AppMetadataEntity("unrelated_pref_key", "value-2", baseTime + 5_000L, baseTime + 5_000L),
                )
                db.appMetadataDao().upsert(
                    AppMetadataEntity("reply_draft:thread:10", "Updated pending reply", baseTime + 6_000L, baseTime + 6_000L),
                )
                advanceTimeBy(100L)
                advanceUntilIdle()
                assertEquals(1, harness.simLookupCount)
                assertEquals(1, harness.boundedQueryCount)

                // Adding a new non-blank draft refreshes active drafts search.
                db.appMetadataDao().upsert(
                    AppMetadataEntity("reply_draft:thread:11", "Second thread draft", baseTime + 7_000L, baseTime + 7_000L),
                )
                advanceTimeBy(100L)
                advanceUntilIdle()
                assertEquals(listOf(msg2Id, msg1Id), harness.resultIds())
                assertEquals(2, harness.simLookupCount)
                assertEquals(2, harness.boundedQueryCount)

                // Clearing a draft to blank and deleting the remaining draft both refresh active drafts search.
                db.appMetadataDao().upsert(
                    AppMetadataEntity("reply_draft:thread:11", "   ", baseTime + 8_000L, baseTime + 8_000L),
                )
                advanceTimeBy(100L)
                advanceUntilIdle()
                assertEquals(listOf(msg1Id), harness.resultIds())

                db.appMetadataDao().deleteByKey("reply_draft:thread:10")
                advanceTimeBy(100L)
                advanceUntilIdle()
                assertTrue(harness.resultIds().isEmpty())
            } finally {
                Dispatchers.resetMain()
            }
        }

    private class CountingSearchHarness(
        val vm: OfflineSearchViewModel,
        private val simCounter: () -> Int,
        private val queryCounter: () -> Int,
    ) {
        val simLookupCount: Int
            get() = simCounter()

        val boundedQueryCount: Int
            get() = queryCounter()

        fun resultIds(): List<Long> =
            vm.uiState.value.results
                .map { it.messageMetaId }
    }

    private fun createCountingSearchHarness(dispatcher: kotlinx.coroutines.CoroutineDispatcher): CountingSearchHarness {
        var simLookupCount = 0
        var boundedQueryCount = 0
        val countingSimProvider =
            object : ActiveSimProvider {
                override fun hasReadPhoneStatePermission(): Boolean = false

                override fun getActiveSims(): List<ActiveSimSlot> {
                    simLookupCount++
                    return emptyList()
                }

                override fun getDefaultSmsSubscriptionId(): Int = -1
            }
        val countingBoundedDao =
            createCountingBoundedQueryDao(db.boundedMessageQueryDao()) {
                boundedQueryCount++
            }
        val repo =
            MessageSearchRepository(
                dao = db.vaultTrashDao(),
                boundedQueryDao = countingBoundedDao,
                activeSimProvider = countingSimProvider,
                appMetadataDao = db.appMetadataDao(),
                database = db,
            )
        val store = SearchPreferencesAndSavedSearchStore(db.appMetadataDao())
        val vm =
            OfflineSearchViewModel(
                repository = repo,
                activeSimProvider = EmptyActiveSimProvider,
                ioDispatcher = dispatcher,
                debounceMillis = 0L,
                savedSearchStore = store,
                invalidationDebounceMillis = 50L,
            )
        return CountingSearchHarness(
            vm = vm,
            simCounter = { simLookupCount },
            queryCounter = { boundedQueryCount },
        )
    }

    @Test
    fun observeSearchInvalidations_fallsBackToAppMetadataTableWhenIncludeDraftsTrueAndDaoNull() =
        runTest {
            val baseTime = 1_766_600_000_000L
            val repoWithoutMetadataDao =
                MessageSearchRepository(
                    dao = db.vaultTrashDao(),
                    boundedQueryDao = db.boundedMessageQueryDao(),
                    activeSimProvider = EmptyActiveSimProvider,
                    appMetadataDao = null,
                    database = db,
                )

            val eagerDispatcher = UnconfinedTestDispatcher(testScheduler)
            val nonDraftEvents = mutableListOf<Unit>()
            val nonDraftJob =
                backgroundScope.launch(eagerDispatcher) {
                    repoWithoutMetadataDao.observeSearchInvalidations(includeDrafts = false).collect { nonDraftEvents += it }
                }

            db.appMetadataDao().upsert(
                AppMetadataEntity("reply_draft:thread:50", "Draft text", baseTime, baseTime),
            )
            advanceUntilIdle()
            assertTrue(nonDraftEvents.isEmpty())
            nonDraftJob.cancel()

            val draftEvents = mutableListOf<Unit>()
            val draftJob =
                backgroundScope.launch(eagerDispatcher) {
                    repoWithoutMetadataDao.observeSearchInvalidations(includeDrafts = true).collect { draftEvents += it }
                }

            db.appMetadataDao().upsert(
                AppMetadataEntity("reply_draft:thread:51", "Another draft", baseTime + 1_000L, baseTime + 1_000L),
            )
            advanceUntilIdle()
            assertEquals(1, draftEvents.size)
            draftJob.cancel()
        }

    @Test
    fun preferenceStoreObservers_deduplicateUnchangedMetadataValuesAndUnrelatedWrites() =
        runTest {
            val baseTime = 1_766_700_000_000L
            val eagerDispatcher = UnconfinedTestDispatcher(testScheduler)
            val store = SearchPreferencesAndSavedSearchStore(db.appMetadataDao())
            val historyEmissions = mutableListOf<Boolean>()
            val savedSearchEmissions = mutableListOf<List<SavedSearchPreset>>()

            val historyJob =
                backgroundScope.launch(eagerDispatcher) {
                    store.observeSearchHistoryEnabled().collect { historyEmissions += it }
                }
            val savedJob =
                backgroundScope.launch(eagerDispatcher) {
                    store.observeSavedSearches().collect { savedSearchEmissions += it }
                }
            advanceUntilIdle()
            assertEquals(listOf(true), historyEmissions)
            assertEquals(listOf(emptyList<SavedSearchPreset>()), savedSearchEmissions)

            // Unrelated app_metadata writes must not cause re-emission.
            db.appMetadataDao().upsert(
                AppMetadataEntity("unrelated_key", "abc", baseTime, baseTime),
            )
            advanceUntilIdle()
            assertEquals(1, historyEmissions.size)
            assertEquals(1, savedSearchEmissions.size)

            // Persist initial values -> each observer emits once.
            store.setSearchHistoryEnabled(false, nowMillis = baseTime + 1_000L)
            store.saveSearch(
                name = "Bills",
                query = "invoice",
                filters = SearchFilterCriteria(),
                nowMillis = baseTime + 2_000L,
            )
            advanceUntilIdle()
            assertEquals(listOf(true, false), historyEmissions)
            assertEquals(2, savedSearchEmissions.size)
            assertEquals(listOf("Bills"), savedSearchEmissions.last().map { it.name })

            // Upserting the same metadataValue with a newer timestamp must NOT re-emit or re-decode.
            val currentSavedRaw = db.appMetadataDao().getByKey(SearchPreferencesAndSavedSearchStore.KEY_SAVED_SEARCHES)!!.metadataValue
            db.appMetadataDao().upsertValue(
                key = SearchPreferencesAndSavedSearchStore.KEY_SEARCH_HISTORY_ENABLED,
                value = "false",
                nowMillis = baseTime + 3_000L,
            )
            db.appMetadataDao().upsertValue(
                key = SearchPreferencesAndSavedSearchStore.KEY_SAVED_SEARCHES,
                value = currentSavedRaw,
                nowMillis = baseTime + 4_000L,
            )
            advanceUntilIdle()
            assertEquals(2, historyEmissions.size)
            assertEquals(2, savedSearchEmissions.size)

            // Changing metadataValue emits the updated value immediately.
            store.setSearchHistoryEnabled(true, nowMillis = baseTime + 5_000L)
            advanceUntilIdle()
            assertEquals(listOf(true, false, true), historyEmissions)

            historyJob.cancel()
            savedJob.cancel()
        }

    private suspend fun seedMessage(
        providerId: Long,
        body: String,
        timestampMillis: Long,
        storageState: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
    ): Long {
        val metaId =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = providerId,
                    address = "VM-BANK-S",
                    protocol = MessageProtocol.SMS,
                    providerMessageId = providerId,
                    storageState = storageState,
                    timestampMillis = timestampMillis,
                    isRead = true,
                    displayTitle = "Bank",
                    previewSummary = body,
                    createdAtMillis = timestampMillis,
                    updatedAtMillis = timestampMillis,
                ),
            )
        if (storageState == MessageStorageState.PROVIDER_BACKED) {
            db.vaultTrashDao().upsertFtsEntry(
                MessageSearchFtsEntity(
                    rowId = metaId,
                    senderAddress = "VM-BANK-S",
                    displayTitle = "Bank",
                    searchableBody = body,
                ),
            )
        }
        return metaId
    }

    private fun auditEntity(
        providerId: Long,
        category: SmsCategory,
        timestampMillis: Long,
    ): ClassificationAuditEntity =
        ClassificationAuditEntity(
            messageId = "sms:$providerId",
            category = category.name,
            customFolderName = null,
            labelsCsv = "",
            transactionScore = 0.1,
            promotionScore = 0.9,
            confidence = 0.95,
            traiSuffix = "S",
            traiPriorWeight = 0.2,
            winningRuleId = "test_audit",
            rulePackVersion = "v1",
            normalizedTemplateHash = "hash-$providerId",
            phishingFlagged = false,
            passbookEligible = false,
            visibleInAllMessages = true,
            evaluatedAtEpochMs = timestampMillis,
        )

    private fun createCountingVaultDao(onSearch: () -> Unit): VaultTrashDao =
        Proxy.newProxyInstance(
            VaultTrashDao::class.java.classLoader,
            arrayOf(VaultTrashDao::class.java),
        ) { _, method, _ ->
            if (method.name == "searchProviderBackedMessages") {
                onSearch()
            }
            emptyList<Any>()
        } as VaultTrashDao

    private fun createCountingBoundedQueryDao(
        delegate: BoundedMessageQueryDao,
        onQuery: () -> Unit,
    ): BoundedMessageQueryDao =
        Proxy.newProxyInstance(
            BoundedMessageQueryDao::class.java.classLoader,
            arrayOf(BoundedMessageQueryDao::class.java),
        ) { _, method, args ->
            if (method.name.startsWith("search") || method.name.startsWith("query")) {
                onQuery()
            }
            val safeArgs = args ?: emptyArray()
            method.invoke(delegate, *safeArgs)
        } as BoundedMessageQueryDao
}
