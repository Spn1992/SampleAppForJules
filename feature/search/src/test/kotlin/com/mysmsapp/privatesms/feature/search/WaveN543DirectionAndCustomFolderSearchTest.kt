package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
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
import com.mysmsapp.privatesms.core.database.CustomFolderEntity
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
class WaveN543DirectionAndCustomFolderSearchTest {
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
    fun repository_filtersByDirectionAndCustomFolderAcrossBoundedStarredAndUnboundedPaths() =
        runTest {
            val sentWorkId = seedMessage(1L, "Work invoice sent", isOutbound = true, customFolderName = "Work", starred = true)
            val receivedWorkId = seedMessage(2L, "Work invoice received", isOutbound = false, customFolderName = "Work", starred = true)
            val sentPersonalId = seedMessage(3L, "Personal note sent", isOutbound = true, customFolderName = "Personal")
            val legacyUnknownId = seedMessage(4L, "Legacy invoice", isOutbound = null, customFolderName = "Work")
            // Vault and Trash rows must never surface
            seedMessage(
                5L,
                "Vault work invoice",
                isOutbound = true,
                customFolderName = "Work",
                storageState = MessageStorageState.VAULT_OWNED,
                starred = true,
            )
            seedMessage(
                6L,
                "Trash work invoice",
                isOutbound = false,
                customFolderName = "Work",
                storageState = MessageStorageState.TRASH_OWNED,
                starred = true,
            )

            val boundedRepo =
                MessageSearchRepository(
                    dao = db.vaultTrashDao(),
                    boundedQueryDao = db.boundedMessageQueryDao(),
                    recentSearchQueryDao = db.recentSearchQueryDao(),
                    classificationAuditDao = db.classificationAuditDao(),
                    starredMessageDao = db.starredMessageDao(),
                    activeSimProvider = EmptyActiveSimProvider,
                )
            val unboundedRepo = MessageSearchRepository(db.vaultTrashDao())

            val sentCriteria = SearchFilterCriteria(directionFilter = SearchDirectionFilter.SENT)
            assertEquals(
                setOf(sentWorkId, sentPersonalId),
                boundedRepo
                    .searchFilteredInboxMessagesWithMetadata("", sentCriteria)
                    .records
                    .map { it.messageMetaId }
                    .toSet(),
            )
            assertEquals(
                setOf(sentWorkId, sentPersonalId),
                unboundedRepo
                    .searchFilteredInboxMessagesWithMetadata("", sentCriteria)
                    .records
                    .map { it.messageMetaId }
                    .toSet(),
            )

            val receivedCriteria = SearchFilterCriteria(directionFilter = SearchDirectionFilter.RECEIVED)
            assertEquals(
                setOf(receivedWorkId),
                boundedRepo
                    .searchFilteredInboxMessagesWithMetadata("", receivedCriteria)
                    .records
                    .map { it.messageMetaId }
                    .toSet(),
            )
            assertEquals(
                setOf(receivedWorkId),
                unboundedRepo
                    .searchFilteredInboxMessagesWithMetadata("", receivedCriteria)
                    .records
                    .map { it.messageMetaId }
                    .toSet(),
            )

            val folderCriteria = SearchFilterCriteria(customFolderName = "work")
            assertEquals(
                setOf(sentWorkId, receivedWorkId, legacyUnknownId),
                boundedRepo
                    .searchFilteredInboxMessagesWithMetadata("", folderCriteria)
                    .records
                    .map { it.messageMetaId }
                    .toSet(),
            )

            val starredSentWorkCriteria =
                SearchFilterCriteria(
                    directionFilter = SearchDirectionFilter.SENT,
                    customFolderName = "WORK",
                    starredOnly = true,
                )
            assertEquals(
                listOf(sentWorkId),
                boundedRepo.searchFilteredInboxMessagesWithMetadata("", starredSentWorkCriteria).records.map { it.messageMetaId },
            )
        }

    @Test
    fun savedSearchStore_roundTripsDirectionAndCustomFolderAndDecodesLegacyPresetsSafely() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val store = SearchPreferencesAndSavedSearchStore(db.appMetadataDao(), context.resources)
            val filters =
                SearchFilterCriteria(
                    directionFilter = SearchDirectionFilter.SENT,
                    customFolderName = "Receipts",
                )
            assertEquals(2, filters.activeFilterCount)

            val saved = checkNotNull(store.saveSearch(name = "Sent Receipts", query = "invoice", filters = filters))
            val reloaded = store.getSavedSearches().first { it.id == saved.id }
            assertEquals(SearchDirectionFilter.SENT, reloaded.filters.directionFilter)
            assertEquals("Receipts", reloaded.filters.customFolderName)

