package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import java.time.YearMonth
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Aggregated spend for a single expense category within the active Passbook period,
 * computed independently of whether category budgets are configured.
 */
data class PassbookCategorySpendBreakdownItem(
    val category: PassbookExpenseCategory,
    val amountPaise: Long,
    val shareFraction: Float,
    val sharePercent: Int,
    val transactionCount: Int,
    val categoryKey: PassbookCategoryKey = PassbookCategoryKey.of(category),
    val categoryLabel: String = category.label,
)

/**
 * Aggregated spend for a top merchant within the active Passbook period.
 */
data class PassbookTopMerchantSpendItem(
    val merchantKey: String,
    val merchantDisplayName: String,
    val amountPaise: Long,
    val shareFraction: Float,
    val sharePercent: Int,
    val transactionCount: Int,
)

/**
 * Monthly spend total for a single calendar month in the multi-period spend trend chart.
 */
data class PassbookMonthlySpendTrendPoint(
    val yearMonth: YearMonth,
    val monthLabel: String,
    val spendPaise: Long,
    val transactionCount: Int,
    val isSelectedMonth: Boolean,
)

/**
 * Multi-period spend trend summary including up to [MAX_TREND_MONTHS] monthly bars and
 * month-over-month comparison against the immediately preceding month in the window.
 */
data class PassbookSpendTrendComparison(
    val points: List<PassbookMonthlySpendTrendPoint> = emptyList(),
    val currentMonthSpendPaise: Long = 0L,
    val previousMonthLabel: String? = null,
    val previousMonthSpendPaise: Long? = null,
    val deltaPaise: Long? = null,
    val deltaPercent: Int? = null,
) {
    val maxSpendPaise: Long
        get() = points.maxOfOrNull { it.spendPaise } ?: 0L

    val hasMultiPeriodData: Boolean
        get() = points.size >= 2

    companion object {
        const val MAX_TREND_MONTHS: Int = 6
        const val MAX_ANNUAL_TREND_MONTHS: Int = 12
    }
}

/**
 * Monthly income, spend, and signed net cashflow for a single calendar month.
 */
data class PassbookMonthlyCashflowPoint(
    val yearMonth: YearMonth,
    val monthLabel: String,
    val incomePaise: Long,
    val spendPaise: Long,
    val netCashflowPaise: Long,
    val incomeCount: Int,
    val spendCount: Int,
    val isSelectedMonth: Boolean,
)

/**
 * Multi-month cashflow trend comparing settled monthly credits (income), effective debits (spend),
 * and signed net cashflow (`income - spend`).
 */
data class PassbookCashflowTrendSummary(
    val points: List<PassbookMonthlyCashflowPoint> = emptyList(),
    val totalIncomePaise: Long = 0L,
    val totalSpendPaise: Long = 0L,
    val netCashflowPaise: Long = 0L,
) {
    val maxMonthlyFlowPaise: Long
        get() = points.maxOfOrNull { maxOf(it.incomePaise, it.spendPaise) } ?: 0L

    val isEmpty: Boolean
        get() = points.isEmpty()

    companion object {
        const val MAX_TREND_MONTHS: Int = 6
        const val MAX_ANNUAL_TREND_MONTHS: Int = 12
    }
}

enum class PassbookRecurringBillStatus {
    UPCOMING,
    PAID_THIS_MONTH,
}

/**
 * A single recurring monthly commitment (AutoPay mandate, subscription, utility bill, or
 * multi-month repeating merchant) surfaced in the Passbook analytics section.
 */
data class PassbookRecurringBillItem(
    val merchantKey: String,
    val merchantDisplayName: String,
    val amountPaise: Long,
    val category: PassbookExpenseCategory,
    val status: PassbookRecurringBillStatus,
    val dateEpochMillis: Long,
    val accountLast4: String,
    val occurrenceCount: Int = 1,
    val categoryKey: PassbookCategoryKey = PassbookCategoryKey.of(category),
    val categoryLabel: String = category.label,
)

/**
 * Aggregated monthly recurring bills summary derived purely from local Passbook ledger rows.
 */
