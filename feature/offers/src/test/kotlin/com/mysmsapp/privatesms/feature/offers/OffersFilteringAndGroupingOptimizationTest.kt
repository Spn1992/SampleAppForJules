package com.mysmsapp.privatesms.feature.offers

import com.mysmsapp.privatesms.core.database.ExtractedOfferDao
import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.ZoneOffset
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(ExperimentalCoroutinesApi::class)
class OffersFilteringAndGroupingOptimizationTest {
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun gridMode_skipsMerchantGroupingAcrossFilterUpdates_whilePreservingVisibleOffersAndCounts() =
        runTest(testDispatcher) {
            val dao = OptimizationFakeDao(TestFixtures.multiMerchantEntities())
            val spyMapper = RecordingOffersStateMapper()
            val viewModel =
                OffersViewModel(
                    extractedOfferDao = dao,
                    clockMillis = { TestFixtures.NOW_MILLIS },
                    zoneId = { ZoneOffset.UTC },
                    clockRefreshIntervalMillis = Long.MAX_VALUE,
                    computationDispatcher = testDispatcher,
                    mapper = spyMapper,
                )

            val collectJob = launch { viewModel.uiState.collect {} }
            advanceUntilIdle()

            assertEquals(OffersViewMode.GRID, viewModel.uiState.value.viewMode)
            assertTrue(
                viewModel.uiState.value.merchantGroups
                    .isEmpty(),
            )
            assertEquals(3, viewModel.uiState.value.activeCount)
            assertEquals(2, viewModel.uiState.value.expiredCount)
            assertEquals(3, viewModel.uiState.value.visibleOffers.size)

            viewModel.onQueryChange("off")
            viewModel.onSelectSort(OfferSortOption.MERCHANT_AZ)
            advanceUntilIdle()
            assertTrue(spyMapper.recordedCriteria.all { !it.includeMerchantGroups })
            assertTrue(
                viewModel.uiState.value.merchantGroups
                    .isEmpty(),
            )
            assertEquals(3, viewModel.uiState.value.visibleOffers.size)

            collectJob.cancel()
        }

    @Test
    fun switchingBetweenGridAndByMerchant_populatesAtomically_andCollapseSkipsRefiltering() =
        runTest(testDispatcher) {
            val dao = OptimizationFakeDao(TestFixtures.multiMerchantEntities())
            val spyMapper = RecordingOffersStateMapper()
            val observedStates = CopyOnWriteArrayList<OffersUiState>()
            val viewModel =
                OffersViewModel(
                    extractedOfferDao = dao,
                    clockMillis = { TestFixtures.NOW_MILLIS },
                    zoneId = { ZoneOffset.UTC },
                    clockRefreshIntervalMillis = Long.MAX_VALUE,
                    computationDispatcher = testDispatcher,
                    mapper = spyMapper,
                )

            val collectJob = launch { viewModel.uiState.collect { observedStates.add(it) } }
            advanceUntilIdle()

            viewModel.onSelectSort(OfferSortOption.MERCHANT_AZ)
            viewModel.onSelectViewMode(OffersViewMode.BY_MERCHANT)
            advanceUntilIdle()
            assertEquals(OffersViewMode.BY_MERCHANT, viewModel.uiState.value.viewMode)
            assertEquals(
                listOf("amazon", "swiggy"),
                viewModel.uiState.value.merchantGroups
                    .map { it.merchantKey },
            )
            assertEquals(
                listOf(1, 2),
                viewModel.uiState.value.merchantGroups
                    .map { it.offerCount },
            )
            assertTrue(
                "BY_MERCHANT emission must never expose empty merchantGroups when offers exist",
                observedStates
                    .filter { !it.isLoading && it.viewMode == OffersViewMode.BY_MERCHANT }
                    .all { it.merchantGroups.isNotEmpty() },
            )

            val filterCallsBeforeCollapse = spyMapper.recordedCriteria.size
            viewModel.onToggleMerchantGroup("swiggy")
            advanceUntilIdle()
            assertEquals(filterCallsBeforeCollapse, spyMapper.recordedCriteria.size)
            assertFalse(
                viewModel.uiState.value.merchantGroups
                    .first { it.merchantKey == "swiggy" }
                    .isExpanded,
            )

            viewModel.onSelectViewMode(OffersViewMode.GRID)
            advanceUntilIdle()
            assertEquals(OffersViewMode.GRID, viewModel.uiState.value.viewMode)
            assertTrue(
                viewModel.uiState.value.merchantGroups
                    .isEmpty(),
            )

            collectJob.cancel()
        }

