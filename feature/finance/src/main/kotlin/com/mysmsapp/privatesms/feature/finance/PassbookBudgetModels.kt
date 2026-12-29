package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.common.MerchantNormalizer
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.YearMonth
import java.util.Locale
import kotlin.math.max

/**
 * Per-budget monthly rollover policy controlling whether unspent surplus and/or overspend deficit
 * carry forward across consecutive financial cycles.
 */
enum class BudgetRolloverPolicy {
    NONE,
    SURPLUS_ONLY,
    SURPLUS_AND_DEFICIT,
    ;

    val isEnabled: Boolean
        get() = this != NONE

    companion object {
        fun fromPersistedNameOrDefault(raw: String?): BudgetRolloverPolicy =
            raw?.trim()?.takeIf { it.isNotEmpty() }?.let { name ->
                entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
            } ?: NONE
    }
}

/**
 * Historical per-cycle spend totals used to compute deterministic budget carryover.
 */
data class PassbookMonthlySpendSnapshot(
    val netSpendPaise: Long = 0L,
    val categoryTotalsByKeyPaise: Map<PassbookCategoryKey, Long> = emptyMap(),
    val merchantTotalsByKeyPaise: Map<String, Long> = emptyMap(),
) {
    fun spendForScope(scopeKey: String): Long =
        when {
            scopeKey == PassbookMonthlyBudgetEntity.SCOPE_OVERALL -> max(0L, netSpendPaise)
            scopeKey.startsWith(PassbookMonthlyBudgetEntity.MERCHANT_SCOPE_PREFIX) -> {
                val merchantKey = PassbookMonthlyBudgetEntity.merchantKeyFromScopeOrNull(scopeKey)
                if (merchantKey != null) {
                    max(0L, merchantTotalsByKeyPaise[merchantKey] ?: 0L)
                } else {
                    0L
                }
            }
            else -> {
                val rawName = scopeKey.removePrefix(PassbookMonthlyBudgetEntity.CATEGORY_SCOPE_PREFIX)
                val key = PassbookCategoryKey.fromPersistedOrNull(rawName)
                if (key != null) {
                    max(0L, categoryTotalsByKeyPaise[key] ?: 0L)
                } else {
                    0L
                }
            }
        }
}

/**
 * Spend budget alert threshold level for monthly Passbook budgets.
 */
enum class BudgetAlertLevel {
    NORMAL,
    WARNING_80,
    EXCEEDED_100,
    ;

    companion object {
        fun fromPersistedNameOrNull(raw: String?): BudgetAlertLevel? =
            raw?.trim()?.takeIf { it.isNotEmpty() }?.let { name ->
                entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
            }
    }
}

/**
 * Persisted budget configuration for either overall monthly spend or a specific expense category.
 */
data class PassbookBudgetConfig(
    val scopeKey: String,
    val yearMonth: String,
    val limitPaise: Long,
    val dismissedAlertLevel: BudgetAlertLevel? = null,
    val dismissedYearMonth: String? = null,
    val rolloverPolicy: BudgetRolloverPolicy = BudgetRolloverPolicy.NONE,
    val rolloverStartYearMonth: String? = null,
) {
    val isMonthOverride: Boolean
        get() = yearMonth.isNotBlank()

    val category: PassbookExpenseCategory?
        get() = categoryKey?.builtInOrNull

    val categoryKey: PassbookCategoryKey?
        get() =
            if (scopeKey == PassbookMonthlyBudgetEntity.SCOPE_OVERALL ||
                scopeKey.startsWith(PassbookMonthlyBudgetEntity.MERCHANT_SCOPE_PREFIX)
            ) {
                null
            } else {
                val rawName = scopeKey.removePrefix(PassbookMonthlyBudgetEntity.CATEGORY_SCOPE_PREFIX)
                PassbookCategoryKey.fromPersistedOrNull(rawName)
            }

    val merchantKey: String?
        get() = PassbookMonthlyBudgetEntity.merchantKeyFromScopeOrNull(scopeKey)

    val isMerchantScope: Boolean
        get() = merchantKey != null
}