data class PassbookRecurringBillsSummary(
    val items: List<PassbookRecurringBillItem> = emptyList(),
    val totalMonthlyPaise: Long = 0L,
    val upcomingCount: Int = 0,
    val paidCount: Int = 0,
) {
    val isEmpty: Boolean
        get() = items.isEmpty()

    companion object {
        const val DEFAULT_MAX_RECURRING_ITEMS: Int = 8
    }
}

/**
 * Pure deterministic analytics calculator for category spend breakdown, top merchants,
 * recurring monthly bills, and multi-period monthly spend trends computed directly from local
 * Passbook transactions.
 */
@Suppress("TooManyFunctions")
object PassbookAnalyticsCalculator {
    const val DEFAULT_MAX_TOP_MERCHANTS: Int = 5

    @Suppress("LongParameterList")
    fun computeCategoryBreakdownByKey(
        settledActivity: List<FinancialTransaction>,
        periodBounds: Pair<Long, Long>?,
        selectedAccountId: String?,
        categorizer: (FinancialTransaction) -> PassbookResolvedCategory,
        annotations: Map<String, TransactionAnnotation> = emptyMap(),
        refundTotalsByDebitId: Map<String, Long> = emptyMap(),
    ): List<PassbookCategorySpendBreakdownItem> {
        val amountsByKey = LinkedHashMap<PassbookCategoryKey, Long>()
        val countsByKey = LinkedHashMap<PassbookCategoryKey, Int>()
        val resolvedByKey = LinkedHashMap<PassbookCategoryKey, PassbookResolvedCategory>()
        var totalSpendPaise = 0L

        settledActivity.forEach { txn ->
            val effectiveSpend =
                resolveEffectivePeriodSpend(
                    txn = txn,
                    periodBounds = periodBounds,
                    selectedAccountId = selectedAccountId,
                    annotations = annotations,
                    refundTotalsByDebitId = refundTotalsByDebitId,
                )
            if (effectiveSpend <= 0L) return@forEach
            val resolved = categorizer(txn)
            amountsByKey[resolved.key] = (amountsByKey[resolved.key] ?: 0L) + effectiveSpend
            countsByKey[resolved.key] = (countsByKey[resolved.key] ?: 0) + 1
            resolvedByKey.putIfAbsent(resolved.key, resolved)
            totalSpendPaise += effectiveSpend
        }

        if (totalSpendPaise <= 0L) return emptyList()
        return amountsByKey.entries
            .asSequence()
            .filter { it.value > 0L }
            .map { (key, amount) ->
                val resolved = resolvedByKey.getValue(key)
                val fraction = (amount.toDouble() / totalSpendPaise.toDouble()).toFloat().coerceIn(0f, 1f)
                PassbookCategorySpendBreakdownItem(
                    category = resolved.builtIn ?: PassbookExpenseCategory.OTHER,
                    amountPaise = amount,
                    shareFraction = fraction,
                    sharePercent = (fraction * 100f).roundToInt(),
                    transactionCount = countsByKey[key] ?: 0,
                    categoryKey = resolved.key,
                    categoryLabel = resolved.label,
                )
            }.sortedWith(
                compareByDescending<PassbookCategorySpendBreakdownItem> { it.amountPaise }
                    .thenBy { it.categoryLabel },
            ).toList()
    }