    @Test
    fun scopedExpiredOfferClear_skipsMerchantGroupingAndAvailableBrands_whileClearingMatchingIds() =
        runTest(testDispatcher) {
            val dao = OptimizationFakeDao(TestFixtures.multiMerchantEntities())
            val spyMapper = RecordingOffersStateMapper()
            val viewModel =
                OffersViewModel(
                    extractedOfferDao = dao,
                    clockMillis = { TestFixtures.NOW_MILLIS },
                    zoneId = { ZoneOffset.UTC },
                    clockRefreshIntervalMillis = Long.MAX_VALUE,
                    computationDispatcher = testDispatcher,
                    mapper = spyMapper,
                )

            val collectJob = launch { viewModel.uiState.collect {} }
            advanceUntilIdle()

            // Stay on ALL_ACTIVE with a brand filter active so clearExpiredOffers falls through to mapper.filterSnapshot
            viewModel.onSelectBrand("myntra")
            advanceUntilIdle()
            spyMapper.recordedCriteria.clear()

            viewModel.clearExpiredOffers()
            advanceUntilIdle()

            val clearCriteria = spyMapper.recordedCriteria.first { it.selectedFilter == OfferFilterTab.EXPIRED }
            assertFalse(clearCriteria.includeMerchantGroups)
            assertFalse(clearCriteria.includeAvailableBrands)
            assertEquals(listOf("expired-myntra-1"), dao.lastDismissedScopedIds)

            collectJob.cancel()
        }

    @Test
    fun filterSnapshot_gatingFlagsControlMerchantGroupsAndAvailableBrandsWithoutAlteringVisibleOffers() {
        val snapshot =
            OffersUiStateMapper.mapEntities(
                entities = TestFixtures.multiMerchantEntities(),
                nowMillis = TestFixtures.NOW_MILLIS,
                zoneId = ZoneOffset.UTC,
                locale = Locale.US,
            )

        val full =
            OffersUiStateMapper.filterSnapshot(
                snapshot = snapshot,
                criteria =
                    OffersFilterCriteria(
                        query = "",
                        selectedFilter = OfferFilterTab.ALL_ACTIVE,
                        selectedSort = OfferSortOption.EXPIRING_SOONEST,
                        includeMerchantGroups = true,
                        includeAvailableBrands = true,
                    ),
            )
        val gridOnly =
            OffersUiStateMapper.filterSnapshot(
                snapshot = snapshot,
                criteria =
                    OffersFilterCriteria(
                        query = "",
                        selectedFilter = OfferFilterTab.ALL_ACTIVE,
                        selectedSort = OfferSortOption.EXPIRING_SOONEST,
                        includeMerchantGroups = false,
                        includeAvailableBrands = true,
                    ),
            )
        val idsOnly =
            OffersUiStateMapper.filterSnapshot(
                snapshot = snapshot,
                criteria =
                    OffersFilterCriteria(
                        query = "",
                        selectedFilter = OfferFilterTab.ALL_ACTIVE,
                        selectedSort = OfferSortOption.EXPIRING_SOONEST,
                        includeMerchantGroups = false,
                        includeAvailableBrands = false,
                    ),
            )

        assertEquals(full.visibleOffers, gridOnly.visibleOffers)
        assertEquals(full.availableBrands, gridOnly.availableBrands)
        assertTrue(full.merchantGroups.isNotEmpty())
        assertTrue(gridOnly.merchantGroups.isEmpty())

        assertEquals(full.visibleOffers, idsOnly.visibleOffers)
        assertTrue(idsOnly.merchantGroups.isEmpty())
        assertTrue(idsOnly.availableBrands.isEmpty())
    }

    @Test
    fun groupOffersByMerchant_alreadySortedMatchesDirectCall_andDirectCallStillSortsUnsortedInput() {
        val snapshot =
            OffersUiStateMapper.mapEntities(
                entities = TestFixtures.sortOrderEntities(),
                nowMillis = TestFixtures.NOW_MILLIS,
                zoneId = ZoneOffset.UTC,
                locale = Locale.US,
            )
        val unsorted = snapshot.activeItems.reversed()

        for (sortOption in OfferSortOption.entries) {
            val presorted = OffersUiStateMapper.sortOffers(unsorted, sortOption, Locale.US)
            val fromPresorted =
                OffersUiStateMapper.groupOffersByMerchant(
                    offers = presorted,
                    locale = Locale.US,
                    selectedSort = sortOption,
                    alreadySorted = true,
                )
            val fromUnsorted =
                OffersUiStateMapper.groupOffersByMerchant(
                    offers = unsorted,
                    locale = Locale.US,
                    selectedSort = sortOption,
                    alreadySorted = false,
                )
            assertEquals("Mismatch for $sortOption", fromUnsorted, fromPresorted)
        }
    }