/**
 * Computed budget progress for a single monthly target (overall or per-category).
 *
 * [limitPaise] mirrors [effectiveLimitPaise] so existing callers and alert evaluators automatically
 * evaluate against the rollover-adjusted monthly limit.
 */
data class PassbookBudgetProgress(
    val scopeKey: String,
    val yearMonth: String,
    val isMonthOverride: Boolean,
    val category: PassbookExpenseCategory?,
    val limitPaise: Long,
    val spentPaise: Long,
    val remainingPaise: Long,
    val overspentPaise: Long,
    val utilizationRatio: Float,
    val utilizationPercent: Int,
    val alertLevel: BudgetAlertLevel,
    val isAlertDismissed: Boolean,
    val categoryKey: PassbookCategoryKey? = category?.let(PassbookCategoryKey::of),
    val categoryLabel: String? = category?.label,
    val baseLimitPaise: Long = limitPaise,
    val carriedOverPaise: Long = 0L,
    val effectiveLimitPaise: Long = limitPaise,
    val rolloverPolicy: BudgetRolloverPolicy = BudgetRolloverPolicy.NONE,
    val rolloverStartYearMonth: String? = null,
    val merchantKey: String? = null,
    val merchantLabel: String? = null,
)

/**
 * Inline dismissible alert banner model for 80% warning or 100% overspend thresholds.
 */
data class PassbookBudgetAlertBanner(
    val scopeKey: String,
    val yearMonth: String,
    val category: PassbookExpenseCategory?,
    val limitPaise: Long,
    val spentPaise: Long,
    val overspentPaise: Long,
    val utilizationPercent: Int,
    val alertLevel: BudgetAlertLevel,
    val categoryKey: PassbookCategoryKey? = category?.let(PassbookCategoryKey::of),
    val categoryLabel: String? = category?.label,
    val merchantKey: String? = null,
    val merchantLabel: String? = null,
)

/**
 * Session-local key for budget alert dismissals made while an account filter is active.
 */
data class FilteredBudgetAlertDismissalKey(
    val accountId: String,
    val scopeKey: String,
    val yearMonth: String,
    val alertLevel: BudgetAlertLevel,
    val dismissedYearMonth: String = yearMonth,
)

/**
 * Aggregated monthly budget overview exposed in [PassbookUiState].
 */
data class PassbookBudgetSummary(
    val activeYearMonth: String = "",
    val overallProgress: PassbookBudgetProgress? = null,
    val categoryProgresses: List<PassbookBudgetProgress> = emptyList(),
    val activeAlerts: List<PassbookBudgetAlertBanner> = emptyList(),
    val merchantProgresses: List<PassbookBudgetProgress> = emptyList(),
) {
    val hasAnyBudget: Boolean
        get() = overallProgress != null || categoryProgresses.isNotEmpty() || merchantProgresses.isNotEmpty()
}

/**
 * Pure deterministic calculator for monthly spend budgets, rupee-to-paise parsing, and
 * 80% / 100% alert threshold evaluation.
 */
@Suppress("TooManyFunctions")
object PassbookBudgetCalculator {
    private const val WARNING_THRESHOLD_PERCENT = 80L
    private const val EXCEEDED_THRESHOLD_PERCENT = 100L
    private const val MAX_RUPEES_PAISE = 99_999_999_999_00L // ₹999 crore safety cap
    const val MAX_ROLLOVER_LOOKBACK_CYCLES: Long = 12L

    /**
     * Parses a user-entered currency amount string (e.g. `"15000"`, `"15,000.50"`, `"₹5,000"`,
     * `"¥5,000"`) into positive minor units (`Long`). Returns `null` for blank, non-numeric, zero,
     * negative, out-of-range, or over-precision inputs for [currencyCode].
     */
    fun parseRupeeInputToPaise(
        rawInput: String,
        currencyCode: String = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
    ): Long? = parseMinorUnitsInput(rawInput = rawInput, currencyCode = currencyCode, allowZero = false)

