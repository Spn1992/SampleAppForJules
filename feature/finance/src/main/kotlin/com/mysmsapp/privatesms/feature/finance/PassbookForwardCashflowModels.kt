package com.mysmsapp.privatesms.feature.finance

import androidx.annotation.StringRes
import com.mysmsapp.privatesms.core.common.MerchantNormalizer
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToLong

enum class PassbookCashflowDisplayMode {
    HISTORY,
    FORECAST,
    SOURCES,
}

enum class PassbookForecastHorizon(
    val days: Int,
    val monthSpanCount: Int,
    @StringRes val labelResId: Int,
) {
    DAYS_30(30, 1, R.string.passbook_cashflow_forecast_horizon_30d),
    DAYS_60(60, 2, R.string.passbook_cashflow_forecast_horizon_60d),
    DAYS_90(90, 3, R.string.passbook_cashflow_forecast_horizon_90d),
}

/**
 * A single deduplicated projected bill obligation inside a forward cashflow forecast window.
 */
data class PassbookForecastBillItem(
    val id: String,
    val source: PassbookCalendarBillSource,
    val dueDate: LocalDate,
    val title: String,
    val amountPaise: Long,
    val accountId: String,
    val accountLast4: String,
    val isOverdue: Boolean = false,
)

/**
 * Projected monthly cashflow row inside a forward cashflow horizon.
 */
data class PassbookForecastMonthPoint(
    val yearMonth: YearMonth,
    val monthLabel: String,
    val projectedBillsPaise: Long,
    val projectedIncomePaise: Long,
    val netCashflowPaise: Long,
    val endingLiquidBalancePaise: Long?,
    val billCount: Int,
) {
    val hasShortfall: Boolean
        get() = endingLiquidBalancePaise != null && endingLiquidBalancePaise < 0L
}

/**
 * Aggregated forward cashflow projection for a single horizon (30d, 60d, or 90d) and
 * bills-only vs. include-recurring-income mode.
 */
data class PassbookHorizonForecast(
    val horizon: PassbookForecastHorizon,
    val includeRecurringIncome: Boolean,
    val startingLiquidBalancePaise: Long?,
    val totalProjectedBillsPaise: Long = 0L,
    val totalProjectedIncomePaise: Long = 0L,
    val netCashflowPaise: Long = totalProjectedIncomePaise - totalProjectedBillsPaise,
    val endingLiquidBalancePaise: Long? = startingLiquidBalancePaise?.let { it + netCashflowPaise },
    val billCount: Int = 0,
    val overdueBillsPaise: Long = 0L,
    val overdueBillCount: Int = 0,
    val monthlyPoints: List<PassbookForecastMonthPoint> = emptyList(),
    val bills: List<PassbookForecastBillItem> = emptyList(),
) {
    val hasShortfall: Boolean
        get() = endingLiquidBalancePaise != null && endingLiquidBalancePaise < 0L

    val maxMonthlyFlowPaise: Long
        get() = monthlyPoints.maxOfOrNull { maxOf(it.projectedIncomePaise, it.projectedBillsPaise) } ?: 0L

    val isEmpty: Boolean
        get() = billCount == 0 && overdueBillCount == 0 && overdueBillsPaise == 0L && totalProjectedIncomePaise == 0L

    companion object {
        fun empty(
            horizon: PassbookForecastHorizon,
            includeRecurringIncome: Boolean = false,
            startingLiquidBalancePaise: Long? = null,
        ): PassbookHorizonForecast =
            PassbookHorizonForecast(
                horizon = horizon,
                includeRecurringIncome = includeRecurringIncome,
                startingLiquidBalancePaise = startingLiquidBalancePaise,
            )
    }
}

/**
 * Cached offline forward cashflow projection across 30-day, 60-day, and 90-day horizons
 * in both conservative bills-only mode and optional inferred recurring income mode.
 */
