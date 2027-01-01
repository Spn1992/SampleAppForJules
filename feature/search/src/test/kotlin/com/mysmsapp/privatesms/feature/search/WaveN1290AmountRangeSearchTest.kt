package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1290AmountRangeSearchTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var repository: MessageSearchRepository

    @Before
    fun setUp() {
        Locale.setDefault(Locale.US)
        context = ApplicationProvider.getApplicationContext()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        val noOpSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit

                override fun refreshInboxIfAuthorized() = Unit
            }
        repository =
            MessageSearchRepository(
                dao = db.vaultTrashDao(),
                boundedQueryDao = db.boundedMessageQueryDao(),
                recentSearchQueryDao = db.recentSearchQueryDao(),
                classificationAuditDao = db.classificationAuditDao(),
                activeSimProvider = EmptyActiveSimProvider,
                starredMessageDao = db.starredMessageDao(),
                contactsResolver = EmptyContactsResolver,
                singleMessageOverrideDao = db.singleMessageOverrideDao(),
                appMetadataDao = db.appMetadataDao(),
                backgroundInboxSorter = noOpSorter,
                threadTriageStateDao = db.threadTriageStateDao(),
                database = db,
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun extractCurrencyAmounts_parsesIndianInternationalAndMultiAmountBodies() {
        assertEquals(listOf(125000.5), extractCurrencyAmounts("Debited Rs. 1,25,000.50 from A/c"))
        assertEquals(listOf(499.0), extractCurrencyAmounts("Paid ₹499 to Merchant"))
        assertEquals(listOf(25.0), extractCurrencyAmounts("Charged $25.00 on Card"))
        assertEquals(listOf(1200.75, 50.5), extractCurrencyAmounts("Transfer €1,200.75 and fee £50.5"))
        assertEquals(listOf(5000.0, 1500.25), extractCurrencyAmounts("5000 INR sent; bonus 1,500.25 rupees"))
        assertEquals(
            listOf(1200.0, 45000.0),
            extractCurrencyAmounts("Rs 1,200 debited. Avl Bal: INR 45,000.00"),
        )
        assertTrue(extractCurrencyAmounts("Your OTP is 482910. Do not share.").isEmpty())
        assertTrue(extractCurrencyAmounts("").isEmpty())
    }

    @Test
    fun normalizeAmountBounds_andActiveFilterCount_handleEdgeCases() {
        assertEquals(500.0 to 5000.0, normalizeAmountBounds(5000.0, 500.0))
        assertEquals(null to 500.0, normalizeAmountBounds(-10.0, 500.0))
        assertEquals(null to null, normalizeAmountBounds(Double.NaN, Double.POSITIVE_INFINITY))
        assertEquals(0.0 to null, normalizeAmountBounds(-0.0, null))

        assertEquals(0, SearchFilterCriteria().activeFilterCount)
        assertEquals(1, SearchFilterCriteria(amountOnly = true).activeFilterCount)
        assertEquals(1, SearchFilterCriteria(minAmount = 500.0).activeFilterCount)
        assertEquals(1, SearchFilterCriteria(maxAmount = 5000.0).activeFilterCount)
        assertEquals(1, SearchFilterCriteria(amountOnly = true, minAmount = 500.0, maxAmount = 5000.0).activeFilterCount)
        assertFalse(SearchFilterCriteria(minAmount = -5.0, maxAmount = Double.NaN).hasAmountRange)
    }

    @Test
    fun search_evaluatesInclusiveBoundsReversedBoundsMultiAmountsAndVaultExclusion() =
        runTest {
            val baseTime = 1_767_200_000_000L
            seedAmountFixture(db, baseTime)

            val under500 =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(maxAmount = 500.0),
                    nowMillis = baseTime,
                    pageSize = 20,
                )
            assertEquals(setOf(1L, 2L), under500.records.map { it.providerMessageId }.toSet())

            val midRange =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(minAmount = 500.0, maxAmount = 5000.0),
                    nowMillis = baseTime,
                    pageSize = 20,
                )
            assertEquals(setOf(2L, 3L, 4L), midRange.records.map { it.providerMessageId }.toSet())

            val reversedMid =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(minAmount = 5000.0, maxAmount = 500.0),
                    nowMillis = baseTime,
                    pageSize = 20,
                )
            assertEquals(setOf(2L, 3L, 4L), reversedMid.records.map { it.providerMessageId }.toSet())

            val over5000 =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(minAmount = 5000.0),
                    nowMillis = baseTime,
                    pageSize = 20,
                )
            assertEquals(setOf(4L, 5L), over5000.records.map { it.providerMessageId }.toSet())

            val balanceMatch =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(minAmount = 40000.0, maxAmount = 50000.0),
                    nowMillis = baseTime,
                    pageSize = 20,
                )
            assertEquals(setOf(4L), balanceMatch.records.map { it.providerMessageId }.toSet())
        }

    @Test
    fun search_groupedByConversations_reconcilesAmountRangeAccurately() =
        runTest {
            val baseTime = 1_767_200_000_000L
            seedAmountFixture(db, baseTime)

            val grouped =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters =
                        SearchFilterCriteria(
                            minAmount = 100000.0,
                            resultGrouping = SearchResultGrouping.CONVERSATIONS,
                        ),
                    nowMillis = baseTime,
                    pageSize = 20,
                )
            assertEquals(listOf(105L), grouped.conversationGroups.map { it.threadId })
        }

    @Test
    fun savedSearchStore_roundTripsAmountBoundsAndDecodesLegacyPresets() =
        runTest {
            val store = SearchPreferencesAndSavedSearchStore(db.appMetadataDao(), context.resources)
            val saved =
                requireNotNull(
                    store.saveSearch(
                        name = "High value",
                        query = "debited",
                        filters = SearchFilterCriteria(minAmount = 5000.0, maxAmount = 500.0),
                    ),
                )
            val restored = store.observeSavedSearches().first()
            assertEquals(1, restored.size)
            assertEquals(500.0, restored.first().filters.minAmount)
            assertEquals(5000.0, restored.first().filters.maxAmount)
            val subtitle = formatSavedSearchSubtitle(context.resources, saved)
            assertTrue(subtitle.contains("500"))
            assertTrue(subtitle.contains("5,000"))

            val legacyJson =
                """
                [
                  {
                    "id": "legacy-1",
                    "name": "Legacy amounts",
                    "query": "",
                    "createdAt": 1700000000000,
                    "amountOnly": true
                  }
                ]
                """.trimIndent()
            db.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = SearchPreferencesAndSavedSearchStore.KEY_SAVED_SEARCHES,
                    metadataValue = legacyJson,
                    createdAtEpochMillis = 1_700_000_000_000L,
                    updatedAtEpochMillis = 1_700_000_000_000L,
                ),
            )
            val reloadedStore = SearchPreferencesAndSavedSearchStore(db.appMetadataDao(), context.resources)
            val legacyPresets = reloadedStore.observeSavedSearches().first()
            assertEquals(1, legacyPresets.size)
            assertTrue(legacyPresets.first().filters.amountOnly)
            assertNull(legacyPresets.first().filters.minAmount)
            assertNull(legacyPresets.first().filters.maxAmount)
            assertNull(legacyPresets.first().filters.currencyCode)
        }

    @Test
    fun extractCurrencyAmountEntries_parsesPrefixesAndSuffixesAcrossSupportedCurrencies() {
        assertEquals(
            listOf(
                CurrencyAmountMatch(25.0, "USD"),
                CurrencyAmountMatch(25.5, "USD"),
                CurrencyAmountMatch(19.99, "EUR"),
                CurrencyAmountMatch(40.0, "GBP"),
                CurrencyAmountMatch(25.0, "INR"),
            ),
            extractCurrencyAmountEntries("Paid $25, refunded 25.50 USD, fee 19.99 EUR, bill 40 GBP, cashback 25 INR"),
        )
        assertEquals(
            listOf(
                CurrencyAmountMatch(120.0, "USD"),
                CurrencyAmountMatch(80.25, "EUR"),
                CurrencyAmountMatch(60.0, "GBP"),
                CurrencyAmountMatch(125000.5, "INR"),
            ),
            extractCurrencyAmountEntries("USD 120, EUR 80.25, GBP 60, Rs. 1,25,000.50"),
        )
        assertTrue(extractCurrencyAmountEntries("Delivered in 2 hours 5 minutes").isEmpty())
    }

    @Test
    fun search_filtersByCurrencyAndMatchesAnyCurrencyWhenUnset() =
        runTest {
            val baseTime = 1_767_200_000_000L
            seedMultiCurrencyFixture(db, baseTime)

            val usdUnder50 =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(minAmount = 0.0, maxAmount = 50.0, currencyCode = "USD"),
                    nowMillis = baseTime,
                    pageSize = 20,
                )
            assertEquals(setOf(201L, 202L), usdUnder50.records.map { it.providerMessageId }.toSet())

            val anyUnder50 =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(minAmount = 0.0, maxAmount = 50.0, currencyCode = null),
                    nowMillis = baseTime,
                    pageSize = 20,
                )
            assertEquals(setOf(201L, 202L, 203L, 204L, 205L, 206L), anyUnder50.records.map { it.providerMessageId }.toSet())

            val eurOnly =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(currencyCode = "EUR"),
                    nowMillis = baseTime,
                    pageSize = 20,
                )
            assertEquals(setOf(205L), eurOnly.records.map { it.providerMessageId }.toSet())
            assertEquals(1, SearchFilterCriteria(currencyCode = "EUR").activeFilterCount)
        }

    @Test
    fun savedSearchStore_roundTripsCurrencyCodeAndFormatsToken() =
        runTest {
            val store = SearchPreferencesAndSavedSearchStore(db.appMetadataDao(), context.resources)
            val saved =
                requireNotNull(
                    store.saveSearch(
                        name = "USD small charges",
                        query = "",
                        filters = SearchFilterCriteria(minAmount = 0.0, maxAmount = 50.0, currencyCode = "usd"),
                    ),
                )
            val restored = store.observeSavedSearches().first()
            assertEquals(1, restored.size)
            assertEquals("USD", restored.first().filters.currencyCode)
            assertEquals(0.0, restored.first().filters.minAmount)
            assertEquals(50.0, restored.first().filters.maxAmount)
            val subtitle = formatSavedSearchSubtitle(context.resources, saved)
            assertTrue(subtitle.contains("USD"))
            assertTrue(subtitle.contains("50"))
        }

    @Test
    fun parseAmountBoundInput_andFormatEditableAmountBound_handleCommaAndDotLocales() {
        assertEquals(AmountBoundInputResult.Valid(12.5), parseAmountBoundInput("12,50", Locale.GERMANY))
        assertEquals(AmountBoundInputResult.Valid(1200.5), parseAmountBoundInput("1.200,50", Locale.GERMANY))
        assertEquals(AmountBoundInputResult.Invalid, parseAmountBoundInput("12,5,0", Locale.GERMANY))
        assertEquals(AmountBoundInputResult.Invalid, parseAmountBoundInput("12.50", Locale.GERMANY))
        assertEquals(AmountBoundInputResult.Invalid, parseAmountBoundInput("12,5.0", Locale.GERMANY))
        assertEquals("12,5", formatEditableAmountBound(12.5, Locale.GERMANY))

        assertEquals(AmountBoundInputResult.Valid(12.5), parseAmountBoundInput("12.50", Locale.US))
        assertEquals(AmountBoundInputResult.Valid(125000.5), parseAmountBoundInput("1,25,000.50", Locale.US))
        assertEquals(AmountBoundInputResult.Invalid, parseAmountBoundInput("12,50", Locale.US))
        assertEquals(AmountBoundInputResult.Invalid, parseAmountBoundInput("12.5.0", Locale.US))
        assertEquals(AmountBoundInputResult.Invalid, parseAmountBoundInput("-50", Locale.US))
        assertEquals("12.5", formatEditableAmountBound(12.5, Locale.US))

        assertEquals(AmountBoundInputResult.Valid(1200.5), parseAmountBoundInput("1 200,50", Locale.FRANCE))
    }

    @Test
    fun search_matchesEuropeanDecimalCommaAndDotGroupedAmountsUnderGermanyAndUsLocales() =
        runTest {
            val baseTime = 1_767_200_000_000L
            seedEuropeanAmountFixture(db, baseTime)
            val originalLocale = Locale.getDefault()
            try {
                for (locale in listOf(Locale.GERMANY, Locale.US)) {
                    Locale.setDefault(locale)
                    val smallEurFlat =
                        repository.searchFilteredInboxMessagesWithMetadata(
                            rawQuery = "",
                            filters = SearchFilterCriteria(minAmount = 10.0, maxAmount = 20.0, currencyCode = "EUR"),
                            nowMillis = baseTime,
                            pageSize = 20,
                        )
                    assertEquals(setOf(301L, 302L, 303L), smallEurFlat.records.map { it.providerMessageId }.toSet())

                    val largeEurGrouped =
                        repository.searchFilteredInboxMessagesWithMetadata(
                            rawQuery = "",
                            filters =
                                SearchFilterCriteria(
                                    minAmount = 1000.0,
                                    maxAmount = 2000.0,
                                    currencyCode = "EUR",
                                    resultGrouping = SearchResultGrouping.CONVERSATIONS,
                                ),
                            nowMillis = baseTime,
                            pageSize = 20,
                        )
                    assertEquals(setOf(404L, 405L), largeEurGrouped.conversationGroups.map { it.threadId }.toSet())
                }
            } finally {
                Locale.setDefault(originalLocale)
            }
        }
}

