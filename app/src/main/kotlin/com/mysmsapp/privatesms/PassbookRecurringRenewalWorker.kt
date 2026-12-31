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
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookManualRecurringTemplateDao
import com.mysmsapp.privatesms.core.database.PassbookRecurringCommitmentDao
import com.mysmsapp.privatesms.core.database.RecurringCadenceDebitProjection
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.notifications.PassbookRecurringRenewalNotificationHelper
import com.mysmsapp.privatesms.core.notifications.PassbookRecurringRenewalNotificationPayload
import com.mysmsapp.privatesms.feature.finance.PassbookBudgetAlertEvaluationSupport
import com.mysmsapp.privatesms.feature.finance.PassbookExpenseCategorizer
import com.mysmsapp.privatesms.feature.finance.PassbookManualRecurringScheduleEngine
import com.mysmsapp.privatesms.feature.finance.PassbookRecurringCommitmentsEngine
import com.mysmsapp.privatesms.feature.finance.PassbookRecurringRenewalAlertEvaluator
import com.mysmsapp.privatesms.feature.finance.PassbookRecurringRenewalAlertKeys
import com.mysmsapp.privatesms.feature.finance.PassbookResolvedCategory
import com.mysmsapp.privatesms.feature.finance.toDomain
import com.mysmsapp.privatesms.feature.finance.toDomainOrNull
import dagger.Lazy
import java.time.Clock
import java.time.Instant
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Privacy-safe summary returned by [PassbookRecurringRenewalCoordinator.runCheck] for tests and
 * local diagnostics. Never contains merchant names, rupee amounts, account digits, or SMS bodies.
 */
