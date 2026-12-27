package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import java.math.BigInteger

/**
 * User-configured offline exchange rate mapping 1 major unit of [currencyCode] to INR, stored in
 * exact integer micro-rupees (`1_000_000L` = `₹1.000000`, i.e. 6 decimal places of INR per 1 unit).
 *
 * Examples:
 * - `1 USD = ₹83.50` -> `rateMicroInrPerUnit = 83_500_000L`
 * - `1 JPY = ₹0.5625` -> `rateMicroInrPerUnit = 562_500L`
 */
data class OfflineFxRate(
    val currencyCode: String,
    val rateMicroInrPerUnit: Long,
    val updatedAtEpochMillis: Long = 0L,
)

/**
 * Provenance of a resolved INR amount computed by [PassbookOfflineFxResolver].
 */
enum class OfflineInrResolutionSource {
    /** Native INR transaction (`transaction.isInr == true`). */
    NATIVE_INR,

    /** Per-transaction user-entered billed INR override (`TransactionAnnotation.billedInrOverridePaise`). */
    TRANSACTION_OVERRIDE,

    /** User-configured offline currency rate table entry (`OfflineFxRate`). */
    CURRENCY_TABLE_RATE,
}

/**
 * Deterministic resolved INR amount in exact integer paise alongside its resolution provenance.
 */
data class ResolvedInrAmount(
    val amountPaise: Long,
    val source: OfflineInrResolutionSource,
    val appliedRate: OfflineFxRate? = null,
)

/**
 * Pure, deterministic, integer-only offline INR resolver shared across Passbook overview totals,
 * analytics charts, cashflow trends, recurring commitments, activity calendar, forward cashflow,
 * monthly budget rollovers, and budget alert evaluation.
 *
 * Resolution priority:
 * 1. Native INR transaction -> `transaction.amountPaise`.
 * 2. Per-transaction billed INR override (`annotation.billedInrOverridePaise > 0L`).
 * 3. User-configured offline currency rate table (`fxRates[normalizedCode]`).
 * 4. Otherwise `null` (unconverted; never assumes 1:1 or unverified hardcoded rates).
 */
object PassbookOfflineFxResolver {
    const val RATE_SCALE_MICRO_INR: Long = 1_000_000L
    const val RATE_FRACTION_DIGITS: Int = 6
    const val MAX_RATE_WHOLE_INR: Long = 1_000_000L

    private val TWO_DECIMAL_DENOMINATOR = BigInteger.valueOf(RATE_SCALE_MICRO_INR)
    private val ZERO_DECIMAL_DENOMINATOR = BigInteger.valueOf(RATE_SCALE_MICRO_INR / 100L)
    private val TWO = BigInteger.valueOf(2L)

    fun normalizeCurrencyCode(rawCode: String?): String? = PassbookLocalMetadataJsonCodec.normalizeOfflineFxCurrencyCode(rawCode)

    fun resolveInrPaise(
        transaction: FinancialTransaction,
        annotation: TransactionAnnotation? = null,
        offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
    ): Long? {
        if (transaction.isInr) return transaction.amountPaise
        val overridePaise = annotation?.billedInrOverridePaise
        if (overridePaise != null && overridePaise > 0L) return overridePaise
        if (offlineFxRates.isEmpty()) return null
        val code = InrCurrencyFormatter.normalizeCurrencyCode(transaction.currencyCode)
        val rate = offlineFxRates[code]?.takeIf { it.rateMicroInrPerUnit > 0L } ?: return null
        return convertMinorUnitsToInrPaise(
            amountMinorUnits = transaction.amountPaise,
            currencyCode = code,
            rateMicroInrPerUnit = rate.rateMicroInrPerUnit,
        )
    }

    fun resolveInrDetail(
        transaction: FinancialTransaction,
        annotation: TransactionAnnotation? = null,
        offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
    ): ResolvedInrAmount? {
        if (transaction.isInr) {
            return ResolvedInrAmount(
                amountPaise = transaction.amountPaise,
                source = OfflineInrResolutionSource.NATIVE_INR,
            )
        }
        val overridePaise = annotation?.billedInrOverridePaise
        if (overridePaise != null && overridePaise > 0L) {
            return ResolvedInrAmount(
                amountPaise = overridePaise,
                source = OfflineInrResolutionSource.TRANSACTION_OVERRIDE,
            )
        }
        if (offlineFxRates.isEmpty()) return null
        val code = InrCurrencyFormatter.normalizeCurrencyCode(transaction.currencyCode)
        val rate = offlineFxRates[code]?.takeIf { it.rateMicroInrPerUnit > 0L } ?: return null
        val convertedPaise =
            convertMinorUnitsToInrPaise(
                amountMinorUnits = transaction.amountPaise,
                currencyCode = code,
                rateMicroInrPerUnit = rate.rateMicroInrPerUnit,
            )
        return ResolvedInrAmount(
            amountPaise = convertedPaise,
            source = OfflineInrResolutionSource.CURRENCY_TABLE_RATE,
            appliedRate = rate,
        )
    }