    @Suppress("LongParameterList")
    fun computeTopMerchants(
        settledActivity: List<FinancialTransaction>,
        periodBounds: Pair<Long, Long>?,
        selectedAccountId: String?,
        maxMerchants: Int = DEFAULT_MAX_TOP_MERCHANTS,
        annotations: Map<String, TransactionAnnotation> = emptyMap(),
        refundTotalsByDebitId: Map<String, Long> = emptyMap(),
    ): List<PassbookTopMerchantSpendItem> {
        val amountsByKey = LinkedHashMap<String, Long>()
        val countsByKey = LinkedHashMap<String, Int>()
        val displayByKey = LinkedHashMap<String, String>()
        var totalSpendPaise = 0L

        settledActivity.forEach { txn ->
            val effectiveSpend =
                resolveEffectivePeriodSpend(
                    txn = txn,
                    periodBounds = periodBounds,
                    selectedAccountId = selectedAccountId,
                    annotations = annotations,
                    refundTotalsByDebitId = refundTotalsByDebitId,
                )
            if (effectiveSpend <= 0L) return@forEach
            val display =
                txn.merchantDisplayName
                    .trim()
                    .ifEmpty { txn.merchantRaw.trim() }
            val key = txn.merchantNormalized.trim().ifEmpty { display.lowercase(Locale.ROOT) }
            amountsByKey[key] = (amountsByKey[key] ?: 0L) + effectiveSpend
            countsByKey[key] = (countsByKey[key] ?: 0) + 1
            if (!displayByKey.containsKey(key)) {
                displayByKey[key] = display
            }
            totalSpendPaise += effectiveSpend
        }

        if (totalSpendPaise <= 0L) return emptyList()
        return amountsByKey.entries
            .asSequence()
            .filter { it.value > 0L }
            .map { (key, amount) ->
                val fraction = (amount.toDouble() / totalSpendPaise.toDouble()).toFloat().coerceIn(0f, 1f)
                PassbookTopMerchantSpendItem(
                    merchantKey = key,
                    merchantDisplayName = displayByKey[key].orEmpty(),
                    amountPaise = amount,
                    shareFraction = fraction,
                    sharePercent = (fraction * 100f).roundToInt(),
                    transactionCount = countsByKey[key] ?: 0,
                )
            }.sortedWith(
                compareByDescending<PassbookTopMerchantSpendItem> { it.amountPaise }
                    .thenBy { it.merchantDisplayName },
            ).take(maxMerchants.coerceAtLeast(1))
            .toList()
    }

    @Suppress("LongParameterList")
    fun computeSpendTrend(
        settledActivity: List<FinancialTransaction>,
        selectedYearMonth: YearMonth?,
        selectedAccountId: String?,
        maxMonths: Int = PassbookSpendTrendComparison.MAX_TREND_MONTHS,
        periodBounds: Pair<Long, Long>? = null,
        annotations: Map<String, TransactionAnnotation> = emptyMap(),
        refundTotalsByDebitId: Map<String, Long> = emptyMap(),
        financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
    ): PassbookSpendTrendComparison {
        val normalizedStartDay = SmsDateFormatter.normalizeFinancialMonthStartDay(financialMonthStartDay)
        val (totalsByMonth, countsByMonth) =
            aggregateMonthlySpend(
                settledActivity = settledActivity,
                selectedAccountId = selectedAccountId,
                periodBounds = periodBounds,
                annotations = annotations,
                refundTotalsByDebitId = refundTotalsByDebitId,
                financialMonthStartDay = normalizedStartDay,
            )
        if (totalsByMonth.isEmpty()) {
            return PassbookSpendTrendComparison()
        }

        val sortedMonths = totalsByMonth.keys.sorted()
        val anchorMonth = selectedYearMonth ?: sortedMonths.last()
        val windowMonths = resolveTrendWindowMonths(sortedMonths, selectedYearMonth, anchorMonth, maxMonths)

        val points =
            windowMonths.map { ym ->
                val monthStart = SmsDateFormatter.financialCycleEpochBounds(ym, normalizedStartDay).first
                PassbookMonthlySpendTrendPoint(
                    yearMonth = ym,
                    monthLabel = PassbookDateFormatters.formatMonthYear(monthStart),
                    spendPaise = totalsByMonth[ym] ?: 0L,
                    transactionCount = countsByMonth[ym] ?: 0,
                    isSelectedMonth = ym == anchorMonth,
                )
            }

        val currentPoint = points.lastOrNull { it.isSelectedMonth } ?: points.last()
        val currentIdx = points.indexOf(currentPoint)
        val previousPoint = if (currentIdx > 0) points[currentIdx - 1] else null
        val deltaPaise = previousPoint?.let { currentPoint.spendPaise - it.spendPaise }
        val deltaPercent = computeTrendDeltaPercent(previousPoint?.spendPaise, deltaPaise)

        return PassbookSpendTrendComparison(
            points = points,
            currentMonthSpendPaise = currentPoint.spendPaise,
            previousMonthLabel = previousPoint?.monthLabel,
            previousMonthSpendPaise = previousPoint?.spendPaise,
            deltaPaise = deltaPaise,
            deltaPercent = deltaPercent,
        )
    }

