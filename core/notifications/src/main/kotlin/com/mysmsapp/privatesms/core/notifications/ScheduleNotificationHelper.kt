package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.mysmsapp.privatesms.core.model.DirectBootItemType
import com.mysmsapp.privatesms.core.model.DirectBootTriggerEntry
import com.mysmsapp.privatesms.core.model.PendingIntentRequestCodes
import com.mysmsapp.privatesms.core.model.ReminderType
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Privacy-safe notification dispatcher for Direct Boot pre-unlock alerts, post-unlock reminder
 * hydration, and scheduled SMS delivery outcomes.
 *
 * Enforces [NotificationChannelsContract] channel IDs (`reminders`, `bills`,
 * `scheduled_messages`, `failed_messages`) and `VISIBILITY_PRIVATE` lock-screen redaction
 * (`SECURITY.md:L68`).
 */
@Singleton
class ScheduleNotificationHelper @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    fun ensureChannelsRegistered() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        NotificationChannelsContract.allChannels.forEach { spec ->
            val importance = if (spec.silentByDefault) {
                NotificationManager.IMPORTANCE_LOW
            } else {
                NotificationManager.IMPORTANCE_HIGH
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

    /**
     * Fires a redacted pre-unlock notification during Direct Boot (`!UserManager.isUserUnlocked`)
     * containing ZERO message bodies, phone numbers, sender headers, PNRs, or currency amounts.
     */
    fun postPreUnlockRedactedAlert(entry: DirectBootTriggerEntry): Boolean {
        ensureChannelsRegistered()
        if (!canPostNotifications()) return false
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false

        val channelId = channelIdForDirectBootType(entry.itemType)
        val (title, body) = when (entry.itemType) {
            DirectBootItemType.TRAVEL_REMINDER ->
                "Travel reminder active" to "Unlock your phone to view trip details."
            DirectBootItemType.BILL_REMINDER ->
                "Bill reminder due" to "Unlock your phone to view payment reminder details."
            DirectBootItemType.CUSTOM_REMINDER ->
                "Reminder due" to "Unlock your phone to view your private reminder."
            DirectBootItemType.SCHEDULED_SMS ->
                "Scheduled SMS ready" to "Unlock your phone to send your queued message."
        }

        val notificationId = PendingIntentRequestCodes.forNotification(
            itemType = entry.itemType,
            scheduleUuid = entry.scheduleUuid,
        )
        val targetRoute = if (entry.itemType == DirectBootItemType.SCHEDULED_SMS) {
            NotificationActionContract.ROUTE_SCHEDULER
        } else {
            NotificationActionContract.ROUTE_REMINDERS
        }
        val redactedNotification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title)
            .setContentText(body)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(
                if (entry.itemType == DirectBootItemType.SCHEDULED_SMS) {
                    NotificationCompat.PRIORITY_LOW
                } else {
                    NotificationCompat.PRIORITY_HIGH
                },
            )
            .setAutoCancel(true)
            .apply {
                buildRouteLaunchPendingIntent(notificationId, targetRoute)?.let {
                    setContentIntent(it)
                }
            }
            .build()

        manager.notify(notificationId, redactedNotification)
        return true
    }

    /**
     * Replaces a pre-unlock redacted alert (or posts a new unlocked alert) with full reminder
     * details once `ACTION_USER_UNLOCKED` makes SQLCipher storage available, while preserving
     * a redacted `publicVersion` for lock-screen privacy.
     */
    fun postHydratedReminderAlert(
        scheduleId: String,
        reminderType: ReminderType,
        title: String,
        subtitle: String,
    ): Boolean {
        ensureChannelsRegistered()
        if (!canPostNotifications()) return false
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false

        val directBootType = reminderType.toDirectBootItemType()
        val channelId = channelIdForDirectBootType(directBootType)
        val notificationId = PendingIntentRequestCodes.forNotification(
            itemType = directBootType,
            scheduleUuid = scheduleId,
        )

        val redactedPublicVersion = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(
                if (reminderType == ReminderType.BILL) "Bill reminder" else "Upcoming reminder",
            )
            .setContentText("Unlock to view reminder details.")
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()

        val privateNotification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(redactedPublicVersion)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .apply {
                buildRouteLaunchPendingIntent(
                    requestCode = notificationId,
                    route = NotificationActionContract.ROUTE_REMINDERS,
                )?.let { setContentIntent(it) }
            }
            .addAction(buildReminderSnoozeAction(notificationId, scheduleId))
            .addAction(buildReminderMarkDoneAction(notificationId, scheduleId))
            .build()

        manager.notify(notificationId, privateNotification)
        return true
    }

