package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.component.mergedSemanticGroup
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.TabularDisplayStyle
import kotlin.math.abs

internal object PassbookNetWorthTestTags {
    const val SUMMARY_CARD = "passbook_net_worth_summary_card"
    const val TOTAL_NET_WORTH_VALUE = "passbook_net_worth_total_value"
    const val TOTAL_ASSETS_VALUE = "passbook_net_worth_total_assets_value"
    const val TOTAL_LIABILITIES_VALUE = "passbook_net_worth_total_liabilities_value"
    const val NET_LIQUID_POSITION_VALUE = "passbook_net_worth_liquid_position_value"
    const val ADD_ACCOUNT_CTA = "passbook_net_worth_add_account_cta"
    const val DEBT_PAYOFF_PLANNER_CTA = "passbook_net_worth_debt_planner_cta"
    const val TREND_CARD = "passbook_net_worth_trend_card"
    const val TREND_EMPTY = "passbook_net_worth_trend_empty"

    fun trendMonthRow(monthKey: String): String = "passbook_net_worth_trend_row_$monthKey"
}

@Composable
internal fun PassbookNetWorthSummaryCard(
    summary: PassbookNetWorthSummary,
    hideBalances: Boolean,
    onAddManualAccountClick: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenDebtPayoffPlannerClick: (() -> Unit)? = null,
) {
    val netWorthColor =
        when {
            hideBalances -> MaterialTheme.colorScheme.onSurface
            summary.totalNetWorthPaise < 0L -> MaterialTheme.colorScheme.error
            else -> MaterialTheme.colorScheme.onSurface
        }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(PassbookNetWorthTestTags.SUMMARY_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                SectionHeader(
                    title = stringResource(R.string.passbook_net_worth_card_title),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                OutlinedButton(
                    onClick = onAddManualAccountClick,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookNetWorthTestTags.ADD_ACCOUNT_CTA),
                ) {
                    Text(
                        text =
                            if (summary.visibleManualAccountCount > 0) {
                                stringResource(R.string.passbook_net_worth_manage_cta)
                            } else {
                                stringResource(R.string.passbook_net_worth_add_account_cta)
                            },
                    )
                }
            }

            Column(
                modifier = Modifier.mergedSemanticGroup(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(R.string.passbook_net_worth_total_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                PassbookMaskedAmountText(
                    paise = summary.totalNetWorthPaise,
                    hideBalances = hideBalances,
                    style = TabularDisplayStyle,
                    color = netWorthColor,
                    modifier = Modifier.testTag(PassbookNetWorthTestTags.TOTAL_NET_WORTH_VALUE),
                )
            }

            NetWorthBreakdownPanel(
                summary = summary,
                hideBalances = hideBalances,
            )

            Text(
                text =
                    if (summary.visibleManualAccountCount > 0) {
                        stringResource(
                            R.string.passbook_net_worth_breakdown_summary,
                            summary.visibleManualAssetCount,
                            summary.visibleManualLiabilityCount,
                        )
                    } else {
                        stringResource(R.string.passbook_net_worth_empty_subtitle)
                    },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (onOpenDebtPayoffPlannerClick != null) {
                OutlinedButton(
                    onClick = onOpenDebtPayoffPlannerClick,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag(PassbookNetWorthTestTags.DEBT_PAYOFF_PLANNER_CTA),
                ) {
                    Text(text = stringResource(R.string.passbook_net_worth_debt_planner_cta))
                }
            }
        }
    }
}

@Composable
private fun NetWorthBreakdownPanel(
    summary: PassbookNetWorthSummary,
    hideBalances: Boolean,
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        FlowRow(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            NetWorthMetricColumn(
                label = stringResource(R.string.passbook_net_worth_total_assets_label),
                amountPaise = summary.totalAssetsPaise,
                hideBalances = hideBalances,
                valueColor =
                    if (hideBalances) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
                valueTestTag = PassbookNetWorthTestTags.TOTAL_ASSETS_VALUE,
            )
            NetWorthMetricColumn(
                label = stringResource(R.string.passbook_net_worth_total_liabilities_label),
                amountPaise = summary.totalLiabilitiesPaise,
                hideBalances = hideBalances,
                valueColor =
                    if (!hideBalances && summary.totalLiabilitiesPaise > 0L) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                valueTestTag = PassbookNetWorthTestTags.TOTAL_LIABILITIES_VALUE,
            )
            summary.netLiquidPositionPaise?.let { liquidNet ->
                NetWorthMetricColumn(
                    label = stringResource(R.string.passbook_net_worth_liquid_position_label),
                    amountPaise = liquidNet,
                    hideBalances = hideBalances,
                    valueColor =
                        if (!hideBalances && liquidNet < 0L) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                    valueTestTag = PassbookNetWorthTestTags.NET_LIQUID_POSITION_VALUE,
                )
            }
        }
    }
}

