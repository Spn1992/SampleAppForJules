package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.common.KEY_CONVERSATION_DOUBLE_TAP_ACTION
import com.mysmsapp.privatesms.core.common.KEY_ENTER_KEY_SENDS_MESSAGE
import com.mysmsapp.privatesms.core.model.ConversationDoubleTapAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupDoubleTapAndEnterToSendAllowlistTest {
    @Test
    fun doubleTapMessageActionKeyIsAllowlistedAndNormalized() {
        assertTrue(BackupSettingsAllowlist.isAllowedKey(KEY_CONVERSATION_DOUBLE_TAP_ACTION))
        ConversationDoubleTapAction.entries.forEach { action ->
            assertEquals(
                action.name,
                BackupSettingsAllowlist.normalizeAllowedValue(
                    key = KEY_CONVERSATION_DOUBLE_TAP_ACTION,
                    value = " ${action.name.lowercase()} ",
                ),
            )
        }
        assertNull(
            BackupSettingsAllowlist.normalizeAllowedValue(
                key = KEY_CONVERSATION_DOUBLE_TAP_ACTION,
                value = "INVALID_ACTION",
            ),
        )
    }

    @Test
    fun enterKeySendsMessageKeyIsAllowlistedAndNormalized() {
        assertTrue(BackupSettingsAllowlist.isAllowedKey(KEY_ENTER_KEY_SENDS_MESSAGE))
        assertEquals(
            "true",
            BackupSettingsAllowlist.normalizeAllowedValue(
                key = KEY_ENTER_KEY_SENDS_MESSAGE,
                value = " TRUE ",
            ),
        )
        assertEquals(
            "false",
            BackupSettingsAllowlist.normalizeAllowedValue(
                key = KEY_ENTER_KEY_SENDS_MESSAGE,
                value = "false",
            ),
        )
        assertNull(
            BackupSettingsAllowlist.normalizeAllowedValue(
                key = KEY_ENTER_KEY_SENDS_MESSAGE,
                value = "maybe",
            ),
        )
    }
}
