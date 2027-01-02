@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.finance

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.common.CalendarGridMath
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.database.CustomSmsParserRuleRepository
import com.mysmsapp.privatesms.core.database.CustomSmsParserRuleSaveResult
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PassbookPrivacyPreferencesStore
import com.mysmsapp.privatesms.core.database.RecurringCadenceDebitProjection
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ReminderWithSchedules
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultMembershipSnapshot
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.CustomSmsParserRule
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import com.mysmsapp.privatesms.core.model.SmsExtractionDiagnostic
import com.mysmsapp.privatesms.core.model.SpendBreakdownBucket
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.model.TransactionReconciliationStatus
import com.mysmsapp.privatesms.core.model.UncapturedSenderGroup
import com.mysmsapp.privatesms.core.model.UserTransactionOverride
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

enum class PassbookPeriodScopeKind {
    MONTH,
    QUARTER,
    YEAR,
    CUSTOM,
}

/**
 * Active reporting period for the Passbook ledger, analytics, and `ACTIVE_FILTERED` CSV exports.
 *
 * Monthly budget targets and 80%/100% alerts remain strictly scoped to [Month].
 */
sealed interface PassbookPeriodScope {
    val kind: PassbookPeriodScopeKind

    data object Month : PassbookPeriodScope {
        override val kind: PassbookPeriodScopeKind = PassbookPeriodScopeKind.MONTH
    }

    data class Quarter(
        val year: Int,
        val quarter: Int,
    ) : PassbookPeriodScope {
        init {
            require(quarter in 1..4) { "Quarter must be in 1..4, got $quarter" }
        }

        override val kind: PassbookPeriodScopeKind = PassbookPeriodScopeKind.QUARTER
    }

    data class Year(
        val year: Int,
    ) : PassbookPeriodScope {
        override val kind: PassbookPeriodScopeKind = PassbookPeriodScopeKind.YEAR
    }

    data class CustomRange(
        val startDate: LocalDate,
        val endDate: LocalDate,
    ) : PassbookPeriodScope {
        init {
            require(!startDate.isAfter(endDate)) {
                "CustomRange startDate ($startDate) must not be after endDate ($endDate)"
            }
        }

        override val kind: PassbookPeriodScopeKind = PassbookPeriodScopeKind.CUSTOM
    }
}

/**
 * Thread-safe memoization cache carried across [PassbookUiState.copy] calls so unrelated UI state
 * transitions (e.g. toggling balances, selecting a transaction, opening/closing export dialogs)
 * reuse previously computed month metadata, expense categorizations, filtered transaction lists,
 * category totals, and budget summaries without recomputing from scratch.
 *
 * Structural equality is intentionally transparent so [PassbookUiState] data-class equality
 * depends solely on its visible state properties.
 */
data class Passbook30dObligationsSummary(
    val totalObligationsPaise: Long = 0L,
    val totalObligationCount: Int = 0,
    val overdueBillsPaise: Long = 0L,
    val overdueBillCount: Int = 0,
) {
    companion object {
        val EMPTY = Passbook30dObligationsSummary()

        fun fromHorizon(horizon: PassbookHorizonForecast): Passbook30dObligationsSummary =
            Passbook30dObligationsSummary(
                totalObligationsPaise = horizon.totalProjectedBillsPaise,
                totalObligationCount = horizon.billCount,
                overdueBillsPaise = horizon.overdueBillsPaise,
                overdueBillCount = horizon.overdueBillCount,
            )
    }
}

data class PassbookAnalyticsSnapshot(
    val categorySpendBreakdown: List<PassbookCategorySpendBreakdownItem>? = null,
    val topMerchantSpends: List<PassbookTopMerchantSpendItem>? = null,
    val tagSpendBreakdown: List<PassbookTagSpendBreakdownItem>? = null,
    val paymentRailSpendBreakdown: List<PassbookPaymentRailSpendBreakdownItem>? = null,
    val spendTrendComparison: PassbookSpendTrendComparison? = null,
    val recurringBillsSummary: PassbookRecurringBillsSummary? = null,
    val cashflowTrendSummary: PassbookCashflowTrendSummary? = null,
    val forwardCashflowSummary: PassbookForwardCashflowSummary? = null,
    val visibleAccounts30dObligations: Passbook30dObligationsSummary? = null,
    val activityCalendarMonth: PassbookActivityCalendarMonth? = null,
    val budgetSummary: PassbookBudgetSummary? = null,
)

internal data class PassbookCalendarAnalyticsInputKey(
    val cardBillDueByAccountId: Map<String, CardBillDueSummary>,
    val searchQuery: String,
    val directionFilter: PassbookDirectionFilter,
    val reconciliationFilter: PassbookReconciliationFilter = PassbookReconciliationFilter.ALL,
    val selectedCurrencyCode: String?,
    val selectedTag: String?,
    val selectedPaymentRail: PaymentRail? = null,
    val selectedCategoryKey: PassbookCategoryKey?,
    val selectedMerchantKey: String?,
    val selectedTrendYearMonth: YearMonth?,
    val selectedRecurringMerchantKey: String?,
    val minAmountPaise: Long?,
    val maxAmountPaise: Long?,
    val calendarDisplayedYearMonth: YearMonth?,
    val selectedCalendarDate: LocalDate?,
    val today: LocalDate,
)

internal data class PassbookAnalyticsInputKey(
    val isFinanceLocked: Boolean,
    val selectedTab: PassbookTab,
    val summary: MonthlyPassbookSummary,
    val periodScope: PassbookPeriodScope,
    val selectedAccountId: String?,
    val categoryKeyOverrides: Map<String, PassbookCategoryKey>,
    val manualCategories: Map<String, PassbookExpenseCategory>,
    val merchantCategoryRules: Map<String, PassbookCategoryKey>,
    val merchantPatternRules: List<PassbookMerchantPatternRule> = emptyList(),
    val exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions> = emptyMap(),
    val customCategories: List<PassbookCustomCategory>,
    val transactionAnnotations: Map<String, TransactionAnnotation>,
    val refundLinks: List<RefundLink>,
    val financialMonthStartDay: Int,
    val persistedAvailableYearMonths: List<YearMonth>,
    val excludedIncomeSmsIds: Set<String>,
    val recurringCommitmentOverrides: Map<String, PassbookRecurringCommitmentOverride>,
    val recurringCadenceHistory: List<RecurringCadenceDebitProjection> = emptyList(),
    val forecastSettledActivity: List<FinancialTransaction>? = null,
    val forecastRecurringCadenceHistory: List<RecurringCadenceDebitProjection>? = null,
    val manualRecurringTemplates: List<ManualRecurringTemplate> = emptyList(),
    val manualRecurringOccurrences: Map<String, ManualRecurringOccurrenceRecord> = emptyMap(),
    val hiddenAccountIds: Set<String> = emptySet(),
    val cardBillDueByAccountId: Map<String, CardBillDueSummary> = emptyMap(),
    val forecastToday: LocalDate? = null,
    val calendarInputKey: PassbookCalendarAnalyticsInputKey? = null,
    val offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
    val budgetConfigs: List<PassbookBudgetConfig> = emptyList(),
    val filteredDismissedBudgetAlerts: Set<FilteredBudgetAlertDismissalKey> = emptySet(),
    val loadedLedgerWindowBounds: Pair<Long, Long>? = null,
    val manualCashExpenses: List<ManualCashExpense> = emptyList(),
)

@Suppress("LargeClass", "TooManyFunctions")
class PassbookDerivedCache {
    internal data class MonthMetadata(
        val selectedYearMonth: YearMonth?,
        val availableYearMonths: List<YearMonth>,
        val availableMonths: List<String>,
        val selectedMonthIndex: Int,
        val availableQuarters: List<Pair<Int, Int>>,
        val availableYears: List<Int>,
    )

    internal data class PeriodTotalsResult(
        val key: PeriodTotalsKey,
        val netSpendPaise: Long,
        val settledExpenseCount: Int,
        val excludedInternalTransferPaise: Long,
        val excludedMandateCapPaise: Long,
        val spendChartBuckets: List<SpendBreakdownBucket>,
        val totalIncomePaise: Long = 0L,
        val settledIncomeCount: Int = 0,
        val netCashflowPaise: Long = totalIncomePaise - netSpendPaise,
        val foreignCurrencySpendByCode: Map<String, Long> = emptyMap(),
        val convertedForeignCurrencySpendByCode: Map<String, Long> = emptyMap(),
    )

    internal data class PeriodTotalsKey(
        val summary: MonthlyPassbookSummary,
        val periodScope: PassbookPeriodScope,
        val transactionAnnotations: Map<String, TransactionAnnotation> = emptyMap(),
        val refundLinks: List<RefundLink> = emptyList(),
        val financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
        val excludedIncomeSmsIds: Set<String> = emptySet(),
        val offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
        val merchantCategoryRules: Map<String, PassbookCategoryKey> = emptyMap(),
        val merchantPatternRules: List<PassbookMerchantPatternRule> = emptyList(),
        val exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions> = emptyMap(),
    )

    private data class CompiledMerchantRuleIndexKey(
        val merchantCategoryRules: Map<String, PassbookCategoryKey>,
        val merchantPatternRules: List<PassbookMerchantPatternRule>,
        val exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions>,
    )

    private data class CompiledMerchantRuleIndexEntry(
        val key: CompiledMerchantRuleIndexKey,
        val index: CompiledMerchantRuleIndex,
    )

    private data class PreparedMerchantRuleTransactionsEntry(
        val transactions: List<FinancialTransaction>,
        val prepared: PreparedMerchantRuleTransactions,
    )

    private data class SettledLedgerRuleOverlayKey(
        val summary: MonthlyPassbookSummary,
        val transactionAnnotations: Map<String, TransactionAnnotation>,
        val merchantCategoryRules: Map<String, PassbookCategoryKey>,
        val merchantPatternRules: List<PassbookMerchantPatternRule>,
        val exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions>,
    )

    private data class SettledLedgerRuleOverlayResult(
        val key: SettledLedgerRuleOverlayKey,
        val effectiveAnnotations: Map<String, TransactionAnnotation>,
        val displaySettledActivity: List<FinancialTransaction>,
    )

    private data class CategoryCacheEntry(
        val summary: MonthlyPassbookSummary,
        val keyOverrides: Map<String, PassbookCategoryKey>,
        val manualCategories: Map<String, PassbookExpenseCategory>,
        val merchantRules: Map<String, PassbookCategoryKey>,
        val merchantPatternRules: List<PassbookMerchantPatternRule>,
        val customCategories: List<PassbookCustomCategory>,
        val exactRuleActions: Map<String, PassbookMerchantRuleActions> = emptyMap(),
        val customCategoriesById: Map<String, PassbookCustomCategory> =
            customCategories.associateBy { it.id },
        val compiledRuleIndex: CompiledMerchantRuleIndex,
        val categoriesByTxnId: ConcurrentHashMap<String, PassbookResolvedCategory> = ConcurrentHashMap(),
    )

    private data class FilterKey(
        val summary: MonthlyPassbookSummary,
        val periodScope: PassbookPeriodScope,
        val selectedAccountId: String?,
        val searchQuery: String,
        val directionFilter: PassbookDirectionFilter,
        val reconciliationFilter: PassbookReconciliationFilter = PassbookReconciliationFilter.ALL,
        val selectedCurrencyCode: String?,
        val selectedTag: String?,
        val selectedPaymentRail: PaymentRail? = null,
        val selectedCategoryKey: PassbookCategoryKey?,
        val selectedMerchantKey: String?,
        val selectedTrendYearMonth: YearMonth?,
        val selectedRecurringMerchantKey: String?,
        val minAmountPaise: Long?,
        val maxAmountPaise: Long?,
        val categoryKeyOverrides: Map<String, PassbookCategoryKey>,
        val manualCategories: Map<String, PassbookExpenseCategory>,
        val merchantCategoryRules: Map<String, PassbookCategoryKey>,
        val merchantPatternRules: List<PassbookMerchantPatternRule> = emptyList(),
        val exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions> = emptyMap(),
        val customCategories: List<PassbookCustomCategory>,
        val transactionAnnotations: Map<String, TransactionAnnotation>,
        val financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
        val offlineFxRatesForAmountFilter: Map<String, OfflineFxRate> = emptyMap(),
    )

    private data class FilteredResult(
        val key: FilterKey,
        val settled: List<FinancialTransaction>,
        val mandateCaps: List<FinancialTransaction>,
    )

    private data class DateFilteredKey(
        val filterKey: FilterKey,
        val selectedCalendarDate: LocalDate,
    )

    private data class DateFilteredResult(
        val key: DateFilteredKey,
        val settled: List<FinancialTransaction>,
        val mandateCaps: List<FinancialTransaction>,
    )

    private data class CalendarBaseIndexKey(
        val filterKey: FilterKey,
        val cardBillDueByAccountId: Map<String, CardBillDueSummary>,
        val refundLinks: List<RefundLink>,
        val excludedIncomeSmsIds: Set<String>,
        val recurringCommitmentOverrides: Map<String, PassbookRecurringCommitmentOverride>,
        val recurringCadenceHistory: List<RecurringCadenceDebitProjection>,
        val manualRecurringTemplates: List<ManualRecurringTemplate> = emptyList(),
        val processedManualOccurrenceKeys: Set<String> = emptySet(),
        val persistedAvailableYearMonths: List<YearMonth>,
        val offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
    )

    private data class CalendarBaseIndexResult(
        val key: CalendarBaseIndexKey,
        val index: PassbookCalendarBaseIndex,
    )

    private data class CalendarMonthKey(
        val baseIndexKey: CalendarBaseIndexKey,
        val calendarDisplayedYearMonth: YearMonth?,
        val selectedCalendarDate: LocalDate?,
        val today: LocalDate,
        val firstDayOfWeek: DayOfWeek,
    )

    private data class CalendarMonthResult(
        val key: CalendarMonthKey,
        val month: PassbookActivityCalendarMonth,
    )

    internal data class CategoryTotalsKey(
        val summary: MonthlyPassbookSummary,
        val periodScope: PassbookPeriodScope,
        val selectedAccountId: String?,
        val categoryKeyOverrides: Map<String, PassbookCategoryKey>,
        val manualCategories: Map<String, PassbookExpenseCategory>,
        val merchantCategoryRules: Map<String, PassbookCategoryKey>,
        val merchantPatternRules: List<PassbookMerchantPatternRule> = emptyList(),
        val exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions> = emptyMap(),
        val customCategories: List<PassbookCustomCategory>,
        val transactionAnnotations: Map<String, TransactionAnnotation> = emptyMap(),
        val refundLinks: List<RefundLink> = emptyList(),
        val financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
        val periodBounds: Pair<Long, Long>? = null,
        val offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
        val loadedLedgerWindowBounds: Pair<Long, Long>? = null,
    )

    private data class CategoryTotalsResult(
        val key: CategoryTotalsKey,
        val totalsByKey: Map<PassbookCategoryKey, Long>,
        val totalsBuiltIn: Map<PassbookExpenseCategory, Long>,
        val breakdown: List<PassbookCategorySpendBreakdownItem>,
        val totalSpendPaise: Long,
    )

    private data class BudgetSummaryKey(
        val summary: MonthlyPassbookSummary,
        val periodScope: PassbookPeriodScope,
        val selectedAccountId: String?,
        val categoryKeyOverrides: Map<String, PassbookCategoryKey>,
        val manualCategories: Map<String, PassbookExpenseCategory>,
        val merchantCategoryRules: Map<String, PassbookCategoryKey>,
        val merchantPatternRules: List<PassbookMerchantPatternRule> = emptyList(),
        val exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions> = emptyMap(),
        val customCategories: List<PassbookCustomCategory>,
        val budgetConfigs: List<PassbookBudgetConfig>,
        val budgetWarningThresholdsByScope: Map<String, Int> = emptyMap(),
        val filteredDismissedBudgetAlerts: Set<FilteredBudgetAlertDismissalKey> = emptySet(),
        val transactionAnnotations: Map<String, TransactionAnnotation> = emptyMap(),
        val refundLinks: List<RefundLink> = emptyList(),
        val financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
        val hiddenAccountIds: Set<String> = emptySet(),
        val loadedLedgerWindowBounds: Pair<Long, Long>? = null,
        val offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
        val currentCalendarDay: LocalDate = LocalDate.now(ZoneId.of("Asia/Kolkata")),
    )

    private data class BudgetSummaryResult(
        val key: BudgetSummaryKey,
        val budgetSummary: PassbookBudgetSummary,
    )

    private data class HistoricalBudgetSpendKey(
        val summary: MonthlyPassbookSummary,
        val periodScope: PassbookPeriodScope,
        val selectedAccountId: String?,
        val categoryKeyOverrides: Map<String, PassbookCategoryKey>,
        val manualCategories: Map<String, PassbookExpenseCategory>,
        val manualCashExpenses: List<ManualCashExpense>,
        val merchantCategoryRules: Map<String, PassbookCategoryKey>,
        val merchantPatternRules: List<PassbookMerchantPatternRule> = emptyList(),
        val exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions>,
        val customCategories: List<PassbookCustomCategory>,
        val transactionAnnotations: Map<String, TransactionAnnotation>,
        val refundLinks: List<RefundLink>,
        val financialMonthStartDay: Int,
        val selectedYearMonth: YearMonth?,
        val hiddenAccountIds: Set<String>,
        val loadedLedgerWindowBounds: Pair<Long, Long>?,
        val offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
    )

    private data class HistoricalBudgetSpendResult(
        val key: HistoricalBudgetSpendKey,
        val history: RolloverHistoryResult,
    )

    internal data class SpendAnalyticsKey(
        val summary: MonthlyPassbookSummary,
        val periodScope: PassbookPeriodScope,
        val selectedAccountId: String?,
        val transactionAnnotations: Map<String, TransactionAnnotation> = emptyMap(),
        val refundLinks: List<RefundLink> = emptyList(),
        val financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
        val selectedYearMonth: YearMonth? = null,
        val periodBounds: Pair<Long, Long>? = null,
        val offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
        val merchantCategoryRules: Map<String, PassbookCategoryKey> = emptyMap(),
        val merchantPatternRules: List<PassbookMerchantPatternRule> = emptyList(),
        val exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions> = emptyMap(),
        val loadedLedgerWindowBounds: Pair<Long, Long>? = null,
    )

    internal data class CashflowTrendKey(
        val spendKey: SpendAnalyticsKey,
        val excludedIncomeSmsIds: Set<String> = emptySet(),
    )

    internal data class ForwardCashflowKey(
        val summary: MonthlyPassbookSummary,
        val selectedAccountId: String?,
        val hiddenAccountIds: Set<String>,
        val cardBillDueByAccountId: Map<String, CardBillDueSummary>,
        val today: LocalDate,
        val excludedIncomeSmsIds: Set<String>,
        val categoryKeyOverrides: Map<String, PassbookCategoryKey>,
        val manualCategories: Map<String, PassbookExpenseCategory>,
        val merchantCategoryRules: Map<String, PassbookCategoryKey>,
        val merchantPatternRules: List<PassbookMerchantPatternRule> = emptyList(),
        val exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions> = emptyMap(),
        val customCategories: List<PassbookCustomCategory>,
        val transactionAnnotations: Map<String, TransactionAnnotation>,
        val refundLinks: List<RefundLink>,
        val recurringCommitmentOverrides: Map<String, PassbookRecurringCommitmentOverride>,
        val recurringCadenceHistory: List<RecurringCadenceDebitProjection>,
        val forecastSettledActivity: List<FinancialTransaction>? = null,
        val manualRecurringTemplates: List<ManualRecurringTemplate> = emptyList(),
        val processedManualOccurrenceKeys: Set<String> = emptySet(),
        val financialMonthStartDay: Int,
        val offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
    )

    internal data class RecurringBillsKey(
        val categoryKey: CategoryTotalsKey,
        val recurringCommitmentOverrides: Map<String, PassbookRecurringCommitmentOverride> = emptyMap(),
        val recurringCadenceHistory: List<RecurringCadenceDebitProjection> = emptyList(),
        val manualRecurringTemplates: List<ManualRecurringTemplate> = emptyList(),
        val processedManualOccurrenceKeys: Set<String> = emptySet(),
    )

    private data class TopMerchantSpendsResult(
        val key: SpendAnalyticsKey,
        val items: List<PassbookTopMerchantSpendItem>,
    )

    private data class TagSpendBreakdownResult(
        val key: SpendAnalyticsKey,
        val items: List<PassbookTagSpendBreakdownItem>,
    )

    private data class PaymentRailSpendBreakdownResult(
        val key: SpendAnalyticsKey,
        val items: List<PassbookPaymentRailSpendBreakdownItem>,
    )

    private data class SpendTrendResult(
        val key: SpendAnalyticsKey,
        val comparison: PassbookSpendTrendComparison,
    )

    private data class CashflowTrendResult(
        val key: CashflowTrendKey,
        val summary: PassbookCashflowTrendSummary,
    )

    private data class ForwardCashflowResult(
        val key: ForwardCashflowKey,
        val summary: PassbookForwardCashflowSummary,
    )

    private data class VisibleAccounts30dObligationsResult(
        val key: ForwardCashflowKey,
        val obligations: Passbook30dObligationsSummary,
    )

    private data class LiquidBalanceSummaryKey(
        val isFinanceLocked: Boolean,
        val accounts: List<FinancialAccountRef>,
        val hiddenAccountIds: Set<String>,
        val cardBillDueByAccountId: Map<String, CardBillDueSummary>,
    )

    private data class LiquidBalanceSummaryResult(
        val key: LiquidBalanceSummaryKey,
        val summary: PassbookLiquidBalanceSummary,
    )

    private data class NetWorthSummaryKey(
        val isFinanceLocked: Boolean,
        val accounts: List<FinancialAccountRef>,
        val hiddenAccountIds: Set<String>,
        val cardBillDueByAccountId: Map<String, CardBillDueSummary>,
        val manualAccounts: List<PassbookManualAccount>,
    )

    private data class NetWorthSummaryResult(
        val key: NetWorthSummaryKey,
        val summary: PassbookNetWorthSummary,
    )

    private data class LiquidPositionSummaryKey(
        val isFinanceLocked: Boolean,
        val accounts: List<FinancialAccountRef>,
        val hiddenAccountIds: Set<String>,
        val cardBillDueByAccountId: Map<String, CardBillDueSummary>,
        val upcoming30dObligations: Passbook30dObligationsSummary,
    )

    private data class LiquidPositionSummaryResult(
        val key: LiquidPositionSummaryKey,
        val summary: PassbookLiquidPositionSummary,
    )

    private data class RecurringBillsResult(
        val key: RecurringBillsKey,
        val summary: PassbookRecurringBillsSummary,
    )

    private class ExcludedIncomeSmsIdsEntry(
        val messages: List<PassbookSmsRecord>,
        val smsIds: Set<String>,
    )

    private class RefundDisplayInfoEntry(
        val summary: MonthlyPassbookSummary,
        val excludedIncomeSmsIds: Set<String>,
        val refundLinks: List<RefundLink>,
        val transactionAnnotations: Map<String, TransactionAnnotation>,
        val displayInfoByTxnId: Map<String, TransactionRefundDisplayInfo>,
    )

    private class AvailableCurrencyCodesEntry(
        val summary: MonthlyPassbookSummary,
        val currencyCodes: List<String>,
    )

    private class AvailablePaymentRailsEntry(
        val summary: MonthlyPassbookSummary,
        val paymentRails: List<PaymentRail>,
    )

    private class AvailableTagsEntry(
        val summary: MonthlyPassbookSummary?,
        val transactionAnnotations: Map<String, TransactionAnnotation>,
        val merchantPatternRules: List<PassbookMerchantPatternRule>,
        val exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions>,
        val tags: List<String>,
    )

    private class ManualCashCategoriesEntry(
        val manualCashExpenses: List<ManualCashExpense>,
        val categories: Map<String, PassbookExpenseCategory>,
    )

    private class EffectiveCategoryKeyOverridesEntry(
        val categoryKeyOverrides: Map<String, PassbookCategoryKey>,
        val categoryOverrides: Map<String, PassbookExpenseCategory>,
        val effectiveOverrides: Map<String, PassbookCategoryKey>,
    )

    @Suppress("LongParameterList")
    private class SavingsGoalProgressesEntry(
        val savingsGoals: List<PassbookSavingsGoal>,
        val savingsGoalContributions: List<PassbookSavingsGoalContribution>,
        val savingsGoalLinks: List<PassbookSavingsGoalLink>,
        val smsAccounts: List<FinancialAccountRef>,
        val manualAccounts: List<PassbookManualAccount>,
        val transactions: List<FinancialTransaction>,
        val transactionAnnotations: Map<String, TransactionAnnotation>,
        val accountNicknames: Map<String, String>,
        val referenceTimeMillis: Long,
        val zoneId: ZoneId,
        val progresses: List<PassbookSavingsGoalProgress>,
    ) {
        fun matches(
            state: PassbookUiState,
            zoneId: ZoneId,
        ): Boolean =
            savingsGoals === state.savingsGoals &&
                savingsGoalContributions === state.savingsGoalContributions &&
                savingsGoalLinks === state.savingsGoalLinks &&
                smsAccounts === state.summary.accounts &&
                manualAccounts === state.manualAccounts &&
                transactions === state.summary.allTransactions &&
                transactionAnnotations === state.transactionAnnotations &&
                accountNicknames === state.accountNicknames &&
                referenceTimeMillis == state.referenceTimeMillis &&
                this.zoneId == zoneId
    }

    private class IouLedgerSummaryEntry(
        val iouEntries: List<PassbookIouEntry>,
        val iouSettlementLinks: List<PassbookIouSettlementLink>,
        val summary: PassbookIouLedgerSummary,
    )

    private class SortedActivityEntry(
        val base: List<FinancialTransaction>,
        val sortOrder: PassbookActivitySortOrder,
        val transactionAnnotations: Map<String, TransactionAnnotation>,
        val offlineFxRates: Map<String, OfflineFxRate>,
        val sorted: List<FinancialTransaction>,
    )

    private class MergedSortedActivityEntry(
        val settledBase: List<FinancialTransaction>,
        val mandateCapsBase: List<FinancialTransaction>,
        val sortOrder: PassbookActivitySortOrder,
        val transactionAnnotations: Map<String, TransactionAnnotation>,
        val offlineFxRates: Map<String, OfflineFxRate>,
        val sorted: List<FinancialTransaction>,
    )

    internal val monthMetadataComputeCount = AtomicInteger(0)
    internal val categoryCacheRebuildCount = AtomicInteger(0)
    internal val filteredResultComputeCount = AtomicInteger(0)
    internal val budgetSummaryComputeCount = AtomicInteger(0)
    internal val historicalBudgetSpendComputeCount = AtomicInteger(0)
    internal val categoryTotalsComputeCount = AtomicInteger(0)
    internal val topMerchantSpendsComputeCount = AtomicInteger(0)
    internal val tagSpendBreakdownComputeCount = AtomicInteger(0)
    internal val paymentRailSpendBreakdownComputeCount = AtomicInteger(0)
    internal val spendTrendComparisonComputeCount = AtomicInteger(0)
    internal val cashflowTrendSummaryComputeCount = AtomicInteger(0)
    internal val forwardCashflowSummaryComputeCount = AtomicInteger(0)
    internal val visibleAccounts30dObligationsComputeCount = AtomicInteger(0)
    internal val liquidBalanceSummaryComputeCount = AtomicInteger(0)
    internal val netWorthSummaryComputeCount = AtomicInteger(0)
    internal val liquidPositionSummaryComputeCount = AtomicInteger(0)
    internal val recurringBillsSummaryComputeCount = AtomicInteger(0)
    internal val excludedIncomeSmsIdsComputeCount = AtomicInteger(0)
    internal val refundDisplayInfoComputeCount = AtomicInteger(0)
    internal val availableCurrencyCodesComputeCount = AtomicInteger(0)
    internal val availablePaymentRailsComputeCount = AtomicInteger(0)
    internal val availableTagsComputeCount = AtomicInteger(0)
    internal val manualCashCategoriesComputeCount = AtomicInteger(0)
    internal val effectiveCategoryKeyOverridesComputeCount = AtomicInteger(0)
    internal val savingsGoalProgressesComputeCount = AtomicInteger(0)
    internal val iouLedgerSummaryComputeCount = AtomicInteger(0)
    internal val dateFilteredResultComputeCount = AtomicInteger(0)
    internal val dateFilteredResultCacheHitCount = AtomicInteger(0)
    internal val sortedActivityComputeCount = AtomicInteger(0)
    internal val calendarBaseIndexComputeCount = AtomicInteger(0)
    internal val calendarBaseIndexCacheHitCount = AtomicInteger(0)
    internal val calendarMonthProjectionComputeCount = AtomicInteger(0)
    internal val calendarMonthProjectionCacheHitCount = AtomicInteger(0)
    internal val compiledRuleIndexComputeCount = AtomicInteger(0)
    internal val preparedMerchantRuleTransactionsComputeCount = AtomicInteger(0)
    internal val settledLedgerRuleOverlayComputeCount = AtomicInteger(0)
    internal val filterOverlayResolveCount = AtomicInteger(0)

    @Volatile
    private var cachedCompiledRuleIndex: CompiledMerchantRuleIndexEntry? = null

    @Volatile
    private var cachedPreparedMerchantRuleTransactions: PreparedMerchantRuleTransactionsEntry? = null

    @Volatile
    private var cachedSettledLedgerRuleOverlay: SettledLedgerRuleOverlayResult? = null

    @Volatile
    private var cachedMonthSummary: MonthlyPassbookSummary? = null

    @Volatile
    private var cachedPersistedAvailableYearMonths: List<YearMonth> = emptyList()

    @Volatile
    private var cachedFinancialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY

    @Volatile
    private var cachedMonthMetadata: MonthMetadata? = null

    @Volatile
    private var cachedPeriodTotals: PeriodTotalsResult? = null

    @Volatile
    private var cachedCategoryEntry: CategoryCacheEntry? = null

    @Volatile
    private var cachedFilteredResult: FilteredResult? = null

    @Volatile
    private var cachedDateFilteredResult: DateFilteredResult? = null

    @Volatile
    private var cachedSortedSettledActivity: SortedActivityEntry? = null

    @Volatile
    private var cachedSortedMandateCaps: SortedActivityEntry? = null

    @Volatile
    private var cachedSortedVisibleActivity: MergedSortedActivityEntry? = null

    @Volatile
    private var cachedCalendarBaseIndex: CalendarBaseIndexResult? = null

    @Volatile
    private var cachedCalendarMonth: CalendarMonthResult? = null

    @Volatile
    private var cachedCategoryTotals: CategoryTotalsResult? = null

    @Volatile
    private var cachedBudgetSummary: BudgetSummaryResult? = null

    @Volatile
    private var cachedHistoricalBudgetSpend: HistoricalBudgetSpendResult? = null

    @Volatile
    private var cachedTopMerchantSpends: TopMerchantSpendsResult? = null

    @Volatile
    private var cachedTagSpendBreakdown: TagSpendBreakdownResult? = null

    @Volatile
    private var cachedPaymentRailSpendBreakdown: PaymentRailSpendBreakdownResult? = null

    @Volatile
    private var cachedSpendTrendComparison: SpendTrendResult? = null

    @Volatile
    private var cachedCashflowTrendSummary: CashflowTrendResult? = null

    @Volatile
    private var cachedForwardCashflowSummary: ForwardCashflowResult? = null

    @Volatile
    private var cachedVisibleAccounts30dObligations: VisibleAccounts30dObligationsResult? = null

    @Volatile
    private var cachedLiquidBalanceSummary: LiquidBalanceSummaryResult? = null

    @Volatile
    private var cachedNetWorthSummary: NetWorthSummaryResult? = null

    @Volatile
    private var cachedLiquidPositionSummary: LiquidPositionSummaryResult? = null

    @Volatile
    private var cachedRecurringBillsSummary: RecurringBillsResult? = null

    @Volatile
    private var cachedExcludedIncomeSmsIds: ExcludedIncomeSmsIdsEntry? = null

    @Volatile
    private var cachedRefundDisplayInfo: RefundDisplayInfoEntry? = null

    @Volatile
    private var cachedAvailableCurrencyCodes: AvailableCurrencyCodesEntry? = null

    @Volatile
    private var cachedAvailablePaymentRails: AvailablePaymentRailsEntry? = null

    @Volatile
    private var cachedAvailableTags: AvailableTagsEntry? = null

    @Volatile
    private var cachedManualCashCategories: ManualCashCategoriesEntry? = null

    @Volatile
    private var cachedEffectiveCategoryKeyOverrides: EffectiveCategoryKeyOverridesEntry? = null

    @Volatile
    private var cachedSavingsGoalProgresses: SavingsGoalProgressesEntry? = null

    @Volatile
    private var cachedIouLedgerSummary: IouLedgerSummaryEntry? = null

    internal fun excludedIncomeSmsIds(messages: List<PassbookSmsRecord>): Set<String> {
        if (messages.isEmpty()) return emptySet()
        cachedExcludedIncomeSmsIds?.takeIf { it.messages === messages }?.let { return it.smsIds }
        excludedIncomeSmsIdsComputeCount.incrementAndGet()
        val computed = extractExcludedIncomeSmsIds(messages)
        cachedExcludedIncomeSmsIds = ExcludedIncomeSmsIdsEntry(messages = messages, smsIds = computed)
        return computed
    }

    internal fun excludedIncomeSmsIds(state: PassbookUiState): Set<String> {
        val fromMessages = excludedIncomeSmsIds(state.messages)
        val persisted = state.persistedExcludedIncomeSmsIds
        return when {
            persisted.isEmpty() -> fromMessages
            fromMessages.isEmpty() -> persisted
            else -> persisted + fromMessages
        }
    }

    internal fun refundDisplayInfoByTxnId(state: PassbookUiState): Map<String, TransactionRefundDisplayInfo> {
        if (state.summary.allTransactions.isEmpty()) return emptyMap()
        val excludedSmsIds = excludedIncomeSmsIds(state)
        cachedRefundDisplayInfo
            ?.takeIf {
                it.summary === state.summary &&
                    it.excludedIncomeSmsIds == excludedSmsIds &&
                    it.refundLinks === state.refundLinks &&
                    it.transactionAnnotations === state.transactionAnnotations
            }?.let { return it.displayInfoByTxnId }
        refundDisplayInfoComputeCount.incrementAndGet()
        val computed =
            PassbookRefundMatchRanker.buildDisplayInfoMap(
                transactions = state.summary.allTransactions,
                refundLinks = state.refundLinks,
                annotations = state.transactionAnnotations,
                excludedIncomeSmsIds = excludedSmsIds,
            )
        cachedRefundDisplayInfo =
            RefundDisplayInfoEntry(
                summary = state.summary,
                excludedIncomeSmsIds = excludedSmsIds,
                refundLinks = state.refundLinks,
                transactionAnnotations = state.transactionAnnotations,
                displayInfoByTxnId = computed,
            )
        return computed
    }

    internal fun availableCurrencyCodes(summary: MonthlyPassbookSummary): List<String> {
        cachedAvailableCurrencyCodes?.takeIf { it.summary === summary }?.let { return it.currencyCodes }
        availableCurrencyCodesComputeCount.incrementAndGet()
        val codes =
            summary.settledActivity
                .asSequence()
                .map { it.currencyCode.uppercase(Locale.ROOT) }
                .distinct()
                .toList()
        val computed =
            if (codes.size <= 1) {
                codes
            } else {
                val hasInr = FinancialTransaction.DEFAULT_CURRENCY_CODE in codes
                val others = codes.filterNot { it == FinancialTransaction.DEFAULT_CURRENCY_CODE }.sorted()
                if (hasInr) listOf(FinancialTransaction.DEFAULT_CURRENCY_CODE) + others else others
            }
        cachedAvailableCurrencyCodes = AvailableCurrencyCodesEntry(summary = summary, currencyCodes = computed)
        return computed
    }

    internal fun availablePaymentRails(summary: MonthlyPassbookSummary): List<PaymentRail> {
        cachedAvailablePaymentRails?.takeIf { it.summary === summary }?.let { return it.paymentRails }
        availablePaymentRailsComputeCount.incrementAndGet()
        val present = HashSet<PaymentRail>()
        for (txn in summary.settledActivity) {
            present.add(txn.paymentRail)
        }
        val computed = PaymentRail.entries.filter { it in present }
        cachedAvailablePaymentRails = AvailablePaymentRailsEntry(summary = summary, paymentRails = computed)
        return computed
    }

    internal fun availableTags(transactionAnnotations: Map<String, TransactionAnnotation>): List<String> =
        availableTags(
            summary = null,
            transactionAnnotations = transactionAnnotations,
            merchantCategoryRules = emptyMap(),
            merchantPatternRules = emptyList(),
            exactMerchantRuleActions = emptyMap(),
        )

    internal fun availableTags(state: PassbookUiState): List<String> =
        availableTags(
            summary = state.summary,
            transactionAnnotations = state.transactionAnnotations,
            merchantCategoryRules = state.merchantCategoryRules,
            merchantPatternRules = state.merchantPatternRules,
            exactMerchantRuleActions = state.exactMerchantRuleActions,
        )

    @Suppress("LongMethod", "CyclomaticComplexMethod", "NestedBlockDepth")
    private fun availableTags(
        summary: MonthlyPassbookSummary?,
        transactionAnnotations: Map<String, TransactionAnnotation>,
        merchantCategoryRules: Map<String, PassbookCategoryKey>,
        merchantPatternRules: List<PassbookMerchantPatternRule>,
        exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions>,
    ): List<String> {
        val hasRuleTags =
            exactMerchantRuleActions.values.any { it.tagsToAdd.isNotEmpty() } ||
                merchantPatternRules.any { it.tagsToAdd.isNotEmpty() }
        if (transactionAnnotations.isEmpty() && !hasRuleTags) return emptyList()
        cachedAvailableTags
            ?.takeIf {
                it.summary === summary &&
                    it.transactionAnnotations === transactionAnnotations &&
                    it.merchantPatternRules == merchantPatternRules &&
                    it.exactMerchantRuleActions == exactMerchantRuleActions
            }?.let { return it.tags }
        availableTagsComputeCount.incrementAndGet()
        val countsByKey = LinkedHashMap<String, Int>()
        val labelByKey = LinkedHashMap<String, String>()
        val processedTxnIds = HashSet<String>()
        if (summary != null && hasRuleTags) {
            val ruleIndex =
                compiledMerchantRuleIndex(
                    merchantCategoryRules = merchantCategoryRules,
                    merchantPatternRules = merchantPatternRules,
                    exactMerchantRuleActions = exactMerchantRuleActions,
                )
            summary.allTransactions.forEach { txn ->
                processedTxnIds.add(txn.id)
                val effectiveTags =
                    resolveEffectiveTransactionOverlay(
                        transaction = txn,
                        annotation = transactionAnnotations[txn.id],
                        compiledRuleIndex = ruleIndex,
                    ).effectiveTags
                val seen = HashSet<String>(effectiveTags.size)
                effectiveTags.forEach { rawTag ->
                    val trimmed = rawTag.trim()
                    if (trimmed.isEmpty()) return@forEach
                    val key = trimmed.lowercase(Locale.ROOT)
                    if (!seen.add(key)) return@forEach
                    countsByKey[key] = (countsByKey[key] ?: 0) + 1
                    labelByKey.putIfAbsent(key, trimmed)
                }
            }
        }
        transactionAnnotations.forEach { (txnId, annotation) ->
            if (txnId in processedTxnIds) return@forEach
            val seenInAnnotation = HashSet<String>(annotation.tags.size)
            annotation.tags.forEach { rawTag ->
                val trimmed = rawTag.trim()
                if (trimmed.isEmpty()) return@forEach
                val key = trimmed.lowercase(Locale.ROOT)
                if (!seenInAnnotation.add(key)) return@forEach
                countsByKey[key] = (countsByKey[key] ?: 0) + 1
                labelByKey.putIfAbsent(key, trimmed)
            }
        }
        val computed =
            countsByKey.entries
                .sortedWith(
                    compareByDescending<Map.Entry<String, Int>> { it.value }
                        .thenBy { labelByKey[it.key].orEmpty().lowercase(Locale.ROOT) },
                ).mapNotNull { labelByKey[it.key] }
        cachedAvailableTags =
            AvailableTagsEntry(
                summary = summary,
                transactionAnnotations = transactionAnnotations,
                merchantPatternRules = merchantPatternRules,
                exactMerchantRuleActions = exactMerchantRuleActions,
                tags = computed,
            )
        return computed
    }

    internal fun manualCashCategories(manualCashExpenses: List<ManualCashExpense>): Map<String, PassbookExpenseCategory> {
        if (manualCashExpenses.isEmpty()) return emptyMap()
        cachedManualCashCategories
            ?.takeIf { it.manualCashExpenses === manualCashExpenses }
            ?.let { return it.categories }
        manualCashCategoriesComputeCount.incrementAndGet()
        val computed = manualCashExpenses.mapNotNull { exp -> exp.category?.let { exp.id to it } }.toMap()
        cachedManualCashCategories =
            ManualCashCategoriesEntry(manualCashExpenses = manualCashExpenses, categories = computed)
        return computed
    }

    internal fun effectiveCategoryKeyOverrides(
        categoryKeyOverrides: Map<String, PassbookCategoryKey>,
        categoryOverrides: Map<String, PassbookExpenseCategory>,
    ): Map<String, PassbookCategoryKey> {
        if (categoryKeyOverrides.isNotEmpty() || categoryOverrides.isEmpty()) {
            return categoryKeyOverrides
        }
        cachedEffectiveCategoryKeyOverrides
            ?.takeIf {
                it.categoryKeyOverrides === categoryKeyOverrides &&
                    it.categoryOverrides === categoryOverrides
            }?.let { return it.effectiveOverrides }
        effectiveCategoryKeyOverridesComputeCount.incrementAndGet()
        val computed = categoryOverrides.mapValues { (_, cat) -> PassbookCategoryKey.of(cat) }
        cachedEffectiveCategoryKeyOverrides =
            EffectiveCategoryKeyOverridesEntry(
                categoryKeyOverrides = categoryKeyOverrides,
                categoryOverrides = categoryOverrides,
                effectiveOverrides = computed,
            )
        return computed
    }

    internal fun savingsGoalProgresses(state: PassbookUiState): List<PassbookSavingsGoalProgress> {
        if (state.isFinanceLocked || state.savingsGoals.isEmpty()) return emptyList()
        val zoneId = ZoneId.systemDefault()
        cachedSavingsGoalProgresses
            ?.takeIf { it.matches(state = state, zoneId = zoneId) }
            ?.let { return it.progresses }
        savingsGoalProgressesComputeCount.incrementAndGet()
        val computed =
            PassbookSavingsGoalCalculator.evaluateAll(
                goals = state.savingsGoals,
                contributions = state.savingsGoalContributions,
                referenceTimeMillis = state.referenceTimeMillis,
                zoneId = zoneId,
                links = state.savingsGoalLinks,
                smsAccounts = state.summary.accounts,
                manualAccounts = state.manualAccounts,
                transactions = state.summary.allTransactions,
                transactionAnnotations = state.transactionAnnotations,
                accountNicknames = state.accountNicknames,
            )
        cachedSavingsGoalProgresses =
            SavingsGoalProgressesEntry(
                savingsGoals = state.savingsGoals,
                savingsGoalContributions = state.savingsGoalContributions,
                savingsGoalLinks = state.savingsGoalLinks,
                smsAccounts = state.summary.accounts,
                manualAccounts = state.manualAccounts,
                transactions = state.summary.allTransactions,
                transactionAnnotations = state.transactionAnnotations,
                accountNicknames = state.accountNicknames,
                referenceTimeMillis = state.referenceTimeMillis,
                zoneId = zoneId,
                progresses = computed,
            )
        return computed
    }

    internal fun iouLedgerSummary(state: PassbookUiState): PassbookIouLedgerSummary {
        if (state.isFinanceLocked || state.iouEntries.isEmpty()) return PassbookIouLedgerSummary.EMPTY
        cachedIouLedgerSummary
            ?.takeIf {
                it.iouEntries === state.iouEntries &&
                    it.iouSettlementLinks === state.iouSettlementLinks
            }?.let { return it.summary }
        iouLedgerSummaryComputeCount.incrementAndGet()
        val computed =
            PassbookIouCalculator.evaluateLedger(
                entries = state.iouEntries,
                settlementLinks = state.iouSettlementLinks,
            )
        cachedIouLedgerSummary =
            IouLedgerSummaryEntry(
                iouEntries = state.iouEntries,
                iouSettlementLinks = state.iouSettlementLinks,
                summary = computed,
            )
        return computed
    }

    @Suppress("LongMethod")
    internal fun monthMetadata(
        summary: MonthlyPassbookSummary,
        persistedAvailableYearMonths: List<YearMonth> = emptyList(),
        financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
    ): MonthMetadata {
        val normalizedStartDay = SmsDateFormatter.normalizeFinancialMonthStartDay(financialMonthStartDay)
        if (cachedMonthSummary === summary &&
            cachedPersistedAvailableYearMonths == persistedAvailableYearMonths &&
            cachedFinancialMonthStartDay == normalizedStartDay
        ) {
            cachedMonthMetadata?.let { return it }
        }
        monthMetadataComputeCount.incrementAndGet()
        val selectedYearMonth =
            summary.monthLabel
                .takeIf { it.isNotBlank() }
                ?.let(PassbookDateFormatters::parseMonthYearOrNull)
        val summaryYearMonths =
            summary.allTransactions
                .asSequence()
                .map { SmsDateFormatter.financialCycleYearMonthOf(it.occurredAtEpochMillis, normalizedStartDay) }
        val availableYearMonths =
            (persistedAvailableYearMonths.asSequence() + summaryYearMonths)
                .distinct()
                .sorted()
                .toList()
        val availableMonths =
            availableYearMonths.map { ym ->
                PassbookDateFormatters.formatMonthYear(
                    SmsDateFormatter.financialCycleEpochBounds(ym, normalizedStartDay).first,
                )
            }
        val selectedMonthIndex =
            if (selectedYearMonth == null) -1 else availableYearMonths.indexOf(selectedYearMonth)
        val calendarYearMonths =
            if (normalizedStartDay == SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY) {
                availableYearMonths
            } else {
                (
                    persistedAvailableYearMonths.asSequence() +
                        summary.allTransactions.asSequence().map { SmsDateFormatter.yearMonthOf(it.occurredAtEpochMillis) }
                ).distinct().sorted().toList()
            }
        val availableQuarters =
            calendarYearMonths
                .map { ym -> ym.year to PassbookDateFormatters.quarterOf(ym) }
                .distinct()
                .sortedWith(compareBy<Pair<Int, Int>>({ it.first }, { it.second }))
        val availableYears =
            calendarYearMonths
                .map { it.year }
                .distinct()
                .sorted()
        return MonthMetadata(
            selectedYearMonth = selectedYearMonth,
            availableYearMonths = availableYearMonths,
            availableMonths = availableMonths,
            selectedMonthIndex = selectedMonthIndex,
            availableQuarters = availableQuarters,
            availableYears = availableYears,
        ).also { computed ->
            cachedMonthMetadata = computed
            cachedMonthSummary = summary
            cachedPersistedAvailableYearMonths = persistedAvailableYearMonths
            cachedFinancialMonthStartDay = normalizedStartDay
        }
    }

    internal fun activePeriodBounds(state: PassbookUiState): Pair<Long, Long>? {
        val meta = monthMetadata(state.summary, state.persistedAvailableYearMonths, state.financialMonthStartDay)
        val activeMonth = meta.selectedYearMonth?.takeIf { meta.selectedMonthIndex >= 0 }
        return periodEpochBounds(state.periodScope, activeMonth, state.financialMonthStartDay)
    }

    @Suppress("CyclomaticComplexMethod", "LongMethod")
    internal fun periodTotals(state: PassbookUiState): PeriodTotalsResult {
        val normalizedStartDay = SmsDateFormatter.normalizeFinancialMonthStartDay(state.financialMonthStartDay)
        val excludedIncomeSmsIds = excludedIncomeSmsIds(state)
        val key =
            PeriodTotalsKey(
                summary = state.summary,
                periodScope = state.periodScope,
                transactionAnnotations = state.transactionAnnotations,
                refundLinks = state.refundLinks,
                financialMonthStartDay = normalizedStartDay,
                excludedIncomeSmsIds = excludedIncomeSmsIds,
                offlineFxRates = state.offlineFxRates,
                merchantCategoryRules = state.merchantCategoryRules,
                merchantPatternRules = state.merchantPatternRules,
                exactMerchantRuleActions = state.exactMerchantRuleActions,
            )
        cachedPeriodTotals?.takeIf { it.key == key }?.let { return it }
        val refundTotalsByDebitId = PassbookRefundMatchRanker.linkedRefundTotalsByDebitId(state.refundLinks)
        val linkedRefundCreditIds = PassbookRefundMatchRanker.linkedRefundCreditIds(state.refundLinks)
        val hasSpendModifyingAnnotations =
            state.transactionAnnotations.values.any {
                it.excludedFromSpend || it.personalSharePaise != null || it.billedInrOverridePaise != null
            }
        val hasSpendExcludingRules =
            state.exactMerchantRuleActions.values.any { it.excludeFromSpend } ||
                state.merchantPatternRules.any { it.excludeFromSpend }
        val hasRefundLinks = refundTotalsByDebitId.isNotEmpty()
        val hasOfflineFxRates = state.offlineFxRates.isNotEmpty()
        val isCalendarMonthScope =
            state.periodScope is PassbookPeriodScope.Month &&
                normalizedStartDay == SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY
        val hasLocalSpendModifiers =
            hasSpendModifyingAnnotations || hasSpendExcludingRules || hasRefundLinks || hasOfflineFxRates
        if (isCalendarMonthScope && !hasLocalSpendModifiers) {
            return computeUnmodifiedMonthPeriodTotals(
                key = key,
                summary = state.summary,
                bounds = activePeriodBounds(state),
                excludedIncomeSmsIds = excludedIncomeSmsIds,
                linkedRefundCreditIds = linkedRefundCreditIds,
            ).also { cachedPeriodTotals = it }
        }
        val ruleIndex =
            if (hasSpendExcludingRules) {
                compiledMerchantRuleIndex(
                    merchantCategoryRules = state.merchantCategoryRules,
                    merchantPatternRules = state.merchantPatternRules,
                    exactMerchantRuleActions = state.exactMerchantRuleActions,
                )
            } else {
                CompiledMerchantRuleIndex.EMPTY
            }
        val bounds = activePeriodBounds(state)
        var netSpend = 0L
        var expenseCount = 0
        var totalIncome = 0L
        var incomeCount = 0
        var excludedTransfers = 0L
        var autoPayPaise = 0L
        var ruPayPaise = 0L
        var directPaise = 0L
        var manualCashPaise = 0L
        val foreignSpendAccumulator = LinkedHashMap<String, Long>()
        val convertedForeignSpendAccumulator = LinkedHashMap<String, Long>()
        for (txn in state.summary.settledActivity) {
            if (bounds != null && txn.occurredAtEpochMillis !in bounds.first until bounds.second) continue
            val annotation = state.transactionAnnotations[txn.id]
            val ruleExcluded = hasSpendExcludingRules && ruleIndex.resolveActions(txn)?.excludeFromSpend == true
            val linkedRefund = refundTotalsByDebitId[txn.id] ?: 0L
            if (txn.state == FinancialTransactionState.INTERNAL_TRANSFER) {
                val transferInr =
                    PassbookOfflineFxResolver.resolveInrPaise(
                        transaction = txn,
                        annotation = annotation,
                        offlineFxRates = state.offlineFxRates,
                    )
                if (transferInr != null) {
                    excludedTransfers += transferInr
                }
                continue
            }
            if (countsTowardPassbookIncome(txn, excludedIncomeSmsIds, linkedRefundCreditIds)) {
                val incomeInr =
                    PassbookOfflineFxResolver.resolveInrPaise(
                        transaction = txn,
                        annotation = annotation,
                        offlineFxRates = state.offlineFxRates,
                    )
                if (incomeInr != null && incomeInr > 0L) {
                    totalIncome += incomeInr
                    incomeCount += 1
                }
                continue
            }
            val evaluated =
                CashWalletCycleSpendCalculator.evaluateTransactionSpend(
                    transaction = txn,
                    annotation = annotation,
                    linkedRefundPaise = linkedRefund,
                    offlineFxRates = state.offlineFxRates,
                    ruleExcludedFromSpend = ruleExcluded,
                )
            if (evaluated.effectiveRawSpendMinorUnits <= 0L) continue
            if (evaluated.isUnconvertedForeign) {
                val code = txn.currencyCode
                foreignSpendAccumulator[code] =
                    (foreignSpendAccumulator[code] ?: 0L) + evaluated.effectiveRawSpendMinorUnits
                continue
            }
            val effectiveInrSpend = evaluated.effectiveInrSpendPaise
            if (effectiveInrSpend <= 0L) continue
            netSpend += effectiveInrSpend
            expenseCount += 1
            when {
                CashWalletCycleSpendCalculator.isCashWalletDebitTransaction(txn) ->
                    manualCashPaise += effectiveInrSpend
                txn.isAutoPayMatched -> autoPayPaise += effectiveInrSpend
                txn.state == FinancialTransactionState.CREDIT_CARD_UPI_SPEND -> ruPayPaise += effectiveInrSpend
                else -> directPaise += effectiveInrSpend
            }
            if (!txn.isInr) {
                val code = txn.currencyCode
                convertedForeignSpendAccumulator[code] =
                    (convertedForeignSpendAccumulator[code] ?: 0L) + evaluated.effectiveRawSpendMinorUnits
            }
        }
        var excludedCaps = 0L
        for (mandate in state.summary.mandateRegistrations) {
            if (mandate.isInr && (bounds == null || mandate.occurredAtEpochMillis in bounds.first until bounds.second)) {
                excludedCaps += mandate.maxMandateCapPaise ?: mandate.amountPaise
            }
        }
        if (isCalendarMonthScope && state.summary.mandateRegistrations.isEmpty() && excludedCaps == 0L) {
            excludedCaps = state.summary.excludedMandateCapPaise
        }
        val buckets =
            buildPeriodSpendBuckets(
                netSpend = netSpend,
                autoPayPaise = autoPayPaise,
                ruPayPaise = ruPayPaise,
                directPaise = directPaise,
                manualCashPaise = manualCashPaise,
            )
        return PeriodTotalsResult(
            key = key,
            netSpendPaise = netSpend,
            settledExpenseCount = expenseCount,
            excludedInternalTransferPaise = excludedTransfers,
            excludedMandateCapPaise = excludedCaps,
            spendChartBuckets = buckets,
            totalIncomePaise = totalIncome,
            settledIncomeCount = incomeCount,
            netCashflowPaise = totalIncome - netSpend,
            foreignCurrencySpendByCode = sortForeignCurrencySpend(foreignSpendAccumulator),
            convertedForeignCurrencySpendByCode = sortForeignCurrencySpend(convertedForeignSpendAccumulator),
        ).also { cachedPeriodTotals = it }
    }

    internal fun categorize(
        summary: MonthlyPassbookSummary,
        categoryOverrides: Map<String, PassbookExpenseCategory>,
        manualCategories: Map<String, PassbookExpenseCategory>,
        txn: FinancialTransaction,
    ): PassbookExpenseCategory =
        categorizeResolved(
            summary = summary,
            categoryKeyOverrides = categoryOverrides.mapValues { (_, cat) -> PassbookCategoryKey.of(cat) },
            manualCategories = manualCategories,
            merchantCategoryRules = emptyMap(),
            customCategories = emptyList(),
            txn = txn,
        ).builtIn ?: PassbookExpenseCategory.OTHER

    @Suppress("LongParameterList")
    internal fun categorizeResolved(
        summary: MonthlyPassbookSummary,
        categoryKeyOverrides: Map<String, PassbookCategoryKey>,
        manualCategories: Map<String, PassbookExpenseCategory>,
        merchantCategoryRules: Map<String, PassbookCategoryKey>,
        customCategories: List<PassbookCustomCategory>,
        txn: FinancialTransaction,
        merchantPatternRules: List<PassbookMerchantPatternRule> = emptyList(),
        exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions> = emptyMap(),
    ): PassbookResolvedCategory {
        val current = cachedCategoryEntry
        val isSameInput =
            current != null &&
                current.summary === summary &&
                current.keyOverrides == categoryKeyOverrides &&
                current.manualCategories == manualCategories &&
                current.merchantRules == merchantCategoryRules &&
                current.merchantPatternRules == merchantPatternRules &&
                current.exactRuleActions == exactMerchantRuleActions &&
                current.customCategories == customCategories
        val entry =
            if (isSameInput) {
                current!!
            } else {
                categoryCacheRebuildCount.incrementAndGet()
                val compiledIndex =
                    compiledMerchantRuleIndex(
                        merchantCategoryRules = merchantCategoryRules,
                        merchantPatternRules = merchantPatternRules,
                        exactMerchantRuleActions = exactMerchantRuleActions,
                    )
                CategoryCacheEntry(
                    summary = summary,
                    keyOverrides = categoryKeyOverrides,
                    manualCategories = manualCategories,
                    merchantRules = merchantCategoryRules,
                    merchantPatternRules = merchantPatternRules,
                    customCategories = customCategories,
                    exactRuleActions = exactMerchantRuleActions,
                    compiledRuleIndex = compiledIndex,
                ).also {
                    cachedCategoryEntry = it
                }
            }
        return entry.categoriesByTxnId.computeIfAbsent(txn.id) {
            val effectiveOverrideKey =
                categoryKeyOverrides[txn.id] ?: manualCategories[txn.id]?.let(PassbookCategoryKey::of)
            val resolvedKey =
                PassbookExpenseCategorizer.categorizeKey(
                    txn = txn,
                    categoryOverrideKey = effectiveOverrideKey,
                    compiledRuleIndex = entry.compiledRuleIndex,
                    validCustomCategoryIds = entry.customCategoriesById.keys,
                )
            resolvePassbookCategory(resolvedKey, entry.customCategoriesById)
        }
    }

    private fun buildFilterKey(state: PassbookUiState): FilterKey =
        FilterKey(
            summary = state.summary,
            periodScope = state.periodScope,
            selectedAccountId = state.selectedAccountId,
            searchQuery = state.searchQuery,
            directionFilter = state.directionFilter,
            reconciliationFilter = state.reconciliationFilter,
            selectedCurrencyCode = state.selectedCurrencyCode,
            selectedTag = state.selectedTag,
            selectedPaymentRail = state.selectedPaymentRail,
            selectedCategoryKey = state.effectiveSelectedCategoryKey,
            selectedMerchantKey = state.selectedMerchantKey,
            selectedTrendYearMonth = state.selectedTrendYearMonth,
            selectedRecurringMerchantKey = state.selectedRecurringMerchantKey,
            minAmountPaise = state.minAmountPaise,
            maxAmountPaise = state.maxAmountPaise,
            categoryKeyOverrides = state.effectiveCategoryKeyOverrides,
            manualCategories = state.manualCashCategories,
            merchantCategoryRules = state.merchantCategoryRules,
            merchantPatternRules = state.merchantPatternRules,
            exactMerchantRuleActions = state.exactMerchantRuleActions,
            customCategories = state.customCategories,
            transactionAnnotations = state.transactionAnnotations,
            financialMonthStartDay = SmsDateFormatter.normalizeFinancialMonthStartDay(state.financialMonthStartDay),
            offlineFxRatesForAmountFilter =
                if (state.minAmountPaise != null || state.maxAmountPaise != null) {
                    state.offlineFxRates
                } else {
                    emptyMap()
                },
        )

    @Suppress("LongMethod")
    private fun filteredResult(state: PassbookUiState): FilteredResult {
        val key = buildFilterKey(state)
        cachedFilteredResult?.takeIf { it.key == key }?.let { return it }
        filteredResultComputeCount.incrementAndGet()
        val trendStartDay =
            if (state.periodScope is PassbookPeriodScope.Month) {
                key.financialMonthStartDay
            } else {
                SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY
            }
        val periodBounds =
            state.selectedTrendYearMonth?.let { ym ->
                SmsDateFormatter.financialCycleEpochBounds(ym, trendStartDay)
            } ?: activePeriodBounds(state)
        val trimmedQuery = state.searchQuery.trim()
        val hasRuleOverlays = hasRuleOverlays(state)
        val needsOverlay =
            hasRuleOverlays &&
                (state.selectedTag != null || key.selectedCategoryKey != null || trimmedQuery.isNotEmpty())
        val compiledRuleIndex =
            if (needsOverlay) {
                compiledMerchantRuleIndex(
                    merchantCategoryRules = state.merchantCategoryRules,
                    merchantPatternRules = state.merchantPatternRules,
                    exactMerchantRuleActions = state.exactMerchantRuleActions,
                )
            } else {
                CompiledMerchantRuleIndex.EMPTY
            }

        fun filterFor(source: List<FinancialTransaction>): List<FinancialTransaction> =
            filterList(
                source = source,
                summary = state.summary,
                periodBounds = periodBounds,
                selectedAccountId = state.selectedAccountId,
                directionFilter = state.directionFilter,
                reconciliationFilter = state.reconciliationFilter,
                selectedCurrencyCode = state.selectedCurrencyCode,
                selectedTag = state.selectedTag,
                selectedPaymentRail = state.selectedPaymentRail,
                selectedCategoryKey = key.selectedCategoryKey,
                selectedMerchantKey = state.selectedMerchantKey,
                selectedRecurringMerchantKey = state.selectedRecurringMerchantKey,
                minAmountPaise = state.minAmountPaise,
                maxAmountPaise = state.maxAmountPaise,
                trimmedQuery = trimmedQuery,
                categoryKeyOverrides = key.categoryKeyOverrides,
                manualCategories = key.manualCategories,
                merchantCategoryRules = state.merchantCategoryRules,
                merchantPatternRules = state.merchantPatternRules,
                exactMerchantRuleActions = state.exactMerchantRuleActions,
                customCategories = state.customCategories,
                transactionAnnotations = state.transactionAnnotations,
                offlineFxRates = key.offlineFxRatesForAmountFilter,
                hasRuleOverlays = hasRuleOverlays,
                compiledRuleIndex = compiledRuleIndex,
            )
        val settled = filterFor(state.summary.settledActivity)
        val mandateCaps = filterFor(state.summary.mandateRegistrations)
        return FilteredResult(key = key, settled = settled, mandateCaps = mandateCaps).also {
            cachedFilteredResult = it
        }
    }

    private fun dateFilteredResult(
        state: PassbookUiState,
        targetDate: LocalDate,
    ): DateFilteredResult {
        val base = filteredResult(state)
        val key = DateFilteredKey(filterKey = base.key, selectedCalendarDate = targetDate)
        cachedDateFilteredResult?.takeIf { it.key == key }?.let {
            dateFilteredResultCacheHitCount.incrementAndGet()
            return it
        }
        dateFilteredResultComputeCount.incrementAndGet()
        val settled =
            base.settled.filter { txn ->
                PassbookActivityCalendarCalculator.localDateOf(txn.occurredAtEpochMillis) == targetDate
            }
        val mandateCaps =
            base.mandateCaps.filter { txn ->
                PassbookActivityCalendarCalculator.localDateOf(txn.occurredAtEpochMillis) == targetDate
            }
        return DateFilteredResult(key = key, settled = settled, mandateCaps = mandateCaps).also {
            cachedDateFilteredResult = it
        }
    }

    internal fun calendarBaseSettledActivity(state: PassbookUiState): List<FinancialTransaction> = filteredResult(state).settled

    private fun filteredSettledActivityBase(state: PassbookUiState): List<FinancialTransaction> =
        state.selectedCalendarDate?.let { targetDate ->
            dateFilteredResult(state, targetDate).settled
        } ?: filteredResult(state).settled

    private fun filteredMandateCapsBase(state: PassbookUiState): List<FinancialTransaction> =
        state.selectedCalendarDate?.let { targetDate ->
            dateFilteredResult(state, targetDate).mandateCaps
        } ?: filteredResult(state).mandateCaps

    internal fun filteredSettledActivityCount(state: PassbookUiState): Int = filteredSettledActivityBase(state).size

    internal fun filteredSettledActivity(state: PassbookUiState): List<FinancialTransaction> =
        sortActivityListCached(
            state = state,
            base = filteredSettledActivityBase(state),
            readCache = { cachedSortedSettledActivity },
            writeCache = { cachedSortedSettledActivity = it },
        )

    internal fun filteredMandateCaps(state: PassbookUiState): List<FinancialTransaction> =
        sortActivityListCached(
            state = state,
            base = filteredMandateCapsBase(state),
            readCache = { cachedSortedMandateCaps },
            writeCache = { cachedSortedMandateCaps = it },
        )

    private inline fun sortActivityListCached(
        state: PassbookUiState,
        base: List<FinancialTransaction>,
        readCache: () -> SortedActivityEntry?,
        writeCache: (SortedActivityEntry) -> Unit,
    ): List<FinancialTransaction> {
        val sortOrder = state.activitySortOrder
        if (sortOrder == PassbookActivitySortOrder.NEWEST_FIRST || base.size <= 1) {
            return base
        }
        val annotations = if (sortOrder.isAmountSort) state.transactionAnnotations else emptyMap()
        val fxRates = if (sortOrder.isAmountSort) state.offlineFxRates else emptyMap()
        readCache()
            ?.takeIf { entry ->
                entry.base === base &&
                    entry.sortOrder == sortOrder &&
                    entry.transactionAnnotations == annotations &&
                    entry.offlineFxRates == fxRates
            }?.let { return it.sorted }
        sortedActivityComputeCount.incrementAndGet()
        val sorted =
            sortPassbookTransactions(
                transactions = base,
                sortOrder = sortOrder,
                transactionAnnotations = annotations,
                offlineFxRates = fxRates,
            )
        writeCache(
            SortedActivityEntry(
                base = base,
                sortOrder = sortOrder,
                transactionAnnotations = annotations,
                offlineFxRates = fxRates,
                sorted = sorted,
            ),
        )
        return sorted
    }

    internal fun visibleActivityTransactions(state: PassbookUiState): List<FinancialTransaction> {
        val settledBase = filteredSettledActivityBase(state)
        val mandateCapsBase = filteredMandateCapsBase(state)
        if (mandateCapsBase.isEmpty()) {
            return filteredSettledActivity(state)
        }
        if (settledBase.isEmpty()) {
            return filteredMandateCaps(state)
        }
        val sortOrder = state.activitySortOrder
        val annotations = if (sortOrder.isAmountSort) state.transactionAnnotations else emptyMap()
        val fxRates = if (sortOrder.isAmountSort) state.offlineFxRates else emptyMap()
        cachedSortedVisibleActivity
            ?.takeIf { entry ->
                entry.settledBase === settledBase &&
                    entry.mandateCapsBase === mandateCapsBase &&
                    entry.sortOrder == sortOrder &&
                    entry.transactionAnnotations == annotations &&
                    entry.offlineFxRates == fxRates
            }?.let { return it.sorted }
        sortedActivityComputeCount.incrementAndGet()
        val merged =
            ArrayList<FinancialTransaction>(settledBase.size + mandateCapsBase.size).apply {
                addAll(settledBase)
                addAll(mandateCapsBase)
            }
        val sorted =
            sortPassbookTransactions(
                transactions = merged,
                sortOrder = sortOrder,
                transactionAnnotations = annotations,
                offlineFxRates = fxRates,
            )
        cachedSortedVisibleActivity =
            MergedSortedActivityEntry(
                settledBase = settledBase,
                mandateCapsBase = mandateCapsBase,
                sortOrder = sortOrder,
                transactionAnnotations = annotations,
                offlineFxRates = fxRates,
                sorted = sorted,
            )
        return sorted
    }

    private fun buildCalendarBaseIndexKey(state: PassbookUiState): CalendarBaseIndexKey =
        CalendarBaseIndexKey(
            filterKey = buildFilterKey(state),
            cardBillDueByAccountId = state.cardBillDueByAccountId,
            refundLinks = state.refundLinks,
            excludedIncomeSmsIds = excludedIncomeSmsIds(state),
            recurringCommitmentOverrides = state.recurringCommitmentOverrides,
            recurringCadenceHistory = state.recurringCadenceHistory,
            manualRecurringTemplates = state.manualRecurringTemplates,
            processedManualOccurrenceKeys = state.manualRecurringOccurrences.keys,
            persistedAvailableYearMonths = state.persistedAvailableYearMonths,
            offlineFxRates = state.offlineFxRates,
        )

    private fun buildCalendarMonthKey(
        state: PassbookUiState,
        locale: Locale = Locale.getDefault(),
    ): CalendarMonthKey =
        CalendarMonthKey(
            baseIndexKey = buildCalendarBaseIndexKey(state),
            calendarDisplayedYearMonth = state.calendarDisplayedYearMonth,
            selectedCalendarDate = state.selectedCalendarDate,
            today = PassbookActivityCalendarCalculator.localDateOf(state.referenceTimeMillis),
            firstDayOfWeek = CalendarGridMath.firstDayOfWeek(locale),
        )

    private fun calendarBaseIndex(
        state: PassbookUiState,
        key: CalendarBaseIndexKey,
    ): PassbookCalendarBaseIndex {
        cachedCalendarBaseIndex?.takeIf { it.key == key }?.let {
            calendarBaseIndexCacheHitCount.incrementAndGet()
            return it.index
        }
        calendarBaseIndexComputeCount.incrementAndGet()
        val refundTotals = PassbookRefundMatchRanker.linkedRefundTotalsByDebitId(state.refundLinks)
        val linkedRefundCredits = PassbookRefundMatchRanker.linkedRefundCreditIds(state.refundLinks)
        val recurringItems = recurringBillsSummary(state).items
        val customCategoriesById =
            if (state.customCategories.isEmpty()) emptyMap() else state.customCategories.associateBy { it.id }
        val computed =
            PassbookActivityCalendarCalculator.buildCalendarBaseIndex(
                settledTransactions = filteredResult(state).settled,
                openUpcomingMandates = state.summary.openUpcomingMandates,
                recurringBills = recurringItems,
                cardBillDueByAccountId = state.cardBillDueByAccountId,
                selectedAccount = state.selectedAccount,
                annotations = effectiveAnnotationsForAnalytics(state),
                refundTotalsByDebitId = refundTotals,
                excludedIncomeSmsIds = key.excludedIncomeSmsIds,
                linkedRefundCreditIds = linkedRefundCredits,
                selectedCategoryKey = state.effectiveSelectedCategoryKey,
                customCategoriesById = customCategoriesById,
                manualRecurringTemplates = state.manualRecurringTemplates,
                processedOccurrenceKeys = state.manualRecurringOccurrences.keys,
                referenceTimeMillis = state.referenceTimeMillis,
                offlineFxRates = state.offlineFxRates,
            )
        cachedCalendarBaseIndex = CalendarBaseIndexResult(key = key, index = computed)
        return computed
    }

    internal fun isCalendarMonthSnapshotValid(
        state: PassbookUiState,
        snapshot: PassbookActivityCalendarMonth,
    ): Boolean {
        val cached = cachedCalendarMonth ?: return false
        if (cached.month !== snapshot) return false
        if (cached.key != buildCalendarMonthKey(state)) return false
        calendarMonthProjectionCacheHitCount.incrementAndGet()
        return true
    }

    internal fun activityCalendarMonth(
        state: PassbookUiState,
        locale: Locale = Locale.getDefault(),
    ): PassbookActivityCalendarMonth {
        val monthKey = buildCalendarMonthKey(state, locale)
        cachedCalendarMonth?.takeIf { it.key == monthKey }?.let {
            calendarMonthProjectionCacheHitCount.incrementAndGet()
            return it.month
        }
        val baseIndex = calendarBaseIndex(state, monthKey.baseIndexKey)
        calendarMonthProjectionComputeCount.incrementAndGet()
        val computed =
            PassbookActivityCalendarCalculator.projectCalendarMonth(
                baseIndex = baseIndex,
                periodScope = state.periodScope,
                selectedYearMonth = state.selectedYearMonth,
                requestedDisplayedYearMonth = state.calendarDisplayedYearMonth,
                selectedDate = state.selectedCalendarDate,
                selectedCurrencyCode = state.selectedCurrencyCode,
                selectedTrendYearMonth = state.selectedTrendYearMonth,
                financialMonthStartDay = state.financialMonthStartDay,
                referenceTimeMillis = state.referenceTimeMillis,
                locale = locale,
            )
        cachedCalendarMonth = CalendarMonthResult(key = monthKey, month = computed)
        return computed
    }

    private fun buildCategoryTotalsKey(
        state: PassbookUiState,
        periodBounds: Pair<Long, Long>?,
    ): CategoryTotalsKey =
        CategoryTotalsKey(
            summary = state.summary,
            periodScope = state.periodScope,
            selectedAccountId = state.selectedAccountId,
            categoryKeyOverrides = state.effectiveCategoryKeyOverrides,
            manualCategories = state.manualCashCategories,
            merchantCategoryRules = state.merchantCategoryRules,
            merchantPatternRules = state.merchantPatternRules,
            exactMerchantRuleActions = state.exactMerchantRuleActions,
            customCategories = state.customCategories,
            transactionAnnotations = state.transactionAnnotations,
            refundLinks = state.refundLinks,
            financialMonthStartDay = SmsDateFormatter.normalizeFinancialMonthStartDay(state.financialMonthStartDay),
            periodBounds = periodBounds,
            offlineFxRates = state.offlineFxRates,
            loadedLedgerWindowBounds = state.loadedLedgerWindowBounds,
        )

    private fun buildSpendAnalyticsKey(state: PassbookUiState): SpendAnalyticsKey {
        val normalizedStartDay = SmsDateFormatter.normalizeFinancialMonthStartDay(state.financialMonthStartDay)
        val meta = monthMetadata(state.summary, state.persistedAvailableYearMonths, normalizedStartDay)
        val activeMonth = meta.selectedYearMonth?.takeIf { meta.selectedMonthIndex >= 0 }
        val periodBounds = periodEpochBounds(state.periodScope, activeMonth, normalizedStartDay)
        return SpendAnalyticsKey(
            summary = state.summary,
            periodScope = state.periodScope,
            selectedAccountId = state.selectedAccountId,
            transactionAnnotations = state.transactionAnnotations,
            refundLinks = state.refundLinks,
            financialMonthStartDay = normalizedStartDay,
            selectedYearMonth = meta.selectedYearMonth,
            periodBounds = periodBounds,
            offlineFxRates = state.offlineFxRates,
            merchantCategoryRules = state.merchantCategoryRules,
            merchantPatternRules = state.merchantPatternRules,
            exactMerchantRuleActions = state.exactMerchantRuleActions,
            loadedLedgerWindowBounds = state.loadedLedgerWindowBounds,
        )
    }

    internal fun compiledMerchantRuleIndex(
        merchantCategoryRules: Map<String, PassbookCategoryKey>,
        merchantPatternRules: List<PassbookMerchantPatternRule>,
        exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions>,
    ): CompiledMerchantRuleIndex {
        if (merchantCategoryRules.isEmpty() && merchantPatternRules.isEmpty() && exactMerchantRuleActions.isEmpty()) {
            return CompiledMerchantRuleIndex.EMPTY
        }
        val key =
            CompiledMerchantRuleIndexKey(
                merchantCategoryRules = merchantCategoryRules,
                merchantPatternRules = merchantPatternRules,
                exactMerchantRuleActions = exactMerchantRuleActions,
            )
        cachedCompiledRuleIndex?.takeIf { it.key == key }?.let { return it.index }
        compiledRuleIndexComputeCount.incrementAndGet()
        val compiled =
            CompiledMerchantRuleIndex.compile(
                exactRules = merchantCategoryRules,
                patternRules = merchantPatternRules,
                exactRuleActions = exactMerchantRuleActions,
            )
        cachedCompiledRuleIndex = CompiledMerchantRuleIndexEntry(key = key, index = compiled)
        return compiled
    }

    internal fun preparedMerchantRuleTransactions(transactions: List<FinancialTransaction>): PreparedMerchantRuleTransactions {
        if (transactions.isEmpty()) {
            return PreparedMerchantRuleTransactions.EMPTY
        }
        cachedPreparedMerchantRuleTransactions
            ?.takeIf { it.transactions === transactions || it.transactions == transactions }
            ?.let { return it.prepared }
        preparedMerchantRuleTransactionsComputeCount.incrementAndGet()
        val prepared = PreparedMerchantRuleTransactions.from(transactions)
        cachedPreparedMerchantRuleTransactions =
            PreparedMerchantRuleTransactionsEntry(transactions = transactions, prepared = prepared)
        return prepared
    }

    private fun hasOverlayActions(state: PassbookUiState): Boolean =
        state.exactMerchantRuleActions.values.any { it.tagsToAdd.isNotEmpty() || it.excludeFromSpend } ||
            state.merchantPatternRules.any { it.tagsToAdd.isNotEmpty() || it.excludeFromSpend }

    private fun hasRenameRules(state: PassbookUiState): Boolean =
        state.exactMerchantRuleActions.values.any { it.renameMerchantTo != null } ||
            state.merchantPatternRules.any { it.renameMerchantTo != null }

    private fun hasRuleOverlays(state: PassbookUiState): Boolean = hasOverlayActions(state) || hasRenameRules(state)

    private fun applyTransactionOverlay(
        txn: FinancialTransaction,
        actions: PassbookMerchantRuleActions?,
        baseAnnotations: Map<String, TransactionAnnotation>,
        mergedAnnotations: MutableMap<String, TransactionAnnotation>?,
        renamedSettledActivity: MutableList<FinancialTransaction>?,
    ) {
        if (mergedAnnotations != null) {
            val existing = baseAnnotations[txn.id]
            val overlay = resolveEffectiveTransactionOverlay(txn, existing, actions)
            if (overlay.isExcludedByRule || overlay.ruleTagsAdded.isNotEmpty()) {
                overlay.toEffectiveAnnotation(txn.id, existing)?.let { mergedAnnotations[txn.id] = it }
            }
        }
        if (renamedSettledActivity != null) {
            renamedSettledActivity.add(
                projectTransactionForMerchantRename(txn, actions?.normalizedRenameMerchantTo),
            )
        }
    }

    private fun settledLedgerRuleOverlay(
        state: PassbookUiState,
        hasOverlayActions: Boolean,
        hasRenameRules: Boolean,
    ): SettledLedgerRuleOverlayResult {
        val key =
            SettledLedgerRuleOverlayKey(
                summary = state.summary,
                transactionAnnotations = state.transactionAnnotations,
                merchantCategoryRules = state.merchantCategoryRules,
                merchantPatternRules = state.merchantPatternRules,
                exactMerchantRuleActions = state.exactMerchantRuleActions,
            )
        cachedSettledLedgerRuleOverlay?.takeIf { it.key == key }?.let { return it }
        settledLedgerRuleOverlayComputeCount.incrementAndGet()
        val ruleIndex =
            compiledMerchantRuleIndex(
                merchantCategoryRules = state.merchantCategoryRules,
                merchantPatternRules = state.merchantPatternRules,
                exactMerchantRuleActions = state.exactMerchantRuleActions,
            )
        val mergedAnnotations =
            if (hasOverlayActions) {
                LinkedHashMap<String, TransactionAnnotation>(state.transactionAnnotations)
            } else {
                null
            }
        val renamedSettledActivity =
            if (hasRenameRules) {
                ArrayList<FinancialTransaction>(state.summary.settledActivity.size)
            } else {
                null
            }
        state.summary.settledActivity.forEach { txn ->
            applyTransactionOverlay(
                txn = txn,
                actions = ruleIndex.resolveActions(txn),
                baseAnnotations = state.transactionAnnotations,
                mergedAnnotations = mergedAnnotations,
                renamedSettledActivity = renamedSettledActivity,
            )
        }
        return SettledLedgerRuleOverlayResult(
            key = key,
            effectiveAnnotations = mergedAnnotations ?: state.transactionAnnotations,
            displaySettledActivity = renamedSettledActivity ?: state.summary.settledActivity,
        ).also { cachedSettledLedgerRuleOverlay = it }
    }

    private fun effectiveAnnotationsForAnalytics(state: PassbookUiState): Map<String, TransactionAnnotation> {
        val hasOverlays = hasOverlayActions(state)
        if (!hasOverlays) return state.transactionAnnotations
        return settledLedgerRuleOverlay(
            state = state,
            hasOverlayActions = true,
            hasRenameRules = hasRenameRules(state),
        ).effectiveAnnotations
    }

    private fun effectiveSettledActivityForDisplay(state: PassbookUiState): List<FinancialTransaction> {
        val hasRenames = hasRenameRules(state)
        if (!hasRenames) return state.summary.settledActivity
        return settledLedgerRuleOverlay(
            state = state,
            hasOverlayActions = hasOverlayActions(state),
            hasRenameRules = true,
        ).displaySettledActivity
    }

    private fun buildResolvedCategorizer(
        state: PassbookUiState,
        key: CategoryTotalsKey,
    ): (FinancialTransaction) -> PassbookResolvedCategory =
        { txn ->
            categorizeResolved(
                summary = state.summary,
                categoryKeyOverrides = key.categoryKeyOverrides,
                manualCategories = key.manualCategories,
                merchantCategoryRules = key.merchantCategoryRules,
                customCategories = key.customCategories,
                txn = txn,
                merchantPatternRules = key.merchantPatternRules,
                exactMerchantRuleActions = key.exactMerchantRuleActions,
            )
        }

    private fun resolvePriorMonthForComparison(
        state: PassbookUiState,
        normalizedStartDay: Int,
        settledActivity: List<FinancialTransaction>,
    ): YearMonth? {
        if (state.periodScope !is PassbookPeriodScope.Month) return null
        val activeYm =
            monthMetadata(
                summary = state.summary,
                persistedAvailableYearMonths = state.persistedAvailableYearMonths,
                financialMonthStartDay = normalizedStartDay,
            ).selectedYearMonth ?: return null
        val previousYm = activeYm.minusMonths(1)
        val prevBounds =
            SmsDateFormatter.financialCycleEpochBounds(
                cycleYearMonth = previousYm,
                startDay = normalizedStartDay,
            )
        val loadedBounds = state.loadedLedgerWindowBounds
        if (loadedBounds != null) {
            return if (loadedBounds.first <= prevBounds.first) previousYm else null
        }
        val hasPriorActivity =
            settledActivity.any { it.occurredAtEpochMillis in prevBounds.first until prevBounds.second } ||
                previousYm in state.persistedAvailableYearMonths
        return if (hasPriorActivity) previousYm else null
    }

    private fun computeCategoryTotals(state: PassbookUiState): CategoryTotalsResult {
        val periodBounds = activePeriodBounds(state)
        val key = buildCategoryTotalsKey(state, periodBounds)
        cachedCategoryTotals?.takeIf { it.key == key }?.let { return it }
        categoryTotalsComputeCount.incrementAndGet()
        val refundTotalsByDebitId = PassbookRefundMatchRanker.linkedRefundTotalsByDebitId(state.refundLinks)
        val categorizer = buildResolvedCategorizer(state, key)
        val effectiveAnnotations = effectiveAnnotationsForAnalytics(state)
        val priorMonth =
            resolvePriorMonthForComparison(
                state = state,
                normalizedStartDay = key.financialMonthStartDay,
                settledActivity = state.summary.settledActivity,
            )
        val priorCategoryTotals =
            priorMonth?.let { prevYm ->
                PassbookAnalyticsCalculator
                    .computeHistoricalMonthlySpend(
                        settledActivity = state.summary.settledActivity,
                        lookbackMonths = listOf(prevYm),
                        selectedAccountId = state.selectedAccountId,
                        categorizer = categorizer,
                        annotations = effectiveAnnotations,
                        refundTotalsByDebitId = refundTotalsByDebitId,
                        customCategories = key.customCategories,
                        financialMonthStartDay = key.financialMonthStartDay,
                        zoneId = ZoneId.of("Asia/Kolkata"),
                        includeZeroSpendMonths = true,
                        offlineFxRates = state.offlineFxRates,
                    )[prevYm.toString()]
                    ?.categoryTotalsByKeyPaise
                    ?: emptyMap()
            }
        val aggregated =
            PassbookAnalyticsCalculator.computeCategoryAggregation(
                settledActivity = state.summary.settledActivity,
                periodBounds = periodBounds,
                selectedAccountId = state.selectedAccountId,
                categorizer = categorizer,
                annotations = effectiveAnnotations,
                refundTotalsByDebitId = refundTotalsByDebitId,
                customCategories = key.customCategories,
                offlineFxRates = state.offlineFxRates,
                priorCategoryTotalsByKeyPaise = priorCategoryTotals,
            )
        return CategoryTotalsResult(
            key = key,
            totalsByKey = aggregated.totalsByKey,
            totalsBuiltIn = aggregated.totalsBuiltIn,
            breakdown = aggregated.breakdown,
            totalSpendPaise = aggregated.totalSpendPaise,
        ).also { cachedCategoryTotals = it }
    }

    internal fun categoryTotalsPaise(state: PassbookUiState): Map<PassbookExpenseCategory, Long> =
        computeCategoryTotals(state).totalsBuiltIn

    internal fun categoryTotalsByKeyPaise(state: PassbookUiState): Map<PassbookCategoryKey, Long> = computeCategoryTotals(state).totalsByKey

    internal fun categorySpendBreakdown(state: PassbookUiState): List<PassbookCategorySpendBreakdownItem> =
        computeCategoryTotals(state).breakdown

    private fun buildBudgetSummaryKey(state: PassbookUiState): BudgetSummaryKey {
        val normalizedStartDay = SmsDateFormatter.normalizeFinancialMonthStartDay(state.financialMonthStartDay)
        val activeFilteredDismissals =
            if (state.selectedAccountId != null) state.filteredDismissedBudgetAlerts else emptySet()
        val currentCalendarDay =
            Instant
                .ofEpochMilli(state.referenceTimeMillis)
                .atZone(ZoneId.of("Asia/Kolkata"))
                .toLocalDate()
        return BudgetSummaryKey(
            summary = state.summary,
            periodScope = state.periodScope,
            selectedAccountId = state.selectedAccountId,
            categoryKeyOverrides = state.effectiveCategoryKeyOverrides,
            manualCategories = state.manualCashCategories,
            merchantCategoryRules = state.merchantCategoryRules,
            merchantPatternRules = state.merchantPatternRules,
            exactMerchantRuleActions = state.exactMerchantRuleActions,
            customCategories = state.customCategories,
            budgetConfigs = state.budgetConfigs,
            budgetWarningThresholdsByScope = state.budgetWarningThresholdsByScope,
            filteredDismissedBudgetAlerts = activeFilteredDismissals,
            transactionAnnotations = state.transactionAnnotations,
            refundLinks = state.refundLinks,
            financialMonthStartDay = normalizedStartDay,
            hiddenAccountIds = state.hiddenAccountIds,
            loadedLedgerWindowBounds = state.loadedLedgerWindowBounds,
            offlineFxRates = state.offlineFxRates,
            currentCalendarDay = currentCalendarDay,
        )
    }

    internal fun budgetSummary(state: PassbookUiState): PassbookBudgetSummary {
        if (state.periodScope !is PassbookPeriodScope.Month) {
            return PassbookBudgetSummary()
        }
        val key = buildBudgetSummaryKey(state)
        val normalizedStartDay = key.financialMonthStartDay
        val activeFilteredDismissals = key.filteredDismissedBudgetAlerts
        cachedBudgetSummary?.takeIf { it.key == key }?.let { return it.budgetSummary }
        budgetSummaryComputeCount.incrementAndGet()
        val activeYm =
            monthMetadata(
                summary = state.summary,
                persistedAvailableYearMonths = state.persistedAvailableYearMonths,
                financialMonthStartDay = normalizedStartDay,
            ).selectedYearMonth
        val activeYearMonth = activeYm?.toString().orEmpty()
        val monthlyIncomePaise = periodTotals(state).totalIncomePaise
        val computed =
            if (state.budgetConfigs.isEmpty()) {
                val sanitizedIncomePaise = monthlyIncomePaise.coerceAtLeast(0L)
                PassbookBudgetSummary(
                    activeYearMonth = activeYearMonth,
                    monthlyIncomePaise = sanitizedIncomePaise,
                    totalCategoryBudgetedPaise = 0L,
                    leftToBudgetPaise = sanitizedIncomePaise,
                    isOverAllocated = false,
                )
            } else {
                computePopulatedBudgetSummary(
                    state = state,
                    activeYm = activeYm,
                    activeYearMonth = activeYearMonth,
                    normalizedStartDay = normalizedStartDay,
                    activeFilteredDismissals = activeFilteredDismissals,
                    monthlyIncomePaise = monthlyIncomePaise,
                )
            }
        cachedBudgetSummary = BudgetSummaryResult(key = key, budgetSummary = computed)
        return computed
    }

    @Suppress("LongMethod", "LongParameterList")
    private fun computePopulatedBudgetSummary(
        state: PassbookUiState,
        activeYm: YearMonth?,
        activeYearMonth: String,
        normalizedStartDay: Int,
        activeFilteredDismissals: Set<FilteredBudgetAlertDismissalKey>,
        monthlyIncomePaise: Long,
    ): PassbookBudgetSummary {
        val categoryTotals = computeCategoryTotals(state)
        val netSpendPaise =
            if (state.selectedAccountId != null) {
                categoryTotals.totalSpendPaise
            } else {
                periodTotals(state).netSpendPaise
            }
        val rolloverHistory =
            if (activeYm == null) {
                RolloverHistoryResult.EMPTY
            } else {
                val rolloverRequirement =
                    BudgetRolloverHistoryResolver.resolveWindowRequirement(
                        budgets = state.budgetConfigs,
                        activeYearMonth = activeYm,
                    )
                val lookbackMonths =
                    BudgetRolloverHistoryResolver.resolveLookbackYearMonths(
                        activeYearMonth = activeYm,
                        requirement = rolloverRequirement,
                    )
                if (lookbackMonths.isEmpty()) {
                    RolloverHistoryResult.EMPTY
                } else {
                    sliceRolloverHistory(
                        fullHistory =
                            resolveCachedFullRolloverHistory(
                                state = state,
                                activeYm = activeYm,
                                normalizedStartDay = normalizedStartDay,
                            ),
                        lookbackMonths = lookbackMonths,
                    )
                }
            }
        val periodBounds = activePeriodBounds(state)
        val refundTotalsByDebitId = PassbookRefundMatchRanker.linkedRefundTotalsByDebitId(state.refundLinks)
        val displaySettledActivity = effectiveSettledActivityForDisplay(state)
        val effectiveAnnotations = effectiveAnnotationsForAnalytics(state)
        val merchantAggregation =
            PassbookAnalyticsCalculator.computeMerchantSpendAggregation(
                settledActivity = displaySettledActivity,
                periodBounds = periodBounds,
                selectedAccountId = state.selectedAccountId,
                annotations = effectiveAnnotations,
                refundTotalsByDebitId = refundTotalsByDebitId,
                offlineFxRates = state.offlineFxRates,
            )
        val merchantDisplayNames =
            buildMap {
                putAll(PassbookAnalyticsCalculator.collectMerchantDisplayNames(displaySettledActivity))
                putAll(merchantAggregation.displayNamesByKey)
            }
        val baseComputed =
            PassbookBudgetCalculator.computeSummaryByCategoryKey(
                activeYearMonth = activeYearMonth,
                netSpendPaise = netSpendPaise,
                categoryTotalsByKeyPaise = categoryTotals.totalsByKey,
                budgets = state.budgetConfigs,
                customCategories = state.customCategories,
                historicalSpendByYearMonth = rolloverHistory.snapshotsByYearMonth,
                loadedLookbackMonths = rolloverHistory.loadedLookbackMonths,
                merchantTotalsByKeyPaise = merchantAggregation.totalsByKeyPaise,
                merchantDisplayNamesByKey = merchantDisplayNames,
                monthlyIncomePaise = monthlyIncomePaise,
                warningThresholdsByScope = state.budgetWarningThresholdsByScope,
                nowEpochMillis = state.referenceTimeMillis,
                financialMonthStartDay = normalizedStartDay,
            )
        return if (state.selectedAccountId != null && activeFilteredDismissals.isNotEmpty()) {
            applyFilteredAlertDismissals(
                summary = baseComputed,
                accountId = state.selectedAccountId,
                dismissals = activeFilteredDismissals,
            )
        } else {
            baseComputed
        }
    }

    private fun resolveCachedFullRolloverHistory(
        state: PassbookUiState,
        activeYm: YearMonth,
        normalizedStartDay: Int,
    ): RolloverHistoryResult {
        val effectiveKeyOverrides = state.effectiveCategoryKeyOverrides
        val key =
            HistoricalBudgetSpendKey(
                summary = state.summary,
                periodScope = state.periodScope,
                selectedAccountId = state.selectedAccountId,
                categoryKeyOverrides = effectiveKeyOverrides,
                manualCategories = state.manualCashCategories,
                manualCashExpenses = state.manualCashExpenses,
                merchantCategoryRules = state.merchantCategoryRules,
                merchantPatternRules = state.merchantPatternRules,
                exactMerchantRuleActions = state.exactMerchantRuleActions,
                customCategories = state.customCategories,
                transactionAnnotations = state.transactionAnnotations,
                refundLinks = state.refundLinks,
                financialMonthStartDay = normalizedStartDay,
                selectedYearMonth = activeYm,
                hiddenAccountIds = state.hiddenAccountIds,
                loadedLedgerWindowBounds = state.loadedLedgerWindowBounds,
                offlineFxRates = state.offlineFxRates,
            )
        cachedHistoricalBudgetSpend?.takeIf { it.key == key }?.let { return it.history }
        historicalBudgetSpendComputeCount.incrementAndGet()
        val lookbackMonths =
            BudgetRolloverHistoryResolver.resolveLookbackYearMonths(
                activeYearMonth = activeYm,
                requirement = RolloverWindowRequirement.FullLookback,
            )
        val computed =
            BudgetRolloverHistoryResolver.resolveHistoricalSpend(
                RolloverHistoryResolutionInput(
                    lookbackMonths = lookbackMonths,
                    transactions = state.summary.settledActivity,
                    manualCashExpenses = state.manualCashExpenses,
                    hiddenAccountIds = state.hiddenAccountIds,
                    categoryKeyOverrides = effectiveKeyOverrides,
                    merchantCategoryRules = state.merchantCategoryRules,
                    merchantPatternRules = state.merchantPatternRules,
                    exactMerchantRuleActions = state.exactMerchantRuleActions,
                    customCategories = state.customCategories,
                    transactionAnnotations = state.transactionAnnotations,
                    refundLinks = state.refundLinks,
                    financialMonthStartDay = normalizedStartDay,
                    loadedWindowBounds = state.loadedLedgerWindowBounds,
                    offlineFxRates = state.offlineFxRates,
                ),
            )
        cachedHistoricalBudgetSpend = HistoricalBudgetSpendResult(key = key, history = computed)
        return computed
    }

    private fun sliceRolloverHistory(
        fullHistory: RolloverHistoryResult,
        lookbackMonths: List<YearMonth>,
    ): RolloverHistoryResult {
        val lookbackSet = lookbackMonths.toSet()
        val slicedLoadedMonths = fullHistory.loadedLookbackMonths.filterTo(LinkedHashSet()) { it in lookbackSet }
        val slicedSnapshots =
            buildMap(lookbackMonths.size) {
                for (ym in lookbackMonths) {
                    val ymKey = ym.toString()
                    fullHistory.snapshotsByYearMonth[ymKey]?.let { put(ymKey, it) }
                }
            }
        return RolloverHistoryResult(
            snapshotsByYearMonth = slicedSnapshots,
            loadedLookbackMonths = slicedLoadedMonths,
        )
    }

    fun rolloverHistoryForEditorPreview(state: PassbookUiState): RolloverHistoryResult {
        if (state.periodScope !is PassbookPeriodScope.Month) return RolloverHistoryResult.EMPTY
        val normalizedStartDay = SmsDateFormatter.normalizeFinancialMonthStartDay(state.financialMonthStartDay)
        val activeYm =
            monthMetadata(
                summary = state.summary,
                persistedAvailableYearMonths = state.persistedAvailableYearMonths,
                financialMonthStartDay = normalizedStartDay,
            ).selectedYearMonth ?: return RolloverHistoryResult.EMPTY
        return resolveCachedFullRolloverHistory(
            state = state,
            activeYm = activeYm,
            normalizedStartDay = normalizedStartDay,
        )
    }

    fun historicalBudgetSpendByYearMonth(state: PassbookUiState): Map<String, PassbookMonthlySpendSnapshot> =
        rolloverHistoryForEditorPreview(state).snapshotsByYearMonth

    private fun applyFilteredAlertDismissals(
        summary: PassbookBudgetSummary,
        accountId: String,
        dismissals: Set<FilteredBudgetAlertDismissalKey>,
    ): PassbookBudgetSummary {
        fun isLocallyDismissed(
            scopeKey: String,
            yearMonth: String,
            alertLevel: BudgetAlertLevel,
        ): Boolean =
            alertLevel != BudgetAlertLevel.NORMAL &&
                FilteredBudgetAlertDismissalKey(
                    accountId = accountId,
                    scopeKey = scopeKey,
                    yearMonth = yearMonth,
                    alertLevel = alertLevel,
                    dismissedYearMonth = yearMonth.takeIf { it.isNotBlank() } ?: summary.activeYearMonth,
                ) in dismissals

        val updatedOverall =
            summary.overallProgress?.let { progress ->
                if (!progress.isAlertDismissed &&
                    isLocallyDismissed(progress.scopeKey, progress.yearMonth, progress.alertLevel)
                ) {
                    progress.copy(isAlertDismissed = true)
                } else {
                    progress
                }
            }
        val updatedCategories =
            summary.categoryProgresses.map { progress ->
                if (!progress.isAlertDismissed &&
                    isLocallyDismissed(progress.scopeKey, progress.yearMonth, progress.alertLevel)
                ) {
                    progress.copy(isAlertDismissed = true)
                } else {
                    progress
                }
            }
        val updatedMerchants =
            summary.merchantProgresses.map { progress ->
                if (!progress.isAlertDismissed &&
                    isLocallyDismissed(progress.scopeKey, progress.yearMonth, progress.alertLevel)
                ) {
                    progress.copy(isAlertDismissed = true)
                } else {
                    progress
                }
            }
        val updatedAlerts =
            summary.activeAlerts.filterNot { alert ->
                isLocallyDismissed(alert.scopeKey, alert.yearMonth, alert.alertLevel)
            }
        return summary.copy(
            overallProgress = updatedOverall,
            categoryProgresses = updatedCategories,
            merchantProgresses = updatedMerchants,
            activeAlerts = updatedAlerts,
        )
    }

    internal fun topMerchantSpends(state: PassbookUiState): List<PassbookTopMerchantSpendItem> {
        val key = buildSpendAnalyticsKey(state)
        cachedTopMerchantSpends?.takeIf { it.key == key }?.let { return it.items }
        topMerchantSpendsComputeCount.incrementAndGet()
        val refundTotalsByDebitId = PassbookRefundMatchRanker.linkedRefundTotalsByDebitId(state.refundLinks)
        val displaySettledActivity = effectiveSettledActivityForDisplay(state)
        val effectiveAnnotations = effectiveAnnotationsForAnalytics(state)
        val priorMonth =
            resolvePriorMonthForComparison(
                state = state,
                normalizedStartDay = key.financialMonthStartDay,
                settledActivity = displaySettledActivity,
            )
        val priorMerchantTotals =
            priorMonth?.let { prevYm ->
                val prevBounds =
                    SmsDateFormatter.financialCycleEpochBounds(
                        cycleYearMonth = prevYm,
                        startDay = key.financialMonthStartDay,
                    )
                PassbookAnalyticsCalculator
                    .computeMerchantSpendAggregation(
                        settledActivity = displaySettledActivity,
                        periodBounds = prevBounds,
                        selectedAccountId = state.selectedAccountId,
                        annotations = effectiveAnnotations,
                        refundTotalsByDebitId = refundTotalsByDebitId,
                        offlineFxRates = state.offlineFxRates,
                    ).totalsByKeyPaise
            }
        val computed =
            PassbookAnalyticsCalculator.computeTopMerchants(
                settledActivity = displaySettledActivity,
                periodBounds = key.periodBounds,
                selectedAccountId = state.selectedAccountId,
                annotations = effectiveAnnotations,
                refundTotalsByDebitId = refundTotalsByDebitId,
                offlineFxRates = state.offlineFxRates,
                priorMerchantTotalsByKeyPaise = priorMerchantTotals,
            )
        cachedTopMerchantSpends = TopMerchantSpendsResult(key = key, items = computed)
        return computed
    }

    internal fun tagSpendBreakdown(state: PassbookUiState): List<PassbookTagSpendBreakdownItem> {
        val key = buildSpendAnalyticsKey(state)
        cachedTagSpendBreakdown?.takeIf { it.key == key }?.let { return it.items }
        tagSpendBreakdownComputeCount.incrementAndGet()
        val refundTotalsByDebitId = PassbookRefundMatchRanker.linkedRefundTotalsByDebitId(state.refundLinks)
        val computed =
            PassbookAnalyticsCalculator.computeTagBreakdown(
                settledActivity = state.summary.settledActivity,
                periodBounds = key.periodBounds,
                selectedAccountId = state.selectedAccountId,
                annotations = effectiveAnnotationsForAnalytics(state),
                refundTotalsByDebitId = refundTotalsByDebitId,
                offlineFxRates = state.offlineFxRates,
            )
        cachedTagSpendBreakdown = TagSpendBreakdownResult(key = key, items = computed)
        return computed
    }

    internal fun paymentRailSpendBreakdown(state: PassbookUiState): List<PassbookPaymentRailSpendBreakdownItem> {
        if (state.isFinanceLocked) return emptyList()
        val key = buildSpendAnalyticsKey(state)
        cachedPaymentRailSpendBreakdown?.takeIf { it.key == key }?.let { return it.items }
        paymentRailSpendBreakdownComputeCount.incrementAndGet()
        val refundTotalsByDebitId = PassbookRefundMatchRanker.linkedRefundTotalsByDebitId(state.refundLinks)
        val computed =
            PassbookAnalyticsCalculator.computePaymentRailBreakdown(
                settledActivity = state.summary.settledActivity,
                periodBounds = key.periodBounds,
                selectedAccountId = state.selectedAccountId,
                annotations = effectiveAnnotationsForAnalytics(state),
                refundTotalsByDebitId = refundTotalsByDebitId,
                offlineFxRates = state.offlineFxRates,
            )
        cachedPaymentRailSpendBreakdown = PaymentRailSpendBreakdownResult(key = key, items = computed)
        return computed
    }

    internal fun spendTrendComparison(state: PassbookUiState): PassbookSpendTrendComparison {
        val key = buildSpendAnalyticsKey(state)
        cachedSpendTrendComparison?.takeIf { it.key == key }?.let { return it.comparison }
        spendTrendComparisonComputeCount.incrementAndGet()
        val refundTotalsByDebitId = PassbookRefundMatchRanker.linkedRefundTotalsByDebitId(state.refundLinks)
        val effectiveAnnotations = effectiveAnnotationsForAnalytics(state)
        val computed =
            if (state.periodScope is PassbookPeriodScope.Month) {
                PassbookAnalyticsCalculator.computeSpendTrend(
                    settledActivity = state.summary.settledActivity,
                    selectedYearMonth = key.selectedYearMonth,
                    selectedAccountId = state.selectedAccountId,
                    annotations = effectiveAnnotations,
                    refundTotalsByDebitId = refundTotalsByDebitId,
                    financialMonthStartDay = key.financialMonthStartDay,
                    offlineFxRates = state.offlineFxRates,
                )
            } else {
                PassbookAnalyticsCalculator.computeSpendTrend(
                    settledActivity = state.summary.settledActivity,
                    selectedYearMonth = null,
                    selectedAccountId = state.selectedAccountId,
                    maxMonths = PassbookSpendTrendComparison.MAX_ANNUAL_TREND_MONTHS,
                    periodBounds = key.periodBounds,
                    annotations = effectiveAnnotations,
                    refundTotalsByDebitId = refundTotalsByDebitId,
                    offlineFxRates = state.offlineFxRates,
                )
            }
        cachedSpendTrendComparison = SpendTrendResult(key = key, comparison = computed)
        return computed
    }

    internal fun cashflowTrendSummary(state: PassbookUiState): PassbookCashflowTrendSummary {
        val spendKey = buildSpendAnalyticsKey(state)
        val excludedIncomeSmsIds = excludedIncomeSmsIds(state)
        val key = CashflowTrendKey(spendKey = spendKey, excludedIncomeSmsIds = excludedIncomeSmsIds)
        cachedCashflowTrendSummary?.takeIf { it.key == key }?.let { return it.summary }
        cashflowTrendSummaryComputeCount.incrementAndGet()
        val refundTotalsByDebitId = PassbookRefundMatchRanker.linkedRefundTotalsByDebitId(state.refundLinks)
        val linkedRefundCreditIds = PassbookRefundMatchRanker.linkedRefundCreditIds(state.refundLinks)
        val effectiveAnnotations = effectiveAnnotationsForAnalytics(state)
        val computed =
            if (state.periodScope is PassbookPeriodScope.Month) {
                PassbookAnalyticsCalculator.computeCashflowTrend(
                    settledActivity = state.summary.settledActivity,
                    selectedYearMonth = spendKey.selectedYearMonth,
                    selectedAccountId = state.selectedAccountId,
                    annotations = effectiveAnnotations,
                    excludedIncomeSmsIds = excludedIncomeSmsIds,
                    refundTotalsByDebitId = refundTotalsByDebitId,
                    linkedRefundTransactionIds = linkedRefundCreditIds,
                    financialMonthStartDay = spendKey.financialMonthStartDay,
                    offlineFxRates = state.offlineFxRates,
                )
            } else {
                PassbookAnalyticsCalculator.computeCashflowTrend(
                    settledActivity = state.summary.settledActivity,
                    selectedYearMonth = null,
                    selectedAccountId = state.selectedAccountId,
                    maxMonths = PassbookCashflowTrendSummary.MAX_ANNUAL_TREND_MONTHS,
                    periodBounds = spendKey.periodBounds,
                    annotations = effectiveAnnotations,
                    excludedIncomeSmsIds = excludedIncomeSmsIds,
                    refundTotalsByDebitId = refundTotalsByDebitId,
                    linkedRefundTransactionIds = linkedRefundCreditIds,
                    offlineFxRates = state.offlineFxRates,
                )
            }
        cachedCashflowTrendSummary = CashflowTrendResult(key = key, summary = computed)
        return computed
    }

    private fun buildForwardCashflowKey(
        state: PassbookUiState,
        selectedAccountId: String? = state.selectedAccountId,
    ): ForwardCashflowKey =
        ForwardCashflowKey(
            summary = state.summary,
            selectedAccountId = selectedAccountId,
            hiddenAccountIds = state.hiddenAccountIds,
            cardBillDueByAccountId = state.cardBillDueByAccountId,
            today = PassbookActivityCalendarCalculator.localDateOf(state.referenceTimeMillis),
            excludedIncomeSmsIds = excludedIncomeSmsIds(state),
            categoryKeyOverrides = state.effectiveCategoryKeyOverrides,
            manualCategories = state.manualCashCategories,
            merchantCategoryRules = state.merchantCategoryRules,
            merchantPatternRules = state.merchantPatternRules,
            exactMerchantRuleActions = state.exactMerchantRuleActions,
            customCategories = state.customCategories,
            transactionAnnotations = state.transactionAnnotations,
            refundLinks = state.refundLinks,
            recurringCommitmentOverrides = state.recurringCommitmentOverrides,
            recurringCadenceHistory = state.forecastRecurringCadenceHistory ?: state.recurringCadenceHistory,
            forecastSettledActivity = state.forecastSettledActivity,
            manualRecurringTemplates = state.manualRecurringTemplates,
            processedManualOccurrenceKeys = state.manualRecurringOccurrences.keys,
            financialMonthStartDay = SmsDateFormatter.normalizeFinancialMonthStartDay(state.financialMonthStartDay),
            offlineFxRates = state.offlineFxRates,
        )

    internal fun forwardCashflowSummary(state: PassbookUiState): PassbookForwardCashflowSummary {
        val key = buildForwardCashflowKey(state)
        cachedForwardCashflowSummary?.takeIf { it.key == key }?.let { return it.summary }
        forwardCashflowSummaryComputeCount.incrementAndGet()
        val computed = computeForwardCashflowForecast(state, key, selectedAccountId = state.selectedAccountId)
        cachedForwardCashflowSummary = ForwardCashflowResult(key = key, summary = computed)
        if (key.selectedAccountId == null && !state.isFinanceLocked) {
            val obligations = Passbook30dObligationsSummary.fromHorizon(computed.billsOnly30d)
            cachedVisibleAccounts30dObligations = VisibleAccounts30dObligationsResult(key = key, obligations = obligations)
        }
        return computed
    }

    internal fun visibleAccounts30dObligations(state: PassbookUiState): Passbook30dObligationsSummary {
        if (state.isFinanceLocked) {
            return Passbook30dObligationsSummary.EMPTY
        }
        val key = buildForwardCashflowKey(state, selectedAccountId = null)
        val cached = cachedVisibleAccounts30dObligations?.takeIf { it.key == key }
        return cached?.obligations ?: resolveVisibleAccounts30dObligations(state, key)
    }

    private fun resolveVisibleAccounts30dObligations(
        state: PassbookUiState,
        key: ForwardCashflowKey,
    ): Passbook30dObligationsSummary {
        val obligations =
            if (state.selectedAccountId == null) {
                Passbook30dObligationsSummary.fromHorizon(forwardCashflowSummary(state).billsOnly30d)
            } else {
                val cachedAllAccountsForecast = cachedForwardCashflowSummary?.takeIf { it.key == key }
                if (cachedAllAccountsForecast != null) {
                    Passbook30dObligationsSummary.fromHorizon(cachedAllAccountsForecast.summary.billsOnly30d)
                } else {
                    computeVisibleAccounts30dObligations(state, key)
                }
            }
        cachedVisibleAccounts30dObligations = VisibleAccounts30dObligationsResult(key = key, obligations = obligations)
        return obligations
    }

    private fun computeVisibleAccounts30dObligations(
        state: PassbookUiState,
        key: ForwardCashflowKey,
    ): Passbook30dObligationsSummary {
        visibleAccounts30dObligationsComputeCount.incrementAndGet()
        val horizon = computeForwardCashflowForecast(state, key, selectedAccountId = null).billsOnly30d
        return Passbook30dObligationsSummary.fromHorizon(horizon)
    }

    private fun computeForwardCashflowForecast(
        state: PassbookUiState,
        key: ForwardCashflowKey,
        selectedAccountId: String?,
    ): PassbookForwardCashflowSummary {
        val refundTotalsByDebitId = PassbookRefundMatchRanker.linkedRefundTotalsByDebitId(state.refundLinks)
        val linkedRefundCreditIds = PassbookRefundMatchRanker.linkedRefundCreditIds(state.refundLinks)
        val categoryKey = buildCategoryTotalsKey(state, periodBounds = null)
        val forecastSettledActivity = state.forecastSettledActivity ?: state.summary.settledActivity
        val forecastCadenceHistory = state.forecastRecurringCadenceHistory ?: state.recurringCadenceHistory
        val forecastSummary =
            if (state.forecastSettledActivity != null) {
                state.summary.copy(settledActivity = forecastSettledActivity)
            } else {
                state.summary
            }
        val ruleIndex =
            compiledMerchantRuleIndex(
                merchantCategoryRules = state.merchantCategoryRules,
                merchantPatternRules = state.merchantPatternRules,
                exactMerchantRuleActions = state.exactMerchantRuleActions,
            )
        val allRecurringSummary =
            PassbookAnalyticsCalculator.computeRecurringBillsSummaryByKey(
                summary = forecastSummary,
                periodBounds = null,
                selectedAccountId = selectedAccountId,
                categorizer = buildResolvedCategorizer(state, categoryKey),
                maxItems = Int.MAX_VALUE,
                annotations = state.transactionAnnotations,
                refundTotalsByDebitId = refundTotalsByDebitId,
                financialMonthStartDay = key.financialMonthStartDay,
                commitmentOverrides = state.recurringCommitmentOverrides,
                cadenceHistory = forecastCadenceHistory,
                manualRecurringTemplates = state.manualRecurringTemplates,
                processedOccurrenceKeys = state.manualRecurringOccurrences.keys,
                referenceTimeMillis = state.referenceTimeMillis,
                customCategories = state.customCategories,
                offlineFxRates = state.offlineFxRates,
                compiledRuleIndex = ruleIndex,
            )
        return PassbookForwardCashflowCalculator.computeForecast(
            PassbookForwardCashflowInput(
                accounts = state.summary.accounts,
                hiddenAccountIds = state.hiddenAccountIds,
                selectedAccountId = selectedAccountId,
                openUpcomingMandates = state.summary.openUpcomingMandates,
                recurringBills = allRecurringSummary.items,
                cardBillDueByAccountId = state.cardBillDueByAccountId,
                settledActivity = forecastSettledActivity,
                excludedIncomeSmsIds = key.excludedIncomeSmsIds,
                linkedRefundTransactionIds = linkedRefundCreditIds,
                referenceTimeMillis = state.referenceTimeMillis,
                manualRecurringTemplates = state.manualRecurringTemplates,
                processedOccurrenceKeys = state.manualRecurringOccurrences.keys,
                offlineFxRates = state.offlineFxRates,
                transactionAnnotations = state.transactionAnnotations,
                compiledRuleIndex = ruleIndex,
            ),
        )
    }

    internal fun liquidBalanceSummary(state: PassbookUiState): PassbookLiquidBalanceSummary {
        if (state.isFinanceLocked) {
            return PassbookLiquidBalanceSummary.EMPTY
        }
        val key =
            LiquidBalanceSummaryKey(
                isFinanceLocked = state.isFinanceLocked,
                accounts = state.summary.accounts,
                hiddenAccountIds = state.hiddenAccountIds,
                cardBillDueByAccountId = state.cardBillDueByAccountId,
            )
        cachedLiquidBalanceSummary?.takeIf { it.key == key }?.let { return it.summary }
        liquidBalanceSummaryComputeCount.incrementAndGet()
        val computed =
            computeLiquidBalanceSummary(
                accounts = state.summary.accounts,
                hiddenAccountIds = state.hiddenAccountIds,
                cardBillDueByAccountId = state.cardBillDueByAccountId,
            )
        cachedLiquidBalanceSummary = LiquidBalanceSummaryResult(key = key, summary = computed)
        return computed
    }

    internal fun netWorthSummary(state: PassbookUiState): PassbookNetWorthSummary {
        if (state.isFinanceLocked) {
            return PassbookNetWorthSummary.EMPTY
        }
        val key =
            NetWorthSummaryKey(
                isFinanceLocked = state.isFinanceLocked,
                accounts = state.summary.accounts,
                hiddenAccountIds = state.hiddenAccountIds,
                cardBillDueByAccountId = state.cardBillDueByAccountId,
                manualAccounts = state.manualAccounts,
            )
        cachedNetWorthSummary?.takeIf { it.key == key }?.let { return it.summary }
        netWorthSummaryComputeCount.incrementAndGet()
        val computed =
            computeNetWorthSummary(
                liquidBalanceSummary = liquidBalanceSummary(state),
                manualAccounts = state.manualAccounts,
            )
        cachedNetWorthSummary = NetWorthSummaryResult(key = key, summary = computed)
        return computed
    }

    internal fun liquidPositionSummary(
        state: PassbookUiState,
        upcoming30dObligations: Passbook30dObligationsSummary,
    ): PassbookLiquidPositionSummary {
        val key =
            LiquidPositionSummaryKey(
                isFinanceLocked = state.isFinanceLocked,
                accounts = state.summary.accounts,
                hiddenAccountIds = state.hiddenAccountIds,
                cardBillDueByAccountId = state.cardBillDueByAccountId,
                upcoming30dObligations = upcoming30dObligations,
            )
        cachedLiquidPositionSummary?.takeIf { it.key == key }?.let { return it.summary }
        liquidPositionSummaryComputeCount.incrementAndGet()
        val computed =
            computeLiquidPositionSummary(
                accounts = state.summary.accounts,
                hiddenAccountIds = state.hiddenAccountIds,
                cardBillDueByAccountId = state.cardBillDueByAccountId,
                upcoming30dObligationsPaise = upcoming30dObligations.totalObligationsPaise,
                upcoming30dObligationCount = upcoming30dObligations.totalObligationCount,
                overdueBillsPaise = upcoming30dObligations.overdueBillsPaise,
                overdueBillCount = upcoming30dObligations.overdueBillCount,
            )
        cachedLiquidPositionSummary = LiquidPositionSummaryResult(key = key, summary = computed)
        return computed
    }

    internal fun isVisibleAccounts30dObligationsSnapshotValid(
        state: PassbookUiState,
        snapshot: Passbook30dObligationsSummary,
    ): Boolean {
        val cached = cachedVisibleAccounts30dObligations
        return !state.isFinanceLocked &&
            cached != null &&
            cached.obligations == snapshot &&
            cached.key == buildForwardCashflowKey(state, selectedAccountId = null)
    }

    internal fun isForwardCashflowSnapshotValid(
        state: PassbookUiState,
        snapshot: PassbookForwardCashflowSummary,
    ): Boolean {
        val cached = cachedForwardCashflowSummary
        return !state.isFinanceLocked &&
            cached != null &&
            cached.summary === snapshot &&
            cached.key == buildForwardCashflowKey(state)
    }

    private fun cachedVisibleAccounts30dObligationsIfValid(state: PassbookUiState): Passbook30dObligationsSummary? {
        val cached = cachedVisibleAccounts30dObligations
        return if (state.isFinanceLocked || cached == null) {
            null
        } else {
            val key = buildForwardCashflowKey(state, selectedAccountId = null)
            cached.takeIf { it.key == key }?.obligations
        }
    }

    private fun cachedForwardCashflowSummaryIfValid(state: PassbookUiState): PassbookForwardCashflowSummary? {
        val cached = cachedForwardCashflowSummary ?: return null
        val key = buildForwardCashflowKey(state)
        return cached.takeIf { it.key == key }?.summary
    }

    internal fun recurringBillsSummary(state: PassbookUiState): PassbookRecurringBillsSummary {
        val periodBounds = activePeriodBounds(state)
        val categoryKey = buildCategoryTotalsKey(state, periodBounds)
        val key =
            RecurringBillsKey(
                categoryKey = categoryKey,
                recurringCommitmentOverrides = state.recurringCommitmentOverrides,
                recurringCadenceHistory = state.recurringCadenceHistory,
                manualRecurringTemplates = state.manualRecurringTemplates,
                processedManualOccurrenceKeys = state.manualRecurringOccurrences.keys,
            )
        cachedRecurringBillsSummary?.takeIf { it.key == key }?.let { return it.summary }
        recurringBillsSummaryComputeCount.incrementAndGet()
        val refundTotalsByDebitId = PassbookRefundMatchRanker.linkedRefundTotalsByDebitId(state.refundLinks)
        val recurringStartDay =
            if (state.periodScope is PassbookPeriodScope.Month) {
                categoryKey.financialMonthStartDay
            } else {
                SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY
            }
        val ruleIndex =
            compiledMerchantRuleIndex(
                merchantCategoryRules = state.merchantCategoryRules,
                merchantPatternRules = state.merchantPatternRules,
                exactMerchantRuleActions = state.exactMerchantRuleActions,
            )
        val computed =
            PassbookAnalyticsCalculator.computeRecurringBillsSummaryByKey(
                summary = state.summary,
                periodBounds = periodBounds,
                selectedAccountId = state.selectedAccountId,
                categorizer = buildResolvedCategorizer(state, categoryKey),
                maxItems = Int.MAX_VALUE,
                annotations = state.transactionAnnotations,
                refundTotalsByDebitId = refundTotalsByDebitId,
                financialMonthStartDay = recurringStartDay,
                commitmentOverrides = state.recurringCommitmentOverrides,
                cadenceHistory = state.recurringCadenceHistory,
                manualRecurringTemplates = state.manualRecurringTemplates,
                processedOccurrenceKeys = state.manualRecurringOccurrences.keys,
                referenceTimeMillis = state.referenceTimeMillis,
                customCategories = state.customCategories,
                offlineFxRates = state.offlineFxRates,
                compiledRuleIndex = ruleIndex,
            )
        cachedRecurringBillsSummary = RecurringBillsResult(key = key, summary = computed)
        return computed
    }

    private fun cachedCategoryBreakdownIfValid(state: PassbookUiState): List<PassbookCategorySpendBreakdownItem>? {
        val cached = cachedCategoryTotals ?: return null
        val key = buildCategoryTotalsKey(state, activePeriodBounds(state))
        return cached.takeIf { it.key == key }?.breakdown
    }

    private fun cachedRecurringBillsSummaryIfValid(state: PassbookUiState): PassbookRecurringBillsSummary? {
        val cached = cachedRecurringBillsSummary ?: return null
        val categoryKey = buildCategoryTotalsKey(state, activePeriodBounds(state))
        val key =
            RecurringBillsKey(
                categoryKey = categoryKey,
                recurringCommitmentOverrides = state.recurringCommitmentOverrides,
                recurringCadenceHistory = state.recurringCadenceHistory,
                manualRecurringTemplates = state.manualRecurringTemplates,
                processedManualOccurrenceKeys = state.manualRecurringOccurrences.keys,
            )
        return cached.takeIf { it.key == key }?.summary
    }

    private fun cachedCashflowTrendSummaryIfValid(
        state: PassbookUiState,
        spendKey: SpendAnalyticsKey,
    ): PassbookCashflowTrendSummary? {
        val cached = cachedCashflowTrendSummary ?: return null
        val key = CashflowTrendKey(spendKey = spendKey, excludedIncomeSmsIds = excludedIncomeSmsIds(state))
        return cached.takeIf { it.key == key }?.summary
    }

    private fun cachedCalendarMonthIfValid(state: PassbookUiState): PassbookActivityCalendarMonth? {
        val cached = cachedCalendarMonth ?: return null
        val key = buildCalendarMonthKey(state)
        return cached.takeIf { it.key == key }?.month
    }

    private fun cachedBudgetSummaryIfValid(state: PassbookUiState): PassbookBudgetSummary? {
        if (state.periodScope !is PassbookPeriodScope.Month) return null
        val cached = cachedBudgetSummary ?: return null
        val key = buildBudgetSummaryKey(state)
        return cached.takeIf { it.key == key }?.budgetSummary
    }

    private fun retainValidOverviewSlices(
        state: PassbookUiState,
        recurringBills: PassbookRecurringBillsSummary?,
        activityCalendarMonth: PassbookActivityCalendarMonth? = null,
        budgetSummary: PassbookBudgetSummary? = cachedBudgetSummaryIfValid(state),
    ): PassbookAnalyticsSnapshot {
        val needsSpendKey =
            cachedTopMerchantSpends != null ||
                cachedTagSpendBreakdown != null ||
                cachedPaymentRailSpendBreakdown != null ||
                cachedSpendTrendComparison != null ||
                cachedCashflowTrendSummary != null
        val spendKey = if (needsSpendKey) buildSpendAnalyticsKey(state) else null
        return PassbookAnalyticsSnapshot(
            categorySpendBreakdown = cachedCategoryBreakdownIfValid(state),
            topMerchantSpends = spendKey?.let { key -> cachedTopMerchantSpends?.takeIf { it.key == key }?.items },
            tagSpendBreakdown = spendKey?.let { key -> cachedTagSpendBreakdown?.takeIf { it.key == key }?.items },
            paymentRailSpendBreakdown =
                spendKey?.let { key -> cachedPaymentRailSpendBreakdown?.takeIf { it.key == key }?.items },
            spendTrendComparison = spendKey?.let { key -> cachedSpendTrendComparison?.takeIf { it.key == key }?.comparison },
            recurringBillsSummary = recurringBills,
            cashflowTrendSummary = spendKey?.let { key -> cachedCashflowTrendSummaryIfValid(state, key) },
            forwardCashflowSummary = cachedForwardCashflowSummaryIfValid(state),
            visibleAccounts30dObligations = cachedVisibleAccounts30dObligationsIfValid(state),
            activityCalendarMonth = activityCalendarMonth,
            budgetSummary = budgetSummary,
        )
    }

    private fun precomputeOverviewAnalytics(
        state: PassbookUiState,
        onBeforeSlice: () -> Unit,
    ): PassbookAnalyticsSnapshot {
        onBeforeSlice()
        val categoryBreakdown = categorySpendBreakdown(state)
        onBeforeSlice()
        val topMerchants = topMerchantSpends(state)
        onBeforeSlice()
        val tagBreakdown = tagSpendBreakdown(state)
        onBeforeSlice()
        val paymentRailBreakdown = paymentRailSpendBreakdown(state)
        onBeforeSlice()
        val spendTrend = spendTrendComparison(state)
        onBeforeSlice()
        val cashflowTrend = cashflowTrendSummary(state)
        onBeforeSlice()
        val forwardCashflow = forwardCashflowSummary(state)
        onBeforeSlice()
        val visibleObligations = visibleAccounts30dObligations(state)
        onBeforeSlice()
        val budget = budgetSummary(state)
        return PassbookAnalyticsSnapshot(
            categorySpendBreakdown = categoryBreakdown,
            topMerchantSpends = topMerchants,
            tagSpendBreakdown = tagBreakdown,
            paymentRailSpendBreakdown = paymentRailBreakdown,
            spendTrendComparison = spendTrend,
            recurringBillsSummary = cachedRecurringBillsSummaryIfValid(state),
            cashflowTrendSummary = cashflowTrend,
            forwardCashflowSummary = forwardCashflow,
            visibleAccounts30dObligations = visibleObligations,
            activityCalendarMonth = cachedCalendarMonthIfValid(state),
            budgetSummary = budget,
        )
    }

    internal fun precomputeAnalytics(
        state: PassbookUiState,
        onBeforeSlice: () -> Unit = {},
    ): PassbookAnalyticsSnapshot {
        if (state.isFinanceLocked) {
            return PassbookAnalyticsSnapshot()
        }
        return when (state.selectedTab) {
            PassbookTab.OVERVIEW -> precomputeOverviewAnalytics(state, onBeforeSlice)
            PassbookTab.BUDGETS_AND_BILLS -> {
                onBeforeSlice()
                val budget = budgetSummary(state)
                onBeforeSlice()
                val recurringBills = recurringBillsSummary(state)
                retainValidOverviewSlices(
                    state = state,
                    recurringBills = recurringBills,
                    activityCalendarMonth = cachedCalendarMonthIfValid(state),
                    budgetSummary = budget,
                )
            }
            PassbookTab.ACTIVITY ->
                if (state.activityViewMode == PassbookActivityViewMode.CALENDAR) {
                    onBeforeSlice()
                    val recurringBills = recurringBillsSummary(state)
                    onBeforeSlice()
                    val calendarMonth = activityCalendarMonth(state)
                    retainValidOverviewSlices(
                        state = state,
                        recurringBills = recurringBills,
                        activityCalendarMonth = calendarMonth,
                    )
                } else {
                    retainValidOverviewSlices(
                        state = state,
                        recurringBills = cachedRecurringBillsSummaryIfValid(state),
                        activityCalendarMonth = cachedCalendarMonthIfValid(state),
                    )
                }
            PassbookTab.TRACKERS ->
                retainValidOverviewSlices(
                    state = state,
                    recurringBills = cachedRecurringBillsSummaryIfValid(state),
                    activityCalendarMonth = cachedCalendarMonthIfValid(state),
                )
        }
    }

    @Suppress("LongParameterList", "ReturnCount", "LongMethod", "CyclomaticComplexMethod")
    private fun filterList(
        source: List<FinancialTransaction>,
        summary: MonthlyPassbookSummary,
        periodBounds: Pair<Long, Long>?,
        selectedAccountId: String?,
        directionFilter: PassbookDirectionFilter,
        reconciliationFilter: PassbookReconciliationFilter = PassbookReconciliationFilter.ALL,
        selectedCurrencyCode: String?,
        selectedTag: String?,
        selectedPaymentRail: PaymentRail? = null,
        selectedCategoryKey: PassbookCategoryKey?,
        selectedMerchantKey: String?,
        selectedRecurringMerchantKey: String?,
        minAmountPaise: Long?,
        maxAmountPaise: Long?,
        trimmedQuery: String,
        categoryKeyOverrides: Map<String, PassbookCategoryKey>,
        manualCategories: Map<String, PassbookExpenseCategory>,
        merchantCategoryRules: Map<String, PassbookCategoryKey>,
        merchantPatternRules: List<PassbookMerchantPatternRule> = emptyList(),
        exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions> = emptyMap(),
        customCategories: List<PassbookCustomCategory>,
        transactionAnnotations: Map<String, TransactionAnnotation>,
        offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
        hasRuleOverlays: Boolean =
            exactMerchantRuleActions.values.any {
                it.renameMerchantTo != null || it.tagsToAdd.isNotEmpty() || it.excludeFromSpend
            } ||
                merchantPatternRules.any {
                    it.renameMerchantTo != null || it.tagsToAdd.isNotEmpty() || it.excludeFromSpend
                },
        compiledRuleIndex: CompiledMerchantRuleIndex? = null,
    ): List<FinancialTransaction> {
        val customCategoriesById =
            if (customCategories.isEmpty()) emptyMap() else customCategories.associateBy { it.id }
        val needsOverlay =
            hasRuleOverlays &&
                (selectedTag != null || selectedCategoryKey != null || trimmedQuery.isNotEmpty())
        val effectiveRuleIndex =
            if (needsOverlay) {
                compiledRuleIndex ?: compiledMerchantRuleIndex(
                    merchantCategoryRules = merchantCategoryRules,
                    merchantPatternRules = merchantPatternRules,
                    exactMerchantRuleActions = exactMerchantRuleActions,
                )
            } else {
                CompiledMerchantRuleIndex.EMPTY
            }
        return source.filter { txn ->
            val annotation = transactionAnnotations[txn.id]
            if (
                !matchesCheapTransactionFilters(
                    txn = txn,
                    periodBounds = periodBounds,
                    selectedAccountId = selectedAccountId,
                    directionFilter = directionFilter,
                    reconciliationFilter = reconciliationFilter,
                    selectedCurrencyCode = selectedCurrencyCode,
                    selectedPaymentRail = selectedPaymentRail,
                    selectedMerchantKey = selectedMerchantKey,
                    selectedRecurringMerchantKey = selectedRecurringMerchantKey,
                    minAmountPaise = minAmountPaise,
                    maxAmountPaise = maxAmountPaise,
                    annotation = annotation,
                    offlineFxRates = offlineFxRates,
                )
            ) {
                return@filter false
            }
            if (selectedTag == null && selectedCategoryKey == null && trimmedQuery.isEmpty()) {
                return@filter true
            }
            val overlay =
                if (needsOverlay) {
                    filterOverlayResolveCount.incrementAndGet()
                    resolveEffectiveTransactionOverlay(txn, annotation, effectiveRuleIndex)
                } else {
                    null
                }
            if (selectedTag != null) {
                val effectiveTags = overlay?.effectiveTags ?: annotation?.tags.orEmpty()
                val hasExactTag =
                    effectiveTags.any { tag ->
                        tag.trim().equals(selectedTag, ignoreCase = true)
                    }
                if (!hasExactTag) return@filter false
            }
            if (selectedCategoryKey == null && trimmedQuery.isEmpty()) {
                return@filter true
            }
            matchesCategoryAndSearch(
                txn = txn,
                annotation = annotation,
                overlay = overlay,
                selectedCategoryKey = selectedCategoryKey,
                trimmedQuery = trimmedQuery,
                summary = summary,
                categoryKeyOverrides = categoryKeyOverrides,
                manualCategories = manualCategories,
                merchantCategoryRules = merchantCategoryRules,
                merchantPatternRules = merchantPatternRules,
                exactMerchantRuleActions = exactMerchantRuleActions,
                customCategories = customCategories,
                customCategoriesById = customCategoriesById,
            )
        }
    }

    @Suppress("LongParameterList", "ReturnCount")
    private fun matchesCategoryAndSearch(
        txn: FinancialTransaction,
        annotation: TransactionAnnotation?,
        overlay: EffectiveTransactionOverlay?,
        selectedCategoryKey: PassbookCategoryKey?,
        trimmedQuery: String,
        summary: MonthlyPassbookSummary,
        categoryKeyOverrides: Map<String, PassbookCategoryKey>,
        manualCategories: Map<String, PassbookExpenseCategory>,
        merchantCategoryRules: Map<String, PassbookCategoryKey>,
        merchantPatternRules: List<PassbookMerchantPatternRule> = emptyList(),
        exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions> = emptyMap(),
        customCategories: List<PassbookCustomCategory>,
        customCategoriesById: Map<String, PassbookCustomCategory>,
    ): Boolean {
        val isExcluded = overlay?.effectiveExcludedFromSpend ?: (annotation?.excludedFromSpend == true)
        val activeSplits =
            if (txn.direction == TransactionDirection.DEBIT && !isExcluded) {
                annotation?.categorySplits.orEmpty().filter { it.amountPaise > 0L }
            } else {
                emptyList()
            }
        val cachedResolved =
            if (selectedCategoryKey != null) {
                if (activeSplits.isNotEmpty()) {
                    val matchesSplit =
                        activeSplits.any { split ->
                            resolvePassbookCategory(split.categoryKey, customCategoriesById).key == selectedCategoryKey
                        }
                    if (!matchesSplit) return false
                    null
                } else {
                    categorizeResolved(
                        summary = summary,
                        categoryKeyOverrides = categoryKeyOverrides,
                        manualCategories = manualCategories,
                        merchantCategoryRules = merchantCategoryRules,
                        customCategories = customCategories,
                        txn = txn,
                        merchantPatternRules = merchantPatternRules,
                        exactMerchantRuleActions = exactMerchantRuleActions,
                    ).also { resolved ->
                        if (resolved.key != selectedCategoryKey) return false
                    }
                }
            } else {
                null
            }
        if (trimmedQuery.isEmpty() || matchesCheapSearchFields(txn, trimmedQuery, annotation, overlay)) {
            return true
        }
        val matchesSplitSearch =
            activeSplits.any { split ->
                resolvePassbookCategory(split.categoryKey, customCategoriesById)
                    .label
                    .contains(trimmedQuery, ignoreCase = true) ||
                    split.note.contains(trimmedQuery, ignoreCase = true)
            }
        if (matchesSplitSearch) return true
        val effectiveResolved =
            cachedResolved ?: categorizeResolved(
                summary = summary,
                categoryKeyOverrides = categoryKeyOverrides,
                manualCategories = manualCategories,
                merchantCategoryRules = merchantCategoryRules,
                customCategories = customCategories,
                txn = txn,
                merchantPatternRules = merchantPatternRules,
                exactMerchantRuleActions = exactMerchantRuleActions,
            )
        return effectiveResolved.label.contains(trimmedQuery, ignoreCase = true)
    }

    override fun equals(other: Any?): Boolean = other is PassbookDerivedCache

    override fun hashCode(): Int = 0
}

private val PASSBOOK_INDIA_ZONE: ZoneId = ZoneId.of("Asia/Kolkata")

internal fun periodEpochBounds(
    scope: PassbookPeriodScope,
    activeMonth: YearMonth?,
    financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
): Pair<Long, Long>? =
    when (scope) {
        PassbookPeriodScope.Month ->
            activeMonth?.let { ym -> SmsDateFormatter.financialCycleEpochBounds(ym, financialMonthStartDay) }
        is PassbookPeriodScope.Quarter -> {
            val startMonth = (scope.quarter - 1) * 3 + 1
            val startDate = LocalDate.of(scope.year, startMonth, 1)
            val startMillis = startDate.atStartOfDay(PASSBOOK_INDIA_ZONE).toInstant().toEpochMilli()
            val endMillis =
                startDate
                    .plusMonths(3)
                    .atStartOfDay(PASSBOOK_INDIA_ZONE)
                    .toInstant()
                    .toEpochMilli()
            startMillis to endMillis
        }
        is PassbookPeriodScope.Year -> {
            val startDate = LocalDate.of(scope.year, 1, 1)
            val startMillis = startDate.atStartOfDay(PASSBOOK_INDIA_ZONE).toInstant().toEpochMilli()
            val endMillis =
                startDate
                    .plusYears(1)
                    .atStartOfDay(PASSBOOK_INDIA_ZONE)
                    .toInstant()
                    .toEpochMilli()
            startMillis to endMillis
        }
        is PassbookPeriodScope.CustomRange -> {
            val startMillis =
                scope.startDate
                    .atStartOfDay(PASSBOOK_INDIA_ZONE)
                    .toInstant()
                    .toEpochMilli()
            val endMillis =
                scope.endDate
                    .plusDays(1)
                    .atStartOfDay(PASSBOOK_INDIA_ZONE)
                    .toInstant()
                    .toEpochMilli()
            startMillis to endMillis
        }
    }

private fun buildPeriodSpendBuckets(
    netSpend: Long,
    autoPayPaise: Long,
    ruPayPaise: Long,
    directPaise: Long,
    manualCashPaise: Long = 0L,
): List<SpendBreakdownBucket> {
    if (netSpend <= 0L) return emptyList()
    val total = netSpend.toFloat()
    return buildList {
        if (autoPayPaise > 0L) {
            add(SpendBreakdownBucket("autopay_settled", "AutoPay Settled", autoPayPaise, autoPayPaise / total))
        }
        if (ruPayPaise > 0L) {
            add(SpendBreakdownBucket("rupay_credit_upi", "RuPay Credit UPI", ruPayPaise, ruPayPaise / total))
        }
        if (directPaise > 0L) {
            add(SpendBreakdownBucket("direct_spend", "Direct Spend", directPaise, directPaise / total))
        }
        if (manualCashPaise > 0L) {
            add(SpendBreakdownBucket("manual_cash", "Cash", manualCashPaise, manualCashPaise / total))
        }
    }
}

internal fun resolvePassbookMerchantKey(txn: FinancialTransaction): String {
    val display = txn.merchantDisplayName.trim().ifEmpty { txn.merchantRaw.trim() }
    return txn.merchantNormalized.trim().ifEmpty { display.lowercase(Locale.ROOT) }
}

@Suppress("LongParameterList", "ReturnCount", "CyclomaticComplexMethod")
private fun matchesCheapTransactionFilters(
    txn: FinancialTransaction,
    periodBounds: Pair<Long, Long>?,
    selectedAccountId: String?,
    directionFilter: PassbookDirectionFilter,
    reconciliationFilter: PassbookReconciliationFilter = PassbookReconciliationFilter.ALL,
    selectedCurrencyCode: String?,
    selectedPaymentRail: PaymentRail? = null,
    selectedMerchantKey: String?,
    selectedRecurringMerchantKey: String?,
    minAmountPaise: Long?,
    maxAmountPaise: Long?,
    annotation: TransactionAnnotation? = null,
    offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
): Boolean {
    if (periodBounds != null && txn.occurredAtEpochMillis !in periodBounds.first until periodBounds.second) {
        return false
    }
    if (selectedAccountId != null && txn.accountId != selectedAccountId) {
        return false
    }
    if (selectedCurrencyCode != null && !txn.currencyCode.equals(selectedCurrencyCode, ignoreCase = true)) {
        return false
    }
    if (selectedPaymentRail != null && txn.paymentRail != selectedPaymentRail) {
        return false
    }
    if (selectedMerchantKey != null && resolvePassbookMerchantKey(txn) != selectedMerchantKey) {
        return false
    }
    if (selectedRecurringMerchantKey != null && resolvePassbookMerchantKey(txn) != selectedRecurringMerchantKey) {
        return false
    }
    if (minAmountPaise != null || maxAmountPaise != null) {
        val isForeignCurrencySelected =
            selectedCurrencyCode != null &&
                !selectedCurrencyCode.trim().equals(FinancialTransaction.DEFAULT_CURRENCY_CODE, ignoreCase = true)
        val effectiveRawAmountPaise = effectivePassbookTransactionAmountPaise(txn)
        val comparableAmountPaise =
            if (isForeignCurrencySelected) {
                effectiveRawAmountPaise
            } else {
                resolveEffectivePassbookInrPaise(
                    txn = txn,
                    annotation = annotation,
                    offlineFxRates = offlineFxRates,
                ) ?: effectiveRawAmountPaise
            }
        if (minAmountPaise != null && comparableAmountPaise < minAmountPaise) {
            return false
        }
        if (maxAmountPaise != null && comparableAmountPaise > maxAmountPaise) {
            return false
        }
    }
    val reconciliationStatus =
        annotation?.reconciliationStatus ?: TransactionReconciliationStatus.UNCLEARED
    if (!PassbookReconciliationCalculator.matchesFilter(reconciliationStatus, reconciliationFilter)) {
        return false
    }
    return when (directionFilter) {
        PassbookDirectionFilter.ALL -> true
        PassbookDirectionFilter.DEBIT -> txn.direction == TransactionDirection.DEBIT
        PassbookDirectionFilter.CREDIT -> txn.direction == TransactionDirection.CREDIT
    }
}

private fun matchesCheapSearchFields(
    txn: FinancialTransaction,
    query: String,
    annotation: TransactionAnnotation?,
    overlay: EffectiveTransactionOverlay? = null,
): Boolean =
    txn.merchantDisplayName.contains(query, ignoreCase = true) ||
        overlay?.displayMerchantName?.contains(query, ignoreCase = true) == true ||
        txn.merchantRaw.contains(query, ignoreCase = true) ||
        txn.institution.contains(query, ignoreCase = true) ||
        txn.last4.contains(query, ignoreCase = true) ||
        txn.currencyCode.contains(query, ignoreCase = true) ||
        txn.rrn?.contains(query, ignoreCase = true) == true ||
        annotation?.note?.contains(query, ignoreCase = true) == true ||
        annotation?.tags?.any { it.contains(query, ignoreCase = true) } == true ||
        overlay?.ruleTagsAdded?.any { it.contains(query, ignoreCase = true) } == true

sealed interface PassbookCsvExportFeedback {
    data class Success(
        val exportedCount: Int,
        val scope: PassbookCsvExportScope,
        val format: PassbookExportFormat = PassbookExportFormat.CSV,
    ) : PassbookCsvExportFeedback

    data object OpenFileError : PassbookCsvExportFeedback

    data object Failed : PassbookCsvExportFeedback

    data object PdfOpenFileError : PassbookCsvExportFeedback

    data object PdfFailed : PassbookCsvExportFeedback

    data object EmptySelection : PassbookCsvExportFeedback

    data object PickerUnavailable : PassbookCsvExportFeedback
}

data class PassbookUiState(
    val messages: List<PassbookSmsRecord>,
    val summary: MonthlyPassbookSummary,
    val hideBalances: Boolean = false,
    val isFinanceLockEnabled: Boolean = false,
    val isFinanceLocked: Boolean = false,
    val selectedTab: PassbookTab = PassbookTab.OVERVIEW,
    val activityViewMode: PassbookActivityViewMode = PassbookActivityViewMode.LIST,
    val selectedCalendarDate: LocalDate? = null,
    val calendarDisplayedYearMonth: YearMonth? = null,
    val selectedAccountId: String? = null,
    val selectedTransactionId: String? = null,
    val selectedTransactionIds: Set<String> = emptySet(),
    val isActivitySelectionModeActive: Boolean = false,
    val pendingBulkActionFeedback: PassbookBulkActionFeedback? = null,
    val pendingMergeUndoStack: List<PassbookBulkActionFeedback> = emptyList(),
    val pendingDuplicateMergeError: PassbookDuplicateMergeErrorFeedback? = null,
    val highlightedSmsId: String? = null,
    val referenceTimeMillis: Long = System.currentTimeMillis(),
    val userOverrides: Map<String, UserTransactionOverride> = emptyMap(),
    val categoryOverrides: Map<String, PassbookExpenseCategory> = emptyMap(),
    val categoryKeyOverrides: Map<String, PassbookCategoryKey> = emptyMap(),
    val customCategories: List<PassbookCustomCategory> = emptyList(),
    val customCategoryGroups: List<PassbookCategoryGroup> = emptyList(),
    val merchantCategoryRules: Map<String, PassbookCategoryKey> = emptyMap(),
    val merchantPatternRules: List<PassbookMerchantPatternRule> = emptyList(),
    val exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions> = emptyMap(),
    val merchantRuleLabels: Map<String, String> = emptyMap(),
    val budgetConfigs: List<PassbookBudgetConfig> = emptyList(),
    val budgetWarningThresholdsByScope: Map<String, Int> = emptyMap(),
    val budgetAlertNotificationsEnabled: Boolean = true,
    internal val filteredDismissedBudgetAlerts: Set<FilteredBudgetAlertDismissalKey> = emptySet(),
    val recurringCommitmentOverrides: Map<String, PassbookRecurringCommitmentOverride> = emptyMap(),
    val recurringRenewalAlertsEnabled: Boolean = true,
    val recurringRenewalDefaultLeadDays: Int = PassbookRecurringRenewalAlertKeys.DEFAULT_REMINDER_LEAD_DAYS,
    val manualRecurringTemplates: List<ManualRecurringTemplate> = emptyList(),
    val manualRecurringOccurrences: Map<String, ManualRecurringOccurrenceRecord> = emptyMap(),
    val dueManualRecurringOccurrences: List<DueManualRecurringOccurrence> = emptyList(),
    val manualCashExpenses: List<ManualCashExpense> = emptyList(),
    val transactionAnnotations: Map<String, TransactionAnnotation> = emptyMap(),
    val offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
    val refundLinks: List<RefundLink> = emptyList(),
    val mergedDuplicateLinks: List<PassbookDuplicateMergeLink> = emptyList(),
    val mergedDuplicateEntries: List<PassbookMergedDuplicateEntry> = emptyList(),
    val dismissedDuplicatePairKeys: Set<String> = emptySet(),
    val duplicateCandidatePairs: List<PassbookDuplicateCandidatePair> = emptyList(),
    val hiddenAccountIds: Set<String> = emptySet(),
    val hiddenAccounts: List<FinancialAccountRef> = emptyList(),
    val accountNicknames: Map<String, String> = emptyMap(),
    val cashWalletOpeningBalance: CashWalletOpeningBalance? = null,
    val loadedSelectedSourceSms: PassbookSmsRecord? = null,
    val searchQuery: String = "",
    val directionFilter: PassbookDirectionFilter = PassbookDirectionFilter.ALL,
    val reconciliationFilter: PassbookReconciliationFilter = PassbookReconciliationFilter.ALL,
    val reconciliationCheckpoints: Map<String, AccountReconciliationCheckpoint> = emptyMap(),
    val savedFilterPresets: List<PassbookSavedFilterPreset> = emptyList(),
    val savedFilterPresetFeedback: PassbookSavedFilterPresetFeedback? = null,
    val activitySortOrder: PassbookActivitySortOrder = PassbookActivitySortOrder.NEWEST_FIRST,
    val selectedCurrencyCode: String? = null,
    val selectedTag: String? = null,
    val selectedPaymentRail: PaymentRail? = null,
    val selectedCategory: PassbookExpenseCategory? = null,
    val selectedCategoryKey: PassbookCategoryKey? = null,
    val selectedMerchantKey: String? = null,
    val selectedMerchantLabel: String? = null,
    val selectedTrendYearMonth: YearMonth? = null,
    val selectedRecurringMerchantKey: String? = null,
    val selectedRecurringMerchantLabel: String? = null,
    val periodScope: PassbookPeriodScope = PassbookPeriodScope.Month,
    val financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
    val minAmountPaise: Long? = null,
    val maxAmountPaise: Long? = null,
    val showExportCsvDialog: Boolean = false,
    val fullSettledExportCount: Int? = null,
    val isExportingCsv: Boolean = false,
    val activeExportFormat: PassbookExportFormat? = null,
    val csvExportFeedbackMessage: String? = null,
    val csvExportFeedback: PassbookCsvExportFeedback? = null,
    val isLoading: Boolean = false,
    val loadErrorMessage: String? = null,
    @StringRes val loadErrorMessageRes: Int? = null,
    val cardBillDueByAccountId: Map<String, CardBillDueSummary> = emptyMap(),
    internal val persistedAvailableYearMonths: List<YearMonth> = emptyList(),
    internal val persistedExcludedIncomeSmsIds: Set<String> = emptySet(),
    internal val loadedSelectedTransaction: FinancialTransaction? = null,
    val unavailableSelectedTransactionId: String? = null,
    internal val recurringCadenceHistory: List<RecurringCadenceDebitProjection> = emptyList(),
    internal val forecastSettledActivity: List<FinancialTransaction>? = null,
    internal val forecastRecurringCadenceHistory: List<RecurringCadenceDebitProjection>? = null,
    internal val loadedLedgerWindowBounds: Pair<Long, Long>? = null,
    val savingsGoals: List<PassbookSavingsGoal> = emptyList(),
    val savingsGoalContributions: List<PassbookSavingsGoalContribution> = emptyList(),
    val savingsGoalLinks: List<PassbookSavingsGoalLink> = emptyList(),
    val iouEntries: List<PassbookIouEntry> = emptyList(),
    val iouSettlementLinks: List<PassbookIouSettlementLink> = emptyList(),
    val manualAccounts: List<PassbookManualAccount> = emptyList(),
    val netWorthSnapshots: List<PassbookNetWorthSnapshot> = emptyList(),
    val csvImportState: CsvImportUiState = CsvImportUiState(),
    val customSmsParserRules: List<CustomSmsParserRule> = emptyList(),
    val uncapturedSenderGroups: List<UncapturedSenderGroup> = emptyList(),
    val recentLocalSmsForTester: List<PassbookSmsRecord> = emptyList(),
    val isLoadingCustomSmsDiagnostics: Boolean = false,
    internal val precomputedAnalytics: PassbookAnalyticsSnapshot? = null,
    internal val derivedCache: PassbookDerivedCache = PassbookDerivedCache(),
) {
    internal val manualCashCategories: Map<String, PassbookExpenseCategory>
        get() = derivedCache.manualCashCategories(manualCashExpenses)
    internal val effectiveSelectedCategoryKey: PassbookCategoryKey?
        get() = selectedCategoryKey ?: selectedCategory?.let(PassbookCategoryKey::of)

    internal val effectiveCategoryKeyOverrides: Map<String, PassbookCategoryKey>
        get() = derivedCache.effectiveCategoryKeyOverrides(categoryKeyOverrides, categoryOverrides)
    val selectedAccount: FinancialAccountRef? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        selectedAccountId?.let { targetId ->
            summary.accounts.firstOrNull { it.accountId == targetId }
        }
    }

    val liquidPositionSummary: PassbookLiquidPositionSummary by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val upcoming30dObligations =
            if (isFinanceLocked) {
                Passbook30dObligationsSummary.EMPTY
            } else {
                precomputedAnalytics?.visibleAccounts30dObligations?.takeIf { precomputed ->
                    derivedCache.isVisibleAccounts30dObligationsSnapshotValid(this, precomputed)
                } ?: precomputedAnalytics
                    ?.forwardCashflowSummary
                    ?.takeIf { precomputed ->
                        selectedAccountId == null && derivedCache.isForwardCashflowSnapshotValid(this, precomputed)
                    }?.let { forecast ->
                        Passbook30dObligationsSummary.fromHorizon(forecast.billsOnly30d)
                    } ?: derivedCache.visibleAccounts30dObligations(this)
            }
        derivedCache.liquidPositionSummary(
            state = this,
            upcoming30dObligations = upcoming30dObligations,
        )
    }

    val netWorthSummary: PassbookNetWorthSummary by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (isFinanceLocked) {
            PassbookNetWorthSummary.EMPTY
        } else {
            derivedCache.netWorthSummary(this)
        }
    }

    val netWorthTrendSummary: PassbookNetWorthTrendSummary by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (isFinanceLocked) {
            PassbookNetWorthTrendSummary.EMPTY
        } else {
            computeNetWorthTrendSummary(
                snapshots = netWorthSnapshots,
                currentSummary = netWorthSummary,
                referenceTimeMillis = referenceTimeMillis,
            )
        }
    }

    val selectedYearMonth: YearMonth?
        get() = derivedCache.monthMetadata(summary, persistedAvailableYearMonths, financialMonthStartDay).selectedYearMonth

    val availableYearMonths: List<YearMonth>
        get() = derivedCache.monthMetadata(summary, persistedAvailableYearMonths, financialMonthStartDay).availableYearMonths

    val availableMonths: List<String>
        get() = derivedCache.monthMetadata(summary, persistedAvailableYearMonths, financialMonthStartDay).availableMonths

    val availableQuarters: List<Pair<Int, Int>>
        get() = derivedCache.monthMetadata(summary, persistedAvailableYearMonths, financialMonthStartDay).availableQuarters

    val availableYears: List<Int>
        get() = derivedCache.monthMetadata(summary, persistedAvailableYearMonths, financialMonthStartDay).availableYears

    val selectedMonthIndex: Int
        get() = derivedCache.monthMetadata(summary, persistedAvailableYearMonths, financialMonthStartDay).selectedMonthIndex

    val activeFinancialCycleDateRange: String?
        get() {
            val normalizedStartDay = SmsDateFormatter.normalizeFinancialMonthStartDay(financialMonthStartDay)
            if (normalizedStartDay == SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY) return null
            val ym = selectedYearMonth ?: return null
            return PassbookDateFormatters.formatFinancialCycleRange(ym, normalizedStartDay)
        }

    val canNavigatePreviousMonth: Boolean
        get() = selectedMonthIndex > 0

    val canNavigateNextMonth: Boolean
        get() = selectedMonthIndex in 0 until availableYearMonths.lastIndex

    val isMonthlyBudgetScope: Boolean
        get() = periodScope is PassbookPeriodScope.Month

    val activePeriodBounds: Pair<Long, Long>?
        get() = derivedCache.activePeriodBounds(this)

    val activePeriodNetSpendPaise: Long
        get() = derivedCache.periodTotals(this).netSpendPaise

    val activePeriodTotalIncomePaise: Long
        get() = derivedCache.periodTotals(this).totalIncomePaise

    val activePeriodNetCashflowPaise: Long
        get() = derivedCache.periodTotals(this).netCashflowPaise

    val activePeriodExcludedInternalTransferPaise: Long
        get() = derivedCache.periodTotals(this).excludedInternalTransferPaise

    val activePeriodExcludedMandateCapPaise: Long
        get() = derivedCache.periodTotals(this).excludedMandateCapPaise

    val activePeriodSpendChartBuckets: List<SpendBreakdownBucket>
        get() = derivedCache.periodTotals(this).spendChartBuckets

    val activePeriodForeignCurrencySpendByCode: Map<String, Long>
        get() = derivedCache.periodTotals(this).foreignCurrencySpendByCode

    val activePeriodConvertedForeignCurrencySpendByCode: Map<String, Long>
        get() = derivedCache.periodTotals(this).convertedForeignCurrencySpendByCode

    val availableCurrencyCodes: List<String>
        get() = derivedCache.availableCurrencyCodes(summary)

    val availablePaymentRails: List<PaymentRail>
        get() = derivedCache.availablePaymentRails(summary)

    val availableTags: List<String>
        get() = derivedCache.availableTags(this)

    val refundDisplayInfoByTxnId: Map<String, TransactionRefundDisplayInfo>
        get() = derivedCache.refundDisplayInfoByTxnId(this)

    val canNavigatePreviousPeriod: Boolean
        get() =
            when (val scope = periodScope) {
                PassbookPeriodScope.Month -> canNavigatePreviousMonth
                is PassbookPeriodScope.Quarter -> {
                    val idx = availableQuarters.indexOf(scope.year to scope.quarter)
                    idx > 0
                }
                is PassbookPeriodScope.Year -> {
                    val idx = availableYears.indexOf(scope.year)
                    idx > 0
                }
                is PassbookPeriodScope.CustomRange -> false
            }

    val canNavigateNextPeriod: Boolean
        get() =
            when (val scope = periodScope) {
                PassbookPeriodScope.Month -> canNavigateNextMonth
                is PassbookPeriodScope.Quarter -> {
                    val idx = availableQuarters.indexOf(scope.year to scope.quarter)
                    idx in 0 until availableQuarters.lastIndex
                }
                is PassbookPeriodScope.Year -> {
                    val idx = availableYears.indexOf(scope.year)
                    idx in 0 until availableYears.lastIndex
                }
                is PassbookPeriodScope.CustomRange -> false
            }

    val hasActiveAmountFilter: Boolean
        get() = minAmountPaise != null || maxAmountPaise != null

    val activeNonCalendarActivityFilterCount: Int
        get() =
            (if (selectedAccountId != null) 1 else 0) +
                (if (searchQuery.isNotBlank()) 1 else 0) +
                (if (directionFilter != PassbookDirectionFilter.ALL) 1 else 0) +
                (if (reconciliationFilter != PassbookReconciliationFilter.ALL) 1 else 0) +
                (if (selectedCurrencyCode != null) 1 else 0) +
                (if (selectedTag != null) 1 else 0) +
                (if (selectedPaymentRail != null) 1 else 0) +
                (if (effectiveSelectedCategoryKey != null) 1 else 0) +
                (if (selectedMerchantKey != null) 1 else 0) +
                (if (selectedTrendYearMonth != null) 1 else 0) +
                (if (selectedRecurringMerchantKey != null) 1 else 0) +
                (if (hasActiveAmountFilter) 1 else 0) +
                (if (periodScope is PassbookPeriodScope.CustomRange) 1 else 0)

    val hasNonCalendarActivityFilters: Boolean
        get() = activeNonCalendarActivityFilterCount > 0

    val activeActivityFilterCount: Int
        get() =
            activeNonCalendarActivityFilterCount +
                (if (selectedCalendarDate != null) 1 else 0)

    val hasActiveActivityFilters: Boolean
        get() = activeActivityFilterCount > 0

    internal val calendarBaseSettledActivity: List<FinancialTransaction>
        get() = derivedCache.calendarBaseSettledActivity(this)

    val filteredSettledActivityCount: Int
        get() = derivedCache.filteredSettledActivityCount(this)

    val filteredSettledActivity: List<FinancialTransaction>
        get() = derivedCache.filteredSettledActivity(this)

    val filteredMandateCaps: List<FinancialTransaction>
        get() = derivedCache.filteredMandateCaps(this)

    val activityCalendarMonth: PassbookActivityCalendarMonth
        get() =
            precomputedAnalytics?.activityCalendarMonth?.takeIf { precomputed ->
                derivedCache.isCalendarMonthSnapshotValid(this, precomputed)
            } ?: derivedCache.activityCalendarMonth(this)

    val visibleActivityTransactions: List<FinancialTransaction>
        get() = derivedCache.visibleActivityTransactions(this)

    val isActivitySelectionMode: Boolean
        get() = isActivitySelectionModeActive || selectedTransactionIds.isNotEmpty()

    val categoryTotalsPaise: Map<PassbookExpenseCategory, Long>
        get() = derivedCache.categoryTotalsPaise(this)

    val categoryTotalsByKeyPaise: Map<PassbookCategoryKey, Long>
        get() = derivedCache.categoryTotalsByKeyPaise(this)

    val budgetSummary: PassbookBudgetSummary
        get() = derivedCache.budgetSummary(this)

    val categorySpendBreakdown: List<PassbookCategorySpendBreakdownItem>
        get() = derivedCache.categorySpendBreakdown(this)

    val topMerchantSpends: List<PassbookTopMerchantSpendItem>
        get() = derivedCache.topMerchantSpends(this)

    val tagSpendBreakdown: List<PassbookTagSpendBreakdownItem>
        get() = derivedCache.tagSpendBreakdown(this)

    val paymentRailSpendBreakdown: List<PassbookPaymentRailSpendBreakdownItem>
        get() =
            if (isFinanceLocked) {
                emptyList()
            } else {
                derivedCache.paymentRailSpendBreakdown(this)
            }

    val spendTrendComparison: PassbookSpendTrendComparison
        get() = derivedCache.spendTrendComparison(this)

    val recurringBillsSummary: PassbookRecurringBillsSummary
        get() = derivedCache.recurringBillsSummary(this)

    val cashflowTrendSummary: PassbookCashflowTrendSummary
        get() = derivedCache.cashflowTrendSummary(this)

    val forwardCashflowSummary: PassbookForwardCashflowSummary
        get() =
            if (isFinanceLocked) {
                PassbookForwardCashflowSummary.EMPTY
            } else {
                derivedCache.forwardCashflowSummary(this)
            }

    val savingsGoalProgresses: List<PassbookSavingsGoalProgress>
        get() =
            if (isFinanceLocked) {
                emptyList()
            } else {
                derivedCache.savingsGoalProgresses(this)
            }

    val iouLedgerSummary: PassbookIouLedgerSummary
        get() =
            if (isFinanceLocked) {
                PassbookIouLedgerSummary.EMPTY
            } else {
                derivedCache.iouLedgerSummary(this)
            }

    internal fun toAnalyticsInputKey(): PassbookAnalyticsInputKey =
        PassbookAnalyticsInputKey(
            isFinanceLocked = isFinanceLocked,
            selectedTab = selectedTab,
            summary = summary,
            periodScope = periodScope,
            selectedAccountId = selectedAccountId,
            categoryKeyOverrides = effectiveCategoryKeyOverrides,
            manualCategories = manualCashCategories,
            merchantCategoryRules = merchantCategoryRules,
            merchantPatternRules = merchantPatternRules,
            exactMerchantRuleActions = exactMerchantRuleActions,
            customCategories = customCategories,
            transactionAnnotations = transactionAnnotations,
            refundLinks = refundLinks,
            offlineFxRates = offlineFxRates,
            budgetConfigs = budgetConfigs,
            filteredDismissedBudgetAlerts = filteredDismissedBudgetAlerts,
            loadedLedgerWindowBounds = loadedLedgerWindowBounds,
            manualCashExpenses = manualCashExpenses,
            financialMonthStartDay = SmsDateFormatter.normalizeFinancialMonthStartDay(financialMonthStartDay),
            persistedAvailableYearMonths = persistedAvailableYearMonths,
            excludedIncomeSmsIds = if (isFinanceLocked) emptySet() else derivedCache.excludedIncomeSmsIds(this),
            recurringCommitmentOverrides = recurringCommitmentOverrides,
            recurringCadenceHistory = recurringCadenceHistory,
            forecastSettledActivity = forecastSettledActivity,
            forecastRecurringCadenceHistory = forecastRecurringCadenceHistory,
            manualRecurringTemplates = manualRecurringTemplates,
            manualRecurringOccurrences = manualRecurringOccurrences,
            hiddenAccountIds = hiddenAccountIds,
            cardBillDueByAccountId = cardBillDueByAccountId,
            forecastToday =
                if (!isFinanceLocked && selectedTab == PassbookTab.OVERVIEW) {
                    PassbookActivityCalendarCalculator.localDateOf(referenceTimeMillis)
                } else {
                    null
                },
            calendarInputKey = buildCalendarAnalyticsInputKey(),
        )

    private fun buildCalendarAnalyticsInputKey(): PassbookCalendarAnalyticsInputKey? {
        if (isFinanceLocked ||
            selectedTab != PassbookTab.ACTIVITY ||
            activityViewMode != PassbookActivityViewMode.CALENDAR
        ) {
            return null
        }
        return PassbookCalendarAnalyticsInputKey(
            cardBillDueByAccountId = cardBillDueByAccountId,
            searchQuery = searchQuery,
            directionFilter = directionFilter,
            reconciliationFilter = reconciliationFilter,
            selectedCurrencyCode = selectedCurrencyCode,
            selectedTag = selectedTag,
            selectedPaymentRail = selectedPaymentRail,
            selectedCategoryKey = effectiveSelectedCategoryKey,
            selectedMerchantKey = selectedMerchantKey,
            selectedTrendYearMonth = selectedTrendYearMonth,
            selectedRecurringMerchantKey = selectedRecurringMerchantKey,
            minAmountPaise = minAmountPaise,
            maxAmountPaise = maxAmountPaise,
            calendarDisplayedYearMonth = calendarDisplayedYearMonth,
            selectedCalendarDate = selectedCalendarDate,
            today = PassbookActivityCalendarCalculator.localDateOf(referenceTimeMillis),
        )
    }

    val selectedTransaction: FinancialTransaction? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        selectedTransactionId?.let { targetId ->
            summary.allTransactions.firstOrNull { it.id == targetId }
                ?: loadedSelectedTransaction?.takeIf { it.id == targetId }
        }
    }

    val selectedSourceSms: PassbookSmsRecord? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val txn = selectedTransaction ?: return@lazy null
        loadedSelectedSourceSms?.takeIf { it.smsId == txn.sourceSmsId }
            ?: messages.firstOrNull { it.smsId == txn.sourceSmsId }
    }

    companion object {
        fun empty(
            referenceTimeMillis: Long = System.currentTimeMillis(),
            isFinanceLockEnabled: Boolean = false,
            isFinanceLocked: Boolean = false,
            isLoading: Boolean = false,
            loadErrorMessage: String? = null,
        ): PassbookUiState =
            PassbookUiState(
                messages = emptyList(),
                summary =
                    MonthlyPassbookSummary(
                        monthLabel = "",
                        netSpendPaise = 0L,
                        settledExpenseCount = 0,
                        excludedInternalTransferPaise = 0L,
                        excludedMandateCapPaise = 0L,
                        accounts = emptyList(),
                        openUpcomingMandates = emptyList(),
                        expiredMandates = emptyList(),
                        mandateRegistrations = emptyList(),
                        settledActivity = emptyList(),
                        allTransactions = emptyList(),
                        syncedReminders = emptyList(),
                        spendChartBuckets = emptyList(),
                    ),
                isFinanceLockEnabled = isFinanceLockEnabled,
                isFinanceLocked = isFinanceLocked,
                referenceTimeMillis = referenceTimeMillis,
                isLoading = isLoading,
                loadErrorMessage = loadErrorMessage,
            )
    }
}

@HiltViewModel
@Suppress("LongParameterList", "TooManyFunctions", "LargeClass")
class PassbookViewModel(
    initialReferenceTimeMillis: Long? = null,
    private val engine: PassbookLedgerEngine = PassbookLedgerEngine(),
    private val repository: OfflinePassbookRepository? = null,
    private val financeAuthSessionManager: FinanceAuthSessionManager = FinanceAuthSessionManager(),
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val categoryOverrideStore: PassbookCategoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
    private val budgetStore: PassbookBudgetStore = InMemoryPassbookBudgetStore(),
    private val localMetadataStore: PassbookLocalMetadataStore = InMemoryPassbookLocalMetadataStore(),
    private val customCategoryStore: PassbookCustomCategoryStore = InMemoryPassbookCustomCategoryStore(),
    private val reminderScheduleDao: ReminderScheduleDao? = null,
    private val ledgerDebounceMillis: Long = DEFAULT_LEDGER_DEBOUNCE_MILLIS,
    private val recurringCommitmentStore: PassbookRecurringCommitmentStore = InMemoryPassbookRecurringCommitmentStore(),
    private val passbookPrivacyPreferencesStore: PassbookPrivacyPreferencesStore? = null,
    private val savingsGoalStore: PassbookSavingsGoalStore = InMemoryPassbookSavingsGoalStore(),
    private val iouStore: PassbookIouStore = InMemoryPassbookIouStore(),
    private val netWorthStore: PassbookNetWorthStore = InMemoryPassbookNetWorthStore(),
    private val csvImportStore: PassbookCsvImportStore = InMemoryPassbookCsvImportStore(),
    private val manualRecurringStore: PassbookManualRecurringStore = InMemoryPassbookManualRecurringStore(),
    private val receiptAttachmentRepository: PassbookReceiptAttachmentRepository? = null,
    private val customSmsParserRuleRepository: CustomSmsParserRuleRepository? = null,
    private val scopedInboxRepository: ScopedInboxRepository? = null,
    private val vaultMembershipResolver: VaultMembershipResolver? = null,
) : ViewModel() {
    @Inject
    constructor(
        repository: OfflinePassbookRepository,
        engine: PassbookLedgerEngine,
        financeAuthSessionManager: FinanceAuthSessionManager,
        categoryOverrideStore: PassbookCategoryOverrideStore,
        budgetStore: PassbookBudgetStore,
        localMetadataStore: PassbookLocalMetadataStore,
        customCategoryStore: PassbookCustomCategoryStore,
        reminderScheduleDao: ReminderScheduleDao,
        recurringCommitmentStore: PassbookRecurringCommitmentStore,
        passbookPrivacyPreferencesStore: PassbookPrivacyPreferencesStore,
        savingsGoalStore: PassbookSavingsGoalStore,
        iouStore: PassbookIouStore,
        netWorthStore: PassbookNetWorthStore,
        csvImportStore: PassbookCsvImportStore,
        manualRecurringStore: PassbookManualRecurringStore,
        receiptAttachmentRepository: PassbookReceiptAttachmentRepository,
        customSmsParserRuleRepository: CustomSmsParserRuleRepository,
        scopedInboxRepository: ScopedInboxRepository,
        vaultMembershipResolver: VaultMembershipResolver,
    ) : this(
        initialReferenceTimeMillis = null,
        engine = engine,
        repository = repository,
        financeAuthSessionManager = financeAuthSessionManager,
        defaultDispatcher = Dispatchers.Default,
        ioDispatcher = Dispatchers.IO,
        categoryOverrideStore = categoryOverrideStore,
        budgetStore = budgetStore,
        localMetadataStore = localMetadataStore,
        customCategoryStore = customCategoryStore,
        reminderScheduleDao = reminderScheduleDao,
        ledgerDebounceMillis = DEFAULT_LEDGER_DEBOUNCE_MILLIS,
        recurringCommitmentStore = recurringCommitmentStore,
        passbookPrivacyPreferencesStore = passbookPrivacyPreferencesStore,
        savingsGoalStore = savingsGoalStore,
        iouStore = iouStore,
        netWorthStore = netWorthStore,
        csvImportStore = csvImportStore,
        manualRecurringStore = manualRecurringStore,
        receiptAttachmentRepository = receiptAttachmentRepository,
        customSmsParserRuleRepository = customSmsParserRuleRepository,
        scopedInboxRepository = scopedInboxRepository,
        vaultMembershipResolver = vaultMembershipResolver,
    )

    private data class LedgerTimeConfig(
        val pinnedReferenceTimeMillis: Long? = null,
        val monthLabelOverride: String? = null,
    )

    private data class LedgerMetadataSnapshot(
        val minTimestampMillis: Long?,
        val maxTimestampMillis: Long?,
        val availableYearMonths: List<YearMonth>,
    )

    private data class BaseLedgerState(
        val generation: Long,
        val summary: MonthlyPassbookSummary,
        val referenceTimeMillis: Long,
        val monthLabelOverride: String?,
        val overrides: Map<String, UserTransactionOverride>,
        val isHydrated: Boolean,
        val persistedAvailableYearMonths: List<YearMonth> = emptyList(),
        val recurringCadenceHistory: List<RecurringCadenceDebitProjection> = emptyList(),
        val forecastSettledActivity: List<FinancialTransaction>? = null,
        val forecastRecurringCadenceHistory: List<RecurringCadenceDebitProjection>? = null,
        val excludedIncomeSmsIds: Set<String> = emptySet(),
        val loadedLedgerWindowBounds: Pair<Long, Long>? = null,
    )

    private data class LocalSummaryAdjustments(
        val manualExpenses: List<ManualCashExpense>,
        val hiddenAccountIds: Set<String>,
        val financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
        val cashWalletOpeningBalance: CashWalletOpeningBalance? = null,
        val refundLinks: List<RefundLink> = emptyList(),
        val mergedDuplicateLinks: List<PassbookDuplicateMergeLink> = emptyList(),
        val dismissedDuplicatePairKeys: Set<String> = emptySet(),
        val inMemoryImportedTransactions: List<FinancialTransaction> = emptyList(),
        val offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
        val billedInrOverrideAnnotations: Map<String, TransactionAnnotation> = emptyMap(),
    )

    private data class AdjustedLedgerProjection(
        val base: BaseLedgerState,
        val local: LocalSummaryAdjustments,
        val summary: MonthlyPassbookSummary,
        val hiddenAccounts: List<FinancialAccountRef>,
        val mergedDuplicateEntries: List<PassbookMergedDuplicateEntry> = emptyList(),
        val duplicateCandidatePairs: List<PassbookDuplicateCandidatePair> = emptyList(),
        val forecastSettledActivity: List<FinancialTransaction>? = null,
    )

    internal var localAdjustmentRunner: (
        MonthlyPassbookSummary,
        List<ManualCashExpense>,
        Set<String>,
        Long,
        String?,
        Map<String, TransactionAnnotation>,
        Map<String, OfflineFxRate>,
    ) -> Pair<MonthlyPassbookSummary, List<FinancialAccountRef>> = {
        base,
        expenses,
        hiddenIds,
        refTime,
        monthLabel,
        annotations,
        offlineFxRates,
        ->
        applyLocalAdjustmentsToSummary(
            baseSummary = base,
            manualExpenses = expenses,
            hiddenAccountIds = hiddenIds,
            referenceTimeMillis = refTime,
            monthLabelOverride = monthLabel,
            financialMonthStartDay = localMetadataStore.financialMonthStartDay.value,
            cashWalletOpeningBalance = localMetadataStore.cashWalletOpeningBalance.value,
            annotations = annotations,
            offlineFxRates = offlineFxRates,
        )
    }

    private val timeConfigFlow = MutableStateFlow(LedgerTimeConfig(pinnedReferenceTimeMillis = initialReferenceTimeMillis))
    private val periodScopeFlow = MutableStateFlow<PassbookPeriodScope>(PassbookPeriodScope.Month)

    @Volatile
    private var latestPersistedSnapshot: PersistedLedgerSnapshot? = null

    @Volatile
    private var hasManualHideBalancesToggle: Boolean = false

    private data class FullSettledExportCacheKey(
        val ledgerRevision: Long,
        val baseGeneration: Long,
        val csvBatches: List<CsvImportBatchSummary>,
        val manualCashExpenses: List<ManualCashExpense>,
        val hiddenAccountIds: Set<String>,
        val mergedDuplicateLinks: List<PassbookDuplicateMergeLink>,
    )

    private data class FullSettledExportSnapshotEntry(
        val key: FullSettledExportCacheKey,
        val createdAtNanos: Long,
        val deferred: Deferred<List<FinancialTransaction>>,
    )

    private val baseSummaryGeneration = AtomicLong(0L)
    private val exportLedgerRevision = AtomicLong(0L)
    private val fullSettledExportCacheLock = Any()
    private var pendingFullSettledExportSnapshot: FullSettledExportSnapshotEntry? = null
    internal var exportSnapshotClockNanos: () -> Long = System::nanoTime
    private val bulkFeedbackSequence = AtomicLong(0L)
    private val initialEmptyBaseSummary = PassbookUiState.empty().summary
    private val initialEffectiveRefTime = initialReferenceTimeMillis ?: System.currentTimeMillis()
    private val baseSummaryFlow =
        MutableStateFlow(
            BaseLedgerState(
                generation = 0L,
                summary = initialEmptyBaseSummary,
                referenceTimeMillis = initialEffectiveRefTime,
                monthLabelOverride = null,
                overrides = emptyMap(),
                isHydrated = repository == null,
            ),
        )

    @Volatile
    private var lastAppliedAdjustmentKey: Pair<Long, LocalSummaryAdjustments>? = null

    private var ledgerLoadJob: Job? = null
    private var sourceSmsLookupJob: Job? = null
    private var allMessagesLoadJob: Job? = null
    private var fullSettledExportCountJob: Job? = null
    private var csvImportLoadJob: Job? = null
    private var csvMappingPreviewJob: Job? = null
    private var customSmsDiagnosticsJob: Job? = null

    @Volatile
    internal var cachedCsvImportRecords: List<CsvStreamRecord> = emptyList()
        private set

    @Volatile
    internal var cachedQifImportRecords: List<QifRawRecord> = emptyList()
        private set

    @Volatile
    internal var cachedCsvImportFileName: String = ""
        private set

    @Volatile
    internal var cachedCsvDuplicateIndex: PassbookCsvImportEngine.DuplicateLookupIndex? = null
        private set

    @Volatile
    internal var cachedCsvDuplicateScope: PassbookCsvImportEngine.DuplicateQueryScope? = null
        private set

    internal val netWorthSnapshotSyncActionBuildCount = AtomicInteger(0)

    private val _uiState: MutableStateFlow<PassbookUiState> =
        MutableStateFlow(
            run {
                val initialHydrated = financeAuthSessionManager.isAuthStateHydrated.value
                val initialHasReadError = financeAuthSessionManager.hasPinStorageReadError.value
                val initialLockEnabled = financeAuthSessionManager.isFinanceLockEnabled.value || initialHasReadError
                val initialLocked =
                    !initialHydrated || (initialLockEnabled && !financeAuthSessionManager.isFinanceUnlocked.value)
                val baseEmpty =
                    PassbookUiState.empty(
                        referenceTimeMillis = initialEffectiveRefTime,
                        isFinanceLockEnabled = initialLockEnabled,
                        isFinanceLocked = initialLocked,
                        isLoading = repository != null && !initialLocked,
                    )
                val initialManualExpenses = localMetadataStore.manualCashExpenses.value
                val initialHiddenAccountIds = localMetadataStore.hiddenAccountIds.value
                val initialFinancialMonthStartDay = localMetadataStore.financialMonthStartDay.value
                val initialCashWalletOpeningBalance = localMetadataStore.cashWalletOpeningBalance.value
                val initialRefundLinks = localMetadataStore.refundLinks.value
                val initialMergedDuplicateLinks = localMetadataStore.mergedDuplicateLinks.value
                val initialDismissedDuplicatePairKeys = localMetadataStore.dismissedDuplicatePairKeys.value
                val initialOfflineFxRates = localMetadataStore.offlineFxRates.value
                val initialBilledInrOverrideAnnotations =
                    projectBilledInrOverrideAnnotations(localMetadataStore.annotations.value)
                val (mergedSummary, hiddenAccounts) =
                    if (initialLocked) {
                        baseEmpty.summary to emptyList()
                    } else {
                        val (rawAdjusted, rawHidden) =
                            localAdjustmentRunner(
                                baseEmpty.summary,
                                initialManualExpenses,
                                initialHiddenAccountIds,
                                initialEffectiveRefTime,
                                null,
                                initialBilledInrOverrideAnnotations,
                                initialOfflineFxRates,
                            )
                        val dedupedSummary =
                            excludeMergedDuplicatesFromSummary(
                                baseSummary = rawAdjusted,
                                mergedDroppedTransactionIds =
                                    PassbookDuplicateMatcher.droppedTransactionIds(initialMergedDuplicateLinks),
                                referenceTimeMillis = initialEffectiveRefTime,
                                monthLabelOverride = null,
                                financialMonthStartDay = initialFinancialMonthStartDay,
                                annotations = initialBilledInrOverrideAnnotations,
                                offlineFxRates = initialOfflineFxRates,
                            )
                        (dedupedSummary to rawHidden).also {
                            lastAppliedAdjustmentKey =
                                0L to
                                LocalSummaryAdjustments(
                                    manualExpenses = initialManualExpenses,
                                    hiddenAccountIds = initialHiddenAccountIds,
                                    financialMonthStartDay = initialFinancialMonthStartDay,
                                    cashWalletOpeningBalance = initialCashWalletOpeningBalance,
                                    refundLinks = initialRefundLinks,
                                    mergedDuplicateLinks = initialMergedDuplicateLinks,
                                    dismissedDuplicatePairKeys = initialDismissedDuplicatePairKeys,
                                    offlineFxRates = initialOfflineFxRates,
                                    billedInrOverrideAnnotations = initialBilledInrOverrideAnnotations,
                                )
                        }
                    }
                val initialDuplicatePairs =
                    if (initialLocked) {
                        emptyList()
                    } else {
                        PassbookDuplicateMatcher.findLiveDuplicatePairs(
                            transactions = mergedSummary.settledActivity,
                            mergedLinks = initialMergedDuplicateLinks,
                            dismissedPairKeys = initialDismissedDuplicatePairKeys,
                        )
                    }
                baseEmpty.copy(
                    summary = mergedSummary,
                    categoryOverrides = categoryOverrideStore.overrides.value,
                    categoryKeyOverrides = categoryOverrideStore.keyOverrides.value,
                    customCategories = customCategoryStore.customCategories.value,
                    customCategoryGroups = customCategoryStore.customCategoryGroups.value,
                    merchantCategoryRules = customCategoryStore.merchantRules.value,
                    merchantPatternRules = customCategoryStore.merchantPatternRules.value,
                    exactMerchantRuleActions = customCategoryStore.exactMerchantRuleActions.value,
                    merchantRuleLabels = customCategoryStore.merchantRuleLabels.value,
                    budgetConfigs = budgetStore.budgets.value,
                    budgetWarningThresholdsByScope = budgetStore.warningThresholdsByScope.value,
                    budgetAlertNotificationsEnabled = budgetStore.budgetAlertNotificationsEnabled.value,
                    recurringCommitmentOverrides = recurringCommitmentStore.overrides.value,
                    recurringRenewalAlertsEnabled = recurringCommitmentStore.renewalAlertNotificationsEnabled.value,
                    recurringRenewalDefaultLeadDays = recurringCommitmentStore.renewalAlertDefaultLeadDays.value,
                    manualRecurringTemplates = manualRecurringStore.templates.value,
                    manualRecurringOccurrences = manualRecurringStore.occurrences.value,
                    savingsGoals = savingsGoalStore.goals.value,
                    savingsGoalContributions = savingsGoalStore.contributions.value,
                    savingsGoalLinks = savingsGoalStore.links.value,
                    iouEntries = iouStore.entries.value,
                    iouSettlementLinks = iouStore.settlementLinks.value,
                    manualAccounts = netWorthStore.manualAccounts.value,
                    netWorthSnapshots = netWorthStore.snapshots.value,
                    manualCashExpenses = initialManualExpenses,
                    transactionAnnotations = localMetadataStore.annotations.value,
                    reconciliationCheckpoints = localMetadataStore.reconciliationCheckpoints.value,
                    savedFilterPresets = localMetadataStore.savedFilterPresets.value,
                    offlineFxRates = localMetadataStore.offlineFxRates.value,
                    refundLinks = localMetadataStore.refundLinks.value,
                    mergedDuplicateLinks = initialMergedDuplicateLinks,
                    dismissedDuplicatePairKeys = initialDismissedDuplicatePairKeys,
                    duplicateCandidatePairs = initialDuplicatePairs,
                    hiddenAccountIds = initialHiddenAccountIds,
                    hiddenAccounts = hiddenAccounts,
                    accountNicknames = localMetadataStore.accountNicknames.value,
                    cashWalletOpeningBalance = initialCashWalletOpeningBalance,
                    financialMonthStartDay = initialFinancialMonthStartDay,
                    precomputedAnalytics = if (initialLocked) null else PassbookAnalyticsSnapshot(),
                )
            },
        )
    val uiState: StateFlow<PassbookUiState> = _uiState.asStateFlow()

    init {
        observeAuthState()
        observeAuxiliaryStores()
        observeCustomSmsParserRules()
        observePassbookPrivacyPreferences()
        observeLocalSummaryAdjustments()
        observeCardBillReminders()
        observeAnalyticsPrecomputation()
        processDueManualRecurringOccurrences()
        if (repository != null && !_uiState.value.isFinanceLocked) {
            startObservingLedger()
        }
    }

    private fun observeAnalyticsPrecomputation() {
        viewModelScope.launch(defaultDispatcher) {
            _uiState
                .distinctUntilChangedBy { it.toAnalyticsInputKey() }
                .collectLatest { state ->
                    if (state.isFinanceLocked) {
                        return@collectLatest
                    }
                    val inputKey = state.toAnalyticsInputKey()
                    val coroutineContext = currentCoroutineContext()
                    val snapshot =
                        state.derivedCache.precomputeAnalytics(
                            state = state,
                            onBeforeSlice = { coroutineContext.ensureActive() },
                        )
                    coroutineContext.ensureActive()
                    _uiState.update { current ->
                        if (
                            current.isFinanceLocked ||
                            current.toAnalyticsInputKey() != inputKey ||
                            current.precomputedAnalytics == snapshot
                        ) {
                            current
                        } else {
                            current.copy(precomputedAnalytics = snapshot)
                        }
                    }
                }
        }
    }

    private fun observePassbookPrivacyPreferences() {
        val store = passbookPrivacyPreferencesStore ?: return
        viewModelScope.launch {
            store.observeHideBalancesDefault().collect { hideByDefault ->
                if (!hasManualHideBalancesToggle) {
                    _uiState.update { current ->
                        if (current.hideBalances == hideByDefault) {
                            current
                        } else {
                            current.copy(hideBalances = hideByDefault)
                        }
                    }
                }
            }
        }
    }

    private fun observeVaultSnapshotOrFailClosed(): Flow<VaultMembershipSnapshot?> {
        val resolver = vaultMembershipResolver ?: return flowOf(VaultMembershipSnapshot.EMPTY)
        return resolver
            .observeSnapshot()
            .map<VaultMembershipSnapshot, VaultMembershipSnapshot?> { it }
            .catch { throwable ->
                if (throwable is CancellationException) throw throwable
                emit(null)
            }
    }

    private fun observeCardBillReminders() {
        val dao = reminderScheduleDao ?: return
        viewModelScope.launch(defaultDispatcher) {
            val accountsAndTxnsFlow =
                _uiState
                    .map { it.summary.accounts to it.summary.settledActivity }
                    .distinctUntilChanged()
            val remindersFlow =
                combine(
                    dao.observeNonDismissedRemindersWithSchedules().catch { throwable ->
                        if (throwable is CancellationException) throw throwable
                        emit(emptyList())
                    },
                    observeVaultSnapshotOrFailClosed(),
                ) { reminders, vaultSnapshot ->
                    if (vaultSnapshot == null) {
                        emptyList()
                    } else if (vaultSnapshot.isEmpty || reminders.isEmpty()) {
                        reminders
                    } else {
                        reminders.filterNot { bundle ->
                            vaultSnapshot.isVaulted(
                                threadId = bundle.reminder.sourceThreadId,
                                normalizedSenderKey = bundle.reminder.normalizedSenderKey,
                                senderAddress = bundle.reminder.conversationSender,
                            )
                        }
                    }
                }.distinctUntilChanged()
            combine(
                remindersFlow,
                accountsAndTxnsFlow,
            ) { reminders: List<ReminderWithSchedules>, (accounts, settledActivity) ->
                PassbookCardBillDueMatcher.matchCardBills(
                    accounts = accounts,
                    reminders = reminders,
                    transactions = settledActivity,
                )
            }.distinctUntilChanged().collect { matchedBills ->
                _uiState.update { current ->
                    if (current.cardBillDueByAccountId == matchedBills) {
                        current
                    } else {
                        current.copy(cardBillDueByAccountId = matchedBills)
                    }
                }
            }
        }
    }

    private fun observeAuthState() {
        viewModelScope.launch {
            combine(
                financeAuthSessionManager.isAuthStateHydrated,
                financeAuthSessionManager.isFinanceLockEnabled,
                financeAuthSessionManager.isFinanceUnlocked,
                financeAuthSessionManager.hasPinStorageReadError,
            ) { hydrated, lockEnabled, unlocked, hasReadError ->
                val effectiveLockEnabled = lockEnabled || hasReadError
                effectiveLockEnabled to (!hydrated || (effectiveLockEnabled && !unlocked))
            }.distinctUntilChanged().collect { (lockEnabled, locked) ->
                applyAuthStateUpdate(lockEnabled = lockEnabled, locked = locked)
            }
        }
    }

    private fun cancelJobsOnFinanceLock() {
        ledgerLoadJob?.cancel()
        ledgerLoadJob = null
        allMessagesLoadJob?.cancel()
        sourceSmsLookupJob?.cancel()
        fullSettledExportCountJob?.cancel()
        fullSettledExportCountJob = null
        clearPendingFullSettledExportSnapshot(cancel = true)
        customSmsDiagnosticsJob?.cancel()
        customSmsDiagnosticsJob = null
        clearCsvImportSession()
    }

    private fun applyAuthStateUpdate(
        lockEnabled: Boolean,
        locked: Boolean,
    ) {
        if (locked) {
            cancelJobsOnFinanceLock()
        }
        val shouldStartLedger = !locked && repository != null && ledgerLoadJob?.isActive != true
        val shouldShowLoadingOnUnlock = shouldStartLedger && !baseSummaryFlow.value.isHydrated
        _uiState.update { current ->
            val nextIsLoading =
                when {
                    shouldShowLoadingOnUnlock -> true
                    locked -> false
                    else -> current.isLoading
                }
            if (locked) {
                buildLockedUiState(current, lockEnabled, nextIsLoading)
            } else {
                current.copy(
                    isFinanceLockEnabled = lockEnabled,
                    isFinanceLocked = false,
                    isLoading = nextIsLoading,
                )
            }
        }
        if (shouldStartLedger) startObservingLedger(showLoading = shouldShowLoadingOnUnlock)
        if (!locked) processDueManualRecurringOccurrences()
    }

    private fun buildLockedUiState(
        current: PassbookUiState,
        lockEnabled: Boolean,
        nextIsLoading: Boolean,
    ): PassbookUiState =
        current.copy(
            isFinanceLockEnabled = lockEnabled,
            isFinanceLocked = true,
            isLoading = nextIsLoading,
            selectedTransactionId = null,
            selectedTransactionIds = emptySet(),
            isActivitySelectionModeActive = false,
            pendingBulkActionFeedback = null,
            pendingMergeUndoStack = emptyList(),
            pendingDuplicateMergeError = null,
            mergedDuplicateEntries = emptyList(),
            duplicateCandidatePairs = emptyList(),
            loadedSelectedTransaction = null,
            loadedSelectedSourceSms = null,
            unavailableSelectedTransactionId = null,
            highlightedSmsId = null,
            showExportCsvDialog = false,
            fullSettledExportCount = null,
            uncapturedSenderGroups = emptyList(),
            recentLocalSmsForTester = emptyList(),
            isLoadingCustomSmsDiagnostics = false,
            csvImportState =
                current.csvImportState.copy(
                    isSheetVisible = false,
                    step = CsvImportWizardStep.HOME,
                    isBusy = false,
                    preview = null,
                    lastCommitResult = null,
                    lastCommitErrors = emptyList(),
                    feedback = null,
                ),
            messages = emptyList(),
            persistedExcludedIncomeSmsIds = emptySet(),
            precomputedAnalytics = null,
        )

    private fun observeIouStore() {
        viewModelScope.launch {
            iouStore.entries.collect { entries ->
                _uiState.update { current ->
                    if (current.iouEntries == entries) current else current.copy(iouEntries = entries)
                }
            }
        }
        viewModelScope.launch {
            iouStore.settlementLinks.collect { links ->
                _uiState.update { current ->
                    if (current.iouSettlementLinks == links) {
                        current
                    } else {
                        current.copy(iouSettlementLinks = links)
                    }
                }
            }
        }
    }

    private data class NetWorthObservationKey(
        val isFinanceLocked: Boolean,
        val isLoading: Boolean,
        val accounts: List<FinancialAccountRef>,
        val hiddenAccountIds: Set<String>,
        val cardBillDueByAccountId: Map<String, CardBillDueSummary>,
        val manualAccounts: List<PassbookManualAccount>,
        val monthKey: String,
    )

    private sealed interface NetWorthSnapshotSyncAction {
        data class Record(
            val monthKey: String,
            val liquidAssetsPaise: Long,
            val manualAssetsPaise: Long,
            val cardDuesPaise: Long,
            val manualLiabilitiesPaise: Long,
        ) : NetWorthSnapshotSyncAction

        data class Delete(
            val monthKey: String,
        ) : NetWorthSnapshotSyncAction
    }

    private fun observeNetWorthStore() {
        val netWorthUiHydrated = MutableStateFlow(netWorthStore.isHydrated.value)
        viewModelScope.launch {
            combine(
                netWorthStore.manualAccounts,
                netWorthStore.snapshots,
                netWorthStore.isHydrated,
            ) { accounts, snapshots, hydrated ->
                Triple(accounts, snapshots, hydrated)
            }.collect { (accounts, snapshots, hydrated) ->
                _uiState.update { current ->
                    if (current.manualAccounts == accounts && current.netWorthSnapshots == snapshots) {
                        current
                    } else {
                        current.copy(
                            manualAccounts = accounts,
                            netWorthSnapshots = snapshots,
                        )
                    }
                }
                netWorthUiHydrated.value = hydrated
            }
        }
        viewModelScope.launch {
            combine(
                _uiState.distinctUntilChangedBy { state ->
                    NetWorthObservationKey(
                        isFinanceLocked = state.isFinanceLocked,
                        isLoading = state.isLoading,
                        accounts = state.summary.accounts,
                        hiddenAccountIds = state.hiddenAccountIds,
                        cardBillDueByAccountId = state.cardBillDueByAccountId,
                        manualAccounts = state.manualAccounts,
                        monthKey = formatNetWorthMonthKey(state.referenceTimeMillis),
                    )
                },
                baseSummaryFlow.map { it.isHydrated }.distinctUntilChanged(),
                netWorthUiHydrated,
            ) { state, isLedgerHydrated, isNetWorthStoreHydrated ->
                buildNetWorthSnapshotSyncAction(
                    state = state,
                    isLedgerHydrated = isLedgerHydrated,
                    isNetWorthStoreHydrated = isNetWorthStoreHydrated,
                )
            }.distinctUntilChanged().collect { action ->
                applyNetWorthSnapshotSyncAction(
                    action = action,
                    capturedAtEpochMillis = _uiState.value.referenceTimeMillis,
                )
            }
        }
    }

    private fun buildNetWorthSnapshotSyncAction(
        state: PassbookUiState,
        isLedgerHydrated: Boolean,
        isNetWorthStoreHydrated: Boolean,
    ): NetWorthSnapshotSyncAction? {
        netWorthSnapshotSyncActionBuildCount.incrementAndGet()
        if (state.isFinanceLocked || isFinanceCurrentlyLocked()) return null
        val monthKey = formatNetWorthMonthKey(state.referenceTimeMillis)
        val summary = state.netWorthSummary
        return when {
            summary.hasAnyData ->
                NetWorthSnapshotSyncAction.Record(
                    monthKey = monthKey,
                    liquidAssetsPaise = summary.liquidAssetsPaise,
                    manualAssetsPaise = summary.manualAssetsPaise,
                    cardDuesPaise = summary.cardDuesPaise,
                    manualLiabilitiesPaise = summary.manualLiabilitiesPaise,
                )
            state.isLoading || !isLedgerHydrated || !isNetWorthStoreHydrated -> null
            else -> NetWorthSnapshotSyncAction.Delete(monthKey = monthKey)
        }
    }

    private fun applyNetWorthSnapshotSyncAction(
        action: NetWorthSnapshotSyncAction?,
        capturedAtEpochMillis: Long,
    ) {
        when (action) {
            is NetWorthSnapshotSyncAction.Record -> {
                netWorthStore.recordMonthlySnapshot(
                    monthKey = action.monthKey,
                    liquidAssetsPaise = action.liquidAssetsPaise,
                    manualAssetsPaise = action.manualAssetsPaise,
                    cardDuesPaise = action.cardDuesPaise,
                    manualLiabilitiesPaise = action.manualLiabilitiesPaise,
                    capturedAtEpochMillis = capturedAtEpochMillis,
                )
            }
            is NetWorthSnapshotSyncAction.Delete -> {
                netWorthStore.deleteMonthlySnapshot(monthKey = action.monthKey)
            }
            null -> Unit
        }
    }

    private fun syncNetWorthStateAndRecordSnapshot() {
        val latestAccounts = netWorthStore.manualAccounts.value
        _uiState.update { current ->
            if (current.manualAccounts == latestAccounts) {
                current
            } else {
                current.copy(manualAccounts = latestAccounts)
            }
        }
        val state = _uiState.value
        applyNetWorthSnapshotSyncAction(
            action =
                buildNetWorthSnapshotSyncAction(
                    state = state,
                    isLedgerHydrated = baseSummaryFlow.value.isHydrated,
                    isNetWorthStoreHydrated = netWorthStore.isHydrated.value,
                ),
            capturedAtEpochMillis = state.referenceTimeMillis,
        )
        val latestSnapshots = netWorthStore.snapshots.value
        _uiState.update { current ->
            if (current.netWorthSnapshots == latestSnapshots) {
                current
            } else {
                current.copy(netWorthSnapshots = latestSnapshots)
            }
        }
    }

    @Suppress("LongMethod")
    private fun observeCustomCategoryStore() {
        viewModelScope.launch {
            customCategoryStore.customCategories.collect { customCategories ->
                _uiState.update { current ->
                    if (current.customCategories == customCategories) {
                        current
                    } else {
                        current.copy(customCategories = customCategories)
                    }
                }
            }
        }
        viewModelScope.launch {
            customCategoryStore.customCategoryGroups.collect { customCategoryGroups ->
                _uiState.update { current ->
                    if (current.customCategoryGroups == customCategoryGroups) {
                        current
                    } else {
                        current.copy(customCategoryGroups = customCategoryGroups)
                    }
                }
            }
        }
        viewModelScope.launch {
            customCategoryStore.merchantRules.collect { merchantRules ->
                _uiState.update { current ->
                    if (current.merchantCategoryRules == merchantRules) {
                        current
                    } else {
                        current.copy(merchantCategoryRules = merchantRules)
                    }
                }
            }
        }
        viewModelScope.launch {
            customCategoryStore.exactMerchantRuleActions.collect { exactActions ->
                _uiState.update { current ->
                    if (current.exactMerchantRuleActions == exactActions) {
                        current
                    } else {
                        current.copy(exactMerchantRuleActions = exactActions)
                    }
                }
            }
        }
        viewModelScope.launch {
            customCategoryStore.merchantPatternRules.collect { patternRules ->
                _uiState.update { current ->
                    if (current.merchantPatternRules == patternRules) {
                        current
                    } else {
                        current.copy(merchantPatternRules = patternRules)
                    }
                }
            }
        }
        viewModelScope.launch {
            customCategoryStore.merchantRuleLabels.collect { ruleLabels ->
                _uiState.update { current ->
                    if (current.merchantRuleLabels == ruleLabels) {
                        current
                    } else {
                        current.copy(merchantRuleLabels = ruleLabels)
                    }
                }
            }
        }
    }

    private fun observeRecurringRenewalAlertSettings() {
        viewModelScope.launch {
            recurringCommitmentStore.renewalAlertNotificationsEnabled.collect { enabled ->
                _uiState.update { current ->
                    if (current.recurringRenewalAlertsEnabled == enabled) {
                        current
                    } else {
                        current.copy(recurringRenewalAlertsEnabled = enabled)
                    }
                }
            }
        }
        viewModelScope.launch {
            recurringCommitmentStore.renewalAlertDefaultLeadDays.collect { leadDays ->
                _uiState.update { current ->
                    if (current.recurringRenewalDefaultLeadDays == leadDays) {
                        current
                    } else {
                        current.copy(recurringRenewalDefaultLeadDays = leadDays)
                    }
                }
            }
        }
    }

    @Suppress("LongMethod")
    private fun observeAuxiliaryStores() {
        viewModelScope.launch {
            categoryOverrideStore.overrides.collect { overrides ->
                _uiState.update { current ->
                    if (current.categoryOverrides == overrides) current else current.copy(categoryOverrides = overrides)
                }
            }
        }
        viewModelScope.launch {
            categoryOverrideStore.keyOverrides.collect { keyOverrides ->
                _uiState.update { current ->
                    if (current.categoryKeyOverrides == keyOverrides) {
                        current
                    } else {
                        current.copy(categoryKeyOverrides = keyOverrides)
                    }
                }
            }
        }
        observeCustomCategoryStore()
        viewModelScope.launch {
            budgetStore.budgets.collect { budgets ->
                _uiState.update { current ->
                    if (current.budgetConfigs == budgets) current else current.copy(budgetConfigs = budgets)
                }
            }
        }
        viewModelScope.launch {
            budgetStore.warningThresholdsByScope.collect { thresholds ->
                _uiState.update { current ->
                    if (current.budgetWarningThresholdsByScope == thresholds) {
                        current
                    } else {
                        current.copy(budgetWarningThresholdsByScope = thresholds)
                    }
                }
            }
        }
        viewModelScope.launch {
            recurringCommitmentStore.overrides.collect { overrides ->
                _uiState.update { current ->
                    if (current.recurringCommitmentOverrides == overrides) {
                        current
                    } else {
                        current.copy(recurringCommitmentOverrides = overrides)
                    }
                }
            }
        }
        observeRecurringRenewalAlertSettings()
        viewModelScope.launch {
            savingsGoalStore.goals.collect { goals ->
                _uiState.update { current ->
                    if (current.savingsGoals == goals) current else current.copy(savingsGoals = goals)
                }
            }
        }
        viewModelScope.launch {
            savingsGoalStore.contributions.collect { contributions ->
                _uiState.update { current ->
                    if (current.savingsGoalContributions == contributions) {
                        current
                    } else {
                        current.copy(savingsGoalContributions = contributions)
                    }
                }
            }
        }
        viewModelScope.launch {
            savingsGoalStore.links.collect { links ->
                _uiState.update { current ->
                    if (current.savingsGoalLinks == links) {
                        current
                    } else {
                        current.copy(savingsGoalLinks = links)
                    }
                }
            }
        }
        observeIouStore()
        observeNetWorthStore()
        observeCsvImportStore()
        observeManualRecurringStore()
        viewModelScope.launch {
            budgetStore.budgetAlertNotificationsEnabled.collect { enabled ->
                _uiState.update { current ->
                    if (current.budgetAlertNotificationsEnabled == enabled) {
                        current
                    } else {
                        current.copy(budgetAlertNotificationsEnabled = enabled)
                    }
                }
            }
        }
        viewModelScope.launch {
            localMetadataStore.annotations.collect { annotations ->
                _uiState.update { current ->
                    if (current.transactionAnnotations == annotations) {
                        current
                    } else {
                        current.copy(transactionAnnotations = annotations)
                    }
                }
            }
        }
        observeReconciliationCheckpoints()
        observeSavedFilterPresets()
        observeOfflineFxRates()
        viewModelScope.launch {
            localMetadataStore.accountNicknames.collect { nicknames ->
                _uiState.update { current ->
                    if (current.accountNicknames == nicknames) current else current.copy(accountNicknames = nicknames)
                }
            }
        }
        viewModelScope.launch {
            localMetadataStore.refundLinks.collect { refundLinks ->
                _uiState.update { current ->
                    if (current.refundLinks == refundLinks) current else current.copy(refundLinks = refundLinks)
                }
            }
        }
        viewModelScope.launch {
            localMetadataStore.financialMonthStartDay.collect { startDay ->
                val normalized = SmsDateFormatter.normalizeFinancialMonthStartDay(startDay)
                _uiState.update { current ->
                    if (current.financialMonthStartDay == normalized) {
                        current
                    } else {
                        current.copy(financialMonthStartDay = normalized)
                    }
                }
            }
        }
    }

    private fun observeReconciliationCheckpoints() {
        viewModelScope.launch {
            localMetadataStore.reconciliationCheckpoints.collect { checkpoints ->
                _uiState.update { current ->
                    if (current.reconciliationCheckpoints == checkpoints) {
                        current
                    } else {
                        current.copy(reconciliationCheckpoints = checkpoints)
                    }
                }
            }
        }
    }

    private fun observeSavedFilterPresets() {
        viewModelScope.launch {
            localMetadataStore.savedFilterPresets.collect { presets ->
                _uiState.update { current ->
                    if (current.savedFilterPresets == presets) {
                        current
                    } else {
                        current.copy(savedFilterPresets = presets)
                    }
                }
            }
        }
    }

    private fun observeOfflineFxRates() {
        viewModelScope.launch {
            localMetadataStore.offlineFxRates.collect { rates ->
                _uiState.update { current ->
                    if (current.offlineFxRates == rates) current else current.copy(offlineFxRates = rates)
                }
            }
        }
    }

    @Suppress("LongMethod")
    private fun observeLocalSummaryAdjustments() {
        viewModelScope.launch(defaultDispatcher) {
            val baseLocalFlow =
                combine(
                    localMetadataStore.manualCashExpenses,
                    localMetadataStore.hiddenAccountIds,
                    localMetadataStore.financialMonthStartDay,
                    localMetadataStore.cashWalletOpeningBalance,
                    localMetadataStore.refundLinks,
                ) { manualExpenses, hiddenAccountIds, financialMonthStartDay, cashWalletOpeningBalance, refundLinks ->
                    LocalSummaryAdjustments(
                        manualExpenses = manualExpenses,
                        hiddenAccountIds = hiddenAccountIds,
                        financialMonthStartDay =
                            SmsDateFormatter.normalizeFinancialMonthStartDay(financialMonthStartDay),
                        cashWalletOpeningBalance = cashWalletOpeningBalance,
                        refundLinks = refundLinks,
                    )
                }.distinctUntilChanged()

            val fxBilledInrOverridesFlow =
                localMetadataStore.annotations
                    .map(::projectBilledInrOverrideAnnotations)
                    .distinctUntilChanged()

            val duplicateAwareLocalFlow =
                combine(
                    baseLocalFlow,
                    localMetadataStore.mergedDuplicateLinks,
                    localMetadataStore.dismissedDuplicatePairKeys,
                    localMetadataStore.offlineFxRates,
                    fxBilledInrOverridesFlow,
                ) { local, mergedLinks, dismissedKeys, offlineFxRates, billedInrOverrideAnnotations ->
                    local.copy(
                        mergedDuplicateLinks = mergedLinks,
                        dismissedDuplicatePairKeys = dismissedKeys,
                        offlineFxRates = offlineFxRates,
                        billedInrOverrideAnnotations = billedInrOverrideAnnotations,
                    )
                }.distinctUntilChanged()

            val localAdjustmentsFlow =
                if (repository == null) {
                    combine(
                        duplicateAwareLocalFlow,
                        csvImportStore.observeAllTransactions().map { records -> records.map { it.transaction } },
                    ) { local, importedTxns ->
                        local.copy(inMemoryImportedTransactions = importedTxns)
                    }.distinctUntilChanged()
                } else {
                    duplicateAwareLocalFlow
                }

            val isLockedFlow = _uiState.map { it.isFinanceLocked }.distinctUntilChanged()
            combine(baseSummaryFlow, localAdjustmentsFlow, isLockedFlow) { base, local, isLocked ->
                Triple(base, local, isLocked)
            }.collectLatest { (base, local, isLocked) ->
                if (isLocked) {
                    return@collectLatest
                }
                val applied = lastAppliedAdjustmentKey
                val key = base.generation to local
                if (applied != null && (base.generation < applied.first || applied == key)) {
                    return@collectLatest
                }
                val (baseAdjusted, hiddenAccounts) = runLocalSummaryAdjustments(base, local)
                val visibleInMemoryImported =
                    PassbookDuplicateMatcher.excludeMergedDuplicates(
                        transactions = local.inMemoryImportedTransactions,
                        mergedLinks = local.mergedDuplicateLinks,
                    )
                val adjustedSummary =
                    if (visibleInMemoryImported.isNotEmpty()) {
                        mergeImportedCsvIntoSummary(
                            baseSummary = baseAdjusted,
                            importedTransactions = visibleInMemoryImported,
                            hiddenAccountIds = local.hiddenAccountIds,
                            referenceTimeMillis = base.referenceTimeMillis,
                            monthLabelOverride = base.monthLabelOverride,
                            financialMonthStartDay = local.financialMonthStartDay,
                            annotations = local.billedInrOverrideAnnotations,
                            offlineFxRates = local.offlineFxRates,
                        )
                    } else {
                        baseAdjusted
                    }
                val duplicateCandidatePairs =
                    PassbookDuplicateMatcher.findLiveDuplicatePairs(
                        transactions = adjustedSummary.settledActivity,
                        mergedLinks = local.mergedDuplicateLinks,
                        dismissedPairKeys = local.dismissedDuplicatePairKeys,
                    )
                val mergedDuplicateEntries =
                    resolveMergedDuplicateEntries(
                        mergedLinks = local.mergedDuplicateLinks,
                        baseTransactions = base.summary.allTransactions,
                        inMemoryImportedTransactions = local.inMemoryImportedTransactions,
                        visibleTransactions = adjustedSummary.allTransactions,
                    )
                val adjustedForecastSettledActivity =
                    applyLocalAdjustmentsToForecastSettledActivity(
                        baseForecastSettledActivity = base.forecastSettledActivity,
                        local = local,
                    )
                applyAdjustedLedgerProjection(
                    AdjustedLedgerProjection(
                        base = base,
                        local = local,
                        summary = adjustedSummary,
                        hiddenAccounts = hiddenAccounts,
                        mergedDuplicateEntries = mergedDuplicateEntries,
                        duplicateCandidatePairs = duplicateCandidatePairs,
                        forecastSettledActivity = adjustedForecastSettledActivity,
                    ),
                )
            }
        }
    }

    private fun applyAdjustedLedgerProjection(projection: AdjustedLedgerProjection) {
        val candidateBase = _uiState.value
        if (candidateBase.isFinanceLocked) {
            return
        }
        val applied = lastAppliedAdjustmentKey
        val nextKey = projection.base.generation to projection.local
        if (applied != null && (projection.base.generation < applied.first || applied == nextKey)) {
            return
        }
        lastAppliedAdjustmentKey = nextKey
        val candidateNext = buildAdjustedLedgerState(candidateBase, projection)
        val precomputedInputKey = candidateNext.toAnalyticsInputKey()
        val precomputedSnapshot =
            if (candidateNext.isFinanceLocked) {
                null
            } else {
                candidateNext.derivedCache.precomputeAnalytics(candidateNext)
            }
        _uiState.update { current ->
            val updated = buildAdjustedLedgerState(current, projection)
            if (
                !updated.isFinanceLocked &&
                precomputedSnapshot != null &&
                updated.toAnalyticsInputKey() == precomputedInputKey
            ) {
                updated.copy(precomputedAnalytics = precomputedSnapshot)
            } else {
                updated
            }
        }
    }

    private fun buildAdjustedLedgerState(
        current: PassbookUiState,
        projection: AdjustedLedgerProjection,
    ): PassbookUiState {
        val nextSelectedAccountId =
            current.selectedAccountId?.takeIf { selectedId ->
                selectedId !in projection.local.hiddenAccountIds &&
                    (!projection.base.isHydrated || projection.summary.accounts.any { it.accountId == selectedId })
            }
        val nextSelectedTransactionId =
            current.selectedTransactionId
                ?.takeIf { txnId ->
                    projection.summary.allTransactions.any { it.id == txnId } || !isManualCashTransactionId(txnId)
                }?.takeIf { txnId ->
                    projection.local.mergedDuplicateLinks.none { it.droppedTransactionId == txnId }
                }
        val baseUpdated =
            current.copy(
                summary = projection.summary,
                manualCashExpenses = projection.local.manualExpenses,
                hiddenAccountIds = projection.local.hiddenAccountIds,
                hiddenAccounts = projection.hiddenAccounts,
                mergedDuplicateLinks = projection.local.mergedDuplicateLinks,
                mergedDuplicateEntries = projection.mergedDuplicateEntries,
                dismissedDuplicatePairKeys = projection.local.dismissedDuplicatePairKeys,
                duplicateCandidatePairs = projection.duplicateCandidatePairs,
                cashWalletOpeningBalance = projection.local.cashWalletOpeningBalance,
                financialMonthStartDay = projection.local.financialMonthStartDay,
                selectedAccountId = nextSelectedAccountId,
                selectedTransactionId = nextSelectedTransactionId,
            )
        return applyHydratedBaseFields(baseUpdated, projection)
    }

    private fun applyHydratedBaseFields(
        state: PassbookUiState,
        projection: AdjustedLedgerProjection,
    ): PassbookUiState {
        if (!projection.base.isHydrated) return state
        return state.copy(
            referenceTimeMillis = projection.base.referenceTimeMillis,
            userOverrides = projection.base.overrides,
            persistedAvailableYearMonths = projection.base.persistedAvailableYearMonths,
            persistedExcludedIncomeSmsIds = projection.base.excludedIncomeSmsIds,
            recurringCadenceHistory = projection.base.recurringCadenceHistory,
            forecastSettledActivity = projection.forecastSettledActivity,
            forecastRecurringCadenceHistory = projection.base.forecastRecurringCadenceHistory,
            loadedLedgerWindowBounds = projection.base.loadedLedgerWindowBounds,
            isLoading = false,
            loadErrorMessage = null,
            loadErrorMessageRes = null,
        )
    }

    private data class LedgerWindowRequest(
        val startInclusiveMillis: Long,
        val endExclusiveMillis: Long,
        val creditCardCycleStartInclusiveMillis: Long,
        val creditCardCycleEndExclusiveMillis: Long,
        val forecastStartInclusiveMillis: Long,
        val forecastEndExclusiveMillis: Long,
        val timeConfig: LedgerTimeConfig,
        val periodScope: PassbookPeriodScope,
        val metadata: LedgerMetadataSnapshot,
        val financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
    )

    private data class WindowedLedgerData(
        val windowTransactions: List<FinancialTransaction>,
        val cadenceHistory: List<RecurringCadenceDebitProjection>,
        val activeCycleTransactions: List<FinancialTransaction>,
        val forecastTransactions: List<FinancialTransaction>?,
        val forecastCadenceHistory: List<RecurringCadenceDebitProjection>?,
    )

    private data class LedgerPipelineInput(
        val persisted: PersistedLedgerSnapshot,
        val metadata: LedgerMetadataSnapshot,
        val timeConfig: LedgerTimeConfig,
        val periodScope: PassbookPeriodScope,
        val financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
        val loadedWindowBounds: Pair<Long, Long>? = null,
    )

    @OptIn(FlowPreview::class)
    private fun startObservingLedger(showLoading: Boolean = true) {
        val repo = repository ?: return
        if (_uiState.value.isFinanceLocked) {
            ledgerLoadJob?.cancel()
            ledgerLoadJob = null
            return
        }
        ledgerLoadJob?.cancel()
        if (showLoading) {
            _uiState.update { it.copy(isLoading = true, loadErrorMessage = null, loadErrorMessageRes = null) }
        }
        ledgerLoadJob =
            viewModelScope.launch(defaultDispatcher) {
                var hasEmittedInitial = false
                var lastObservedTimeConfig: LedgerTimeConfig? = null
                var lastObservedPeriodScope: PassbookPeriodScope? = null
                var lastObservedFinancialMonthStartDay: Int? = null
                buildLedgerPipelineFlow(repo)
                    .conflate()
                    .debounce { input ->
                        val isInitial = !hasEmittedInitial
                        val isUserNavigation =
                            input.timeConfig != lastObservedTimeConfig ||
                                input.periodScope != lastObservedPeriodScope ||
                                input.financialMonthStartDay != lastObservedFinancialMonthStartDay
                        hasEmittedInitial = true
                        lastObservedTimeConfig = input.timeConfig
                        lastObservedPeriodScope = input.periodScope
                        lastObservedFinancialMonthStartDay = input.financialMonthStartDay
                        if (isInitial || isUserNavigation) 0L else ledgerDebounceMillis
                    }.map { input ->
                        computeObservedBaseState(repo, input)
                    }.catch { err ->
                        if (err is CancellationException) throw err
                        _uiState.update { current ->
                            current.copy(
                                isLoading = false,
                                loadErrorMessage = LOAD_ERROR_MESSAGE,
                                loadErrorMessageRes = R.string.passbook_error_load,
                            )
                        }
                    }.collectLatest { (startedGeneration, baseState) ->
                        applyObservedBaseLedgerState(startedGeneration, baseState)
                    }
            }
    }

    private suspend fun computeObservedBaseState(
        repo: OfflinePassbookRepository,
        input: LedgerPipelineInput,
    ): Pair<Long, BaseLedgerState> {
        val excludedIncomeSmsIds =
            loadExcludedIncomeSmsIds(
                repo = repo,
                transactions = input.persisted.transactions,
                additionalTransactions = input.persisted.forecastTransactions.orEmpty(),
            )
        return baseSummaryGeneration.get() to
            computeBaseLedgerState(
                persisted = input.persisted,
                timeConfig = input.timeConfig,
                minTimestampMillis = input.metadata.minTimestampMillis,
                maxTimestampMillis = input.metadata.maxTimestampMillis,
                persistedAvailableYearMonths = input.metadata.availableYearMonths,
                financialMonthStartDay = input.financialMonthStartDay,
                excludedIncomeSmsIds = excludedIncomeSmsIds,
                loadedWindowBounds = input.loadedWindowBounds,
            )
    }

    @Suppress("LongMethod")
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun buildLedgerPipelineFlow(repo: OfflinePassbookRepository): Flow<LedgerPipelineInput> {
        val combinedTimeBoundsFlow =
            combine(
                repo.observeTransactionTimeBounds(),
                csvImportStore.observeTransactionTimeBounds(),
            ) { (smsMin, smsMax), (csvMin, csvMax) ->
                val minTs = listOfNotNull(smsMin, csvMin).minOrNull()
                val maxTs = listOfNotNull(smsMax, csvMax).maxOrNull()
                minTs to maxTs
            }.distinctUntilChanged()

        val combinedYearMonthsFlow =
            combine(
                repo.observeDistinctTransactionYearMonths(),
                csvImportStore.observeDistinctTransactionYearMonths(),
            ) { smsMonths, csvMonths ->
                (smsMonths + csvMonths).distinct().sorted()
            }.distinctUntilChanged()

        val metadataFlow =
            combine(
                combinedTimeBoundsFlow,
                combinedYearMonthsFlow,
            ) { (minTimestampMillis, maxTimestampMillis), availableYearMonths ->
                LedgerMetadataSnapshot(
                    minTimestampMillis = minTimestampMillis,
                    maxTimestampMillis = maxTimestampMillis,
                    availableYearMonths = availableYearMonths,
                )
            }.distinctUntilChanged()

        val rolloverBudgetConfigsFlow =
            budgetStore.budgets
                .map { configs ->
                    configs.filter { it.limitPaise > 0L }
                }.distinctUntilChanged()

        val windowRequestFlow =
            combine(
                metadataFlow,
                timeConfigFlow,
                periodScopeFlow,
                localMetadataStore.financialMonthStartDay,
                rolloverBudgetConfigsFlow,
            ) { metadata, timeConfig, periodScope, financialMonthStartDay, rolloverBudgetConfigs ->
                val normalizedStartDay = SmsDateFormatter.normalizeFinancialMonthStartDay(financialMonthStartDay)
                val (startInclusiveMillis, endExclusiveMillis) =
                    resolveLedgerWindowBounds(
                        timeConfig = timeConfig,
                        periodScope = periodScope,
                        maxTimestampMillis = metadata.maxTimestampMillis,
                        availableYearMonths = metadata.availableYearMonths,
                        financialMonthStartDay = normalizedStartDay,
                        budgets = rolloverBudgetConfigs,
                    )
                val (creditCardCycleStartInclusiveMillis, creditCardCycleEndExclusiveMillis) =
                    resolveCreditCardCycleLookbackBounds(
                        timeConfig = timeConfig,
                        maxTimestampMillis = metadata.maxTimestampMillis,
                    )
                val (forecastStartInclusiveMillis, forecastEndExclusiveMillis) =
                    resolveForecastHistoryWindowBounds(
                        timeConfig = timeConfig,
                        maxTimestampMillis = metadata.maxTimestampMillis,
                        financialMonthStartDay = normalizedStartDay,
                    )
                LedgerWindowRequest(
                    startInclusiveMillis = startInclusiveMillis,
                    endExclusiveMillis = endExclusiveMillis,
                    creditCardCycleStartInclusiveMillis = creditCardCycleStartInclusiveMillis,
                    creditCardCycleEndExclusiveMillis = creditCardCycleEndExclusiveMillis,
                    forecastStartInclusiveMillis = forecastStartInclusiveMillis,
                    forecastEndExclusiveMillis = forecastEndExclusiveMillis,
                    timeConfig = timeConfig,
                    periodScope = periodScope,
                    metadata = metadata,
                    financialMonthStartDay = normalizedStartDay,
                )
            }.distinctUntilChanged()

        return windowRequestFlow
            .flatMapLatest { request ->
                val cadenceStartInclusiveMillis =
                    minOf(
                        request.startInclusiveMillis,
                        resolveCadenceHistoryStartMillis(request.endExclusiveMillis),
                    )
                val combinedWindowTransactionsFlow =
                    combine(
                        repo.observeTransactionsInWindow(
                            startInclusiveMillis = request.startInclusiveMillis,
                            endExclusiveMillis = request.endExclusiveMillis,
                        ),
                        csvImportStore
                            .observeTransactionsInWindow(
                                startInclusiveMillis = request.startInclusiveMillis,
                                endExclusiveMillis = request.endExclusiveMillis,
                            ).map { records -> records.map { it.transaction } },
                    ) { smsWindowTxns, csvWindowTxns ->
                        mergeDescendingByTimestamp(smsWindowTxns, ensureDescendingByTimestamp(csvWindowTxns))
                    }.distinctUntilChanged()
                val combinedActiveCycleTransactionsFlow =
                    combine(
                        repo.observeCreditCardCycleTransactionsInWindow(
                            startInclusiveMillis = request.creditCardCycleStartInclusiveMillis,
                            endExclusiveMillis = request.creditCardCycleEndExclusiveMillis,
                        ),
                        csvImportStore
                            .observeTransactionsInWindow(
                                startInclusiveMillis = request.creditCardCycleStartInclusiveMillis,
                                endExclusiveMillis = request.creditCardCycleEndExclusiveMillis,
                            ).map { records ->
                                records
                                    .asSequence()
                                    .map { it.transaction }
                                    .filter { it.accountKind.isCreditCard && it.isInr }
                                    .toList()
                            },
                    ) { smsCycleTxns, csvCycleTxns ->
                        mergeDescendingByTimestamp(smsCycleTxns, ensureDescendingByTimestamp(csvCycleTxns))
                            .distinctBy { it.id }
                    }.distinctUntilChanged()
                val needsSeparateForecastHistory =
                    request.endExclusiveMillis < request.forecastEndExclusiveMillis
                val forecastTransactionsFlow: Flow<List<FinancialTransaction>?> =
                    if (needsSeparateForecastHistory) {
                        combine(
                            repo.observeTransactionsInWindow(
                                startInclusiveMillis = request.forecastStartInclusiveMillis,
                                endExclusiveMillis = request.forecastEndExclusiveMillis,
                            ),
                            csvImportStore
                                .observeTransactionsInWindow(
                                    startInclusiveMillis = request.forecastStartInclusiveMillis,
                                    endExclusiveMillis = request.forecastEndExclusiveMillis,
                                ).map { records -> records.map { it.transaction } },
                        ) { smsForecastTxns, csvForecastTxns ->
                            mergeDescendingByTimestamp(
                                smsForecastTxns,
                                ensureDescendingByTimestamp(csvForecastTxns),
                            )
                        }.distinctUntilChanged()
                    } else {
                        flowOf(null)
                    }
                val forecastCadenceHistoryFlow: Flow<List<RecurringCadenceDebitProjection>?> =
                    if (needsSeparateForecastHistory) {
                        val forecastCadenceStartInclusiveMillis =
                            minOf(
                                request.forecastStartInclusiveMillis,
                                resolveCadenceHistoryStartMillis(request.forecastEndExclusiveMillis),
                            )
                        repo
                            .observeRecurringCadenceHistoryInWindow(
                                startInclusiveMillis = forecastCadenceStartInclusiveMillis,
                                endExclusiveMillis = request.forecastEndExclusiveMillis,
                            ).distinctUntilChanged()
                    } else {
                        flowOf(null)
                    }
                val windowAndCadenceFlow =
                    combine(
                        combinedWindowTransactionsFlow,
                        repo.observeRecurringCadenceHistoryInWindow(
                            startInclusiveMillis = cadenceStartInclusiveMillis,
                            endExclusiveMillis = request.endExclusiveMillis,
                        ),
                        combinedActiveCycleTransactionsFlow,
                        forecastTransactionsFlow,
                        forecastCadenceHistoryFlow,
                    ) { windowTransactions, cadenceHistory, activeCycleTransactions, forecastTransactions, forecastCadenceHistory ->
                        WindowedLedgerData(
                            windowTransactions = windowTransactions,
                            cadenceHistory = cadenceHistory,
                            activeCycleTransactions = activeCycleTransactions,
                            forecastTransactions = forecastTransactions,
                            forecastCadenceHistory = forecastCadenceHistory,
                        )
                    }.distinctUntilChanged()
                combine(
                    windowAndCadenceFlow,
                    repo.observeActiveMandates(),
                    repo.observeAccounts(),
                    repo.observeReminders(),
                    repo.observeUserOverrides(),
                ) { windowedData, activeMandates, accounts, reminders, overrides ->
                    val importedTransactionsForAccounts =
                        (windowedData.windowTransactions.asSequence() + windowedData.activeCycleTransactions.asSequence())
                            .filter(::isImportedCsvTransaction)
                            .toList()
                    val mergedAccounts =
                        mergeSynthesizedImportedAccounts(
                            existingAccounts = accounts,
                            importedTransactions = importedTransactionsForAccounts,
                        )
                    LedgerPipelineInput(
                        persisted =
                            PersistedLedgerSnapshot(
                                transactions =
                                    mergeWindowTransactionsAndMandates(windowedData.windowTransactions, activeMandates),
                                accounts = mergedAccounts,
                                reminders = reminders,
                                overrides = overrides,
                                recurringCadenceHistory = windowedData.cadenceHistory,
                                activeCycleTransactions = windowedData.activeCycleTransactions,
                                forecastTransactions = windowedData.forecastTransactions,
                                forecastRecurringCadenceHistory = windowedData.forecastCadenceHistory,
                            ),
                        metadata = request.metadata,
                        timeConfig = request.timeConfig,
                        periodScope = request.periodScope,
                        financialMonthStartDay = request.financialMonthStartDay,
                        loadedWindowBounds = request.startInclusiveMillis to request.endExclusiveMillis,
                    )
                }
            }.distinctUntilChanged()
    }

    private fun resolveActiveCycleReferenceTimeMillis(
        timeConfig: LedgerTimeConfig,
        maxTimestampMillis: Long?,
    ): Long =
        maxOf(
            timeConfig.pinnedReferenceTimeMillis ?: 0L,
            maxTimestampMillis ?: 0L,
        ).takeIf { it > 0L } ?: initialEffectiveRefTime

    private fun resolveCreditCardCycleLookbackBounds(
        timeConfig: LedgerTimeConfig,
        maxTimestampMillis: Long?,
    ): Pair<Long, Long> {
        val anchorTimeMillis = resolveActiveCycleReferenceTimeMillis(timeConfig, maxTimestampMillis)
        val referenceYearMonth = SmsDateFormatter.yearMonthOf(anchorTimeMillis)
        val startInclusiveMillis =
            SmsDateFormatter.monthEpochBounds(referenceYearMonth.minusMonths(CREDIT_CARD_CYCLE_LOOKBACK_MONTHS)).first
        val endExclusiveMillis =
            SmsDateFormatter.monthEpochBounds(referenceYearMonth.plusMonths(1L)).second
        return startInclusiveMillis to endExclusiveMillis
    }

    private fun resolveForecastHistoryWindowBounds(
        timeConfig: LedgerTimeConfig,
        maxTimestampMillis: Long?,
        financialMonthStartDay: Int,
    ): Pair<Long, Long> {
        val normalizedStartDay = SmsDateFormatter.normalizeFinancialMonthStartDay(financialMonthStartDay)
        val anchorTimeMillis = resolveActiveCycleReferenceTimeMillis(timeConfig, maxTimestampMillis)
        val referenceMonth = SmsDateFormatter.financialCycleYearMonthOf(anchorTimeMillis, normalizedStartDay)
        val startInclusiveMillis =
            SmsDateFormatter
                .financialCycleEpochBounds(
                    referenceMonth.minusMonths(MONTH_TREND_LOOKBACK_OFFSET),
                    normalizedStartDay,
                ).first
        val endExclusiveMillis =
            SmsDateFormatter.financialCycleEpochBounds(referenceMonth, normalizedStartDay).second
        return startInclusiveMillis to endExclusiveMillis
    }

    private fun resolveCadenceHistoryStartMillis(endExclusiveMillis: Long): Long {
        val anchorEpochMillis = (endExclusiveMillis - 1L).coerceAtLeast(0L)
        val endMonth =
            SmsDateFormatter.financialCycleYearMonthOf(
                anchorEpochMillis,
                SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
            )
        val startMonth = endMonth.minusMonths(RECURRING_CADENCE_LOOKBACK_MONTHS - 1L)
        return SmsDateFormatter.monthEpochBounds(startMonth).first
    }

    private fun applyObservedBaseLedgerState(
        startedGeneration: Long,
        baseState: BaseLedgerState,
    ) {
        if (startedGeneration != baseSummaryGeneration.get()) return
        invalidatePendingFullSettledExportSnapshot()
        val currentBase = baseSummaryFlow.value
        val isEquivalent =
            currentBase.isHydrated &&
                currentBase.summary == baseState.summary &&
                currentBase.referenceTimeMillis == baseState.referenceTimeMillis &&
                currentBase.monthLabelOverride == baseState.monthLabelOverride &&
                currentBase.overrides == baseState.overrides &&
                currentBase.persistedAvailableYearMonths == baseState.persistedAvailableYearMonths &&
                currentBase.recurringCadenceHistory == baseState.recurringCadenceHistory &&
                currentBase.forecastSettledActivity == baseState.forecastSettledActivity &&
                currentBase.forecastRecurringCadenceHistory == baseState.forecastRecurringCadenceHistory &&
                currentBase.excludedIncomeSmsIds == baseState.excludedIncomeSmsIds &&
                currentBase.loadedLedgerWindowBounds == baseState.loadedLedgerWindowBounds
        if (!isEquivalent) {
            baseSummaryFlow.value = baseState.copy(generation = baseSummaryGeneration.incrementAndGet())
        }
    }

    @Suppress("LongParameterList")
    private fun resolveLedgerWindowBounds(
        timeConfig: LedgerTimeConfig,
        periodScope: PassbookPeriodScope,
        maxTimestampMillis: Long?,
        availableYearMonths: List<YearMonth>,
        financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
        budgets: List<PassbookBudgetConfig> = emptyList(),
    ): Pair<Long, Long> {
        val normalizedStartDay = SmsDateFormatter.normalizeFinancialMonthStartDay(financialMonthStartDay)
        val anchorTimeMillis =
            timeConfig.pinnedReferenceTimeMillis
                ?: maxTimestampMillis
                ?: initialEffectiveRefTime
        val activeMonth =
            timeConfig.monthLabelOverride?.let(PassbookDateFormatters::parseMonthYearOrNull)
                ?: SmsDateFormatter.financialCycleYearMonthOf(anchorTimeMillis, normalizedStartDay)
        return when (periodScope) {
            PassbookPeriodScope.Month -> {
                val defaultLookbackStart = activeMonth.minusMonths(MONTH_TREND_LOOKBACK_OFFSET)
                val earliestTrendMonth =
                    availableYearMonths
                        .filter { !it.isAfter(activeMonth) }
                        .takeLast(PassbookSpendTrendComparison.MAX_TREND_MONTHS)
                        .firstOrNull()
                        ?: defaultLookbackStart
                val baseStartMonth = minOf(earliestTrendMonth, defaultLookbackStart)
                val rolloverRequirement =
                    BudgetRolloverHistoryResolver.resolveWindowRequirement(
                        budgets = budgets,
                        activeYearMonth = activeMonth,
                    )
                val windowStartMonth =
                    BudgetRolloverHistoryResolver.resolveWindowStartMonth(
                        activeMonth = activeMonth,
                        baseStartMonth = baseStartMonth,
                        requirement = rolloverRequirement,
                    )
                val startInclusive = SmsDateFormatter.financialCycleEpochBounds(windowStartMonth, normalizedStartDay).first
                val endExclusive = SmsDateFormatter.financialCycleEpochBounds(activeMonth, normalizedStartDay).second
                startInclusive to endExclusive
            }
            is PassbookPeriodScope.Quarter -> {
                val quarterStartMonth = YearMonth.of(periodScope.year, (periodScope.quarter - 1) * 3 + 1)
                val startInclusive = SmsDateFormatter.monthEpochBounds(quarterStartMonth.minusMonths(1)).first
                val endExclusive = periodEpochBounds(periodScope, activeMonth)!!.second
                startInclusive to endExclusive
            }
            is PassbookPeriodScope.Year,
            is PassbookPeriodScope.CustomRange,
            -> periodEpochBounds(periodScope, activeMonth)!!
        }
    }

    @Suppress("LongParameterList")
    private fun computeBaseLedgerState(
        persisted: PersistedLedgerSnapshot,
        timeConfig: LedgerTimeConfig,
        minTimestampMillis: Long? = null,
        maxTimestampMillis: Long? = null,
        persistedAvailableYearMonths: List<YearMonth> = emptyList(),
        financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
        excludedIncomeSmsIds: Set<String> = emptySet(),
        loadedWindowBounds: Pair<Long, Long>? = null,
    ): BaseLedgerState {
        val activeCycleReferenceTimeMillis =
            resolveActiveCycleReferenceTimeMillis(
                timeConfig = timeConfig,
                maxTimestampMillis = maxTimestampMillis,
            )
        latestPersistedSnapshot =
            persisted.copy(activeCycleReferenceTimeMillis = activeCycleReferenceTimeMillis)
        val normalizedStartDay = SmsDateFormatter.normalizeFinancialMonthStartDay(financialMonthStartDay)
        val effectiveRefTime =
            timeConfig.pinnedReferenceTimeMillis
                ?: maxTimestampMillis
                ?: persisted.transactions.maxOfOrNull { it.occurredAtEpochMillis }
                ?: System.currentTimeMillis()
        val effectiveMonthLabelOverride =
            timeConfig.monthLabelOverride
                ?: if (normalizedStartDay > SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY) {
                    val activeCycleYm = SmsDateFormatter.financialCycleYearMonthOf(effectiveRefTime, normalizedStartDay)
                    PassbookDateFormatters.formatMonthYear(
                        SmsDateFormatter.financialCycleEpochBounds(activeCycleYm, normalizedStartDay).first,
                    )
                } else {
                    null
                }
        val effectiveAvailableYearMonths =
            resolveEffectiveAvailableYearMonths(
                normalizedStartDay = normalizedStartDay,
                persistedAvailableYearMonths = persistedAvailableYearMonths,
                minTimestampMillis = minTimestampMillis,
                maxTimestampMillis = maxTimestampMillis,
            )
        val summary =
            engine.buildSummaryFromPersistedRows(
                transactions = persisted.transactions,
                accounts = persisted.accounts,
                reminders = persisted.reminders,
                userOverrides = persisted.overrides,
                referenceTimeEpochMillis = effectiveRefTime,
                monthLabelOverride = effectiveMonthLabelOverride,
                activeCycleTransactions = persisted.activeCycleTransactions,
                activeCycleReferenceTimeEpochMillis = activeCycleReferenceTimeMillis,
            )
        val forecastSettledActivity =
            resolveForecastSettledActivity(persisted)
        return BaseLedgerState(
            generation = 0L,
            summary = summary,
            referenceTimeMillis = effectiveRefTime,
            monthLabelOverride = timeConfig.monthLabelOverride,
            overrides = persisted.overrides,
            isHydrated = true,
            persistedAvailableYearMonths = effectiveAvailableYearMonths,
            recurringCadenceHistory = persisted.recurringCadenceHistory,
            forecastSettledActivity = forecastSettledActivity,
            forecastRecurringCadenceHistory = persisted.forecastRecurringCadenceHistory,
            excludedIncomeSmsIds = excludedIncomeSmsIds,
            loadedLedgerWindowBounds = loadedWindowBounds,
        )
    }

    private fun resolveForecastSettledActivity(persisted: PersistedLedgerSnapshot): List<FinancialTransaction>? =
        persisted.forecastTransactions?.let { forecastTxns ->
            engine.buildSettledActivityFromPersistedRows(
                transactions = forecastTxns,
                userOverrides = persisted.overrides,
            )
        }

    private suspend fun loadExcludedIncomeSmsIds(
        repo: OfflinePassbookRepository,
        transactions: List<FinancialTransaction>,
        additionalTransactions: List<FinancialTransaction> = emptyList(),
    ): Set<String> {
        val creditSmsIds = LinkedHashSet<String>()
        transactions
            .asSequence()
            .filter { it.direction == TransactionDirection.CREDIT && it.sourceSmsId.isNotBlank() }
            .mapTo(creditSmsIds) { it.sourceSmsId }
        additionalTransactions
            .asSequence()
            .filter { it.direction == TransactionDirection.CREDIT && it.sourceSmsId.isNotBlank() }
            .mapTo(creditSmsIds) { it.sourceSmsId }
        if (creditSmsIds.isEmpty()) return emptySet()
        val records = withContext(ioDispatcher) { repo.getSmsByIds(creditSmsIds) }
        return extractExcludedIncomeSmsIds(records)
    }

    private fun applyLocalAdjustmentsToForecastSettledActivity(
        baseForecastSettledActivity: List<FinancialTransaction>?,
        local: LocalSummaryAdjustments,
    ): List<FinancialTransaction>? {
        if (baseForecastSettledActivity == null) return null
        return applyLocalAdjustmentsToSettledActivity(
            baseSettledActivity = baseForecastSettledActivity,
            manualExpenses = local.manualExpenses,
            hiddenAccountIds = local.hiddenAccountIds,
            mergedDuplicateLinks = local.mergedDuplicateLinks,
        )
    }

    private fun applyLocalAdjustmentsToSettledActivity(
        baseSettledActivity: List<FinancialTransaction>,
        manualExpenses: List<ManualCashExpense>,
        hiddenAccountIds: Set<String>,
        mergedDuplicateLinks: List<PassbookDuplicateMergeLink> = emptyList(),
    ): List<FinancialTransaction> {
        val merged =
            if (manualExpenses.isEmpty()) {
                baseSettledActivity
            } else {
                val sortedManualTxns =
                    ensureDescendingByTimestamp(manualExpenses.map { it.toFinancialTransaction() })
                mergeDescendingByTimestamp(baseSettledActivity, sortedManualTxns)
            }
        val visible =
            if (hiddenAccountIds.isEmpty()) {
                merged
            } else {
                merged.filterNot { it.accountId in hiddenAccountIds }
            }
        return PassbookDuplicateMatcher.excludeMergedDuplicates(
            transactions = visible,
            mergedLinks = mergedDuplicateLinks,
        )
    }

    private fun runLocalSummaryAdjustments(
        base: BaseLedgerState,
        local: LocalSummaryAdjustments,
    ): Pair<MonthlyPassbookSummary, List<FinancialAccountRef>> {
        val (adjusted, hidden) =
            localAdjustmentRunner(
                base.summary,
                local.manualExpenses,
                local.hiddenAccountIds,
                base.referenceTimeMillis,
                base.monthLabelOverride,
                local.billedInrOverrideAnnotations,
                local.offlineFxRates,
            )
        val deduped =
            if (local.mergedDuplicateLinks.isEmpty()) {
                adjusted
            } else {
                excludeMergedDuplicatesFromSummary(
                    baseSummary = adjusted,
                    mergedDroppedTransactionIds = PassbookDuplicateMatcher.droppedTransactionIds(local.mergedDuplicateLinks),
                    referenceTimeMillis = base.referenceTimeMillis,
                    monthLabelOverride = base.monthLabelOverride,
                    financialMonthStartDay = local.financialMonthStartDay,
                    annotations = local.billedInrOverrideAnnotations,
                    offlineFxRates = local.offlineFxRates,
                )
            }
        val linkedRefundCreditIds = PassbookRefundMatchRanker.linkedRefundCreditIds(local.refundLinks)
        val enriched =
            if (base.excludedIncomeSmsIds.isEmpty() && linkedRefundCreditIds.isEmpty()) {
                deduped
            } else {
                enrichMonthlyIncomeTotals(
                    summary = deduped,
                    referenceTimeMillis = base.referenceTimeMillis,
                    monthLabelOverride = base.monthLabelOverride,
                    financialMonthStartDay = local.financialMonthStartDay,
                    exclusions =
                        MonthlyIncomeExclusions(
                            excludedIncomeSmsIds = base.excludedIncomeSmsIds,
                            linkedRefundCreditIds = linkedRefundCreditIds,
                        ),
                    annotations = local.billedInrOverrideAnnotations,
                    offlineFxRates = local.offlineFxRates,
                )
            }
        return enriched to hidden
    }

    private fun resolveEffectiveAvailableYearMonths(
        normalizedStartDay: Int,
        persistedAvailableYearMonths: List<YearMonth>,
        minTimestampMillis: Long?,
        maxTimestampMillis: Long?,
    ): List<YearMonth> {
        if (normalizedStartDay == SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY ||
            persistedAvailableYearMonths.isEmpty()
        ) {
            return persistedAvailableYearMonths
        }
        val minCycle = minTimestampMillis?.let { SmsDateFormatter.financialCycleYearMonthOf(it, normalizedStartDay) }
        val maxCycle = maxTimestampMillis?.let { SmsDateFormatter.financialCycleYearMonthOf(it, normalizedStartDay) }
        return (persistedAvailableYearMonths + listOfNotNull(minCycle))
            .asSequence()
            .filter { ym -> maxCycle == null || !ym.isAfter(maxCycle) }
            .distinct()
            .sorted()
            .toList()
    }

    fun retryLoad() {
        if (repository != null) {
            startObservingLedger()
        } else {
            _uiState.update { it.copy(isLoading = false, loadErrorMessage = null) }
        }
    }

    fun searchMessages(query: String): Flow<List<PassbookSmsRecord>> {
        val repo = repository
        if (repo != null) {
            return repo.searchMessages(query)
        }
        val trimmed = query.trim()
        return _uiState.map { state ->
            if (trimmed.isEmpty()) {
                state.messages
            } else {
                state.messages.filter {
                    it.body.contains(trimmed, ignoreCase = true) ||
                        it.senderAddress.contains(trimmed, ignoreCase = true) ||
                        it.smsId.contains(trimmed, ignoreCase = true)
                }
            }
        }
    }

    fun selectTab(tab: PassbookTab) {
        _uiState.update { current ->
            if (current.selectedTab == tab) {
                current
            } else {
                current.copy(
                    selectedTab = tab,
                    selectedTransactionIds =
                        if (tab == PassbookTab.ACTIVITY) current.selectedTransactionIds else emptySet(),
                    isActivitySelectionModeActive =
                        if (tab == PassbookTab.ACTIVITY) current.isActivitySelectionModeActive else false,
                )
            }
        }
    }

    fun setActivityViewMode(mode: PassbookActivityViewMode) {
        _uiState.update { current ->
            if (current.activityViewMode == mode) {
                current
            } else {
                current.copy(
                    activityViewMode = mode,
                    selectedCalendarDate =
                        if (mode == PassbookActivityViewMode.LIST) null else current.selectedCalendarDate,
                )
            }
        }
    }

    fun toggleCalendarDateSelection(date: LocalDate) {
        _uiState.update { current ->
            val nextDate = if (current.selectedCalendarDate == date) null else date
            current.copy(selectedCalendarDate = nextDate)
        }
    }

    fun clearCalendarDateSelection() {
        _uiState.update { current ->
            if (current.selectedCalendarDate == null) current else current.copy(selectedCalendarDate = null)
        }
    }

    fun navigateCalendarMonth(deltaMonths: Int) {
        if (deltaMonths == 0) return
        _uiState.update { current ->
            val calendar = current.activityCalendarMonth
            val months = calendar.navigableYearMonths
            val currentIdx = months.indexOf(calendar.displayedYearMonth)
            if (currentIdx < 0) return@update current
            val targetIdx = (currentIdx + deltaMonths).coerceIn(0, months.lastIndex)
            val targetMonth = months[targetIdx]
            if (targetMonth == calendar.displayedYearMonth) {
                current
            } else {
                val keepSelectedDate =
                    current.selectedCalendarDate?.takeIf { YearMonth.from(it) == targetMonth }
                current.copy(
                    calendarDisplayedYearMonth = targetMonth,
                    selectedCalendarDate = keepSelectedDate,
                )
            }
        }
    }

    fun toggleActivitySelectionMode() {
        _uiState.update { current ->
            if (current.isActivitySelectionMode) {
                current.copy(
                    selectedTransactionIds = emptySet(),
                    isActivitySelectionModeActive = false,
                )
            } else {
                current.copy(
                    selectedTransactionId = null,
                    isActivitySelectionModeActive = true,
                )
            }
        }
    }

    fun toggleTransactionSelection(transactionId: String) {
        if (transactionId.isBlank()) return
        _uiState.update { current ->
            val nextSelected =
                if (transactionId in current.selectedTransactionIds) {
                    current.selectedTransactionIds - transactionId
                } else {
                    current.selectedTransactionIds + transactionId
                }
            current.copy(
                selectedTransactionId = null,
                selectedTransactionIds = nextSelected,
                isActivitySelectionModeActive = true,
            )
        }
    }

    fun selectAllVisibleActivityTransactions() {
        _uiState.update { current ->
            val visibleIds = current.visibleActivityTransactions.mapTo(LinkedHashSet()) { it.id }
            current.copy(
                selectedTransactionId = null,
                selectedTransactionIds = visibleIds,
                isActivitySelectionModeActive = visibleIds.isNotEmpty() || current.isActivitySelectionModeActive,
            )
        }
    }

    fun clearTransactionSelection() {
        _uiState.update { current ->
            if (!current.isActivitySelectionMode) {
                current
            } else {
                current.copy(
                    selectedTransactionIds = emptySet(),
                    isActivitySelectionModeActive = false,
                )
            }
        }
    }

    fun bulkSetCategoryKeyOverride(
        transactionIds: Set<String>,
        categoryKey: PassbookCategoryKey?,
        categoryLabel: String? = null,
    ) {
        if (isFinanceMutationBlocked()) return
        val targetIds = transactionIds.filterTo(LinkedHashSet()) { it.isNotBlank() }
        if (targetIds.isEmpty()) return
        val existingKeyOverrides = categoryOverrideStore.keyOverrides.value
        val existingManualById = localMetadataStore.manualCashExpenses.value.associateBy { it.id }
        val priorKeyOverrides = LinkedHashMap<String, PassbookCategoryKey?>(targetIds.size)
        val priorManualCategories = LinkedHashMap<String, PassbookExpenseCategory?>()
        val manualCashUpdates = ArrayList<ManualCashExpense>()
        val storeUpdates = LinkedHashMap<String, PassbookCategoryKey?>(targetIds.size)

        targetIds.forEach { txnId ->
            priorKeyOverrides[txnId] = existingKeyOverrides[txnId]
            storeUpdates[txnId] =
                resolveBulkCategoryStoreUpdate(
                    txnId = txnId,
                    categoryKey = categoryKey,
                    existingManualById = existingManualById,
                    priorManualCategories = priorManualCategories,
                    manualCashUpdates = manualCashUpdates,
                )
        }
        if (manualCashUpdates.isNotEmpty()) {
            localMetadataStore.upsertManualCashExpenses(manualCashUpdates)
        }
        val priorAnnotations = clearCategorySplitsForBulkOverride(targetIds)
        categoryOverrideStore.applyCategoryKeyOverrides(storeUpdates)
        val feedback =
            PassbookBulkActionFeedback(
                id = bulkFeedbackSequence.incrementAndGet(),
                kind =
                    PassbookBulkActionKind.Recategorized(
                        affectedCount = targetIds.size,
                        categoryLabel = categoryLabel,
                    ),
                undoAction =
                    PassbookBulkUndoAction.CategoryOverrides(
                        priorCategoryKeyOverrides = priorKeyOverrides,
                        priorManualCashCategories = priorManualCategories,
                        priorAnnotations = priorAnnotations,
                    ),
            )
        val latestOverrides = categoryOverrideStore.overrides.value
        val latestKeyOverrides = categoryOverrideStore.keyOverrides.value
        val latestAnnotations = localMetadataStore.annotations.value
        _uiState.update { current ->
            current.copy(
                categoryOverrides = latestOverrides,
                categoryKeyOverrides = latestKeyOverrides,
                transactionAnnotations = latestAnnotations,
                selectedTransactionIds = emptySet(),
                isActivitySelectionModeActive = false,
                pendingBulkActionFeedback = feedback,
            )
        }
    }

    private fun clearCategorySplitsForBulkOverride(targetIds: Set<String>): Map<String, TransactionAnnotation?> {
        val existingAnnotations = localMetadataStore.annotations.value
        val priorAnnotations = LinkedHashMap<String, TransactionAnnotation?>()
        val clearedAnnotations = LinkedHashMap<String, TransactionAnnotation?>()
        targetIds.forEach { txnId ->
            val existing = existingAnnotations[txnId]
            if (existing != null && existing.categorySplits.isNotEmpty()) {
                priorAnnotations[txnId] = existing
                val withoutSplits = existing.copy(categorySplits = emptyList())
                clearedAnnotations[txnId] = if (withoutSplits.isEmpty) null else withoutSplits
            }
        }
        if (clearedAnnotations.isNotEmpty()) {
            localMetadataStore.restoreAnnotations(clearedAnnotations)
        }
        return priorAnnotations
    }

    private fun resolveBulkCategoryStoreUpdate(
        txnId: String,
        categoryKey: PassbookCategoryKey?,
        existingManualById: Map<String, ManualCashExpense>,
        priorManualCategories: MutableMap<String, PassbookExpenseCategory?>,
        manualCashUpdates: MutableList<ManualCashExpense>,
    ): PassbookCategoryKey? {
        if (!isManualCashTransactionId(txnId)) return categoryKey
        val existingManual = existingManualById[txnId]
        priorManualCategories[txnId] = existingManual?.category
        val isCustomKey = categoryKey != null && categoryKey.isCustom
        val nextManualCategory = if (isCustomKey) null else categoryKey?.builtInOrNull
        if (existingManual != null) {
            manualCashUpdates.add(existingManual.copy(category = nextManualCategory))
        }
        return if (isCustomKey) categoryKey else null
    }

    fun bulkAddTags(
        transactionIds: Set<String>,
        rawTags: List<String>,
    ) {
        if (isFinanceMutationBlocked()) return
        val targetIds = transactionIds.filterTo(LinkedHashSet()) { it.isNotBlank() }
        val normalizedTags = normalizeTagList(rawTags)
        if (targetIds.isEmpty() || normalizedTags.isEmpty()) return
        val existingAnnotations = localMetadataStore.annotations.value
        val priorAnnotations = targetIds.associateWith { existingAnnotations[it] }
        localMetadataStore.batchUpdateAnnotations(
            transactionIds = targetIds,
            tagsToAppend = normalizedTags,
        )
        val feedback =
            PassbookBulkActionFeedback(
                id = bulkFeedbackSequence.incrementAndGet(),
                kind =
                    PassbookBulkActionKind.Tagged(
                        affectedCount = targetIds.size,
                        tagSummary = formatTransactionTags(normalizedTags),
                    ),
                undoAction = PassbookBulkUndoAction.Annotations(priorAnnotations = priorAnnotations),
            )
        val latestAnnotations = localMetadataStore.annotations.value
        _uiState.update { current ->
            current.copy(
                transactionAnnotations = latestAnnotations,
                selectedTransactionIds = emptySet(),
                isActivitySelectionModeActive = false,
                pendingBulkActionFeedback = feedback,
            )
        }
    }

    fun bulkSetExcludedFromSpend(
        transactionIds: Set<String>,
        excludedFromSpend: Boolean,
    ) {
        if (isFinanceMutationBlocked()) return
        val spendEligibleIds =
            _uiState.value.summary.allTransactions
                .asSequence()
                .filter { it.countsTowardMonthlySpend }
                .map { it.id }
                .toHashSet()
        val targetIds =
            transactionIds.filterTo(LinkedHashSet()) { txnId ->
                txnId.isNotBlank() && txnId in spendEligibleIds
            }
        if (targetIds.isEmpty()) return
        val existingAnnotations = localMetadataStore.annotations.value
        val priorAnnotations = targetIds.associateWith { existingAnnotations[it] }
        localMetadataStore.batchUpdateAnnotations(
            transactionIds = targetIds,
            excludedFromSpend = excludedFromSpend,
        )
        val feedback =
            PassbookBulkActionFeedback(
                id = bulkFeedbackSequence.incrementAndGet(),
                kind =
                    if (excludedFromSpend) {
                        PassbookBulkActionKind.ExcludedFromSpend(affectedCount = targetIds.size)
                    } else {
                        PassbookBulkActionKind.IncludedInSpend(affectedCount = targetIds.size)
                    },
                undoAction = PassbookBulkUndoAction.Annotations(priorAnnotations = priorAnnotations),
            )
        val latestAnnotations = localMetadataStore.annotations.value
        _uiState.update { current ->
            current.copy(
                transactionAnnotations = latestAnnotations,
                selectedTransactionIds = emptySet(),
                isActivitySelectionModeActive = false,
                pendingBulkActionFeedback = feedback,
            )
        }
    }

    fun mergeDuplicateTransactions(
        firstTransactionId: String,
        secondTransactionId: String,
    ): PassbookDuplicateMergeResult {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) {
            emitDuplicateMergeError(PassbookDuplicateMergeRejectionReason.FINANCE_LOCKED)
            return PassbookDuplicateMergeResult.Rejected(PassbookDuplicateMergeRejectionReason.FINANCE_LOCKED)
        }
        val pair = resolveMergeableTransactionPair(firstTransactionId, secondTransactionId)
        if (pair == null) {
            emitDuplicateMergeError(PassbookDuplicateMergeRejectionReason.INVALID_OR_UNMERGEABLE_PAIR)
            return PassbookDuplicateMergeResult.Rejected(
                PassbookDuplicateMergeRejectionReason.INVALID_OR_UNMERGEABLE_PAIR,
            )
        }
        val (kept, dropped) = pair
        val undoAction = applyDuplicateMergeMutation(kept, dropped)
        val feedback =
            PassbookBulkActionFeedback(
                id = bulkFeedbackSequence.incrementAndGet(),
                kind = PassbookBulkActionKind.Merged(affectedCount = 2),
                undoAction = undoAction,
            )
        syncDuplicateMergeUiState(droppedId = dropped.id, feedback = feedback)
        return PassbookDuplicateMergeResult.Merged(
            keptTransactionId = kept.id,
            droppedTransactionId = dropped.id,
        )
    }

    private fun emitDuplicateMergeError(reason: PassbookDuplicateMergeRejectionReason) {
        val errorFeedback =
            PassbookDuplicateMergeErrorFeedback(
                id = bulkFeedbackSequence.incrementAndGet(),
                reason = reason,
            )
        _uiState.update { current ->
            current.copy(pendingDuplicateMergeError = errorFeedback)
        }
    }

    fun dismissDuplicateMergeError(errorId: Long) {
        _uiState.update { current ->
            if (current.pendingDuplicateMergeError?.id == errorId) {
                current.copy(pendingDuplicateMergeError = null)
            } else {
                current
            }
        }
    }

    fun unmergeDuplicateLink(droppedTransactionId: String): Boolean {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return false
        val trimmedId = droppedTransactionId.trim()
        if (trimmedId.isEmpty()) return false
        val existingLinks = localMetadataStore.mergedDuplicateLinks.value
        if (existingLinks.none { it.droppedTransactionId == trimmedId }) return false
        localMetadataStore.removeMergedDuplicateLink(trimmedId)
        val latestMergedLinks = localMetadataStore.mergedDuplicateLinks.value
        _uiState.update { current ->
            val nextUndoStack =
                current.pendingMergeUndoStack.filterNot { entry ->
                    (entry.undoAction as? PassbookBulkUndoAction.Merged)?.droppedTransactionId == trimmedId
                }
            val nextFeedback =
                if ((current.pendingBulkActionFeedback?.undoAction as? PassbookBulkUndoAction.Merged)
                        ?.droppedTransactionId == trimmedId
                ) {
                    nextUndoStack.lastOrNull()
                } else {
                    current.pendingBulkActionFeedback
                }
            current.copy(
                mergedDuplicateLinks = latestMergedLinks,
                mergedDuplicateEntries =
                    current.mergedDuplicateEntries.filterNot { it.link.droppedTransactionId == trimmedId },
                pendingMergeUndoStack = nextUndoStack,
                pendingBulkActionFeedback = nextFeedback,
            )
        }
        return true
    }

    private fun resolveMergeableTransactionPair(
        firstTransactionId: String,
        secondTransactionId: String,
    ): Pair<FinancialTransaction, FinancialTransaction>? {
        val firstId = firstTransactionId.trim()
        val secondId = secondTransactionId.trim()
        if (firstId.isEmpty() || secondId.isEmpty() || firstId == secondId) return null
        val allTransactions = _uiState.value.summary.allTransactions
        val first = allTransactions.firstOrNull { it.id == firstId } ?: return null
        val second = allTransactions.firstOrNull { it.id == secondId } ?: return null
        if (!PassbookDuplicateMatcher.canBulkMergeTransactions(first, second)) return null
        return PassbookDuplicateMatcher.resolveKeptAndDropped(first, second)
    }

    private fun applyDuplicateMergeMutation(
        kept: FinancialTransaction,
        dropped: FinancialTransaction,
    ): PassbookBulkUndoAction.Merged {
        val priorKeptAnnotation = localMetadataStore.annotations.value[kept.id]
        val priorDroppedAnnotation = localMetadataStore.annotations.value[dropped.id]
        val priorKeptCategoryKey = categoryOverrideStore.keyOverrides.value[kept.id]
        val priorDroppedCategoryKey = categoryOverrideStore.keyOverrides.value[dropped.id]
        val droppedManualExpense =
            if (isManualCashTransaction(dropped)) {
                localMetadataStore.manualCashExpenses.value.firstOrNull { it.id == dropped.id }
            } else {
                null
            }

        val mergedAnnotation =
            PassbookDuplicateMatcher.mergeTransactionAnnotations(
                keptTransactionId = kept.id,
                keptAnnotation = priorKeptAnnotation,
                droppedAnnotation = priorDroppedAnnotation,
                droppedManualExpense = droppedManualExpense,
                nowMillis = _uiState.value.referenceTimeMillis,
            )
        if (mergedAnnotation != null) {
            localMetadataStore.setAnnotations(mapOf(kept.id to mergedAnnotation))
        }

        val copiedCategoryKey =
            if (priorKeptCategoryKey == null) {
                priorDroppedCategoryKey ?: droppedManualExpense?.category?.let(PassbookCategoryKey::of)
            } else {
                null
            }
        if (copiedCategoryKey != null) {
            categoryOverrideStore.setCategoryKeyOverride(kept.id, copiedCategoryKey)
        }

        if (droppedManualExpense != null) {
            categoryOverrideStore.setCategoryKeyOverride(dropped.id, null)
            localMetadataStore.deleteManualCashExpense(dropped.id)
            reconcileManualNetWorthBalances(previousEntry = droppedManualExpense, nextEntry = null)
        } else {
            localMetadataStore.recordMergedDuplicateLink(
                keptTransactionId = kept.id,
                droppedTransactionId = dropped.id,
            )
        }

        return PassbookBulkUndoAction.Merged(
            keptTransactionId = kept.id,
            droppedTransactionId = dropped.id,
            restoredManualCashExpense = droppedManualExpense,
            priorKeptAnnotation = priorKeptAnnotation,
            priorDroppedAnnotation = priorDroppedAnnotation,
            priorKeptCategoryKeyOverride = priorKeptCategoryKey,
            priorDroppedCategoryKeyOverride = priorDroppedCategoryKey,
        )
    }

    private fun syncDuplicateMergeUiState(
        droppedId: String,
        feedback: PassbookBulkActionFeedback,
    ) {
        val latestOverrides = categoryOverrideStore.overrides.value
        val latestKeyOverrides = categoryOverrideStore.keyOverrides.value
        val latestAnnotations = localMetadataStore.annotations.value
        val latestMergedLinks = localMetadataStore.mergedDuplicateLinks.value
        _uiState.update { current ->
            val nextSelectedTxnId =
                if (current.selectedTransactionId == droppedId) null else current.selectedTransactionId
            val nextUndoStack = (current.pendingMergeUndoStack + feedback).takeLast(MAX_SESSION_MERGE_UNDO_STACK)
            current.copy(
                categoryOverrides = latestOverrides,
                categoryKeyOverrides = latestKeyOverrides,
                transactionAnnotations = latestAnnotations,
                mergedDuplicateLinks = latestMergedLinks,
                selectedTransactionId = nextSelectedTxnId,
                selectedTransactionIds = emptySet(),
                isActivitySelectionModeActive = false,
                pendingBulkActionFeedback = feedback,
                pendingMergeUndoStack = nextUndoStack,
                pendingDuplicateMergeError = null,
            )
        }
    }

    fun dismissDuplicatePair(
        firstTransactionId: String,
        secondTransactionId: String,
    ): Boolean {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return false
        val pairKey = PassbookDuplicateMatcher.canonicalDuplicatePairKey(firstTransactionId, secondTransactionId)
        if (pairKey.isEmpty()) return false
        localMetadataStore.dismissDuplicatePair(pairKey)
        val latestDismissed = localMetadataStore.dismissedDuplicatePairKeys.value
        _uiState.update { current ->
            current.copy(
                dismissedDuplicatePairKeys = latestDismissed,
                duplicateCandidatePairs = current.duplicateCandidatePairs.filterNot { it.pairKey == pairKey },
            )
        }
        return true
    }

    fun undoBulkAction(undoAction: PassbookBulkUndoAction) {
        if (isFinanceMutationBlocked()) return
        when (undoAction) {
            is PassbookBulkUndoAction.CategoryOverrides -> {
                categoryOverrideStore.applyCategoryKeyOverrides(undoAction.priorCategoryKeyOverrides)
                restoreManualCashCategoriesForUndo(undoAction.priorManualCashCategories)
                if (undoAction.priorAnnotations.isNotEmpty()) {
                    localMetadataStore.restoreAnnotations(undoAction.priorAnnotations)
                }
                val latestOverrides = categoryOverrideStore.overrides.value
                val latestKeyOverrides = categoryOverrideStore.keyOverrides.value
                val latestAnnotations = localMetadataStore.annotations.value
                _uiState.update { current ->
                    current.copy(
                        categoryOverrides = latestOverrides,
                        categoryKeyOverrides = latestKeyOverrides,
                        transactionAnnotations = latestAnnotations,
                    )
                }
            }
            is PassbookBulkUndoAction.Annotations -> {
                localMetadataStore.restoreAnnotations(undoAction.priorAnnotations)
                val latestAnnotations = localMetadataStore.annotations.value
                _uiState.update { current ->
                    current.copy(transactionAnnotations = latestAnnotations)
                }
            }
            is PassbookBulkUndoAction.Merged -> undoMergedDuplicateAction(undoAction)
            is PassbookBulkUndoAction.ReconciliationStatus -> {
                localMetadataStore.restoreAnnotations(undoAction.priorAnnotations)
                val latestAnnotations = localMetadataStore.annotations.value
                _uiState.update { current ->
                    current.copy(transactionAnnotations = latestAnnotations)
                }
            }
        }
    }

    private fun undoMergedDuplicateAction(undoAction: PassbookBulkUndoAction.Merged) {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return
        val restoredManual = undoAction.restoredManualCashExpense
        if (restoredManual != null) {
            localMetadataStore.upsertManualCashExpense(restoredManual)
            reconcileManualNetWorthBalances(previousEntry = null, nextEntry = restoredManual)
        } else {
            localMetadataStore.removeMergedDuplicateLink(undoAction.droppedTransactionId)
        }
        localMetadataStore.restoreAnnotations(
            mapOf(
                undoAction.keptTransactionId to undoAction.priorKeptAnnotation,
                undoAction.droppedTransactionId to undoAction.priorDroppedAnnotation,
            ),
        )
        categoryOverrideStore.applyCategoryKeyOverrides(
            mapOf(
                undoAction.keptTransactionId to undoAction.priorKeptCategoryKeyOverride,
                undoAction.droppedTransactionId to undoAction.priorDroppedCategoryKeyOverride,
            ),
        )
        val latestOverrides = categoryOverrideStore.overrides.value
        val latestKeyOverrides = categoryOverrideStore.keyOverrides.value
        val latestAnnotations = localMetadataStore.annotations.value
        val latestMergedLinks = localMetadataStore.mergedDuplicateLinks.value
        _uiState.update { current ->
            val nextUndoStack = popMergeUndoFromStack(current.pendingMergeUndoStack, undoAction)
            val nextFeedback =
                if (current.pendingBulkActionFeedback?.undoAction == undoAction) {
                    nextUndoStack.lastOrNull()
                } else {
                    current.pendingBulkActionFeedback
                }
            current.copy(
                categoryOverrides = latestOverrides,
                categoryKeyOverrides = latestKeyOverrides,
                transactionAnnotations = latestAnnotations,
                mergedDuplicateLinks = latestMergedLinks,
                pendingMergeUndoStack = nextUndoStack,
                pendingBulkActionFeedback = nextFeedback,
            )
        }
    }

    private fun popMergeUndoFromStack(
        stack: List<PassbookBulkActionFeedback>,
        undoneAction: PassbookBulkUndoAction.Merged,
    ): List<PassbookBulkActionFeedback> {
        val index = stack.indexOfLast { it.undoAction == undoneAction }
        if (index < 0) return stack
        return stack.toMutableList().apply { removeAt(index) }
    }

    private fun restoreManualCashCategoriesForUndo(priorManualCashCategories: Map<String, PassbookExpenseCategory?>) {
        if (priorManualCashCategories.isEmpty()) return
        val existingManualById = localMetadataStore.manualCashExpenses.value.associateBy { it.id }
        val updates =
            priorManualCashCategories.mapNotNull { (txnId, priorCategory) ->
                val existingManual = existingManualById[txnId]
                if (existingManual != null && existingManual.category != priorCategory) {
                    existingManual.copy(category = priorCategory)
                } else {
                    null
                }
            }
        if (updates.isNotEmpty()) {
            localMetadataStore.upsertManualCashExpenses(updates)
        }
    }

    fun dismissBulkActionFeedback(feedbackId: Long) {
        _uiState.update { current ->
            val nextUndoStack = current.pendingMergeUndoStack.filterNot { it.id == feedbackId }
            val nextFeedback =
                if (current.pendingBulkActionFeedback?.id == feedbackId) {
                    null
                } else {
                    current.pendingBulkActionFeedback
                }
            if (nextFeedback == current.pendingBulkActionFeedback && nextUndoStack == current.pendingMergeUndoStack) {
                current
            } else {
                current.copy(
                    pendingBulkActionFeedback = nextFeedback,
                    pendingMergeUndoStack = nextUndoStack,
                )
            }
        }
    }

    fun toggleHideBalances() {
        hasManualHideBalancesToggle = true
        _uiState.update { it.copy(hideBalances = !it.hideBalances) }
    }

    fun toggleAccountFilter(accountId: String) {
        _uiState.update { current ->
            val next = if (current.selectedAccountId == accountId) null else accountId
            current.copy(selectedAccountId = next)
        }
    }

    fun setSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun setDirectionFilter(filter: PassbookDirectionFilter) {
        _uiState.update { it.copy(directionFilter = filter) }
    }

    fun setReconciliationFilter(filter: PassbookReconciliationFilter) {
        _uiState.update { it.copy(reconciliationFilter = filter) }
    }

    fun toggleTransactionClearedStatus(transactionId: String): Boolean {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return false
        val trimmedId = transactionId.trim()
        if (trimmedId.isEmpty()) return false
        val currentStatus =
            localMetadataStore.annotations.value[trimmedId]?.reconciliationStatus
                ?: TransactionReconciliationStatus.UNCLEARED
        if (currentStatus == TransactionReconciliationStatus.RECONCILED) return false
        val nextStatus =
            if (currentStatus == TransactionReconciliationStatus.CLEARED) {
                TransactionReconciliationStatus.UNCLEARED
            } else {
                TransactionReconciliationStatus.CLEARED
            }
        localMetadataStore.batchSetReconciliationStatus(
            transactionIds = setOf(trimmedId),
            status = nextStatus,
        )
        val latestAnnotations = localMetadataStore.annotations.value
        _uiState.update { current ->
            current.copy(transactionAnnotations = latestAnnotations)
        }
        return true
    }

    fun bulkSetReconciliationStatus(
        transactionIds: Set<String>,
        targetStatus: TransactionReconciliationStatus,
    ) {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return
        if (targetStatus == TransactionReconciliationStatus.RECONCILED) return
        val existingAnnotations = localMetadataStore.annotations.value
        var skippedReconciledCount = 0
        val unlockedIds = LinkedHashSet<String>()
        for (rawId in transactionIds) {
            val txnId = rawId.trim()
            if (txnId.isEmpty()) continue
            val currentStatus =
                existingAnnotations[txnId]?.reconciliationStatus ?: TransactionReconciliationStatus.UNCLEARED
            if (currentStatus == TransactionReconciliationStatus.RECONCILED) {
                skippedReconciledCount++
            } else {
                unlockedIds.add(txnId)
            }
        }
        if (unlockedIds.isEmpty()) {
            if (skippedReconciledCount > 0) {
                val feedback =
                    buildBulkReconciliationFeedback(
                        targetStatus = targetStatus,
                        affectedCount = 0,
                        skippedReconciledCount = skippedReconciledCount,
                        priorAnnotations = emptyMap(),
                    )
                _uiState.update { current ->
                    current.copy(
                        selectedTransactionIds = emptySet(),
                        isActivitySelectionModeActive = false,
                        pendingBulkActionFeedback = feedback,
                    )
                }
            }
            return
        }
        val priorAnnotations = unlockedIds.associateWith { existingAnnotations[it] }
        localMetadataStore.batchSetReconciliationStatus(
            transactionIds = unlockedIds,
            status = targetStatus,
        )
        val feedback =
            buildBulkReconciliationFeedback(
                targetStatus = targetStatus,
                affectedCount = unlockedIds.size,
                skippedReconciledCount = skippedReconciledCount,
                priorAnnotations = priorAnnotations,
            )
        val latestAnnotations = localMetadataStore.annotations.value
        _uiState.update { current ->
            current.copy(
                transactionAnnotations = latestAnnotations,
                selectedTransactionIds = emptySet(),
                isActivitySelectionModeActive = false,
                pendingBulkActionFeedback = feedback,
            )
        }
    }

    private fun buildBulkReconciliationFeedback(
        targetStatus: TransactionReconciliationStatus,
        affectedCount: Int,
        skippedReconciledCount: Int,
        priorAnnotations: Map<String, TransactionAnnotation?>,
    ): PassbookBulkActionFeedback =
        PassbookBulkActionFeedback(
            id = bulkFeedbackSequence.incrementAndGet(),
            kind =
                if (targetStatus == TransactionReconciliationStatus.CLEARED) {
                    PassbookBulkActionKind.MarkedCleared(
                        affectedCount = affectedCount,
                        skippedReconciledCount = skippedReconciledCount,
                    )
                } else {
                    PassbookBulkActionKind.MarkedUncleared(
                        affectedCount = affectedCount,
                        skippedReconciledCount = skippedReconciledCount,
                    )
                },
            undoAction = PassbookBulkUndoAction.ReconciliationStatus(priorAnnotations = priorAnnotations),
        )

    fun completeAccountReconciliation(
        accountId: String,
        statementBalancePaise: Long,
        reconciledAtEpochMillis: Long = timeConfigFlow.value.pinnedReferenceTimeMillis ?: System.currentTimeMillis(),
    ): Boolean {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return false
        val trimmedAccountId = accountId.trim()
        if (trimmedAccountId.isEmpty()) return false
        val state = _uiState.value
        val account =
            state.summary.accounts.firstOrNull { it.accountId == trimmedAccountId }
                ?: state.hiddenAccounts.firstOrNull { it.accountId == trimmedAccountId }
                ?: return false
        val summary =
            PassbookReconciliationCalculator.computeSummary(
                account = account,
                allTransactions = state.summary.allTransactions,
                annotations = localMetadataStore.annotations.value,
                checkpoint = localMetadataStore.reconciliationCheckpoints.value[trimmedAccountId],
                cashWalletOpeningBalance = state.cashWalletOpeningBalance,
                offlineFxRates = localMetadataStore.offlineFxRates.value,
            )
        if (summary.hasBlockedClearedForeignTransactions) return false
        val clearedIds = summary.clearedUnlockedTransactionIds
        if (clearedIds.isNotEmpty()) {
            localMetadataStore.batchSetReconciliationStatus(
                transactionIds = clearedIds.toSet(),
                status = TransactionReconciliationStatus.RECONCILED,
                reconciledAtEpochMillis = reconciledAtEpochMillis,
            )
        }
        localMetadataStore.setAccountReconciliationCheckpoint(
            accountId = trimmedAccountId,
            reconciledBalancePaise = statementBalancePaise,
            reconciledAtEpochMillis = reconciledAtEpochMillis,
            currencyCode = summary.currencyCode,
        )
        val latestAnnotations = localMetadataStore.annotations.value
        val latestCheckpoints = localMetadataStore.reconciliationCheckpoints.value
        _uiState.update { current ->
            current.copy(
                transactionAnnotations = latestAnnotations,
                reconciliationCheckpoints = latestCheckpoints,
            )
        }
        return true
    }

    fun createReconciliationAdjustment(
        accountId: String,
        differencePaise: Long,
        merchantName: String = "Reconciliation adjustment",
        note: String = "Created during offline account reconciliation",
        occurredAtEpochMillis: Long = timeConfigFlow.value.pinnedReferenceTimeMillis ?: System.currentTimeMillis(),
    ): ManualCashExpense? {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return null
        val direction = PassbookReconciliationCalculator.adjustmentDirectionForDifference(differencePaise) ?: return null
        val state = _uiState.value
        val account =
            state.summary.accounts.firstOrNull { it.accountId == accountId }
                ?: state.hiddenAccounts.firstOrNull { it.accountId == accountId }
                ?: return null
        val reconSummary =
            PassbookReconciliationCalculator.computeSummary(
                account = account,
                allTransactions = state.summary.allTransactions,
                annotations = localMetadataStore.annotations.value,
                checkpoint = localMetadataStore.reconciliationCheckpoints.value[account.accountId],
                cashWalletOpeningBalance = state.cashWalletOpeningBalance,
                offlineFxRates = localMetadataStore.offlineFxRates.value,
            )
        if (reconSummary.hasBlockedClearedForeignTransactions) return null
        val entry =
            ManualCashExpense(
                merchantName = merchantName.trim().ifEmpty { "Reconciliation adjustment" },
                amountPaise = kotlin.math.abs(differencePaise),
                category = PassbookExpenseCategory.OTHER,
                occurredAtEpochMillis = occurredAtEpochMillis,
                note = note.trim(),
                tags = emptyList(),
                updatedAtEpochMillis = occurredAtEpochMillis,
                state = FinancialTransactionState.POSTED_EXPENSE,
                direction = direction,
                accountId = account.accountId,
                institution = account.institution,
                accountKind = account.accountKind,
                last4 = account.last4,
                currencyCode = reconSummary.currencyCode,
            )
        localMetadataStore.upsertManualCashExpense(entry)
        localMetadataStore.batchSetReconciliationStatus(
            transactionIds = setOf(entry.id),
            status = TransactionReconciliationStatus.CLEARED,
        )
        val latestAnnotations = localMetadataStore.annotations.value
        _uiState.update { current ->
            current.copy(transactionAnnotations = latestAnnotations)
        }
        return entry
    }

    fun setActivitySortOrder(sortOrder: PassbookActivitySortOrder) {
        _uiState.update { current ->
            if (current.activitySortOrder == sortOrder) {
                current
            } else {
                current.copy(activitySortOrder = sortOrder)
            }
        }
    }

    fun toggleCategoryFilter(category: PassbookExpenseCategory) {
        toggleCategoryKeyFilter(PassbookCategoryKey.of(category))
    }

    fun toggleCategoryKeyFilter(categoryKey: PassbookCategoryKey) {
        _uiState.update { current ->
            val nextKey = if (current.effectiveSelectedCategoryKey == categoryKey) null else categoryKey
            current.copy(
                selectedCategory = nextKey?.builtInOrNull,
                selectedCategoryKey = nextKey,
            )
        }
    }

    fun toggleCurrencyFilter(currencyCode: String) {
        val normalized = currencyCode.trim().uppercase(Locale.ROOT)
        if (normalized.isEmpty()) return
        _uiState.update { current ->
            val next = if (current.selectedCurrencyCode.equals(normalized, ignoreCase = true)) null else normalized
            val availableCurrencies = current.availableCurrencyCodes
            val effectiveBefore =
                resolvePassbookAmountFilterCurrencyCode(
                    selectedCurrencyCode = current.selectedCurrencyCode,
                    availableCurrencyCodes = availableCurrencies,
                )
            val shouldClearAmountFilter =
                current.hasActiveAmountFilter &&
                    (
                        (next == null && availableCurrencies.size > 1) ||
                            (next != null && !next.equals(effectiveBefore, ignoreCase = true))
                    )
            current.copy(
                selectedCurrencyCode = next,
                minAmountPaise = if (shouldClearAmountFilter) null else current.minAmountPaise,
                maxAmountPaise = if (shouldClearAmountFilter) null else current.maxAmountPaise,
            )
        }
    }

    fun toggleTagFilter(tag: String) {
        val trimmed = tag.trim()
        if (trimmed.isEmpty()) return
        _uiState.update { current ->
            val next = if (current.selectedTag.equals(trimmed, ignoreCase = true)) null else trimmed
            current.copy(selectedTag = next)
        }
    }

    fun togglePaymentRailFilter(paymentRail: PaymentRail) {
        _uiState.update { current ->
            val next = if (current.selectedPaymentRail == paymentRail) null else paymentRail
            current.copy(selectedPaymentRail = next)
        }
    }

    fun toggleMerchantFilter(
        merchantKey: String,
        merchantLabel: String? = null,
    ) {
        _uiState.update { current ->
            if (current.selectedMerchantKey == merchantKey) {
                current.copy(
                    selectedMerchantKey = null,
                    selectedMerchantLabel = null,
                )
            } else {
                current.copy(
                    selectedMerchantKey = merchantKey,
                    selectedMerchantLabel = merchantLabel?.takeIf { it.isNotBlank() } ?: merchantKey,
                )
            }
        }
    }

    fun toggleTrendMonthFilter(yearMonth: YearMonth) {
        _uiState.update { current ->
            val next = if (current.selectedTrendYearMonth == yearMonth) null else yearMonth
            current.copy(selectedTrendYearMonth = next)
        }
    }

    fun toggleRecurringBillFilter(
        merchantKey: String,
        merchantLabel: String? = null,
    ) {
        _uiState.update { current ->
            if (current.selectedRecurringMerchantKey == merchantKey) {
                current.copy(
                    selectedRecurringMerchantKey = null,
                    selectedRecurringMerchantLabel = null,
                )
            } else {
                current.copy(
                    selectedRecurringMerchantKey = merchantKey,
                    selectedRecurringMerchantLabel = merchantLabel?.takeIf { it.isNotBlank() } ?: merchantKey,
                )
            }
        }
    }

    fun setCategoryOverride(
        transactionId: String,
        category: PassbookExpenseCategory?,
    ) {
        if (isFinanceMutationBlocked()) return
        setCategoryKeyOverride(transactionId, category?.let(PassbookCategoryKey::of))
    }

    fun setCategoryKeyOverride(
        transactionId: String,
        categoryKey: PassbookCategoryKey?,
    ) {
        if (isFinanceMutationBlocked()) return
        if (isManualCashTransactionId(transactionId)) {
            val existing =
                localMetadataStore.manualCashExpenses.value.firstOrNull { it.id == transactionId }
            if (categoryKey != null && categoryKey.isCustom) {
                if (existing != null) {
                    localMetadataStore.upsertManualCashExpense(existing.copy(category = null))
                }
                categoryOverrideStore.setCategoryKeyOverride(transactionId, categoryKey)
            } else {
                categoryOverrideStore.setCategoryKeyOverride(transactionId, null)
                if (existing != null) {
                    localMetadataStore.upsertManualCashExpense(existing.copy(category = categoryKey?.builtInOrNull))
                }
            }
        } else {
            categoryOverrideStore.setCategoryKeyOverride(transactionId, categoryKey)
        }
        val latestOverrides = categoryOverrideStore.overrides.value
        val latestKeyOverrides = categoryOverrideStore.keyOverrides.value
        _uiState.update { current ->
            if (current.categoryOverrides == latestOverrides && current.categoryKeyOverrides == latestKeyOverrides) {
                current
            } else {
                current.copy(
                    categoryOverrides = latestOverrides,
                    categoryKeyOverrides = latestKeyOverrides,
                )
            }
        }
    }

    fun clearCategoryOverride(transactionId: String) {
        if (isFinanceMutationBlocked()) return
        setCategoryKeyOverride(transactionId, null)
    }

    fun setMerchantCategoryRule(
        merchantNormalized: String,
        categoryKey: PassbookCategoryKey?,
    ) {
        if (isFinanceMutationBlocked()) return
        customCategoryStore.setMerchantCategoryRule(merchantNormalized, categoryKey)
        syncMerchantRulesState()
    }

    fun saveMerchantRule(
        pattern: String,
        matchMode: PassbookMerchantRuleMatchMode,
        categoryKey: PassbookCategoryKey,
        replacingPattern: String? = null,
        replacingMatchMode: PassbookMerchantRuleMatchMode? = null,
    ): PassbookMerchantRuleSaveResult {
        if (isFinanceMutationBlocked()) {
            return PassbookMerchantRuleSaveResult.Invalid(PassbookMerchantRuleValidationError.NO_ACTIONS_CONFIGURED)
        }
        val result =
            customCategoryStore.saveMerchantRule(
                pattern = pattern,
                matchMode = matchMode,
                categoryKey = categoryKey,
                replacingPattern = replacingPattern,
                replacingMatchMode = replacingMatchMode,
            )
        if (result is PassbookMerchantRuleSaveResult.Saved) {
            syncMerchantRulesState()
        }
        return result
    }

    fun saveMerchantRule(
        pattern: String,
        matchMode: PassbookMerchantRuleMatchMode,
        actions: PassbookMerchantRuleActions,
        replacingPattern: String? = null,
        replacingMatchMode: PassbookMerchantRuleMatchMode? = null,
    ): PassbookMerchantRuleSaveResult {
        if (isFinanceMutationBlocked()) {
            return PassbookMerchantRuleSaveResult.Invalid(PassbookMerchantRuleValidationError.NO_ACTIONS_CONFIGURED)
        }
        val result =
            customCategoryStore.saveMerchantRule(
                pattern = pattern,
                matchMode = matchMode,
                actions = actions,
                replacingPattern = replacingPattern,
                replacingMatchMode = replacingMatchMode,
            )
        if (result is PassbookMerchantRuleSaveResult.Saved) {
            syncMerchantRulesState()
        }
        return result
    }

    fun deleteMerchantRule(
        pattern: String,
        matchMode: PassbookMerchantRuleMatchMode,
    ): Boolean {
        if (isFinanceMutationBlocked()) return false
        val deleted = customCategoryStore.deleteMerchantRule(pattern, matchMode)
        if (deleted) {
            syncMerchantRulesState()
        }
        return deleted
    }

    fun applyMerchantRuleRetroactively(
        pattern: String,
        matchMode: PassbookMerchantRuleMatchMode,
        categoryKey: PassbookCategoryKey,
    ): Int {
        if (isFinanceMutationBlocked()) return 0
        return applyMerchantRuleRetroactively(
            pattern = pattern,
            matchMode = matchMode,
            actions = PassbookMerchantRuleActions(categoryKey = categoryKey.targetOrNull),
        )
    }

    fun applyMerchantRuleRetroactively(
        pattern: String,
        matchMode: PassbookMerchantRuleMatchMode,
        actions: PassbookMerchantRuleActions,
    ): Int {
        if (isFinanceMutationBlocked()) return 0
        val currentState = _uiState.value
        val preview =
            PassbookMerchantRuleEngine.computeMatchPreview(
                preparedTransactions =
                    currentState.derivedCache.preparedMerchantRuleTransactions(
                        currentState.summary.allTransactions,
                    ),
                categoryKeyOverrides = currentState.effectiveCategoryKeyOverrides,
                compiledRuleIndex =
                    currentState.derivedCache.compiledMerchantRuleIndex(
                        merchantCategoryRules = currentState.merchantCategoryRules,
                        merchantPatternRules = currentState.merchantPatternRules,
                        exactMerchantRuleActions = currentState.exactMerchantRuleActions,
                    ),
                pattern = pattern,
                matchMode = matchMode,
                targetCategoryKey = actions.categoryKey ?: PassbookCategoryKey.KEEP_CURRENT,
                annotations = currentState.transactionAnnotations,
                targetActions = actions,
            )
        if (preview.allConflictingTransactionIds.isEmpty()) {
            return 0
        }
        if (preview.conflictingTransactionIds.isNotEmpty()) {
            categoryOverrideStore.applyCategoryKeyOverrides(
                preview.conflictingTransactionIds.associateWith { null },
            )
        }
        if (preview.conflictingExclusionTransactionIds.isNotEmpty()) {
            localMetadataStore.setExcludeFromSpendOverrides(preview.conflictingExclusionTransactionIds, null)
        }
        val latestOverrides = categoryOverrideStore.overrides.value
        val latestKeyOverrides = categoryOverrideStore.keyOverrides.value
        val latestAnnotations = localMetadataStore.annotations.value
        _uiState.update { current ->
            if (
                current.categoryOverrides == latestOverrides &&
                current.categoryKeyOverrides == latestKeyOverrides &&
                current.transactionAnnotations == latestAnnotations
            ) {
                current
            } else {
                current.copy(
                    categoryOverrides = latestOverrides,
                    categoryKeyOverrides = latestKeyOverrides,
                    transactionAnnotations = latestAnnotations,
                )
            }
        }
        return preview.allConflictingTransactionIds.size
    }

    private fun syncMerchantRulesState() {
        val latestRules = customCategoryStore.merchantRules.value
        val latestPatternRules = customCategoryStore.merchantPatternRules.value
        val latestRuleLabels = customCategoryStore.merchantRuleLabels.value
        val latestExactActions = customCategoryStore.exactMerchantRuleActions.value
        _uiState.update { current ->
            val rulesUnchanged =
                current.merchantCategoryRules == latestRules &&
                    current.merchantPatternRules == latestPatternRules
            val metadataUnchanged =
                current.exactMerchantRuleActions == latestExactActions &&
                    current.merchantRuleLabels == latestRuleLabels
            if (rulesUnchanged && metadataUnchanged) {
                current
            } else {
                current.copy(
                    merchantCategoryRules = latestRules,
                    merchantPatternRules = latestPatternRules,
                    exactMerchantRuleActions = latestExactActions,
                    merchantRuleLabels = latestRuleLabels,
                )
            }
        }
    }

    fun setRecurringCommitmentLifecycleState(
        merchantKey: String,
        lifecycleState: PassbookCommitmentLifecycleState,
    ) {
        if (isFinanceMutationBlocked()) return
        recurringCommitmentStore.setLifecycleState(merchantKey, lifecycleState)
        syncRecurringCommitmentOverrides()
    }

    fun setRecurringCommitmentRemainingInstallments(
        merchantKey: String,
        remainingInstallments: Int?,
    ) {
        if (isFinanceMutationBlocked()) return
        recurringCommitmentStore.setRemainingInstallments(merchantKey, remainingInstallments)
        syncRecurringCommitmentOverrides()
    }

    fun setCadenceOverride(
        merchantKey: String,
        cadenceOverride: PassbookRecurringCadence?,
    ) {
        if (isFinanceMutationBlocked()) return
        recurringCommitmentStore.setCadenceOverride(merchantKey, cadenceOverride)
        syncRecurringCommitmentOverrides()
    }

    fun updateRecurringCommitmentOverride(
        merchantKey: String,
        lifecycleState: PassbookCommitmentLifecycleState,
        remainingInstallments: Int?,
    ) {
        if (isFinanceMutationBlocked()) return
        recurringCommitmentStore.updateCommitmentOverride(
            merchantKey = merchantKey,
            lifecycleState = lifecycleState,
            remainingInstallments = remainingInstallments,
        )
        syncRecurringCommitmentOverrides()
    }

    fun updateRecurringCommitmentOverride(
        merchantKey: String,
        lifecycleState: PassbookCommitmentLifecycleState,
        remainingInstallments: Int?,
        cadenceOverride: PassbookRecurringCadence?,
    ) {
        if (isFinanceMutationBlocked()) return
        recurringCommitmentStore.updateCommitmentOverride(
            merchantKey = merchantKey,
            lifecycleState = lifecycleState,
            remainingInstallments = remainingInstallments,
            cadenceOverride = cadenceOverride,
        )
        syncRecurringCommitmentOverrides()
    }

    fun setRecurringCommitmentReminderSettings(
        merchantKey: String,
        reminderEnabled: Boolean,
        reminderLeadDays: Int?,
    ) {
        if (isFinanceMutationBlocked()) return
        recurringCommitmentStore.setReminderSettings(
            merchantKey = merchantKey,
            reminderEnabled = reminderEnabled,
            reminderLeadDays = reminderLeadDays,
        )
        syncRecurringCommitmentOverrides()
    }

    @Volatile
    private var recurringRenewalReconciler: ((Boolean) -> Unit)? = null

    fun setRecurringRenewalReconciler(reconciler: ((cancelAllNotifications: Boolean) -> Unit)?) {
        recurringRenewalReconciler = reconciler
    }

    private fun reconcileRecurringRenewalAlerts(cancelAllNotifications: Boolean = false) {
        recurringRenewalReconciler?.invoke(cancelAllNotifications)
    }

    fun setRecurringRenewalAlertsEnabled(enabled: Boolean) {
        if (isFinanceMutationBlocked()) return
        recurringCommitmentStore.setRenewalAlertNotificationsEnabled(enabled)
        _uiState.update { current ->
            if (current.recurringRenewalAlertsEnabled == enabled) {
                current
            } else {
                current.copy(recurringRenewalAlertsEnabled = enabled)
            }
        }
        reconcileRecurringRenewalAlerts(cancelAllNotifications = !enabled)
    }

    fun setRecurringRenewalDefaultLeadDays(leadDays: Int) {
        if (isFinanceMutationBlocked()) return
        val sanitized = PassbookRecurringRenewalAlertKeys.sanitizeLeadDays(leadDays) ?: return
        recurringCommitmentStore.setRenewalAlertDefaultLeadDays(sanitized)
        _uiState.update { current ->
            if (current.recurringRenewalDefaultLeadDays == sanitized) {
                current
            } else {
                current.copy(recurringRenewalDefaultLeadDays = sanitized)
            }
        }
        reconcileRecurringRenewalAlerts()
    }

    fun clearRecurringCommitmentOverride(merchantKey: String) {
        if (isFinanceMutationBlocked()) return
        recurringCommitmentStore.clearOverride(merchantKey)
        syncRecurringCommitmentOverrides()
    }

    private fun syncRecurringCommitmentOverrides() {
        val latest = recurringCommitmentStore.overrides.value
        _uiState.update { current ->
            if (current.recurringCommitmentOverrides == latest) {
                current
            } else {
                current.copy(recurringCommitmentOverrides = latest)
            }
        }
        reconcileRecurringRenewalAlerts()
    }

    private fun observeManualRecurringStore() {
        viewModelScope.launch {
            manualRecurringStore.templates.collect { templates ->
                _uiState.update { current ->
                    if (current.manualRecurringTemplates == templates) {
                        current
                    } else {
                        current.copy(manualRecurringTemplates = templates)
                    }
                }
                processDueManualRecurringOccurrences()
            }
        }
        viewModelScope.launch {
            manualRecurringStore.occurrences.collect { occurrences ->
                _uiState.update { current ->
                    if (current.manualRecurringOccurrences == occurrences) {
                        current
                    } else {
                        current.copy(manualRecurringOccurrences = occurrences)
                    }
                }
                processDueManualRecurringOccurrences()
            }
        }
    }

    fun saveManualRecurringTemplate(template: ManualRecurringTemplate) {
        if (isFinanceMutationBlocked()) return
        manualRecurringStore.upsertTemplate(template)
        syncManualRecurringStateAndProcessDue()
    }

    fun deleteManualRecurringTemplate(templateId: String) {
        if (isFinanceMutationBlocked()) return
        manualRecurringStore.deleteTemplate(templateId)
        syncManualRecurringStateAndProcessDue()
    }

    fun setManualRecurringTemplateLifecycleState(
        templateId: String,
        lifecycleState: PassbookCommitmentLifecycleState,
    ) {
        if (isFinanceMutationBlocked()) return
        manualRecurringStore.setLifecycleState(templateId, lifecycleState)
        syncManualRecurringStateAndProcessDue()
    }

    fun confirmDueManualRecurringOccurrence(dueOccurrence: DueManualRecurringOccurrence) {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return
        val existing = manualRecurringStore.occurrences.value[dueOccurrence.occurrenceKey]
        if (existing != null) {
            processDueManualRecurringOccurrences()
            return
        }
        val expense =
            PassbookManualRecurringScheduleEngine.buildManualCashExpenseForOccurrence(
                template = dueOccurrence.template,
                dueDate = dueOccurrence.dueDate,
            )
        upsertManualCashExpenseWithCategoryKey(expense, dueOccurrence.template.categoryKey)
        manualRecurringStore.recordOccurrenceProcessed(
            ProcessedManualRecurringEntry(
                templateId = dueOccurrence.template.id,
                dueDate = dueOccurrence.dueDate,
                status = PassbookManualRecurringOccurrenceStatus.POSTED,
                postedExpenseId = expense.id,
            ),
        )
        syncManualRecurringStateAndProcessDue()
    }

    fun confirmEditedDueManualRecurringOccurrence(
        dueOccurrence: DueManualRecurringOccurrence,
        editedExpense: ManualCashExpense,
        categoryKey: PassbookCategoryKey?,
    ) {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return
        val existing = manualRecurringStore.occurrences.value[dueOccurrence.occurrenceKey]
        if (existing != null) {
            processDueManualRecurringOccurrences()
            return
        }
        val nowMillis = _uiState.value.referenceTimeMillis
        val deterministicId =
            PassbookManualRecurringScheduleEngine.deterministicExpenseId(
                templateId = dueOccurrence.template.id,
                dueDate = dueOccurrence.dueDate,
            )
        val expenseToSave =
            editedExpense.copy(
                id = deterministicId,
                updatedAtEpochMillis = nowMillis,
            )
        upsertManualCashExpenseWithCategoryKey(expenseToSave, categoryKey)
        manualRecurringStore.recordOccurrenceProcessed(
            ProcessedManualRecurringEntry(
                templateId = dueOccurrence.template.id,
                dueDate = dueOccurrence.dueDate,
                status = PassbookManualRecurringOccurrenceStatus.POSTED,
                postedExpenseId = deterministicId,
            ),
        )
        syncManualRecurringStateAndProcessDue()
    }

    fun skipDueManualRecurringOccurrence(dueOccurrence: DueManualRecurringOccurrence) {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return
        val existing = manualRecurringStore.occurrences.value[dueOccurrence.occurrenceKey]
        if (existing != null) {
            processDueManualRecurringOccurrences()
            return
        }
        manualRecurringStore.recordOccurrenceProcessed(
            ProcessedManualRecurringEntry(
                templateId = dueOccurrence.template.id,
                dueDate = dueOccurrence.dueDate,
                status = PassbookManualRecurringOccurrenceStatus.SKIPPED,
                postedExpenseId = null,
            ),
        )
        syncManualRecurringStateAndProcessDue()
    }

    fun undoSkipDueManualRecurringOccurrence(dueOccurrence: DueManualRecurringOccurrence) {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return
        val unskipped =
            manualRecurringStore.unskipOccurrence(
                templateId = dueOccurrence.template.id,
                dueDate = dueOccurrence.dueDate,
            )
        if (unskipped) {
            syncManualRecurringStateAndProcessDue()
        }
    }

    fun refreshDueManualRecurringOccurrences(referenceTimeMillisOverride: Long? = null) {
        processDueManualRecurringOccurrences(referenceTimeMillisOverride = referenceTimeMillisOverride)
    }

    private fun syncManualRecurringStateAndProcessDue() {
        val latestTemplates = manualRecurringStore.templates.value
        val latestOccurrences = manualRecurringStore.occurrences.value
        _uiState.update { current ->
            if (
                current.manualRecurringTemplates == latestTemplates &&
                current.manualRecurringOccurrences == latestOccurrences
            ) {
                current
            } else {
                current.copy(
                    manualRecurringTemplates = latestTemplates,
                    manualRecurringOccurrences = latestOccurrences,
                )
            }
        }
        processDueManualRecurringOccurrences()
        reconcileRecurringRenewalAlerts()
    }

    private fun processDueManualRecurringOccurrences(referenceTimeMillisOverride: Long? = null) {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) {
            _uiState.update { current ->
                if (current.dueManualRecurringOccurrences.isEmpty()) {
                    current
                } else {
                    current.copy(dueManualRecurringOccurrences = emptyList())
                }
            }
            return
        }
        val referenceMillis = referenceTimeMillisOverride ?: _uiState.value.referenceTimeMillis
        val templates = manualRecurringStore.templates.value
        val occurrences = manualRecurringStore.occurrences.value
        val evaluation =
            PassbookManualRecurringScheduleEngine.evaluateDueOccurrences(
                templates = templates,
                processedKeys = occurrences.keys,
                referenceTimeMillis = referenceMillis,
            )
        if (evaluation.autoPostDue.isNotEmpty()) {
            autoPostDueManualRecurringOccurrences(evaluation.autoPostDue)
        }
        val refreshedTemplates = manualRecurringStore.templates.value
        val refreshedOccurrences = manualRecurringStore.occurrences.value
        _uiState.update { current ->
            if (
                current.manualRecurringTemplates == refreshedTemplates &&
                current.manualRecurringOccurrences == refreshedOccurrences &&
                current.dueManualRecurringOccurrences == evaluation.confirmDue
            ) {
                current
            } else {
                current.copy(
                    manualRecurringTemplates = refreshedTemplates,
                    manualRecurringOccurrences = refreshedOccurrences,
                    dueManualRecurringOccurrences = evaluation.confirmDue,
                )
            }
        }
    }

    private fun autoPostDueManualRecurringOccurrences(autoPostDue: List<DueManualRecurringOccurrence>) {
        val expensesWithKeys = ArrayList<Pair<ManualCashExpense, PassbookCategoryKey?>>(autoPostDue.size)
        val records = ArrayList<ProcessedManualRecurringEntry>(autoPostDue.size)
        autoPostDue.forEach { due ->
            val expense =
                PassbookManualRecurringScheduleEngine.buildManualCashExpenseForOccurrence(
                    template = due.template,
                    dueDate = due.dueDate,
                )
            val normalizedId = normalizeManualCashExpenseId(expense.id)
            expensesWithKeys.add(expense.copy(id = normalizedId) to due.template.categoryKey)
            records.add(
                ProcessedManualRecurringEntry(
                    templateId = due.template.id,
                    dueDate = due.dueDate,
                    status = PassbookManualRecurringOccurrenceStatus.POSTED,
                    postedExpenseId = normalizedId,
                ),
            )
        }
        upsertManualCashExpensesWithCategoryKeys(expensesWithKeys)
        manualRecurringStore.recordOccurrencesProcessedBatch(records)
    }

    @Suppress("LongParameterList")
    fun createSavingsGoal(
        name: String,
        targetAmountPaise: Long,
        targetDateEpochMillis: Long? = null,
        note: String? = null,
        currencyCode: String = "INR",
        links: List<PassbookSavingsGoalLinkInput> = emptyList(),
    ): PassbookSavingsGoal? {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return null
        val created =
            savingsGoalStore.createGoal(
                name = name,
                targetAmountPaise = targetAmountPaise,
                currencyCode = currencyCode,
                targetDateEpochMillis = targetDateEpochMillis,
                note = note,
                links = links,
            )
        syncSavingsGoalsState()
        return created
    }

    @Suppress("LongParameterList")
    fun updateSavingsGoal(
        goalId: String,
        name: String,
        targetAmountPaise: Long,
        targetDateEpochMillis: Long? = null,
        note: String? = null,
        currencyCode: String? = null,
        links: List<PassbookSavingsGoalLinkInput>? = null,
    ): Boolean {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return false
        val updated =
            savingsGoalStore.updateGoal(
                goalId = goalId,
                name = name,
                targetAmountPaise = targetAmountPaise,
                currencyCode = currencyCode,
                targetDateEpochMillis = targetDateEpochMillis,
                note = note,
                links = links,
            )
        syncSavingsGoalsState()
        return updated
    }

    fun setSavingsGoalArchived(
        goalId: String,
        archived: Boolean,
    ): Boolean {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return false
        val updated = savingsGoalStore.setGoalArchived(goalId = goalId, archived = archived)
        syncSavingsGoalsState()
        return updated
    }

    fun deleteSavingsGoal(goalId: String): Boolean {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return false
        val deleted = savingsGoalStore.deleteGoal(goalId = goalId)
        syncSavingsGoalsState()
        return deleted
    }

    fun logSavingsGoalContribution(
        goalId: String,
        amountPaise: Long,
        note: String? = null,
        occurredAtEpochMillis: Long? = null,
    ): PassbookSavingsGoalContribution? {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return null
        val logged =
            savingsGoalStore.logContribution(
                goalId = goalId,
                amountPaise = amountPaise,
                note = note,
                occurredAtEpochMillis = occurredAtEpochMillis,
            )
        syncSavingsGoalsState()
        return logged
    }

    fun deleteSavingsGoalContribution(contributionId: String): Boolean {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return false
        val deleted = savingsGoalStore.deleteContribution(contributionId = contributionId)
        syncSavingsGoalsState()
        return deleted
    }

    private fun syncSavingsGoalsState() {
        val latestGoals = savingsGoalStore.goals.value
        val latestContributions = savingsGoalStore.contributions.value
        val latestLinks = savingsGoalStore.links.value
        _uiState.update { current ->
            if (
                current.savingsGoals == latestGoals &&
                current.savingsGoalContributions == latestContributions &&
                current.savingsGoalLinks == latestLinks
            ) {
                current
            } else {
                current.copy(
                    savingsGoals = latestGoals,
                    savingsGoalContributions = latestContributions,
                    savingsGoalLinks = latestLinks,
                )
            }
        }
    }

    @Suppress("LongParameterList")
    fun createIouEntry(
        counterpartyName: String,
        direction: PassbookIouDirection,
        principalAmountPaise: Long,
        sourceTransactionId: String? = null,
        dueDateEpochMillis: Long? = null,
        note: String? = null,
        currencyCode: String = "INR",
    ): PassbookIouEntry? {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return null
        val created =
            iouStore.createEntry(
                counterpartyName = counterpartyName,
                direction = direction,
                principalAmountPaise = principalAmountPaise,
                currencyCode = currencyCode,
                sourceTransactionId = sourceTransactionId,
                dueDateEpochMillis = dueDateEpochMillis,
                note = note,
            )
        syncIouState()
        return created
    }

    @Suppress("LongParameterList")
    fun updateIouEntry(
        iouId: String,
        counterpartyName: String,
        direction: PassbookIouDirection,
        principalAmountPaise: Long,
        dueDateEpochMillis: Long? = null,
        note: String? = null,
        currencyCode: String? = null,
    ): Boolean {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return false
        val normalizedId = iouId.trim()
        val priorEntry = iouStore.entries.value.firstOrNull { it.iouId == normalizedId }
        val updated =
            iouStore.updateEntry(
                iouId = iouId,
                counterpartyName = counterpartyName,
                direction = direction,
                principalAmountPaise = principalAmountPaise,
                currencyCode = currencyCode,
                dueDateEpochMillis = dueDateEpochMillis,
                note = note,
            )
        syncIouState()
        if (updated && priorEntry != null) {
            reconcileSplitSpendAnnotation(priorEntry)
        }
        return updated
    }

    fun deleteIouEntry(iouId: String): Boolean {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return false
        val normalizedId = iouId.trim()
        val priorEntry = iouStore.entries.value.firstOrNull { it.iouId == normalizedId }
        val deleted = iouStore.deleteEntry(iouId = iouId)
        syncIouState()
        if (deleted && priorEntry != null) {
            reconcileSplitSpendAnnotation(priorEntry)
        }
        return deleted
    }

    fun recordIouSettlement(
        iouId: String,
        amountPaise: Long,
        repaymentTransactionId: String? = null,
        note: String? = null,
        settledAtEpochMillis: Long? = null,
    ): PassbookIouSettlementLink? {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return null
        val normalizedRepaymentTxId = repaymentTransactionId?.trim()?.takeIf { it.isNotEmpty() }
        val linkedTransaction =
            normalizedRepaymentTxId?.let { txId ->
                _uiState.value.summary.allTransactions
                    .firstOrNull { it.id == txId }
            }
        val recorded =
            iouStore.recordSettlement(
                iouId = iouId,
                amountPaise = amountPaise,
                repaymentTransactionId = normalizedRepaymentTxId,
                note = note,
                settledAtEpochMillis = settledAtEpochMillis,
                repaymentCurrencyCode = linkedTransaction?.currencyCode,
            )
        syncIouState()
        return recorded
    }

    fun deleteIouSettlement(settlementId: String): Boolean {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return false
        val deleted = iouStore.deleteSettlement(settlementId = settlementId)
        syncIouState()
        return deleted
    }

    fun settleAllCounterpartyIous(
        normalizedCounterpartyKey: String,
        currencyCode: String = "INR",
        note: String? = null,
        settledAtEpochMillis: Long? = null,
    ): List<PassbookIouSettlementLink> {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return emptyList()
        val created =
            iouStore.settleAllForCounterparty(
                normalizedCounterpartyKey = normalizedCounterpartyKey,
                currencyCode = currencyCode,
                note = note,
                settledAtEpochMillis = settledAtEpochMillis,
            )
        syncIouState()
        return created
    }

    @Suppress("LongParameterList")
    fun saveTransactionBillSplit(
        transactionId: String,
        transactionAmountPaise: Long,
        splitMode: PassbookSplitMode,
        currencyCode: String,
        participants: List<PassbookSplitBatchParticipant>,
        note: String? = null,
        dueDateEpochMillis: Long? = null,
        allowDeleteSettledIouIds: Set<String> = emptySet(),
    ): PassbookSplitBatchSaveResult {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) {
            return PassbookSplitBatchSaveResult.Invalid
        }
        val result =
            iouStore.saveSplitBatch(
                sourceTransactionId = transactionId,
                splitMode = splitMode,
                currencyCode = currencyCode,
                participants = participants,
                note = note,
                dueDateEpochMillis = dueDateEpochMillis,
                allowDeleteSettledIouIds = allowDeleteSettledIouIds,
            )
        if (result is PassbookSplitBatchSaveResult.Saved) {
            syncIouState()
            val selfSharePaise =
                PassbookBillSplitCalculator.computeSelfSharePaise(
                    totalAmountPaise = transactionAmountPaise,
                    counterpartyEntries = result.entries,
                )
            val existingAnnotation = localMetadataStore.annotations.value[transactionId]
            val excludedFromSpend = selfSharePaise <= 0L
            val nextPersonalSharePaise =
                if (excludedFromSpend || selfSharePaise >= transactionAmountPaise) {
                    null
                } else {
                    selfSharePaise
                }
            val targetEffectiveSpendPaise =
                computeTargetEffectiveSpendPaise(
                    transactionAmountPaise = transactionAmountPaise,
                    excludedFromSpend = excludedFromSpend,
                    personalSharePaise = nextPersonalSharePaise,
                    linkedRefundPaise = linkedRefundPaiseForTransaction(transactionId),
                )
            val reconciledCategorySplits =
                reconcileCategorySplitsForEffectiveSpend(
                    existingCategorySplits = existingAnnotation?.categorySplits.orEmpty(),
                    targetEffectiveSpendPaise = targetEffectiveSpendPaise,
                ).categorySplits
            setTransactionAnnotation(
                transactionId = transactionId,
                note = existingAnnotation?.note.orEmpty(),
                tags = existingAnnotation?.tags.orEmpty(),
                excludedFromSpend = excludedFromSpend,
                personalSharePaise = nextPersonalSharePaise,
                categorySplits = reconciledCategorySplits,
                billedInrOverridePaise = existingAnnotation?.billedInrOverridePaise,
            )
        }
        return result
    }

    fun clearTransactionBillSplit(
        transactionId: String,
        allowDeleteSettledIouIds: Set<String> = emptySet(),
    ): PassbookSplitBatchSaveResult {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) {
            return PassbookSplitBatchSaveResult.Invalid
        }
        val result =
            iouStore.clearSplitBatch(
                sourceTransactionId = transactionId,
                allowDeleteSettledIouIds = allowDeleteSettledIouIds,
            )
        if (result is PassbookSplitBatchSaveResult.Cleared) {
            syncIouState()
            val existingAnnotation = localMetadataStore.annotations.value[transactionId]
            if (existingAnnotation != null && (existingAnnotation.personalSharePaise != null || existingAnnotation.excludedFromSpend)) {
                val sourceTransaction =
                    _uiState.value.summary.allTransactions
                        .firstOrNull { it.id == transactionId }
                val reconciledCategorySplits =
                    if (sourceTransaction != null) {
                        val targetEffectiveSpendPaise =
                            computeTargetEffectiveSpendPaise(
                                transactionAmountPaise = sourceTransaction.amountPaise,
                                excludedFromSpend = false,
                                personalSharePaise = null,
                                linkedRefundPaise = linkedRefundPaiseForTransaction(transactionId),
                            )
                        reconcileCategorySplitsForEffectiveSpend(
                            existingCategorySplits = existingAnnotation.categorySplits,
                            targetEffectiveSpendPaise = targetEffectiveSpendPaise,
                        ).categorySplits
                    } else {
                        existingAnnotation.categorySplits
                    }
                setTransactionAnnotation(
                    transactionId = transactionId,
                    note = existingAnnotation.note,
                    tags = existingAnnotation.tags,
                    excludedFromSpend = false,
                    personalSharePaise = null,
                    categorySplits = reconciledCategorySplits,
                    billedInrOverridePaise = existingAnnotation.billedInrOverridePaise,
                )
            }
        }
        return result
    }

    private fun reconcileSplitSpendAnnotation(priorEntry: PassbookIouEntry) {
        val sourceTransactionId = priorEntry.sourceTransactionId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        if (!isSplitIouEntry(priorEntry)) return
        val sourceTransaction =
            _uiState.value.summary.allTransactions
                .firstOrNull { it.id == sourceTransactionId }
        val expectedCurrencyCode =
            PassbookIouCalculator.normalizeCurrencyCode(
                sourceTransaction?.currencyCode ?: priorEntry.currencyCode,
            )
        val remainingSplitEntries =
            iouStore.entries.value.filter { entry ->
                entry.sourceTransactionId?.trim() == sourceTransactionId &&
                    isSplitIouEntry(entry) &&
                    entry.direction == PassbookIouDirection.LENT &&
                    PassbookIouCalculator.normalizeCurrencyCode(entry.currencyCode) == expectedCurrencyCode
            }
        val existingAnnotation = localMetadataStore.annotations.value[sourceTransactionId]
        if (remainingSplitEntries.isEmpty()) {
            if (existingAnnotation != null && (existingAnnotation.personalSharePaise != null || existingAnnotation.excludedFromSpend)) {
                setTransactionAnnotation(
                    transactionId = sourceTransactionId,
                    note = existingAnnotation.note,
                    tags = existingAnnotation.tags,
                    excludedFromSpend = false,
                    personalSharePaise = null,
                    categorySplits = existingAnnotation.categorySplits,
                    billedInrOverridePaise = existingAnnotation.billedInrOverridePaise,
                )
            }
            return
        }
        val transactionAmountPaise = sourceTransaction?.amountPaise ?: return
        val selfSharePaise =
            PassbookBillSplitCalculator.computeSelfSharePaise(
                totalAmountPaise = transactionAmountPaise,
                counterpartyEntries = remainingSplitEntries,
            )
        val excludedFromSpend = selfSharePaise <= 0L
        val nextPersonalSharePaise =
            if (excludedFromSpend || selfSharePaise >= transactionAmountPaise) {
                null
            } else {
                selfSharePaise
            }
        setTransactionAnnotation(
            transactionId = sourceTransactionId,
            note = existingAnnotation?.note.orEmpty(),
            tags = existingAnnotation?.tags.orEmpty(),
            excludedFromSpend = excludedFromSpend,
            personalSharePaise = nextPersonalSharePaise,
            categorySplits = existingAnnotation?.categorySplits.orEmpty(),
            billedInrOverridePaise = existingAnnotation?.billedInrOverridePaise,
        )
    }

    private fun linkedRefundPaiseForTransaction(transactionId: String): Long =
        localMetadataStore.refundLinks.value
            .filter { it.debitTransactionId == transactionId && it.appliedAmountPaise > 0L }
            .sumOf { it.appliedAmountPaise }

    private fun isSplitIouEntry(entry: PassbookIouEntry): Boolean = !entry.splitGroupId.isNullOrBlank() || entry.splitMode != null

    private fun syncIouState() {
        val latestEntries = iouStore.entries.value
        val latestLinks = iouStore.settlementLinks.value
        _uiState.update { current ->
            if (current.iouEntries == latestEntries && current.iouSettlementLinks == latestLinks) {
                current
            } else {
                current.copy(
                    iouEntries = latestEntries,
                    iouSettlementLinks = latestLinks,
                )
            }
        }
    }

    fun addCustomCategory(label: String): PassbookCustomCategoryCreateResult =
        addCustomCategory(
            label = label,
            groupId = PassbookDefaultCategoryGroups.OTHER_ID,
            iconKey = DEFAULT_CUSTOM_CATEGORY_ICON_KEY,
            colorToken = DEFAULT_CUSTOM_CATEGORY_COLOR_TOKEN,
        )

    fun addCustomCategory(
        label: String,
        groupId: String,
        iconKey: String = DEFAULT_CUSTOM_CATEGORY_ICON_KEY,
        colorToken: String = DEFAULT_CUSTOM_CATEGORY_COLOR_TOKEN,
    ): PassbookCustomCategoryCreateResult {
        if (isFinanceMutationBlocked()) {
            return PassbookCustomCategoryCreateResult.Invalid(PassbookCustomCategoryValidationError.EMPTY)
        }
        val result =
            customCategoryStore.addCustomCategory(
                rawLabel = label,
                groupId = groupId,
                iconKey = iconKey,
                colorToken = colorToken,
            )
        val latestCategories = customCategoryStore.customCategories.value
        _uiState.update { current ->
            if (current.customCategories == latestCategories) {
                current
            } else {
                current.copy(customCategories = latestCategories)
            }
        }
        return result
    }

    fun addCategoryGroup(
        label: String,
        iconKey: String = DEFAULT_CUSTOM_CATEGORY_ICON_KEY,
        colorToken: String = DEFAULT_CUSTOM_CATEGORY_COLOR_TOKEN,
    ): PassbookCategoryGroupSaveResult {
        if (isFinanceMutationBlocked()) {
            return PassbookCategoryGroupSaveResult.Invalid(PassbookCategoryGroupValidationError.EMPTY)
        }
        val result =
            customCategoryStore.addCategoryGroup(
                rawLabel = label,
                iconKey = iconKey,
                colorToken = colorToken,
            )
        val latestGroups = customCategoryStore.customCategoryGroups.value
        _uiState.update { current ->
            if (current.customCategoryGroups == latestGroups) {
                current
            } else {
                current.copy(customCategoryGroups = latestGroups)
            }
        }
        return result
    }

    fun renameCategoryGroup(
        groupId: String,
        label: String,
        iconKey: String? = null,
        colorToken: String? = null,
    ): PassbookCategoryGroupSaveResult {
        if (isFinanceMutationBlocked()) {
            return PassbookCategoryGroupSaveResult.Invalid(PassbookCategoryGroupValidationError.NOT_FOUND)
        }
        val result =
            customCategoryStore.renameCategoryGroup(
                groupId = groupId,
                rawLabel = label,
                iconKey = iconKey,
                colorToken = colorToken,
            )
        val latestGroups = customCategoryStore.customCategoryGroups.value
        _uiState.update { current ->
            if (current.customCategoryGroups == latestGroups) {
                current
            } else {
                current.copy(customCategoryGroups = latestGroups)
            }
        }
        return result
    }

    fun deleteCategoryGroup(groupId: String): Boolean {
        if (isFinanceMutationBlocked()) return false
        val deleted = customCategoryStore.deleteCategoryGroup(groupId)
        val latestGroups = customCategoryStore.customCategoryGroups.value
        val latestCategories = customCategoryStore.customCategories.value
        _uiState.update { current ->
            if (current.customCategoryGroups == latestGroups && current.customCategories == latestCategories) {
                current
            } else {
                current.copy(
                    customCategoryGroups = latestGroups,
                    customCategories = latestCategories,
                )
            }
        }
        return deleted
    }

    fun deleteCustomCategory(categoryId: String) {
        if (isFinanceMutationBlocked()) return
        val deletedKey = PassbookCategoryKey.custom(categoryId)
        customCategoryStore.deleteCustomCategory(categoryId)
        categoryOverrideStore.clearCategoryKeyOverridesForCategory(deletedKey)
        val deletedScopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey(deletedKey.rawKey)
        budgetStore.clearBudgetsForScope(deletedScopeKey)
        val latestCategories = customCategoryStore.customCategories.value
        val latestRules = customCategoryStore.merchantRules.value
        val latestExactActions = customCategoryStore.exactMerchantRuleActions.value
        val latestPatternRules = customCategoryStore.merchantPatternRules.value
        val latestRuleLabels = customCategoryStore.merchantRuleLabels.value
        val latestOverrides = categoryOverrideStore.overrides.value
        val latestKeyOverrides = categoryOverrideStore.keyOverrides.value
        val latestBudgets = budgetStore.budgets.value
        _uiState.update { current ->
            val clearSelected = current.effectiveSelectedCategoryKey == deletedKey
            current.copy(
                customCategories = latestCategories,
                merchantCategoryRules = latestRules,
                exactMerchantRuleActions = latestExactActions,
                merchantPatternRules = latestPatternRules,
                merchantRuleLabels = latestRuleLabels,
                categoryOverrides = latestOverrides,
                categoryKeyOverrides = latestKeyOverrides,
                budgetConfigs = latestBudgets,
                filteredDismissedBudgetAlerts =
                    current.filteredDismissedBudgetAlerts.filterNot { it.scopeKey == deletedScopeKey }.toSet(),
                selectedCategory = if (clearSelected) null else current.selectedCategory,
                selectedCategoryKey = if (clearSelected) null else current.selectedCategoryKey,
            )
        }
    }

    fun rolloverHistoryForEditorPreview(state: PassbookUiState): RolloverHistoryResult =
        state.derivedCache.rolloverHistoryForEditorPreview(state)

    fun historicalBudgetSpendByYearMonth(state: PassbookUiState): Map<String, PassbookMonthlySpendSnapshot> =
        state.derivedCache.historicalBudgetSpendByYearMonth(state)

    fun setBudgetForCategoryKey(
        categoryKey: PassbookCategoryKey?,
        limitPaise: Long,
        monthOnly: Boolean,
        rolloverPolicy: BudgetRolloverPolicy = BudgetRolloverPolicy.NONE,
        rolloverStartYearMonth: String? = null,
    ) {
        if (isFinanceMutationBlocked()) return
        val scopeKey =
            categoryKey?.let { PassbookMonthlyBudgetEntity.categoryScopeKey(it.rawKey) }
                ?: PassbookMonthlyBudgetEntity.SCOPE_OVERALL
        setBudgetForScope(
            scopeKey = scopeKey,
            limitPaise = limitPaise,
            monthOnly = monthOnly,
            rolloverPolicy = rolloverPolicy,
            rolloverStartYearMonth = rolloverStartYearMonth,
        )
    }

    fun setBudgetForScope(
        scopeKey: String,
        limitPaise: Long,
        monthOnly: Boolean,
        rolloverPolicy: BudgetRolloverPolicy = BudgetRolloverPolicy.NONE,
        rolloverStartYearMonth: String? = null,
    ) {
        if (isFinanceMutationBlocked()) return
        mutateBudgetForScope(scopeKey = scopeKey, monthOnly = monthOnly) { resolvedScopeKey, yearMonth ->
            val existing =
                budgetStore.budgets.value.firstOrNull {
                    it.scopeKey == resolvedScopeKey && it.yearMonth == yearMonth
                }
            val resolvedStartYearMonth =
                if (rolloverPolicy.isEnabled) {
                    rolloverStartYearMonth?.trim()?.takeIf { it.isNotEmpty() }
                        ?: existing?.rolloverStartYearMonth?.trim()?.takeIf { it.isNotEmpty() }
                        ?: _uiState.value.selectedYearMonth?.toString()
                } else {
                    null
                }
            budgetStore.setBudget(
                scopeKey = resolvedScopeKey,
                yearMonth = yearMonth,
                limitPaise = limitPaise,
                rolloverPolicy = rolloverPolicy,
                rolloverStartYearMonth = resolvedStartYearMonth,
            )
        }
    }

    fun setBudgetWarningThresholdPercent(
        scopeKey: String,
        thresholdPercent: Int?,
    ) {
        if (isFinanceMutationBlocked()) return
        val normalizedScopeKey =
            if (scopeKey.startsWith(PassbookMonthlyBudgetEntity.MERCHANT_SCOPE_PREFIX)) {
                val merchantKey = PassbookMonthlyBudgetEntity.merchantKeyFromScopeOrNull(scopeKey) ?: return
                PassbookMonthlyBudgetEntity.merchantScopeKey(merchantKey)
            } else {
                scopeKey.trim().takeIf { it.isNotEmpty() } ?: return
            }
        budgetStore.setWarningThresholdPercent(normalizedScopeKey, thresholdPercent)
        val latestThresholds = budgetStore.warningThresholdsByScope.value
        _uiState.update { current ->
            if (current.budgetWarningThresholdsByScope == latestThresholds) {
                current
            } else {
                current.copy(budgetWarningThresholdsByScope = latestThresholds)
            }
        }
    }

    fun clearBudgetForCategoryKey(
        categoryKey: PassbookCategoryKey?,
        monthOnly: Boolean,
    ) {
        if (isFinanceMutationBlocked()) return
        val scopeKey =
            categoryKey?.let { PassbookMonthlyBudgetEntity.categoryScopeKey(it.rawKey) }
                ?: PassbookMonthlyBudgetEntity.SCOPE_OVERALL
        clearBudgetForScope(scopeKey = scopeKey, monthOnly = monthOnly)
    }

    fun clearBudgetForScope(
        scopeKey: String,
        monthOnly: Boolean,
    ) {
        if (isFinanceMutationBlocked()) return
        mutateBudgetForScope(scopeKey = scopeKey, monthOnly = monthOnly) { resolvedScopeKey, yearMonth ->
            budgetStore.clearBudget(scopeKey = resolvedScopeKey, yearMonth = yearMonth)
        }
    }

    private fun mutateBudgetForScope(
        scopeKey: String,
        monthOnly: Boolean,
        mutate: (scopeKey: String, yearMonth: String) -> Unit,
    ) {
        if (isFinanceMutationBlocked()) return
        val normalizedScopeKey =
            if (scopeKey.startsWith(PassbookMonthlyBudgetEntity.MERCHANT_SCOPE_PREFIX)) {
                val merchantKey = PassbookMonthlyBudgetEntity.merchantKeyFromScopeOrNull(scopeKey) ?: return
                PassbookMonthlyBudgetEntity.merchantScopeKey(merchantKey)
            } else {
                scopeKey.trim().takeIf { it.isNotEmpty() } ?: return
            }
        val ym =
            if (monthOnly) {
                _uiState.value.selectedYearMonth
                    ?.toString()
                    .orEmpty()
            } else {
                PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH
            }
        mutate(normalizedScopeKey, ym)
        val latestBudgets = budgetStore.budgets.value
        _uiState.update { current ->
            val updatedDismissals =
                current.filteredDismissedBudgetAlerts
                    .filterNot { it.scopeKey == normalizedScopeKey && it.yearMonth == ym }
                    .toSet()
            if (current.budgetConfigs == latestBudgets &&
                current.filteredDismissedBudgetAlerts == updatedDismissals
            ) {
                current
            } else {
                current.copy(
                    budgetConfigs = latestBudgets,
                    filteredDismissedBudgetAlerts = updatedDismissals,
                )
            }
        }
    }

    fun dismissBudgetAlert(
        scopeKey: String,
        yearMonth: String,
        level: BudgetAlertLevel,
    ) {
        if (isFinanceMutationBlocked()) return
        val currentState = _uiState.value
        val activeYearMonth = currentState.selectedYearMonth?.toString().orEmpty()
        val resolvedDismissedYearMonth =
            yearMonth.takeIf { it.isNotBlank() } ?: activeYearMonth.takeIf { it.isNotBlank() }
        val activeAccountId = currentState.selectedAccountId
        if (activeAccountId != null) {
            val dismissalKey =
                FilteredBudgetAlertDismissalKey(
                    accountId = activeAccountId,
                    scopeKey = scopeKey,
                    yearMonth = yearMonth,
                    alertLevel = level,
                    dismissedYearMonth = resolvedDismissedYearMonth.orEmpty(),
                )
            _uiState.update { current ->
                if (dismissalKey in current.filteredDismissedBudgetAlerts) {
                    current
                } else {
                    current.copy(
                        filteredDismissedBudgetAlerts = current.filteredDismissedBudgetAlerts + dismissalKey,
                    )
                }
            }
            return
        }
        budgetStore.dismissAlert(
            scopeKey = scopeKey,
            yearMonth = yearMonth,
            level = level,
            dismissedYearMonth = resolvedDismissedYearMonth,
        )
        val latestBudgets = budgetStore.budgets.value
        _uiState.update { current ->
            if (current.budgetConfigs == latestBudgets) current else current.copy(budgetConfigs = latestBudgets)
        }
    }

    fun setBudgetAlertNotificationsEnabled(enabled: Boolean) {
        if (isFinanceMutationBlocked()) return
        budgetStore.setBudgetAlertNotificationsEnabled(enabled)
        _uiState.update { current ->
            if (current.budgetAlertNotificationsEnabled == enabled) {
                current
            } else {
                current.copy(budgetAlertNotificationsEnabled = enabled)
            }
        }
    }

    fun upsertManualCashExpense(expense: ManualCashExpense) {
        if (isFinanceMutationBlocked()) return
        val normalizedId = normalizeManualCashExpenseId(expense.id)
        val previousEntry = localMetadataStore.manualCashExpenses.value.firstOrNull { it.id == normalizedId }
        val normalizedExpense =
            expense.copy(
                id = normalizedId,
                adjustsManualNetWorthBalance =
                    resolveEffectiveManualNetWorthAdjustmentFlag(
                        requested = expense.adjustsManualNetWorthBalance,
                        previousEntry = previousEntry,
                    ),
            )
        categoryOverrideStore.setCategoryKeyOverride(normalizedId, null)
        localMetadataStore.upsertManualCashExpense(normalizedExpense)
        val persistedEntry = localMetadataStore.manualCashExpenses.value.firstOrNull { it.id == normalizedId }
        reconcileManualNetWorthBalances(previousEntry = previousEntry, nextEntry = persistedEntry)
    }

    private fun resolveEffectiveManualNetWorthAdjustmentFlag(
        requested: Boolean,
        previousEntry: ManualCashExpense?,
    ): Boolean =
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) {
            previousEntry?.adjustsManualNetWorthBalance ?: false
        } else {
            requested
        }

    private fun reconcileManualNetWorthBalances(
        previousEntry: ManualCashExpense?,
        nextEntry: ManualCashExpense?,
    ) {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return
        val manualAccounts = netWorthStore.manualAccounts.value
        if (manualAccounts.isEmpty()) return
        val deltasByAccountId =
            computeManualEntryNetWorthReconciliationDeltasPaise(
                manualAccounts = manualAccounts,
                previousEntry = previousEntry,
                nextEntry = nextEntry,
            )
        if (deltasByAccountId.isEmpty()) return
        val nowMillis = _uiState.value.referenceTimeMillis
        var anyUpdated = false
        for (account in manualAccounts) {
            val deltaPaise = deltasByAccountId[account.accountId] ?: continue
            val adjusted =
                account.withAdjustedBalance(
                    deltaPaise = deltaPaise,
                    updatedAtEpochMillis = nowMillis,
                )
            val updated =
                netWorthStore.updateManualAccount(
                    accountId = account.accountId,
                    name = adjusted.name,
                    side = adjusted.side,
                    category = adjusted.category,
                    currentBalancePaise = adjusted.currentBalancePaise,
                    currencyCode = adjusted.currencyCode,
                    note = adjusted.note,
                    aprBps = adjusted.aprBps,
                    minimumMonthlyPaymentPaise = adjusted.minimumMonthlyPaymentPaise,
                )
            if (updated) {
                anyUpdated = true
            }
        }
        if (anyUpdated) {
            syncNetWorthStateAndRecordSnapshot()
        }
    }

    private fun normalizeManualCashExpenseId(rawId: String): String =
        rawId.trim().let { trimmed ->
            when {
                trimmed.isEmpty() -> "$MANUAL_CASH_ID_PREFIX${java.util.UUID.randomUUID()}"
                trimmed.startsWith(MANUAL_CASH_ID_PREFIX) -> trimmed
                else -> "$MANUAL_CASH_ID_PREFIX$trimmed"
            }
        }

    fun upsertManualCashExpenseWithCategoryKey(
        expense: ManualCashExpense,
        categoryKey: PassbookCategoryKey?,
    ) {
        if (isFinanceMutationBlocked()) return
        val normalizedId = normalizeManualCashExpenseId(expense.id)
        val previousEntry = localMetadataStore.manualCashExpenses.value.firstOrNull { it.id == normalizedId }
        val normalizedExpense =
            expense.copy(
                id = normalizedId,
                adjustsManualNetWorthBalance =
                    resolveEffectiveManualNetWorthAdjustmentFlag(
                        requested = expense.adjustsManualNetWorthBalance,
                        previousEntry = previousEntry,
                    ),
            )
        if (categoryKey != null && categoryKey.isCustom) {
            localMetadataStore.upsertManualCashExpense(normalizedExpense.copy(category = null))
            categoryOverrideStore.setCategoryKeyOverride(normalizedId, categoryKey)
        } else {
            categoryOverrideStore.setCategoryKeyOverride(normalizedId, null)
            localMetadataStore.upsertManualCashExpense(
                normalizedExpense.copy(category = categoryKey?.builtInOrNull),
            )
        }
        val persistedEntry = localMetadataStore.manualCashExpenses.value.firstOrNull { it.id == normalizedId }
        reconcileManualNetWorthBalances(previousEntry = previousEntry, nextEntry = persistedEntry)
        val latestOverrides = categoryOverrideStore.overrides.value
        val latestKeyOverrides = categoryOverrideStore.keyOverrides.value
        _uiState.update { current ->
            if (current.categoryOverrides == latestOverrides && current.categoryKeyOverrides == latestKeyOverrides) {
                current
            } else {
                current.copy(
                    categoryOverrides = latestOverrides,
                    categoryKeyOverrides = latestKeyOverrides,
                )
            }
        }
    }

    private fun upsertManualCashExpensesWithCategoryKeys(items: List<Pair<ManualCashExpense, PassbookCategoryKey?>>) {
        if (items.isEmpty()) return
        val previousById = localMetadataStore.manualCashExpenses.value.associateBy { it.id }
        val existingKeyOverrides = categoryOverrideStore.keyOverrides.value
        val expensesToUpsert = ArrayList<ManualCashExpense>(items.size)
        val overrideUpdates = LinkedHashMap<String, PassbookCategoryKey?>()
        val normalizedIds = LinkedHashSet<String>(items.size)
        items.forEach { (expense, categoryKey) ->
            val normalizedId = normalizeManualCashExpenseId(expense.id)
            normalizedIds.add(normalizedId)
            val normalizedExpense =
                expense.copy(
                    id = normalizedId,
                    adjustsManualNetWorthBalance =
                        resolveEffectiveManualNetWorthAdjustmentFlag(
                            requested = expense.adjustsManualNetWorthBalance,
                            previousEntry = previousById[normalizedId],
                        ),
                )
            if (categoryKey != null && categoryKey.isCustom) {
                expensesToUpsert.add(normalizedExpense.copy(category = null))
                overrideUpdates[normalizedId] = categoryKey
            } else {
                expensesToUpsert.add(normalizedExpense.copy(category = categoryKey?.builtInOrNull))
                if (normalizedId in existingKeyOverrides) {
                    overrideUpdates[normalizedId] = null
                } else {
                    overrideUpdates.remove(normalizedId)
                }
            }
        }
        localMetadataStore.upsertManualCashExpenses(expensesToUpsert)
        val persistedById = localMetadataStore.manualCashExpenses.value.associateBy { it.id }
        normalizedIds.forEach { id ->
            reconcileManualNetWorthBalances(previousEntry = previousById[id], nextEntry = persistedById[id])
        }
        if (overrideUpdates.isNotEmpty()) {
            categoryOverrideStore.applyCategoryKeyOverrides(overrideUpdates)
        }
        val latestOverrides = categoryOverrideStore.overrides.value
        val latestKeyOverrides = categoryOverrideStore.keyOverrides.value
        _uiState.update { current ->
            if (current.categoryOverrides == latestOverrides && current.categoryKeyOverrides == latestKeyOverrides) {
                current
            } else {
                current.copy(
                    categoryOverrides = latestOverrides,
                    categoryKeyOverrides = latestKeyOverrides,
                )
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun deleteManualCashExpense(expenseId: String) {
        if (isFinanceMutationBlocked()) return
        val previousEntry = localMetadataStore.manualCashExpenses.value.firstOrNull { it.id == expenseId }
        categoryOverrideStore.setCategoryKeyOverride(expenseId, null)
        localMetadataStore.deleteManualCashExpense(expenseId)
        if (previousEntry != null) {
            reconcileManualNetWorthBalances(previousEntry = previousEntry, nextEntry = null)
        }
        val receiptRepo = receiptAttachmentRepository
        if (receiptRepo != null && expenseId.isNotBlank()) {
            viewModelScope.launch {
                try {
                    receiptRepo.deleteAttachmentsForTransaction(expenseId)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Receipt cleanup is idempotent and best-effort so cash deletion never fails.
                }
            }
        }
    }

    @Suppress("LongParameterList")
    fun setTransactionAnnotation(
        transactionId: String,
        note: String,
        tags: List<String>,
        excludedFromSpend: Boolean = false,
        personalSharePaise: Long? = null,
        categorySplits: List<TransactionCategorySplit> = emptyList(),
        billedInrOverridePaise: Long? = localMetadataStore.annotations.value[transactionId]?.billedInrOverridePaise,
    ) {
        if (isFinanceMutationBlocked()) return
        localMetadataStore.setAnnotation(
            transactionId = transactionId,
            note = note,
            tags = tags,
            excludedFromSpend = excludedFromSpend,
            personalSharePaise = personalSharePaise,
            categorySplits = categorySplits,
        )
        val state = _uiState.value
        val txn = state.summary.allTransactions.firstOrNull { it.id == transactionId }
        val isRuleExcluded =
            txn != null &&
                CompiledMerchantRuleIndex
                    .compile(
                        exactRules = state.merchantCategoryRules,
                        patternRules = state.merchantPatternRules,
                        exactRuleActions = state.exactMerchantRuleActions,
                    ).resolveActions(txn)
                    ?.excludeFromSpend == true
        val nextExcludeOverride =
            when {
                excludedFromSpend -> null
                isRuleExcluded -> false
                else -> null
            }
        if (nextExcludeOverride != localMetadataStore.annotations.value[transactionId]?.excludeFromSpendOverride) {
            localMetadataStore.setExcludeFromSpendOverride(
                transactionId = transactionId,
                excludeFromSpendOverride = nextExcludeOverride,
            )
        }
        if (billedInrOverridePaise != localMetadataStore.annotations.value[transactionId]?.billedInrOverridePaise) {
            localMetadataStore.setBilledInrOverride(
                transactionId = transactionId,
                billedInrOverridePaise = billedInrOverridePaise,
            )
        }
    }

    fun setTransactionBilledInrOverride(
        transactionId: String,
        billedInrOverridePaise: Long?,
    ) {
        if (isFinanceMutationBlocked()) return
        localMetadataStore.setBilledInrOverride(
            transactionId = transactionId,
            billedInrOverridePaise = billedInrOverridePaise,
        )
    }

    fun setOfflineFxRate(
        currencyCode: String,
        rateMicroInrPerUnit: Long,
    ) {
        if (isFinanceMutationBlocked()) return
        localMetadataStore.setOfflineFxRate(
            currencyCode = currencyCode,
            rateMicroInrPerUnit = rateMicroInrPerUnit,
        )
    }

    fun removeOfflineFxRate(currencyCode: String) {
        if (isFinanceMutationBlocked()) return
        localMetadataStore.removeOfflineFxRate(currencyCode = currencyCode)
    }

    fun setAccountHidden(
        accountId: String,
        hidden: Boolean,
    ) {
        if (isFinanceMutationBlocked()) return
        localMetadataStore.setAccountHidden(accountId = accountId, hidden = hidden)
    }

    fun restoreAllHiddenAccounts() {
        if (isFinanceMutationBlocked()) return
        localMetadataStore.restoreAllHiddenAccounts()
        netWorthStore.restoreAllHiddenManualAccounts()
        syncNetWorthStateAndRecordSnapshot()
    }

    @Suppress("LongParameterList")
    fun createManualAccount(
        name: String,
        side: PassbookManualAccountSide,
        category: PassbookManualAccountCategory,
        currentBalancePaise: Long,
        currencyCode: String = "INR",
        note: String? = null,
        aprBps: Int? = null,
        minimumMonthlyPaymentPaise: Long? = null,
    ): PassbookManualAccount? {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return null
        val created =
            netWorthStore.createManualAccount(
                name = name,
                side = side,
                category = category,
                currentBalancePaise = currentBalancePaise,
                currencyCode = currencyCode,
                note = note,
                aprBps = aprBps,
                minimumMonthlyPaymentPaise = minimumMonthlyPaymentPaise,
            )
        syncNetWorthStateAndRecordSnapshot()
        return created
    }

    @Suppress("LongParameterList")
    fun updateManualAccount(
        accountId: String,
        name: String,
        side: PassbookManualAccountSide,
        category: PassbookManualAccountCategory,
        currentBalancePaise: Long,
        currencyCode: String = "INR",
        note: String? = null,
        aprBps: Int? = null,
        minimumMonthlyPaymentPaise: Long? = null,
    ): Boolean {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return false
        val updated =
            netWorthStore.updateManualAccount(
                accountId = accountId,
                name = name,
                side = side,
                category = category,
                currentBalancePaise = currentBalancePaise,
                currencyCode = currencyCode,
                note = note,
                aprBps = aprBps,
                minimumMonthlyPaymentPaise = minimumMonthlyPaymentPaise,
            )
        syncNetWorthStateAndRecordSnapshot()
        return updated
    }

    fun setManualAccountHidden(
        accountId: String,
        hidden: Boolean,
    ): Boolean {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return false
        val updated = netWorthStore.setManualAccountHidden(accountId = accountId, hidden = hidden)
        syncNetWorthStateAndRecordSnapshot()
        return updated
    }

    fun deleteManualAccount(accountId: String): Boolean {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return false
        val deleted = netWorthStore.deleteManualAccount(accountId = accountId)
        syncNetWorthStateAndRecordSnapshot()
        return deleted
    }

    fun setAccountNickname(
        accountId: String,
        nickname: String,
    ) {
        if (isFinanceMutationBlocked()) return
        localMetadataStore.setAccountNickname(accountId = accountId, nickname = nickname)
    }

    fun setCashWalletOpeningBalance(
        openingBalancePaise: Long,
        effectiveDateEpochMillis: Long,
    ) {
        if (isFinanceMutationBlocked()) return
        localMetadataStore.setCashWalletOpeningBalance(
            openingBalancePaise = openingBalancePaise,
            effectiveDateEpochMillis = effectiveDateEpochMillis,
        )
    }

    fun clearCashWalletOpeningBalance() {
        if (isFinanceMutationBlocked()) return
        localMetadataStore.clearCashWalletOpeningBalance()
    }

    fun setAccountCreditCardConfig(
        accountId: String,
        totalCreditLimitPaise: Long?,
        billingCycleDay: Int?,
    ) {
        if (isFinanceMutationBlocked()) return
        val normalizedLimit = totalCreditLimitPaise?.takeIf { it > 0L }
        val normalizedCycleDay =
            billingCycleDay?.takeIf {
                it in FinancialAccountRef.MIN_BILLING_CYCLE_DAY..FinancialAccountRef.MAX_BILLING_CYCLE_DAY
            }
        val repo = repository
        if (repo != null) {
            viewModelScope.launch {
                if (isFinanceMutationBlocked()) return@launch
                withContext(ioDispatcher) {
                    if (isFinanceMutationBlocked()) return@withContext
                    repo.updateAccountCreditCardConfig(
                        accountId = accountId,
                        totalCreditLimitPaise = normalizedLimit,
                        billingCycleDay = normalizedCycleDay,
                    )
                }
            }
            return
        }
        viewModelScope.launch(defaultDispatcher) {
            if (isFinanceMutationBlocked()) return@launch
            val currentBase = baseSummaryFlow.value
            val updatedAccounts =
                currentBase.summary.accounts.map { account ->
                    if (account.accountId == accountId) {
                        val (liveTotalSpend, liveUpiSpend) =
                            if (account.accountKind.isCreditCard) {
                                engine.computeCreditCardCycleSpend(
                                    rows = currentBase.summary.allTransactions,
                                    accountId = account.accountId,
                                    billingCycleDay = normalizedCycleDay,
                                    referenceTimeEpochMillis = currentBase.referenceTimeMillis,
                                )
                            } else {
                                account.cycleTotalSpendPaise to account.cycleUpiSpendPaise
                            }
                        account.copy(
                            totalCreditLimitPaise = normalizedLimit,
                            billingCycleDay = normalizedCycleDay,
                            cycleTotalSpendPaise = liveTotalSpend,
                            cycleUpiSpendPaise = liveUpiSpend,
                        )
                    } else {
                        account
                    }
                }
            if (!isFinanceMutationBlocked() && updatedAccounts != currentBase.summary.accounts) {
                publishBaseSummaryWithLocalAdjustments(
                    baseSummary = currentBase.summary.copy(accounts = updatedAccounts),
                    referenceTimeMillis = currentBase.referenceTimeMillis,
                    monthLabelOverride = currentBase.monthLabelOverride,
                    overrides = currentBase.overrides,
                )
            }
        }
    }

    fun linkRefund(
        refundTransactionId: String,
        debitTransactionId: String,
        appliedAmountPaise: Long,
    ) {
        if (isFinanceMutationBlocked()) return
        val currentTransactions = _uiState.value.summary.allTransactions
        val refundTxn = currentTransactions.firstOrNull { it.id == refundTransactionId }
        val debitTxn = currentTransactions.firstOrNull { it.id == debitTransactionId }
        if (refundTxn != null && debitTxn != null && !PassbookRefundMatchRanker.hasMatchingCurrency(debitTxn, refundTxn)) {
            return
        }
        localMetadataStore.linkRefund(
            refundTransactionId = refundTransactionId,
            debitTransactionId = debitTransactionId,
            appliedAmountPaise = appliedAmountPaise,
        )
    }

    fun unlinkRefund(
        refundTransactionId: String,
        debitTransactionId: String,
    ) {
        if (isFinanceMutationBlocked()) return
        localMetadataStore.unlinkRefund(
            refundTransactionId = refundTransactionId,
            debitTransactionId = debitTransactionId,
        )
    }

    fun clearActivityFilters() {
        if (periodScopeFlow.value is PassbookPeriodScope.CustomRange) {
            periodScopeFlow.value = PassbookPeriodScope.Month
        }
        _uiState.update { current ->
            current.copy(
                selectedAccountId = null,
                searchQuery = "",
                directionFilter = PassbookDirectionFilter.ALL,
                reconciliationFilter = PassbookReconciliationFilter.ALL,
                selectedCurrencyCode = null,
                selectedTag = null,
                selectedPaymentRail = null,
                selectedCategory = null,
                selectedCategoryKey = null,
                selectedMerchantKey = null,
                selectedMerchantLabel = null,
                selectedTrendYearMonth = null,
                selectedRecurringMerchantKey = null,
                selectedRecurringMerchantLabel = null,
                minAmountPaise = null,
                maxAmountPaise = null,
                selectedCalendarDate = null,
                savedFilterPresetFeedback = null,
                periodScope =
                    if (current.periodScope is PassbookPeriodScope.CustomRange) {
                        PassbookPeriodScope.Month
                    } else {
                        current.periodScope
                    },
            )
        }
    }

    fun restoreActivityFilters(snapshot: PassbookActivityFilterSnapshot) {
        if (isFinanceMutationBlocked()) return
        periodScopeFlow.value = snapshot.periodScope
        _uiState.update { current ->
            current.copy(
                selectedAccountId = snapshot.selectedAccountId,
                searchQuery = snapshot.searchQuery,
                directionFilter = snapshot.directionFilter,
                reconciliationFilter = snapshot.reconciliationFilter,
                activitySortOrder = snapshot.activitySortOrder,
                selectedCurrencyCode = snapshot.selectedCurrencyCode,
                selectedTag = snapshot.selectedTag,
                selectedPaymentRail = snapshot.selectedPaymentRail,
                selectedCategory = snapshot.selectedCategory,
                selectedCategoryKey = snapshot.selectedCategoryKey,
                selectedMerchantKey = snapshot.selectedMerchantKey,
                selectedMerchantLabel = snapshot.selectedMerchantLabel,
                selectedTrendYearMonth = snapshot.selectedTrendYearMonth,
                selectedRecurringMerchantKey = snapshot.selectedRecurringMerchantKey,
                selectedRecurringMerchantLabel = snapshot.selectedRecurringMerchantLabel,
                minAmountPaise = snapshot.minAmountPaise,
                maxAmountPaise = snapshot.maxAmountPaise,
                selectedCalendarDate = snapshot.selectedCalendarDate,
                savedFilterPresetFeedback = null,
                periodScope = snapshot.periodScope,
            )
        }
    }

    fun saveCurrentFiltersAsPreset(rawName: String): PassbookSavedFilterPresetSaveResult {
        if (isFinanceMutationBlocked()) {
            return PassbookSavedFilterPresetSaveResult.Error(PassbookSavedFilterPresetSaveError.LOCKED)
        }
        val state = _uiState.value
        if (!state.hasSaveableFilterFacets()) {
            return PassbookSavedFilterPresetSaveResult.Error(PassbookSavedFilterPresetSaveError.NO_SAVEABLE_FILTERS)
        }
        val existingPresets = localMetadataStore.savedFilterPresets.value
        val validationError =
            validateSavedFilterPresetName(
                rawName = rawName,
                existingPresets = existingPresets,
                requireCapacity = true,
            )
        if (validationError != null) {
            return PassbookSavedFilterPresetSaveResult.Error(validationError)
        }
        val now = timeConfigFlow.value.pinnedReferenceTimeMillis ?: System.currentTimeMillis()
        val preset =
            PassbookSavedFilterPreset(
                name =
                    com.mysmsapp.privatesms.core.model
                        .normalizeSavedFilterPresetName(rawName),
                searchQuery = state.searchQuery.trim(),
                directionFilter = state.directionFilter,
                reconciliationFilter = state.reconciliationFilter,
                selectedAccountId = state.selectedAccountId,
                selectedCategoryKey = state.selectedCategoryKey,
                selectedCurrencyCode = state.selectedCurrencyCode,
                selectedTag = state.selectedTag,
                selectedPaymentRail = state.selectedPaymentRail,
                minAmountPaise = state.minAmountPaise,
                maxAmountPaise = state.maxAmountPaise,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )
        localMetadataStore.upsertSavedFilterPreset(preset)
        val updatedPresets = localMetadataStore.savedFilterPresets.value
        _uiState.update { it.copy(savedFilterPresets = updatedPresets) }
        return PassbookSavedFilterPresetSaveResult.Saved(preset)
    }

    fun renameSavedFilterPreset(
        presetId: String,
        rawNewName: String,
    ): PassbookSavedFilterPresetSaveResult {
        if (isFinanceMutationBlocked()) {
            return PassbookSavedFilterPresetSaveResult.Error(PassbookSavedFilterPresetSaveError.LOCKED)
        }
        val existingPresets = localMetadataStore.savedFilterPresets.value
        val target =
            existingPresets.firstOrNull { it.id == presetId }
                ?: return PassbookSavedFilterPresetSaveResult.Error(PassbookSavedFilterPresetSaveError.BLANK_NAME)
        val validationError =
            validateSavedFilterPresetName(
                rawName = rawNewName,
                existingPresets = existingPresets,
                excludingPresetId = presetId,
            )
        if (validationError != null) {
            return PassbookSavedFilterPresetSaveResult.Error(validationError)
        }
        val updated =
            target.copy(
                name =
                    com.mysmsapp.privatesms.core.model
                        .normalizeSavedFilterPresetName(rawNewName),
                updatedAtEpochMillis = timeConfigFlow.value.pinnedReferenceTimeMillis ?: System.currentTimeMillis(),
            )
        localMetadataStore.upsertSavedFilterPreset(updated)
        val updatedPresets = localMetadataStore.savedFilterPresets.value
        _uiState.update { it.copy(savedFilterPresets = updatedPresets) }
        return PassbookSavedFilterPresetSaveResult.Saved(updated)
    }

    fun overwriteSavedFilterPresetWithCurrentFilters(presetId: String): PassbookSavedFilterPresetSaveResult {
        if (isFinanceMutationBlocked()) {
            return PassbookSavedFilterPresetSaveResult.Error(PassbookSavedFilterPresetSaveError.LOCKED)
        }
        val state = _uiState.value
        if (!state.hasSaveableFilterFacets()) {
            return PassbookSavedFilterPresetSaveResult.Error(PassbookSavedFilterPresetSaveError.NO_SAVEABLE_FILTERS)
        }
        val target =
            localMetadataStore.savedFilterPresets.value.firstOrNull { it.id == presetId }
                ?: return PassbookSavedFilterPresetSaveResult.Error(PassbookSavedFilterPresetSaveError.BLANK_NAME)
        val updated =
            target.copy(
                searchQuery = state.searchQuery.trim(),
                directionFilter = state.directionFilter,
                reconciliationFilter = state.reconciliationFilter,
                selectedAccountId = state.selectedAccountId,
                selectedCategoryKey = state.selectedCategoryKey,
                selectedCurrencyCode = state.selectedCurrencyCode,
                selectedTag = state.selectedTag,
                selectedPaymentRail = state.selectedPaymentRail,
                minAmountPaise = state.minAmountPaise,
                maxAmountPaise = state.maxAmountPaise,
                updatedAtEpochMillis = timeConfigFlow.value.pinnedReferenceTimeMillis ?: System.currentTimeMillis(),
            )
        localMetadataStore.upsertSavedFilterPreset(updated)
        val updatedPresets = localMetadataStore.savedFilterPresets.value
        _uiState.update { it.copy(savedFilterPresets = updatedPresets) }
        return PassbookSavedFilterPresetSaveResult.Saved(updated)
    }

    fun restoreSavedFilterPreset(preset: PassbookSavedFilterPreset): Boolean {
        if (isFinanceMutationBlocked()) return false
        localMetadataStore.upsertSavedFilterPreset(preset)
        val updatedPresets = localMetadataStore.savedFilterPresets.value
        _uiState.update { it.copy(savedFilterPresets = updatedPresets) }
        return true
    }

    fun deleteSavedFilterPreset(presetId: String) {
        if (isFinanceMutationBlocked()) return
        localMetadataStore.deleteSavedFilterPreset(presetId)
        val updatedPresets = localMetadataStore.savedFilterPresets.value
        _uiState.update { it.copy(savedFilterPresets = updatedPresets) }
    }

    fun applySavedFilterPreset(presetId: String) {
        if (isFinanceMutationBlocked()) return
        val current = _uiState.value
        val preset = current.savedFilterPresets.firstOrNull { it.id == presetId } ?: return
        if (preset.matchesUiState(current)) {
            clearSavedPresetFacets()
            return
        }
        val accountValid = isSavedPresetAccountValid(preset.selectedAccountId, current)
        val categoryValid = isSavedPresetCategoryValid(preset.selectedCategoryKey, current.customCategories)
        val resolvedAccountId = if (accountValid) preset.selectedAccountId else null
        val resolvedCategoryKey = if (categoryValid) preset.selectedCategoryKey else null
        val skippedAccount = preset.selectedAccountId != null && !accountValid
        val skippedCategory = preset.selectedCategoryKey != null && !categoryValid
        val feedback =
            if (skippedAccount || skippedCategory) {
                PassbookSavedFilterPresetFeedback(
                    presetName = preset.name,
                    skippedAccount = skippedAccount,
                    skippedCategory = skippedCategory,
                )
            } else {
                null
            }
        _uiState.update { state ->
            state.copy(
                selectedAccountId = resolvedAccountId,
                searchQuery = preset.searchQuery,
                directionFilter = preset.directionFilter,
                reconciliationFilter = preset.reconciliationFilter,
                selectedCurrencyCode = preset.selectedCurrencyCode,
                selectedTag = preset.selectedTag,
                selectedPaymentRail = preset.selectedPaymentRail,
                selectedCategory = resolvedCategoryKey?.builtInOrNull,
                selectedCategoryKey = resolvedCategoryKey,
                selectedMerchantKey = null,
                selectedMerchantLabel = null,
                selectedTrendYearMonth = null,
                selectedRecurringMerchantKey = null,
                selectedRecurringMerchantLabel = null,
                selectedCalendarDate = null,
                minAmountPaise = preset.minAmountPaise,
                maxAmountPaise = preset.maxAmountPaise,
                savedFilterPresetFeedback = feedback,
            )
        }
    }

    private fun clearSavedPresetFacets() {
        _uiState.update { state ->
            state.copy(
                selectedAccountId = null,
                searchQuery = "",
                directionFilter = PassbookDirectionFilter.ALL,
                reconciliationFilter = PassbookReconciliationFilter.ALL,
                selectedCurrencyCode = null,
                selectedTag = null,
                selectedPaymentRail = null,
                selectedCategory = null,
                selectedCategoryKey = null,
                minAmountPaise = null,
                maxAmountPaise = null,
                savedFilterPresetFeedback = null,
            )
        }
    }

    fun dismissSavedFilterPresetFeedback() {
        _uiState.update { current ->
            if (current.savedFilterPresetFeedback == null) current else current.copy(savedFilterPresetFeedback = null)
        }
    }

    fun setFinancialMonthStartDay(startDay: Int) {
        if (isFinanceMutationBlocked()) return
        val normalized = SmsDateFormatter.normalizeFinancialMonthStartDay(startDay)
        localMetadataStore.setFinancialMonthStartDay(normalized)
        _uiState.update { current ->
            if (current.financialMonthStartDay == normalized) {
                current
            } else {
                current.copy(
                    financialMonthStartDay = normalized,
                    selectedTrendYearMonth = null,
                    selectedCalendarDate = null,
                    calendarDisplayedYearMonth = null,
                )
            }
        }
    }

    fun setPeriodScope(scope: PassbookPeriodScope) {
        if (periodScopeFlow.value != scope) {
            periodScopeFlow.value = scope
        }
        _uiState.update { current ->
            if (current.periodScope == scope) {
                current
            } else {
                current.copy(
                    periodScope = scope,
                    selectedCalendarDate = null,
                    calendarDisplayedYearMonth = null,
                )
            }
        }
    }

    fun selectPeriodScopeKind(kind: PassbookPeriodScopeKind) {
        val state = _uiState.value
        val anchorYm =
            state.selectedYearMonth
                ?: state.availableYearMonths.lastOrNull()
                ?: SmsDateFormatter.financialCycleYearMonthOf(state.referenceTimeMillis, state.financialMonthStartDay)
        val nextScope =
            when (kind) {
                PassbookPeriodScopeKind.MONTH -> PassbookPeriodScope.Month
                PassbookPeriodScopeKind.QUARTER ->
                    PassbookPeriodScope.Quarter(
                        year = anchorYm.year,
                        quarter = PassbookDateFormatters.quarterOf(anchorYm),
                    )
                PassbookPeriodScopeKind.YEAR -> PassbookPeriodScope.Year(year = anchorYm.year)
                PassbookPeriodScopeKind.CUSTOM -> {
                    val existing = state.periodScope as? PassbookPeriodScope.CustomRange
                    existing ?: PassbookPeriodScope.CustomRange(
                        startDate = anchorYm.atDay(1),
                        endDate = anchorYm.atEndOfMonth(),
                    )
                }
            }
        setPeriodScope(nextScope)
    }

    fun setCustomDateRange(
        startDate: LocalDate,
        endDate: LocalDate,
    ) {
        val (normalizedStart, normalizedEnd) =
            if (startDate.isAfter(endDate)) endDate to startDate else startDate to endDate
        setPeriodScope(PassbookPeriodScope.CustomRange(normalizedStart, normalizedEnd))
    }

    fun previousPeriod() {
        val state = _uiState.value
        when (val scope = state.periodScope) {
            PassbookPeriodScope.Month -> previousMonth()
            is PassbookPeriodScope.Quarter -> {
                val idx = state.availableQuarters.indexOf(scope.year to scope.quarter)
                if (idx > 0) {
                    val (year, quarter) = state.availableQuarters[idx - 1]
                    setPeriodScope(PassbookPeriodScope.Quarter(year, quarter))
                }
            }
            is PassbookPeriodScope.Year -> {
                val idx = state.availableYears.indexOf(scope.year)
                if (idx > 0) {
                    setPeriodScope(PassbookPeriodScope.Year(state.availableYears[idx - 1]))
                }
            }
            is PassbookPeriodScope.CustomRange -> Unit
        }
    }

    fun nextPeriod() {
        val state = _uiState.value
        when (val scope = state.periodScope) {
            PassbookPeriodScope.Month -> nextMonth()
            is PassbookPeriodScope.Quarter -> {
                val idx = state.availableQuarters.indexOf(scope.year to scope.quarter)
                if (idx in 0 until state.availableQuarters.lastIndex) {
                    val (year, quarter) = state.availableQuarters[idx + 1]
                    setPeriodScope(PassbookPeriodScope.Quarter(year, quarter))
                }
            }
            is PassbookPeriodScope.Year -> {
                val idx = state.availableYears.indexOf(scope.year)
                if (idx in 0 until state.availableYears.lastIndex) {
                    setPeriodScope(PassbookPeriodScope.Year(state.availableYears[idx + 1]))
                }
            }
            is PassbookPeriodScope.CustomRange -> Unit
        }
    }

    fun setAmountRangeFilter(
        minPaise: Long?,
        maxPaise: Long?,
    ): Boolean {
        if (minPaise != null && minPaise < 0L) return false
        if (maxPaise != null && maxPaise < 0L) return false
        if (minPaise != null && maxPaise != null && minPaise > maxPaise) return false
        _uiState.update { current ->
            current.copy(
                minAmountPaise = minPaise,
                maxAmountPaise = maxPaise,
            )
        }
        return true
    }

    fun previousMonth() {
        val state = _uiState.value
        val idx = state.selectedMonthIndex
        if (idx <= 0) return
        selectYearMonth(state.availableYearMonths[idx - 1])
    }

    fun nextMonth() {
        val state = _uiState.value
        val idx = state.selectedMonthIndex
        if (idx < 0 || idx >= state.availableYearMonths.lastIndex) return
        selectYearMonth(state.availableYearMonths[idx + 1])
    }

    private fun selectYearMonth(target: YearMonth) {
        val startDay = _uiState.value.financialMonthStartDay
        val (startInclusive, _) = SmsDateFormatter.financialCycleEpochBounds(target, startDay)
        val formattedLabel = PassbookDateFormatters.formatMonthYear(startInclusive)
        _uiState.update { current ->
            if (current.selectedCalendarDate == null && current.calendarDisplayedYearMonth == null) {
                current
            } else {
                current.copy(
                    selectedCalendarDate = null,
                    calendarDisplayedYearMonth = null,
                )
            }
        }
        selectMonthLabel(formattedLabel)
    }

    private fun selectMonthLabel(monthLabelOverride: String) {
        val currentConfig = timeConfigFlow.value
        val effectiveReferenceTime = currentConfig.pinnedReferenceTimeMillis ?: _uiState.value.referenceTimeMillis
        timeConfigFlow.value =
            currentConfig.copy(
                monthLabelOverride = monthLabelOverride,
            )
        if (repository == null) {
            viewModelScope.launch(defaultDispatcher) {
                val current = _uiState.value
                val recomputed =
                    engine.processCorpus(
                        messages = current.messages,
                        userOverrides = current.userOverrides,
                        referenceTimeEpochMillis = effectiveReferenceTime,
                        monthLabelOverride = monthLabelOverride,
                        persistedAccounts = current.summary.accounts,
                    )
                baseSummaryFlow.value =
                    BaseLedgerState(
                        generation = baseSummaryGeneration.incrementAndGet(),
                        summary = recomputed,
                        referenceTimeMillis = effectiveReferenceTime,
                        monthLabelOverride = monthLabelOverride,
                        overrides = current.userOverrides,
                        isHydrated = true,
                        persistedAvailableYearMonths = baseSummaryFlow.value.persistedAvailableYearMonths,
                        excludedIncomeSmsIds = extractExcludedIncomeSmsIds(current.messages),
                    )
            }
        }
    }

    fun setFinanceLockEnabled(
        enabled: Boolean,
        unlockCurrentSession: Boolean = false,
    ) {
        val requiresAuthorization = !enabled || unlockCurrentSession
        if (requiresAuthorization && !canAuthorizeFinanceLockMutation()) {
            return
        }
        try {
            financeAuthSessionManager.setFinanceLockEnabled(
                enabled = enabled,
                unlockCurrentSession = unlockCurrentSession,
            )
        } catch (_: IllegalStateException) {
            // Fail closed: locked, unhydrated, or read-error sessions cannot weaken Finance Lock.
        }
    }

    private fun canAuthorizeFinanceLockMutation(): Boolean {
        financeAuthSessionManager.checkAutoLockOnTimeout()
        if (financeAuthSessionManager.isFinanceUnlocked.value) return true
        return financeAuthSessionManager.isAuthStateHydrated.value &&
            !financeAuthSessionManager.hasPinStorageReadError.value &&
            !financeAuthSessionManager.isFinanceLockEnabled.value
    }

    private fun resolveCanonicalMergedTransactionId(
        transactionId: String,
        mergedLinks: List<PassbookDuplicateMergeLink> = localMetadataStore.mergedDuplicateLinks.value,
    ): String? {
        if (mergedLinks.isEmpty()) return transactionId
        val keptByDroppedId = HashMap<String, String>(mergedLinks.size)
        for (link in mergedLinks) {
            keptByDroppedId[link.droppedTransactionId] = link.keptTransactionId
        }
        var currentId = transactionId
        val visited = HashSet<String>()
        while (true) {
            if (!visited.add(currentId)) {
                return null
            }
            val nextId = keptByDroppedId[currentId] ?: return currentId
            currentId = nextId
        }
    }

    fun selectTransaction(transactionId: String?) {
        sourceSmsLookupJob?.cancel()
        if (transactionId != null && _uiState.value.isFinanceLocked) return
        val canonicalId = transactionId?.let(::resolveCanonicalMergedTransactionId)
        if (transactionId != null && canonicalId == null) {
            applySelectedTransactionState(transactionId = transactionId, txn = null, isUnavailableImmediately = true)
            return
        }
        val txn =
            canonicalId?.let { id ->
                _uiState.value.summary.allTransactions
                    .firstOrNull { it.id == id }
            }
        val repo = repository
        val canLookupOutOfWindow = canonicalId != null && repo != null && !isManualCashTransactionId(canonicalId)
        val isUnavailableImmediately =
            canonicalId != null && txn == null && !canLookupOutOfWindow && baseSummaryFlow.value.isHydrated
        applySelectedTransactionState(
            transactionId = canonicalId,
            txn = txn,
            isUnavailableImmediately = isUnavailableImmediately,
        )
        if (canLookupOutOfWindow) {
            loadSelectedTransactionDetails(repo = requireNotNull(repo), canonicalId = requireNotNull(canonicalId), txn = txn)
        }
    }

    private fun loadSelectedTransactionDetails(
        repo: OfflinePassbookRepository,
        canonicalId: String,
        txn: FinancialTransaction?,
    ) {
        if (txn == null) {
            loadOutOfWindowSelectedTransaction(repo, canonicalId)
        } else if (_uiState.value.loadedSelectedSourceSms == null) {
            loadSelectedTransactionSourceSms(repo, canonicalId, txn.sourceSmsId)
        }
    }

    private fun applySelectedTransactionState(
        transactionId: String?,
        txn: FinancialTransaction?,
        isUnavailableImmediately: Boolean,
    ) {
        _uiState.update { current ->
            val cached =
                txn?.let { t ->
                    current.loadedSelectedSourceSms?.takeIf { it.smsId == t.sourceSmsId }
                        ?: current.messages.firstOrNull { it.smsId == t.sourceSmsId }
                }
            val retainedLoaded =
                if (txn != null || transactionId == null || isUnavailableImmediately) {
                    null
                } else {
                    current.loadedSelectedTransaction?.takeIf { it.id == transactionId }
                }
            current.copy(
                selectedTransactionId = if (isUnavailableImmediately) null else transactionId,
                loadedSelectedTransaction = retainedLoaded,
                loadedSelectedSourceSms = cached,
                unavailableSelectedTransactionId = if (isUnavailableImmediately) transactionId else null,
            )
        }
    }

    private fun loadSelectedTransactionSourceSms(
        repo: OfflinePassbookRepository,
        transactionId: String,
        smsId: String,
    ) {
        sourceSmsLookupJob =
            viewModelScope.launch {
                val loaded = withContext(ioDispatcher) { repo.getSmsById(smsId) }
                _uiState.update { current ->
                    if (!current.isFinanceLocked && current.selectedTransactionId == transactionId) {
                        current.copy(loadedSelectedSourceSms = loaded)
                    } else {
                        current
                    }
                }
            }
    }

    private fun loadOutOfWindowSelectedTransaction(
        repo: OfflinePassbookRepository,
        transactionId: String,
    ) {
        sourceSmsLookupJob =
            viewModelScope.launch {
                localMetadataStore.awaitHydration()
                val canonicalId = resolveCanonicalMergedTransactionId(transactionId)
                val loadedTxn =
                    if (canonicalId == null || isManualCashTransactionId(canonicalId)) {
                        null
                    } else {
                        withContext(ioDispatcher) { repo.getTransactionById(canonicalId) }
                    }
                val resolvedTxn =
                    loadedTxn?.let { row ->
                        val currentState = _uiState.value
                        engine
                            .buildSummaryFromPersistedRows(
                                transactions = listOf(row),
                                userOverrides = currentState.userOverrides,
                                referenceTimeEpochMillis = currentState.referenceTimeMillis,
                            ).allTransactions
                            .firstOrNull { it.id == row.id }
                            ?: row
                    }
                val loadedSms =
                    resolvedTxn?.let { row ->
                        withContext(ioDispatcher) { repo.getSmsById(row.sourceSmsId) }
                    }
                _uiState.update { current ->
                    if (!current.isFinanceLocked && current.selectedTransactionId == transactionId) {
                        if (resolvedTxn != null && canonicalId != null) {
                            current.copy(
                                selectedTransactionId = canonicalId,
                                loadedSelectedTransaction = resolvedTxn,
                                loadedSelectedSourceSms = loadedSms,
                                unavailableSelectedTransactionId = null,
                            )
                        } else {
                            current.copy(
                                selectedTransactionId = null,
                                loadedSelectedTransaction = null,
                                loadedSelectedSourceSms = null,
                                unavailableSelectedTransactionId = canonicalId ?: transactionId,
                            )
                        }
                    } else {
                        current
                    }
                }
            }
    }

    fun highlightSourceSms(smsId: String?) {
        allMessagesLoadJob?.cancel()
        if (_uiState.value.isFinanceLocked) {
            _uiState.update { current ->
                current.copy(
                    highlightedSmsId = null,
                    selectedTransactionId = null,
                    messages = emptyList(),
                )
            }
            return
        }
        val cachedRecord =
            smsId?.let { targetId ->
                _uiState.value.loadedSelectedSourceSms?.takeIf { it.smsId == targetId }
                    ?: _uiState.value.messages.firstOrNull { it.smsId == targetId }
            }
        _uiState.update { current ->
            current.copy(
                highlightedSmsId = smsId,
                selectedTransactionId = null,
                messages =
                    when {
                        repository == null -> current.messages
                        smsId == null -> emptyList()
                        cachedRecord != null -> listOf(cachedRecord)
                        else -> emptyList()
                    },
            )
        }
        val repo = repository
        if (smsId != null && repo != null && cachedRecord == null) {
            allMessagesLoadJob =
                viewModelScope.launch {
                    val record =
                        withContext(ioDispatcher) {
                            repo.getSmsById(smsId)
                        }
                    _uiState.update { current ->
                        if (!current.isFinanceLocked && current.highlightedSmsId == smsId) {
                            current.copy(messages = listOfNotNull(record))
                        } else {
                            current
                        }
                    }
                }
        }
    }

    fun setReferenceTime(
        epochMillis: Long,
        monthLabelOverride: String? = timeConfigFlow.value.monthLabelOverride,
    ) {
        timeConfigFlow.value =
            LedgerTimeConfig(
                pinnedReferenceTimeMillis = epochMillis,
                monthLabelOverride = monthLabelOverride,
            )
        if (repository == null) {
            viewModelScope.launch(defaultDispatcher) {
                val current = _uiState.value
                val recomputed =
                    engine.processCorpus(
                        messages = current.messages,
                        userOverrides = current.userOverrides,
                        referenceTimeEpochMillis = epochMillis,
                        monthLabelOverride = monthLabelOverride,
                        persistedAccounts = current.summary.accounts,
                    )
                baseSummaryFlow.value =
                    BaseLedgerState(
                        generation = baseSummaryGeneration.incrementAndGet(),
                        summary = recomputed,
                        referenceTimeMillis = epochMillis,
                        monthLabelOverride = monthLabelOverride,
                        overrides = current.userOverrides,
                        isHydrated = true,
                        excludedIncomeSmsIds = extractExcludedIncomeSmsIds(current.messages),
                    )
            }
        }
    }

    suspend fun ingestMessages(
        messages: List<PassbookSmsRecord>,
        referenceTimeMillis: Long = timeConfigFlow.value.pinnedReferenceTimeMillis ?: System.currentTimeMillis(),
        monthLabelOverride: String? = timeConfigFlow.value.monthLabelOverride,
    ) {
        val nextTimeConfig =
            LedgerTimeConfig(
                pinnedReferenceTimeMillis = referenceTimeMillis,
                monthLabelOverride = monthLabelOverride,
            )
        val overrides = _uiState.value.userOverrides
        val persistedAccounts =
            repository?.let { repo ->
                withContext(ioDispatcher) {
                    repo.getAccountsSnapshot()
                }
            } ?: _uiState.value.summary.accounts
        val summary =
            withContext(defaultDispatcher) {
                engine.processCorpus(
                    messages = messages,
                    userOverrides = overrides,
                    referenceTimeEpochMillis = referenceTimeMillis,
                    monthLabelOverride = monthLabelOverride,
                    persistedAccounts = persistedAccounts,
                )
            }
        repository?.let { repo ->
            // Cancel any in-flight pre-ingest Room queries so stale empty snapshots cannot
            // race ahead of or overwrite the freshly persisted ledger after ingestMessages returns.
            ledgerLoadJob?.cancel()
            withContext(ioDispatcher) {
                repo.persistComputedLedger(
                    messages = messages,
                    summary = summary,
                    nowMillis = referenceTimeMillis,
                    clearExistingDerived = true,
                )
            }
            latestPersistedSnapshot =
                PersistedLedgerSnapshot(
                    transactions = summary.allTransactions,
                    accounts = summary.accounts,
                    reminders = summary.syncedReminders,
                    overrides = overrides,
                )
        }
        timeConfigFlow.value = nextTimeConfig
        publishBaseSummaryWithLocalAdjustments(
            baseSummary = summary,
            referenceTimeMillis = referenceTimeMillis,
            monthLabelOverride = monthLabelOverride,
            overrides = overrides,
            ingestedMessages = messages,
        )
        if (repository != null) {
            startObservingLedger(showLoading = false)
        }
    }

    private fun resolvePreservedAvailableMonths(
        baseSummary: MonthlyPassbookSummary,
        ingestedMessages: List<PassbookSmsRecord>?,
        financialMonthStartDay: Int = localMetadataStore.financialMonthStartDay.value,
    ): List<YearMonth> =
        if (ingestedMessages != null) {
            baseSummary.allTransactions
                .asSequence()
                .map { SmsDateFormatter.financialCycleYearMonthOf(it.occurredAtEpochMillis, financialMonthStartDay) }
                .distinct()
                .sorted()
                .toList()
        } else {
            baseSummaryFlow.value.persistedAvailableYearMonths
        }

    private suspend fun publishBaseSummaryWithLocalAdjustments(
        baseSummary: MonthlyPassbookSummary,
        referenceTimeMillis: Long,
        monthLabelOverride: String?,
        overrides: Map<String, UserTransactionOverride>,
        ingestedMessages: List<PassbookSmsRecord>? = null,
    ) {
        val nextGeneration = baseSummaryGeneration.incrementAndGet()
        val currentStartDay = SmsDateFormatter.normalizeFinancialMonthStartDay(localMetadataStore.financialMonthStartDay.value)
        val preservedAvailableMonths = resolvePreservedAvailableMonths(baseSummary, ingestedMessages, currentStartDay)
        val resolvedExcludedIncomeSmsIds =
            if (ingestedMessages != null) {
                extractExcludedIncomeSmsIds(ingestedMessages)
            } else {
                baseSummaryFlow.value.excludedIncomeSmsIds
            }
        val preservedForecastSettledActivity =
            if (ingestedMessages != null) null else baseSummaryFlow.value.forecastSettledActivity
        val preservedForecastCadenceHistory =
            if (ingestedMessages != null) null else baseSummaryFlow.value.forecastRecurringCadenceHistory
        val nextBase =
            BaseLedgerState(
                generation = nextGeneration,
                summary = baseSummary,
                referenceTimeMillis = referenceTimeMillis,
                monthLabelOverride = monthLabelOverride,
                overrides = overrides,
                isHydrated = true,
                persistedAvailableYearMonths = preservedAvailableMonths,
                recurringCadenceHistory = baseSummaryFlow.value.recurringCadenceHistory,
                forecastSettledActivity = preservedForecastSettledActivity,
                forecastRecurringCadenceHistory = preservedForecastCadenceHistory,
                excludedIncomeSmsIds = resolvedExcludedIncomeSmsIds,
            )
        val local =
            LocalSummaryAdjustments(
                manualExpenses = localMetadataStore.manualCashExpenses.value,
                hiddenAccountIds = localMetadataStore.hiddenAccountIds.value,
                financialMonthStartDay = currentStartDay,
                cashWalletOpeningBalance = localMetadataStore.cashWalletOpeningBalance.value,
                refundLinks = localMetadataStore.refundLinks.value,
                mergedDuplicateLinks = localMetadataStore.mergedDuplicateLinks.value,
                dismissedDuplicatePairKeys = localMetadataStore.dismissedDuplicatePairKeys.value,
                offlineFxRates = localMetadataStore.offlineFxRates.value,
                billedInrOverrideAnnotations =
                    projectBilledInrOverrideAnnotations(localMetadataStore.annotations.value),
            )
        val (mergedSummary, hiddenAccounts, precomputedPair) =
            computeIngestedSummaryAndAnalytics(nextBase, local, ingestedMessages)
        lastAppliedAdjustmentKey = nextGeneration to local
        baseSummaryFlow.value = nextBase
        _uiState.update { current ->
            val updated = buildIngestedLedgerState(current, mergedSummary, local, hiddenAccounts, nextBase, ingestedMessages)
            if (updated.toAnalyticsInputKey() == precomputedPair.first) {
                updated.copy(precomputedAnalytics = precomputedPair.second)
            } else {
                updated
            }
        }
    }

    private suspend fun computeIngestedSummaryAndAnalytics(
        nextBase: BaseLedgerState,
        local: LocalSummaryAdjustments,
        ingestedMessages: List<PassbookSmsRecord>?,
    ): Triple<MonthlyPassbookSummary, List<FinancialAccountRef>, Pair<PassbookAnalyticsInputKey, PassbookAnalyticsSnapshot>> =
        withContext(defaultDispatcher) {
            val (adjusted, hidden) = runLocalSummaryAdjustments(nextBase, local)
            val candidate = buildIngestedLedgerState(_uiState.value, adjusted, local, hidden, nextBase, ingestedMessages)
            Triple(
                adjusted,
                hidden,
                candidate.toAnalyticsInputKey() to candidate.derivedCache.precomputeAnalytics(candidate),
            )
        }

    @Suppress("LongParameterList")
    private fun buildIngestedLedgerState(
        current: PassbookUiState,
        mergedSummary: MonthlyPassbookSummary,
        local: LocalSummaryAdjustments,
        hiddenAccounts: List<FinancialAccountRef>,
        nextBase: BaseLedgerState,
        ingestedMessages: List<PassbookSmsRecord>?,
    ): PassbookUiState =
        current.copy(
            messages =
                if (ingestedMessages != null && (repository == null || current.highlightedSmsId != null)) {
                    ingestedMessages
                } else {
                    current.messages
                },
            summary = mergedSummary,
            manualCashExpenses = local.manualExpenses,
            hiddenAccountIds = local.hiddenAccountIds,
            mergedDuplicateLinks = local.mergedDuplicateLinks,
            mergedDuplicateEntries =
                resolveMergedDuplicateEntries(
                    mergedLinks = local.mergedDuplicateLinks,
                    baseTransactions = nextBase.summary.allTransactions,
                    inMemoryImportedTransactions = local.inMemoryImportedTransactions,
                    visibleTransactions = mergedSummary.allTransactions,
                ),
            dismissedDuplicatePairKeys = local.dismissedDuplicatePairKeys,
            duplicateCandidatePairs =
                PassbookDuplicateMatcher.findLiveDuplicatePairs(
                    transactions = mergedSummary.settledActivity,
                    mergedLinks = local.mergedDuplicateLinks,
                    dismissedPairKeys = local.dismissedDuplicatePairKeys,
                ),
            cashWalletOpeningBalance = local.cashWalletOpeningBalance,
            hiddenAccounts = hiddenAccounts,
            referenceTimeMillis = nextBase.referenceTimeMillis,
            userOverrides = nextBase.overrides,
            persistedAvailableYearMonths = nextBase.persistedAvailableYearMonths,
            persistedExcludedIncomeSmsIds = nextBase.excludedIncomeSmsIds,
            forecastSettledActivity =
                applyLocalAdjustmentsToForecastSettledActivity(
                    baseForecastSettledActivity = nextBase.forecastSettledActivity,
                    local = local,
                ),
            forecastRecurringCadenceHistory = nextBase.forecastRecurringCadenceHistory,
            loadedLedgerWindowBounds = nextBase.loadedLedgerWindowBounds,
            isLoading = if (ingestedMessages != null) false else current.isLoading,
            loadErrorMessage = if (ingestedMessages != null) null else current.loadErrorMessage,
            loadErrorMessageRes = if (ingestedMessages != null) null else current.loadErrorMessageRes,
        )

    private fun isFinanceMutationBlocked(): Boolean = isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked

    private fun isFinanceCurrentlyLocked(): Boolean {
        if (_uiState.value.isFinanceLocked) return true
        val hydrated = financeAuthSessionManager.isAuthStateHydrated.value
        val lockEnabled =
            financeAuthSessionManager.isFinanceLockEnabled.value ||
                financeAuthSessionManager.hasPinStorageReadError.value
        return !hydrated || (lockEnabled && !financeAuthSessionManager.isFinanceUnlocked.value)
    }

    @Suppress("TooGenericExceptionCaught")
    fun openExportCsvDialog() {
        if (isFinanceCurrentlyLocked()) return
        fullSettledExportCountJob?.cancel()
        fullSettledExportCountJob = null
        _uiState.update {
            it.copy(
                showExportCsvDialog = true,
                fullSettledExportCount = null,
                csvExportFeedbackMessage = null,
                csvExportFeedback = null,
            )
        }
        if (repository != null) {
            val snapshot = _uiState.value
            val entry = getOrStartPendingFullSettledExportSnapshot(snapshot)
            fullSettledExportCountJob =
                viewModelScope.launch(ioDispatcher) {
                    try {
                        val fullSettled = entry.deferred.await()
                        _uiState.update { current ->
                            if (current.isFinanceLocked || isFinanceCurrentlyLocked() || !current.showExportCsvDialog) {
                                current
                            } else {
                                current.copy(fullSettledExportCount = fullSettled.size)
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        clearPendingFullSettledExportSnapshotIfMatches(entry, cancel = false)
                        // Keep fallback count from summary.settledActivity.size if snapshot loading fails.
                    }
                }
        }
    }

    fun dismissExportCsvDialog() {
        fullSettledExportCountJob?.cancel()
        fullSettledExportCountJob = null
        _uiState.update {
            it.copy(
                showExportCsvDialog = false,
                fullSettledExportCount = null,
            )
        }
    }

    fun dismissCsvExportFeedback() {
        _uiState.update { it.copy(csvExportFeedbackMessage = null, csvExportFeedback = null) }
    }

    fun reportCsvExportPickerUnavailable() {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return
        _uiState.update {
            it.copy(
                isExportingCsv = false,
                activeExportFormat = null,
                csvExportFeedbackMessage = "No file picker app is available on this device.",
                csvExportFeedback = PassbookCsvExportFeedback.PickerUnavailable,
            )
        }
    }

    private fun currentFullSettledExportCacheKey(): FullSettledExportCacheKey =
        FullSettledExportCacheKey(
            ledgerRevision = exportLedgerRevision.get(),
            baseGeneration = baseSummaryFlow.value.generation,
            csvBatches = csvImportStore.recentBatches.value,
            manualCashExpenses = localMetadataStore.manualCashExpenses.value,
            hiddenAccountIds = localMetadataStore.hiddenAccountIds.value,
            mergedDuplicateLinks = localMetadataStore.mergedDuplicateLinks.value,
        )

    private fun isExportSnapshotEntryFresh(
        entry: FullSettledExportSnapshotEntry,
        expectedKey: FullSettledExportCacheKey,
        nowNanos: Long,
    ): Boolean =
        entry.key == expectedKey &&
            !entry.deferred.isCancelled &&
            (nowNanos - entry.createdAtNanos) in 0L..FULL_SETTLED_EXPORT_CACHE_TTL_NANOS

    private fun getOrStartPendingFullSettledExportSnapshot(snapshot: PassbookUiState): FullSettledExportSnapshotEntry {
        val key = currentFullSettledExportCacheKey()
        val nowNanos = exportSnapshotClockNanos()
        var staleToCancel: Deferred<List<FinancialTransaction>>? = null
        val entry =
            synchronized(fullSettledExportCacheLock) {
                val existing = pendingFullSettledExportSnapshot
                if (existing != null && isExportSnapshotEntryFresh(existing, key, nowNanos)) {
                    return existing
                }
                staleToCancel = existing?.deferred
                val deferred =
                    viewModelScope.async(ioDispatcher) {
                        loadFullSettledTransactionsForExport(snapshot)
                    }
                FullSettledExportSnapshotEntry(
                    key = key,
                    createdAtNanos = nowNanos,
                    deferred = deferred,
                ).also { created ->
                    pendingFullSettledExportSnapshot = created
                }
            }
        staleToCancel?.cancel()
        entry.deferred.invokeOnCompletion { cause ->
            if (cause != null) {
                clearPendingFullSettledExportSnapshotIfMatches(entry, cancel = false)
            }
        }
        return entry
    }

    private fun invalidatePendingFullSettledExportSnapshot() {
        exportLedgerRevision.incrementAndGet()
        clearPendingFullSettledExportSnapshot(cancel = true)
    }

    private fun clearPendingFullSettledExportSnapshot(cancel: Boolean) {
        val previous =
            synchronized(fullSettledExportCacheLock) {
                val existing = pendingFullSettledExportSnapshot
                pendingFullSettledExportSnapshot = null
                existing
            }
        if (cancel) {
            previous?.deferred?.cancel()
        }
    }

    private fun clearPendingFullSettledExportSnapshotIfMatches(
        entry: FullSettledExportSnapshotEntry,
        cancel: Boolean,
    ) {
        val removed =
            synchronized(fullSettledExportCacheLock) {
                if (pendingFullSettledExportSnapshot === entry) {
                    pendingFullSettledExportSnapshot = null
                    true
                } else {
                    false
                }
            }
        if (removed && cancel) {
            entry.deferred.cancel()
        }
    }

    private suspend fun resolveFullSettledTransactionsForExport(snapshot: PassbookUiState): List<FinancialTransaction>? {
        if (repository == null) return snapshot.summary.settledActivity
        val expectedKey = currentFullSettledExportCacheKey()
        val nowNanos = exportSnapshotClockNanos()
        val reusableEntry =
            synchronized(fullSettledExportCacheLock) {
                val existing = pendingFullSettledExportSnapshot
                if (existing != null && isExportSnapshotEntryFresh(existing, expectedKey, nowNanos)) {
                    existing
                } else {
                    pendingFullSettledExportSnapshot = null
                    existing?.deferred?.cancel()
                    null
                }
            }
        if (reusableEntry != null) {
            try {
                return reusableEntry.deferred.await()
            } catch (e: CancellationException) {
                if (!currentCoroutineContext().isActive) throw e
                if (isFinanceCurrentlyLocked()) {
                    return null
                }
            } finally {
                clearPendingFullSettledExportSnapshotIfMatches(reusableEntry, cancel = false)
            }
        }
        return loadFullSettledTransactionsForExport(snapshot)
    }

    private suspend fun loadFullSettledTransactionsForExport(snapshot: PassbookUiState): List<FinancialTransaction> {
        val repo = repository ?: return snapshot.summary.settledActivity
        return withContext(ioDispatcher) {
            val smsTransactions = repo.getTransactionsSnapshot()
            val importedTransactions = csvImportStore.getAllTransactionsSnapshot().map { it.transaction }
            val allTransactions =
                mergeDescendingByTimestamp(smsTransactions, ensureDescendingByTimestamp(importedTransactions))
            val allOverrides = repo.getUserOverridesSnapshot()
            val baseSettled =
                engine.buildSettledActivityFromPersistedRows(
                    transactions = allTransactions,
                    userOverrides = allOverrides,
                )
            applyLocalAdjustmentsToSettledActivity(
                baseSettledActivity = baseSettled,
                manualExpenses = localMetadataStore.manualCashExpenses.value,
                hiddenAccountIds = localMetadataStore.hiddenAccountIds.value,
                mergedDuplicateLinks = localMetadataStore.mergedDuplicateLinks.value,
            )
        }
    }

    suspend fun loadAccountBalanceHistoryTransactions(accountId: String): List<FinancialTransaction> {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return emptyList()
        val repo = repository
        if (repo == null) {
            return PassbookDuplicateMatcher.excludeMergedDuplicates(
                transactions =
                    _uiState.value.summary.allTransactions
                        .filter { it.accountId == accountId },
                mergedLinks = localMetadataStore.mergedDuplicateLinks.value,
            )
        }
        return withContext(ioDispatcher) {
            val smsTransactions = ensureDescendingByTimestamp(repo.getTransactionsByAccountIds(listOf(accountId)))
            val importedTransactions =
                ensureDescendingByTimestamp(
                    csvImportStore.getTransactionsByAccountId(accountId).map { it.transaction },
                )
            val combined = mergeDescendingByTimestamp(smsTransactions, importedTransactions)
            val overrides =
                if (combined.isEmpty()) {
                    emptyMap()
                } else {
                    repo.getUserOverridesByTransactionIds(combined.map { it.id })
                }
            val settled =
                engine.buildSettledActivityFromPersistedRows(
                    transactions = combined,
                    userOverrides = overrides,
                )
            PassbookDuplicateMatcher.excludeMergedDuplicates(
                transactions = settled,
                mergedLinks = localMetadataStore.mergedDuplicateLinks.value,
            )
        }
    }

    private fun observeCsvImportStore() {
        viewModelScope.launch {
            csvImportStore.recentBatches.collect { batches ->
                _uiState.update { current ->
                    if (current.csvImportState.recentBatches == batches) {
                        current
                    } else {
                        current.copy(
                            csvImportState = current.csvImportState.copy(recentBatches = batches),
                        )
                    }
                }
            }
        }
    }

    fun openCsvImportSheet() {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return
        _uiState.update { current ->
            current.copy(
                csvImportState =
                    current.csvImportState.copy(
                        isSheetVisible = true,
                        step = CsvImportWizardStep.HOME,
                        feedback = null,
                    ),
            )
        }
    }

    private fun clearCsvImportSession(cancelJobs: Boolean = true) {
        if (cancelJobs) {
            csvImportLoadJob?.cancel()
            csvImportLoadJob = null
            csvMappingPreviewJob?.cancel()
            csvMappingPreviewJob = null
        }
        cachedCsvImportRecords = emptyList()
        cachedQifImportRecords = emptyList()
        cachedCsvImportFileName = ""
        cachedCsvDuplicateIndex = null
        cachedCsvDuplicateScope = null
    }

    fun dismissCsvImportSheet() {
        clearCsvImportSession()
        _uiState.update { current ->
            current.copy(
                csvImportState =
                    current.csvImportState.copy(
                        isSheetVisible = false,
                        step = CsvImportWizardStep.HOME,
                        isBusy = false,
                        preview = null,
                        lastCommitResult = null,
                        lastCommitErrors = emptyList(),
                        feedback = null,
                    ),
            )
        }
    }

    fun dismissCsvImportFeedback() {
        _uiState.update { current ->
            current.copy(csvImportState = current.csvImportState.copy(feedback = null))
        }
    }

    private fun updateCsvImportFeedback(feedback: CsvImportFeedback) {
        _uiState.update { current ->
            current.copy(
                csvImportState =
                    current.csvImportState.copy(
                        isBusy = false,
                        feedback = feedback,
                    ),
            )
        }
    }

    private data class StatementPreviewLoadResult(
        val loaded: PassbookCsvImportEngine.LoadedStatementImport,
        val duplicateIndex: PassbookCsvImportEngine.DuplicateLookupIndex?,
        val duplicateScope: PassbookCsvImportEngine.DuplicateQueryScope?,
    )

    private suspend fun readAndPreviewCsvStream(
        fileName: String,
        openInputStream: () -> InputStream?,
    ): StatementPreviewLoadResult? =
        withContext(ioDispatcher) {
            val stream = openInputStream() ?: return@withContext null
            val zoneId = ZoneId.systemDefault()
            val parsed =
                stream.use { rawStream ->
                    PassbookCsvImportEngine.parseStatementForPreview(
                        fileName = fileName,
                        inputStream = rawStream,
                        zoneId = zoneId,
                    )
                }
            val unannotatedPreview = parsed.unannotatedPreview
            if (unannotatedPreview == null) {
                return@withContext StatementPreviewLoadResult(
                    loaded =
                        PassbookCsvImportEngine.LoadedStatementImport(
                            format = parsed.format,
                            csvRecords = parsed.csvRecords,
                            qifRecords = parsed.qifRecords,
                            preview = null,
                        ),
                    duplicateIndex = null,
                    duplicateScope = null,
                )
            }
            val scope =
                PassbookCsvImportEngine.computeDuplicateQueryScope(
                    candidates = unannotatedPreview.candidates,
                    zoneId = zoneId,
                )
            val duplicateIndex =
                if (scope == null) {
                    PassbookCsvImportEngine.DuplicateLookupIndex()
                } else {
                    PassbookCsvImportEngine.DuplicateLookupIndex.fromTransactions(
                        transactions = loadTransactionsForDuplicateScope(scope),
                        zoneId = zoneId,
                    )
                }
            val annotatedPreview =
                PassbookCsvImportEngine.annotateDryRunPreview(
                    preview = unannotatedPreview,
                    existingIndex = duplicateIndex,
                    zoneId = zoneId,
                )
            StatementPreviewLoadResult(
                loaded =
                    PassbookCsvImportEngine.LoadedStatementImport(
                        format = parsed.format,
                        csvRecords = parsed.csvRecords,
                        qifRecords = parsed.qifRecords,
                        preview = annotatedPreview,
                    ),
                duplicateIndex = duplicateIndex,
                duplicateScope = scope,
            )
        }

    @Suppress("TooGenericExceptionCaught", "LongMethod")
    fun loadCsvForImport(
        fileName: String,
        openInputStream: () -> InputStream?,
    ) {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return
        clearCsvImportSession()
        _uiState.update { current ->
            current.copy(
                csvImportState =
                    current.csvImportState.copy(
                        isSheetVisible = true,
                        isBusy = true,
                        feedback = null,
                    ),
            )
        }
        csvImportLoadJob =
            viewModelScope.launch {
                try {
                    val loadResult = readAndPreviewCsvStream(fileName, openInputStream)
                    if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) {
                        clearCsvImportSession(cancelJobs = false)
                        return@launch
                    }
                    if (loadResult == null) {
                        updateCsvImportFeedback(CsvImportFeedback.ReadFileFailed)
                        return@launch
                    }
                    val loaded = loadResult.loaded
                    val duplicateIndex = loadResult.duplicateIndex
                    val preview = loaded.preview
                    if (preview == null || duplicateIndex == null) {
                        updateCsvImportFeedback(CsvImportFeedback.EmptyFile)
                        return@launch
                    }
                    cachedCsvImportRecords = loaded.csvRecords
                    cachedQifImportRecords = loaded.qifRecords
                    cachedCsvImportFileName = fileName
                    cachedCsvDuplicateIndex = duplicateIndex
                    cachedCsvDuplicateScope = loadResult.duplicateScope
                    val nextStep =
                        if (preview.detectedPreset.autoSkipsColumnMapping &&
                            (!preview.detectedPreset.supportsColumnMapping || preview.mapping.isReadyForPreview)
                        ) {
                            CsvImportWizardStep.PREVIEW
                        } else {
                            CsvImportWizardStep.COLUMN_MAPPING
                        }
                    _uiState.update { current ->
                        current.copy(
                            csvImportState =
                                current.csvImportState.copy(
                                    isSheetVisible = true,
                                    isBusy = false,
                                    step = nextStep,
                                    preview = preview,
                                    lastCommitResult = null,
                                    lastCommitErrors = emptyList(),
                                    feedback = null,
                                ),
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: CsvInputLimitExceededException) {
                    clearCsvImportSession(cancelJobs = false)
                    updateCsvImportFeedback(CsvImportFeedback.FileTooLarge)
                } catch (_: Exception) {
                    updateCsvImportFeedback(CsvImportFeedback.ReadFileFailed)
                }
            }
    }

    fun updateCsvColumnMapping(mapping: CsvColumnMapping) {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return
        csvMappingPreviewJob?.cancel()
        csvMappingPreviewJob = null
        _uiState.update { current ->
            val existingPreview = current.csvImportState.preview ?: return@update current
            current.copy(
                csvImportState =
                    current.csvImportState.copy(preview = existingPreview.copy(mapping = mapping)),
            )
        }
        val qifRecords = cachedQifImportRecords
        val records = cachedCsvImportRecords
        if (qifRecords.isEmpty() && records.size <= 1) {
            return
        }
        val fileName = cachedCsvImportFileName
        csvMappingPreviewJob =
            viewModelScope.launch {
                val recomputed =
                    recomputePreviewForMapping(
                        fileName = fileName,
                        records = records,
                        qifRecords = qifRecords,
                        mapping = mapping,
                    )
                if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return@launch
                _uiState.update { current ->
                    current.copy(
                        csvImportState = current.csvImportState.copy(preview = recomputed),
                    )
                }
            }
    }

    private suspend fun recomputePreviewForMapping(
        fileName: String,
        records: List<CsvStreamRecord>,
        qifRecords: List<QifRawRecord>,
        mapping: CsvColumnMapping,
    ): CsvImportDryRunPreview {
        val zoneId = ZoneId.systemDefault()
        val unannotated =
            withContext(defaultDispatcher) {
                if (qifRecords.isNotEmpty()) {
                    PassbookCsvImportEngine.parseQifPreviewWithoutDuplicateCheck(
                        fileName = fileName,
                        qifRecords = qifRecords,
                        dateOrderOverride = mapping.dateOrder,
                        zoneId = zoneId,
                    )
                } else {
                    PassbookCsvImportEngine.parseCsvPreviewWithoutDuplicateCheck(
                        fileName = fileName,
                        records = records,
                        mappingOverride = mapping,
                        zoneId = zoneId,
                    )
                }
            }
        val requiredScope =
            PassbookCsvImportEngine.computeDuplicateQueryScope(
                candidates = unannotated.candidates,
                zoneId = zoneId,
            )
        val duplicateIndex =
            resolveDuplicateIndexForMappingScope(
                requiredScope = requiredScope,
                zoneId = zoneId,
            )
        return withContext(defaultDispatcher) {
            PassbookCsvImportEngine.annotateDryRunPreview(
                preview = unannotated,
                existingIndex = duplicateIndex,
                zoneId = zoneId,
            )
        }
    }

    private suspend fun resolveDuplicateIndexForMappingScope(
        requiredScope: PassbookCsvImportEngine.DuplicateQueryScope?,
        zoneId: ZoneId,
    ): PassbookCsvImportEngine.DuplicateLookupIndex {
        if (requiredScope == null) {
            return cachedCsvDuplicateIndex ?: PassbookCsvImportEngine.DuplicateLookupIndex()
        }
        val existingIndex = cachedCsvDuplicateIndex
        val existingScope = cachedCsvDuplicateScope
        if (existingIndex != null && existingScope != null && existingScope.covers(requiredScope)) {
            return existingIndex
        }
        return withContext(ioDispatcher) {
            PassbookCsvImportEngine.DuplicateLookupIndex.fromTransactions(
                transactions = loadTransactionsForDuplicateScope(requiredScope),
                zoneId = zoneId,
            )
        }.also { rebuiltIndex ->
            cachedCsvDuplicateIndex = rebuiltIndex
            cachedCsvDuplicateScope = requiredScope
        }
    }

    fun proceedToCsvImportPreview() {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return
        _uiState.update { current ->
            val preview = current.csvImportState.preview ?: return@update current
            if (preview.detectedPreset.supportsColumnMapping && !preview.mapping.isReadyForPreview) {
                return@update current
            }
            current.copy(
                csvImportState = current.csvImportState.copy(step = CsvImportWizardStep.PREVIEW),
            )
        }
    }

    fun returnToCsvColumnMapping() {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return
        _uiState.update { current ->
            val preview = current.csvImportState.preview ?: return@update current
            if (!preview.detectedPreset.supportsColumnMapping) return@update current
            current.copy(
                csvImportState = current.csvImportState.copy(step = CsvImportWizardStep.COLUMN_MAPPING),
            )
        }
    }

    fun returnToCsvImportHome() {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return
        clearCsvImportSession()
        _uiState.update { current ->
            current.copy(
                csvImportState =
                    current.csvImportState.copy(
                        step = CsvImportWizardStep.HOME,
                        isBusy = false,
                        preview = null,
                        feedback = null,
                    ),
            )
        }
    }

    fun toggleCsvDuplicateInclusion(lineNumber: Int) {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return
        _uiState.update { current ->
            val preview = current.csvImportState.preview ?: return@update current
            val updatedCandidates =
                preview.candidates.map { candidate ->
                    if (candidate.lineNumber == lineNumber && candidate.isProbableDuplicate) {
                        candidate.copy(includeInImport = !candidate.includeInImport)
                    } else {
                        candidate
                    }
                }
            current.copy(
                csvImportState =
                    current.csvImportState.copy(
                        preview = preview.copy(candidates = updatedCandidates),
                    ),
            )
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun confirmCsvImportCommit() {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return
        val preview = _uiState.value.csvImportState.preview ?: return
        val toCommit = preview.candidates.filter { it.includeInImport }
        if (toCommit.isEmpty()) return
        csvMappingPreviewJob?.cancel()
        csvMappingPreviewJob = null
        _uiState.update { current ->
            current.copy(csvImportState = current.csvImportState.copy(isBusy = true, feedback = null))
        }
        viewModelScope.launch {
            try {
                val result =
                    withContext(ioDispatcher) {
                        csvImportStore.commitImportBatch(
                            fileName = preview.fileName,
                            sourcePreset = preview.detectedPreset,
                            totalRows = preview.totalDataRows,
                            duplicateSkippedCount = preview.skippedDuplicateCount,
                            errorCount = preview.errors.size,
                            candidates = toCommit,
                        )
                    }
                applyImportedRowMetadata(result.importedTransactions)
                clearCsvImportSession()
                _uiState.update { current ->
                    current.copy(
                        csvImportState =
                            current.csvImportState.copy(
                                isBusy = false,
                                step = CsvImportWizardStep.RESULT,
                                preview = null,
                                lastCommitResult = result,
                                lastCommitErrors = preview.errors,
                                feedback = null,
                            ),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { current ->
                    current.copy(
                        csvImportState =
                            current.csvImportState.copy(
                                isBusy = false,
                                feedback = CsvImportFeedback.CommitFailed,
                            ),
                    )
                }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun undoCsvImportBatch(batchId: String) {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return
        if (batchId.isBlank()) return
        viewModelScope.launch {
            try {
                val batchRecords =
                    withContext(ioDispatcher) {
                        csvImportStore.getTransactionsByBatchId(batchId)
                    }
                val deletedCount =
                    withContext(ioDispatcher) {
                        csvImportStore.undoImportBatch(batchId)
                    }
                cleanupUndoneBatchMetadata(batchRecords)
                cleanupUndoneBatchReceipts(batchRecords)
                _uiState.update { current ->
                    val clearedResult =
                        if (current.csvImportState.lastCommitResult
                                ?.batch
                                ?.batchId == batchId
                        ) {
                            null
                        } else {
                            current.csvImportState.lastCommitResult
                        }
                    val nextStep =
                        if (current.csvImportState.step == CsvImportWizardStep.RESULT && clearedResult == null) {
                            CsvImportWizardStep.HOME
                        } else {
                            current.csvImportState.step
                        }
                    current.copy(
                        csvImportState =
                            current.csvImportState.copy(
                                step = nextStep,
                                lastCommitResult = clearedResult,
                                feedback = CsvImportFeedback.BatchUndone(deletedCount),
                            ),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { current ->
                    current.copy(
                        csvImportState = current.csvImportState.copy(feedback = CsvImportFeedback.CommitFailed),
                    )
                }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun exportCsvStarterTemplate(openOutputStream: () -> OutputStream?) {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return
        viewModelScope.launch {
            val saved =
                try {
                    withContext(ioDispatcher) {
                        val stream = openOutputStream() ?: return@withContext false
                        stream.use { PassbookCsvImportEngine.writeStarterTemplateToStream(it) }
                        true
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
            _uiState.update { current ->
                current.copy(
                    csvImportState =
                        current.csvImportState.copy(
                            feedback =
                                if (saved) {
                                    CsvImportFeedback.TemplateSaved
                                } else {
                                    CsvImportFeedback.TemplateSaveFailed
                                },
                        ),
                )
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun exportCsvErrorReport(openOutputStream: () -> OutputStream?) {
        if (isFinanceCurrentlyLocked() || _uiState.value.isFinanceLocked) return
        val errors =
            _uiState.value.csvImportState.preview
                ?.errors
                ?: _uiState.value.csvImportState.lastCommitErrors
        if (errors.isEmpty()) return
        viewModelScope.launch {
            val writtenCount =
                try {
                    withContext(ioDispatcher) {
                        val stream = openOutputStream() ?: return@withContext null
                        stream.use { PassbookCsvImportEngine.writeErrorReportToStream(errors, it) }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            _uiState.update { current ->
                current.copy(
                    csvImportState =
                        current.csvImportState.copy(
                            feedback =
                                if (writtenCount != null) {
                                    CsvImportFeedback.ErrorReportSaved(writtenCount)
                                } else {
                                    CsvImportFeedback.ErrorReportSaveFailed
                                },
                        ),
                )
            }
        }
    }

    private suspend fun loadTransactionsForDuplicateScope(scope: PassbookCsvImportEngine.DuplicateQueryScope): List<FinancialTransaction> {
        val mergedById = LinkedHashMap<String, FinancialTransaction>()
        val activeRepository = repository
        if (activeRepository != null) {
            for (txn in activeRepository.getTransactionsInWindowSnapshot(
                startInclusiveMillis = scope.startInclusiveMillis,
                endExclusiveMillis = scope.endExclusiveMillis,
            )) {
                mergedById.putIfAbsent(txn.id, txn)
            }
            if (scope.rrns.isNotEmpty()) {
                for (txn in activeRepository.getTransactionsByRrns(scope.rrns)) {
                    mergedById.putIfAbsent(txn.id, txn)
                }
            }
        } else {
            for (txn in _uiState.value.summary.allTransactions) {
                if (isImportedCsvTransaction(txn)) continue
                val inWindow =
                    txn.occurredAtEpochMillis in scope.startInclusiveMillis until scope.endExclusiveMillis
                val matchesRrn = scope.rrns.isNotEmpty() && txn.rrn?.trim() in scope.rrns
                if (inWindow || matchesRrn) {
                    mergedById.putIfAbsent(txn.id, txn)
                }
            }
        }
        for (record in csvImportStore.getTransactionsInWindowSnapshot(
            startInclusiveMillis = scope.startInclusiveMillis,
            endExclusiveMillis = scope.endExclusiveMillis,
        )) {
            mergedById.putIfAbsent(record.transaction.id, record.transaction)
        }
        if (scope.rrns.isNotEmpty()) {
            for (record in csvImportStore.getTransactionsByRrns(scope.rrns)) {
                mergedById.putIfAbsent(record.transaction.id, record.transaction)
            }
        }
        return mergedById.values.toList()
    }

    private fun applyImportedRowMetadata(records: List<ImportedCsvTransactionRecord>) {
        val customCategories = customCategoryStore.customCategories.value
        val categoryUpdates = LinkedHashMap<String, PassbookCategoryKey?>()
        val annotationUpdates = LinkedHashMap<String, TransactionAnnotation>()
        for (record in records) {
            val categoryName = record.categoryName?.trim().orEmpty()
            if (categoryName.isNotEmpty()) {
                val resolvedKey = resolveImportedCategoryKey(categoryName, customCategories)
                if (resolvedKey != null) {
                    categoryUpdates[record.transaction.id] = resolvedKey
                }
            }
            if (record.tags.isNotEmpty() || !record.note.isNullOrBlank()) {
                annotationUpdates[record.transaction.id] =
                    TransactionAnnotation(
                        transactionId = record.transaction.id,
                        note = record.note.orEmpty(),
                        tags = record.tags,
                    )
            }
        }
        if (annotationUpdates.isNotEmpty()) {
            localMetadataStore.setAnnotations(annotationUpdates)
        }
        if (categoryUpdates.isNotEmpty()) {
            categoryOverrideStore.applyCategoryKeyOverrides(categoryUpdates)
        }
    }

    private fun cleanupUndoneBatchMetadata(records: List<ImportedCsvTransactionRecord>) {
        if (records.isEmpty()) return
        val clearedCategories = LinkedHashMap<String, PassbookCategoryKey?>()
        val existingAnnotations = localMetadataStore.annotations.value
        val annotationIdsToClear = ArrayList<String>()
        for (record in records) {
            clearedCategories[record.transaction.id] = null
            if (record.transaction.id in existingAnnotations) {
                annotationIdsToClear.add(record.transaction.id)
            }
        }
        if (annotationIdsToClear.isNotEmpty()) {
            localMetadataStore.clearAnnotations(annotationIdsToClear)
        }
        categoryOverrideStore.applyCategoryKeyOverrides(clearedCategories)
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun cleanupUndoneBatchReceipts(records: List<ImportedCsvTransactionRecord>) {
        val receiptRepo = receiptAttachmentRepository ?: return
        if (records.isEmpty()) return
        try {
            receiptRepo.deleteAttachmentsForTransactions(records.map { it.transaction.id })
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Receipt cleanup is idempotent and best-effort so batch undo never fails.
        }
    }

    private fun resolveImportedCategoryKey(
        rawCategory: String,
        customCategories: List<PassbookCustomCategory>,
    ): PassbookCategoryKey? {
        val cleaned = rawCategory.substringBefore(" | ").substringBefore(" (").trim()
        if (cleaned.isEmpty()) return null
        PassbookExpenseCategory.fromPersistedNameOrNull(cleaned)?.let { return PassbookCategoryKey.of(it) }
        PassbookExpenseCategory.entries
            .firstOrNull { it.label.equals(cleaned, ignoreCase = true) }
            ?.let { return PassbookCategoryKey.of(it) }
        customCategories
            .firstOrNull { it.label.equals(cleaned, ignoreCase = true) }
            ?.let { return it.key }
        return null
    }

    fun exportCsvToStream(
        scope: PassbookCsvExportScope,
        openOutputStream: () -> OutputStream?,
    ) {
        exportStatementToStream(
            scope = scope,
            format = PassbookExportFormat.CSV,
            openOutputStream = openOutputStream,
        )
    }

    fun exportPdfToStream(
        scope: PassbookCsvExportScope,
        openOutputStream: () -> OutputStream?,
    ) {
        exportStatementToStream(
            scope = scope,
            format = PassbookExportFormat.PDF,
            openOutputStream = openOutputStream,
        )
    }

    @Suppress("TooGenericExceptionCaught", "LongMethod")
    fun exportStatementToStream(
        scope: PassbookCsvExportScope,
        format: PassbookExportFormat,
        openOutputStream: () -> OutputStream?,
    ) {
        if (isFinanceCurrentlyLocked() || _uiState.value.isExportingCsv) return
        fullSettledExportCountJob?.cancel()
        fullSettledExportCountJob = null
        val snapshot = _uiState.value
        _uiState.update {
            it.copy(
                showExportCsvDialog = false,
                fullSettledExportCount = null,
                isExportingCsv = true,
                activeExportFormat = format,
                csvExportFeedbackMessage = null,
                csvExportFeedback = null,
            )
        }
        viewModelScope.launch {
            try {
                val exportedCount =
                    withContext(ioDispatcher) {
                        val transactions =
                            when (scope) {
                                PassbookCsvExportScope.ACTIVE_FILTERED -> {
                                    clearPendingFullSettledExportSnapshot(cancel = true)
                                    snapshot.filteredSettledActivity
                                }
                                PassbookCsvExportScope.FULL_SETTLED ->
                                    resolveFullSettledTransactionsForExport(snapshot)
                                        ?: return@withContext EXPORT_ABORTED_LOCKED
                            }
                        if (isFinanceCurrentlyLocked()) {
                            return@withContext EXPORT_ABORTED_LOCKED
                        }
                        if (transactions.isEmpty()) {
                            return@withContext EXPORT_EMPTY_SELECTION
                        }
                        val output = openOutputStream() ?: return@withContext null
                        output.use { stream ->
                            writeExportStream(
                                format = format,
                                scope = scope,
                                snapshot = snapshot,
                                transactions = transactions,
                                outputStream = stream,
                            )
                        }
                    }
                applyExportCompletionState(exportedCount, scope, format)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update {
                    it.copy(
                        isExportingCsv = false,
                        activeExportFormat = null,
                        csvExportFeedbackMessage =
                            if (format == PassbookExportFormat.PDF) "PDF statement export failed" else "CSV export failed",
                        csvExportFeedback =
                            if (format == PassbookExportFormat.PDF) {
                                PassbookCsvExportFeedback.PdfFailed
                            } else {
                                PassbookCsvExportFeedback.Failed
                            },
                    )
                }
            }
        }
    }

    private fun writeExportStream(
        format: PassbookExportFormat,
        scope: PassbookCsvExportScope,
        snapshot: PassbookUiState,
        transactions: List<FinancialTransaction>,
        outputStream: OutputStream,
    ): Int =
        when (format) {
            PassbookExportFormat.CSV ->
                PassbookCsvExporter.writeTransactionsToStream(
                    transactions = transactions,
                    outputStream = outputStream,
                    categoryOverrides = snapshot.categoryOverrides,
                    categoryKeyOverrides = snapshot.effectiveCategoryKeyOverrides,
                    manualCashCategories = snapshot.manualCashCategories,
                    merchantCategoryRules = snapshot.merchantCategoryRules,
                    customCategories = snapshot.customCategories,
                    refundLinks = snapshot.refundLinks,
                    annotations = snapshot.transactionAnnotations,
                    merchantPatternRules = snapshot.merchantPatternRules,
                    exactMerchantRuleActions = snapshot.exactMerchantRuleActions,
                )
            PassbookExportFormat.PDF ->
                PassbookPdfStatementExporter.writeStatementToStream(
                    transactions = transactions,
                    outputStream = outputStream,
                    options =
                        PassbookPdfStatementOptions(
                            periodLabel = resolveExportPeriodLabel(snapshot),
                            scope = scope,
                            categoryOverrides = snapshot.categoryOverrides,
                            categoryKeyOverrides = snapshot.effectiveCategoryKeyOverrides,
                            manualCashCategories = snapshot.manualCashCategories,
                            merchantCategoryRules = snapshot.merchantCategoryRules,
                            merchantPatternRules = snapshot.merchantPatternRules,
                            exactMerchantRuleActions = snapshot.exactMerchantRuleActions,
                            customCategories = snapshot.customCategories,
                            refundLinks = snapshot.refundLinks,
                            annotations = snapshot.transactionAnnotations,
                            excludedIncomeSmsIds = resolveExcludedIncomeSmsIds(snapshot),
                        ),
                )
        }

    private fun applyExportCompletionState(
        exportedCount: Int?,
        scope: PassbookCsvExportScope,
        format: PassbookExportFormat,
    ) {
        when (exportedCount) {
            EXPORT_ABORTED_LOCKED -> {
                _uiState.update { it.copy(isExportingCsv = false, activeExportFormat = null) }
            }
            EXPORT_EMPTY_SELECTION -> {
                _uiState.update {
                    it.copy(
                        isExportingCsv = false,
                        activeExportFormat = null,
                        csvExportFeedbackMessage = "No settled transactions match the selected export scope.",
                        csvExportFeedback = PassbookCsvExportFeedback.EmptySelection,
                    )
                }
            }
            null -> {
                _uiState.update {
                    it.copy(
                        isExportingCsv = false,
                        activeExportFormat = null,
                        csvExportFeedbackMessage =
                            if (format == PassbookExportFormat.PDF) {
                                "Could not open PDF statement file"
                            } else {
                                "Could not open CSV export file"
                            },
                        csvExportFeedback =
                            if (format == PassbookExportFormat.PDF) {
                                PassbookCsvExportFeedback.PdfOpenFileError
                            } else {
                                PassbookCsvExportFeedback.OpenFileError
                            },
                    )
                }
            }
            else -> {
                _uiState.update {
                    it.copy(
                        isExportingCsv = false,
                        activeExportFormat = null,
                        csvExportFeedbackMessage =
                            if (format == PassbookExportFormat.PDF) {
                                "Exported $exportedCount settled entries to unencrypted PDF statement (${scope.label})."
                            } else {
                                "Exported $exportedCount settled entries to unencrypted CSV (${scope.label})."
                            },
                        csvExportFeedback = PassbookCsvExportFeedback.Success(exportedCount, scope, format),
                    )
                }
            }
        }
    }

    fun applyTransactionOverride(
        transactionId: String,
        newState: FinancialTransactionState,
        newMerchantName: String?,
    ) {
        if (isFinanceMutationBlocked()) return
        val existingAmountOverride = _uiState.value.userOverrides[transactionId]?.overriddenAmountPaise
        applyTransactionOverride(
            transactionId = transactionId,
            newState = newState,
            newMerchantName = newMerchantName,
            overriddenAmountPaise = existingAmountOverride,
        )
    }

    fun applyTransactionOverride(
        transactionId: String,
        newState: FinancialTransactionState,
        newMerchantName: String?,
        overriddenAmountPaise: Long?,
    ) {
        if (isFinanceMutationBlocked()) return
        if (isManualCashTransactionId(transactionId)) {
            applyManualCashOverride(transactionId, newState, newMerchantName)
            return
        }
        viewModelScope.launch(defaultDispatcher) {
            if (isFinanceMutationBlocked()) return@launch
            applySmsTransactionOverride(transactionId, newState, newMerchantName, overriddenAmountPaise)
        }
    }

    private fun applyManualCashOverride(
        transactionId: String,
        newState: FinancialTransactionState,
        newMerchantName: String?,
    ) {
        if (isFinanceMutationBlocked()) return
        val existing =
            localMetadataStore.manualCashExpenses.value.firstOrNull { it.id == transactionId }
                ?: return
        val trimmedMerchant = newMerchantName?.trim()?.takeIf { it.isNotEmpty() } ?: existing.merchantName
        upsertManualCashExpense(
            existing.copy(
                merchantName = trimmedMerchant,
                state = newState,
            ),
        )
    }

    private suspend fun applySmsTransactionOverride(
        transactionId: String,
        newState: FinancialTransactionState,
        newMerchantName: String?,
        overriddenAmountPaise: Long?,
    ) {
        if (isFinanceMutationBlocked()) return
        val current = _uiState.value
        val now = current.referenceTimeMillis
        val normalizedAmountOverride = overriddenAmountPaise?.takeIf { it > 0L }
        val nextOverrides =
            current.userOverrides + (
                transactionId to
                    UserTransactionOverride(
                        transactionId = transactionId,
                        overriddenState = newState,
                        overriddenMerchantName = newMerchantName?.trim()?.takeIf { it.isNotEmpty() },
                        updatedAtEpochMillis = now,
                        overriddenAmountPaise = normalizedAmountOverride,
                    )
            )
        val repo = repository
        val validSnapshot = latestPersistedSnapshot?.takeIf { it.transactions.isNotEmpty() || current.summary.allTransactions.isEmpty() }
        val overrideResult =
            computeOverriddenSummary(
                repo = repo,
                engine = engine,
                ioDispatcher = ioDispatcher,
                snapshot = validSnapshot,
                current = current,
                transactionId = transactionId,
                nextOverrides = nextOverrides,
                now = now,
                monthLabelOverride = timeConfigFlow.value.monthLabelOverride,
            )
        if (isFinanceMutationBlocked()) return
        val nextBaseSummary = overrideResult.summary
        if (repo != null) {
            latestPersistedSnapshot =
                buildOverriddenPersistedSnapshot(
                    nextBaseSummary = nextBaseSummary,
                    nextOverrides = nextOverrides,
                    validSnapshot = validSnapshot,
                )
        }
        publishBaseSummaryWithLocalAdjustments(
            baseSummary = nextBaseSummary,
            referenceTimeMillis = current.referenceTimeMillis,
            monthLabelOverride = timeConfigFlow.value.monthLabelOverride,
            overrides = nextOverrides,
        )
        persistSmsOverrideIfNeeded(
            repo = repo,
            transactionId = transactionId,
            newState = newState,
            newMerchantName = newMerchantName,
            overriddenAmountPaise = normalizedAmountOverride,
            now = now,
            overrideResult = overrideResult,
            nextBaseSummary = nextBaseSummary,
        )
    }

    private fun buildOverriddenPersistedSnapshot(
        nextBaseSummary: MonthlyPassbookSummary,
        nextOverrides: Map<String, UserTransactionOverride>,
        validSnapshot: PersistedLedgerSnapshot?,
    ): PersistedLedgerSnapshot =
        PersistedLedgerSnapshot(
            transactions = nextBaseSummary.allTransactions,
            accounts = nextBaseSummary.accounts,
            reminders = nextBaseSummary.syncedReminders,
            overrides = nextOverrides,
            recurringCadenceHistory = validSnapshot?.recurringCadenceHistory.orEmpty(),
            activeCycleTransactions = validSnapshot?.activeCycleTransactions,
            activeCycleReferenceTimeMillis = validSnapshot?.activeCycleReferenceTimeMillis,
            forecastTransactions = validSnapshot?.forecastTransactions,
            forecastRecurringCadenceHistory = validSnapshot?.forecastRecurringCadenceHistory,
        )

    @Suppress("LongParameterList")
    private suspend fun persistSmsOverrideIfNeeded(
        repo: OfflinePassbookRepository?,
        transactionId: String,
        newState: FinancialTransactionState,
        newMerchantName: String?,
        overriddenAmountPaise: Long?,
        now: Long,
        overrideResult: OverriddenSummaryResult,
        nextBaseSummary: MonthlyPassbookSummary,
    ) {
        if (repo == null || isFinanceMutationBlocked()) return
        withContext(ioDispatcher) {
            if (isFinanceMutationBlocked()) return@withContext
            repo.saveUserOverride(
                transactionId = transactionId,
                newState = newState,
                newMerchantName = newMerchantName,
                nowMillis = now,
                overriddenAmountPaise = overriddenAmountPaise,
            )
            if (nextBaseSummary.allTransactions.isNotEmpty()) {
                persistOverrideDelta(
                    repo = repo,
                    previous = overrideResult.previousSnapshot,
                    nextSummary = nextBaseSummary,
                    nowMillis = now,
                )
            }
        }
    }

    private fun observeCustomSmsParserRules() {
        val ruleRepo = customSmsParserRuleRepository ?: return
        viewModelScope.launch {
            ruleRepo.observeAllRules().collect { rules ->
                engine.setCustomSmsRules(rules.filter { it.enabled })
                _uiState.update { current ->
                    current.copy(customSmsParserRules = rules)
                }
            }
        }
    }

    fun refreshCustomSmsDiagnostics() {
        if (_uiState.value.isFinanceLocked) return
        customSmsDiagnosticsJob?.cancel()
        customSmsDiagnosticsJob =
            viewModelScope.launch {
                _uiState.update { it.copy(isLoadingCustomSmsDiagnostics = true) }
                val repo = repository
                val isPreSortedDescending = repo != null
                val messages =
                    withContext(ioDispatcher) {
                        repo?.getRecentMessagesSnapshot(PassbookLedgerEngine.DEFAULT_UNCAPTURED_SCAN_WINDOW)
                            ?: _uiState.value.messages
                    }
                val (groups, recentSms) =
                    withContext(defaultDispatcher) {
                        val uncaptured =
                            engine.findUncapturedSenderGroups(
                                messages = messages,
                                isPreSortedDescending = isPreSortedDescending,
                            )
                        val recent =
                            if (isPreSortedDescending) {
                                messages.take(MAX_RECENT_LOCAL_SMS_FOR_TESTER)
                            } else {
                                messages
                                    .sortedByDescending { it.timestampEpochMillis }
                                    .take(MAX_RECENT_LOCAL_SMS_FOR_TESTER)
                            }
                        uncaptured to recent
                    }
                if (!_uiState.value.isFinanceLocked) {
                    _uiState.update { current ->
                        current.copy(
                            uncapturedSenderGroups = groups,
                            recentLocalSmsForTester = recentSms,
                            isLoadingCustomSmsDiagnostics = false,
                        )
                    }
                }
            }
    }

    suspend fun diagnoseSms(
        sender: String,
        body: String,
        overrideRules: List<CustomSmsParserRule>? = null,
    ): SmsExtractionDiagnostic {
        val isLocked = _uiState.value.isFinanceLocked
        val now = System.currentTimeMillis()
        return withContext(defaultDispatcher) {
            if (isLocked) {
                engine.diagnoseSms(
                    sms = PassbookSmsRecord(smsId = "tester_locked", senderAddress = "", body = "", timestampEpochMillis = now),
                    overrideCustomRules = emptyList(),
                )
            } else {
                engine.diagnoseSms(
                    sms =
                        PassbookSmsRecord(
                            smsId = "tester_preview",
                            senderAddress = sender,
                            body = body,
                            timestampEpochMillis = now,
                        ),
                    overrideCustomRules = overrideRules,
                )
            }
        }
    }

    fun saveCustomSmsParserRule(
        rule: CustomSmsParserRule,
        onResult: (CustomSmsParserRuleSaveResult) -> Unit = {},
    ) {
        if (isFinanceMutationBlocked()) return
        val ruleRepo = customSmsParserRuleRepository
        if (ruleRepo == null) {
            val sanitized = rule.sanitized()
            val error = sanitized.validate()
            if (error != null) {
                onResult(CustomSmsParserRuleSaveResult.Invalid(error))
                return
            }
            val existing = _uiState.value.customSmsParserRules
            val updated = existing.filterNot { it.ruleId == sanitized.ruleId } + sanitized
            engine.setCustomSmsRules(updated.filter { it.enabled })
            _uiState.update { it.copy(customSmsParserRules = updated) }
            refreshCustomSmsDiagnostics()
            onResult(CustomSmsParserRuleSaveResult.Saved(sanitized))
            return
        }
        viewModelScope.launch {
            if (isFinanceMutationBlocked()) return@launch
            val result =
                withContext(ioDispatcher) {
                    if (isFinanceMutationBlocked()) return@withContext null
                    ruleRepo.saveRule(rule)
                } ?: return@launch
            if (result is CustomSmsParserRuleSaveResult.Saved) {
                refreshCustomSmsDiagnostics()
            }
            onResult(result)
        }
    }

    fun toggleCustomSmsParserRule(
        ruleId: String,
        enabled: Boolean,
    ) {
        if (isFinanceMutationBlocked()) return
        val ruleRepo = customSmsParserRuleRepository
        if (ruleRepo == null) {
            val updated =
                _uiState.value.customSmsParserRules.map { rule ->
                    if (rule.ruleId == ruleId) rule.copy(enabled = enabled) else rule
                }
            engine.setCustomSmsRules(updated.filter { it.enabled })
            _uiState.update { it.copy(customSmsParserRules = updated) }
            refreshCustomSmsDiagnostics()
            return
        }
        viewModelScope.launch {
            if (isFinanceMutationBlocked()) return@launch
            withContext(ioDispatcher) {
                if (isFinanceMutationBlocked()) return@withContext
                ruleRepo.setRuleEnabled(ruleId = ruleId, enabled = enabled)
            }
            refreshCustomSmsDiagnostics()
        }
    }

    fun deleteCustomSmsParserRule(ruleId: String) {
        if (isFinanceMutationBlocked()) return
        val ruleRepo = customSmsParserRuleRepository
        if (ruleRepo == null) {
            val updated = _uiState.value.customSmsParserRules.filterNot { it.ruleId == ruleId }
            engine.setCustomSmsRules(updated.filter { it.enabled })
            _uiState.update { it.copy(customSmsParserRules = updated) }
            refreshCustomSmsDiagnostics()
            return
        }
        viewModelScope.launch {
            if (isFinanceMutationBlocked()) return@launch
            withContext(ioDispatcher) {
                if (isFinanceMutationBlocked()) return@withContext
                ruleRepo.deleteRule(ruleId)
            }
            refreshCustomSmsDiagnostics()
        }
    }

    companion object {
        const val LOAD_ERROR_MESSAGE = "Could not load passbook transactions. Tap Retry to try again."
        const val DEFAULT_LEDGER_DEBOUNCE_MILLIS: Long = 50L
        private const val MAX_RECENT_LOCAL_SMS_FOR_TESTER: Int = 30
        private const val MONTH_TREND_LOOKBACK_OFFSET: Long =
            (PassbookSpendTrendComparison.MAX_TREND_MONTHS - 1).toLong()
        internal const val RECURRING_CADENCE_LOOKBACK_MONTHS: Long = 25L
        internal const val CREDIT_CARD_CYCLE_LOOKBACK_MONTHS: Long = 2L
        private const val EXPORT_ABORTED_LOCKED: Int = -1
        private const val EXPORT_EMPTY_SELECTION: Int = -2
        internal const val FULL_SETTLED_EXPORT_CACHE_TTL_NANOS: Long = 120_000_000_000L
    }
}

private fun mergeWindowTransactionsAndMandates(
    windowTransactions: List<FinancialTransaction>,
    activeMandates: List<FinancialTransaction>,
): List<FinancialTransaction> {
    if (activeMandates.isEmpty()) return windowTransactions
    val seenIds = HashSet<String>(windowTransactions.size + activeMandates.size)
    for (txn in windowTransactions) {
        seenIds.add(txn.id)
    }
    val extraMandates = activeMandates.filter { it.id !in seenIds }
    if (extraMandates.isEmpty()) return windowTransactions
    val sortedExtras =
        if (extraMandates.size <= 1) {
            extraMandates
        } else {
            extraMandates.sortedByDescending { it.occurredAtEpochMillis }
        }
    return mergeDescendingByTimestamp(windowTransactions, sortedExtras)
}

private data class PersistedLedgerSnapshot(
    val transactions: List<FinancialTransaction>,
    val accounts: List<FinancialAccountRef>,
    val reminders: List<SmartReminderItem>,
    val overrides: Map<String, UserTransactionOverride>,
    val recurringCadenceHistory: List<RecurringCadenceDebitProjection> = emptyList(),
    val activeCycleTransactions: List<FinancialTransaction>? = null,
    val activeCycleReferenceTimeMillis: Long? = null,
    val forecastTransactions: List<FinancialTransaction>? = null,
    val forecastRecurringCadenceHistory: List<RecurringCadenceDebitProjection>? = null,
)

private data class OverriddenSummaryResult(
    val summary: MonthlyPassbookSummary,
    val previousSnapshot: PersistedLedgerSnapshot?,
)

private suspend fun persistOverrideDelta(
    repo: OfflinePassbookRepository,
    previous: PersistedLedgerSnapshot?,
    nextSummary: MonthlyPassbookSummary,
    nowMillis: Long,
) {
    val persistableTransactions =
        nextSummary.allTransactions.filterNot { txn ->
            isManualCashTransaction(txn) || isImportedCsvTransactionId(txn.id)
        }
    if (previous == null) {
        if (persistableTransactions.isEmpty() && nextSummary.accounts.isEmpty() && nextSummary.syncedReminders.isEmpty()) {
            return
        }
        repo.persistDerivedLedgerOnly(
            summary = nextSummary.copy(allTransactions = persistableTransactions),
            nowMillis = nowMillis,
            clearExistingDerived = true,
        )
        return
    }
    val prevTxnsById = previous.transactions.associateBy { it.id }
    val prevAccountsById = previous.accounts.associateBy { it.accountId }
    val prevRemindersById = previous.reminders.associateBy { it.reminderId }
    val nextReminderIds = nextSummary.syncedReminders.mapTo(HashSet()) { it.reminderId }

    val changedTransactions =
        persistableTransactions.filter { txn -> prevTxnsById[txn.id] != txn }
    // Never overwrite persisted credit card cycle spend from an override computed over a UI window;
    // cycle spend is derived live from persisted transactions and user overrides.
    val accountsPreservingPersistedCycleSpend =
        nextSummary.accounts.map { account ->
            val prev = prevAccountsById[account.accountId]
            if (prev != null && account.accountKind.isCreditCard) {
                account.copy(
                    cycleTotalSpendPaise = prev.cycleTotalSpendPaise,
                    cycleUpiSpendPaise = prev.cycleUpiSpendPaise,
                )
            } else {
                account
            }
        }
    val changedAccounts =
        accountsPreservingPersistedCycleSpend.filter { account -> prevAccountsById[account.accountId] != account }
    val changedReminders =
        nextSummary.syncedReminders.filter { reminder -> prevRemindersById[reminder.reminderId] != reminder }
    val removedReminderIds =
        previous.reminders.mapNotNull { reminder ->
            reminder.reminderId.takeIf { it !in nextReminderIds }
        }
    val hasDelta =
        listOf(changedTransactions, changedAccounts, changedReminders, removedReminderIds)
            .any { it.isNotEmpty() }
    if (!hasDelta) {
        return
    }
    repo.persistDerivedLedgerDelta(
        accounts = changedAccounts,
        transactions = changedTransactions,
        reminders = changedReminders,
        deletedReminderIds = removedReminderIds,
        nowMillis = nowMillis,
        pruneHiddenSuppressed = false,
    )
}

@Suppress("LongParameterList")
private suspend fun computeOverriddenSummary(
    repo: OfflinePassbookRepository?,
    engine: PassbookLedgerEngine,
    ioDispatcher: CoroutineDispatcher,
    snapshot: PersistedLedgerSnapshot?,
    current: PassbookUiState,
    transactionId: String,
    nextOverrides: Map<String, UserTransactionOverride>,
    now: Long,
    monthLabelOverride: String?,
): OverriddenSummaryResult {
    if (repo == null) {
        return OverriddenSummaryResult(
            summary =
                engine.processCorpus(
                    messages = current.messages,
                    userOverrides = nextOverrides,
                    referenceTimeEpochMillis = now,
                    monthLabelOverride = monthLabelOverride,
                    persistedAccounts = current.summary.accounts,
                ),
            previousSnapshot = null,
        )
    }
    val sourceTransactions =
        loadOverrideSourceTransactions(repo, ioDispatcher, snapshot, current, transactionId)
    val transactionsForSummary =
        attachRestoredBankTransferCounterparts(repo, engine, ioDispatcher, sourceTransactions, nextOverrides)
    val sourceAccounts = snapshot?.accounts?.takeIf { it.isNotEmpty() } ?: current.summary.accounts
    val sourceReminders = snapshot?.reminders?.takeIf { it.isNotEmpty() } ?: current.summary.syncedReminders
    val activeCycleTransactionsForSummary =
        snapshot?.activeCycleTransactions?.let { existingCycleTxns ->
            val overriddenTxn =
                transactionsForSummary.firstOrNull {
                    it.id == transactionId && it.accountKind.isCreditCard && it.isInr
                }
            if (overriddenTxn != null && existingCycleTxns.none { it.id == overriddenTxn.id }) {
                existingCycleTxns + overriddenTxn
            } else {
                existingCycleTxns
            }
        }
    val summary =
        engine.buildSummaryFromPersistedRows(
            transactions = transactionsForSummary,
            accounts = sourceAccounts,
            reminders = sourceReminders,
            userOverrides = nextOverrides,
            referenceTimeEpochMillis = now,
            monthLabelOverride = monthLabelOverride,
            activeCycleTransactions = activeCycleTransactionsForSummary,
            activeCycleReferenceTimeEpochMillis = snapshot?.activeCycleReferenceTimeMillis ?: now,
        )
    return OverriddenSummaryResult(
        summary = summary,
        previousSnapshot =
            PersistedLedgerSnapshot(
                transactions = sourceTransactions,
                accounts = sourceAccounts,
                reminders = sourceReminders,
                overrides = current.userOverrides,
                recurringCadenceHistory = snapshot?.recurringCadenceHistory.orEmpty(),
                activeCycleTransactions = snapshot?.activeCycleTransactions,
                activeCycleReferenceTimeMillis = snapshot?.activeCycleReferenceTimeMillis,
                forecastTransactions = snapshot?.forecastTransactions,
                forecastRecurringCadenceHistory = snapshot?.forecastRecurringCadenceHistory,
            ),
    )
}

private suspend fun loadOverrideSourceTransactions(
    repo: OfflinePassbookRepository,
    ioDispatcher: CoroutineDispatcher,
    snapshot: PersistedLedgerSnapshot?,
    current: PassbookUiState,
    transactionId: String,
): List<FinancialTransaction> {
    val baseTransactions =
        snapshot?.transactions?.takeIf { it.isNotEmpty() }
            ?: current.summary.allTransactions
                .filterNot { txn -> isManualCashTransaction(txn) || isImportedCsvTransactionId(txn.id) }
                .takeIf { it.isNotEmpty() }
            ?: withContext(ioDispatcher) { repo.getTransactionsSnapshot() }
    if (isImportedCsvTransactionId(transactionId) || baseTransactions.any { it.id == transactionId }) {
        return baseTransactions
    }
    val outOfWindowTxn = withContext(ioDispatcher) { repo.getTransactionById(transactionId) }
    return if (outOfWindowTxn != null) {
        mergeDescendingByTimestamp(baseTransactions, listOf(outOfWindowTxn))
    } else {
        baseTransactions
    }
}

private suspend fun attachRestoredBankTransferCounterparts(
    repo: OfflinePassbookRepository,
    engine: PassbookLedgerEngine,
    ioDispatcher: CoroutineDispatcher,
    sourceTransactions: List<FinancialTransaction>,
    nextOverrides: Map<String, UserTransactionOverride>,
): List<FinancialTransaction> {
    val unlinkingDebitByPairedSmsId =
        collectUnlinkingDebitByPairedSmsId(engine, sourceTransactions, nextOverrides)
    if (unlinkingDebitByPairedSmsId.isEmpty()) return sourceTransactions

    val eligibleMessages =
        withContext(ioDispatcher) {
            repo.getFinancialEligibleMessagesByIds(unlinkingDebitByPairedSmsId.keys)
        }
    if (eligibleMessages.isEmpty()) return sourceTransactions

    val extracted =
        engine
            .extractDeltaCandidates(newMessages = eligibleMessages, alreadyGated = true)
            .extractedTransactions
    val restoredCounterparts =
        extracted
            .mapNotNull { credit -> buildPairedCreditCounterpart(credit, unlinkingDebitByPairedSmsId) }
            .sortedByDescending { it.occurredAtEpochMillis }
    return if (restoredCounterparts.isEmpty()) {
        sourceTransactions
    } else {
        mergeDescendingByTimestamp(sourceTransactions, restoredCounterparts)
    }
}

private fun collectUnlinkingDebitByPairedSmsId(
    engine: PassbookLedgerEngine,
    sourceTransactions: List<FinancialTransaction>,
    nextOverrides: Map<String, UserTransactionOverride>,
): Map<String, FinancialTransaction> {
    val existingSourceSmsIds = sourceTransactions.mapTo(HashSet(sourceTransactions.size)) { it.sourceSmsId }
    val result = LinkedHashMap<String, FinancialTransaction>()
    for (row in sourceTransactions) {
        val override = nextOverrides[row.id] ?: continue
        val newState = override.overriddenState ?: row.state
        val pairedSmsId = row.pairedSourceSmsId ?: continue
        if (engine.shouldUnlinkBankSelfTransfer(row, newState) && pairedSmsId !in existingSourceSmsIds) {
            result[pairedSmsId] = row
        }
    }
    return result
}

private fun buildPairedCreditCounterpart(
    credit: FinancialTransaction,
    unlinkingDebitByPairedSmsId: Map<String, FinancialTransaction>,
): FinancialTransaction? {
    val debitRow = unlinkingDebitByPairedSmsId[credit.sourceSmsId] ?: return null
    if (credit.accountKind != AccountKind.BANK_ACCOUNT || credit.direction != TransactionDirection.CREDIT) {
        return null
    }
    return credit.copy(
        state = FinancialTransactionState.INTERNAL_TRANSFER,
        direction = TransactionDirection.CREDIT,
        pairedSourceSmsId = debitRow.sourceSmsId,
        counterpartyAccountId = debitRow.accountId,
        counterpartyLast4 = debitRow.last4,
    )
}

private fun resolveEffectiveAdjustmentMonthLabel(
    monthLabelOverride: String?,
    normalizedStartDay: Int,
    hasAnySummaryContent: Boolean,
    referenceTimeMillis: Long,
): String? =
    monthLabelOverride?.takeIf { it.isNotBlank() }
        ?: if (normalizedStartDay > SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY && hasAnySummaryContent) {
            val activeCycleYm = SmsDateFormatter.financialCycleYearMonthOf(referenceTimeMillis, normalizedStartDay)
            PassbookDateFormatters.formatMonthYear(
                SmsDateFormatter.financialCycleEpochBounds(activeCycleYm, normalizedStartDay).first,
            )
        } else {
            monthLabelOverride
        }

@Suppress("LongParameterList", "LongMethod")
internal fun applyLocalAdjustmentsToSummary(
    baseSummary: MonthlyPassbookSummary,
    manualExpenses: List<ManualCashExpense>,
    hiddenAccountIds: Set<String>,
    referenceTimeMillis: Long,
    monthLabelOverride: String?,
    financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
    cashWalletOpeningBalance: CashWalletOpeningBalance? = null,
    excludedIncomeSmsIds: Set<String> = emptySet(),
    linkedRefundCreditIds: Set<String> = emptySet(),
    annotations: Map<String, TransactionAnnotation> = emptyMap(),
    offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
): Pair<MonthlyPassbookSummary, List<FinancialAccountRef>> {
    val normalizedStartDay = SmsDateFormatter.normalizeFinancialMonthStartDay(financialMonthStartDay)
    val hasBaseSummaryContent = baseSummary.allTransactions.isNotEmpty() || baseSummary.monthLabel.isNotBlank()
    val hasAnySummaryContent =
        hasBaseSummaryContent || manualExpenses.isNotEmpty() || cashWalletOpeningBalance != null
    val effectiveMonthLabelOverride =
        resolveEffectiveAdjustmentMonthLabel(
            monthLabelOverride = monthLabelOverride,
            normalizedStartDay = normalizedStartDay,
            hasAnySummaryContent = hasAnySummaryContent,
            referenceTimeMillis = referenceTimeMillis,
        )
    val labeledBaseSummary =
        if (
            effectiveMonthLabelOverride != null &&
            effectiveMonthLabelOverride != baseSummary.monthLabel &&
            hasBaseSummaryContent
        ) {
            baseSummary.copy(monthLabel = effectiveMonthLabelOverride)
        } else {
            baseSummary
        }
    val mergedSummary =
        mergeManualCashIntoSummary(
            baseSummary = labeledBaseSummary,
            manualExpenses = manualExpenses,
            referenceTimeMillis = referenceTimeMillis,
            monthLabelOverride = effectiveMonthLabelOverride,
            financialMonthStartDay = normalizedStartDay,
            cashWalletOpeningBalance = cashWalletOpeningBalance,
            annotations = annotations,
            offlineFxRates = offlineFxRates,
        )
    val (filteredSummary, hiddenAccounts) =
        if (hiddenAccountIds.isEmpty()) {
            mergedSummary to emptyList()
        } else {
            excludeHiddenAccountsFromSummary(
                baseSummary = mergedSummary,
                hiddenAccountIds = hiddenAccountIds,
                referenceTimeMillis = referenceTimeMillis,
                monthLabelOverride = effectiveMonthLabelOverride,
                financialMonthStartDay = normalizedStartDay,
                annotations = annotations,
                offlineFxRates = offlineFxRates,
            )
        }
    val hydratedSummary =
        enrichMonthlyIncomeTotals(
            summary = filteredSummary,
            referenceTimeMillis = referenceTimeMillis,
            monthLabelOverride = effectiveMonthLabelOverride,
            financialMonthStartDay = normalizedStartDay,
            exclusions =
                MonthlyIncomeExclusions(
                    excludedIncomeSmsIds = excludedIncomeSmsIds,
                    linkedRefundCreditIds = linkedRefundCreditIds,
                ),
            annotations = annotations,
            offlineFxRates = offlineFxRates,
        )
    return hydratedSummary to hiddenAccounts
}

private fun projectBilledInrOverrideAnnotations(annotations: Map<String, TransactionAnnotation>): Map<String, TransactionAnnotation> {
    if (annotations.isEmpty()) return emptyMap()
    val projected = LinkedHashMap<String, TransactionAnnotation>()
    for ((transactionId, annotation) in annotations) {
        val overridePaise = annotation.billedInrOverridePaise
        if (overridePaise != null && overridePaise > 0L) {
            projected[transactionId] =
                TransactionAnnotation(
                    transactionId = transactionId,
                    billedInrOverridePaise = overridePaise,
                )
        }
    }
    return projected
}

private data class MonthlyIncomeExclusions(
    val excludedIncomeSmsIds: Set<String> = emptySet(),
    val linkedRefundCreditIds: Set<String> = emptySet(),
)

private fun extractExcludedIncomeSmsIds(messages: List<PassbookSmsRecord>): Set<String> =
    if (messages.isEmpty()) {
        emptySet()
    } else {
        messages
            .asSequence()
            .filter { isRefundOrReversalSmsBody(it.body) }
            .mapTo(HashSet()) { it.smsId }
    }

@Suppress("LongParameterList")
private fun enrichMonthlyIncomeTotals(
    summary: MonthlyPassbookSummary,
    referenceTimeMillis: Long,
    monthLabelOverride: String?,
    financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
    exclusions: MonthlyIncomeExclusions = MonthlyIncomeExclusions(),
    annotations: Map<String, TransactionAnnotation> = emptyMap(),
    offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
): MonthlyPassbookSummary {
    if (summary.settledActivity.isEmpty()) {
        val expectedNet = summary.totalIncomePaise - summary.netSpendPaise
        return if (summary.netCashflowPaise == expectedNet) {
            summary
        } else {
            summary.copy(netCashflowPaise = expectedNet)
        }
    }
    val (monthStart, monthEnd) =
        resolveIncomeCycleBounds(summary, referenceTimeMillis, monthLabelOverride, financialMonthStartDay)
    var totalIncome = 0L
    var incomeCount = 0
    for (txn in summary.settledActivity) {
        if (txn.occurredAtEpochMillis !in monthStart until monthEnd ||
            !countsTowardPassbookIncome(txn, exclusions.excludedIncomeSmsIds, exclusions.linkedRefundCreditIds)
        ) {
            continue
        }
        val resolvedInrPaise =
            PassbookOfflineFxResolver.resolveInrPaise(
                transaction = txn,
                annotation = annotations[txn.id],
                offlineFxRates = offlineFxRates,
            ) ?: continue
        totalIncome += resolvedInrPaise
        incomeCount += 1
    }
    val netCashflow = totalIncome - summary.netSpendPaise
    return if (summary.totalIncomePaise == totalIncome &&
        summary.settledIncomeCount == incomeCount &&
        summary.netCashflowPaise == netCashflow
    ) {
        summary
    } else {
        summary.copy(
            totalIncomePaise = totalIncome,
            settledIncomeCount = incomeCount,
            netCashflowPaise = netCashflow,
        )
    }
}

private fun resolveIncomeCycleBounds(
    summary: MonthlyPassbookSummary,
    referenceTimeMillis: Long,
    monthLabelOverride: String?,
    financialMonthStartDay: Int,
): Pair<Long, Long> {
    val effectiveMonthLabel =
        monthLabelOverride?.takeIf { it.isNotBlank() }
            ?: summary.monthLabel.takeIf { it.isNotBlank() }
            ?: PassbookDateFormatters.formatMonthYear(referenceTimeMillis)
    val targetYearMonth =
        PassbookDateFormatters.parseMonthYearOrNull(effectiveMonthLabel)
            ?: SmsDateFormatter.financialCycleYearMonthOf(referenceTimeMillis, financialMonthStartDay)
    return SmsDateFormatter.financialCycleEpochBounds(targetYearMonth, financialMonthStartDay)
}

@Suppress("LongParameterList")
private fun excludeHiddenAccountsFromSummary(
    baseSummary: MonthlyPassbookSummary,
    hiddenAccountIds: Set<String>,
    referenceTimeMillis: Long,
    monthLabelOverride: String?,
    financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
    annotations: Map<String, TransactionAnnotation> = emptyMap(),
    offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
): Pair<MonthlyPassbookSummary, List<FinancialAccountRef>> {
    val (hiddenAccounts, visibleAccounts) =
        baseSummary.accounts.partition { it.accountId in hiddenAccountIds }
    val visibleAll = baseSummary.allTransactions.filterNot { it.accountId in hiddenAccountIds }
    val visibleSettled = baseSummary.settledActivity.filterNot { it.accountId in hiddenAccountIds }
    val visibleMandates = baseSummary.mandateRegistrations.filterNot { it.accountId in hiddenAccountIds }
    val visibleOpenUpcoming = baseSummary.openUpcomingMandates.filterNot { it.accountId in hiddenAccountIds }
    val visibleExpired = baseSummary.expiredMandates.filterNot { it.accountId in hiddenAccountIds }

    val effectiveMonthLabel =
        monthLabelOverride?.takeIf { it.isNotBlank() }
            ?: baseSummary.monthLabel.takeIf { it.isNotBlank() }
            ?: PassbookDateFormatters.formatMonthYear(referenceTimeMillis)
    val targetYearMonth =
        PassbookDateFormatters.parseMonthYearOrNull(effectiveMonthLabel)
            ?: SmsDateFormatter.financialCycleYearMonthOf(referenceTimeMillis, financialMonthStartDay)
    val (monthStart, monthEnd) = SmsDateFormatter.financialCycleEpochBounds(targetYearMonth, financialMonthStartDay)

    val totals =
        aggregateVisibleMonthTotals(
            visibleSettled = visibleSettled,
            visibleMandates = visibleMandates,
            monthStart = monthStart,
            monthEnd = monthEnd,
            annotations = annotations,
            offlineFxRates = offlineFxRates,
        )
    val filteredSummary =
        baseSummary.copy(
            accounts = visibleAccounts,
            allTransactions = visibleAll,
            settledActivity = visibleSettled,
            mandateRegistrations = visibleMandates,
            openUpcomingMandates = visibleOpenUpcoming,
            expiredMandates = visibleExpired,
            netSpendPaise = totals.netSpendPaise,
            settledExpenseCount = totals.settledExpenseCount,
            excludedInternalTransferPaise = totals.excludedTransferPaise,
            excludedMandateCapPaise = totals.excludedMandateCapPaise,
            spendChartBuckets = totals.buckets,
            foreignCurrencySpendByCode = totals.foreignCurrencySpendByCode,
        )
    return filteredSummary to hiddenAccounts
}

private data class VisibleMonthTotals(
    val netSpendPaise: Long,
    val settledExpenseCount: Int,
    val excludedTransferPaise: Long,
    val excludedMandateCapPaise: Long,
    val buckets: List<SpendBreakdownBucket>,
    val foreignCurrencySpendByCode: Map<String, Long>,
)

private fun sortForeignCurrencySpend(raw: Map<String, Long>): Map<String, Long> {
    if (raw.isEmpty()) return emptyMap()
    val sorted = LinkedHashMap<String, Long>(raw.size)
    raw.entries
        .filter { it.value > 0L }
        .sortedBy { it.key }
        .forEach { (code, amount) -> sorted[code] = amount }
    return sorted
}

private fun computeUnmodifiedMonthPeriodTotals(
    key: PassbookDerivedCache.PeriodTotalsKey,
    summary: MonthlyPassbookSummary,
    bounds: Pair<Long, Long>?,
    excludedIncomeSmsIds: Set<String>,
    linkedRefundCreditIds: Set<String>,
): PassbookDerivedCache.PeriodTotalsResult {
    var computedIncome = 0L
    var computedIncomeCount = 0
    var hasSettledCreditInPeriod = false
    val fallbackForeignSpend = LinkedHashMap<String, Long>()
    for (txn in summary.settledActivity) {
        if (bounds != null && txn.occurredAtEpochMillis !in bounds.first until bounds.second) continue
        if (!txn.isInr) {
            accumulateRawForeignSpend(txn, fallbackForeignSpend)
            continue
        }
        if (txn.direction == TransactionDirection.CREDIT) {
            hasSettledCreditInPeriod = true
        }
        if (countsTowardPassbookIncome(txn, excludedIncomeSmsIds, linkedRefundCreditIds)) {
            computedIncome += txn.amountPaise
            computedIncomeCount += 1
        }
    }
    val useComputedIncome = computedIncomeCount > 0 || hasSettledCreditInPeriod
    val totalIncome = if (useComputedIncome) computedIncome else summary.totalIncomePaise
    val settledIncomeCount = if (useComputedIncome) computedIncomeCount else summary.settledIncomeCount
    val foreignSpend =
        summary.foreignCurrencySpendByCode.ifEmpty { sortForeignCurrencySpend(fallbackForeignSpend) }
    return PassbookDerivedCache.PeriodTotalsResult(
        key = key,
        netSpendPaise = summary.netSpendPaise,
        settledExpenseCount = summary.settledExpenseCount,
        excludedInternalTransferPaise = summary.excludedInternalTransferPaise,
        excludedMandateCapPaise = summary.excludedMandateCapPaise,
        spendChartBuckets = summary.spendChartBuckets,
        totalIncomePaise = totalIncome,
        settledIncomeCount = settledIncomeCount,
        netCashflowPaise = totalIncome - summary.netSpendPaise,
        foreignCurrencySpendByCode = foreignSpend,
    )
}

private fun accumulateRawForeignSpend(
    txn: FinancialTransaction,
    target: MutableMap<String, Long>,
) {
    if (txn.countsTowardMonthlySpend) {
        target[txn.currencyCode] = (target[txn.currencyCode] ?: 0L) + txn.amountPaise
    }
}

private fun sumVisibleInrMandateCaps(
    visibleMandates: List<FinancialTransaction>,
    monthStart: Long,
    monthEnd: Long,
): Long {
    var excludedCaps = 0L
    for (mandate in visibleMandates) {
        if (mandate.isInr && mandate.occurredAtEpochMillis in monthStart until monthEnd) {
            excludedCaps += mandate.maxMandateCapPaise ?: mandate.amountPaise
        }
    }
    return excludedCaps
}

@Suppress("LongParameterList")
private fun aggregateVisibleMonthTotals(
    visibleSettled: List<FinancialTransaction>,
    visibleMandates: List<FinancialTransaction>,
    monthStart: Long,
    monthEnd: Long,
    annotations: Map<String, TransactionAnnotation> = emptyMap(),
    offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
): VisibleMonthTotals {
    var netSpend = 0L
    var expenseCount = 0
    var excludedTransfers = 0L
    var autoPayPaise = 0L
    var ruPayPaise = 0L
    var directPaise = 0L
    var manualCashPaise = 0L
    val foreignSpend = LinkedHashMap<String, Long>()
    for (txn in visibleSettled) {
        if (txn.occurredAtEpochMillis !in monthStart until monthEnd) continue
        val resolvedInrPaise =
            PassbookOfflineFxResolver.resolveInrPaise(
                transaction = txn,
                annotation = annotations[txn.id],
                offlineFxRates = offlineFxRates,
            )
        if (resolvedInrPaise == null) {
            accumulateRawForeignSpend(txn, foreignSpend)
            continue
        }
        if (txn.state == FinancialTransactionState.INTERNAL_TRANSFER) {
            excludedTransfers += resolvedInrPaise
        } else if (txn.countsTowardMonthlySpend) {
            netSpend += resolvedInrPaise
            expenseCount += 1
            when {
                isManualCashTransaction(txn) -> manualCashPaise += resolvedInrPaise
                txn.isAutoPayMatched -> autoPayPaise += resolvedInrPaise
                txn.state == FinancialTransactionState.CREDIT_CARD_UPI_SPEND -> ruPayPaise += resolvedInrPaise
                else -> directPaise += resolvedInrPaise
            }
        }
    }
    val excludedCaps = sumVisibleInrMandateCaps(visibleMandates, monthStart, monthEnd)
    val buckets = buildPeriodSpendBuckets(netSpend, autoPayPaise, ruPayPaise, directPaise, manualCashPaise)
    return VisibleMonthTotals(
        netSpendPaise = netSpend,
        settledExpenseCount = expenseCount,
        excludedTransferPaise = excludedTransfers,
        excludedMandateCapPaise = excludedCaps,
        buckets = buckets,
        foreignCurrencySpendByCode = sortForeignCurrencySpend(foreignSpend),
    )
}

@Suppress("LongParameterList")
internal fun excludeMergedDuplicatesFromSummary(
    baseSummary: MonthlyPassbookSummary,
    mergedDroppedTransactionIds: Set<String>,
    referenceTimeMillis: Long,
    monthLabelOverride: String?,
    financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
    annotations: Map<String, TransactionAnnotation> = emptyMap(),
    offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
): MonthlyPassbookSummary {
    if (mergedDroppedTransactionIds.isEmpty()) return baseSummary
    val visibleSettled = baseSummary.settledActivity.filterNot { it.id in mergedDroppedTransactionIds }
    val visibleAll = baseSummary.allTransactions.filterNot { it.id in mergedDroppedTransactionIds }
    val visibleMandates = baseSummary.mandateRegistrations.filterNot { it.id in mergedDroppedTransactionIds }
    val visibleOpenUpcoming = baseSummary.openUpcomingMandates.filterNot { it.id in mergedDroppedTransactionIds }
    val visibleExpiredMandates = baseSummary.expiredMandates.filterNot { it.id in mergedDroppedTransactionIds }
    if (visibleSettled.size == baseSummary.settledActivity.size &&
        visibleAll.size == baseSummary.allTransactions.size
    ) {
        return baseSummary
    }
    val effectiveMonthLabel =
        monthLabelOverride?.takeIf { it.isNotBlank() } ?: baseSummary.monthLabel
    val targetYearMonth =
        PassbookDateFormatters.parseMonthYearOrNull(effectiveMonthLabel)
            ?: SmsDateFormatter.financialCycleYearMonthOf(referenceTimeMillis, financialMonthStartDay)
    val (monthStart, monthEnd) =
        SmsDateFormatter.financialCycleEpochBounds(targetYearMonth, financialMonthStartDay)
    val totals =
        aggregateVisibleMonthTotals(
            visibleSettled = visibleSettled,
            visibleMandates = visibleMandates,
            monthStart = monthStart,
            monthEnd = monthEnd,
            annotations = annotations,
            offlineFxRates = offlineFxRates,
        )
    var nextTotalIncome = 0L
    var nextIncomeCount = 0
    for (txn in visibleSettled) {
        if (txn.occurredAtEpochMillis !in monthStart until monthEnd || !txn.countsTowardMonthlyIncome) continue
        val resolvedInrPaise =
            PassbookOfflineFxResolver.resolveInrPaise(
                transaction = txn,
                annotation = annotations[txn.id],
                offlineFxRates = offlineFxRates,
            ) ?: continue
        nextTotalIncome += resolvedInrPaise
        nextIncomeCount += 1
    }
    return baseSummary.copy(
        netSpendPaise = totals.netSpendPaise,
        settledExpenseCount = totals.settledExpenseCount,
        excludedInternalTransferPaise = totals.excludedTransferPaise,
        excludedMandateCapPaise = totals.excludedMandateCapPaise,
        openUpcomingMandates = visibleOpenUpcoming,
        expiredMandates = visibleExpiredMandates,
        mandateRegistrations = visibleMandates,
        settledActivity = visibleSettled,
        allTransactions = visibleAll,
        spendChartBuckets = totals.buckets,
        totalIncomePaise = nextTotalIncome,
        settledIncomeCount = nextIncomeCount,
        netCashflowPaise = nextTotalIncome - totals.netSpendPaise,
        foreignCurrencySpendByCode = totals.foreignCurrencySpendByCode,
    )
}

internal fun computeCashWalletRunningBalancePaise(
    openingBalance: CashWalletOpeningBalance?,
    manualExpenses: List<ManualCashExpense>,
    annotations: Map<String, TransactionAnnotation> = emptyMap(),
    offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
): Long? =
    calculateCashWalletRunningBalancePaise(
        openingBalance = openingBalance,
        manualEntries = manualExpenses,
        annotations = annotations,
        offlineFxRates = offlineFxRates,
    )

private fun synthesizeCashWalletAccountRef(
    openingBalance: CashWalletOpeningBalance?,
    manualExpenses: List<ManualCashExpense>,
    referenceTimeMillis: Long,
    annotations: Map<String, TransactionAnnotation> = emptyMap(),
    offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
): FinancialAccountRef {
    val runningBalancePaise =
        computeCashWalletRunningBalancePaise(
            openingBalance = openingBalance,
            manualExpenses = manualExpenses,
            annotations = annotations,
            offlineFxRates = offlineFxRates,
        )
    val latestTimestampMillis =
        maxOf(
            manualExpenses.maxOfOrNull { it.occurredAtEpochMillis } ?: 0L,
            openingBalance?.updatedAtEpochMillis ?: 0L,
        ).takeIf { it > 0L } ?: referenceTimeMillis
    return FinancialAccountRef(
        accountId = MANUAL_CASH_ACCOUNT_ID,
        institution = MANUAL_CASH_INSTITUTION,
        displayName = MANUAL_CASH_DISPLAY_NAME,
        accountKind = AccountKind.WALLET,
        last4 = MANUAL_CASH_LAST4,
        reportedBalancePaise = runningBalancePaise,
        availableCreditLimitPaise = null,
        lastSmsTimestampMillis = latestTimestampMillis,
        lastSmsId = "",
    )
}

private fun resolveManualCashEffectiveMonthLabel(
    baseSummary: MonthlyPassbookSummary,
    manualExpenses: List<ManualCashExpense>,
    referenceTimeMillis: Long,
    monthLabelOverride: String?,
    financialMonthStartDay: Int,
): String =
    monthLabelOverride?.takeIf { it.isNotBlank() }
        ?: baseSummary.monthLabel.takeIf { it.isNotBlank() }
        ?: PassbookDateFormatters.formatMonthYear(
            SmsDateFormatter
                .financialCycleEpochBounds(
                    SmsDateFormatter.financialCycleYearMonthOf(
                        manualExpenses.maxOfOrNull { it.occurredAtEpochMillis } ?: referenceTimeMillis,
                        financialMonthStartDay,
                    ),
                    financialMonthStartDay,
                ).first,
        )

@Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod")
internal fun mergeManualCashIntoSummary(
    baseSummary: MonthlyPassbookSummary,
    manualExpenses: List<ManualCashExpense>,
    referenceTimeMillis: Long,
    monthLabelOverride: String?,
    financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
    cashWalletOpeningBalance: CashWalletOpeningBalance? = null,
    annotations: Map<String, TransactionAnnotation> = emptyMap(),
    offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
): MonthlyPassbookSummary {
    if (manualExpenses.isEmpty() && cashWalletOpeningBalance == null) return baseSummary
    val cashWalletAccount =
        synthesizeCashWalletAccountRef(
            openingBalance = cashWalletOpeningBalance,
            manualExpenses = manualExpenses,
            referenceTimeMillis = referenceTimeMillis,
            annotations = annotations,
            offlineFxRates = offlineFxRates,
        )
    val mergedAccounts =
        baseSummary.accounts.filterNot { it.accountId == MANUAL_CASH_ACCOUNT_ID } + cashWalletAccount
    if (manualExpenses.isEmpty()) {
        return baseSummary.copy(accounts = mergedAccounts)
    }
    val manualTxns = manualExpenses.map { it.toFinancialTransaction() }
    val effectiveMonthLabel =
        resolveManualCashEffectiveMonthLabel(
            baseSummary = baseSummary,
            manualExpenses = manualExpenses,
            referenceTimeMillis = referenceTimeMillis,
            monthLabelOverride = monthLabelOverride,
            financialMonthStartDay = financialMonthStartDay,
        )
    val targetYearMonth =
        PassbookDateFormatters.parseMonthYearOrNull(effectiveMonthLabel)
            ?: SmsDateFormatter.financialCycleYearMonthOf(referenceTimeMillis, financialMonthStartDay)
    val (monthStartInclusive, nextMonthStartExclusive) =
        SmsDateFormatter.financialCycleEpochBounds(targetYearMonth, financialMonthStartDay)

    var inMonthManualSpendPaise = 0L
    var inMonthManualCount = 0
    var inMonthManualIncomePaise = 0L
    var inMonthManualIncomeCount = 0
    var inMonthManualTransferPaise = 0L
    var inMonthManualMandateCapPaise = 0L
    val foreignSpendAccumulator = LinkedHashMap(baseSummary.foreignCurrencySpendByCode)
    for (txn in manualTxns) {
        val inMonth = txn.occurredAtEpochMillis in monthStartInclusive until nextMonthStartExclusive
        if (!inMonth) continue
        val resolvedInrPaise =
            if (txn.isInr) {
                txn.amountPaise
            } else {
                PassbookOfflineFxResolver.resolveInrPaise(
                    transaction = txn,
                    annotation = annotations[txn.id],
                    offlineFxRates = offlineFxRates,
                )
            }
        if (resolvedInrPaise == null) {
            accumulateRawForeignSpend(txn, foreignSpendAccumulator)
            continue
        }
        when {
            txn.countsTowardMonthlySpend -> {
                inMonthManualSpendPaise += resolvedInrPaise
                inMonthManualCount += 1
            }
            txn.countsTowardMonthlyIncome -> {
                inMonthManualIncomePaise += resolvedInrPaise
                inMonthManualIncomeCount += 1
            }
            txn.state == FinancialTransactionState.INTERNAL_TRANSFER -> {
                inMonthManualTransferPaise += resolvedInrPaise
            }
            txn.state == FinancialTransactionState.MANDATE_REGISTRATION -> {
                inMonthManualMandateCapPaise += txn.maxMandateCapPaise ?: resolvedInrPaise
            }
        }
    }
    val nextNetSpendPaise = baseSummary.netSpendPaise + inMonthManualSpendPaise
    val nextSettledExpenseCount = baseSummary.settledExpenseCount + inMonthManualCount
    val nextTotalIncomePaise = baseSummary.totalIncomePaise + inMonthManualIncomePaise
    val nextSettledIncomeCount = baseSummary.settledIncomeCount + inMonthManualIncomeCount
    val nextNetCashflowPaise = nextTotalIncomePaise - nextNetSpendPaise
    val sortedManualTxns = ensureDescendingByTimestamp(manualTxns)
    val mergedAll = mergeDescendingByTimestamp(baseSummary.allTransactions, sortedManualTxns)
    val mergedSettled = mergeDescendingByTimestamp(baseSummary.settledActivity, sortedManualTxns)
    val updatedBuckets =
        buildMergedSpendBuckets(
            baseBuckets = baseSummary.spendChartBuckets,
            inMonthManualSpendPaise = inMonthManualSpendPaise,
            nextNetSpendPaise = nextNetSpendPaise,
        )
    return baseSummary.copy(
        monthLabel = effectiveMonthLabel,
        netSpendPaise = nextNetSpendPaise,
        settledExpenseCount = nextSettledExpenseCount,
        excludedInternalTransferPaise = baseSummary.excludedInternalTransferPaise + inMonthManualTransferPaise,
        excludedMandateCapPaise = baseSummary.excludedMandateCapPaise + inMonthManualMandateCapPaise,
        accounts = mergedAccounts,
        settledActivity = mergedSettled,
        allTransactions = mergedAll,
        spendChartBuckets = updatedBuckets,
        totalIncomePaise = nextTotalIncomePaise,
        settledIncomeCount = nextSettledIncomeCount,
        netCashflowPaise = nextNetCashflowPaise,
        foreignCurrencySpendByCode = sortForeignCurrencySpend(foreignSpendAccumulator),
    )
}

private fun ensureDescendingByTimestamp(txns: List<FinancialTransaction>): List<FinancialTransaction> {
    if (txns.size <= 1) return txns
    for (i in 1 until txns.size) {
        if (txns[i - 1].occurredAtEpochMillis < txns[i].occurredAtEpochMillis) {
            return txns.sortedByDescending { it.occurredAtEpochMillis }
        }
    }
    return txns
}

internal fun mergeDescendingByTimestamp(
    baseList: List<FinancialTransaction>,
    sortedAdditions: List<FinancialTransaction>,
): List<FinancialTransaction> {
    if (sortedAdditions.isEmpty()) return baseList
    if (baseList.isEmpty()) return sortedAdditions
    val sortedBase = ensureDescendingByTimestamp(baseList)
    val merged = ArrayList<FinancialTransaction>(sortedBase.size + sortedAdditions.size)
    var i = 0
    var j = 0
    while (i < sortedBase.size && j < sortedAdditions.size) {
        if (sortedBase[i].occurredAtEpochMillis >= sortedAdditions[j].occurredAtEpochMillis) {
            merged.add(sortedBase[i++])
        } else {
            merged.add(sortedAdditions[j++])
        }
    }
    while (i < sortedBase.size) merged.add(sortedBase[i++])
    while (j < sortedAdditions.size) merged.add(sortedAdditions[j++])
    return merged
}

private fun buildMergedSpendBuckets(
    baseBuckets: List<SpendBreakdownBucket>,
    inMonthManualSpendPaise: Long,
    nextNetSpendPaise: Long,
): List<SpendBreakdownBucket> {
    if (nextNetSpendPaise <= 0L) return emptyList()
    val rescaled =
        baseBuckets
            .filter { it.key != "manual_cash" && it.amountPaise > 0L }
            .map { bucket ->
                bucket.copy(shareFraction = bucket.amountPaise.toFloat() / nextNetSpendPaise.toFloat())
            }
    return if (inMonthManualSpendPaise > 0L) {
        rescaled +
            SpendBreakdownBucket(
                key = "manual_cash",
                label = "Cash",
                amountPaise = inMonthManualSpendPaise,
                shareFraction = inMonthManualSpendPaise.toFloat() / nextNetSpendPaise.toFloat(),
            )
    } else {
        rescaled
    }
}

internal fun mergeSynthesizedImportedAccounts(
    existingAccounts: List<FinancialAccountRef>,
    importedTransactions: List<FinancialTransaction>,
): List<FinancialAccountRef> {
    if (importedTransactions.isEmpty()) return existingAccounts
    val existingIds = existingAccounts.mapTo(HashSet()) { it.accountId }
    val synthesized = LinkedHashMap<String, FinancialAccountRef>()
    for (txn in importedTransactions) {
        if (txn.accountId in existingIds || txn.accountId in synthesized) continue
        val displayLabel =
            if (txn.last4 == "0000") {
                txn.institution
            } else {
                "${txn.institution} ··${txn.last4}"
            }
        synthesized[txn.accountId] =
            FinancialAccountRef(
                accountId = txn.accountId,
                institution = txn.institution,
                displayName = displayLabel,
                accountKind = txn.accountKind,
                last4 = txn.last4,
                reportedBalancePaise = null,
                availableCreditLimitPaise = null,
                lastSmsTimestampMillis = txn.occurredAtEpochMillis,
                lastSmsId = "",
            )
    }
    return if (synthesized.isEmpty()) existingAccounts else existingAccounts + synthesized.values
}

@Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod")
internal fun mergeImportedCsvIntoSummary(
    baseSummary: MonthlyPassbookSummary,
    importedTransactions: List<FinancialTransaction>,
    hiddenAccountIds: Set<String>,
    referenceTimeMillis: Long,
    monthLabelOverride: String?,
    financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
    annotations: Map<String, TransactionAnnotation> = emptyMap(),
    offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
): MonthlyPassbookSummary {
    val visibleImported = importedTransactions.filter { it.accountId !in hiddenAccountIds }
    if (visibleImported.isEmpty()) return baseSummary
    val mergedAccounts = mergeSynthesizedImportedAccounts(baseSummary.accounts, visibleImported)
    val effectiveMonthLabel =
        monthLabelOverride?.takeIf { it.isNotBlank() }
            ?: baseSummary.monthLabel.takeIf { it.isNotBlank() }
            ?: PassbookDateFormatters.formatMonthYear(
                SmsDateFormatter
                    .financialCycleEpochBounds(
                        SmsDateFormatter.financialCycleYearMonthOf(
                            visibleImported.maxOfOrNull { it.occurredAtEpochMillis } ?: referenceTimeMillis,
                            financialMonthStartDay,
                        ),
                        financialMonthStartDay,
                    ).first,
            )
    val targetYearMonth =
        PassbookDateFormatters.parseMonthYearOrNull(effectiveMonthLabel)
            ?: SmsDateFormatter.financialCycleYearMonthOf(referenceTimeMillis, financialMonthStartDay)
    val (monthStartInclusive, nextMonthStartExclusive) =
        SmsDateFormatter.financialCycleEpochBounds(targetYearMonth, financialMonthStartDay)

    var inMonthSpendPaise = 0L
    var inMonthExpenseCount = 0
    var inMonthIncomePaise = 0L
    var inMonthIncomeCount = 0
    var inMonthTransferPaise = 0L
    var inMonthAutoPayPaise = 0L
    var inMonthRuPayPaise = 0L
    var inMonthDirectPaise = 0L
    var inMonthManualCashPaise = 0L
    val foreignSpendAccumulator = LinkedHashMap(baseSummary.foreignCurrencySpendByCode)
    for (txn in visibleImported) {
        if (txn.occurredAtEpochMillis !in monthStartInclusive until nextMonthStartExclusive) continue
        val resolvedInrPaise =
            PassbookOfflineFxResolver.resolveInrPaise(
                transaction = txn,
                annotation = annotations[txn.id],
                offlineFxRates = offlineFxRates,
            )
        if (resolvedInrPaise == null) {
            accumulateRawForeignSpend(txn, foreignSpendAccumulator)
            continue
        }
        when {
            txn.countsTowardMonthlySpend -> {
                inMonthSpendPaise += resolvedInrPaise
                inMonthExpenseCount += 1
                when {
                    isManualCashTransaction(txn) -> inMonthManualCashPaise += resolvedInrPaise
                    txn.isAutoPayMatched -> inMonthAutoPayPaise += resolvedInrPaise
                    txn.state == FinancialTransactionState.CREDIT_CARD_UPI_SPEND -> inMonthRuPayPaise += resolvedInrPaise
                    else -> inMonthDirectPaise += resolvedInrPaise
                }
            }
            txn.countsTowardMonthlyIncome -> {
                inMonthIncomePaise += resolvedInrPaise
                inMonthIncomeCount += 1
            }
            txn.state == FinancialTransactionState.INTERNAL_TRANSFER -> {
                inMonthTransferPaise += resolvedInrPaise
            }
        }
    }
    val nextNetSpendPaise = baseSummary.netSpendPaise + inMonthSpendPaise
    val nextTotalIncomePaise = baseSummary.totalIncomePaise + inMonthIncomePaise
    val updatedBuckets =
        if (inMonthSpendPaise > 0L) {
            mergeImportedSpendBuckets(
                baseBuckets = baseSummary.spendChartBuckets,
                addedAutoPayPaise = inMonthAutoPayPaise,
                addedRuPayPaise = inMonthRuPayPaise,
                addedDirectPaise = inMonthDirectPaise,
                addedManualCashPaise = inMonthManualCashPaise,
                nextNetSpendPaise = nextNetSpendPaise,
            )
        } else {
            baseSummary.spendChartBuckets
        }
    val sortedImported = ensureDescendingByTimestamp(visibleImported)
    return baseSummary.copy(
        monthLabel = effectiveMonthLabel,
        netSpendPaise = nextNetSpendPaise,
        settledExpenseCount = baseSummary.settledExpenseCount + inMonthExpenseCount,
        excludedInternalTransferPaise = baseSummary.excludedInternalTransferPaise + inMonthTransferPaise,
        accounts = mergedAccounts,
        settledActivity = mergeDescendingByTimestamp(baseSummary.settledActivity, sortedImported),
        allTransactions = mergeDescendingByTimestamp(baseSummary.allTransactions, sortedImported),
        spendChartBuckets = updatedBuckets,
        totalIncomePaise = nextTotalIncomePaise,
        settledIncomeCount = baseSummary.settledIncomeCount + inMonthIncomeCount,
        netCashflowPaise = nextTotalIncomePaise - nextNetSpendPaise,
        foreignCurrencySpendByCode = sortForeignCurrencySpend(foreignSpendAccumulator),
    )
}

@Suppress("LongParameterList")
private fun mergeImportedSpendBuckets(
    baseBuckets: List<SpendBreakdownBucket>,
    addedAutoPayPaise: Long,
    addedRuPayPaise: Long,
    addedDirectPaise: Long,
    addedManualCashPaise: Long,
    nextNetSpendPaise: Long,
): List<SpendBreakdownBucket> {
    if (nextNetSpendPaise <= 0L) return emptyList()
    var autoPay = addedAutoPayPaise
    var ruPay = addedRuPayPaise
    var direct = addedDirectPaise
    var manualCash = addedManualCashPaise
    val extraBuckets = ArrayList<SpendBreakdownBucket>()
    for (bucket in baseBuckets) {
        if (bucket.amountPaise <= 0L) continue
        when (bucket.key) {
            "autopay_settled" -> autoPay += bucket.amountPaise
            "rupay_credit_upi" -> ruPay += bucket.amountPaise
            "direct_spend" -> direct += bucket.amountPaise
            "manual_cash" -> manualCash += bucket.amountPaise
            else -> extraBuckets.add(bucket)
        }
    }
    val standardBuckets = buildPeriodSpendBuckets(nextNetSpendPaise, autoPay, ruPay, direct, manualCash)
    if (extraBuckets.isEmpty()) return standardBuckets
    val total = nextNetSpendPaise.toFloat()
    return standardBuckets + extraBuckets.map { it.copy(shareFraction = it.amountPaise.toFloat() / total) }
}

private const val MAX_SESSION_MERGE_UNDO_STACK: Int = 20

internal fun resolveMergedDuplicateEntries(
    mergedLinks: List<PassbookDuplicateMergeLink>,
    baseTransactions: List<FinancialTransaction>,
    inMemoryImportedTransactions: List<FinancialTransaction>,
    visibleTransactions: List<FinancialTransaction>,
): List<PassbookMergedDuplicateEntry> {
    if (mergedLinks.isEmpty()) return emptyList()
    val byId = LinkedHashMap<String, FinancialTransaction>(baseTransactions.size + visibleTransactions.size)
    baseTransactions.forEach { byId[it.id] = it }
    inMemoryImportedTransactions.forEach { byId[it.id] = it }
    visibleTransactions.forEach { byId[it.id] = it }
    return mergedLinks
        .sortedByDescending { it.mergedAtEpochMillis }
        .map { link ->
            PassbookMergedDuplicateEntry(
                link = link,
                keptTransaction = byId[link.keptTransactionId],
                droppedTransaction = byId[link.droppedTransactionId],
            )
        }
}
