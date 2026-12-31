package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.StarredMessageEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp")
class SearchGroupingAndBidirectionalSortTest {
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

    @Suppress("LongParameterList")
    private suspend fun insertMessage(
        threadId: Long,
        address: String,
        body: String,
        timestampMillis: Long,
        storageState: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
        starred: Boolean = false,
    ): Long {
        val id =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = threadId,
                    address = address,
                    protocol = MessageProtocol.SMS,
                    providerMessageId = timestampMillis,
                    storageState = storageState,
                    timestampMillis = timestampMillis,
                    isRead = true,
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
        if (starred) {
            db.starredMessageDao().star(
                StarredMessageEntity(
                    messageId = "sms:$timestampMillis",
                    starredAtEpochMillis = timestampMillis,
                ),
            )
        }
        return id
    }

    private fun createRepository(): MessageSearchRepository =
        MessageSearchRepository(
            dao = db.vaultTrashDao(),
            boundedQueryDao = db.boundedMessageQueryDao(),
            activeSimProvider = EmptyActiveSimProvider,
            appMetadataDao = db.appMetadataDao(),
            database = db,
        )

    @Test
    fun activeFilterCount_ignoresDefaultAndNonDefaultSortAndGrouping() {
        assertEquals(0, SearchFilterCriteria().activeFilterCount)
        assertFalse(SearchFilterCriteria().hasActiveFilters)
        val sortAndGroupOnly =
            SearchFilterCriteria(
                sortOrder = SearchSortOrder.OLDEST_FIRST,
                resultGrouping = SearchResultGrouping.CONVERSATIONS,
            )
        assertEquals(0, sortAndGroupOnly.activeFilterCount)
        assertFalse(sortAndGroupOnly.hasActiveFilters)
        assertEquals(
            1,
            sortAndGroupOnly.copy(unreadOnly = true).activeFilterCount,
        )
    }

    @Test
    fun repository_bidirectionalPaginationAndStarredSort_ordersCorrectlyAndExcludesVaultTrash() =
        runTest {
            val base = 1_765_000_000_000L
            val id1 = insertMessage(1L, "Alice", "statement $10", base + 1_000L, starred = true)
            val id2 = insertMessage(2L, "Bob", "statement $20", base + 2_000L, starred = true)
            val id3 = insertMessage(3L, "Carol", "statement $30", base + 3_000L, starred = true)
            insertMessage(4L, "Hidden", "statement $99", base + 4_000L, storageState = MessageStorageState.VAULT_OWNED, starred = true)
            insertMessage(5L, "Trash", "statement $88", base + 500L, storageState = MessageStorageState.TRASH_OWNED, starred = true)

            val repo = createRepository()

            // Flat OLDEST_FIRST pagination
            val ascPage1 =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "statement",
                    filters = SearchFilterCriteria(sortOrder = SearchSortOrder.OLDEST_FIRST),
                    pageSize = 2,
                )
            assertEquals(listOf(id1, id2), ascPage1.records.map { it.messageMetaId })
            assertTrue(ascPage1.hasMore)