    /**
     * Parses a user-entered currency amount string (e.g. `"0"`, `"5000"`, `"5,000.50"`, `"₹0"`,
     * `"¥0"`) into non-negative minor units (`Long`). Returns `null` for blank, non-numeric,
     * negative, out-of-range, or over-precision inputs for [currencyCode].
     */
    fun parseNonNegativeRupeeInputToPaise(
        rawInput: String,
        currencyCode: String = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
    ): Long? = parseMinorUnitsInput(rawInput = rawInput, currencyCode = currencyCode, allowZero = true)

    private fun parseMinorUnitsInput(
        rawInput: String,
        currencyCode: String,
        allowZero: Boolean,
    ): Long? {
        val cleaned = stripCurrencyPrefixAndSeparators(rawInput, currencyCode)
        if (cleaned.isEmpty() || cleaned.any { it == 'e' || it == 'E' }) return null
        val maxScale = if (InrCurrencyFormatter.isZeroDecimalCurrency(currencyCode)) 0 else 2
        if (maxScale == 0 && cleaned.contains('.')) return null
        val decimal = runCatching { BigDecimal(cleaned) }.getOrNull() ?: return null
        val minSignum = if (allowZero) 0 else 1
        if (decimal.signum() < minSignum) return null
        if (decimal.scale() > maxScale) return null
        val minorUnits =
            runCatching {
                decimal
                    .movePointRight(maxScale)
                    .setScale(0, RoundingMode.UNNECESSARY)
                    .longValueExact()
            }.getOrNull() ?: return null
        val minValue = if (allowZero) 0L else 1L
        return minorUnits.takeIf { it in minValue..MAX_RUPEES_PAISE }
    }

    private fun stripCurrencyPrefixAndSeparators(
        rawInput: String,
        currencyCode: String,
    ): String {
        val normalizedCode = InrCurrencyFormatter.normalizeCurrencyCode(currencyCode)
        val symbolPrefix = InrCurrencyFormatter.currencySymbolOrPrefix(normalizedCode).trim()
        var cleaned = rawInput.trim()
        if (cleaned.startsWith(normalizedCode, ignoreCase = true)) {
            cleaned = cleaned.substring(normalizedCode.length).trimStart()
        }
        if (symbolPrefix.isNotEmpty() && cleaned.startsWith(symbolPrefix, ignoreCase = true)) {
            cleaned = cleaned.substring(symbolPrefix.length).trimStart()
        }
        return cleaned
            .replace(",", "")
            .replace(" ", "")
            .replace("\u00A0", "")
    }

    /**
     * Formats a minor-unit amount cleanly for pre-filling an amount input field according to
     * [currencyCode]'s decimal scale.
     */
    fun formatPaiseForInput(
        paise: Long,
        currencyCode: String = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
    ): String {
        if (paise <= 0L) return ""
        if (InrCurrencyFormatter.isZeroDecimalCurrency(currencyCode)) {
            return paise.toString()
        }
        val rupees = paise / 100L
        val remainder = paise % 100L
        return if (remainder == 0L) {
            rupees.toString()
        } else {
            "$rupees.${remainder.toString().padStart(2, '0')}"
        }
    }

    /**
     * Formats a non-negative minor-unit amount for input pre-filling, preserving `"0"` for zero.
     */
    fun formatNonNegativePaiseForInput(
        paise: Long,
        currencyCode: String = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
    ): String {
        if (paise < 0L) return ""
        if (paise == 0L) return "0"
        return formatPaiseForInput(paise = paise, currencyCode = currencyCode)
    }

    /**
     * Evaluates threshold state using exact integer arithmetic to avoid floating-point drift.
     */
    fun computeAlertLevel(
        spentPaise: Long,
        limitPaise: Long,
    ): BudgetAlertLevel {
        if (limitPaise <= 0L || spentPaise <= 0L) return BudgetAlertLevel.NORMAL
        return when {
            spentPaise >= limitPaise -> BudgetAlertLevel.EXCEEDED_100
            spentPaise * EXCEEDED_THRESHOLD_PERCENT >= limitPaise * WARNING_THRESHOLD_PERCENT ->
                BudgetAlertLevel.WARNING_80
            else -> BudgetAlertLevel.NORMAL
        }
    }

