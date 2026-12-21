package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.ZoneId

class DeterministicSmartCardExtractorTest {
    private val extractor = DeterministicSmartCardExtractor()
    private val anchorMillis: Long =
        LocalDate
            .of(2026, 12, 10)
            .atTime(10, 0)
            .atZone(ZoneId.of("Asia/Kolkata"))
            .toInstant()
            .toEpochMilli()

    @Test
    fun `extracts high-confidence IRCTC train card with PNR, coach, seat, and multi-alert triggers`() {
        val card =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:101",
                    sender = "AD-IRCTCi-T",
                    body =
                        "IRCTC: PNR 8421904412 Train No 12009 Shatabdi Express from Mumbai to Ahmedabad " +
                            "DOJ 16-Dec-2026 06:20 Coach C4 Seat 21 Confirmed.",
                    timestampEpochMillis = anchorMillis,
                ),
            )

        assertNotNull(card)
        assertEquals(SmartCardCategory.TRAIN, card!!.category)
        assertEquals(ReminderType.TRAVEL, card.reminderType)
        assertEquals(ExtractionConfidence.HIGH, card.confidence)
        assertEquals("IRCTC", card.providerName)
        assertEquals(101L, card.sourceMessageNumericId)
        assertTrue(card.referenceCode!!.contains("8421904412"))
        assertTrue(card.referenceCode!!.contains("Coach C4 Seat 21"))
        assertEquals(2, card.alertTriggerEpochMillis.size)
    }

    @Test
    fun `extracts IndiGo and Air India flight cards with high and medium confidence`() {
        val confirmedIndigo =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:102",
                    sender = "VM-INDIGO-S",
                    body =
                        "Your IndiGo flight 6E-204 BLR to DEL on 18 Dec 2026 at 07:15 AM is confirmed. " +
                            "PNR AB12CD. Web check-in opens 48 hrs prior.",
                    timestampEpochMillis = anchorMillis,
                ),
            )
        assertNotNull(confirmedIndigo)
        assertEquals(SmartCardCategory.FLIGHT, confirmedIndigo!!.category)
        assertEquals(ExtractionConfidence.HIGH, confirmedIndigo.confidence)
        assertEquals("IndiGo", confirmedIndigo.providerName)
        assertTrue(confirmedIndigo.title.contains("6E-204"))
        assertTrue(confirmedIndigo.title.contains("BLR to DEL"))

        val uncertainAirIndia =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:103",
                    sender = "AX-AIRIND-S",
                    body = "Air India flight update for your BOM to DEL travel on 20 Dec 2026 at 09:30 AM.",
                    timestampEpochMillis = anchorMillis,
                ),
            )
        assertNotNull(uncertainAirIndia)
        assertEquals(SmartCardCategory.FLIGHT, uncertainAirIndia!!.category)
        assertEquals(ExtractionConfidence.MEDIUM, uncertainAirIndia.confidence)
        assertEquals("Air India", uncertainAirIndia.providerName)
    }

    @Test
    fun `extracts BESCOM and MSEDCL utility electricity bills`() {
        val bescom =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:201",
                    sender = "AD-BESCOM-G",
                    body = "BESCOM Electricity Bill for CA 123456789 of Rs. 1,840.00 is due by 15-Dec-2026.",
                    timestampEpochMillis = anchorMillis,
                ),
            )
        assertNotNull(bescom)
        assertEquals(SmartCardCategory.UTILITY_BILL, bescom!!.category)
        assertEquals(ReminderType.BILL, bescom.reminderType)
        assertEquals(ExtractionConfidence.HIGH, bescom.confidence)
        assertEquals("BESCOM", bescom.providerName)
        assertEquals(184_000L, bescom.amountPaise)
        assertEquals(2, bescom.alertTriggerEpochMillis.size)

        val msedcl =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:202",
                    sender = "VM-MSEDCL-G",
                    body = "MSEDCL electricity bill Rs 2,350 due on 19/12/2026 for Consumer No 99887766.",
                    timestampEpochMillis = anchorMillis,
                ),
            )
        assertNotNull(msedcl)
        assertEquals("MSEDCL", msedcl!!.providerName)
        assertEquals(235_000L, msedcl.amountPaise)
    }

    @Test
    fun `extracts credit card bill, loan EMI, and insurance renewal`() {
        val creditCard =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:203",
                    sender = "AX-HDFCBK-S",
                    body = "HDFC Bank Credit Card XX4821 statement generated. Total due INR 18,450.00 due by 22-Dec-2026.",
                    timestampEpochMillis = anchorMillis,
                ),
            )
        assertNotNull(creditCard)
        assertEquals(SmartCardCategory.CREDIT_CARD_BILL, creditCard!!.category)
        assertEquals(ExtractionConfidence.HIGH, creditCard.confidence)
        assertEquals(1_845_000L, creditCard.amountPaise)

        val emi =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:204",
                    sender = "VM-BAJAJF-S",
                    body = "Reminder: Your Bajaj Finserv Loan EMI of Rs. 12,500 is due on 17-Dec-2026.",
                    timestampEpochMillis = anchorMillis,
                ),
            )
        assertNotNull(emi)
        assertEquals(SmartCardCategory.LOAN_EMI, emi!!.category)
        assertEquals(1_250_000L, emi.amountPaise)

        val insurance =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:205",
                    sender = "JD-LICIND-S",
                    body = "LIC Insurance Policy 887766554 renewal premium Rs 15,000 due by 28-Dec-2026.",
                    timestampEpochMillis = anchorMillis,
                ),
            )
        assertNotNull(insurance)
        assertEquals(SmartCardCategory.INSURANCE_RENEWAL, insurance!!.category)
        assertEquals(1_500_000L, insurance.amountPaise)
    }

    @Test
    fun `extracts bus, hotel, movie, appointment, and package delivery cards`() {
        val bus =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:301",
                    sender = "AX-REDBUS-S",
                    body = "redBus ticket confirmed! Booking ID RB99887 from Bengaluru to Hyderabad on 16-Dec-2026 22:00.",
                    timestampEpochMillis = anchorMillis,
                ),
            )
        assertEquals(SmartCardCategory.BUS, bus?.category)

        val hotel =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:302",
                    sender = "VM-MMTHTL-S",
                    body = "MakeMyTrip Hotel booking confirmed! Check-in on 19-Dec-2026. Booking ID MMT445566.",
                    timestampEpochMillis = anchorMillis,
                ),
            )
        assertEquals(SmartCardCategory.HOTEL, hotel?.category)

        val movie =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:303",
                    sender = "JD-BMSHOW-S",
                    body = "BookMyShow: 2 movie tickets booked for PVR Orion on 14-Dec-2026 07:30 PM. Seats F12, F13. Booking BMS77889.",
                    timestampEpochMillis = anchorMillis,
                ),
            )
        assertEquals(SmartCardCategory.MOVIE, movie?.category)

        val appointment =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:304",
                    sender = "AX-APOLLO-S",
                    body = "Apollo Clinic appointment confirmed for 15-Dec-2026 at 11:30 AM. Booking ID AP12345.",
                    timestampEpochMillis = anchorMillis,
                ),
            )
        assertEquals(SmartCardCategory.APPOINTMENT, appointment?.category)

        val delivery =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:305",
                    sender = "VM-AMAZON-S",
                    body = "Amazon: Your package is out for delivery today. Tracking AWB99887766.",
                    timestampEpochMillis = anchorMillis,
                ),
            )
        assertEquals(SmartCardCategory.PACKAGE_DELIVERY, delivery?.category)
    }

    @Test
    fun `skips TRAI -P promotional headers, 140 telemarketers, pure OTPs, and RBI AutoPay notices`() {
        val promoTrain =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:401",
                    sender = "GJ-TRAVEL-P",
                    body = "Book IRCTC train PNR 8421904412 Train No 12009 on 16-Dec-2026 and get 20% off!",
                    timestampEpochMillis = anchorMillis,
                ),
            )
        assertNull(promoTrain)

        val promoBill =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:402",
                    sender = "1409876543",
                    body = "BESCOM Electricity Bill Rs 1840 due on 15-Dec-2026 - pay via our app for cashback!",
                    timestampEpochMillis = anchorMillis,
                ),
            )
        assertNull(promoBill)

        val autoPay =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:403",
                    sender = "AX-HDFCBK-S",
                    body = "Your HDFC Bank A/c XX4821 will be debited Rs 649 on 16-Dec-2026 for Netflix AutoPay Mandate UMN12345.",
                    timestampEpochMillis = anchorMillis,
                ),
            )
        assertNull(autoPay)

        val otp =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:404",
                    sender = "AD-HDFCBK-T",
                    body = "482910 is your OTP for login on 15-Dec-2026. Do not share with anyone.",
                    timestampEpochMillis = anchorMillis,
                ),
            )
        assertNull(otp)
    }

    @Test
    fun `extraction latency stays well under 20 ms per message across batched sync`() {
        val sampleBatch =
            List(500) { idx ->
                SmartCardInput(
                    smsId = "sms:${1000 + idx}",
                    sender = if (idx % 2 == 0) "AD-IRCTCi-T" else "AD-BESCOM-G",
                    body =
                        if (idx % 2 == 0) {
                            "IRCTC: PNR 8421904412 Train No 12009 Shatabdi Express DOJ 16-Dec-2026 06:20 Coach C4 Seat 21."
                        } else {
                            "BESCOM Electricity Bill for CA 123456789 of Rs. 1,840.00 is due by 15-Dec-2026."
                        },
                    timestampEpochMillis = anchorMillis,
                )
            }

        val startNanos = System.nanoTime()
        var extractedCount = 0
        for (item in sampleBatch) {
            if (extractor.extract(item) != null) extractedCount++
        }
        val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000.0
        val perMessageMs = elapsedMs / sampleBatch.size

        assertEquals(sampleBatch.size, extractedCount)
        assertTrue(perMessageMs < 20.0, "Expected < 20 ms/msg, actual ${"%.3f".format(perMessageMs)} ms/msg")
    }

    @Test
    fun `reuses pre-parsed TraiHeaderInfo when provided and falls back to parsing sender when null`() {
        val body =
            "IRCTC: PNR 8421904412 Train No 12009 Shatabdi Express from Mumbai to Ahmedabad " +
                "DOJ 16-Dec-2026 06:20 Coach C4 Seat 21 Confirmed."
        val preParsed = TraiHeaderParser.parse("AD-IRCTCi-T")

        val fromNullFallback =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:501",
                    sender = "AD-IRCTCi-T",
                    body = body,
                    timestampEpochMillis = anchorMillis,
                    parsedHeader = null,
                ),
            )
        val fromParsedHeader =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:501",
                    sender = "AD-IRCTCi-T",
                    body = body,
                    timestampEpochMillis = anchorMillis,
                    parsedHeader = preParsed,
                ),
            )
        assertNotNull(fromNullFallback)
        assertEquals(fromNullFallback, fromParsedHeader)

        // When a promotional parsedHeader is supplied, extractor respects it without reparsing sender
        val skippedByParsedHeader =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:502",
                    sender = "AD-IRCTCi-T",
                    body = body,
                    timestampEpochMillis = anchorMillis,
                    parsedHeader = TraiHeaderParser.parse("AD-IRCTCi-P"),
                ),
            )
        assertNull(skippedByParsedHeader)
    }
}
