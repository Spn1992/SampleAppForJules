package com.mysmsapp.privatesms.feature.onboarding

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class OnboardingDestinationTest {
    @Test
    fun `onboarding destination exposes canonical route coordinate`() {
        assertEquals("onboarding", OnboardingDestination.ROUTE)
    }
}
