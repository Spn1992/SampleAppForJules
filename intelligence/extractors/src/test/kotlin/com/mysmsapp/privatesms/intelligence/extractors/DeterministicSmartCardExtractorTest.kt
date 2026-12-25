package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class DeterministicSmartCardExtractorTest {
    private val extractor = DeterministicSmartCardExtractor()
    private val istZone = ZoneId.of("Asia/Kolkata")
    private val anchorMillis: Long =
        LocalDate
            .of(2026, 12, 10)
            .atTime(10, 0)
            .atZone(istZone)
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
                    zoneId = istZone,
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
                    zoneId = istZone,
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
        assertEquals(ReminderType.EVENT, movie?.reminderType)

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
        assertEquals(ReminderType.APPOINTMENT, appointment?.reminderType)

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
        assertEquals(ReminderType.DELIVERY, delivery?.reminderType)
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
                    zoneId = istZone,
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
                    zoneId = istZone,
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
                    zoneId = istZone,
                ),
            )
        assertNull(skippedByParsedHeader)
    }

    @Test
    fun `schedules bill events and 9 AM alerts in supplied device ZoneId`() {
        val zones = listOf(ZoneId.of("America/Los_Angeles"), ZoneId.of("Pacific/Auckland"), ZoneOffset.UTC, istZone)

        for (zone in zones) {
            val localAnchor =
                LocalDate
                    .of(2026, 12, 10)
                    .atTime(8, 0)
                    .atZone(zone)
                    .toInstant()
                    .toEpochMilli()
            val bill =
                extractor.extract(
                    SmartCardInput(
                        smsId = "sms:bill-${zone.id}",
                        sender = "AD-BESCOM-G",
                        body = "BESCOM Electricity Bill for CA 123456789 of Rs. 1,840.00 is due by 15-Dec-2026.",
                        timestampEpochMillis = localAnchor,
                        zoneId = zone,
                    ),
                )
            assertNotNull(bill)
            val expectedBillEvent =
                LocalDate
                    .of(2026, 12, 15)
                    .atTime(9, 0)
                    .atZone(zone)
                    .toInstant()
                    .toEpochMilli()
            val expectedThreeDaysBefore =
                LocalDate
                    .of(2026, 12, 12)
                    .atTime(9, 0)
                    .atZone(zone)
                    .toInstant()
                    .toEpochMilli()
            assertEquals(expectedBillEvent, bill!!.eventEpochMillis)
            assertEquals(listOf(expectedThreeDaysBefore, expectedBillEvent), bill.alertTriggerEpochMillis)
        }
    }

    @Test
    fun `schedules appointment and package delivery fallback events in supplied device ZoneId`() {
        val zones = listOf(ZoneId.of("America/Los_Angeles"), ZoneId.of("Pacific/Auckland"), ZoneOffset.UTC, istZone)

        for (zone in zones) {
            val localAnchor =
                LocalDate
                    .of(2026, 12, 10)
                    .atTime(8, 0)
                    .atZone(zone)
                    .toInstant()
                    .toEpochMilli()
            val appointment =
                extractor.extract(
                    SmartCardInput(
                        smsId = "sms:appt-${zone.id}",
                        sender = "AX-APOLLO-S",
                        body = "Apollo Clinic appointment confirmed for 15-Dec-2026 at 03:00 PM. Booking ID AP12345.",
                        timestampEpochMillis = localAnchor,
                        zoneId = zone,
                    ),
                )
            assertNotNull(appointment)
            val expectedApptEvent =
                LocalDate
                    .of(2026, 12, 15)
                    .atTime(15, 0)
                    .atZone(zone)
                    .toInstant()
                    .toEpochMilli()
            assertEquals(expectedApptEvent, appointment!!.eventEpochMillis)
            assertEquals(listOf(expectedApptEvent - 7_200_000L), appointment.alertTriggerEpochMillis)

            val delivery =
                extractor.extract(
                    SmartCardInput(
                        smsId = "sms:deliv-${zone.id}",
                        sender = "VM-AMAZON-S",
                        body = "Amazon: Your package is out for delivery. Tracking AWB99887766.",
                        timestampEpochMillis = localAnchor,
                        zoneId = zone,
                    ),
                )
            assertNotNull(delivery)
            val expectedDeliveryFallback =
                LocalDate
                    .of(2026, 12, 10)
                    .atTime(10, 0)
                    .atZone(zone)
                    .toInstant()
                    .toEpochMilli()
            assertEquals(expectedDeliveryFallback, delivery!!.eventEpochMillis)
        }
    }

    @Test
    fun `resolves explicit IST token in flight SMS while keeping 9 AM alert in user device ZoneId`() {
        val londonZone = ZoneId.of("Europe/London")
        val anchorLondon =
            LocalDate
                .of(2026, 12, 10)
                .atTime(9, 0)
                .atZone(londonZone)
                .toInstant()
                .toEpochMilli()

        val flightIst =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:flt-ist",
                    sender = "VM-INDIGO-S",
                    body =
                        "Your IndiGo flight 6E-204 BLR to DEL on 18 Dec 2026 at 18:30 IST is confirmed. PNR AB12CD.",
                    timestampEpochMillis = anchorLondon,
                    zoneId = londonZone,
                ),
            )
        assertNotNull(flightIst)
        val expectedIstDeparture =
            LocalDate
                .of(2026, 12, 18)
                .atTime(18, 30)
                .atZone(istZone)
                .toInstant()
                .toEpochMilli()
        assertEquals(expectedIstDeparture, flightIst!!.eventEpochMillis)

        // 18 Dec 18:30 IST is 18 Dec 13:00 Europe/London -> day-before 9:00 AM alert is 17 Dec 09:00 Europe/London.
        val expectedLondonMorningAlert =
            LocalDate
                .of(2026, 12, 17)
                .atTime(9, 0)
                .atZone(londonZone)
                .toInstant()
                .toEpochMilli()
        assertEquals(
            listOf(expectedLondonMorningAlert, expectedIstDeparture - 10_800_000L),
            flightIst.alertTriggerEpochMillis,
        )
    }

    @Test
    fun `resolves numeric offset and UTC tokens in flight SMS regardless of device ZoneId`() {
        val losAngelesZone = ZoneId.of("America/Los_Angeles")
        val anchorLa =
            LocalDate
                .of(2026, 12, 10)
                .atTime(9, 0)
                .atZone(losAngelesZone)
                .toInstant()
                .toEpochMilli()

        val flightOffset =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:flt-offset",
                    sender = "VM-INDIGO-S",
                    body =
                        "Your IndiGo flight 6E-204 BLR to DEL on 18 Dec 2026 at 18:30 +05:30 is confirmed. PNR AB12CD.",
                    timestampEpochMillis = anchorLa,
                    zoneId = losAngelesZone,
                ),
            )
        assertNotNull(flightOffset)
        val expectedIstDeparture =
            LocalDate
                .of(2026, 12, 18)
                .atTime(18, 30)
                .atZone(istZone)
                .toInstant()
                .toEpochMilli()
        assertEquals(expectedIstDeparture, flightOffset!!.eventEpochMillis)
        val firstAlertLa = Instant.ofEpochMilli(flightOffset.alertTriggerEpochMillis.first()).atZone(losAngelesZone)
        assertEquals(LocalDate.of(2026, 12, 17), firstAlertLa.toLocalDate())
        assertEquals(9, firstAlertLa.hour)

        val flightUtc =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:flt-utc",
                    sender = "AX-AIRIND-S",
                    body = "Air India flight AI-101 DEL to LHR on 20 Dec 2026 at 14:00 UTC is confirmed. PNR XY98ZW.",
                    timestampEpochMillis = anchorLa,
                    zoneId = losAngelesZone,
                ),
            )
        assertNotNull(flightUtc)
        assertEquals(
            LocalDate
                .of(2026, 12, 20)
                .atTime(14, 0)
                .atZone(ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli(),
            flightUtc!!.eventEpochMillis,
        )
    }

    @Test
    fun `selects cue-anchored bill due dates over earlier statement dates and mixed formats`() {
        val ccCard =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:bill-today-payby",
                    sender = "AX-HDFCBK-S",
                    body = "HDFC Bank Credit Card XX4821 statement generated today. Total due INR 18,450.00. Pay by 15 Jan 2027.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertEquals(LocalDate.of(2027, 1, 15), Instant.ofEpochMilli(ccCard!!.eventEpochMillis).atZone(istZone).toLocalDate())
        assertEquals(
            listOf(LocalDate.of(2027, 1, 12), LocalDate.of(2027, 1, 15)),
            ccCard.alertTriggerEpochMillis.map { Instant.ofEpochMilli(it).atZone(istZone).toLocalDate() },
        )

        val sameFmt =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:bill-same-fmt",
                    sender = "JD-LICIND-S",
                    body = "LIC Insurance Policy 887766554 notice dated 01-Dec-2026. Renewal premium Rs 15,000 due by 22-Dec-2026.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertEquals(LocalDate.of(2026, 12, 22), Instant.ofEpochMilli(sameFmt!!.eventEpochMillis).atZone(istZone).toLocalDate())

        val mixedFmt =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:bill-mixed-fmt",
                    sender = "AD-BESCOM-G",
                    body = "BESCOM Electricity Bill dated 2026-12-01 for CA 123456789 of Rs. 1,840.00. Due date: 18/12/2026.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertEquals(LocalDate.of(2026, 12, 18), Instant.ofEpochMilli(mixedFmt!!.eventEpochMillis).atZone(istZone).toLocalDate())
    }

    @Test
    fun `handles cue-anchored relative bill dates and preserves delivery today behavior`() {
        val dueToday =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:bill-due-today",
                    sender = "AD-BESCOM-G",
                    body = "BESCOM Electricity Bill dated 01-Dec-2026 of Rs. 1,200.00 is due today.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertEquals(LocalDate.of(2026, 12, 10), Instant.ofEpochMilli(dueToday!!.eventEpochMillis).atZone(istZone).toLocalDate())

        val payByTomorrow =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:emi-pay-tomorrow",
                    sender = "VM-BAJAJF-S",
                    body = "Bajaj Finserv Loan EMI Rs 12,500 notice dated 01-Dec-2026. Pay by tomorrow.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertEquals(LocalDate.of(2026, 12, 11), Instant.ofEpochMilli(payByTomorrow!!.eventEpochMillis).atZone(istZone).toLocalDate())

        val deliveryToday =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:deliv-today",
                    sender = "VM-AMAZON-S",
                    body = "Amazon: Your package is out for delivery today (original estimate 15-Dec-2026). Tracking AWB99887766.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertEquals(LocalDate.of(2026, 12, 10), Instant.ofEpochMilli(deliveryToday!!.eventEpochMillis).atZone(istZone).toLocalDate())
    }
}

