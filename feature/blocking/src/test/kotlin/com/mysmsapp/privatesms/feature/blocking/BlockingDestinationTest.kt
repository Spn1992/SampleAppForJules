package com.mysmsapp.privatesms.feature.blocking

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class BlockingDestinationTest {
    @Test
    fun `blocking destination exposes typed defaults and serializes round-trip`() {
        val defaults = BlockingDestination()
        assertEquals("", defaults.sender)
        assertEquals("", defaults.reportBody)
        assertFalse(defaults.openReport)

        val route =
            BlockingDestination(
                sender = "VM-SPAM12",
                reportBody = "Claim 100% prize? http://example.test/a&b",
                openReport = true,
            )
        val decoded = Json.decodeFromString<BlockingDestination>(Json.encodeToString(route))
        assertEquals(route, decoded)
    }
}