    @Suppress("LongParameterList")
    fun previewCarryoverPaise(
        scopeKey: String,
        activeYearMonth: String,
        candidateRolloverPolicy: BudgetRolloverPolicy,
        candidateStartYearMonth: String?,
        budgets: List<PassbookBudgetConfig>,
        historicalSpendByYearMonth: Map<String, PassbookMonthlySpendSnapshot>,
        loadedLookbackMonths: Set<YearMonth>? = null,
    ): Long {
        if (!candidateRolloverPolicy.isEnabled || scopeKey.isBlank()) return 0L
        val previewConfig =
            PassbookBudgetConfig(
                scopeKey = scopeKey,
                yearMonth = activeYearMonth,
                limitPaise = 1L,
                rolloverPolicy = candidateRolloverPolicy,
                rolloverStartYearMonth = candidateStartYearMonth,
            )
        return computeCarryoverForConfig(
            config = previewConfig,
            activeYearMonth = activeYearMonth,
            allBudgets = budgets,
            historicalSpendByYearMonth = historicalSpendByYearMonth,
            overrideCyclePolicy = candidateRolloverPolicy,
            loadedLookbackMonths = loadedLookbackMonths,
        )
    }

    fun formatFallbackMerchantDisplayName(normalizedKey: String): String {
        val canonical = PassbookMonthlyBudgetEntity.normalizeMerchantKey(normalizedKey)
        if (canonical.isEmpty()) return ""
        return MerchantNormalizer.toDisplayTitle(canonical)
    }

