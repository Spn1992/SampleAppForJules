package com.mysmsapp.privatesms.feature.search

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity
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
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

@Suppress("LargeClass")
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
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var db: PrivateSmsDatabase

    private class FakeContactsResolver(
        var permissionGranted: Boolean,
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
                    .searchFilteredInboxMessagesWithMetadata(rawQuery = "", filters = videoCriteria)
                    .records
                    .map { it.messageMetaId }
                    .toSet()
            val unboundedIds =
                unboundedRepo
                    .searchFilteredInboxMessagesWithMetadata(rawQuery = "", filters = videoCriteria)
                    .records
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
                    .searchFilteredInboxMessagesWithMetadata("", SearchFilterCriteria(senderTypeFilter = SearchSenderTypeFilter.KNOWN))
                    .records
                    .map { it.messageMetaId }
            val unknownIds =
                grantedRepo
                    .searchFilteredInboxMessagesWithMetadata("", SearchFilterCriteria(senderTypeFilter = SearchSenderTypeFilter.UNKNOWN))
                    .records
                    .map { it.messageMetaId }
            assertEquals(listOf(savedId), knownIds)
            assertEquals(listOf(unknownId), unknownIds)

            val deniedRepo = createBoundedRepository(FakeContactsResolver(permissionGranted = false))
            assertTrue(
                deniedRepo
                    .searchFilteredInboxMessagesWithMetadata("", SearchFilterCriteria(senderTypeFilter = SearchSenderTypeFilter.KNOWN))
                    .records
                    .isEmpty(),
            )
            assertTrue(
                deniedRepo
                    .searchFilteredInboxMessagesWithMetadata("", SearchFilterCriteria(senderTypeFilter = SearchSenderTypeFilter.UNKNOWN))
                    .records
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
                repo
                    .searchFilteredInboxMessagesWithMetadata(
                        rawQuery = "",
                        filters =
                            SearchFilterCriteria(
                                customStartMillis = jan20,
                                customEndMillis = jan15,
                            ),
                    ).records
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
        var selectedCustomRange by mutableStateOf<Pair<Long?, Long?>>(null to null)
        var selectedSim = SearchSimFilter.ANY
        var removedCategory = false
        var permissionClicks = 0

        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = emptyList(),
                    query = "",
                    onQueryChange = {},
                    onOpenConversation = {},
                    isDualSimAvailable = true,
                    isContactsPermissionGranted = false,
                    onRequestContactsPermission = { permissionClicks++ },
                    filters =
                        SearchFilterCriteria(
                            SmsCategory.TRANSACTIONS,
                            customStartMillis = selectedCustomRange.first,
                            customEndMillis = selectedCustomRange.second,
                        ),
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
        assertActiveFilterActionChipAndClick("search_active_filter_category")
        assertTrue(removedCategory)

        interactWithFilterSheetControls()

        assertEquals(SearchMediaFilter.VIDEOS, selectedMedia)
        assertEquals(SearchSenderTypeFilter.KNOWN, selectedSenderType)
        assertEquals(SearchDateRange.LAST_90_DAYS, selectedDateRange)
        assertEquals(SearchSimFilter.SIM_2, selectedSim)
        assertEquals(1, permissionClicks)
        assertNotNull(selectedCustomRange.first)
        assertNotNull(selectedCustomRange.second)
        composeRule.onNodeWithTag("search_active_filter_date").assertIsDisplayed()
    }

    private fun assertActiveFilterActionChipAndClick(testTag: String) {
        composeRule
            .onNodeWithTag(testTag)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ToggleableState))
            .performClick()
    }

    private fun interactWithFilterSheetControls() {
        composeRule.onNodeWithTag("search_filters_trigger").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("offline_search_filters_sheet").assertIsDisplayed()
        composeRule.onAllNodesWithText("Done").assertCountEquals(1)
        composeRule.onNodeWithTag("search_filter_media_videos").performScrollTo().performClick()
        composeRule.onNodeWithTag("search_filter_sender_type_known").performScrollTo().performClick()
        composeRule.onNodeWithTag("search_sender_type_permission_guidance").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("search_sender_type_grant_contacts_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("search_filter_date_90d").performScrollTo().performClick()
        composeRule.onNodeWithTag("search_filter_sim_2").performScrollTo().performClick()

        // Pick Start and End dates in a single shared CustomDateRangeDialog modal
        composeRule.onNodeWithTag("search_custom_date_range_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_custom_date_picker_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("search_custom_date_range_picker").assertIsDisplayed()
        composeRule.onAllNodes(hasText(" 10,", substring = true) and hasClickAction()).onFirst().performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodes(hasText(" 20,", substring = true) and hasClickAction()).onFirst().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_custom_date_picker_confirm").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_custom_date_picker_dialog").assertDoesNotExist()

        composeRule.onNodeWithTag("search_sheet_done_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("offline_search_filters_sheet").assertDoesNotExist()
    }

    @Test
    fun datePicker_clearDatesResetsBoundsAndTimezoneConversionPreservesCalendarDay() {
        val zone = ZoneId.of("America/Los_Angeles")
        val utcJan10Start = utcStartOfDayMillis(2026, 1, 10)
        val utcJan20Start = utcStartOfDayMillis(2026, 1, 20)
        val utcJan20End = utcStartOfDayMillis(2026, 1, 21) - 1L

        val (onlyStart, noEnd) = resolveAppliedCustomDateRange(utcJan10Start, null, zone)
        val localStart = checkNotNull(onlyStart)
        assertNull(noEnd)
        assertEquals(LocalDate.of(2026, 1, 10), Instant.ofEpochMilli(localStart).atZone(zone).toLocalDate())
        assertEquals(utcJan10Start, toUtcDatePickerInitialMillis(localStart, zone))

        val (noStart, onlyEnd) = resolveAppliedCustomDateRange(null, utcJan20End, zone)
        val localEnd = checkNotNull(onlyEnd)
        assertNull(noStart)
        assertEquals(LocalDate.of(2026, 1, 20), Instant.ofEpochMilli(localEnd).atZone(zone).toLocalDate())
        assertEquals(utcJan20Start, toUtcDatePickerInitialMillis(localEnd, zone))

        assertEquals(localStart to localEnd, resolveAppliedCustomDateRange(utcJan10Start, utcJan20End, zone))
        assertEquals(localStart to localEnd, resolveAppliedCustomDateRange(utcJan20Start, utcJan10Start, zone))
        assertEquals(null to null, resolveAppliedCustomDateRange(null, null, zone))

        // Positive-offset timezone also preserves calendar day on round-trip
        val tokyoZone = ZoneId.of("Asia/Tokyo")
        val (tokyoStart, tokyoEnd) = resolveAppliedCustomDateRange(utcJan10Start, utcJan20End, tokyoZone)
        assertEquals(
            LocalDate.of(2026, 1, 10),
            Instant.ofEpochMilli(checkNotNull(tokyoStart)).atZone(tokyoZone).toLocalDate(),
        )
        assertEquals(
            LocalDate.of(2026, 1, 20),
            Instant.ofEpochMilli(checkNotNull(tokyoEnd)).atZone(tokyoZone).toLocalDate(),
        )
        assertEquals(utcJan10Start, toUtcDatePickerInitialMillis(tokyoStart, tokyoZone))
        assertEquals(utcJan20Start, toUtcDatePickerInitialMillis(tokyoEnd, tokyoZone))

        // Locale-aware formatting does not emit raw ISO YYYY-MM-DD
        val formattedUs = formatLocalizedDate(localStart, zoneId = zone, locale = Locale.US)
        assertFalse("Expected locale date instead of ISO format, got: $formattedUs", formattedUs == "2026-01-10")
    }

    @Test
    fun datePicker_dialogAnyTimeAndSheetClearActionResetCustomBounds() {
        val zone = ZoneId.of("America/Los_Angeles")
        val (localStart, localEnd) =
            resolveAppliedCustomDateRange(
                appliedStartUtcMillis = utcStartOfDayMillis(2026, 1, 10),
                appliedEndUtcMillis = utcStartOfDayMillis(2026, 1, 21) - 1L,
                zoneId = zone,
            )

        var customBounds by mutableStateOf<Pair<Long?, Long?>>(localStart to localEnd)
        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = emptyList(),
                    query = "",
                    onQueryChange = {},
                    onOpenConversation = {},
                    filters =
                        SearchFilterCriteria(
                            customStartMillis = customBounds.first,
                            customEndMillis = customBounds.second,
                        ),
                    onSetCustomDateRange = { s, e -> customBounds = s to e },
                )
            }
        }
        composeRule.onNodeWithTag("search_filters_trigger").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_custom_date_range_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_custom_date_picker_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("search_custom_date_picker_all").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_custom_date_picker_dialog").assertDoesNotExist()
        assertNull(customBounds.first)
        assertNull(customBounds.second)

        customBounds = localStart to localEnd
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("search_custom_date_clear")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        assertNull(customBounds.first)
        assertNull(customBounds.second)
    }

    private fun utcStartOfDayMillis(
        year: Int,
        month: Int,
        day: Int,
    ): Long =
        LocalDate
            .of(year, month, day)
            .atStartOfDay(ZoneOffset.UTC)
            .toInstant()
            .toEpochMilli()

    @Test
    @Suppress("LongMethod")
    fun offlineSearchRoute_requestsContactsPermissionFallsBackToSettingsAndRefreshesOnResume() {
        val unconfined = UnconfinedTestDispatcher()
        Dispatchers.setMain(unconfined)
        try {
            val contacts = FakeContactsResolver(permissionGranted = false, savedNumbers = setOf("+15551234567"))
            runTest(unconfined) {
                insertMessage(51L, "+15551234567", "Dinner at 8pm")
                insertMessage(52L, "+15559876543", "Package arriving")
            }
            val repo = createBoundedRepository(contacts)
            val viewModel =
                OfflineSearchViewModel(
                    repository = repo,
                    activeSimProvider = EmptyActiveSimProvider,
                    ioDispatcher = unconfined,
                    debounceMillis = 0L,
                    contactsResolver = contacts,
                )
            viewModel.setSenderTypeFilter(SearchSenderTypeFilter.KNOWN)

            val requestedPermissions = mutableListOf<String>()
            var nextGrantResult = false
            val fakeRegistryOwner =
                object : ActivityResultRegistryOwner {
                    override val activityResultRegistry =
                        object : ActivityResultRegistry() {
                            override fun <I, O> onLaunch(
                                requestCode: Int,
                                contract: ActivityResultContract<I, O>,
                                input: I,
                                options: ActivityOptionsCompat?,
                            ) {
                                if (input is String) {
                                    requestedPermissions += input
                                }
                                @Suppress("UNCHECKED_CAST")
                                dispatchResult(requestCode, nextGrantResult as O)
                            }
                        }
                }
            val lifecycleRegistry = LifecycleRegistry(composeRule.activity).apply { currentState = Lifecycle.State.RESUMED }
            val fakeLifecycleOwner =
                object : LifecycleOwner {
                    override val lifecycle: Lifecycle
                        get() = lifecycleRegistry
                }

            composeRule.setContent {
                CompositionLocalProvider(
                    LocalActivityResultRegistryOwner provides fakeRegistryOwner,
                    LocalLifecycleOwner provides fakeLifecycleOwner,
                ) {
                    MySmsTheme {
                        OfflineSearchRoute(
                            onOpenConversation = { _, _, _ -> },
                            viewModel = viewModel,
                        )
                    }
                }
            }
            composeRule.waitForIdle()

            // Initial denied state shows guidance + Grant CTA and empty results (fail-closed)
            assertTrue(
                viewModel.uiState.value.results
                    .isEmpty(),
            )
            composeRule.onNodeWithTag("search_sender_type_permission_guidance").assertIsDisplayed()
            composeRule.onNodeWithText("Grant Contacts access").assertIsDisplayed()

            // First tap requests READ_CONTACTS; denial marks permanently denied and switches CTA to Open App Settings
            composeRule.onNodeWithTag("search_sender_type_grant_contacts_button").performClick()
            composeRule.waitForIdle()
            assertEquals(listOf(Manifest.permission.READ_CONTACTS), requestedPermissions)
            assertTrue(viewModel.uiState.value.isContactsPermissionPermanentlyDenied)
            composeRule.onNodeWithText("Open App Settings").assertIsDisplayed()

            // Next tap launches Android App Info settings
            composeRule.onNodeWithTag("search_sender_type_grant_contacts_button").performClick()
            composeRule.waitForIdle()
            val startedIntent = shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedActivity
            assertNotNull(startedIntent)
            assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, startedIntent?.action)

            // Grant permission in system settings and return -> ON_RESUME hides banner and populates Known results
            contacts.permissionGranted = true
            composeRule.runOnUiThread {
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            }
            composeRule.waitForIdle()
            assertTrue(viewModel.uiState.value.isContactsPermissionGranted)
            assertEquals(
                listOf(51L),
                viewModel.uiState.value.results
                    .map { it.providerMessageId },
            )
            composeRule.onNodeWithTag("search_sender_type_permission_guidance").assertDoesNotExist()

            // Revoke permission in system settings and return -> ON_RESUME clears protected results and re-shows banner
            contacts.permissionGranted = false
            composeRule.runOnUiThread {
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            }
            composeRule.waitForIdle()
            assertFalse(viewModel.uiState.value.isContactsPermissionGranted)
            assertTrue(
                viewModel.uiState.value.results
                    .isEmpty(),
            )
            composeRule.onNodeWithTag("search_sender_type_permission_guidance").assertIsDisplayed()

            // Runtime grant directly updates permission and populates results
            nextGrantResult = true
            contacts.permissionGranted = true
            viewModel.onContactsPermissionResult(granted = true, permanentlyDenied = false)
            composeRule.waitForIdle()
            assertTrue(viewModel.uiState.value.isContactsPermissionGranted)
            assertEquals(
                listOf(51L),
                viewModel.uiState.value.results
                    .map { it.providerMessageId },
            )
        } finally {
            Dispatchers.resetMain()
        }
    }

    private suspend fun seedFailedSearchFixture(): Pair<Long, Long> {
        val failedUnreadId = insertMessage(101L, "+15550009001", "Failed urgent text", isRead = false)
        val failedReadId = insertMessage(102L, "+15550009002", "Failed read text", isRead = true)
        insertMessage(103L, "+15550009003", "Healthy text", isRead = false)
        insertMessage(104L, "+15550009004", "Vault failed text", isRead = false, storageState = MessageStorageState.VAULT_OWNED)
        insertMessage(105L, "+15550009005", "Trash failed text", isRead = false, storageState = MessageStorageState.TRASH_OWNED)
        db.inboxThreadSummaryDao().upsertAll(
            listOf(
                sampleSummaryEntity(threadId = 101L, address = "+15550009001", failedMessageCount = 1),
                sampleSummaryEntity(threadId = 102L, address = "+15550009002", failedMessageCount = 2),
                sampleSummaryEntity(threadId = 103L, address = "+15550009003", failedMessageCount = 0),
                sampleSummaryEntity(threadId = 104L, address = "+15550009004", failedMessageCount = 1),
                sampleSummaryEntity(threadId = 105L, address = "+15550009005", failedMessageCount = 1),
            ),
        )
        return failedUnreadId to failedReadId
    }

    @Test
    fun repository_failedOnlyFiltersByInboxThreadSummaryFailedCount_andExcludesVaultAndTrash() =
        runTest {
            val (failedUnreadId, failedReadId) = seedFailedSearchFixture()
            val boundedRepo = MessageSearchRepository(dao = db.vaultTrashDao(), database = db)
            val unboundedRepo =
                MessageSearchRepository(
                    dao = db.vaultTrashDao(),
                    boundedQueryDao = null,
                    threadTriageStateDao = db.threadTriageStateDao(),
                    database = db,
                )

            val failedCriteria = SearchFilterCriteria(failedOnly = true)
            assertEquals(1, failedCriteria.activeFilterCount)
            assertEquals(
                setOf(failedUnreadId, failedReadId),
                boundedRepo
                    .searchFilteredInboxMessagesWithMetadata("", failedCriteria)
                    .records
                    .map { it.messageMetaId }
                    .toSet(),
            )
            assertEquals(
                setOf(failedUnreadId, failedReadId),
                unboundedRepo
                    .searchFilteredInboxMessagesWithMetadata("", failedCriteria)
                    .records
                    .map { it.messageMetaId }
                    .toSet(),
            )
            assertEquals(
                setOf(101L, 102L),
                boundedRepo
                    .searchFilteredInboxMessagesWithMetadata("", failedCriteria.copy(resultGrouping = SearchResultGrouping.CONVERSATIONS))
                    .conversationGroups
                    .map { it.threadId }
                    .toSet(),
            )
            assertEquals(
                listOf(failedUnreadId),
                boundedRepo
                    .searchFilteredInboxMessagesWithMetadata("", SearchFilterCriteria(failedOnly = true, unreadOnly = true))
                    .records
                    .map { it.messageMetaId },
            )
        }

    @Test
    fun savedSearchStore_persistsFailedOnly_andDefaultsMissingKeyToFalseForBackwardCompatibility() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val store = SearchPreferencesAndSavedSearchStore(db.appMetadataDao(), context.resources)

            val saved =
                store.saveSearch(
                    name = null,
                    query = "",
                    filters = SearchFilterCriteria(failedOnly = true, unreadOnly = true),
                    nowMillis = 1_765_300_000_000L,
                )
            assertNotNull(saved)
            assertTrue(saved!!.filters.failedOnly)
            assertTrue(formatSavedSearchSubtitle(context.resources, saved).contains("Failed"))

            val reloaded = store.getSavedSearches()
            assertEquals(1, reloaded.size)
            assertTrue(reloaded.first().filters.failedOnly)
            assertTrue(reloaded.first().filters.unreadOnly)

            // Backward compatibility: legacy JSON payload without "failedOnly" key defaults to false
            val legacyJson =
                """
                [
                  {
                    "id": "legacy-1",
                    "name": "Legacy Unread",
                    "query": "bank",
                    "createdAt": 1765200000000,
                    "unreadOnly": true,
                    "draftsOnly": false
                  }
                ]
                """.trimIndent()
            val decoded = SearchPreferencesAndSavedSearchStore.decodeSavedSearches(legacyJson)
            assertEquals(1, decoded.size)
            assertTrue(decoded.first().filters.unreadOnly)
            assertFalse(decoded.first().filters.failedOnly)
        }

    @Test
    fun filterSheetAndViewModel_toggleFailedOnlyUpdatesActiveChipAndResults() =
        runTest {
            val mainDispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(mainDispatcher)
            try {
                insertMessage(201L, "+15550009101", "Unsent payment alert")
                insertMessage(202L, "+15550009102", "Delivered receipt")
                db.inboxThreadSummaryDao().upsertAll(
                    listOf(
                        sampleSummaryEntity(threadId = 201L, address = "+15550009101", failedMessageCount = 1),
                        sampleSummaryEntity(threadId = 202L, address = "+15550009102", failedMessageCount = 0),
                    ),
                )
                val repo = MessageSearchRepository(dao = db.vaultTrashDao(), database = db)
                val viewModel =
                    OfflineSearchViewModel(
                        repository = repo,
                        activeSimProvider = EmptyActiveSimProvider,
                        contactsResolver = FakeContactsResolver(permissionGranted = true),
                    )

                composeRule.setContent {
                    MySmsTheme {
                        OfflineSearchRoute(
                            viewModel = viewModel,
                            onOpenConversation = { _, _, _ -> },
                        )
                    }
                }
                composeRule.waitForIdle()

                composeRule.onNodeWithTag("search_filters_trigger").performClick()
                composeRule.waitForIdle()
                composeRule
                    .onNodeWithTag("search_filter_failed")
                    .performScrollTo()
                    .assertIsDisplayed()
                    .performClick()
                advanceUntilIdle()
                composeRule.waitForIdle()

                assertTrue(viewModel.uiState.value.filters.failedOnly)
                assertEquals(
                    listOf(201L),
                    viewModel.uiState.value.results
                        .map { it.providerMessageId },
                )

                composeRule.onNodeWithTag("search_sheet_done_button").performScrollTo().performClick()
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("search_active_filter_failed").assertIsDisplayed().performClick()
                advanceUntilIdle()
                composeRule.waitForIdle()
                assertFalse(viewModel.uiState.value.filters.failedOnly)
            } finally {
                Dispatchers.resetMain()
            }
        }

    private fun sampleSummaryEntity(
        threadId: Long,
        address: String,
        failedMessageCount: Int,
        timestampEpochMs: Long = 1_765_200_000_000L,
    ): InboxThreadSummaryEntity =
        InboxThreadSummaryEntity(
            threadKey = "thread:$threadId",
            threadId = threadId,
            latestMessageRowId = threadId,
            latestMessageIsMms = false,
            senderAddress = address,
            snippet = "Snippet $threadId",
            timestampEpochMs = timestampEpochMs,
            latestMessageIsRead = true,
            subId = -1,
            mmsDownloadState = "NONE",
            unreadCount = 0,
            isOtp = false,
            hasAutoPayNotice = false,
            category = SmsCategory.PERSONAL.name,
            updatedAtEpochMs = timestampEpochMs,
            failedMessageCount = failedMessageCount,
        )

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
        isRead: Boolean = true,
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
                    isRead = isRead,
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
