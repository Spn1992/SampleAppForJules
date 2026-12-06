package com.mysmsapp.privatesms.feature.conversation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ConversationDestinationTest {
    @Test
    fun `conversation destination exposes canonical route coordinate`() {
        assertEquals("messages/conversation", ConversationDestination.ROUTE)
    }
}
