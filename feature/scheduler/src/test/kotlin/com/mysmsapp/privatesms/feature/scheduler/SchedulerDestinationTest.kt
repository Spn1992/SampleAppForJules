package com.mysmsapp.privatesms.feature.scheduler

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SchedulerDestinationTest {
    @Test
    fun `scheduler destination exposes typed defaults and serializes round-trip`() {
        val defaults = SchedulerDestination()
        assertNull(defaults.scheduleUuid)

        val route = SchedulerDestination(scheduleUuid = "sched-99")
        val decoded = Json.decodeFromString<SchedulerDestination>(Json.encodeToString(route))
        assertEquals(route, decoded)
    }
}
