package com.mysmsapp.privatesms.feature.offers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class OfferExpiryReminderSourceMessageIdTest {
    private val anchorNowMillis = 1_765_000_000_000L

    @Test
    fun buildExpiryReminderRequest_parsesCanonicalAndNumericSmsIds() {
        val canonicalOffer = sampleOffer(sourceSmsId = "sms:42")
        val upperCaseOffer = sampleOffer(sourceSmsId = "SMS:42")
        val numericOffer = sampleOffer(sourceSmsId = "42")

        val canonicalReq = OfferShareAndReminderHelper.buildExpiryReminderRequest(canonicalOffer, anchorNowMillis)
        val upperCaseReq = OfferShareAndReminderHelper.buildExpiryReminderRequest(upperCaseOffer, anchorNowMillis)
        val numericReq = OfferShareAndReminderHelper.buildExpiryReminderRequest(numericOffer, anchorNowMillis)

        assertNotNull(canonicalReq)
        assertEquals(42L, canonicalReq!!.sourceMessageId)
        assertEquals(42L, upperCaseReq!!.sourceMessageId)
        assertEquals(42L, numericReq!!.sourceMessageId)
    }

    @Test
    fun buildExpiryReminderRequest_returnsNullSourceMessageIdForMmsOrInvalidIds() {
        val invalidSourceIds = listOf("mms:42", "", "   ", "0", "-5", "sms:0", "sms:-1", "offer-det-1")
        for (sourceId in invalidSourceIds) {
            val req = OfferShareAndReminderHelper.buildExpiryReminderRequest(sampleOffer(sourceSmsId = sourceId), anchorNowMillis)
            assertNotNull("Expected reminder request for sourceId=$sourceId", req)
            assertNull("Expected null sourceMessageId for sourceId=$sourceId", req!!.sourceMessageId)
        }
    }

    private fun sampleOffer(sourceSmsId: String): OfferCardItem =
        OfferCardItem(
            offerId = "offer-42",
            sourceSmsId = sourceSmsId,
            senderAddress = "VM-PROMO-P",
            merchantNormalized = "swiggy",
            merchantDisplayName = "Swiggy",
            merchantInitial = "S",
            couponCode = "SWIGGY150",
            discountSummary = "Flat Rs.150 OFF",
            expiryEpochMillis = anchorNowMillis + 48L * 3_600_000L,
            expiryLabel = "2 days left",
            isExpiringTonight = false,
            isExpiringSoon = false,
            isUsed = false,
            sourceBodyPreview = "Use SWIGGY150",
            receivedAtEpochMillis = anchorNowMillis - 3_600_000L,
        )
}
