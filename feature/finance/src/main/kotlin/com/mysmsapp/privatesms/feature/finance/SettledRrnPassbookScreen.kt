package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mysmsapp.privatesms.core.model.PassbookReviewCandidateKind
import com.mysmsapp.privatesms.core.model.SettledAccountKind
import com.mysmsapp.privatesms.core.model.SettledAccountSnapshot
import com.mysmsapp.privatesms.core.model.SettledFinancialTransaction
import com.mysmsapp.privatesms.core.model.SettledLedgerClassification
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

internal object SettledPassbookPalette {
    val Primary = Color(0xFF005C55)
    val OnPrimary = Color(0xFFFFFFFF)
    val PrimaryContainer = Color(0xFF0F766E)
    val OnPrimaryContainer = Color(0xFFA3FAEF)
    val OnPrimaryFixedVariant = Color(0xFF00504A)

    val Secondary = Color(0xFF4B41E1)

    val TertiaryFixedBannerBg = Color(0xFFFBF1CA)
    val TertiaryFixedDim = Color(0xFFDCC66E)
    val OnTertiaryFixedVariant = Color(0xFF534600)

    val Surface = Color(0xFFF8F9FF)
    val SurfaceContainerLowest = Color(0xFFFFFFFF)
    val OnSurface = Color(0xFF0B1C30)
    val OnSurfaceVariant = Color(0xFF3E4947)
    val OutlineVariant = Color(0xFFBDC9C6)
}

/**
 * Stitch-aligned Settled RRN Passbook screen (`SPEC.md` Sections 4.2 & 4.6).
 *
 * - Renders only verified settled transactions carrying a past-tense verb and settled reference (`RRN` or `Txn ID`).
 * - Displays the `"Needs Review"` queue at the top of Passbook with `"Mark as Transfer"`, `"Link RuPay Card"`,
 *   and `"Keep as Expense"` actions that persist reusable VPA and `last4` SQLCipher rules.
 * - Labels every account balance and card limit with `"as per last SMS on <date>"`.
 * - Does NOT render an `"Upcoming AutoPay"` forecast strip in Passbook.
 */
@Composable
fun SettledRrnPassbookScreen(
    state: SettledRrnPassbookUiState,
    onToggleHideBalances: () -> Unit,
    onToggleFilterBar: () -> Unit,
    onSelectFilter: (SettledLedgerFilter) -> Unit,
    onMarkAsTransfer: (String) -> Unit,
    onLinkRuPayCard: (String) -> Unit,
    onKeepAsExpense: (String) -> Unit,
    onOpenSourceSms: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(SettledPassbookPalette.Surface)
            .testTag("settled_rrn_passbook_screen"),
    ) {
        PassbookTopBar(
            hideBalances = state.hideBalances,
            onToggleFilterBar = onToggleFilterBar,
            onToggleHideBalances = onToggleHideBalances,
        )

        if (state.showFilterChips) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .testTag("passbook_filter_bar"),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SettledLedgerFilter.entries.forEach { filter ->
                    FilterChip(
                        selected = state.activeFilter == filter,
                        onClick = { onSelectFilter(filter) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("passbook_filter_chip_${filter.name}"),
                        label = { Text(filter.label) },
                    )
                }
            }
        }

        state.statusAnnouncement?.let { announcement ->
            Text(
                text = announcement,
                style = MaterialTheme.typography.labelSmall,
                color = SettledPassbookPalette.OnPrimaryFixedVariant,
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 2.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("passbook_live_region_status"),
            )
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "settled_summary_card") {
                SettledSummaryCard(
                    state = state,
                )
            }

            if (state.summary.needsReviewItems.isNotEmpty()) {
                item(key = "needs_review_queue") {
                    NeedsReviewQueueSection(
                        items = state.summary.needsReviewItems,
                        hideBalances = state.hideBalances,
                        onMarkAsTransfer = onMarkAsTransfer,
                        onLinkRuPayCard = onLinkRuPayCard,
                        onKeepAsExpense = onKeepAsExpense,
                    )
                }
            }

            item(key = "confirmed_settled_transactions") {
                ConfirmedSettledTransactionsSection(
                    transactions = state.filteredConfirmedTransactions,
                    hideBalances = state.hideBalances,
                    onOpenSourceSms = onOpenSourceSms,
                )
            }
        }
    }
}