    private class CashflowMonthTotals(
        var incomePaise: Long = 0L,
        var incomeCount: Int = 0,
        var spendPaise: Long = 0L,
        var spendCount: Int = 0,
    )

    @Suppress("LongParameterList")
    private fun accumulateCashflowByMonth(
        settledActivity: List<FinancialTransaction>,
        selectedAccountId: String?,
        periodBounds: Pair<Long, Long>?,
        annotations: Map<String, TransactionAnnotation>,
        excludedIncomeSmsIds: Set<String>,
        refundTotalsByDebitId: Map<String, Long>,
        linkedRefundTransactionIds: Set<String>,
        financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
    ): LinkedHashMap<YearMonth, CashflowMonthTotals> {
        val totalsByMonth = LinkedHashMap<YearMonth, CashflowMonthTotals>()
        for (txn in settledActivity) {
            if (!txn.isInr) continue
            if (periodBounds != null && txn.occurredAtEpochMillis !in periodBounds.first until periodBounds.second) {
                continue
            }
            if (selectedAccountId != null && txn.accountId != selectedAccountId) continue
            val ym = SmsDateFormatter.financialCycleYearMonthOf(txn.occurredAtEpochMillis, financialMonthStartDay)
            if (countsTowardPassbookIncome(txn, excludedIncomeSmsIds, linkedRefundTransactionIds)) {
                val bucket = totalsByMonth.getOrPut(ym) { CashflowMonthTotals() }
                bucket.incomePaise += txn.amountPaise
                bucket.incomeCount += 1
                continue
            }
            val effectiveSpend = effectiveSpendPaise(txn, annotations[txn.id], refundTotalsByDebitId[txn.id] ?: 0L)
            if (effectiveSpend > 0L) {
                val bucket = totalsByMonth.getOrPut(ym) { CashflowMonthTotals() }
                bucket.spendPaise += effectiveSpend
                bucket.spendCount += 1
            }
        }
        return totalsByMonth
    }

    @Suppress("LongParameterList")
    fun computeCashflowTrend(
        settledActivity: List<FinancialTransaction>,
        selectedYearMonth: YearMonth?,
        selectedAccountId: String?,
        maxMonths: Int = PassbookCashflowTrendSummary.MAX_TREND_MONTHS,
        periodBounds: Pair<Long, Long>? = null,
        annotations: Map<String, TransactionAnnotation> = emptyMap(),
        excludedIncomeSmsIds: Set<String> = emptySet(),
        refundTotalsByDebitId: Map<String, Long> = emptyMap(),
        linkedRefundTransactionIds: Set<String> = emptySet(),
        financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
    ): PassbookCashflowTrendSummary {
        val normalizedStartDay = SmsDateFormatter.normalizeFinancialMonthStartDay(financialMonthStartDay)
        val totalsByMonth =
            accumulateCashflowByMonth(
                settledActivity = settledActivity,
                selectedAccountId = selectedAccountId,
                periodBounds = periodBounds,
                annotations = annotations,
                excludedIncomeSmsIds = excludedIncomeSmsIds,
                refundTotalsByDebitId = refundTotalsByDebitId,
                linkedRefundTransactionIds = linkedRefundTransactionIds,
                financialMonthStartDay = normalizedStartDay,
            )
        if (totalsByMonth.isEmpty()) return PassbookCashflowTrendSummary()

        val sortedMonths = totalsByMonth.keys.sorted()
        val anchorMonth = selectedYearMonth ?: sortedMonths.last()
        val windowMonths = resolveTrendWindowMonths(sortedMonths, selectedYearMonth, anchorMonth, maxMonths)

        var totalIncome = 0L
        var totalSpend = 0L
        val points =
            windowMonths.map { ym ->
                val monthStart = SmsDateFormatter.financialCycleEpochBounds(ym, normalizedStartDay).first
                val bucket = totalsByMonth[ym]
                val income = bucket?.incomePaise ?: 0L
                val spend = bucket?.spendPaise ?: 0L
                totalIncome += income
                totalSpend += spend
                PassbookMonthlyCashflowPoint(
                    yearMonth = ym,
                    monthLabel = PassbookDateFormatters.formatMonthYear(monthStart),
                    incomePaise = income,
                    spendPaise = spend,
                    netCashflowPaise = income - spend,
                    incomeCount = bucket?.incomeCount ?: 0,
                    spendCount = bucket?.spendCount ?: 0,
                    isSelectedMonth = ym == anchorMonth,
                )
            }
        return PassbookCashflowTrendSummary(
            points = points,
            totalIncomePaise = totalIncome,
            totalSpendPaise = totalSpend,
            netCashflowPaise = totalIncome - totalSpend,
        )
    }

