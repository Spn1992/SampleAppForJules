package com.mysmsapp.privatesms

import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookCategoryOverrideDao
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetDao
import com.mysmsapp.privatesms.core.database.PassbookPrivacyPreferencesStore
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPreferencesStore
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPrivacyMode
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.feature.finance.BudgetAlertLevel
import com.mysmsapp.privatesms.feature.finance.MANUAL_CASH_ACCOUNT_ID
import com.mysmsapp.privatesms.feature.finance.ManualCashExpense
import com.mysmsapp.privatesms.feature.finance.OfflineFxRate
import com.mysmsapp.privatesms.feature.finance.PassbookBudgetAlertEvaluationSupport
import com.mysmsapp.privatesms.feature.finance.PassbookBudgetEvaluationDaos
import com.mysmsapp.privatesms.feature.finance.PassbookCategoryKey
import com.mysmsapp.privatesms.feature.finance.PassbookCustomCategoryStore
import com.mysmsapp.privatesms.feature.finance.PassbookDuplicateMergeLink
import com.mysmsapp.privatesms.feature.finance.PassbookLocalMetadataStore
import com.mysmsapp.privatesms.feature.finance.PassbookMerchantPatternRule
import com.mysmsapp.privatesms.feature.finance.PassbookMerchantRuleActions
import com.mysmsapp.privatesms.feature.finance.PassbookUnifiedCycleSpendCalculator
import com.mysmsapp.privatesms.feature.finance.RefundLink
import com.mysmsapp.privatesms.feature.finance.TransactionAnnotation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import java.time.YearMonth
import java.time.ZoneId

internal data class PassbookWidgetBudgetStatus(
    val spentPaise: Long,
    val effectiveLimitPaise: Long,
    val remainingPaise: Long,
    val overspentPaise: Long,
    val utilizationPercent: Int,
    val alertLevel: BudgetAlertLevel,
)

internal sealed interface PassbookQuickAddWidgetState {
    data object Locked : PassbookQuickAddWidgetState

    data object PreviewsHidden : PassbookQuickAddWidgetState

    data object BalancesHidden : PassbookQuickAddWidgetState

    data object AllAccountsHidden : PassbookQuickAddWidgetState

    data object LoadError : PassbookQuickAddWidgetState

    data object Empty : PassbookQuickAddWidgetState

    data class Content(
        val totalSpendPaise: Long,
        val smsSpendPaise: Long = 0L,
        val smsEntryCount: Int = 0,
        val monthCashSpendPaise: Long = 0L,
        val monthCashEntryCount: Int = 0,
        val unconvertedForeignEntryCount: Int = 0,
        val budgetStatus: PassbookWidgetBudgetStatus? = null,
    ) : PassbookQuickAddWidgetState
}

@Suppress("LongParameterList")
internal data class PassbookQuickAddWidgetDependencies(
    val vaultAuthSessionManager: VaultAuthSessionManager,
    val financeAuthSessionManager: FinanceAuthSessionManager,
    val passbookPrivacyPreferencesStore: PassbookPrivacyPreferencesStore? = null,
    val previewPreferencesStore: NotificationPreviewPreferencesStore? = null,
    val passbookLocalMetadataStore: PassbookLocalMetadataStore? = null,
    val passbookCustomCategoryStore: PassbookCustomCategoryStore? = null,
    val offlinePassbookRepository: OfflinePassbookRepository? = null,
    val passbookMonthlyBudgetDao: PassbookMonthlyBudgetDao? = null,
    val passbookCategoryOverrideDao: PassbookCategoryOverrideDao? = null,
    val appMetadataDao: AppMetadataDao? = null,
    val hideBalancesOverride: (suspend () -> Boolean)? = null,
    val nowEpochMs: Long = System.currentTimeMillis(),
    val zoneId: ZoneId = ZoneId.systemDefault(),
)

private data class PassbookWidgetMetadataSnapshot(
    val manualExpenses: List<ManualCashExpense> = emptyList(),
    val annotations: Map<String, TransactionAnnotation> = emptyMap(),
    val offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
    val financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
    val mergedDuplicateLinks: List<PassbookDuplicateMergeLink> = emptyList(),
    val refundLinks: List<RefundLink> = emptyList(),
    val merchantCategoryRules: Map<String, PassbookCategoryKey> = emptyMap(),
    val merchantPatternRules: List<PassbookMerchantPatternRule> = emptyList(),
    val exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions> = emptyMap(),
    val hiddenAccountIds: Set<String> = emptySet(),
)

