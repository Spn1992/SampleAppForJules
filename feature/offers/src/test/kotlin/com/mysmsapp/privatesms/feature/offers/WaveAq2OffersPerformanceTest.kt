package com.mysmsapp.privatesms.feature.offers

import com.mysmsapp.privatesms.core.database.ExtractedOfferDao
import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@OptIn(ExperimentalCoroutinesApi::class)
class WaveAq2OffersPerformanceTest {
    private val mainDispatcher = StandardTestDispatcher()
    private val istZone = ZoneId.of("Asia/Kolkata")
    private val baseNowMillis =
        LocalDate
            .of(2026, 12, 16)
            .atTime(12, 0)
            .atZone(istZone)
            .toInstant()
            .toEpochMilli()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun expiryDateFormatter_reusesCachedDateTimeFormatterPerLocale_andRespectsExplicitLocale() {
        val usFormatterFirst = OffersUiStateMapper.expiryDateFormatter(Locale.US)
        val usFormatterSecond = OffersUiStateMapper.expiryDateFormatter(Locale.US)
        val deFormatterFirst = OffersUiStateMapper.expiryDateFormatter(Locale.GERMANY)
        val deFormatterSecond = OffersUiStateMapper.expiryDateFormatter(Locale.GERMANY)

        assertSame(usFormatterFirst, usFormatterSecond)
        assertSame(deFormatterFirst, deFormatterSecond)
        assertNotSame(usFormatterFirst, deFormatterFirst)

        val nowMillis = Instant.parse("2026-03-01T10:00:00Z").toEpochMilli()
        val expiryMillis = Instant.parse("2026-03-25T10:00:00Z").toEpochMilli()
        val entity =
            sampleEntity(
                offerId = "offer-locale",
                merchant = "Swiggy",
                couponCode = "SAVE50",
                expiryEpochMillis = expiryMillis,
                status = ExtractedOfferStatus.ACTIVE,
            )
        val usLabel =
            OffersUiStateMapper
                .mapEntities(listOf(entity), nowMillis, ZoneId.of("UTC"), Locale.US)
                .activeItems
                .single()
                .expiryLabel
        val deLabel =
            OffersUiStateMapper
                .mapEntities(listOf(entity), nowMillis, ZoneId.of("UTC"), Locale.GERMANY)
                .activeItems
                .single()
                .expiryLabel

        assertEquals("Expires 25 Mar", usLabel)
        assertNotEquals(usLabel, deLabel)
    }

    @Test
    fun resolveSelectedOffer_resolvesOnDemandWithoutMapAllocation() {
        val snapshot = OffersUiStateMapper.mapEntities(sampleEntities(), baseNowMillis, istZone, Locale.US)

        assertNull(OffersUiStateMapper.resolveSelectedOffer(snapshot, null))
        assertEquals("offer-swiggy", OffersUiStateMapper.resolveSelectedOffer(snapshot, "offer-swiggy")?.offerId)
        assertEquals("offer-used", OffersUiStateMapper.resolveSelectedOffer(snapshot, "offer-used")?.offerId)
        assertNull(OffersUiStateMapper.resolveSelectedOffer(snapshot, "offer-unknown"))
    }

    @Test
    fun searchAndTabSwitches_doNotRetriggerEntityMapping() =
        runTest(mainDispatcher) {
            val clock = AtomicLong(baseNowMillis)
            val dao = FakeExtractedOfferDao(sampleEntities())
            val spyMapper = CountingOffersStateMapper()
            val viewModel = createTestViewModel(dao, clock, spyMapper)

            val collectJob = launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            assertEquals(1, spyMapper.mapEntitiesCount.get())
            assertEquals(1, spyMapper.filterSnapshotCount.get())
            assertEquals(2, viewModel.uiState.value.activeCount)
            assertEquals(1, viewModel.uiState.value.usedCount)

            // Search and tab switch (even with advancing clock) reuse mapped items without re-mapping entities
            clock.addAndGet(5_000L)
            viewModel.onQueryChange("MYNTRA20")
            advanceUntilIdle()
            assertEquals(1, spyMapper.mapEntitiesCount.get())
            assertEquals(2, spyMapper.filterSnapshotCount.get())
            assertEquals(
                listOf("offer-myntra"),
                viewModel.uiState.value.visibleOffers
                    .map { it.offerId },
            )

            clock.addAndGet(5_000L)
            viewModel.onSelectFilter(OfferFilterTab.USED)
            advanceUntilIdle()
            assertEquals(1, spyMapper.mapEntitiesCount.get())
            assertEquals(3, spyMapper.filterSnapshotCount.get())

            // Explicit clock refresh with a new timestamp DOES re-map entities
            clock.addAndGet(60_000L)
            viewModel.onRefreshClock()
            advanceUntilIdle()
            assertEquals(2, spyMapper.mapEntitiesCount.get())

            collectJob.cancel()
        }

