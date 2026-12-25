package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import org.robolectric.annotation.GraphicsMode
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
@Suppress("TooManyFunctions")
class SearchShortcutsSavedAndHistoryToggleTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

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
    fun store_persistsHistoryToggleAndSavedSearchCriteriaRoundTrip() =
        runTest {
            val store = SearchPreferencesAndSavedSearchStore(db.appMetadataDao())
            assertTrue(store.isSearchHistoryEnabled())

            store.setSearchHistoryEnabled(false, nowMillis = 1_000L)
            val reloadedStore = SearchPreferencesAndSavedSearchStore(db.appMetadataDao())
            assertFalse(reloadedStore.isSearchHistoryEnabled())
            assertFalse(reloadedStore.observeSearchHistoryEnabled().first())

            val richFilters =
                SearchFilterCriteria(
                    category = SmsCategory.TRANSACTIONS,
                    dateRange = SearchDateRange.ANY,
                    simFilter = SearchSimFilter.SIM_2,
                    attachmentsOnly = true,
                    amountOnly = true,
                    unreadOnly = true,
                    linksOnly = true,
                    mediaFilter = SearchMediaFilter.IMAGES,
                    contactFilter = "HDFC",
                    starredOnly = true,
                    senderTypeFilter = SearchSenderTypeFilter.KNOWN,
                    customStartMillis = 1_700_000_000_000L,
                    customEndMillis = 1_700_500_000_000L,
                )
            val saved =
                reloadedStore.saveSearch(
                    name = "Bank receipts",
                    query = "invoice",
                    filters = richFilters,
                    nowMillis = 2_000L,
                )
            assertNotNull(saved)

            val loaded = SearchPreferencesAndSavedSearchStore(db.appMetadataDao()).getSavedSearches()
            assertEquals(1, loaded.size)
            assertEquals("Bank receipts", loaded.first().name)
            assertEquals("invoice", loaded.first().query)
            assertEquals(richFilters, loaded.first().filters)

            reloadedStore.deleteSavedSearch(saved!!.id, nowMillis = 3_000L)
            assertTrue(reloadedStore.getSavedSearches().isEmpty())
        }

    @Test
    fun viewModel_historyPauseTogglePreventsAndResumesRecentSearchDaoWrites() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                seedMessage(1L, "Bank", "Your HDFC invoice for Rs 500")
                val repository =
                    MessageSearchRepository(
                        dao = db.vaultTrashDao(),
                        boundedQueryDao = db.boundedMessageQueryDao(),
                        recentSearchQueryDao = db.recentSearchQueryDao(),
                        classificationAuditDao = db.classificationAuditDao(),
                        activeSimProvider = EmptyActiveSimProvider,
                    )
                val store = SearchPreferencesAndSavedSearchStore(db.appMetadataDao())
                val viewModel =
                    OfflineSearchViewModel(
                        repository = repository,
                        activeSimProvider = EmptyActiveSimProvider,
                        ioDispatcher = dispatcher,
                        debounceMillis = 0L,
                        savedSearchStore = store,
                    )
                advanceUntilIdle()

                // Pause search history
                viewModel.setSearchHistoryEnabled(false)
                advanceUntilIdle()
                assertFalse(viewModel.uiState.value.isSearchHistoryEnabled)

                viewModel.onQueryChange("invoice")
                viewModel.submitSearch()
                viewModel.recordCurrentQueryAsRecent()
                viewModel.selectRecentQuery("invoice")
                advanceUntilIdle()

                assertTrue(
                    "Paused search history must not write to RecentSearchQueryDao",
                    db
                        .recentSearchQueryDao()
                        .observeRecentQueries(10)
                        .first()
                        .isEmpty(),
                )

                // Resume search history
                viewModel.setSearchHistoryEnabled(true)
                advanceUntilIdle()
                assertTrue(viewModel.uiState.value.isSearchHistoryEnabled)

                viewModel.onQueryChange("HDFC")
                viewModel.submitSearch()
                advanceUntilIdle()

                val persistedRecents = db.recentSearchQueryDao().observeRecentQueries(10).first()
                assertEquals(listOf("HDFC"), persistedRecents.map { it.queryText })
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun viewModel_savesAppliesAndDeletesSavedSearchPresets() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                seedMessage(1L, "Alice", "Check https://example.com/bill", isRead = false)
                seedMessage(2L, "Bob", "Already read message", isRead = true)
                val repository =
                    MessageSearchRepository(
                        dao = db.vaultTrashDao(),
                        boundedQueryDao = db.boundedMessageQueryDao(),
                        recentSearchQueryDao = db.recentSearchQueryDao(),
                        classificationAuditDao = db.classificationAuditDao(),
                        activeSimProvider = EmptyActiveSimProvider,
                    )
                val store = SearchPreferencesAndSavedSearchStore(db.appMetadataDao())
                val viewModel =
                    OfflineSearchViewModel(
                        repository = repository,
                        activeSimProvider = EmptyActiveSimProvider,
                        ioDispatcher = dispatcher,
                        debounceMillis = 0L,
                        savedSearchStore = store,
                    )
                advanceUntilIdle()

                viewModel.onQueryChange("bill")
                viewModel.toggleUnreadOnly()
                viewModel.toggleLinksOnly()
                advanceUntilIdle()
                assertEquals(1, viewModel.uiState.value.results.size)

                viewModel.saveCurrentSearch("Unread bill links")
                advanceUntilIdle()
                val savedList = viewModel.uiState.value.savedSearches
                assertEquals(1, savedList.size)
                val preset = savedList.first()
                assertEquals("Unread bill links", preset.name)
                assertEquals("bill", preset.query)
                assertTrue(preset.filters.unreadOnly)
                assertTrue(preset.filters.linksOnly)

                viewModel.clearFilters()
                viewModel.clearQuery()
                advanceUntilIdle()
                assertEquals("", viewModel.uiState.value.query)
                assertFalse(viewModel.uiState.value.filters.hasActiveFilters)

                viewModel.applySavedSearch(preset)
                advanceUntilIdle()
                assertEquals("bill", viewModel.uiState.value.query)
                assertTrue(viewModel.uiState.value.filters.unreadOnly)
                assertTrue(viewModel.uiState.value.filters.linksOnly)
                assertEquals(1, viewModel.uiState.value.results.size)

                viewModel.deleteSavedSearch(preset.id)
                advanceUntilIdle()
                assertTrue(
                    viewModel.uiState.value.savedSearches
                        .isEmpty(),
                )
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun emptyState_displaysAllEightCategoryShortcutsWithA11yAndTriggersFilters() {
        var starredClicks = 0
        var unreadClicks = 0
        var linksClicks = 0
        val selectedMedia = mutableListOf<SearchMediaFilter>()
        val selectedSenderTypes = mutableListOf<SearchSenderTypeFilter>()

        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = emptyList(),
                    query = "",
                    onQueryChange = {},
                    onOpenConversation = {},
                    onToggleStarredOnly = { starredClicks++ },
                    onToggleUnreadOnly = { unreadClicks++ },
                    onToggleLinksOnly = { linksClicks++ },
                    onSetMediaFilter = { selectedMedia += it },
                    onSetSenderTypeFilter = { selectedSenderTypes += it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("search_quick_browse_section").assertIsDisplayed()

        val shortcutTagsAndDescriptions =
            listOf(
                "search_quick_browse_starred" to "Browse Starred messages",
                "search_quick_browse_unread" to "Browse Unread messages",
                "search_quick_browse_links" to "Browse Links messages",
                "search_quick_browse_images" to "Browse Images messages",
                "search_quick_browse_videos" to "Browse Videos messages",
                "search_quick_browse_files" to "Browse Files messages",
                "search_quick_browse_known" to "Browse Known messages",
                "search_quick_browse_unknown" to "Browse Unknown messages",
            )
        for ((tag, description) in shortcutTagsAndDescriptions) {
            composeRule
                .onNodeWithTag(tag)
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeRule.onNodeWithContentDescription(description).assertIsDisplayed()
        }

        assertEquals(1, starredClicks)
        assertEquals(1, unreadClicks)
        assertEquals(1, linksClicks)
        assertEquals(
            listOf(SearchMediaFilter.IMAGES, SearchMediaFilter.VIDEOS, SearchMediaFilter.ATTACHMENTS),
            selectedMedia,
        )
        assertEquals(
            listOf(SearchSenderTypeFilter.KNOWN, SearchSenderTypeFilter.UNKNOWN),
            selectedSenderTypes,
        )
    }

    @Test
    fun ui_historyToggleAndSavedSearchWorkflowWorkEndToEnd() {
        var appliedPreset: SavedSearchPreset? = null
        var deletedPresetId: String? = null
        val toggledStates = mutableListOf<Boolean>()
        val existingPreset =
            SavedSearchPreset(
                id = "preset-1",
                name = "Starred links",
                query = "receipt",
                filters = SearchFilterCriteria(starredOnly = true, linksOnly = true),
                createdAtEpochMillis = 1_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = emptyList(),
                    query = "",
                    onQueryChange = {},
                    onOpenConversation = {},
                    isSearchHistoryEnabled = false,
                    savedSearches = listOf(existingPreset),
                    onToggleSearchHistoryEnabled = { toggledStates += it },
                    onApplySavedSearch = { appliedPreset = it },
                    onDeleteSavedSearch = { deletedPresetId = it },
                )
            }
        }
        composeRule.waitForIdle()

        // Paused state is clearly reflected with a polite live region
        composeRule
            .onNodeWithTag("search_history_toggle")
            .assertIsDisplayed()
            .assertIsOff()
            .performClick()
        assertEquals(listOf(true), toggledStates)
        composeRule
            .onNodeWithTag("search_history_paused_notice")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        // Saved search is visible, clickable to apply, and deletable
        composeRule.onNodeWithTag("saved_searches_section").assertIsDisplayed()
        composeRule
            .onNodeWithTag("saved_search_item_0")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(existingPreset, appliedPreset)

        composeRule.onNodeWithTag("delete_saved_search_0").assertIsDisplayed().performClick()
        assertEquals("preset-1", deletedPresetId)
    }

    @Test
    fun ui_saveSearchDialogCapturesCustomPresetNameAndDismisses() {
        var savedNameCaptured: String? = null

        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = emptyList(),
                    query = "invoice",
                    onQueryChange = {},
                    onOpenConversation = {},
                    filters = SearchFilterCriteria(unreadOnly = true),
                    onToggleUnreadOnly = {},
                    onSaveCurrentSearch = { savedNameCaptured = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("search_save_preset_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("save_search_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("save_search_name_input").performTextClearance()
        composeRule.onNodeWithTag("save_search_name_input").performTextInput("Monthly bills")
        composeRule.onNodeWithTag("save_search_dialog_confirm").performClick()
        composeRule.waitForIdle()

        assertEquals("Monthly bills", savedNameCaptured)
        composeRule.onNodeWithTag("save_search_dialog").assertDoesNotExist()
    }

    @Test
    fun ui_historyToggleCheckedWhenEnabled() {
        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = emptyList(),
                    query = "",
                    onQueryChange = {},
                    onOpenConversation = {},
                    isSearchHistoryEnabled = true,
                    onToggleSearchHistoryEnabled = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("search_history_toggle").assertIsDisplayed().assertIsOn()
        composeRule.onNodeWithTag("search_history_paused_notice").assertDoesNotExist()
    }

    @Test
    fun ui_saveSearchPresetChip_satisfiesLabelInNameForUnsavedAndSavedStates() {
        val matchingPreset =
            SavedSearchPreset(
                id = "preset-match",
                name = "Invoice unread",
                query = "invoice",
                filters = SearchFilterCriteria(unreadOnly = true),
                createdAtEpochMillis = 5_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = emptyList(),
                    query = "invoice",
                    onQueryChange = {},
                    onOpenConversation = {},
                    filters = SearchFilterCriteria(unreadOnly = true),
                    onToggleUnreadOnly = {},
                    onSaveCurrentSearch = {},
                    savedSearches = emptyList(),
                )
            }
        }
        composeRule.waitForIdle()
        assertSaveChipLabelInName(expectedVisibleLabel = "Save search", expectedCdPrefix = "Save search")

        composeRule.activityRule.scenario.recreate()
        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = emptyList(),
                    query = "invoice",
                    onQueryChange = {},
                    onOpenConversation = {},
                    filters = SearchFilterCriteria(unreadOnly = true),
                    onToggleUnreadOnly = {},
                    onSaveCurrentSearch = {},
                    savedSearches = listOf(matchingPreset),
                )
            }
        }
        composeRule.waitForIdle()
        assertSaveChipLabelInName(expectedVisibleLabel = "Saved", expectedCdPrefix = "Saved")
    }

    private fun assertSaveChipLabelInName(
        expectedVisibleLabel: String,
        expectedCdPrefix: String,
    ) {
        val node = composeRule.onNodeWithTag("search_save_preset_button").assertIsDisplayed().fetchSemanticsNode()
        val visibleText =
            node.config
                .getOrElseNullable(SemanticsProperties.Text) { null }
                ?.joinToString(" ") { it.text }
                .orEmpty()
        val contentDescription =
            node.config
                .getOrElseNullable(SemanticsProperties.ContentDescription) { null }
                ?.joinToString(" ")
                .orEmpty()
        assertEquals(expectedVisibleLabel, visibleText)
        assertTrue(
            "Expected ContentDescription '$contentDescription' to start with visible label '$expectedCdPrefix'",
            contentDescription.startsWith(expectedCdPrefix, ignoreCase = false),
        )
        assertTrue(
            "Expected ContentDescription '$contentDescription' to contain visible label '$visibleText'",
            contentDescription.contains(visibleText, ignoreCase = false),
        )
    }

    @Test
    fun store_restoreSavedSearch_preservesOriginalMetadata() =
        runTest {
            val store = SearchPreferencesAndSavedSearchStore(db.appMetadataDao())
            val original =
                checkNotNull(
                    store.saveSearch(
                        name = "Bank alerts",
                        query = "UPI",
                        filters = SearchFilterCriteria(unreadOnly = true, amountOnly = true),
                        nowMillis = 4_200L,
                    ),
                )
            store.deleteSavedSearch(original.id, nowMillis = 5_000L)
            assertTrue(store.getSavedSearches().isEmpty())

            store.restoreSavedSearch(original, nowMillis = 6_000L)
            val restored = store.getSavedSearches().single()
            assertEquals(original.id, restored.id)
            assertEquals(original.name, restored.name)
            assertEquals(original.query, restored.query)
            assertEquals(original.filters, restored.filters)
            assertEquals(original.createdAtEpochMillis, restored.createdAtEpochMillis)
        }

    @Test
    fun viewModel_persistenceErrorsRollBackToggleEmitEventsAndRecoverOnRetry() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val flakyDao = FlakyAppMetadataDao(db.appMetadataDao())
                val viewModel = createViewModel(dispatcher, SearchPreferencesAndSavedSearchStore(flakyDao))
                val events = mutableListOf<OfflineSearchUiEvent>()
                val collector = backgroundScope.launch(dispatcher) { viewModel.uiEvents.collect { events += it } }
                advanceUntilIdle()

                flakyDao.failNextWrite = true
                viewModel.setSearchHistoryEnabled(false)
                advanceUntilIdle()
                assertTrue("Failed toggle must roll back to prior persisted value", viewModel.uiState.value.isSearchHistoryEnabled)
                assertNull(viewModel.uiState.value.errorMessage)
                assertEquals(
                    R.string.offline_search_error_history_toggle,
                    (events.last() as OfflineSearchUiEvent.PersistenceError).messageRes,
                )

                viewModel.retrySearch()
                advanceUntilIdle()
                assertFalse(viewModel.uiState.value.isSearchHistoryEnabled)
                assertNull(viewModel.uiState.value.errorMessage)

                viewModel.onQueryChange("invoice")
                flakyDao.failNextWrite = true
                viewModel.saveCurrentSearch("Bills")
                advanceUntilIdle()
                assertNull(viewModel.uiState.value.errorMessage)
                assertEquals(R.string.offline_search_error_save_preset, (events.last() as OfflineSearchUiEvent.PersistenceError).messageRes)

                viewModel.retrySearch()
                advanceUntilIdle()
                assertNull(viewModel.uiState.value.errorMessage)
                assertEquals(OfflineSearchUiEvent.PresetSaved("Bills"), events.last())
                val savedPreset =
                    viewModel.uiState.value.savedSearches
                        .single()

                flakyDao.failNextWrite = true
                viewModel.deleteSavedSearch(savedPreset.id)
                advanceUntilIdle()
                assertNull(viewModel.uiState.value.errorMessage)
                assertEquals(
                    R.string.offline_search_error_delete_preset,
                    (events.last() as OfflineSearchUiEvent.PersistenceError).messageRes,
                )

                viewModel.retrySearch()
                advanceUntilIdle()
                assertTrue(
                    viewModel.uiState.value.savedSearches
                        .isEmpty(),
                )
                assertEquals(OfflineSearchUiEvent.PresetDeleted(savedPreset), events.last())

                viewModel.restoreSavedSearch(savedPreset)
                advanceUntilIdle()
                assertEquals(listOf(savedPreset), viewModel.uiState.value.savedSearches)
                collector.cancel()
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun route_showsSaveConfirmationAndDeleteUndoSnackbar() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val viewModel = createViewModel(dispatcher, SearchPreferencesAndSavedSearchStore(db.appMetadataDao()))
                composeRule.setContent {
                    MySmsTheme {
                        OfflineSearchRoute(
                            onOpenConversation = { _, _, _ -> },
                            viewModel = viewModel,
                        )
                    }
                }
                composeRule.waitForIdle()

                viewModel.onQueryChange("invoice")
                viewModel.saveCurrentSearch("Monthly bills")
                advanceUntilIdle()
                composeRule.waitForIdle()
                composeRule.onNodeWithText("Saved “Monthly bills”").assertIsDisplayed()

                val savedId =
                    viewModel.uiState.value.savedSearches
                        .single()
                        .id
                viewModel.deleteSavedSearch(savedId)
                advanceUntilIdle()
                composeRule.waitForIdle()
                composeRule.onNodeWithText("Deleted “Monthly bills”").assertIsDisplayed()
                composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()
                advanceUntilIdle()
                composeRule.waitForIdle()

                assertEquals(
                    listOf(savedId),
                    viewModel.uiState.value.savedSearches
                        .map { it.id },
                )
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun ui_loadingStateWithEmptyResults_showsProgressWithoutZeroMatchFlashOrBlockingInput() {
        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = emptyList(),
                    query = "invoice",
                    onQueryChange = {},
                    onOpenConversation = {},
                    isLoading = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("offline_search_loading_state").assertIsDisplayed()
        composeRule.onNodeWithTag("offline_search_match_summary").assertDoesNotExist()
        composeRule.onNodeWithTag("offline_search_empty_results").assertDoesNotExist()
        composeRule.onNodeWithTag("offline_search_input").assertIsDisplayed().assertIsEnabled()
    }

    private fun createViewModel(
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        store: SearchPreferencesAndSavedSearchStore,
    ): OfflineSearchViewModel {
        val repository =
            MessageSearchRepository(
                dao = db.vaultTrashDao(),
                boundedQueryDao = db.boundedMessageQueryDao(),
                recentSearchQueryDao = db.recentSearchQueryDao(),
                classificationAuditDao = db.classificationAuditDao(),
                activeSimProvider = EmptyActiveSimProvider,
            )
        return OfflineSearchViewModel(
            repository = repository,
            activeSimProvider = EmptyActiveSimProvider,
            ioDispatcher = dispatcher,
            debounceMillis = 0L,
            savedSearchStore = store,
        )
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
                throw IOException("Simulated SQLCipher persistence error")
            }
            delegate.upsertValue(key, value, nowMillis)
        }
    }

    private suspend fun seedMessage(
        providerId: Long,
        displayTitle: String,
        body: String,
        isRead: Boolean = true,
    ) {
        val timestamp = 1_765_500_000_000L + providerId * 1_000L
        val address = "+1555000$providerId"
        val metaId =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    protocol = MessageProtocol.SMS,
                    providerMessageId = providerId,
                    threadId = providerId,
                    address = address,
                    displayTitle = displayTitle,
                    previewSummary = body,
                    timestampMillis = timestamp,
                    isRead = isRead,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    createdAtMillis = timestamp,
                    updatedAtMillis = timestamp,
                ),
            )
        db.vaultTrashDao().upsertFtsEntry(
            MessageSearchFtsEntity(
                rowId = metaId,
                senderAddress = address,
                displayTitle = displayTitle,
                searchableBody = body,
            ),
        )
    }
}
