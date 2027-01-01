package com.mysmsapp.privatesms

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookManualRecurringTemplateDao
import com.mysmsapp.privatesms.core.database.PassbookRecurringCommitmentDao
import com.mysmsapp.privatesms.core.notifications.PassbookRecurringRenewalNotificationHelper
import com.mysmsapp.privatesms.core.notifications.PassbookRecurringRenewalNotificationPayload
import com.mysmsapp.privatesms.feature.finance.PassbookRecurringRenewalAlertCandidate
import com.mysmsapp.privatesms.feature.finance.PassbookRecurringRenewalAlertKeys
import com.mysmsapp.privatesms.feature.finance.PassbookRecurringRenewalEvaluationDaos
import com.mysmsapp.privatesms.feature.finance.PassbookRecurringRenewalEvaluationSupport
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import dagger.Lazy
import java.time.Clock
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Privacy-safe summary returned by [PassbookRecurringRenewalCoordinator.runCheck] for tests and
 * local diagnostics. Never contains merchant names, rupee amounts, account digits, or SMS bodies.
 */
data class PassbookRecurringRenewalReport(
    val evaluatedDetectedCount: Int = 0,
    val postedCount: Int = 0,
    val skippedDuplicateCount: Int = 0,
    val cancelledCount: Int = 0,
    val skippedGlobalDisabled: Boolean = false,
)

/**
 * Offline coordinator that evaluates upcoming detected and manual Passbook recurring renewals
 * against their per-item and default lead-time windows, deduplicates per
 * `(commitmentKey, dueLocalDate)` in encrypted `AppMetadataDao`, posts privacy-preserving local
 * notifications via [PassbookRecurringRenewalNotificationHelper], and cancels notifications for
 * paused, cancelled, paid-off, reminder-disabled, hidden, or already-processed commitments.
 */
class PassbookRecurringRenewalCoordinator(
    private val appMetadataDao: AppMetadataDao,
    private val recurringCommitmentDao: PassbookRecurringCommitmentDao,
    private val manualRecurringTemplateDao: PassbookManualRecurringTemplateDao,
    private val offlinePassbookRepository: OfflinePassbookRepository,
    private val notificationHelper: PassbookRecurringRenewalNotificationHelper,
    private val clock: Clock = Clock.systemDefaultZone(),
) {
    private val ledgerEngine = PassbookLedgerEngine()

    suspend fun runCheck(): PassbookRecurringRenewalReport {
        val now = clock.millis()
        val outcome =
            PassbookRecurringRenewalEvaluationSupport.evaluate(
                daos =
                    PassbookRecurringRenewalEvaluationDaos(
                        appMetadataDao = appMetadataDao,
                        recurringCommitmentDao = recurringCommitmentDao,
                        manualRecurringTemplateDao = manualRecurringTemplateDao,
                        offlinePassbookRepository = offlinePassbookRepository,
                    ),
                nowEpochMillis = now,
                zoneId = clock.zone,
                ledgerEngine = ledgerEngine,
            )
        if (outcome.skippedGlobalDisabled) {
            notificationHelper.cancelAllRenewalNotifications()
            return PassbookRecurringRenewalReport(skippedGlobalDisabled = true)
        }

        val cancelledCount = cancelInactiveNotifications(outcome.evaluation.inactiveCommitmentKeys)
        val (postedCount, skippedDuplicateCount) =
            dispatchRenewalAlerts(outcome.evaluation.alertsToNotify, nowEpochMillis = now)

        return PassbookRecurringRenewalReport(
            evaluatedDetectedCount = outcome.evaluatedDetectedCount,
            postedCount = postedCount,
            skippedDuplicateCount = skippedDuplicateCount,
            cancelledCount = cancelledCount,
            skippedGlobalDisabled = false,
        )
    }

    private fun cancelInactiveNotifications(inactiveKeys: Set<String>): Int {
        for (inactiveKey in inactiveKeys) {
            notificationHelper.cancelRenewalNotification(inactiveKey)
        }
        return inactiveKeys.size
    }

    private suspend fun dispatchRenewalAlerts(
        candidates: List<PassbookRecurringRenewalAlertCandidate>,
        nowEpochMillis: Long,
    ): Pair<Int, Int> {
        if (candidates.isEmpty()) return 0 to 0
        val candidateKeys =
            candidates.map { candidate ->
                candidate to
                    PassbookRecurringRenewalAlertKeys.notifiedOccurrenceKey(
                        commitmentKey = candidate.commitmentKey,
                        dueLocalDate = candidate.dueLocalDate,
                    )
            }
        val existingDedupKeys =
            appMetadataDao
                .getByKeys(candidateKeys.map { it.second })
                .mapTo(HashSet()) { it.metadataKey }

        var postedCount = 0
        var skippedDuplicateCount = 0
        val entitiesToUpsert = ArrayList<AppMetadataEntity>()
        for ((candidate, dedupKey) in candidateKeys) {
            if (dedupKey in existingDedupKeys) {
                skippedDuplicateCount++
                continue
            }
            val posted =
                notificationHelper.postRenewalNotification(
                    PassbookRecurringRenewalNotificationPayload(
                        commitmentKey = candidate.commitmentKey,
                        merchantDisplayName = candidate.merchantDisplayName,
                        amountPaise = candidate.amountPaise,
                        dueLocalDateIso = candidate.dueLocalDate.toString(),
                        daysUntilDue = candidate.daysUntilDue,
                        currencyCode = candidate.currencyCode,
                    ),
                )
            if (posted) {
                entitiesToUpsert +=
                    AppMetadataEntity(
                        metadataKey = dedupKey,
                        metadataValue = candidate.dueLocalDate.toString(),
                        createdAtEpochMillis = nowEpochMillis,
                        updatedAtEpochMillis = nowEpochMillis,
                    )
                postedCount++
            }
        }
        if (entitiesToUpsert.isNotEmpty()) {
            appMetadataDao.upsertAll(entitiesToUpsert)
        }
        return postedCount to skippedDuplicateCount
    }
}

