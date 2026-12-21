package com.mysmsapp.privatesms.core.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

class PassbookFormattersTest {
    private val indiaZone = ZoneId.of("Asia/Kolkata")

    private fun expectedIst9Am(
        year: Int,
        month: Int,
        day: Int,
    ): Long =
        LocalDate
            .of(year, month, day)
            .atTime(9, 0)
            .atZone(indiaZone)
            .toInstant()
            .toEpochMilli()

    @Test
    fun `areNormalizedEquivalent matches exact strings and 5-char substrings without re-normalizing`() {
        assertTrue(MerchantNormalizer.areNormalizedEquivalent("netflix", "netflix"))
        assertTrue(MerchantNormalizer.areNormalizedEquivalent("clouddriveplus", "clouddrive"))
        assertTrue(MerchantNormalizer.areNormalizedEquivalent("clouddrive", "clouddriveplus"))
        assertFalse(MerchantNormalizer.areNormalizedEquivalent("uber", "ubereats"))
        assertFalse(MerchantNormalizer.areNormalizedEquivalent("swiggy", "zomato"))
    }

    @Test
    fun `areEquivalent delegates to normalize and areNormalizedEquivalent`() {
        assertTrue(MerchantNormalizer.areEquivalent("Netflix Entertainment Pvt Ltd", "netflix.com"))
        assertTrue(MerchantNormalizer.areEquivalent("CloudDrive Plus Pvt Ltd", "CloudDrive Services"))
        assertFalse(MerchantNormalizer.areEquivalent("Uber India", "UberEats India"))
    }

    @Test
    fun `toDisplayTitle reuses whitespace splitting and preserves short uppercase acronyms`() {
        assertEquals("Unknown Merchant", MerchantNormalizer.toDisplayTitle("   "))
        assertEquals("ABC Coffee House", MerchantNormalizer.toDisplayTitle("  ABC   coffee\thouse "))
        assertEquals("UPI Express Store", MerchantNormalizer.toDisplayTitle("UPI   EXPRESS   STORE"))
    }

    @Test
    fun `parseIndianDateToEpochMillis parses all supported full and year-less formats at 09 00 IST`() {
        val dec5 = expectedIst9Am(2026, 12, 5)
        val dec10 = expectedIst9Am(2026, 12, 10)
        val jan7 = expectedIst9Am(2025, 1, 7)

        assertEquals(dec5, SmsDateFormatter.parseIndianDateToEpochMillis("05-12-2026"))
        assertEquals(dec5, SmsDateFormatter.parseIndianDateToEpochMillis("5-12-2026"))
        assertEquals(dec5, SmsDateFormatter.parseIndianDateToEpochMillis("05/12/2026"))
        assertEquals(jan7, SmsDateFormatter.parseIndianDateToEpochMillis("7/1/2025"))
        assertEquals(dec5, SmsDateFormatter.parseIndianDateToEpochMillis("05-Dec-2026"))
        assertEquals(dec5, SmsDateFormatter.parseIndianDateToEpochMillis("5-Dec-2026"))
        assertEquals(dec5, SmsDateFormatter.parseIndianDateToEpochMillis("05 Dec 2026"))
        assertEquals(dec5, SmsDateFormatter.parseIndianDateToEpochMillis("5 Dec, 2026"))
        assertEquals(dec5, SmsDateFormatter.parseIndianDateToEpochMillis("2026-12-05"))

        // Year-less mandate dates resolve with defaultYear
        assertEquals(dec10, SmsDateFormatter.parseIndianDateToEpochMillis("10 Dec", defaultYear = 2026))
        assertEquals(dec5, SmsDateFormatter.parseIndianDateToEpochMillis("5 Dec", defaultYear = 2026))
        assertEquals(dec10, SmsDateFormatter.parseIndianDateToEpochMillis("10-Dec", defaultYear = 2026))
        assertEquals(dec5, SmsDateFormatter.parseIndianDateToEpochMillis("5-Dec", defaultYear = 2026))
    }

    @Test
    fun `parseIndianDateToEpochMillis returns null for blank or invalid dates`() {
        assertNull(SmsDateFormatter.parseIndianDateToEpochMillis(""))
        assertNull(SmsDateFormatter.parseIndianDateToEpochMillis("   "))
        assertNull(SmsDateFormatter.parseIndianDateToEpochMillis("not-a-date"))
        assertNull(SmsDateFormatter.parseIndianDateToEpochMillis("32-12-2026"))
        assertNull(SmsDateFormatter.parseIndianDateToEpochMillis("10-Foo-2026"))
    }

