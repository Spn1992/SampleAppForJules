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
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import dagger.Lazy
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
class ScheduleNotificationHelper private constructor(
    private val context: Context,
    private val vaultAuthSessionManagerProvider: (() -> VaultAuthSessionManager?)?,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        vaultAuthSessionManager: Lazy<VaultAuthSessionManager>,
    ) : this(
        context = context,
        vaultAuthSessionManagerProvider = { vaultAuthSessionManager.get() },
    )

    constructor(
        context: Context,
        vaultAuthSessionManager: VaultAuthSessionManager? = null,
    ) : this(
        context = context,
        vaultAuthSessionManagerProvider = vaultAuthSessionManager?.let { manager -> { manager } },
    )

    private val isWholeAppLocked: Boolean
        get() {
            val provider = vaultAuthSessionManagerProvider ?: return false
            return runCatching { provider.invoke() }.fold(
                onSuccess = { manager -> manager?.isWholeAppLocked() == true },
                onFailure = { true },
            )
        }

    fun ensureChannelsRegistered() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        NotificationChannelsContract.allChannels.forEach { spec ->
            val importance =
                if (spec.silentByDefault) {
                    NotificationManager.IMPORTANCE_LOW
                } else {
                    NotificationManager.IMPORTANCE_HIGH
                }
            val channel =
                NotificationChannel(
                    spec.channelId,
                    channelDisplayName(spec.channelId),
                    importance,
                ).apply {
                    lockscreenVisibility =
                        if (spec.redactSensitiveLockScreenPreview) {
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
        val (title, body) =
            when (entry.itemType) {
                DirectBootItemType.TRAVEL_REMINDER ->
                    "Travel reminder active" to "Unlock your phone to view trip details."
                DirectBootItemType.BILL_REMINDER ->
                    "Bill reminder due" to "Unlock your phone to view payment reminder details."
                DirectBootItemType.CUSTOM_REMINDER ->
                    "Reminder due" to "Unlock your phone to view your private reminder."
                DirectBootItemType.SCHEDULED_SMS ->
                    "Scheduled SMS ready" to "Unlock your phone to send your queued message."
            }

        val notificationId =
            PendingIntentRequestCodes.forNotification(
                itemType = entry.itemType,
                scheduleUuid = entry.scheduleUuid,
            )
        val destination =
            if (entry.itemType == DirectBootItemType.SCHEDULED_SMS) {
                NotificationActionContract.DESTINATION_SCHEDULER
            } else {
                NotificationActionContract.DESTINATION_REMINDERS
            }
        val redactedNotification =
            NotificationCompat
                .Builder(context, channelId)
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
                ).setAutoCancel(true)
                .apply {
                    buildDestinationLaunchPendingIntent(
                        requestCode = notificationId,
                        destination = destination,
                    )?.let { setContentIntent(it) }
                }.build()

        manager.notify(notificationId, redactedNotification)
        return true
    }

    /**
     * Replaces a pre-unlock redacted alert (or posts a new unlocked alert) with full reminder
     * details once `ACTION_USER_UNLOCKED` makes SQLCipher storage available, while preserving
     * a redacted `publicVersion` for lock-screen privacy.
     */
    @Suppress("LongMethod")
    fun postHydratedReminderAlert(
        scheduleId: String,
        reminderType: ReminderType,
        title: String,
        subtitle: String,
        reminderId: String? = null,
    ): Boolean {
        ensureChannelsRegistered()
        if (!canPostNotifications()) return false
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false

        val directBootType = reminderType.toDirectBootItemType()
        val channelId = channelIdForDirectBootType(directBootType)
        val notificationId =
            PendingIntentRequestCodes.forNotification(
                itemType = directBootType,
                scheduleUuid = scheduleId,
            )

        val isLocked = isWholeAppLocked
        val redactedTitle = if (reminderType == ReminderType.BILL) "Bill reminder" else "Upcoming reminder"
        val redactedBody = "Unlock to view reminder details."
        val redactedPublicVersion =
            NotificationCompat
                .Builder(context, channelId)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(redactedTitle)
                .setContentText(redactedBody)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .build()

        val effectiveReminderId = reminderId?.takeIf { it.isNotBlank() } ?: scheduleId
        val privateNotification =
            NotificationCompat
                .Builder(context, channelId)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(if (isLocked) redactedTitle else title)
                .setContentText(if (isLocked) redactedBody else subtitle)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(redactedPublicVersion)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .apply {
                    buildDestinationLaunchPendingIntent(
                        requestCode = notificationId,
                        destination = if (isLocked) null else NotificationActionContract.DESTINATION_REMINDERS,
                    )?.let { setContentIntent(it) }
                    if (!isLocked && effectiveReminderId.isNotBlank()) {
                        addAction(
                            buildBroadcastAction(
                                action = NotificationActionContract.ACTION_SNOOZE_REMINDER,
                                label = "Snooze",
                                iconRes = android.R.drawable.ic_popup_reminder,
                                notificationId = notificationId,
                                salt = ACTION_SALT_SNOOZE_REMINDER,
                                scheduleId = scheduleId,
                                reminderId = effectiveReminderId,
                            ),
                        )
                        addAction(
                            buildBroadcastAction(
                                action = NotificationActionContract.ACTION_MARK_REMINDER_DONE,
                                label = "Mark done",
                                iconRes = android.R.drawable.ic_menu_agenda,
                                notificationId = notificationId,
                                salt = ACTION_SALT_MARK_REMINDER_DONE,
                                scheduleId = scheduleId,
                                reminderId = effectiveReminderId,
                            ),
                        )
                    }
                }.build()

        manager.notify(notificationId, privateNotification)
        return true
    }

    @Suppress("LongMethod")
    fun postScheduledSmsOutcomeAlert(
        scheduleUuid: String,
        succeeded: Boolean,
        summaryText: String,
    ): Boolean {
        ensureChannelsRegistered()
        if (!canPostNotifications()) return false
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false

        val isLocked = isWholeAppLocked
        val channelId = if (succeeded) CHANNEL_SCHEDULED_MESSAGES else CHANNEL_FAILED_MESSAGES
        val notificationId =
            PendingIntentRequestCodes.forNotification(
                itemType = DirectBootItemType.SCHEDULED_SMS,
                scheduleUuid = scheduleUuid,
            )
        val outcomeTitle = if (succeeded) "Scheduled message sent" else "Scheduled message needs attention"
        val redactedBody = "Unlock to inspect scheduled message status."
        val publicFallback =
            NotificationCompat
                .Builder(context, channelId)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle(outcomeTitle)
                .setContentText(redactedBody)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .build()

        val notification =
            NotificationCompat
                .Builder(context, channelId)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle(outcomeTitle)
                .setContentText(if (isLocked) redactedBody else summaryText)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicFallback)
                .setAutoCancel(true)
                .apply {
                    buildDestinationLaunchPendingIntent(
                        requestCode = notificationId,
                        destination = if (isLocked) null else NotificationActionContract.DESTINATION_SCHEDULER,
                    )?.let { setContentIntent(it) }
                    if (!isLocked && !succeeded && scheduleUuid.isNotBlank()) {
                        addAction(
                            buildBroadcastAction(
                                action = NotificationActionContract.ACTION_RETRY_SCHEDULED_SMS,
                                label = "Retry",
                                iconRes = android.R.drawable.ic_popup_sync,
                                notificationId = notificationId,
                                salt = ACTION_SALT_RETRY_SCHEDULED_SMS,
                                scheduleId = scheduleUuid,
                            ),
                        )
                    }
                }.build()

        manager.notify(notificationId, notification)
        return true
    }

    fun channelIdForDirectBootType(itemType: DirectBootItemType): String =
        when (itemType) {
            DirectBootItemType.TRAVEL_REMINDER,
            DirectBootItemType.CUSTOM_REMINDER,
            -> CHANNEL_REMINDERS
            DirectBootItemType.BILL_REMINDER -> CHANNEL_BILLS
            DirectBootItemType.SCHEDULED_SMS -> CHANNEL_SCHEDULED_MESSAGES
        }

    private fun canPostNotifications(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

    private fun channelDisplayName(channelId: String): String =
        when (channelId) {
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

    private fun buildDestinationLaunchPendingIntent(
        requestCode: Int,
        destination: String?,
    ): PendingIntent? {
        val launchIntent =
            context.packageManager
                .getLaunchIntentForPackage(context.packageName)
                ?.apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                    if (!destination.isNullOrBlank()) {
                        putExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION, destination)
                    }
                } ?: return null
        return PendingIntent.getActivity(
            context,
            requestCode,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    @Suppress("LongParameterList")
    private fun buildBroadcastAction(
        action: String,
        label: String,
        iconRes: Int,
        notificationId: Int,
        salt: Int,
        scheduleId: String,
        reminderId: String? = null,
    ): NotificationCompat.Action {
        val intent =
            Intent(action).apply {
                component =
                    ComponentName(
                        context.packageName,
                        NotificationActionContract.ACTION_RECEIVER_CLASS_NAME,
                    )
                if (!reminderId.isNullOrBlank()) {
                    putExtra(NotificationActionContract.EXTRA_REMINDER_ID, reminderId)
                }
                putExtra(NotificationActionContract.EXTRA_SCHEDULE_UUID, scheduleId)
                putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, notificationId)
            }
        val pendingIntent =
            PendingIntent.getBroadcast(
                context,
                requestCodeForAction(notificationId, salt),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        return NotificationCompat.Action
            .Builder(iconRes, label, pendingIntent)
            .setShowsUserInterface(false)
            .build()
    }

    private fun requestCodeForAction(
        notificationId: Int,
        salt: Int,
    ): Int = ((notificationId * 31) + salt) and 0x7FFFFFFF

    companion object {
        const val CHANNEL_REMINDERS = "reminders"
        const val CHANNEL_BILLS = "bills"
        const val CHANNEL_SCHEDULED_MESSAGES = "scheduled_messages"
        const val CHANNEL_FAILED_MESSAGES = "failed_messages"
        private const val ACTION_SALT_SNOOZE_REMINDER = 11
        private const val ACTION_SALT_MARK_REMINDER_DONE = 12
        private const val ACTION_SALT_RETRY_SCHEDULED_SMS = 13
    }
}