data class PassbookForwardCashflowSummary(
    val startingLiquidBalancePaise: Long? = null,
    val inferredMonthlyIncomePaise: Long = 0L,
    val billsOnlyByHorizon: Map<PassbookForecastHorizon, PassbookHorizonForecast> = emptyMap(),
    val withIncomeByHorizon: Map<PassbookForecastHorizon, PassbookHorizonForecast> = emptyMap(),
) {
    val hasInferredIncomeBaseline: Boolean
        get() = inferredMonthlyIncomePaise > 0L

    val billsOnly30d: PassbookHorizonForecast
        get() =
            billsOnlyByHorizon[PassbookForecastHorizon.DAYS_30]
                ?: PassbookHorizonForecast.empty(
                    horizon = PassbookForecastHorizon.DAYS_30,
                    includeRecurringIncome = false,
                    startingLiquidBalancePaise = startingLiquidBalancePaise,
                )

    val upcoming30dObligationsPaise: Long
        get() = billsOnly30d.totalProjectedBillsPaise

    val upcoming30dObligationCount: Int
        get() = billsOnly30d.billCount

    val overdueBillsPaise: Long
        get() = billsOnly30d.overdueBillsPaise

    val overdueBillCount: Int
        get() = billsOnly30d.overdueBillCount

    val safeToSpend30dPaise: Long?
        get() = billsOnly30d.endingLiquidBalancePaise

    val hasSafeToSpendShortfall: Boolean
        get() = safeToSpend30dPaise != null && safeToSpend30dPaise!! < 0L

    fun forecastFor(
        horizon: PassbookForecastHorizon,
        includeRecurringIncome: Boolean,
    ): PassbookHorizonForecast {
        val map = if (includeRecurringIncome) withIncomeByHorizon else billsOnlyByHorizon
        return map[horizon]
            ?: PassbookHorizonForecast.empty(
                horizon = horizon,
                includeRecurringIncome = includeRecurringIncome,
                startingLiquidBalancePaise = startingLiquidBalancePaise,
            )
    }

    companion object {
        val EMPTY = PassbookForwardCashflowSummary()
    }
}

/**
 * Input bundle for [PassbookForwardCashflowCalculator.computeForecast].
 */
data class PassbookForwardCashflowInput(
    val accounts: List<FinancialAccountRef>,
    val hiddenAccountIds: Set<String> = emptySet(),
    val selectedAccountId: String? = null,
    val openUpcomingMandates: List<FinancialTransaction> = emptyList(),
    val recurringBills: List<PassbookRecurringBillItem> = emptyList(),
    val cardBillDueByAccountId: Map<String, CardBillDueSummary> = emptyMap(),
    val settledActivity: List<FinancialTransaction> = emptyList(),
    val excludedIncomeSmsIds: Set<String> = emptySet(),
    val linkedRefundTransactionIds: Set<String> = emptySet(),
    val referenceTimeMillis: Long = System.currentTimeMillis(),
    val zoneId: ZoneId = INDIA_ZONE,
    val manualRecurringTemplates: List<ManualRecurringTemplate> = emptyList(),
    val processedOccurrenceKeys: Set<String> = emptySet(),
    val offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
    val transactionAnnotations: Map<String, TransactionAnnotation> = emptyMap(),
    val compiledRuleIndex: CompiledMerchantRuleIndex = CompiledMerchantRuleIndex.EMPTY,
) {
    companion object {
        val INDIA_ZONE: ZoneId = ZoneId.of("Asia/Kolkata")
    }
}

/**
 * Pure, deterministic, 100% offline forward cashflow calculator.
 *
 * Projects 30-day, 60-day, and 90-day obligations from local Passbook state:
 * - Open AutoPay mandates (`MandateLifecycleStatus.OPEN`)
 * - Active recurring commitments (`projectedNextDebitEpochMillis`) expanded across horizons
 *   via [PassbookRecurringCadence] and deduplicated against open mandates on the same due date
 * - Credit card bill dues (`cardBillDueByAccountId`)
 *
 * Optionally includes a conservative inferred recurring monthly income baseline from settled
 * [countsTowardPassbookIncome] credits, defaulting to bills-only mode.
 */
object PassbookForwardCashflowCalculator {
    private const val MAX_INCOME_BASELINE_MONTHS = 3
    private const val MAX_RECURRING_EXPANSION_STEPS = 4_000