    @Test
    fun sortOffersAndBrandCounts_preserveOrderingLocaleCaseInsensitivityAndZeroCountFallback() {
        val snapshot =
            OffersUiStateMapper.mapEntities(
                entities = TestFixtures.sortOrderEntities(),
                nowMillis = TestFixtures.NOW_MILLIS,
                zoneId = ZoneOffset.UTC,
                locale = Locale.US,
            )

        val expiringSoonest = OffersUiStateMapper.sortOffers(snapshot.activeItems, OfferSortOption.EXPIRING_SOONEST, Locale.US)
        assertEquals(
            listOf("zomato-soon", "swiggy-mid", "amazon-noexp-new", "swiggy-noexp-old"),
            expiringSoonest.map { it.offerId },
        )

        val newest = OffersUiStateMapper.sortOffers(snapshot.activeItems, OfferSortOption.NEWEST_RECEIVED, Locale.US)
        assertEquals(
            listOf("swiggy-mid", "amazon-noexp-new", "zomato-soon", "swiggy-noexp-old"),
            newest.map { it.offerId },
        )

        val merchantAz = OffersUiStateMapper.sortOffers(snapshot.activeItems, OfferSortOption.MERCHANT_AZ, Locale.US)
        assertEquals(
            listOf("amazon-noexp-new", "swiggy-mid", "swiggy-noexp-old", "zomato-soon"),
            merchantAz.map { it.offerId },
        )

        // Verify repeat brand accumulation and 0-count fallback when selectedBrand has 0 matches under query
        val filteredWithFallback =
            OffersUiStateMapper.filterSnapshot(
                snapshot = snapshot,
                criteria =
                    OffersFilterCriteria(
                        query = "SWIGGY",
                        selectedFilter = OfferFilterTab.ALL_ACTIVE,
                        selectedBrand = "amazon",
                    ),
            )
        assertEquals(
            listOf(
                OfferBrandOption("swiggy", "Swiggy", 2),
                OfferBrandOption("amazon", "Amazon", 0),
            ),
            filteredWithFallback.availableBrands,
        )
    }

    @Test
    fun sortOffers_respectsExplicitLocaleLowercaseRules() {
        val turkishLocale = Locale.forLanguageTag("tr-TR")
        val entities =
            listOf(
                TestFixtures.entity(
                    offerId = "offer-dotted-i",
                    merchantNormalized = "istanbul",
                    merchantDisplayName = "İstanbul",
                    expiryEpochMillis = TestFixtures.IN_FIVE_DAYS_MILLIS,
                    receivedAtEpochMillis = TestFixtures.NOW_MILLIS - 1_000L,
                ),
                TestFixtures.entity(
                    offerId = "offer-dotless-i",
                    merchantNormalized = "isparta",
                    merchantDisplayName = "Isparta",
                    expiryEpochMillis = TestFixtures.IN_FIVE_DAYS_MILLIS,
                    receivedAtEpochMillis = TestFixtures.NOW_MILLIS - 1_000L,
                ),
            )
        val snapshot = OffersUiStateMapper.mapEntities(entities, TestFixtures.NOW_MILLIS, ZoneOffset.UTC, turkishLocale)

        val sortedTurkish = OffersUiStateMapper.sortOffers(snapshot.activeItems, OfferSortOption.MERCHANT_AZ, turkishLocale)
        // In tr-TR: "İstanbul".lowercase(tr) = "istanbul" ('i' = U+0069), "Isparta".lowercase(tr) = "ısparta" ('ı' = U+0131)
        assertEquals(listOf("offer-dotted-i", "offer-dotless-i"), sortedTurkish.map { it.offerId })
    }
}

private object TestFixtures {
    const val NOW_MILLIS = 1_750_000_000_000L
    const val IN_ONE_DAY_MILLIS = NOW_MILLIS + 24L * 60L * 60L * 1000L
    const val IN_THREE_DAYS_MILLIS = NOW_MILLIS + 3L * 24L * 60L * 60L * 1000L
    const val IN_FIVE_DAYS_MILLIS = NOW_MILLIS + 5L * 24L * 60L * 60L * 1000L
    const val EXPIRED_YESTERDAY_MILLIS = NOW_MILLIS - 24L * 60L * 60L * 1000L

    fun multiMerchantEntities(): List<ExtractedOfferEntity> =
        listOf(
            entity("swiggy-1", "swiggy", "Swiggy", IN_THREE_DAYS_MILLIS, NOW_MILLIS - 1_000L),
            entity("swiggy-2", "swiggy", "Swiggy", IN_FIVE_DAYS_MILLIS, NOW_MILLIS - 2_000L),
            entity("amazon-1", "amazon", "Amazon", IN_FIVE_DAYS_MILLIS, NOW_MILLIS - 3_000L),
            entity("expired-myntra-1", "myntra", "Myntra", EXPIRED_YESTERDAY_MILLIS, NOW_MILLIS - 4_000L),
            entity("expired-zomato-1", "zomato", "Zomato", EXPIRED_YESTERDAY_MILLIS, NOW_MILLIS - 5_000L),
        )

