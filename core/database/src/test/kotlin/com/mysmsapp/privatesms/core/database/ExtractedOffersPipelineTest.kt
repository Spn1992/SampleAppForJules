package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExtractedOffersPipelineTest {
    private lateinit var database: PrivateSmsDatabase
    private lateinit var passbookRepository: OfflinePassbookRepository
    private lateinit var scopedInboxRepository: ScopedInboxRepository
    private val istZone = ZoneId.of("Asia/Kolkata")
    private val anchorMillis =
        LocalDate
            .of(2026, 12, 16)
            .atTime(10, 30)
            .atZone(istZone)
            .toInstant()
            .toEpochMilli()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        passbookRepository = OfflinePassbookRepository(database.passbookDao())
        scopedInboxRepository =
            ScopedInboxRepository(
                database = database,
                passbookRepository = passbookRepository,
            )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `extracts promotional offers, skips OTP and bank alerts, and preserves USED status on re-ingestion`() =
        runTest {
            val promoSms =
                IncomingSms(
                    messageId = "sms:501",
                    sender = "VM-SWIGGY-P",
                    body = "Flat Rs.150 off on Swiggy orders above Rs.399. Use code SWIGGY150. Valid till tonight!",
                    timestampEpochMs = anchorMillis,
                    formattedTime = "10:30 AM",
                )
            val otpSms =
                IncomingSms(
                    messageId = "sms:502",
                    sender = "AD-HDFCBK-S",
                    body = "Your OTP is 482910. Use code 482910 to login. Do not share.",
                    timestampEpochMs = anchorMillis + 1_000L,
                    formattedTime = "10:31 AM",
                )
            val bankDebitSms =
                IncomingSms(
                    messageId = "sms:503",
                    sender = "AD-HDFCBK-T",
                    body = "INR 1,250.00 debited from A/c XX4821 at SWIGGY via UPI Ref 634512345678.",
                    timestampEpochMs = anchorMillis + 2_000L,
                    formattedTime = "10:32 AM",
                )

            scopedInboxRepository.evaluateAndPersistBatch(
                messages = listOf(promoSms, otpSms, bankDebitSms),
                nowEpochMs = anchorMillis,
            )

            val offers = database.extractedOfferDao().observeAllOffers().first()
            assertEquals(1, offers.size)
            val swiggyOffer = offers.single()
            assertEquals("sms:501", swiggyOffer.sourceSmsId)
            assertEquals("SWIGGY150", swiggyOffer.couponCode)
            assertEquals("Swiggy", swiggyOffer.merchantDisplayName)
            assertEquals(ExtractedOfferStatus.ACTIVE, swiggyOffer.status)

            // Mark as USED and re-ingest the same batch; USED status must persist
            database.extractedOfferDao().updateStatus(
                offerId = swiggyOffer.offerId,
                status = ExtractedOfferStatus.USED,
                updatedAtEpochMillis = anchorMillis + 5_000L,
            )
            scopedInboxRepository.evaluateAndPersistBatch(
                messages = listOf(promoSms),
                nowEpochMs = anchorMillis + 10_000L,
            )

            val afterReingest = database.extractedOfferDao().getAllOffersSnapshot()
            assertEquals(1, afterReingest.size)
            assertEquals(ExtractedOfferStatus.USED, afterReingest.single().status)
        }

    @Test
    @Suppress("LongMethod")
    fun `pruning deleted telephony SMS and hiding suppressed Vault or Trash SMS cascades to extracted_offers`() =
        runTest {
            val swiggySms =
                IncomingSms(
                    messageId = "sms:601",
                    sender = "VM-SWIGGY-P",
                    body = "Flat Rs.150 off on Swiggy. Use code SWIGGY150. Valid till 20 Dec.",
                    timestampEpochMs = anchorMillis,
                    formattedTime = "10:30 AM",
                )
            val myntraSms =
                IncomingSms(
                    messageId = "sms:602",
                    sender = "AD-MYNTRA-P",
                    body = "20% off up to Rs.400 on Myntra. Apply code MYNTRA20. Valid till 22 Dec.",
                    timestampEpochMs = anchorMillis + 1_000L,
                    formattedTime = "10:31 AM",
                )
            scopedInboxRepository.evaluateAndPersistBatch(
                messages = listOf(swiggySms, myntraSms),
                nowEpochMs = anchorMillis,
            )
            assertEquals(2, database.extractedOfferDao().countAll())

            // 1. Telephony reconciliation prunes sms:601 (deleted externally)
            val pruneResult =
                passbookRepository.pruneMissingTelephonyIds(
                    findPresentIds = { chunk -> chunk.filter { it != "sms:601" }.toSet() },
                )
            assertEquals(1, pruneResult.prunedMessageCount)
            val remainingAfterPrune = database.extractedOfferDao().getAllOffersSnapshot()
            assertEquals(1, remainingAfterPrune.size)
            assertEquals("sms:602", remainingAfterPrune.single().sourceSmsId)

            // 2. Moving sms:602 to Vault/Trash via suppression tombstone + pruneHiddenSuppressedMessages cascades deletion
            val metaId =
                database.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 42L,
                        address = "AD-MYNTRA-P",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = null,
                        storageState = MessageStorageState.TRASH_OWNED,
                        originBeforeTrash = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = anchorMillis + 1_000L,
                        isRead = true,
                        displayTitle = "Myntra",
                        previewSummary = myntraSms.body,
                        attachmentCount = 0,
                        mmsPhotoCount = 0,
                        trashedAtMillis = anchorMillis + 5_000L,
                        purgeEligibleAtMillis = anchorMillis + 100_000L,
                        createdAtMillis = anchorMillis,
                        updatedAtMillis = anchorMillis + 5_000L,
                    ),
                )
            database.vaultTrashDao().upsertSuppressionTombstone(
                SuppressionTombstoneEntity(
                    messageMetaId = metaId,
                    protocol = MessageProtocol.SMS,
                    suppressedProviderId = 602L,
                    suppressedProviderUri = "content://sms/602",
                    envelopeFingerprint = "fp-602",
                    ownershipState = MessageStorageState.TRASH_OWNED,
                    createdAtMillis = anchorMillis + 5_000L,
                ),
            )

            val prunedHidden = passbookRepository.pruneHiddenSuppressedMessages()
            assertEquals(1, prunedHidden)
            assertTrue(database.extractedOfferDao().getAllOffersSnapshot().isEmpty())
        }

    @Test
    @Suppress("LongMethod")
    fun `observeVisibleOffers excludes dismissed and expired active offers while preserving used and null-expiry offers`() =
        runTest {
            val smsIds = listOf("sms:v1", "sms:v2", "sms:v3", "sms:v4", "sms:v5")
            database.passbookDao().upsertSmsMessages(
                smsIds.mapIndexed { idx, id ->
                    SmsMessageMetaEntity(
                        smsId = id,
                        senderAddress = "VM-OFFER-P",
                        previewBody = "Promo $idx",
                        timestampEpochMillis = anchorMillis + idx,
                        simSlot = 0,
                        category = "Promotions",
                        createdAt = anchorMillis,
                        updatedAt = anchorMillis,
                    )
                },
            )
            val dao = database.extractedOfferDao()
            dao.upsertAll(
                listOf(
                    sampleOffer("off-active-future", "sms:v1", "swiggy", anchorMillis + 10_000L, ExtractedOfferStatus.ACTIVE),
                    sampleOffer("off-active-expired", "sms:v2", "zomato", anchorMillis - 1L, ExtractedOfferStatus.ACTIVE),
                    sampleOffer("off-dismissed", "sms:v3", "myntra", anchorMillis + 20_000L, ExtractedOfferStatus.DISMISSED),
                    sampleOffer("off-used-expired", "sms:v4", "flipkart", anchorMillis - 5_000L, ExtractedOfferStatus.USED),
                    sampleOffer("off-active-null-expiry", "sms:v5", "amazon", null, ExtractedOfferStatus.ACTIVE),
                ),
            )

            val visible = dao.observeVisibleOffers(nowMillis = anchorMillis, limit = 10).first()
            assertEquals(
                listOf("off-used-expired", "off-active-future", "off-active-null-expiry"),
                visible.map { it.offerId },
            )
            val limited = dao.observeVisibleOffers(nowMillis = anchorMillis, limit = 2).first()
            assertEquals(listOf("off-used-expired", "off-active-future"), limited.map { it.offerId })
        }

    @Test
    fun `setOfferSaved, observeSavedOffers, category classification, and re-ingestion preserve saved state`() =
        runTest {
            val promoSms =
                IncomingSms(
                    messageId = "sms:701",
                    sender = "VM-SWIGGY-P",
                    body = "Flat Rs.150 off on Swiggy orders above Rs.399. Use code SWIGGY150. Valid till tonight!",
                    timestampEpochMs = anchorMillis,
                    formattedTime = "10:30 AM",
                )
            scopedInboxRepository.evaluateAndPersistBatch(listOf(promoSms), nowEpochMs = anchorMillis)

            val dao = database.extractedOfferDao()
            val offer = dao.getAllOffersSnapshot().single()
            assertEquals(ExtractedOfferCategory.FOOD, offer.category)
            assertEquals(false, offer.isSaved)
            assertEquals(null, offer.savedAtEpochMillis)

            assertEquals(1, dao.setOfferSaved(offer.offerId, isSaved = true, nowEpochMillis = anchorMillis + 5_000L))
            val saved = dao.observeSavedOffers().first()
            assertEquals(1, saved.size)
            assertEquals(true, saved.single().isSaved)
            assertEquals(anchorMillis + 5_000L, saved.single().savedAtEpochMillis)

            // Re-ingestion uses insertAllIgnore, so saved state & savedAtEpochMillis survive
            scopedInboxRepository.evaluateAndPersistBatch(listOf(promoSms), nowEpochMs = anchorMillis + 10_000L)
            val afterReingest = dao.getById(offer.offerId)!!
            assertEquals(true, afterReingest.isSaved)
            assertEquals(anchorMillis + 5_000L, afterReingest.savedAtEpochMillis)

            // Dismissing hides from observeSavedOffers; unsaving clears savedAtEpochMillis
            assertEquals(1, dao.setOfferSaved(offer.offerId, isSaved = false, nowEpochMillis = anchorMillis + 15_000L))
            assertTrue(dao.observeSavedOffers().first().isEmpty())
            assertEquals(null, dao.getById(offer.offerId)?.savedAtEpochMillis)
        }

    private fun sampleOffer(
        offerId: String,
        sourceSmsId: String,
        merchantNormalized: String,
        expiryEpochMillis: Long?,
        status: String,
    ): ExtractedOfferEntity =
        ExtractedOfferEntity(
            offerId = offerId,
            sourceSmsId = sourceSmsId,
            senderAddress = "VM-OFFER-P",
            merchantNormalized = merchantNormalized,
            merchantDisplayName = merchantNormalized.replaceFirstChar { it.uppercaseChar() },
            couponCode = "CODE10",
            discountSummary = "10% off",
            expiryEpochMillis = expiryEpochMillis,
            confidence = 0.95f,
            status = status,
            sourceBodyPreview = "Promo",
            receivedAtEpochMillis = anchorMillis,
            createdAtEpochMillis = anchorMillis,
            updatedAtEpochMillis = anchorMillis,
            category = ExtractedOfferCategory.forMerchant(merchantNormalized),
        )
}
