package com.mysmsapp.privatesms.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class ConversationDoubleTapActionTest {
    @Test
    fun defaultActionIsOff() {
        assertEquals(ConversationDoubleTapAction.OFF, ConversationDoubleTapAction.DEFAULT)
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
        assertEquals(ConversationDoubleTapAction.OFF, ConversationDoubleTapAction.fromStorageName(null))
        assertEquals(ConversationDoubleTapAction.OFF, ConversationDoubleTapAction.fromStorageName(""))
        assertEquals(ConversationDoubleTapAction.OFF, ConversationDoubleTapAction.fromStorageName("   "))
        assertEquals(ConversationDoubleTapAction.OFF, ConversationDoubleTapAction.fromStorageName("UNKNOWN_ACTION"))
        assertEquals(
            ConversationDoubleTapAction.STAR,
            ConversationDoubleTapAction.fromStorageName("UNKNOWN_ACTION", defaultValue = ConversationDoubleTapAction.STAR),
        )
    }
}
