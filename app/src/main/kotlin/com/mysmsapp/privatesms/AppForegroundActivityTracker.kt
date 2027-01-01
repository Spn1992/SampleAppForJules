package com.mysmsapp.privatesms

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.notifications.isFinanceLocked
import com.mysmsapp.privatesms.core.notifications.isWholeAppLocked
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.Collections
import java.util.IdentityHashMap
import javax.inject.Inject
import javax.inject.Singleton

private val backgroundSessionNotificationCancelScope: CoroutineScope =
    CoroutineScope(SupervisorJob() + Dispatchers.IO)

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
    }

/**
 * Refreshes active [VaultAuthSessionManager] (app and optional vault inactivity timers) and
 * [FinanceAuthSessionManager] on user interaction from any foreground activity.
 */
internal fun handleActivityUserInteraction(
    vaultAuthSessionManager: VaultAuthSessionManager?,
    financeAuthSessionManager: FinanceAuthSessionManager?,
    isVaultRouteActive: Boolean = false,
) {
    vaultAuthSessionManager?.let { authManager ->
        authManager.onAppUserInteraction()
        if (isVaultRouteActive) {
            authManager.onVaultUserInteraction()
        }
    }
    financeAuthSessionManager?.onUserInteraction()
}

/**
 * Coordinates background session locking in `onStop` using [AppForegroundActivityTracker]
 * (falling back to `!activity.isChangingConfigurations` when the tracker is unavailable in tests).
 */
@Suppress("LongParameterList")
internal fun handleActivityStopSessionLock(
    activity: Activity,
    foregroundActivityTracker: AppForegroundActivityTracker?,
    vaultAuthSessionManager: VaultAuthSessionManager?,
    financeAuthSessionManager: FinanceAuthSessionManager?,
    smsNotificationDispatcherProvider: () -> SmsNotificationDispatcher?,
    notificationCancelDispatcher: CoroutineDispatcher = Dispatchers.IO,
): Job? {
    val shouldLock =
        foregroundActivityTracker?.shouldLockOnActivityStop(activity)
            ?: !activity.isChangingConfigurations
    return if (shouldLock) {
        lockAppSessionsOnBackground(
            vaultAuthSessionManager = vaultAuthSessionManager,
            financeAuthSessionManager = financeAuthSessionManager,
            smsNotificationDispatcherProvider = smsNotificationDispatcherProvider,
            notificationCancelDispatcher = notificationCancelDispatcher,
        )
    } else {
        null
    }
}

/**
 * Locks [VaultAuthSessionManager] and [FinanceAuthSessionManager] synchronously—clearing any
 * active Whole-App Lock background grace window and Finance external picker grace window—and
 * offloads cancellation of active sensitive notifications onto a process-scoped background
 * coroutine when Whole-App Lock or Finance Lock is active. Intended for explicit manual
 * "Lock app now" actions.
 */
internal fun lockAppSessionsImmediately(
    vaultAuthSessionManager: VaultAuthSessionManager?,
    financeAuthSessionManager: FinanceAuthSessionManager?,
    smsNotificationDispatcherProvider: () -> SmsNotificationDispatcher?,
    notificationCancelDispatcher: CoroutineDispatcher = Dispatchers.IO,
): Job? =
    lockAppSessions(
        vaultAuthSessionManager = vaultAuthSessionManager,
        financeAuthSessionManager = financeAuthSessionManager,
        smsNotificationDispatcherProvider = smsNotificationDispatcherProvider,
        notificationCancelDispatcher = notificationCancelDispatcher,
        ignoreBackgroundGrace = true,
    )

/**
 * Locks [VaultAuthSessionManager] and [FinanceAuthSessionManager] synchronously for background
 * transitions—always locking Private Vault immediately while honoring any configured Whole-App
 * Lock background grace window and Finance external picker grace window—and offloads cancellation
 * of active sensitive notifications onto a process-scoped background coroutine when Whole-App Lock
 * or Finance Lock is active.
 */
internal fun lockAppSessionsOnBackground(
    vaultAuthSessionManager: VaultAuthSessionManager?,
    financeAuthSessionManager: FinanceAuthSessionManager?,
    smsNotificationDispatcherProvider: () -> SmsNotificationDispatcher?,
    notificationCancelDispatcher: CoroutineDispatcher = Dispatchers.IO,
): Job? =
    lockAppSessions(
        vaultAuthSessionManager = vaultAuthSessionManager,
        financeAuthSessionManager = financeAuthSessionManager,
        smsNotificationDispatcherProvider = smsNotificationDispatcherProvider,
        notificationCancelDispatcher = notificationCancelDispatcher,
        ignoreBackgroundGrace = false,
    )

private fun lockAppSessions(
    vaultAuthSessionManager: VaultAuthSessionManager?,
    financeAuthSessionManager: FinanceAuthSessionManager?,
    smsNotificationDispatcherProvider: () -> SmsNotificationDispatcher?,
    notificationCancelDispatcher: CoroutineDispatcher,
    ignoreBackgroundGrace: Boolean,
): Job? {
    var shouldCancelAllNotifications = false
    vaultAuthSessionManager?.let { authManager ->
        if (ignoreBackgroundGrace) {
            authManager.lockSession()
        } else {
            authManager.lockSessionOnBackground()
        }
        if (authManager.isWholeAppLocked()) {
            shouldCancelAllNotifications = true
        }
    }
    var shouldCancelFinanceNotifications = false
    financeAuthSessionManager?.let { authManager ->
        if (ignoreBackgroundGrace) {
            authManager.lockSession()
        } else {
            authManager.lockSessionOnBackground()
        }
        if (!shouldCancelAllNotifications && authManager.isFinanceLocked()) {
            shouldCancelFinanceNotifications = true
        }
    }
    if (!shouldCancelAllNotifications && !shouldCancelFinanceNotifications) {
        return null
    }
    return backgroundSessionNotificationCancelScope.launch(notificationCancelDispatcher) {
        runCatching {
            val dispatcher = smsNotificationDispatcherProvider()
            if (shouldCancelAllNotifications) {
                dispatcher?.cancelAllActiveNotifications()
            } else if (shouldCancelFinanceNotifications) {
                dispatcher?.cancelActiveBudgetAlertNotifications()
                dispatcher?.cancelActiveBillReminderNotifications()
            }
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }
    }
}