    fun computeForecast(input: PassbookForwardCashflowInput): PassbookForwardCashflowSummary {
        val today = forecastLocalDateOf(input.referenceTimeMillis, input.zoneId)
        val visibleAccounts = input.accounts.filterNot { it.accountId in input.hiddenAccountIds }
        val selectedAccount =
            input.selectedAccountId?.let { targetId ->
                visibleAccounts.firstOrNull { it.accountId == targetId }
            }
        val startingLiquidBalance = resolveStartingLiquidBalance(visibleAccounts, input.selectedAccountId)
        val incomeBaseline = inferRecurringIncomeBaseline(input = input, today = today)
        val maxWindowEnd = today.plusDays(PassbookForecastHorizon.DAYS_90.days.toLong())
        val allBillsUpTo90d = collectDeduplicatedBills(input, selectedAccount, today, maxWindowEnd)
        val allManualCreditsUpTo90d =
            PassbookManualRecurringForecastSupport.collectManualRecurringCredits(input, today, maxWindowEnd)
        val manualMonthlyCreditPaise =
            PassbookManualRecurringForecastSupport.computeManualMonthlyCreditEquivalentPaise(input)

        val billsOnlyMap = LinkedHashMap<PassbookForecastHorizon, PassbookHorizonForecast>(3)
        val withIncomeMap = LinkedHashMap<PassbookForecastHorizon, PassbookHorizonForecast>(3)
        for (horizon in PassbookForecastHorizon.entries) {
            val windowEnd = today.plusDays(horizon.days.toLong())
            val horizonBills = allBillsUpTo90d.filter { !it.dueDate.isAfter(windowEnd) }
            val horizonManualCreditsByMonth =
                allManualCreditsUpTo90d
                    .filter { !it.first.isAfter(windowEnd) }
                    .groupBy { YearMonth.from(it.first) }
                    .mapValues { (_, entries) -> entries.sumOf { it.second } }
            billsOnlyMap[horizon] =
                buildHorizonForecast(
                    horizon = horizon,
                    includeRecurringIncome = false,
                    startingLiquidBalancePaise = startingLiquidBalance,
                    bills = horizonBills,
                    incomeBaseline = incomeBaseline,
                    manualCreditsByMonth = emptyMap(),
                    today = today,
                    zoneId = input.zoneId,
                )
            withIncomeMap[horizon] =
                buildHorizonForecast(
                    horizon = horizon,
                    includeRecurringIncome = true,
                    startingLiquidBalancePaise = startingLiquidBalance,
                    bills = horizonBills,
                    incomeBaseline = incomeBaseline,
                    manualCreditsByMonth = horizonManualCreditsByMonth,
                    today = today,
                    zoneId = input.zoneId,
                )
        }

        return PassbookForwardCashflowSummary(
            startingLiquidBalancePaise = startingLiquidBalance,
            inferredMonthlyIncomePaise = incomeBaseline.monthlyIncomePaise + manualMonthlyCreditPaise,
            billsOnlyByHorizon = billsOnlyMap,
            withIncomeByHorizon = withIncomeMap,
        )
    }

    private fun resolveStartingLiquidBalance(
        visibleAccounts: List<FinancialAccountRef>,
        selectedAccountId: String?,
    ): Long? {
        val scopedAccounts =
            if (selectedAccountId != null) {
                visibleAccounts.filter { it.accountId == selectedAccountId }
            } else {
                visibleAccounts
            }
        val reportingLiquidAccounts =
            scopedAccounts.filter { account ->
                val isLiquidKind =
                    account.accountKind == AccountKind.BANK_ACCOUNT || account.accountKind == AccountKind.WALLET
                val isUnconfiguredCashWallet =
                    account.accountId == MANUAL_CASH_ACCOUNT_ID && account.reportedBalancePaise == null
                isLiquidKind && !isUnconfiguredCashWallet && account.reportedBalancePaise != null
            }
        return if (reportingLiquidAccounts.isNotEmpty()) {
            reportingLiquidAccounts.sumOf { it.reportedBalancePaise ?: 0L }
        } else {
            null
        }
    }

