package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BoundedMessageQueryDao
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ProviderBackedRecentSenderProjection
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

    @Test
    @Suppress("LongMethod")
    fun contactSuggestions_reuseCachedPoolAcrossConsecutiveKeystrokesUntilInvalidated() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            try {
                val now = 1_767_200_000_000L
                seedMessage(threadId = 50L, address = "+15550101001", displayTitle = "Alice Walker", timestampMillis = now)
                seedMessage(threadId = 51L, address = "+15550101002", displayTitle = "Bob Stone", timestampMillis = now - 1_000L)
                seedMessage(threadId = 52L, address = "+15550101003", displayTitle = "Charlie Fox", timestampMillis = now - 2_000L)

                val countingVaultDao = CountingVaultTrashDao(db.vaultTrashDao())
                val countingBoundedDao = CountingBoundedMessageQueryDao(db.boundedMessageQueryDao())
                val resolver =
                    FakeBatchContactsResolver(
                        permissionGranted = true,
                        summariesByAddress =
                            mapOf(
                                "+15550101001" to ContactSummary(displayName = "Alice Walker", phoneNumber = "+15550101001"),
                            ),
                    )
                val repo =
                    createRepository(
                        daoOverride = countingVaultDao,
                        boundedQueryDaoOverride = countingBoundedDao,
                        contactsResolver = resolver,
                    )

                // Warm pool via loadSuggestedContacts
                val initialSuggested = repo.loadSuggestedContacts(limit = 10)
                assertEquals(listOf("Alice Walker", "Bob Stone", "Charlie Fox"), initialSuggested.map { it.displayName })
                assertEquals(1, countingBoundedDao.recentSenderCalls)
                assertEquals(1, countingVaultDao.vaultedThreadCalls)
                assertEquals(1, resolver.batchLookupCalls)

                // Consecutive keystrokes must reuse the cached pool with zero additional DAO/vault/contacts calls
                assertEquals(
                    listOf("Alice Walker", "Charlie Fox"),
                    repo.loadMatchingContactSuggestions("A").map { it.displayName },
                )
                assertEquals(listOf("Alice Walker"), repo.loadMatchingContactSuggestions("Al").map { it.displayName })
                assertEquals(listOf("Alice Walker"), repo.loadMatchingContactSuggestions("Ali").map { it.displayName })
                assertEquals(listOf("Bob Stone"), repo.loadMatchingContactSuggestions("1002").map { it.displayName })
                assertTrue(repo.loadMatchingContactSuggestions("invoice-999").isEmpty())
                assertEquals(3, repo.loadSuggestedContacts(limit = 10).size)

                assertEquals(1, countingBoundedDao.recentSenderCalls)
                assertEquals(1, countingVaultDao.vaultedThreadCalls)
                assertEquals(1, resolver.batchLookupCalls)

                // End-to-end through OfflineSearchViewModel onQueryChange and setContactFilter
                val savedStore = SearchPreferencesAndSavedSearchStore(db.appMetadataDao())
                val viewModel =
                    OfflineSearchViewModel(
                        repository = repo,
                        activeSimProvider = EmptyActiveSimProvider,
                        ioDispatcher = testDispatcher,
                        debounceMillis = 0L,
                        contactsResolver = resolver,
                        savedSearchStore = savedStore,
                        invalidationDebounceMillis = 0L,
                    )
                advanceUntilIdle()
                val callsAfterVmInit = countingBoundedDao.recentSenderCalls

                viewModel.onQueryChange("B")
                advanceUntilIdle()
                viewModel.onQueryChange("Bo")
                advanceUntilIdle()
                viewModel.onQueryChange("Bob")
                advanceUntilIdle()
                assertEquals(
                    listOf("Bob Stone"),
                    viewModel.uiState.value.matchingContactSuggestions
                        .map { it.displayName },
                )

                viewModel.setContactFilter("Ch")
                advanceUntilIdle()
                viewModel.setContactFilter("Char")
                advanceUntilIdle()
                assertEquals(
                    listOf("Charlie Fox"),
                    viewModel.uiState.value.filterSheetContactSuggestions
                        .map { it.displayName },
                )

                assertEquals(callsAfterVmInit, countingBoundedDao.recentSenderCalls)
                assertEquals(1, resolver.batchLookupCalls)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun contactSuggestions_invalidateCacheOnMessageMetaVaultRulePreRegisteredAndPermissionChanges() =
        runTest {
            val now = 1_767_200_000_000L
            seedMessage(threadId = 60L, address = "+15550102001", displayTitle = "+15550102001", timestampMillis = now)
            seedMessage(threadId = 61L, address = "+15550102002", displayTitle = "Public Bob", timestampMillis = now - 1_000L)

            val countingBoundedDao = CountingBoundedMessageQueryDao(db.boundedMessageQueryDao())
            val resolver =
                FakeBatchContactsResolver(
                    permissionGranted = false,
                    summariesByAddress =
                        mapOf(
                            "+15550102001" to ContactSummary(displayName = "Elena Vance", phoneNumber = "+15550102001"),
                        ),
                )
            val repo =
                createRepository(
                    boundedQueryDaoOverride = countingBoundedDao,
                    contactsResolver = resolver,
                )

            // Warm cache with READ_CONTACTS denied
            assertEquals(listOf("+15550102001", "Public Bob"), repo.loadSuggestedContacts().map { it.displayName })
            assertEquals(1, countingBoundedDao.recentSenderCalls)

            // 1. Granting READ_CONTACTS invalidates cache and enriches displayName
            resolver.permissionGranted = true
            assertEquals(listOf("Elena Vance"), repo.loadMatchingContactSuggestions("Elena").map { it.displayName })
            assertEquals(2, countingBoundedDao.recentSenderCalls)

            // 2. Revoking READ_CONTACTS invalidates cache and falls back to local title
            resolver.permissionGranted = false
            assertTrue(repo.loadMatchingContactSuggestions("Elena").isEmpty())
            assertEquals(listOf("+15550102001"), repo.loadMatchingContactSuggestions("2001").map { it.displayName })
            assertEquals(3, countingBoundedDao.recentSenderCalls)

            // 3. Inserting into message_meta invalidates cache and surfaces new sender
            seedMessage(threadId = 62L, address = "+15550102003", displayTitle = "Public Carol", timestampMillis = now + 1_000L)
            assertEquals(listOf("Public Carol"), repo.loadMatchingContactSuggestions("Carol").map { it.displayName })
            assertEquals(4, countingBoundedDao.recentSenderCalls)

            // 4. Vaulting a thread invalidates cache and excludes it immediately
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 61L,
                    normalizedAddressKey = SenderAddressNormalizer.DEFAULT.normalize("+15550102002"),
                    lockedAtMillis = now + 2_000L,
                ),
            )
            assertTrue(repo.loadMatchingContactSuggestions("Bob").isEmpty())
            assertTrue(repo.loadSuggestedContacts().none { it.displayName == "Public Bob" })
            assertEquals(5, countingBoundedDao.recentSenderCalls)

            // 5. Adding a pre-registered vault contact in app_metadata invalidates cache and excludes it immediately
            VaultPreRegisteredContactsStore(db.appMetadataDao()).registerContact(
                rawAddress = "+15550102003",
                displayName = "Public Carol",
                nowMillis = now + 3_000L,
            )
            assertTrue(repo.loadMatchingContactSuggestions("Carol").isEmpty())
            assertTrue(repo.loadSuggestedContacts().none { it.displayName == "Public Carol" })
            assertEquals(6, countingBoundedDao.recentSenderCalls)
        }

    @Test
    fun contactSuggestions_warmCacheFailsClosedOnCorruptMetadataAndDaoException() =
        runTest {
            val now = 1_767_200_000_000L
            seedMessage(threadId = 70L, address = "+15550103001", displayTitle = "Public Bob", timestampMillis = now)

            var failVaultLookup = false
            val toggleVaultDao =
                object : VaultTrashDao by db.vaultTrashDao() {
                    override suspend fun getAllVaultedThreads(): List<VaultedThreadEntity> {
                        if (failVaultLookup) error("Simulated vault snapshot failure")
                        return db.vaultTrashDao().getAllVaultedThreads()
                    }
                }
            val repo = createRepository(daoOverride = toggleVaultDao, contactsResolver = EmptyContactsResolver)

            // Warm cache
            assertEquals(listOf("Public Bob"), repo.loadSuggestedContacts().map { it.displayName })
            assertEquals(listOf("Public Bob"), repo.loadMatchingContactSuggestions("Bob").map { it.displayName })

            // Case 1: Corrupt pre-registered JSON written after cache warm-up invalidates cache and fails closed
            db.appMetadataDao().upsertValue(
                key = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                value = "{corrupt-json",
                nowMillis = now + 1_000L,
            )
            assertTrue(repo.loadSuggestedContacts().isEmpty())
            assertTrue(repo.loadMatchingContactSuggestions("Bob").isEmpty())

            // Repair metadata so cache can repopulate
            db.appMetadataDao().upsertValue(
                key = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                value = "[]",
                nowMillis = now + 2_000L,
            )
            assertEquals(listOf("Public Bob"), repo.loadSuggestedContacts().map { it.displayName })

            // Case 2: DAO exception on reload clears/bypasses cache and fails closed
            failVaultLookup = true
            repo.invalidateContactSuggestionCache()
            assertTrue(repo.loadSuggestedContacts().isEmpty())
            assertTrue(repo.loadMatchingContactSuggestions("Bob").isEmpty())

            // Recovers cleanly once error clears (empty failure result was not cached)
            failVaultLookup = false
            assertEquals(listOf("Public Bob"), repo.loadMatchingContactSuggestions("Bob").map { it.displayName })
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
        boundedQueryDaoOverride: BoundedMessageQueryDao? = null,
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
            boundedQueryDao = boundedQueryDaoOverride ?: db.boundedMessageQueryDao(),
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

    private class CountingVaultTrashDao(
        private val delegate: VaultTrashDao,
    ) : VaultTrashDao by delegate {
        var vaultedThreadCalls: Int = 0
            private set

        override suspend fun getAllVaultedThreads(): List<VaultedThreadEntity> {
            vaultedThreadCalls++
            return delegate.getAllVaultedThreads()
        }
    }

    private class CountingBoundedMessageQueryDao(
        private val delegate: BoundedMessageQueryDao,
    ) : BoundedMessageQueryDao by delegate {
        var recentSenderCalls: Int = 0
            private set

        override suspend fun getRecentProviderBackedSenders(
            contactLikePattern: String?,
            hasExcludedVaultAddresses: Boolean,
            excludedVaultAddresses: List<String>,
            scanLimit: Int,
            limit: Int,
        ): List<ProviderBackedRecentSenderProjection> {
            recentSenderCalls++
            return delegate.getRecentProviderBackedSenders(
                contactLikePattern = contactLikePattern,
                hasExcludedVaultAddresses = hasExcludedVaultAddresses,
                excludedVaultAddresses = excludedVaultAddresses,
                scanLimit = scanLimit,
                limit = limit,
            )
        }
    }

    private class FakeBatchContactsResolver(
        var permissionGranted: Boolean,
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