    @Test
    fun selectOfferAndClearError_doNotRetriggerEntityMappingOrFiltering() =
        runTest(mainDispatcher) {
            val clock = AtomicLong(baseNowMillis)
            val dao = FakeExtractedOfferDao(sampleEntities())
            val spyMapper = CountingOffersStateMapper()
            val viewModel = createTestViewModel(dao, clock, spyMapper)

            val collectJob = launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            assertEquals(1, spyMapper.mapEntitiesCount.get())
            assertEquals(1, spyMapper.filterSnapshotCount.get())

            // Selecting/clearing an offer must NOT re-run entity mapping OR list filtering
            viewModel.onSelectOffer("offer-myntra")
            advanceUntilIdle()
            assertEquals(
                "offer-myntra",
                viewModel.uiState.value.selectedOffer
                    ?.offerId,
            )
            assertEquals(1, spyMapper.mapEntitiesCount.get())
            assertEquals(1, spyMapper.filterSnapshotCount.get())

            viewModel.onSelectOffer(null)
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.selectedOffer)
            assertEquals(1, spyMapper.mapEntitiesCount.get())
            assertEquals(1, spyMapper.filterSnapshotCount.get())

            // Mutation failure + clearError() must NOT re-run entity mapping OR list filtering
            dao.shouldFailUpdate = true
            viewModel.markAsUsed("offer-myntra")
            advanceUntilIdle()
            assertEquals("Could not update offer status.", viewModel.uiState.value.errorMessage)
            assertTrue(viewModel.uiState.value.canRetryLastMutation)
            assertEquals(1, spyMapper.mapEntitiesCount.get())
            assertEquals(1, spyMapper.filterSnapshotCount.get())

