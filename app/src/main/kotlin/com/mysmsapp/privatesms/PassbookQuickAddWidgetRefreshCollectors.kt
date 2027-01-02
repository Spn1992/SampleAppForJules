package com.mysmsapp.privatesms

import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.feature.finance.CashWalletAnnotationSpendSignature
import com.mysmsapp.privatesms.feature.finance.CashWalletCycleRefreshSignature
import com.mysmsapp.privatesms.feature.finance.CashWalletManualExpenseSignature
import com.mysmsapp.privatesms.feature.finance.ManualCashExpense
import com.mysmsapp.privatesms.feature.finance.OfflineFxRate
import com.mysmsapp.privatesms.feature.finance.PassbookBudgetConfig
import com.mysmsapp.privatesms.feature.finance.PassbookCategoryKey
import com.mysmsapp.privatesms.feature.finance.PassbookDuplicateMatcher
import com.mysmsapp.privatesms.feature.finance.PassbookDuplicateMergeLink
import com.mysmsapp.privatesms.feature.finance.PassbookMerchantPatternRule
import com.mysmsapp.privatesms.feature.finance.PassbookMerchantRuleActions
import com.mysmsapp.privatesms.feature.finance.PassbookRefundMatchRanker
import com.mysmsapp.privatesms.feature.finance.RefundLink
import com.mysmsapp.privatesms.feature.finance.TransactionAnnotation
import com.mysmsapp.privatesms.feature.finance.projectCashWalletCycleRefreshSignature
import com.mysmsapp.privatesms.feature.finance.projectCashWalletManualExpenseSignature
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

internal typealias WidgetManualCashSignature = CashWalletManualExpenseSignature

internal typealias WidgetPassbookQuickAddRefreshSignature = CashWalletCycleRefreshSignature

internal fun projectWidgetManualCashSignature(expenses: List<ManualCashExpense>): List<WidgetManualCashSignature> =
    projectCashWalletManualExpenseSignature(expenses)

