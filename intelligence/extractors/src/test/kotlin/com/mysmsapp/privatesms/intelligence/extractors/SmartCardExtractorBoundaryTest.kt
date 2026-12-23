package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.ReminderType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SmartCardExtractorBoundaryTest {
    @Test
    fun `intelligence extractors boundary initializes in bootstrap ready state`() {
        val boundary = object : SmartCardExtractorBoundary {}
        assertEquals(ExtractorKind.BOOTSTRAP_READY, boundary.moduleStatus)
    }

    @Test
    fun `SmartCardCategory maps PACKAGE_DELIVERY to DELIVERY and MOVIE to EVENT`() {
        assertEquals(ReminderType.DELIVERY, SmartCardCategory.PACKAGE_DELIVERY.reminderType)
        assertEquals(ReminderType.EVENT, SmartCardCategory.MOVIE.reminderType)
        assertEquals(ReminderType.APPOINTMENT, SmartCardCategory.APPOINTMENT.reminderType)
    }
}
