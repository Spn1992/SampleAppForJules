package com.mysmsapp.privatesms

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookCategoryOverrideDao
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetDao
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.notifications.BudgetAlertNotificationHelper
import com.mysmsapp.privatesms.core.notifications.BudgetAlertNotificationPayload
import com.mysmsapp.privatesms.feature.finance.BudgetAlertLevel
import com.mysmsapp.privatesms.feature.finance.PassbookBudgetAlertEvaluationSupport
import com.mysmsapp.privatesms.feature.finance.PassbookBudgetAlertKeys
import com.mysmsapp.privatesms.feature.finance.PassbookBudgetEvaluationDaos
import kotlinx.coroutines.flow.first
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Offline post-sync Passbook budget alert evaluator invoked after post-bootstrap ledger updates.
 *
 * Evaluates both overall (`SCOPE_OVERALL`) and per-category (built-in and custom) monthly budgets
 * for the current `YearMonth`, deduplicates and escalates (`WARNING_80` -> `EXCEEDED_100`) via
 * SQLCipher `AppMetadataDao`, honors the user's opt-out toggle and dismissed alerts, and posts
 * privacy-redacted notifications via [BudgetAlertNotificationHelper].
 */
@Singleton
class PassbookBudgetAlertEvaluator(
    private val offlinePassbookRepository: OfflinePassbookRepository,
    private val passbookMonthlyBudgetDao: PassbookMonthlyBudgetDao,
    private val passbookCategoryOverrideDao: PassbookCategoryOverrideDao,
    private val appMetadataDao: AppMetadataDao,
    private val budgetAlertNotificationHelper: BudgetAlertNotificationHelper,
    private val zoneId: ZoneId = ZoneId.systemDefault(),
) {
    @Inject
    constructor(
        offlinePassbookRepository: OfflinePassbookRepository,
        passbookMonthlyBudgetDao: PassbookMonthlyBudgetDao,
        passbookCategoryOverrideDao: PassbookCategoryOverrideDao,
        appMetadataDao: AppMetadataDao,
        budgetAlertNotificationHelper: BudgetAlertNotificationHelper,
    ) : this(
        offlinePassbookRepository = offlinePassbookRepository,
        passbookMonthlyBudgetDao = passbookMonthlyBudgetDao,
        passbookCategoryOverrideDao = passbookCategoryOverrideDao,
        appMetadataDao = appMetadataDao,
        budgetAlertNotificationHelper = budgetAlertNotificationHelper,
        zoneId = ZoneId.systemDefault(),
    )

    suspend fun evaluateAndNotifyForUpdatedDebits(
        nowEpochMillis: Long,
        updatedTransactions: List<FinancialTransaction>,
        dirtySmsIds: Collection<String>,
    ): Int {
        if (updatedTransactions.isEmpty() || dirtySmsIds.isEmpty()) return 0
        val financialMonthStartDay = PassbookBudgetAlertEvaluationSupport.readFinancialMonthStartDay(appMetadataDao)
        val currentYearMonth =
            PassbookBudgetAlertEvaluationSupport.yearMonthOf(
                epochMillis = nowEpochMillis,
                zoneId = zoneId,
                financialMonthStartDay = financialMonthStartDay,
            )
        val bounds =
            PassbookBudgetAlertEvaluationSupport.monthEpochBounds(
                yearMonth = currentYearMonth,
                zoneId = zoneId,
                financialMonthStartDay = financialMonthStartDay,
            )
        if (!hasNewCurrentMonthSpendDebit(updatedTransactions, dirtySmsIds, bounds)) return 0

        val enabledRaw = appMetadataDao.getByKey(PassbookBudgetAlertKeys.NOTIFICATIONS_ENABLED)?.metadataValue
        if (!PassbookBudgetAlertKeys.isNotificationsEnabled(enabledRaw)) return 0

        val monthTransactions =
            offlinePassbookRepository
                .observeTransactionsInWindow(
                    startInclusiveMillis = bounds.first,
                    endExclusiveMillis = bounds.second,
                ).first()
        val summary =
            PassbookBudgetAlertEvaluationSupport.evaluateCurrentMonthSummary(
                yearMonth = currentYearMonth,
                monthTransactions = monthTransactions,
                daos =
                    PassbookBudgetEvaluationDaos(
                        budgetDao = passbookMonthlyBudgetDao,
                        categoryOverrideDao = passbookCategoryOverrideDao,
                        appMetadataDao = appMetadataDao,
                    ),
                monthBounds = bounds,
            )
        if (summary.activeAlerts.isEmpty()) return 0

        val yearMonthString = currentYearMonth.toString()
        var postedCount = 0
        for (alert in summary.activeAlerts) {
            if (dispatchAlertIfNeeded(alert, yearMonthString, nowEpochMillis, financialMonthStartDay)) {
                postedCount += 1
            }
        }
        return postedCount
    }

    private fun hasNewCurrentMonthSpendDebit(
        updatedTransactions: List<FinancialTransaction>,
        dirtySmsIds: Collection<String>,
        bounds: Pair<Long, Long>,
    ): Boolean {
        val dirtyIdSet = if (dirtySmsIds is Set<String>) dirtySmsIds else dirtySmsIds.toHashSet()
        val window = bounds.first until bounds.second
        return updatedTransactions.any { txn ->
            txn.sourceSmsId in dirtyIdSet &&
                txn.isInr &&
                txn.countsTowardMonthlySpend &&
                txn.amountPaise > 0L &&
                txn.occurredAtEpochMillis in window
        }
    }

    private suspend fun dispatchAlertIfNeeded(
        alert: com.mysmsapp.privatesms.feature.finance.PassbookBudgetAlertBanner,
        yearMonthString: String,
        nowEpochMillis: Long,
        financialMonthStartDay: Int,
    ): Boolean {
        val notifiedKey =
            PassbookBudgetAlertKeys.notifiedLevelKey(
                yearMonth = yearMonthString,
                scopeKey = alert.scopeKey,
                financialMonthStartDay = financialMonthStartDay,
            )
        val lastNotified =
            BudgetAlertLevel.fromPersistedNameOrNull(
                appMetadataDao.getByKey(notifiedKey)?.metadataValue,
            )
        if (!PassbookBudgetAlertKeys.shouldNotify(alert.alertLevel, lastNotified)) {
            return false
        }
        val payload =
            BudgetAlertNotificationPayload(
                scopeKey = alert.scopeKey,
                yearMonth = yearMonthString,
                scopeLabel = alert.categoryLabel ?: alert.category?.label,
                isExceeded = alert.alertLevel == BudgetAlertLevel.EXCEEDED_100,
                utilizationPercent = alert.utilizationPercent,
                spentPaise = alert.spentPaise,
                limitPaise = alert.limitPaise,
                overspentPaise = alert.overspentPaise,
            )
        val posted = budgetAlertNotificationHelper.postBudgetAlertNotification(payload)
        if (posted) {
            appMetadataDao.upsertValue(
                key = notifiedKey,
                value = alert.alertLevel.name,
                nowMillis = nowEpochMillis,
            )
        }
        return posted
    }
}
