package com.mysmsapp.privatesms.intelligence.extractors

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.time.Month
import java.time.ZoneId
import java.time.ZoneOffset

class SmsDateParserTest {
    private val istZone = ZoneId.of("Asia/Kolkata")
    private val anchorDate = LocalDate.of(2026, 12, 20)
    private val anchorMillis =
        anchorDate
            .atTime(10, 0)
            .atZone(istZone)
            .toInstant()
            .toEpochMilli()

    @Test
    fun `parses numeric DMY with slashes hyphens and 2-digit or 4-digit years`() {
        assertEquals(LocalDate.of(2026, 12, 25), SmsDateParser.parseNumericDmyMatch("Expires 25/12/2026.")?.date)
        assertEquals(LocalDate.of(2027, 1, 5), SmsDateParser.parseNumericDmyMatch("Due by 05-01-27")?.date)
        assertEquals(LocalDate.of(2026, 3, 9), SmsDateParser.parseNumericDmyMatch("Date: 9/3/26")?.date)
        assertNull(SmsDateParser.parseNumericDmyMatch("Invalid 31/02/2026")?.date)
        assertNull(SmsDateParser.parseNumericDmyMatch("Out of range 99/99/2026")?.date)
    }

    @Test
    fun `parses alphabetic DMY and MDY with month abbreviations full names and ordinals`() {
        val monthSamples =
            listOf(
                "1st Jan 2027" to LocalDate.of(2027, Month.JANUARY, 1),
                "2nd February 2027" to LocalDate.of(2027, Month.FEBRUARY, 2),
                "3rd Mar, 2027" to LocalDate.of(2027, Month.MARCH, 3),
                "14-Apr-27" to LocalDate.of(2027, Month.APRIL, 14),
                "15 May 2027" to LocalDate.of(2027, Month.MAY, 15),
                "16th June 2027" to LocalDate.of(2027, Month.JUNE, 16),
                "17 Jul 2027" to LocalDate.of(2027, Month.JULY, 17),
                "18-Aug-2027" to LocalDate.of(2027, Month.AUGUST, 18),
                "19 Sept 2027" to LocalDate.of(2027, Month.SEPTEMBER, 19),
                "20th September 2027" to LocalDate.of(2027, Month.SEPTEMBER, 20),
                "21 Oct 2027" to LocalDate.of(2027, Month.OCTOBER, 21),
                "22 Nov 27" to LocalDate.of(2027, Month.NOVEMBER, 22),
                "31st December 2026" to LocalDate.of(2026, Month.DECEMBER, 31),
            )
        monthSamples.forEach { (text, expected) ->
            assertEquals(expected, SmsDateParser.parseAlphaDmyMatch(text, anchorDate)?.date, "DMY failed for '$text'")
        }

        assertEquals(
            LocalDate.of(2027, Month.JANUARY, 5),
            SmsDateParser.parseAlphaMdyMatch("Valid until Jan 5th, 2027", anchorDate)?.date,
        )
        assertEquals(
            LocalDate.of(2027, Month.SEPTEMBER, 9),
            SmsDateParser.parseAlphaMdyMatch("Due Sept-9-27", anchorDate)?.date,
        )
        assertNull(SmsDateParser.parseAlphaDmyMatch("Meeting at 10 Marchant Road", anchorDate)?.date)
    }

    @Test
    fun `rolls year forward when omitted date is before 14-day grace window and keeps current year inside grace window`() {
        // Anchor is 2026-12-20; grace cutoff is 2026-12-06.
        assertEquals(
            LocalDate.of(2027, Month.JANUARY, 5),
            SmsDateParser.parseAlphaDmyMatch("Offer valid till 5 Jan", anchorDate)?.date,
        )
        assertEquals(
            LocalDate.of(2027, Month.JANUARY, 5),
            SmsDateParser.parseAlphaMdyMatch("Valid until Jan 5", anchorDate)?.date,
        )
        // 2026-12-10 is 10 days before 2026-12-20 -> within 14-day grace window -> stays 2026.
        assertEquals(
            LocalDate.of(2026, Month.DECEMBER, 10),
            SmsDateParser.parseAlphaDmyMatch("Statement date 10 Dec", anchorDate)?.date,
        )
        // 2026-12-05 is 15 days before 2026-12-20 -> before 14-day grace window -> rolls to 2027.
        assertEquals(
            LocalDate.of(2027, Month.DECEMBER, 5),
            SmsDateParser.parseAlphaDmyMatch("Renewal on 5 Dec", anchorDate)?.date,
        )
    }

