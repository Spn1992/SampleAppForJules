package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

internal object NotificationChannelSupport {
    fun ensureChannelsRegistered(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        for (spec in NotificationChannelsContract.allChannels) {
            val importance =
                if (spec.silentByDefault) {
                    NotificationManager.IMPORTANCE_LOW
                } else {
                    NotificationManager.IMPORTANCE_HIGH
                }
            val channelName = spec.displayNameResId?.let(context::getString) ?: spec.displayName
            val channel =
                NotificationChannel(
                    spec.channelId,
                    channelName,
                    importance,
                ).apply {
                    spec.descriptionResId?.let(context::getString)?.let { channelDescription ->
                        description = channelDescription
                    }
                    if (spec.silentByDefault) {
                        setSound(null, null)
                        enableVibration(false)
                    }
                    lockscreenVisibility =
                        when {
                            spec.hideCompletelyOnLockScreen -> Notification.VISIBILITY_SECRET
                            spec.redactSensitiveLockScreenPreview -> Notification.VISIBILITY_PRIVATE
                            else -> Notification.VISIBILITY_PUBLIC
                        }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        setAllowBubbles(spec.allowBubbles)
                    }
                }
            manager.createNotificationChannel(channel)
        }
    }

    fun canPostNotifications(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

    fun requestCodeForAction(
        notificationId: Int,
        salt: Int,
    ): Int = ((notificationId * 31) + salt) and 0x7FFFFFFF
}