    @Suppress("LongParameterList")
    fun computeRecurringBillsSummaryByKey(
        summary: MonthlyPassbookSummary,
        periodBounds: Pair<Long, Long>?,
        selectedAccountId: String?,
        categorizer: (FinancialTransaction) -> PassbookResolvedCategory,
        maxItems: Int = PassbookRecurringBillsSummary.DEFAULT_MAX_RECURRING_ITEMS,
        annotations: Map<String, TransactionAnnotation> = emptyMap(),
        refundTotalsByDebitId: Map<String, Long> = emptyMap(),
        financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
    ): PassbookRecurringBillsSummary {
        val monthsByMerchant =
            collectMerchantMonthSpread(
                settledActivity = summary.settledActivity,
                selectedAccountId = selectedAccountId,
                annotations = annotations,
                refundTotalsByDebitId = refundTotalsByDebitId,
                financialMonthStartDay = financialMonthStartDay,
            )
        val itemsByMerchant = LinkedHashMap<String, PassbookRecurringBillItem>()

        collectPaidRecurringBills(
            settledActivity = summary.settledActivity,
            periodBounds = periodBounds,
            selectedAccountId = selectedAccountId,
            monthsByMerchant = monthsByMerchant,
            categorizer = categorizer,
            annotations = annotations,
            refundTotalsByDebitId = refundTotalsByDebitId,
            sink = itemsByMerchant,
        )
        collectUpcomingRecurringMandates(
            openUpcomingMandates = summary.openUpcomingMandates,
            periodBounds = periodBounds,
            selectedAccountId = selectedAccountId,
            categorizer = categorizer,
            sink = itemsByMerchant,
        )

        if (itemsByMerchant.isEmpty()) return PassbookRecurringBillsSummary()

        val sorted =
            itemsByMerchant.values
                .sortedWith(
                    compareBy<PassbookRecurringBillItem> {
                        if (it.status == PassbookRecurringBillStatus.UPCOMING) 0 else 1
                    }.thenByDescending { it.amountPaise }
                        .thenBy { it.merchantDisplayName },
                ).take(maxItems.coerceAtLeast(1))

        val totalMonthly = itemsByMerchant.values.sumOf { it.amountPaise }
        val upcomingCount = itemsByMerchant.values.count { it.status == PassbookRecurringBillStatus.UPCOMING }
        val paidCount = itemsByMerchant.values.count { it.status == PassbookRecurringBillStatus.PAID_THIS_MONTH }
        return PassbookRecurringBillsSummary(
            items = sorted,
            totalMonthlyPaise = totalMonthly,
            upcomingCount = upcomingCount,
            paidCount = paidCount,
        )
    }

    private fun collectMerchantMonthSpread(
        settledActivity: List<FinancialTransaction>,
        selectedAccountId: String?,
        annotations: Map<String, TransactionAnnotation>,
        refundTotalsByDebitId: Map<String, Long>,
        financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
    ): Map<String, Set<YearMonth>> {
        val spread = LinkedHashMap<String, MutableSet<YearMonth>>()
        settledActivity.forEach { txn ->
            val spend =
                resolveEffectivePeriodSpend(
                    txn = txn,
                    periodBounds = null,
                    selectedAccountId = selectedAccountId,
                    annotations = annotations,
                    refundTotalsByDebitId = refundTotalsByDebitId,
                )
            if (spend <= 0L) {
                return@forEach
            }
            val key = resolveMerchantKey(txn)
            spread
                .getOrPut(key) { LinkedHashSet() }
                .add(SmsDateFormatter.financialCycleYearMonthOf(txn.occurredAtEpochMillis, financialMonthStartDay))
        }
        return spread
    }

