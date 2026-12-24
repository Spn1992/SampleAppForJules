package com.mysmsapp.privatesms.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class RecycleBinRetentionWindowTest {
    @Test
    fun `fromStorageValue parses enum names, numeric day strings, and falls back to DAYS_30`() {
        assertEquals(RecycleBinRetentionWindow.DAYS_7, RecycleBinRetentionWindow.fromStorageValue("DAYS_7"))
        assertEquals(RecycleBinRetentionWindow.DAYS_14, RecycleBinRetentionWindow.fromStorageValue("  days_14 "))
        assertEquals(RecycleBinRetentionWindow.DAYS_30, RecycleBinRetentionWindow.fromStorageValue("DAYS_30"))
        assertEquals(RecycleBinRetentionWindow.DAYS_60, RecycleBinRetentionWindow.fromStorageValue("60"))
        assertEquals(RecycleBinRetentionWindow.DAYS_90, RecycleBinRetentionWindow.fromStorageValue(" 90 "))

        assertEquals(RecycleBinRetentionWindow.DAYS_30, RecycleBinRetentionWindow.fromStorageValue(null))
        assertEquals(RecycleBinRetentionWindow.DAYS_30, RecycleBinRetentionWindow.fromStorageValue(""))
        assertEquals(RecycleBinRetentionWindow.DAYS_30, RecycleBinRetentionWindow.fromStorageValue("   "))
        assertEquals(RecycleBinRetentionWindow.DAYS_30, RecycleBinRetentionWindow.fromStorageValue("45"))
        assertEquals(RecycleBinRetentionWindow.DAYS_30, RecycleBinRetentionWindow.fromStorageValue("0"))
        assertEquals(RecycleBinRetentionWindow.DAYS_30, RecycleBinRetentionWindow.fromStorageValue("-7"))
        assertEquals(RecycleBinRetentionWindow.DAYS_30, RecycleBinRetentionWindow.fromStorageValue("corrupted"))
    }

    @Test
    fun `retentionMillis matches exact day durations and defaults do not enable inbox auto-delete`() {
        val millisPerDay = 24L * 60L * 60L * 1_000L
        assertEquals(7L * millisPerDay, RecycleBinRetentionWindow.DAYS_7.retentionMillis)
        assertEquals(14L * millisPerDay, RecycleBinRetentionWindow.DAYS_14.retentionMillis)
        assertEquals(30L * millisPerDay, RecycleBinRetentionWindow.DAYS_30.retentionMillis)
        assertEquals(60L * millisPerDay, RecycleBinRetentionWindow.DAYS_60.retentionMillis)
        assertEquals(90L * millisPerDay, RecycleBinRetentionWindow.DAYS_90.retentionMillis)

        val defaultPrefs = RetentionPreferences()
        assertEquals(RecycleBinRetentionWindow.DAYS_30, defaultPrefs.recycleBin)
        assertFalse(defaultPrefs.hasAnyEnabled)
        assertFalse(defaultPrefs.copy(recycleBin = RecycleBinRetentionWindow.DAYS_90).hasAnyEnabled)
    }
}
