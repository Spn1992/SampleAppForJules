package com.mysmsapp.privatesms.intelligence.scam

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ScamSignalBoundaryTest {
    @Test
    fun `intelligence scam boundary initializes in bootstrap ready state`() {
        val boundary = object : ScamSignalBoundary {}
        assertEquals(ScamSignalSeverity.BOOTSTRAP_READY, boundary.moduleStatus)
    }
}