class PaidBillReceiptSmartCardExtractorTest {
    private val extractor = DeterministicSmartCardExtractor()
    private val istZone = ZoneId.of("Asia/Kolkata")
    private val anchorMillis: Long =
        LocalDate
            .of(2026, 12, 10)
            .atTime(10, 0)
            .atZone(istZone)
            .toInstant()
            .toEpochMilli()

    @Test
    fun `rejects paid credit card, loan EMI, insurance, and utility payment receipts`() {
        val receipts =
            listOf(
                "AX-HDFCBK-S" to "Thank you for your HDFC Credit Card XX1234 bill payment of Rs 15,000 received on 20-Dec-2026.",
                "AX-SBICRD-S" to "Payment of INR 18,450.00 has been credited to your credit card XX4821 on 20-Dec-2026.",
                "VM-ICICIB-S" to "We have received your payment of Rs. 9,500 towards ICICI Credit Card XX9012 on 18-Dec-2026.",
                "VM-BAJAJF-S" to "Bajaj Finserv Loan EMI of Rs 12,500 for Loan LN998877 has been paid on 17-Dec-2026.",
                "VM-BAJAJF-S" to "Your Bajaj Finserv Loan EMI of Rs 12,500 due on 17-Dec-2026 has been paid successfully.",
                "AX-HDFCBK-S" to "HDFC Bank Loan EMI paid Rs 12,500 on 17-Dec-2026. Payment successful.",
                "JD-LICIND-S" to "LIC Insurance Policy 887766554 renewal premium paid Rs 15,000 on 20-Dec-2026. Policy renewed.",
                "AD-BESCOM-G" to "BESCOM Electricity Bill for CA 123456789 of Rs. 1,840.00 paid successfully on 15-Dec-2026.",
            )
        receipts.forEachIndexed { idx, (sender, body) ->
            val card =
                extractor.extract(
                    SmartCardInput(
                        smsId = "sms:receipt-$idx",
                        sender = sender,
                        body = body,
                        timestampEpochMillis = anchorMillis,
                        zoneId = istZone,
                    ),
                )
            assertNull(card, "Expected payment receipt to be suppressed: $body")
        }
    }

