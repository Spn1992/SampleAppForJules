package com.mysmsapp.privatesms.intelligence.extractors

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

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
                    zoneId = istZone,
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
                    zoneId = istZone,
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
                    zoneId = istZone,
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
                    zoneId = istZone,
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

    @Test
    fun `resolves same-day and explicit-date coupon expiries to 23_59_59 in supplied device ZoneId`() {
        val zones =
            listOf(
                ZoneId.of("America/Los_Angeles"),
                ZoneId.of("Pacific/Auckland"),
                ZoneOffset.UTC,
                istZone,
            )

        for (zone in zones) {
            val morningAnchor =
                LocalDate
                    .of(2026, 12, 16)
                    .atTime(9, 0)
                    .atZone(zone)
                    .toInstant()
                    .toEpochMilli()

            val sameDayCoupon =
                extractor.extract(
                    CouponExtractionInput(
                        smsId = "sms:tz-today-${zone.id}",
                        sender = "VM-SWIGGY-P",
                        body = "Get Flat Rs.150 off on Swiggy. Use code SAVE150. Valid till today!",
                        timestampEpochMillis = morningAnchor,
                        zoneId = zone,
                    ),
                )
            assertNotNull("Expected coupon in $zone", sameDayCoupon)
            val expectedSameDayExpiry =
                LocalDate
                    .of(2026, 12, 16)
                    .atTime(LocalTime.of(23, 59, 59))
                    .atZone(zone)
                    .toInstant()
                    .toEpochMilli()
            assertEquals("Same-day expiry mismatch in $zone", expectedSameDayExpiry, sameDayCoupon!!.expiryEpochMillis)

            val explicitDateCoupon =
                extractor.extract(
                    CouponExtractionInput(
                        smsId = "sms:tz-date-${zone.id}",
                        sender = "AD-MYNTRA-P",
                        body = "Get 20% off on Myntra. Apply promo code WINTER20. Expires 25/12/2026.",
                        timestampEpochMillis = morningAnchor,
                        zoneId = zone,
                    ),
                )
            assertNotNull("Expected explicit-date coupon in $zone", explicitDateCoupon)
            val expectedExplicitExpiry =
                LocalDate
                    .of(2026, 12, 25)
                    .atTime(LocalTime.of(23, 59, 59))
                    .atZone(zone)
                    .toInstant()
                    .toEpochMilli()
            assertEquals("Explicit-date expiry mismatch in $zone", expectedExplicitExpiry, explicitDateCoupon!!.expiryEpochMillis)
        }
    }

    @Test
    fun `respects explicit timezone tokens in coupon SMS regardless of device ZoneId`() {
        val losAngeles = ZoneId.of("America/Los_Angeles")
        val auckland = ZoneId.of("Pacific/Auckland")
        val receivedAt =
            LocalDate
                .of(2026, 12, 16)
                .atTime(9, 0)
                .atZone(losAngeles)
                .toInstant()
                .toEpochMilli()

        val cases =
            listOf(
                Triple(
                    "Extra ₹250 off with code AJIO250. Expires 25/12/2026 IST.",
                    losAngeles,
                    LocalDate.of(2026, 12, 25).atTime(23, 59, 59).atZone(istZone),
                ),
                Triple(
                    "Get 20% off with code MYN20. Offer valid until 18 Dec 2026 23:59 UTC.",
                    auckland,
                    LocalDate.of(2026, 12, 18).atTime(23, 59, 59).atZone(ZoneOffset.UTC),
                ),
                Triple(
                    "Flat Rs.100 off with code SWIG100. Valid until 20/12/2026 +05:30.",
                    losAngeles,
                    LocalDate.of(2026, 12, 20).atTime(23, 59, 59).atZone(ZoneOffset.of("+05:30")),
                ),
            )

        cases.forEachIndexed { idx, (body, deviceZone, expectedZoned) ->
            val extracted =
                extractor.extract(
                    CouponExtractionInput(
                        smsId = "sms:tz-explicit-$idx",
                        sender = "VM-SWIGGY-P",
                        body = body,
                        timestampEpochMillis = receivedAt,
                        zoneId = deviceZone,
                    ),
                )
            assertEquals("Mismatch for '$body'", expectedZoned.toInstant().toEpochMilli(), extracted?.expiryEpochMillis)
        }
    }
}
