package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import kotlinx.coroutines.CoroutineDispatcher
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN27SearchConsistencyTest {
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
    fun saveSearchPresetDialog_usesPrivateSmsAlertDialogHeadingAndConditionalUnsaveAction() {
        var unsaved = false
        var isEditing by mutableStateOf(false)

        composeRule.setContent {
            MySmsTheme {
                SaveSearchPresetDialog(
                    initialName = "Custom Bills",
                    summaryText = "\"invoice\" · Unread",
                    isEditingExisting = isEditing,
                    onConfirm = {},
                    onUnsave = if (isEditing) ({ unsaved = true }) else null,
                    onDismissRequest = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("Save search")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule.onNodeWithTag("save_search_dialog_unsave").assertDoesNotExist()

        isEditing = true
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("Edit saved search")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule.onNodeWithTag("save_search_dialog_unsave").assertIsDisplayed().performClick()
        assertTrue(unsaved)
    }

    @Test
    fun offlineSearchRoute_reopeningSavedPreset_preservesCustomNameAndUnsaveDeletesWithUndo() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val viewModel = createViewModel(dispatcher)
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
                viewModel.toggleUnreadOnly()
                viewModel.saveCurrentSearch("My Tax Bills")
                advanceUntilIdle()
                composeRule.waitForIdle()

                composeRule.onNodeWithTag("search_save_preset_button").assertIsDisplayed().performClick()
                composeRule.waitForIdle()

                composeRule.onNodeWithText("Edit saved search").assertIsDisplayed()
                composeRule.onNodeWithTag("save_search_name_input").assertTextContains("My Tax Bills")
                composeRule.onNodeWithTag("save_search_dialog_confirm").performClick()
                advanceUntilIdle()
                composeRule.waitForIdle()
                assertEquals(
                    "My Tax Bills",
                    viewModel.uiState.value.savedSearches
                        .single()
                        .name,
                )

                composeRule.onNodeWithTag("search_save_preset_button").performClick()
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("save_search_dialog_unsave").assertIsDisplayed().performClick()
                advanceUntilIdle()
                composeRule.waitForIdle()

                composeRule.onNodeWithTag("save_search_dialog").assertDoesNotExist()
                assertTrue(
                    viewModel.uiState.value.savedSearches
                        .isEmpty(),
                )
                composeRule.onNodeWithText("Deleted “My Tax Bills”").assertIsDisplayed()
                composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()
                advanceUntilIdle()
                composeRule.waitForIdle()

                assertEquals(
                    listOf("My Tax Bills"),
                    viewModel.uiState.value.savedSearches
                        .map { it.name },
                )
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun offlineSearchRoute_clearAllRecentQueries_emitsUndoSnackbarAndRestoresOriginalOrder() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val repository = createRepository()
                repository.recordRecentQuery("flight", nowMillis = 1_000L)
                repository.recordRecentQuery("invoice", nowMillis = 2_000L)
                repository.recordRecentQuery("uber", nowMillis = 3_000L)

                val viewModel = createViewModel(dispatcher, repository)
                composeRule.setContent {
                    MySmsTheme {
                        OfflineSearchRoute(
                            onOpenConversation = { _, _, _ -> },
                            viewModel = viewModel,
                        )
                    }
                }
                advanceUntilIdle()
                composeRule.waitForIdle()

                val expectedOrder = listOf("uber", "invoice", "flight")
                assertEquals(expectedOrder, viewModel.uiState.value.recentQueries)

                composeRule
                    .onNodeWithTag("clear_all_recent_searches")
                    .performScrollTo()
                    .assertIsDisplayed()
                    .performClick()
                advanceUntilIdle()
                composeRule.waitForIdle()

                assertTrue(
                    viewModel.uiState.value.recentQueries
                        .isEmpty(),
                )
                composeRule.onNodeWithText("Cleared recent searches").assertIsDisplayed()
                composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()
                advanceUntilIdle()
                composeRule.waitForIdle()

                assertEquals(expectedOrder, viewModel.uiState.value.recentQueries)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun viewModel_clearAllRecentQueries_emitsRecentQueriesClearedEventWithSnapshot() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val repository = MessageSearchRepository(db.vaultTrashDao())
                repository.recordRecentQuery("flight")
                repository.recordRecentQuery("invoice")
                val viewModel = createViewModel(dispatcher, repository)
                val events = mutableListOf<OfflineSearchUiEvent>()
                val collector = backgroundScope.launch(dispatcher) { viewModel.uiEvents.collect { events += it } }
                advanceUntilIdle()

                viewModel.clearAllRecentQueries()
                advanceUntilIdle()

                assertTrue(
                    viewModel.uiState.value.recentQueries
                        .isEmpty(),
                )
                assertEquals(
                    OfflineSearchUiEvent.RecentQueriesCleared(listOf("invoice", "flight")),
                    events.last(),
                )

                viewModel.restoreRecentQueries(listOf("invoice", "flight"))
                advanceUntilIdle()
                assertEquals(listOf("invoice", "flight"), viewModel.uiState.value.recentQueries)
                assertEquals(listOf("invoice", "flight"), repository.observeRecentQueries().first())
                collector.cancel()
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun contactFilterField_hidesClearButtonWhenBlankAndClearsWhenNonEmpty() {
        var contactFilter by mutableStateOf("")

        composeRule.setContent {
            MySmsTheme {
                OfflineSearchContactFilterField(
                    contactFilter = contactFilter,
                    onContactFilterChange = { contactFilter = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("search_contact_filter_input").assertIsDisplayed()
        composeRule.onNodeWithTag("search_contact_filter_clear").assertDoesNotExist()

        contactFilter = "HDFC"
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("search_contact_filter_clear").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals("", contactFilter)
        composeRule.onNodeWithTag("search_contact_filter_clear").assertDoesNotExist()
    }

    @Test
    fun filterSheet_senderSectionHidesClearButtonWhenBlankAndShowsWhenNonEmpty() {
        var filters by mutableStateOf(SearchFilterCriteria())

        composeRule.setContent {
            MySmsTheme {
                OfflineSearchFiltersBottomSheet(
                    filters = filters,
                    isDualSimAvailable = true,
                    isContactsPermissionGranted = true,
                    isContactsPermissionPermanentlyDenied = false,
                    onRequestContactsPermission = null,
                    callbacks =
                        OfflineSearchFilterCallbacks(
                            onContactFilterChange = { filters = filters.copy(contactFilter = it) },
                        ),
                    onDismissRequest = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("search_contact_filter_input").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("search_contact_filter_clear").assertDoesNotExist()

        filters = filters.copy(contactFilter = "Alice")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("search_contact_filter_clear").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertFalse(filters.hasActiveFilters)
        composeRule.onNodeWithTag("search_contact_filter_clear").assertDoesNotExist()
    }

    private fun createRepository(): MessageSearchRepository =
        MessageSearchRepository(
            dao = db.vaultTrashDao(),
            boundedQueryDao = db.boundedMessageQueryDao(),
            recentSearchQueryDao = db.recentSearchQueryDao(),
            classificationAuditDao = db.classificationAuditDao(),
            activeSimProvider = EmptyActiveSimProvider,
        )

    private fun createViewModel(
        dispatcher: CoroutineDispatcher,
        repository: MessageSearchRepository = createRepository(),
    ): OfflineSearchViewModel =
        OfflineSearchViewModel(
            repository = repository,
            activeSimProvider = EmptyActiveSimProvider,
            ioDispatcher = dispatcher,
            debounceMillis = 0L,
            savedSearchStore = SearchPreferencesAndSavedSearchStore(db.appMetadataDao()),
        )
}