@Suppress("LongParameterList")
internal fun projectWidgetPassbookQuickAddRefreshSignature(
    expenses: List<ManualCashExpense>,
    annotations: Map<String, TransactionAnnotation>,
    offlineFxRates: Map<String, OfflineFxRate>,
    financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
    mergedDuplicateLinks: List<PassbookDuplicateMergeLink> = emptyList(),
    refundLinks: List<RefundLink> = emptyList(),
    merchantCategoryRules: Map<String, PassbookCategoryKey> = emptyMap(),
    merchantPatternRules: List<PassbookMerchantPatternRule> = emptyList(),
    exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions> = emptyMap(),
    hiddenAccountIds: Set<String> = emptySet(),
): WidgetPassbookQuickAddRefreshSignature =
    projectCashWalletCycleRefreshSignature(
        expenses = expenses,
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

private data class WidgetLocalRefreshInputs(
    val expenses: List<ManualCashExpense>,
    val annotations: Map<String, TransactionAnnotation>,
    val offlineFxRates: Map<String, OfflineFxRate>,
    val financialMonthStartDay: Int,
    val mergedDuplicateLinks: List<PassbookDuplicateMergeLink>,
)

private data class WidgetRuleAndRefundRefreshInputs(
    val refundLinks: List<RefundLink>,
    val merchantCategoryRules: Map<String, PassbookCategoryKey>,
    val merchantPatternRules: List<PassbookMerchantPatternRule>,
    val exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions>,
)

private data class WidgetUnifiedMetadataRefreshSignature(
    val cashSignature: CashWalletCycleRefreshSignature,
    val allSpendAnnotations: List<CashWalletAnnotationSpendSignature>,
    val allMergedDroppedIds: List<String>,
    val allLinkedRefundTotals: List<Pair<String, Long>>,
    val sortedHiddenAccountIds: List<String>,
)

private data class WidgetSmsTransactionSignature(
    val id: String,
    val accountId: String,
    val amountPaise: Long,
    val currencyCode: String,
    val occurredAtEpochMillis: Long,
    val state: String,
    val direction: String,
    val merchant: String,
)

private data class WidgetOverallBudgetSignature(
    val overallConfigs: List<WidgetOverallBudgetConfigSignature>,
    val overallWarningThresholdPercent: Int?,
)

private data class WidgetOverallBudgetConfigSignature(
    val yearMonth: String,
    val limitPaise: Long,
    val rolloverPolicy: String,
    val rolloverStartYearMonth: String?,
    val warningThresholdPercent: Int,
)

@OptIn(FlowPreview::class)
@Suppress("LongParameterList")
internal suspend fun collectPassbookQuickAddWidgetRefreshes(
    manualCashExpensesFlow: Flow<List<ManualCashExpense>>,
    annotationsFlow: Flow<Map<String, TransactionAnnotation>> = flowOf(emptyMap()),
    offlineFxRatesFlow: Flow<Map<String, OfflineFxRate>> = flowOf(emptyMap()),
    debounceMs: Long = WIDGET_THREADS_DEBOUNCE_MS,
    financialMonthStartDayFlow: Flow<Int> = flowOf(SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY),
    mergedDuplicateLinksFlow: Flow<List<PassbookDuplicateMergeLink>> = flowOf(emptyList()),
    refundLinksFlow: Flow<List<RefundLink>> = flowOf(emptyList()),
    merchantCategoryRulesFlow: Flow<Map<String, PassbookCategoryKey>> = flowOf(emptyMap()),
    merchantPatternRulesFlow: Flow<List<PassbookMerchantPatternRule>> = flowOf(emptyList()),
    exactMerchantRuleActionsFlow: Flow<Map<String, PassbookMerchantRuleActions>> = flowOf(emptyMap()),
    hiddenAccountIdsFlow: Flow<Set<String>> = flowOf(emptySet()),
    onRefresh: () -> Unit,
) {
    val localFlow =
        combine(
            manualCashExpensesFlow,
            annotationsFlow,
            offlineFxRatesFlow,
            financialMonthStartDayFlow,
            mergedDuplicateLinksFlow,
            ::WidgetLocalRefreshInputs,
        )
    val rulesAndRefundsFlow =
        combine(
            refundLinksFlow,
            merchantCategoryRulesFlow,
            merchantPatternRulesFlow,
            exactMerchantRuleActionsFlow,
            ::WidgetRuleAndRefundRefreshInputs,
        )
    combine(localFlow, rulesAndRefundsFlow, hiddenAccountIdsFlow) { local, rulesAndRefunds, hiddenAccountIds ->
        val cashSignature =
            projectCashWalletCycleRefreshSignature(
                expenses = local.expenses,
                annotations = local.annotations,
                offlineFxRates = local.offlineFxRates,
                financialMonthStartDay = local.financialMonthStartDay,
                mergedDuplicateLinks = local.mergedDuplicateLinks,
                refundLinks = rulesAndRefunds.refundLinks,
                merchantCategoryRules = rulesAndRefunds.merchantCategoryRules,
                merchantPatternRules = rulesAndRefunds.merchantPatternRules,
                exactMerchantRuleActions = rulesAndRefunds.exactMerchantRuleActions,
                hiddenAccountIds = hiddenAccountIds,
            )
        WidgetUnifiedMetadataRefreshSignature(
            cashSignature = cashSignature,
            allSpendAnnotations = projectAllSpendAnnotations(local.annotations),
            allMergedDroppedIds =
                PassbookDuplicateMatcher.droppedTransactionIds(local.mergedDuplicateLinks).sorted(),
            allLinkedRefundTotals =
                PassbookRefundMatchRanker
                    .linkedRefundTotalsByDebitId(rulesAndRefunds.refundLinks)
                    .asSequence()
                    .filter { (_, totalPaise) -> totalPaise > 0L }
                    .map { (debitId, totalPaise) -> debitId to totalPaise }
                    .sortedBy { it.first }
                    .toList(),
            sortedHiddenAccountIds = hiddenAccountIds.sorted(),
        )
    }.distinctUntilChanged()
        .drop(1)
        .debounce(debounceMs)
        .collect {
            onRefresh()
        }
}

@OptIn(FlowPreview::class)
internal suspend fun collectPassbookSmsTransactionsWidgetRefreshes(
    transactionsFlow: Flow<List<FinancialTransaction>>,
    debounceMs: Long = WIDGET_THREADS_DEBOUNCE_MS,
    onRefresh: () -> Unit,
) {
    transactionsFlow
        .map { transactions ->
            transactions.map { txn ->
                WidgetSmsTransactionSignature(
                    id = txn.id,
                    accountId = txn.accountId,
                    amountPaise = txn.amountPaise,
                    currencyCode = txn.currencyCode,
                    occurredAtEpochMillis = txn.occurredAtEpochMillis,
                    state = txn.state.name,
                    direction = txn.direction.name,
                    merchant = txn.merchantDisplayName.trim(),
                )
            }
        }.distinctUntilChanged()
        .drop(1)
        .debounce(debounceMs)
        .collect {
            onRefresh()
        }
}

@OptIn(FlowPreview::class)
internal suspend fun collectPassbookBudgetsWidgetRefreshes(
    budgetsFlow: Flow<List<PassbookBudgetConfig>>,
    warningThresholdsFlow: Flow<Map<String, Int>> = flowOf(emptyMap()),
    debounceMs: Long = WIDGET_THREADS_DEBOUNCE_MS,
    onRefresh: () -> Unit,
) {
    combine(budgetsFlow, warningThresholdsFlow) { budgets, thresholds ->
        val overallConfigs =
            budgets
                .asSequence()
                .filter {
                    PassbookMonthlyBudgetEntity.canonicalizeScopeKey(it.scopeKey) ==
                        PassbookMonthlyBudgetEntity.SCOPE_OVERALL
                }.map { cfg ->
                    WidgetOverallBudgetConfigSignature(
                        yearMonth = cfg.yearMonth,
                        limitPaise = cfg.limitPaise,
                        rolloverPolicy = cfg.rolloverPolicy.name,
                        rolloverStartYearMonth = cfg.rolloverStartYearMonth,
                        warningThresholdPercent = cfg.warningThresholdPercent,
                    )
                }.sortedBy { it.yearMonth }
                .toList()
        WidgetOverallBudgetSignature(
            overallConfigs = overallConfigs,
            overallWarningThresholdPercent = thresholds[PassbookMonthlyBudgetEntity.SCOPE_OVERALL],
        )
    }.distinctUntilChanged()
        .drop(1)
        .debounce(debounceMs)
        .collect {
            onRefresh()
        }
}

private fun projectAllSpendAnnotations(annotations: Map<String, TransactionAnnotation>): List<CashWalletAnnotationSpendSignature> =
    annotations
        .asSequence()
        .mapNotNull { (txId, annotation) ->
            val personalShare = annotation.personalSharePaise?.takeIf { it > 0L }
            val billedOverride = annotation.billedInrOverridePaise?.takeIf { it > 0L }
            val hasSpendRelevantField =
                annotation.excludedFromSpend ||
                    annotation.excludeFromSpendOverride != null ||
                    personalShare != null ||
                    billedOverride != null
            if (!hasSpendRelevantField) {
                null
            } else {
                CashWalletAnnotationSpendSignature(
                    transactionId = txId,
                    excludedFromSpend = annotation.excludedFromSpend,
                    excludeFromSpendOverride = annotation.excludeFromSpendOverride,
                    personalSharePaise = personalShare,
                    billedInrOverridePaise = billedOverride,
                )
            }
        }.sortedBy { it.transactionId }
        .toList()