    @Test
    fun `preserves upcoming bills with paid disclaimers, future debits, or historical payment lines`() {
        val upcomingBills =
            listOf(
                Triple(
                    "AD-BESCOM-G",
                    "BESCOM Electricity Bill for CA 123456789 of Rs. 1,840.00 is due by 15-Dec-2026. Ignore if already paid.",
                    SmartCardCategory.UTILITY_BILL,
                ),
                Triple(
                    "AX-HDFCBK-S",
                    "HDFC Bank Credit Card XX4821 bill of Rs 18,450 is due by 22-Dec-2026. Please ignore if paid.",
                    SmartCardCategory.CREDIT_CARD_BILL,
                ),
                Triple(
                    "VM-BAJAJF-S",
                    "Your Bajaj Finserv Loan EMI of Rs. 12,500 will be debited from A/c XX4821 on 17-Dec-2026.",
                    SmartCardCategory.LOAN_EMI,
                ),
                Triple(
                    "AX-HDFCBK-S",
                    "HDFC Bank Credit Card XX4821 statement generated. Last payment received Rs 12,000 on 18-Nov-2026. " +
                        "Total due INR 18,450.00 due by 22-Dec-2026.",
                    SmartCardCategory.CREDIT_CARD_BILL,
                ),
                Triple(
                    "JD-LICIND-S",
                    "LIC Insurance Policy 887766554 previous payment of Rs 15,000 received on 20-Dec-2025. " +
                        "Renewal premium Rs 15,000 payable by 28-Dec-2026.",
                    SmartCardCategory.INSURANCE_RENEWAL,
                ),
            )
        upcomingBills.forEachIndexed { idx, (sender, body, expectedCategory) ->
            val card =
                extractor.extract(
                    SmartCardInput(
                        smsId = "sms:upcoming-$idx",
                        sender = sender,
                        body = body,
                        timestampEpochMillis = anchorMillis,
                        zoneId = istZone,
                    ),
                )
            assertNotNull(card, "Expected upcoming bill to be extracted: $body")
            assertEquals(expectedCategory, card!!.category)
        }
    }

