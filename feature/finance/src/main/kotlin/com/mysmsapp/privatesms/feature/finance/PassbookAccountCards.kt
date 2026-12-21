@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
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
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef

object PassbookAccountCardsTestTags {
    const val MANAGE_ACCOUNTS_BUTTON = "passbook_manage_accounts_button"
    const val HIDDEN_ACCOUNTS_BANNER = "passbook_hidden_accounts_banner"
    const val MANAGE_ACCOUNTS_SHEET = "passbook_manage_accounts_sheet"
    const val RESTORE_ALL_BUTTON = "passbook_restore_all_accounts_button"

    fun accountToggle(accountId: String): String = "passbook_account_toggle_$accountId"

    fun accountRenameButton(accountId: String): String = "passbook_account_rename_$accountId"

    fun accountNicknameInput(accountId: String): String = "passbook_account_nickname_input_$accountId"

    fun accountNicknameSaveButton(accountId: String): String = "passbook_account_nickname_save_$accountId"

    fun accountNicknameClearButton(accountId: String): String = "passbook_account_nickname_clear_$accountId"

    fun cardBillSummary(accountId: String): String = "card_bill_summary_$accountId"

    fun cardViewBillButton(accountId: String): String = "card_view_bill_$accountId"
}

@Suppress("LongParameterList")
@Composable
internal fun AccountAndCardGrid(
    accounts: List<FinancialAccountRef>,
    selectedAccountId: String?,
    hideBalances: Boolean,
    onToggleAccountFilter: (String) -> Unit,
    hiddenAccounts: List<FinancialAccountRef> = emptyList(),
    accountNicknames: Map<String, String> = emptyMap(),
    onOpenManageAccounts: (() -> Unit)? = null,
    cardBillDueByAccountId: Map<String, CardBillDueSummary> = emptyMap(),
    referenceTimeMillis: Long = System.currentTimeMillis(),
    onOpenBillReminder: (String) -> Unit = {},
) {
    if (accounts.isEmpty() && hiddenAccounts.isEmpty()) return

    val partitionedAccounts = remember(accounts) { partitionPassbookAccounts(accounts) }
    val carouselAccounts = partitionedAccounts.carouselAccounts
    val walletAccounts = partitionedAccounts.walletAccounts
    val firstBankId = partitionedAccounts.firstBankId
    val firstRuPayId = partitionedAccounts.firstRuPayId

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        AccountAndCardGridHeader(
            visibleAccountCount = accounts.size,
            showSwipeHint = carouselAccounts.size > 1,
            onOpenManageAccounts = onOpenManageAccounts,
        )

        if (hiddenAccounts.isNotEmpty() && onOpenManageAccounts != null) {
            HiddenAccountsBanner(
                hiddenCount = hiddenAccounts.size,
                onClick = onOpenManageAccounts,
            )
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
                                displayLabel = resolveAccountDisplayName(account, accountNicknames),
                                isSelected = isSelected,
                                hideBalances = hideBalances,
                                legacyTestTag = if (account.accountId == firstBankId) "bank_account_tile" else null,
                                onClick = { onToggleAccountFilter(account.accountId) },
                            )

                        AccountKind.RUPAY_CREDIT_CARD ->
                            RuPayCardCarouselCard(
                                account = account,
                                displayLabel = resolveAccountDisplayName(account, accountNicknames),
                                isSelected = isSelected,
                                hideBalances = hideBalances,
                                legacyTestTag = if (account.accountId == firstRuPayId) "rupay_card_tile" else null,
                                billDue = cardBillDueByAccountId[account.accountId],
                                referenceTimeMillis = referenceTimeMillis,
                                onOpenBillReminder = onOpenBillReminder,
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
                        displayLabel = resolveAccountDisplayName(wallet, accountNicknames),
                        isSelected = wallet.accountId == selectedAccountId,
                        hideBalances = hideBalances,
                        onClick = { onToggleAccountFilter(wallet.accountId) },
                    )
                }
            }
        }
    }
}

@Composable
private fun AccountAndCardGridHeader(
    visibleAccountCount: Int,
    showSwipeHint: Boolean,
    onOpenManageAccounts: (() -> Unit)?,
) {
    FlowRow(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.passbook_accounts_header, visibleAccountCount),
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
            modifier =
                Modifier
                    .padding(end = 8.dp)
                    .semantics { heading() }
                    .testTag("accounts_and_cards_header"),
        )
        if (showSwipeHint || onOpenManageAccounts != null) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (showSwipeHint) {
                    Text(
                        text = stringResource(R.string.passbook_accounts_swipe_hint),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (onOpenManageAccounts != null) {
                    TextButton(
                        onClick = onOpenManageAccounts,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(PassbookAccountCardsTestTags.MANAGE_ACCOUNTS_BUTTON),
                    ) {
                        Text(text = stringResource(R.string.passbook_accounts_manage_button))
                    }
                }
            }
        }
    }
}

