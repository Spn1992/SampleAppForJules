package com.mysmsapp.privatesms.core.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CoreModelsTest {
    @Test
    fun `offline flavor disables backup network capability`() {
        assertTrue(DistributionFlavor.STANDARD.supportsBackupNetwork)
        assertFalse(DistributionFlavor.OFFLINE.supportsBackupNetwork)
    }

    @Test
    fun `TRAI suffix mapping resolves transactional promotional service and government codes`() {
        assertEquals(MessageCategory.PROMOTIONS, TraiHeaderSuffix.fromSuffix('P').defaultCategory)
        assertEquals(MessageCategory.TRANSACTIONS, TraiHeaderSuffix.fromSuffix('T').defaultCategory)
        assertEquals(MessageCategory.TRANSACTIONS, TraiHeaderSuffix.fromSuffix('S').defaultCategory)
        assertEquals(MessageCategory.TRANSACTIONS, TraiHeaderSuffix.fromSuffix('G').defaultCategory)
        assertEquals(MessageCategory.GENERAL, TraiHeaderSuffix.fromSuffix('X').defaultCategory)
    }
}
