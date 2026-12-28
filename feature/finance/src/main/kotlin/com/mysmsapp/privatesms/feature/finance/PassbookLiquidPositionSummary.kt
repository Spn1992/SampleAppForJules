package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.component.mergedSemanticGroup
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.TabularDisplayStyle
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef

/**
 * Offline, read-only aggregate summary of visible liquid balances (bank accounts + wallets),
 * visible credit card bill dues, derived net liquid position, and conservative 30-day
 * safe-to-spend projection.
 */
data class PassbookLiquidPositionSummary(
    val totalLiquidBalancePaise: Long?,
    val totalCardDuesPaise: Long,
    val netLiquidPositionPaise: Long?,
    val reportingLiquidAccountCount: Int,
    val totalLiquidAccountCount: Int,
    val reportingCardDueCount: Int,
    val oldestBalanceSmsTimestampMillis: Long?,
    val includesManualCash: Boolean = false,
    val upcoming30dObligationsPaise: Long = 0L,
    val upcoming30dObligationCount: Int = 0,
    val overdueBillsPaise: Long = 0L,
    val overdueBillCount: Int = 0,
    val safeToSpend30dPaise: Long? =
        totalLiquidBalancePaise?.let { it - maxOf(upcoming30dObligationsPaise, overdueBillsPaise) },
) {
    val hasLiquidBalance: Boolean
        get() = reportingLiquidAccountCount > 0 && totalLiquidBalancePaise != null

    val hasCardDues: Boolean
        get() = reportingCardDueCount > 0

    val hasSafeToSpendShortfall: Boolean
        get() = safeToSpend30dPaise != null && safeToSpend30dPaise < 0L

    val shouldDisplay: Boolean
        get() = hasLiquidBalance || hasCardDues

    companion object {
        val EMPTY =
            PassbookLiquidPositionSummary(
                totalLiquidBalancePaise = null,
                totalCardDuesPaise = 0L,
                netLiquidPositionPaise = null,
                reportingLiquidAccountCount = 0,
                totalLiquidAccountCount = 0,
                reportingCardDueCount = 0,
                oldestBalanceSmsTimestampMillis = null,
            )
    }
}

internal object PassbookLiquidPositionTestTags {
    const val CARD = "liquid_position_summary_card"
    const val NET_POSITION_VALUE = "liquid_position_net_value"
    const val TOTAL_LIQUID_VALUE = "liquid_position_total_liquid_value"
    const val TOTAL_CARD_DUES_VALUE = "liquid_position_total_card_dues_value"
    const val COVERAGE_SUBTITLE = "liquid_position_coverage_subtitle"
    const val SAFE_TO_SPEND_ROW = "liquid_position_safe_to_spend_row"
    const val SAFE_TO_SPEND_VALUE = "liquid_position_safe_to_spend_value"
    const val SAFE_TO_SPEND_BILLS_SUBTITLE = "liquid_position_safe_to_spend_bills_subtitle"
    const val SAFE_TO_SPEND_SHORTFALL_BADGE = "liquid_position_safe_to_spend_shortfall_badge"
}

/**
 * Obligations-free aggregate summary of visible liquid balances (bank accounts + wallets),
 * visible credit card bill dues, and derived net liquid position.
 */
data class PassbookLiquidBalanceSummary(
    val totalLiquidBalancePaise: Long?,
    val totalCardDuesPaise: Long,
    val netLiquidPositionPaise: Long?,
    val reportingLiquidAccountCount: Int,
    val totalLiquidAccountCount: Int,
    val reportingCardDueCount: Int,
    val oldestBalanceSmsTimestampMillis: Long?,
    val includesManualCash: Boolean = false,
) {
    val hasLiquidBalance: Boolean
        get() = reportingLiquidAccountCount > 0 && totalLiquidBalancePaise != null

    companion object {
        val EMPTY =
            PassbookLiquidBalanceSummary(
                totalLiquidBalancePaise = null,
                totalCardDuesPaise = 0L,
                netLiquidPositionPaise = null,
                reportingLiquidAccountCount = 0,
                totalLiquidAccountCount = 0,
                reportingCardDueCount = 0,
                oldestBalanceSmsTimestampMillis = null,
            )
    }
}

