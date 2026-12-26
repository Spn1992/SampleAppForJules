package com.mysmsapp.privatesms

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookCategoryOverrideDao
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetDao
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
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
        val metadataByKey =
            appMetadataDao
                .getByKeys(
                    listOf(
                        PassbookLocalMetadataJsonCodec.METADATA_KEY_FINANCIAL_MONTH_START_DAY,
                        PassbookBudgetAlertKeys.NOTIFICATIONS_ENABLED,
                    ),
                ).associate { it.metadataKey to it.metadataValue }
        val enabledRaw = metadataByKey[PassbookBudgetAlertKeys.NOTIFICATIONS_ENABLED]
        if (!PassbookBudgetAlertKeys.isNotificationsEnabled(enabledRaw)) return 0

        val financialMonthStartDay =
            PassbookLocalMetadataJsonCodec.decodeFinancialMonthStartDay(
                metadataByKey[PassbookLocalMetadataJsonCodec.METADATA_KEY_FINANCIAL_MONTH_START_DAY],
            )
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

        val monthTransactions = loadTransactionsInWindow(bounds.first, bounds.second)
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
                zoneId = zoneId,
                financialMonthStartDay = financialMonthStartDay,
                loadHistoricalTransactions = ::loadTransactionsInWindow,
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
                scopeLabel = alert.merchantLabel ?: alert.categoryLabel ?: alert.category?.label,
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

    private suspend fun loadTransactionsInWindow(
        startInclusiveMillis: Long,
        endExclusiveMillis: Long,
    ): List<FinancialTransaction> =
        offlinePassbookRepository
            .observeTransactionsInWindow(
                startInclusiveMillis = startInclusiveMillis,
                endExclusiveMillis = endExclusiveMillis,
            ).first()
}
