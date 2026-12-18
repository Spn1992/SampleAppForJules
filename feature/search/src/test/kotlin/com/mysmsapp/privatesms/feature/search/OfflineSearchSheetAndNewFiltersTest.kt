package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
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
import java.time.LocalDate
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class OfflineSearchSheetAndNewFiltersTest {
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
    val composeRule = createComposeRule()

    private lateinit var db: PrivateSmsDatabase

    private class FakeContactsResolver(
        private val permissionGranted: Boolean,
        private val savedNumbers: Set<String> = emptySet(),
    ) : ContactsResolver {
        override fun hasReadContactsPermission(): Boolean = permissionGranted

        override fun lookupByPhoneNumber(address: String): ContactSummary? {
            if (!permissionGranted) return null
            return if (address.trim() in savedNumbers) {
                ContactSummary(
                    lookupKey = "k-$address",
                    displayName = "Saved Contact",
                    phoneNumber = address,
                )
            } else {
                null
            }
        }

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> = emptyList()

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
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
    fun repository_videosFilterMatchesProviderBackedMmsVideosOnlyAndExcludesVaultAndTrash() =
        runTest {
            val expectedIds = seedVideoCorpus()
            val boundedRepo = createBoundedRepository(FakeContactsResolver(permissionGranted = true))
            val unboundedRepo = MessageSearchRepository(db.vaultTrashDao())
            val videoCriteria = SearchFilterCriteria(mediaFilter = SearchMediaFilter.VIDEOS)

            val boundedIds =
                boundedRepo
                    .searchFilteredInboxMessages(rawQuery = "", filters = videoCriteria)
                    .map { it.messageMetaId }
                    .toSet()
            val unboundedIds =
                unboundedRepo
                    .searchFilteredInboxMessages(rawQuery = "", filters = videoCriteria)
                    .map { it.messageMetaId }
                    .toSet()

            assertEquals(expectedIds, boundedIds)
            assertEquals(expectedIds, unboundedIds)
        }

    private suspend fun seedVideoCorpus(): Set<Long> {
        val videoMmsId =
            insertMessage(1L, "+15550001001", "MMS video", protocol = MessageProtocol.MMS, attachmentCount = 1)
        val mp4MmsId =
            insertMessage(2L, "+15550001002", "Attached trip_clip.mp4", protocol = MessageProtocol.MMS, attachmentCount = 1)
        insertMessage(3L, "+15550001003", "Did you watch the MMS video?", protocol = MessageProtocol.SMS)
        insertMessage(
            4L,
            "+15550001004",
            "MMS photo",
            protocol = MessageProtocol.MMS,
            attachmentCount = 1,
            mmsPhotoCount = 1,
        )
        insertMessage(
            5L,
            "+15550001005",
            "MMS video",
            protocol = MessageProtocol.MMS,
            attachmentCount = 1,
            storageState = MessageStorageState.VAULT_OWNED,
        )
        insertMessage(
            6L,
            "+15550001006",
            "MMS video",
            protocol = MessageProtocol.MMS,
            attachmentCount = 1,
            storageState = MessageStorageState.TRASH_OWNED,
        )
        return setOf(videoMmsId, mp4MmsId)
    }

    @Test
    fun repository_senderTypeFilterResolvesKnownAndUnknownWhenGranted_andDegradesSafelyWhenDenied() =
        runTest {
            val savedId = insertMessage(11L, "+15551234567", "See you at dinner")
            val unknownId = insertMessage(12L, "+15559876543", "Your parcel is out for delivery")
            insertMessage(13L, "+15551234567", "Private vault note", storageState = MessageStorageState.VAULT_OWNED)
            insertMessage(14L, "+15559876543", "Deleted unknown note", storageState = MessageStorageState.TRASH_OWNED)

            val grantedRepo =
                createBoundedRepository(
                    FakeContactsResolver(permissionGranted = true, savedNumbers = setOf("+15551234567")),
                )
            val knownIds =
                grantedRepo
                    .searchFilteredInboxMessages("", SearchFilterCriteria(senderTypeFilter = SearchSenderTypeFilter.KNOWN))
                    .map { it.messageMetaId }
            val unknownIds =
                grantedRepo
                    .searchFilteredInboxMessages("", SearchFilterCriteria(senderTypeFilter = SearchSenderTypeFilter.UNKNOWN))
                    .map { it.messageMetaId }
            assertEquals(listOf(savedId), knownIds)
            assertEquals(listOf(unknownId), unknownIds)

            val deniedRepo = createBoundedRepository(FakeContactsResolver(permissionGranted = false))
            assertTrue(
                deniedRepo
                    .searchFilteredInboxMessages("", SearchFilterCriteria(senderTypeFilter = SearchSenderTypeFilter.KNOWN))
                    .isEmpty(),
            )
            assertTrue(
                deniedRepo
                    .searchFilteredInboxMessages("", SearchFilterCriteria(senderTypeFilter = SearchSenderTypeFilter.UNKNOWN))
                    .isEmpty(),
            )
        }

    @Test
    fun repository_customDateBoundsFilterAndNormalizeInvertedRange_excludingVaultAndTrash() =
        runTest {
            val jan10 = epochMillis(2026, 1, 10)
            val jan15 = epochMillis(2026, 1, 15)
            val jan20 = epochMillis(2026, 1, 20)
            val jan25 = epochMillis(2026, 1, 25)

            insertMessage(providerId = 21L, address = "+15550002001", body = "Early", timestampMillis = jan10)
            val midId =
                insertMessage(providerId = 22L, address = "+15550002002", body = "In range", timestampMillis = jan15)
            val endId =
                insertMessage(providerId = 23L, address = "+15550002003", body = "Edge", timestampMillis = jan20)
            insertMessage(providerId = 24L, address = "+15550002004", body = "Late", timestampMillis = jan25)
            insertMessage(
                providerId = 25L,
                address = "+15550002005",
                body = "Vault in range",
                timestampMillis = jan15,
                storageState = MessageStorageState.VAULT_OWNED,
            )
            insertMessage(
                providerId = 26L,
                address = "+15550002006",
                body = "Trash in range",
                timestampMillis = jan15,
                storageState = MessageStorageState.TRASH_OWNED,
            )

            val repo = createBoundedRepository(FakeContactsResolver(permissionGranted = true))
            // Inverted bounds (jan20 .. jan15) must normalize to (jan15 .. jan20)
            val results =
                repo.searchFilteredInboxMessages(
                    rawQuery = "",
                    filters =
                        SearchFilterCriteria(
                            customStartMillis = jan20,
                            customEndMillis = jan15,
                        ),
                )
            assertEquals(setOf(midId, endId), results.map { it.messageMetaId }.toSet())
        }

    @Test
    fun viewModel_directSettersUpdateStateAndNormalizeCustomDateBounds() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val dualSimProvider =
                    object : ActiveSimProvider {
                        override fun hasReadPhoneStatePermission(): Boolean = true

                        override fun getActiveSims(): List<ActiveSimSlot> =
                            listOf(
                                ActiveSimSlot(1, 0, "Jio", "SIM 1"),
                                ActiveSimSlot(2, 1, "Airtel", "SIM 2"),
                            )

                        override fun getDefaultSmsSubscriptionId(): Int = 1
                    }
                val contacts = FakeContactsResolver(permissionGranted = true)
                val repo = createBoundedRepository(contacts, dualSimProvider)
                val vm =
                    OfflineSearchViewModel(
                        repository = repo,
                        activeSimProvider = dualSimProvider,
                        ioDispatcher = dispatcher,
                        debounceMillis = 0L,
                        contactsResolver = contacts,
                    )
                advanceUntilIdle()

                assertTrue(vm.uiState.value.isContactsPermissionGranted)
                vm.setMediaFilter(SearchMediaFilter.VIDEOS)
                vm.setSenderTypeFilter(SearchSenderTypeFilter.KNOWN)
                vm.setSimFilter(SearchSimFilter.SIM_2)
                vm.setDateRange(SearchDateRange.LAST_30_DAYS)
                advanceUntilIdle()

                val afterPresets = vm.uiState.value.filters
                assertEquals(SearchMediaFilter.VIDEOS, afterPresets.mediaFilter)
                assertEquals(SearchSenderTypeFilter.KNOWN, afterPresets.senderTypeFilter)
                assertEquals(SearchSimFilter.SIM_2, afterPresets.simFilter)
                assertEquals(SearchDateRange.LAST_30_DAYS, afterPresets.dateRange)
                assertEquals(4, afterPresets.activeFilterCount)

                // Setting custom date bounds normalizes inverted values and clears preset dateRange
                vm.setCustomDateRange(startMillis = 2_000_000L, endMillis = 1_000_000L)
                advanceUntilIdle()
                val afterCustom = vm.uiState.value.filters
                assertEquals(SearchDateRange.ANY, afterCustom.dateRange)
                assertEquals(1_000_000L, afterCustom.customStartMillis)
                assertEquals(2_000_000L, afterCustom.customEndMillis)

                // Selecting a preset dateRange clears custom bounds
                vm.setDateRange(SearchDateRange.LAST_7_DAYS)
                advanceUntilIdle()
                assertNull(vm.uiState.value.filters.customStartMillis)
                assertNull(vm.uiState.value.filters.customEndMillis)

                vm.clearFilters()
                advanceUntilIdle()
                assertFalse(vm.uiState.value.filters.hasActiveFilters)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun offlineSearchTab_fallbackHostWithNullFilterCallbacksHidesFilterBarCompletely() {
        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = emptyList(),
                    query = "",
                    onQueryChange = {},
                    onOpenConversation = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("offline_search_input").assertIsDisplayed()
        composeRule.onNodeWithTag("offline_search_filters_row").assertDoesNotExist()
        composeRule.onNodeWithTag("search_filters_trigger").assertDoesNotExist()
    }

    @Test
    fun offlineSearchTab_filterSheetSupportsDirectSelectionPermissionGuidanceCustomDatesAndSummaryRemoval() {
        var selectedMedia = SearchMediaFilter.ANY
        var selectedSenderType = SearchSenderTypeFilter.ANY
        var selectedDateRange = SearchDateRange.ANY
        var selectedCustomRange: Pair<Long?, Long?>? = null
        var selectedSim = SearchSimFilter.ANY
        var removedCategory = false

        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = emptyList(),
                    query = "",
                    onQueryChange = {},
                    onOpenConversation = {},
                    isDualSimAvailable = true,
                    isContactsPermissionGranted = false,
                    filters = SearchFilterCriteria(category = SmsCategory.TRANSACTIONS),
                    onToggleCategoryFilter = { removedCategory = true },
                    onSetMediaFilter = { selectedMedia = it },
                    onSetSenderTypeFilter = { selectedSenderType = it },
                    onSetDateRange = { selectedDateRange = it },
                    onSetCustomDateRange = { start, end -> selectedCustomRange = start to end },
                    onSetSimFilter = { selectedSim = it },
                    onToggleStarredOnly = {},
                    onToggleUnreadOnly = {},
                    onToggleLinksOnly = {},
                    onToggleAmountOnly = {},
                    onContactFilterChange = {},
                    onClearFilters = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_filters_trigger").assertIsDisplayed()
        composeRule.onNodeWithText("Filters (1)").assertIsDisplayed()
        val categoryChip = composeRule.onNodeWithTag("search_active_filter_category")
        categoryChip.assertIsDisplayed().assertIsSelected().performClick()
        assertTrue(removedCategory)

        composeRule.onNodeWithTag("search_filters_trigger").performClick()
        composeRule.waitForIdle()
        interactWithFilterSheetControls()

        assertEquals(SearchMediaFilter.VIDEOS, selectedMedia)
        assertEquals(SearchSenderTypeFilter.KNOWN, selectedSenderType)
        assertEquals(SearchDateRange.LAST_90_DAYS, selectedDateRange)
        assertEquals(SearchSimFilter.SIM_2, selectedSim)
        assertNotNull(selectedCustomRange?.first)
        assertNotNull(selectedCustomRange?.second)

        composeRule.onNodeWithTag("search_sheet_done_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("offline_search_filters_sheet").assertDoesNotExist()
    }

    private fun interactWithFilterSheetControls() {
        composeRule.onNodeWithTag("offline_search_filters_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("search_filter_media_videos").performScrollTo().performClick()
        composeRule.onNodeWithTag("search_filter_sender_type_known").performScrollTo().performClick()
        composeRule.onNodeWithTag("search_sender_type_permission_guidance").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("search_filter_date_90d").performScrollTo().performClick()
        composeRule.onNodeWithTag("search_filter_sim_2").performScrollTo().performClick()
        composeRule.onNodeWithTag("search_custom_date_start_input").performScrollTo().performTextInput("2026-01-10")
        composeRule.onNodeWithTag("search_custom_date_end_input").performScrollTo().performTextInput("2026-01-20")
        composeRule.onNodeWithTag("search_custom_date_apply").performScrollTo().performClick()
        composeRule.waitForIdle()
    }

    private fun createBoundedRepository(
        contactsResolver: ContactsResolver,
        activeSimProvider: ActiveSimProvider = EmptyActiveSimProvider,
    ): MessageSearchRepository =
        MessageSearchRepository(
            dao = db.vaultTrashDao(),
            boundedQueryDao = db.boundedMessageQueryDao(),
            recentSearchQueryDao = db.recentSearchQueryDao(),
            classificationAuditDao = db.classificationAuditDao(),
            activeSimProvider = activeSimProvider,
            starredMessageDao = db.starredMessageDao(),
            contactsResolver = contactsResolver,
        )

    private fun epochMillis(
        year: Int,
        month: Int,
        day: Int,
    ): Long =
        LocalDate
            .of(year, month, day)
            .atStartOfDay(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()

    @Suppress("LongParameterList")
    private suspend fun insertMessage(
        providerId: Long,
        address: String,
        body: String,
        protocol: MessageProtocol = MessageProtocol.SMS,
        attachmentCount: Int = 0,
        mmsPhotoCount: Int = 0,
        timestampMillis: Long = 1_765_200_000_000L,
        storageState: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
    ): Long {
        val metaId =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = providerId,
                    address = address,
                    protocol = protocol,
                    providerMessageId = providerId,
                    storageState = storageState,
                    timestampMillis = timestampMillis,
                    isRead = true,
                    displayTitle = address,
                    previewSummary = body,
                    attachmentCount = attachmentCount,
                    mmsPhotoCount = mmsPhotoCount,
                    createdAtMillis = timestampMillis,
                    updatedAtMillis = timestampMillis,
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
        return metaId
    }
}
