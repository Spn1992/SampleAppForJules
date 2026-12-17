package com.mysmsapp.privatesms.core.notifications

data class NotificationChannelSpec(
    val channelId: String,
    val silentByDefault: Boolean,
    val redactSensitiveLockScreenPreview: Boolean,
    val displayName: String = channelId,
)

object NotificationChannelsContract {
    val allChannels: List<NotificationChannelSpec> =
        listOf(
            NotificationChannelSpec(
                channelId = "messages_personal",
                silentByDefault = false,
                redactSensitiveLockScreenPreview = true,
                displayName = "Personal Messages",
            ),
            NotificationChannelSpec(
                channelId = "messages_transactions",
                silentByDefault = false,
                redactSensitiveLockScreenPreview = true,
                displayName = "Transactions & Service Alerts",
            ),
            NotificationChannelSpec(
                channelId = "messages_otp",
                silentByDefault = false,
                redactSensitiveLockScreenPreview = true,
                displayName = "One-Time Passwords (OTP)",
            ),
            NotificationChannelSpec(
                channelId = "messages_promotions",
                silentByDefault = true,
                redactSensitiveLockScreenPreview = true,
                displayName = "Promotions",
            ),
            NotificationChannelSpec(
                channelId = "reminders",
                silentByDefault = false,
                redactSensitiveLockScreenPreview = true,
                displayName = "Smart Reminders",
            ),
            NotificationChannelSpec(
                channelId = "bills",
                silentByDefault = false,
                redactSensitiveLockScreenPreview = true,
                displayName = "Bill Reminders",
            ),
            NotificationChannelSpec(
                channelId = "scheduled_messages",
                silentByDefault = true,
                redactSensitiveLockScreenPreview = true,
                displayName = "Scheduled Messages",
            ),
            NotificationChannelSpec(
                channelId = "failed_messages",
                silentByDefault = false,
                redactSensitiveLockScreenPreview = true,
                displayName = "Failed Messages",
            ),
            NotificationChannelSpec(
                channelId = "backup_status",
                silentByDefault = true,
                redactSensitiveLockScreenPreview = true,
                displayName = "Backup Status",
            ),
        )
}