    @Suppress("LongParameterList", "LongMethod")
    fun computeSummaryByCategoryKey(
        activeYearMonth: String,
        netSpendPaise: Long,
        categoryTotalsByKeyPaise: Map<PassbookCategoryKey, Long>,
        budgets: List<PassbookBudgetConfig>,
        customCategories: List<PassbookCustomCategory> = emptyList(),
        historicalSpendByYearMonth: Map<String, PassbookMonthlySpendSnapshot> = emptyMap(),
        loadedLookbackMonths: Set<YearMonth>? = null,
        merchantTotalsByKeyPaise: Map<String, Long> = emptyMap(),
        merchantDisplayNamesByKey: Map<String, String> = emptyMap(),
    ): PassbookBudgetSummary {
        if (budgets.isEmpty()) {
            return PassbookBudgetSummary(activeYearMonth = activeYearMonth)
        }
        val customById = customCategories.associateBy { it.id }
        val effectiveByScope = resolveEffectiveBudgets(activeYearMonth, budgets)
        val overallConfig = effectiveByScope[PassbookMonthlyBudgetEntity.SCOPE_OVERALL]
        val overallProgress =
            overallConfig?.let { cfg ->
                val carriedOverPaise =
                    computeCarryoverForConfig(
                        config = cfg,
                        activeYearMonth = activeYearMonth,
                        allBudgets = budgets,
                        historicalSpendByYearMonth = historicalSpendByYearMonth,
                        loadedLookbackMonths = loadedLookbackMonths,
                    )
                buildProgress(
                    config = cfg,
                    activeYearMonth = activeYearMonth,
                    spentPaise = max(0L, netSpendPaise),
                    resolvedCategoryLabel = null,
                    carriedOverPaise = carriedOverPaise,
                )
            }

        val categoryProgresses =
            effectiveByScope.values
                .asSequence()
                .filter {
                    it.scopeKey != PassbookMonthlyBudgetEntity.SCOPE_OVERALL &&
                        !it.scopeKey.startsWith(PassbookMonthlyBudgetEntity.MERCHANT_SCOPE_PREFIX)
                }.mapNotNull { cfg ->
                    val key = cfg.categoryKey ?: return@mapNotNull null
                    val builtIn = key.builtInOrNull
                    val label =
                        when {
                            builtIn != null -> builtIn.label
                            else -> customById[key.customIdOrNull]?.label ?: return@mapNotNull null
                        }
                    val spent = max(0L, categoryTotalsByKeyPaise[key] ?: 0L)
                    val carriedOverPaise =
                        computeCarryoverForConfig(
                            config = cfg,
                            activeYearMonth = activeYearMonth,
                            allBudgets = budgets,
                            historicalSpendByYearMonth = historicalSpendByYearMonth,
                            loadedLookbackMonths = loadedLookbackMonths,
                        )
                    buildProgress(
                        config = cfg,
                        activeYearMonth = activeYearMonth,
                        spentPaise = spent,
                        resolvedCategoryLabel = label,
                        carriedOverPaise = carriedOverPaise,
                    )
                }.sortedWith(
                    compareByDescending<PassbookBudgetProgress> { it.utilizationRatio }
                        .thenBy { it.categoryLabel.orEmpty() },
                ).toList()

        val merchantProgresses =
            computeMerchantProgresses(
                effectiveByScope = effectiveByScope,
                activeYearMonth = activeYearMonth,
                allBudgets = budgets,
                historicalSpendByYearMonth = historicalSpendByYearMonth,
                loadedLookbackMonths = loadedLookbackMonths,
                merchantTotalsByKeyPaise = merchantTotalsByKeyPaise,
                merchantDisplayNamesByKey = merchantDisplayNamesByKey,
            )

        val activeAlerts =
            buildList {
                overallProgress?.toBannerIfActive()?.let { add(it) }
                categoryProgresses.forEach { progress ->
                    progress.toBannerIfActive()?.let { add(it) }
                }
                merchantProgresses.forEach { progress ->
                    progress.toBannerIfActive()?.let { add(it) }
                }
            }

        return PassbookBudgetSummary(
            activeYearMonth = activeYearMonth,
            overallProgress = overallProgress,
            categoryProgresses = categoryProgresses,
            activeAlerts = activeAlerts,
            merchantProgresses = merchantProgresses,
        )
    }

    @Suppress("LongParameterList")
    private fun computeMerchantProgresses(
        effectiveByScope: Map<String, PassbookBudgetConfig>,
        activeYearMonth: String,
        allBudgets: List<PassbookBudgetConfig>,
        historicalSpendByYearMonth: Map<String, PassbookMonthlySpendSnapshot>,
        loadedLookbackMonths: Set<YearMonth>?,
        merchantTotalsByKeyPaise: Map<String, Long>,
        merchantDisplayNamesByKey: Map<String, String>,
    ): List<PassbookBudgetProgress> =
        effectiveByScope.values
            .asSequence()
            .filter { it.scopeKey.startsWith(PassbookMonthlyBudgetEntity.MERCHANT_SCOPE_PREFIX) }
            .mapNotNull { cfg ->
                val merchantKey = cfg.merchantKey ?: return@mapNotNull null
                val resolvedMerchantLabel =
                    merchantDisplayNamesByKey[merchantKey]?.trim()?.takeIf { it.isNotEmpty() }
                        ?: formatFallbackMerchantDisplayName(merchantKey)
                val spent = max(0L, merchantTotalsByKeyPaise[merchantKey] ?: 0L)
                val carriedOverPaise =
                    computeCarryoverForConfig(
                        config = cfg,
                        activeYearMonth = activeYearMonth,
                        allBudgets = allBudgets,
                        historicalSpendByYearMonth = historicalSpendByYearMonth,
                        loadedLookbackMonths = loadedLookbackMonths,
                    )
                buildProgress(
                    config = cfg,
                    activeYearMonth = activeYearMonth,
                    spentPaise = spent,
                    resolvedCategoryLabel = null,
                    carriedOverPaise = carriedOverPaise,
                    resolvedMerchantLabel = resolvedMerchantLabel,
                )
            }.sortedWith(
                compareByDescending<PassbookBudgetProgress> { it.utilizationRatio }
                    .thenBy { it.merchantLabel.orEmpty().lowercase(Locale.ROOT) },
            ).toList()

