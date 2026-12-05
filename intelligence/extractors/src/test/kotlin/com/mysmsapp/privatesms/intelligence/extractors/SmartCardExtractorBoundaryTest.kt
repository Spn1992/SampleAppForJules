package com.mysmsapp.privatesms.intelligence.extractors

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SmartCardExtractorBoundaryTest {
    @Test
    fun `intelligence extractors boundary initializes in bootstrap ready state`() {
        val boundary = object : SmartCardExtractorBoundary {}
        assertEquals(ExtractorKind.BOOTSTRAP_READY, boundary.moduleStatus)
    }
}
