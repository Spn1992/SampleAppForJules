package com.mysmsapp.privatesms.feature.finance

import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import java.util.Locale

data class PassbookSplitParticipantInput(
    val id: String,
    val isSelf: Boolean = false,
    val name: String,
    val existingIouId: String? = null,
    val exactAmountPaise: Long? = null,
    /** Percentage expressed in basis points (100 bps = 1.00%, 10_000 bps = 100.00%). */
    val percentageBasisPoints: Long? = null,
    /** Share weight scaled by [PassbookBillSplitCalculator.SHARE_WEIGHT_SCALE] (100 = 1.00 share). */
    val shareWeightUnits: Long? = null,
)

data class PassbookSplitAllocation(
    val participantId: String,
    val isSelf: Boolean,
    val counterpartyName: String,
    val existingIouId: String?,
    val amountPaise: Long,
)

enum class PassbookSplitValidationError {
    INVALID_TOTAL_AMOUNT,
    NO_COUNTERPARTIES,
    EMPTY_COUNTERPARTY_NAME,
    DUPLICATE_COUNTERPARTY,
    INVALID_EXACT_AMOUNT,
    EXACT_SUM_MISMATCH,
    INVALID_PERCENTAGE,
    PERCENTAGE_SUM_MISMATCH,
    INVALID_SHARES,
    NON_POSITIVE_COUNTERPARTY_SHARE,
}

sealed interface PassbookSplitCalculationResult {
    data class Valid(
        val mode: PassbookSplitMode,
        val totalAmountPaise: Long,
        val selfSharePaise: Long,
        val allocations: List<PassbookSplitAllocation>,
    ) : PassbookSplitCalculationResult {
        val counterpartyAllocations: List<PassbookSplitAllocation>
            get() = allocations.filterNot { it.isSelf }

        val counterpartyTotalPaise: Long
            get() = counterpartyAllocations.sumOf { it.amountPaise }
    }

    data class Invalid(
        val error: PassbookSplitValidationError,
        /** Signed delta: `assigned - total` for exact mode (positive = over-allocated, negative = under-allocated). */
        val differencePaise: Long = 0L,
        /** Signed delta: `assignedBps - 10_000` for percentage mode. */
        val differenceBasisPoints: Long = 0L,
    ) : PassbookSplitCalculationResult
}

/**
 * Pure-Kotlin deterministic multi-person bill split calculator supporting Equal, Exact,
 * Percentage, and Share modes with exact minor-unit (paise) conservation.
 */
object PassbookBillSplitCalculator {
    const val PERCENTAGE_TOTAL_BASIS_POINTS: Long = 10_000L
    const val SHARE_WEIGHT_SCALE: Long = 100L
    private const val PERCENTAGE_SCALE_DECIMALS = 2
    private const val SHARE_SCALE_DECIMALS = 2

    fun calculate(
        totalAmountPaise: Long,
        mode: PassbookSplitMode,
        participants: List<PassbookSplitParticipantInput>,
    ): PassbookSplitCalculationResult {
        if (totalAmountPaise <= 0L) {
            return PassbookSplitCalculationResult.Invalid(PassbookSplitValidationError.INVALID_TOTAL_AMOUNT)
        }
        val validationError = validateParticipants(participants)
        if (validationError != null) {
            return PassbookSplitCalculationResult.Invalid(validationError)
        }

        val rawAmountsResult =
            when (mode) {
                PassbookSplitMode.EQUAL -> computeEqualAmounts(totalAmountPaise, participants.size)
                PassbookSplitMode.EXACT -> computeExactAmounts(totalAmountPaise, participants)
                PassbookSplitMode.PERCENTAGE -> computePercentageAmounts(totalAmountPaise, participants)
                PassbookSplitMode.SHARES -> computeShareAmounts(totalAmountPaise, participants)
            }

        if (rawAmountsResult is RawAllocationResult.Error) {
            return PassbookSplitCalculationResult.Invalid(
                error = rawAmountsResult.error,
                differencePaise = rawAmountsResult.differencePaise,
                differenceBasisPoints = rawAmountsResult.differenceBasisPoints,
            )
        }

        val amounts = (rawAmountsResult as RawAllocationResult.Amounts).values
        val allocations =
            participants.mapIndexed { index, participant ->
                val displayName =
                    if (participant.isSelf) {
                        participant.name.trim().ifEmpty { "You" }
                    } else {
                        PassbookIouCalculator.sanitizeCounterpartyName(participant.name)
                    }
                PassbookSplitAllocation(
                    participantId = participant.id,
                    isSelf = participant.isSelf,
                    counterpartyName = displayName,
                    existingIouId = participant.existingIouId,
                    amountPaise = amounts[index],
                )
            }

        if (allocations.any { !it.isSelf && it.amountPaise <= 0L }) {
            return PassbookSplitCalculationResult.Invalid(
                PassbookSplitValidationError.NON_POSITIVE_COUNTERPARTY_SHARE,
            )
        }

        val selfSharePaise = allocations.filter { it.isSelf }.sumOf { it.amountPaise }
        return PassbookSplitCalculationResult.Valid(
            mode = mode,
            totalAmountPaise = totalAmountPaise,
            selfSharePaise = selfSharePaise,
            allocations = allocations,
        )
    }

