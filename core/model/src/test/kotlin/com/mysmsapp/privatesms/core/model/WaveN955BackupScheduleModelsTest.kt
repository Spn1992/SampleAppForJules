package com.mysmsapp.privatesms.core.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WaveN955BackupScheduleModelsTest {
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    @Test
    fun `legacy BackupScheduleConfig JSON decodes cleanly with count default and skipScheduledIfUnchanged false`() {
        val legacyJson =
            """
            {
              "frequency": "DAILY",
              "hourOfDay": 2,
              "minute": 0,
              "wifiOnlyForDriveMirror": true,
              "chargingOnly": false,
              "keepLastN": 10
            }
            """.trimIndent()

        val decoded = json.decodeFromString<BackupScheduleConfig>(legacyJson)
        assertEquals(ScheduleFrequency.DAILY, decoded.frequency)
        assertEquals(10, decoded.keepLastN)
        assertEquals(BackupRetentionMode.COUNT, decoded.retentionMode)
        assertEquals(BackupRetentionPolicy.DEFAULT_MAX_AGE_DAYS, decoded.maxAgeDays)
        assertFalse(decoded.skipScheduledIfUnchanged)
        assertFalse(decoded.requiresBatteryNotLow)
        assertFalse(decoded.requiresDeviceIdle)
    }

    @Test
    fun `day-based BackupScheduleConfig round-trips through JSON`() {
        val config =
            BackupScheduleConfig(
                frequency = ScheduleFrequency.WEEKLY,
                hourOfDay = 3,
                minute = 15,
                wifiOnlyForDriveMirror = false,
                chargingOnly = true,
                keepLastN = 5,
                retentionMode = BackupRetentionMode.DAYS,
                maxAgeDays = 90,
                skipScheduledIfUnchanged = true,
                requiresBatteryNotLow = true,
                requiresDeviceIdle = true,
            )

        val encoded = json.encodeToString(BackupScheduleConfig.serializer(), config)
        val decoded = json.decodeFromString<BackupScheduleConfig>(encoded)
        assertEquals(config, decoded)
        assertEquals(BackupRetentionMode.DAYS, decoded.retentionMode)
        assertEquals(90, decoded.maxAgeDays)
        assertTrue(decoded.skipScheduledIfUnchanged)
        assertTrue(decoded.requiresBatteryNotLow)
        assertTrue(decoded.requiresDeviceIdle)
    }

    @Test
    fun `toRetentionPolicy coerces non-positive limits to minimum of one`() {
        val invalid =
            BackupScheduleConfig(
                keepLastN = 0,
                retentionMode = BackupRetentionMode.DAYS,
                maxAgeDays = 0,
            )

        val policy = invalid.toRetentionPolicy()
        assertEquals(BackupRetentionMode.DAYS, policy.mode)
        assertEquals(1, policy.keepLastN)
        assertEquals(1, policy.maxAgeDays)
    }
}