            val ascPage2 =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "statement",
                    filters = SearchFilterCriteria(sortOrder = SearchSortOrder.OLDEST_FIRST),
                    pageSize = 2,
                    cursorTimestampMillis = ascPage1.nextCursorTimestampMillis,
                    cursorMessageMetaId = ascPage1.nextCursorMessageMetaId!!,
                )
            assertEquals(listOf(id3), ascPage2.records.map { it.messageMetaId })
            assertFalse(ascPage2.hasMore)

            // Starred OLDEST_FIRST
            val starredAsc =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(starredOnly = true, sortOrder = SearchSortOrder.OLDEST_FIRST),
                    pageSize = 10,
                )
            assertEquals(listOf(id1, id2, id3), starredAsc.records.map { it.messageMetaId })

            // Starred NEWEST_FIRST
            val starredDesc =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(starredOnly = true, sortOrder = SearchSortOrder.NEWEST_FIRST),
                    pageSize = 10,
                )
            assertEquals(listOf(id3, id2, id1), starredDesc.records.map { it.messageMetaId })
        }

    @Test
    fun repository_groupedSearchWithKotlinPostFilters_reconcilesExactMatchCountsAndRepresentatives() =
        runTest {
            val base = 1_765_000_000_000L
            // Thread 10: 2 FTS matches, ONLY 1 has an amount ($45.00)
            val t10Amount = insertMessage(10L, "Bank", "order paid $45.00", base + 1_000L)
            insertMessage(10L, "Bank", "order shipped without price", base + 5_000L)

            // Thread 20: 2 FTS matches, NEITHER has an amount -> must be dropped when amountOnly = true
            insertMessage(20L, "Store", "order confirmed today", base + 6_000L)
            insertMessage(20L, "Store", "order delivered today", base + 7_000L)

            // Thread 30: 2 FTS matches, BOTH have amounts
            val t30Older = insertMessage(30L, "Utilities", "order bill $12.50", base + 2_000L)
            val t30Newer = insertMessage(30L, "Utilities", "order bill $99.00", base + 8_000L)

            val repo = createRepository()

            // Grouped DESC with amountOnly = true: Thread 30 (count=2, rep=t30Newer), Thread 10 (count=1, rep=t10Amount)
            val groupedDesc =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "order",
                    filters =
                        SearchFilterCriteria(
                            amountOnly = true,
                            resultGrouping = SearchResultGrouping.CONVERSATIONS,
                            sortOrder = SearchSortOrder.NEWEST_FIRST,
                        ),
                    pageSize = 10,
                )
            assertEquals(listOf(30L, 10L), groupedDesc.conversationGroups.map { it.threadId })
            assertEquals(listOf(2, 1), groupedDesc.conversationGroups.map { it.matchCount })
            assertEquals(listOf(t30Newer, t10Amount), groupedDesc.conversationGroups.map { it.representative.messageMetaId })

            // Grouped ASC with amountOnly = true: Thread 10 (min=1000), Thread 30 (min=2000, rep=t30Older)
            val groupedAsc =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "order",
                    filters =
                        SearchFilterCriteria(
                            amountOnly = true,
                            resultGrouping = SearchResultGrouping.CONVERSATIONS,
                            sortOrder = SearchSortOrder.OLDEST_FIRST,
                        ),
                    pageSize = 10,
                )
            assertEquals(listOf(10L, 30L), groupedAsc.conversationGroups.map { it.threadId })
            assertEquals(listOf(1, 2), groupedAsc.conversationGroups.map { it.matchCount })
            assertEquals(listOf(t10Amount, t30Older), groupedAsc.conversationGroups.map { it.representative.messageMetaId })
        }

    @Test
    fun savedSearchStore_persistsSortAndGroupingAndDecodesLegacyPresetsWithDefaults() =
        runTest {
            val store = SearchPreferencesAndSavedSearchStore(appMetadataDao = db.appMetadataDao())
            val filters =
                SearchFilterCriteria(
                    unreadOnly = true,
                    sortOrder = SearchSortOrder.OLDEST_FIRST,
                    resultGrouping = SearchResultGrouping.CONVERSATIONS,
                )
            val saved = store.saveSearch(name = "Oldest unread threads", query = "bank", filters = filters)
            assertEquals(SearchSortOrder.OLDEST_FIRST, saved?.filters?.sortOrder)
            assertEquals(SearchResultGrouping.CONVERSATIONS, saved?.filters?.resultGrouping)

            val loaded = store.observeSavedSearches().first()
            assertEquals(1, loaded.size)
            assertEquals(SearchSortOrder.OLDEST_FIRST, loaded.first().filters.sortOrder)
            assertEquals(SearchResultGrouping.CONVERSATIONS, loaded.first().filters.resultGrouping)

            // Inject legacy JSON without sortOrder or resultGrouping keys
            val legacyJson =
                """
                [
                  {
                    "id": "legacy-1",
                    "name": "Legacy preset",
                    "query": "otp",
                    "unreadOnly": true
                  }
                ]
                """.trimIndent()
            db.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = SearchPreferencesAndSavedSearchStore.KEY_SAVED_SEARCHES,
                    metadataValue = legacyJson,
                    createdAtEpochMillis = 1234L,
                    updatedAtEpochMillis = 1234L,
                ),
            )
            val decodedLegacy = store.observeSavedSearches().first()
            assertEquals(1, decodedLegacy.size)
            assertEquals(SearchSortOrder.NEWEST_FIRST, decodedLegacy.first().filters.sortOrder)
            assertEquals(SearchResultGrouping.MESSAGES, decodedLegacy.first().filters.resultGrouping)
            assertTrue(decodedLegacy.first().filters.unreadOnly)
        }

    @Test
    @Suppress("LongMethod")
    fun viewModel_switchesGroupingAndSortResetsCursorsAndExpandsThreadMatches() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val base = 1_765_000_000_000L
                val t10First = insertMessage(10L, "Bank", "payment 1", base + 1_000L)
                val t10Second = insertMessage(10L, "Bank", "payment 2", base + 4_000L)
                val t20Only = insertMessage(20L, "Store", "payment 3", base + 2_000L)

                val repo = createRepository()
                val vm =
                    OfflineSearchViewModel(
                        repository = repo,
                        activeSimProvider = EmptyActiveSimProvider,
                        ioDispatcher = dispatcher,
                        debounceMillis = 0L,
                        contactsResolver = EmptyContactsResolver,
                        savedSearchStore = SearchPreferencesAndSavedSearchStore(db.appMetadataDao()),
                        invalidationDebounceMillis = 0L,
                    )

                vm.onQueryChange("payment")
                advanceUntilIdle()
                assertEquals(
                    listOf(t10Second, t20Only, t10First),
                    vm.uiState.value.results
                        .map { it.messageMetaId },
                )

                // Toggle to OLDEST_FIRST
                vm.toggleSortOrder()
                advanceUntilIdle()
                assertEquals(SearchSortOrder.OLDEST_FIRST, vm.uiState.value.sortOrder)
                assertEquals(
                    listOf(t10First, t20Only, t10Second),
                    vm.uiState.value.results
                        .map { it.messageMetaId },
                )

                // Switch to CONVERSATIONS
                vm.setResultGrouping(SearchResultGrouping.CONVERSATIONS)
                advanceUntilIdle()
                assertEquals(SearchResultGrouping.CONVERSATIONS, vm.uiState.value.resultGrouping)
                assertEquals(
                    listOf(10L, 20L),
                    vm.uiState.value.conversationGroups
                        .map { it.threadId },
                )
                assertEquals(
                    listOf(2, 1),
                    vm.uiState.value.conversationGroups
                        .map { it.matchCount },
                )

                // Expand thread 10 -> loads both matches in OLDEST_FIRST order
                vm.toggleConversationGroupExpanded(10L)
                advanceUntilIdle()
                assertTrue(10L in vm.uiState.value.expandedThreadIds)
                assertEquals(
                    listOf(t10First, t10Second),
                    vm.uiState.value.expandedThreadStates[10L]
                        ?.messages
                        ?.map { it.messageMetaId },
                )

                // Toggle back to NEWEST_FIRST -> clears expansion and re-orders groups
                vm.toggleSortOrder()
                advanceUntilIdle()
                assertTrue(
                    vm.uiState.value.expandedThreadIds
                        .isEmpty(),
                )
                assertEquals(
                    listOf(10L, 20L),
                    vm.uiState.value.conversationGroups
                        .map { it.threadId },
                )
                assertEquals(
                    t10Second,
                    vm.uiState.value.conversationGroups
                        .first()
                        .representative.messageMetaId,
                )
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun composeUi_controlsToggleGroupingSortExpandGroupAndMeetA11yAndReflowRequirements() {
        val groupingState = mutableStateOf(SearchResultGrouping.MESSAGES)
        val sortState = mutableStateOf(SearchSortOrder.NEWEST_FIRST)
        val expandedState = mutableStateOf(emptySet<Long>())
        var openedThreadId: Long? = null
        var openedMessageId: String? = null

        val rep = sampleRecord(metaId = 101L, threadId = 10L, title = "Bank Alerts", body = "Invoice #2 paid")
        val older = sampleRecord(metaId = 100L, threadId = 10L, title = "Bank Alerts", body = "Invoice #1 paid")
        val group = ConversationSearchGroup(threadId = 10L, representative = rep, matchCount = 2)

        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 1.3f)) {
                MySmsTheme {
                    Box(modifier = Modifier.size(width = 360.dp, height = 800.dp)) {
                        OfflineSearchTab(
                            results = listOf(rep, older),
                            conversationGroups = listOf(group),
                            expandedThreadIds = expandedState.value,
                            expandedThreadStates =
                                mapOf(
                                    10L to ConversationGroupExpansionState(messages = listOf(rep, older)),
                                ),
                            query = "Invoice",
                            filters =
                                SearchFilterCriteria(
                                    resultGrouping = groupingState.value,
                                    sortOrder = sortState.value,
                                ),
                            onQueryChange = {},
                            onOpenConversation = {},
                            onOpenConversationThread = { _, threadId -> openedThreadId = threadId },
                            onOpenConversationResult = { _, _, msgId -> openedMessageId = msgId },
                            onSetResultGrouping = { groupingState.value = it },
                            onToggleSortOrder = {
                                sortState.value =
                                    if (sortState.value == SearchSortOrder.NEWEST_FIRST) {
                                        SearchSortOrder.OLDEST_FIRST
                                    } else {
                                        SearchSortOrder.NEWEST_FIRST
                                    }
                            },
                            onToggleConversationGroupExpanded = { tid ->
                                expandedState.value =
                                    if (tid in expandedState.value) {
                                        expandedState.value - tid
                                    } else {
                                        expandedState.value + tid
                                    }
                            },
                        )
                    }
                }
            }
        }

        // Control row chips exist, are >= 48dp tall, expose radio/button semantics, and stay within 360dp width
        val inSelectableGroup = hasAnyAncestor(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
        val messagesBounds =
            composeRule
                .onNodeWithTag("offline_search_grouping_messages")
                .assertIsDisplayed()
                .assertIsSelected()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
                .assert(inSelectableGroup)
                .getUnclippedBoundsInRoot()
        val convBounds =
            composeRule
                .onNodeWithTag("offline_search_grouping_conversations")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
                .assert(inSelectableGroup)
                .getUnclippedBoundsInRoot()
        val sortBounds =
            composeRule
                .onNodeWithTag("offline_search_sort_order_chip")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ToggleableState))
                .assert(!inSelectableGroup)
                .getUnclippedBoundsInRoot()

        assertTrue("Messages chip height >= 48dp", messagesBounds.height >= 48.dp)
        assertTrue("Conversations chip height >= 48dp", convBounds.height >= 48.dp)
        assertTrue("Sort chip height >= 48dp", sortBounds.height >= 48.dp)
        assertTrue("Sort chip right <= 360dp (no clipping)", sortBounds.right <= 360.dp)

        // Polite live region on summary
        composeRule
            .onNodeWithTag("offline_search_match_summary")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        // Toggle sort order to Oldest
        composeRule.onNodeWithTag("offline_search_sort_order_chip").performClick()
        composeRule.waitForIdle()
        assertEquals(SearchSortOrder.OLDEST_FIRST, sortState.value)
        composeRule.onNodeWithText("Oldest").assertIsDisplayed()

        // Switch to Conversations mode
        composeRule.onNodeWithTag("offline_search_grouping_conversations").performClick()
        composeRule.waitForIdle()
        assertEquals(SearchResultGrouping.CONVERSATIONS, groupingState.value)
        composeRule
            .onNodeWithTag("offline_search_group_10")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
        composeRule.onNodeWithText("2 matches").assertIsDisplayed()
        composeRule.onNodeWithText("Showing 1 conversation across full inbox history").assertIsDisplayed()

        // Open thread directly (non-nested interactive sibling)
        val noClickableAncestor = !hasAnyAncestor(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
        val openThreadBounds =
            composeRule
                .onNodeWithTag("offline_search_group_open_thread_10")
                .assertIsDisplayed()
                .assert(noClickableAncestor)
                .getUnclippedBoundsInRoot()
        assertTrue("Open thread button height >= 48dp", openThreadBounds.height >= 48.dp)
        composeRule.onNodeWithTag("offline_search_group_open_thread_10").performClick()
        assertEquals(10L, openedThreadId)

        // Expand group via sibling disclosure button and tap inline message match
        composeRule
            .onNodeWithTag("offline_search_group_expand_10")
            .assert(noClickableAncestor)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("offline_search_group_expand_10")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        composeRule.onNodeWithTag("offline_search_group_expanded_10").assertIsDisplayed()
        composeRule.onNodeWithTag("offline_search_result_100").assertIsDisplayed().performClick()
        assertEquals("sms:100", openedMessageId)
    }

    @Test
    fun resultsControlRow_rendersStandaloneSortActionChipWhenGroupingDisabled() {
        var toggled = 0
        composeRule.setContent {
            MySmsTheme {
                OfflineSearchResultsControlRow(
                    resultGrouping = SearchResultGrouping.MESSAGES,
                    sortOrder = SearchSortOrder.NEWEST_FIRST,
                    onSetResultGrouping = null,
                    onToggleSortOrder = { toggled += 1 },
                )
            }
        }
        composeRule
            .onNodeWithTag("offline_search_sort_order_chip")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
            .performClick()
        assertEquals(1, toggled)
    }

    @Test
    fun composeUi_gatesResultsControlRowVisibilityOnAvailableResults() {
        val rep = sampleRecord(metaId = 101L, threadId = 10L, title = "Bank Alerts", body = "Invoice #2 paid")
        val queryState = mutableStateOf("")
        val resultsState = mutableStateOf<List<MessageMetaRecord>>(emptyList())
        val isLoadingState = mutableStateOf(false)
        val errorState = mutableStateOf<String?>(null)

        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = resultsState.value,
                    query = queryState.value,
                    onQueryChange = {},
                    onOpenConversation = {},
                    isLoading = isLoadingState.value,
                    errorMessage = errorState.value,
                    onSetResultGrouping = {},
                    onToggleSortOrder = {},
                )
            }
        }

        // Idle -> hidden
        composeRule.onNodeWithTag("offline_search_results_controls").assertDoesNotExist()

        // Cold Loading -> hidden
        composeRule.runOnUiThread {
            queryState.value = "Invoice"
            isLoadingState.value = true
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("offline_search_results_controls").assertDoesNotExist()
        composeRule.onNodeWithTag("offline_search_loading_state").assertIsDisplayed()

        // Error -> hidden
        composeRule.runOnUiThread {
            isLoadingState.value = false
            errorState.value = "Search failed"
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("offline_search_results_controls").assertDoesNotExist()
        composeRule.onNodeWithTag("offline_search_error_state").assertIsDisplayed()

        // Empty -> hidden
        composeRule.runOnUiThread { errorState.value = null }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("offline_search_results_controls").assertDoesNotExist()
        composeRule.onNodeWithTag("offline_search_empty_results").assertIsDisplayed()

        // Results + Refinement refresh -> visible
        composeRule.runOnUiThread { resultsState.value = listOf(rep) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("offline_search_results_controls").assertIsDisplayed()

        composeRule.runOnUiThread { isLoadingState.value = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("offline_search_results_controls").assertIsDisplayed()
        composeRule.onNodeWithTag("offline_search_refining_indicator").assertIsDisplayed()
    }

    private fun sampleRecord(
        metaId: Long,
        threadId: Long,
        title: String,
        body: String,
    ): MessageMetaRecord =
        MessageMetaRecord(
            messageMetaId = metaId,
            threadId = threadId,
            address = "+15550001111",
            protocol = MessageProtocol.SMS,
            providerMessageId = metaId,
            storageState = MessageStorageState.PROVIDER_BACKED,
            timestampMillis = 1_765_000_000_000L + metaId,
            isRead = true,
            displayTitle = title,
            previewSummary = body,
            originBeforeTrash = null,
            attachmentCount = 0,
            mmsPhotoCount = 0,
            trashedAtMillis = null,
            purgeEligibleAtMillis = null,
            simSlot = 1,
        )
}