    /**
     * Computes deterministic minor-unit allocations for [participants] under [mode] without
     * requiring non-blank or unique counterparty names, so UI mode switches can seed inputs
     * cleanly before participant names are filled in.
     */
    fun calculateAmountsIgnoringNames(
        totalAmountPaise: Long,
        mode: PassbookSplitMode,
        participants: List<PassbookSplitParticipantInput>,
    ): List<Long>? {
        if (totalAmountPaise <= 0L || participants.none { !it.isSelf }) {
            return null
        }
        val rawAmountsResult =
            when (mode) {
                PassbookSplitMode.EQUAL -> computeEqualAmounts(totalAmountPaise, participants.size)
                PassbookSplitMode.EXACT -> computeExactAmounts(totalAmountPaise, participants)
                PassbookSplitMode.PERCENTAGE -> computePercentageAmounts(totalAmountPaise, participants)
                PassbookSplitMode.SHARES -> computeShareAmounts(totalAmountPaise, participants)
            }
        val amounts = (rawAmountsResult as? RawAllocationResult.Amounts)?.values ?: return null
        if (amounts.size != participants.size) return null
        val hasNonPositiveCounterparty =
            participants.indices.any { index -> !participants[index].isSelf && amounts[index] <= 0L }
        return if (hasNonPositiveCounterparty) null else amounts
    }

    fun computeSelfSharePaise(
        totalAmountPaise: Long,
        counterpartyEntries: List<PassbookIouEntry>,
    ): Long {
        if (totalAmountPaise <= 0L) return 0L
        val friendsTotal = counterpartyEntries.sumOf { it.principalAmountPaise.coerceAtLeast(0L) }
        return (totalAmountPaise - friendsTotal).coerceAtLeast(0L)
    }

    /**
     * Parses a user-entered percentage string (e.g. `"25"`, `"33.33"`) into basis points
     * (`100` bps = `1.00%`). Returns `null` if invalid or negative or `> 100.00%`.
     */
    fun parsePercentageToBasisPoints(raw: String): Long? {
        val cleaned =
            raw
                .trim()
                .removeSuffix("%")
                .trim()
                .replace(",", "")
        if (cleaned.isEmpty()) return null
        val decimal = cleaned.toBigDecimalOrNull() ?: return null
        if (decimal < BigDecimal.ZERO || decimal > BigDecimal(100)) return null
        val scaled = decimal.movePointRight(PERCENTAGE_SCALE_DECIMALS).setScale(0, RoundingMode.HALF_UP)
        val bps = scaled.longValueExactOrNull() ?: return null
        return bps.takeIf { it in 0L..PERCENTAGE_TOTAL_BASIS_POINTS }
    }

    fun formatBasisPointsAsPercentage(basisPoints: Long): String {
        val clamped = basisPoints.coerceIn(0L, PERCENTAGE_TOTAL_BASIS_POINTS)
        val whole = clamped / 100L
        val frac = clamped % 100L
        return if (frac == 0L) {
            whole.toString()
        } else {
            val fracStr = frac.toString().padStart(2, '0').trimEnd('0')
            "$whole.$fracStr"
        }
    }

    /**
     * Parses a user-entered share weight (e.g. `"1"`, `"2"`, `"1.5"`) into scaled units
     * (`100` = `1.00` share). Returns `null` if invalid or non-positive.
     */
    fun parseShareWeightToUnits(raw: String): Long? {
        val cleaned = raw.trim().replace(",", "")
        if (cleaned.isEmpty()) return null
        val decimal = cleaned.toBigDecimalOrNull() ?: return null
        if (decimal < BigDecimal.ZERO) return null
        val scaled = decimal.movePointRight(SHARE_SCALE_DECIMALS).setScale(0, RoundingMode.HALF_UP)
        val units = scaled.longValueExactOrNull() ?: return null
        return units.takeIf { it >= 0L }
    }

