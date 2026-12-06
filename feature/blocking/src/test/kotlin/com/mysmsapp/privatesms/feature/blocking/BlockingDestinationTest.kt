package com.mysmsapp.privatesms.feature.blocking

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class BlockingDestinationTest {
    @Test
    fun `blocking destination exposes canonical route coordinate`() {
        assertEquals("blocking", BlockingDestination.ROUTE)
    }
}