private suspend fun seedMultiCurrencyFixture(
    db: PrivateSmsDatabase,
    baseTime: Long,
) {
    val rows =
        listOf(
            SeedRow(201L, 301L, "Card charged $25 at Diner", MessageStorageState.PROVIDER_BACKED),
            SeedRow(202L, 302L, "International charge 25 USD approved", MessageStorageState.PROVIDER_BACKED),
            SeedRow(203L, 303L, "UPI payment ₹25 to Tea Shop", MessageStorageState.PROVIDER_BACKED),
            SeedRow(204L, 304L, "Wallet debit 25 INR completed", MessageStorageState.PROVIDER_BACKED),
            SeedRow(205L, 305L, "Subscription 30 EUR billed", MessageStorageState.PROVIDER_BACKED),
            SeedRow(206L, 306L, "Transit 40 GBP charged", MessageStorageState.PROVIDER_BACKED),
            SeedRow(207L, 307L, "Hotel deposit $75.00 held", MessageStorageState.PROVIDER_BACKED),
        )
    rows.forEachIndexed { index, row ->
        val ts = baseTime - index * 1_000L
        val address = "FX-BANK-${row.providerId}"
        val title = "FX Bank ${row.providerId}"
        val metaId =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = row.threadId,
                    address = address,
                    protocol = MessageProtocol.SMS,
                    providerMessageId = row.providerId,
                    storageState = row.state,
                    timestampMillis = ts,
                    isRead = true,
                    displayTitle = title,
                    previewSummary = row.body,
                    createdAtMillis = ts,
                    updatedAtMillis = ts,
                ),
            )
        db.vaultTrashDao().upsertFtsEntry(
            MessageSearchFtsEntity(
                rowId = metaId,
                senderAddress = address,
                displayTitle = title,
                searchableBody = row.body,
            ),
        )
    }
}