            // Legacy saved-search JSON without directionFilter or customFolderName keys
            val now = 1_796_000_000_000L
            val legacyJson =
                """
                [
                  {
                    "id": "legacy-1",
                    "name": "Legacy preset",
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
            assertEquals("legacy-1", decodedLegacy.id)
            assertEquals(SearchDirectionFilter.ANY, decodedLegacy.filters.directionFilter)
            assertNull(decodedLegacy.filters.customFolderName)
        }

    @Test
    fun viewModel_observesCustomFoldersAndUpdatesDirectionAndFolderFilters() {
        val unconfined = UnconfinedTestDispatcher()
        Dispatchers.setMain(unconfined)
        try {
            runTest(unconfined) {
                val now = 1_796_000_000_000L
                db.customFolderDao().upsertFolder(
                    CustomFolderEntity(
                        folderId = "f-work",
                        displayName = "Work",
                        normalizedName = "work",
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                )
                db.customFolderDao().upsertFolder(
                    CustomFolderEntity(
                        folderId = "f-bills",
                        displayName = "Bills",
                        normalizedName = "bills",
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                )
                val repo =
                    MessageSearchRepository(
                        dao = db.vaultTrashDao(),
                        boundedQueryDao = db.boundedMessageQueryDao(),
                        recentSearchQueryDao = db.recentSearchQueryDao(),
                        classificationAuditDao = db.classificationAuditDao(),
                        activeSimProvider = EmptyActiveSimProvider,
                    )
                val viewModel =
                    OfflineSearchViewModel(
                        repository = repo,
                        activeSimProvider = EmptyActiveSimProvider,
                        ioDispatcher = unconfined,
                        debounceMillis = 0L,
                        customFolderDao = db.customFolderDao(),
                    )
                advanceUntilIdle()

                assertEquals(listOf("Bills", "Work"), viewModel.uiState.value.availableCustomFolders)

                viewModel.setDirectionFilter(SearchDirectionFilter.RECEIVED)
                viewModel.setCustomFolderFilter("Work")
                advanceUntilIdle()

                assertEquals(SearchDirectionFilter.RECEIVED, viewModel.uiState.value.filters.directionFilter)
                assertEquals("Work", viewModel.uiState.value.filters.customFolderName)
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun filterSheet_rendersDirectionAndCustomFolderSectionsAndHidesCustomFoldersWhenEmpty() {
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
                    onSetDirectionFilter = { filters = filters.copy(directionFilter = it) },
                    onSetCustomFolderFilter = { filters = filters.copy(customFolderName = it) },
                )
            }
        }

        // Open sheet with no custom folders: Direction section visible, unified destination shows Any & built-in categories only
        composeRule.onNodeWithTag("search_filters_trigger").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_filter_destination_group").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("search_filter_destination_any").assertIsSelected()
        composeRule.onNodeWithTag("search_filter_custom_folder_work").assertDoesNotExist()
        composeRule.onNodeWithTag("search_filter_direction_group").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("search_filter_direction_any").assertIsSelected()

        // Select Sent direction
        composeRule.onNodeWithTag("search_filter_direction_sent").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(SearchDirectionFilter.SENT, filters.directionFilter)

        // Add custom folders dynamically: Custom folder chips appear inside the unified destination section
        folders = listOf("Bills", "Work")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_filter_destination_section").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("search_filter_custom_folder_work").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals("Work", filters.customFolderName)

        // Close sheet and verify active summary chips appear and clear their filters on tap
        composeRule.onNodeWithTag("search_sheet_done_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_active_filter_direction").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(SearchDirectionFilter.ANY, filters.directionFilter)

        composeRule.onNodeWithTag("search_active_filter_custom_folder").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertNull(filters.customFolderName)
    }

    @Test
    fun deletedCustomFolder_showsFolderNoLongerExistsEmptyStateWithClearFiltersAction() {
        var cleared = false
        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = emptyList(),
                    query = "",
                    onQueryChange = {},
                    onOpenConversation = {},
                    filters = SearchFilterCriteria(customFolderName = "OldProject"),
                    availableCustomFolders = listOf("Work"),
                    onClearFilters = { cleared = true },
                )
            }
        }

        composeRule.onNodeWithTag("offline_search_empty_results").assertIsDisplayed()
        composeRule.onNodeWithText("Folder no longer exists").assertIsDisplayed()
        composeRule.onNodeWithTag("offline_search_empty_clear_filters").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(cleared)
    }

    @Suppress("LongMethod", "LongParameterList")
    private suspend fun seedMessage(
        providerId: Long,
        body: String,
        isOutbound: Boolean?,
        customFolderName: String?,
        storageState: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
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
                    storageState = storageState,
                    timestampMillis = now + providerId * 1_000L,
                    isRead = true,
                    displayTitle = "Contact $providerId",
                    previewSummary = body,
                    isOutbound = isOutbound,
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
        if (customFolderName != null) {
            db.classificationAuditDao().upsertAll(
                listOf(
                    ClassificationAuditEntity(
                        messageId = "sms:$providerId",
                        category = SmsCategory.PERSONAL.name,
                        customFolderName = customFolderName,
                        labelsCsv = "",
                        transactionScore = 0.0,
                        promotionScore = 0.0,
                        confidence = 1.0,
                        traiSuffix = "",
                        traiPriorWeight = 0.0,
                        winningRuleId = "custom",
                        rulePackVersion = "v1",
                        normalizedTemplateHash = "hash-$providerId",
                        phishingFlagged = false,
                        passbookEligible = false,
                        visibleInAllMessages = true,
                        evaluatedAtEpochMs = now,
                    ),
                ),
            )
        }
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
