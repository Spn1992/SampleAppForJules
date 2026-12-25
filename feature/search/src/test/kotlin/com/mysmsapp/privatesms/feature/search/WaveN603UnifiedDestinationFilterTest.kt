package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.ClassificationAuditEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.StarredMessageEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN603UnifiedDestinationFilterTest {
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
    fun viewModel_enforcesMutualExclusionBetweenBuiltInCategoryAndCustomFolder() {
        val unconfined = UnconfinedTestDispatcher()
        Dispatchers.setMain(unconfined)
        try {
            runTest(unconfined) {
                val repo = createBoundedRepository()
                val viewModel =
                    OfflineSearchViewModel(
                        repository = repo,
                        activeSimProvider = EmptyActiveSimProvider,
                        ioDispatcher = unconfined,
                        debounceMillis = 0L,
                    )
                advanceUntilIdle()

                viewModel.toggleCategoryFilter(SmsCategory.TRANSACTIONS)
                advanceUntilIdle()
                assertEquals(SmsCategory.TRANSACTIONS, viewModel.uiState.value.filters.category)
                assertNull(viewModel.uiState.value.filters.customFolderName)

                // Selecting a custom folder must clear the built-in category
                viewModel.setCustomFolderFilter("Travel")
                advanceUntilIdle()
                assertNull(viewModel.uiState.value.filters.category)
                assertEquals("Travel", viewModel.uiState.value.filters.customFolderName)

                // Selecting a built-in category must clear the custom folder
                viewModel.toggleCategoryFilter(SmsCategory.PROMOTIONS)
                advanceUntilIdle()
                assertEquals(SmsCategory.PROMOTIONS, viewModel.uiState.value.filters.category)
                assertNull(viewModel.uiState.value.filters.customFolderName)

                // Toggling off the active built-in category resets to Any
                viewModel.toggleCategoryFilter(SmsCategory.PROMOTIONS)
                advanceUntilIdle()
                assertNull(viewModel.uiState.value.filters.category)
                assertNull(viewModel.uiState.value.filters.customFolderName)
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    @Suppress("LongMethod")
    fun savedSearchStoreAndViewModel_normalizeLegacyContradictoryDestinationPreset() {
        val unconfined = UnconfinedTestDispatcher()
        Dispatchers.setMain(unconfined)
        try {
            runTest(unconfined) {
                val travelMsgId =
                    seedMessage(
                        providerId = 101L,
                        body = "Flight boarding pass to Goa",
                        category = SmsCategory.CUSTOM_FOLDER,
                        customFolderName = "Travel",
                    )
                seedMessage(
                    providerId = 102L,
                    body = "Card debited INR 2500",
                    category = SmsCategory.TRANSACTIONS,
                    customFolderName = null,
                )

                val now = 1_796_000_000_000L
                val legacyContradictoryJson =
                    """
                    [
                      {
                        "id": "legacy-both",
                        "name": "Legacy Travel + Transactions",
                        "query": "",
                        "createdAt": 1796000000000,
                        "category": "TRANSACTIONS",
                        "customFolderName": "Travel"
                      }
                    ]
                    """.trimIndent()
                db.appMetadataDao().upsert(
                    AppMetadataEntity(
                        metadataKey = SearchPreferencesAndSavedSearchStore.KEY_SAVED_SEARCHES,
                        metadataValue = legacyContradictoryJson,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                )

                val context = ApplicationProvider.getApplicationContext<Context>()
                val store = SearchPreferencesAndSavedSearchStore(db.appMetadataDao(), context.resources)
                val decoded = store.getSavedSearches().single()
                assertNull(decoded.filters.category)
                assertEquals("Travel", decoded.filters.customFolderName)

                // Also verify applySavedSearch normalizes an in-memory contradictory preset directly
                val repo = createBoundedRepository()
                val viewModel =
                    OfflineSearchViewModel(
                        repository = repo,
                        activeSimProvider = EmptyActiveSimProvider,
                        ioDispatcher = unconfined,
                        debounceMillis = 0L,
                        savedSearchStore = store,
                    )
                advanceUntilIdle()

                val contradictoryPreset =
                    SavedSearchPreset(
                        id = "mem-both",
                        name = "Contradictory",
                        query = "",
                        filters =
                            SearchFilterCriteria(
                                category = SmsCategory.TRANSACTIONS,
                                customFolderName = "Travel",
                            ),
                    )
                viewModel.applySavedSearch(contradictoryPreset)
                advanceUntilIdle()

                assertNull(viewModel.uiState.value.filters.category)
                assertEquals("Travel", viewModel.uiState.value.filters.customFolderName)
                assertEquals(
                    listOf(travelMsgId),
                    viewModel.uiState.value.results
                        .map { it.messageMetaId },
                )
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun repository_defensivelyNormalizesContradictoryFiltersAcrossBoundedStarredAndUnboundedPaths() =
        runTest {
            val travelStarredId =
                seedMessage(
                    providerId = 201L,
                    body = "Hotel booking confirmed",
                    category = SmsCategory.CUSTOM_FOLDER,
                    customFolderName = "Travel",
                    starred = true,
                )
            val txId =
                seedMessage(
                    providerId = 202L,
                    body = "UPI debit Rs 500",
                    category = SmsCategory.TRANSACTIONS,
                    customFolderName = null,
                    starred = true,
                )

            val boundedRepo = createBoundedRepository()
            val unboundedRepo =
                MessageSearchRepository(
                    dao = db.vaultTrashDao(),
                    recentSearchQueryDao = db.recentSearchQueryDao(),
                    classificationAuditDao = db.classificationAuditDao(),
                    activeSimProvider = EmptyActiveSimProvider,
                    starredMessageDao = db.starredMessageDao(),
                )

            val contradictory =
                SearchFilterCriteria(
                    category = SmsCategory.TRANSACTIONS,
                    customFolderName = "Travel",
                )
            assertEquals(
                listOf(travelStarredId),
                boundedRepo.searchFilteredInboxMessagesWithMetadata("", contradictory).records.map { it.messageMetaId },
            )
            assertEquals(
                listOf(travelStarredId),
                unboundedRepo.searchFilteredInboxMessagesWithMetadata("", contradictory).records.map { it.messageMetaId },
            )

            val contradictoryStarred = contradictory.copy(starredOnly = true)
            assertEquals(
                listOf(travelStarredId),
                boundedRepo.searchFilteredInboxMessagesWithMetadata("", contradictoryStarred).records.map { it.messageMetaId },
            )

            val blankFolderWithCategory =
                SearchFilterCriteria(
                    category = SmsCategory.TRANSACTIONS,
                    customFolderName = "   ",
                )
            assertEquals(
                listOf(txId),
                boundedRepo.searchFilteredInboxMessagesWithMetadata("", blankFolderWithCategory).records.map { it.messageMetaId },
            )
        }

    @Test
    fun compactFilterBar_countsAndDisplaysSingleDestinationBadge() {
        val contradictory =
            SearchFilterCriteria(
                category = SmsCategory.TRANSACTIONS,
                customFolderName = "Travel",
            )
        assertEquals(1, contradictory.activeFilterCount)

        var filters by mutableStateOf(contradictory)
        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = emptyList(),
                    query = "",
                    onQueryChange = {},
                    onOpenConversation = {},
                    filters = filters,
                    availableCustomFolders = listOf("Travel"),
                    onToggleCategoryFilter = { category ->
                        val next = if (filters.category == category) null else category
                        filters = filters.copy(category = next, customFolderName = if (next != null) null else filters.customFolderName)
                    },
                    onSetCustomFolderFilter = { folder ->
                        val normalized = folder?.trim()?.takeIf { it.isNotEmpty() }
                        filters = filters.copy(category = if (normalized != null) null else filters.category, customFolderName = normalized)
                    },
                )
            }
        }

        composeRule.onNodeWithTag("search_filters_trigger").assertIsDisplayed()
        composeRule.onNodeWithText("Filters (1)").assertIsDisplayed()
        composeRule.onNodeWithTag("search_active_filter_custom_folder").assertIsDisplayed()
        composeRule.onNodeWithTag("search_active_filter_category").assertDoesNotExist()

        composeRule.onNodeWithTag("search_active_filter_custom_folder").performClick()
        composeRule.waitForIdle()
        assertNull(filters.category)
        assertNull(filters.customFolderName)
    }

    @Test
    @Suppress("LongMethod")
    fun filterSheet_unifiesDestinationIntoSingleSelectableGroupWithRadioButtonRole() {
        var filters by mutableStateOf(SearchFilterCriteria())
        var folders by mutableStateOf<List<String>>(emptyList())

        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = emptyList(),
                    query = "",
                    onQueryChange = {},
                    onOpenConversation = {},
                    filters = filters,
                    availableCustomFolders = folders,
                    onToggleCategoryFilter = { category ->
                        val next = if (filters.category == category) null else category
                        filters = filters.copy(category = next, customFolderName = if (next != null) null else filters.customFolderName)
                    },
                    onSetCustomFolderFilter = { folder ->
                        val normalized = folder?.trim()?.takeIf { it.isNotEmpty() }
                        filters = filters.copy(category = if (normalized != null) null else filters.category, customFolderName = normalized)
                    },
                )
            }
        }

        composeRule.onNodeWithTag("search_filters_trigger").performClick()
        composeRule.waitForIdle()

        // Without custom folders: heading is "Category", single selectableGroup with RadioButton chips
        composeRule.onNodeWithText("Category").assertIsDisplayed()
        composeRule
            .onNodeWithTag("search_filter_destination_group")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
        composeRule
            .onNodeWithTag("search_filter_destination_any")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()
        composeRule
            .onNodeWithTag("search_filter_transactions")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()
        composeRule
            .onNodeWithTag("search_filter_promotions")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()
        composeRule
            .onNodeWithTag("search_filter_personal")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()
        composeRule.onNodeWithTag("search_filter_custom_folder_travel").assertDoesNotExist()

        // With custom folders: heading becomes "Category & folder" and custom folders join the same group
        folders = listOf("Travel", "Bills")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Category & folder").assertIsDisplayed()
        composeRule
            .onNodeWithTag("search_filter_custom_folder_travel")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()

        // Select Transactions -> Transactions selected, Any unselected
        composeRule.onNodeWithTag("search_filter_transactions").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(SmsCategory.TRANSACTIONS, filters.category)
        assertNull(filters.customFolderName)
        composeRule.onNodeWithTag("search_filter_transactions").assertIsSelected()
        composeRule.onNodeWithTag("search_filter_destination_any").assertIsNotSelected()

        // Select Travel -> Travel selected, Transactions cleared
        composeRule.onNodeWithTag("search_filter_custom_folder_travel").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertNull(filters.category)
        assertEquals("Travel", filters.customFolderName)
        composeRule.onNodeWithTag("search_filter_custom_folder_travel").assertIsSelected()
        composeRule.onNodeWithTag("search_filter_transactions").assertIsNotSelected()

        // Tap Any -> clears destination filter in one tap
        composeRule.onNodeWithTag("search_filter_destination_any").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertNull(filters.category)
        assertNull(filters.customFolderName)
        composeRule.onNodeWithTag("search_filter_destination_any").assertIsSelected()
        composeRule.onNodeWithTag("search_filter_custom_folder_travel").assertIsNotSelected()
    }

    private fun createBoundedRepository(): MessageSearchRepository =
        MessageSearchRepository(
            dao = db.vaultTrashDao(),
            boundedQueryDao = db.boundedMessageQueryDao(),
            recentSearchQueryDao = db.recentSearchQueryDao(),
            classificationAuditDao = db.classificationAuditDao(),
            starredMessageDao = db.starredMessageDao(),
            activeSimProvider = EmptyActiveSimProvider,
        )

    private suspend fun seedMessage(
        providerId: Long,
        body: String,
        category: SmsCategory,
        customFolderName: String?,
        starred: Boolean = false,
    ): Long {
        val now = 1_796_000_000_000L
        val id =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = providerId,
                    address = "+1555000$providerId",
                    protocol = MessageProtocol.SMS,
                    providerMessageId = providerId,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = now + providerId * 1_000L,
                    isRead = true,
                    displayTitle = "Contact $providerId",
                    previewSummary = body,
                    isOutbound = false,
                    createdAtMillis = now,
                    updatedAtMillis = now,
                ),
            )
        db.vaultTrashDao().upsertFtsEntry(
            MessageSearchFtsEntity(
                rowId = id,
                senderAddress = "+1555000$providerId",
                displayTitle = "Contact $providerId",
                searchableBody = body,
            ),
        )
        db.classificationAuditDao().upsertAll(
            listOf(
                ClassificationAuditEntity(
                    messageId = "sms:$providerId",
                    category = category.name,
                    customFolderName = customFolderName,
                    labelsCsv = "",
                    transactionScore = 0.0,
                    promotionScore = 0.0,
                    confidence = 1.0,
                    traiSuffix = "",
                    traiPriorWeight = 0.0,
                    winningRuleId = if (customFolderName != null) "custom" else "builtin",
                    rulePackVersion = "v1",
                    normalizedTemplateHash = "hash-$providerId",
                    phishingFlagged = false,
                    passbookEligible = false,
                    visibleInAllMessages = true,
                    evaluatedAtEpochMs = now,
                ),
            ),
        )
        if (starred) {
            db.starredMessageDao().star(
                StarredMessageEntity(
                    messageId = "sms:$providerId",
                    starredAtEpochMillis = now,
                ),
            )
        }
        return id
    }
}
