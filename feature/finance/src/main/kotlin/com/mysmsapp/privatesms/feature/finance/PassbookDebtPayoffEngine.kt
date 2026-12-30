package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import java.math.BigInteger
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

enum class DebtPayoffStrategy {
    SNOWBALL,
    AVALANCHE,
}

enum class DebtAccountSource {
    MANUAL_LIABILITY,
    CREDIT_CARD_BILL,
}

data class DebtPayoffAccountInput(
    val accountId: String,
    val name: String,
    val balancePaise: Long,
    val aprBps: Int,
    val minimumMonthlyPaymentPaise: Long,
    val currencyCode: String = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
    val source: DebtAccountSource = DebtAccountSource.MANUAL_LIABILITY,
)

data class DebtPayoffAccountSchedule(
    val accountId: String,
    val name: String,
    val source: DebtAccountSource,
    val startingBalancePaise: Long,
    val aprBps: Int,
    val minimumMonthlyPaymentPaise: Long,
    val payoffMonthIndex: Int?,
    val totalInterestPaidPaise: Long,
    val totalPaidPaise: Long,
    val payoffOrder: Int?,
    val currencyCode: String = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
)

data class DebtPayoffPlanResult(
    val monthsToDebtFree: Int?,
    val debtFreeMonthKey: String?,
    val totalInterestPaidPaise: Long,
    val totalPaidPaise: Long,
    val interestSavedVsMinimumPaise: Long,
    val hasNegativeAmortization: Boolean,
    val negativeAmortizationAccountIds: Set<String>,
    val hitMaxMonthsCap: Boolean,
    val accountSchedules: List<DebtPayoffAccountSchedule>,
    val currencyCode: String = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
)

data class DebtPayoffZeroExtraBaselines(
    val snowball: DebtPayoffPlanResult,
    val avalanche: DebtPayoffPlanResult,
)

data class DebtPayoffComparison(
    val snowball: DebtPayoffPlanResult,
    val avalanche: DebtPayoffPlanResult,
    val avalancheInterestSavingsOverSnowballPaise: Long,
    val incompleteLiabilities: List<PassbookManualAccount>,
    val simulatedAccounts: List<DebtPayoffAccountInput>,
    val currencyCode: String = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
)

data class DebtPayoffInputPartition(
    val configuredInputs: List<DebtPayoffAccountInput>,
    val incompleteLiabilities: List<PassbookManualAccount>,
    val currencyCode: String = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
)

/**
 * Pure deterministic integer Snowball vs Avalanche debt payoff simulation engine.
 *
 * Uses paise and basis-point APR (`aprBps` in `0..10_000`) with [BigInteger] monthly interest
 * rounding and a strict 600-month amortization cap to prevent overflow or infinite loops.
 */
object PassbookDebtPayoffEngine {
    const val MAX_SIMULATION_MONTHS: Int = 600
    const val DEFAULT_CARD_BILL_APR_BPS: Int = 3600
    private const val MONTHLY_INTEREST_DENOMINATOR_LONG: Long = 120_000L
    private const val MONTHLY_INTEREST_HALF_UP_LONG: Long = 60_000L
    internal const val FAST_PATH_MAX_BALANCE_PAISE: Long =
        (Long.MAX_VALUE - MONTHLY_INTEREST_HALF_UP_LONG) / MAX_LIABILITY_APR_BPS
    private val MONTHLY_INTEREST_DENOMINATOR: BigInteger = BigInteger.valueOf(MONTHLY_INTEREST_DENOMINATOR_LONG)
    private val MONTHLY_INTEREST_HALF_UP: BigInteger = BigInteger.valueOf(MONTHLY_INTEREST_HALF_UP_LONG)
    private const val FALLBACK_CARD_MIN_DUE_PERCENT = 5L
    private const val MIN_FALLBACK_PAYMENT_PAISE = 100L

    fun availableCurrencyCodes(
        manualAccounts: List<PassbookManualAccount>,
        cardBillDues: Map<String, CardBillDueSummary> = emptyMap(),
    ): List<String> {
        val codes = LinkedHashSet<String>()
        manualAccounts
            .asSequence()
            .filter { !it.isHidden && it.side == PassbookManualAccountSide.LIABILITY && it.currentBalancePaise > 0L }
            .mapTo(codes) { InrCurrencyFormatter.normalizeCurrencyCode(it.currencyCode) }
        if (hasActiveCardBillDues(cardBillDues)) {
            codes += InrCurrencyFormatter.DEFAULT_CURRENCY_CODE
        }
        return sortCurrencyCodes(codes)
    }

