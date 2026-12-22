package com.mysmsapp.privatesms.core.database

import android.app.Application
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN189ScopedExpiredOffersDaoTest {
    private lateinit var database: PrivateSmsDatabase
    private val anchorNowMillis = 1_750_000_000_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun dismissExpiredActiveOffersByIds_dismissesOnlyMatchingExpiredActiveRows_andPreservesRestore() =
        runBlocking {
            val expiredTarget = sampleOffer("exp-zomato", "Zomato", anchorNowMillis - 60_000L, ExtractedOfferStatus.ACTIVE)
            val expiredOther = sampleOffer("exp-flipkart", "Flipkart", anchorNowMillis - 120_000L, ExtractedOfferStatus.ACTIVE)
            val activeFuture = sampleOffer("active-swiggy", "Swiggy", anchorNowMillis + 86_400_000L, ExtractedOfferStatus.ACTIVE)
            val activeNoExpiry = sampleOffer("active-no-expiry", "Amazon", null, ExtractedOfferStatus.ACTIVE)
            val usedExpired = sampleOffer("used-expired", "Myntra", anchorNowMillis - 30_000L, ExtractedOfferStatus.USED)
            val alreadyDismissed = sampleOffer("already-dismissed", "Ajio", anchorNowMillis - 30_000L, ExtractedOfferStatus.DISMISSED)
            seedOffers(listOf(expiredTarget, expiredOther, activeFuture, activeNoExpiry, usedExpired, alreadyDismissed))

            val dao = database.extractedOfferDao()
            assertTrue(dao.dismissExpiredActiveOffersByIds(emptyList(), anchorNowMillis, anchorNowMillis + 1_000L).isEmpty())

            val dismissed =
                dao.dismissExpiredActiveOffersByIds(
                    offerIds =
                        listOf(
                            expiredTarget.offerId,
                            expiredTarget.offerId,
                            activeFuture.offerId,
                            activeNoExpiry.offerId,
                            usedExpired.offerId,
                            alreadyDismissed.offerId,
                            "non-existent-id",
                        ),
                    nowMillis = anchorNowMillis,
                    updatedAtEpochMillis = anchorNowMillis + 2_000L,
                )

            assertEquals(listOf(expiredTarget.offerId), dismissed)
            assertEquals(ExtractedOfferStatus.DISMISSED, dao.getById(expiredTarget.offerId)?.status)
            assertEquals(ExtractedOfferStatus.ACTIVE, dao.getById(expiredOther.offerId)?.status)
            assertEquals(ExtractedOfferStatus.ACTIVE, dao.getById(activeFuture.offerId)?.status)
            assertEquals(ExtractedOfferStatus.ACTIVE, dao.getById(activeNoExpiry.offerId)?.status)
            assertEquals(ExtractedOfferStatus.USED, dao.getById(usedExpired.offerId)?.status)
            assertEquals(ExtractedOfferStatus.DISMISSED, dao.getById(alreadyDismissed.offerId)?.status)

            val restored = dao.restoreDismissedOffers(dismissed, anchorNowMillis + 3_000L)
            assertEquals(1, restored)
            assertEquals(ExtractedOfferStatus.ACTIVE, dao.getById(expiredTarget.offerId)?.status)
        }

    private suspend fun seedOffers(offers: List<ExtractedOfferEntity>) {
        database.passbookDao().upsertSmsMessages(
            offers.map { offer ->
                SmsMessageMetaEntity(
                    smsId = offer.sourceSmsId,
                    senderAddress = offer.senderAddress,
                    previewBody = offer.sourceBodyPreview,
                    timestampEpochMillis = offer.receivedAtEpochMillis,
                    simSlot = 0,
                    category = "Promotions",
                    createdAt = offer.createdAtEpochMillis,
                    updatedAt = offer.updatedAtEpochMillis,
                )
            },
        )
        database.extractedOfferDao().upsertAll(offers)
    }

    private fun sampleOffer(
        id: String,
        merchant: String,
        expiryEpochMillis: Long?,
        status: String,
    ): ExtractedOfferEntity =
        ExtractedOfferEntity(
            offerId = id,
            sourceSmsId = "sms:$id",
            senderAddress = "VM-PROMO-P",
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            couponCode = "CODE-$id",
            discountSummary = "Flat 20% OFF",
            expiryEpochMillis = expiryEpochMillis,
            confidence = 0.95f,
            status = status,
            sourceBodyPreview = "Promo from $merchant",
            receivedAtEpochMillis = anchorNowMillis - 7_200_000L,
            createdAtEpochMillis = anchorNowMillis - 7_200_000L,
            updatedAtEpochMillis = anchorNowMillis - 7_200_000L,
        )
}
