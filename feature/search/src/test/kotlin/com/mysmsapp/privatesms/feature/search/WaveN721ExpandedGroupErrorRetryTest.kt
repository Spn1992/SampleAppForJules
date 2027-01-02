package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteQuery
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BoundedMessageQueryDao
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ProviderBackedSearchRow
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WaveN721ExpandedGroupErrorRetryTest {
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

    private data class ThreadQueryCall(
        val threadId: Long,
        val cursorTimestampMillis: Long?,
        val cursorMessageMetaId: Long,
    )

    private class FlakyThreadBoundedDao(
        private val delegate: BoundedMessageQueryDao,
    ) : BoundedMessageQueryDao by delegate {
        val calls = mutableListOf<ThreadQueryCall>()
        val failingThreadIds = mutableSetOf<Long>()
        val failNextPaginationThreadIds = mutableSetOf<Long>()
        var failOnceForThreads = mutableSetOf<Long>()
        var pendingGate: CompletableDeferred<Unit>? = null
        var throwAfterGate: Boolean = false

        override suspend fun searchProviderBackedThreadFtsWithBodyRaw(query: SupportSQLiteQuery): List<ProviderBackedSearchRow> {
            val (threadId, cursorTimestampMillis, cursorMessageMetaId) = extractThreadCursorArgs(query)
            calls += ThreadQueryCall(threadId, cursorTimestampMillis, cursorMessageMetaId)
            pendingGate?.await()
            if (throwAfterGate) {
                throw IOException("Simulated delayed thread expansion error")
            }
            if (cursorTimestampMillis == null && failOnceForThreads.remove(threadId)) {
                throw IOException("Simulated initial thread expansion error for $threadId")
            }
            if (threadId in failingThreadIds) {
                throw IOException("Simulated persistent thread expansion error for $threadId")
            }
            if (cursorTimestampMillis != null && failNextPaginationThreadIds.remove(threadId)) {
                throw IOException("Simulated pagination error for $threadId")
            }
            return delegate.searchProviderBackedThreadFtsWithBodyRaw(query)
        }

        @Suppress("LongParameterList")
        override suspend fun searchProviderBackedThreadFtsWithBodyPageDesc(
            threadId: Long,
            ftsQuery: String,
            minTimestampMillis: Long?,
            maxTimestampMillis: Long?,
            simSlot: Int?,
            hasFallbackSubIds: Boolean,
            fallbackSubIds: List<Int>,
            hasExcludedVaultAddresses: Boolean,
            excludedVaultAddresses: List<String>,
            attachmentsOnly: Boolean,
            imagesOnly: Boolean,
            unreadOnly: Boolean,
            contactFilterPattern: String?,
            isOutbound: Boolean?,
            amountOnly: Boolean,
            linksOnly: Boolean,
            category: String?,
            customFolderName: String?,
            starredOnly: Boolean,
            cursorTimestampMillis: Long?,
            cursorMessageMetaId: Long,
            limit: Int,
        ): List<ProviderBackedSearchRow> {
            calls += ThreadQueryCall(threadId, cursorTimestampMillis, cursorMessageMetaId)
            pendingGate?.await()
            if (throwAfterGate) {
                throw IOException("Simulated delayed thread expansion error")
            }
            if (cursorTimestampMillis == null && failOnceForThreads.remove(threadId)) {
                throw IOException("Simulated initial thread expansion error for $threadId")
            }
            if (threadId in failingThreadIds) {
                throw IOException("Simulated persistent thread expansion error for $threadId")
            }
            if (cursorTimestampMillis != null && failNextPaginationThreadIds.remove(threadId)) {
                throw IOException("Simulated pagination error for $threadId")
            }
            return delegate.searchProviderBackedThreadFtsWithBodyPageDesc(
                threadId = threadId,
                ftsQuery = ftsQuery,
                minTimestampMillis = minTimestampMillis,
                maxTimestampMillis = maxTimestampMillis,
                simSlot = simSlot,
                hasFallbackSubIds = hasFallbackSubIds,
                fallbackSubIds = fallbackSubIds,
                hasExcludedVaultAddresses = hasExcludedVaultAddresses,
                excludedVaultAddresses = excludedVaultAddresses,
                attachmentsOnly = attachmentsOnly,
                imagesOnly = imagesOnly,
                unreadOnly = unreadOnly,
                contactFilterPattern = contactFilterPattern,
                isOutbound = isOutbound,
                amountOnly = amountOnly,
                linksOnly = linksOnly,
                category = category,
                customFolderName = customFolderName,
                starredOnly = starredOnly,
                cursorTimestampMillis = cursorTimestampMillis,
                cursorMessageMetaId = cursorMessageMetaId,
                limit = limit,
            )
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

    private suspend fun insertMessage(
        threadId: Long,
        address: String,
        body: String,
        timestampMillis: Long,
    ): Long {
        val id =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = threadId,
                    address = address,
                    protocol = MessageProtocol.SMS,
                    providerMessageId = timestampMillis,
                    storageState = MessageStorageState.PROVIDER_BACKED,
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
        return id
    }

    private fun createViewModel(
        boundedDao: BoundedMessageQueryDao,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
    ): OfflineSearchViewModel =
        OfflineSearchViewModel(
            repository =
                MessageSearchRepository(
                    dao = db.vaultTrashDao(),
                    boundedQueryDao = boundedDao,
                    activeSimProvider = EmptyActiveSimProvider,
                    appMetadataDao = db.appMetadataDao(),
                    database = db,
                ),
            activeSimProvider = EmptyActiveSimProvider,
            ioDispatcher = dispatcher,
            debounceMillis = 0L,
            contactsResolver = EmptyContactsResolver,
            savedSearchStore = SearchPreferencesAndSavedSearchStore(db.appMetadataDao()),
            invalidationDebounceMillis = 0L,
        )

    @Test
    fun viewModel_initialExpansionFailure_setsLocalizedErrorAndRecoversOnRetryWithNullCursor() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val base = 1_765_000_000_000L
                val id1 = insertMessage(10L, "Acme Billing", "invoice #1 ready", base + 1_000L)
                val id2 = insertMessage(10L, "Acme Billing", "invoice #2 ready", base + 2_000L)

                val flakyDao = FlakyThreadBoundedDao(db.boundedMessageQueryDao())
                flakyDao.failOnceForThreads.add(10L)
                val vm = createViewModel(flakyDao, dispatcher)

                vm.setResultGrouping(SearchResultGrouping.CONVERSATIONS)
                vm.onQueryChange("invoice")
                advanceUntilIdle()

                vm.toggleConversationGroupExpanded(10L)
                advanceUntilIdle()

                val failedState = vm.uiState.value.expandedThreadStates[10L]
                assertNotNull(failedState)
                assertFalse(failedState!!.isLoading)
                assertTrue(failedState.messages.isEmpty())
                assertEquals(R.string.offline_search_group_load_error, failedState.errorMessageRes)
                assertEquals(OfflineSearchViewModel.GROUP_LOAD_ERROR_MESSAGE, failedState.errorMessage)
                assertFalse(failedState.isLoadMoreError)
                assertNull(vm.uiState.value.errorMessage)

                // Retry clears error and calls repository with cursorTimestampMillis = null
                vm.retryConversationGroupMatches(10L)
                advanceUntilIdle()

                val recovered = vm.uiState.value.expandedThreadStates[10L]
                assertNotNull(recovered)
                assertFalse(recovered!!.isLoading)
                assertNull(recovered.errorMessage)
                assertNull(recovered.errorMessageRes)
                assertFalse(recovered.isLoadMoreError)
                assertEquals(listOf(id2, id1), recovered.messages.map { it.messageMetaId })
                assertEquals(2, flakyDao.calls.size)
                assertNull(flakyDao.calls[1].cursorTimestampMillis)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun viewModel_paginationFailure_preservesLoadedMatchesAndCursorAndAppendsOnRetry() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val base = 1_765_000_000_000L
                val totalMessages = 55
                val insertedIds =
                    (1..totalMessages).map { index ->
                        insertMessage(
                            threadId = 20L,
                            address = "Acme Billing",
                            body = "invoice batch #$index",
                            timestampMillis = base + index * 1_000L,
                        )
                    }

                val flakyDao = FlakyThreadBoundedDao(db.boundedMessageQueryDao())
                val vm = createViewModel(flakyDao, dispatcher)

                vm.setResultGrouping(SearchResultGrouping.CONVERSATIONS)
                vm.onQueryChange("invoice")
                advanceUntilIdle()

                // Page 1 succeeds (50 messages, hasMore = true)
                vm.toggleConversationGroupExpanded(20L)
                advanceUntilIdle()

                val page1State = vm.uiState.value.expandedThreadStates[20L]!!
                assertEquals(50, page1State.messages.size)
                assertTrue(page1State.hasMore)
                assertNotNull(page1State.nextCursorTimestampMillis)
                val savedCursorTs = page1State.nextCursorTimestampMillis
                val savedCursorMetaId = page1State.nextCursorMessageMetaId

                // Page 2 fails
                flakyDao.failNextPaginationThreadIds.add(20L)
                vm.loadMoreConversationGroupMatches(20L)
                advanceUntilIdle()

                val failedPaginationState = vm.uiState.value.expandedThreadStates[20L]!!
                assertFalse(failedPaginationState.isLoading)
                assertEquals(50, failedPaginationState.messages.size)
                assertTrue(failedPaginationState.hasMore)
                assertTrue(failedPaginationState.isLoadMoreError)
                assertEquals(R.string.offline_search_group_load_more_error, failedPaginationState.errorMessageRes)
                assertEquals(OfflineSearchViewModel.GROUP_LOAD_MORE_ERROR_MESSAGE, failedPaginationState.errorMessage)
                assertEquals(savedCursorTs, failedPaginationState.nextCursorTimestampMillis)
                assertEquals(savedCursorMetaId, failedPaginationState.nextCursorMessageMetaId)

                // Retry page 2 uses saved cursor and appends remaining 5 without duplicates
                vm.retryConversationGroupMatches(20L)
                advanceUntilIdle()

                val recoveredPaginationState = vm.uiState.value.expandedThreadStates[20L]!!
                assertFalse(recoveredPaginationState.isLoading)
                assertFalse(recoveredPaginationState.hasMore)
                assertFalse(recoveredPaginationState.isLoadMoreError)
                assertNull(recoveredPaginationState.errorMessage)
                assertNull(recoveredPaginationState.errorMessageRes)
                assertEquals(totalMessages, recoveredPaginationState.messages.size)
                assertEquals(insertedIds.reversed(), recoveredPaginationState.messages.map { it.messageMetaId })
                assertEquals(savedCursorTs, flakyDao.calls.last().cursorTimestampMillis)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun viewModel_multipleExpandedGroups_maintainIndependentErrorAndSuccessStates() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val base = 1_765_000_000_000L
                val t10Id = insertMessage(10L, "Acme Billing", "invoice alpha", base + 1_000L)
                val t20Id = insertMessage(20L, "Bank Alerts", "invoice beta", base + 2_000L)

                val flakyDao = FlakyThreadBoundedDao(db.boundedMessageQueryDao())
                flakyDao.failOnceForThreads.add(10L)
                flakyDao.failingThreadIds.add(20L)
                val vm = createViewModel(flakyDao, dispatcher)

                vm.setResultGrouping(SearchResultGrouping.CONVERSATIONS)
                vm.onQueryChange("invoice")
                advanceUntilIdle()

                // Expand both threads: both fail initially
                vm.toggleConversationGroupExpanded(10L)
                vm.toggleConversationGroupExpanded(20L)
                advanceUntilIdle()

                assertEquals(
                    R.string.offline_search_group_load_error,
                    vm.uiState.value.expandedThreadStates[10L]
                        ?.errorMessageRes,
                )
                assertEquals(
                    R.string.offline_search_group_load_error,
                    vm.uiState.value.expandedThreadStates[20L]
                        ?.errorMessageRes,
                )

                // Retry thread 10 -> succeeds, while thread 20 keeps its independent error state
                vm.retryConversationGroupMatches(10L)
                advanceUntilIdle()

                val state10 = vm.uiState.value.expandedThreadStates[10L]!!
                val state20 = vm.uiState.value.expandedThreadStates[20L]!!
                assertNull(state10.errorMessageRes)
                assertEquals(listOf(t10Id), state10.messages.map { it.messageMetaId })
                assertEquals(R.string.offline_search_group_load_error, state20.errorMessageRes)
                assertTrue(state20.messages.isEmpty())

                // Now let thread 20 succeed on retry without affecting thread 10
                flakyDao.failingThreadIds.remove(20L)
                vm.retryConversationGroupMatches(20L)
                advanceUntilIdle()

                assertEquals(
                    listOf(t10Id),
                    vm.uiState.value.expandedThreadStates[10L]
                        ?.messages
                        ?.map { it.messageMetaId },
                )
                assertEquals(
                    listOf(t20Id),
                    vm.uiState.value.expandedThreadStates[20L]
                        ?.messages
                        ?.map { it.messageMetaId },
                )
                assertNull(
                    vm.uiState.value.expandedThreadStates[20L]
                        ?.errorMessageRes,
                )
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun viewModel_staleQueryOrFilterChange_cancelsExpansionAndIgnoresStaleFailure() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val base = 1_765_000_000_000L
                insertMessage(10L, "Acme Billing", "invoice statement", base + 1_000L)
                insertMessage(10L, "Acme Billing", "receipt statement", base + 2_000L)

                val flakyDao = FlakyThreadBoundedDao(db.boundedMessageQueryDao())
                val vm = createViewModel(flakyDao, dispatcher)

                vm.setResultGrouping(SearchResultGrouping.CONVERSATIONS)
                vm.onQueryChange("invoice")
                advanceUntilIdle()

                // Gate expansion so it stays in-flight while query changes
                val gate = CompletableDeferred<Unit>()
                flakyDao.pendingGate = gate
                flakyDao.throwAfterGate = true
                vm.toggleConversationGroupExpanded(10L)
                testScheduler.runCurrent()

                // Change query before in-flight expansion completes
                vm.onQueryChange("receipt")
                gate.complete(Unit)
                advanceUntilIdle()

                assertTrue(
                    vm.uiState.value.expandedThreadIds
                        .isEmpty(),
                )
                assertTrue(
                    vm.uiState.value.expandedThreadStates
                        .isEmpty(),
                )

                // Also verify filter change cancels & drops stale failure
                flakyDao.pendingGate = null
                flakyDao.throwAfterGate = false
                val filterGate = CompletableDeferred<Unit>()
                flakyDao.pendingGate = filterGate
                flakyDao.throwAfterGate = true
                vm.toggleConversationGroupExpanded(10L)
                testScheduler.runCurrent()

                vm.toggleUnreadOnly()
                filterGate.complete(Unit)
                advanceUntilIdle()

                assertTrue(
                    vm.uiState.value.expandedThreadIds
                        .isEmpty(),
                )
                assertTrue(
                    vm.uiState.value.expandedThreadStates
                        .isEmpty(),
                )
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun composeUi_inlineInitialAndPaginationErrorBanners_renderAccessibleBannerHideLoadMoreAndCaptureScreenshot() {
        val retriedThreadIds = mutableListOf<Long>()
        val expansionStates =
            mutableStateOf(
                mapOf(
                    10L to
                        ConversationGroupExpansionState(
                            isLoading = false,
                            errorMessage = OfflineSearchViewModel.GROUP_LOAD_ERROR_MESSAGE,
                            errorMessageRes = R.string.offline_search_group_load_error,
                            isLoadMoreError = false,
                        ),
                    20L to
                        ConversationGroupExpansionState(
                            messages = listOf(sampleRecord(201L, 20L, "Bank Alerts", "Payment invoice #4082 confirmed")),
                            isLoading = false,
                            hasMore = true,
                            errorMessage = OfflineSearchViewModel.GROUP_LOAD_MORE_ERROR_MESSAGE,
                            errorMessageRes = R.string.offline_search_group_load_more_error,
                            isLoadMoreError = true,
                            nextCursorTimestampMillis = 1_765_000_000_000L,
                            nextCursorMessageMetaId = 201L,
                        ),
                ),
            )
        val group1 =
            ConversationSearchGroup(
                threadId = 10L,
                representative = sampleRecord(101L, 10L, "Acme Billing", "Your monthly invoice is ready for review"),
                matchCount = 3,
                representativeCategory = SmsCategory.TRANSACTIONS,
            )
        val group2 =
            ConversationSearchGroup(
                threadId = 20L,
                representative = sampleRecord(201L, 20L, "Bank Alerts", "Payment invoice #4082 confirmed"),
                matchCount = 2,
                representativeCategory = SmsCategory.TRANSACTIONS,
            )
        val group3 =
            ConversationSearchGroup(
                threadId = 30L,
                representative = sampleRecord(301L, 30L, "Alex Rivera", "Sent the updated invoice PDF"),
                matchCount = 1,
                representativeCategory = SmsCategory.PERSONAL,
            )

        var hostView: View? = null
        composeRule.setContent {
            hostView = LocalView.current
            MySmsTheme {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    OfflineSearchTab(
                        results = emptyList(),
                        conversationGroups = listOf(group1, group2, group3),
                        expandedThreadIds = setOf(10L, 20L),
                        expandedThreadStates = expansionStates.value,
                        query = "invoice",
                        filters = SearchFilterCriteria(resultGrouping = SearchResultGrouping.CONVERSATIONS),
                        onQueryChange = {},
                        onOpenConversation = {},
                        onSetResultGrouping = {},
                        onToggleSortOrder = {},
                        onToggleConversationGroupExpanded = {},
                        onLoadMoreConversationGroupMatches = {},
                        onRetryConversationGroupMatches = { tid -> retriedThreadIds += tid },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Group 10: initial error banner with assertive live region isolated from Retry button
        val assertiveMatcher = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive)
        composeRule.onNodeWithTag("offline_search_group_error_10").assertIsDisplayed()
        composeRule
            .onNodeWithTag("offline_search_group_error_text_10")
            .assertIsDisplayed()
            .assert(assertiveMatcher)
        composeRule
            .onNodeWithText("Could not load matching messages for this conversation.")
            .assertIsDisplayed()
        val retry10Bounds =
            composeRule
                .onNodeWithTag("offline_search_group_retry_10")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
        assertTrue("Retry button height >= 48dp", retry10Bounds.height >= 48.dp)
        // Top-level search error banner is NOT shown
        composeRule.onNodeWithTag("offline_search_error_state").assertDoesNotExist()
        composeRule.onNodeWithTag("offline_search_group_retry_10").performClick()

        // Group 20: pagination error keeps prior match visible, shows pagination error, hides "Show more matches"
        composeRule
            .onNodeWithTag("offline_search_results")
            .performScrollToNode(hasTestTag("offline_search_group_error_20"))
        composeRule.onNodeWithTag("offline_search_result_201").assertIsDisplayed()
        composeRule.onNodeWithTag("offline_search_group_error_20").assertIsDisplayed()
        composeRule
            .onNodeWithTag("offline_search_group_error_text_20")
            .assertIsDisplayed()
            .assert(assertiveMatcher)
        composeRule
            .onNodeWithText("Could not load more matching messages for this conversation.")
            .assertIsDisplayed()
        composeRule.onNodeWithTag("offline_search_group_load_more_20").assertDoesNotExist()

        // Capture verification screenshot at 1.0x font scale
        saveViewScreenshot(checkNotNull(hostView), "/tmp/wave_n721_expanded_group_error_1x.png")

        // Tap Group 20 Retry button and verify both independent thread IDs were dispatched
        composeRule.onNodeWithTag("offline_search_group_retry_20").performClick()
        assertEquals(listOf(10L, 20L), retriedThreadIds)
    }

    @Test
    @Suppress("LongMethod")
    fun composeUi_largeFontScale_stacksRetryButtonBelowBannerTextWithoutClippingOrOverlap() {
        val group =
            ConversationSearchGroup(
                threadId = 10L,
                representative = sampleRecord(101L, 10L, "Acme Billing", "Your monthly invoice is ready for review"),
                matchCount = 3,
                representativeCategory = SmsCategory.TRANSACTIONS,
            )
        var hostView: View? = null
        composeRule.setContent {
            hostView = LocalView.current
            CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 1.3f)) {
                MySmsTheme {
                    Box(modifier = Modifier.size(width = 360.dp, height = 800.dp)) {
                        OfflineSearchTab(
                            results = emptyList(),
                            conversationGroups = listOf(group),
                            expandedThreadIds = setOf(10L),
                            expandedThreadStates =
                                mapOf(
                                    10L to
                                        ConversationGroupExpansionState(
                                            isLoading = false,
                                            errorMessage = OfflineSearchViewModel.GROUP_LOAD_ERROR_MESSAGE,
                                            errorMessageRes = R.string.offline_search_group_load_error,
                                        ),
                                ),
                            query = "invoice",
                            filters = SearchFilterCriteria(resultGrouping = SearchResultGrouping.CONVERSATIONS),
                            onQueryChange = {},
                            onOpenConversation = {},
                            onSetResultGrouping = {},
                            onToggleSortOrder = {},
                            onToggleConversationGroupExpanded = {},
                            onLoadMoreConversationGroupMatches = {},
                            onRetryConversationGroupMatches = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val textBounds =
            composeRule
                .onNodeWithTag("offline_search_group_error_text_10")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
        val retryBounds =
            composeRule
                .onNodeWithTag("offline_search_group_retry_10")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()

        assertTrue("Retry button height >= 48dp at 1.3x font scale", retryBounds.height >= 48.dp)
        assertTrue(
            "Retry button stacks below banner text without overlap (retry.top=${retryBounds.top}, text.bottom=${textBounds.bottom})",
            retryBounds.top >= textBounds.bottom,
        )
        assertTrue(
            "Retry button right <= 360dp (no horizontal clipping, right=${retryBounds.right})",
            retryBounds.right <= 360.dp,
        )

        saveViewScreenshot(checkNotNull(hostView), "/tmp/wave_n721_expanded_group_error_1_3x.png")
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