    fun defaultCurrencyCode(
        manualAccounts: List<PassbookManualAccount>,
        includeCardBills: Boolean = false,
        cardBillDues: Map<String, CardBillDueSummary> = emptyMap(),
    ): String {
        val visibleLiabilities =
            manualAccounts.filter {
                !it.isHidden && it.side == PassbookManualAccountSide.LIABILITY && it.currentBalancePaise > 0L
            }
        return resolveTargetCurrencyCode(
            visibleLiabilities = visibleLiabilities,
            includeCardBills = includeCardBills,
            cardBillDues = cardBillDues,
            requestedCurrencyCode = null,
        )
    }

    fun buildInputs(
        manualAccounts: List<PassbookManualAccount>,
        includeCardBills: Boolean = false,
        cardBillDues: Map<String, CardBillDueSummary> = emptyMap(),
        cardBillSimulationAprBps: Int = DEFAULT_CARD_BILL_APR_BPS,
        currencyCode: String? = null,
    ): DebtPayoffInputPartition {
        val visibleLiabilities =
            manualAccounts
                .filter { !it.isHidden && it.side == PassbookManualAccountSide.LIABILITY && it.currentBalancePaise > 0L }
                .sortedWith(compareBy<PassbookManualAccount> { it.name.lowercase() }.thenBy { it.accountId })

        val targetCurrencyCode =
            resolveTargetCurrencyCode(
                visibleLiabilities = visibleLiabilities,
                includeCardBills = includeCardBills,
                cardBillDues = cardBillDues,
                requestedCurrencyCode = currencyCode,
            )

        val configured = ArrayList<DebtPayoffAccountInput>(visibleLiabilities.size + cardBillDues.size)
        val incomplete = ArrayList<PassbookManualAccount>()

        for (account in visibleLiabilities) {
            val configuredInput = toConfiguredManualDebtInput(account)
            if (configuredInput != null) {
                if (configuredInput.currencyCode == targetCurrencyCode) {
                    configured += configuredInput
                }
            } else {
                incomplete += account
            }
        }

        if (includeCardBills && cardBillDues.isNotEmpty() && targetCurrencyCode == InrCurrencyFormatter.DEFAULT_CURRENCY_CODE) {
            configured += buildCardBillInputs(cardBillDues, cardBillSimulationAprBps)
        }

        return DebtPayoffInputPartition(
            configuredInputs = configured,
            incompleteLiabilities = incomplete,
            currencyCode = targetCurrencyCode,
        )
    }

    private fun resolveTargetCurrencyCode(
        visibleLiabilities: List<PassbookManualAccount>,
        includeCardBills: Boolean,
        cardBillDues: Map<String, CardBillDueSummary>,
        requestedCurrencyCode: String?,
    ): String {
        val explicit = requestedCurrencyCode?.trim()?.takeIf { it.isNotEmpty() }
        if (explicit != null) {
            return InrCurrencyFormatter.normalizeCurrencyCode(explicit)
        }
        val configuredCurrencies = LinkedHashSet<String>()
        for (account in visibleLiabilities) {
            if (toConfiguredManualDebtInput(account) != null) {
                configuredCurrencies += InrCurrencyFormatter.normalizeCurrencyCode(account.currencyCode)
            }
        }
        if (includeCardBills && hasActiveCardBillDues(cardBillDues)) {
            configuredCurrencies += InrCurrencyFormatter.DEFAULT_CURRENCY_CODE
        }
        if (configuredCurrencies.isNotEmpty()) {
            return sortCurrencyCodes(configuredCurrencies).first()
        }
        val effectiveCardDues = if (includeCardBills) cardBillDues else emptyMap()
        return availableCurrencyCodes(visibleLiabilities, effectiveCardDues).firstOrNull()
            ?: InrCurrencyFormatter.DEFAULT_CURRENCY_CODE
    }

