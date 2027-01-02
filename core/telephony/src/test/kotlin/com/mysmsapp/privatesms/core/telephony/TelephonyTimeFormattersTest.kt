package com.mysmsapp.privatesms.core.telephony

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale

class TelephonyTimeFormattersTest {
    @Test
    fun `formatDateOnly formats billing cycle due date with explicit zone and locale`() {
        val epochMillis =
            LocalDate
                .of(2026, 3, 15)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli()

        assertEquals(
            "Mar 15, 2026",
            TelephonyTimeFormatters.formatDateOnly(
                epochMillis = epochMillis,
                zoneId = ZoneOffset.UTC,
                locale = Locale.US,
            ),
        )
    }
}
