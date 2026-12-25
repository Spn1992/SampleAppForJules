package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.RecentSearchQueryDao
import com.mysmsapp.privatesms.core.database.RecentSearchQueryEntity
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN536PaginationAndSingleErrorChannelTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val info =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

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
    fun partialMatchSummaryPlural_formatsSingularAndPlural() {
        val resources = ApplicationProvider.getApplicationContext<Context>().resources
        assertEquals(
            "Showing 1 match so far",
            resources.getQuantityString(R.plurals.offline_search_match_summary_partial, 1, 1),
        )
        assertEquals(
            "Showing 5 matches so far",
            resources.getQuantityString(R.plurals.offline_search_match_summary_partial, 5, 5),
        )
    }

    @Test
    fun offlineSearchTab_matchSummarySwitchesBetweenPartialAndFullHistoryWithPoliteLiveRegion() {
        val hasMoreState = mutableStateOf(true)
        val resultsState = mutableStateOf(listOf(sampleMetaRecord(1L)))

        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = resultsState.value,
                    query = "invoice",
                    onQueryChange = {},
                    onOpenConversation = {},
                    hasMore = hasMoreState.value,
                    onLoadMore = { hasMoreState.value = false },
                )
            }
        }

        val politeMatcher = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        composeRule
            .onNodeWithTag("offline_search_match_summary")
            .assertIsDisplayed()
            .assert(politeMatcher)
        composeRule.onNodeWithText("Showing 1 match so far").assertIsDisplayed()
        composeRule.onNodeWithText("Showing 1 match across full inbox history").assertDoesNotExist()

        resultsState.value = listOf(sampleMetaRecord(1L), sampleMetaRecord(2L))
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Showing 2 matches so far").assertIsDisplayed()

        composeRule.onNodeWithTag("offline_search_load_more_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Showing 2 matches across full inbox history").assertIsDisplayed()
        composeRule.onNodeWithText("Showing 2 matches so far").assertDoesNotExist()
    }

    @Test
    fun viewModel_savedSearchAndHistoryTogglePersistenceErrors_emitEventOnlyAndRecoverOnRetry() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val flakyMetadataDao = FlakyAppMetadataDao(db.appMetadataDao())
                val vm = createViewModel(dispatcher = dispatcher, metadataDao = flakyMetadataDao)
                val events = mutableListOf<OfflineSearchUiEvent>()
                val collector = backgroundScope.launch(dispatcher) { vm.uiEvents.collect { events += it } }
                advanceUntilIdle()

                flakyMetadataDao.failNextWrite = true
                vm.setSearchHistoryEnabled(false)
                advanceUntilIdle()
                assertPersistenceErrorOnly(vm, events, R.string.offline_search_error_history_toggle)
                vm.retrySearch()
                advanceUntilIdle()
                assertFalse(vm.uiState.value.isSearchHistoryEnabled)

                vm.onQueryChange("invoice")
                flakyMetadataDao.failNextWrite = true
                vm.saveCurrentSearch("Bills")
                advanceUntilIdle()
                assertPersistenceErrorOnly(vm, events, R.string.offline_search_error_save_preset)
                vm.retrySearch()
                advanceUntilIdle()
                val preset =
                    vm.uiState.value.savedSearches
                        .single()

                flakyMetadataDao.failNextWrite = true
                vm.deleteSavedSearch(preset.id)
                advanceUntilIdle()
                assertPersistenceErrorOnly(vm, events, R.string.offline_search_error_delete_preset)
                vm.retrySearch()
                advanceUntilIdle()
                assertTrue(
                    vm.uiState.value.savedSearches
                        .isEmpty(),
                )

                flakyMetadataDao.failNextWrite = true
                vm.restoreSavedSearch(preset)
                advanceUntilIdle()
                assertPersistenceErrorOnly(vm, events, R.string.offline_search_error_restore_preset)
                vm.retrySearch()
                advanceUntilIdle()
                assertEquals(listOf(preset), vm.uiState.value.savedSearches)
                collector.cancel()
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun viewModel_recentQueryPersistenceErrors_emitEventOnlyRecoverOnRetryAndClearOnNewSearch() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val flakyRecents = FlakyRecentSearchDao(listOf("hdfc", "invoice"))
                val vm = createViewModel(dispatcher = dispatcher, recentDao = flakyRecents)
                val events = mutableListOf<OfflineSearchUiEvent>()
                val collector = backgroundScope.launch(dispatcher) { vm.uiEvents.collect { events += it } }
                advanceUntilIdle()

                flakyRecents.failNextDelete = true
                vm.deleteRecentQuery("hdfc")
                advanceUntilIdle()
                assertPersistenceErrorOnly(vm, events, R.string.offline_search_error_delete_recent)
                vm.retrySearch()
                advanceUntilIdle()
                assertEquals(listOf("invoice"), vm.uiState.value.recentQueries)

                flakyRecents.failNextClear = true
                vm.clearAllRecentQueries()
                advanceUntilIdle()
                assertPersistenceErrorOnly(vm, events, R.string.offline_search_error_clear_recents)
                vm.retrySearch()
                advanceUntilIdle()
                assertTrue(
                    vm.uiState.value.recentQueries
                        .isEmpty(),
                )

                flakyRecents.failNextUpsert = true
                vm.restoreRecentQueries(listOf("invoice"))
                advanceUntilIdle()
                assertPersistenceErrorOnly(vm, events, R.string.offline_search_error_restore_recents)
                vm.retrySearch()
                advanceUntilIdle()
                assertEquals(listOf("invoice"), vm.uiState.value.recentQueries)

                flakyRecents.failNextDelete = true
                vm.deleteRecentQuery("invoice")
                advanceUntilIdle()
                vm.onQueryChange("cleared")
                advanceUntilIdle()
                vm.retrySearch()
                advanceUntilIdle()
                assertEquals(listOf("invoice"), vm.uiState.value.recentQueries)
                collector.cancel()
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun route_persistenceErrorShowsSingleSnackbarRetryWithoutInlineErrorBanner() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                seedIndexedMessages(db, count = 1)
                val flakyMetadataDao = FlakyAppMetadataDao(db.appMetadataDao())
                val vm = createViewModel(dispatcher = dispatcher, metadataDao = flakyMetadataDao)
                composeRule.setContent {
                    MySmsTheme {
                        OfflineSearchRoute(
                            onOpenConversation = { _, _, _ -> },
                            viewModel = vm,
                        )
                    }
                }
                vm.onQueryChange("Invoice")
                advanceUntilIdle()
                composeRule.waitForIdle()

                flakyMetadataDao.failNextWrite = true
                vm.saveCurrentSearch("Bills")
                advanceUntilIdle()
                composeRule.waitForIdle()

                composeRule.onNodeWithTag("offline_search_error_state").assertDoesNotExist()
                composeRule.onNodeWithTag("offline_search_snackbar_host").assertIsDisplayed()
                composeRule.onNodeWithText(OfflineSearchViewModel.SAVE_PRESET_ERROR_MESSAGE).assertIsDisplayed()
                composeRule.onAllNodesWithText("Retry").assertCountEquals(1)

                composeRule.onNodeWithText("Retry").performClick()
                advanceUntilIdle()
                composeRule.waitForIdle()
                assertEquals(1, vm.uiState.value.savedSearches.size)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun viewModelAndRoute_blockingSearchAndLoadMoreErrors_showBannerWithoutPersistenceEvent() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val totalRows = MessageSearchRepository.DEFAULT_SEARCH_PAGE_LIMIT + 3
                seedIndexedMessages(db, count = totalRows)
                val flakyVaultDao = FlakyVaultTrashDao(db.vaultTrashDao())
                val vm = createViewModel(dispatcher = dispatcher, vaultDao = flakyVaultDao)
                val events = mutableListOf<OfflineSearchUiEvent>()
                val collector = backgroundScope.launch(dispatcher) { vm.uiEvents.collect { events += it } }
                composeRule.setContent {
                    MySmsTheme {
                        OfflineSearchRoute(
                            onOpenConversation = { _, _, _ -> },
                            viewModel = vm,
                        )
                    }
                }

                flakyVaultDao.failNextSearch = true
                vm.onQueryChange("Invoice")
                advanceUntilIdle()
                composeRule.waitForIdle()
                assertEquals(OfflineSearchViewModel.SEARCH_ERROR_MESSAGE, vm.uiState.value.errorMessage)
                assertEquals(R.string.offline_search_error_search, vm.uiState.value.errorMessageRes)
                assertTrue(events.none { it is OfflineSearchUiEvent.PersistenceError })
                composeRule.onNodeWithTag("offline_search_error_state").assertIsDisplayed()

                composeRule.onNodeWithTag("offline_search_retry_button").performClick()
                advanceUntilIdle()
                composeRule.waitForIdle()
                assertNull(vm.uiState.value.errorMessage)
                assertTrue(vm.uiState.value.hasMore)

                flakyVaultDao.failNextSearch = true
                vm.loadMoreResults()
                advanceUntilIdle()
                composeRule.waitForIdle()
                assertEquals(OfflineSearchViewModel.SEARCH_ERROR_MESSAGE, vm.uiState.value.errorMessage)
                assertEquals(R.string.offline_search_error_search, vm.uiState.value.errorMessageRes)
                assertTrue(events.none { it is OfflineSearchUiEvent.PersistenceError })
                composeRule.onNodeWithTag("offline_search_error_state").assertIsDisplayed()

                composeRule.onNodeWithTag("offline_search_retry_button").performClick()
                advanceUntilIdle()
                composeRule.waitForIdle()
                assertNull(vm.uiState.value.errorMessage)
                assertEquals(totalRows, vm.uiState.value.results.size)
                assertFalse(vm.uiState.value.hasMore)
                collector.cancel()
            } finally {
                Dispatchers.resetMain()
            }
        }

    private fun createViewModel(
        dispatcher: CoroutineDispatcher,
        vaultDao: VaultTrashDao = db.vaultTrashDao(),
        recentDao: RecentSearchQueryDao = db.recentSearchQueryDao(),
        metadataDao: AppMetadataDao = db.appMetadataDao(),
    ): OfflineSearchViewModel =
        OfflineSearchViewModel(
            repository =
                MessageSearchRepository(
                    dao = vaultDao,
                    recentSearchQueryDao = recentDao,
                    classificationAuditDao = db.classificationAuditDao(),
                    activeSimProvider = EmptyActiveSimProvider,
                    starredMessageDao = db.starredMessageDao(),
                    contactsResolver = EmptyContactsResolver,
                ),
            activeSimProvider = EmptyActiveSimProvider,
            ioDispatcher = dispatcher,
            debounceMillis = 0L,
            contactsResolver = EmptyContactsResolver,
            savedSearchStore = SearchPreferencesAndSavedSearchStore(metadataDao),
        )
}