    private fun collectDeduplicatedBills(
        input: PassbookForwardCashflowInput,
        selectedAccount: FinancialAccountRef?,
        today: LocalDate,
        windowEnd: LocalDate,
    ): List<PassbookForecastBillItem> {
        val bills = mutableListOf<PassbookForecastBillItem>()
        val mandateKeysByDate =
            appendOpenMandateBills(
                input = input,
                today = today,
                windowEnd = windowEnd,
                target = bills,
            )
        val scope = buildRecurringAccountScope(input, selectedAccount)
        appendExpandedRecurringBills(
            input = input,
            scope = scope,
            mandateKeysByDate = mandateKeysByDate,
            dateRange = today..windowEnd,
            target = bills,
        )
        PassbookManualRecurringForecastSupport.appendManualRecurringDebitBills(
            input = input,
            today = today,
            windowEnd = windowEnd,
            target = bills,
        )
        appendCardDueBills(
            input = input,
            today = today,
            windowEnd = windowEnd,
            target = bills,
        )
        return bills.sortedWith(
            compareBy<PassbookForecastBillItem> { it.dueDate }
                .thenBy { it.source.ordinal }
                .thenByDescending { it.amountPaise }
                .thenBy { it.title.lowercase(Locale.ROOT) }
                .thenBy { it.id },
        )
    }

    private fun appendOpenMandateBills(
        input: PassbookForwardCashflowInput,
        today: LocalDate,
        windowEnd: LocalDate,
        target: MutableList<PassbookForecastBillItem>,
    ): Map<LocalDate, List<String>> {
        val mandateKeysByDate = HashMap<LocalDate, MutableList<String>>()
        input.openUpcomingMandates
            .asSequence()
            .filter { it.mandateStatus == MandateLifecycleStatus.OPEN }
            .filter { it.amountPaise > 0L }
            .filter { it.accountId !in input.hiddenAccountIds }
            .filter { input.selectedAccountId == null || it.accountId == input.selectedAccountId }
            .forEach { mandate ->
                val annotation = input.transactionAnnotations[mandate.id]
                val actions = input.compiledRuleIndex.resolveActions(mandate)
                if (PassbookMerchantRuleEngine.isExcludedByAnnotationOrRule(annotation, actions)) return@forEach
                val amountInrPaise =
                    PassbookOfflineFxResolver.resolveInrPaise(
                        transaction = mandate,
                        annotation = annotation,
                        offlineFxRates = input.offlineFxRates,
                    ) ?: return@forEach
                if (amountInrPaise <= 0L) return@forEach
                val dueEpoch = mandate.scheduledDebitEpochMillis ?: mandate.occurredAtEpochMillis
                val dueDate = forecastLocalDateOf(dueEpoch, input.zoneId)
                if (dueDate.isAfter(windowEnd)) return@forEach
                val renameTarget = actions?.normalizedRenameMerchantTo
                val effectiveTitle = renameTarget ?: mandate.merchantDisplayName
                val normalizedKey =
                    renameTarget
                        ?.let(PassbookMonthlyBudgetEntity::normalizeMerchantKey)
                        ?.takeIf { it.isNotEmpty() }
                        ?: normalizeMerchantRuleKey(mandate.merchantNormalized)
                mandateKeysByDate.getOrPut(dueDate) { mutableListOf() }.add(normalizedKey)
                target.add(
                    PassbookForecastBillItem(
                        id = "mandate:${mandate.id}",
                        source = PassbookCalendarBillSource.UPCOMING_MANDATE,
                        dueDate = dueDate,
                        title = effectiveTitle,
                        amountPaise = amountInrPaise,
                        accountId = mandate.accountId,
                        accountLast4 = mandate.last4,
                        isOverdue = dueDate.isBefore(today),
                    ),
                )
            }
        return mandateKeysByDate
    }

    private fun appendExpandedRecurringBills(
        input: PassbookForwardCashflowInput,
        scope: RecurringAccountScope,
        mandateKeysByDate: Map<LocalDate, List<String>>,
        dateRange: ClosedRange<LocalDate>,
        target: MutableList<PassbookForecastBillItem>,
    ) {
        input.recurringBills
            .asSequence()
            .filter { it.manualTemplateId == null }
            .filter { it.isActiveCommitment && it.projectedNextDebitEpochMillis != null && it.amountPaise > 0L }
            .filter { item -> matchesRecurringAccountScope(item, scope) }
            .forEach { item ->
                val occurrences =
                    expandRecurringDatesInWindow(
                        firstDueDate = forecastLocalDateOf(item.projectedNextDebitEpochMillis!!, input.zoneId),
                        cadence = item.cadence,
                        remainingInstallments = item.remainingInstallments,
                        today = dateRange.start,
                        windowEnd = dateRange.endInclusive,
                    )
                occurrences.forEach { dueDate ->
                    val existingMandates = mandateKeysByDate[dueDate].orEmpty()
                    val isDuplicateOfMandate =
                        existingMandates.any { mandateKey ->
                            mandateKey == item.merchantKey ||
                                MerchantNormalizer.areNormalizedEquivalent(mandateKey, item.merchantKey)
                        }
                    if (isDuplicateOfMandate) return@forEach
                    target.add(
                        PassbookForecastBillItem(
                            id = "recurring:${item.merchantKey}:$dueDate",
                            source = PassbookCalendarBillSource.RECURRING_COMMITMENT,
                            dueDate = dueDate,
                            title = item.merchantDisplayName,
                            amountPaise = item.amountPaise,
                            accountId = item.accountId,
                            accountLast4 = item.accountLast4,
                        ),
                    )
                }
            }
    }