    @Test
    fun `preserves upcoming bills with future or negated paid, renewed, and received phrasing`() {
        val upcomingBills =
            listOf(
                Triple(
                    "AX-HDFCBK-S",
                    "HDFC Credit Card bill of Rs 18,450 to be paid by 22-Dec-2026.",
                    SmartCardCategory.CREDIT_CARD_BILL,
                ),
                Triple(
                    "JD-LICIND-S",
                    "LIC Insurance Policy 887766554 premium Rs 15,000 to be renewed by 28-Dec-2026.",
                    SmartCardCategory.INSURANCE_RENEWAL,
                ),
                Triple(
                    "AD-BESCOM-G",
                    "Electricity bill of Rs 1,200 not paid yet, due by 15-Dec-2026.",
                    SmartCardCategory.UTILITY_BILL,
                ),
                Triple(
                    "AX-HDFCBK-S",
                    "HDFC Credit Card XX4821 bill of Rs 18,450 due by 22-Dec-2026. " +
                        "Late fee applies if payment is not received by due date.",
                    SmartCardCategory.CREDIT_CARD_BILL,
                ),
            )
        upcomingBills.forEachIndexed { idx, (sender, body, expectedCategory) ->
            val card =
                extractor.extract(
                    SmartCardInput(
                        smsId = "sms:upcoming-negated-$idx",
                        sender = sender,
                        body = body,
                        timestampEpochMillis = anchorMillis,
                        zoneId = istZone,
                    ),
                )
            assertNotNull(card, "Expected upcoming bill to be extracted: $body")
            assertEquals(expectedCategory, card!!.category)
        }
    }
}

class ExpressDisambiguationSmartCardExtractorTest {
    private val extractor = DeterministicSmartCardExtractor()
    private val istZone = ZoneId.of("Asia/Kolkata")
    private val anchorMillis: Long =
        LocalDate
            .of(2026, 12, 10)
            .atTime(10, 0)
            .atZone(istZone)
            .toInstant()
            .toEpochMilli()

    @Test
    fun `extracts American Express credit card bill and suppresses paid Amex receipts`() {
        val amexBill =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:amex-bill",
                    sender = "AX-AMEXIN-S",
                    body =
                        "American Express Credit Card XX4821 statement generated. " +
                            "Total due INR 24,500.00 due by 22-Dec-2026.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertNotNull(amexBill)
        assertEquals(SmartCardCategory.CREDIT_CARD_BILL, amexBill!!.category)
        assertEquals(ReminderType.BILL, amexBill.reminderType)
        assertEquals(ExtractionConfidence.HIGH, amexBill.confidence)
        assertEquals("Amex", amexBill.providerName)
        assertEquals(2_450_000L, amexBill.amountPaise)
        assertEquals("Card XX4821", amexBill.referenceCode)

        val paidAmexReceipt =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:amex-paid",
                    sender = "AX-AMEXIN-S",
                    body =
                        "Thank you for your American Express Credit Card XX4821 " +
                            "bill payment of Rs 24,500 received on 20-Dec-2026.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertNull(paidAmexReceipt)
    }

    @Test
    fun `extracts Air India Express flights without misclassifying as train`() {
        val flight =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:aix-flight",
                    sender = "VM-AIRIXP-S",
                    body =
                        "Your Air India Express flight IX-456 BLR to DXB on 18 Dec 2026 " +
                            "at 07:15 AM is confirmed. PNR AB12CD.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertNotNull(flight)
        assertEquals(SmartCardCategory.FLIGHT, flight!!.category)
        assertEquals(ReminderType.TRAVEL, flight.reminderType)
        assertEquals(ExtractionConfidence.HIGH, flight.confidence)
        assertEquals("Air India Express", flight.providerName)
        assertTrue(flight.title.contains("IX-456"))
        assertTrue(flight.title.contains("BLR to DXB"))
        assertTrue(flight.referenceCode!!.contains("PNR AB12CD"))
    }