private suspend fun seedAmountFixture(
    db: PrivateSmsDatabase,
    baseTime: Long,
) {
    val rows =
        listOf(
            SeedRow(1L, 101L, "Paid $25.00 at Cafe", MessageStorageState.PROVIDER_BACKED),
            SeedRow(2L, 102L, "UPI payment of ₹500 successful", MessageStorageState.PROVIDER_BACKED),
            SeedRow(3L, 103L, "Card charged €1,200.50", MessageStorageState.PROVIDER_BACKED),
            SeedRow(4L, 104L, "Rs 1,200 debited. Avl Bal: INR 45,000.00", MessageStorageState.PROVIDER_BACKED),
            SeedRow(5L, 105L, "NEFT Rs. 1,25,000.50 credited", MessageStorageState.PROVIDER_BACKED),
            SeedRow(6L, 106L, "Your OTP is 482910 for login", MessageStorageState.PROVIDER_BACKED),
            SeedRow(7L, 107L, "Vault alert Rs. 2,500.00", MessageStorageState.VAULT_OWNED),
            SeedRow(8L, 108L, "Trashed alert Rs. 2,500.00", MessageStorageState.TRASH_OWNED),
        )
    rows.forEachIndexed { index, row ->
        val ts = baseTime - index * 1_000L
        val address = "AX-BANK-${row.providerId}"
        val title = "Bank ${row.providerId}"
        val metaId =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = row.threadId,
                    address = address,
                    protocol = MessageProtocol.SMS,
                    providerMessageId = row.providerId,
                    storageState = row.state,
                    timestampMillis = ts,
                    isRead = true,
                    displayTitle = title,
                    previewSummary = row.body,
                    createdAtMillis = ts,
                    updatedAtMillis = ts,
                ),
            )
        if (row.state == MessageStorageState.PROVIDER_BACKED) {
            db.vaultTrashDao().upsertFtsEntry(
                MessageSearchFtsEntity(
                    rowId = metaId,
                    senderAddress = address,
                    displayTitle = title,
                    searchableBody = row.body,
                ),
            )
        }
    }
}

