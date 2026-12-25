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
        assertNull(SmsDateFormatter.parseIndianDateToEpochMillis("02-01-202"))
    }

    @Test
    fun `parseIndianDateToEpochMillis parses 2-digit years across dash slash and space formats`() {
        val jan2Y27 = expectedIst9Am(2027, 1, 2)
        val jan5Y27 = expectedIst9Am(2027, 1, 5)

        assertEquals(jan2Y27, SmsDateFormatter.parseIndianDateToEpochMillis("02-Jan-27"))
        assertEquals(jan2Y27, SmsDateFormatter.parseIndianDateToEpochMillis("2-Jan-27"))
        assertEquals(jan2Y27, SmsDateFormatter.parseIndianDateToEpochMillis("02/Jan/27"))
        assertEquals(jan2Y27, SmsDateFormatter.parseIndianDateToEpochMillis("02-JAN-27"))
        assertEquals(jan5Y27, SmsDateFormatter.parseIndianDateToEpochMillis("05 Jan 27"))
        assertEquals(jan5Y27, SmsDateFormatter.parseIndianDateToEpochMillis("5 Jan, 27"))
        assertEquals(jan2Y27, SmsDateFormatter.parseIndianDateToEpochMillis("02/01/27"))
        assertEquals(jan2Y27, SmsDateFormatter.parseIndianDateToEpochMillis("02-01-27"))
        assertEquals(jan2Y27, SmsDateFormatter.parseIndianDateToEpochMillis("2/1/27"))
    }

    @Test
    fun `parseIndianDateToEpochMillis rolls over only year-less dates before reference timestamp`() {
        val dec30Y26 = expectedIst9Am(2026, 12, 30)
        val jan1Y26 = expectedIst9Am(2026, 1, 1)
        val jan2Y26 = expectedIst9Am(2026, 1, 2)
        val jan2Y27 = expectedIst9Am(2027, 1, 2)
        val jan5Y27 = expectedIst9Am(2027, 1, 5)

        // Year-less dates preceding reference date roll forward to defaultYear + 1
        assertEquals(
            jan2Y27,
            SmsDateFormatter.parseIndianDateToEpochMillis("02-Jan", defaultYear = 2026, referenceEpochMillis = dec30Y26),
        )
        assertEquals(
            jan5Y27,
            SmsDateFormatter.parseIndianDateToEpochMillis("05 Jan", defaultYear = 2026, referenceEpochMillis = dec30Y26),
        )

        // Year-less dates on or after reference date remain in defaultYear
        assertEquals(
            jan2Y26,
            SmsDateFormatter.parseIndianDateToEpochMillis("02-Jan", defaultYear = 2026, referenceEpochMillis = jan1Y26),
        )
        assertEquals(
            jan2Y26,
            SmsDateFormatter.parseIndianDateToEpochMillis("02-Jan", defaultYear = 2026, referenceEpochMillis = jan2Y26),
        )

        // Omitting referenceEpochMillis preserves backward-compatible behavior without rollover
        assertEquals(
            jan2Y26,
            SmsDateFormatter.parseIndianDateToEpochMillis("02-Jan", defaultYear = 2026),
        )

        // Explicit 2-digit and 4-digit years are never altered even when before referenceEpochMillis
        assertEquals(
            jan2Y26,
            SmsDateFormatter.parseIndianDateToEpochMillis("02-Jan-26", defaultYear = 2026, referenceEpochMillis = dec30Y26),
        )
        assertEquals(
            jan2Y26,
            SmsDateFormatter.parseIndianDateToEpochMillis("02/01/26", defaultYear = 2026, referenceEpochMillis = dec30Y26),
        )
        assertEquals(
            jan2Y26,
            SmsDateFormatter.parseIndianDateToEpochMillis("02 Jan 26", defaultYear = 2026, referenceEpochMillis = dec30Y26),
        )
        assertEquals(
            jan2Y26,
            SmsDateFormatter.parseIndianDateToEpochMillis("02-Jan-2026", defaultYear = 2026, referenceEpochMillis = dec30Y26),
        )
    }

    @Test
    fun `parseIndianDateToEpochMillis handles leap-day year-less rollover safely`() {
        val dec30Y27 = expectedIst9Am(2027, 12, 30)
        val dec30Y28 = expectedIst9Am(2028, 12, 30)

        // Non-leap 2027 rolling into leap year 2028 resolves to 29 Feb 2028
        assertEquals(
            expectedIst9Am(2028, 2, 29),
            SmsDateFormatter.parseIndianDateToEpochMillis("29-Feb", defaultYear = 2027, referenceEpochMillis = dec30Y27),
        )
        assertEquals(
            expectedIst9Am(2028, 2, 29),
            SmsDateFormatter.parseIndianDateToEpochMillis("29 Feb", defaultYear = 2027, referenceEpochMillis = dec30Y27),
        )

        // Leap year 2028 rolling into non-leap 2029 does not throw an uncaught exception
        assertEquals(
            expectedIst9Am(2029, 2, 28),
            SmsDateFormatter.parseIndianDateToEpochMillis("29-Feb", defaultYear = 2028, referenceEpochMillis = dec30Y28),
        )
        assertEquals(
            expectedIst9Am(2029, 2, 28),
            SmsDateFormatter.parseIndianDateToEpochMillis("29 Feb", defaultYear = 2028, referenceEpochMillis = dec30Y28),
        )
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
    fun `parseMonthYearOrNull handles edge cases`() {
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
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

    @Test
    fun `InrCurrencyFormatter formatMaskedAmountDisplay pairs visual mask with spoken label`() {
        assertEquals(
            MaskedAmountDisplay(visualText = "₹•••••", spokenText = "Amount hidden"),
            InrCurrencyFormatter.formatMaskedAmountDisplay(
                paise = 12_345_678L,
                hideBalances = true,
                hiddenAmountLabel = "Amount hidden",
            ),
        )
        assertEquals(
            MaskedAmountDisplay(visualText = "₹1,23,456.78", spokenText = "₹1,23,456.78"),
            InrCurrencyFormatter.formatMaskedAmountDisplay(
                paise = 12_345_678L,
                hideBalances = false,
                hiddenAmountLabel = "Amount hidden",
            ),
        )
        assertEquals(
            MaskedAmountDisplay(visualText = "₹•••••", spokenText = "Amount hidden"),
            InrCurrencyFormatter.formatMaskedAmountDisplay(
                paise = 50_000L,
                hideBalances = true,
                hiddenAmountLabel = "Amount hidden",
                showNegativeSign = true,
            ),
        )
        assertEquals(
            MaskedAmountDisplay(visualText = "-₹500", spokenText = "-₹500"),
            InrCurrencyFormatter.formatMaskedAmountDisplay(
                paise = 50_000L,
                hideBalances = false,
                hiddenAmountLabel = "Amount hidden",
                showNegativeSign = true,
            ),
        )
    }

    @Test
    fun `InrCurrencyFormatter formatMaskedAmountDisplay handles localized hidden labels and foreign currencies`() {
        assertEquals(
            MaskedAmountDisplay(visualText = "$•••••", spokenText = "Montant masqué"),
            InrCurrencyFormatter.formatMaskedAmountDisplay(
                paise = 2_000L,
                hideBalances = true,
                hiddenAmountLabel = "Montant masqué",
                currencyCode = "USD",
            ),
        )
        assertEquals(
            MaskedAmountDisplay(visualText = "$20.00", spokenText = "$20.00"),
            InrCurrencyFormatter.formatMaskedAmountDisplay(
                paise = 2_000L,
                hideBalances = false,
                hiddenAmountLabel = "Montant masqué",
                currencyCode = "USD",
            ),
        )
        assertEquals(
            MaskedAmountDisplay(visualText = "AED •••••", spokenText = "Amount hidden"),
            InrCurrencyFormatter.formatMaskedAmountDisplay(
                paise = 12_500L,
                hideBalances = true,
                hiddenAmountLabel = "Amount hidden",
                currencyCode = "AED",
            ),
        )
        assertEquals(
            MaskedAmountDisplay(visualText = "¥1,500", spokenText = "¥1,500"),
            InrCurrencyFormatter.formatMaskedAmountDisplay(
                paise = 1_500L,
                hideBalances = false,
                hiddenAmountLabel = "Amount hidden",
                currencyCode = "JPY",
            ),
        )
    }

    @Suppress("LongMethod")
    @Test
    fun `financialCycle helpers preserve exact calendar parity for day 1 and partition time without gaps for days 15 and 28`() {
        assertEquals(1, SmsDateFormatter.normalizeFinancialMonthStartDay(0))
        assertEquals(1, SmsDateFormatter.normalizeFinancialMonthStartDay(-10))
        assertEquals(1, SmsDateFormatter.normalizeFinancialMonthStartDay(1))
        assertEquals(15, SmsDateFormatter.normalizeFinancialMonthStartDay(15))
        assertEquals(28, SmsDateFormatter.normalizeFinancialMonthStartDay(28))
        assertEquals(28, SmsDateFormatter.normalizeFinancialMonthStartDay(31))

        // Day 1 == exact calendar month parity
        val dec2026 = YearMonth.of(2026, 12)
        assertEquals(
            SmsDateFormatter.monthEpochBounds(dec2026),
            SmsDateFormatter.financialCycleEpochBounds(dec2026, startDay = 1),
        )
        assertEquals(
            LocalDate.of(2026, 12, 1) to LocalDate.of(2026, 12, 31),
            SmsDateFormatter.financialCycleDateRange(dec2026, startDay = 1),
        )

        // Day 25: 25 Nov and 5 Dec map to cycle 2026-11; 24 Nov maps to 2026-10; 25 Dec maps to 2026-12
        assertEquals(
            YearMonth.of(2026, 10),
            SmsDateFormatter.financialCycleYearMonthOf(expectedIst9Am(2026, 11, 24), startDay = 25),
        )
        assertEquals(
            YearMonth.of(2026, 11),
            SmsDateFormatter.financialCycleYearMonthOf(expectedIst9Am(2026, 11, 25), startDay = 25),
        )
        assertEquals(
            YearMonth.of(2026, 11),
            SmsDateFormatter.financialCycleYearMonthOf(expectedIst9Am(2026, 12, 5), startDay = 25),
        )
        assertEquals(
            YearMonth.of(2026, 12),
            SmsDateFormatter.financialCycleYearMonthOf(expectedIst9Am(2026, 12, 25), startDay = 25),
        )
        assertEquals(
            LocalDate.of(2026, 11, 25) to LocalDate.of(2026, 12, 24),
            SmsDateFormatter.financialCycleDateRange(YearMonth.of(2026, 11), startDay = 25),
        )

        // Day 15 & Day 28 across non-leap (2026) and leap (2028) February transitions in Asia/Kolkata
        for (startDay in listOf(1, 15, 28)) {
            for (year in listOf(2026, 2028)) {
                val jan = YearMonth.of(year, 1)
                val feb = YearMonth.of(year, 2)
                val mar = YearMonth.of(year, 3)

                val janBounds = SmsDateFormatter.financialCycleEpochBounds(jan, startDay, indiaZone)
                val febBounds = SmsDateFormatter.financialCycleEpochBounds(feb, startDay, indiaZone)
                val marBounds = SmsDateFormatter.financialCycleEpochBounds(mar, startDay, indiaZone)

                assertEquals(janBounds.second, febBounds.first)
                assertEquals(febBounds.second, marBounds.first)

                // Exact millisecond boundary checks (no gap, no overlap)
                assertEquals(jan, SmsDateFormatter.financialCycleYearMonthOf(janBounds.first, startDay, indiaZone))
                assertEquals(jan, SmsDateFormatter.financialCycleYearMonthOf(janBounds.second - 1L, startDay, indiaZone))
                assertEquals(feb, SmsDateFormatter.financialCycleYearMonthOf(febBounds.first, startDay, indiaZone))
                assertEquals(feb, SmsDateFormatter.financialCycleYearMonthOf(febBounds.second - 1L, startDay, indiaZone))
                assertEquals(mar, SmsDateFormatter.financialCycleYearMonthOf(marBounds.first, startDay, indiaZone))
            }
        }

        // Leap day 29 Feb 2028 belongs to Feb 2028 cycle for startDay = 28
        assertEquals(
            YearMonth.of(2028, 2),
            SmsDateFormatter.financialCycleYearMonthOf(expectedIst9Am(2028, 2, 29), startDay = 28, zoneId = indiaZone),
        )
        assertEquals(
            LocalDate.of(2028, 2, 28) to LocalDate.of(2028, 3, 27),
            SmsDateFormatter.financialCycleDateRange(YearMonth.of(2028, 2), startDay = 28),
        )
        assertEquals(
            LocalDate.of(2026, 1, 28) to LocalDate.of(2026, 2, 27),
            SmsDateFormatter.financialCycleDateRange(YearMonth.of(2026, 1), startDay = 28),
        )
    }
}
