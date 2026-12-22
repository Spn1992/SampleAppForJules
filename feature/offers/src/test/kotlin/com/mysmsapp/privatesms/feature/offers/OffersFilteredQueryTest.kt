package com.mysmsapp.privatesms.feature.offers

import android.app.Application
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ExtractedOfferDao
import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferStatus
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class OffersFilteredQueryTest {
    private lateinit var database: PrivateSmsDatabase
    private val nowMillis = 1_765_900_000_000L

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val context = ApplicationProvider.getApplicationContext<Application>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        database.close()
    }

    @Test
    fun offersViewModel_usesObserveVisibleOffers_excludesDismissedInSql_andBucketsExpiredSeparately() =
        runBlocking {
            seedOffers()
            val spyDao = SpyExtractedOfferDao(database.extractedOfferDao())
            val viewModel =
                OffersViewModel(
                    extractedOfferDao = spyDao,
                    clockMillis = { nowMillis },
                    zoneId = { ZoneId.of("UTC") },
                    clockRefreshIntervalMillis = Long.MAX_VALUE,
                )

            val state = withTimeout(5_000L) { viewModel.uiState.first { !it.isLoading } }

            assertEquals(1, spyDao.observeVisibleOffersCalls.get())
            assertEquals(listOf(nowMillis), spyDao.recordedNowMillis)

            val emittedIds = spyDao.lastEmittedIds
            assertFalse("DISMISSED offer must be excluded in SQL", "offer-dismissed" in emittedIds)
            assertTrue("Expired ACTIVE offer must be surfaced for Expired tab", "offer-expired-active" in emittedIds)
            assertTrue("Future ACTIVE offer must be returned", "offer-active-future" in emittedIds)
            assertTrue("No-expiry ACTIVE offer must be returned", "offer-active-no-expiry" in emittedIds)
            assertTrue("USED offer must remain visible in Used tab", "offer-used-expired" in emittedIds)

            assertEquals(2, state.activeCount)
            assertEquals(1, state.usedCount)
            assertEquals(1, state.expiredCount)
            val allVisibleActiveIds =
                listOfNotNull(state.expiringTonightFeatured?.offerId) + state.visibleOffers.map { it.offerId }
            assertEquals(setOf("offer-active-future", "offer-active-no-expiry"), allVisibleActiveIds.toSet())
            assertFalse("Expired offer must not appear in ALL_ACTIVE", "offer-expired-active" in allVisibleActiveIds)

            viewModel.onSelectFilter(OfferFilterTab.EXPIRING_SOON)
            val expiringSoonState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.selectedFilter == OfferFilterTab.EXPIRING_SOON }
                }
            val expiringSoonIds =
                listOfNotNull(expiringSoonState.expiringTonightFeatured?.offerId) +
                    expiringSoonState.visibleOffers.map { it.offerId }
            assertFalse("Expired offer must not appear in EXPIRING_SOON", "offer-expired-active" in expiringSoonIds)

            viewModel.onSelectFilter(OfferFilterTab.EXPIRED)
            val expiredState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.selectedFilter == OfferFilterTab.EXPIRED }
                }
            assertEquals(listOf("offer-expired-active"), expiredState.visibleOffers.map { it.offerId })
        }

    private suspend fun seedOffers() {
        val offers =
            listOf(
                sampleOffer(
                    id = "offer-active-future",
                    status = ExtractedOfferStatus.ACTIVE,
                    expiryEpochMillis = nowMillis + 86_400_000L,
                ),
                sampleOffer(
                    id = "offer-active-no-expiry",
                    status = ExtractedOfferStatus.ACTIVE,
                    expiryEpochMillis = null,
                ),
                sampleOffer(
                    id = "offer-expired-active",
                    status = ExtractedOfferStatus.ACTIVE,
                    expiryEpochMillis = nowMillis - 1_000L,
                ),
                sampleOffer(
                    id = "offer-dismissed",
                    status = ExtractedOfferStatus.DISMISSED,
                    expiryEpochMillis = nowMillis + 86_400_000L,
                ),
                sampleOffer(
                    id = "offer-used-expired",
                    status = ExtractedOfferStatus.USED,
                    expiryEpochMillis = nowMillis - 86_400_000L,
                ),
            )
        database.passbookDao().upsertSmsMessages(
            offers.map { offer ->
                SmsMessageMetaEntity(
                    smsId = offer.sourceSmsId,
                    senderAddress = offer.senderAddress,
                    previewBody = offer.sourceBodyPreview,
                    timestampEpochMillis = offer.receivedAtEpochMillis,
                    simSlot = 0,
                    category = "PROMOTIONS",
                    createdAt = offer.createdAtEpochMillis,
                    updatedAt = offer.updatedAtEpochMillis,
                )
            },
        )
        database.extractedOfferDao().upsertAll(offers)
    }

    private fun sampleOffer(
        id: String,
        status: String,
        expiryEpochMillis: Long?,
    ): ExtractedOfferEntity =
        ExtractedOfferEntity(
            offerId = id,
            sourceSmsId = "sms:$id",
            senderAddress = "AD-PROMO",
            merchantNormalized = "merchant-$id",
            merchantDisplayName = "Merchant $id",
            couponCode = "SAVE20",
            discountSummary = "20% OFF",
            expiryEpochMillis = expiryEpochMillis,
            confidence = 0.95f,
            status = status,
            sourceBodyPreview = "Use SAVE20 for 20% off",
            receivedAtEpochMillis = nowMillis - 3_600_000L,
            createdAtEpochMillis = nowMillis - 3_600_000L,
            updatedAtEpochMillis = nowMillis - 3_600_000L,
        )

    private class SpyExtractedOfferDao(
        private val delegate: ExtractedOfferDao,
    ) : ExtractedOfferDao by delegate {
        val observeVisibleOffersCalls = AtomicInteger(0)
        val recordedNowMillis = CopyOnWriteArrayList<Long>()

        @Volatile
        var lastEmittedIds: Set<String> = emptySet()

        override fun observeVisibleOffers(
            nowMillis: Long,
            limit: Int,
        ): Flow<List<ExtractedOfferEntity>> {
            observeVisibleOffersCalls.incrementAndGet()
            recordedNowMillis.add(nowMillis)
            return delegate.observeVisibleOffers(nowMillis = nowMillis, limit = limit).onEach { entities ->
                lastEmittedIds = entities.map { it.offerId }.toSet()
            }
        }
    }
}
