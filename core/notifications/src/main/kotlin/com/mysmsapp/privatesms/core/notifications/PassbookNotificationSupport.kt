package com.mysmsapp.privatesms.core.notifications

import android.app.Notification
import android.content.Context
import androidx.core.app.NotificationCompat
import kotlin.math.abs

/**
 * Shared module-private builder and stable ID helper for privacy-preserving Passbook reminder
 * notifications ([BudgetAlertNotificationHelper] and [PassbookRecurringRenewalNotificationHelper]).
 */
internal object PassbookNotificationSupport {
    @Suppress("LongParameterList")
    fun buildPrivatePassbookReminderNotification(
        context: Context,
        channelId: String,
        notificationId: Int,
        contentTitle: String,
        contentBody: String,
        redactedTitle: String,
        redactedBody: String,
    ): Notification {
        val publicFallback =
            NotificationCompat
                .Builder(context, channelId)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle(redactedTitle)
                .setContentText(redactedBody)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .build()

        return NotificationCompat
            .Builder(context, channelId)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(contentTitle)
            .setContentText(contentBody)
            .setStyle(NotificationCompat.BigTextStyle().bigText(contentBody))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicFallback)
            .setAutoCancel(true)
            .apply {
                NotificationLaunchIntentSupport
                    .buildDestinationLaunchPendingIntent(
                        context = context,
                        requestCode = notificationId,
                        destination = NotificationActionContract.DESTINATION_PASSBOOK,
                    )?.let { setContentIntent(it) }
            }.build()
    }

    fun stableNotificationId(
        key: String,
        baseId: Int,
        span: Int,
    ): Int {
        val positiveMod = abs(key.hashCode().toLong() % span).toInt()
        return baseId + positiveMod
    }
}