@Composable
private fun PassbookTopBar(
    hideBalances: Boolean,
    onToggleFilterBar: () -> Unit,
    onToggleHideBalances: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(SettledPassbookPalette.Surface)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column {
            Text(
                text = "Passbook",
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = SettledPassbookPalette.OnSurface,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = "Settled RRN Ledger · As per SMS",
                style = MaterialTheme.typography.bodySmall,
                color = SettledPassbookPalette.OnSurfaceVariant,
            )
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onToggleFilterBar,
                modifier = Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("passbook_filter_toggle"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.FilterList,
                    contentDescription = "Filter transactions",
                    tint = SettledPassbookPalette.OnSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
            }

            IconButton(
                onClick = onToggleHideBalances,
                modifier = Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("passbook_hide_balances_toggle"),
            ) {
                Icon(
                    imageVector = if (hideBalances) {
                        Icons.Outlined.Visibility
                    } else {
                        Icons.Outlined.VisibilityOff
                    },
                    contentDescription = if (hideBalances) "Show balances" else "Hide balances",
                    tint = SettledPassbookPalette.OnSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

@Composable
private fun SettledSummaryCard(
    state: SettledRrnPassbookUiState,
) {
    val summary = state.summary
    val primaryBank = summary.accounts.firstOrNull {
        it.accountKind == SettledAccountKind.BANK_ACCOUNT && it.reportedBalancePaise != null
    } ?: summary.accounts.firstOrNull { it.accountKind == SettledAccountKind.BANK_ACCOUNT }

    val secondaryAccounts = summary.accounts.filter { account ->
        account.accountId != primaryBank?.accountId &&
            (
                account.accountKind == SettledAccountKind.RUPAY_CREDIT_CARD ||
                    account.reportedBalancePaise != null ||
                    account.availableCreditLimitPaise != null
                )
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = SettledPassbookPalette.SurfaceContainerLowest,
        border = BorderStroke(1.dp, SettledPassbookPalette.OutlineVariant.copy(alpha = 0.6f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settled_summary_card"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Net Spend · ${summary.monthLabel}",
                        style = MaterialTheme.typography.labelSmall,
                        color = SettledPassbookPalette.OnSurfaceVariant,
                    )
                    Text(
                        text = formatInr(summary.netSpendPaise, state.hideBalances),
                        style = MaterialTheme.typography.headlineSmall.copy(
                            fontSize = 20.sp,
                            lineHeight = 26.sp,
                            fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum",
                        ),
                        color = SettledPassbookPalette.OnSurface,
                        modifier = Modifier.testTag("passbook_net_spend_value"),
                    )
                }

                if (primaryBank != null) {
                    Column(
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.spacedBy(1.dp),
                        modifier = Modifier.testTag("primary_bank_balance_block"),
                    ) {
                        Text(
                            text = "${primaryBank.displayName} Bal",
                            style = MaterialTheme.typography.labelSmall,
                            color = SettledPassbookPalette.OnSurfaceVariant,
                            textAlign = TextAlign.End,
                        )
                        Text(
                            text = formatInr(primaryBank.reportedBalancePaise ?: 0L, state.hideBalances),
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Bold,
                                fontFeatureSettings = "tnum",
                            ),
                            color = SettledPassbookPalette.Primary,
                            textAlign = TextAlign.End,
                            modifier = Modifier.testTag("passbook_primary_bank_balance"),
                        )
                        Text(
                            text = "as per last SMS on ${formatDayMonth(primaryBank.lastSmsEpochMillis)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = SettledPassbookPalette.OnSurfaceVariant,
                            textAlign = TextAlign.End,
                        )
                    }
                }
            }

            if (secondaryAccounts.isNotEmpty()) {
                HorizontalDivider(color = SettledPassbookPalette.OutlineVariant.copy(alpha = 0.3f))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    secondaryAccounts.forEach { account ->
                        SecondaryAccountDisclosureRow(
                            account = account,
                            hideBalances = state.hideBalances,
                        )
                    }
                }
            }

            HorizontalDivider(color = SettledPassbookPalette.OutlineVariant.copy(alpha = 0.3f))

            Text(
                text = "${summary.ignoredPreDebitAndMandateCount} pre-debit & mandate cap SMS ignored",
                style = MaterialTheme.typography.bodySmall,
                color = SettledPassbookPalette.OnSurfaceVariant,
                modifier = Modifier.testTag("passbook_ignored_mandates_caption"),
            )
        }
    }
}

