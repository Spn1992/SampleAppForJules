package com.mysmsapp.privatesms

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.UserManager
import com.mysmsapp.privatesms.core.database.PassbookPrivacyPreferencesStore
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Zero-dependency `RemoteViews` Home Screen App Widget displaying unpaid bill totals,
 * overdue count, and up to 5 upcoming active bill reminders sorted by earliest due date.
 *
 * Strictly redacts all bill titles, counts, dates, and amounts whenever Direct Boot is locked,
 * Whole-App Lock or Finance Lock is enabled, auth state is unhydrated, or PIN storage read fails.
 */
class UpcomingBillsWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        if (appWidgetIds.isEmpty()) return
        val isUserUnlocked = isUserCredentialStorageUnlocked(context)
        if (!isUserUnlocked) {
            activeUpdateJob.getAndSet(null)?.cancel()
            val lockedViews = UpcomingBillsWidgetRenderer.buildRemoteViews(context, UpcomingBillsWidgetState.Locked)
            appWidgetManager.updateAppWidget(appWidgetIds, lockedViews)
            return
        }

        val pendingResult = goAsync()
        val pendingResultFinished = AtomicBoolean(false)
        val finishPendingResult = {
            if (pendingResultFinished.compareAndSet(false, true)) {
                runCatching { pendingResult?.finish() }
            }
        }
        val appContext = context.applicationContext
        val widgetIdsCopy = appWidgetIds.copyOf()
        val job =
            widgetScope.launch(start = CoroutineStart.LAZY) {
                try {
                    val state = resolveWidgetState(appContext, isUserUnlocked = true)
                    val views = UpcomingBillsWidgetRenderer.buildRemoteViews(appContext, state)
                    appWidgetManager.updateAppWidget(widgetIdsCopy, views)
                } finally {
                    finishPendingResult()
                }
            }
        job.invokeOnCompletion {
            activeUpdateJob.compareAndSet(job, null)
            finishPendingResult()
        }
        val previousJob = activeUpdateJob.getAndSet(job)
        previousJob?.cancel()
        job.start()
    }

    internal suspend fun resolveWidgetState(
        context: Context,
        isUserUnlocked: Boolean,
        stateLoader: suspend (Context, Boolean) -> UpcomingBillsWidgetState = ::loadWidgetStateFromEntryPoint,
    ): UpcomingBillsWidgetState {
        testStateLoader?.let { loader ->
            return loader(context)
        }
        return runCatching {
            stateLoader(context, isUserUnlocked)
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }.getOrDefault(UpcomingBillsWidgetState.LoadError)
    }

    private suspend fun loadWidgetStateFromEntryPoint(
        context: Context,
        isUserUnlocked: Boolean,
    ): UpcomingBillsWidgetState {
        val entryPoint =
            EntryPointAccessors.fromApplication(
                context,
                UpcomingBillsWidgetEntryPoint::class.java,
            )
        return loadUpcomingBillsWidgetState(
            isUserUnlocked = isUserUnlocked,
            dependencies =
                UpcomingBillsWidgetDependencies(
                    vaultAuthSessionManager = entryPoint.vaultAuthSessionManager(),
                    financeAuthSessionManager = entryPoint.financeAuthSessionManager(),
                    reminderScheduleDao = entryPoint.reminderScheduleDao(),
                    passbookPrivacyPreferencesStore = entryPoint.passbookPrivacyPreferencesStore(),
                    defaultBillTitle = context.getString(R.string.widget_bills_default_title),
                ),
        )
    }

    companion object {
        private val widgetScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val activeUpdateJob = AtomicReference<Job?>(null)

        internal val activeUpdateJobForTesting: Job?
            get() = activeUpdateJob.get()

        internal var testStateLoader: (suspend (Context) -> UpcomingBillsWidgetState)? = null

        fun requestRefresh(context: Context) {
            runCatching {
                val appContext = context.applicationContext
                val manager = AppWidgetManager.getInstance(appContext) ?: return
                val ids = manager.getAppWidgetIds(ComponentName(appContext, UpcomingBillsWidgetProvider::class.java))
                if (ids.isEmpty()) return
                val updateIntent =
                    Intent(appContext, UpcomingBillsWidgetProvider::class.java).apply {
                        action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                        putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
                    }
                appContext.sendBroadcast(updateIntent)
            }
        }

        fun clearWidgetsForErasure(context: Context) {
            activeUpdateJob.getAndSet(null)?.cancel()
            runCatching {
                val appContext = context.applicationContext
                val manager = AppWidgetManager.getInstance(appContext) ?: return
                val ids = manager.getAppWidgetIds(ComponentName(appContext, UpcomingBillsWidgetProvider::class.java))
                if (ids.isEmpty()) return
                val emptyViews =
                    UpcomingBillsWidgetRenderer.buildRemoteViews(appContext, UpcomingBillsWidgetState.Empty)
                manager.updateAppWidget(ids, emptyViews)
            }
        }

        private fun isUserCredentialStorageUnlocked(context: Context): Boolean =
            runCatching {
                context.getSystemService(UserManager::class.java)?.isUserUnlocked ?: true
            }.getOrDefault(true)
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface UpcomingBillsWidgetEntryPoint {
    fun vaultAuthSessionManager(): VaultAuthSessionManager

    fun financeAuthSessionManager(): FinanceAuthSessionManager

    fun reminderScheduleDao(): ReminderScheduleDao

    fun passbookPrivacyPreferencesStore(): PassbookPrivacyPreferencesStore
}