    internal fun expandRecurringDatesInWindow(
        firstDueDate: LocalDate,
        cadence: PassbookRecurringCadence,
        remainingInstallments: Int?,
        today: LocalDate,
        windowEnd: LocalDate,
    ): List<LocalDate> {
        if (remainingInstallments != null && remainingInstallments <= 0) return emptyList()
        if (!cadence.isPeriodic) {
            return if (!firstDueDate.isBefore(today) && !firstDueDate.isAfter(windowEnd)) {
                listOf(firstDueDate)
            } else {
                emptyList()
            }
        }
        val dates = mutableListOf<LocalDate>()
        var stepIndex = 0
        var upcomingCount = 0
        val maxInstallments = remainingInstallments ?: Int.MAX_VALUE
        while (stepIndex < MAX_RECURRING_EXPANSION_STEPS && upcomingCount < maxInstallments) {
            val cursor = PassbookManualRecurringScheduleEngine.advanceDueDate(firstDueDate, stepIndex, cadence)
            if (cursor.isAfter(windowEnd)) break
            if (!cursor.isBefore(today)) {
                dates.add(cursor)
                upcomingCount += 1
            }
            stepIndex += 1
        }
        return dates
    }

    private fun appendCardDueBills(
        input: PassbookForwardCashflowInput,
        today: LocalDate,
        windowEnd: LocalDate,
        target: MutableList<PassbookForecastBillItem>,
    ) {
        input.cardBillDueByAccountId.values
            .asSequence()
            .filter { it.dueEpochMillis > 0L && (it.remainingDuePaise ?: 0L) > 0L }
            .filter { it.accountId !in input.hiddenAccountIds }
            .filter { input.selectedAccountId == null || it.accountId == input.selectedAccountId }
            .forEach { cardDue ->
                val dueDate = forecastLocalDateOf(cardDue.dueEpochMillis, input.zoneId)
                if (dueDate.isAfter(windowEnd)) return@forEach
                target.add(
                    PassbookForecastBillItem(
                        id = "card_bill:${cardDue.accountId}:${cardDue.reminderId}",
                        source = PassbookCalendarBillSource.CARD_BILL_DUE,
                        dueDate = dueDate,
                        title = cardDue.providerName,
                        amountPaise = cardDue.remainingDuePaise ?: 0L,
                        accountId = cardDue.accountId,
                        accountLast4 = cardDue.maskedLast4,
                        isOverdue = dueDate.isBefore(today),
                    ),
                )
            }
    }

    private fun inferRecurringIncomeBaseline(
        input: PassbookForwardCashflowInput,
        today: LocalDate,
    ): InferredIncomeBaseline {
        val currentMonth = YearMonth.from(today)
        val incomeByMonth = LinkedHashMap<YearMonth, Long>()
        input.settledActivity
            .asSequence()
            .filter { isEligibleIncomeCredit(it, input) }
            .forEach { txn ->
                val incomeInrPaise =
                    PassbookOfflineFxResolver.resolveInrPaise(
                        transaction = txn,
                        annotation = input.transactionAnnotations[txn.id],
                        offlineFxRates = input.offlineFxRates,
                    ) ?: return@forEach
                if (incomeInrPaise <= 0L) return@forEach
                val ym = YearMonth.from(forecastLocalDateOf(txn.occurredAtEpochMillis, input.zoneId))
                incomeByMonth[ym] = (incomeByMonth[ym] ?: 0L) + incomeInrPaise
            }
        if (incomeByMonth.isEmpty()) {
            return InferredIncomeBaseline(
                monthlyIncomePaise = 0L,
                settledInCurrentMonth = false,
            )
        }
        val recentAmounts =
            incomeByMonth.entries
                .sortedBy { it.key }
                .takeLast(MAX_INCOME_BASELINE_MONTHS)
                .map { it.value }
        return InferredIncomeBaseline(
            monthlyIncomePaise = computeConservativeMonthlyBaseline(recentAmounts),
            settledInCurrentMonth = incomeByMonth.containsKey(currentMonth),
        )
    }

