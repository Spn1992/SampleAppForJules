package com.mysmsapp.privatesms.core.telephony.autoreply

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.DayOfWeek

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN856AwayModePreferencesStoreTest {
    @Test
    fun `restoreScheduleRule reinserts deleted rule at original index`() =
        runTest {
            val store = AwayModePreferencesStore(appMetadataDao = InMemoryAppMetadataDao())
            val rule1 =
                AwayModeScheduleRule(
                    id = "r1",
                    label = "Morning",
                    enabled = true,
                    activeDays = setOf(DayOfWeek.MONDAY),
                    startMinutesOfDay = 8 * 60,
                    endMinutesOfDay = 9 * 60,
                    preset = AwayModePreset.DRIVING,
                )
            val rule2 =
                AwayModeScheduleRule(
                    id = "r2",
                    label = "Lunch",
                    enabled = true,
                    activeDays = setOf(DayOfWeek.TUESDAY),
                    startMinutesOfDay = 12 * 60,
                    endMinutesOfDay = 13 * 60,
                    preset = AwayModePreset.MEETING,
                )
            val rule3 =
                AwayModeScheduleRule(
                    id = "r3",
                    label = "Evening",
                    enabled = false,
                    activeDays = setOf(DayOfWeek.FRIDAY),
                    startMinutesOfDay = 18 * 60,
                    endMinutesOfDay = 19 * 60,
                    preset = AwayModePreset.VACATION,
                )
            store.setScheduleRules(listOf(rule1, rule2, rule3))
            store.deleteScheduleRule("r2")
            assertEquals(listOf("r1", "r3"), store.loadSettings().scheduleRules.map { it.id })

            store.restoreScheduleRule(rule2, index = 1)
            assertEquals(listOf("r1", "r2", "r3"), store.loadSettings().scheduleRules.map { it.id })
        }

    @Test
    fun `restoreReplyLog preserves newly arrived entries while restoring cleared log`() =
        runTest {
            val store = AwayModePreferencesStore(appMetadataDao = InMemoryAppMetadataDao())
            val oldEntry =
                AwayModeReplyLogEntry(
                    sentAtEpochMillis = 1_750_000_001_000L,
                    normalizedSender = "+14155550101",
                    preset = AwayModePreset.DRIVING,
                    ruleLabel = "Morning",
                    subscriptionId = 1,
                    outcome = AwayModeReplyDeliveryOutcome.SENT,
                )
            val newerEntry =
                AwayModeReplyLogEntry(
                    sentAtEpochMillis = 1_750_000_002_000L,
                    normalizedSender = "+14155550102",
                    preset = AwayModePreset.MEETING,
                    ruleLabel = "Lunch",
                    subscriptionId = 1,
                    outcome = AwayModeReplyDeliveryOutcome.SENT,
                )
            store.appendReplyLogEntry(oldEntry)
            store.clearReplyLog()
            assertTrue(store.loadReplyLog().isEmpty())
            store.appendReplyLogEntry(newerEntry)
            val merged = store.restoreReplyLog(listOf(oldEntry))
            assertEquals(listOf(newerEntry, oldEntry), merged)
            assertEquals(listOf(newerEntry, oldEntry), store.loadReplyLog())
        }

    @Test
    fun `normalizeExclusionEntry rejects invalid inputs and normalizes valid phone numbers`() {
        assertNull(AwayModePreferencesStore.normalizeExclusionEntry(""))
        assertNull(AwayModePreferencesStore.normalizeExclusionEntry("   "))
        assertNull(AwayModePreferencesStore.normalizeExclusionEntry("abc"))
        assertNull(AwayModePreferencesStore.normalizeExclusionEntry("user@example.com"))
        assertNull(AwayModePreferencesStore.normalizeExclusionEntry("---"))
        assertNull(AwayModePreferencesStore.normalizeExclusionEntry("+"))
        assertNull(AwayModePreferencesStore.normalizeExclusionEntry("12345"))
        assertEquals("+919876543210", AwayModePreferencesStore.normalizeExclusionEntry("+91 98765 43210"))
        assertEquals("+919876543210", AwayModePreferencesStore.normalizeExclusionEntry("9876543210"))
        assertEquals("+14155550199", AwayModePreferencesStore.normalizeExclusionEntry("+1 (415) 555-0199"))
    }

    private class InMemoryAppMetadataDao : AppMetadataDao {
        private val entries = MutableStateFlow<Map<String, AppMetadataEntity>>(emptyMap())

        override suspend fun upsert(entity: AppMetadataEntity) {
            entries.value = entries.value + (entity.metadataKey to entity)
        }

        override suspend fun getByKey(key: String): AppMetadataEntity? = entries.value[key]

        override suspend fun getByKeys(keys: List<String>): List<AppMetadataEntity> = keys.mapNotNull { entries.value[it] }

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = entries.map { it[key] }

        override fun observeByKeys(keys: List<String>): Flow<List<AppMetadataEntity>> = entries.map { map -> keys.mapNotNull { map[it] } }

        override suspend fun deleteByKey(key: String) {
            entries.value = entries.value - key
        }
    }
}
