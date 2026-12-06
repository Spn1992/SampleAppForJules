package com.mysmsapp.privatesms.feature.reminders

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RemindersDestinationTest {
    @Test
    fun `reminders destination exposes canonical route coordinate`() {
        assertEquals("reminders", RemindersDestination.ROUTE)
    }
}