    fun formatShareUnits(units: Long): String {
        val clamped = units.coerceAtLeast(0L)
        val whole = clamped / SHARE_WEIGHT_SCALE
        val frac = clamped % SHARE_WEIGHT_SCALE
        return if (frac == 0L) {
            whole.toString()
        } else {
            val fracStr = frac.toString().padStart(2, '0').trimEnd('0')
            "$whole.$fracStr"
        }
    }

    /**
     * Derives deterministic basis-point percentages summing to exactly [PERCENTAGE_TOTAL_BASIS_POINTS]
     * from saved participant minor-unit amounts so reopening a [PassbookSplitMode.PERCENTAGE] split
     * restores exact percentages.
     */
    fun derivePercentagesBasisPoints(
        totalAmountPaise: Long,
        amountsPaise: List<Long>,
    ): List<Long> {
        if (amountsPaise.isEmpty() || totalAmountPaise <= 0L) return emptyList()
        return distributeByWeights(
            targetTotal = PERCENTAGE_TOTAL_BASIS_POINTS,
            weights = amountsPaise.map { it.coerceAtLeast(0L) },
        )
    }

    /**
     * Derives compact integer share weights (scaled by [SHARE_WEIGHT_SCALE]) from saved participant
     * amounts by dividing by their greatest common divisor, capped to readable units.
     */
    fun deriveShareWeightsUnits(amountsPaise: List<Long>): List<Long> {
        if (amountsPaise.isEmpty()) return emptyList()
        val positive = amountsPaise.filter { it > 0L }
        if (positive.isEmpty()) return List(amountsPaise.size) { SHARE_WEIGHT_SCALE }
        val divisor = positive.reduce(::gcd).coerceAtLeast(1L)
        val reduced = amountsPaise.map { it.coerceAtLeast(0L) / divisor }
        return if (reduced.maxOrNull().let { it != null && it <= MAX_REDUCED_SHARE_VALUE }) {
            reduced.map { it * SHARE_WEIGHT_SCALE }
        } else {
            distributeByWeights(targetTotal = 100L, weights = amountsPaise.map { it.coerceAtLeast(0L) })
                .map { it.coerceAtLeast(1L) * SHARE_WEIGHT_SCALE }
        }
    }

    /**
     * Exact largest-remainder (Hamilton) allocation using [BigInteger] so rounding never drifts
     * or overflows and the returned amounts always sum to [targetTotal]. Ties break deterministically
     * by original participant index.
     */
    internal fun distributeByWeights(
        targetTotal: Long,
        weights: List<Long>,
    ): List<Long> {
        if (weights.isEmpty()) return emptyList()
        val totalWeight = weights.fold(BigInteger.ZERO) { acc, w -> acc + BigInteger.valueOf(w) }
        if (totalWeight <= BigInteger.ZERO) {
            return List(weights.size) { 0L }
        }
        val bigTarget = BigInteger.valueOf(targetTotal)
        val floors = LongArray(weights.size)
        val remainders = ArrayList<Pair<Int, BigInteger>>(weights.size)
        var assignedSum = 0L
        for (index in weights.indices) {
            val numerator = bigTarget * BigInteger.valueOf(weights[index])
            val divRem = numerator.divideAndRemainder(totalWeight)
            val floor = divRem[0].toLong()
            floors[index] = floor
            assignedSum += floor
            remainders += index to divRem[1]
        }
        val leftover = (targetTotal - assignedSum).toInt()
        if (leftover > 0) {
            remainders.sortWith(
                compareByDescending<Pair<Int, BigInteger>> { it.second }
                    .thenBy { it.first },
            )
            for (i in 0 until leftover.coerceAtMost(remainders.size)) {
                floors[remainders[i].first] += 1L
            }
        }
        return floors.toList()
    }

    private const val MAX_REDUCED_SHARE_VALUE = 100L
}

private fun validateParticipants(participants: List<PassbookSplitParticipantInput>): PassbookSplitValidationError? {
    val counterparties = participants.filterNot { it.isSelf }
    if (counterparties.isEmpty()) {
        return PassbookSplitValidationError.NO_COUNTERPARTIES
    }
    val seenKeys = HashSet<String>(counterparties.size)
    for (participant in counterparties) {
        val sanitized = PassbookIouCalculator.sanitizeCounterpartyName(participant.name)
        val normalizedKey = PassbookIouCalculator.normalizeCounterpartyKey(sanitized)
        if (sanitized.isEmpty() || normalizedKey.isEmpty()) {
            return PassbookSplitValidationError.EMPTY_COUNTERPARTY_NAME
        }
        if (!seenKeys.add(normalizedKey.lowercase(Locale.ROOT))) {
            return PassbookSplitValidationError.DUPLICATE_COUNTERPARTY
        }
    }
    return null
}