    @Suppress("LongParameterList")
    private fun collectPaidRecurringBills(
        settledActivity: List<FinancialTransaction>,
        periodBounds: Pair<Long, Long>?,
        selectedAccountId: String?,
        monthsByMerchant: Map<String, Set<YearMonth>>,
        categorizer: (FinancialTransaction) -> PassbookResolvedCategory,
        annotations: Map<String, TransactionAnnotation>,
        refundTotalsByDebitId: Map<String, Long>,
        sink: MutableMap<String, PassbookRecurringBillItem>,
    ) {
        settledActivity.forEach { txn ->
            val effectiveSpend =
                resolveEffectivePeriodSpend(
                    txn = txn,
                    periodBounds = periodBounds,
                    selectedAccountId = selectedAccountId,
                    annotations = annotations,
                    refundTotalsByDebitId = refundTotalsByDebitId,
                )
            if (effectiveSpend <= 0L) return@forEach
            val resolved = categorizer(txn)
            val category = resolved.builtIn ?: PassbookExpenseCategory.OTHER
            val merchantKey = resolveMerchantKey(txn)
            val distinctMonths = monthsByMerchant[merchantKey]?.size ?: 1
            val isRecurring =
                txn.isAutoPayMatched ||
                    category == PassbookExpenseCategory.BILLS_AND_UTILITIES ||
                    category == PassbookExpenseCategory.SUBSCRIPTIONS ||
                    distinctMonths >= 2
            if (!isRecurring) return@forEach

            val existing = sink[merchantKey]
            val display = resolveMerchantDisplay(txn)
            sink[merchantKey] =
                if (existing == null) {
                    PassbookRecurringBillItem(
                        merchantKey = merchantKey,
                        merchantDisplayName = display,
                        amountPaise = effectiveSpend,
                        category = category,
                        status = PassbookRecurringBillStatus.PAID_THIS_MONTH,
                        dateEpochMillis = txn.occurredAtEpochMillis,
                        accountLast4 = txn.last4,
                        occurrenceCount = 1,
                        categoryKey = resolved.key,
                        categoryLabel = resolved.label,
                    )
                } else {
                    existing.copy(
                        amountPaise = existing.amountPaise + effectiveSpend,
                        dateEpochMillis = maxOf(existing.dateEpochMillis, txn.occurredAtEpochMillis),
                        occurrenceCount = existing.occurrenceCount + 1,
                    )
                }
        }
    }

    private fun collectUpcomingRecurringMandates(
        openUpcomingMandates: List<FinancialTransaction>,
        periodBounds: Pair<Long, Long>?,
        selectedAccountId: String?,
        categorizer: (FinancialTransaction) -> PassbookResolvedCategory,
        sink: MutableMap<String, PassbookRecurringBillItem>,
    ) {
        openUpcomingMandates.forEach { mandate ->
            if (!mandate.isInr) return@forEach
            if (mandate.mandateStatus != MandateLifecycleStatus.OPEN || mandate.amountPaise <= 0L) return@forEach
            val mandateTimestamp = mandate.scheduledDebitEpochMillis ?: mandate.occurredAtEpochMillis
            if (periodBounds != null && mandateTimestamp !in periodBounds.first until periodBounds.second) {
                return@forEach
            }
            if (selectedAccountId != null && mandate.accountId != selectedAccountId) return@forEach
            val merchantKey = resolveMerchantKey(mandate)
            if (sink.containsKey(merchantKey)) return@forEach
            val display = resolveMerchantDisplay(mandate)
            val resolved = categorizer(mandate)
            val category = resolved.builtIn ?: PassbookExpenseCategory.OTHER
            sink[merchantKey] =
                PassbookRecurringBillItem(
                    merchantKey = merchantKey,
                    merchantDisplayName = display,
                    amountPaise = mandate.amountPaise,
                    category = category,
                    status = PassbookRecurringBillStatus.UPCOMING,
                    dateEpochMillis = mandateTimestamp,
                    accountLast4 = mandate.last4,
                    occurrenceCount = 1,
                    categoryKey = resolved.key,
                    categoryLabel = resolved.label,
                )
        }
    }