private data class PassbookWidgetSmsSnapshot(
    val monthTransactions: List<FinancialTransaction>,
    val knownAccountIds: Set<String>,
)

internal suspend fun loadPassbookQuickAddWidgetState(
    isUserUnlocked: Boolean,
    dependencies: PassbookQuickAddWidgetDependencies,
): PassbookQuickAddWidgetState {
    resolvePassbookWidgetRedactionOrNull(isUserUnlocked, dependencies)?.let { return it }

    if (dependencies.passbookLocalMetadataStore == null && dependencies.offlinePassbookRepository == null) {
        return PassbookQuickAddWidgetState.Empty
    }

    val snapshot =
        dependencies.passbookLocalMetadataStore?.let { metadataStore ->
            snapshotPassbookWidgetMetadata(
                metadataStore = metadataStore,
                customCategoryStore = dependencies.passbookCustomCategoryStore,
            ) ?: return PassbookQuickAddWidgetState.LoadError
        } ?: PassbookWidgetMetadataSnapshot()

    val normalizedStartDay = SmsDateFormatter.normalizeFinancialMonthStartDay(snapshot.financialMonthStartDay)
    val activeYearMonth =
        PassbookBudgetAlertEvaluationSupport.yearMonthOf(dependencies.nowEpochMs, dependencies.zoneId, normalizedStartDay)
    val bounds =
        PassbookBudgetAlertEvaluationSupport.monthEpochBounds(activeYearMonth, dependencies.zoneId, normalizedStartDay)
    val smsSnapshot =
        loadPassbookWidgetSmsSnapshot(dependencies.offlinePassbookRepository, bounds)
            ?: return PassbookQuickAddWidgetState.LoadError

    val contentState =
        buildPassbookQuickAddContentState(
            smsTransactions = smsSnapshot.monthTransactions,
            manualCashExpenses = snapshot.manualExpenses,
            nowEpochMs = dependencies.nowEpochMs,
            zoneId = dependencies.zoneId,
            annotations = snapshot.annotations,
            offlineFxRates = snapshot.offlineFxRates,
            financialMonthStartDay = normalizedStartDay,
            mergedDuplicateLinks = snapshot.mergedDuplicateLinks,
            refundLinks = snapshot.refundLinks,
            merchantCategoryRules = snapshot.merchantCategoryRules,
            merchantPatternRules = snapshot.merchantPatternRules,
            exactMerchantRuleActions = snapshot.exactMerchantRuleActions,
            hiddenAccountIds = snapshot.hiddenAccountIds,
            knownAccountIds = smsSnapshot.knownAccountIds,
        )
    if (contentState !is PassbookQuickAddWidgetState.Content) {
        return contentState
    }

    val budgetStatusResult =
        loadOverallBudgetStatus(
            dependencies = dependencies,
            activeYearMonth = activeYearMonth,
            bounds = bounds,
            financialMonthStartDay = normalizedStartDay,
            monthSmsTransactions = smsSnapshot.monthTransactions,
        ) ?: return PassbookQuickAddWidgetState.LoadError

    return contentState.copy(budgetStatus = budgetStatusResult.status)
}

private suspend fun resolvePassbookWidgetRedactionOrNull(
    isUserUnlocked: Boolean,
    dependencies: PassbookQuickAddWidgetDependencies,
): PassbookQuickAddWidgetState? {
    if (!isUserUnlocked) return PassbookQuickAddWidgetState.Locked

    val vaultAuth = dependencies.vaultAuthSessionManager
    val financeAuth = dependencies.financeAuthSessionManager
    vaultAuth.awaitHydration()
    financeAuth.awaitHydration()

    if (shouldRedactFinanceWidget(vaultAuth, financeAuth)) {
        return PassbookQuickAddWidgetState.Locked
    }

    val previewPrivacyMode =
        resolvePassbookQuickAddPreviewPrivacyMode(dependencies.previewPreferencesStore)
            ?: return PassbookQuickAddWidgetState.LoadError
    if (previewPrivacyMode.redactsNonMessageAlertDetails) {
        return PassbookQuickAddWidgetState.PreviewsHidden
    }

    val hideBalances =
        resolveFinanceWidgetHideBalancesPreference(
            store = dependencies.passbookPrivacyPreferencesStore,
            override = dependencies.hideBalancesOverride,
        ) ?: return PassbookQuickAddWidgetState.LoadError
    return if (hideBalances) PassbookQuickAddWidgetState.BalancesHidden else null
}

