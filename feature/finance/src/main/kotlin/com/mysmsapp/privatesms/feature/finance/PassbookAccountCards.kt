package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef

@Composable
internal fun AccountAndCardGrid(
    accounts: List<FinancialAccountRef>,
    selectedAccountId: String?,
    hideBalances: Boolean,
    onToggleAccountFilter: (String) -> Unit,
) {
    if (accounts.isEmpty()) return

    val partitionedAccounts = remember(accounts) { partitionPassbookAccounts(accounts) }
    val carouselAccounts = partitionedAccounts.carouselAccounts
    val walletAccounts = partitionedAccounts.walletAccounts
    val firstBankId = partitionedAccounts.firstBankId
    val firstRuPayId = partitionedAccounts.firstRuPayId

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.passbook_accounts_header, accounts.size),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                modifier =
                    Modifier
                        .weight(1f)
                        .semantics { heading() }
                        .testTag("accounts_and_cards_header"),
            )
            if (carouselAccounts.size > 1) {
                Text(
                    text = stringResource(R.string.passbook_accounts_swipe_hint),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (carouselAccounts.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("accounts_carousel"),
            ) {
                itemsIndexed(
                    items = carouselAccounts,
                    key = { _, account -> account.accountId },
                ) { _, account ->
                    val isSelected = account.accountId == selectedAccountId
                    when (account.accountKind) {
                        AccountKind.BANK_ACCOUNT ->
                            BankAccountCarouselCard(
                                account = account,
                                isSelected = isSelected,
                                hideBalances = hideBalances,
                                legacyTestTag = if (account.accountId == firstBankId) "bank_account_tile" else null,
                                onClick = { onToggleAccountFilter(account.accountId) },
                            )

                        AccountKind.RUPAY_CREDIT_CARD ->
                            RuPayCardCarouselCard(
                                account = account,
                                isSelected = isSelected,
                                hideBalances = hideBalances,
                                legacyTestTag = if (account.accountId == firstRuPayId) "rupay_card_tile" else null,
                                onClick = { onToggleAccountFilter(account.accountId) },
                            )

                        AccountKind.WALLET -> Unit
                    }
                }
            }
        }

        if (walletAccounts.isNotEmpty()) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                walletAccounts.forEach { wallet ->
                    WalletAccountStrip(
                        wallet = wallet,
                        isSelected = wallet.accountId == selectedAccountId,
                        hideBalances = hideBalances,
                        onClick = { onToggleAccountFilter(wallet.accountId) },
                    )
                }
            }
        }
    }
}

private data class PartitionedPassbookAccounts(
    val carouselAccounts: List<FinancialAccountRef>,
    val walletAccounts: List<FinancialAccountRef>,
    val firstBankId: String?,
    val firstRuPayId: String?,
)

private fun partitionPassbookAccounts(accounts: List<FinancialAccountRef>): PartitionedPassbookAccounts {
    val carousel = ArrayList<FinancialAccountRef>(accounts.size)
    val wallets = ArrayList<FinancialAccountRef>()
    var bankId: String? = null
    var rupayId: String? = null
    for (account in accounts) {
        when (account.accountKind) {
            AccountKind.BANK_ACCOUNT -> {
                carousel.add(account)
                if (bankId == null) bankId = account.accountId
            }
            AccountKind.RUPAY_CREDIT_CARD -> {
                carousel.add(account)
                if (rupayId == null) rupayId = account.accountId
            }
            AccountKind.WALLET -> wallets.add(account)
        }
    }
    return PartitionedPassbookAccounts(
        carouselAccounts = carousel,
        walletAccounts = wallets,
        firstBankId = bankId,
        firstRuPayId = rupayId,
    )
}

