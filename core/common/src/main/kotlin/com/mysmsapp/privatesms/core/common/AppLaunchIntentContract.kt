package com.mysmsapp.privatesms.core.common

import android.content.ComponentName
import android.content.Context
import android.content.Intent

/**
 * Shared stateless contract for building explicit [Intent] instances targeting the permanently
 * enabled `.MainActivity` component instead of resolving toggleable `<activity-alias>` launcher
 * entries via `PackageManager.getLaunchIntentForPackage`.
 *
 * Lives in `:core:common` so `:app`, `:core:notifications`, `:core:telephony`, and `:feature:*`
 * share one source of truth without introducing circular Gradle dependencies.
 */
object AppLaunchIntentContract {
    const val MAIN_ACTIVITY_CLASS_NAME: String = "com.mysmsapp.privatesms.MainActivity"

    const val STANDARD_LAUNCH_ACTIVITY_FLAGS: Int =
        Intent.FLAG_ACTIVITY_NEW_TASK or
            Intent.FLAG_ACTIVITY_CLEAR_TOP or
            Intent.FLAG_ACTIVITY_SINGLE_TOP

    fun mainActivityComponentName(packageName: String): ComponentName = ComponentName(packageName, MAIN_ACTIVITY_CLASS_NAME)

    fun mainActivityComponentName(context: Context): ComponentName = mainActivityComponentName(context.packageName)

    fun buildMainActivityIntent(
        packageName: String,
        action: String = Intent.ACTION_MAIN,
        flags: Int = 0,
        configure: Intent.() -> Unit = {},
    ): Intent =
        Intent(action).apply {
            component = mainActivityComponentName(packageName)
            if (flags != 0) {
                addFlags(flags)
            }
            configure()
        }

    fun buildMainActivityIntent(
        context: Context,
        action: String = Intent.ACTION_MAIN,
        flags: Int = 0,
        configure: Intent.() -> Unit = {},
    ): Intent =
        buildMainActivityIntent(
            packageName = context.packageName,
            action = action,
            flags = flags,
            configure = configure,
        )
}