    @Test
    fun `parses ISO dates and rejects invalid calendar dates`() {
        assertEquals(
            listOf(LocalDate.of(2026, 12, 28)),
            SmsDateParser.findIsoDateMatches("Journey on 2026-12-28 confirmed").map { it.date }.toList(),
        )
        assertEquals(emptyList<ParsedDateMatch>(), SmsDateParser.findIsoDateMatches("Invalid 2026-02-30").toList())
    }

    @Test
    fun `sequence matchers yield all valid matches in order with exact ranges`() {
        val isoText = "Booked 2026-12-28 and return 2027-01-04"
        val isoMatches = SmsDateParser.findIsoDateMatches(isoText).toList()
        assertEquals(
            listOf(LocalDate.of(2026, 12, 28), LocalDate.of(2027, 1, 4)),
            isoMatches.map { it.date },
        )
        assertEquals(listOf("2026-12-28", "2027-01-04"), isoMatches.map { isoText.substring(it.range) })

        val dmyNumericText = "Windows 25/12/2026 or 05-01-27"
        val dmyNumericMatches = SmsDateParser.findNumericDmyMatches(dmyNumericText).toList()
        assertEquals(
            listOf(LocalDate.of(2026, 12, 25), LocalDate.of(2027, 1, 5)),
            dmyNumericMatches.map { it.date },
        )
        assertEquals(listOf("25/12/2026", "05-01-27"), dmyNumericMatches.map { dmyNumericText.substring(it.range) })

        val alphaDmyText = "Options: 24 Dec or 5 Jan"
        val alphaDmyMatches = SmsDateParser.findAlphaDmyMatches(alphaDmyText, anchorDate).toList()
        assertEquals(
            listOf(LocalDate.of(2026, 12, 24), LocalDate.of(2027, 1, 5)),
            alphaDmyMatches.map { it.date },
        )
        assertEquals(listOf("24 Dec", "5 Jan"), alphaDmyMatches.map { alphaDmyText.substring(it.range) })

        val alphaMdyText = "Options: Dec 24 or Jan 5th"
        val alphaMdyMatches = SmsDateParser.findAlphaMdyMatches(alphaMdyText, anchorDate).toList()
        assertEquals(
            listOf(LocalDate.of(2026, 12, 24), LocalDate.of(2027, 1, 5)),
            alphaMdyMatches.map { it.date },
        )
        assertEquals(listOf("Dec 24", "Jan 5th"), alphaMdyMatches.map { alphaMdyText.substring(it.range) })
    }

    @Test
    fun `sequence matchers skip invalid calendar dates while single-match methods return null`() {
        val isoInput = "Invalid 2026-02-30 rescheduled to 2026-12-28"
        val isoMatches = SmsDateParser.findIsoDateMatches(isoInput).toList()
        assertEquals(1, isoMatches.size)
        assertEquals(LocalDate.of(2026, 12, 28), isoMatches.single().date)
        assertEquals("2026-12-28", isoInput.substring(isoMatches.single().range))

        val numericInput = "Invalid 31/02/2026 rescheduled to 28/12/2026"
        assertNull(SmsDateParser.parseNumericDmyMatch(numericInput))
        val numericMatches = SmsDateParser.findNumericDmyMatches(numericInput).toList()
        assertEquals(1, numericMatches.size)
        assertEquals(LocalDate.of(2026, 12, 28), numericMatches.single().date)
        assertEquals("28/12/2026", numericInput.substring(numericMatches.single().range))

        val alphaDmyInput = "Invalid 31 Feb 2026 rescheduled to 5 Jan"
        assertNull(SmsDateParser.parseAlphaDmyMatch(alphaDmyInput, anchorDate))
        val alphaDmyMatches = SmsDateParser.findAlphaDmyMatches(alphaDmyInput, anchorDate).toList()
        assertEquals(1, alphaDmyMatches.size)
        assertEquals(LocalDate.of(2027, 1, 5), alphaDmyMatches.single().date)
        assertEquals("5 Jan", alphaDmyInput.substring(alphaDmyMatches.single().range))

        val alphaMdyInput = "Invalid Feb 31, 2026 rescheduled to Jan 5"
        assertNull(SmsDateParser.parseAlphaMdyMatch(alphaMdyInput, anchorDate))
        val alphaMdyMatches = SmsDateParser.findAlphaMdyMatches(alphaMdyInput, anchorDate).toList()
        assertEquals(1, alphaMdyMatches.size)
        assertEquals(LocalDate.of(2027, 1, 5), alphaMdyMatches.single().date)
        assertEquals("Jan 5", alphaMdyInput.substring(alphaMdyMatches.single().range))
    }