    private fun resolveMerchantDisplay(txn: FinancialTransaction): String =
        txn.merchantDisplayName
            .trim()
            .ifEmpty { txn.merchantRaw.trim() }

    private fun resolveMerchantKey(txn: FinancialTransaction): String =
        txn.merchantNormalized.trim().ifEmpty { resolveMerchantDisplay(txn).lowercase(Locale.ROOT) }

    @Suppress("LongParameterList")
    private fun aggregateMonthlySpend(
        settledActivity: List<FinancialTransaction>,
        selectedAccountId: String?,
        periodBounds: Pair<Long, Long>? = null,
        annotations: Map<String, TransactionAnnotation> = emptyMap(),
        refundTotalsByDebitId: Map<String, Long> = emptyMap(),
        financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
    ): Pair<Map<YearMonth, Long>, Map<YearMonth, Int>> {
        val totalsByMonth = LinkedHashMap<YearMonth, Long>()
        val countsByMonth = LinkedHashMap<YearMonth, Int>()
        settledActivity.forEach { txn ->
            val effectiveSpend =
                resolveEffectivePeriodSpend(
                    txn = txn,
                    periodBounds = periodBounds,
                    selectedAccountId = selectedAccountId,
                    annotations = annotations,
                    refundTotalsByDebitId = refundTotalsByDebitId,
                )
            if (effectiveSpend <= 0L) return@forEach
            val ym = SmsDateFormatter.financialCycleYearMonthOf(txn.occurredAtEpochMillis, financialMonthStartDay)
            totalsByMonth[ym] = (totalsByMonth[ym] ?: 0L) + effectiveSpend
            countsByMonth[ym] = (countsByMonth[ym] ?: 0) + 1
        }
        return totalsByMonth to countsByMonth
    }

    private fun resolveTrendWindowMonths(
        sortedMonths: List<YearMonth>,
        selectedYearMonth: YearMonth?,
        anchorMonth: YearMonth,
        maxMonths: Int,
    ): List<YearMonth> {
        val limit = maxMonths.coerceAtLeast(1)
        val monthsUpToAnchor = sortedMonths.filter { !it.isAfter(anchorMonth) }.ifEmpty { sortedMonths }
        return if (selectedYearMonth != null && selectedYearMonth !in monthsUpToAnchor) {
            (monthsUpToAnchor + selectedYearMonth).sorted().takeLast(limit)
        } else {
            monthsUpToAnchor.takeLast(limit)
        }
    }

    private fun computeTrendDeltaPercent(
        previousSpendPaise: Long?,
        deltaPaise: Long?,
    ): Int? {
        if (previousSpendPaise == null || previousSpendPaise <= 0L || deltaPaise == null) return null
        val magnitude = ((abs(deltaPaise).toDouble() * 100.0) / previousSpendPaise.toDouble()).roundToInt()
        return if (deltaPaise < 0L) -magnitude else magnitude
    }

    private fun resolveEffectivePeriodSpend(
        txn: FinancialTransaction,
        periodBounds: Pair<Long, Long>?,
        selectedAccountId: String?,
        annotations: Map<String, TransactionAnnotation>,
        refundTotalsByDebitId: Map<String, Long> = emptyMap(),
    ): Long {
        if (!txn.isInr) return 0L
        if (periodBounds != null && txn.occurredAtEpochMillis !in periodBounds.first until periodBounds.second) {
            return 0L
        }
        if (selectedAccountId != null && txn.accountId != selectedAccountId) return 0L
        return effectiveSpendPaise(txn, annotations[txn.id], refundTotalsByDebitId[txn.id] ?: 0L)
    }
}
