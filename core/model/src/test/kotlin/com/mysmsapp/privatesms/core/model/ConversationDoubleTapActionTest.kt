package com.mysmsapp.privatesms.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class ConversationDoubleTapActionTest {
    @Test
    fun defaultActionIsStar() {
        assertEquals(ConversationDoubleTapAction.STAR, ConversationDoubleTapAction.DEFAULT)
    }

    @Test
    fun fromStorageNameParsesAllEntriesCaseInsensitively() {
        ConversationDoubleTapAction.entries.forEach { action ->
            assertEquals(action, ConversationDoubleTapAction.fromStorageName(action.name))
            assertEquals(action, ConversationDoubleTapAction.fromStorageName("  ${action.name.lowercase()}  "))
        }
    }

    @Test
    fun fromStorageNameFallsBackToDefaultOnNullBlankOrUnknown() {
        assertEquals(ConversationDoubleTapAction.STAR, ConversationDoubleTapAction.fromStorageName(null))
        assertEquals(ConversationDoubleTapAction.STAR, ConversationDoubleTapAction.fromStorageName(""))
        assertEquals(ConversationDoubleTapAction.STAR, ConversationDoubleTapAction.fromStorageName("   "))
        assertEquals(ConversationDoubleTapAction.STAR, ConversationDoubleTapAction.fromStorageName("UNKNOWN_ACTION"))
        assertEquals(
            ConversationDoubleTapAction.OFF,
            ConversationDoubleTapAction.fromStorageName("UNKNOWN_ACTION", defaultValue = ConversationDoubleTapAction.OFF),
        )
    }
}