    @Test
    fun `extracts courier express deliveries without misclassifying as train`() {
        val blueDart =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:bluedart-express",
                    sender = "VM-BLUDRT-S",
                    body =
                        "Blue Dart Express: Your package is out for delivery on 15-Dec-2026. " +
                            "Tracking AWB99887766.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertNotNull(blueDart)
        assertEquals(SmartCardCategory.PACKAGE_DELIVERY, blueDart!!.category)
        assertEquals(ReminderType.DELIVERY, blueDart.reminderType)
        assertEquals(ExtractionConfidence.HIGH, blueDart.confidence)
        assertEquals("Blue Dart", blueDart.providerName)
        assertEquals("Track AWB99887766", blueDart.referenceCode)

        val dtdc =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:dtdc-express",
                    sender = "AX-DTDCSH-S",
                    body = "DTDC Express shipment arriving on 16-Dec-2026. Tracking AWB11223344.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertNotNull(dtdc)
        assertEquals(SmartCardCategory.PACKAGE_DELIVERY, dtdc!!.category)
        assertEquals("DTDC", dtdc.providerName)
    }

    @Test
    fun `preserves non-IRCTC Express trains when corroborating rail signals are present`() {
        val withPnrAndCoach =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:karnataka-pnr-coach",
                    sender = "AX-RAILWY-S",
                    body =
                        "Karnataka Express PNR 8421904412 from Bengaluru to New Delhi " +
                            "on 16-Dec-2026 19:20 Coach B2 Berth 14 Confirmed.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertNotNull(withPnrAndCoach)
        assertEquals(SmartCardCategory.TRAIN, withPnrAndCoach!!.category)
        assertEquals(ReminderType.TRAVEL, withPnrAndCoach.reminderType)
        assertEquals(ExtractionConfidence.HIGH, withPnrAndCoach.confidence)
        assertTrue(withPnrAndCoach.title.contains("Karnataka Express"))
        assertTrue(withPnrAndCoach.referenceCode!!.contains("PNR 8421904412"))
        assertTrue(withPnrAndCoach.referenceCode!!.contains("Coach B2 Seat 14"))

        val withTrainNumber =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:karnataka-train-no",
                    sender = "AX-RAILWY-S",
                    body =
                        "Karnataka Express Train 12627 from Bengaluru to New Delhi " +
                            "on 16-Dec-2026 19:20 Confirmed.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertNotNull(withTrainNumber)
        assertEquals(SmartCardCategory.TRAIN, withTrainNumber!!.category)
        assertTrue(withTrainNumber.title.contains("Karnataka Express 12627"))

        val withDojOnly =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:karnataka-doj",
                    sender = "AX-RAILWY-S",
                    body = "Karnataka Express DOJ 16-Dec-2026 19:20 from Bengaluru to New Delhi.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertNotNull(withDojOnly)
        assertEquals(SmartCardCategory.TRAIN, withDojOnly!!.category)
        assertEquals(ExtractionConfidence.MEDIUM, withDojOnly.confidence)
        assertTrue(withDojOnly.title.contains("Karnataka Express"))
    }

    @Test
    fun `does not capture non-rail express brand names as train titles`() {
        val irctcPaidWithAmex =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:irctc-amex-title",
                    sender = "AD-IRCTCi-T",
                    body =
                        "IRCTC: Ticket booked via American Express for Train No 12627 " +
                            "DOJ 16-Dec-2026 19:20 PNR 8421904412 Coach B2.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertNotNull(irctcPaidWithAmex)
        assertEquals(SmartCardCategory.TRAIN, irctcPaidWithAmex!!.category)
        assertEquals("Train 12627", irctcPaidWithAmex.title)

        val amexBeforeTrainName =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:amex-before-karnataka",
                    sender = "AX-RAILWY-S",
                    body =
                        "Paid via American Express. Karnataka Express " +
                            "PNR 8421904412 Coach B2 on 16-Dec-2026.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertNotNull(amexBeforeTrainName)
        assertEquals(SmartCardCategory.TRAIN, amexBeforeTrainName!!.category)
        assertEquals("Karnataka Express", amexBeforeTrainName.title)
    }
}

class CancelledBookingSmartCardExtractorTest {
    private val extractor = DeterministicSmartCardExtractor()
    private val istZone = ZoneId.of("Asia/Kolkata")
    private val anchorMillis: Long =
        LocalDate
            .of(2026, 12, 10)
            .atTime(10, 0)
            .atZone(istZone)
            .toInstant()
            .toEpochMilli()

