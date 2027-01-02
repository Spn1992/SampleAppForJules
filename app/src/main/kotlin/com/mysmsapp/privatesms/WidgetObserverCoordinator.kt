package com.mysmsapp.privatesms

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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

    suspend fun collectPassbookSmsTransactions()

    suspend fun collectPassbookBudgets()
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
    private val syncDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private data class SyncSnapshot(
        val sequence: Long,
        val inboxGeneration: Long,
        val billsGeneration: Long,
        val passbookGeneration: Long,
    )

    private val stateLock = Any()
    private var inboxUnreadActive = false
    private var upcomingBillsActive = false
    private var passbookQuickAddActive = false
    private var inboxUnreadGeneration = 0L
    private var upcomingBillsGeneration = 0L
    private var passbookQuickAddGeneration = 0L
    private var nextSyncSequence = 0L
    private var lastAppliedSyncSequence = 0L

    private val inboxThreadsJob = AtomicReference<Job?>(null)
    private val blockingRulesJob = AtomicReference<Job?>(null)
    private val previewPrivacyJob = AtomicReference<Job?>(null)
    private val upcomingBillsJob = AtomicReference<Job?>(null)
    private val financeLockJob = AtomicReference<Job?>(null)
    private val hideBalancesJob = AtomicReference<Job?>(null)
    private val passbookManualCashJob = AtomicReference<Job?>(null)
    private val passbookSmsTransactionsJob = AtomicReference<Job?>(null)
    private val passbookBudgetsJob = AtomicReference<Job?>(null)

    fun syncObserversForActiveWidgetsAsync(): Job =
        scope.launch(syncDispatcher) {
            syncObserversForActiveWidgets()
        }

    fun syncObserversForActiveWidgets() {
        val snapshot =
            synchronized(stateLock) {
                SyncSnapshot(
                    sequence = ++nextSyncSequence,
                    inboxGeneration = inboxUnreadGeneration,
                    billsGeneration = upcomingBillsGeneration,
                    passbookGeneration = passbookQuickAddGeneration,
                )
            }
        val inboxPinned = hasActiveWidgets(InboxUnreadWidgetProvider::class.java)
        val billsPinned = hasActiveWidgets(UpcomingBillsWidgetProvider::class.java)
        val passbookPinned = hasActiveWidgets(PassbookQuickAddWidgetProvider::class.java)
        synchronized(stateLock) {
            if (snapshot.sequence < lastAppliedSyncSequence) {
                return
            }
            lastAppliedSyncSequence = snapshot.sequence
            if (inboxUnreadGeneration == snapshot.inboxGeneration) {
                inboxUnreadActive = inboxPinned
            }
            if (upcomingBillsGeneration == snapshot.billsGeneration) {
                upcomingBillsActive = billsPinned
            }
            if (passbookQuickAddGeneration == snapshot.passbookGeneration) {
                passbookQuickAddActive = passbookPinned
            }
            reconcileJobsLocked()
        }
    }

    fun onWidgetEnabled(providerClass: Class<out AppWidgetProvider>) {
        synchronized(stateLock) {
            when (providerClass) {
                InboxUnreadWidgetProvider::class.java -> {
                    inboxUnreadActive = true
                    inboxUnreadGeneration++
                }
                UpcomingBillsWidgetProvider::class.java -> {
                    upcomingBillsActive = true
                    upcomingBillsGeneration++
                }
                PassbookQuickAddWidgetProvider::class.java -> {
                    passbookQuickAddActive = true
                    passbookQuickAddGeneration++
                }
            }
            reconcileJobsLocked()
        }
    }

    fun onWidgetDisabled(providerClass: Class<out AppWidgetProvider>) {
        synchronized(stateLock) {
            when (providerClass) {
                InboxUnreadWidgetProvider::class.java -> {
                    inboxUnreadActive = false
                    inboxUnreadGeneration++
                }
                UpcomingBillsWidgetProvider::class.java -> {
                    upcomingBillsActive = false
                    upcomingBillsGeneration++
                }
                PassbookQuickAddWidgetProvider::class.java -> {
                    passbookQuickAddActive = false
                    passbookQuickAddGeneration++
                }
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
            passbookSmsTransactionsJob,
            passbookBudgetsJob,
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
            "passbookSmsTransactions" -> passbookSmsTransactionsJob.get()?.isActive == true
            "passbookBudgets" -> passbookBudgetsJob.get()?.isActive == true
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
        reconcileJob(passbookSmsTransactionsJob, passbookQuickAddActive, collectors::collectPassbookSmsTransactions)
        reconcileJob(passbookBudgetsJob, passbookQuickAddActive, collectors::collectPassbookBudgets)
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
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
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
