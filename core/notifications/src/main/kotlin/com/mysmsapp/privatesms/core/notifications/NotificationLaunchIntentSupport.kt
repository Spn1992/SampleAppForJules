package com.mysmsapp.privatesms.core.notifications

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.mysmsapp.privatesms.core.common.AppLaunchIntentContract

/**
 * Shared stateless builder for app-launch notification [PendingIntent] instances.
 */
object NotificationLaunchIntentSupport {
    private const val STANDARD_LAUNCH_ACTIVITY_FLAGS =
        AppLaunchIntentContract.STANDARD_LAUNCH_ACTIVITY_FLAGS

    private const val STANDARD_PENDING_INTENT_FLAGS =
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

    fun buildDestinationLaunchPendingIntent(
        context: Context,
        requestCode: Int,
        destination: String? = null,
    ): PendingIntent? =
        buildLaunchPendingIntent(
            context = context,
            requestCode = requestCode,
            configureIntent = {
                if (!destination.isNullOrBlank()) {
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION, destination)
                }
            },
        )

    fun buildLaunchPendingIntent(
        context: Context,
        requestCode: Int,
        configureIntent: Intent.() -> Unit = {},
    ): PendingIntent? {
        val launchIntent =
            AppLaunchIntentContract.buildMainActivityIntent(
                context = context,
                flags = STANDARD_LAUNCH_ACTIVITY_FLAGS,
                configure = configureIntent,
            )
        return PendingIntent.getActivity(
            context,
            requestCode,
            launchIntent,
            STANDARD_PENDING_INTENT_FLAGS,
        )
    }
}