    private fun toConfiguredManualDebtInput(account: PassbookManualAccount): DebtPayoffAccountInput? {
        val apr = account.aprBps ?: return null
        val minPayment = account.minimumMonthlyPaymentPaise ?: return null
        if (apr !in MIN_LIABILITY_APR_BPS..MAX_LIABILITY_APR_BPS || minPayment <= 0L) return null
        return DebtPayoffAccountInput(
            accountId = account.accountId,
            name = account.name,
            balancePaise = account.currentBalancePaise,
            aprBps = apr,
            minimumMonthlyPaymentPaise = minPayment,
            currencyCode = InrCurrencyFormatter.normalizeCurrencyCode(account.currencyCode),
            source = DebtAccountSource.MANUAL_LIABILITY,
        )
    }

    private fun buildCardBillInputs(
        cardBillDues: Map<String, CardBillDueSummary>,
        cardBillSimulationAprBps: Int,
    ): List<DebtPayoffAccountInput> {
        val safeCardApr = cardBillSimulationAprBps.coerceIn(MIN_LIABILITY_APR_BPS, MAX_LIABILITY_APR_BPS)
        return cardBillDues.values
            .sortedWith(compareBy<CardBillDueSummary> { it.providerName.lowercase() }.thenBy { it.accountId })
            .mapNotNull { bill ->
                val balancePaise = (bill.remainingDuePaise ?: bill.totalDuePaise) ?: 0L
                if (balancePaise <= 0L) return@mapNotNull null
                val fallbackMin =
                    ((balancePaise * FALLBACK_CARD_MIN_DUE_PERCENT) / 100L).coerceAtLeast(MIN_FALLBACK_PAYMENT_PAISE)
                val minPaymentPaise = bill.minimumDuePaise?.takeIf { it > 0L } ?: minOf(balancePaise, fallbackMin)
                DebtPayoffAccountInput(
                    accountId = "card_bill_${bill.accountId}",
                    name = "${bill.providerName} ••${bill.maskedLast4}",
                    balancePaise = balancePaise,
                    aprBps = safeCardApr,
                    minimumMonthlyPaymentPaise = minPaymentPaise,
                    currencyCode = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
                    source = DebtAccountSource.CREDIT_CARD_BILL,
                )
            }
    }

    @Suppress("LongParameterList")
    fun compareStrategies(
        manualAccounts: List<PassbookManualAccount>,
        extraMonthlyPaymentPaise: Long,
        referenceTimeMillis: Long,
        includeCardBills: Boolean = false,
        cardBillDues: Map<String, CardBillDueSummary> = emptyMap(),
        cardBillSimulationAprBps: Int = DEFAULT_CARD_BILL_APR_BPS,
        zoneId: ZoneId = ZoneId.systemDefault(),
        currencyCode: String? = null,
        zeroExtraBaselines: DebtPayoffZeroExtraBaselines? = null,
    ): DebtPayoffComparison {
        val partition =
            buildInputs(
                manualAccounts = manualAccounts,
                includeCardBills = includeCardBills,
                cardBillDues = cardBillDues,
                cardBillSimulationAprBps = cardBillSimulationAprBps,
                currencyCode = currencyCode,
            )
        val safeExtra = extraMonthlyPaymentPaise.coerceAtLeast(0L)
        val snowball =
            simulate(
                accounts = partition.configuredInputs,
                strategy = DebtPayoffStrategy.SNOWBALL,
                extraMonthlyPaymentPaise = safeExtra,
                referenceTimeMillis = referenceTimeMillis,
                zoneId = zoneId,
                currencyCode = partition.currencyCode,
                zeroExtraBaseline = zeroExtraBaselines?.snowball,
            )
        val avalanche =
            simulate(
                accounts = partition.configuredInputs,
                strategy = DebtPayoffStrategy.AVALANCHE,
                extraMonthlyPaymentPaise = safeExtra,
                referenceTimeMillis = referenceTimeMillis,
                zoneId = zoneId,
                currencyCode = partition.currencyCode,
                zeroExtraBaseline = zeroExtraBaselines?.avalanche,
            )
        val avalancheSavings =
            if (!snowball.hasNegativeAmortization && !avalanche.hasNegativeAmortization) {
                (snowball.totalInterestPaidPaise - avalanche.totalInterestPaidPaise).coerceAtLeast(0L)
            } else {
                0L
            }
        return DebtPayoffComparison(
            snowball = snowball,
            avalanche = avalanche,
            avalancheInterestSavingsOverSnowballPaise = avalancheSavings,
            incompleteLiabilities = partition.incompleteLiabilities,
            simulatedAccounts = partition.configuredInputs,
            currencyCode = partition.currencyCode,
        )
    }

