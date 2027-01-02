package com.mysmsapp.privatesms

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookCategoryOverrideDao
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetDao
import com.mysmsapp.privatesms.core.database.PassbookPrivacyPreferencesStore
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPreferencesStore
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.feature.finance.PassbookCustomCategoryStore
import com.mysmsapp.privatesms.feature.finance.PassbookLocalMetadataStore
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Job

/**
 * Zero-dependency `RemoteViews` Home Screen App Widget providing one-tap "Add Cash" entry into
 * Passbook alongside a current-cycle unified SMS + cash spend and overall monthly budget summary.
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
        stateLoader: suspend (Context, Boolean) -> PassbookQuickAddWidgetState = ::loadWidgetStateFromEntryPoint,
    ): PassbookQuickAddWidgetState =
        lifecycleHelper.resolveWidgetState(
            context = context,
            isUserUnlocked = isUserUnlocked,
            stateLoader = stateLoader,
        )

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
                    passbookCustomCategoryStore = entryPoint.passbookCustomCategoryStore(),
                    offlinePassbookRepository = entryPoint.offlinePassbookRepository(),
                    passbookMonthlyBudgetDao = entryPoint.passbookMonthlyBudgetDao(),
                    passbookCategoryOverrideDao = entryPoint.passbookCategoryOverrideDao(),
                    appMetadataDao = entryPoint.appMetadataDao(),
                ),
        )
    }

    companion object {
        private val lifecycleHelper =
            AsyncWidgetLifecycleHelper(
                providerClass = PassbookQuickAddWidgetProvider::class.java,
                lockedState = PassbookQuickAddWidgetState.Locked,
                emptyState = PassbookQuickAddWidgetState.Empty,
                loadErrorState = PassbookQuickAddWidgetState.LoadError,
                renderViews = PassbookQuickAddWidgetRenderer::buildRemoteViews,
            )

        internal val activeUpdateJobForTesting: Job?
            get() = lifecycleHelper.activeUpdateJobForTesting

        internal var testStateLoader: (suspend (Context) -> PassbookQuickAddWidgetState)?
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
interface PassbookQuickAddWidgetEntryPoint {
    fun vaultAuthSessionManager(): VaultAuthSessionManager

    fun financeAuthSessionManager(): FinanceAuthSessionManager

    fun passbookPrivacyPreferencesStore(): PassbookPrivacyPreferencesStore

    fun notificationPreviewPreferencesStore(): NotificationPreviewPreferencesStore

    fun passbookLocalMetadataStore(): PassbookLocalMetadataStore

    fun passbookCustomCategoryStore(): PassbookCustomCategoryStore

    fun offlinePassbookRepository(): OfflinePassbookRepository

    fun passbookMonthlyBudgetDao(): PassbookMonthlyBudgetDao

    fun passbookCategoryOverrideDao(): PassbookCategoryOverrideDao

    fun appMetadataDao(): AppMetadataDao
}
