package com.mysmsapp.privatesms.core.notifications

import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/**
 * Shared stateless builder for app-launch notification [PendingIntent] instances.
 */
object NotificationLaunchIntentSupport {
    private const val STANDARD_LAUNCH_ACTIVITY_FLAGS =
        Intent.FLAG_ACTIVITY_NEW_TASK or
            Intent.FLAG_ACTIVITY_CLEAR_TOP or
            Intent.FLAG_ACTIVITY_SINGLE_TOP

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
            context.packageManager
                .getLaunchIntentForPackage(context.packageName)
                ?.apply {
                    flags = STANDARD_LAUNCH_ACTIVITY_FLAGS
                    configureIntent()
                } ?: return null
        return PendingIntent.getActivity(
            context,
            requestCode,
            launchIntent,
            STANDARD_PENDING_INTENT_FLAGS,
        )
    }
}
