package com.mysmsapp.privatesms

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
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
import kotlinx.coroutines.Job

/**
 * Zero-dependency `RemoteViews` Home Screen App Widget displaying up to 5 unread non-vaulted,
 * non-trashed, non-blocked conversations plus a quick Compose shortcut.
 *
 * Strictly redacts all sender names and message snippets whenever Whole-App Lock is enabled,
 * auth state is not yet hydrated, or credential-encrypted storage is locked.
 */
class InboxUnreadWidgetProvider : AppWidgetProvider() {
    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        (context.applicationContext as? PrivateSmsApplication)?.onWidgetProviderEnabled(
            InboxUnreadWidgetProvider::class.java,
        )
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        (context.applicationContext as? PrivateSmsApplication)?.onWidgetProviderDisabled(
            InboxUnreadWidgetProvider::class.java,
        )
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        lifecycleHelper.onUpdate(
            context = context,
            appWidgetManager = appWidgetManager,
            appWidgetIds = appWidgetIds,
            goAsync = ::goAsync,
            stateLoader = ::loadWidgetStateFromEntryPoint,
        )
    }

    internal suspend fun resolveWidgetState(
        context: Context,
        isUserUnlocked: Boolean,
        stateLoader: suspend (Context, Boolean) -> InboxUnreadWidgetState = ::loadWidgetStateFromEntryPoint,
    ): InboxUnreadWidgetState =
        lifecycleHelper.resolveWidgetState(
            context = context,
            isUserUnlocked = isUserUnlocked,
            stateLoader = stateLoader,
        )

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
        private val lifecycleHelper =
            AsyncWidgetLifecycleHelper(
                providerClass = InboxUnreadWidgetProvider::class.java,
                lockedState = InboxUnreadWidgetState.Locked,
                emptyState = InboxUnreadWidgetState.Empty,
                loadErrorState = InboxUnreadWidgetState.LoadError,
                renderViews = InboxUnreadWidgetRenderer::buildRemoteViews,
            )

        internal val activeUpdateJobForTesting: Job?
            get() = lifecycleHelper.activeUpdateJobForTesting

        internal var testStateLoader: (suspend (Context) -> InboxUnreadWidgetState)?
            get() = lifecycleHelper.testStateLoader
            set(value) {
                lifecycleHelper.testStateLoader = value
            }

        fun requestRefresh(context: Context) {
            lifecycleHelper.requestRefresh(context)
        }

        fun clearWidgetsForErasure(context: Context) {
            lifecycleHelper.clearWidgetsForErasure(context)
        }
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
