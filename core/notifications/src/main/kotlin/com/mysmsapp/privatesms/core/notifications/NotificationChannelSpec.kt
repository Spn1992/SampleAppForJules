package com.mysmsapp.privatesms.core.notifications

data class NotificationChannelSpec(
    val channelId: String,
    val silentByDefault: Boolean,
    val redactSensitiveLockScreenPreview: Boolean,
)

object NotificationChannelsContract {
    val allChannels: List<NotificationChannelSpec> =
        listOf(
            NotificationChannelSpec("messages_personal", silentByDefault = false, redactSensitiveLockScreenPreview = true),
            NotificationChannelSpec("messages_transactions", silentByDefault = false, redactSensitiveLockScreenPreview = true),
            NotificationChannelSpec("messages_otp", silentByDefault = false, redactSensitiveLockScreenPreview = true),
            NotificationChannelSpec("messages_promotions", silentByDefault = true, redactSensitiveLockScreenPreview = true),
            NotificationChannelSpec("reminders", silentByDefault = false, redactSensitiveLockScreenPreview = true),
            NotificationChannelSpec("bills", silentByDefault = false, redactSensitiveLockScreenPreview = true),
            NotificationChannelSpec("scheduled_messages", silentByDefault = true, redactSensitiveLockScreenPreview = true),
            NotificationChannelSpec("failed_messages", silentByDefault = false, redactSensitiveLockScreenPreview = true),
            NotificationChannelSpec("backup_status", silentByDefault = true, redactSensitiveLockScreenPreview = true),
        )
}