internal fun computeLiquidBalanceSummary(
    accounts: List<FinancialAccountRef>,
    hiddenAccountIds: Set<String>,
    cardBillDueByAccountId: Map<String, CardBillDueSummary>,
    selectedAccountId: String? = null,
): PassbookLiquidBalanceSummary {
    val visibleAccounts =
        accounts
            .filterNot { it.accountId in hiddenAccountIds }
            .let { visible -> if (selectedAccountId != null) visible.filter { it.accountId == selectedAccountId } else visible }
    val liquidAccounts =
        visibleAccounts.filter { account ->
            val isLiquidKind =
                account.accountKind == AccountKind.BANK_ACCOUNT || account.accountKind == AccountKind.WALLET
            val isUnconfiguredCash = account.accountId == MANUAL_CASH_ACCOUNT_ID && account.reportedBalancePaise == null
            isLiquidKind && !isUnconfiguredCash
        }
    val reportingLiquidAccounts = liquidAccounts.filter { it.reportedBalancePaise != null }
    val includesManualCash = reportingLiquidAccounts.any { it.accountId == MANUAL_CASH_ACCOUNT_ID }
    val totalLiquidBalance = reportingLiquidAccounts.takeIf { it.isNotEmpty() }?.sumOf { it.reportedBalancePaise ?: 0L }
    val oldestBalanceTimestamp =
        reportingLiquidAccounts
            .asSequence()
            .filterNot { it.accountId == MANUAL_CASH_ACCOUNT_ID }
            .map { it.lastSmsTimestampMillis }
            .filter { it > 0L }
            .minOrNull()

    val cardDues =
        visibleAccounts
            .asSequence()
            .filter { it.accountKind.isCreditCard }
            .mapNotNull { cardBillDueByAccountId[it.accountId]?.remainingDuePaise?.takeIf { due -> due > 0L } }
            .toList()
    val totalCardDues = cardDues.sum()
    val netPositionOrNull = totalLiquidBalance?.let { it - totalCardDues }

    return PassbookLiquidBalanceSummary(
        totalLiquidBalancePaise = totalLiquidBalance,
        totalCardDuesPaise = totalCardDues,
        netLiquidPositionPaise = netPositionOrNull,
        reportingLiquidAccountCount = reportingLiquidAccounts.size,
        totalLiquidAccountCount = liquidAccounts.size,
        reportingCardDueCount = cardDues.size,
        oldestBalanceSmsTimestampMillis = oldestBalanceTimestamp,
        includesManualCash = includesManualCash,
    )
}

@Suppress("LongParameterList")
internal fun computeLiquidPositionSummary(
    accounts: List<FinancialAccountRef>,
    hiddenAccountIds: Set<String>,
    cardBillDueByAccountId: Map<String, CardBillDueSummary>,
    selectedAccountId: String? = null,
    upcoming30dObligationsPaise: Long = 0L,
    upcoming30dObligationCount: Int = 0,
    overdueBillsPaise: Long = 0L,
    overdueBillCount: Int = 0,
): PassbookLiquidPositionSummary {
    val balanceSummary =
        computeLiquidBalanceSummary(
            accounts = accounts,
            hiddenAccountIds = hiddenAccountIds,
            cardBillDueByAccountId = cardBillDueByAccountId,
            selectedAccountId = selectedAccountId,
        )
    val effective30dObligationsPaise = maxOf(upcoming30dObligationsPaise, overdueBillsPaise)
    val effective30dObligationCount = maxOf(upcoming30dObligationCount, overdueBillCount)
    val safeToSpendOrNull = balanceSummary.totalLiquidBalancePaise?.let { it - effective30dObligationsPaise }

    return PassbookLiquidPositionSummary(
        totalLiquidBalancePaise = balanceSummary.totalLiquidBalancePaise,
        totalCardDuesPaise = balanceSummary.totalCardDuesPaise,
        netLiquidPositionPaise = balanceSummary.netLiquidPositionPaise,
        reportingLiquidAccountCount = balanceSummary.reportingLiquidAccountCount,
        totalLiquidAccountCount = balanceSummary.totalLiquidAccountCount,
        reportingCardDueCount = balanceSummary.reportingCardDueCount,
        oldestBalanceSmsTimestampMillis = balanceSummary.oldestBalanceSmsTimestampMillis,
        includesManualCash = balanceSummary.includesManualCash,
        upcoming30dObligationsPaise = effective30dObligationsPaise,
        upcoming30dObligationCount = effective30dObligationCount,
        overdueBillsPaise = overdueBillsPaise,
        overdueBillCount = overdueBillCount,
        safeToSpend30dPaise = safeToSpendOrNull,
    )
}