private fun computeEqualAmounts(
    totalAmountPaise: Long,
    participantCount: Int,
): RawAllocationResult {
    val base = totalAmountPaise / participantCount
    val remainder = (totalAmountPaise % participantCount).toInt()
    val amounts =
        List(participantCount) { index ->
            base + if (index < remainder) 1L else 0L
        }
    return RawAllocationResult.Amounts(amounts)
}

private fun computeExactAmounts(
    totalAmountPaise: Long,
    participants: List<PassbookSplitParticipantInput>,
): RawAllocationResult {
    val amounts = ArrayList<Long>(participants.size)
    var sum = 0L
    for (participant in participants) {
        val amount = participant.exactAmountPaise
        val invalidAmount = amount == null || amount < 0L
        val zeroCounterparty = !participant.isSelf && amount == 0L
        if (invalidAmount || zeroCounterparty) {
            return RawAllocationResult.Error(PassbookSplitValidationError.INVALID_EXACT_AMOUNT)
        }
        val validAmount = amount!!
        amounts += validAmount
        sum += validAmount
    }
    val diff = sum - totalAmountPaise
    if (diff != 0L) {
        return RawAllocationResult.Error(
            error = PassbookSplitValidationError.EXACT_SUM_MISMATCH,
            differencePaise = diff,
        )
    }
    return RawAllocationResult.Amounts(amounts)
}

private fun computePercentageAmounts(
    totalAmountPaise: Long,
    participants: List<PassbookSplitParticipantInput>,
): RawAllocationResult {
    val weights = ArrayList<Long>(participants.size)
    var sumBps = 0L
    for (participant in participants) {
        val bps = participant.percentageBasisPoints
        val outOfRange = bps == null || bps !in 0L..PassbookBillSplitCalculator.PERCENTAGE_TOTAL_BASIS_POINTS
        val zeroCounterparty = !participant.isSelf && bps == 0L
        if (outOfRange || zeroCounterparty) {
            return RawAllocationResult.Error(PassbookSplitValidationError.INVALID_PERCENTAGE)
        }
        val validBps = bps!!
        weights += validBps
        sumBps += validBps
    }
    val diffBps = sumBps - PassbookBillSplitCalculator.PERCENTAGE_TOTAL_BASIS_POINTS
    if (diffBps != 0L) {
        return RawAllocationResult.Error(
            error = PassbookSplitValidationError.PERCENTAGE_SUM_MISMATCH,
            differenceBasisPoints = diffBps,
        )
    }
    return RawAllocationResult.Amounts(
        PassbookBillSplitCalculator.distributeByWeights(targetTotal = totalAmountPaise, weights = weights),
    )
}

private fun computeShareAmounts(
    totalAmountPaise: Long,
    participants: List<PassbookSplitParticipantInput>,
): RawAllocationResult {
    val weights = ArrayList<Long>(participants.size)
    var totalWeight = 0L
    for (participant in participants) {
        val weight = participant.shareWeightUnits
        val invalidWeight = weight == null || weight < 0L
        val zeroCounterparty = !participant.isSelf && weight == 0L
        if (invalidWeight || zeroCounterparty) {
            return RawAllocationResult.Error(PassbookSplitValidationError.INVALID_SHARES)
        }
        val validWeight = weight!!
        weights += validWeight
        totalWeight += validWeight
    }
    if (totalWeight <= 0L) {
        return RawAllocationResult.Error(PassbookSplitValidationError.INVALID_SHARES)
    }
    return RawAllocationResult.Amounts(
        PassbookBillSplitCalculator.distributeByWeights(targetTotal = totalAmountPaise, weights = weights),
    )
}

private fun BigDecimal.longValueExactOrNull(): Long? =
    try {
        longValueExact()
    } catch (_: ArithmeticException) {
        null
    }

private tailrec fun gcd(
    a: Long,
    b: Long,
): Long = if (b == 0L) a else gcd(b, a % b)

private sealed interface RawAllocationResult {
    data class Amounts(
        val values: List<Long>,
    ) : RawAllocationResult

    data class Error(
        val error: PassbookSplitValidationError,
        val differencePaise: Long = 0L,
        val differenceBasisPoints: Long = 0L,
    ) : RawAllocationResult
}
