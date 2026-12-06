package com.mysmsapp.privatesms.intelligence.rules

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RulePackContractTest {
    @Test
    fun `intelligence rules boundary initializes in bootstrap ready state`() {
        val boundary = object : RulePackContract {}
        assertEquals(RuleVersion.BOOTSTRAP_READY, boundary.moduleStatus)
    }
}
