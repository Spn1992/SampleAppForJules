package com.mysmsapp.privatesms.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PassbookSavedFilterPresetJsonCodecTest {
    @Test
    fun encodeAndDecode_roundTripsValidPresetsDeterministically() {
        val records =
            listOf(
                PassbookSavedFilterPresetWireRecord(
                    id = "preset_1",
                    name = "  Dining   under 500  ",
                    searchQuery = " swiggy ",
                    directionFilter = "DEBIT",
                    reconciliationFilter = "UNCLEARED",
                    selectedAccountId = "hdfc_1234",
                    selectedCategoryKey = "FOOD",
                    selectedCurrencyCode = "inr",
                    selectedTag = "#lunch",
                    minAmountPaise = 10_000L,
                    maxAmountPaise = 50_000L,
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 2_000L,
                ),
            )

        val encoded = PassbookLocalMetadataJsonCodec.encodeSavedFilterPresets(records)
        val decoded = PassbookLocalMetadataJsonCodec.decodeSavedFilterPresets(encoded)

        assertEquals(1, decoded.size)
        val item = decoded.single()
        assertEquals("preset_1", item.id)
        assertEquals("Dining under 500", item.name)
        assertEquals("swiggy", item.searchQuery)
        assertEquals("DEBIT", item.directionFilter)
        assertEquals("UNCLEARED", item.reconciliationFilter)
        assertEquals("hdfc_1234", item.selectedAccountId)
        assertEquals("FOOD", item.selectedCategoryKey)
        assertEquals("INR", item.selectedCurrencyCode)
        assertEquals("lunch", item.selectedTag)
        assertEquals(10_000L, item.minAmountPaise)
        assertEquals(50_000L, item.maxAmountPaise)
    }

    @Test
    fun decode_dropsBlankEmptyFacetAndDuplicateNamesAndSwapsInvertedBounds() {
        val records =
            listOf(
                PassbookSavedFilterPresetWireRecord(
                    id = "p_empty",
                    name = "Empty",
                ),
                PassbookSavedFilterPresetWireRecord(
                    id = "p_blank_name",
                    name = "   ",
                    searchQuery = "rent",
                ),
                PassbookSavedFilterPresetWireRecord(
                    id = "p_1",
                    name = "Travel",
                    minAmountPaise = 90_000L,
                    maxAmountPaise = 30_000L,
                    createdAtEpochMillis = 100L,
                ),
                PassbookSavedFilterPresetWireRecord(
                    id = "p_2",
                    name = "travel",
                    searchQuery = "flight",
                    createdAtEpochMillis = 200L,
                ),
            )

        val encoded = PassbookLocalMetadataJsonCodec.encodeSavedFilterPresets(records)
        val decoded = PassbookLocalMetadataJsonCodec.decodeSavedFilterPresets(encoded)

        assertEquals(1, decoded.size)
        assertEquals("p_1", decoded.single().id)
        assertEquals(30_000L, decoded.single().minAmountPaise)
        assertEquals(90_000L, decoded.single().maxAmountPaise)
    }

    @Test
    fun decode_capsAtMaxSavedFilterPresetsAndHandlesMalformedJson() {
        val many =
            (1..30).map { idx ->
                PassbookSavedFilterPresetWireRecord(
                    id = "preset_$idx",
                    name = "Preset $idx",
                    searchQuery = "q$idx",
                    createdAtEpochMillis = idx.toLong(),
                )
            }
        val encoded = PassbookLocalMetadataJsonCodec.encodeSavedFilterPresets(many)
        val decoded = PassbookLocalMetadataJsonCodec.decodeSavedFilterPresets(encoded)

        assertEquals(MAX_SAVED_FILTER_PRESETS, decoded.size)
        assertTrue(PassbookLocalMetadataJsonCodec.decodeSavedFilterPresets("{broken").isEmpty())
        assertNull(PassbookLocalMetadataJsonCodec.decodeSavedFilterPresets("[]").firstOrNull())
    }
}
