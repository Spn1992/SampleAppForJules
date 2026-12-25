package com.mysmsapp.privatesms.feature.reminders

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RemindersDestinationTest {
    @Test
    fun `reminders destination serializes round-trip as typed route`() {
        val decoded = Json.decodeFromString<RemindersDestination>(Json.encodeToString(RemindersDestination))
        assertEquals(RemindersDestination, decoded)
    }
}