@Composable
private fun SecondaryAccountDisclosureRow(
    account: SettledAccountSnapshot,
    hideBalances: Boolean,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("account_snapshot_${account.accountId}"),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (account.accountKind) {
            SettledAccountKind.RUPAY_CREDIT_CARD -> {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${account.displayName} · Liability ${formatInr(account.cycleCardSpendPaise, hideBalances)}",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum",
                        ),
                        color = SettledPassbookPalette.Secondary,
                    )
                    val limitPart = account.availableCreditLimitPaise?.let {
                        "Avl Limit ${formatInr(it, hideBalances)} · "
                    }.orEmpty()
                    Text(
                        text = "${limitPart}as per last SMS on ${formatDayMonth(account.lastSmsEpochMillis)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = SettledPassbookPalette.OnSurfaceVariant,
                    )
                }
            }

            else -> {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${account.displayName} · Bal ${formatInr(account.reportedBalancePaise ?: 0L, hideBalances)}",
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                        color = SettledPassbookPalette.OnSurface,
                    )
                    Text(
                        text = "as per last SMS on ${formatDayMonth(account.lastSmsEpochMillis)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = SettledPassbookPalette.OnSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun NeedsReviewQueueSection(
    items: List<SettledFinancialTransaction>,
    hideBalances: Boolean,
    onMarkAsTransfer: (String) -> Unit,
    onLinkRuPayCard: (String) -> Unit,
    onKeepAsExpense: (String) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = SettledPassbookPalette.TertiaryFixedBannerBg,
        border = BorderStroke(1.dp, SettledPassbookPalette.TertiaryFixedDim),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("needs_review_section"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Needs Review (${items.size})",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color(0xFF221B00),
                    modifier = Modifier
                        .semantics { heading() }
                        .testTag("needs_review_heading"),
                )
                Text(
                    text = "Confirm transfers & RuPay UPI cards once to save rules",
                    style = MaterialTheme.typography.bodySmall,
                    color = SettledPassbookPalette.OnTertiaryFixedVariant,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items.forEach { item ->
                    NeedsReviewItemCard(
                        item = item,
                        hideBalances = hideBalances,
                        onMarkAsTransfer = { onMarkAsTransfer(item.sourceSmsId) },
                        onLinkRuPayCard = { onLinkRuPayCard(item.sourceSmsId) },
                        onKeepAsExpense = { onKeepAsExpense(item.sourceSmsId) },
                    )
                }
            }
        }
    }
}