    @Suppress("CyclomaticComplexMethod", "LongParameterList")
    private fun computeCarryoverForConfig(
        config: PassbookBudgetConfig,
        activeYearMonth: String,
        allBudgets: List<PassbookBudgetConfig>,
        historicalSpendByYearMonth: Map<String, PassbookMonthlySpendSnapshot>,
        overrideCyclePolicy: BudgetRolloverPolicy? = null,
        loadedLookbackMonths: Set<YearMonth>? = null,
    ): Long {
        if (!config.rolloverPolicy.isEnabled) return 0L
        if (loadedLookbackMonths != null && loadedLookbackMonths.isEmpty()) return 0L
        val activeYm = parseYearMonthOrNull(activeYearMonth) ?: return 0L
        val canonicalScopeKey = PassbookMonthlyBudgetEntity.canonicalizeScopeKey(config.scopeKey)
        val scopeBudgets =
            allBudgets.filter {
                PassbookMonthlyBudgetEntity.canonicalizeScopeKey(it.scopeKey) == canonicalScopeKey &&
                    it.limitPaise > 0L
            }
        val recurring = scopeBudgets.lastOrNull { it.yearMonth.isBlank() }
        val overridesByYm =
            scopeBudgets
                .filter { it.yearMonth.isNotBlank() }
                .associateBy { it.yearMonth }
        val rawStart =
            config.rolloverStartYearMonth?.trim()?.takeIf { it.isNotEmpty() }
                ?: recurring?.rolloverStartYearMonth?.trim()?.takeIf { it.isNotEmpty() }
        val startYm =
            rawStart?.let(::parseYearMonthOrNull)
                ?: earliestHistoricalPriorMonth(activeYm, historicalSpendByYearMonth, loadedLookbackMonths)
                ?: return 0L
        if (!startYm.isBefore(activeYm)) return 0L
        val minAllowedStart = activeYm.minusMonths(MAX_ROLLOVER_LOOKBACK_CYCLES)
        val boundedStart = if (startYm.isBefore(minAllowedStart)) minAllowedStart else startYm

        var runningCarry = 0L
        var cursor = boundedStart
        while (cursor.isBefore(activeYm)) {
            if (loadedLookbackMonths != null && cursor !in loadedLookbackMonths) {
                cursor = cursor.plusMonths(1)
                continue
            }
            val ymStr = cursor.toString()
            val cycleConfig = overridesByYm[ymStr] ?: recurring
            runningCarry =
                if (cycleConfig == null || cycleConfig.limitPaise <= 0L) {
                    0L
                } else {
                    val effectivePolicy =
                        overrideCyclePolicy
                            ?: if (cycleConfig.isMonthOverride && !cycleConfig.rolloverPolicy.isEnabled) {
                                BudgetRolloverPolicy.NONE
                            } else if (cycleConfig.rolloverPolicy.isEnabled) {
                                cycleConfig.rolloverPolicy
                            } else {
                                config.rolloverPolicy
                            }
                    val cycleSpend = historicalSpendByYearMonth[ymStr]?.spendForScope(canonicalScopeKey) ?: 0L
                    val endBalance = (cycleConfig.limitPaise + runningCarry) - cycleSpend
                    when (effectivePolicy) {
                        BudgetRolloverPolicy.NONE -> 0L
                        BudgetRolloverPolicy.SURPLUS_ONLY -> max(0L, endBalance)
                        BudgetRolloverPolicy.SURPLUS_AND_DEFICIT -> endBalance
                    }
                }
            cursor = cursor.plusMonths(1)
        }
        return runningCarry
    }