/**
 * Offline periodic `WorkManager` worker evaluating upcoming Passbook recurring renewals and
 * posting privacy-preserving local notifications on the `bills` channel without network access
 * or exact-alarm permissions.
 */
class PassbookRecurringRenewalWorker(
    appContext: Context,
    params: WorkerParameters,
    private val injectedCoordinator: PassbookRecurringRenewalCoordinator? = null,
) : CoroutineWorker(appContext, params) {
    constructor(
        appContext: Context,
        params: WorkerParameters,
    ) : this(appContext, params, null)

    override suspend fun doWork(): Result {
        val overrideCoordinator = testCoordinatorOverride
        if (overrideCoordinator != null) {
            overrideCoordinator.runCheck()
            return Result.success()
        }

        val coordinator = injectedCoordinator ?: return Result.retry()
        return try {
            coordinator.runCheck()
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        const val UNIQUE_WORK_NAME = "privatesms_passbook_recurring_renewal_alerts"
        const val ONE_TIME_WORK_NAME = "privatesms_passbook_recurring_renewal_alerts_once"
        private const val PERIODIC_INTERVAL_HOURS = 12L

        @Volatile
        var testCoordinatorOverride: PassbookRecurringRenewalCoordinator? = null

        fun schedulePeriodicCheck(context: Context) {
            val request =
                PeriodicWorkRequestBuilder<PassbookRecurringRenewalWorker>(
                    PERIODIC_INTERVAL_HOURS,
                    TimeUnit.HOURS,
                ).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }

        fun enqueueOneTimeCheck(context: Context) {
            val request = OneTimeWorkRequestBuilder<PassbookRecurringRenewalWorker>().build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                ONE_TIME_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request,
            )
        }

        fun reconcileNow(
            context: Context,
            cancelExistingNotifications: Boolean,
        ) {
            if (cancelExistingNotifications) {
                PassbookRecurringRenewalNotificationHelper.cancelAllRenewalNotifications(context)
            }
            enqueueOneTimeCheck(context)
        }
    }
}

/**
 * Hilt-backed [WorkerFactory] constructing [PassbookRecurringRenewalWorker] lazily so SQLCipher
 * is only opened when WorkManager actually executes the renewal check.
 */
@Singleton
class PassbookRecurringRenewalWorkerFactory
    @Inject
    constructor(
        private val appMetadataDao: Lazy<AppMetadataDao>,
        private val recurringCommitmentDao: Lazy<PassbookRecurringCommitmentDao>,
        private val manualRecurringTemplateDao: Lazy<PassbookManualRecurringTemplateDao>,
        private val offlinePassbookRepository: Lazy<OfflinePassbookRepository>,
        private val notificationHelper: Lazy<PassbookRecurringRenewalNotificationHelper>,
    ) : WorkerFactory() {
        override fun createWorker(
            appContext: Context,
            workerClassName: String,
            workerParameters: WorkerParameters,
        ): ListenableWorker? {
            if (workerClassName != PassbookRecurringRenewalWorker::class.java.name) {
                return null
            }
            val coordinator =
                PassbookRecurringRenewalCoordinator(
                    appMetadataDao = appMetadataDao.get(),
                    recurringCommitmentDao = recurringCommitmentDao.get(),
                    manualRecurringTemplateDao = manualRecurringTemplateDao.get(),
                    offlinePassbookRepository = offlinePassbookRepository.get(),
                    notificationHelper = notificationHelper.get(),
                )
            return PassbookRecurringRenewalWorker(
                appContext = appContext,
                params = workerParameters,
                injectedCoordinator = coordinator,
            )
        }
    }