    /**
     * Converts [amountMinorUnits] in [currencyCode] to deterministic integer INR paise using
     * exact [BigInteger] arithmetic with half-up rounding.
     *
     * - For 2-decimal currencies (`USD`, `EUR`, `GBP`, etc.), `amountMinorUnits` is in cents
     *   (`100` minor units per 1 major unit), so:
     *   `inrPaise = roundHalfUp(amountMinorUnits * rateMicroInrPerUnit / 1_000_000)`.
     * - For 0-decimal currencies (`JPY`, `KRW`, `VND`, etc.), `amountMinorUnits` is in whole major
     *   units (`1` minor unit per 1 major unit), so:
     *   `inrPaise = roundHalfUp(amountMinorUnits * rateMicroInrPerUnit / 10_000)`.
     */
    fun convertMinorUnitsToInrPaise(
        amountMinorUnits: Long,
        currencyCode: String,
        rateMicroInrPerUnit: Long,
    ): Long {
        if (amountMinorUnits <= 0L || rateMicroInrPerUnit <= 0L) return 0L
        val denominator =
            if (InrCurrencyFormatter.isZeroDecimalCurrency(currencyCode)) {
                ZERO_DECIMAL_DENOMINATOR
            } else {
                TWO_DECIMAL_DENOMINATOR
            }
        val numerator = BigInteger.valueOf(amountMinorUnits).multiply(BigInteger.valueOf(rateMicroInrPerUnit))
        val halfDenominator = denominator.divide(TWO)
        return numerator.add(halfDenominator).divide(denominator).toLong()
    }

    /**
     * Scales a foreign-currency portion (e.g., personal share or net spend after refund) against
     * [resolvedInrPaise] using exact integer [BigInteger] half-up rounding.
     */
    fun scaleForeignPortionToInrPaise(
        portionMinorUnits: Long,
        totalMinorUnits: Long,
        resolvedInrPaise: Long,
    ): Long {
        if (portionMinorUnits <= 0L || totalMinorUnits <= 0L || resolvedInrPaise <= 0L) return 0L
        val clampedPortion = portionMinorUnits.coerceIn(0L, totalMinorUnits)
        if (clampedPortion == totalMinorUnits) return resolvedInrPaise
        val totalBig = BigInteger.valueOf(totalMinorUnits)
        val numerator = BigInteger.valueOf(clampedPortion).multiply(BigInteger.valueOf(resolvedInrPaise))
        val halfTotal = totalBig.divide(TWO)
        return numerator.add(halfTotal).divide(totalBig).toLong()
    }

    /**
     * Parses a user-entered decimal INR rate string (e.g. `"83.50"`, `"0.5625"`, `"1,000.25"`)
     * into exact micro-INR per unit (`Long`) using pure string/integer parsing (zero floating-point).
     *
     * Returns `null` for blank, negative, zero, malformed, or overflow inputs.
     */
    fun parseRateToMicroInrPerUnit(rawInput: String): Long? {
        val cleaned =
            rawInput
                .trim()
                .replace(",", "")
                .replace("₹", "")
                .replace(" ", "")
        if (cleaned.isEmpty()) return null
        val dotCount = cleaned.count { it == '.' }
        if (dotCount > 1) return null
        val parts = cleaned.split('.')
        val wholePart = parts[0].ifEmpty { "0" }
        val fracPart = if (parts.size == 2) parts[1] else ""
        if (!wholePart.all { it.isDigit() } || !fracPart.all { it.isDigit() }) return null
        if (fracPart.length > RATE_FRACTION_DIGITS) return null
        val whole = wholePart.toLongOrNull() ?: return null
        if (whole > MAX_RATE_WHOLE_INR) return null
        val paddedFrac = fracPart.padEnd(RATE_FRACTION_DIGITS, '0')
        val frac = paddedFrac.toLongOrNull() ?: return null
        val total = whole * RATE_SCALE_MICRO_INR + frac
        return total.takeIf { it > 0L }
    }

    /**
     * Formats [rateMicroInrPerUnit] as a deterministic decimal string with at least 2 decimal places
     * (and up to 6 when significant), e.g., `83_500_000L` -> `"83.50"`, `562_500L` -> `"0.5625"`.
     */
    fun formatRateFromMicroInr(rateMicroInrPerUnit: Long): String {
        val clamped = rateMicroInrPerUnit.coerceAtLeast(0L)
        val whole = clamped / RATE_SCALE_MICRO_INR
        val frac = clamped % RATE_SCALE_MICRO_INR
        val rawFrac = frac.toString().padStart(RATE_FRACTION_DIGITS, '0')
        val trimmedFrac = rawFrac.trimEnd('0')
        val displayFrac =
            when {
                trimmedFrac.length >= 2 -> trimmedFrac
                else -> rawFrac.take(2)
            }
        return "$whole.$displayFrac"
    }
}
