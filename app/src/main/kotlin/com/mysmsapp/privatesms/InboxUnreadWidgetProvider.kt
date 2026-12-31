package com.mysmsapp.privatesms

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.UserManager
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPreferencesStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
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
 * Zero-dependency `RemoteViews` Home Screen App Widget displaying up to 5 unread non-vaulted,
 * non-trashed, non-blocked conversations plus a quick Compose shortcut.
 *
 * Strictly redacts all sender names and message snippets whenever Whole-App Lock is enabled,
 * auth state is not yet hydrated, or credential-encrypted storage is locked.
 */
class InboxUnreadWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        if (appWidgetIds.isEmpty()) return
        val isUserUnlocked = isUserCredentialStorageUnlocked(context)
        if (!isUserUnlocked) {
            activeUpdateJob.getAndSet(null)?.cancel()
            val lockedViews = InboxUnreadWidgetRenderer.buildRemoteViews(context, InboxUnreadWidgetState.Locked)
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
                    val views = InboxUnreadWidgetRenderer.buildRemoteViews(appContext, state)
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
        stateLoader: suspend (Context, Boolean) -> InboxUnreadWidgetState = ::loadWidgetStateFromEntryPoint,
    ): InboxUnreadWidgetState {
        testStateLoader?.let { loader ->
            return loader(context)
        }
        return runCatching {
            stateLoader(context, isUserUnlocked)
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }.getOrDefault(InboxUnreadWidgetState.LoadError)
    }

    private suspend fun loadWidgetStateFromEntryPoint(
        context: Context,
        isUserUnlocked: Boolean,
    ): InboxUnreadWidgetState {
        val entryPoint =
            EntryPointAccessors.fromApplication(
                context,
                InboxUnreadWidgetEntryPoint::class.java,
            )
        return loadInboxUnreadWidgetState(
            isUserUnlocked = isUserUnlocked,
            dependencies =
                InboxUnreadWidgetDependencies(
                    authSessionManager = entryPoint.vaultAuthSessionManager(),
                    inboxThreadSummaryDao = entryPoint.inboxThreadSummaryDao(),
                    privacyFilter = entryPoint.messageNotificationPrivacyFilter(),
                    contactsResolver = entryPoint.contactsResolver(),
                    previewPreferencesStore = entryPoint.notificationPreviewPreferencesStore(),
                    threadTriageStateDao = entryPoint.threadTriageStateDao(),
                    redactedSnippetPlaceholder = context.getString(R.string.widget_redacted_snippet_placeholder),
                ),
        )
    }

    companion object {
        private val widgetScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val activeUpdateJob = AtomicReference<Job?>(null)

        internal val activeUpdateJobForTesting: Job?
            get() = activeUpdateJob.get()

        internal var testStateLoader: (suspend (Context) -> InboxUnreadWidgetState)? = null

        fun requestRefresh(context: Context) {
            runCatching {
                val appContext = context.applicationContext
                val manager = AppWidgetManager.getInstance(appContext) ?: return
                val ids = manager.getAppWidgetIds(ComponentName(appContext, InboxUnreadWidgetProvider::class.java))
                if (ids.isEmpty()) return
                val updateIntent =
                    Intent(appContext, InboxUnreadWidgetProvider::class.java).apply {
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
                val ids = manager.getAppWidgetIds(ComponentName(appContext, InboxUnreadWidgetProvider::class.java))
                if (ids.isEmpty()) return
                val emptyViews = InboxUnreadWidgetRenderer.buildRemoteViews(appContext, InboxUnreadWidgetState.Empty)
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
interface InboxUnreadWidgetEntryPoint {
    fun vaultAuthSessionManager(): VaultAuthSessionManager

    fun inboxThreadSummaryDao(): InboxThreadSummaryDao

    fun messageNotificationPrivacyFilter(): MessageNotificationPrivacyFilter

    fun contactsResolver(): ContactsResolver

    fun notificationPreviewPreferencesStore(): NotificationPreviewPreferencesStore

    fun threadTriageStateDao(): ThreadTriageStateDao
}