    @Test
    fun `suppresses cancelled train, flight, bus, hotel, movie, and appointment SMS`() {
        val cancelledMessages =
            listOf(
                "AD-IRCTCi-T" to
                    "IRCTC: PNR 8421904412 Train No 12009 Shatabdi Express DOJ 16-Dec-2026 06:20 " +
                    "has been cancelled. Cancellation charges Rs 240 deducted. Refund Rs 960 initiated.",
                "AD-IRCTCi-T" to
                    "IRCTC: Cancellation of PNR 8421904412 Train No 12009 DOJ 16-Dec-2026 processed.",
                "VM-INDIGO-S" to
                    "IndiGo: Your flight 6E-204 BLR to DEL on 18 Dec 2026 at 07:15 AM is canceled. " +
                    "PNR AB12CD. Full refund initiated.",
                "AX-AIRIND-S" to
                    "Air India: We have cancelled flight AI-101 DEL to LHR on 20 Dec 2026 at 14:00. PNR XY98ZW.",
                "AX-REDBUS-S" to
                    "redBus: Cancellation confirmed for Booking ID RB99887 from Bengaluru to Hyderabad " +
                    "on 16-Dec-2026 22:00.",
                "VM-MMTHTL-S" to
                    "MakeMyTrip: Your hotel booking MMT445566 with check-in on 19-Dec-2026 " +
                    "has been cancelled successfully.",
                "JD-BMSHOW-S" to
                    "BookMyShow: Your 2 movie tickets for PVR Orion on 14-Dec-2026 07:30 PM " +
                    "(Booking BMS77889) have been cancelled.",
                "AX-APOLLO-S" to
                    "Apollo Clinic: Your appointment on 15-Dec-2026 at 11:30 AM (Booking ID AP12345) " +
                    "has been canceled as requested.",
                "AX-PRACTO-S" to
                    "Practo: Consultation on 15-Dec-2026 at 03:00 PM (Booking ID PR9988) stands cancelled.",
            )

        cancelledMessages.forEachIndexed { idx, (sender, body) ->
            val card =
                extractor.extract(
                    SmartCardInput(
                        smsId = "sms:cancelled-$idx",
                        sender = sender,
                        body = body,
                        timestampEpochMillis = anchorMillis,
                        zoneId = istZone,
                    ),
                )
            assertNull(card, "Expected cancelled booking SMS to be suppressed: $body")
        }
    }

    @Test
    fun `preserves active bookings mentioning cancellation policies, fees, or instructions to cancel`() {
        val activeBookings =
            listOf(
                Triple(
                    "AD-IRCTCi-T",
                    "IRCTC: PNR 8421904412 Train No 12009 Shatabdi Express from Mumbai to Ahmedabad " +
                        "DOJ 16-Dec-2026 06:20 Coach C4 Seat 21 Confirmed. " +
                        "Cancellation policy applies; full refund if cancelled 48 hrs prior.",
                    SmartCardCategory.TRAIN,
                ),
                Triple(
                    "VM-INDIGO-S",
                    "Your IndiGo flight 6E-204 BLR to DEL on 18 Dec 2026 at 07:15 AM is confirmed. " +
                        "PNR AB12CD. Cancellation charges apply. To cancel or reschedule, visit goindigo.in.",
                    SmartCardCategory.FLIGHT,
                ),
                Triple(
                    "AX-REDBUS-S",
                    "redBus ticket confirmed! Booking ID RB99887 from Bengaluru to Hyderabad on 16-Dec-2026 22:00. " +
                        "Rs 150 cancellation fee applies if ticket is cancelled before departure.",
                    SmartCardCategory.BUS,
                ),
                Triple(
                    "VM-MMTHTL-S",
                    "MakeMyTrip Hotel booking confirmed! Check-in on 19-Dec-2026. Booking ID MMT445566. " +
                        "Free cancellation till 17-Dec-2026.",
                    SmartCardCategory.HOTEL,
                ),
                Triple(
                    "JD-BMSHOW-S",
                    "BookMyShow: 2 movie tickets booked for PVR Orion on 14-Dec-2026 07:30 PM. " +
                        "Seats F12, F13. Booking BMS77889. Tickets once booked cannot be cancelled or refunded.",
                    SmartCardCategory.MOVIE,
                ),
                Triple(
                    "AX-APOLLO-S",
                    "Apollo Clinic appointment confirmed for 15-Dec-2026 at 11:30 AM. Booking ID AP12345. " +
                        "Please ignore if already cancelled. You can cancel or reschedule up to 2 hrs prior.",
                    SmartCardCategory.APPOINTMENT,
                ),
            )

        activeBookings.forEachIndexed { idx, (sender, body, expectedCategory) ->
            val card =
                extractor.extract(
                    SmartCardInput(
                        smsId = "sms:active-policy-$idx",
                        sender = sender,
                        body = body,
                        timestampEpochMillis = anchorMillis,
                        zoneId = istZone,
                    ),
                )
            assertNotNull(card, "Expected active booking with cancellation disclaimer to extract: $body")
            assertEquals(expectedCategory, card!!.category)
        }
    }
}

