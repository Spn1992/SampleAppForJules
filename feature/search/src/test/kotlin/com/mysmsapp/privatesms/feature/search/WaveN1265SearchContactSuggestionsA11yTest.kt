package com.mysmsapp.privatesms.feature.search

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1265SearchContactSuggestionsA11yTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var db: PrivateSmsDatabase
    private var nextProviderMessageId: Long = 500L

    @Before
    fun setUp() {
        nextProviderMessageId = 500L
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
    fun scopeHint_setsPoliteLiveRegionForScanCapInLiveAndFilterAutocomplete() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scanCapText = app.getString(R.string.offline_search_contact_suggestions_hint_scan_cap)
        val sample =
            SearchContactSuggestion(
                threadId = 1L,
                address = "+15550101001",
                normalizedAddress = "15550101001",
                displayName = "Alice Morgan",
                filterQueryValue = "Alice Morgan",
                latestTimestampMillis = 5_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                Column {
                    LiveContactSuggestionsStrip(
                        suggestions = listOf(sample),
                        onSelectContact = {},
                        scopeHint = ContactSuggestionScopeHint.FALLBACK_SCAN_CAP_REACHED,
                    )
                    FilterSheetContactAutocompleteList(
                        suggestions = listOf(sample),
                        onSelectContact = {},
                        scopeHint = ContactSuggestionScopeHint.FALLBACK_SCAN_CAP_REACHED,
                    )
                }
            }
        }

        composeRule
            .onNodeWithTag("live_contact_suggestions_scope_hint")
            .assertIsDisplayed()
            .assert(hasText(scanCapText))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule
            .onNodeWithTag("filter_sheet_contact_suggestions_scope_hint")
            .assertIsDisplayed()
            .assert(hasText(scanCapText))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun scopeHint_permissionDeniedWithActionIsolatesPoliteLiveRegionAndInvokesCallback() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val deniedText = app.getString(R.string.offline_search_contact_suggestions_hint_permission_denied)
        var liveGrantClicks = 0
        var sheetGrantClicks = 0

        composeRule.setContent {
            MySmsTheme {
                Column {
                    LiveContactSuggestionsStrip(
                        suggestions = emptyList(),
                        onSelectContact = {},
                        scopeHint = ContactSuggestionScopeHint.CONTACTS_PERMISSION_DENIED,
                        isContactsPermissionPermanentlyDenied = false,
                        onRequestContactsPermission = { liveGrantClicks++ },
                    )
                    FilterSheetContactAutocompleteList(
                        suggestions = emptyList(),
                        onSelectContact = {},
                        scopeHint = ContactSuggestionScopeHint.CONTACTS_PERMISSION_DENIED,
                        isContactsPermissionPermanentlyDenied = true,
                        onRequestContactsPermission = { sheetGrantClicks++ },
                    )
                }
            }
        }

        assertPermissionHintBannerSemantics(
            bannerTag = "live_contact_suggestions_scope_hint",
            buttonTag = "live_contact_suggestions_grant_contacts_button",
            expectedMessage = deniedText,
            expectedButtonLabel = app.getString(R.string.offline_search_sender_type_grant_contacts_cta),
        )
        assertPermissionHintBannerSemantics(
            bannerTag = "filter_sheet_contact_suggestions_scope_hint",
            buttonTag = "filter_sheet_contact_suggestions_grant_contacts_button",
            expectedMessage = deniedText,
            expectedButtonLabel = app.getString(R.string.offline_search_sender_type_open_settings_cta),
        )

        composeRule.onNodeWithTag("live_contact_suggestions_grant_contacts_button").performClick()
        composeRule.onNodeWithTag("filter_sheet_contact_suggestions_grant_contacts_button").performClick()
        composeRule.waitForIdle()
        assertEquals(1, liveGrantClicks)
        assertEquals(1, sheetGrantClicks)
    }

    @Test
    fun scopeHint_permissionDeniedWithoutActionAttachesPoliteLiveRegionToBannerSurface() {
        composeRule.setContent {
            MySmsTheme {
                LiveContactSuggestionsStrip(
                    suggestions = emptyList(),
                    onSelectContact = {},
                    scopeHint = ContactSuggestionScopeHint.CONTACTS_PERMISSION_DENIED,
                    onRequestContactsPermission = null,
                )
            }
        }

        composeRule
            .onNodeWithTag("live_contact_suggestions_scope_hint")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithTag("live_contact_suggestions_grant_contacts_button").assertDoesNotExist()
    }

    @Test
    fun liveSearch_showsPermissionDeniedHintEvenWithZeroMatchesAndRefreshesOnGrant() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            seedMessage(
                threadId = 70L,
                address = "+15550104242",
                displayTitle = "+15550104242",
                body = "See you at 7pm",
                timestampMillis = 1_767_900_000_000L,
            )
            val resolver =
                ToggleableContactsResolver(
                    permissionGranted = false,
                    contacts = listOf(ContactSummary(displayName = "Elena Vance", phoneNumber = "+15550104242")),
                )
            val viewModel = createViewModel(contactsResolver = resolver, testDispatcher = testDispatcher)
            var grantTapped = false
            try {
                advanceUntilIdle()
                renderOfflineSearchWithViewModel(
                    viewModel = viewModel,
                    onRequestContactsPermission = {
                        grantTapped = true
                        resolver.permissionGranted = true
                        viewModel.onContactsPermissionResult(granted = true, permanentlyDenied = false)
                    },
                )

                // Typing a saved contact name when Contacts permission is denied yields 0 matches,
                // but the permission-denied hint and grant button must still be visible.
                viewModel.onQueryChange("Elena")
                advanceUntilIdle()
                composeRule.waitForIdle()

                assertDeniedZeroMatchLiveHintDisplayed(viewModel)
                composeRule.onNodeWithTag("live_contact_suggestions_grant_contacts_button").performClick()

                advanceUntilIdle()
                composeRule.waitForIdle()

                assertTrue(grantTapped)
                assertTrue(viewModel.uiState.value.isContactsPermissionGranted)
                assertNull(viewModel.uiState.value.matchingContactSuggestionsScopeHint)
                composeRule.onNodeWithTag("live_contact_suggestions_scope_hint").assertDoesNotExist()
                composeRule
                    .onNodeWithTag("live_contact_suggestion_0")
                    .assertIsDisplayed()
                    .assertContentDescriptionContains("Elena Vance", substring = true)
                    .assertContentDescriptionContains("+15550104242", substring = true)
            } finally {
                viewModel.viewModelScope.cancel()
                Dispatchers.resetMain()
            }
        }

    private fun assertDeniedZeroMatchLiveHintDisplayed(viewModel: OfflineSearchViewModel) {
        assertTrue(
            viewModel.uiState.value.matchingContactSuggestions
                .isEmpty(),
        )
        assertEquals(
            ContactSuggestionScopeHint.CONTACTS_PERMISSION_DENIED,
            viewModel.uiState.value.matchingContactSuggestionsScopeHint,
        )
        composeRule.onNodeWithTag("live_contact_suggestions_strip").assertIsDisplayed()
        composeRule.onNodeWithTag("live_contact_suggestions_scope_hint").assertIsDisplayed()
        composeRule.onNodeWithText("Matching contacts").assertDoesNotExist()
        composeRule
            .onNodeWithTag("live_contact_suggestions_grant_contacts_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun liveSearch_hidesStripWhenZeroMatchesAndOnlyScanCapHint() {
        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = emptyList(),
                    query = "invoice",
                    onQueryChange = {},
                    onOpenConversation = {},
                    matchingContactSuggestions = emptyList(),
                    matchingContactSuggestionsScopeHint = ContactSuggestionScopeHint.FALLBACK_SCAN_CAP_REACHED,
                    isContactsPermissionGranted = true,
                    onContactFilterChange = {},
                    onSelectContactSuggestion = {},
                )
            }
        }

        composeRule.onNodeWithTag("live_contact_suggestions_strip").assertDoesNotExist()
        composeRule.onNodeWithTag("live_contact_suggestions_scope_hint").assertDoesNotExist()
    }

    @Test
    fun suggestedAndLiveContactChips_disambiguateSameNameContactsWithPhoneSubtitlesVisuallyAndInTalkBack() {
        val contacts = duplicateNameTestContacts()
        composeRule.setContent {
            MySmsTheme {
                Column {
                    SuggestedContactsStrip(contacts = contacts, onSelectContact = {})
                    LiveContactSuggestionsStrip(suggestions = contacts, onSelectContact = {})
                }
            }
        }

        // Suggested chips: distinct phone subtitles shown visually and in TalkBack contentDescription
        assertChipSubtitleAndCd(
            chipTag = "suggested_contact_chip_0",
            expectedName = "Alex Rivera",
            expectedSubtitle = "+15550101001",
            expectedCd = "Filter messages from Alex Rivera, +15550101001",
        )
        assertChipSubtitleAndCd(
            chipTag = "suggested_contact_chip_1",
            expectedName = "Alex Rivera",
            expectedSubtitle = "+15550102002",
            expectedCd = "Filter messages from Alex Rivera, +15550102002",
        )
        assertChipWithoutDuplicateSubtitle(
            chipTag = "suggested_contact_chip_2",
            expectedName = "+15550103003",
            expectedCd = "Filter messages from +15550103003",
        )

        // Live chips: distinct phone subtitles shown visually and in TalkBack contentDescription
        assertChipSubtitleAndCd(
            chipTag = "live_contact_suggestion_0",
            expectedName = "Alex Rivera",
            expectedSubtitle = "+15550101001",
            expectedCd = "Filter search by contact Alex Rivera, +15550101001",
        )
        assertChipSubtitleAndCd(
            chipTag = "live_contact_suggestion_1",
            expectedName = "Alex Rivera",
            expectedSubtitle = "+15550102002",
            expectedCd = "Filter search by contact Alex Rivera, +15550102002",
        )
        assertChipWithoutDuplicateSubtitle(
            chipTag = "live_contact_suggestion_2",
            expectedName = "+15550103003",
            expectedCd = "Filter search by contact +15550103003",
        )
    }

    private fun renderOfflineSearchWithViewModel(
        viewModel: OfflineSearchViewModel,
        onRequestContactsPermission: () -> Unit,
    ) {
        composeRule.setContent {
            val state by viewModel.uiState.collectAsState()
            MySmsTheme {
                OfflineSearchTab(
                    results = state.results,
                    query = state.query,
                    onQueryChange = viewModel::onQueryChange,
                    onOpenConversation = {},
                    filters = state.filters,
                    suggestedContacts = state.suggestedContacts,
                    matchingContactSuggestions = state.matchingContactSuggestions,
                    matchingContactSuggestionsScopeHint = state.matchingContactSuggestionsScopeHint,
                    isContactsPermissionGranted = state.isContactsPermissionGranted,
                    isContactsPermissionPermanentlyDenied = state.isContactsPermissionPermanentlyDenied,
                    onRequestContactsPermission = onRequestContactsPermission,
                    onContactFilterChange = viewModel::setContactFilter,
                    onSelectContactSuggestion = { viewModel.selectContactSuggestion(it, clearQuery = false) },
                    onSelectLiveContactSuggestion = { viewModel.selectContactSuggestion(it, clearQuery = true) },
                )
            }
        }
    }

    private fun duplicateNameTestContacts(): List<SearchContactSuggestion> =
        listOf(
            SearchContactSuggestion(
                threadId = 10L,
                address = "+15550101001",
                normalizedAddress = "15550101001",
                displayName = "Alex Rivera",
                filterQueryValue = "+15550101001",
                latestTimestampMillis = 5_000L,
            ),
            SearchContactSuggestion(
                threadId = 11L,
                address = "+15550102002",
                normalizedAddress = "15550102002",
                displayName = "Alex Rivera",
                filterQueryValue = "+15550102002",
                latestTimestampMillis = 4_000L,
            ),
            SearchContactSuggestion(
                threadId = 12L,
                address = "+15550103003",
                normalizedAddress = "15550103003",
                displayName = "+15550103003",
                filterQueryValue = "+15550103003",
                latestTimestampMillis = 3_000L,
            ),
        )

    @Test
    fun permissionHintAndContactChipSubtitles_reflowWithoutOverflowAt200PercentFontScale() {
        val longName = "Dr. Bartholomew Montgomery-Fitzwilliam Alexander III"
        val longSubtitle = "+1 (555) 010-9988 ext. 44556677889900 (Work Mobile)"
        val longContact =
            SearchContactSuggestion(
                threadId = 30L,
                address = longSubtitle,
                normalizedAddress = "1555010998844556677889900",
                displayName = longName,
                filterQueryValue = longSubtitle,
                latestTimestampMillis = 9_000L,
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Column {
                        SuggestedContactsStrip(contacts = listOf(longContact), onSelectContact = {})
                        LiveContactSuggestionsStrip(
                            suggestions = listOf(longContact),
                            onSelectContact = {},
                            scopeHint = ContactSuggestionScopeHint.CONTACTS_PERMISSION_DENIED,
                            onRequestContactsPermission = {},
                        )
                    }
                }
            }
        }

        assertUnmergedTextWrapsWithoutOverflow("suggested_contact_chip_0", longName)
        assertUnmergedTextWrapsWithoutOverflow("suggested_contact_chip_0", longSubtitle)
        assertUnmergedTextWrapsWithoutOverflow("live_contact_suggestion_0", longName)
        assertUnmergedTextWrapsWithoutOverflow("live_contact_suggestion_0", longSubtitle)
        composeRule
            .onNodeWithTag("live_contact_suggestions_grant_contacts_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun filterSheet_forwardsGrantContactsActionToAutocompleteScopeHint() {
        var grantClicks = 0
        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = emptyList(),
                    query = "",
                    onQueryChange = {},
                    onOpenConversation = {},
                    filters = SearchFilterCriteria(contactFilter = "Elena"),
                    filterSheetContactSuggestions = emptyList(),
                    filterSheetContactSuggestionsScopeHint = ContactSuggestionScopeHint.CONTACTS_PERMISSION_DENIED,
                    isContactsPermissionGranted = false,
                    onRequestContactsPermission = { grantClicks++ },
                    onContactFilterChange = {},
                    onSelectContactSuggestion = {},
                )
            }
        }

        composeRule.onNodeWithTag("search_filters_trigger").performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("filter_sheet_contact_suggestions_scope_hint")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag("filter_sheet_contact_suggestions_grant_contacts_button")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertEquals(1, grantClicks)
    }

    private fun assertPermissionHintBannerSemantics(
        bannerTag: String,
        buttonTag: String,
        expectedMessage: String,
        expectedButtonLabel: String,
    ) {
        val outerNode =
            composeRule
                .onNodeWithTag(bannerTag)
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertNull(
            "Outer banner Surface must not carry LiveRegion when action button is present",
            outerNode.config.getOrNull(SemanticsProperties.LiveRegion),
        )

        val messageNode =
            composeRule
                .onNode(hasText(expectedMessage) and hasAnyAncestor(hasTestTag(bannerTag)))
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()
        messageNode.children.forEach { child ->
            assertNull(
                "Permission hint banner must not nest duplicate LiveRegion nodes",
                child.config.getOrNull(SemanticsProperties.LiveRegion),
            )
        }

        val buttonNode =
            composeRule
                .onNodeWithTag(buttonTag)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assert(hasText(expectedButtonLabel))
                .fetchSemanticsNode()
        assertEquals(Role.Button, buttonNode.config.getOrNull(SemanticsProperties.Role))
        assertNull(
            "Grant Contacts action button must stay outside LiveRegion",
            buttonNode.config.getOrNull(SemanticsProperties.LiveRegion),
        )
    }

    private fun assertChipSubtitleAndCd(
        chipTag: String,
        expectedName: String,
        expectedSubtitle: String,
        expectedCd: String,
    ) {
        val chipNode =
            composeRule
                .onNodeWithTag(chipTag)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
        assertEquals(Role.Button, chipNode.config.getOrNull(SemanticsProperties.Role))
        assertEquals(listOf(expectedCd), chipNode.config.getOrNull(SemanticsProperties.ContentDescription))
        composeRule
            .onNode(hasText(expectedName) and hasAnyAncestor(hasTestTag(chipTag)), useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule
            .onNode(hasText(expectedSubtitle) and hasAnyAncestor(hasTestTag(chipTag)), useUnmergedTree = true)
            .assertIsDisplayed()
    }

    private fun assertChipWithoutDuplicateSubtitle(
        chipTag: String,
        expectedName: String,
        expectedCd: String,
    ) {
        val chipNode =
            composeRule
                .onNodeWithTag(chipTag)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
        assertEquals(listOf(expectedCd), chipNode.config.getOrNull(SemanticsProperties.ContentDescription))
        val matchingTexts =
            composeRule
                .onAllNodes(hasText(expectedName) and hasAnyAncestor(hasTestTag(chipTag)), useUnmergedTree = true)
                .fetchSemanticsNodes()
        assertEquals("Phone-only contact chip must not render duplicate subtitle text", 1, matchingTexts.size)
    }

    private fun assertUnmergedTextWrapsWithoutOverflow(
        ancestorTag: String,
        text: String,
    ) {
        val layouts = mutableListOf<TextLayoutResult>()
        composeRule
            .onNode(
                hasText(text) and hasAnyAncestor(hasTestTag(ancestorTag)),
                useUnmergedTree = true,
            ).fetchSemanticsNode()
            .config
            .getOrNull(SemanticsActions.GetTextLayoutResult)
            ?.action
            ?.invoke(layouts)
        assertEquals("Expected layout result for $text", 1, layouts.size)
        val layout = layouts[0]
        assertTrue("Expected $text to wrap onto multiple lines (lineCount=${layout.lineCount})", layout.lineCount > 1)
        assertFalse(
            "Expected $text not to visually overflow (didOverflowWidth=${layout.didOverflowWidth}, " +
                "didOverflowHeight=${layout.didOverflowHeight}, lineCount=${layout.lineCount}, size=${layout.size})",
            layout.hasVisualOverflow,
        )
    }

    private fun createViewModel(
        contactsResolver: ContactsResolver,
        testDispatcher: CoroutineDispatcher,
    ): OfflineSearchViewModel =
        OfflineSearchViewModel(
            repository = createRepository(contactsResolver = contactsResolver),
            activeSimProvider = EmptyActiveSimProvider,
            ioDispatcher = testDispatcher,
            debounceMillis = 0L,
            contactsResolver = contactsResolver,
            savedSearchStore = SearchPreferencesAndSavedSearchStore(db.appMetadataDao()),
            invalidationDebounceMillis = 0L,
        )

    private fun createRepository(contactsResolver: ContactsResolver): MessageSearchRepository {
        val noOpSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> = MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit

                override fun refreshInboxIfAuthorized() = Unit
            }
        return MessageSearchRepository(
            dao = db.vaultTrashDao(),
            boundedQueryDao = db.boundedMessageQueryDao(),
            recentSearchQueryDao = db.recentSearchQueryDao(),
            classificationAuditDao = db.classificationAuditDao(),
            activeSimProvider = EmptyActiveSimProvider,
            starredMessageDao = db.starredMessageDao(),
            contactsResolver = contactsResolver,
            singleMessageOverrideDao = db.singleMessageOverrideDao(),
            appMetadataDao = db.appMetadataDao(),
            backgroundInboxSorter = noOpSorter,
            threadTriageStateDao = db.threadTriageStateDao(),
            database = db,
        )
    }

    private suspend fun seedMessage(
        threadId: Long,
        address: String,
        displayTitle: String,
        body: String,
        timestampMillis: Long,
    ) {
        val metaId =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = threadId,
                    address = address,
                    protocol = MessageProtocol.SMS,
                    providerMessageId = nextProviderMessageId++,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = timestampMillis,
                    isRead = true,
                    displayTitle = displayTitle,
                    previewSummary = body,
                    createdAtMillis = timestampMillis,
                    updatedAtMillis = timestampMillis,
                ),
            )
        db.boundedMessageQueryDao().upsertFtsEntry(
            MessageSearchFtsEntity(
                rowId = metaId,
                senderAddress = address,
                displayTitle = displayTitle,
                searchableBody = body,
            ),
        )
    }

    private class ToggleableContactsResolver(
        var permissionGranted: Boolean,
        private val contacts: List<ContactSummary>,
    ) : ContactsResolver {
        override fun hasReadContactsPermission(): Boolean = permissionGranted

        override fun lookupByPhoneNumber(address: String): ContactSummary? {
            if (!permissionGranted) return null
            val normalizedTarget = SenderAddressNormalizer.DEFAULT.normalize(address)
            return contacts.firstOrNull {
                SenderAddressNormalizer.DEFAULT.normalize(it.phoneNumber) == normalizedTarget
            }
        }

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> {
            if (!permissionGranted) return emptyList()
            val needle = query.trim()
            return contacts
                .filter { contact ->
                    contact.displayName.contains(needle, ignoreCase = true) ||
                        contact.phoneNumber.contains(needle, ignoreCase = true)
                }.take(limit)
        }

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
    }
}
