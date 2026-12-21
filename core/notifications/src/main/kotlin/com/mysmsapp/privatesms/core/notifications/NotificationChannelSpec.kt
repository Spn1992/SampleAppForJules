package com.mysmsapp.privatesms.core.notifications

import androidx.annotation.StringRes

data class NotificationChannelSpec(
    val channelId: String,
    val silentByDefault: Boolean,
    val redactSensitiveLockScreenPreview: Boolean,
    val displayName: String = channelId,
    @StringRes val displayNameResId: Int? = null,
    @StringRes val descriptionResId: Int? = null,
    val allowBubbles: Boolean = false,
    val hideCompletelyOnLockScreen: Boolean = false,
)

object NotificationChannelsContract {
    val allChannels: List<NotificationChannelSpec> =
        listOf(
            NotificationChannelSpec(
                channelId = "messages_personal",
                silentByDefault = false,
                redactSensitiveLockScreenPreview = true,
                displayName = "Personal Messages",
                displayNameResId = R.string.notification_channel_personal_name,
                descriptionResId = R.string.notification_channel_personal_description,
                allowBubbles = true,
            ),
            NotificationChannelSpec(
                channelId = "messages_transactions",
                silentByDefault = false,
                redactSensitiveLockScreenPreview = true,
                displayName = "Transactions & Service Alerts",
                displayNameResId = R.string.notification_channel_transactions_name,
                descriptionResId = R.string.notification_channel_transactions_description,
            ),
            NotificationChannelSpec(
                channelId = "messages_otp",
                silentByDefault = false,
                redactSensitiveLockScreenPreview = true,
                displayName = "One-Time Passwords (OTP)",
                displayNameResId = R.string.notification_channel_otp_name,
                descriptionResId = R.string.notification_channel_otp_description,
            ),
            NotificationChannelSpec(
                channelId = "messages_promotions",
                silentByDefault = true,
                redactSensitiveLockScreenPreview = true,
                displayName = "Promotions",
                displayNameResId = R.string.notification_channel_promotions_name,
                descriptionResId = R.string.notification_channel_promotions_description,
            ),
            NotificationChannelSpec(
                channelId = "reminders",
                silentByDefault = false,
                redactSensitiveLockScreenPreview = true,
                displayName = "Smart Reminders",
                displayNameResId = R.string.notification_channel_reminders_name,
                descriptionResId = R.string.notification_channel_reminders_description,
            ),
            NotificationChannelSpec(
                channelId = "bills",
                silentByDefault = false,
                redactSensitiveLockScreenPreview = true,
                displayName = "Bill Reminders",
                displayNameResId = R.string.notification_channel_bills_name,
                descriptionResId = R.string.notification_channel_bills_description,
            ),
            NotificationChannelSpec(
                channelId = "scheduled_messages",
                silentByDefault = true,
                redactSensitiveLockScreenPreview = true,
                displayName = "Scheduled Messages",
                displayNameResId = R.string.notification_channel_scheduled_messages_name,
                descriptionResId = R.string.notification_channel_scheduled_messages_description,
            ),
            NotificationChannelSpec(
                channelId = "failed_messages",
                silentByDefault = false,
                redactSensitiveLockScreenPreview = true,
                displayName = "Failed Messages",
                displayNameResId = R.string.notification_channel_failed_messages_name,
                descriptionResId = R.string.notification_channel_failed_messages_description,
            ),
            NotificationChannelSpec(
                channelId = "backup_status",
                silentByDefault = true,
                redactSensitiveLockScreenPreview = true,
                displayName = "Backup Status",
                displayNameResId = R.string.notification_channel_backup_status_name,
                descriptionResId = R.string.notification_channel_backup_status_description,
            ),
            NotificationChannelSpec(
                channelId = NotificationChannelRouter.CHANNEL_BUDGET_ALERTS,
                silentByDefault = false,
                redactSensitiveLockScreenPreview = true,
                displayName = "Budget Alerts",
                displayNameResId = R.string.notification_channel_budget_alerts_name,
                descriptionResId = R.string.notification_channel_budget_alerts_description,
            ),
            NotificationChannelSpec(
                channelId = NotificationChannelRouter.CHANNEL_VAULT_DISCREET,
                silentByDefault = true,
                redactSensitiveLockScreenPreview = true,
                displayName = "App Updates",
                displayNameResId = R.string.notification_channel_vault_discreet_name,
                descriptionResId = R.string.notification_channel_vault_discreet_description,
                allowBubbles = false,
                hideCompletelyOnLockScreen = true,
            ),
        )
}
