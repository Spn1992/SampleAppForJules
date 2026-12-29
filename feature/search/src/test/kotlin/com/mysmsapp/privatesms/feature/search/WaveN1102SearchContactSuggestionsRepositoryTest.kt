package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1102SearchContactSuggestionsRepositoryTest {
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
    fun loadSuggestedContacts_returnsRecentDistinctProviderBackedOrderedAndBounded() =
        runTest {
            val baseTime = 1_767_200_000_000L
            for (index in 1..12) {
                val address = "+1555010${index.toString().padStart(4, '0')}"
                seedMessage(
                    threadId = index.toLong(),
                    address = address,
                    displayTitle = "Contact $index",
                    timestampMillis = baseTime + (index * 1_000L),
                )
            }
            // Duplicate message for Contact 1 at newest timestamp should promote Contact 1 to top without duplicating it
            seedMessage(
                threadId = 1L,
                address = "+1 (555) 010-0001",
                displayTitle = "Contact 1",
                timestampMillis = baseTime + 50_000L,
            )

            val repo = createRepository(contactsResolver = EmptyContactsResolver)
            val suggested = repo.loadSuggestedContacts(limit = 10)

            assertEquals(10, suggested.size)
            assertEquals("Contact 1", suggested.first().displayName)
            assertEquals("Contact 12", suggested[1].displayName)
            assertEquals(10, suggested.map { it.normalizedAddress }.distinct().size)
        }

    @Test
    fun contactSuggestions_excludeVaultedPreRegisteredVaultOwnedAndTrashOwnedRows() =
        runTest {
            seedVaultAndTrashIsolationFixtures(now = 1_767_200_000_000L)

            val repo = createRepository(contactsResolver = EmptyContactsResolver)
            val suggested = repo.loadSuggestedContacts(limit = 10)
            assertEquals(listOf("Public Alice"), suggested.map { it.displayName })

            assertTrue(repo.loadMatchingContactSuggestions("Vaulted").isEmpty())
            assertTrue(repo.loadMatchingContactSuggestions("PreRegistered").isEmpty())
            assertTrue(repo.loadMatchingContactSuggestions("Trashed").isEmpty())
            assertTrue(repo.loadMatchingContactSuggestions("5550102222").isEmpty())
            assertEquals(listOf("Public Alice"), repo.loadMatchingContactSuggestions("Alice").map { it.displayName })
        }

    @Test
    fun contactSuggestions_failClosedOnCorruptPreRegisteredJsonAndDaoException() =
        runTest {
            val now = 1_767_200_000_000L
            seedMessage(
                threadId = 20L,
                address = "+15550106666",
                displayTitle = "Public Bob",
                timestampMillis = now,
            )
            // Case 1: Malformed JSON in VaultPreRegisteredContactsStore
            db.appMetadataDao().upsertValue(
                key = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                value = "{corrupt-json",
                nowMillis = now,
            )
            val repo = createRepository(contactsResolver = EmptyContactsResolver)
            assertTrue(repo.loadSuggestedContacts().isEmpty())
            assertTrue(repo.loadMatchingContactSuggestions("Bob").isEmpty())

            // Case 2: Throwing VaultTrashDao.getAllVaultedThreads()
            val throwingDao =
                object : VaultTrashDao by db.vaultTrashDao() {
                    override suspend fun getAllVaultedThreads(): List<VaultedThreadEntity> = error("Simulated DB error")
                }
            val throwingRepo = createRepository(daoOverride = throwingDao, contactsResolver = EmptyContactsResolver)
            assertTrue(throwingRepo.loadSuggestedContacts().isEmpty())
            assertTrue(throwingRepo.loadMatchingContactSuggestions("Bob").isEmpty())
        }

    @Test
    fun contactSuggestions_enrichViaBatchContactsResolverAndFallbackWhenPermissionDenied() =
        runTest {
            val now = 1_767_200_000_000L
            seedMessage(
                threadId = 30L,
                address = "+15550107777",
                displayTitle = "+15550107777",
                timestampMillis = now,
            )
            val elenaSummary =
                ContactSummary(
                    displayName = "Elena Vance",
                    phoneNumber = "+15550107777",
                    photoThumbnailUri = "content://contacts/photo/301",
                )
            val grantedResolver =
                FakeBatchContactsResolver(
                    permissionGranted = true,
                    summariesByAddress = mapOf("+15550107777" to elenaSummary),
                )
            val enrichedRepo = createRepository(contactsResolver = grantedResolver)
            val enriched = enrichedRepo.loadSuggestedContacts(limit = 10)
            assertEquals(1, enriched.size)
            assertEquals("Elena Vance", enriched.first().displayName)
            assertEquals("content://contacts/photo/301", enriched.first().photoThumbnailUri)
            assertEquals("+15550107777", enriched.first().filterQueryValue)
            assertEquals(1, grantedResolver.batchLookupCalls)

            // Live match finds enriched name even though local display_title was raw number
            val liveMatches = enrichedRepo.loadMatchingContactSuggestions("Elena", limit = 3)
            assertEquals(listOf("Elena Vance"), liveMatches.map { it.displayName })

            // Permission denied falls back cleanly to local displayTitle / phone number
            val deniedResolver =
                FakeBatchContactsResolver(
                    permissionGranted = false,
                    summariesByAddress = mapOf("+15550107777" to elenaSummary),
                )
            val deniedRepo = createRepository(contactsResolver = deniedResolver)
            val fallback = deniedRepo.loadSuggestedContacts(limit = 10)
            assertEquals(1, fallback.size)
            assertEquals("+15550107777", fallback.first().displayName)
            assertNull(fallback.first().photoThumbnailUri)
        }

    @Test
    fun viewModel_wiresSuggestionsSelectionActiveRemovalAndSavedPresetRoundTrip() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            try {
                val now = 1_767_200_000_000L
                seedMessage(threadId = 40L, address = "+15550108888", displayTitle = "Maya Lin", timestampMillis = now)
                seedMessage(threadId = 41L, address = "+15550109999", displayTitle = "Noah Park", timestampMillis = now - 1_000L)

                val savedStore = SearchPreferencesAndSavedSearchStore(db.appMetadataDao())
                val viewModel = createViewModel(savedStore = savedStore, testDispatcher = testDispatcher)
                advanceUntilIdle()

                assertEquals(
                    listOf("Maya Lin", "Noah Park"),
                    viewModel.uiState.value.suggestedContacts
                        .map { it.displayName },
                )

                // Typing partial name populates live matchingContactSuggestions
                viewModel.onQueryChange("May")
                advanceUntilIdle()
                assertEquals(
                    listOf("Maya Lin"),
                    viewModel.uiState.value.matchingContactSuggestions
                        .map { it.displayName },
                )

                // Selecting contact applies contactFilter, clears live strip, and filters results
                viewModel.selectContactSuggestion(
                    viewModel.uiState.value.matchingContactSuggestions
                        .first(),
                )
                advanceUntilIdle()
                assertEquals("Maya Lin", viewModel.uiState.value.filters.contactFilter)
                assertTrue(
                    viewModel.uiState.value.matchingContactSuggestions
                        .isEmpty(),
                )
                assertEquals(
                    listOf(40L),
                    viewModel.uiState.value.results
                        .map { it.threadId },
                )

                // Save preset and verify contactFilter round-trips cleanly
                viewModel.saveCurrentSearch("Maya messages")
                advanceUntilIdle()
                val saved = savedStore.getSavedSearches()
                assertEquals(1, saved.size)
                assertEquals("Maya Lin", saved.first().filters.contactFilter)

                // Removing active contact filter chip clears contactFilter
                viewModel.setContactFilter("")
                advanceUntilIdle()
                assertEquals("", viewModel.uiState.value.filters.contactFilter)
            } finally {
                Dispatchers.resetMain()
            }
        }

    private suspend fun seedVaultAndTrashIsolationFixtures(now: Long) {
        db.vaultTrashDao().upsertVaultedThread(
            VaultedThreadEntity(
                threadId = 10L,
                normalizedAddressKey = SenderAddressNormalizer.DEFAULT.normalize("+15550101111"),
                lockedAtMillis = now,
            ),
        )
        seedMessage(threadId = 10L, address = "+1 (555) 010-1111", displayTitle = "Vaulted Thread", timestampMillis = now - 100L)
        seedMessage(threadId = 11L, address = "+15550101111", displayTitle = "Vaulted Address Clone", timestampMillis = now - 90L)
        VaultPreRegisteredContactsStore(db.appMetadataDao()).registerContact(
            rawAddress = "+15550102222",
            displayName = "PreRegistered Vault",
            nowMillis = now,
        )
        seedMessage(threadId = 12L, address = "+1 (555) 010-2222", displayTitle = "PreRegistered Vault", timestampMillis = now - 80L)
        seedMessage(
            threadId = 13L,
            address = "+15550103333",
            displayTitle = "Vault Owned",
            timestampMillis = now - 70L,
            storageState = MessageStorageState.VAULT_OWNED,
        )
        seedMessage(
            threadId = 14L,
            address = "+15550104444",
            displayTitle = "Trashed Sender",
            timestampMillis = now - 60L,
            storageState = MessageStorageState.TRASH_OWNED,
        )
        seedMessage(threadId = 15L, address = "+15550105555", displayTitle = "Public Alice", timestampMillis = now - 50L)
    }

    private fun createViewModel(
        savedStore: SearchPreferencesAndSavedSearchStore,
        testDispatcher: CoroutineDispatcher,
    ): OfflineSearchViewModel =
        OfflineSearchViewModel(
            repository = createRepository(contactsResolver = EmptyContactsResolver),
            activeSimProvider = EmptyActiveSimProvider,
            ioDispatcher = testDispatcher,
            debounceMillis = 0L,
            contactsResolver = EmptyContactsResolver,
            savedSearchStore = savedStore,
            invalidationDebounceMillis = 0L,
        )

    private fun createRepository(
        daoOverride: VaultTrashDao? = null,
        contactsResolver: ContactsResolver = EmptyContactsResolver,
    ): MessageSearchRepository {
        val noOpSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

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
        timestampMillis: Long,
        storageState: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
    ) {
        val providerMessageId =
            if (storageState == MessageStorageState.PROVIDER_BACKED) {
                nextProviderMessageId++
            } else {
                null
            }
        val body = "Message for $displayTitle"
        val metaId =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = threadId,
                    address = address,
                    protocol = MessageProtocol.SMS,
                    providerMessageId = providerMessageId,
                    storageState = storageState,
                    timestampMillis = timestampMillis,
                    isRead = true,
                    displayTitle = displayTitle,
                    previewSummary = body,
                    createdAtMillis = timestampMillis,
                    updatedAtMillis = timestampMillis,
                ),
            )
        if (storageState == MessageStorageState.PROVIDER_BACKED) {
            db.boundedMessageQueryDao().upsertFtsEntry(
                MessageSearchFtsEntity(
                    rowId = metaId,
                    senderAddress = address,
                    displayTitle = displayTitle,
                    searchableBody = body,
                ),
            )
        }
    }

    private class FakeBatchContactsResolver(
        private val permissionGranted: Boolean,
        private val summariesByAddress: Map<String, ContactSummary>,
    ) : ContactsResolver {
        var batchLookupCalls: Int = 0
            private set

        override fun hasReadContactsPermission(): Boolean = permissionGranted

        override fun lookupByPhoneNumber(address: String): ContactSummary? = if (permissionGranted) summariesByAddress[address] else null

        override fun lookupBatchByPhoneNumbers(addresses: Collection<String>): Map<String, ContactSummary?> {
            batchLookupCalls++
            return super.lookupBatchByPhoneNumbers(addresses)
        }

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> = emptyList()

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
    }
}
