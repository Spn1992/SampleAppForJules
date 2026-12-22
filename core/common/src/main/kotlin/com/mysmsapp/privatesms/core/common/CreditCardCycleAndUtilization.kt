package com.mysmsapp.privatesms.core.common

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * Active statement billing cycle window for a credit card.
 */
data class BillingCycleWindow(
    val startInclusiveMillis: Long,
    val endExclusiveMillis: Long,
    val startDate: LocalDate,
    val endInclusiveDate: LocalDate,
    val isCustomCycle: Boolean,
)

/**
 * Computed credit card utilization snapshot.
 */
data class CreditCardUtilization(
    val effectiveTotalLimitPaise: Long,
    val usedAmountPaise: Long,
    val utilizationFraction: Float,
    val utilizationPercent: Int,
    val isInferredTotalLimit: Boolean,
)

/**
 * Deterministic offline calculator for per-card statement billing cycles (days 1..28,
 * falling back to the calendar month when unset).
 */
object CreditCardCycleCalculator {
    private const val MIN_CYCLE_DAY = 1
    private const val MAX_CYCLE_DAY = 28
    private val INDIA_ZONE: ZoneId = ZoneId.of("Asia/Kolkata")

    fun activeCycleWindow(
        referenceTimeEpochMillis: Long,
        billingCycleDay: Int?,
        zoneId: ZoneId = INDIA_ZONE,
    ): BillingCycleWindow {
        val refDate = Instant.ofEpochMilli(referenceTimeEpochMillis).atZone(zoneId).toLocalDate()
        val validDay = billingCycleDay?.takeIf { it in MIN_CYCLE_DAY..MAX_CYCLE_DAY }
        val startDate: LocalDate
        val nextStartDate: LocalDate
        val isCustomCycle: Boolean
        if (validDay == null) {
            startDate = refDate.withDayOfMonth(1)
            nextStartDate = startDate.plusMonths(1)
            isCustomCycle = false
        } else {
            if (refDate.dayOfMonth >= validDay) {
                startDate = refDate.withDayOfMonth(validDay)
                nextStartDate = startDate.plusMonths(1)
            } else {
                nextStartDate = refDate.withDayOfMonth(validDay)
                startDate = nextStartDate.minusMonths(1)
            }
            isCustomCycle = true
        }
        val endInclusiveDate = nextStartDate.minusDays(1)
        val startInclusiveMillis = startDate.atStartOfDay(zoneId).toInstant().toEpochMilli()
        val endExclusiveMillis = nextStartDate.atStartOfDay(zoneId).toInstant().toEpochMilli()
        return BillingCycleWindow(
            startInclusiveMillis = startInclusiveMillis,
            endExclusiveMillis = endExclusiveMillis,
            startDate = startDate,
            endInclusiveDate = endInclusiveDate,
            isCustomCycle = isCustomCycle,
        )
    }

    fun endInclusiveEpochMillis(
        window: BillingCycleWindow,
        zoneId: ZoneId = INDIA_ZONE,
    ): Long =
        window.endInclusiveDate
            .atStartOfDay(zoneId)
            .toInstant()
            .toEpochMilli()
}

/**
 * Deterministic offline calculator for credit card utilization from explicit or inferred
 * total credit limits, available credit limits, cycle spend, and statement bill-due balances.
 */
object CreditCardUtilizationCalculator {
    fun compute(
        totalCreditLimitPaise: Long?,
        availableCreditLimitPaise: Long?,
        cycleTotalSpendPaise: Long,
        billDuePaise: Long? = null,
    ): CreditCardUtilization? {
        val safeCycleSpend = cycleTotalSpendPaise.coerceAtLeast(0L)
        val safeBillDue = billDuePaise?.coerceAtLeast(0L) ?: 0L

        val effectiveTotal: Long
        val usedAmount: Long
        val isInferred: Boolean

        if (totalCreditLimitPaise != null && totalCreditLimitPaise > 0L) {
            effectiveTotal = totalCreditLimitPaise
            usedAmount =
                if (availableCreditLimitPaise != null) {
                    (totalCreditLimitPaise - availableCreditLimitPaise).coerceAtLeast(0L)
                } else {
                    safeCycleSpend
                }
            isInferred = false
        } else if (availableCreditLimitPaise != null && availableCreditLimitPaise >= 0L) {
            val fallbackUsed = maxOf(safeCycleSpend, safeBillDue)
            if (fallbackUsed <= 0L) return null
            effectiveTotal = availableCreditLimitPaise + fallbackUsed
            if (effectiveTotal <= 0L) return null
            usedAmount = fallbackUsed
            isInferred = true
        } else {
            return null
        }

        val ratio = usedAmount.toDouble() / effectiveTotal.toDouble()
        val percent = (ratio * 100.0).roundToInt().coerceAtLeast(0)
        val fraction = ratio.toFloat().coerceIn(0f, 1f)
        return CreditCardUtilization(
            effectiveTotalLimitPaise = effectiveTotal,
            usedAmountPaise = usedAmount,
            utilizationFraction = fraction,
            utilizationPercent = percent,
            isInferredTotalLimit = isInferred,
        )
    }
}
