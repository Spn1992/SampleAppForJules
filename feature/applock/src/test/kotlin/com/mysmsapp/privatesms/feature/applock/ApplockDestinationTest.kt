package com.mysmsapp.privatesms.feature.applock

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ApplockDestinationTest {
    @Test
    fun `applock destination exposes canonical route coordinate`() {
        assertEquals("security/applock", ApplockDestination.ROUTE)
    }
}