    @Suppress("LongParameterList")
    private fun buildHorizonForecast(
        horizon: PassbookForecastHorizon,
        includeRecurringIncome: Boolean,
        startingLiquidBalancePaise: Long?,
        bills: List<PassbookForecastBillItem>,
        incomeBaseline: InferredIncomeBaseline,
        manualCreditsByMonth: Map<YearMonth, Long>,
        today: LocalDate,
        zoneId: ZoneId,
    ): PassbookHorizonForecast {
        val (overdueBills, upcomingBills) = bills.partition { it.isOverdue || it.dueDate.isBefore(today) }
        val overdueBillsPaise = overdueBills.sumOf { it.amountPaise }
        val overdueBillCount = overdueBills.size
        val billsByMonth = upcomingBills.groupBy { YearMonth.from(it.dueDate) }
        val incomeMonths = resolveForecastIncomeMonths(horizon, includeRecurringIncome, incomeBaseline, today)
        val manualIncomeMonths = if (includeRecurringIncome) manualCreditsByMonth.keys else emptySet()
        val allMonths = (billsByMonth.keys + incomeMonths + manualIncomeMonths).sorted()

        var runningBalance = startingLiquidBalancePaise?.let { it - overdueBillsPaise }
        var totalBills = overdueBillsPaise
        var totalIncome = 0L
        val monthlyPoints =
            allMonths.map { ym ->
                val monthBills = billsByMonth[ym].orEmpty()
                val monthBillsPaise = monthBills.sumOf { it.amountPaise }
                val inferredIncomePaise = if (ym in incomeMonths) incomeBaseline.monthlyIncomePaise else 0L
                val manualIncomePaise = if (includeRecurringIncome) manualCreditsByMonth[ym] ?: 0L else 0L
                val monthIncomePaise = inferredIncomePaise + manualIncomePaise
                val netPaise = monthIncomePaise - monthBillsPaise
                totalBills += monthBillsPaise
                totalIncome += monthIncomePaise
                runningBalance = runningBalance?.let { it + netPaise }
                buildForecastMonthPoint(
                    ym = ym,
                    monthBillsPaise = monthBillsPaise,
                    monthIncomePaise = monthIncomePaise,
                    endingLiquidBalancePaise = runningBalance,
                    billCount = monthBills.size,
                    zoneId = zoneId,
                )
            }

        val netCashflow = totalIncome - totalBills
        return PassbookHorizonForecast(
            horizon = horizon,
            includeRecurringIncome = includeRecurringIncome,
            startingLiquidBalancePaise = startingLiquidBalancePaise,
            totalProjectedBillsPaise = totalBills,
            totalProjectedIncomePaise = totalIncome,
            netCashflowPaise = netCashflow,
            endingLiquidBalancePaise = startingLiquidBalancePaise?.let { it + netCashflow },
            billCount = bills.size,
            overdueBillsPaise = overdueBillsPaise,
            overdueBillCount = overdueBillCount,
            monthlyPoints = monthlyPoints,
            bills = bills,
        )
    }
}

private data class InferredIncomeBaseline(
    val monthlyIncomePaise: Long,
    val settledInCurrentMonth: Boolean,
)

private data class RecurringAccountScope(
    val hiddenAccountIds: Set<String>,
    val selectedAccountId: String?,
    val selectedAccount: FinancialAccountRef?,
    val visibleLast4s: Set<String>,
    val hiddenLast4s: Set<String>,
)