    @Suppress("LongParameterList")
    fun simulate(
        accounts: List<DebtPayoffAccountInput>,
        strategy: DebtPayoffStrategy,
        extraMonthlyPaymentPaise: Long,
        referenceTimeMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        currencyCode: String? = null,
        zeroExtraBaseline: DebtPayoffPlanResult? = null,
    ): DebtPayoffPlanResult {
        val safeExtra = extraMonthlyPaymentPaise.coerceAtLeast(0L)
        val normalizedValidInputs =
            accounts
                .filter {
                    it.balancePaise > 0L &&
                        it.aprBps in MIN_LIABILITY_APR_BPS..MAX_LIABILITY_APR_BPS &&
                        it.minimumMonthlyPaymentPaise >= 0L
                }.map { input ->
                    val normalized = InrCurrencyFormatter.normalizeCurrencyCode(input.currencyCode)
                    if (normalized == input.currencyCode) input else input.copy(currencyCode = normalized)
                }
        val targetCurrencyCode =
            currencyCode?.trim()?.takeIf { it.isNotEmpty() }?.let { InrCurrencyFormatter.normalizeCurrencyCode(it) }
                ?: sortCurrencyCodes(normalizedValidInputs.mapTo(LinkedHashSet()) { it.currencyCode }).firstOrNull()
                ?: InrCurrencyFormatter.DEFAULT_CURRENCY_CODE
        val activeInputs = normalizedValidInputs.filter { it.currencyCode == targetCurrencyCode }
        val baseMonth = YearMonth.from(Instant.ofEpochMilli(referenceTimeMillis).atZone(zoneId).toLocalDate())
        if (activeInputs.isEmpty()) {
            return emptyPlanResult(currencyCode = targetCurrencyCode)
        }
        if (safeExtra == 0L && zeroExtraBaseline != null) {
            return zeroExtraBaseline
        }
        val mainRun = runSimulationLoop(activeInputs, strategy, safeExtra, baseMonth, targetCurrencyCode)
        if (safeExtra == 0L || mainRun.hasNegativeAmortization) {
            return mainRun
        }
        val baselineRun = zeroExtraBaseline ?: runSimulationLoop(activeInputs, strategy, 0L, baseMonth, targetCurrencyCode)
        val interestSaved = (baselineRun.totalInterestPaidPaise - mainRun.totalInterestPaidPaise).coerceAtLeast(0L)
        return mainRun.copy(
            interestSavedVsMinimumPaise = interestSaved,
        )
    }

    private fun emptyPlanResult(currencyCode: String = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE): DebtPayoffPlanResult =
        DebtPayoffPlanResult(
            monthsToDebtFree = 0,
            debtFreeMonthKey = null,
            totalInterestPaidPaise = 0L,
            totalPaidPaise = 0L,
            interestSavedVsMinimumPaise = 0L,
            hasNegativeAmortization = false,
            negativeAmortizationAccountIds = emptySet(),
            hitMaxMonthsCap = false,
            accountSchedules = emptyList(),
            currencyCode = currencyCode,
        )

    internal fun computeMonthlyInterestPaise(
        balancePaise: Long,
        aprBps: Int,
    ): Long {
        if (balancePaise <= 0L || aprBps <= 0) return 0L
        if (aprBps <= MAX_LIABILITY_APR_BPS && balancePaise <= FAST_PATH_MAX_BALANCE_PAISE) {
            return (balancePaise * aprBps.toLong() + MONTHLY_INTEREST_HALF_UP_LONG) / MONTHLY_INTEREST_DENOMINATOR_LONG
        }
        val numerator =
            BigInteger
                .valueOf(balancePaise)
                .multiply(BigInteger.valueOf(aprBps.toLong()))
                .add(MONTHLY_INTEREST_HALF_UP)
        return numerator.divide(MONTHLY_INTEREST_DENOMINATOR).toLong()
    }
}

internal class MutableDebtState(
    val input: DebtPayoffAccountInput,
    var remainingBalancePaise: Long = input.balancePaise,
    var totalInterestPaidPaise: Long = 0L,
    var totalPaidPaise: Long = 0L,
    var payoffMonthIndex: Int? = null,
    var payoffOrder: Int? = null,
)

internal data class PaymentStepResult(
    val remainingBudget: Long,
    val nextPayoffOrder: Int,
)

