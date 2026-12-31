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

            val offers = database.extractedOfferDao().getAllOffersSnapshot()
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
    fun `extractAndPersistOffers threads zoneIdProvider into coupon expiry resolution`() =
        runTest {
            val pacificZone = ZoneId.of("America/Los_Angeles")
            val pacificMorningMillis =
                LocalDate
                    .of(2026, 12, 16)
                    .atTime(9, 0)
                    .atZone(pacificZone)
                    .toInstant()
                    .toEpochMilli()
            val pacificRepo =
                ScopedInboxRepository(
                    database = database,
                    passbookRepository = passbookRepository,
                    zoneIdProvider = { pacificZone },
                )

            pacificRepo.evaluateAndPersistBatch(
                messages =
                    listOf(
                        IncomingSms(
                            messageId = "sms:509",
                            sender = "VM-SWIGGY-P",
                            body = "Flat Rs.150 off on Swiggy. Use code LA150. Valid till today!",
                            timestampEpochMs = pacificMorningMillis,
                            formattedTime = "9:00 AM",
                        ),
                    ),
                nowEpochMs = pacificMorningMillis,
            )

            val offer = database.extractedOfferDao().getAllOffersSnapshot().single { it.sourceSmsId == "sms:509" }
            val expectedExpiry =
                LocalDate
                    .of(2026, 12, 16)
                    .atTime(23, 59, 59)
                    .atZone(pacificZone)
                    .toInstant()
                    .toEpochMilli()
            assertEquals(expectedExpiry, offer.expiryEpochMillis)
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
    fun `observeVisibleOffers excludes dismissed offers and orders active offers ahead of used and expired active offers`() =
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
                listOf("off-active-future", "off-active-null-expiry", "off-used-expired", "off-active-expired"),
                visible.map { it.offerId },
            )
            val limited = dao.observeVisibleOffers(nowMillis = anchorMillis, limit = 2).first()
            assertEquals(listOf("off-active-future", "off-active-null-expiry"), limited.map { it.offerId })
        }

    @Test
    @Suppress("LongMethod")
    fun `dismissExpiredActiveOffersReturningIds and restoreDismissedOffers preserve source SMS and pre-dismissed rows`() =
        runTest {
            val smsIds = listOf("sms:b1", "sms:b2", "sms:b3", "sms:b4", "sms:b5", "sms:b6")
            seedPromoSmsRows(smsIds)
            val dao = database.extractedOfferDao()
            dao.upsertAll(
                listOf(
                    sampleOffer("off-bulk-active", "sms:b1", "swiggy", anchorMillis + 10_000L, ExtractedOfferStatus.ACTIVE),
                    sampleOffer("off-bulk-exp-1", "sms:b2", "zomato", anchorMillis - 10_000L, ExtractedOfferStatus.ACTIVE),
                    sampleOffer("off-bulk-exp-2", "sms:b3", "myntra", anchorMillis, ExtractedOfferStatus.ACTIVE),
                    sampleOffer("off-bulk-pre-dismissed", "sms:b4", "ajio", anchorMillis - 5_000L, ExtractedOfferStatus.DISMISSED),
                    sampleOffer("off-bulk-used-exp", "sms:b5", "flipkart", anchorMillis - 2_000L, ExtractedOfferStatus.USED),
                    sampleOffer("off-bulk-null-exp", "sms:b6", "amazon", null, ExtractedOfferStatus.ACTIVE),
                ),
            )

            val clearedIds =
                dao.dismissExpiredActiveOffersReturningIds(
                    nowMillis = anchorMillis,
                    updatedAtEpochMillis = anchorMillis + 1_000L,
                )
            assertEquals(setOf("off-bulk-exp-1", "off-bulk-exp-2"), clearedIds.toSet())
            assertEquals(ExtractedOfferStatus.DISMISSED, dao.getById("off-bulk-exp-1")?.status)
            assertEquals(ExtractedOfferStatus.DISMISSED, dao.getById("off-bulk-exp-2")?.status)
            assertEquals(ExtractedOfferStatus.ACTIVE, dao.getById("off-bulk-active")?.status)
            assertEquals(ExtractedOfferStatus.ACTIVE, dao.getById("off-bulk-null-exp")?.status)
            assertEquals(ExtractedOfferStatus.USED, dao.getById("off-bulk-used-exp")?.status)
            assertEquals(ExtractedOfferStatus.DISMISSED, dao.getById("off-bulk-pre-dismissed")?.status)

            // Golden Message Safety: all source SMS metadata rows remain untouched
            val remainingSmsIds =
                database
                    .passbookDao()
                    .getAllMessagesSnapshot()
                    .map { it.smsId }
                    .toSet()
            assertTrue(smsIds.all { it in remainingSmsIds })

            // Bulk restore brings back ONLY the cleared expired rows, not previously dismissed rows
            val restoredCount =
                dao.restoreDismissedOffers(
                    offerIds = clearedIds,
                    updatedAtEpochMillis = anchorMillis + 2_000L,
                )
            assertEquals(2, restoredCount)
            assertEquals(ExtractedOfferStatus.ACTIVE, dao.getById("off-bulk-exp-1")?.status)
            assertEquals(ExtractedOfferStatus.ACTIVE, dao.getById("off-bulk-exp-2")?.status)
            assertEquals(ExtractedOfferStatus.DISMISSED, dao.getById("off-bulk-pre-dismissed")?.status)
        }

    @Test
    fun `category classification and re-ingestion preserve offer metadata`() =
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

            // Re-ingestion uses insertAllIgnore, so existing offer metadata survives unchanged
            scopedInboxRepository.evaluateAndPersistBatch(listOf(promoSms), nowEpochMs = anchorMillis + 10_000L)
            val afterReingest = dao.getById(offer.offerId)!!
            assertEquals(ExtractedOfferCategory.FOOD, afterReingest.category)
            assertEquals(false, afterReingest.isSaved)
            assertEquals(null, afterReingest.savedAtEpochMillis)
        }

    @Test
    fun `getSavedOffersSnapshot excludes unsaved offers in SQL and preserves ordering`() =
        runTest {
            val smsIds = listOf("sms:s1", "sms:s2", "sms:s3", "sms:s4", "sms:s5", "sms:s6")
            seedPromoSmsRows(smsIds)
            val dao = database.extractedOfferDao()
            dao.upsertAll(
                listOf(
                    sampleOffer("off-unsaved-soon", "sms:s1", "swiggy", anchorMillis + 1_000L, ExtractedOfferStatus.ACTIVE),
                    sampleOffer("off-saved-null-old", "sms:s2", "zomato", null, ExtractedOfferStatus.ACTIVE)
                        .copy(receivedAtEpochMillis = anchorMillis + 100L, isSaved = true, savedAtEpochMillis = anchorMillis + 1L),
                    sampleOffer("off-saved-null-new", "sms:s3", "myntra", null, ExtractedOfferStatus.USED)
                        .copy(receivedAtEpochMillis = anchorMillis + 500L, isSaved = true, savedAtEpochMillis = anchorMillis + 2L),
                    sampleOffer("off-saved-exp-tie-old", "sms:s4", "flipkart", anchorMillis + 5_000L, ExtractedOfferStatus.ACTIVE)
                        .copy(receivedAtEpochMillis = anchorMillis + 200L, isSaved = true, savedAtEpochMillis = anchorMillis + 3L),
                    sampleOffer("off-saved-exp-tie-new", "sms:s5", "amazon", anchorMillis + 5_000L, ExtractedOfferStatus.ACTIVE)
                        .copy(receivedAtEpochMillis = anchorMillis + 600L, isSaved = true, savedAtEpochMillis = anchorMillis + 4L),
                    sampleOffer("off-saved-exp-soon", "sms:s6", "blinkit", anchorMillis + 2_000L, ExtractedOfferStatus.ACTIVE)
                        .copy(receivedAtEpochMillis = anchorMillis + 50L, isSaved = true, savedAtEpochMillis = anchorMillis + 5L),
                ),
            )

            val saved = dao.getSavedOffersSnapshot()
            assertEquals(
                listOf(
                    "off-saved-exp-soon",
                    "off-saved-exp-tie-new",
                    "off-saved-exp-tie-old",
                    "off-saved-null-new",
                    "off-saved-null-old",
                ),
                saved.map { it.offerId },
            )
            assertTrue(saved.all { it.isSaved })

            val queryPlan =
                database.openHelper.readableDatabase
                    .query(
                        """
                        EXPLAIN QUERY PLAN
                        SELECT * FROM extracted_offers
                        WHERE is_saved = 1
                        ORDER BY
                            CASE WHEN expiry_epoch_millis IS NULL THEN 1 ELSE 0 END ASC,
                            expiry_epoch_millis ASC,
                            received_at_epoch_millis DESC
                        """.trimIndent(),
                    ).use { cursor ->
                        buildList {
                            while (cursor.moveToNext()) {
                                add(cursor.getString(cursor.columnCount - 1))
                            }
                        }
                    }
            assertTrue(
                "Expected query plan to use is_saved index, got: $queryPlan",
                queryPlan.any { it.contains("index_extracted_offers_is_saved_saved_at_epoch_millis") },
            )
        }

    @Test
    fun `getSavedOffersSnapshot returns saved offers when more than 500 unsaved offers exist`() =
        runTest {
            val unsavedCount = 520
            val unsavedSmsIds = (1..unsavedCount).map { "sms:unsaved-$it" }
            val savedSmsIds = listOf("sms:saved-1", "sms:saved-2")
            seedPromoSmsRows(unsavedSmsIds + savedSmsIds)

            val unsavedOffers =
                unsavedSmsIds.mapIndexed { idx, smsId ->
                    sampleOffer(
                        offerId = "off-unsaved-$idx",
                        sourceSmsId = smsId,
                        merchantNormalized = "swiggy",
                        expiryEpochMillis = anchorMillis + idx + 1L,
                        status = ExtractedOfferStatus.ACTIVE,
                    )
                }
            val savedOffers =
                listOf(
                    sampleOffer("off-saved-late-exp", "sms:saved-1", "myntra", anchorMillis + 100_000L, ExtractedOfferStatus.ACTIVE)
                        .copy(isSaved = true, savedAtEpochMillis = anchorMillis + 10L),
                    sampleOffer("off-saved-no-exp", "sms:saved-2", "amazon", null, ExtractedOfferStatus.ACTIVE)
                        .copy(isSaved = true, savedAtEpochMillis = anchorMillis + 20L),
                )
            val dao = database.extractedOfferDao()
            dao.upsertAll(unsavedOffers + savedOffers)

            // Unfiltered snapshot is capped at 500 and filled by earlier-expiring unsaved offers
            assertTrue(dao.getAllOffersSnapshot().none { it.isSaved })

            val savedSnapshot = dao.getSavedOffersSnapshot()
            assertEquals(listOf("off-saved-late-exp", "off-saved-no-exp"), savedSnapshot.map { it.offerId })
        }

    private suspend fun seedPromoSmsRows(smsIds: List<String>) {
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
