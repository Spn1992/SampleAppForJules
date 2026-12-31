package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OfflineSearchViewModelAndScreenTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val componentActivityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(componentActivityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private class InMemoryRecentSearchDao : RecentSearchQueryDao {
        private val state = MutableStateFlow<List<RecentSearchQueryEntity>>(emptyList())

        override fun observeRecentQueries(limit: Int): Flow<List<RecentSearchQueryEntity>> = state

        override suspend fun upsertQuery(entity: RecentSearchQueryEntity) {
            val filtered = state.value.filterNot { it.normalizedQuery == entity.normalizedQuery }
            state.value = listOf(entity) + filtered
        }

        override suspend fun deleteByNormalizedQuery(normalizedQuery: String) {
            state.value = state.value.filterNot { it.normalizedQuery == normalizedQuery }
        }

        override suspend fun clearAll() {
            state.value = emptyList()
        }
    }

    @Test
    fun offlineSearchTab_rendersFiltersClearAndDeletableRecentQueries() {
        var cleared = false
        var deletedRecent: String? = null
        var clickedThread: Pair<String, Long>? = null

        val sampleResult =
            MessageMetaRecord(
                messageMetaId = 10L,
                threadId = 77L,
                address = "AX-HDFCBK-S",
                protocol = MessageProtocol.SMS,
                providerMessageId = 100L,
                storageState = MessageStorageState.PROVIDER_BACKED,
                originBeforeTrash = null,
                timestampMillis = 1_710_000_000_000L,
                isRead = true,
                displayTitle = "AX-HDFCBK-S",
                previewSummary = "INR 1,250 debited via UPI",
                attachmentCount = 0,
                mmsPhotoCount = 0,
                trashedAtMillis = null,
                purgeEligibleAtMillis = null,
            )

        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = listOf(sampleResult),
                    query = "debited",
                    onQueryChange = {},
                    onOpenConversation = {},
                    onOpenConversationThread = { addr, tid -> clickedThread = addr to tid },
                    onClearQuery = { cleared = true },
                    recentQueries = listOf("invoice", "hdfc"),
                    onDeleteRecentQuery = { deletedRecent = it },
                    onToggleCategoryFilter = {},
                    onSetDateRange = {},
                    onSetSimFilter = {},
                    onSetMediaFilter = {},
                    onToggleAmountOnly = {},
                    onClearFilters = {},
                )
            }
        }

        composeRule.onNodeWithTag("offline_search_input").assertIsDisplayed()
        composeRule.onNodeWithTag("offline_search_clear_button").assertIsDisplayed().performClick()
        assertTrue(cleared)

        composeRule.onNodeWithTag("search_filters_trigger").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("offline_search_filters_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("search_filter_transactions").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("search_filter_media_videos").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("search_filter_date_7d").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("search_filter_sim_1").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("search_filter_amounts").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("search_sheet_done_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("offline_search_result_10").performClick()
        assertEquals("AX-HDFCBK-S" to 77L, clickedThread)
        assertEquals(null, deletedRecent)
    }

    @Test
    fun offlineSearchTab_showsRecentQueriesWhenQueryBlank_andAllowsDeletion() {
        var deletedRecent: String? = null
        var selectedRecent: String? = null

        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = emptyList(),
                    query = "",
                    onQueryChange = {},
                    onOpenConversation = {},
                    recentQueries = listOf("invoice", "otp"),
                    onSelectRecentQuery = { selectedRecent = it },
                    onDeleteRecentQuery = { deletedRecent = it },
                )
            }
        }

        composeRule.onNodeWithText("invoice").assertIsDisplayed()
        composeRule.onNodeWithTag("delete_recent_search_0").performClick()
        assertEquals("invoice", deletedRecent)

        composeRule.onNodeWithTag("recent_search_item_1").performClick()
        assertEquals("otp", selectedRecent)
    }

    @Test
    fun offlineSearchTab_exposesPoliteLiveRegionForErrorBannerAndEmptyResults_andRetriesOnClick() {
        var retryClicks = 0
        val errorText = "Unable to search offline index right now."
        val activeError = androidx.compose.runtime.mutableStateOf<String?>(errorText)

        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = emptyList(),
                    query = "missing",
                    onQueryChange = {},
                    onOpenConversation = {},
                    errorMessage = activeError.value,
                    onRetrySearch = { retryClicks++ },
                    onSetResultGrouping = {},
                    onToggleSortOrder = {},
                )
            }
        }

        composeRule
            .onNodeWithTag("offline_search_error_state")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
        composeRule.onNodeWithText("Couldn’t complete search").assertIsDisplayed()
        composeRule.onNodeWithText(errorText).assertIsDisplayed()
        composeRule.onNodeWithTag("offline_search_results_controls").assertDoesNotExist()
        composeRule.onNodeWithTag("offline_search_empty_results").assertDoesNotExist()

        composeRule
            .onNodeWithTag("offline_search_retry_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()
        assertEquals(1, retryClicks)

        composeRule.runOnUiThread { activeError.value = null }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("offline_search_results_controls").assertDoesNotExist()
        composeRule
            .onNodeWithTag("offline_search_empty_results")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        val emptyNode =
            composeRule
                .onNodeWithTag("offline_search_empty_results_status")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()
        val mergedEmptyTexts = emptyNode.config[SemanticsProperties.Text].map { it.text }
        assertTrue(
            "Expected empty results text merged in live-region semantics",
            mergedEmptyTexts.contains("No matching inbox messages found."),
        )
    }

    @Test
    fun offlineSearchTab_blankQueryGuidanceOmitsLiveRegionSemantics() {
        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = emptyList(),
                    query = "",
                    onQueryChange = {},
                    onOpenConversation = {},
                    recentQueries = emptyList(),
                )
            }
        }

        val guidanceNode =
            composeRule
                .onNodeWithText("Search inbox messages offline. Locked Vault and Trash messages are strictly excluded.")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
                .fetchSemanticsNode()
        assertNull(guidanceNode.parent?.config?.getOrNull(SemanticsProperties.LiveRegion))
    }

    @Test
    fun recentSearchQueries_persistAndDeleteInRepository() =
        runTest {
            val recentDao = InMemoryRecentSearchDao()
            val dummyVaultDao =
                java.lang.reflect.Proxy.newProxyInstance(
                    VaultTrashDao::class.java.classLoader,
                    arrayOf(VaultTrashDao::class.java),
                ) { _, _, _ -> emptyList<Any>() } as VaultTrashDao
            val repo = MessageSearchRepository(dummyVaultDao, recentDao)

            repo.recordRecentQuery("  HDFC UPI  ", nowMillis = 1000L)
            repo.recordRecentQuery("invoice", nowMillis = 2000L)

            val observed = repo.observeRecentQueries().first()
            assertEquals(listOf("invoice", "HDFC UPI"), observed)

            repo.deleteRecentQuery("hdfc upi")
            assertEquals(listOf("invoice"), repo.observeRecentQueries().first())

            repo.clearRecentQueries()
            assertTrue(repo.observeRecentQueries().first().isEmpty())
        }

    @Test
    fun viewModel_debouncesSearchBy250ms() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val recentDao = InMemoryRecentSearchDao()
                var queryCount = 0
                val dummyVaultDao =
                    java.lang.reflect.Proxy.newProxyInstance(
                        VaultTrashDao::class.java.classLoader,
                        arrayOf(VaultTrashDao::class.java),
                    ) { _, method, _ ->
                        if (method.name == "searchProviderBackedMessages") {
                            queryCount++
                        }
                        emptyList<Any>()
                    } as VaultTrashDao
                val repo = MessageSearchRepository(dummyVaultDao, recentDao)
                val vm =
                    OfflineSearchViewModel(
                        repository = repo,
                        ioDispatcher = dispatcher,
                        debounceMillis = 250L,
                    )

                vm.onQueryChange("h")
                advanceTimeBy(100L)
                vm.onQueryChange("hd")
                advanceTimeBy(100L)
                vm.onQueryChange("hdfc")
                assertEquals(0, queryCount)

                advanceTimeBy(260L)
                advanceUntilIdle()
                assertEquals(1, queryCount)
            } finally {
                Dispatchers.resetMain()
            }
        }

    private suspend fun seedInvoiceMessages(
        db: PrivateSmsDatabase,
        totalRows: Int,
        baseTime: Long,
    ) {
        for (i in 1..totalRows) {
            val body = "Invoice statement #$i"
            val id =
                db.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = i.toLong(),
                        address = "VM-BILL-S",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = i.toLong(),
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = baseTime + i * 1_000L,
                        isRead = true,
                        displayTitle = "Billing",
                        previewSummary = body,
                        createdAtMillis = baseTime,
                        updatedAtMillis = baseTime,
                    ),
                )
            db.vaultTrashDao().upsertFtsEntry(
                MessageSearchFtsEntity(
                    rowId = id,
                    senderAddress = "VM-BILL-S",
                    displayTitle = "Billing",
                    searchableBody = body,
                ),
            )
        }
    }

    @Test
    fun viewModel_exposesHasMore_andLoadsOlderMatchesWithoutDuplicates() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                val totalRows = MessageSearchRepository.DEFAULT_SEARCH_PAGE_LIMIT + 5
                seedInvoiceMessages(db, totalRows, baseTime = 1_765_500_000_000L)
                val repo =
                    MessageSearchRepository(
                        dao = db.vaultTrashDao(),
                        boundedQueryDao = db.boundedMessageQueryDao(),
                        recentSearchQueryDao = db.recentSearchQueryDao(),
                        classificationAuditDao = db.classificationAuditDao(),
                        activeSimProvider = EmptyActiveSimProvider,
                        starredMessageDao = db.starredMessageDao(),
                        contactsResolver = EmptyContactsResolver,
                    )
                val vm = OfflineSearchViewModel(repository = repo, ioDispatcher = dispatcher, debounceMillis = 0L)

                vm.onQueryChange("Invoice")
                advanceUntilIdle()
                assertEquals(MessageSearchRepository.DEFAULT_SEARCH_PAGE_LIMIT, vm.uiState.value.results.size)
                assertTrue(vm.uiState.value.hasMore)

                vm.loadMoreResults()
                advanceUntilIdle()
                assertEquals(totalRows, vm.uiState.value.results.size)
                assertEquals(
                    totalRows,
                    vm.uiState.value.results
                        .map { it.messageMetaId }
                        .toSet()
                        .size,
                )
                assertFalse(vm.uiState.value.hasMore)
            } finally {
                db.close()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun offlineSearchTab_showsLoadMoreButtonWhenHasMore_andInvokesCallback() {
        var loadMoreClicks = 0
        val sampleResult =
            MessageMetaRecord(
                messageMetaId = 10L,
                threadId = 77L,
                address = "AX-HDFCBK-S",
                protocol = MessageProtocol.SMS,
                providerMessageId = 100L,
                storageState = MessageStorageState.PROVIDER_BACKED,
                originBeforeTrash = null,
                timestampMillis = 1_710_000_000_000L,
                isRead = true,
                displayTitle = "AX-HDFCBK-S",
                previewSummary = "INR 1,250 debited via UPI",
                attachmentCount = 0,
                mmsPhotoCount = 0,
                trashedAtMillis = null,
                purgeEligibleAtMillis = null,
            )

        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = listOf(sampleResult),
                    query = "debited",
                    onQueryChange = {},
                    onOpenConversation = {},
                    hasMore = true,
                    onLoadMore = { loadMoreClicks++ },
                )
            }
        }

        composeRule.onNodeWithTag("offline_search_load_more_button").assertIsDisplayed().performClick()
        assertEquals(1, loadMoreClicks)
    }

    @Test
    fun offlineSearchTab_errorClearFiltersAndSmoothRefinementLoadingPreserveResults() {
        var clearFilterClicks = 0
        val sampleResult = sampleOfflineSearchResult()
        val resultsState = androidx.compose.runtime.mutableStateOf<List<MessageMetaRecord>>(emptyList())
        val isLoadingState = androidx.compose.runtime.mutableStateOf(false)
        val errorState = androidx.compose.runtime.mutableStateOf<String?>("Search failed")

        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = resultsState.value,
                    query = "debited",
                    onQueryChange = {},
                    onOpenConversation = {},
                    isLoading = isLoadingState.value,
                    errorMessage = errorState.value,
                    filters = SearchFilterCriteria(unreadOnly = true),
                    onClearFilters = { clearFilterClicks++ },
                    onSetResultGrouping = {},
                    onToggleSortOrder = {},
                )
            }
        }

        composeRule.onNodeWithTag("offline_search_error_state").assertIsDisplayed()
        composeRule
            .onNodeWithTag("offline_search_error_clear_filters")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, clearFilterClicks)

        composeRule.runOnUiThread {
            errorState.value = null
            resultsState.value = listOf(sampleResult)
            isLoadingState.value = true
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("offline_search_result_10").assertIsDisplayed()
        composeRule.onNodeWithTag("offline_search_results_controls").assertIsDisplayed()
        composeRule.onNodeWithTag("offline_search_refining_indicator").assertIsDisplayed()
        composeRule.onNodeWithTag("offline_search_loading_state").assertDoesNotExist()

        composeRule.runOnUiThread {
            resultsState.value = emptyList()
            isLoadingState.value = true
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("offline_search_loading_state").assertIsDisplayed()
        composeRule.onNodeWithTag("offline_search_loading_indicator").assertIsDisplayed()
        composeRule.onNodeWithTag("offline_search_results_controls").assertDoesNotExist()
    }

    @Test
    fun viewModel_clearsStaleResultsWhenSubsequentSearchFails() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                seedInvoiceMessages(db, totalRows = 2, baseTime = 1_765_500_000_000L)
                var failNext = false
                val realDao = db.vaultTrashDao()
                val flakyDao =
                    java.lang.reflect.Proxy.newProxyInstance(
                        VaultTrashDao::class.java.classLoader,
                        arrayOf(VaultTrashDao::class.java),
                    ) { _, method, args ->
                        if (failNext && method.name.startsWith("search")) {
                            failNext = false
                            throw java.io.IOException("Simulated search failure")
                        }
                        if (args == null) method.invoke(realDao) else method.invoke(realDao, *args)
                    } as VaultTrashDao
                val repo = MessageSearchRepository(dao = flakyDao, recentSearchQueryDao = db.recentSearchQueryDao())
                val vm = OfflineSearchViewModel(repository = repo, ioDispatcher = dispatcher, debounceMillis = 0L)

                vm.onQueryChange("Invoice")
                advanceUntilIdle()
                assertEquals(2, vm.uiState.value.results.size)

                failNext = true
                vm.onQueryChange("Receipt")
                advanceUntilIdle()
                assertEquals(OfflineSearchViewModel.SEARCH_ERROR_MESSAGE, vm.uiState.value.errorMessage)
                assertTrue(
                    "Expected stale results cleared on search failure",
                    vm.uiState.value.results
                        .isEmpty(),
                )
                assertTrue(
                    vm.uiState.value.conversationGroups
                        .isEmpty(),
                )
            } finally {
                db.close()
                Dispatchers.resetMain()
            }
        }
}

private fun sampleOfflineSearchResult(): MessageMetaRecord =
    MessageMetaRecord(
        messageMetaId = 10L,
        threadId = 77L,
        address = "AX-HDFCBK-S",
        protocol = MessageProtocol.SMS,
        providerMessageId = 100L,
        storageState = MessageStorageState.PROVIDER_BACKED,
        originBeforeTrash = null,
        timestampMillis = 1_710_000_000_000L,
        isRead = true,
        displayTitle = "AX-HDFCBK-S",
        previewSummary = "INR 1,250 debited via UPI",
        attachmentCount = 0,
        mmsPhotoCount = 0,
        trashedAtMillis = null,
        purgeEligibleAtMillis = null,
    )
