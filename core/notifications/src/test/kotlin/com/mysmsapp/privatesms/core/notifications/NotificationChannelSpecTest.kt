package com.mysmsapp.privatesms.core.notifications

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NotificationChannelSpecTest {
    @Test
    fun `promotions channel is silent by default and all channels redact lock-screen previews`() {
        assertEquals(11, NotificationChannelsContract.allChannels.size)
        val promotions = NotificationChannelsContract.allChannels.first { it.channelId == "messages_promotions" }
        assertTrue(promotions.silentByDefault)
        val budgetAlerts =
            NotificationChannelsContract.allChannels.first {
                it.channelId == NotificationChannelRouter.CHANNEL_BUDGET_ALERTS
            }
        assertTrue(!budgetAlerts.silentByDefault)
        assertTrue(budgetAlerts.redactSensitiveLockScreenPreview)
        val vaultDiscreet =
            NotificationChannelsContract.allChannels.first {
                it.channelId == NotificationChannelRouter.CHANNEL_VAULT_DISCREET
            }
        assertTrue(vaultDiscreet.silentByDefault)
        assertTrue(vaultDiscreet.hideCompletelyOnLockScreen)
        assertTrue(!vaultDiscreet.allowBubbles)
        assertTrue(NotificationChannelsContract.allChannels.all { it.redactSensitiveLockScreenPreview })
    }

    @Test
    fun `all eleven contract channels expose canonical display names and preserve 3-arg default`() {
        val expectedDisplayNames =
            mapOf(
                "messages_personal" to "Personal Messages",
                "messages_transactions" to "Transactions & Service Alerts",
                "messages_otp" to "One-Time Passwords (OTP)",
                "messages_promotions" to "Promotions",
                "reminders" to "Smart Reminders",
                "bills" to "Bill Reminders",
                "scheduled_messages" to "Scheduled Messages",
                "failed_messages" to "Failed Messages",
                "backup_status" to "Backup Status",
                NotificationChannelRouter.CHANNEL_BUDGET_ALERTS to "Budget Alerts",
                NotificationChannelRouter.CHANNEL_VAULT_DISCREET to "App Updates",
            )
        val actualDisplayNames = NotificationChannelsContract.allChannels.associate { it.channelId to it.displayName }
        assertEquals(expectedDisplayNames, actualDisplayNames)

        val defaultSpec =
            NotificationChannelSpec(
                channelId = "custom_channel",
                silentByDefault = false,
                redactSensitiveLockScreenPreview = true,
            )
        assertEquals("custom_channel", defaultSpec.displayName)
    }
}
