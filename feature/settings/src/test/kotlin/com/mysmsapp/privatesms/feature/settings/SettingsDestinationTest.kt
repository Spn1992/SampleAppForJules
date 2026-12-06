package com.mysmsapp.privatesms.feature.settings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SettingsDestinationTest {
    @Test
    fun `settings destination exposes canonical route coordinate`() {
        assertEquals("settings", SettingsDestination.ROUTE)
    }
}
