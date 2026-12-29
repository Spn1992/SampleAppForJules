package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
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
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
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
class WaveN1041ArchiveSearchFilterTest {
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
    @Suppress("LongMethod")
    fun repository_filtersByArchiveScopeAcrossBoundedGroupedStarredCustomFolderAndUnboundedPaths() =
        runTest {
            val activeId =
                seedMessage(
                    id = 1L,
                    threadId = 10L,
                    address = "+15551110001",
                    body = "Invoice active thread",
                    customFolderName = "Receipts",
                    starred = true,
                )
            val archivedByThreadKeyId =
                seedMessage(
                    id = 2L,
                    threadId = 20L,
                    address = "+15552220002",
                    body = "Invoice archived thread key",
                    customFolderName = "Receipts",
                    starred = true,
                )
            val archivedByLegacySenderKeyId =
                seedMessage(
                    id = 3L,
                    threadId = 30L,
                    address = "+1-555-333-0003",
                    body = "Invoice archived legacy sender",
                    customFolderName = "Receipts",
                    starred = true,
                )
            // Vault and Trash rows must never surface in any archive scope
            seedMessage(
                id = 4L,
                threadId = 40L,
                address = "+15554440004",
                body = "Invoice vault hidden",
                storageState = MessageStorageState.VAULT_OWNED,
                customFolderName = "Receipts",
                starred = true,
            )
            seedMessage(
                id = 5L,
                threadId = 50L,
                address = "+15555550005",
                body = "Invoice trash hidden",
                storageState = MessageStorageState.TRASH_OWNED,
                customFolderName = "Receipts",
                starred = true,
            )

            db.threadTriageStateDao().upsert(
                ThreadTriageStateEntity(
                    threadKey = "thread:20",
                    isArchived = true,
                    updatedAtMillis = 1_796_000_000_000L,
                ),
            )
            db.threadTriageStateDao().upsert(
                ThreadTriageStateEntity(
                    threadKey = "sender:5553330003",
                    isArchived = true,
                    updatedAtMillis = 1_796_000_000_000L,
                ),
            )
            db.threadTriageStateDao().upsert(
                ThreadTriageStateEntity(
                    threadKey = "thread:40",
                    isArchived = true,
                    updatedAtMillis = 1_796_000_000_000L,
                ),
            )

            val boundedRepo =
                MessageSearchRepository(
                    dao = db.vaultTrashDao(),
                    database = db,
                )
            val unboundedRepo =
                MessageSearchRepository(
                    dao = db.vaultTrashDao(),
                    boundedQueryDao = null,
                    threadTriageStateDao = db.threadTriageStateDao(),
                    database = null,
                )

            // ALL scope: includes active + both archived threads, marks archivedMetaIds
            val allResult =
                boundedRepo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "invoice",
                    filters = SearchFilterCriteria(archiveFilter = SearchArchiveFilter.ALL),
                )
            assertEquals(
                setOf(activeId, archivedByThreadKeyId, archivedByLegacySenderKeyId),
                allResult.records.map { it.messageMetaId }.toSet(),
            )
            assertEquals(
                setOf(archivedByThreadKeyId, archivedByLegacySenderKeyId),
                allResult.archivedMetaIds,
            )

            // ACTIVE_ONLY scope: excludes both archived threads across bounded and unbounded paths
            val activeCriteria = SearchFilterCriteria(archiveFilter = SearchArchiveFilter.ACTIVE_ONLY)
            val boundedActive = boundedRepo.searchFilteredInboxMessagesWithMetadata("invoice", activeCriteria)
            val unboundedActive = unboundedRepo.searchFilteredInboxMessagesWithMetadata("invoice", activeCriteria)
            assertEquals(listOf(activeId), boundedActive.records.map { it.messageMetaId })
            assertTrue(boundedActive.archivedMetaIds.isEmpty())
            assertEquals(listOf(activeId), unboundedActive.records.map { it.messageMetaId })

            // ARCHIVED_ONLY scope: returns only the two archived threads (including legacy sender key)
            val archivedCriteria = SearchFilterCriteria(archiveFilter = SearchArchiveFilter.ARCHIVED_ONLY)
            val boundedArchived = boundedRepo.searchFilteredInboxMessagesWithMetadata("invoice", archivedCriteria)
            val unboundedArchived = unboundedRepo.searchFilteredInboxMessagesWithMetadata("invoice", archivedCriteria)
            assertEquals(
                setOf(archivedByThreadKeyId, archivedByLegacySenderKeyId),
                boundedArchived.records.map { it.messageMetaId }.toSet(),
            )
            assertEquals(
                setOf(archivedByThreadKeyId, archivedByLegacySenderKeyId),
                boundedArchived.archivedMetaIds,
            )
            assertEquals(
                setOf(archivedByThreadKeyId, archivedByLegacySenderKeyId),
                unboundedArchived.records.map { it.messageMetaId }.toSet(),
            )

