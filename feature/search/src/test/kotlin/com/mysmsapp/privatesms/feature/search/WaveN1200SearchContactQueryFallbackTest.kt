package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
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
class WaveN1200SearchContactQueryFallbackTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var db: PrivateSmsDatabase
    private var nextProviderMessageId: Long = 100L

    @Before
    fun setUp() {
        nextProviderMessageId = 100L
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
    fun liveChipTap_clearsTypedSavedContactNameAndReturnsAllContactMessages() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            val now = 1_767_500_000_000L
            seedMessage(
                threadId = 10L,
                address = "+15550104242",
                displayTitle = "+15550104242",
                body = "Dinner at 7pm tonight",
                timestampMillis = now,
            )
            val elenaSummary = ContactSummary(displayName = "Elena Vance", phoneNumber = "+15550104242")
            val resolver = FakeSearchContactsResolver(permissionGranted = true, contacts = listOf(elenaSummary))
            val viewModel = createViewModel(contactsResolver = resolver, testDispatcher = testDispatcher)
            try {
                advanceUntilIdle()
                renderWithViewModel(viewModel)
                viewModel.onQueryChange("Elena")
                advanceUntilIdle()
                composeRule.waitForIdle()

                composeRule.onNodeWithTag("live_contact_suggestions_strip").assertIsDisplayed()
                composeRule.onNodeWithTag("live_contact_suggestion_0").performClick()
                advanceUntilIdle()
                composeRule.waitForIdle()

                assertEquals("", viewModel.uiState.value.query)
                assertEquals("+15550104242", viewModel.uiState.value.filters.contactFilter)
                assertEquals(
                    listOf(10L),
                    viewModel.uiState.value.results
                        .map { it.threadId },
                )
                composeRule.onNodeWithTag("live_contact_suggestions_strip").assertDoesNotExist()
            } finally {
                viewModel.viewModelScope.cancel()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun filterSheetSelection_preservesKeywordQueryAndNarrowsResultsToSender() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            val now = 1_767_500_000_000L
            seedMessage(
                threadId = 20L,
                address = "+15550101111",
                displayTitle = "Alice Morgan",
                body = "Your coffee receipt",
                timestampMillis = now,
            )
            seedMessage(
                threadId = 21L,
                address = "+15550102222",
                displayTitle = "Bob Chen",
                body = "Your grocery receipt",
                timestampMillis =
                    now - 1_000L,
            )
            seedMessage(
                threadId = 21L,
                address = "+15550102222",
                displayTitle = "Bob Chen",
                body = "See you tomorrow",
                timestampMillis =
                    now - 2_000L,
            )
            val viewModel = createViewModel(contactsResolver = EmptyContactsResolver, testDispatcher = testDispatcher)
            try {
                advanceUntilIdle()
                renderWithViewModel(viewModel)
                viewModel.onQueryChange("receipt")
                advanceUntilIdle()
                composeRule.waitForIdle()

                composeRule.onNodeWithTag("search_filters_trigger").performClick()
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("search_contact_filter_input").performScrollTo().performTextInput("Bob")
                advanceUntilIdle()
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("filter_sheet_contact_suggestion_0").performScrollTo().performClick()
                advanceUntilIdle()
                composeRule.waitForIdle()

                assertEquals("receipt", viewModel.uiState.value.query)
                assertEquals("Bob Chen", viewModel.uiState.value.filters.contactFilter)
                assertEquals(
                    listOf(21L),
                    viewModel.uiState.value.results
                        .map { it.threadId },
                )
                assertEquals(1, viewModel.uiState.value.results.size)
            } finally {
                viewModel.viewModelScope.cancel()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun tier2Fallback_surfacesOldestContactBeyond600MessagesBySavedNameAndDigits() =
        runTest {
            val baseTime = 1_767_600_000_000L
            val oldestAddress = "+15550998877"
            seedMessage(
                threadId = 30L,
                address = oldestAddress,
                displayTitle = oldestAddress,
                body = "Oldest conversation",
                timestampMillis = baseTime,
            )
            seedBulkNonVaultedFiller(count = 599, startTimeMillis = baseTime + 1_000L)

            val oldestSummary = ContactSummary(displayName = "Zara Sterling", phoneNumber = "+1 (555) 099-8877")
            val resolver = FakeSearchContactsResolver(permissionGranted = true, contacts = listOf(oldestSummary))
            val repo = createRepository(contactsResolver = resolver)

            val byName = repo.loadMatchingContactSuggestions("Zara", limit = 3)
            assertEquals(listOf("Zara Sterling"), byName.map { it.displayName })

            val byDigits = repo.loadMatchingContactSuggestions("998877", limit = 3)
            assertEquals(listOf("Zara Sterling"), byDigits.map { it.displayName })
        }

    @Test
    fun recentPool_ignores500NewerVaultedMessagesBeforeApplyingScanLimit() =
        runTest {
            val baseTime = 1_767_700_000_000L
            val vaultedAddress = "+15550449999"
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 40_999L,
                    normalizedAddressKey = SenderAddressNormalizer.DEFAULT.normalize(vaultedAddress),
                    lockedAtMillis = baseTime,
                ),
            )
            seedMessage(
                threadId = 40_001L,
                address = "+15550441111",
                displayTitle = "Public Hannah",
                body = "Non-vaulted message",
                timestampMillis = baseTime,
            )
            seedBulkMessagesForSingleSender(
                count = 500,
                startTimeMillis = baseTime + 1_000L,
                threadId = 40_999L,
                address = vaultedAddress,
                displayTitle = "Vaulted Flood",
            )

            val repo = createRepository(contactsResolver = EmptyContactsResolver)
            assertEquals(listOf("Public Hannah"), repo.loadSuggestedContacts(limit = 10).map { it.displayName })
            assertEquals(listOf("Public Hannah"), repo.loadMatchingContactSuggestions("Hannah", limit = 3).map { it.displayName })
        }

    @Test
    fun tier2Fallback_excludesVaultedContactsAndFailsClosedOnVaultError() =
        runTest {
            val baseTime = 1_767_800_000_000L
            val vaultedAddress = "+15550661111"
            val preRegAddress = "+15550662222"
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 50_001L,
                    normalizedAddressKey = SenderAddressNormalizer.DEFAULT.normalize(vaultedAddress),
                    lockedAtMillis = baseTime,
                ),
            )
            VaultPreRegisteredContactsStore(db.appMetadataDao()).registerContact(
                rawAddress = preRegAddress,
                displayName = "Secret PreReg",
                nowMillis = baseTime,
            )
            seedMessage(
                threadId = 50_001L,
                address = vaultedAddress,
                displayTitle = vaultedAddress,
                body = "Hidden 1",
                timestampMillis = baseTime,
            )
            seedMessage(
                threadId = 50_002L,
                address = preRegAddress,
                displayTitle = preRegAddress,
                body = "Hidden 2",
                timestampMillis =
                    baseTime + 100L,
            )
            seedBulkNonVaultedFiller(count = 550, startTimeMillis = baseTime + 1_000L)

            val resolver =
                FakeSearchContactsResolver(
                    permissionGranted = true,
                    contacts =
                        listOf(
                            ContactSummary(displayName = "Secret Vaulted", phoneNumber = vaultedAddress),
                            ContactSummary(displayName = "Secret PreReg", phoneNumber = preRegAddress),
                        ),
                )
            val repo = createRepository(contactsResolver = resolver)
            assertTrue(repo.loadMatchingContactSuggestions("Secret", limit = 5).isEmpty())

            val throwingDao =
                object : VaultTrashDao by db.vaultTrashDao() {
                    override suspend fun getAllVaultedThreads(): List<VaultedThreadEntity> = error("Vault DB failure")
                }
            val failClosedRepo = createRepository(daoOverride = throwingDao, contactsResolver = resolver)
            assertTrue(failClosedRepo.loadMatchingContactSuggestions("Filler", limit = 5).isEmpty())
        }

    @Test
    fun readContactsDenied_degradesToLocalMatchesAndShowsVisibleScopeHintInUi() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            val now = 1_767_900_000_000L
            seedMessage(threadId = 60L, address = "+15550107788", displayTitle = "+15550107788", body = "Hello", timestampMillis = now)
            val deniedResolver =
                FakeSearchContactsResolver(
                    permissionGranted = false,
                    contacts = listOf(ContactSummary(displayName = "Saved Name", phoneNumber = "+15550107788")),
                )
            val viewModel = createViewModel(contactsResolver = deniedResolver, testDispatcher = testDispatcher)
            try {
                advanceUntilIdle()
                renderWithViewModel(viewModel)
                viewModel.onQueryChange("7788")
                advanceUntilIdle()
                composeRule.waitForIdle()

                assertEquals(
                    ContactSuggestionScopeHint.CONTACTS_PERMISSION_DENIED,
                    viewModel.uiState.value.matchingContactSuggestionsScopeHint,
                )
                composeRule.onNodeWithTag("live_contact_suggestions_scope_hint").assertIsDisplayed()

                composeRule.onNodeWithTag("search_filters_trigger").performClick()
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("search_contact_filter_input").performScrollTo().performTextInput("7788")
                advanceUntilIdle()
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("filter_sheet_contact_suggestions_scope_hint").performScrollTo().assertIsDisplayed()
            } finally {
                viewModel.viewModelScope.cancel()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun fallbackScanCap_emitsScanCapHintInRepositoryAndUi() =
        runTest {
            val baseTime = 1_768_000_000_000L
            seedBulkNonVaultedFiller(count = 2_600, startTimeMillis = baseTime)

            val resolver = FakeSearchContactsResolver(permissionGranted = true, contacts = emptyList())
            val repo = createRepository(contactsResolver = resolver)
            val result = repo.loadMatchingContactSuggestionsWithScope("nonexistent-sender", limit = 3)
            assertEquals(ContactSuggestionScopeHint.FALLBACK_SCAN_CAP_REACHED, result.scopeHint)

            val sampleSuggestion =
                SearchContactSuggestion(
                    threadId = 1L,
                    address = "+15550101234",
                    normalizedAddress = "+15550101234",
                    displayName = "Alice Morgan",
                    filterQueryValue = "Alice Morgan",
                    latestTimestampMillis = baseTime,
                )
            composeRule.setContent {
                MySmsTheme {
                    OfflineSearchTab(
                        results = emptyList(),
                        query = "Al",
                        onQueryChange = {},
                        onOpenConversation = {},
                        matchingContactSuggestions = listOf(sampleSuggestion),
                        matchingContactSuggestionsScopeHint = ContactSuggestionScopeHint.FALLBACK_SCAN_CAP_REACHED,
                        filterSheetContactSuggestions = listOf(sampleSuggestion),
                        filterSheetContactSuggestionsScopeHint = ContactSuggestionScopeHint.FALLBACK_SCAN_CAP_REACHED,
                        isContactsPermissionGranted = true,
                        onContactFilterChange = {},
                        onSelectContactSuggestion = {},
                    )
                }
            }
            composeRule.onNodeWithTag("live_contact_suggestions_scope_hint").assertIsDisplayed()
        }

    private fun renderWithViewModel(viewModel: OfflineSearchViewModel) {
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
                    filterSheetContactSuggestions = state.filterSheetContactSuggestions,
                    filterSheetContactSuggestionsScopeHint = state.filterSheetContactSuggestionsScopeHint,
                    isContactsPermissionGranted = state.isContactsPermissionGranted,
                    onContactFilterChange = viewModel::setContactFilter,
                    onSelectContactSuggestion = { viewModel.selectContactSuggestion(it, clearQuery = false) },
                    onSelectLiveContactSuggestion = { viewModel.selectContactSuggestion(it, clearQuery = true) },
                )
            }
        }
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

    private fun createRepository(
        daoOverride: VaultTrashDao? = null,
        contactsResolver: ContactsResolver = EmptyContactsResolver,
    ): MessageSearchRepository {
        val noOpSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> = MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit

                override fun refreshInboxIfAuthorized() = Unit
            }
        return MessageSearchRepository(
            dao = daoOverride ?: db.vaultTrashDao(),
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

    private fun seedBulkNonVaultedFiller(
        count: Int,
        startTimeMillis: Long,
    ) {
        db.runInTransaction {
            val sqliteDb = db.openHelper.writableDatabase
            val sql =
                """
                INSERT INTO message_meta (
                    thread_id, address, normalized_address, protocol, provider_message_id,
                    storage_state, timestamp_millis, is_read, display_title, preview_summary,
                    attachment_count, mms_photo_count, is_outbound, sim_slot, subscription_id,
                    created_at_millis, updated_at_millis
                ) VALUES (?, ?, ?, 'SMS', ?, 'PROVIDER_BACKED', ?, 1, ?, 'filler body', 0, 0, 0, 0, -1, ?, ?)
                """.trimIndent()
            val stmt = sqliteDb.compileStatement(sql)
            for (i in 1..count) {
                val ts = startTimeMillis + i.toLong()
                val address = "+1555020${(i % 25).toString().padStart(4, '0')}"
                stmt.clearBindings()
                stmt.bindLong(1, 90_000L + (i % 25))
                stmt.bindString(2, address)
                stmt.bindString(3, address)
                stmt.bindLong(4, nextProviderMessageId++)
                stmt.bindLong(5, ts)
                stmt.bindString(6, "Filler ${i % 25}")
                stmt.bindLong(7, ts)
                stmt.bindLong(8, ts)
                stmt.executeInsert()
            }
        }
    }

    private fun seedBulkMessagesForSingleSender(
        count: Int,
        startTimeMillis: Long,
        threadId: Long,
        address: String,
        displayTitle: String,
    ) {
        val normalized = SenderAddressNormalizer.DEFAULT.normalize(address)
        db.runInTransaction {
            val sqliteDb = db.openHelper.writableDatabase
            val sql =
                """
                INSERT INTO message_meta (
                    thread_id, address, normalized_address, protocol, provider_message_id,
                    storage_state, timestamp_millis, is_read, display_title, preview_summary,
                    attachment_count, mms_photo_count, is_outbound, sim_slot, subscription_id,
                    created_at_millis, updated_at_millis
                ) VALUES (?, ?, ?, 'SMS', ?, 'PROVIDER_BACKED', ?, 1, ?, 'body', 0, 0, 0, 0, -1, ?, ?)
                """.trimIndent()
            val stmt = sqliteDb.compileStatement(sql)
            for (i in 1..count) {
                val ts = startTimeMillis + i.toLong()
                stmt.clearBindings()
                stmt.bindLong(1, threadId)
                stmt.bindString(2, address)
                stmt.bindString(3, normalized)
                stmt.bindLong(4, nextProviderMessageId++)
                stmt.bindLong(5, ts)
                stmt.bindString(6, displayTitle)
                stmt.bindLong(7, ts)
                stmt.bindLong(8, ts)
                stmt.executeInsert()
            }
        }
    }

    private class FakeSearchContactsResolver(
        private val permissionGranted: Boolean,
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
            val digits = needle.filter { it.isDigit() }
            return contacts
                .filter { contact ->
                    contact.displayName.contains(needle, ignoreCase = true) ||
                        contact.phoneNumber.contains(needle, ignoreCase = true) ||
                        (digits.length >= 2 && contact.phoneNumber.filter { it.isDigit() }.contains(digits))
                }.take(limit)
        }

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
    }
}
