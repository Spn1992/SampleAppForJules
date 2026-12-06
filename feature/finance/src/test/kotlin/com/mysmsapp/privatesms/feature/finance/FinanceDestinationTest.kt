package com.mysmsapp.privatesms.feature.finance

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class FinanceDestinationTest {
    @Test
    fun `finance destination exposes canonical route coordinate`() {
        assertEquals("finance", FinanceDestination.ROUTE)
    }
}