@Composable
private fun NetWorthMetricColumn(
    label: String,
    amountPaise: Long,
    hideBalances: Boolean,
    valueColor: Color,
    valueTestTag: String,
) {
    Column(
        modifier = Modifier.mergedSemanticGroup(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        PassbookMaskedAmountText(
            paise = amountPaise,
            hideBalances = hideBalances,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = valueColor,
            modifier = Modifier.testTag(valueTestTag),
        )
    }
}

@Composable
internal fun PassbookNetWorthTrendCard(
    trend: PassbookNetWorthTrendSummary,
    hideBalances: Boolean,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(PassbookNetWorthTestTags.TREND_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.passbook_net_worth_trend_title),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (trend.isEmpty) {
                Text(
                    text = stringResource(R.string.passbook_net_worth_trend_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag(PassbookNetWorthTestTags.TREND_EMPTY),
                )
            } else {
                val maxAbs = trend.maxAbsNetWorthPaise.coerceAtLeast(1L)
                trend.points.forEach { point ->
                    NetWorthTrendMonthRow(
                        point = point,
                        maxAbsNetWorthPaise = maxAbs,
                        hideBalances = hideBalances,
                    )
                }
            }
        }
    }
}

@Composable
private fun NetWorthTrendMonthRow(
    point: PassbookNetWorthTrendPoint,
    maxAbsNetWorthPaise: Long,
    hideBalances: Boolean,
) {
    val netWorthDisplay = passbookMaskedAmountDisplay(point.netWorthPaise, hideBalances)
    val assetsDisplay = passbookMaskedAmountDisplay(point.totalAssetsPaise, hideBalances)
    val liabilitiesDisplay = passbookMaskedAmountDisplay(point.totalLiabilitiesPaise, hideBalances)
    val deltaText = point.deltaFromPreviousPaise?.let { formatSignedCashflowDisplay(it, hideBalances) }
    val deltaSpoken =
        point.deltaFromPreviousPaise
            ?.let { delta ->
                stringResource(
                    R.string.passbook_net_worth_trend_delta_cd,
                    formatSignedCashflowContentDescription(delta, hideBalances),
                )
            }.orEmpty()
    val rowCd =
        stringResource(
            R.string.passbook_net_worth_trend_row_cd,
            point.monthLabel,
            netWorthDisplay.spokenText,
            assetsDisplay.spokenText,
            liabilitiesDisplay.spokenText,
            deltaSpoken,
        )
    val fraction = (abs(point.netWorthPaise).toDouble() / maxAbsNetWorthPaise.toDouble()).toFloat().coerceIn(0f, 1f)
    val valueColor = netWorthTrendValueColor(point.netWorthPaise, hideBalances)
    val deltaColor = netWorthTrendDeltaColor(point.deltaFromPreviousPaise, hideBalances)

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp)
                .testTag(PassbookNetWorthTestTags.trendMonthRow(point.monthKey))
                .passbookMaskedContainerSemantics(contentDescription = rowCd),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(2.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = point.monthLabel,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (point.isCurrentMonth) FontWeight.SemiBold else FontWeight.Normal,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = netWorthDisplay.visualText,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = valueColor,
            )
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = stringResource(R.string.passbook_net_worth_trend_assets_short, assetsDisplay.visualText),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text =
                    stringResource(
                        R.string.passbook_net_worth_trend_liabilities_short,
                        liabilitiesDisplay.visualText,
                    ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (deltaText != null) {
                Text(
                    text = deltaText,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = deltaColor,
                )
            }
        }
        if (!hideBalances) {
            AccessibleProgressIndicator(
                contentDescription = rowCd,
                variant = AccessibleProgressIndicatorVariant.Linear,
                progress = { fraction },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(6.dp),
                color =
                    if (point.netWorthPaise < 0L) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
            )
        }
    }
}

@Composable
private fun netWorthTrendValueColor(
    netWorthPaise: Long,
    hideBalances: Boolean,
): Color =
    if (!hideBalances && netWorthPaise < 0L) {
        MaterialTheme.colorScheme.error
    } else {
        MaterialTheme.colorScheme.onSurface
    }

@Composable
private fun netWorthTrendDeltaColor(
    deltaPaise: Long?,
    hideBalances: Boolean,
): Color =
    when {
        hideBalances || deltaPaise == null -> MaterialTheme.colorScheme.onSurfaceVariant
        deltaPaise > 0L -> MaterialTheme.colorScheme.primary
        deltaPaise < 0L -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
