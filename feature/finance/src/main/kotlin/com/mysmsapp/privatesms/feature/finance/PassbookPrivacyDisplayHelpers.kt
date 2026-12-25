package com.mysmsapp.privatesms.feature.finance

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import com.mysmsapp.privatesms.core.common.MaskedAmountDisplay
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant

@Composable
internal fun passbookMaskedPercentLabel(
    percent: Int,
    hideBalances: Boolean,
    maskedLabel: String = stringResource(R.string.passbook_privacy_ratio_hidden),
): String = if (hideBalances) maskedLabel else "$percent%"

internal fun passbookMaskedAmountWithShare(
    amountVisualText: String,
    sharePercent: Int,
    hideBalances: Boolean,
): String = if (hideBalances) amountVisualText else "$amountVisualText ($sharePercent%)"

@Composable
internal fun passbookPrivacyStatusColor(
    hideBalances: Boolean,
    visibleColor: Color,
    maskedColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
): Color = if (hideBalances) maskedColor else visibleColor

@Composable
internal fun PassbookPrivacyGatedProgressBar(
    hideBalances: Boolean,
    contentDescription: String,
    progress: () -> Float,
    color: Color,
    modifier: Modifier = Modifier,
) {
    if (!hideBalances) {
        AccessibleProgressIndicator(
            contentDescription = contentDescription,
            variant = AccessibleProgressIndicatorVariant.Linear,
            progress = progress,
            modifier = modifier,
            color = color,
        )
    }
}

@Composable
internal fun budgetProgressStatusLabel(
    progress: PassbookBudgetProgress,
    spentVisualText: String,
    limitVisualText: String,
    hideBalances: Boolean,
): String =
    when {
        hideBalances ->
            stringResource(
                R.string.passbook_budget_progress_masked,
                spentVisualText,
                limitVisualText,
            )
        progress.overspentPaise > 0L -> {
            val overspentDisplay = passbookMaskedAmountDisplay(progress.overspentPaise, hideBalances = false)
            stringResource(
                R.string.passbook_budget_progress_overspent,
                spentVisualText,
                limitVisualText,
                overspentDisplay.visualText,
            )
        }
        else -> {
            val remainingDisplay = passbookMaskedAmountDisplay(progress.remainingPaise, hideBalances = false)
            stringResource(
                R.string.passbook_budget_progress_remaining,
                spentVisualText,
                limitVisualText,
                remainingDisplay.visualText,
            )
        }
    }

internal data class BudgetRolloverBreakdownCopy(
    val visualText: String,
    val spokenText: String,
)