    private fun earliestHistoricalPriorMonth(
        activeYm: YearMonth,
        historicalSpendByYearMonth: Map<String, PassbookMonthlySpendSnapshot>,
        loadedLookbackMonths: Set<YearMonth>? = null,
    ): YearMonth? =
        historicalSpendByYearMonth.keys
            .mapNotNull(::parseYearMonthOrNull)
            .filter { it.isBefore(activeYm) && (loadedLookbackMonths == null || it in loadedLookbackMonths) }
            .minOrNull()

    internal fun parseYearMonthOrNull(raw: String?): YearMonth? =
        raw?.trim()?.takeIf { it.isNotEmpty() }?.let { value ->
            runCatching { YearMonth.parse(value) }.getOrNull()
        }

    internal fun resolveEffectiveBudgets(
        activeYearMonth: String,
        budgets: List<PassbookBudgetConfig>,
    ): Map<String, PassbookBudgetConfig> {
        val recurring = LinkedHashMap<String, PassbookBudgetConfig>()
        val monthSpecific = LinkedHashMap<String, PassbookBudgetConfig>()
        for (budget in budgets) {
            if (budget.limitPaise <= 0L) continue
            val canonicalScopeKey = PassbookMonthlyBudgetEntity.canonicalizeScopeKey(budget.scopeKey)
            val canonicalBudget =
                if (canonicalScopeKey == budget.scopeKey) budget else budget.copy(scopeKey = canonicalScopeKey)
            if (budget.yearMonth.isBlank()) {
                recurring[canonicalScopeKey] = canonicalBudget
            } else if (activeYearMonth.isNotBlank() && budget.yearMonth == activeYearMonth) {
                monthSpecific[canonicalScopeKey] = canonicalBudget
            }
        }
        val merged = LinkedHashMap<String, PassbookBudgetConfig>(recurring)
        merged.putAll(monthSpecific)
        return merged
    }

    @Suppress("LongParameterList")
    private fun buildProgress(
        config: PassbookBudgetConfig,
        activeYearMonth: String,
        spentPaise: Long,
        resolvedCategoryLabel: String?,
        carriedOverPaise: Long = 0L,
        resolvedMerchantLabel: String? = null,
    ): PassbookBudgetProgress {
        val baseLimit = config.limitPaise
        val effectiveLimit = max(0L, baseLimit + carriedOverPaise)
        val remaining = max(0L, effectiveLimit - spentPaise)
        val overspent = max(0L, spentPaise - effectiveLimit)
        val deficitConsumedBudget = effectiveLimit == 0L && carriedOverPaise < 0L
        val ratio =
            when {
                effectiveLimit > 0L -> (spentPaise.toDouble() / effectiveLimit.toDouble()).toFloat()
                deficitConsumedBudget && spentPaise > 0L -> 1f
                else -> 0f
            }
        val percent =
            when {
                effectiveLimit > 0L -> ((spentPaise * 100L) / effectiveLimit).toInt()
                deficitConsumedBudget && spentPaise > 0L -> 100
                else -> 0
            }
        val alertLevel =
            if (deficitConsumedBudget && spentPaise > 0L) {
                BudgetAlertLevel.EXCEEDED_100
            } else {
                computeAlertLevel(spentPaise = spentPaise, limitPaise = effectiveLimit)
            }
        val isDismissed = isAlertDismissedForMonth(config, activeYearMonth, alertLevel)
        return PassbookBudgetProgress(
            scopeKey = config.scopeKey,
            yearMonth = config.yearMonth,
            isMonthOverride = config.isMonthOverride,
            category = config.category,
            limitPaise = effectiveLimit,
            spentPaise = spentPaise,
            remainingPaise = remaining,
            overspentPaise = overspent,
            utilizationRatio = ratio,
            utilizationPercent = percent,
            alertLevel = alertLevel,
            isAlertDismissed = isDismissed,
            categoryKey = config.categoryKey,
            categoryLabel = resolvedCategoryLabel ?: config.category?.label,
            baseLimitPaise = baseLimit,
            carriedOverPaise = carriedOverPaise,
            effectiveLimitPaise = effectiveLimit,
            rolloverPolicy = config.rolloverPolicy,
            rolloverStartYearMonth = config.rolloverStartYearMonth,
            merchantKey = config.merchantKey,
            merchantLabel = resolvedMerchantLabel,
        )
    }

