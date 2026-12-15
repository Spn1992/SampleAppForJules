package com.mysmsapp.privatesms.feature.search

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.mysmsapp.privatesms.core.database.RecentSearchQueryDao
import com.mysmsapp.privatesms.core.database.RecentSearchQueryEntity
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OfflineSearchViewModelAndScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private class InMemoryRecentSearchDao : RecentSearchQueryDao {
        private val state = MutableStateFlow<List<RecentSearchQueryEntity>>(emptyList())

        override fun observeRecentQueries(limit: Int): Flow<List<RecentSearchQueryEntity>> = state

        override suspend fun getRecentQueries(limit: Int): List<RecentSearchQueryEntity> = state.value.take(limit)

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
                )
            }
        }

        composeRule.onNodeWithTag("offline_search_input").assertIsDisplayed()
        composeRule.onNodeWithTag("offline_search_clear_button").assertIsDisplayed().performClick()
        assertTrue(cleared)

        composeRule.onNodeWithTag("search_filter_transactions").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("search_filter_date").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("search_filter_sim").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("search_filter_attachments").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("search_filter_amounts").performScrollTo().assertIsDisplayed()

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
}
