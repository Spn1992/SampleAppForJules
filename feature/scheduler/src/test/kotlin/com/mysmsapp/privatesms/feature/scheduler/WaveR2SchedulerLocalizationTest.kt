package com.mysmsapp.privatesms.feature.scheduler

import com.mysmsapp.privatesms.core.telephony.TelephonyTimeFormatters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.time.ZoneOffset
import java.util.Locale

class WaveR2SchedulerLocalizationTest {
    @Test
    fun formatScheduledDateTime_usesDefaultLocaleDynamically() {
        val originalLocale = Locale.getDefault()
        try {
            val epochMillis = 1_736_947_800_000L // Jan 15, 2025 13:30 UTC
            Locale.setDefault(Locale.US)
            val usDateTime = TelephonyTimeFormatters.formatDateTime(epochMillis, zoneId = ZoneOffset.UTC)
            val usTimeOnly = TelephonyTimeFormatters.formatTimeOnly(epochMillis, zoneId = ZoneOffset.UTC)

            Locale.setDefault(Locale.FRANCE)
            val frDateTime = TelephonyTimeFormatters.formatDateTime(epochMillis, zoneId = ZoneOffset.UTC)

            assertEquals("Jan 15, 1:30 PM", usDateTime)
            assertEquals("1:30 PM", usTimeOnly)
            assertNotEquals("Scheduled date-time formatter must respect Locale.getDefault()", usDateTime, frDateTime)
        } finally {
            Locale.setDefault(originalLocale)
        }
    }
}
