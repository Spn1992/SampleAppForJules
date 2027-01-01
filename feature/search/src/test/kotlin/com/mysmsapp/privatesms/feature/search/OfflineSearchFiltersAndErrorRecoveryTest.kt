package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ClassificationAuditEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.RecentSearchQueryDao
import com.mysmsapp.privatesms.core.database.RecentSearchQueryEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OfflineSearchFiltersAndErrorRecoveryTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var db: PrivateSmsDatabase

    private val singleSimProvider =
        object : ActiveSimProvider {
            override fun hasReadPhoneStatePermission(): Boolean = true

            override fun getActiveSims(): List<ActiveSimSlot> =
                listOf(ActiveSimSlot(subscriptionId = 11, simSlotIndex = 0, carrierName = "Jio", displayName = "SIM 1"))

            override fun getDefaultSmsSubscriptionId(): Int = 11
        }

    private class FlakyRecentSearchDao : RecentSearchQueryDao {
        private val state =
            MutableStateFlow(
                listOf(
                    RecentSearchQueryEntity("hdfc", "hdfc", 2000L),
                    RecentSearchQueryEntity("invoice", "invoice", 1000L),
                ),
            )
        var failNextDelete = false
        var failNextClear = false

        override fun observeRecentQueries(limit: Int): Flow<List<RecentSearchQueryEntity>> = state

        override suspend fun upsertQuery(entity: RecentSearchQueryEntity) {
            state.value = listOf(entity) + state.value.filterNot { it.normalizedQuery == entity.normalizedQuery }
        }

        override suspend fun deleteByNormalizedQuery(normalizedQuery: String) {
            if (failNextDelete) {
                failNextDelete = false
                throw IOException("Simulated SQLCipher delete error")
            }
            state.value = state.value.filterNot { it.normalizedQuery == normalizedQuery }
        }

        override suspend fun clearAll() {
            if (failNextClear) {
                failNextClear = false
                throw IOException("Simulated SQLCipher clear error")
            }
            state.value = emptyList()
        }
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
    fun simFilter_usesStoredSimMetadataOnly_neverRowIdParity_andExcludesUnknownSim() =
        runTest {
            val dao = db.vaultTrashDao()
            // Odd metaId (1) on SIM 2, even metaId (2) on SIM 1, metaId (3) with null SIM
            val id1 =
                insertIndexedMessage(
                    providerId = 101L,
                    address = "HDFCBK-T",
                    body = "Rs. 2,450 debited via UPI",
                    simSlot = 2,
                    subscriptionId = 22,
                )
            val id2 =
                insertIndexedMessage(
                    providerId = 102L,
                    address = "ICICIB-T",
                    body = "Rs. 899 debited via UPI",
                    simSlot = 1,
                    subscriptionId = 11,
                )
            insertIndexedMessage(
                providerId = 103L,
                address = "SBIUPI-T",
                body = "Rs. 500 debited via UPI",
                simSlot = null,
                subscriptionId = null,
            )

            val repo =
                MessageSearchRepository(
                    dao = dao,
                    recentSearchQueryDao = db.recentSearchQueryDao(),
                    classificationAuditDao = db.classificationAuditDao(),
                )

            val sim2Results =
                repo
                    .searchFilteredInboxMessagesWithMetadata(
                        rawQuery = "debited",
                        filters = SearchFilterCriteria(simFilter = SearchSimFilter.SIM_2),
                    ).records
            assertEquals(listOf(id1), sim2Results.map { it.messageMetaId })

            val sim1Results =
                repo
                    .searchFilteredInboxMessagesWithMetadata(
                        rawQuery = "debited",
                        filters = SearchFilterCriteria(simFilter = SearchSimFilter.SIM_1),
                    ).records
            assertEquals(listOf(id2), sim1Results.map { it.messageMetaId })
        }

    @Test
    fun categoryFilter_usesAuthoritativeClassificationAudit_andSupportsBlankQueryBrowsingExcludingVaultAndTrash() =
        runTest {
            // Message looks like a promotion by keyword, but user overrode it to TRANSACTIONS in audit table
            val overriddenId =
                insertIndexedMessage(
                    providerId = 201L,
                    address = "SHOP-P",
                    body = "Big sale offer cashback 50%",
                    simSlot = 2,
                    subscriptionId = 22,
                    category = SmsCategory.TRANSACTIONS,
                )
            // Message looks like a transaction by keyword, but audit says PROMOTIONS
            insertIndexedMessage(
                providerId = 202L,
                address = "HDFCBK-T",
                body = "Rs. 1,000 debited OTP offer",
                simSlot = 2,
                subscriptionId = 22,
                category = SmsCategory.PROMOTIONS,
            )
            // Vault and Trash messages must NEVER appear in blank-query filtered browsing
            insertIndexedMessage(
                providerId = 203L,
                address = "HDFCBK-T",
                body = "Secret vault transaction",
                simSlot = 2,
                subscriptionId = 22,
                storageState = MessageStorageState.VAULT_OWNED,
                category = SmsCategory.TRANSACTIONS,
            )
            insertIndexedMessage(
                providerId = 204L,
                address = "HDFCBK-T",
                body = "Trashed transaction",
                simSlot = 2,
                subscriptionId = 22,
                storageState = MessageStorageState.TRASH_OWNED,
                category = SmsCategory.TRANSACTIONS,
            )

            val repo =
                MessageSearchRepository(
                    dao = db.vaultTrashDao(),
                    recentSearchQueryDao = db.recentSearchQueryDao(),
                    classificationAuditDao = db.classificationAuditDao(),
                )

            val blankQueryResults =
                repo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters =
                        SearchFilterCriteria(
                            category = SmsCategory.TRANSACTIONS,
                            simFilter = SearchSimFilter.SIM_2,
                        ),
                )

            assertEquals(listOf(overriddenId), blankQueryResults.records.map { it.messageMetaId })
            assertEquals(SmsCategory.TRANSACTIONS, blankQueryResults.categoriesByMetaId[overriddenId])
        }

    @Test
    fun viewModel_surfacesRecentDeleteAndClearErrorsWithRetry_andDisablesSimCycleOnSingleSim() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val flakyRecentDao = FlakyRecentSearchDao()
                val repo =
                    MessageSearchRepository(
                        dao = db.vaultTrashDao(),
                        recentSearchQueryDao = flakyRecentDao,
                        classificationAuditDao = db.classificationAuditDao(),
                        activeSimProvider = singleSimProvider,
                    )
                val vm =
                    OfflineSearchViewModel(
                        repository = repo,
                        activeSimProvider = singleSimProvider,
                        ioDispatcher = dispatcher,
                        debounceMillis = 0L,
                    )
                val events = mutableListOf<OfflineSearchUiEvent>()
                val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiEvents.collect { events += it } }
                advanceUntilIdle()

                // Single-SIM device hides/disables SIM filter cycling
                assertFalse(vm.uiState.value.isDualSimAvailable)
                vm.cycleSimFilter()
                assertEquals(SearchSimFilter.ANY, vm.uiState.value.filters.simFilter)

                // Delete failure emits PersistenceError without inline error banner and Retry recovers
                flakyRecentDao.failNextDelete = true
                vm.deleteRecentQuery("hdfc")
                advanceUntilIdle()
                assertNull(vm.uiState.value.errorMessage)
                assertEquals(
                    R.string.offline_search_error_delete_recent,
                    (events.last() as OfflineSearchUiEvent.PersistenceError).messageRes,
                )
                assertEquals(listOf("hdfc", "invoice"), vm.uiState.value.recentQueries)

                vm.retrySearch()
                advanceUntilIdle()
                assertNull(vm.uiState.value.errorMessage)
                assertEquals(listOf("invoice"), vm.uiState.value.recentQueries)

                // Clear-all failure emits PersistenceError without inline error banner and Retry recovers
                flakyRecentDao.failNextClear = true
                vm.clearAllRecentQueries()
                advanceUntilIdle()
                assertNull(vm.uiState.value.errorMessage)
                assertEquals(
                    R.string.offline_search_error_clear_recents,
                    (events.last() as OfflineSearchUiEvent.PersistenceError).messageRes,
                )
                assertEquals(listOf("invoice"), vm.uiState.value.recentQueries)

                vm.retrySearch()
                advanceUntilIdle()
                assertNull(vm.uiState.value.errorMessage)
                assertTrue(
                    vm.uiState.value.recentQueries
                        .isEmpty(),
                )
                collector.cancel()
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun offlineSearchTab_blankQueryWithActiveFiltersShowsMatchSummaryBadgesAndCanonicalHighlightId() {
        var openedTriple: Triple<String, Long, String?>? = null
        val sampleRecord =
            MessageMetaRecord(
                messageMetaId = 55L,
                threadId = 99L,
                address = "HDFCBK-T",
                protocol = MessageProtocol.SMS,
                providerMessageId = 701L,
                storageState = MessageStorageState.PROVIDER_BACKED,
                originBeforeTrash = null,
                timestampMillis = 1_765_200_000_000L,
                isRead = true,
                displayTitle = "HDFCBK-T",
                previewSummary = "Rs. 2,450.00 debited from a/c XX4821 via UPI Ref 634910284112.",
                attachmentCount = 0,
                mmsPhotoCount = 0,
                trashedAtMillis = null,
                purgeEligibleAtMillis = null,
                subscriptionId = 22,
                simSlot = 2,
            )

        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = listOf(sampleRecord),
                    query = "",
                    onQueryChange = {},
                    onOpenConversation = {},
                    onOpenConversationResult = { addr, tid, highlightId ->
                        openedTriple = Triple(addr, tid, highlightId)
                    },
                    categoriesByMetaId = mapOf(55L to SmsCategory.TRANSACTIONS),
                    filters =
                        SearchFilterCriteria(
                            category = SmsCategory.TRANSACTIONS,
                            simFilter = SearchSimFilter.SIM_2,
                        ),
                )
            }
        }

        composeRule.onNodeWithTag("offline_search_match_summary").assertIsDisplayed()
        composeRule.onNodeWithText("Showing 1 match across full inbox history").assertIsDisplayed()
        composeRule.onNodeWithTag("offline_search_result_sim_55", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("offline_search_result_category_55", useUnmergedTree = true).assertIsDisplayed()

        composeRule.onNodeWithTag("offline_search_result_55").performClick()
        assertNotNull(openedTriple)
        assertEquals(Triple("HDFCBK-T", 99L, "sms:701"), openedTriple)
    }

    @Test
    fun offlineSearchTab_capturesVisualScreenshotForDualSimTransactionsFilter() {
        val records =
            listOf(
                sampleTransactionRecord(
                    id = 1L,
                    sender = "HDFCBK-T",
                    preview = "Rs. 2,450.00 debited from a/c XX4821 via UPI Ref 634910284112.",
                    timestamp = 1_765_840_320_000L,
                ),
                sampleTransactionRecord(
                    id = 2L,
                    sender = "ICICIB-T",
                    preview = "Your card ending 9042 was charged INR 899.00 at Swiggy.",
                    timestamp = 1_765_700_000_000L,
                ),
                sampleTransactionRecord(
                    id = 3L,
                    sender = "SBIUPI-T",
                    preview = "Credited Rs. 15,000.00 to a/c XX1104 via IMPS Ref 434519820.",
                    timestamp = 1_765_440_000_000L,
                ),
            )
        val categories = records.associate { it.messageMetaId to SmsCategory.TRANSACTIONS }
        var hostView: View? = null

        composeRule.setContent {
            hostView = LocalView.current
            MySmsTheme {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    OfflineSearchTab(
                        results = records,
                        query = "",
                        onQueryChange = {},
                        onOpenConversation = {},
                        categoriesByMetaId = categories,
                        filters =
                            SearchFilterCriteria(
                                category = SmsCategory.TRANSACTIONS,
                                simFilter = SearchSimFilter.SIM_2,
                            ),
                    )
                }
            }
        }
        composeRule.waitForIdle()
        saveViewScreenshot(checkNotNull(hostView), "/tmp/offline_search_dual_sim_filters.png")
    }

    @Test
    fun offlineSearchTab_errorPlaceholderReflowsAt200PercentFontScaleOn320dpWidth_with48dpActions() {
        var retryClicks = 0
        var clearFilterClicks = 0
        var hostView: View? = null

        composeRule.setContent {
            hostView = LocalView.current
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp).height(640.dp)) {
                        OfflineSearchTab(
                            results = emptyList(),
                            query = "invoice",
                            onQueryChange = {},
                            onOpenConversation = {},
                            errorMessage = OfflineSearchViewModel.SEARCH_ERROR_MESSAGE,
                            filters = SearchFilterCriteria(category = SmsCategory.TRANSACTIONS),
                            onClearFilters = { clearFilterClicks++ },
                            onRetrySearch = { retryClicks++ },
                            onSetResultGrouping = {},
                            onToggleSortOrder = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        saveViewScreenshot(checkNotNull(hostView), "/tmp/offline_search_error_placeholder_200pct_320dp.png")

        composeRule.onNodeWithTag("offline_search_error_state").assertIsDisplayed()
        composeRule.onNodeWithTag("offline_search_results_controls").assertDoesNotExist()
        composeRule
            .onNodeWithTag("offline_search_retry_button")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule
            .onNodeWithTag("offline_search_error_clear_filters")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, retryClicks)
        assertEquals(1, clearFilterClicks)
    }

    @Test
    fun offlineSearchTab_capturesVisualScreenshotForErrorAndRefinementLoadingStates() {
        val sample =
            sampleTransactionRecord(
                id = 1L,
                sender = "HDFCBK-T",
                preview = "Rs. 2,450.00 debited from a/c XX4821 via UPI Ref 634910284112.",
                timestamp = 1_765_840_320_000L,
            )
        val isRefining = androidx.compose.runtime.mutableStateOf(false)
        var hostView: View? = null

        composeRule.setContent {
            hostView = LocalView.current
            MySmsTheme {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    OfflineSearchTab(
                        results = if (isRefining.value) listOf(sample) else emptyList(),
                        query = "debited",
                        onQueryChange = {},
                        onOpenConversation = {},
                        isLoading = isRefining.value,
                        errorMessage = if (isRefining.value) null else OfflineSearchViewModel.SEARCH_ERROR_MESSAGE,
                        filters = SearchFilterCriteria(category = SmsCategory.TRANSACTIONS),
                        onClearFilters = {},
                        onRetrySearch = {},
                        onSetResultGrouping = {},
                        onToggleSortOrder = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
        saveViewScreenshot(checkNotNull(hostView), "/tmp/offline_search_error_placeholder.png")

        composeRule.runOnUiThread { isRefining.value = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("offline_search_refining_indicator").assertIsDisplayed()
        composeRule.onNodeWithTag("offline_search_results_controls").assertIsDisplayed()
        saveViewScreenshot(checkNotNull(hostView), "/tmp/offline_search_refinement_loading.png")
    }

    private fun saveViewScreenshot(
        view: View,
        path: String,
    ) {
        if (view.width <= 0 || view.height <= 0) return
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val outFile = File(path)
        FileOutputStream(outFile).use { stream ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        }
        assertTrue(outFile.exists() && outFile.length() > 0L)
    }

    private fun sampleTransactionRecord(
        id: Long,
        sender: String,
        preview: String,
        timestamp: Long,
    ): MessageMetaRecord =
        MessageMetaRecord(
            messageMetaId = id,
            threadId = 100L + id,
            address = sender,
            protocol = MessageProtocol.SMS,
            providerMessageId = 500L + id,
            storageState = MessageStorageState.PROVIDER_BACKED,
            originBeforeTrash = null,
            timestampMillis = timestamp,
            isRead = true,
            displayTitle = sender,
            previewSummary = preview,
            attachmentCount = 0,
            mmsPhotoCount = 0,
            trashedAtMillis = null,
            purgeEligibleAtMillis = null,
            subscriptionId = 22,
            simSlot = 2,
        )

    @Suppress("LongParameterList")
    private suspend fun insertIndexedMessage(
        providerId: Long,
        address: String,
        body: String,
        simSlot: Int?,
        subscriptionId: Int?,
        storageState: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
        category: SmsCategory? = null,
    ): Long {
        val now = 1_765_200_000_000L
        val metaId =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = 42L,
                    address = address,
                    protocol = MessageProtocol.SMS,
                    providerMessageId = providerId,
                    storageState = storageState,
                    timestampMillis = now,
                    isRead = true,
                    displayTitle = address,
                    previewSummary = body,
                    createdAtMillis = now,
                    updatedAtMillis = now,
                    subscriptionId = subscriptionId,
                    simSlot = simSlot,
                ),
            )
        if (storageState == MessageStorageState.PROVIDER_BACKED) {
            db.vaultTrashDao().upsertFtsEntry(
                MessageSearchFtsEntity(
                    rowId = metaId,
                    senderAddress = address,
                    displayTitle = address,
                    searchableBody = body,
                ),
            )
        }
        if (category != null) {
            db.classificationAuditDao().upsertAll(
                listOf(
                    ClassificationAuditEntity(
                        messageId = "sms:$providerId",
                        category = category.name,
                        customFolderName = null,
                        labelsCsv = "",
                        transactionScore = 0.9,
                        promotionScore = 0.1,
                        confidence = 0.9,
                        traiSuffix = "TRANSACTIONAL",
                        traiPriorWeight = 0.3,
                        winningRuleId = "test-rule",
                        rulePackVersion = "1.0",
                        normalizedTemplateHash = "hash-$providerId",
                        phishingFlagged = false,
                        passbookEligible = category == SmsCategory.TRANSACTIONS,
                        visibleInAllMessages = true,
                        evaluatedAtEpochMs = now,
                    ),
                ),
            )
        }
        return metaId
    }
}