@Composable
internal fun LiquidPositionSummaryCard(
    summary: PassbookLiquidPositionSummary,
    hideBalances: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!summary.shouldDisplay) return

    val netPositionPaise = summary.netLiquidPositionPaise
    val netPositionColor =
        when {
            hideBalances || netPositionPaise == null -> MaterialTheme.colorScheme.onSurface
            netPositionPaise < 0L -> MaterialTheme.colorScheme.error
            else -> MaterialTheme.colorScheme.onSurface
        }
    val coverageSubtitle = formatLiquidPositionCoverageSubtitle(summary)

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(PassbookLiquidPositionTestTags.CARD),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.passbook_liquid_position_title),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )

            Column(
                modifier = Modifier.mergedSemanticGroup(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(R.string.passbook_liquid_position_net_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (netPositionPaise != null) {
                    PassbookMaskedAmountText(
                        paise = netPositionPaise,
                        hideBalances = hideBalances,
                        style = TabularDisplayStyle,
                        color = netPositionColor,
                        modifier = Modifier.testTag(PassbookLiquidPositionTestTags.NET_POSITION_VALUE),
                    )
                } else {
                    Text(
                        text = stringResource(R.string.passbook_account_balance_unavailable),
                        style = TabularDisplayStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag(PassbookLiquidPositionTestTags.NET_POSITION_VALUE),
                    )
                }
            }

            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    FlowRow(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(20.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        LiquidPositionMetricColumn(
                            label = stringResource(R.string.passbook_liquid_position_total_liquid_label),
                            amountPaise = summary.totalLiquidBalancePaise,
                            hideBalances = hideBalances,
                            valueColor =
                                if (hideBalances) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                            valueTestTag = PassbookLiquidPositionTestTags.TOTAL_LIQUID_VALUE,
                        )
                        LiquidPositionMetricColumn(
                            label = stringResource(R.string.passbook_liquid_position_card_dues_label),
                            amountPaise = summary.totalCardDuesPaise,
                            hideBalances = hideBalances,
                            valueColor =
                                if (!hideBalances && summary.totalCardDuesPaise > 0L) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                            valueTestTag = PassbookLiquidPositionTestTags.TOTAL_CARD_DUES_VALUE,
                        )
                    }
                    if (summary.hasLiquidBalance && summary.safeToSpend30dPaise != null) {
                        SafeToSpend30dRow(
                            safeToSpendPaise = summary.safeToSpend30dPaise,
                            upcoming30dObligationsPaise = summary.upcoming30dObligationsPaise,
                            overdueBillsPaise = summary.overdueBillsPaise,
                            hasShortfall = summary.hasSafeToSpendShortfall,
                            hideBalances = hideBalances,
                        )
                    }
                }
            }

            Text(
                text = coverageSubtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(PassbookLiquidPositionTestTags.COVERAGE_SUBTITLE),
            )
        }
    }
}

