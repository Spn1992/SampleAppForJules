package com.mysmsapp.privatesms

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import com.mysmsapp.privatesms.core.database.PassbookPrivacyPreferencesStore
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPreferencesStore
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Job

/**
 * Zero-dependency `RemoteViews` Home Screen App Widget displaying unpaid bill totals,
 * overdue count, and up to 5 upcoming active bill reminders sorted by earliest due date.
 *
 * Strictly redacts all bill titles, counts, dates, and amounts whenever Direct Boot is locked,
 * Whole-App Lock or Finance Lock is enabled, auth state is unhydrated, or PIN storage read fails.
 */
class UpcomingBillsWidgetProvider : AppWidgetProvider() {
    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        (context.applicationContext as? PrivateSmsApplication)?.onWidgetProviderEnabled(
            UpcomingBillsWidgetProvider::class.java,
        )
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        (context.applicationContext as? PrivateSmsApplication)?.onWidgetProviderDisabled(
            UpcomingBillsWidgetProvider::class.java,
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
        stateLoader: suspend (Context, Boolean) -> UpcomingBillsWidgetState = ::loadWidgetStateFromEntryPoint,
    ): UpcomingBillsWidgetState =
        lifecycleHelper.resolveWidgetState(
            context = context,
            isUserUnlocked = isUserUnlocked,
            stateLoader = stateLoader,
        )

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
                    vaultMembershipResolver = entryPoint.vaultMembershipResolver(),
                    passbookPrivacyPreferencesStore = entryPoint.passbookPrivacyPreferencesStore(),
                    previewPreferencesStore = entryPoint.notificationPreviewPreferencesStore(),
                    defaultBillTitle = context.getString(R.string.widget_bills_default_title),
                ),
        )
    }

    companion object {
        private val lifecycleHelper =
            AsyncWidgetLifecycleHelper(
                providerClass = UpcomingBillsWidgetProvider::class.java,
                lockedState = UpcomingBillsWidgetState.Locked,
                emptyState = UpcomingBillsWidgetState.Empty,
                loadErrorState = UpcomingBillsWidgetState.LoadError,
                renderViews = { ctx, state -> UpcomingBillsWidgetRenderer.buildRemoteViews(ctx, state) },
            )

        internal val activeUpdateJobForTesting: Job?
            get() = lifecycleHelper.activeUpdateJobForTesting

        internal var testStateLoader: (suspend (Context) -> UpcomingBillsWidgetState)?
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
interface UpcomingBillsWidgetEntryPoint {
    fun vaultAuthSessionManager(): VaultAuthSessionManager

    fun financeAuthSessionManager(): FinanceAuthSessionManager

    fun reminderScheduleDao(): ReminderScheduleDao

    fun vaultMembershipResolver(): VaultMembershipResolver

    fun passbookPrivacyPreferencesStore(): PassbookPrivacyPreferencesStore

    fun notificationPreviewPreferencesStore(): NotificationPreviewPreferencesStore
}
