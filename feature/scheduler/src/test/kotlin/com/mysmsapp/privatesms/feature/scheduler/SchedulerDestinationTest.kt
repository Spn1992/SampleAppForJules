package com.mysmsapp.privatesms.feature.scheduler

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SchedulerDestinationTest {
    @Test
    fun `scheduler destination exposes canonical route coordinate`() {
        assertEquals("messages/scheduler", SchedulerDestination.ROUTE)
    }
}
