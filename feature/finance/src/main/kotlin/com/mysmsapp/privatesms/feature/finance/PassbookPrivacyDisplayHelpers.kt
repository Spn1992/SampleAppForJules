@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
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

internal data class PaceMarkerColors(
    val strokeColor: Color,
    val haloColor: Color,
)

internal fun resolvePaceMarkerColors(
    colorScheme: ColorScheme,
    indicatorColor: Color,
    clampedFraction: Float,
    clampedProgress: Float,
    explicitMarkerColor: Color = Color.Unspecified,
): PaceMarkerColors {
    val darkPolarity =
        if (colorScheme.surface.luminance() < colorScheme.onSurface.luminance()) {
            colorScheme.surface
        } else {
            colorScheme.onSurface
        }
    val lightPolarity =
        if (colorScheme.surface.luminance() >= colorScheme.onSurface.luminance()) {
            colorScheme.surface
        } else {
            colorScheme.onSurface
        }
    val strokeColor =
        when {
            explicitMarkerColor != Color.Unspecified -> explicitMarkerColor
            clampedFraction <= clampedProgress -> {
                val onIndicator = colorScheme.contentColorFor(indicatorColor)
                if (onIndicator != Color.Unspecified) {
                    onIndicator.copy(alpha = 1f)
                } else {
                    (if (indicatorColor.luminance() > 0.5f) darkPolarity else lightPolarity).copy(alpha = 1f)
                }
            }
            else -> colorScheme.onSurface.copy(alpha = 1f)
        }
    val haloColor = (if (strokeColor.luminance() > 0.5f) darkPolarity else lightPolarity).copy(alpha = 1f)
    return PaceMarkerColors(strokeColor = strokeColor, haloColor = haloColor)
}

@Suppress("LongParameterList")
@Composable
internal fun PassbookPrivacyGatedProgressBar(
    hideBalances: Boolean,
    contentDescription: String,
    progress: () -> Float,
    color: Color,
    modifier: Modifier = Modifier,
    markerFraction: Float? = null,
    markerColor: Color = Color.Unspecified,
    markerTestTag: String? = null,
) {
    if (!hideBalances) {
        if (markerFraction == null) {
            AccessibleProgressIndicator(
                contentDescription = contentDescription,
                variant = AccessibleProgressIndicatorVariant.Linear,
                progress = progress,
                modifier = modifier,
                color = color,
            )
        } else {
            val clampedFraction = markerFraction.coerceIn(0f, 1f)
            val clampedProgress = progress().coerceIn(0f, 1f)
            val resolvedMarkerColors =
                resolvePaceMarkerColors(
                    colorScheme = MaterialTheme.colorScheme,
                    indicatorColor = color,
                    clampedFraction = clampedFraction,
                    clampedProgress = clampedProgress,
                    explicitMarkerColor = markerColor,
                )
            Box(modifier = modifier) {
                AccessibleProgressIndicator(
                    contentDescription = contentDescription,
                    variant = AccessibleProgressIndicatorVariant.Linear,
                    progress = progress,
                    modifier = Modifier.fillMaxSize(),
                    color = color,
                )
                Canvas(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .then(if (markerTestTag != null) Modifier.testTag(markerTestTag) else Modifier),
                ) {
                    val strokePx = 2.dp.toPx()
                    val haloStrokePx = 3.dp.toPx()
                    val x =
                        (size.width * clampedFraction)
                            .coerceIn(haloStrokePx / 2f, (size.width - haloStrokePx / 2f).coerceAtLeast(0f))
                    drawLine(
                        color = resolvedMarkerColors.haloColor,
                        start = Offset(x = x, y = 0f),
                        end = Offset(x = x, y = size.height),
                        strokeWidth = haloStrokePx,
                        cap = StrokeCap.Round,
                    )
                    drawLine(
                        color = resolvedMarkerColors.strokeColor,
                        start = Offset(x = x, y = 0f),
                        end = Offset(x = x, y = size.height),
                        strokeWidth = strokePx,
                        cap = StrokeCap.Round,
                    )
                }
            }
        }
    }
}

internal data class BudgetPaceLineCopy(
    val visualText: String,
    val spokenText: String,
)

internal fun isBudgetExceeded(progress: PassbookBudgetProgress): Boolean = progress.overspentPaise > 0L || progress.remainingPaise <= 0L

@Composable
internal fun budgetPaceLineColor(progress: PassbookBudgetProgress): Color =
    if (isBudgetExceeded(progress) || progress.isPacingAhead) {
        MaterialTheme.colorScheme.error
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

@Composable
internal fun budgetPaceLineCopy(
    progress: PassbookBudgetProgress,
    hideBalances: Boolean,
): BudgetPaceLineCopy? {
    if (hideBalances) return null
    val elapsedDays = progress.elapsedDays ?: return null
    val totalCycleDays = progress.totalCycleDays ?: return null
    val projectedPaise = progress.projectedMonthEndSpendPaise ?: return null
    val projectedDisplay = passbookMaskedAmountDisplay(projectedPaise, hideBalances = false)
    if (isBudgetExceeded(progress)) {
        return BudgetPaceLineCopy(
            visualText =
                stringResource(
                    R.string.passbook_budget_pace_line_exceeded,
                    elapsedDays,
                    totalCycleDays,
                    projectedDisplay.visualText,
                ),
            spokenText =
                stringResource(
                    R.string.passbook_budget_pace_line_exceeded_cd,
                    elapsedDays,
                    totalCycleDays,
                    projectedDisplay.spokenText,
                ),
        )
    }
    val dailySafePaise = progress.dailySafeToSpendPaise ?: return null
    val dailyDisplay = passbookMaskedAmountDisplay(dailySafePaise, hideBalances = false)
    val visual =
        stringResource(
            if (progress.isPacingAhead) {
                R.string.passbook_budget_pace_line_ahead
            } else {
                R.string.passbook_budget_pace_line
            },
            elapsedDays,
            totalCycleDays,
            dailyDisplay.visualText,
            projectedDisplay.visualText,
        )
    val spoken =
        stringResource(
            if (progress.isPacingAhead) {
                R.string.passbook_budget_pace_line_ahead_cd
            } else {
                R.string.passbook_budget_pace_line_on_track_cd
            },
            elapsedDays,
            totalCycleDays,
            dailyDisplay.spokenText,
            projectedDisplay.spokenText,
        )
    return BudgetPaceLineCopy(visualText = visual, spokenText = spoken)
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
    val withRolloverCd =
        if (!progress.rolloverPolicy.isEnabled && progress.carriedOverPaise == 0L) {
            baseCd
        } else {
            val rolloverCopy =
                budgetRolloverBreakdownCopy(
                    baseLimitPaise = progress.baseLimitPaise,
                    carriedOverPaise = progress.carriedOverPaise,
                    effectiveLimitPaise = progress.effectiveLimitPaise,
                    hideBalances = hideBalances,
                )
            stringResource(
                R.string.passbook_budget_progress_with_rollover_cd,
                baseCd,
                rolloverCopy.spokenText,
            )
        }
    val paceCopy = budgetPaceLineCopy(progress = progress, hideBalances = hideBalances)
    return if (paceCopy != null) {
        stringResource(
            R.string.passbook_budget_progress_with_pace_cd,
            withRolloverCd,
            paceCopy.spokenText,
        )
    } else {
        withRolloverCd
    }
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