class CueOrderingAndRegressionSmartCardExtractorTest {
    private val extractor = DeterministicSmartCardExtractor()
    private val istZone = ZoneId.of("Asia/Kolkata")
    private val anchorMillis: Long =
        LocalDate
            .of(2026, 12, 10)
            .atTime(10, 0)
            .atZone(istZone)
            .toInstant()
            .toEpochMilli()

    @Test
    fun `suppresses paid-receipt edge cases across trigger words`() {
        val suppressedReceipts =
            listOf(
                "AX-HDFCBK-S" to "Thank you for paying your HDFC Credit Card XX4821 bill of Rs 12,000 on 15-Dec-2026.",
                "JD-LICIND-S" to "Your LIC Insurance Policy 887766554 has been renewed on 20-Dec-2026.",
                "AX-SBICRD-S" to "Rs 9,500 credited to your SBI credit card XX4821 on 18-Dec-2026.",
                "AD-BESCOM-G" to "BESCOM Electricity Bill for CA 123456789 payment successful on 15-Dec-2026.",
                "VM-BAJAJF-S" to "Bajaj Finserv Loan EMI Rs 12,500 payment received on 17-Dec-2026.",
            )
        suppressedReceipts.forEachIndexed { idx, (sender, body) ->
            val card =
                extractor.extract(
                    SmartCardInput(
                        smsId = "sms:edge-paid-$idx",
                        sender = sender,
                        body = body,
                        timestampEpochMillis = anchorMillis,
                        zoneId = istZone,
                    ),
                )
            assertNull(card, "Expected paid receipt to be suppressed: $body")
        }
    }

    @Test
    fun `preserves bills with conditional paid disclaimers`() {
        val allowedDisclaimers =
            listOf(
                Triple(
                    "AD-BESCOM-G",
                    "BESCOM Electricity Bill for CA 123456789 of Rs. 1,840 is due by 15-Dec-2026. " +
                        "Kindly disregard this reminder if payment is already made.",
                    SmartCardCategory.UTILITY_BILL,
                ),
                Triple(
                    "AX-HDFCBK-S",
                    "HDFC Bank Credit Card XX4821 bill of Rs 18,450 due by 22-Dec-2026. " +
                        "If you have already paid, please ignore.",
                    SmartCardCategory.CREDIT_CARD_BILL,
                ),
                Triple(
                    "JD-LICIND-S",
                    "LIC Insurance Policy 887766554 renewal premium Rs 15,000 due by 28-Dec-2026. " +
                        "Ignore if premium paid.",
                    SmartCardCategory.INSURANCE_RENEWAL,
                ),
            )
        allowedDisclaimers.forEachIndexed { idx, (sender, body, expectedCategory) ->
            val card =
                extractor.extract(
                    SmartCardInput(
                        smsId = "sms:edge-disclaimer-$idx",
                        sender = sender,
                        body = body,
                        timestampEpochMillis = anchorMillis,
                        zoneId = istZone,
                    ),
                )
            assertNotNull(card, "Expected disclaimer bill to extract: $body")
            assertEquals(expectedCategory, card!!.category)
        }
    }

    @Test
    fun `extracts flight-code-only messages without generic flight or boarding keywords`() {
        val codeWithAirline =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:flt-code-only-1",
                    sender = "VM-INDIGO-S",
                    body = "Your 6E-204 BLR to DEL on 18 Dec 2026 at 07:15 AM is confirmed. PNR AB12CD.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertNotNull(codeWithAirline)
        assertEquals(SmartCardCategory.FLIGHT, codeWithAirline!!.category)
        assertEquals(ExtractionConfidence.HIGH, codeWithAirline.confidence)
        assertEquals("IndiGo", codeWithAirline.providerName)
        assertTrue(codeWithAirline.title.contains("6E-204"))

        val codeWithoutMatchedAirline =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:flt-code-only-2",
                    sender = "AX-TRAVEL-S",
                    body = "Itinerary update: 6E204 BOM to DEL on 19 Dec 2026 at 08:30 AM confirmed.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertNotNull(codeWithoutMatchedAirline)
        assertEquals(SmartCardCategory.FLIGHT, codeWithoutMatchedAirline!!.category)
        assertEquals("Airline", codeWithoutMatchedAirline.providerName)
        assertTrue(codeWithoutMatchedAirline.title.contains("6E204"))
    }

