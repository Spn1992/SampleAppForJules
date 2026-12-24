package com.mysmsapp.privatesms.feature.compose

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class ComposeDestinationTest {
    @Test
    fun `compose destination exposes typed defaults and serializes round-trip`() {
        val defaults = ComposeDestination()
        assertEquals("", defaults.recipients)
        assertEquals("", defaults.body)
        assertEquals("", defaults.scheduleUuid)
        assertFalse(defaults.openSchedule)
        assertEquals("", defaults.attachmentUris)

        val route =
            ComposeDestination.withAttachments(
                recipients = "+919820144120",
                body = "Hello & welcome? 100%",
                scheduleUuid = "sched-42",
                openSchedule = true,
                attachmentUris = listOf("content://media/1", "content://media/2"),
            )
        val decoded = Json.decodeFromString<ComposeDestination>(Json.encodeToString(route))
        assertEquals(route, decoded)
        assertEquals(
            listOf("content://media/1", "content://media/2"),
            ComposeDestination.decodeAttachmentUris(decoded.attachmentUris),
        )
    }
}
