package com.mysmsapp.privatesms.feature.offers

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class OffersDestinationTest {
    @Test
    fun `offers destination exposes canonical route coordinate`() {
        assertEquals("offers", OffersDestination.ROUTE)
    }
}
