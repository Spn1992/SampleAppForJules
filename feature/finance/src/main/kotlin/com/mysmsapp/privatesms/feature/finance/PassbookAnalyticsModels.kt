package com.mysmsapp.privatesms.feature.finance

import androidx.annotation.StringRes
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.RecurringCadenceDebitProjection
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PaymentRail
import java.time.YearMonth
import java.time.ZoneId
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
    val groupId: String = category.defaultGroupId,
    val iconKey: String = category.defaultIconKey,
    val colorToken: String = category.defaultColorToken,
    val priorPeriodAmountPaise: Long? = null,
    val momDeltaPaise: Long? = null,
    val momDeltaPercent: Int? = null,
)

/**
 * Aggregated spend rollup for a parent category group (e.g. Essentials, Lifestyle, Financial,
 * Other, or user-defined custom groups) computed directly from child
 * [PassbookCategorySpendBreakdownItem] rows with zero double counting.
 */
data class PassbookCategoryGroupSpendRollup(
    val group: PassbookCategoryGroup,
    val totalAmountPaise: Long,
    val shareFraction: Float,
    val sharePercent: Int,
    val transactionCount: Int,
    val children: List<PassbookCategorySpendBreakdownItem>,
    val priorPeriodAmountPaise: Long? = null,
    val momDeltaPaise: Long? = null,
    val momDeltaPercent: Int? = null,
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
    val priorPeriodAmountPaise: Long? = null,
    val momDeltaPaise: Long? = null,
    val momDeltaPercent: Int? = null,
)

/**
 * Aggregated net spend for a single user-defined transaction tag within the active Passbook period.
 */
data class PassbookTagSpendBreakdownItem(
    val tagKey: String,
    val tagLabel: String,
    val amountPaise: Long,
    val shareFraction: Float,
    val sharePercent: Int,
    val transactionCount: Int,
)

/**
 * Aggregated net spend for a single [PaymentRail] within the active Passbook period.
 */
data class PassbookPaymentRailSpendBreakdownItem(
    val paymentRail: PaymentRail,
    val amountPaise: Long,
    val shareFraction: Float,
    val sharePercent: Int,
    val transactionCount: Int,
)

@get:StringRes
val PaymentRail.labelResId: Int
    get() =
        when (this) {
            PaymentRail.UPI -> R.string.passbook_payment_rail_upi
            PaymentRail.UPI_AUTOPAY -> R.string.passbook_payment_rail_upi_autopay
            PaymentRail.RUPAY_CREDIT_UPI -> R.string.passbook_payment_rail_rupay_credit_upi
            PaymentRail.E_MANDATE -> R.string.passbook_payment_rail_e_mandate
            PaymentRail.WALLET -> R.string.passbook_payment_rail_wallet
            PaymentRail.IMPS -> R.string.passbook_payment_rail_imps
            PaymentRail.NEFT -> R.string.passbook_payment_rail_neft
            PaymentRail.CARD -> R.string.passbook_payment_rail_card
        }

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
    val previousMonthLabel: String? = null,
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
 * Aggregated qualifying income for a single normalized merchant/payer source within the active
 * Passbook period, excluding refunds, reversals, and linked refund credits.
 */
data class PassbookIncomeSourceBreakdownItem(
    val merchantKey: String,
    val merchantDisplayName: String,
    val amountPaise: Long,
    val shareFraction: Float,
    val sharePercent: Int,
    val transactionCount: Int,
)

/**
 * Multi-month cashflow trend comparing settled monthly credits (income), effective debits (spend),
 * and signed net cashflow (`income - spend`), along with ranked income sources for the active period.
 */
