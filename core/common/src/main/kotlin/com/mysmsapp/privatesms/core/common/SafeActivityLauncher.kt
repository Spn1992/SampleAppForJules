package com.mysmsapp.privatesms.core.common

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings

/**
 * Typed outcome of launching an Android activity or [androidx.activity.result.ActivityResultLauncher].
 */
sealed interface ActivityLaunchResult {
    val isSuccess: Boolean
        get() = this is LaunchedPrimary || this is LaunchedFallback

    data object LaunchedPrimary : ActivityLaunchResult

    data object LaunchedFallback : ActivityLaunchResult

    data object Unavailable : ActivityLaunchResult

    data object SecurityDenied : ActivityLaunchResult
}

/**
 * Centralized safe launcher for Android activity intents and activity-result launchers.
 *
 * Catches [ActivityNotFoundException] and [SecurityException] (plus [IllegalStateException] for
 * unregistered activity-result launchers), optionally tries a fallback intent, and returns a
 * typed [ActivityLaunchResult] so callers never fail silently.
 */
object SafeActivityLauncher {
    fun startActivity(
        context: Context,
        primaryIntent: Intent,
        fallbackIntent: Intent? = null,
    ): ActivityLaunchResult {
        val primaryFailure =
            tryStartActivity(context = context, intent = primaryIntent)
                ?: return ActivityLaunchResult.LaunchedPrimary
        if (fallbackIntent == null) return primaryFailure
        return tryStartActivity(context = context, intent = fallbackIntent)
            ?: ActivityLaunchResult.LaunchedFallback
    }

    inline fun launchActivityResult(launch: () -> Unit): ActivityLaunchResult =
        try {
            launch()
            ActivityLaunchResult.LaunchedPrimary
        } catch (_: ActivityNotFoundException) {
            ActivityLaunchResult.Unavailable
        } catch (_: SecurityException) {
            ActivityLaunchResult.SecurityDenied
        } catch (_: IllegalStateException) {
            ActivityLaunchResult.Unavailable
        }

    fun buildAppDetailsSettingsIntent(
        packageName: String,
        addNewTaskFlag: Boolean = false,
    ): Intent =
        Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", packageName, null),
        ).apply {
            if (addNewTaskFlag) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

    private fun tryStartActivity(
        context: Context,
        intent: Intent,
    ): ActivityLaunchResult? =
        try {
            context.startActivity(intent)
            null
        } catch (_: ActivityNotFoundException) {
            ActivityLaunchResult.Unavailable
        } catch (_: SecurityException) {
            ActivityLaunchResult.SecurityDenied
        }
}
