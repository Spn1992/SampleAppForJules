@file:Suppress("TooManyFunctions", "LargeClass")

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

    @Test
    fun `resolves all 22 Indian brands from every header token`() {
        val brandHeaderCases =
            listOf(
                Triple("swiggy", "Swiggy", listOf("SWIGGY", "SWIGY")),
                Triple("zomato", "Zomato", listOf("ZOMATO", "ZOMTO")),
                Triple("myntra", "Myntra", listOf("MYNTRA", "MYNTR")),
                Triple("ajio", "Ajio", listOf("AJIO", "AJIOL")),
                Triple("bigbasket", "BigBasket", listOf("BIGBSK", "BGBSKT", "BBASKT")),
                Triple("amazon", "Amazon", listOf("AMAZON", "AMZN")),
                Triple("flipkart", "Flipkart", listOf("FLPKRT", "FLIPKT")),
                Triple("blinkit", "Blinkit", listOf("BLINKT", "BLNKIT")),
                Triple("zepto", "Zepto", listOf("ZEPTO", "ZEPT")),
                Triple("nykaa", "Nykaa", listOf("NYKAA")),
                Triple("dominos", "Domino's", listOf("DOMINO", "DOMNOS")),
                Triple("uber", "Uber", listOf("UBER")),
                Triple("ola", "Ola", listOf("OLACAB", "OLA")),
                Triple("makemytrip", "MakeMyTrip", listOf("MMTRIP", "MAKEMY")),
                Triple("bookmyshow", "BookMyShow", listOf("BMSHOW", "BKMYSH")),
                Triple("pharmeasy", "PharmEasy", listOf("PHARME", "PHRMES")),
                Triple("tata_1mg", "Tata 1mg", listOf("TATA1M", "ONE1MG", "1MG")),
                Triple("lenskart", "Lenskart", listOf("LENSKT", "LNSKRT")),
                Triple("meesho", "Meesho", listOf("MEESHO")),
                Triple("paytm", "Paytm", listOf("PAYTM")),
                Triple("phonepe", "PhonePe", listOf("PHONPE", "PHNEPE")),
                Triple("cred", "CRED", listOf("CRED")),
            )

        assertEquals(22, brandHeaderCases.size)
        for ((expectedNormalized, expectedDisplay, tokens) in brandHeaderCases) {
            for (token in tokens) {
                val extracted =
                    extractor.extract(
                        CouponExtractionInput(
                            smsId = "sms:hdr:$expectedNormalized:$token",
                            sender = "VM-$token-P",
                            body = "Flat Rs.100 off on your next order. Use code SAVE100.",
                            timestampEpochMillis = anchorMillis,
                            zoneId = istZone,
                        ),
                    )
                assertNotNull("Expected coupon for header token $token", extracted)
                assertEquals("Normalized mismatch for header $token", expectedNormalized, extracted!!.merchantNormalized)
                assertEquals("Display mismatch for header $token", expectedDisplay, extracted.merchantDisplayName)
            }
        }
    }

    @Test
    fun `resolves all 22 Indian brands from every body token`() {
        val brandBodyCases =
            listOf(
                Triple("swiggy", "Swiggy", listOf("swiggy")),
                Triple("zomato", "Zomato", listOf("zomato")),
                Triple("myntra", "Myntra", listOf("myntra")),
                Triple("ajio", "Ajio", listOf("ajio")),
                Triple("bigbasket", "BigBasket", listOf("bigbasket", "big basket")),
                Triple("amazon", "Amazon", listOf("amazon")),
                Triple("flipkart", "Flipkart", listOf("flipkart")),
                Triple("blinkit", "Blinkit", listOf("blinkit")),
                Triple("zepto", "Zepto", listOf("zepto")),
                Triple("nykaa", "Nykaa", listOf("nykaa")),
                Triple("dominos", "Domino's", listOf("domino's", "dominos")),
                Triple("uber", "Uber", listOf("uber")),
                Triple("ola", "Ola", listOf("ola cabs", "ola ride")),
                Triple("makemytrip", "MakeMyTrip", listOf("makemytrip")),
                Triple("bookmyshow", "BookMyShow", listOf("bookmyshow")),
                Triple("pharmeasy", "PharmEasy", listOf("pharmeasy")),
                Triple("tata_1mg", "Tata 1mg", listOf("1mg", "tata 1mg")),
                Triple("lenskart", "Lenskart", listOf("lenskart")),
                Triple("meesho", "Meesho", listOf("meesho")),
                Triple("paytm", "Paytm", listOf("paytm")),
                Triple("phonepe", "PhonePe", listOf("phonepe")),
                Triple("cred", "CRED", listOf("cred")),
            )

        assertEquals(22, brandBodyCases.size)
        for ((expectedNormalized, expectedDisplay, tokens) in brandBodyCases) {
            for (token in tokens) {
                val extracted =
                    extractor.extract(
                        CouponExtractionInput(
                            smsId = "sms:body:$expectedNormalized:$token",
                            sender = "VM-DEALZZ-P",
                            body = "Exclusive $token offer! Flat Rs.150 off today. Use code DEAL150.",
                            timestampEpochMillis = anchorMillis,
                            zoneId = istZone,
                        ),
                    )
                assertNotNull("Expected coupon for body token $token", extracted)
                assertEquals("Normalized mismatch for body $token", expectedNormalized, extracted!!.merchantNormalized)
                assertEquals("Display mismatch for body $token", expectedDisplay, extracted.merchantDisplayName)
            }
        }
    }

    @Test
    fun `ignores embedded brand substrings in body and omits known-merchant confidence weight`() {
        val collisionCases =
            listOf(
                Triple(
                    "VM-HDFCCC-P",
                    "Flat Rs.200 off on credit card spends! Use code CARD200. Valid till tonight.",
                    "hdfccc" to "Hdfccc",
                ),
                Triple(
                    "VM-RETAIL-P",
                    "Incredible festive deal: Flat Rs.200 off! Use code FEST200. Valid till tonight.",
                    "retail" to "Retail",
                ),
                Triple(
                    "VM-RETAIL-P",
                    "Accredited partner sale: Flat Rs.200 off! Use code PART200. Valid till tonight.",
                    "retail" to "Retail",
                ),
                Triple(
                    "VM-RETAIL-P",
                    "Exuberant weekend savings: Flat Rs.200 off! Use code SAVE200. Valid till tonight.",
                    "retail" to "Retail",
                ),
                Triple(
                    "VM-PHARMA-P",
                    "Wellness pack 51mg capsules: Flat Rs.200 off! Use code WELL200. Valid till tonight.",
                    "pharma" to "Pharma",
                ),
            )

        collisionCases.forEachIndexed { idx, (sender, body, expectedMerchant) ->
            val extracted =
                extractor.extract(
                    CouponExtractionInput(
                        smsId = "sms:body-collision-$idx",
                        sender = sender,
                        body = body,
                        timestampEpochMillis = anchorMillis,
                        zoneId = istZone,
                    ),
                )
            assertNotNull("Expected coupon for '$body'", extracted)
            assertEquals("Normalized mismatch for '$body'", expectedMerchant.first, extracted!!.merchantNormalized)
            assertEquals("Display mismatch for '$body'", expectedMerchant.second, extracted.merchantDisplayName)
            assertEquals("Expected confidence without MERCHANT_WEIGHT for '$body'", 0.95f, extracted.confidence, 0.0001f)
        }
    }

    @Test
    fun `resolves standalone and punctuated body brand mentions with full confidence`() {
        val boundaryCases =
            listOf(
                Triple("CRED", "cred", "CRED"),
                Triple("CRED!", "cred", "CRED"),
                Triple("uber", "uber", "Uber"),
                Triple("1mg", "tata_1mg", "Tata 1mg"),
                Triple("domino's", "dominos", "Domino's"),
            )

        boundaryCases.forEachIndexed { idx, (mention, expectedNormalized, expectedDisplay) ->
            val extracted =
                extractor.extract(
                    CouponExtractionInput(
                        smsId = "sms:body-boundary-$idx",
                        sender = "VM-DEALZZ-P",
                        body = "Exclusive $mention offer: Flat Rs.200 off! Use code DEAL200. Valid till tonight.",
                        timestampEpochMillis = anchorMillis,
                        zoneId = istZone,
                    ),
                )
            assertNotNull("Expected coupon for mention '$mention'", extracted)
            assertEquals("Normalized mismatch for '$mention'", expectedNormalized, extracted!!.merchantNormalized)
            assertEquals("Display mismatch for '$mention'", expectedDisplay, extracted.merchantDisplayName)
            assertEquals("Expected full confidence for '$mention'", 0.99f, extracted.confidence, 0.0001f)
        }
    }

    @Test
    fun `header brand match takes precedence over higher-priority brand in body`() {
        val extracted =
            extractor.extract(
                CouponExtractionInput(
                    smsId = "sms:precedence",
                    sender = "VM-CRED-P",
                    body = "Pay on Swiggy and Zomato using CRED for Flat Rs.200 off! Use code CRED200.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )

        assertNotNull(extracted)
        assertEquals("cred", extracted!!.merchantNormalized)
        assertEquals("CRED", extracted.merchantDisplayName)
    }

    @Test
    fun `preserves INDIAN_BRANDS priority order when multiple brands match`() {
        val bodyTieBreak =
            extractor.extract(
                CouponExtractionInput(
                    smsId = "sms:tie-body",
                    sender = "VM-OFFERS-P",
                    body = "Use Paytm or CRED on Ola Cabs and Big Basket or Zomato for 20% off with code MULTI20.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertNotNull(bodyTieBreak)
        assertEquals("zomato", bodyTieBreak!!.merchantNormalized)
        assertEquals("Zomato", bodyTieBreak.merchantDisplayName)

        val headerTieBreak =
            extractor.extract(
                CouponExtractionInput(
                    smsId = "sms:tie-header",
                    sender = "VM-OLAAJIO-P",
                    body = "Flat Rs.100 off on your order. Use code SAVE100.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertNotNull(headerTieBreak)
        assertEquals("ajio", headerTieBreak!!.merchantNormalized)
        assertEquals("Ajio", headerTieBreak.merchantDisplayName)
    }

    @Test
    fun `handles non-ASCII characters in body and sender without throwing`() {
        val withRupeeAndUnicode =
            extractor.extract(
                CouponExtractionInput(
                    smsId = "sms:non-ascii-body",
                    sender = "VM-DEALZZ-P",
                    body = "🎉 धमाका ऑफर! ₹250 off on Domino's pizza via ₹ cashback! Use code PIZZA250.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertNotNull(withRupeeAndUnicode)
        assertEquals("dominos", withRupeeAndUnicode!!.merchantNormalized)
        assertEquals("Domino's", withRupeeAndUnicode.merchantDisplayName)

        val emptyHeaderWithNonAscii =
            extractor.extract(
                CouponExtractionInput(
                    smsId = "sms:non-ascii-sender",
                    sender = "₹₹₹",
                    body = "Flat ₹100 off at Tata 1mg store! Use code MED100.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertNotNull(emptyHeaderWithNonAscii)
        assertEquals("tata_1mg", emptyHeaderWithNonAscii!!.merchantNormalized)
        assertEquals("Tata 1mg", emptyHeaderWithNonAscii.merchantDisplayName)
    }

    @Test
    fun `falls back to normalized sender when neither header nor body matches known brand`() {
        val traiUnknown =
            extractor.extract(
                CouponExtractionInput(
                    smsId = "sms:fallback-trai",
                    sender = "VM-KFCIND-P",
                    body = "Crispy weekend deal! Flat Rs.100 off with code KFC100.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertNotNull(traiUnknown)
        assertEquals("kfcind", traiUnknown!!.merchantNormalized)
        assertEquals("Kfcind", traiUnknown.merchantDisplayName)

        val punctuatedUnknown =
            extractor.extract(
                CouponExtractionInput(
                    smsId = "sms:fallback-punct",
                    sender = "Fresh-Mart_24",
                    body = "Get 15% off groceries today. Use code FRESH15.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertNotNull(punctuatedUnknown)
        assertEquals("fresh_mart_24", punctuatedUnknown!!.merchantNormalized)
        assertEquals("Fresh Mart 24", punctuatedUnknown.merchantDisplayName)

        val blankUnknown =
            extractor.extract(
                CouponExtractionInput(
                    smsId = "sms:fallback-blank",
                    sender = "---",
                    body = "Get Flat Rs.50 off your order. Use code LOCAL50.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertNotNull(blankUnknown)
        assertEquals("offer", blankUnknown!!.merchantNormalized)
        assertEquals("Offer", blankUnknown.merchantDisplayName)
    }

    @Test
    fun `extracts 200 unrecognized promotional messages in under 1 ms per message`() {
        val sample =
            CouponExtractionInput(
                smsId = "sms:bench-unknown",
                sender = "VM-LOCALB-P",
                body =
                    "Weekend mega festival sale across fashion, electronics, and dining! " +
                        "Enjoy Flat ₹300 off on orders above ₹1,499 with code FEST300. Valid till 25/12/2026.",
                timestampEpochMillis = anchorMillis,
                zoneId = istZone,
            )
        repeat(50) { extractor.extract(sample) }

        val startNanos = System.nanoTime()
        repeat(200) { idx ->
            val extracted = extractor.extract(sample.copy(smsId = "sms:bench-unknown:$idx"))
            assertNotNull(extracted)
            assertEquals("localb", extracted!!.merchantNormalized)
        }
        val elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000.0
        val perMessageMillis = elapsedMillis / 200.0
        assertTrue(
            "Expected < 1.0 ms per unrecognized message, got $perMessageMillis ms",
            perMessageMillis < 1.0,
        )
    }

    @Test
    fun `prioritizes explicit expiry date over promotional CTAs and relative words`() {
        val cases =
            listOf(
                "Order today! Get Flat Rs.150 off on Swiggy. Use code SAVE150. Valid till 31 Dec 2026." to
                    LocalDate.of(2026, 12, 31),
                "Sale starts tomorrow! Get 20% off on Myntra with code MYN20. Expires 25/12/2026." to
                    LocalDate.of(2026, 12, 25),
                "Craving dinner tonight? Extra ₹250 off with code AJIO250. Valid until 28 Dec 2026." to
                    LocalDate.of(2026, 12, 28),
                "Today only bonus! Flat Rs.100 off with code DEAL100. Offer valid until 30 Dec 2026." to
                    LocalDate.of(2026, 12, 30),
            )

        cases.forEachIndexed { idx, (body, expectedDate) ->
            val extracted =
                extractor.extract(
                    CouponExtractionInput(
                        smsId = "sms:explicit-over-cta-$idx",
                        sender = "VM-SWIGGY-P",
                        body = body,
                        timestampEpochMillis = anchorMillis,
                        zoneId = istZone,
                    ),
                )
            assertNotNull("Expected coupon for '$body'", extracted)
            assertNotNull("Expected expiry for '$body'", extracted!!.expiryEpochMillis)
            val actualDate = Instant.ofEpochMilli(extracted.expiryEpochMillis!!).atZone(istZone).toLocalDate()
            assertEquals("Expiry mismatch for '$body'", expectedDate, actualDate)
        }
    }

    @Test
    fun `prioritizes multi-day duration over promotional CTAs and same-day relative phrases`() {
        val cases =
            listOf(
                "Shop today and enjoy 15% cashback with code BB150. Valid for 7 days." to
                    LocalDate.of(2026, 12, 23),
                "Order tomorrow for Flat Rs.100 off with code ZOM100. Expires in 5 days." to
                    LocalDate.of(2026, 12, 21),
                "Today only launch perk! Flat Rs.150 off with code PERK150. Valid for 10 days." to
                    LocalDate.of(2026, 12, 26),
            )

        cases.forEachIndexed { idx, (body, expectedDate) ->
            val extracted =
                extractor.extract(
                    CouponExtractionInput(
                        smsId = "sms:duration-over-cta-$idx",
                        sender = "VM-BIGBSK-P",
                        body = body,
                        timestampEpochMillis = anchorMillis,
                        zoneId = istZone,
                    ),
                )
            assertNotNull("Expected coupon for '$body'", extracted)
            assertNotNull("Expected expiry for '$body'", extracted!!.expiryEpochMillis)
            val actualDate = Instant.ofEpochMilli(extracted.expiryEpochMillis!!).atZone(istZone).toLocalDate()
            assertEquals("Expiry mismatch for '$body'", expectedDate, actualDate)
        }
    }

    @Test
    fun `returns null expiry for bare marketing words without expiry cues`() {
        val bodies =
            listOf(
                "Order today! Flat Rs.150 off on Swiggy. Use code SAVE150.",
                "Craving dinner tonight? Get 20% off on Zomato with code ZOM20.",
                "Sale starts tomorrow! Extra ₹200 off on Ajio with code AJIO200.",
            )

        bodies.forEachIndexed { idx, body ->
            val extracted =
                extractor.extract(
                    CouponExtractionInput(
                        smsId = "sms:bare-word-$idx",
                        sender = "VM-SWIGGY-P",
                        body = body,
                        timestampEpochMillis = anchorMillis,
                        zoneId = istZone,
                    ),
                )
            assertNotNull("Expected coupon for '$body'", extracted)
            assertNull("Expected null expiry for '$body'", extracted!!.expiryEpochMillis)
        }
    }

    @Test
    fun `scans all expiry cues when earlier cue has no explicit date in its window`() {
        val cases =
            listOf(
                "Festival launched on 10 Dec 2026! Shop until you drop with code FEST200. Offer valid till 25 Dec 2026." to
                    LocalDate.of(2026, 12, 25),
                "Don't wait till the rush begins! Order today with code RUSH150 and Flat Rs.150 off. Expires 29/12/2026." to
                    LocalDate.of(2026, 12, 29),
            )

        cases.forEachIndexed { idx, (body, expectedDate) ->
            val extracted =
                extractor.extract(
                    CouponExtractionInput(
                        smsId = "sms:multi-cue-$idx",
                        sender = "VM-MYNTRA-P",
                        body = body,
                        timestampEpochMillis = anchorMillis,
                        zoneId = istZone,
                    ),
                )
            assertNotNull("Expected coupon for '$body'", extracted)
            assertNotNull("Expected expiry for '$body'", extracted!!.expiryEpochMillis)
            val actualDate = Instant.ofEpochMilli(extracted.expiryEpochMillis!!).atZone(istZone).toLocalDate()
            assertEquals("Expiry mismatch for '$body'", expectedDate, actualDate)
        }
    }

    @Test
    fun `preserves cued relative expiry phrases`() {
        val cuedCases =
            listOf(
                "Flat Rs.100 off with code CUE100. Valid till today!" to LocalDate.of(2026, 12, 16),
                "Flat Rs.100 off with code CUE101. Valid till tonight!" to LocalDate.of(2026, 12, 16),
                "Flat Rs.100 off with code CUE102. Today only!" to LocalDate.of(2026, 12, 16),
                "Flat Rs.100 off with code CUE103. Offer ends at midnight tonight." to LocalDate.of(2026, 12, 16),
                "Flat Rs.100 off with code CUE104. Deal ends tonight!" to LocalDate.of(2026, 12, 16),
                "Flat Rs.100 off with code CUE105. Expires tomorrow!" to LocalDate.of(2026, 12, 17),
                "Flat Rs.100 off with code CUE106. Tomorrow only!" to LocalDate.of(2026, 12, 17),
            )

        cuedCases.forEachIndexed { idx, (body, expectedDate) ->
            val extracted =
                extractor.extract(
                    CouponExtractionInput(
                        smsId = "sms:cued-rel-$idx",
                        sender = "VM-SWIGGY-P",
                        body = body,
                        timestampEpochMillis = anchorMillis,
                        zoneId = istZone,
                    ),
                )
            assertNotNull("Expected coupon for '$body'", extracted)
            assertNotNull("Expected expiry for '$body'", extracted!!.expiryEpochMillis)
            val actualDate = Instant.ofEpochMilli(extracted.expiryEpochMillis!!).atZone(istZone).toLocalDate()
            assertEquals("Expiry mismatch for '$body'", expectedDate, actualDate)
        }
    }

    @Test
    fun `preserves explicit timezone tokens after cued relative expiries`() {
        val losAngeles = ZoneId.of("America/Los_Angeles")
        val relativeUtc =
            extractor.extract(
                CouponExtractionInput(
                    smsId = "sms:cued-rel-tz-utc",
                    sender = "VM-SWIGGY-P",
                    body = "Flat Rs.100 off with code TZ100. Expires tomorrow UTC.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = losAngeles,
                ),
            )
        assertNotNull(relativeUtc)
        val expectedUtcExpiry =
            LocalDate
                .of(2026, 12, 17)
                .atTime(LocalTime.of(23, 59, 59))
                .atZone(ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli()
        assertEquals(expectedUtcExpiry, relativeUtc!!.expiryEpochMillis)

        val relativeIst =
            extractor.extract(
                CouponExtractionInput(
                    smsId = "sms:cued-rel-tz-ist",
                    sender = "VM-SWIGGY-P",
                    body = "Flat Rs.100 off with code TZ200. Valid till tonight only IST.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = losAngeles,
                ),
            )
        assertNotNull(relativeIst)
        val expectedIstExpiry =
            LocalDate
                .of(2026, 12, 16)
                .atTime(LocalTime.of(23, 59, 59))
                .atZone(istZone)
                .toInstant()
                .toEpochMilli()
        assertEquals(expectedIstExpiry, relativeIst!!.expiryEpochMillis)
    }
}
