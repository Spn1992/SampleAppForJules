package com.mysmsapp.privatesms.intelligence.extractors

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReferenceCodeExtractorTest {
    @Test
    fun `extracts 10-digit IRCTC PNRs across common label formats`() {
        val samples =
            listOf(
                "IRCTC: PNR 8421904412 Train No 12009 Shatabdi Express DOJ 16-Dec-2026.",
                "Your train ticket is confirmed. PNR No.: 2415678901, Coach B2 Seat 14.",
                "PNR Number: 6512349870 from NDLS to BCT confirmed.",
                "PNR-4109823456 Chart Prepared.",
            )
        val expected = listOf("8421904412", "2415678901", "6512349870", "4109823456")

        samples.zip(expected).forEach { (body, code) ->
            val match = ReferenceCodeExtractor.findReferenceCodeMatches(body).firstOrNull()
            assertNotNull(match, "Expected PNR match for: $body")
            assertEquals(ReferenceCodeKind.PNR, match!!.kind)
            assertEquals(code, match.code)
            assertFalse(match.isSensitive)
            assertEquals(code, body.substring(match.range))
        }
    }

    @Test
    fun `extracts 6-character alphanumeric and all-caps flight booking references`() {
        val indigo =
            ReferenceCodeExtractor
                .findReferenceCodeMatches(
                    "Your IndiGo flight 6E-204 BLR to DEL on 18 Dec 2026 is confirmed. PNR AB12CD.",
                ).firstOrNull()
        assertNotNull(indigo)
        assertEquals(ReferenceCodeKind.PNR, indigo!!.kind)
        assertEquals("AB12CD", indigo.code)
        assertFalse(indigo.isSensitive)

        val airIndia =
            ReferenceCodeExtractor
                .findReferenceCodeMatches(
                    "Air India booking confirmed. Booking Ref: K9M2PX for BOM-DEL.",
                ).firstOrNull()
        assertNotNull(airIndia)
        assertEquals(ReferenceCodeKind.PNR, airIndia!!.kind)
        assertEquals("K9M2PX", airIndia.code)

        val allCapsAlpha =
            ReferenceCodeExtractor
                .findReferenceCodeMatches(
                    "Vistara e-ticket issued. Confirmation: XWQZTR.",
                ).firstOrNull()
        assertNotNull(allCapsAlpha)
        assertEquals(ReferenceCodeKind.PNR, allCapsAlpha!!.kind)
        assertEquals("XWQZTR", allCapsAlpha.code)
    }

    @Test
    fun `extracts courier tracking and AWB IDs`() {
        val samples =
            listOf(
                "Delhivery: Your package is out for delivery. AWB No: 149283746512." to "149283746512",
                "BlueDart shipment dispatched. Tracking ID: BD784512369." to "BD784512369",
                "Ekart order arriving today. Tracking #FMPC1234567890." to "FMPC1234567890",
                "Amazon: Order 403-1234567-1234567 is out for delivery." to "403-1234567-1234567",
                "India Post: Shipment EE123456789IN reached hub." to "EE123456789IN",
            )

        samples.forEach { (body, expectedCode) ->
            val match = ReferenceCodeExtractor.findReferenceCodeMatches(body).firstOrNull()
            assertNotNull(match, "Expected tracking match for: $body")
            assertEquals(ReferenceCodeKind.TRACKING, match!!.kind)
            assertEquals(expectedCode, match.code)
            assertFalse(match.isSensitive)
        }
    }

    @Test
    fun `extracts 12-digit UPI RRN and UTR codes as sensitive`() {
        val samples =
            listOf(
                "Rs. 450.00 debited from A/c XX4821 via UPI Ref No 412345678901 to zomato@okaxis." to "412345678901",
                "INR 1,250.00 credited to your A/c. UPI Ref. No.: 509876543210." to "509876543210",
                "IMPS transfer complete. RRN: 612345098765. Avl Bal Rs 24,500.00." to "612345098765",
                "NEFT credit of Rs 15,000 processed. UTR 701234567890." to "701234567890",
                "Paid Rs 99 to merchant. Ref No: 812345678901." to "812345678901",
            )

        samples.forEach { (body, expectedRrn) ->
            val match = ReferenceCodeExtractor.findReferenceCodeMatches(body).firstOrNull()
            assertNotNull(match, "Expected UPI RRN match for: $body")
            assertEquals(ReferenceCodeKind.UPI_RRN, match!!.kind)
            assertEquals(expectedRrn, match.code)
            assertTrue(match.isSensitive)
            assertEquals(expectedRrn, ReferenceCodeExtractor.extractTwelveDigitRrnFromLower(body.lowercase()))
        }
    }

    @Test
    fun `rejects phone numbers amounts account digits and common English words`() {
        val negatives =
            listOf(
                "Call us at +91 98201 44510 or 1800-123-4567 for support.",
                "Rs. 12,500.00 debited from A/c XX4821 on 14-Jan-2026. Avl Bal INR 45,200.50.",
                "HDFC Bank Credit Card ending 4821 bill of Rs 18,450 due.",
                "A/c No 123456789012 credited with interest Rs 320.",
                "Your order confirmed and will be shipped soon.",
                "Tracking details will be shared shortly.",
                "Check your PNR status online before boarding.",
                "Your confirmation number will arrive by email.",
                "Order 2026-01-14 has been received.",
                "Order XX1234 was updated.",
                "Ref No: 12345 is too short for a 12-digit RRN.",
                "Ref No: 12345678901234 is too long for a 12-digit RRN.",
                "Hi! Are we still on for lunch today?",
            )

        negatives.forEach { body ->
            assertNull(ReferenceCodeExtractor.findReferenceCodeMatches(body).firstOrNull(), "Expected no match for: $body")
        }
    }
}
