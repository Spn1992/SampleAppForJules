package com.mysmsapp.privatesms.intelligence.extractors

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.time.Month

class SmsDateParserTest {
    private val anchorDate = LocalDate.of(2026, 12, 20)
    private val anchorMillis =
        anchorDate
            .atTime(10, 0)
            .atZone(SmsDateParser.IST_ZONE)
            .toInstant()
            .toEpochMilli()

    @Test
    fun `parses numeric DMY with slashes hyphens and 2-digit or 4-digit years`() {
        assertEquals(LocalDate.of(2026, 12, 25), SmsDateParser.parseNumericDmy("Expires 25/12/2026."))
        assertEquals(LocalDate.of(2027, 1, 5), SmsDateParser.parseNumericDmy("Due by 05-01-27"))
        assertEquals(LocalDate.of(2026, 3, 9), SmsDateParser.parseNumericDmy("Date: 9/3/26"))
        assertNull(SmsDateParser.parseNumericDmy("Invalid 31/02/2026"))
        assertNull(SmsDateParser.parseNumericDmy("Out of range 99/99/2026"))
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
            assertEquals(expected, SmsDateParser.parseAlphaDmy(text, anchorDate), "DMY failed for '$text'")
        }

        assertEquals(
            LocalDate.of(2027, Month.JANUARY, 5),
            SmsDateParser.parseAlphaMdy("Valid until Jan 5th, 2027", anchorDate),
        )
        assertEquals(
            LocalDate.of(2027, Month.SEPTEMBER, 9),
            SmsDateParser.parseAlphaMdy("Due Sept-9-27", anchorDate),
        )
        assertNull(SmsDateParser.parseAlphaDmy("Meeting at 10 Marchant Road", anchorDate))
    }

    @Test
    fun `rolls year forward when omitted date is before 14-day grace window and keeps current year inside grace window`() {
        // Anchor is 2026-12-20; grace cutoff is 2026-12-06.
        assertEquals(
            LocalDate.of(2027, Month.JANUARY, 5),
            SmsDateParser.parseAlphaDmy("Offer valid till 5 Jan", anchorDate),
        )
        assertEquals(
            LocalDate.of(2027, Month.JANUARY, 5),
            SmsDateParser.parseAlphaMdy("Valid until Jan 5", anchorDate),
        )
        // 2026-12-10 is 10 days before 2026-12-20 -> within 14-day grace window -> stays 2026.
        assertEquals(
            LocalDate.of(2026, Month.DECEMBER, 10),
            SmsDateParser.parseAlphaDmy("Statement date 10 Dec", anchorDate),
        )
        // 2026-12-05 is 15 days before 2026-12-20 -> before 14-day grace window -> rolls to 2027.
        assertEquals(
            LocalDate.of(2027, Month.DECEMBER, 5),
            SmsDateParser.parseAlphaDmy("Renewal on 5 Dec", anchorDate),
        )
    }

    @Test
    fun `parses ISO dates and rejects invalid calendar dates`() {
        assertEquals(LocalDate.of(2026, 12, 28), SmsDateParser.parseIsoDate("Journey on 2026-12-28 confirmed"))
        assertNull(SmsDateParser.parseIsoDate("Invalid 2026-02-30"))
    }

    @Test
    fun `CouponExpiryParser and SmartCardParsingSupport share aligned rollover and format parsing`() {
        val couponMillis =
            CouponExpiryParser.parseExpiryEpochMillis(
                body = "Use code NY2027 valid until Jan 5th!",
                lower = "use code ny2027 valid until jan 5th!",
                anchorEpochMillis = anchorMillis,
            )
        assertNotNull(couponMillis)
        assertEquals(
            LocalDate.of(2027, Month.JANUARY, 5),
            Instant.ofEpochMilli(couponMillis!!).atZone(SmsDateParser.IST_ZONE).toLocalDate(),
        )

        val smartCardRolloverMillis =
            SmartCardParsingSupport.parseEventEpochMillis(
                body = "BESCOM Electricity Bill due by 5th Jan",
                anchorMillis = anchorMillis,
                defaultHour = 9,
                defaultMinute = 0,
            )
        assertNotNull(smartCardRolloverMillis)
        assertEquals(
            LocalDate.of(2027, Month.JANUARY, 5),
            Instant.ofEpochMilli(smartCardRolloverMillis!!).atZone(SmsDateParser.IST_ZONE).toLocalDate(),
        )

        val smartCardGraceMillis =
            SmartCardParsingSupport.parseEventEpochMillis(
                body = "BESCOM Electricity Bill due by 10 Dec",
                anchorMillis = anchorMillis,
                defaultHour = 9,
                defaultMinute = 0,
            )
        assertNotNull(smartCardGraceMillis)
        assertEquals(
            LocalDate.of(2026, Month.DECEMBER, 10),
            Instant.ofEpochMilli(smartCardGraceMillis!!).atZone(SmsDateParser.IST_ZONE).toLocalDate(),
        )
    }
}
