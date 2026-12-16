package com.mysmsapp.privatesms.intelligence.extractors

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class DeterministicCouponExtractorTest {
    private val extractor = DeterministicCouponExtractor()
    private val istZone = ZoneId.of("Asia/Kolkata")
    private val anchorMillis =
        LocalDate
            .of(2026, 12, 16)
            .atTime(10, 30)
            .atZone(istZone)
            .toInstant()
            .toEpochMilli()

    @Test
    fun `extracts Swiggy flat INR coupon valid till tonight`() {
        val result =
            extractor.extract(
                CouponExtractionInput(
                    smsId = "sms:101",
                    sender = "VM-SWIGGY-P",
                    body = "Craving dinner? Get Flat Rs.150 off on Swiggy orders above Rs.399. Use code SWIGGY150. Valid till tonight!",
                    timestampEpochMillis = anchorMillis,
                ),
            )

        assertNotNull(result)
        val coupon = result!!
        assertEquals("sms:101", coupon.sourceSmsId)
        assertEquals("swiggy", coupon.merchantNormalized)
        assertEquals("Swiggy", coupon.merchantDisplayName)
        assertEquals("SWIGGY150", coupon.couponCode)
        assertEquals("Flat ₹150 off", coupon.discountSummary)
        assertNotNull(coupon.expiryEpochMillis)
        val expiryDate = Instant.ofEpochMilli(coupon.expiryEpochMillis!!).atZone(istZone).toLocalDate()
        assertEquals(LocalDate.of(2026, 12, 16), expiryDate)
        assertTrue(coupon.confidence >= 0.90f)
    }

    @Test
    fun `extracts Myntra percentage discount with cap and DD MMM expiry`() {
        val result =
            extractor.extract(
                CouponExtractionInput(
                    smsId = "sms:102",
                    sender = "AD-MYNTRA-P",
                    body = "Style Sale! Get 20% off up to Rs 400 on winter wear. Apply promo code MYNTRA20. Offer valid until 18 Dec.",
                    timestampEpochMillis = anchorMillis,
                ),
            )

        assertNotNull(result)
        val coupon = result!!
        assertEquals("myntra", coupon.merchantNormalized)
        assertEquals("Myntra", coupon.merchantDisplayName)
        assertEquals("MYNTRA20", coupon.couponCode)
        assertEquals("20% off up to ₹400", coupon.discountSummary)
        val expiryDate = Instant.ofEpochMilli(coupon.expiryEpochMillis!!).atZone(istZone).toLocalDate()
        assertEquals(LocalDate.of(2026, 12, 18), expiryDate)
    }

    @Test
    fun `extracts Ajio coupon with DD slash MM slash YYYY date format`() {
        val result =
            extractor.extract(
                CouponExtractionInput(
                    smsId = "sms:103",
                    sender = "JX-AJIOL-P",
                    body = "AJIO Mania: Extra ₹250 off on cart above Rs.999. Coupon code: AJIO250. Expires 25/12/2026.",
                    timestampEpochMillis = anchorMillis,
                ),
            )

        assertNotNull(result)
        val coupon = result!!
        assertEquals("ajio", coupon.merchantNormalized)
        assertEquals("Ajio", coupon.merchantDisplayName)
        assertEquals("AJIO250", coupon.couponCode)
        assertEquals("Extra ₹250 off", coupon.discountSummary)
        val expiryDate = Instant.ofEpochMilli(coupon.expiryEpochMillis!!).atZone(istZone).toLocalDate()
        assertEquals(LocalDate.of(2026, 12, 25), expiryDate)
    }

    @Test
    fun `extracts BigBasket cashback coupon with relative days expiry`() {
        val result =
            extractor.extract(
                CouponExtractionInput(
                    smsId = "sms:104",
                    sender = "VM-BIGBSK-P",
                    body = "Fresh groceries delivered! Enjoy 15% cashback with code BB150. Valid for 5 days.",
                    timestampEpochMillis = anchorMillis,
                ),
            )

        assertNotNull(result)
        val coupon = result!!
        assertEquals("bigbasket", coupon.merchantNormalized)
        assertEquals("BigBasket", coupon.merchantDisplayName)
        assertEquals("BB150", coupon.couponCode)
        assertEquals("15% Cashback", coupon.discountSummary)
        val expiryDate = Instant.ofEpochMilli(coupon.expiryEpochMillis!!).atZone(istZone).toLocalDate()
        assertEquals(LocalDate.of(2026, 12, 21), expiryDate)
    }

    @Test
    fun `rejects OTP messages even if they contain code keyword`() {
        val result =
            extractor.extract(
                CouponExtractionInput(
                    smsId = "sms:201",
                    sender = "AD-HDFCBK-S",
                    body = "Your OTP is 482910. Use code 482910 to complete login. Do not share this code with anyone.",
                    timestampEpochMillis = anchorMillis,
                ),
            )

        assertNull(result)
    }

    @Test
    fun `rejects transactional bank debit alerts`() {
        val result =
            extractor.extract(
                CouponExtractionInput(
                    smsId = "sms:202",
                    sender = "AD-HDFCBK-T",
                    body = "INR 1,250.00 debited from A/c XX4821 at SWIGGY via UPI Ref 634512345678. Avl Bal INR 24,500.00.",
                    timestampEpochMillis = anchorMillis,
                ),
            )

        assertNull(result)
    }

    @Test
    fun `rejects phishing-flagged messages and loan solicitations`() {
        val phishing =
            extractor.extract(
                CouponExtractionInput(
                    smsId = "sms:203",
                    sender = "VM-SWIGGY-P",
                    body = "Flat Rs.500 off! Use code FAKE500 valid till tonight.",
                    timestampEpochMillis = anchorMillis,
                    phishingFlagged = true,
                ),
            )
        assertNull(phishing)

        val loanPromo =
            extractor.extract(
                CouponExtractionInput(
                    smsId = "sms:204",
                    sender = "VM-HDFCBN-P",
                    body = "Pre-approved personal loan of Rs 5,00,000 with 0% off processing fee. Use code LOAN50.",
                    timestampEpochMillis = anchorMillis,
                ),
            )
        assertNull(loanPromo)
    }

    @Test
    fun `rejects promotional messages without actionable coupon code or discount`() {
        val result =
            extractor.extract(
                CouponExtractionInput(
                    smsId = "sms:205",
                    sender = "VM-MYNTRA-P",
                    body = "New autumn collection has arrived on Myntra! Explore curated trends now.",
                    timestampEpochMillis = anchorMillis,
                ),
            )

        assertNull(result)
    }

    @Test
    fun `extracts 100 promotional messages in under 1 ms per message`() {
        val sample =
            CouponExtractionInput(
                smsId = "sms:bench",
                sender = "VM-ZOMATO-P",
                body = "Hungry? Flat Rs.125 off on Zomato. Use promo code ZOMATO125. Expires 20/12/2026.",
                timestampEpochMillis = anchorMillis,
            )
        // Warmup
        repeat(20) { extractor.extract(sample) }

        val startNanos = System.nanoTime()
        repeat(100) { idx ->
            val extracted = extractor.extract(sample.copy(smsId = "sms:bench:$idx"))
            assertNotNull(extracted)
        }
        val elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000.0
        val perMessageMillis = elapsedMillis / 100.0
        assertTrue(
            "Expected < 1.0 ms per message, got $perMessageMillis ms",
            perMessageMillis < 1.0,
        )
    }
}