data class PassbookRecurringRenewalReport(
    val evaluatedDetectedCount: Int = 0,
    val evaluatedManualCount: Int = 0,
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
 * paused, cancelled, paid-off, reminder-disabled, or already-processed commitments.
 */
class PassbookRecurringRenewalCoordinator(
    private val appMetadataDao: AppMetadataDao,
    private val recurringCommitmentDao: PassbookRecurringCommitmentDao,
    private val manualRecurringTemplateDao: PassbookManualRecurringTemplateDao,
    private val offlinePassbookRepository: OfflinePassbookRepository,
    private val notificationHelper: PassbookRecurringRenewalNotificationHelper,
    private val clock: Clock = Clock.system(PassbookManualRecurringScheduleEngine.INDIA_ZONE),
) {
    private data class RenewalMetadataSettings(
        val globalEnabled: Boolean,
        val globalDefaultLeadDays: Int,
        val financialMonthStartDay: Int,
    )

    private suspend fun loadRenewalMetadataSettings(): RenewalMetadataSettings {
        val metadataRows =
            appMetadataDao
                .getByKeys(
                    listOf(
                        PassbookRecurringRenewalAlertKeys.NOTIFICATIONS_ENABLED,
                        PassbookRecurringRenewalAlertKeys.DEFAULT_LEAD_DAYS,
                    ),
                ).associateBy { it.metadataKey }
        val globalEnabled =
            PassbookRecurringRenewalAlertKeys.isNotificationsEnabled(
                metadataRows[PassbookRecurringRenewalAlertKeys.NOTIFICATIONS_ENABLED]?.metadataValue,
            )
        val globalDefaultLeadDays =
            PassbookRecurringRenewalAlertKeys.parseDefaultLeadDays(
                metadataRows[PassbookRecurringRenewalAlertKeys.DEFAULT_LEAD_DAYS]?.metadataValue,
            )
        val financialMonthStartDay =
            PassbookBudgetAlertEvaluationSupport.readFinancialMonthStartDay(appMetadataDao)
        return RenewalMetadataSettings(
            globalEnabled = globalEnabled,
            globalDefaultLeadDays = globalDefaultLeadDays,
            financialMonthStartDay = financialMonthStartDay,
        )
    }

    suspend fun runCheck(): PassbookRecurringRenewalReport {
        val settings = loadRenewalMetadataSettings()
        if (!settings.globalEnabled) {
            notificationHelper.cancelAllRenewalNotifications()
            return PassbookRecurringRenewalReport(skippedGlobalDisabled = true)
        }

        val now = clock.millis()
        val commitmentOverrides =
            recurringCommitmentDao
                .getAllSnapshot()
                .associate { entity -> entity.merchantKey to entity.toDomain() }
        val manualTemplates =
            manualRecurringTemplateDao
                .getAllTemplatesSnapshot()
                .mapNotNull { it.toDomainOrNull() }
        val processedOccurrenceKeys =
            manualRecurringTemplateDao
                .getAllOccurrencesSnapshot()
                .mapTo(HashSet()) { it.occurrenceKey }

        val detectedItems =
            computeDetectedRecurringItems(
                allTransactions = offlinePassbookRepository.getTransactionsSnapshot(),
                commitmentOverrides = commitmentOverrides,
                financialMonthStartDay = settings.financialMonthStartDay,
                nowEpochMillis = now,
            )

        val evaluation =
            PassbookRecurringRenewalAlertEvaluator.evaluate(
                detectedItems = detectedItems,
                commitmentOverrides = commitmentOverrides,
                manualTemplates = manualTemplates,
                processedOccurrenceKeys = processedOccurrenceKeys,
                nowEpochMillis = now,
                globalEnabled = true,
                globalDefaultLeadDays = settings.globalDefaultLeadDays,
                zoneId = clock.zone,
            )

        val cancelledCount = cancelInactiveNotifications(evaluation.inactiveCommitmentKeys)
        val (postedCount, skippedDuplicateCount) =
            dispatchRenewalAlerts(evaluation.alertsToNotify, nowEpochMillis = now)

        return PassbookRecurringRenewalReport(
            evaluatedDetectedCount = detectedItems.size,
            evaluatedManualCount = manualTemplates.size,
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
        candidates: List<com.mysmsapp.privatesms.feature.finance.PassbookRecurringRenewalAlertCandidate>,
        nowEpochMillis: Long,
    ): Pair<Int, Int> {
        var postedCount = 0
        var skippedDuplicateCount = 0
        for (candidate in candidates) {
            val dedupKey =
                PassbookRecurringRenewalAlertKeys.notifiedOccurrenceKey(
                    commitmentKey = candidate.commitmentKey,
                    dueLocalDate = candidate.dueLocalDate,
                )
            if (appMetadataDao.getByKey(dedupKey) != null) {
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
                    ),
                )
            if (posted) {
                appMetadataDao.upsert(
                    AppMetadataEntity(
                        metadataKey = dedupKey,
                        metadataValue = candidate.dueLocalDate.toString(),
                        createdAtEpochMillis = nowEpochMillis,
                        updatedAtEpochMillis = nowEpochMillis,
                    ),
                )
                postedCount++
            }
        }
        return postedCount to skippedDuplicateCount
    }

    private fun computeDetectedRecurringItems(
        allTransactions: List<FinancialTransaction>,
        commitmentOverrides: Map<String, com.mysmsapp.privatesms.feature.finance.PassbookRecurringCommitmentOverride>,
        financialMonthStartDay: Int,
        nowEpochMillis: Long,
    ): List<com.mysmsapp.privatesms.feature.finance.PassbookRecurringBillItem> {
        if (allTransactions.isEmpty()) return emptyList()
        val zoneId = clock.zone
        val currentCycleYearMonth =
            SmsDateFormatter.financialCycleYearMonthOf(
                epochMillis = nowEpochMillis,
                startDay = financialMonthStartDay,
                zoneId = zoneId,
            )
        val periodBounds =
            SmsDateFormatter.financialCycleEpochBounds(
                cycleYearMonth = currentCycleYearMonth,
                startDay = financialMonthStartDay,
                zoneId = zoneId,
            )
        val summary = buildMonthlySummarySnapshot(allTransactions, currentCycleYearMonth.toString())
        val cadenceHistory = buildCadenceHistory(summary.settledActivity)
        val recurringSummary =
            PassbookRecurringCommitmentsEngine.computeSummary(
                summary = summary,
                periodBounds = periodBounds,
                selectedAccountId = null,
                categorizer = { txn ->
                    PassbookResolvedCategory.ofBuiltIn(PassbookExpenseCategorizer.categorize(txn))
                },
                financialMonthStartDay = financialMonthStartDay,
                commitmentOverrides = commitmentOverrides,
                cadenceHistory = cadenceHistory,
                referenceTimeMillis = Instant.ofEpochMilli(nowEpochMillis).toEpochMilli(),
            )
        return recurringSummary.items.filter { it.manualTemplateId == null }
    }

    private fun buildMonthlySummarySnapshot(
        allTransactions: List<FinancialTransaction>,
        monthLabel: String,
    ): MonthlyPassbookSummary {
        val settledActivity =
            allTransactions.filter { txn ->
                txn.state == FinancialTransactionState.POSTED_EXPENSE ||
                    txn.state == FinancialTransactionState.CREDIT_CARD_UPI_SPEND
            }
        val openUpcomingMandates =
            allTransactions.filter { txn ->
                txn.state == FinancialTransactionState.UPCOMING_MANDATE &&
                    txn.mandateStatus == MandateLifecycleStatus.OPEN
            }
        val expiredMandates =
            allTransactions.filter { txn ->
                txn.state == FinancialTransactionState.UPCOMING_MANDATE &&
                    txn.mandateStatus == MandateLifecycleStatus.EXPIRED
            }
        val mandateRegistrations =
            allTransactions.filter { txn ->
                txn.state == FinancialTransactionState.MANDATE_REGISTRATION
            }
        return MonthlyPassbookSummary(
            monthLabel = monthLabel,
            netSpendPaise = 0L,
            settledExpenseCount = settledActivity.size,
            excludedInternalTransferPaise = 0L,
            excludedMandateCapPaise = 0L,
            accounts = emptyList(),
            openUpcomingMandates = openUpcomingMandates,
            expiredMandates = expiredMandates,
            mandateRegistrations = mandateRegistrations,
            settledActivity = settledActivity,
            allTransactions = allTransactions,
            syncedReminders = emptyList(),
            spendChartBuckets = emptyList(),
        )
    }

    private fun buildCadenceHistory(settledActivity: List<FinancialTransaction>): List<RecurringCadenceDebitProjection> =
        settledActivity
            .asSequence()
            .filter { it.direction == TransactionDirection.DEBIT && it.amountPaise > 0L }
            .mapNotNull { txn ->
                val merchantKey =
                    txn.merchantNormalized
                        .trim()
                        .ifEmpty { txn.merchantDisplayName.trim() }
                        .ifEmpty { txn.merchantRaw.trim() }
                        .lowercase(Locale.ROOT)
                if (merchantKey.isEmpty()) {
                    null
                } else {
                    RecurringCadenceDebitProjection(
                        merchantKey = merchantKey,
                        accountId = txn.accountId,
                        occurredAtEpochMillis = txn.occurredAtEpochMillis,
                    )
                }
            }.toList()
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