private fun assertPersistenceErrorOnly(
    vm: OfflineSearchViewModel,
    events: List<OfflineSearchUiEvent>,
    expectedMessageRes: Int,
) {
    assertNull(vm.uiState.value.errorMessage)
    assertNull(vm.uiState.value.errorMessageRes)
    val lastEvent = events.lastOrNull() as? OfflineSearchUiEvent.PersistenceError
    assertEquals(expectedMessageRes, lastEvent?.messageRes)
}

private fun sampleMetaRecord(id: Long): MessageMetaRecord =
    MessageMetaRecord(
        messageMetaId = id,
        threadId = 10L + id,
        address = "HDFCBK-T",
        protocol = MessageProtocol.SMS,
        providerMessageId = 100L + id,
        storageState = MessageStorageState.PROVIDER_BACKED,
        originBeforeTrash = null,
        timestampMillis = 1_765_500_000_000L + id * 1_000L,
        isRead = true,
        displayTitle = "HDFCBK-T",
        previewSummary = "Invoice #$id received",
        attachmentCount = 0,
        mmsPhotoCount = 0,
        trashedAtMillis = null,
        purgeEligibleAtMillis = null,
    )

private suspend fun seedIndexedMessages(
    db: PrivateSmsDatabase,
    count: Int,
) {
    val baseTime = 1_765_500_000_000L
    repeat(count) { index ->
        val id = (index + 1).toLong()
        val timestamp = baseTime + id * 1_000L
        val address = "+1555000$id"
        val body = "Invoice #$id for offline search pagination"
        val metaId =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    protocol = MessageProtocol.SMS,
                    providerMessageId = id,
                    threadId = id,
                    address = address,
                    displayTitle = address,
                    previewSummary = body,
                    timestampMillis = timestamp,
                    isRead = true,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    createdAtMillis = timestamp,
                    updatedAtMillis = timestamp,
                ),
            )
        db.vaultTrashDao().upsertFtsEntry(
            MessageSearchFtsEntity(
                rowId = metaId,
                senderAddress = address,
                displayTitle = address,
                searchableBody = body,
            ),
        )
    }
}