private data class BudgetStatusLookupResult(
    val status: PassbookWidgetBudgetStatus?,
)

private suspend fun loadPassbookWidgetSmsSnapshot(
    repository: OfflinePassbookRepository?,
    bounds: Pair<Long, Long>,
): PassbookWidgetSmsSnapshot? {
    if (repository == null) {
        return PassbookWidgetSmsSnapshot(monthTransactions = emptyList(), knownAccountIds = emptySet())
    }
    return runCatching {
        val monthTransactions =
            repository
                .observeTransactionsInWindow(
                    startInclusiveMillis = bounds.first,
                    endExclusiveMillis = bounds.second,
                ).first()
        val knownAccountIds = repository.getAccountsSnapshot().mapTo(HashSet()) { it.accountId }
        PassbookWidgetSmsSnapshot(
            monthTransactions = monthTransactions,
            knownAccountIds = knownAccountIds,
        )
    }.getOrElse { throwable ->
        if (throwable is CancellationException) throw throwable
        null
    }
}

private suspend fun loadOverallBudgetStatus(
    dependencies: PassbookQuickAddWidgetDependencies,
    activeYearMonth: YearMonth,
    bounds: Pair<Long, Long>,
    financialMonthStartDay: Int,
    monthSmsTransactions: List<FinancialTransaction>,
): BudgetStatusLookupResult? {
    val budgetDao = dependencies.passbookMonthlyBudgetDao
    val categoryOverrideDao = dependencies.passbookCategoryOverrideDao
    val appMetadataDao = dependencies.appMetadataDao
    if (budgetDao == null || categoryOverrideDao == null || appMetadataDao == null) {
        return BudgetStatusLookupResult(status = null)
    }
    val repository = dependencies.offlinePassbookRepository
    return runCatching {
        val summary =
            PassbookBudgetAlertEvaluationSupport.evaluateCurrentMonthSummary(
                yearMonth = activeYearMonth,
                monthTransactions = monthSmsTransactions,
                daos =
                    PassbookBudgetEvaluationDaos(
                        budgetDao = budgetDao,
                        categoryOverrideDao = categoryOverrideDao,
                        appMetadataDao = appMetadataDao,
                    ),
                monthBounds = bounds,
                zoneId = dependencies.zoneId,
                financialMonthStartDay = financialMonthStartDay,
                loadHistoricalTransactions =
                    if (repository != null) {
                        { startMs, endMs ->
                            repository
                                .observeTransactionsInWindow(
                                    startInclusiveMillis = startMs,
                                    endExclusiveMillis = endMs,
                                ).first()
                        }
                    } else {
                        null
                    },
            )
        val overall = summary.overallProgress
        BudgetStatusLookupResult(
            status =
                overall?.let { progress ->
                    PassbookWidgetBudgetStatus(
                        spentPaise = progress.spentPaise,
                        effectiveLimitPaise = progress.effectiveLimitPaise,
                        remainingPaise = progress.remainingPaise,
                        overspentPaise = progress.overspentPaise,
                        utilizationPercent = progress.utilizationPercent,
                        alertLevel = progress.alertLevel,
                    )
                },
        )
    }.getOrElse { throwable ->
        if (throwable is CancellationException) throw throwable
        null
    }
}