    fun postScheduledSmsOutcomeAlert(
        scheduleUuid: String,
        succeeded: Boolean,
        summaryText: String,
    ): Boolean {
        ensureChannelsRegistered()
        if (!canPostNotifications()) return false
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false

        val channelId = if (succeeded) CHANNEL_SCHEDULED_MESSAGES else CHANNEL_FAILED_MESSAGES
        val notificationId = PendingIntentRequestCodes.forNotification(
            itemType = DirectBootItemType.SCHEDULED_SMS,
            scheduleUuid = scheduleUuid,
        )
        val publicFallback = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(
                if (succeeded) "Scheduled message sent" else "Scheduled message needs attention",
            )
            .setContentText("Unlock to inspect scheduled message status.")
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()

        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(
                if (succeeded) "Scheduled message sent" else "Scheduled message needs attention",
            )
            .setContentText(summaryText)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicFallback)
            .setAutoCancel(true)
            .apply {
                buildRouteLaunchPendingIntent(
                    requestCode = notificationId,
                    route = NotificationActionContract.ROUTE_SCHEDULER,
                )?.let { setContentIntent(it) }
            }
            .build()

        manager.notify(notificationId, notification)
        return true
    }

    fun cancelNotification(notificationId: Int) {
        if (notificationId <= 0) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.cancel(notificationId)
    }

    fun channelIdForDirectBootType(itemType: DirectBootItemType): String = when (itemType) {
        DirectBootItemType.TRAVEL_REMINDER,
        DirectBootItemType.CUSTOM_REMINDER,
        -> CHANNEL_REMINDERS
        DirectBootItemType.BILL_REMINDER -> CHANNEL_BILLS
        DirectBootItemType.SCHEDULED_SMS -> CHANNEL_SCHEDULED_MESSAGES
    }

    private fun buildRouteLaunchPendingIntent(
        requestCode: Int,
        route: String,
    ): PendingIntent? {
        val launchIntent = context.packageManager
            .getLaunchIntentForPackage(context.packageName)
            ?.apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(NotificationActionContract.EXTRA_DEEP_LINK_ROUTE, route)
            } ?: return null
        return PendingIntent.getActivity(
            context,
            requestCode,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun buildReminderSnoozeAction(
        notificationId: Int,
        scheduleId: String,
    ): NotificationCompat.Action {
        val snoozeIntent = Intent(NotificationActionContract.ACTION_REMINDER_SNOOZE).apply {
            component = ComponentName(
                context.packageName,
                NotificationActionContract.ACTION_RECEIVER_CLASS_NAME,
            )
            putExtra(NotificationActionContract.EXTRA_REMINDER_SCHEDULE_ID, scheduleId)
            putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, notificationId)
        }
        val snoozePendingIntent = PendingIntent.getBroadcast(
            context,
            requestCodeForAction(notificationId, ACTION_SALT_REMINDER_SNOOZE),
            snoozeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Action.Builder(
            android.R.drawable.ic_lock_idle_alarm,
            "Snooze",
            snoozePendingIntent,
        )
            .setShowsUserInterface(false)
            .build()
    }

    private fun buildReminderMarkDoneAction(
        notificationId: Int,
        scheduleId: String,
    ): NotificationCompat.Action {
        val markDoneIntent = Intent(NotificationActionContract.ACTION_REMINDER_MARK_DONE).apply {
            component = ComponentName(
                context.packageName,
                NotificationActionContract.ACTION_RECEIVER_CLASS_NAME,
            )
            putExtra(NotificationActionContract.EXTRA_REMINDER_SCHEDULE_ID, scheduleId)
            putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, notificationId)
        }
        val markDonePendingIntent = PendingIntent.getBroadcast(
            context,
            requestCodeForAction(notificationId, ACTION_SALT_REMINDER_MARK_DONE),
            markDoneIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_agenda,
            "Mark done",
            markDonePendingIntent,
        )
            .setShowsUserInterface(false)
            .build()
    }

    private fun requestCodeForAction(notificationId: Int, salt: Int): Int =
        ((notificationId * 31) + salt) and 0x7FFFFFFF

    private fun canPostNotifications(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun channelDisplayName(channelId: String): String = when (channelId) {
        "messages_personal" -> "Personal Messages"
        "messages_transactions" -> "Transactions"
        "messages_otp" -> "OTP Alerts"
        "messages_promotions" -> "Promotions"
        CHANNEL_REMINDERS -> "Reminders"
        CHANNEL_BILLS -> "Bill Reminders"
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
        private const val ACTION_SALT_REMINDER_SNOOZE = 11
        private const val ACTION_SALT_REMINDER_MARK_DONE = 12
    }
}
