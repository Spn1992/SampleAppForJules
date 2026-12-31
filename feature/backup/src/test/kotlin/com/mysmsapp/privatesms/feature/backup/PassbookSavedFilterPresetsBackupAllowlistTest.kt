package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import com.mysmsapp.privatesms.core.model.PassbookSavedFilterPresetWireRecord
import com.mysmsapp.privatesms.core.model.decodeSavedFilterPresets
import com.mysmsapp.privatesms.core.model.encodeSavedFilterPresets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PassbookSavedFilterPresetsBackupAllowlistTest {
    @Test
    fun savedFilterPresetsKey_isAllowedAndNormalizedForEncryptedBackupRestore() {
        val key = BackupSettingsAllowlist.PASSBOOK_SAVED_FILTER_PRESETS_KEY
        assertEquals(PassbookLocalMetadataJsonCodec.METADATA_KEY_SAVED_FILTER_PRESETS, key)
        assertTrue(BackupSettingsAllowlist.isAllowedKey(key))
        assertTrue(key in BackupSettingsAllowlist.PASSBOOK_METADATA_KEYS)

        val validJson =
            PassbookLocalMetadataJsonCodec.encodeSavedFilterPresets(
                listOf(
                    PassbookSavedFilterPresetWireRecord(
                        id = "preset_1",
                        name = "Dining",
                        directionFilter = "DEBIT",
                        minAmountPaise = 10_000L,
                        updatedAtEpochMillis = 1_760_000_000_000L,
                    ),
                ),
            )
        val normalized = BackupSettingsAllowlist.normalizeAllowedValue(key, validJson)
        assertNotNull(normalized)
        val decoded = PassbookLocalMetadataJsonCodec.decodeSavedFilterPresets(normalized!!)
        assertEquals(1, decoded.size)
        assertEquals("Dining", decoded.single().name)

        assertNull(BackupSettingsAllowlist.normalizeAllowedValue(key, "not-valid-json"))
        assertNull(BackupSettingsAllowlist.normalizeAllowedValue(key, "[]"))
    }
}