private suspend fun snapshotPassbookWidgetMetadata(
    metadataStore: PassbookLocalMetadataStore,
    customCategoryStore: PassbookCustomCategoryStore?,
): PassbookWidgetMetadataSnapshot? =
    runCatching {
        metadataStore.awaitHydration()
        customCategoryStore?.awaitHydration()
        PassbookWidgetMetadataSnapshot(
            manualExpenses = metadataStore.manualCashExpenses.value,
            annotations = metadataStore.annotations.value,
            offlineFxRates = metadataStore.offlineFxRates.value,
            financialMonthStartDay = metadataStore.financialMonthStartDay.value,
            mergedDuplicateLinks = metadataStore.mergedDuplicateLinks.value,
            refundLinks = metadataStore.refundLinks.value,
            merchantCategoryRules = customCategoryStore?.merchantRules?.value.orEmpty(),
            merchantPatternRules = customCategoryStore?.merchantPatternRules?.value.orEmpty(),
            exactMerchantRuleActions = customCategoryStore?.exactMerchantRuleActions?.value.orEmpty(),
            hiddenAccountIds = metadataStore.hiddenAccountIds.value,
        )
    }.getOrElse { throwable ->
        if (throwable is CancellationException) throw throwable
        null
    }

private suspend fun resolvePassbookQuickAddPreviewPrivacyMode(
    previewPreferencesStore: NotificationPreviewPreferencesStore?,
): NotificationPreviewPrivacyMode? {
    val store = previewPreferencesStore ?: return NotificationPreviewPrivacyMode.DEFAULT
    return runCatching {
        store.getMode()
    }.getOrElse { throwable ->
        if (throwable is CancellationException) throw throwable
        null
    }
}

@Suppress("LongParameterList")
internal fun buildPassbookQuickAddContentState(
    manualCashExpenses: List<ManualCashExpense>,
    nowEpochMs: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
    annotations: Map<String, TransactionAnnotation> = emptyMap(),
    offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
    financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
    mergedDuplicateLinks: List<PassbookDuplicateMergeLink> = emptyList(),
    refundLinks: List<RefundLink> = emptyList(),
    merchantCategoryRules: Map<String, PassbookCategoryKey> = emptyMap(),
    merchantPatternRules: List<PassbookMerchantPatternRule> = emptyList(),
    exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions> = emptyMap(),
    hiddenAccountIds: Set<String> = emptySet(),
    smsTransactions: List<FinancialTransaction> = emptyList(),
    knownAccountIds: Set<String> = emptySet(),
    budgetStatus: PassbookWidgetBudgetStatus? = null,
): PassbookQuickAddWidgetState {
    val allKnownAccountIds =
        buildSet {
            add(MANUAL_CASH_ACCOUNT_ID)
            knownAccountIds.forEach { if (it.isNotBlank()) add(it) }
            smsTransactions.forEach { if (it.accountId.isNotBlank()) add(it.accountId) }
            manualCashExpenses.forEach { expense ->
                add(PassbookLocalMetadataJsonCodec.normalizeManualAccountId(expense.accountId))
            }
        }
    if (allKnownAccountIds.isNotEmpty() && allKnownAccountIds.all { it in hiddenAccountIds }) {
        return PassbookQuickAddWidgetState.AllAccountsHidden
    }
    if (smsTransactions.isEmpty() && manualCashExpenses.isEmpty()) {
        return PassbookQuickAddWidgetState.Empty
    }
    val summary =
        PassbookUnifiedCycleSpendCalculator.calculate(
            smsTransactions = smsTransactions,
            manualCashExpenses = manualCashExpenses,
            targetEpochMillis = nowEpochMs,
            zoneId = zoneId,
            annotations = annotations,
            offlineFxRates = offlineFxRates,
            financialMonthStartDay = financialMonthStartDay,
            mergedDuplicateLinks = mergedDuplicateLinks,
            refundLinks = refundLinks,
            merchantCategoryRules = merchantCategoryRules,
            merchantPatternRules = merchantPatternRules,
            exactMerchantRuleActions = exactMerchantRuleActions,
            hiddenAccountIds = hiddenAccountIds,
        )
    if (
        summary.smsEntryCount == 0 &&
        summary.manualCashEntryCount == 0 &&
        summary.unconvertedForeignEntryCount == 0
    ) {
        return PassbookQuickAddWidgetState.Empty
    }
    return PassbookQuickAddWidgetState.Content(
        totalSpendPaise = summary.totalSpendInrPaise,
        smsSpendPaise = summary.smsSpendInrPaise,
        smsEntryCount = summary.smsEntryCount,
        monthCashSpendPaise = summary.manualCashSpendInrPaise,
        monthCashEntryCount = summary.manualCashEntryCount,
        unconvertedForeignEntryCount = summary.unconvertedForeignEntryCount,
        budgetStatus = budgetStatus,
    )
}