private fun buildRecurringAccountScope(
    input: PassbookForwardCashflowInput,
    selectedAccount: FinancialAccountRef?,
): RecurringAccountScope {
    val visibleLast4s =
        input.accounts
            .asSequence()
            .filterNot { it.accountId in input.hiddenAccountIds }
            .map { it.last4 }
            .filter { it.isNotBlank() }
            .toSet()
    val hiddenLast4s =
        input.accounts
            .asSequence()
            .filter { it.accountId in input.hiddenAccountIds }
            .map { it.last4 }
            .filter { it.isNotBlank() }
            .toSet()
    return RecurringAccountScope(
        hiddenAccountIds = input.hiddenAccountIds,
        selectedAccountId = input.selectedAccountId,
        selectedAccount = selectedAccount,
        visibleLast4s = visibleLast4s,
        hiddenLast4s = hiddenLast4s,
    )
}

private fun matchesRecurringAccountScope(
    item: PassbookRecurringBillItem,
    scope: RecurringAccountScope,
): Boolean {
    if (item.accountId.isNotBlank()) {
        if (item.accountId in scope.hiddenAccountIds) return false
        return scope.selectedAccountId == null || item.accountId == scope.selectedAccountId
    }
    if (scope.selectedAccountId != null) {
        return scope.selectedAccount != null &&
            item.accountLast4.isNotBlank() &&
            item.accountLast4 == scope.selectedAccount.last4
    }
    if (
        item.accountLast4.isNotBlank() &&
        item.accountLast4 in scope.hiddenLast4s &&
        item.accountLast4 !in scope.visibleLast4s
    ) {
        return false
    }
    return true
}

private fun isEligibleIncomeCredit(
    txn: FinancialTransaction,
    input: PassbookForwardCashflowInput,
): Boolean {
    val withinScope =
        !isManualRecurringPostedTransaction(txn) &&
            txn.amountPaise > 0L &&
            txn.occurredAtEpochMillis <= input.referenceTimeMillis &&
            txn.accountId !in input.hiddenAccountIds &&
            (input.selectedAccountId == null || txn.accountId == input.selectedAccountId)
    return withinScope &&
        countsTowardPassbookIncome(txn, input.excludedIncomeSmsIds, input.linkedRefundTransactionIds)
}

private fun computeConservativeMonthlyBaseline(recentAmounts: List<Long>): Long {
    if (recentAmounts.isEmpty()) return 0L
    val sorted = recentAmounts.sorted()
    return when (sorted.size) {
        1 -> sorted[0]
        2 -> ((sorted[0] + sorted[1]).toDouble() / 2.0).roundToLong()
        else -> sorted[sorted.size / 2]
    }
}

private fun resolveForecastIncomeMonths(
    horizon: PassbookForecastHorizon,
    includeRecurringIncome: Boolean,
    incomeBaseline: InferredIncomeBaseline,
    today: LocalDate,
): Set<YearMonth> {
    if (!includeRecurringIncome || incomeBaseline.monthlyIncomePaise <= 0L) return emptySet()
    val firstIncomeMonth =
        if (incomeBaseline.settledInCurrentMonth) {
            YearMonth.from(today).plusMonths(1)
        } else {
            YearMonth.from(today)
        }
    return (0 until horizon.monthSpanCount)
        .map { offset -> firstIncomeMonth.plusMonths(offset.toLong()) }
        .toSet()
}

@Suppress("LongParameterList")
private fun buildForecastMonthPoint(
    ym: YearMonth,
    monthBillsPaise: Long,
    monthIncomePaise: Long,
    endingLiquidBalancePaise: Long?,
    billCount: Int,
    zoneId: ZoneId,
): PassbookForecastMonthPoint {
    val monthStartMillis =
        ym
            .atDay(1)
            .atStartOfDay(zoneId)
            .toInstant()
            .toEpochMilli()
    return PassbookForecastMonthPoint(
        yearMonth = ym,
        monthLabel = PassbookDateFormatters.formatMonthYear(monthStartMillis),
        projectedBillsPaise = monthBillsPaise,
        projectedIncomePaise = monthIncomePaise,
        netCashflowPaise = monthIncomePaise - monthBillsPaise,
        endingLiquidBalancePaise = endingLiquidBalancePaise,
        billCount = billCount,
    )
}

private fun forecastLocalDateOf(
    epochMillis: Long,
    zoneId: ZoneId,
): LocalDate = Instant.ofEpochMilli(epochMillis).atZone(zoneId).toLocalDate()
