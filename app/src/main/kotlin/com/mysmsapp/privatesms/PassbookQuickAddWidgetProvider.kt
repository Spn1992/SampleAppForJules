package com.mysmsapp.privatesms

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.UserManager
import com.mysmsapp.privatesms.core.database.PassbookPrivacyPreferencesStore
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPreferencesStore
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.feature.finance.PassbookLocalMetadataStore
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
 * Zero-dependency `RemoteViews` Home Screen App Widget providing one-tap "Add Cash" entry into
 * Passbook alongside a current-month manual cash spend summary.
 *
 * Strictly redacts all financial figures whenever Direct Boot is locked, Whole-App Lock or
 * Finance Lock is enabled, auth state is unhydrated, PIN storage read fails, or
 * [PassbookPrivacyPreferencesStore.observeHideBalancesDefault] is enabled.
 */
class PassbookQuickAddWidgetProvider : AppWidgetProvider() {
    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        (context.applicationContext as? PrivateSmsApplication)?.onWidgetProviderEnabled(
            PassbookQuickAddWidgetProvider::class.java,
        )
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        (context.applicationContext as? PrivateSmsApplication)?.onWidgetProviderDisabled(
            PassbookQuickAddWidgetProvider::class.java,
        )
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        if (appWidgetIds.isEmpty()) return
        val isUserUnlocked = isUserCredentialStorageUnlocked(context)
        if (!isUserUnlocked) {
            activeUpdateJob.getAndSet(null)?.cancel()
            val lockedViews =
                PassbookQuickAddWidgetRenderer.buildRemoteViews(context, PassbookQuickAddWidgetState.Locked)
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
                    val views = PassbookQuickAddWidgetRenderer.buildRemoteViews(appContext, state)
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
        stateLoader: suspend (Context, Boolean) -> PassbookQuickAddWidgetState = ::loadWidgetStateFromEntryPoint,
    ): PassbookQuickAddWidgetState {
        testStateLoader?.let { loader ->
            return loader(context)
        }
        return runCatching {
            stateLoader(context, isUserUnlocked)
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }.getOrDefault(PassbookQuickAddWidgetState.LoadError)
    }

    private suspend fun loadWidgetStateFromEntryPoint(
        context: Context,
        isUserUnlocked: Boolean,
    ): PassbookQuickAddWidgetState {
        val entryPoint =
            EntryPointAccessors.fromApplication(
                context,
                PassbookQuickAddWidgetEntryPoint::class.java,
            )
        return loadPassbookQuickAddWidgetState(
            isUserUnlocked = isUserUnlocked,
            dependencies =
                PassbookQuickAddWidgetDependencies(
                    vaultAuthSessionManager = entryPoint.vaultAuthSessionManager(),
                    financeAuthSessionManager = entryPoint.financeAuthSessionManager(),
                    passbookPrivacyPreferencesStore = entryPoint.passbookPrivacyPreferencesStore(),
                    previewPreferencesStore = entryPoint.notificationPreviewPreferencesStore(),
                    passbookLocalMetadataStore = entryPoint.passbookLocalMetadataStore(),
                ),
        )
    }

    companion object {
        private val widgetScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val activeUpdateJob = AtomicReference<Job?>(null)

        internal val activeUpdateJobForTesting: Job?
            get() = activeUpdateJob.get()

        internal var testStateLoader: (suspend (Context) -> PassbookQuickAddWidgetState)? = null

        fun requestRefresh(context: Context) {
            runCatching {
                val appContext = context.applicationContext
                val manager = AppWidgetManager.getInstance(appContext) ?: return
                val ids = manager.getAppWidgetIds(ComponentName(appContext, PassbookQuickAddWidgetProvider::class.java))
                if (ids.isEmpty()) return
                val updateIntent =
                    Intent(appContext, PassbookQuickAddWidgetProvider::class.java).apply {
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
                val ids = manager.getAppWidgetIds(ComponentName(appContext, PassbookQuickAddWidgetProvider::class.java))
                if (ids.isEmpty()) return
                val emptyViews =
                    PassbookQuickAddWidgetRenderer.buildRemoteViews(appContext, PassbookQuickAddWidgetState.Empty)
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
interface PassbookQuickAddWidgetEntryPoint {
    fun vaultAuthSessionManager(): VaultAuthSessionManager

    fun financeAuthSessionManager(): FinanceAuthSessionManager

    fun passbookPrivacyPreferencesStore(): PassbookPrivacyPreferencesStore

    fun notificationPreviewPreferencesStore(): NotificationPreviewPreferencesStore

    fun passbookLocalMetadataStore(): PassbookLocalMetadataStore
}
