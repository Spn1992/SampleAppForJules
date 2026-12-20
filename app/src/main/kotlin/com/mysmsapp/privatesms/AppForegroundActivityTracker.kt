package com.mysmsapp.privatesms

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.notifications.isWholeAppLocked
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import java.util.Collections
import java.util.IdentityHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tracks currently started [Activity] instances across the application process so stopping a
 * secondary activity (such as [BubbleConversationActivity]) does not lock [VaultAuthSessionManager]
 * or [FinanceAuthSessionManager] while another app activity (such as [MainActivity]) remains
 * visible in the foreground.
 *
 * Configuration changes (`activity.isChangingConfigurations`) are ignored for background locking so
 * resizing a Bubble or rotating the screen preserves active sessions.
 */
@Singleton
class AppForegroundActivityTracker
    @Inject
    constructor() : Application.ActivityLifecycleCallbacks {
        private val lock = Any()
        private val startedActivities: MutableSet<Activity> =
            Collections.newSetFromMap(IdentityHashMap())

        override fun onActivityCreated(
            activity: Activity,
            savedInstanceState: Bundle?,
        ) = Unit

        override fun onActivityStarted(activity: Activity) {
            synchronized(lock) {
                startedActivities.add(activity)
            }
        }

        override fun onActivityResumed(activity: Activity) = Unit

        override fun onActivityPaused(activity: Activity) = Unit

        override fun onActivityStopped(activity: Activity) {
            synchronized(lock) {
                startedActivities.remove(activity)
            }
        }

        override fun onActivitySaveInstanceState(
            activity: Activity,
            outState: Bundle,
        ) = Unit

        override fun onActivityDestroyed(activity: Activity) {
            synchronized(lock) {
                startedActivities.remove(activity)
            }
        }

        /**
         * Records that [stoppingActivity] is stopping and returns `true` when it is the last visible
         * app activity (and is not undergoing a configuration change), meaning app-wide sessions
         * should be locked immediately.
         */
        fun shouldLockOnActivityStop(stoppingActivity: Activity): Boolean =
            synchronized(lock) {
                startedActivities.remove(stoppingActivity)
                if (stoppingActivity.isChangingConfigurations) {
                    false
                } else {
                    startedActivities.isEmpty()
                }
            }

        fun hasOtherStartedActivity(activity: Activity): Boolean =
            synchronized(lock) {
                startedActivities.any { it !== activity }
            }

        fun startedActivityCount(): Int =
            synchronized(lock) {
                startedActivities.size
            }
    }

/**
 * Locks [VaultAuthSessionManager] and [FinanceAuthSessionManager] and cancels active sensitive
 * notifications when Whole-App Lock is active.
 */
internal fun lockAppSessionsOnBackground(
    vaultAuthSessionManager: VaultAuthSessionManager?,
    financeAuthSessionManager: FinanceAuthSessionManager?,
    smsNotificationDispatcher: SmsNotificationDispatcher?,
) {
    vaultAuthSessionManager?.let { authManager ->
        authManager.lockSession()
        if (authManager.isWholeAppLocked()) {
            smsNotificationDispatcher?.cancelAllActiveNotifications()
        }
    }
    financeAuthSessionManager?.lockSession()
}