private suspend fun seedEuropeanAmountFixture(
    db: PrivateSmsDatabase,
    baseTime: Long,
) {
    val rows =
        listOf(
            SeedRow(301L, 401L, "Card purchase €12,50 at Cafe", MessageStorageState.PROVIDER_BACKED),
            SeedRow(302L, 402L, "Receipt 12,50 € at Bakery", MessageStorageState.PROVIDER_BACKED),
            SeedRow(303L, 403L, "SEPA debit 12,50 EUR completed", MessageStorageState.PROVIDER_BACKED),
            SeedRow(304L, 404L, "Rent transfer €1.250,50 processed", MessageStorageState.PROVIDER_BACKED),
            SeedRow(305L, 405L, "Invoice 1 250,50 € paid", MessageStorageState.PROVIDER_BACKED),
            SeedRow(306L, 406L, "Security code 1250 for login", MessageStorageState.PROVIDER_BACKED),
        )
    rows.forEachIndexed { index, row ->
        val ts = baseTime - index * 1_000L
        val address = "EU-BANK-${row.providerId}"
        val title = "EU Bank ${row.providerId}"
        val metaId =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = row.threadId,
                    address = address,
                    protocol = MessageProtocol.SMS,
                    providerMessageId = row.providerId,
                    storageState = row.state,
                    timestampMillis = ts,
                    isRead = true,
                    displayTitle = title,
                    previewSummary = row.body,
                    createdAtMillis = ts,
                    updatedAtMillis = ts,
                ),
            )
        db.vaultTrashDao().upsertFtsEntry(
            MessageSearchFtsEntity(
                rowId = metaId,
                senderAddress = address,
                displayTitle = title,
                searchableBody = row.body,
            ),
        )
    }
}

private data class SeedRow(
    val providerId: Long,
    val threadId: Long,
    val body: String,
    val state: MessageStorageState,
)
