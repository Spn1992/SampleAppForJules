package com.mysmsapp.privatesms.feature.compose

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ComposeDestinationTest {
    @Test
    fun `compose destination exposes canonical route coordinate`() {
        assertEquals("messages/compose", ComposeDestination.ROUTE)
    }
}
