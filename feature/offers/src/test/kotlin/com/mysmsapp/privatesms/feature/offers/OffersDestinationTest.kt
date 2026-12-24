package com.mysmsapp.privatesms.feature.offers

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class OffersDestinationTest {
    @Test
    fun `offers destination serializes round-trip as typed route`() {
        val decoded = Json.decodeFromString<OffersDestination>(Json.encodeToString(OffersDestination))
        assertEquals(OffersDestination, decoded)
    }
}