private fun hasActiveCardBillDues(cardBillDues: Map<String, CardBillDueSummary>): Boolean =
    cardBillDues.values.any { ((it.remainingDuePaise ?: it.totalDuePaise) ?: 0L) > 0L }

private fun sortCurrencyCodes(codes: Collection<String>): List<String> =
    codes.sortedWith(
        compareBy<String> { it != InrCurrencyFormatter.DEFAULT_CURRENCY_CODE }
            .thenBy { it },
    )

private fun runSimulationLoop(
    inputs: List<DebtPayoffAccountInput>,
    strategy: DebtPayoffStrategy,
    extraMonthlyPaymentPaise: Long,
    baseMonth: YearMonth,
    currencyCode: String,
): DebtPayoffPlanResult {
    val states = inputs.map { MutableDebtState(it) }
    val totalMonthlyBudget = inputs.sumOf { it.minimumMonthlyPaymentPaise } + extraMonthlyPaymentPaise
    val negativeAmortizationIds = LinkedHashSet<String>()
    var nextPayoffOrder = 1
    var month = 0

    while (month < PassbookDebtPayoffEngine.MAX_SIMULATION_MONTHS && states.any { it.remainingBalancePaise > 0L }) {
        month++
        val active = states.filter { it.remainingBalancePaise > 0L }
        val monthInterestById = accrueMonthlyInterest(active, recordInterestById = month == 1)
        val afterMinimums =
            applyMinimumPayments(
                active = active,
                startingBudget = totalMonthlyBudget,
                month = month,
                nextPayoffOrder = nextPayoffOrder,
            )
        val afterExtra =
            applyPriorityExtraPayments(
                active = active,
                strategy = strategy,
                startingBudget = afterMinimums.remainingBudget,
                month = month,
                nextPayoffOrder = afterMinimums.nextPayoffOrder,
            )
        nextPayoffOrder = afterExtra.nextPayoffOrder

        if (
            month == 1 &&
            monthInterestById != null &&
            shouldStopForNegativeAmortization(
                active = active,
                states = states,
                monthInterestById = monthInterestById,
                totalMonthlyBudget = totalMonthlyBudget,
                negativeAmortizationIds = negativeAmortizationIds,
            )
        ) {
            break
        }
    }

    val allPaidOff = states.all { it.remainingBalancePaise == 0L }
    val hitCap = !allPaidOff && month >= PassbookDebtPayoffEngine.MAX_SIMULATION_MONTHS
    val monthsToDebtFree = if (allPaidOff) month else null
    return DebtPayoffPlanResult(
        monthsToDebtFree = monthsToDebtFree,
        debtFreeMonthKey = monthsToDebtFree?.let { baseMonth.plusMonths(it.toLong()).toString() },
        totalInterestPaidPaise = states.sumOf { it.totalInterestPaidPaise },
        totalPaidPaise = states.sumOf { it.totalPaidPaise },
        interestSavedVsMinimumPaise = 0L,
        hasNegativeAmortization = negativeAmortizationIds.isNotEmpty(),
        negativeAmortizationAccountIds = negativeAmortizationIds.toSet(),
        hitMaxMonthsCap = hitCap,
        accountSchedules = buildAccountSchedules(states),
        currencyCode = currencyCode,
    )
}

private fun shouldStopForNegativeAmortization(
    active: List<MutableDebtState>,
    states: List<MutableDebtState>,
    monthInterestById: Map<String, Long>,
    totalMonthlyBudget: Long,
    negativeAmortizationIds: MutableSet<String>,
): Boolean {
    detectNegativeAmortization(active, monthInterestById, negativeAmortizationIds)
    val totalFirstMonthInterest = monthInterestById.values.sum()
    if (totalMonthlyBudget <= totalFirstMonthInterest && states.any { it.remainingBalancePaise > 0L }) {
        active.forEach { negativeAmortizationIds += it.input.accountId }
        return true
    }
    return false
}

internal fun accrueMonthlyInterest(
    active: List<MutableDebtState>,
    recordInterestById: Boolean,
): Map<String, Long>? {
    val monthInterestById = if (recordInterestById) HashMap<String, Long>(active.size) else null
    for (debt in active) {
        val interest =
            PassbookDebtPayoffEngine.computeMonthlyInterestPaise(
                debt.remainingBalancePaise,
                debt.input.aprBps,
            )
        monthInterestById?.set(debt.input.accountId, interest)
        debt.remainingBalancePaise += interest
        debt.totalInterestPaidPaise += interest
    }
    return monthInterestById
}

