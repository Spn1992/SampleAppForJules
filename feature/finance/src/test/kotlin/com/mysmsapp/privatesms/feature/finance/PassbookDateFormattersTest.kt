package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PassbookDateFormattersTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val dec15IstMillis: Long =
        ZonedDateTime.parse("2026-12-15T10:30:00+05:30").toInstant().toEpochMilli()

    @Test
    fun formatters_areCachedPerLocaleAndReusedAcrossCalls() {
        val usDayMonth1 = PassbookDateFormatters.dayMonthFormatter(Locale.US)
        val usDayMonth2 = PassbookDateFormatters.dayMonthFormatter(Locale.US)
        val frDayMonth = PassbookDateFormatters.dayMonthFormatter(Locale.FRANCE)
        assertSame(usDayMonth1, usDayMonth2)
        assertNotSame(usDayMonth1, frDayMonth)

        val usMonthYear1 = PassbookDateFormatters.monthYearFormatter(Locale.US)
        val usMonthYear2 = PassbookDateFormatters.monthYearFormatter(Locale.US)
        val deMonthYear = PassbookDateFormatters.monthYearFormatter(Locale.GERMAN)
        assertSame(usMonthYear1, usMonthYear2)
        assertNotSame(usMonthYear1, deMonthYear)

        val usCashDate1 = PassbookDateFormatters.cashDateFormatter(Locale.US)
        val usCashDate2 = PassbookDateFormatters.cashDateFormatter(Locale.US)
        val frCashDate = PassbookDateFormatters.cashDateFormatter(Locale.FRANCE)
        assertSame(usCashDate1, usCashDate2)
        assertNotSame(usCashDate1, frCashDate)
    }

    @Test
    fun runtimeLocaleSetDefaultSwitches_produceExpectedLocalizedOutput() {
        val originalLocale = Locale.getDefault()
        try {
            val expectedUsDayMonth =
                ZonedDateTime
                    .parse("2026-12-15T10:30:00+05:30")
                    .format(DateTimeFormatter.ofPattern("d MMM", Locale.US))
            val expectedFrDayMonth =
                ZonedDateTime
                    .parse("2026-12-15T10:30:00+05:30")
                    .format(DateTimeFormatter.ofPattern("d MMM", Locale.FRANCE))
            val expectedDeMonthYear =
                ZonedDateTime
                    .parse("2026-12-15T10:30:00+05:30")
                    .format(DateTimeFormatter.ofPattern("MMM yyyy", Locale.GERMAN))
            val expectedFrCashDate =
                ZonedDateTime
                    .parse("2026-12-15T10:30:00+05:30")
                    .format(DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.FRANCE))

            Locale.setDefault(Locale.US)
            assertEquals(expectedUsDayMonth, PassbookDateFormatters.formatDayMonth(dec15IstMillis))
            assertEquals(
                "as per last SMS on $expectedUsDayMonth",
                PassbookDateFormatters.formatAsPerLastSms(context, dec15IstMillis),
            )
            assertEquals(
                "as per SMS on $expectedUsDayMonth",
                PassbookDateFormatters.formatAsPerLastSms(context, dec15IstMillis, compactPrefix = true),
            )
            assertEquals("Dec 2026", PassbookDateFormatters.formatMonthYear(dec15IstMillis))
            assertEquals("15 Dec 2026", formatEpochMillisForCashDateDisplay(dec15IstMillis))

            Locale.setDefault(Locale.FRANCE)
            assertEquals(expectedFrDayMonth, PassbookDateFormatters.formatDayMonth(dec15IstMillis))
            assertEquals(expectedFrCashDate, formatEpochMillisForCashDateDisplay(dec15IstMillis))
            // English fallback still parses English labels while French locale is active
            assertEquals(YearMonth.of(2026, 12), PassbookDateFormatters.parseMonthYearOrNull("Dec 2026"))

            Locale.setDefault(Locale.GERMAN)
            assertEquals(expectedDeMonthYear, PassbookDateFormatters.formatMonthYear(dec15IstMillis))
            assertEquals(YearMonth.of(2026, 12), PassbookDateFormatters.parseMonthYearOrNull(expectedDeMonthYear))

            // Timezone parameter is respected dynamically
            val lateUtcMillis = ZonedDateTime.parse("2026-12-15T22:00:00Z").toInstant().toEpochMilli()
            Locale.setDefault(Locale.US)
            assertEquals("15 Dec", PassbookDateFormatters.formatDayMonth(lateUtcMillis, zoneId = ZoneId.of("UTC")))
            assertEquals("16 Dec", PassbookDateFormatters.formatDayMonth(lateUtcMillis, zoneId = ZoneId.of("Asia/Kolkata")))
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun csvExporter_formatPaiseAsDecimalRupees_formatsExactValuesWithoutFloatDrift() {
        assertEquals("0.00", PassbookCsvExporter.formatPaiseAsDecimalRupees(0L))
        assertEquals("0.05", PassbookCsvExporter.formatPaiseAsDecimalRupees(5L))
        assertEquals("1.09", PassbookCsvExporter.formatPaiseAsDecimalRupees(109L))
        assertEquals("250.00", PassbookCsvExporter.formatPaiseAsDecimalRupees(25_000L))
        assertEquals("-45.05", PassbookCsvExporter.formatPaiseAsDecimalRupees(-4_505L))
        assertEquals("9999999999.99", PassbookCsvExporter.formatPaiseAsDecimalRupees(999_999_999_999L))
    }
}