@Composable
private fun NeedsReviewItemCard(
    item: SettledFinancialTransaction,
    hideBalances: Boolean,
    onMarkAsTransfer: () -> Unit,
    onLinkRuPayCard: () -> Unit,
    onKeepAsExpense: () -> Unit,
) {
    val isRuPayCandidate = item.reviewCandidateKind == PassbookReviewCandidateKind.RUPAY_CARD_LINK
    val cardTitle = if (isRuPayCandidate) {
        "${item.merchantDisplayName} · via UPI on XX${item.last4}"
    } else {
        item.vpaHandle ?: item.merchantDisplayName
    }

    val cardSubtitle = if (isRuPayCandidate) {
        val limitClause = item.availableLimitAfterPaise?.let { limit ->
            " · Avl Limit ${formatInr(limit, hideBalances)} as per last SMS on ${formatDayMonth(item.occurredAtEpochMillis)}"
        }.orEmpty()
        "${formatInr(item.amountPaise, hideBalances)}$limitClause · ${item.formattedReferenceLabel}"
    } else {
        "${formatInr(item.amountPaise, hideBalances)} from ${shortAccountLabel(item)} · ${item.formattedReferenceLabel}"
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = SettledPassbookPalette.SurfaceContainerLowest,
        border = BorderStroke(1.dp, SettledPassbookPalette.OutlineVariant.copy(alpha = 0.5f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("review_card_${item.sourceSmsId}"),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = cardTitle,
                    style = MaterialTheme.typography.titleMedium,
                    color = SettledPassbookPalette.OnSurface,
                )
                Text(
                    text = cardSubtitle,
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = SettledPassbookPalette.OnSurfaceVariant,
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isRuPayCandidate) {
                    Button(
                        onClick = onLinkRuPayCard,
                        shape = RoundedCornerShape(50),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = SettledPassbookPalette.Secondary,
                            contentColor = Color.White,
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("btn_link_rupay_${item.sourceSmsId}"),
                    ) {
                        Text(
                            text = "Link RuPay Card",
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                } else {
                    Button(
                        onClick = onMarkAsTransfer,
                        shape = RoundedCornerShape(50),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = SettledPassbookPalette.PrimaryContainer,
                            contentColor = SettledPassbookPalette.OnPrimary,
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("btn_mark_transfer_${item.sourceSmsId}"),
                    ) {
                        Text(
                            text = "Mark as Transfer",
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }

                OutlinedButton(
                    onClick = onKeepAsExpense,
                    shape = RoundedCornerShape(50),
                    border = BorderStroke(1.dp, SettledPassbookPalette.OutlineVariant),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = SettledPassbookPalette.SurfaceContainerLowest,
                        contentColor = if (isRuPayCandidate) SettledPassbookPalette.OnSurface else SettledPassbookPalette.Primary,
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("btn_keep_expense_${item.sourceSmsId}"),
                ) {
                    Text(
                        text = "Keep as Expense",
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
    }
}

@Composable
private fun ConfirmedSettledTransactionsSection(
    transactions: List<SettledFinancialTransaction>,
    hideBalances: Boolean,
    onOpenSourceSms: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Confirmed Settled Transactions",
            style = MaterialTheme.typography.titleMedium,
            color = SettledPassbookPalette.OnSurface,
            modifier = Modifier
                .padding(horizontal = 4.dp)
                .semantics { heading() },
        )

        Surface(
            shape = RoundedCornerShape(12.dp),
            color = SettledPassbookPalette.SurfaceContainerLowest,
            border = BorderStroke(1.dp, SettledPassbookPalette.OutlineVariant.copy(alpha = 0.6f)),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("confirmed_transactions_card"),
        ) {
            if (transactions.isEmpty()) {
                Text(
                    text = "No settled transactions match the active filter.",
                    style = MaterialTheme.typography.bodySmall,
                    color = SettledPassbookPalette.OnSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            } else {
                Column {
                    transactions.forEachIndexed { index, txn ->
                        if (index > 0) {
                            HorizontalDivider(color = SettledPassbookPalette.OutlineVariant.copy(alpha = 0.4f))
                        }
                        ConfirmedSettledTransactionRow(
                            txn = txn,
                            hideBalances = hideBalances,
                            onClick = { onOpenSourceSms(txn.sourceSmsId) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ConfirmedSettledTransactionRow(
    txn: SettledFinancialTransaction,
    hideBalances: Boolean,
    onClick: () -> Unit,
) {
    val isSelfTransfer = txn.classification == SettledLedgerClassification.SELF_TRANSFER
    val subtitle = when (txn.classification) {
        SettledLedgerClassification.SELF_TRANSFER -> "Rule saved: Self-Transfer · Excluded"
        SettledLedgerClassification.RUPAY_CARD_SPEND -> "${txn.institution} ··${txn.last4} · ${txn.formattedReferenceLabel}"
        else -> "${shortAccountLabel(txn)} · ${txn.formattedReferenceLabel}"
    }
    val amountText = when {
        hideBalances -> "₹•••••"
        isSelfTransfer -> formatInr(txn.amountPaise, hideBalances = false)
        else -> "-${formatInr(txn.amountPaise, hideBalances = false)}"
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(
                role = Role.Button,
                onClickLabel = "Open source SMS for ${txn.merchantDisplayName}",
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("confirmed_row_${txn.sourceSmsId}"),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = txn.merchantDisplayName,
                style = MaterialTheme.typography.titleMedium,
                color = SettledPassbookPalette.OnSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = SettledPassbookPalette.OnSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Text(
            text = amountText,
            style = MaterialTheme.typography.titleMedium.copy(
                fontWeight = FontWeight.Bold,
                fontFeatureSettings = "tnum",
            ),
            color = if (isSelfTransfer) SettledPassbookPalette.OnSurfaceVariant else SettledPassbookPalette.OnSurface,
        )
    }
}

private fun shortAccountLabel(txn: SettledFinancialTransaction): String = when (txn.accountKind) {
    SettledAccountKind.BANK_ACCOUNT -> "${txn.institution.removeSuffix(" Bank")} ··${txn.last4}"
    else -> "${txn.institution} ··${txn.last4}"
}

internal fun formatInr(paise: Long, hideBalances: Boolean): String {
    if (hideBalances) return "₹•••••"
    val negative = paise < 0L
    val absPaise = abs(paise)
    val rupees = absPaise / 100L
    val remainderPaise = absPaise % 100L
    val groupedRupees = formatIndianGrouping(rupees)
    val decimals = if (remainderPaise == 0L) "" else String.format(Locale.ENGLISH, ".%02d", remainderPaise)
    return if (negative) "-₹$groupedRupees$decimals" else "₹$groupedRupees$decimals"
}

private fun formatIndianGrouping(rupees: Long): String {
    val digits = rupees.toString()
    if (digits.length <= 3) return digits
    val lastThree = digits.takeLast(3)
    val rest = digits.dropLast(3)
    val chunks = mutableListOf<String>()
    var cursor = rest.length
    while (cursor > 0) {
        val start = (cursor - 2).coerceAtLeast(0)
        chunks.add(0, rest.substring(start, cursor))
        cursor = start
    }
    return chunks.joinToString(",") + "," + lastThree
}

private val PASSBOOK_IST_ZONE: ZoneId = ZoneId.of("Asia/Kolkata")
private val DAY_MONTH_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("dd MMM", Locale.ENGLISH)

internal fun formatDayMonth(epochMillis: Long): String {
    val formatted = Instant.ofEpochMilli(epochMillis).atZone(PASSBOOK_IST_ZONE).format(DAY_MONTH_FORMATTER)
    return formatted.removePrefix("0")
}
