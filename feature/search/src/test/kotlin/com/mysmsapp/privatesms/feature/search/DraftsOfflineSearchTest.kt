package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ThreadDraftSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class DraftsOfflineSearchTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private lateinit var db: PrivateSmsDatabase

    private class FakeDraftSorter(
        initialDrafts: Map<String, ThreadDraftSummary> = emptyMap(),
    ) : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> = MutableStateFlow(InboxSortingState.UpToDate(0))
        override val draftsByThreadKey = MutableStateFlow(initialDrafts)

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit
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
    fun searchFilterCriteria_draftsOnlyIncrementsActiveFilterCountAndRoundTripsSavedPreset() =
        runTest {
            val base = SearchFilterCriteria()
            assertEquals(0, base.activeFilterCount)
            assertFalse(base.hasActiveFilters)

            val drafts = SearchFilterCriteria(draftsOnly = true)
            assertEquals(1, drafts.activeFilterCount)
            assertTrue(drafts.hasActiveFilters)

            val combined = SearchFilterCriteria(draftsOnly = true, unreadOnly = true)
            assertEquals(2, combined.activeFilterCount)

            val store = SearchPreferencesAndSavedSearchStore()
            val saved = store.saveSearch(name = "Invoice drafts", query = "invoice", filters = drafts)
            assertTrue(saved != null && saved.filters.draftsOnly)
        }

    @Test
    fun repository_draftsOnlyMatchesProviderAndFallbackDraftsAndExcludesVaultAndTrash() =
        runTest {
            val now = 1_765_800_000_000L
            val (providerDraftId, fallbackDraftId) = seedDraftInvoiceCorpus(now)
            db.appMetadataDao().upsertValue("reply_draft:thread:102", "Will pay tomorrow", now)
            val sorter = fakeProviderDraftSorter(threadId = 101L, address = "+15551111111", now = now)
            val boundedRepo = createSearchRepository(sorter = sorter, bounded = true)
            val unboundedRepo = createSearchRepository(sorter = sorter, bounded = false)

            val criteria = SearchFilterCriteria(draftsOnly = true)
            val boundedIds =
                boundedRepo
                    .searchFilteredInboxMessagesWithMetadata(rawQuery = "invoice", filters = criteria)
                    .records
                    .map { it.messageMetaId }
                    .toSet()
            val unboundedIds =
                unboundedRepo
                    .searchFilteredInboxMessagesWithMetadata(rawQuery = "invoice", filters = criteria)
                    .records
                    .map { it.messageMetaId }
                    .toSet()

            assertEquals(setOf(providerDraftId, fallbackDraftId), boundedIds)
            assertEquals(setOf(providerDraftId, fallbackDraftId), unboundedIds)

            sorter.draftsByThreadKey.value = emptyMap()
            db.appMetadataDao().deleteByKey("reply_draft:thread:102")
            val emptyResult = boundedRepo.searchFilteredInboxMessagesWithMetadata(rawQuery = "", filters = criteria)
            assertTrue(emptyResult.records.isEmpty())
        }

    private suspend fun seedDraftInvoiceCorpus(now: Long): Pair<Long, Long> {
        val providerDraftId = seedMessage(threadId = 101L, address = "+15551111111", body = "Invoice from Alice", ts = now - 1_000L)
        val fallbackDraftId = seedMessage(threadId = 102L, address = "+15552222222", body = "Invoice from Bob", ts = now - 2_000L)
        seedMessage(threadId = 103L, address = "+15553333333", body = "Invoice without draft", ts = now - 3_000L)
        seedMessage(
            threadId = 101L,
            address = "+15551111111",
            body = "Vault invoice",
            ts = now - 4_000L,
            state = MessageStorageState.VAULT_OWNED,
        )
        seedMessage(
            threadId = 102L,
            address = "+15552222222",
            body = "Trash invoice",
            ts = now - 5_000L,
            state = MessageStorageState.TRASH_OWNED,
        )
        return providerDraftId to fallbackDraftId
    }

    private fun fakeProviderDraftSorter(
        threadId: Long,
        address: String,
        now: Long,
    ): FakeDraftSorter =
        FakeDraftSorter(
            mapOf(
                "thread:$threadId" to
                    ThreadDraftSummary(
                        threadKey = "thread:$threadId",
                        threadId = threadId,
                        senderAddress = address,
                        draftBody = "On it",
                        timestampEpochMs = now,
                        draftRowId = 1L,
                    ),
            ),
        )

    private fun createSearchRepository(
        sorter: FakeDraftSorter,
        bounded: Boolean,
    ): MessageSearchRepository =
        if (bounded) {
            MessageSearchRepository(
                dao = db.vaultTrashDao(),
                boundedQueryDao = db.boundedMessageQueryDao(),
                appMetadataDao = db.appMetadataDao(),
                backgroundInboxSorter = sorter,
            )
        } else {
            MessageSearchRepository(
                dao = db.vaultTrashDao(),
                appMetadataDao = db.appMetadataDao(),
                backgroundInboxSorter = sorter,
            )
        }

    @Test
    fun viewModel_toggleDraftsOnlyUpdatesFiltersAndRunsSearch() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            try {
                val now = 1_765_800_000_000L
                val draftMsgId = seedMessage(threadId = 201L, address = "+15559990001", body = "Project update", ts = now)
                seedMessage(threadId = 202L, address = "+15559990002", body = "No draft here", ts = now - 1_000L)
                db.appMetadataDao().upsertValue("reply_draft:thread:201", "Sounds great", now)

                val repo =
                    MessageSearchRepository(
                        dao = db.vaultTrashDao(),
                        boundedQueryDao = db.boundedMessageQueryDao(),
                        appMetadataDao = db.appMetadataDao(),
                        backgroundInboxSorter = FakeDraftSorter(),
                    )
                val viewModel = OfflineSearchViewModel(repository = repo, ioDispatcher = testDispatcher, debounceMillis = 0L)
                advanceUntilIdle()

                viewModel.toggleDraftsOnly()
                advanceUntilIdle()

                assertTrue(viewModel.uiState.value.filters.draftsOnly)
                assertEquals(1, viewModel.uiState.value.filters.activeFilterCount)
                assertEquals(
                    listOf(draftMsgId),
                    viewModel.uiState.value.results
                        .map { it.messageMetaId },
                )

                viewModel.clearFilters()
                advanceUntilIdle()
                assertFalse(viewModel.uiState.value.filters.draftsOnly)
                assertTrue(
                    viewModel.uiState.value.results
                        .isEmpty(),
                )
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun offlineSearchTab_exposesDraftsQuickBrowseSheetChipAndActiveSummaryChip() {
        var filters by mutableStateOf(SearchFilterCriteria())

        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = emptyList(),
                    query = "",
                    onQueryChange = {},
                    onOpenConversation = {},
                    filters = filters,
                    onToggleDraftsOnly = { filters = filters.copy(draftsOnly = !filters.draftsOnly) },
                    onClearFilters = { filters = SearchFilterCriteria() },
                )
            }
        }

        composeRule.onNodeWithTag("search_quick_browse_drafts").assertIsDisplayed().performClick()
        assertTrue(filters.draftsOnly)
        composeRule.onNodeWithTag("search_active_filter_drafts").assertIsDisplayed()

        composeRule.onNodeWithTag("search_filters_trigger").performClick()
        composeRule
            .onNodeWithTag("search_filter_drafts")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsSelected()
            .performClick()
        assertFalse(filters.draftsOnly)
    }

    private suspend fun seedMessage(
        threadId: Long,
        address: String,
        body: String,
        ts: Long,
        state: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
    ): Long {
        val providerId = threadId * 100L + (ts % 100L)
        val metaId =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = threadId,
                    address = address,
                    protocol = MessageProtocol.SMS,
                    providerMessageId = providerId,
                    storageState = state,
                    timestampMillis = ts,
                    isRead = true,
                    displayTitle = address,
                    previewSummary = body,
                    createdAtMillis = ts,
                    updatedAtMillis = ts,
                ),
            )
        if (state == MessageStorageState.PROVIDER_BACKED) {
            db.vaultTrashDao().upsertFtsEntry(
                MessageSearchFtsEntity(
                    rowId = metaId,
                    senderAddress = address,
                    displayTitle = address,
                    searchableBody = body,
                ),
            )
        }
        return metaId
    }
}