            // Conversation grouping mode propagates isArchived accurately
            val groupedAll =
                boundedRepo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "invoice",
                    filters =
                        SearchFilterCriteria(
                            archiveFilter = SearchArchiveFilter.ALL,
                            resultGrouping = SearchResultGrouping.CONVERSATIONS,
                        ),
                )
            val groupByThread = groupedAll.conversationGroups.associateBy { it.threadId }
            assertFalse(groupByThread.getValue(10L).isArchived)
            assertTrue(groupByThread.getValue(20L).isArchived)
            assertTrue(groupByThread.getValue(30L).isArchived)

            // Starred and Custom Folder fast paths honor archiveFilter
            val starredArchived =
                boundedRepo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters =
                        SearchFilterCriteria(
                            starredOnly = true,
                            archiveFilter = SearchArchiveFilter.ARCHIVED_ONLY,
                        ),
                )
            assertEquals(
                setOf(archivedByThreadKeyId, archivedByLegacySenderKeyId),
                starredArchived.records.map { it.messageMetaId }.toSet(),
            )

            val folderActive =
                boundedRepo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters =
                        SearchFilterCriteria(
                            customFolderName = "Receipts",
                            archiveFilter = SearchArchiveFilter.ACTIVE_ONLY,
                        ),
                )
            assertEquals(listOf(activeId), folderActive.records.map { it.messageMetaId })
        }

    @Test
    fun repository_emitsInvalidationWhenThreadTriageStateChanges() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val activeId =
                    seedMessage(
                        id = 11L,
                        threadId = 99L,
                        address = "+15559990099",
                        body = "Invoice live archive refresh",
                    )
                val repo = MessageSearchRepository(dao = db.vaultTrashDao(), database = db)
                val vm =
                    OfflineSearchViewModel(
                        repository = repo,
                        ioDispatcher = dispatcher,
                        debounceMillis = 0L,
                        invalidationDebounceMillis = 50L,
                    )

                vm.onQueryChange("Invoice")
                vm.setArchiveFilter(SearchArchiveFilter.ACTIVE_ONLY)
                advanceUntilIdle()
                assertEquals(
                    listOf(activeId),
                    vm.uiState.value.results
                        .map { it.messageMetaId },
                )

                db.threadTriageStateDao().upsert(
                    ThreadTriageStateEntity(
                        threadKey = "thread:99",
                        isArchived = true,
                        updatedAtMillis = 1_796_000_000_000L,
                    ),
                )
                advanceTimeBy(60L)
                advanceUntilIdle()
                assertTrue(
                    vm.uiState.value.results
                        .isEmpty(),
                )

                vm.setArchiveFilter(SearchArchiveFilter.ARCHIVED_ONLY)
                advanceUntilIdle()
                assertEquals(
                    listOf(activeId),
                    vm.uiState.value.results
                        .map { it.messageMetaId },
                )
                assertTrue(activeId in vm.uiState.value.archivedMetaIds)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun savedSearchStore_roundTripsArchiveFilterAndDefaultsLegacyPresetsToAll() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val store = SearchPreferencesAndSavedSearchStore(db.appMetadataDao(), context.resources)

            assertEquals(0, SearchFilterCriteria(archiveFilter = SearchArchiveFilter.ALL).activeFilterCount)
            assertEquals(1, SearchFilterCriteria(archiveFilter = SearchArchiveFilter.ACTIVE_ONLY).activeFilterCount)
            assertEquals(1, SearchFilterCriteria(archiveFilter = SearchArchiveFilter.ARCHIVED_ONLY).activeFilterCount)

            val archivedFilters = SearchFilterCriteria(archiveFilter = SearchArchiveFilter.ARCHIVED_ONLY)
            val saved = checkNotNull(store.saveSearch(name = "Archived bills", query = "bill", filters = archivedFilters))
            val reloaded = store.getSavedSearches().first { it.id == saved.id }
            assertEquals(SearchArchiveFilter.ARCHIVED_ONLY, reloaded.filters.archiveFilter)
            assertTrue(
                formatSavedSearchSubtitle(context.resources, reloaded).contains("Archived", ignoreCase = true),
            )

            // Legacy saved search JSON without archiveFilter defaults safely to ALL
            val now = 1_796_000_000_000L
            val legacyJson =
                """
                [
                  {
                    "id": "legacy-archive-1",
                    "name": "Legacy bank",
                    "query": "bank",
                    "createdAtEpochMillis": 1796000000000,
                    "category": "TRANSACTIONS",
                    "dateRange": "ALL_TIME",
                    "simFilter": "ALL",
                    "mediaFilter": "ALL",
                    "senderTypeFilter": "ALL",
                    "unreadOnly": false,
                    "starredOnly": false,
                    "attachmentsOnly": false,
                    "imagesOnly": false,
                    "draftsOnly": false,
                    "linksOnly": false,
                    "amountOnly": false,
                    "contactFilter": ""
                  }
                ]
                """.trimIndent()
            db.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = SearchPreferencesAndSavedSearchStore.KEY_SAVED_SEARCHES,
                    metadataValue = legacyJson,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )
            val decodedLegacy = store.getSavedSearches().single()
            assertEquals(SearchArchiveFilter.ALL, decodedLegacy.filters.archiveFilter)
        }

    @Test
    fun ui_filterSheetArchiveChips_andResultAndGroupArchivedBadges() {
        val activeRecord = sampleRecord(101L, 10L, "+15551110001", "Active Sender", "Invoice active thread", 1_796_000_100_000L)
        val archivedRecord = sampleRecord(102L, 20L, "+15552220002", "Archived Sender", "Invoice archived thread", 1_796_000_200_000L)
        val groups =
            listOf(
                ConversationSearchGroup(threadId = 10L, representative = activeRecord, matchCount = 1, isArchived = false),
                ConversationSearchGroup(threadId = 20L, representative = archivedRecord, matchCount = 2, isArchived = true),
            )

        var filters by mutableStateOf(SearchFilterCriteria())
        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = listOf(activeRecord, archivedRecord),
                    conversationGroups = groups,
                    archivedMetaIds = setOf(archivedRecord.messageMetaId),
                    query = "invoice",
                    onQueryChange = {},
                    onOpenConversation = {},
                    filters = filters,
                    onSetArchiveFilter = { next -> filters = filters.copy(archiveFilter = next) },
                    onSetResultGrouping = { next -> filters = filters.copy(resultGrouping = next) },
                    onClearFilters = { filters = SearchFilterCriteria() },
                )
            }
        }

        // Archived badge renders only on archived message result card
        composeRule.onNodeWithTag("offline_search_result_archived_102", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onAllNodesWithTag("offline_search_result_archived_101", useUnmergedTree = true).assertCountEquals(0)

        // Open Filters sheet and verify tri-state archive chips
        composeRule.onNodeWithTag("search_filters_trigger").performClick()
        composeRule
            .onNodeWithTag("search_filter_archive_all")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsSelected()
        composeRule.onNodeWithTag("search_filter_archive_active").assertIsDisplayed()
        composeRule.onNodeWithTag("search_filter_archive_archived").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("search_sheet_done_button").performScrollTo().performClick()

        assertEquals(SearchArchiveFilter.ARCHIVED_ONLY, filters.archiveFilter)
        composeRule.onNodeWithTag("search_active_filter_archive").assertIsDisplayed()

        // Switch to Conversations mode and verify group archived badge
        composeRule.onNodeWithTag("offline_search_grouping_conversations").performClick()
        composeRule.onNodeWithTag("offline_search_group_archived_20").assertIsDisplayed()
        composeRule.onAllNodesWithTag("offline_search_group_archived_10").assertCountEquals(0)
    }

    @Suppress("LongParameterList")
    private fun sampleRecord(
        metaId: Long,
        threadId: Long,
        address: String,
        displayTitle: String,
        previewSummary: String,
        timestampMillis: Long,
    ): MessageMetaRecord =
        MessageMetaRecord(
            messageMetaId = metaId,
            protocol = MessageProtocol.SMS,
            providerMessageId = metaId,
            threadId = threadId,
            address = address,
            displayTitle = displayTitle,
            previewSummary = previewSummary,
            timestampMillis = timestampMillis,
            storageState = MessageStorageState.PROVIDER_BACKED,
            originBeforeTrash = null,
            isRead = true,
            attachmentCount = 0,
            mmsPhotoCount = 0,
            trashedAtMillis = null,
            purgeEligibleAtMillis = null,
        )

    @Suppress("LongParameterList")
    private suspend fun seedMessage(
        id: Long,
        threadId: Long,
        address: String,
        body: String,
        storageState: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
        customFolderName: String? = null,
        starred: Boolean = false,
    ): Long {
        val now = 1_796_000_000_000L + id * 1_000L
        val insertedId =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = threadId,
                    address = address,
                    protocol = MessageProtocol.SMS,
                    providerMessageId = id,
                    storageState = storageState,
                    timestampMillis = now,
                    isRead = true,
                    displayTitle = address,
                    previewSummary = body,
                    isOutbound = false,
                    createdAtMillis = now,
                    updatedAtMillis = now,
                ),
            )
        db.vaultTrashDao().upsertFtsEntry(
            MessageSearchFtsEntity(
                rowId = insertedId,
                senderAddress = address,
                displayTitle = address,
                searchableBody = body,
            ),
        )
        db.classificationAuditDao().upsertAll(
            listOf(
                ClassificationAuditEntity(
                    messageId = "sms:$id",
                    category = SmsCategory.PERSONAL.name,
                    customFolderName = customFolderName,
                    labelsCsv = "",
                    transactionScore = 0.0,
                    promotionScore = 0.0,
                    confidence = 0.9,
                    traiSuffix = "",
                    traiPriorWeight = 0.0,
                    winningRuleId = "test",
                    rulePackVersion = "1",
                    normalizedTemplateHash = "hash-$id",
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
                    messageId = "sms:$id",
                    starredAtEpochMillis = now,
                ),
            )
        }
        return insertedId
    }
}