    private fun isAlertDismissedForMonth(
        config: PassbookBudgetConfig,
        activeYearMonth: String,
        alertLevel: BudgetAlertLevel,
    ): Boolean {
        if (alertLevel == BudgetAlertLevel.NORMAL) return false
        val dismissedLevel = config.dismissedAlertLevel ?: return false
        val levelMatches =
            dismissedLevel == BudgetAlertLevel.EXCEEDED_100 ||
                (dismissedLevel == BudgetAlertLevel.WARNING_80 && alertLevel == BudgetAlertLevel.WARNING_80)
        if (!levelMatches) return false
        val dismissedMonth = config.dismissedYearMonth?.trim()?.takeIf { it.isNotEmpty() }
        return if (config.isMonthOverride) {
            dismissedMonth == null || dismissedMonth == activeYearMonth
        } else {
            activeYearMonth.isNotBlank() && dismissedMonth == activeYearMonth
        }
    }

    private fun PassbookBudgetProgress.toBannerIfActive(): PassbookBudgetAlertBanner? {
        if (alertLevel == BudgetAlertLevel.NORMAL || isAlertDismissed) return null
        return PassbookBudgetAlertBanner(
            scopeKey = scopeKey,
            yearMonth = yearMonth,
            category = category,
            limitPaise = limitPaise,
            spentPaise = spentPaise,
            overspentPaise = overspentPaise,
            utilizationPercent = utilizationPercent,
            alertLevel = alertLevel,
            categoryKey = categoryKey,
            categoryLabel = categoryLabel,
            merchantKey = merchantKey,
            merchantLabel = merchantLabel,
        )
    }
}

/**
 * SQLCipher `app_metadata` keys and deterministic deduplication/escalation rules for proactive
 * Passbook monthly budget threshold notifications (`WARNING_80` -> `EXCEEDED_100`).
 */
object PassbookBudgetAlertKeys {
    const val NOTIFICATIONS_ENABLED: String = "passbook_budget_alert_notifications_enabled"
    const val NOTIFIED_LEVEL_PREFIX: String = "passbook_budget_alert_notified:"

    fun isNotificationsEnabled(persistedRaw: String?): Boolean = !persistedRaw?.trim().equals("false", ignoreCase = true)

    fun notifiedLevelKey(
        yearMonth: String,
        scopeKey: String,
        financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
    ): String {
        val normalizedStartDay = SmsDateFormatter.normalizeFinancialMonthStartDay(financialMonthStartDay)
        return if (normalizedStartDay == SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY) {
            "$NOTIFIED_LEVEL_PREFIX${yearMonth.trim()}:${scopeKey.trim()}"
        } else {
            "$NOTIFIED_LEVEL_PREFIX${yearMonth.trim()}:d$normalizedStartDay:${scopeKey.trim()}"
        }
    }

    /**
     * Returns `true` iff [currentLevel] represents a new threshold crossing that has not yet been
     * notified for the same scope and calendar month:
     * - `NORMAL` -> never notify
     * - `WARNING_80` -> notify only if never notified (or `NORMAL`)
     * - `EXCEEDED_100` -> notify unless `EXCEEDED_100` was already notified (clean escalation from `WARNING_80`)
     */
    fun shouldNotify(
        currentLevel: BudgetAlertLevel,
        lastNotifiedLevel: BudgetAlertLevel?,
    ): Boolean =
        when (currentLevel) {
            BudgetAlertLevel.NORMAL -> false
            BudgetAlertLevel.WARNING_80 ->
                lastNotifiedLevel == null || lastNotifiedLevel == BudgetAlertLevel.NORMAL
            BudgetAlertLevel.EXCEEDED_100 -> lastNotifiedLevel != BudgetAlertLevel.EXCEEDED_100
        }
}