    @Test
    fun `SmsDateFormatter display methods respect default locale while parseMonthYearOrNull preserves English fallback`() {
        val originalLocale = Locale.getDefault()
        val feb11 = expectedIst9Am(2026, 2, 11)
        try {
            Locale.setDefault(Locale.US)
            val usDayMonth = SmsDateFormatter.formatDayMonth(feb11)
            val usMonthYear = SmsDateFormatter.formatMonthYear(feb11)

            Locale.setDefault(Locale.FRANCE)
            val frDayMonth = SmsDateFormatter.formatDayMonth(feb11)
            val frMonthYear = SmsDateFormatter.formatMonthYear(feb11)
            val expectedFrDayMonth =
                Instant
                    .ofEpochMilli(feb11)
                    .atZone(indiaZone)
                    .format(DateTimeFormatter.ofPattern("d MMM", Locale.FRANCE))

            assertEquals(expectedFrDayMonth, frDayMonth)
            assertNotEquals(usDayMonth, frDayMonth)
            assertEquals(YearMonth.of(2026, 2), SmsDateFormatter.parseMonthYearOrNull(frMonthYear))
            assertEquals(YearMonth.of(2026, 2), SmsDateFormatter.parseMonthYearOrNull(usMonthYear))
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun `SmsDateFormatter caches DateTimeFormatter instances per locale`() {
        val usDay1 = SmsDateFormatter.dayMonthFormatters.forLocale(Locale.US)
        val usDay2 = SmsDateFormatter.dayMonthFormatters.forLocale(Locale.US)
        val frDay = SmsDateFormatter.dayMonthFormatters.forLocale(Locale.FRANCE)
        assertSame(usDay1, usDay2)
        assertNotSame(usDay1, frDay)

        val usMonth1 = SmsDateFormatter.monthYearFormatters.forLocale(Locale.US)
        val usMonth2 = SmsDateFormatter.monthYearFormatters.forLocale(Locale.US)
        val frMonth = SmsDateFormatter.monthYearFormatters.forLocale(Locale.FRANCE)
        val enMonth1 = SmsDateFormatter.monthYearFormatters.forLocale(Locale.ENGLISH)
        val enMonth2 = SmsDateFormatter.monthYearFormatters.forLocale(Locale.ENGLISH)
        assertSame(usMonth1, usMonth2)
        assertSame(enMonth1, enMonth2)
        assertNotSame(usMonth1, frMonth)
    }

    @Test
    fun `formatAsPerLastSms and parseMonthYearOrNull handle prefixes and edge cases`() {
        val originalLocale = Locale.getDefault()
        val dec5 = expectedIst9Am(2026, 12, 5)
        try {
            Locale.setDefault(Locale.US)
            assertEquals("as per last SMS on 5 Dec", SmsDateFormatter.formatAsPerLastSms(dec5))
            assertEquals("as per SMS on 5 Dec", SmsDateFormatter.formatAsPerLastSms(dec5, compactPrefix = true))
            assertNull(SmsDateFormatter.parseMonthYearOrNull(""))
            assertNull(SmsDateFormatter.parseMonthYearOrNull("   "))
            assertNull(SmsDateFormatter.parseMonthYearOrNull("Invalid 2026"))
            assertEquals(YearMonth.of(2026, 12), SmsDateFormatter.parseMonthYearOrNull("  Dec 2026  "))
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun `InrCurrencyFormatter formats INR and foreign currencies with correct symbols, grouping, masking, and CSV decimals`() {
        assertEquals("₹1,23,456.78", InrCurrencyFormatter.formatAmount(12_345_678L, "INR"))
        assertEquals("-$20.00", InrCurrencyFormatter.formatAmount(2_000L, "USD", showNegativeSign = true))
        assertEquals("$12,345.67", InrCurrencyFormatter.formatAmount(1_234_567L, "USD"))
        assertEquals("€15.50", InrCurrencyFormatter.formatAmount(1_550L, "EUR"))
        assertEquals("£42.00", InrCurrencyFormatter.formatAmount(4_200L, "GBP"))
        assertEquals("¥1,500", InrCurrencyFormatter.formatAmount(1_500L, "JPY"))
        assertEquals("-¥1,500", InrCurrencyFormatter.formatAmount(1_500L, "JPY", showNegativeSign = true))
        assertEquals("AED 125.00", InrCurrencyFormatter.formatAmount(12_500L, "AED"))
        assertEquals("SGD 18.40", InrCurrencyFormatter.formatAmount(1_840L, "SGD"))
        assertEquals("CAD 30.00", InrCurrencyFormatter.formatAmount(3_000L, "CAD"))
        assertEquals("AUD 25.00", InrCurrencyFormatter.formatAmount(2_500L, "AUD"))
        assertEquals("CHF 19.95", InrCurrencyFormatter.formatAmount(1_995L, "CHF"))
        assertEquals("THB 450.00", InrCurrencyFormatter.formatAmount(45_000L, "THB"))
        assertEquals("MYR 88.50", InrCurrencyFormatter.formatAmount(8_850L, "MYR"))

        // Privacy masking
        assertEquals("$•••••", InrCurrencyFormatter.formatMaskedOrValue(2_000L, hideBalances = true, currencyCode = "USD"))
        assertEquals("$20.00", InrCurrencyFormatter.formatMaskedOrValue(2_000L, hideBalances = false, currencyCode = "USD"))

        // CSV decimals
        assertEquals("20.00", InrCurrencyFormatter.formatDecimalForCsv(2_000L, "USD"))
        assertEquals("1500", InrCurrencyFormatter.formatDecimalForCsv(1_500L, "JPY"))
        assertEquals("-1500", InrCurrencyFormatter.formatDecimalForCsv(-1_500L, "JPY"))
    }
}
