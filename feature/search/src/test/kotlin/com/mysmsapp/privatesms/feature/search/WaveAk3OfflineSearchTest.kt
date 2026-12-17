package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.RecentSearchQueryDao
import com.mysmsapp.privatesms.core.database.RecentSearchQueryEntity
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.SmsCategory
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
import org.junit.After
import org.junit.Assert.assertEquals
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
class WaveAk3OfflineSearchTest {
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

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var repository: MessageSearchRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val dummyVaultDao =
            java.lang.reflect.Proxy.newProxyInstance(
                VaultTrashDao::class.java.classLoader,
                arrayOf(VaultTrashDao::class.java),
            ) { _, _, _ -> emptyList<Any>() } as VaultTrashDao
        repository =
            MessageSearchRepository(
                dao = dummyVaultDao,
                recentSearchQueryDao = InMemoryRecentSearchDao(),
            )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun onQueryChange_doesNotPersistPartialPrefixes_untilSubmitOrResultSelection() =
        runTest(testDispatcher) {
            val viewModel =
                OfflineSearchViewModel(
                    repository = repository,
                    ioDispatcher = testDispatcher,
                    debounceMillis = 250L,
                )

            viewModel.onQueryChange("h")
            advanceTimeBy(300L)
            advanceUntilIdle()
            viewModel.onQueryChange("hd")
            advanceTimeBy(300L)
            advanceUntilIdle()
            viewModel.onQueryChange("hdfc")
            advanceTimeBy(300L)
            advanceUntilIdle()

            assertTrue(
                "Typing prefixes on debounce must not pollute recent searches",
                repository.observeRecentQueries().first().isEmpty(),
            )

            viewModel.submitSearch()
            advanceUntilIdle()
            assertEquals(listOf("hdfc"), repository.observeRecentQueries().first())

            viewModel.onQueryChange("invoice")
            advanceTimeBy(300L)
            advanceUntilIdle()
            assertEquals(listOf("hdfc"), repository.observeRecentQueries().first())

            viewModel.recordCurrentQueryAsRecent()
            advanceUntilIdle()
            assertEquals(listOf("invoice", "hdfc"), repository.observeRecentQueries().first())
        }

    @Test
    fun filterBar_deduplicatesAttachments_surfacesResetAtTop_andExposesCycleSemantics() {
        var cleared = false
        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = emptyList(),
                    query = "",
                    onQueryChange = {},
                    onOpenConversation = {},
                    filters =
                        SearchFilterCriteria(
                            category = SmsCategory.TRANSACTIONS,
                            mediaFilter = SearchMediaFilter.IMAGES,
                            dateRange = SearchDateRange.LAST_7_DAYS,
                            simFilter = SearchSimFilter.SIM_1,
                        ),
                    onClearFilters = { cleared = true },
                )
            }
        }

        composeRule.onNodeWithTag("search_filter_attachments").assertDoesNotExist()
        composeRule.onNodeWithTag("search_clear_filters_button").assertIsDisplayed().performClick()
        assertTrue(cleared)

        composeRule
            .onNodeWithTag("search_filter_media")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Media filter: Images"))
        composeRule
            .onNodeWithTag("search_filter_date")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Date range: Last 7d"))
        composeRule
            .onNodeWithTag("search_filter_sim")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "SIM filter: SIM 1"))
    }
}
