package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.max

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
) {
    val isMonthOverride: Boolean
        get() = yearMonth.isNotBlank()

    val category: PassbookExpenseCategory?
        get() = categoryKey?.builtInOrNull

    val categoryKey: PassbookCategoryKey?
        get() =
            if (scopeKey == PassbookMonthlyBudgetEntity.SCOPE_OVERALL) {
                null
            } else {
                val rawName = scopeKey.removePrefix(PassbookMonthlyBudgetEntity.CATEGORY_SCOPE_PREFIX)
                PassbookCategoryKey.fromPersistedOrNull(rawName)
            }
}

/**
 * Computed budget progress for a single monthly target (overall or per-category).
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
) {
    val hasAnyBudget: Boolean
        get() = overallProgress != null || categoryProgresses.isNotEmpty()
}

/**
 * Pure deterministic calculator for monthly spend budgets, rupee-to-paise parsing, and
 * 80% / 100% alert threshold evaluation.
 */
object PassbookBudgetCalculator {
    private const val WARNING_THRESHOLD_PERCENT = 80L
    private const val EXCEEDED_THRESHOLD_PERCENT = 100L
    private const val MAX_RUPEES_PAISE = 99_999_999_999_00L // ₹999 crore safety cap

    /**
     * Parses a user-entered rupee string (e.g. `"15000"`, `"15,000.50"`, `"₹5,000"`) into positive
     * paise (`Long`). Returns `null` for blank, non-numeric, zero, negative, or >2 decimal inputs.
     */
    fun parseRupeeInputToPaise(rawInput: String): Long? {
        val cleaned =
            rawInput
                .trim()
                .replace("₹", "")
                .replace(",", "")
                .replace(" ", "")
        if (cleaned.isEmpty()) return null
        val decimal = runCatching { BigDecimal(cleaned) }.getOrNull() ?: return null
        if (decimal.signum() <= 0) return null
        if (decimal.scale() > 2) return null
        val paiseDecimal = decimal.movePointRight(2).setScale(0, RoundingMode.UNNECESSARY)
        val paise = runCatching { paiseDecimal.longValueExact() }.getOrNull() ?: return null
        return paise.takeIf { it in 1L..MAX_RUPEES_PAISE }
    }

    /**
     * Parses a user-entered rupee string (e.g. `"0"`, `"5000"`, `"5,000.50"`, `"₹0"`) into
     * non-negative paise (`Long`). Returns `null` for blank, non-numeric, negative, or >2 decimal inputs.
     */
    fun parseNonNegativeRupeeInputToPaise(rawInput: String): Long? {
        val cleaned =
            rawInput
                .trim()
                .replace("₹", "")
                .replace(",", "")
                .replace(" ", "")
        if (cleaned.isEmpty()) return null
        val decimal = runCatching { BigDecimal(cleaned) }.getOrNull() ?: return null
        if (decimal.signum() < 0) return null
        if (decimal.scale() > 2) return null
        val paiseDecimal = decimal.movePointRight(2).setScale(0, RoundingMode.UNNECESSARY)
        val paise = runCatching { paiseDecimal.longValueExact() }.getOrNull() ?: return null
        return paise.takeIf { it in 0L..MAX_RUPEES_PAISE }
    }

    /**
     * Formats a paise amount cleanly for pre-filling the budget amount input field.
     */
    fun formatPaiseForInput(paise: Long): String {
        if (paise <= 0L) return ""
        val rupees = paise / 100L
        val remainder = paise % 100L
        return if (remainder == 0L) {
            rupees.toString()
        } else {
            "$rupees.${remainder.toString().padStart(2, '0')}"
        }
    }

