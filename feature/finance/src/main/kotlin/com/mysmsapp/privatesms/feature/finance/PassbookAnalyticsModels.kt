package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.model.FinancialTransaction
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
    }
}

/**
 * Pure deterministic analytics calculator for category spend breakdown, top merchants,
 * and multi-period monthly spend trends computed directly from local Passbook transactions.
 */
object PassbookAnalyticsCalculator {
    const val DEFAULT_MAX_TOP_MERCHANTS: Int = 5

    fun computeCategoryBreakdown(
        settledActivity: List<FinancialTransaction>,
        monthBounds: Pair<Long, Long>?,
        selectedAccountId: String?,
        categorizer: (FinancialTransaction) -> PassbookExpenseCategory,
    ): List<PassbookCategorySpendBreakdownItem> {
        val amountsByCategory = LinkedHashMap<PassbookExpenseCategory, Long>()
        val countsByCategory = LinkedHashMap<PassbookExpenseCategory, Int>()
        var totalSpendPaise = 0L

        settledActivity.forEach { txn ->
            if (!matchesActivePeriodSpend(txn, monthBounds, selectedAccountId)) return@forEach
            val category = categorizer(txn)
            amountsByCategory[category] = (amountsByCategory[category] ?: 0L) + txn.amountPaise
            countsByCategory[category] = (countsByCategory[category] ?: 0) + 1
            totalSpendPaise += txn.amountPaise
        }

        if (totalSpendPaise <= 0L) return emptyList()
        return amountsByCategory.entries
            .asSequence()
            .filter { it.value > 0L }
            .map { (category, amount) ->
                val fraction = (amount.toDouble() / totalSpendPaise.toDouble()).toFloat().coerceIn(0f, 1f)
                PassbookCategorySpendBreakdownItem(
                    category = category,
                    amountPaise = amount,
                    shareFraction = fraction,
                    sharePercent = (fraction * 100f).roundToInt(),
                    transactionCount = countsByCategory[category] ?: 0,
                )
            }.sortedWith(
                compareByDescending<PassbookCategorySpendBreakdownItem> { it.amountPaise }
                    .thenBy { it.category.label },
            ).toList()
    }

    fun computeTopMerchants(
        settledActivity: List<FinancialTransaction>,
        monthBounds: Pair<Long, Long>?,
        selectedAccountId: String?,
        maxMerchants: Int = DEFAULT_MAX_TOP_MERCHANTS,
    ): List<PassbookTopMerchantSpendItem> {
        val amountsByKey = LinkedHashMap<String, Long>()
        val countsByKey = LinkedHashMap<String, Int>()
        val displayByKey = LinkedHashMap<String, String>()
        var totalSpendPaise = 0L

        settledActivity.forEach { txn ->
            if (!matchesActivePeriodSpend(txn, monthBounds, selectedAccountId)) return@forEach
            val display =
                txn.merchantDisplayName
                    .trim()
                    .ifEmpty { txn.merchantRaw.trim() }
                    .ifEmpty { "Unknown" }
            val key = txn.merchantNormalized.trim().ifEmpty { display.lowercase(Locale.ROOT) }
            amountsByKey[key] = (amountsByKey[key] ?: 0L) + txn.amountPaise
            countsByKey[key] = (countsByKey[key] ?: 0) + 1
            if (!displayByKey.containsKey(key)) {
                displayByKey[key] = display
            }
            totalSpendPaise += txn.amountPaise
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

    fun computeSpendTrend(
        settledActivity: List<FinancialTransaction>,
        selectedYearMonth: YearMonth?,
        selectedAccountId: String?,
        maxMonths: Int = PassbookSpendTrendComparison.MAX_TREND_MONTHS,
    ): PassbookSpendTrendComparison {
        val (totalsByMonth, countsByMonth) = aggregateMonthlySpend(settledActivity, selectedAccountId)
        if (totalsByMonth.isEmpty()) {
            return PassbookSpendTrendComparison()
        }

        val sortedMonths = totalsByMonth.keys.sorted()
        val anchorMonth = selectedYearMonth ?: sortedMonths.last()
        val windowMonths = resolveTrendWindowMonths(sortedMonths, selectedYearMonth, anchorMonth, maxMonths)

        val points =
            windowMonths.map { ym ->
                val monthStart = SmsDateFormatter.monthEpochBounds(ym).first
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

    private fun aggregateMonthlySpend(
        settledActivity: List<FinancialTransaction>,
        selectedAccountId: String?,
    ): Pair<Map<YearMonth, Long>, Map<YearMonth, Int>> {
        val totalsByMonth = LinkedHashMap<YearMonth, Long>()
        val countsByMonth = LinkedHashMap<YearMonth, Int>()
        settledActivity.forEach { txn ->
            if (!matchesActivePeriodSpend(txn, monthBounds = null, selectedAccountId = selectedAccountId)) {
                return@forEach
            }
            val ym = SmsDateFormatter.yearMonthOf(txn.occurredAtEpochMillis)
            totalsByMonth[ym] = (totalsByMonth[ym] ?: 0L) + txn.amountPaise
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

    private fun matchesActivePeriodSpend(
        txn: FinancialTransaction,
        monthBounds: Pair<Long, Long>?,
        selectedAccountId: String?,
    ): Boolean {
        if (!txn.countsTowardMonthlySpend || txn.amountPaise <= 0L) return false
        if (monthBounds != null && txn.occurredAtEpochMillis !in monthBounds.first until monthBounds.second) {
            return false
        }
        return selectedAccountId == null || txn.accountId == selectedAccountId
    }
}