    @Test
    fun `extracts bus operator messages without generic bus keywords and generic bus keyword messages`() {
        val operatorOnly =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:bus-op-only",
                    sender = "AX-KSRTCB-S",
                    body = "KSRTC confirmed! Booking ID KS99887 from Bengaluru to Mysuru on 16-Dec-2026 07:30.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertNotNull(operatorOnly)
        assertEquals(SmartCardCategory.BUS, operatorOnly!!.category)
        assertEquals("KSRTC", operatorOnly.providerName)
        assertEquals(ExtractionConfidence.HIGH, operatorOnly.confidence)

        val keywordWithOperator =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:bus-kw-op",
                    sender = "AX-REDBUS-S",
                    body = "redBus bus ticket confirmed for 17-Dec-2026 21:00 from Pune to Mumbai. Booking RB12345.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertNotNull(keywordWithOperator)
        assertEquals(SmartCardCategory.BUS, keywordWithOperator!!.category)
        assertEquals("redBus", keywordWithOperator.providerName)

        val keywordOnly =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:bus-kw-only",
                    sender = "AX-TRAVEL-S",
                    body = "Your bus ticket from Chennai to Bengaluru is confirmed for 18-Dec-2026 20:00.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertNotNull(keywordOnly)
        assertEquals(SmartCardCategory.BUS, keywordOnly!!.category)
        assertEquals("Bus Operator", keywordOnly.providerName)
    }

    @Test
    fun `rejects provider-only utility and movie messages lacking required due or ticket cues`() {
        val utilityWithoutDueCue =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:util-no-due",
                    sender = "AD-BESCOM-G",
                    body = "BESCOM scheduled maintenance notice for your area on 15-Dec-2026 from 10:00 to 14:00.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertNull(utilityWithoutDueCue)

        val movieWithoutTicketCue =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:movie-no-ticket",
                    sender = "JD-BMSHOW-S",
                    body = "BookMyShow weekend newsletter for 15-Dec-2026: check out new events in your city.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertNull(movieWithoutTicketCue)

        val movieWithProviderAndSeat =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:movie-seat",
                    sender = "JD-BMSHOW-S",
                    body = "BookMyShow: PVR Orion on 14-Dec-2026 07:30 PM. Seat F12 confirmed. Booking BMS77889.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertNotNull(movieWithProviderAndSeat)
        assertEquals(SmartCardCategory.MOVIE, movieWithProviderAndSeat!!.category)
        assertEquals("BookMyShow", movieWithProviderAndSeat.providerName)
    }

    @Test
    fun `rejects 10000 non-matching commercial SMS messages cleanly and within latency budget`() {
        val templates =
            listOf(
                "AX-HDFCBK-T" to "Rs 450.00 debited from A/c XX4821 on 10-Dec-26 to VPA coffee@upi Ref 123456789012.",
                "VM-ICICIB-T" to "Your ICICI Bank A/c XX9012 available balance is INR 54,320.15 as of 10-Dec-2026.",
                "AD-SBIINB-S" to "Dear Customer, your net banking login from Chrome on Linux was successful.",
                "JD-ZOMATO-S" to "Your Zomato order #ZM992211 has been picked up by the delivery partner.",
                "AX-SWIGGY-S" to "Thanks for rating your Swiggy Instamart order! We value your feedback.",
                "VM-PAYTMB-T" to "Received Rs 1,200.00 in your Paytm Payments Bank account from friend@upi.",
                "AD-AIRTEL-S" to "You have used 50% of your daily 2GB high-speed data quota on Airtel.",
                "AX-MYNTRA-S" to "Your Myntra return request #MYN442211 has been approved for pickup.",
            )
        val batch =
            List(10_000) { idx ->
                val (sender, body) = templates[idx % templates.size]
                SmartCardInput(
                    smsId = "sms:nonmatch-$idx",
                    sender = sender,
                    body = body,
                    timestampEpochMillis = anchorMillis,
                    parsedHeader = TraiHeaderParser.parse(sender),
                    zoneId = istZone,
                )
            }

        // Warmup JIT before timing
        for (i in 0 until 500) {
            assertNull(extractor.extract(batch[i]))
        }

        val startNanos = System.nanoTime()
        var matched = 0
        for (item in batch) {
            if (extractor.extract(item) != null) matched++
        }
        val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000.0

        assertEquals(0, matched)
        assertTrue(elapsedMs < 5_000.0, "Expected 10,000 non-matching SMS < 5000 ms, actual ${"%.2f".format(elapsedMs)} ms")
    }
}
