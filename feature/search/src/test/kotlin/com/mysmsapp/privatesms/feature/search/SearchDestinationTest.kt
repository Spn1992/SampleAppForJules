package com.mysmsapp.privatesms.feature.search

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SearchDestinationTest {
    @Test
    fun `search destination exposes canonical route coordinate`() {
        assertEquals("search", SearchDestination.ROUTE)
    }
}