private fun applyMinimumPayments(
    active: List<MutableDebtState>,
    startingBudget: Long,
    month: Int,
    nextPayoffOrder: Int,
): PaymentStepResult {
    var remainingBudget = startingBudget
    var order = nextPayoffOrder
    for (debt in active) {
        val dueMinimum = minOf(debt.remainingBalancePaise, debt.input.minimumMonthlyPaymentPaise)
        val paid = minOf(dueMinimum, remainingBudget)
        debt.remainingBalancePaise -= paid
        debt.totalPaidPaise += paid
        remainingBudget -= paid
        if (debt.remainingBalancePaise == 0L && debt.payoffMonthIndex == null) {
            debt.payoffMonthIndex = month
            debt.payoffOrder = order++
        }
    }
    return PaymentStepResult(remainingBudget = remainingBudget, nextPayoffOrder = order)
}

internal fun applyPriorityExtraPayments(
    active: List<MutableDebtState>,
    strategy: DebtPayoffStrategy,
    startingBudget: Long,
    month: Int,
    nextPayoffOrder: Int,
): PaymentStepResult {
    if (startingBudget <= 0L) {
        return PaymentStepResult(remainingBudget = startingBudget, nextPayoffOrder = nextPayoffOrder)
    }
    var remainingBudget = startingBudget
    var order = nextPayoffOrder
    val prioritized = sortByStrategy(active.filter { it.remainingBalancePaise > 0L }, strategy)
    for (debt in prioritized) {
        if (remainingBudget <= 0L) break
        val applied = minOf(debt.remainingBalancePaise, remainingBudget)
        debt.remainingBalancePaise -= applied
        debt.totalPaidPaise += applied
        remainingBudget -= applied
        if (debt.remainingBalancePaise == 0L && debt.payoffMonthIndex == null) {
            debt.payoffMonthIndex = month
            debt.payoffOrder = order++
        }
    }
    return PaymentStepResult(remainingBudget = remainingBudget, nextPayoffOrder = order)
}

private fun buildAccountSchedules(states: List<MutableDebtState>): List<DebtPayoffAccountSchedule> =
    states
        .sortedWith(
            compareBy<MutableDebtState> { it.payoffOrder ?: Int.MAX_VALUE }
                .thenBy { it.input.name.lowercase() }
                .thenBy { it.input.accountId },
        ).map { debt ->
            DebtPayoffAccountSchedule(
                accountId = debt.input.accountId,
                name = debt.input.name,
                source = debt.input.source,
                startingBalancePaise = debt.input.balancePaise,
                aprBps = debt.input.aprBps,
                minimumMonthlyPaymentPaise = debt.input.minimumMonthlyPaymentPaise,
                payoffMonthIndex = debt.payoffMonthIndex,
                totalInterestPaidPaise = debt.totalInterestPaidPaise,
                totalPaidPaise = debt.totalPaidPaise,
                payoffOrder = debt.payoffOrder,
                currencyCode = InrCurrencyFormatter.normalizeCurrencyCode(debt.input.currencyCode),
            )
        }

private fun detectNegativeAmortization(
    active: List<MutableDebtState>,
    monthInterestById: Map<String, Long>,
    negativeAmortizationIds: MutableSet<String>,
) {
    for (debt in active) {
        val interest = monthInterestById[debt.input.accountId] ?: 0L
        if (debt.remainingBalancePaise >= debt.input.balancePaise && interest > 0L) {
            negativeAmortizationIds += debt.input.accountId
        }
    }
}

private fun sortByStrategy(
    debts: List<MutableDebtState>,
    strategy: DebtPayoffStrategy,
): List<MutableDebtState> =
    when (strategy) {
        DebtPayoffStrategy.SNOWBALL ->
            debts.sortedWith(
                compareBy<MutableDebtState> { it.remainingBalancePaise }
                    .thenByDescending { it.input.aprBps }
                    .thenBy { it.input.accountId },
            )
        DebtPayoffStrategy.AVALANCHE ->
            debts.sortedWith(
                compareByDescending<MutableDebtState> { it.input.aprBps }
                    .thenBy { it.remainingBalancePaise }
                    .thenBy { it.input.accountId },
            )
    }