@Composable
private fun BankAccountCarouselCard(
    account: FinancialAccountRef,
    isSelected: Boolean,
    hideBalances: Boolean,
    legacyTestTag: String?,
    onClick: () -> Unit,
) {
    val dateDisclosure = SmsDateFormatter.formatAsPerLastSms(account.lastSmsTimestampMillis)
    val balanceText =
        account.reportedBalancePaise?.let { paise ->
            InrCurrencyFormatter.formatMaskedOrValue(paise, hideBalances)
        } ?: stringResource(R.string.passbook_account_balance_unavailable)
    val filterActionHint =
        if (isSelected) {
            stringResource(R.string.passbook_account_selected_hint)
        } else {
            stringResource(R.string.passbook_account_unselected_hint)
        }
    val cardDescription =
        stringResource(
            R.string.passbook_account_bank_cd,
            account.displayName,
            balanceText,
            dateDisclosure,
            filterActionHint,
        )

    Box(
        modifier = if (legacyTestTag != null) Modifier.testTag(legacyTestTag) else Modifier,
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color =
                if (isSelected) {
                    MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f)
                } else {
                    MaterialTheme.colorScheme.surfaceContainerLowest
                },
            border =
                if (isSelected) {
                    BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
                } else {
                    BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                },
            modifier =
                Modifier
                    .widthIn(min = 168.dp, max = 260.dp)
                    .heightIn(min = 128.dp)
                    .clickable(onClick = onClick)
                    .semantics(mergeDescendants = true) {
                        role = Role.Button
                        selected = isSelected
                        contentDescription = cardDescription
                    }.testTag("account_card_${account.accountId}"),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = account.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.passbook_account_avl_bal),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = balanceText,
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = dateDisclosure,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun RuPayCardCarouselCard(
    account: FinancialAccountRef,
    isSelected: Boolean,
    hideBalances: Boolean,
    legacyTestTag: String?,
    onClick: () -> Unit,
) {
    val dateDisclosure = SmsDateFormatter.formatAsPerLastSms(account.lastSmsTimestampMillis)
    val upiSpendText =
        InrCurrencyFormatter.formatMaskedOrValue(
            account.cycleUpiSpendPaise,
            hideBalances,
        )
    val limitText =
        account.availableCreditLimitPaise?.let { paise ->
            InrCurrencyFormatter.formatMaskedOrValue(paise, hideBalances)
        } ?: stringResource(R.string.passbook_account_limit_unavailable)
    val filterActionHint =
        if (isSelected) {
            stringResource(R.string.passbook_account_selected_hint)
        } else {
            stringResource(R.string.passbook_account_unselected_hint)
        }
    val cardDescription =
        stringResource(
            R.string.passbook_account_rupay_cd,
            account.displayName,
            upiSpendText,
            limitText,
            dateDisclosure,
            filterActionHint,
        )

    Box(
        modifier = if (legacyTestTag != null) Modifier.testTag(legacyTestTag) else Modifier,
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color =
                if (isSelected) {
                    MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f)
                } else {
                    MaterialTheme.colorScheme.surfaceContainerLowest
                },
            border =
                if (isSelected) {
                    BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
                } else {
                    BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                },
            modifier =
                Modifier
                    .widthIn(min = 168.dp, max = 260.dp)
                    .heightIn(min = 128.dp)
                    .clickable(onClick = onClick)
                    .semantics(mergeDescendants = true) {
                        role = Role.Button
                        selected = isSelected
                        contentDescription = cardDescription
                    }.testTag("account_card_${account.accountId}"),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = account.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    StateBadgePill(
                        text = stringResource(R.string.passbook_account_card_liability),
                        backgroundColor = MaterialTheme.colorScheme.secondaryContainer,
                        textColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val upiSpendPrefix = stringResource(R.string.passbook_account_upi_spend_prefix)
                    Text(
                        text =
                            buildAnnotatedString {
                                append(upiSpendPrefix)
                                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)) {
                                    append(upiSpendText)
                                }
                            },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(R.string.passbook_account_avl_limit, limitText),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = dateDisclosure,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun WalletAccountStrip(
    wallet: FinancialAccountRef,
    isSelected: Boolean,
    hideBalances: Boolean,
    onClick: () -> Unit,
) {
    val dateDisclosure = SmsDateFormatter.formatAsPerLastSms(wallet.lastSmsTimestampMillis)
    val balanceText =
        wallet.reportedBalancePaise?.let { paise ->
            InrCurrencyFormatter.formatMaskedOrValue(paise, hideBalances)
        } ?: stringResource(R.string.passbook_account_balance_unavailable)
    val filterActionHint =
        if (isSelected) {
            stringResource(R.string.passbook_account_selected_hint)
        } else {
            stringResource(R.string.passbook_account_unselected_hint)
        }
    val cardDescription =
        stringResource(
            R.string.passbook_account_wallet_cd,
            wallet.displayName,
            balanceText,
            dateDisclosure,
            filterActionHint,
        )

    Surface(
        shape = RoundedCornerShape(12.dp),
        color =
            if (isSelected) {
                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f)
            } else {
                MaterialTheme.colorScheme.surfaceContainerLowest
            },
        border =
            if (isSelected) {
                BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
            } else {
                BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            },
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(onClick = onClick)
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    selected = isSelected
                    contentDescription = cardDescription
                }.testTag("account_card_${wallet.accountId}"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "${wallet.displayName} · $dateDisclosure",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.passbook_account_bal_short, balanceText),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}