private class FlakyAppMetadataDao(
    private val delegate: AppMetadataDao,
) : AppMetadataDao by delegate {
    var failNextWrite = false

    override suspend fun upsertValue(
        key: String,
        value: String,
        nowMillis: Long,
    ) {
        if (failNextWrite) {
            failNextWrite = false
            throw IOException("Simulated metadata write failure")
        }
        delegate.upsertValue(key, value, nowMillis)
    }
}

private class FlakyVaultTrashDao(
    private val delegate: VaultTrashDao,
) : VaultTrashDao by delegate {
    var failNextSearch = false

    override suspend fun searchProviderBackedMessages(ftsQuery: String): List<MessageMetaEntity> {
        if (failNextSearch) {
            failNextSearch = false
            throw IOException("Simulated search query failure")
        }
        return delegate.searchProviderBackedMessages(ftsQuery)
    }
}

private class FlakyRecentSearchDao(
    initialQueries: List<String>,
) : RecentSearchQueryDao {
    private val entries =
        MutableStateFlow(
            initialQueries.mapIndexed { idx, query ->
                RecentSearchQueryEntity(
                    normalizedQuery = query.lowercase(),
                    queryText = query,
                    lastUsedEpochMillis = 10_000L - idx * 1_000L,
                )
            },
        )
    var failNextDelete = false
    var failNextClear = false
    var failNextUpsert = false

    override fun observeRecentQueries(limit: Int): Flow<List<RecentSearchQueryEntity>> = entries

    override suspend fun getRecentQueries(limit: Int): List<RecentSearchQueryEntity> = entries.value.take(limit)

    override suspend fun upsertQuery(entity: RecentSearchQueryEntity) {
        if (failNextUpsert) {
            failNextUpsert = false
            throw IOException("Simulated recent upsert failure")
        }
        entries.value = listOf(entity) + entries.value.filterNot { it.normalizedQuery == entity.normalizedQuery }
    }

    override suspend fun deleteByNormalizedQuery(normalizedQuery: String) {
        if (failNextDelete) {
            failNextDelete = false
            throw IOException("Simulated recent delete failure")
        }
        entries.value = entries.value.filterNot { it.normalizedQuery == normalizedQuery }
    }

    override suspend fun clearAll() {
        if (failNextClear) {
            failNextClear = false
            throw IOException("Simulated recent clear failure")
        }
        entries.value = emptyList()
    }
}