@Composable
private fun SafeToSpend30dRow(
    safeToSpendPaise: Long,
    upcoming30dObligationsPaise: Long,
    overdueBillsPaise: Long,
    hasShortfall: Boolean,
    hideBalances: Boolean,
) {
    val safeDisplay = passbookMaskedAmountDisplay(safeToSpendPaise, hideBalances)
    val billsDisplay = passbookMaskedAmountDisplay(upcoming30dObligationsPaise, hideBalances)
    val overdueDisplay = passbookMaskedAmountDisplay(overdueBillsPaise, hideBalances)
    val upcomingOnlyPaise = (upcoming30dObligationsPaise - overdueBillsPaise).coerceAtLeast(0L)
    val billsSubtitle =
        formatSafeToSpendBillsSubtitle(
            upcoming30dObligationsPaise = upcoming30dObligationsPaise,
            overdueBillsPaise = overdueBillsPaise,
            upcomingOnlyPaise = upcomingOnlyPaise,
            hideBalances = hideBalances,
            billsAmountText = billsDisplay.visualText,
            overdueAmountText = overdueDisplay.visualText,
        )
    val billsSpokenSubtitle =
        formatSafeToSpendBillsSubtitle(
            upcoming30dObligationsPaise = upcoming30dObligationsPaise,
            overdueBillsPaise = overdueBillsPaise,
            upcomingOnlyPaise = upcomingOnlyPaise,
            hideBalances = hideBalances,
            billsAmountText = billsDisplay.spokenText,
            overdueAmountText = overdueDisplay.spokenText,
        )
    val shortfallText =
        when {
            overdueBillsPaise > 0L && upcomingOnlyPaise == 0L ->
                stringResource(R.string.passbook_liquid_position_safe_to_spend_shortfall_overdue_only)
            overdueBillsPaise > 0L ->
                stringResource(R.string.passbook_liquid_position_safe_to_spend_shortfall_with_overdue)
            else ->
                stringResource(R.string.passbook_liquid_position_safe_to_spend_shortfall)
        }
    val valueColor =
        when {
            hideBalances -> MaterialTheme.colorScheme.onSurface
            hasShortfall -> MaterialTheme.colorScheme.error
            else -> MaterialTheme.colorScheme.primary
        }
    val showShortfall = !hideBalances && hasShortfall
    val containerColor =
        if (showShortfall) {
            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        }
    val baseRowCd =
        stringResource(
            R.string.passbook_liquid_position_safe_to_spend_cd,
            safeDisplay.spokenText,
            billsSpokenSubtitle,
        )
    val rowCd =
        if (showShortfall) {
            "$baseRowCd. $shortfallText"
        } else {
            baseRowCd
        }

    Surface(
        shape = MaterialTheme.shapes.small,
        color = containerColor,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(PassbookLiquidPositionTestTags.SAFE_TO_SPEND_ROW)
                .passbookMaskedContainerSemantics(
                    contentDescription = rowCd,
                    liveRegion = if (showShortfall) LiveRegionMode.Polite else null,
                ),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.passbook_liquid_position_safe_to_spend_label),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                PassbookMaskedAmountText(
                    paise = safeToSpendPaise,
                    hideBalances = hideBalances,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = valueColor,
                    modifier = Modifier.testTag(PassbookLiquidPositionTestTags.SAFE_TO_SPEND_VALUE),
                )
            }
            Text(
                text = billsSubtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(PassbookLiquidPositionTestTags.SAFE_TO_SPEND_BILLS_SUBTITLE),
            )
            if (showShortfall) {
                Text(
                    text = shortfallText,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag(PassbookLiquidPositionTestTags.SAFE_TO_SPEND_SHORTFALL_BADGE),
                )
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun formatSafeToSpendBillsSubtitle(
    upcoming30dObligationsPaise: Long,
    overdueBillsPaise: Long,
    upcomingOnlyPaise: Long,
    hideBalances: Boolean,
    billsAmountText: String,
    overdueAmountText: String,
): String =
    when {
        overdueBillsPaise > 0L && upcomingOnlyPaise > 0L ->
            stringResource(
                R.string.passbook_liquid_position_safe_to_spend_after_bills_incl_overdue,
                billsAmountText,
                overdueAmountText,
            )
        overdueBillsPaise > 0L ->
            stringResource(
                R.string.passbook_liquid_position_safe_to_spend_after_overdue_only,
                overdueAmountText,
            )
        upcoming30dObligationsPaise > 0L || hideBalances ->
            stringResource(
                R.string.passbook_liquid_position_safe_to_spend_after_bills,
                billsAmountText,
            )
        else ->
            stringResource(R.string.passbook_liquid_position_safe_to_spend_no_bills)
    }

@Composable
private fun LiquidPositionMetricColumn(
    label: String,
    amountPaise: Long?,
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
        if (amountPaise != null) {
            PassbookMaskedAmountText(
                paise = amountPaise,
                hideBalances = hideBalances,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = valueColor,
                modifier = Modifier.testTag(valueTestTag),
            )
        } else {
            Text(
                text = stringResource(R.string.passbook_account_balance_unavailable),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(valueTestTag),
            )
        }
    }
}

@Composable
private fun formatLiquidPositionCoverageSubtitle(summary: PassbookLiquidPositionSummary): String {
    if (!summary.hasLiquidBalance) {
        return pluralStringResource(
            id = R.plurals.passbook_liquid_position_card_dues_only_coverage,
            count = summary.reportingCardDueCount,
            summary.reportingCardDueCount,
        )
    }
    val baseCoverageText =
        pluralStringResource(
            id = R.plurals.passbook_liquid_position_coverage,
            count = summary.totalLiquidAccountCount,
            summary.reportingLiquidAccountCount,
            summary.totalLiquidAccountCount,
        )
    val coverageText =
        if (summary.includesManualCash) {
            stringResource(R.string.passbook_liquid_position_coverage_incl_cash, baseCoverageText)
        } else {
            baseCoverageText
        }
    val oldestTimestamp = summary.oldestBalanceSmsTimestampMillis ?: return coverageText
    val oldestDate = PassbookDateFormatters.formatDayMonth(oldestTimestamp)
    return stringResource(
        R.string.passbook_liquid_position_coverage_with_date,
        coverageText,
        oldestDate,
    )
}