@Composable
internal fun budgetRolloverBreakdownCopy(
    baseLimitPaise: Long,
    carriedOverPaise: Long,
    effectiveLimitPaise: Long,
    hideBalances: Boolean,
): BudgetRolloverBreakdownCopy {
    val baseDisplay = passbookMaskedAmountDisplay(baseLimitPaise, hideBalances)
    val effectiveDisplay = passbookMaskedAmountDisplay(effectiveLimitPaise, hideBalances)
    if (hideBalances) {
        return BudgetRolloverBreakdownCopy(
            visualText =
                stringResource(
                    R.string.passbook_budget_rollover_breakdown_masked,
                    baseDisplay.visualText,
                    effectiveDisplay.visualText,
                ),
            spokenText =
                stringResource(
                    R.string.passbook_budget_rollover_breakdown_masked_cd,
                    baseDisplay.spokenText,
                    effectiveDisplay.spokenText,
                ),
        )
    }
    return when {
        carriedOverPaise > 0L -> {
            val deltaDisplay = passbookMaskedAmountDisplay(carriedOverPaise, hideBalances = false)
            BudgetRolloverBreakdownCopy(
                visualText =
                    stringResource(
                        R.string.passbook_budget_rollover_breakdown_positive,
                        baseDisplay.visualText,
                        deltaDisplay.visualText,
                        effectiveDisplay.visualText,
                    ),
                spokenText =
                    stringResource(
                        R.string.passbook_budget_rollover_breakdown_positive_cd,
                        baseDisplay.spokenText,
                        deltaDisplay.spokenText,
                        effectiveDisplay.spokenText,
                    ),
            )
        }
        carriedOverPaise < 0L -> {
            val deltaDisplay = passbookMaskedAmountDisplay(kotlin.math.abs(carriedOverPaise), hideBalances = false)
            BudgetRolloverBreakdownCopy(
                visualText =
                    stringResource(
                        R.string.passbook_budget_rollover_breakdown_negative,
                        baseDisplay.visualText,
                        deltaDisplay.visualText,
                        effectiveDisplay.visualText,
                    ),
                spokenText =
                    stringResource(
                        R.string.passbook_budget_rollover_breakdown_negative_cd,
                        baseDisplay.spokenText,
                        deltaDisplay.spokenText,
                        effectiveDisplay.spokenText,
                    ),
            )
        }
        else -> {
            val zeroDisplay = passbookMaskedAmountDisplay(0L, hideBalances = false)
            BudgetRolloverBreakdownCopy(
                visualText =
                    stringResource(
                        R.string.passbook_budget_rollover_breakdown_zero,
                        baseDisplay.visualText,
                        zeroDisplay.visualText,
                        effectiveDisplay.visualText,
                    ),
                spokenText =
                    stringResource(
                        R.string.passbook_budget_rollover_breakdown_zero_cd,
                        baseDisplay.spokenText,
                        effectiveDisplay.spokenText,
                    ),
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
internal fun budgetProgressContentDescription(
    scopeTitle: String,
    progress: PassbookBudgetProgress,
    spentSpokenText: String,
    limitSpokenText: String,
    hideBalances: Boolean,
    selectedAccountDisplayName: String?,
): String {
    val baseCd =
        when {
            hideBalances && selectedAccountDisplayName != null ->
                stringResource(
                    R.string.passbook_budget_progress_filtered_masked_cd,
                    scopeTitle,
                    spentSpokenText,
                    limitSpokenText,
                    selectedAccountDisplayName,
                )
            hideBalances ->
                stringResource(
                    R.string.passbook_budget_progress_masked_cd,
                    scopeTitle,
                    spentSpokenText,
                    limitSpokenText,
                )
            selectedAccountDisplayName != null ->
                stringResource(
                    R.string.passbook_budget_progress_filtered_cd,
                    scopeTitle,
                    progress.utilizationPercent,
                    spentSpokenText,
                    limitSpokenText,
                    selectedAccountDisplayName,
                )
            else ->
                stringResource(
                    R.string.passbook_budget_progress_cd,
                    scopeTitle,
                    progress.utilizationPercent,
                    spentSpokenText,
                    limitSpokenText,
                )
        }
    if (!progress.rolloverPolicy.isEnabled && progress.carriedOverPaise == 0L) {
        return baseCd
    }
    val rolloverCopy =
        budgetRolloverBreakdownCopy(
            baseLimitPaise = progress.baseLimitPaise,
            carriedOverPaise = progress.carriedOverPaise,
            effectiveLimitPaise = progress.effectiveLimitPaise,
            hideBalances = hideBalances,
        )
    return stringResource(
        R.string.passbook_budget_progress_with_rollover_cd,
        baseCd,
        rolloverCopy.spokenText,
    )
}

@Composable
internal fun resolveBudgetAlertBody(
    alert: PassbookBudgetAlertBanner,
    hideBalances: Boolean,
    isExceeded: Boolean,
    spentDisplay: MaskedAmountDisplay,
    limitDisplay: MaskedAmountDisplay,
): Pair<String, String> =
    when {
        hideBalances ->
            stringResource(R.string.passbook_budget_alert_masked_body, spentDisplay.visualText, limitDisplay.visualText) to
                stringResource(R.string.passbook_budget_alert_masked_body, spentDisplay.spokenText, limitDisplay.spokenText)
        isExceeded -> {
            val overspentDisplay = passbookMaskedAmountDisplay(alert.overspentPaise, hideBalances = false)
            stringResource(
                R.string.passbook_budget_alert_exceeded_body,
                overspentDisplay.visualText,
                spentDisplay.visualText,
                limitDisplay.visualText,
            ) to
                stringResource(
                    R.string.passbook_budget_alert_exceeded_body,
                    overspentDisplay.spokenText,
                    spentDisplay.spokenText,
                    limitDisplay.spokenText,
                )
        }
        else ->
            stringResource(R.string.passbook_budget_alert_warning_body, spentDisplay.visualText, limitDisplay.visualText) to
                stringResource(R.string.passbook_budget_alert_warning_body, spentDisplay.spokenText, limitDisplay.spokenText)
    }

@Composable
internal fun budgetProgressStatusColor(
    level: BudgetAlertLevel,
    hideBalances: Boolean,
): Color =
    passbookPrivacyStatusColor(
        hideBalances = hideBalances,
        visibleColor =
            if (level == BudgetAlertLevel.EXCEEDED_100) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
    )