            viewModel.clearError()
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.errorMessage)
            assertEquals(1, spyMapper.mapEntitiesCount.get())
            assertEquals(1, spyMapper.filterSnapshotCount.get())

            collectJob.cancel()
        }

    @Test
    fun idleThirtyMinutesWithoutBoundaryCrossing_doesNotRemapEntities() =
        runTest(mainDispatcher) {
            val dao = FakeExtractedOfferDao(sampleEntities())
            val spyMapper = CountingOffersStateMapper()
            val viewModel =
                OffersViewModel(
                    extractedOfferDao = dao,
                    clockMillis = { baseNowMillis + testScheduler.currentTime },
                    zoneId = { istZone },
                    computationDispatcher = mainDispatcher,
                    mapper = spyMapper,
                )

            val collectJob = launch { viewModel.uiState.collect {} }
            runCurrent()
            assertEquals(1, spyMapper.mapEntitiesCount.get())
            assertEquals(2, viewModel.uiState.value.activeCount)

            // Advance virtual time by 30 minutes with no expiry/72h/midnight boundary crossed.
            // Unconditional 60-second polling would have triggered 31 mapEntities calls.
            advanceTimeBy(30L * 60L * 1_000L)
            runCurrent()
            assertEquals(1, spyMapper.mapEntitiesCount.get())

            collectJob.cancel()
        }

    @Test
    fun boundaryDrivenScheduler_updatesUiStateAt72HourMidnightAndExactExpiryWithoutManualRefresh() =
        runTest(mainDispatcher) {
            val startMillis = istDecemberMillis(day = 16, hour = 14)
            val expiryMillis = istDecemberMillis(day = 19, hour = 18) // 76 hours after startMillis
            val offer = sampleEntity("offer-boundary", "Myntra", "BOUNDARY20", expiryMillis, ExtractedOfferStatus.ACTIVE)
            val spyMapper = CountingOffersStateMapper()
            val viewModel =
                OffersViewModel(
                    extractedOfferDao = FakeExtractedOfferDao(listOf(offer)),
                    clockMillis = { startMillis + testScheduler.currentTime },
                    zoneId = { istZone },
                    computationDispatcher = mainDispatcher,
                    mapper = spyMapper,
                )

            val collectJob = launch { viewModel.uiState.collect {} }
            runCurrent()
            val initialOffer =
                viewModel.uiState.value.visibleOffers
                    .single()
            assertEquals(1, spyMapper.mapEntitiesCount.get())
            assertEquals(0, viewModel.uiState.value.expiringSoonCount)
            assertFalse(initialOffer.isExpiringSoon)
            assertEquals("3 days left", initialOffer.expiryLabel)

            // 1. Advance 4h to exact 72-hour expiring-soon boundary (Dec 16 18:00 IST)
            advanceTimeBy(4L * 3_600_000L)
            runCurrent()
            assertEquals(2, spyMapper.mapEntitiesCount.get())
            assertEquals(1, viewModel.uiState.value.expiringSoonCount)
            assertTrue(
                viewModel.uiState.value.visibleOffers
                    .single()
                    .isExpiringSoon,
            )

            // 2. Advance 6h to local midnight (Dec 17 00:00 IST)
            advanceTimeBy(6L * 3_600_000L)
            runCurrent()
            assertEquals(3, spyMapper.mapEntitiesCount.get())
            assertEquals(
                "2 days left",
                viewModel.uiState.value.visibleOffers
                    .single()
                    .expiryLabel,
            )

            // 3. Advance 48h across Dec 18 00:00 and Dec 19 00:00 midnights -> "Expires tonight"
            advanceTimeBy(48L * 3_600_000L)
            runCurrent()
            val featuredTonight = viewModel.uiState.value.expiringTonightFeatured
            assertEquals(5, spyMapper.mapEntitiesCount.get())
            assertNotNull(featuredTonight)
            assertEquals("Expires tonight", featuredTonight?.expiryLabel)

            // 4. Advance 18h to exact expiry timestamp (Dec 19 18:00 IST)
            advanceTimeBy(18L * 3_600_000L)
            runCurrent()
            assertEquals(6, spyMapper.mapEntitiesCount.get())
            assertEquals(0, viewModel.uiState.value.activeCount)
            assertEquals(1, viewModel.uiState.value.expiredCount)
            assertNull(viewModel.uiState.value.expiringTonightFeatured)

            // 5. No future boundaries remain: advancing another 48h causes zero remaps
            advanceTimeBy(48L * 3_600_000L)
            runCurrent()
            assertEquals(6, spyMapper.mapEntitiesCount.get())

            collectJob.cancel()
        }

    private fun istDecemberMillis(
        day: Int,
        hour: Int,
    ): Long =
        LocalDate
            .of(2026, 12, day)
            .atTime(hour, 0)
            .atZone(istZone)
            .toInstant()
            .toEpochMilli()

    private fun createTestViewModel(
        dao: ExtractedOfferDao,
        clock: AtomicLong,
        spyMapper: CountingOffersStateMapper,
    ): OffersViewModel =
        OffersViewModel(
            extractedOfferDao = dao,
            clockMillis = { clock.get() },
            zoneId = { istZone },
            clockRefreshIntervalMillis = Long.MAX_VALUE,
            computationDispatcher = mainDispatcher,
            mapper = spyMapper,
        )

    @Test
    fun mappingAndFiltering_executeOffMainThreadOnComputationDispatcher() =
        runTest(mainDispatcher) {
            val workerExecutor =
                Executors.newSingleThreadExecutor { runnable ->
                    Thread(runnable, "offers-computation-worker")
                }
            val workerDispatcher = workerExecutor.asCoroutineDispatcher()
            try {
                val dao = FakeExtractedOfferDao(sampleEntities())
                val spyMapper = CountingOffersStateMapper()
                val viewModel =
                    OffersViewModel(
                        extractedOfferDao = dao,
                        clockMillis = { baseNowMillis },
                        zoneId = { istZone },
                        clockRefreshIntervalMillis = Long.MAX_VALUE,
                        computationDispatcher = workerDispatcher,
                        mapper = spyMapper,
                    )

                val collectJob = launch { viewModel.uiState.collect {} }
                waitUntil(this) { !viewModel.uiState.value.isLoading }

                viewModel.onQueryChange("Swiggy")
                waitUntil(this) { viewModel.uiState.value.query == "Swiggy" }

                assertTrue("Expected mapThreads to be non-empty", spyMapper.mapThreads.isNotEmpty())
                assertTrue("Expected filterThreads to be non-empty", spyMapper.filterThreads.isNotEmpty())
                assertTrue(
                    "Expected mapEntities on offers-computation-worker, got ${spyMapper.mapThreads}",
                    spyMapper.mapThreads.all { it.startsWith("offers-computation-worker") },
                )
                assertTrue(
                    "Expected filterSnapshot on offers-computation-worker, got ${spyMapper.filterThreads}",
                    spyMapper.filterThreads.all { it.startsWith("offers-computation-worker") },
                )

                collectJob.cancel()
            } finally {
                workerDispatcher.close()
                workerExecutor.shutdownNow()
            }
        }

    private fun waitUntil(
        scope: TestScope,
        timeoutMillis: Long = 3_000L,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (!condition() && System.currentTimeMillis() < deadline) {
            scope.advanceUntilIdle()
            Thread.sleep(10L)
        }
        assertTrue("Condition was not satisfied within ${timeoutMillis}ms", condition())
    }

    private fun sampleEntities(): List<ExtractedOfferEntity> {
        val endOfToday =
            LocalDate
                .of(2026, 12, 16)
                .atTime(23, 59, 59)
                .atZone(istZone)
                .toInstant()
                .toEpochMilli()
        val tenDaysLater =
            LocalDate
                .of(2026, 12, 26)
                .atTime(23, 59, 59)
                .atZone(istZone)
                .toInstant()
                .toEpochMilli()
        return listOf(
            sampleEntity(
                offerId = "offer-swiggy",
                merchant = "Swiggy",
                couponCode = "SWIGGY150",
                expiryEpochMillis = endOfToday,
                status = ExtractedOfferStatus.ACTIVE,
            ),
            sampleEntity(
                offerId = "offer-myntra",
                merchant = "Myntra",
                couponCode = "MYNTRA20",
                expiryEpochMillis = tenDaysLater,
                status = ExtractedOfferStatus.ACTIVE,
            ),
            sampleEntity(
                offerId = "offer-used",
                merchant = "Zomato",
                couponCode = "ZOMATO100",
                expiryEpochMillis = tenDaysLater,
                status = ExtractedOfferStatus.USED,
            ),
        )
    }

    private fun sampleEntity(
        offerId: String,
        merchant: String,
        couponCode: String,
        expiryEpochMillis: Long,
        status: String,
    ): ExtractedOfferEntity =
        ExtractedOfferEntity(
            offerId = offerId,
            sourceSmsId = "sms:$offerId",
            senderAddress = "VM-${merchant.uppercase(Locale.US)}-P",
            merchantNormalized = merchant.lowercase(Locale.US),
            merchantDisplayName = merchant,
            couponCode = couponCode,
            discountSummary = "Flat ₹150 off",
            expiryEpochMillis = expiryEpochMillis,
            confidence = 0.99f,
            status = status,
            sourceBodyPreview = "Promo message for $merchant",
            receivedAtEpochMillis = baseNowMillis - 3_600_000L,
            createdAtEpochMillis = baseNowMillis,
            updatedAtEpochMillis = baseNowMillis,
        )

    private class CountingOffersStateMapper : OffersStateMapper {
        val mapEntitiesCount = AtomicInteger(0)
        val filterSnapshotCount = AtomicInteger(0)
        val mapThreads = CopyOnWriteArrayList<String>()
        val filterThreads = CopyOnWriteArrayList<String>()

        override fun mapEntities(
            entities: List<ExtractedOfferEntity>,
            nowMillis: Long,
            zoneId: ZoneId,
            locale: Locale,
        ): MappedOffersSnapshot {
            mapEntitiesCount.incrementAndGet()
            mapThreads.add(Thread.currentThread().name)
            return OffersUiStateMapper.mapEntities(entities, nowMillis, zoneId, locale)
        }

        override fun filterSnapshot(
            snapshot: MappedOffersSnapshot,
            query: String,
            selectedFilter: OfferFilterTab,
        ): FilteredOffersSnapshot {
            filterSnapshotCount.incrementAndGet()
            filterThreads.add(Thread.currentThread().name)
            return OffersUiStateMapper.filterSnapshot(snapshot, query, selectedFilter)
        }

        override fun resolveSelectedOffer(
            snapshot: MappedOffersSnapshot,
            selectedOfferId: String?,
        ): OfferCardItem? = OffersUiStateMapper.resolveSelectedOffer(snapshot, selectedOfferId)
    }

    private class FakeExtractedOfferDao(
        initialEntities: List<ExtractedOfferEntity>,
    ) : ExtractedOfferDao {
        private val offersFlow = MutableStateFlow(initialEntities)

        @Volatile
        var shouldFailUpdate: Boolean = false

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
        ): Int {
            if (shouldFailUpdate) {
                throw IllegalStateException("Simulated update failure")
            }
            offersFlow.value =
                offersFlow.value.map { entity ->
                    if (entity.offerId == offerId) {
                        entity.copy(status = status, updatedAtEpochMillis = updatedAtEpochMillis)
                    } else {
                        entity
                    }
                }
            return 1
        }

        override suspend fun deleteBySourceSmsIds(smsIds: List<String>): Int = 0

        override suspend fun countAll(): Int = offersFlow.value.size
    }
}