    @Test
    fun `CouponExpiryParser and SmartCardParsingSupport share aligned rollover and format parsing`() {
        val zones =
            listOf(
                istZone,
                ZoneId.of("America/Los_Angeles"),
                ZoneId.of("Pacific/Auckland"),
                ZoneOffset.UTC,
            )
        for (zone in zones) {
            val zonedAnchorMillis =
                anchorDate
                    .atTime(10, 0)
                    .atZone(zone)
                    .toInstant()
                    .toEpochMilli()

            val couponMillis =
                CouponExpiryParser.parseExpiryEpochMillis(
                    body = "Use code NY2027 valid until Jan 5th!",
                    lower = "use code ny2027 valid until jan 5th!",
                    anchorEpochMillis = zonedAnchorMillis,
                    zoneId = zone,
                )
            assertNotNull(couponMillis)
            assertEquals(
                LocalDate.of(2027, Month.JANUARY, 5),
                Instant.ofEpochMilli(couponMillis!!).atZone(zone).toLocalDate(),
            )

            val smartCardRolloverMillis =
                SmartCardParsingSupport.parseEventEpochMillis(
                    body = "BESCOM Electricity Bill due by 5th Jan",
                    anchorMillis = zonedAnchorMillis,
                    defaultHour = 9,
                    defaultMinute = 0,
                    zoneId = zone,
                )
            assertNotNull(smartCardRolloverMillis)
            assertEquals(
                LocalDate.of(2027, Month.JANUARY, 5),
                Instant.ofEpochMilli(smartCardRolloverMillis!!).atZone(zone).toLocalDate(),
            )

            val smartCardGraceMillis =
                SmartCardParsingSupport.parseEventEpochMillis(
                    body = "BESCOM Electricity Bill due by 10 Dec",
                    anchorMillis = zonedAnchorMillis,
                    defaultHour = 9,
                    defaultMinute = 0,
                    zoneId = zone,
                )
            assertNotNull(smartCardGraceMillis)
            assertEquals(
                LocalDate.of(2026, Month.DECEMBER, 10),
                Instant.ofEpochMilli(smartCardGraceMillis!!).atZone(zone).toLocalDate(),
            )
        }
    }

    @Test
    fun `parses bounded explicit timezone abbreviations and numeric offsets adjacent to dates or times`() {
        val positiveSamples =
            listOf(
                "18:30 IST." to ZoneId.of("Asia/Kolkata"),
                "18:30 (IST)" to ZoneId.of("Asia/Kolkata"),
                "18:30 UTC" to ZoneOffset.UTC,
                "18:30 GMT" to ZoneOffset.UTC,
                "18:30 PST" to ZoneOffset.ofHours(-8),
                "18:30 PDT" to ZoneOffset.ofHours(-7),
                "18:30 EST" to ZoneOffset.ofHours(-5),
                "18:30 EDT" to ZoneOffset.ofHours(-4),
                "18:30 BST" to ZoneOffset.ofHours(1),
                "18:30 CET" to ZoneOffset.ofHours(1),
                "18:30 SGT" to ZoneId.of("Asia/Singapore"),
                "18:30 AEST" to ZoneOffset.ofHours(10),
                "18:30 +05:30" to ZoneOffset.of("+05:30"),
                "18:30 -08:00" to ZoneOffset.of("-08:00"),
                "18:30 +0530" to ZoneOffset.of("+05:30"),
                "18:30 UTC+5:30" to ZoneOffset.of("+05:30"),
                "18:30 UTC+05:30" to ZoneOffset.of("+05:30"),
                "18:30 GMT-8" to ZoneOffset.ofHours(-8),
            )
        positiveSamples.forEach { (sample, expectedZone) ->
            val afterTime = "18:30".length
            assertEquals(expectedZone, SmsDateParser.parseAdjacentZoneId(sample, afterTime), "Failed for '$sample'")
        }
    }

    @Test
    fun `rejects single-letter tokens, common English words, and time ranges as timezone tokens`() {
        val negativeSamples =
            listOf(
                "18:30 Z",
                "18:30 T",
                "18:30 E",
                "18:30 at Mumbai",
                "18:30 in Delhi",
                "18:30 on Monday",
                "18:30 ested",
                "18:30 istanbul",
                "10:00-12:00",
                "10:00 - 12:00",
                "18:30 -20%",
                "18:30 +25:00",
            )
        negativeSamples.forEach { sample ->
            val afterTime = 5
            assertNull(SmsDateParser.parseAdjacentZoneId(sample, afterTime), "Should not match '$sample'")
        }
    }
}
