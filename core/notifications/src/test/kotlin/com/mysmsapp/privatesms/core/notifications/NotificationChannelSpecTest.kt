package com.mysmsapp.privatesms.core.notifications

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NotificationChannelSpecTest {
    @Test
    fun `promotions channel is silent by default and all channels redact lock-screen previews`() {
        assertEquals(9, NotificationChannelsContract.allChannels.size)
        val promotions = NotificationChannelsContract.allChannels.first { it.channelId == "messages_promotions" }
        assertTrue(promotions.silentByDefault)
        assertTrue(NotificationChannelsContract.allChannels.all { it.redactSensitiveLockScreenPreview })
    }
}
