package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.mysmsapp.privatesms.core.model.ScheduledReminderItem
import com.mysmsapp.privatesms.core.model.ScheduledSmsWithParts
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Posts grouped post-unlock catch-up and due-reminder alerts using the channels defined in
 * [NotificationChannelsContract] (`reminders`, `bills`, `scheduled_messages`, `failed_messages`)
 * with mandatory `VISIBILITY_PRIVATE` lock-screen redaction.
 */
interface PostUnlockCatchUpNotifier {
    fun ensureChannelsRegistered()

    /**
     * Posts a single grouped catch-up summary notification for overdue alerts discovered after
     * `BOOT_COMPLETED` or `ACTION_USER_UNLOCKED`. Returns true if a notification was posted.
     */
    fun postCatchUpSummary(
        overdueReminders: List<ScheduledReminderItem>,
        pausedScheduledMessages: List<ScheduledSmsWithParts>,
    ): Boolean

    fun postDueReminderAlert(reminder: ScheduledReminderItem): Boolean
}

@Singleton
class AndroidPostUnlockCatchUpNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
) : PostUnlockCatchUpNotifier {

    override fun ensureChannelsRegistered() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        for (spec in NotificationChannelsContract.allChannels) {
            val importance = if (spec.silentByDefault) {
                NotificationManager.IMPORTANCE_LOW
            } else {
                NotificationManager.IMPORTANCE_DEFAULT
            }
            val channel = NotificationChannel(
                spec.channelId,
                channelDisplayName(spec.channelId),
                importance,
            ).apply {
                lockscreenVisibility = if (spec.redactSensitiveLockScreenPreview) {
                    Notification.VISIBILITY_PRIVATE
                } else {
                    Notification.VISIBILITY_PUBLIC
                }
                if (spec.silentByDefault) {
                    setSound(null, null)
                    enableVibration(false)
                }
            }
            manager.createNotificationChannel(channel)
        }
    }

    override fun postCatchUpSummary(
        overdueReminders: List<ScheduledReminderItem>,
        pausedScheduledMessages: List<ScheduledSmsWithParts>,
    ): Boolean {
        if (overdueReminders.isEmpty() && pausedScheduledMessages.isEmpty()) {
            return false
        }
        ensureChannelsRegistered()
        if (!canPostNotifications()) {
            return false
        }
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false

        // Group onto NotificationChannelSpec.kt:L15-L18:
        // - Primary catch-up channel is "reminders" when overdue reminders exist.
        // - Falls back to "failed_messages" when only overdue/interrupted scheduled SMS need attention.
        val channelId = if (overdueReminders.isNotEmpty()) {
            CHANNEL_REMINDERS
        } else {
            CHANNEL_FAILED_MESSAGES
        }

        val title = when {
            overdueReminders.isNotEmpty() && pausedScheduledMessages.isNotEmpty() ->
                "Catch up: ${overdueReminders.size} reminder(s), ${pausedScheduledMessages.size} SMS paused"

            overdueReminders.size == 1 ->
                "Missed reminder: ${overdueReminders.single().title}"

            overdueReminders.size > 1 ->
                "${overdueReminders.size} overdue reminders after phone unlock"

            else ->
                "${pausedScheduledMessages.size} scheduled SMS paused for review"
        }

        val body = buildString {
            if (overdueReminders.isNotEmpty()) {
                append(
                    overdueReminders.joinToString(separator = " · ", limit = 2) { it.title },
                )
            }
            if (pausedScheduledMessages.isNotEmpty()) {
                if (isNotEmpty()) append(" — ")
                append("${pausedScheduledMessages.size} scheduled SMS held in Needs attention (tap to confirm).")
            }
        }

        // Redacted lock-screen public notification (SECURITY.md Threat #10: zero PII / SMS text).
        val redactedPublicNotification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("MySMSApp schedule catch-up")
            .setContentText("Unlock to review overdue reminders and paused scheduled messages.")
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()

        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_OPEN_CATCH_UP_SHEET, true)
            }
        val contentPendingIntent = launchIntent?.let {
            PendingIntent.getActivity(
                context,
                CATCH_UP_SUMMARY_NOTIFICATION_ID,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setGroup(GROUP_KEY_POST_UNLOCK_CATCH_UP)
            .setGroupSummary(true)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(redactedPublicNotification)
            .apply {
                if (contentPendingIntent != null) {
                    setContentIntent(contentPendingIntent)
                }
            }
            .build()

        manager.notify(CATCH_UP_SUMMARY_NOTIFICATION_ID, notification)
        return true
    }

    override fun postDueReminderAlert(reminder: ScheduledReminderItem): Boolean {
        ensureChannelsRegistered()
        if (!canPostNotifications()) {
            return false
        }
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        val channelId = if (reminder.category == com.mysmsapp.privatesms.core.model.ReminderCategory.BILL) {
            CHANNEL_BILLS
        } else {
            CHANNEL_REMINDERS
        }

        val publicFallback = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("Upcoming reminder")
            .setContentText("Unlock to view reminder details.")
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()

        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(reminder.title)
            .setContentText(reminder.subtitle)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicFallback)
            .build()

        val notifId = DUE_REMINDER_BASE_NOTIFICATION_ID + (reminder.scheduleId.hashCode() and 0x0FFF)
        manager.notify(notifId, notification)
        return true
    }

    private fun canPostNotifications(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun channelDisplayName(channelId: String): String = when (channelId) {
        "messages_personal" -> "Personal Messages"
        "messages_transactions" -> "Transactional Messages"
        "messages_otp" -> "OTP Codes"
        "messages_promotions" -> "Promotions"
        CHANNEL_REMINDERS -> "Reminders"
        CHANNEL_BILLS -> "Bills & AutoPay"
        CHANNEL_SCHEDULED_MESSAGES -> "Scheduled Messages"
        CHANNEL_FAILED_MESSAGES -> "Failed & Needs Attention Messages"
        "backup_status" -> "Backup Status"
        else -> channelId
    }

    companion object {
        const val CHANNEL_REMINDERS = "reminders"
        const val CHANNEL_BILLS = "bills"
        const val CHANNEL_SCHEDULED_MESSAGES = "scheduled_messages"
        const val CHANNEL_FAILED_MESSAGES = "failed_messages"

        const val GROUP_KEY_POST_UNLOCK_CATCH_UP = "privatesms_post_unlock_catch_up"
        const val CATCH_UP_SUMMARY_NOTIFICATION_ID = 7401
        const val DUE_REMINDER_BASE_NOTIFICATION_ID = 7500
        const val EXTRA_OPEN_CATCH_UP_SHEET = "com.mysmsapp.privatesms.extra.OPEN_CATCH_UP_SHEET"
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class PostUnlockCatchUpNotificationsModule {
    @Binds
    @Singleton
    abstract fun bindPostUnlockCatchUpNotifier(
        impl: AndroidPostUnlockCatchUpNotifier,
    ): PostUnlockCatchUpNotifier
}