@Composable
private fun HiddenAccountsBanner(
    hiddenCount: Int,
    onClick: () -> Unit,
) {
    val bannerText = pluralStringResource(R.plurals.passbook_accounts_hidden_banner, hiddenCount, hiddenCount)
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .heightIn(min = 48.dp)
                .clickable(onClick = onClick)
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    contentDescription = bannerText
                }.testTag(PassbookAccountCardsTestTags.HIDDEN_ACCOUNTS_BANNER),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                text = bannerText,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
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

@Suppress("LongParameterList")
@Composable
private fun BankAccountCarouselCard(
    account: FinancialAccountRef,
    displayLabel: String,
    isSelected: Boolean,
    hideBalances: Boolean,
    legacyTestTag: String?,
    onClick: () -> Unit,
) {
    val originalDisplayLabel = formatAccountDisplayLabel(account)
    val hasCustomNickname = displayLabel != originalDisplayLabel
    val dateDisclosure =
        stringResource(
            R.string.passbook_as_per_last_sms,
            PassbookDateFormatters.formatDayMonth(account.lastSmsTimestampMillis),
        )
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
            displayLabel,
            balanceText,
            dateDisclosure,
            filterActionHint,
        )

    Box(
        modifier = if (legacyTestTag != null) Modifier.testTag(legacyTestTag) else Modifier,
    ) {
        Surface(
            shape = MaterialTheme.shapes.medium,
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
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = displayLabel,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (hasCustomNickname) {
                        Text(
                            text = originalDisplayLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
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
                        maxLines = 2,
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

@Suppress("LongParameterList", "LongMethod")
@Composable
private fun RuPayCardCarouselCard(
    account: FinancialAccountRef,
    displayLabel: String,
    isSelected: Boolean,
    hideBalances: Boolean,
    legacyTestTag: String?,
    billDue: CardBillDueSummary? = null,
    referenceTimeMillis: Long = System.currentTimeMillis(),
    onOpenBillReminder: (String) -> Unit = {},
    onClick: () -> Unit,
) {
    val originalDisplayLabel = formatAccountDisplayLabel(account)
    val hasCustomNickname = displayLabel != originalDisplayLabel
    val dateDisclosure =
        stringResource(
            R.string.passbook_as_per_last_sms,
            PassbookDateFormatters.formatDayMonth(account.lastSmsTimestampMillis),
        )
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
            displayLabel,
            upiSpendText,
            limitText,
            dateDisclosure,
            filterActionHint,
        )

    Box(
        modifier = if (legacyTestTag != null) Modifier.testTag(legacyTestTag) else Modifier,
    ) {
        Surface(
            shape = MaterialTheme.shapes.medium,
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
                    .heightIn(min = 128.dp),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onClick)
                            .semantics(mergeDescendants = true) {
                                role = Role.Button
                                selected = isSelected
                                contentDescription = cardDescription
                            }.testTag("account_card_${account.accountId}"),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = displayLabel,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (hasCustomNickname) {
                            Text(
                                text = originalDisplayLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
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
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = stringResource(R.string.passbook_account_avl_limit, limitText),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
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
                if (billDue != null) {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant,
                        thickness = 1.dp,
                    )
                    CardBillDueSection(
                        accountId = account.accountId,
                        displayLabel = displayLabel,
                        billDue = billDue,
                        hideBalances = hideBalances,
                        referenceTimeMillis = referenceTimeMillis,
                        onOpenBillReminder = onOpenBillReminder,
                    )
                }
            }
        }
    }
}

@Composable
private fun CardBillDueSection(
    accountId: String,
    displayLabel: String,
    billDue: CardBillDueSummary,
    hideBalances: Boolean,
    referenceTimeMillis: Long,
    onOpenBillReminder: (String) -> Unit,
) {
    val dueDaysDelta =
        remember(billDue.dueEpochMillis, referenceTimeMillis) {
            PassbookCardBillDueMatcher.computeDueDaysDelta(
                dueEpochMillis = billDue.dueEpochMillis,
                nowEpochMillis = referenceTimeMillis,
            )
        }
    val countdownText = formatCardBillDueCountdown(dueDaysDelta)
    val isUrgent = dueDaysDelta <= 0L
    val viewBillCd = stringResource(R.string.passbook_card_bill_view_cd, displayLabel)

    Column(
        modifier = Modifier.testTag(PassbookAccountCardsTestTags.cardBillSummary(accountId)),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        billDue.totalDuePaise?.let { totalDue ->
            Text(
                text =
                    stringResource(
                        R.string.passbook_card_bill_total_due,
                        InrCurrencyFormatter.formatMaskedOrValue(totalDue, hideBalances),
                    ),
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        billDue.minimumDuePaise?.let { minDue ->
            Text(
                text =
                    stringResource(
                        R.string.passbook_card_bill_min_due,
                        InrCurrencyFormatter.formatMaskedOrValue(minDue, hideBalances),
                    ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = countdownText,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = if (isUrgent) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        OutlinedButton(
            onClick = { onOpenBillReminder(billDue.reminderId) },
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .semantics {
                        contentDescription = viewBillCd
                    }.testTag(PassbookAccountCardsTestTags.cardViewBillButton(accountId)),
        ) {
            Text(
                text = stringResource(R.string.passbook_card_bill_view_action),
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

@Composable
internal fun formatCardBillDueCountdown(dueDaysDelta: Long): String =
    when {
        dueDaysDelta == 0L -> stringResource(R.string.passbook_card_bill_due_today)
        dueDaysDelta > 0L -> {
            val days = dueDaysDelta.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            pluralStringResource(R.plurals.passbook_card_bill_due_in_days, days, days)
        }
        else -> {
            val overdueDays = (-dueDaysDelta).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            pluralStringResource(R.plurals.passbook_card_bill_overdue_days, overdueDays, overdueDays)
        }
    }

@Composable
private fun WalletAccountStrip(
    wallet: FinancialAccountRef,
    displayLabel: String,
    isSelected: Boolean,
    hideBalances: Boolean,
    onClick: () -> Unit,
) {
    val dateDisclosure =
        stringResource(
            R.string.passbook_as_per_last_sms,
            PassbookDateFormatters.formatDayMonth(wallet.lastSmsTimestampMillis),
        )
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
            displayLabel,
            balanceText,
            dateDisclosure,
            filterActionHint,
        )

    Surface(
        shape = MaterialTheme.shapes.medium,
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
        FlowRow(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "$displayLabel · $dateDisclosure",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 8.dp),
            )
            Text(
                text = stringResource(R.string.passbook_account_bal_short, balanceText),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Suppress("LongParameterList")
@Composable
internal fun PassbookManageAccountsSheet(
    visibleAccounts: List<FinancialAccountRef>,
    hiddenAccounts: List<FinancialAccountRef>,
    accountNicknames: Map<String, String> = emptyMap(),
    onSetAccountHidden: (String, Boolean) -> Unit,
    onRestoreAllHiddenAccounts: () -> Unit,
    onSetAccountNickname: (String, String) -> Unit = { _, _ -> },
    onDismiss: () -> Unit,
) {
    val allEntries =
        remember(visibleAccounts, hiddenAccounts) {
            visibleAccounts.map { it to false } + hiddenAccounts.map { it to true }
        }
    var editingAccountId by remember { mutableStateOf<String?>(null) }
    var nicknameDraft by remember { mutableStateOf("") }
    var showDiscardConfirm by remember { mutableStateOf(false) }

    val hasUnsavedNicknameEdit =
        editingAccountId?.let { activeId ->
            nicknameDraft.trim() != accountNicknames[activeId].orEmpty().trim()
        } == true

    val requestDismiss: () -> Unit = {
        if (hasUnsavedNicknameEdit) {
            showDiscardConfirm = true
        } else {
            onDismiss()
        }
    }

    MySmsModalBottomSheet(onDismissRequest = requestDismiss) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp)
                    .verticalScroll(rememberScrollState())
                    .testTag(PassbookAccountCardsTestTags.MANAGE_ACCOUNTS_SHEET),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.passbook_accounts_manage_title),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.passbook_accounts_manage_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            allEntries.forEachIndexed { index, (account, isHidden) ->
                if (index > 0) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                val currentNickname = accountNicknames[account.accountId].orEmpty()
                val isEditing = editingAccountId == account.accountId
                ManageAccountRow(
                    account = account,
                    displayLabel = resolveAccountDisplayName(account, accountNicknames),
                    hasCustomNickname = currentNickname.isNotBlank(),
                    isHidden = isHidden,
                    isEditing = isEditing,
                    nicknameDraft = if (isEditing) nicknameDraft else "",
                    onStartEdit = {
                        editingAccountId = account.accountId
                        nicknameDraft = currentNickname
                    },
                    onNicknameDraftChange = { nicknameDraft = it },
                    onSaveNickname = {
                        onSetAccountNickname(account.accountId, nicknameDraft)
                        editingAccountId = null
                    },
                    onClearNickname = {
                        onSetAccountNickname(account.accountId, "")
                        nicknameDraft = ""
                        editingAccountId = null
                    },
                    onCancelEdit = { editingAccountId = null },
                    onToggleHidden = { onSetAccountHidden(account.accountId, !isHidden) },
                )
            }

            if (hiddenAccounts.isNotEmpty()) {
                TextButton(
                    onClick = onRestoreAllHiddenAccounts,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag(PassbookAccountCardsTestTags.RESTORE_ALL_BUTTON),
                ) {
                    Text(text = stringResource(R.string.passbook_accounts_restore_all))
                }
            }

            Button(
                onClick = requestDismiss,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("passbook_manage_accounts_done_button"),
            ) {
                Text(text = stringResource(R.string.passbook_accounts_done))
            }
        }
    }

    if (showDiscardConfirm) {
        PassbookDiscardChangesDialog(
            onKeepEditing = { showDiscardConfirm = false },
            onDiscard = {
                showDiscardConfirm = false
                editingAccountId = null
                onDismiss()
            },
        )
    }
}

@Suppress("LongParameterList")
@Composable
private fun ManageAccountRow(
    account: FinancialAccountRef,
    displayLabel: String,
    hasCustomNickname: Boolean,
    isHidden: Boolean,
    isEditing: Boolean,
    nicknameDraft: String,
    onStartEdit: () -> Unit,
    onNicknameDraftChange: (String) -> Unit,
    onSaveNickname: () -> Unit,
    onClearNickname: () -> Unit,
    onCancelEdit: () -> Unit,
    onToggleHidden: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.padding(end = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = displayLabel,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (hasCustomNickname) {
                    Text(
                        text = stringResource(R.string.passbook_accounts_original_label, formatAccountDisplayLabel(account)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text =
                        stringResource(
                            if (isHidden) {
                                R.string.passbook_accounts_status_hidden
                            } else {
                                R.string.passbook_accounts_status_visible
                            },
                        ),
                    style = MaterialTheme.typography.labelSmall,
                    color =
                        if (isHidden) {
                            MaterialTheme.colorScheme.tertiary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onStartEdit,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookAccountCardsTestTags.accountRenameButton(account.accountId)),
                ) {
                    Text(text = stringResource(R.string.passbook_accounts_rename_action))
                }
                OutlinedButton(
                    onClick = onToggleHidden,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookAccountCardsTestTags.accountToggle(account.accountId)),
                ) {
                    Text(
                        text =
                            stringResource(
                                if (isHidden) {
                                    R.string.passbook_accounts_restore_action
                                } else {
                                    R.string.passbook_accounts_hide_action
                                },
                            ),
                    )
                }
            }
        }
        if (isEditing) {
            AccountNicknameEditorRow(
                accountId = account.accountId,
                nicknameDraft = nicknameDraft,
                hasCustomNickname = hasCustomNickname,
                onNicknameDraftChange = onNicknameDraftChange,
                onSaveNickname = onSaveNickname,
                onClearNickname = onClearNickname,
                onCancelEdit = onCancelEdit,
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun AccountNicknameEditorRow(
    accountId: String,
    nicknameDraft: String,
    hasCustomNickname: Boolean,
    onNicknameDraftChange: (String) -> Unit,
    onSaveNickname: () -> Unit,
    onClearNickname: () -> Unit,
    onCancelEdit: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        PrivateSmsLabeledTextField(
            value = nicknameDraft,
            onValueChange = onNicknameDraftChange,
            label = stringResource(R.string.passbook_accounts_nickname_label),
            placeholder = stringResource(R.string.passbook_accounts_nickname_placeholder),
            singleLine = true,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(PassbookAccountCardsTestTags.accountNicknameInput(accountId)),
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = onSaveNickname,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(PassbookAccountCardsTestTags.accountNicknameSaveButton(accountId)),
            ) {
                Text(text = stringResource(R.string.passbook_accounts_nickname_save))
            }
            if (hasCustomNickname) {
                OutlinedButton(
                    onClick = onClearNickname,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookAccountCardsTestTags.accountNicknameClearButton(accountId)),
                ) {
                    Text(text = stringResource(R.string.passbook_accounts_nickname_clear))
                }
            }
            TextButton(
                onClick = onCancelEdit,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(R.string.passbook_cancel))
            }
        }
    }
}