    fun sortOrderEntities(): List<ExtractedOfferEntity> =
        listOf(
            entity("swiggy-mid", "swiggy", "Swiggy", IN_THREE_DAYS_MILLIS, NOW_MILLIS - 1_000L),
            entity("swiggy-noexp-old", "swiggy", "Swiggy", null, NOW_MILLIS - 50_000L),
            entity("zomato-soon", "zomato", "zomato", IN_ONE_DAY_MILLIS, NOW_MILLIS - 20_000L),
            entity("amazon-noexp-new", "amazon", "Amazon", null, NOW_MILLIS - 5_000L),
        )

    fun entity(
        offerId: String,
        merchantNormalized: String,
        merchantDisplayName: String,
        expiryEpochMillis: Long?,
        receivedAtEpochMillis: Long,
    ): ExtractedOfferEntity =
        ExtractedOfferEntity(
            offerId = offerId,
            sourceSmsId = "sms:$offerId",
            senderAddress = "AD-${merchantNormalized.uppercase(Locale.US)}",
            merchantNormalized = merchantNormalized,
            merchantDisplayName = merchantDisplayName,
            couponCode = "${merchantNormalized.uppercase(Locale.US)}20",
            discountSummary = "20% off",
            expiryEpochMillis = expiryEpochMillis,
            confidence = 0.95f,
            status = ExtractedOfferStatus.ACTIVE,
            sourceBodyPreview = "$merchantDisplayName 20% off",
            receivedAtEpochMillis = receivedAtEpochMillis,
            createdAtEpochMillis = NOW_MILLIS,
            updatedAtEpochMillis = NOW_MILLIS,
        )
}

private class RecordingOffersStateMapper : OffersStateMapper {
    val recordedCriteria = CopyOnWriteArrayList<OffersFilterCriteria>()

    override fun mapEntities(
        entities: List<ExtractedOfferEntity>,
        nowMillis: Long,
        zoneId: java.time.ZoneId,
        locale: Locale,
    ): MappedOffersSnapshot = OffersUiStateMapper.mapEntities(entities, nowMillis, zoneId, locale)

    override fun filterSnapshot(
        snapshot: MappedOffersSnapshot,
        query: String,
        selectedFilter: OfferFilterTab,
    ): FilteredOffersSnapshot = OffersUiStateMapper.filterSnapshot(snapshot, query, selectedFilter)

    override fun filterSnapshot(
        snapshot: MappedOffersSnapshot,
        criteria: OffersFilterCriteria,
    ): FilteredOffersSnapshot {
        recordedCriteria.add(criteria)
        return OffersUiStateMapper.filterSnapshot(snapshot, criteria)
    }

    override fun resolveSelectedOffer(
        snapshot: MappedOffersSnapshot,
        selectedOfferId: String?,
    ): OfferCardItem? = OffersUiStateMapper.resolveSelectedOffer(snapshot, selectedOfferId)
}

private class OptimizationFakeDao(
    initialEntities: List<ExtractedOfferEntity>,
) : ExtractedOfferDao {
    private val offersFlow = MutableStateFlow(initialEntities)

    @Volatile
    var lastDismissedScopedIds: List<String> = emptyList()

    override suspend fun insertAllIgnore(offers: List<ExtractedOfferEntity>) {
        offersFlow.value = offers
    }

    override suspend fun upsertAll(offers: List<ExtractedOfferEntity>) {
        offersFlow.value = offers
    }

    override fun observeOffers(limit: Int): Flow<List<ExtractedOfferEntity>> = offersFlow

    override suspend fun getAllOffersSnapshot(): List<ExtractedOfferEntity> = offersFlow.value

    override suspend fun getById(offerId: String): ExtractedOfferEntity? = offersFlow.value.firstOrNull { it.offerId == offerId }

    override suspend fun updateStatus(
        offerId: String,
        status: String,
        updatedAtEpochMillis: Long,
    ): Int = 1

    override suspend fun dismissExpiredActiveOffersByIds(
        offerIds: List<String>,
        nowMillis: Long,
        updatedAtEpochMillis: Long,
    ): List<String> {
        lastDismissedScopedIds = offerIds
        val idSet = offerIds.toSet()
        offersFlow.value =
            offersFlow.value.map { entity ->
                if (entity.offerId in idSet) {
                    entity.copy(status = ExtractedOfferStatus.DISMISSED, updatedAtEpochMillis = updatedAtEpochMillis)
                } else {
                    entity
                }
            }
        return offerIds
    }

    override suspend fun deleteBySourceSmsIds(smsIds: List<String>): Int = 0

    override suspend fun countAll(): Int = offersFlow.value.size
}
