package com.mysmsapp.privatesms

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicReference

/**
 * Lazy collector entry points invoked by [WidgetObserverCoordinator] only when at least one
 * matching home-screen widget is pinned.
 */
internal interface WidgetObserverCollectors {
    suspend fun collectInboxThreads()

    suspend fun collectBlockingRules()

    suspend fun collectPreviewPrivacy()

    suspend fun collectUpcomingBills()

    suspend fun collectFinanceLock()

    suspend fun collectHideBalances()

    suspend fun collectPassbookManualCash()
}

/**
 * Coordinates home-screen widget data observers so background collectors and their Hilt `Lazy`
 * dependencies only run while at least one matching widget instance is pinned.
 */
internal class WidgetObserverCoordinator(
    private val context: Context,
    private val scope: CoroutineScope,
    private val collectors: WidgetObserverCollectors,
    private val activeWidgetIdsProvider: (Context, Class<out AppWidgetProvider>) -> IntArray = ::defaultActiveWidgetIds,
) {
    private val stateLock = Any()
    private var inboxUnreadActive = false
    private var upcomingBillsActive = false
    private var passbookQuickAddActive = false

    private val inboxThreadsJob = AtomicReference<Job?>(null)
    private val blockingRulesJob = AtomicReference<Job?>(null)
    private val previewPrivacyJob = AtomicReference<Job?>(null)
    private val upcomingBillsJob = AtomicReference<Job?>(null)
    private val financeLockJob = AtomicReference<Job?>(null)
    private val hideBalancesJob = AtomicReference<Job?>(null)
    private val passbookManualCashJob = AtomicReference<Job?>(null)

    fun syncObserversForActiveWidgets() {
        val inboxPinned = hasActiveWidgets(InboxUnreadWidgetProvider::class.java)
        val billsPinned = hasActiveWidgets(UpcomingBillsWidgetProvider::class.java)
        val passbookPinned = hasActiveWidgets(PassbookQuickAddWidgetProvider::class.java)
        synchronized(stateLock) {
            inboxUnreadActive = inboxPinned
            upcomingBillsActive = billsPinned
            passbookQuickAddActive = passbookPinned
            reconcileJobsLocked()
        }
    }

    fun onWidgetEnabled(providerClass: Class<out AppWidgetProvider>) {
        synchronized(stateLock) {
            when (providerClass) {
                InboxUnreadWidgetProvider::class.java -> inboxUnreadActive = true
                UpcomingBillsWidgetProvider::class.java -> upcomingBillsActive = true
                PassbookQuickAddWidgetProvider::class.java -> passbookQuickAddActive = true
            }
            reconcileJobsLocked()
        }
    }

    fun onWidgetDisabled(providerClass: Class<out AppWidgetProvider>) {
        synchronized(stateLock) {
            when (providerClass) {
                InboxUnreadWidgetProvider::class.java -> inboxUnreadActive = false
                UpcomingBillsWidgetProvider::class.java -> upcomingBillsActive = false
                PassbookQuickAddWidgetProvider::class.java -> passbookQuickAddActive = false
            }
            reconcileJobsLocked()
        }
    }

    fun activeObserverCountForTesting(): Int =
        listOf(
            inboxThreadsJob,
            blockingRulesJob,
            previewPrivacyJob,
            upcomingBillsJob,
            financeLockJob,
            hideBalancesJob,
            passbookManualCashJob,
        ).count { it.get()?.isActive == true }

    fun isObserverActiveForTesting(slotName: String): Boolean =
        when (slotName) {
            "inboxThreads" -> inboxThreadsJob.get()?.isActive == true
            "blockingRules" -> blockingRulesJob.get()?.isActive == true
            "previewPrivacy" -> previewPrivacyJob.get()?.isActive == true
            "upcomingBills" -> upcomingBillsJob.get()?.isActive == true
            "financeLock" -> financeLockJob.get()?.isActive == true
            "hideBalances" -> hideBalancesJob.get()?.isActive == true
            "passbookManualCash" -> passbookManualCashJob.get()?.isActive == true
            else -> false
        }

    private fun reconcileJobsLocked() {
        reconcileJob(inboxThreadsJob, inboxUnreadActive, collectors::collectInboxThreads)
        reconcileJob(blockingRulesJob, inboxUnreadActive, collectors::collectBlockingRules)
        reconcileJob(
            previewPrivacyJob,
            inboxUnreadActive || upcomingBillsActive || passbookQuickAddActive,
            collectors::collectPreviewPrivacy,
        )
        reconcileJob(upcomingBillsJob, upcomingBillsActive, collectors::collectUpcomingBills)
        reconcileJob(financeLockJob, upcomingBillsActive || passbookQuickAddActive, collectors::collectFinanceLock)
        reconcileJob(hideBalancesJob, upcomingBillsActive || passbookQuickAddActive, collectors::collectHideBalances)
        reconcileJob(passbookManualCashJob, passbookQuickAddActive, collectors::collectPassbookManualCash)
    }

    private fun reconcileJob(
        slot: AtomicReference<Job?>,
        shouldRun: Boolean,
        collector: suspend () -> Unit,
    ) {
        if (!shouldRun) {
            slot.getAndSet(null)?.cancel()
            return
        }
        val existing = slot.get()
        if (existing != null && existing.isActive) return
        val job =
            scope.launch {
                runCatching {
                    collector()
                }.onFailure { throwable ->
                    if (throwable is CancellationException) throw throwable
                }
            }
        slot.set(job)
        job.invokeOnCompletion {
            slot.compareAndSet(job, null)
        }
    }

    private fun hasActiveWidgets(providerClass: Class<out AppWidgetProvider>): Boolean =
        runCatching {
            activeWidgetIdsProvider(context, providerClass).isNotEmpty()
        }.getOrDefault(false)

    companion object {
        internal fun defaultActiveWidgetIds(
            context: Context,
            providerClass: Class<out AppWidgetProvider>,
        ): IntArray =
            runCatching {
                val appContext = context.applicationContext ?: context
                val manager = AppWidgetManager.getInstance(appContext) ?: return IntArray(0)
                manager.getAppWidgetIds(ComponentName(appContext, providerClass))
            }.getOrDefault(IntArray(0))
    }
}