data class PassbookCashflowTrendSummary(
    val points: List<PassbookMonthlyCashflowPoint> = emptyList(),
    val totalIncomePaise: Long = 0L,
    val totalSpendPaise: Long = 0L,
    val netCashflowPaise: Long = 0L,
    val incomeSources: List<PassbookIncomeSourceBreakdownItem> = emptyList(),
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
 * A single recurring commitment (AutoPay mandate, subscription, loan EMI, mutual fund SIP,
 * utility bill, or multi-month repeating merchant) surfaced in the Passbook analytics section.
 */
data class PassbookRecurringBillItem(
    val merchantKey: String,
    val merchantDisplayName: String,
    val amountPaise: Long,
    val category: PassbookExpenseCategory,
    val status: PassbookRecurringBillStatus,
    val dateEpochMillis: Long,
    val accountLast4: String,
    val categoryKey: PassbookCategoryKey = PassbookCategoryKey.of(category),
    val categoryLabel: String = category.label,
    val cadence: PassbookRecurringCadence = PassbookRecurringCadence.MONTHLY,
    val commitmentKind: PassbookCommitmentKind = PassbookCommitmentKind.fromCategory(category),
    val lifecycleState: PassbookCommitmentLifecycleState = PassbookCommitmentLifecycleState.ACTIVE,
    val projectedNextDebitEpochMillis: Long? = null,
    val priceChange: PassbookRecurringPriceChange? = null,
    val remainingInstallments: Int? = null,
    val monthlyEquivalentPaise: Long = cadence.monthlyEquivalentPaise(amountPaise),
    val annualizedPaise: Long = cadence.annualizedPaise(amountPaise),
    val accountId: String = "",
    val manualTemplateId: String? = null,
    val reminderEnabled: Boolean = true,
    val reminderLeadDays: Int? = null,
    val currencyCode: String = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
) {
    val isPaidOff: Boolean
        get() = remainingInstallments != null && remainingInstallments <= 0

    val isActiveCommitment: Boolean
        get() = lifecycleState == PassbookCommitmentLifecycleState.ACTIVE && !isPaidOff
}

/**
 * Aggregated recurring commitments summary derived purely from local Passbook ledger rows.
 */
data class PassbookRecurringBillsSummary(
    val items: List<PassbookRecurringBillItem> = emptyList(),
    val totalMonthlyPaise: Long = 0L,
    val upcomingCount: Int = 0,
    val paidCount: Int = 0,
    val totalAnnualizedPaise: Long = totalMonthlyPaise * 12L,
    val activeCount: Int = items.count { it.isActiveCommitment },
    val pausedCount: Int = items.count { it.lifecycleState == PassbookCommitmentLifecycleState.PAUSED },
    val cancelledCount: Int = items.count { it.lifecycleState == PassbookCommitmentLifecycleState.CANCELLED },
    val groupedSections: List<PassbookRecurringCommitmentGroup> = PassbookRecurringCommitmentsEngine.groupItems(items),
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
@Suppress("TooManyFunctions", "LargeClass")
object PassbookAnalyticsCalculator {
    const val DEFAULT_MAX_TOP_MERCHANTS: Int = 5

    internal data class CategoryAggregationResult(
        val totalsByKey: Map<PassbookCategoryKey, Long>,
        val totalsBuiltIn: Map<PassbookExpenseCategory, Long>,
        val breakdown: List<PassbookCategorySpendBreakdownItem>,
        val totalSpendPaise: Long = 0L,
    )

    @Suppress("LongParameterList")
    internal fun computeCategoryAggregation(
        settledActivity: List<FinancialTransaction>,
        periodBounds: Pair<Long, Long>?,
        selectedAccountId: String?,
        categorizer: (FinancialTransaction) -> PassbookResolvedCategory,
        annotations: Map<String, TransactionAnnotation> = emptyMap(),
        refundTotalsByDebitId: Map<String, Long> = emptyMap(),
        customCategories: List<PassbookCustomCategory> = emptyList(),
        offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
        priorCategoryTotalsByKeyPaise: Map<PassbookCategoryKey, Long>? = null,
    ): CategoryAggregationResult {
        val amountsByKey = LinkedHashMap<PassbookCategoryKey, Long>()
        val totalsBuiltIn = LinkedHashMap<PassbookExpenseCategory, Long>()
        val countsByKey = LinkedHashMap<PassbookCategoryKey, Int>()
        val resolvedByKey = LinkedHashMap<PassbookCategoryKey, PassbookResolvedCategory>()
        val customCategoriesById =
            if (customCategories.isEmpty()) emptyMap() else customCategories.associateBy { it.id }
        var totalSpendPaise = 0L

        settledActivity.forEach { txn ->
            val effectiveSpend =
                resolveEffectivePeriodSpend(
                    txn = txn,
                    periodBounds = periodBounds,
                    selectedAccountId = selectedAccountId,
                    annotations = annotations,
                    refundTotalsByDebitId = refundTotalsByDebitId,
                    offlineFxRates = offlineFxRates,
                )
            if (effectiveSpend <= 0L) return@forEach
            val fallbackResolved = categorizer(txn)
            val allocations =
                resolveCategoryAllocationsInrPaise(
                    transaction = txn,
                    annotation = annotations[txn.id],
                    fallbackCategory = fallbackResolved,
                    customCategoriesById = customCategoriesById,
                    linkedRefundPaise = refundTotalsByDebitId[txn.id] ?: 0L,
                    offlineFxRates = offlineFxRates,
                )
            allocations.forEach { allocation ->
                val resolved = allocation.resolvedCategory
                amountsByKey[resolved.key] = (amountsByKey[resolved.key] ?: 0L) + allocation.amountPaise
                val builtIn = resolved.builtIn ?: PassbookExpenseCategory.OTHER
                totalsBuiltIn[builtIn] = (totalsBuiltIn[builtIn] ?: 0L) + allocation.amountPaise
                countsByKey[resolved.key] = (countsByKey[resolved.key] ?: 0) + 1
                resolvedByKey.putIfAbsent(resolved.key, resolved)
            }
            totalSpendPaise += effectiveSpend
        }

        val breakdown =
            buildCategoryBreakdownItems(
                amountsByKey = amountsByKey,
                countsByKey = countsByKey,
                resolvedByKey = resolvedByKey,
                totalSpendPaise = totalSpendPaise,
                priorCategoryTotalsByKeyPaise = priorCategoryTotalsByKeyPaise,
            )
        return CategoryAggregationResult(
            totalsByKey = amountsByKey,
            totalsBuiltIn = totalsBuiltIn,
            breakdown = breakdown,
            totalSpendPaise = totalSpendPaise,
        )
    }

    private class HistoricalMonthAccumulator(
        var totalSpendPaise: Long = 0L,
        val totalsByKey: LinkedHashMap<PassbookCategoryKey, Long> = LinkedHashMap(),
        val merchantTotalsByKey: LinkedHashMap<String, Long> = LinkedHashMap(),
    )

    @Suppress("LongParameterList")
    internal fun computeHistoricalMonthlySpend(
        settledActivity: List<FinancialTransaction>,
        lookbackMonths: List<YearMonth>,
        selectedAccountId: String?,
        categorizer: (FinancialTransaction) -> PassbookResolvedCategory,
        annotations: Map<String, TransactionAnnotation> = emptyMap(),
        refundTotalsByDebitId: Map<String, Long> = emptyMap(),
        customCategories: List<PassbookCustomCategory> = emptyList(),
        financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
        zoneId: ZoneId = ZoneId.systemDefault(),
        includeZeroSpendMonths: Boolean = true,
        offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
    ): Map<String, PassbookMonthlySpendSnapshot> {
        if (lookbackMonths.isEmpty()) return emptyMap()
        val normalizedStartDay = SmsDateFormatter.normalizeFinancialMonthStartDay(financialMonthStartDay)
        val accumulatorsByMonth = LinkedHashMap<YearMonth, HistoricalMonthAccumulator>(lookbackMonths.size)
        for (month in lookbackMonths) {
            accumulatorsByMonth.putIfAbsent(month, HistoricalMonthAccumulator())
        }
        val overallBounds = resolveLookbackEpochBounds(lookbackMonths, normalizedStartDay, zoneId)
        val customCategoriesById =
            if (customCategories.isEmpty()) emptyMap() else customCategories.associateBy { it.id }

        for (txn in settledActivity) {
            val effectiveSpend =
                resolveEffectivePeriodSpend(
                    txn = txn,
                    periodBounds = overallBounds,
                    selectedAccountId = selectedAccountId,
                    annotations = annotations,
                    refundTotalsByDebitId = refundTotalsByDebitId,
                    offlineFxRates = offlineFxRates,
                )
            if (effectiveSpend <= 0L) continue
            val cycleYm =
                SmsDateFormatter.financialCycleYearMonthOf(
                    epochMillis = txn.occurredAtEpochMillis,
                    startDay = normalizedStartDay,
                    zoneId = zoneId,
                )
            val accumulator = accumulatorsByMonth[cycleYm] ?: continue
            val allocations =
                resolveCategoryAllocationsInrPaise(
                    transaction = txn,
                    annotation = annotations[txn.id],
                    fallbackCategory = categorizer(txn),
                    customCategoriesById = customCategoriesById,
                    linkedRefundPaise = refundTotalsByDebitId[txn.id] ?: 0L,
                    offlineFxRates = offlineFxRates,
                )
            for (allocation in allocations) {
                val key = allocation.categoryKey
                accumulator.totalsByKey[key] = (accumulator.totalsByKey[key] ?: 0L) + allocation.amountPaise
            }
            val merchantKey = resolveTransactionMerchantKey(txn)
            if (merchantKey.isNotEmpty()) {
                accumulator.merchantTotalsByKey[merchantKey] =
                    (accumulator.merchantTotalsByKey[merchantKey] ?: 0L) + effectiveSpend
            }
            accumulator.totalSpendPaise += effectiveSpend
        }

        return buildHistoricalSpendSnapshots(accumulatorsByMonth, includeZeroSpendMonths)
    }

    private fun resolveLookbackEpochBounds(
        lookbackMonths: List<YearMonth>,
        normalizedStartDay: Int,
        zoneId: ZoneId,
    ): Pair<Long, Long> {
        var earliestMonth = lookbackMonths[0]
        var latestMonth = lookbackMonths[0]
        for (month in lookbackMonths) {
            if (month.isBefore(earliestMonth)) earliestMonth = month
            if (month.isAfter(latestMonth)) latestMonth = month
        }
        val earliestStart =
            SmsDateFormatter
                .financialCycleEpochBounds(
                    cycleYearMonth = earliestMonth,
                    startDay = normalizedStartDay,
                    zoneId = zoneId,
                ).first
        val latestEnd =
            SmsDateFormatter
                .financialCycleEpochBounds(
                    cycleYearMonth = latestMonth,
                    startDay = normalizedStartDay,
                    zoneId = zoneId,
                ).second
        return earliestStart to latestEnd
    }

    private fun buildHistoricalSpendSnapshots(
        accumulatorsByMonth: Map<YearMonth, HistoricalMonthAccumulator>,
        includeZeroSpendMonths: Boolean,
    ): Map<String, PassbookMonthlySpendSnapshot> {
        val snapshots = LinkedHashMap<String, PassbookMonthlySpendSnapshot>(accumulatorsByMonth.size)
        for ((month, accumulator) in accumulatorsByMonth) {
            if (!includeZeroSpendMonths && accumulator.totalSpendPaise <= 0L) continue
            snapshots[month.toString()] =
                PassbookMonthlySpendSnapshot(
                    netSpendPaise = accumulator.totalSpendPaise,
                    categoryTotalsByKeyPaise = accumulator.totalsByKey,
                    merchantTotalsByKeyPaise = accumulator.merchantTotalsByKey,
                )
        }
        return snapshots
    }

    private fun buildCategoryBreakdownItems(
        amountsByKey: Map<PassbookCategoryKey, Long>,
        countsByKey: Map<PassbookCategoryKey, Int>,
        resolvedByKey: Map<PassbookCategoryKey, PassbookResolvedCategory>,
        totalSpendPaise: Long,
        priorCategoryTotalsByKeyPaise: Map<PassbookCategoryKey, Long>? = null,
    ): List<PassbookCategorySpendBreakdownItem> {
        if (totalSpendPaise <= 0L) return emptyList()
        return amountsByKey.entries
            .asSequence()
            .filter { it.value > 0L }
            .map { (key, amount) ->
                val resolved = resolvedByKey.getValue(key)
                val fraction = (amount.toDouble() / totalSpendPaise.toDouble()).toFloat().coerceIn(0f, 1f)
                val priorAmount = priorCategoryTotalsByKeyPaise?.let { (it[key] ?: 0L).coerceAtLeast(0L) }
                val deltaPaise = priorAmount?.let { amount - it }
                val deltaPercent = computeTrendDeltaPercent(priorAmount, deltaPaise)
                PassbookCategorySpendBreakdownItem(
                    category = resolved.builtIn ?: PassbookExpenseCategory.OTHER,
                    amountPaise = amount,
                    shareFraction = fraction,
                    sharePercent = (fraction * 100f).roundToInt(),
                    transactionCount = countsByKey[key] ?: 0,
                    categoryKey = resolved.key,
                    categoryLabel = resolved.label,
                    groupId = resolved.groupId,
                    iconKey = resolved.iconKey,
                    colorToken = resolved.colorToken,
                    priorPeriodAmountPaise = priorAmount,
                    momDeltaPaise = deltaPaise,
                    momDeltaPercent = deltaPercent,
                )
            }.sortedWith(
                compareByDescending<PassbookCategorySpendBreakdownItem> { it.amountPaise }
                    .thenBy { it.categoryLabel },
            ).toList()
    }

    /**
     * Rolls up [breakdown] items into parent [PassbookCategoryGroupSpendRollup] entries.
     *
     * Every [PassbookCategorySpendBreakdownItem] is assigned to exactly one parent group (falling
     * back to [PassbookDefaultCategoryGroups.OTHER] when an item's `groupId` is unknown), ensuring
     * the sum of parent group totals equals the sum of child breakdown totals with zero double
     * counting.
     */
    fun computeCategoryGroupRollups(
        breakdown: List<PassbookCategorySpendBreakdownItem>,
        customGroups: List<PassbookCategoryGroup> = emptyList(),
    ): List<PassbookCategoryGroupSpendRollup> {
        if (breakdown.isEmpty()) return emptyList()
        val totalSpendPaise = breakdown.sumOf { it.amountPaise.coerceAtLeast(0L) }
        if (totalSpendPaise <= 0L) return emptyList()

        val childrenByGroupId = LinkedHashMap<String, MutableList<PassbookCategorySpendBreakdownItem>>()
        val resolvedGroupById = LinkedHashMap<String, PassbookCategoryGroup>()

        for (item in breakdown) {
            if (item.amountPaise <= 0L) continue
            val group = resolvePassbookCategoryGroup(item.groupId, customGroups)
            resolvedGroupById.putIfAbsent(group.id, group)
            childrenByGroupId.getOrPut(group.id) { ArrayList() }.add(item)
        }

        return childrenByGroupId.entries
            .map { (groupId, children) ->
                val group = resolvedGroupById.getValue(groupId)
                val sortedChildren =
                    children.sortedWith(
                        compareByDescending<PassbookCategorySpendBreakdownItem> { it.amountPaise }
                            .thenBy { it.categoryLabel },
                    )
                val groupTotalPaise = sortedChildren.sumOf { it.amountPaise }
                val fraction = (groupTotalPaise.toDouble() / totalSpendPaise.toDouble()).toFloat().coerceIn(0f, 1f)
                val hasPrior = sortedChildren.any { it.priorPeriodAmountPaise != null }
                val priorGroupPaise =
                    if (hasPrior) {
                        sortedChildren.sumOf { (it.priorPeriodAmountPaise ?: 0L).coerceAtLeast(0L) }
                    } else {
                        null
                    }
                val groupDeltaPaise = priorGroupPaise?.let { groupTotalPaise - it }
                val groupDeltaPercent = computeTrendDeltaPercent(priorGroupPaise, groupDeltaPaise)
                PassbookCategoryGroupSpendRollup(
                    group = group,
                    totalAmountPaise = groupTotalPaise,
                    shareFraction = fraction,
                    sharePercent = (fraction * 100f).roundToInt(),
                    transactionCount = sortedChildren.sumOf { it.transactionCount },
                    children = sortedChildren,
                    priorPeriodAmountPaise = priorGroupPaise,
                    momDeltaPaise = groupDeltaPaise,
                    momDeltaPercent = groupDeltaPercent,
                )
            }.sortedWith(
                compareByDescending<PassbookCategoryGroupSpendRollup> { it.totalAmountPaise }
                    .thenBy { it.group.sortOrder }
                    .thenBy { it.group.label },
            )
    }

    internal data class MerchantSpendAggregation(
        val totalsByKeyPaise: Map<String, Long> = emptyMap(),
        val displayNamesByKey: Map<String, String> = emptyMap(),
    )

    internal fun resolveTransactionMerchantDisplay(txn: FinancialTransaction): String =
        txn.merchantDisplayName
            .trim()
            .ifEmpty { txn.merchantRaw.trim() }

    internal fun resolveTransactionMerchantKey(txn: FinancialTransaction): String {
        val display = resolveTransactionMerchantDisplay(txn)
        val rawKey = txn.merchantNormalized.trim().ifEmpty { display }
        return PassbookMonthlyBudgetEntity.normalizeMerchantKey(rawKey)
    }

    internal fun collectMerchantDisplayNames(settledActivity: List<FinancialTransaction>): Map<String, String> {
        val displayByKey = LinkedHashMap<String, String>()
        settledActivity.forEach { txn ->
            val display = resolveTransactionMerchantDisplay(txn)
            val key = resolveTransactionMerchantKey(txn)
            if (key.isNotEmpty() && display.isNotEmpty() && !displayByKey.containsKey(key)) {
                displayByKey[key] = display
            }
        }
        return displayByKey
    }

    @Suppress("LongParameterList")
    internal fun computeMerchantSpendAggregation(
        settledActivity: List<FinancialTransaction>,
        periodBounds: Pair<Long, Long>?,
        selectedAccountId: String?,
        annotations: Map<String, TransactionAnnotation> = emptyMap(),
        refundTotalsByDebitId: Map<String, Long> = emptyMap(),
        offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
    ): MerchantSpendAggregation {
        val totalsByKey = LinkedHashMap<String, Long>()
        val displayByKey = LinkedHashMap<String, String>()
        settledActivity.forEach { txn ->
            val effectiveSpend =
                resolveEffectivePeriodSpend(
                    txn = txn,
                    periodBounds = periodBounds,
                    selectedAccountId = selectedAccountId,
                    annotations = annotations,
                    refundTotalsByDebitId = refundTotalsByDebitId,
                    offlineFxRates = offlineFxRates,
                )
            if (effectiveSpend <= 0L) return@forEach
            val display = resolveTransactionMerchantDisplay(txn)
            val key = resolveTransactionMerchantKey(txn)
            if (key.isEmpty()) return@forEach
            totalsByKey[key] = (totalsByKey[key] ?: 0L) + effectiveSpend
            if (display.isNotEmpty() && !displayByKey.containsKey(key)) {
                displayByKey[key] = display
            }
        }
        return MerchantSpendAggregation(
            totalsByKeyPaise = totalsByKey,
            displayNamesByKey = displayByKey,
        )
    }

    @Suppress("LongParameterList")
    fun computeTopMerchants(
        settledActivity: List<FinancialTransaction>,
        periodBounds: Pair<Long, Long>?,
        selectedAccountId: String?,
        maxMerchants: Int = DEFAULT_MAX_TOP_MERCHANTS,
        annotations: Map<String, TransactionAnnotation> = emptyMap(),
        refundTotalsByDebitId: Map<String, Long> = emptyMap(),
        offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
        priorMerchantTotalsByKeyPaise: Map<String, Long>? = null,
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
                    offlineFxRates = offlineFxRates,
                )
            if (effectiveSpend <= 0L) return@forEach
            val display = resolveTransactionMerchantDisplay(txn)
            val key = resolveTransactionMerchantKey(txn)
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
                val priorAmount = priorMerchantTotalsByKeyPaise?.let { (it[key] ?: 0L).coerceAtLeast(0L) }
                val deltaPaise = priorAmount?.let { amount - it }
                val deltaPercent = computeTrendDeltaPercent(priorAmount, deltaPaise)
                PassbookTopMerchantSpendItem(
                    merchantKey = key,
                    merchantDisplayName = displayByKey[key].orEmpty(),
                    amountPaise = amount,
                    shareFraction = fraction,
                    sharePercent = (fraction * 100f).roundToInt(),
                    transactionCount = countsByKey[key] ?: 0,
                    priorPeriodAmountPaise = priorAmount,
                    momDeltaPaise = deltaPaise,
                    momDeltaPercent = deltaPercent,
                )
            }.sortedWith(
                compareByDescending<PassbookTopMerchantSpendItem> { it.amountPaise }
                    .thenBy { it.merchantDisplayName },
            ).take(maxMerchants.coerceAtLeast(1))
            .toList()
    }

    @Suppress("LongParameterList")
    fun computeTagBreakdown(
        settledActivity: List<FinancialTransaction>,
        periodBounds: Pair<Long, Long>?,
        selectedAccountId: String?,
        annotations: Map<String, TransactionAnnotation> = emptyMap(),
        refundTotalsByDebitId: Map<String, Long> = emptyMap(),
        offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
    ): List<PassbookTagSpendBreakdownItem> {
        val amountsByKey = LinkedHashMap<String, Long>()
        val countsByKey = LinkedHashMap<String, Int>()
        val labelByKey = LinkedHashMap<String, String>()
        var totalTagSpendPaise = 0L

        settledActivity.forEach { txn ->
            val effectiveSpend =
                resolveEffectivePeriodSpend(
                    txn = txn,
                    periodBounds = periodBounds,
                    selectedAccountId = selectedAccountId,
                    annotations = annotations,
                    refundTotalsByDebitId = refundTotalsByDebitId,
                    offlineFxRates = offlineFxRates,
                )
            if (effectiveSpend <= 0L) return@forEach
            val tags = annotations[txn.id]?.tags.orEmpty()
            if (tags.isEmpty()) return@forEach
            val seenInTxn = HashSet<String>(tags.size)
            tags.forEach { rawTag ->
                val trimmed = rawTag.trim()
                if (trimmed.isEmpty()) return@forEach
                val key = trimmed.lowercase(Locale.ROOT)
                if (!seenInTxn.add(key)) return@forEach
                amountsByKey[key] = (amountsByKey[key] ?: 0L) + effectiveSpend
                countsByKey[key] = (countsByKey[key] ?: 0) + 1
                labelByKey.putIfAbsent(key, trimmed)
                totalTagSpendPaise += effectiveSpend
            }
        }

        if (totalTagSpendPaise <= 0L) return emptyList()
        return amountsByKey.entries
            .asSequence()
            .filter { it.value > 0L }
            .map { (key, amount) ->
                val fraction = (amount.toDouble() / totalTagSpendPaise.toDouble()).toFloat().coerceIn(0f, 1f)
                PassbookTagSpendBreakdownItem(
                    tagKey = key,
                    tagLabel = labelByKey[key].orEmpty(),
                    amountPaise = amount,
                    shareFraction = fraction,
                    sharePercent = (fraction * 100f).roundToInt(),
                    transactionCount = countsByKey[key] ?: 0,
                )
            }.sortedWith(
                compareByDescending<PassbookTagSpendBreakdownItem> { it.amountPaise }
                    .thenBy { it.tagLabel.lowercase(Locale.ROOT) },
            ).toList()
    }

    @Suppress("LongParameterList")
    fun computePaymentRailBreakdown(
        settledActivity: List<FinancialTransaction>,
        periodBounds: Pair<Long, Long>?,
        selectedAccountId: String?,
        annotations: Map<String, TransactionAnnotation> = emptyMap(),
        refundTotalsByDebitId: Map<String, Long> = emptyMap(),
        offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
    ): List<PassbookPaymentRailSpendBreakdownItem> {
        val amountsByRail = LinkedHashMap<PaymentRail, Long>()
        val countsByRail = LinkedHashMap<PaymentRail, Int>()
        var totalSpendPaise = 0L

        settledActivity.forEach { txn ->
            val effectiveSpend =
                resolveEffectivePeriodSpend(
                    txn = txn,
                    periodBounds = periodBounds,
                    selectedAccountId = selectedAccountId,
                    annotations = annotations,
                    refundTotalsByDebitId = refundTotalsByDebitId,
                    offlineFxRates = offlineFxRates,
                )
            if (effectiveSpend <= 0L) return@forEach
            val rail = txn.paymentRail
            amountsByRail[rail] = (amountsByRail[rail] ?: 0L) + effectiveSpend
            countsByRail[rail] = (countsByRail[rail] ?: 0) + 1
            totalSpendPaise += effectiveSpend
        }

        if (totalSpendPaise <= 0L) return emptyList()
        return amountsByRail.entries
            .asSequence()
            .filter { it.value > 0L }
            .map { (rail, amount) ->
                val fraction = (amount.toDouble() / totalSpendPaise.toDouble()).toFloat().coerceIn(0f, 1f)
                PassbookPaymentRailSpendBreakdownItem(
                    paymentRail = rail,
                    amountPaise = amount,
                    shareFraction = fraction,
                    sharePercent = (fraction * 100f).roundToInt(),
                    transactionCount = countsByRail[rail] ?: 0,
                )
            }.sortedWith(
                compareByDescending<PassbookPaymentRailSpendBreakdownItem> { it.amountPaise }
                    .thenBy { it.paymentRail.ordinal },
            ).toList()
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
        offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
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
                offlineFxRates = offlineFxRates,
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
            previousMonthLabel = previousPoint?.monthLabel,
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
        offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
    ): LinkedHashMap<YearMonth, CashflowMonthTotals> {
        val totalsByMonth = LinkedHashMap<YearMonth, CashflowMonthTotals>()
        for (txn in settledActivity) {
            if (periodBounds != null && txn.occurredAtEpochMillis !in periodBounds.first until periodBounds.second) {
                continue
            }
            if (selectedAccountId != null && txn.accountId != selectedAccountId) continue
            val ym = SmsDateFormatter.financialCycleYearMonthOf(txn.occurredAtEpochMillis, financialMonthStartDay)
            val annotation = annotations[txn.id]
            if (countsTowardPassbookIncome(txn, excludedIncomeSmsIds, linkedRefundTransactionIds)) {
                val incomeInrPaise =
                    PassbookOfflineFxResolver.resolveInrPaise(
                        transaction = txn,
                        annotation = annotation,
                        offlineFxRates = offlineFxRates,
                    )
                if (incomeInrPaise != null && incomeInrPaise > 0L) {
                    val bucket = totalsByMonth.getOrPut(ym) { CashflowMonthTotals() }
                    bucket.incomePaise += incomeInrPaise
                    bucket.incomeCount += 1
                }
                continue
            }
            val effectiveSpend =
                effectiveSpendInrPaise(
                    transaction = txn,
                    annotation = annotation,
                    linkedRefundPaise = refundTotalsByDebitId[txn.id] ?: 0L,
                    offlineFxRates = offlineFxRates,
                )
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
        offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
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
                offlineFxRates = offlineFxRates,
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
        val incomeSourceBounds =
            periodBounds ?: SmsDateFormatter.financialCycleEpochBounds(anchorMonth, normalizedStartDay)
        val incomeSources =
            computeIncomeSourceBreakdown(
                settledActivity = settledActivity,
                periodBounds = incomeSourceBounds,
                selectedAccountId = selectedAccountId,
                annotations = annotations,
                excludedIncomeSmsIds = excludedIncomeSmsIds,
                linkedRefundTransactionIds = linkedRefundTransactionIds,
                offlineFxRates = offlineFxRates,
            )
        return PassbookCashflowTrendSummary(
            points = points,
            totalIncomePaise = totalIncome,
            totalSpendPaise = totalSpend,
            netCashflowPaise = totalIncome - totalSpend,
            incomeSources = incomeSources,
        )
    }

    @Suppress("LongParameterList")
    internal fun computeIncomeSourceBreakdown(
        settledActivity: List<FinancialTransaction>,
        periodBounds: Pair<Long, Long>,
        selectedAccountId: String?,
        annotations: Map<String, TransactionAnnotation> = emptyMap(),
        excludedIncomeSmsIds: Set<String> = emptySet(),
        linkedRefundTransactionIds: Set<String> = emptySet(),
        offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
    ): List<PassbookIncomeSourceBreakdownItem> {
        val amountsByKey = LinkedHashMap<String, Long>()
        val countsByKey = LinkedHashMap<String, Int>()
        val displayByKey = LinkedHashMap<String, String>()
        var totalIncomePaise = 0L

        for (txn in settledActivity) {
            val incomeInrPaise =
                resolveQualifyingPeriodIncomeInrPaise(
                    txn = txn,
                    periodBounds = periodBounds,
                    selectedAccountId = selectedAccountId,
                    annotations = annotations,
                    excludedIncomeSmsIds = excludedIncomeSmsIds,
                    linkedRefundTransactionIds = linkedRefundTransactionIds,
                    offlineFxRates = offlineFxRates,
                )
            if (incomeInrPaise <= 0L) continue
            val key = resolveTransactionMerchantKey(txn)
            amountsByKey[key] = (amountsByKey[key] ?: 0L) + incomeInrPaise
            countsByKey[key] = (countsByKey[key] ?: 0) + 1
            if (displayByKey[key].isNullOrBlank()) {
                displayByKey[key] = resolveTransactionMerchantDisplay(txn)
            }
            totalIncomePaise += incomeInrPaise
        }

        return buildIncomeSourceBreakdownItems(
            amountsByKey = amountsByKey,
            countsByKey = countsByKey,
            displayByKey = displayByKey,
            totalIncomePaise = totalIncomePaise,
        )
    }

    @Suppress("LongParameterList")
    private fun resolveQualifyingPeriodIncomeInrPaise(
        txn: FinancialTransaction,
        periodBounds: Pair<Long, Long>,
        selectedAccountId: String?,
        annotations: Map<String, TransactionAnnotation>,
        excludedIncomeSmsIds: Set<String>,
        linkedRefundTransactionIds: Set<String>,
        offlineFxRates: Map<String, OfflineFxRate>,
    ): Long {
        if (txn.occurredAtEpochMillis !in periodBounds.first until periodBounds.second) return 0L
        if (selectedAccountId != null && txn.accountId != selectedAccountId) return 0L
        if (!countsTowardPassbookIncome(txn, excludedIncomeSmsIds, linkedRefundTransactionIds)) return 0L
        val resolved =
            PassbookOfflineFxResolver.resolveInrPaise(
                transaction = txn,
                annotation = annotations[txn.id],
                offlineFxRates = offlineFxRates,
            )
        return resolved?.takeIf { it > 0L } ?: 0L
    }

    private fun buildIncomeSourceBreakdownItems(
        amountsByKey: Map<String, Long>,
        countsByKey: Map<String, Int>,
        displayByKey: Map<String, String>,
        totalIncomePaise: Long,
    ): List<PassbookIncomeSourceBreakdownItem> {
        if (totalIncomePaise <= 0L) return emptyList()
        return amountsByKey.entries
            .asSequence()
            .filter { it.value > 0L }
            .map { (key, amount) ->
                val fraction = (amount.toDouble() / totalIncomePaise.toDouble()).toFloat().coerceIn(0f, 1f)
                PassbookIncomeSourceBreakdownItem(
                    merchantKey = key,
                    merchantDisplayName = displayByKey[key].orEmpty(),
                    amountPaise = amount,
                    shareFraction = fraction,
                    sharePercent = (fraction * 100f).roundToInt(),
                    transactionCount = countsByKey[key] ?: 0,
                )
            }.sortedWith(
                compareByDescending<PassbookIncomeSourceBreakdownItem> { it.amountPaise }
                    .thenBy { it.merchantDisplayName.lowercase(Locale.ROOT) },
            ).toList()
    }

    @Suppress("LongParameterList")
    fun computeRecurringBillsSummaryByKey(
        summary: MonthlyPassbookSummary,
        periodBounds: Pair<Long, Long>?,
        selectedAccountId: String?,
        categorizer: (FinancialTransaction) -> PassbookResolvedCategory,
        maxItems: Int = Int.MAX_VALUE,
        annotations: Map<String, TransactionAnnotation> = emptyMap(),
        refundTotalsByDebitId: Map<String, Long> = emptyMap(),
        financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
        commitmentOverrides: Map<String, PassbookRecurringCommitmentOverride> = emptyMap(),
        cadenceHistory: List<RecurringCadenceDebitProjection> = emptyList(),
        manualRecurringTemplates: List<ManualRecurringTemplate> = emptyList(),
        processedOccurrenceKeys: Set<String> = emptySet(),
        referenceTimeMillis: Long = System.currentTimeMillis(),
        customCategories: List<PassbookCustomCategory> = emptyList(),
        offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
        compiledRuleIndex: CompiledMerchantRuleIndex = CompiledMerchantRuleIndex.EMPTY,
    ): PassbookRecurringBillsSummary =
        PassbookRecurringCommitmentsEngine.computeSummary(
            summary = summary,
            periodBounds = periodBounds,
            selectedAccountId = selectedAccountId,
            categorizer = categorizer,
            maxItems = maxItems,
            annotations = annotations,
            refundTotalsByDebitId = refundTotalsByDebitId,
            financialMonthStartDay = financialMonthStartDay,
            commitmentOverrides = commitmentOverrides,
            cadenceHistory = cadenceHistory,
            manualRecurringTemplates = manualRecurringTemplates,
            processedOccurrenceKeys = processedOccurrenceKeys,
            referenceTimeMillis = referenceTimeMillis,
            customCategories = customCategories,
            offlineFxRates = offlineFxRates,
            compiledRuleIndex = compiledRuleIndex,
        )
}

@Suppress("LongParameterList")
private fun aggregateMonthlySpend(
    settledActivity: List<FinancialTransaction>,
    selectedAccountId: String?,
    periodBounds: Pair<Long, Long>? = null,
    annotations: Map<String, TransactionAnnotation> = emptyMap(),
    refundTotalsByDebitId: Map<String, Long> = emptyMap(),
    financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
    offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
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
                offlineFxRates = offlineFxRates,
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

@Suppress("LongParameterList")
private fun resolveEffectivePeriodSpend(
    txn: FinancialTransaction,
    periodBounds: Pair<Long, Long>?,
    selectedAccountId: String?,
    annotations: Map<String, TransactionAnnotation>,
    refundTotalsByDebitId: Map<String, Long> = emptyMap(),
    offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
): Long {
    if (periodBounds != null && txn.occurredAtEpochMillis !in periodBounds.first until periodBounds.second) {
        return 0L
    }
    if (selectedAccountId != null && txn.accountId != selectedAccountId) return 0L
    return effectiveSpendInrPaise(
        transaction = txn,
        annotation = annotations[txn.id],
        linkedRefundPaise = refundTotalsByDebitId[txn.id] ?: 0L,
        offlineFxRates = offlineFxRates,
    )
}