    /**
     * Formats a non-negative paise amount for input pre-filling, preserving `"0"` for zero paise.
     */
    fun formatNonNegativePaiseForInput(paise: Long): String {
        if (paise < 0L) return ""
        if (paise == 0L) return "0"
        return formatPaiseForInput(paise)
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

    fun computeSummaryByCategoryKey(
        activeYearMonth: String,
        netSpendPaise: Long,
        categoryTotalsByKeyPaise: Map<PassbookCategoryKey, Long>,
        budgets: List<PassbookBudgetConfig>,
        customCategories: List<PassbookCustomCategory> = emptyList(),
    ): PassbookBudgetSummary {
        if (budgets.isEmpty()) {
            return PassbookBudgetSummary(activeYearMonth = activeYearMonth)
        }
        val customById = customCategories.associateBy { it.id }
        val effectiveByScope = resolveEffectiveBudgets(activeYearMonth, budgets)
        val overallConfig = effectiveByScope[PassbookMonthlyBudgetEntity.SCOPE_OVERALL]
        val overallProgress =
            overallConfig?.let { cfg ->
                buildProgress(
                    config = cfg,
                    activeYearMonth = activeYearMonth,
                    spentPaise = max(0L, netSpendPaise),
                    resolvedCategoryLabel = null,
                )
            }

        val categoryProgresses =
            effectiveByScope.values
                .asSequence()
                .filter { it.scopeKey != PassbookMonthlyBudgetEntity.SCOPE_OVERALL }
                .mapNotNull { cfg ->
                    val key = cfg.categoryKey ?: return@mapNotNull null
                    val builtIn = key.builtInOrNull
                    val label =
                        when {
                            builtIn != null -> builtIn.label
                            else -> customById[key.customIdOrNull]?.label ?: return@mapNotNull null
                        }
                    val spent = max(0L, categoryTotalsByKeyPaise[key] ?: 0L)
                    buildProgress(
                        config = cfg,
                        activeYearMonth = activeYearMonth,
                        spentPaise = spent,
                        resolvedCategoryLabel = label,
                    )
                }.sortedWith(
                    compareByDescending<PassbookBudgetProgress> { it.utilizationRatio }
                        .thenBy { it.categoryLabel.orEmpty() },
                ).toList()

        val activeAlerts =
            buildList {
                overallProgress?.toBannerIfActive()?.let { add(it) }
                categoryProgresses.forEach { progress ->
                    progress.toBannerIfActive()?.let { add(it) }
                }
            }

        return PassbookBudgetSummary(
            activeYearMonth = activeYearMonth,
            overallProgress = overallProgress,
            categoryProgresses = categoryProgresses,
            activeAlerts = activeAlerts,
        )
    }

    private fun resolveEffectiveBudgets(
        activeYearMonth: String,
        budgets: List<PassbookBudgetConfig>,
    ): Map<String, PassbookBudgetConfig> {
        val recurring = LinkedHashMap<String, PassbookBudgetConfig>()
        val monthSpecific = LinkedHashMap<String, PassbookBudgetConfig>()
        for (budget in budgets) {
            if (budget.limitPaise <= 0L) continue
            if (budget.yearMonth.isBlank()) {
                recurring[budget.scopeKey] = budget
            } else if (activeYearMonth.isNotBlank() && budget.yearMonth == activeYearMonth) {
                monthSpecific[budget.scopeKey] = budget
            }
        }
        val merged = LinkedHashMap<String, PassbookBudgetConfig>(recurring)
        merged.putAll(monthSpecific)
        return merged
    }

    private fun buildProgress(
        config: PassbookBudgetConfig,
        activeYearMonth: String,
        spentPaise: Long,
        resolvedCategoryLabel: String?,
    ): PassbookBudgetProgress {
        val limit = config.limitPaise
        val remaining = max(0L, limit - spentPaise)
        val overspent = max(0L, spentPaise - limit)
        val ratio =
            if (limit > 0L) {
                (spentPaise.toDouble() / limit.toDouble()).toFloat()
            } else {
                0f
            }
        val percent =
            if (limit > 0L) {
                ((spentPaise * 100L) / limit).toInt()
            } else {
                0
            }
        val alertLevel = computeAlertLevel(spentPaise = spentPaise, limitPaise = limit)
        val isDismissed = isAlertDismissedForMonth(config, activeYearMonth, alertLevel)
        return PassbookBudgetProgress(
            scopeKey = config.scopeKey,
            yearMonth = config.yearMonth,
            isMonthOverride = config.isMonthOverride,
            category = config.category,
            limitPaise = limit,
            spentPaise = spentPaise,
            remainingPaise = remaining,
            overspentPaise = overspent,
            utilizationRatio = ratio,
            utilizationPercent = percent,
            alertLevel = alertLevel,
            isAlertDismissed = isDismissed,
            categoryKey = config.categoryKey,
            categoryLabel = resolvedCategoryLabel ?: config.category?.label,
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
