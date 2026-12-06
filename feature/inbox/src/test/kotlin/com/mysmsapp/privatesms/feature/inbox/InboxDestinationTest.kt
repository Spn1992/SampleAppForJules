package com.mysmsapp.privatesms.feature.inbox

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class InboxDestinationTest {
    @Test
    fun `inbox destination exposes canonical route coordinate`() {
        assertEquals("messages/inbox", InboxDestination.ROUTE)
    }
}
