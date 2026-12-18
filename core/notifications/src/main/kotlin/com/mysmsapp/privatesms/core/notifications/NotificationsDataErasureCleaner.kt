package com.mysmsapp.privatesms.core.notifications

import android.app.NotificationManager
import android.content.Context
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

data class NotificationDataErasureReport(
    val deletedPerThreadChannels: Int,
    val clearedNotificationPreferences: Boolean,
)

/**
 * Cleans up all notification-owned state during full app data erasure:
 * - Cancels all active message notifications and clears in-memory thread notification state.
 * - Deletes all dynamically created per-thread notification channels (`thread_custom_*`).
 * - Removes notification-owned preference keys from SharedPreferences.
 */
@Singleton
class NotificationsDataErasureCleaner
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val dispatcher: Lazy<SmsNotificationDispatcher>,
    ) {
        fun eraseAllNotificationState(): NotificationDataErasureReport {
            runCatching { dispatcher.get().cancelAllActiveNotifications() }
            return wipeNotificationState(context)
        }

        companion object {
            fun wipeNotificationState(context: Context): NotificationDataErasureReport {
                val manager = context.getSystemService(NotificationManager::class.java)
                runCatching { manager?.cancelAll() }
                val deletedChannels = PerThreadNotificationChannelManager.deleteAllPerThreadChannels(context)
                val clearedPrefs =
                    runCatching {
                        val prefs =
                            context.getSharedPreferences(
                                NotificationActionContract.SECURITY_PREFS_NAME,
                                Context.MODE_PRIVATE,
                            )
                        if (prefs.contains(NotificationActionContract.METADATA_KEY_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS)) {
                            prefs
                                .edit()
                                .remove(NotificationActionContract.METADATA_KEY_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS)
                                .commit()
                        } else {
                            true
                        }
                    }.getOrDefault(false)
                return NotificationDataErasureReport(
                    deletedPerThreadChannels = deletedChannels,
                    clearedNotificationPreferences = clearedPrefs,
                )
            }
        }
    }
