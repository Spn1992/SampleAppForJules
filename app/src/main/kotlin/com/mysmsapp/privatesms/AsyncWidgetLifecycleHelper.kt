package com.mysmsapp.privatesms

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.UserManager
import android.widget.RemoteViews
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
 * Shared async lifecycle, Direct Boot redaction, broadcast refresh, and erasure helper for
 * `RemoteViews` [AppWidgetProvider] implementations.
 *
 * Each provider owns a dedicated instance so coroutine cancellation and internal test hooks
 * remain strictly isolated per widget type.
 */
internal class AsyncWidgetLifecycleHelper<S, P : AppWidgetProvider>(
    private val providerClass: Class<P>,
    private val lockedState: S,
    private val emptyState: S,
    private val loadErrorState: S,
    private val renderViews: (Context, S) -> RemoteViews,
) {
    private val widgetScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeUpdateJob = AtomicReference<Job?>(null)

    internal val activeUpdateJobForTesting: Job?
        get() = activeUpdateJob.get()

    internal var testStateLoader: (suspend (Context) -> S)? = null

    fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
        goAsync: () -> BroadcastReceiver.PendingResult?,
        stateLoader: suspend (Context, Boolean) -> S,
    ) {
        if (appWidgetIds.isEmpty()) return
        val isUserUnlocked = isUserCredentialStorageUnlocked(context)
        if (!isUserUnlocked) {
            activeUpdateJob.getAndSet(null)?.cancel()
            val lockedViews = renderViews(context, lockedState)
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
                    val state =
                        resolveWidgetState(
                            context = appContext,
                            isUserUnlocked = true,
                            stateLoader = stateLoader,
                        )
                    val views = renderViews(appContext, state)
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

    suspend fun resolveWidgetState(
        context: Context,
        isUserUnlocked: Boolean,
        stateLoader: suspend (Context, Boolean) -> S,
    ): S {
        testStateLoader?.let { loader ->
            return loader(context)
        }
        return runCatching {
            stateLoader(context, isUserUnlocked)
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }.getOrDefault(loadErrorState)
    }

    fun requestRefresh(context: Context) {
        runCatching {
            val appContext = context.applicationContext
            val manager = AppWidgetManager.getInstance(appContext) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(appContext, providerClass))
            if (ids.isEmpty()) return
            val updateIntent =
                Intent(appContext, providerClass).apply {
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
            val ids = manager.getAppWidgetIds(ComponentName(appContext, providerClass))
            if (ids.isEmpty()) return
            val emptyViews = renderViews(appContext, emptyState)
            manager.updateAppWidget(ids, emptyViews)
        }
    }

    internal fun isUserCredentialStorageUnlocked(context: Context): Boolean =
        runCatching {
            context.getSystemService(UserManager::class.java)?.isUserUnlocked ?: true
        }.getOrDefault(true)
}
