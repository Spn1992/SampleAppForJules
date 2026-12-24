package com.mysmsapp.privatesms.feature.applock

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ApplockDestinationTest {
    @Test
    fun `applock destination serializes round-trip as typed route`() {
        val decoded = Json.decodeFromString<ApplockDestination>(Json.encodeToString(ApplockDestination))
        assertEquals(ApplockDestination, decoded)
    }
}
