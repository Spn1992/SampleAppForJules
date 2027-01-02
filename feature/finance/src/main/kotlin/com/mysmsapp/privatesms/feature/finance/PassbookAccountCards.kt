@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ShowChart
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.CreditCardCycleCalculator
import com.mysmsapp.privatesms.core.common.CreditCardUtilizationCalculator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsInteractiveTonalSurface
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.component.accessibleLabelWithContext
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveMaxLines
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveTextOverflow
import com.mysmsapp.privatesms.core.designsystem.component.disclosureState
import com.mysmsapp.privatesms.core.designsystem.component.shouldReflowAdaptiveLayout
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef

object PassbookAccountCardsTestTags {
    const val MANAGE_ACCOUNTS_BUTTON = "passbook_manage_accounts_button"
    const val HIDDEN_ACCOUNTS_BANNER = "passbook_hidden_accounts_banner"
    const val MANAGE_ACCOUNTS_SHEET = "passbook_manage_accounts_sheet"
    const val RESTORE_ALL_BUTTON = "passbook_restore_all_accounts_button"

    fun accountOptionsButton(accountId: String): String = "passbook_account_options_$accountId"

    fun accountToggle(accountId: String): String = "passbook_account_toggle_$accountId"

    fun accountRenameButton(accountId: String): String = "passbook_account_rename_$accountId"

    fun accountNicknameInput(accountId: String): String = "passbook_account_nickname_input_$accountId"

    fun accountNicknameSaveButton(accountId: String): String = "passbook_account_nickname_save_$accountId"

    fun accountNicknameClearButton(accountId: String): String = "passbook_account_nickname_clear_$accountId"

    fun cardBillSummary(accountId: String): String = "card_bill_summary_$accountId"

    fun cardViewBillButton(accountId: String): String = "card_view_bill_$accountId"

    fun accountBalanceHistoryButton(accountId: String): String = "passbook_account_history_$accountId"

    fun accountReconcileButton(accountId: String): String = "passbook_account_reconcile_$accountId"

    fun accountReconciledSummary(accountId: String): String = "passbook_account_reconciled_summary_$accountId"

    fun cardUtilization(accountId: String): String = "card_utilization_$accountId"

    fun cardTotalLimit(accountId: String): String = "card_total_limit_$accountId"

    fun cardBillingCycle(accountId: String): String = "card_billing_cycle_$accountId"

    fun accountCardSettingsButton(accountId: String): String = "passbook_account_card_settings_$accountId"

    fun accountCardConfigSummary(accountId: String): String = "passbook_account_card_config_summary_$accountId"

    fun accountTotalLimitInput(accountId: String): String = "passbook_account_total_limit_input_$accountId"

    fun accountTotalLimitError(accountId: String): String = "passbook_account_total_limit_error_$accountId"

    fun accountTotalLimitRevealButton(accountId: String): String = "passbook_account_total_limit_reveal_$accountId"

    fun accountTotalLimitPrivacyHint(accountId: String): String = "passbook_account_total_limit_privacy_hint_$accountId"

    fun accountBillingCycleInput(accountId: String): String = "passbook_account_billing_cycle_input_$accountId"

    fun accountBillingCycleError(accountId: String): String = "passbook_account_billing_cycle_error_$accountId"

    fun accountCardSettingsSaveButton(accountId: String): String = "passbook_account_card_settings_save_$accountId"

    fun accountCardSettingsClearButton(accountId: String): String = "passbook_account_card_settings_clear_$accountId"

    const val CARD_SETTINGS_CLEAR_CONFIRM_DIALOG = "passbook_card_settings_clear_confirm_dialog"
    const val CARD_SETTINGS_CLEAR_CONFIRM_BUTTON = "passbook_card_settings_clear_confirm_button"
    const val CARD_SETTINGS_CLEAR_DISMISS_BUTTON = "passbook_card_settings_clear_dismiss_button"

    const val CASH_WALLET_SET_OPENING_BALANCE_CTA = "passbook_cash_wallet_set_opening_balance_cta"
    const val CASH_OPENING_BALANCE_BUTTON = "passbook_cash_opening_balance_button"
    const val CASH_OPENING_BALANCE_SUMMARY = "passbook_cash_opening_balance_summary"
    const val CASH_OPENING_BALANCE_INPUT = "passbook_cash_opening_balance_input"
    const val CASH_OPENING_BALANCE_ERROR = "passbook_cash_opening_balance_error"
    const val CASH_OPENING_BALANCE_REVEAL_BUTTON = "passbook_cash_opening_balance_reveal_button"
    const val CASH_OPENING_BALANCE_PRIVACY_HINT = "passbook_cash_opening_balance_privacy_hint"
    const val CASH_EFFECTIVE_DATE_BUTTON = "passbook_cash_effective_date_button"
    const val CASH_EFFECTIVE_DATE_CONFIRM = "passbook_cash_effective_date_confirm"
    const val CASH_EFFECTIVE_DATE_CANCEL = "passbook_cash_effective_date_cancel"
    const val CASH_OPENING_BALANCE_SAVE_BUTTON = "passbook_cash_opening_balance_save_button"
    const val CASH_OPENING_BALANCE_CLEAR_BUTTON = "passbook_cash_opening_balance_clear_button"
    const val CASH_OPENING_BALANCE_CLEAR_CONFIRM_DIALOG = "passbook_cash_opening_balance_clear_confirm_dialog"
    const val CASH_OPENING_BALANCE_CLEAR_CONFIRM_BUTTON = "passbook_cash_opening_balance_clear_confirm_button"
    const val CASH_OPENING_BALANCE_CLEAR_DISMISS_BUTTON = "passbook_cash_opening_balance_clear_dismiss_button"
}

internal enum class PassbookCarouselContentType {
    BANK_ACCOUNT,
    CREDIT_CARD,
}

internal fun passbookCarouselContentType(accountKind: AccountKind): PassbookCarouselContentType? =
    when (accountKind) {
        AccountKind.BANK_ACCOUNT -> PassbookCarouselContentType.BANK_ACCOUNT
        AccountKind.CREDIT_CARD,
        AccountKind.RUPAY_CREDIT_CARD,
        -> PassbookCarouselContentType.CREDIT_CARD
        AccountKind.WALLET -> null
    }

internal fun LazyListScope.passbookAccountCarouselItems(
    carouselAccounts: List<FinancialAccountRef>,
    itemContent: @Composable LazyItemScope.(index: Int, account: FinancialAccountRef) -> Unit,
) {
    itemsIndexed(
        items = carouselAccounts,
        key = { _, account -> account.accountId },
        contentType = { _, account -> passbookCarouselContentType(account.accountKind) },
        itemContent = itemContent,
    )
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
    onOpenCashOpeningBalanceSetup: (() -> Unit)? = null,
    cardBillDueByAccountId: Map<String, CardBillDueSummary> = emptyMap(),
    referenceTimeMillis: Long = System.currentTimeMillis(),
    onOpenBillReminder: (String) -> Unit = {},
    onOpenAccountHistory: ((FinancialAccountRef) -> Unit)? = null,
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
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val carouselViewportWidth = maxWidth
                LazyRow(
                    contentPadding = PaddingValues(horizontal = CREDIT_CARD_CAROUSEL_HORIZONTAL_PADDING),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("accounts_carousel"),
                ) {
                    passbookAccountCarouselItems(
                        carouselAccounts = carouselAccounts,
                    ) { _, account ->
                        AccountCarouselCardItem(
                            account = account,
                            selectedAccountId = selectedAccountId,
                            hideBalances = hideBalances,
                            accountNicknames = accountNicknames,
                            firstBankId = firstBankId,
                            firstRuPayId = firstRuPayId,
                            cardBillDueByAccountId = cardBillDueByAccountId,
                            referenceTimeMillis = referenceTimeMillis,
                            carouselViewportWidth = carouselViewportWidth,
                            onToggleAccountFilter = onToggleAccountFilter,
                            onOpenBillReminder = onOpenBillReminder,
                            onOpenAccountHistory = onOpenAccountHistory,
                        )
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
                        onOpenCashOpeningBalanceSetup =
                            if (wallet.accountId == MANUAL_CASH_ACCOUNT_ID) {
                                onOpenCashOpeningBalanceSetup
                            } else {
                                null
                            },
                    )
                }
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun AccountCarouselCardItem(
    account: FinancialAccountRef,
    selectedAccountId: String?,
    hideBalances: Boolean,
    accountNicknames: Map<String, String>,
    firstBankId: String?,
    firstRuPayId: String?,
    cardBillDueByAccountId: Map<String, CardBillDueSummary>,
    referenceTimeMillis: Long,
    carouselViewportWidth: Dp,
    onToggleAccountFilter: (String) -> Unit,
    onOpenBillReminder: (String) -> Unit,
    onOpenAccountHistory: ((FinancialAccountRef) -> Unit)?,
) {
    val isSelected = account.accountId == selectedAccountId
    when (account.accountKind) {
        AccountKind.BANK_ACCOUNT ->
            BankAccountCarouselCard(
                account = account,
                displayLabel = resolveAccountDisplayName(account, accountNicknames),
                isSelected = isSelected,
                hideBalances = hideBalances,
                legacyTestTag = if (account.accountId == firstBankId) "bank_account_tile" else null,
                viewportWidth = carouselViewportWidth,
                onOpenAccountHistory = onOpenAccountHistory?.let { openHistory -> { openHistory(account) } },
                onClick = { onToggleAccountFilter(account.accountId) },
            )

        AccountKind.CREDIT_CARD,
        AccountKind.RUPAY_CREDIT_CARD,
        ->
            CreditCardCarouselCard(
                account = account,
                displayLabel = resolveAccountDisplayName(account, accountNicknames),
                isSelected = isSelected,
                hideBalances = hideBalances,
                legacyTestTag = if (account.accountId == firstRuPayId) "rupay_card_tile" else null,
                billDue = cardBillDueByAccountId[account.accountId],
                referenceTimeMillis = referenceTimeMillis,
                viewportWidth = carouselViewportWidth,
                onOpenBillReminder = onOpenBillReminder,
                onOpenAccountHistory = onOpenAccountHistory?.let { openHistory -> { openHistory(account) } },
                onClick = { onToggleAccountFilter(account.accountId) },
            )

        AccountKind.WALLET -> Unit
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
    PrivateSmsInteractiveTonalSurface(
        shape = MaterialTheme.shapes.small,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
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

internal data class PartitionedPassbookAccounts(
    val carouselAccounts: List<FinancialAccountRef>,
    val walletAccounts: List<FinancialAccountRef>,
    val firstBankId: String?,
    val firstRuPayId: String?,
)

internal fun partitionPassbookAccounts(accounts: List<FinancialAccountRef>): PartitionedPassbookAccounts {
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
            AccountKind.CREDIT_CARD -> {
                carousel.add(account)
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
private fun passbookAccountSurfaceColor(isSelected: Boolean): Color =
    if (isSelected) {
        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerLowest
    }

@Composable
private fun passbookAccountSurfaceBorder(isSelected: Boolean): BorderStroke =
    if (isSelected) {
        BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
    } else {
        BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    }

@Composable
private fun PassbookAccountCarouselCardShell(
    isSelected: Boolean,
    legacyTestTag: String?,
    surfaceModifier: Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = if (legacyTestTag != null) Modifier.testTag(legacyTestTag) else Modifier,
    ) {
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = passbookAccountSurfaceColor(isSelected),
            border = passbookAccountSurfaceBorder(isSelected),
            modifier = surfaceModifier,
            content = content,
        )
    }
}

@Composable
private fun AccountCardNicknameHeader(
    displayLabel: String,
    originalDisplayLabel: String?,
    verticalSpacing: Dp,
    availableWidth: Dp,
    trailingBadge: (@Composable () -> Unit)? = null,
) {
    val textMaxLines = adaptiveMaxLines(standardMaxLines = 2, availableWidth = availableWidth)
    val textOverflow = adaptiveTextOverflow(availableWidth = availableWidth)
    Column(verticalArrangement = Arrangement.spacedBy(verticalSpacing)) {
        Text(
            text = displayLabel,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = textMaxLines,
            overflow = textOverflow,
        )
        if (originalDisplayLabel != null) {
            Text(
                text = originalDisplayLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = textMaxLines,
                overflow = textOverflow,
            )
        }
        trailingBadge?.invoke()
    }
}

@Suppress("LongParameterList")
@Composable
private fun BankAccountCarouselCard(
    account: FinancialAccountRef,
    displayLabel: String,
    isSelected: Boolean,
    hideBalances: Boolean,
    legacyTestTag: String?,
    viewportWidth: Dp,
    onOpenAccountHistory: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val originalDisplayLabel = formatAccountDisplayLabel(account)
    val hasCustomNickname = displayLabel != originalDisplayLabel
    val dateDisclosure =
        stringResource(
            R.string.passbook_as_per_last_sms,
            PassbookDateFormatters.formatDayMonth(account.lastSmsTimestampMillis),
        )
    val unavailableBalance = stringResource(R.string.passbook_account_balance_unavailable)
    val balanceDisplay =
        account.reportedBalancePaise?.let { paise ->
            passbookMaskedAmountDisplay(paise, hideBalances)
        }
    val balanceText = balanceDisplay?.visualText ?: unavailableBalance
    val balanceSpokenText = balanceDisplay?.spokenText ?: unavailableBalance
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
            balanceSpokenText,
            dateDisclosure,
            filterActionHint,
        )
    val cardMaxWidth =
        computeCreditCardCarouselMaxWidth(
            viewportWidth = viewportWidth,
            fontScale = LocalDensity.current.fontScale,
        )
    val textMaxLines = adaptiveMaxLines(standardMaxLines = 2, availableWidth = viewportWidth)
    val textOverflow = adaptiveTextOverflow(availableWidth = viewportWidth)

    PassbookAccountCarouselCardShell(
        isSelected = isSelected,
        legacyTestTag = legacyTestTag,
        surfaceModifier =
            Modifier
                .widthIn(min = CREDIT_CARD_MIN_WIDTH, max = cardMaxWidth)
                .heightIn(min = 128.dp),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("account_card_${account.accountId}")
                        .clickable(onClick = onClick)
                        .passbookMaskedContainerSemantics(
                            contentDescription = cardDescription,
                            role = Role.Button,
                            selected = isSelected,
                        ),
            ) {
                AccountCardNicknameHeader(
                    displayLabel = displayLabel,
                    originalDisplayLabel = originalDisplayLabel.takeIf { hasCustomNickname },
                    verticalSpacing = 2.dp,
                    availableWidth = viewportWidth,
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
                        maxLines = textMaxLines,
                        overflow = textOverflow,
                    )
                    Text(
                        text = dateDisclosure,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = textMaxLines,
                        overflow = textOverflow,
                    )
                }
            }
            if (onOpenAccountHistory != null) {
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant,
                    thickness = 1.dp,
                )
                AccountBalanceHistoryActionButton(
                    accountId = account.accountId,
                    displayLabel = displayLabel,
                    onClick = onOpenAccountHistory,
                )
            }
        }
    }
}

private val CREDIT_CARD_MIN_WIDTH = 168.dp
private val CREDIT_CARD_DEFAULT_MAX_WIDTH = 260.dp
private val CREDIT_CARD_REFLOW_MAX_WIDTH = 320.dp
private val CREDIT_CARD_CAROUSEL_HORIZONTAL_PADDING = 16.dp

internal fun computeCreditCardCarouselMaxWidth(
    viewportWidth: Dp,
    fontScale: Float,
): Dp {
    val maxAllowedWidth =
        (viewportWidth - CREDIT_CARD_CAROUSEL_HORIZONTAL_PADDING * 2)
            .coerceAtLeast(CREDIT_CARD_MIN_WIDTH)
    return if (shouldReflowAdaptiveLayout(maxWidth = viewportWidth, fontScale = fontScale)) {
        minOf(maxAllowedWidth, CREDIT_CARD_REFLOW_MAX_WIDTH)
    } else {
        minOf(CREDIT_CARD_DEFAULT_MAX_WIDTH, maxAllowedWidth)
    }
}

@Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod")
@Composable
private fun CreditCardCarouselCard(
    account: FinancialAccountRef,
    displayLabel: String,
    isSelected: Boolean,
    hideBalances: Boolean,
    legacyTestTag: String?,
    billDue: CardBillDueSummary? = null,
    referenceTimeMillis: Long = System.currentTimeMillis(),
    viewportWidth: Dp,
    onOpenBillReminder: (String) -> Unit = {},
    onOpenAccountHistory: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val originalDisplayLabel = formatAccountDisplayLabel(account)
    val hasCustomNickname = displayLabel != originalDisplayLabel
    val dateDisclosure =
        stringResource(
            R.string.passbook_as_per_last_sms,
            PassbookDateFormatters.formatDayMonth(account.lastSmsTimestampMillis),
        )
    val effectiveTotalSpendPaise = maxOf(account.cycleTotalSpendPaise, account.cycleUpiSpendPaise)
    val isRuPayCard = account.accountKind == AccountKind.RUPAY_CREDIT_CARD
    val showSeparateUpiBreakdown = isRuPayCard && effectiveTotalSpendPaise > account.cycleUpiSpendPaise
    val primarySpendLabelPrefix =
        if (isRuPayCard && !showSeparateUpiBreakdown) {
            stringResource(R.string.passbook_account_upi_spend_prefix)
        } else {
            stringResource(R.string.passbook_account_card_spend_prefix)
        }
    val primarySpendValuePaise =
        if (isRuPayCard && !showSeparateUpiBreakdown) {
            account.cycleUpiSpendPaise
        } else {
            effectiveTotalSpendPaise
        }
    val primarySpendDisplay = passbookMaskedAmountDisplay(primarySpendValuePaise, hideBalances)
    val primarySpendText = primarySpendDisplay.visualText
    val upiSpendText = passbookMaskedAmountDisplay(account.cycleUpiSpendPaise, hideBalances).visualText
    val unavailableLimit = stringResource(R.string.passbook_account_limit_unavailable)
    val limitDisplay =
        account.availableCreditLimitPaise?.let { paise ->
            passbookMaskedAmountDisplay(paise, hideBalances)
        }
    val limitText = limitDisplay?.visualText ?: unavailableLimit
    val limitSpokenText = limitDisplay?.spokenText ?: unavailableLimit
    val totalLimitDisplay =
        account.totalCreditLimitPaise?.let { paise ->
            passbookMaskedAmountDisplay(paise, hideBalances)
        }
    val totalLimitText = totalLimitDisplay?.visualText
    val utilization =
        remember(
            account.totalCreditLimitPaise,
            account.availableCreditLimitPaise,
            effectiveTotalSpendPaise,
            billDue?.remainingDuePaise,
        ) {
            CreditCardUtilizationCalculator.compute(
                totalCreditLimitPaise = account.totalCreditLimitPaise,
                availableCreditLimitPaise = account.availableCreditLimitPaise,
                cycleTotalSpendPaise = effectiveTotalSpendPaise,
                billDuePaise = billDue?.remainingDuePaise,
            )
        }
    val billingCycleWindowText =
        account.billingCycleDay?.let { cycleDay ->
            val window =
                remember(cycleDay, referenceTimeMillis) {
                    CreditCardCycleCalculator.activeCycleWindow(
                        referenceTimeEpochMillis = referenceTimeMillis,
                        billingCycleDay = cycleDay,
                    )
                }
            stringResource(
                R.string.passbook_account_billing_cycle,
                PassbookDateFormatters.formatDayMonth(window.startInclusiveMillis),
                PassbookDateFormatters.formatDayMonth(CreditCardCycleCalculator.endInclusiveEpochMillis(window)),
            )
        }
    val filterActionHint =
        if (isSelected) {
            stringResource(R.string.passbook_account_selected_hint)
        } else {
            stringResource(R.string.passbook_account_unselected_hint)
        }
    val utilizationText =
        utilization?.let { util ->
            if (hideBalances) {
                stringResource(R.string.passbook_account_utilization_masked)
            } else {
                stringResource(R.string.passbook_account_utilization_pct, util.utilizationPercent)
            }
        }
    val extraCdDetails =
        buildString {
            if (totalLimitDisplay != null) {
                append(", ")
                append(stringResource(R.string.passbook_account_total_limit, totalLimitDisplay.spokenText))
            }
            if (utilizationText != null) {
                append(", ")
                append(utilizationText)
            }
            if (billingCycleWindowText != null) {
                append(", ")
                append(billingCycleWindowText)
            }
        }
    val cardDescription =
        stringResource(
            R.string.passbook_account_credit_card_cd,
            displayLabel,
            "$primarySpendLabelPrefix${primarySpendDisplay.spokenText}",
            limitSpokenText,
            extraCdDetails,
            dateDisclosure,
            filterActionHint,
        )

    val cardMaxWidth =
        computeCreditCardCarouselMaxWidth(
            viewportWidth = viewportWidth,
            fontScale = LocalDensity.current.fontScale,
        )
    val textMaxLines = adaptiveMaxLines(standardMaxLines = 2, availableWidth = viewportWidth)
    val textOverflow = adaptiveTextOverflow(availableWidth = viewportWidth)

    PassbookAccountCarouselCardShell(
        isSelected = isSelected,
        legacyTestTag = legacyTestTag,
        surfaceModifier =
            Modifier
                .widthIn(min = CREDIT_CARD_MIN_WIDTH, max = cardMaxWidth)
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
                        .testTag("account_card_${account.accountId}")
                        .clickable(onClick = onClick)
                        .passbookMaskedContainerSemantics(
                            contentDescription = cardDescription,
                            role = Role.Button,
                            selected = isSelected,
                        ),
            ) {
                AccountCardNicknameHeader(
                    displayLabel = displayLabel,
                    originalDisplayLabel = originalDisplayLabel.takeIf { hasCustomNickname },
                    verticalSpacing = 4.dp,
                    availableWidth = viewportWidth,
                    trailingBadge = {
                        StateBadgePill(
                            text = stringResource(R.string.passbook_account_card_liability),
                            backgroundColor = MaterialTheme.colorScheme.secondaryContainer,
                            textColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    },
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text =
                            buildAnnotatedString {
                                append(primarySpendLabelPrefix)
                                withStyle(
                                    SpanStyle(
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    ),
                                ) {
                                    append(primarySpendText)
                                }
                            },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = textMaxLines,
                        overflow = textOverflow,
                    )
                    if (showSeparateUpiBreakdown && account.cycleUpiSpendPaise > 0L) {
                        val upiPrefix = stringResource(R.string.passbook_account_upi_spend_prefix)
                        Text(
                            text = "$upiPrefix$upiSpendText",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = stringResource(R.string.passbook_account_avl_limit, limitText),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = textMaxLines,
                        overflow = textOverflow,
                    )
                    if (totalLimitText != null) {
                        Text(
                            text = stringResource(R.string.passbook_account_total_limit, totalLimitText),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag(PassbookAccountCardsTestTags.cardTotalLimit(account.accountId)),
                        )
                    }
                    if (utilization != null && utilizationText != null) {
                        val barColor =
                            when {
                                utilization.utilizationPercent >= UTILIZATION_HIGH_PCT -> MaterialTheme.colorScheme.error
                                utilization.utilizationPercent >= UTILIZATION_MEDIUM_PCT -> MaterialTheme.colorScheme.tertiary
                                else -> MaterialTheme.colorScheme.primary
                            }
                        Column(
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                            modifier =
                                Modifier
                                    .padding(top = 2.dp)
                                    .testTag(PassbookAccountCardsTestTags.cardUtilization(account.accountId)),
                        ) {
                            Text(
                                text = utilizationText,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = if (hideBalances) MaterialTheme.colorScheme.onSurfaceVariant else barColor,
                            )
                            if (!hideBalances) {
                                val utilizationProgressCd =
                                    stringResource(
                                        R.string.passbook_account_utilization_progress_cd,
                                        displayLabel,
                                        utilization.utilizationPercent,
                                    )
                                AccessibleProgressIndicator(
                                    contentDescription = utilizationProgressCd,
                                    variant = AccessibleProgressIndicatorVariant.Linear,
                                    progress = { utilization.utilizationFraction },
                                    color = barColor,
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .height(4.dp),
                                )
                            }
                        }
                    }
                    if (billingCycleWindowText != null) {
                        Text(
                            text = billingCycleWindowText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag(PassbookAccountCardsTestTags.cardBillingCycle(account.accountId)),
                        )
                    }
                    Text(
                        text = dateDisclosure,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = textMaxLines,
                        overflow = textOverflow,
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
            if (onOpenAccountHistory != null) {
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant,
                    thickness = 1.dp,
                )
                AccountBalanceHistoryActionButton(
                    accountId = account.accountId,
                    displayLabel = displayLabel,
                    onClick = onOpenAccountHistory,
                )
            }
        }
    }
}

@Composable
private fun AccountBalanceHistoryActionButton(
    accountId: String,
    displayLabel: String,
    onClick: () -> Unit,
) {
    val label = stringResource(R.string.passbook_account_history_action)
    val contextCd = stringResource(R.string.passbook_account_history_action_cd, displayLabel)
    OutlinedButton(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .accessibleLabelWithContext(
                    visibleLabel = label,
                    supplementalContext = contextCd,
                ).testTag(PassbookAccountCardsTestTags.accountBalanceHistoryButton(accountId)),
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.ShowChart,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
        )
    }
}

private const val UTILIZATION_MEDIUM_PCT = 50
private const val UTILIZATION_HIGH_PCT = 80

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
        billDue.remainingDuePaise?.let { remainingDue ->
            val totalDueDisplay = passbookMaskedAmountDisplay(remainingDue, hideBalances)
            PassbookMaskedText(
                visualText = stringResource(R.string.passbook_card_bill_total_due, totalDueDisplay.visualText),
                spokenText = stringResource(R.string.passbook_card_bill_total_due, totalDueDisplay.spokenText),
                isMasked = hideBalances,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        val originalDue = billDue.originalTotalDuePaise
        if (billDue.paidAmountPaise > 0L && originalDue != null && originalDue > 0L) {
            val paidDisplay = passbookMaskedAmountDisplay(billDue.paidAmountPaise, hideBalances)
            val originalDisplay = passbookMaskedAmountDisplay(originalDue, hideBalances)
            PassbookMaskedText(
                visualText = "Paid ${paidDisplay.visualText} of ${originalDisplay.visualText}",
                spokenText = "Paid ${paidDisplay.spokenText} of ${originalDisplay.spokenText}",
                isMasked = hideBalances,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        billDue.minimumDuePaise?.let { minDue ->
            val minDueDisplay = passbookMaskedAmountDisplay(minDue, hideBalances)
            PassbookMaskedText(
                visualText = stringResource(R.string.passbook_card_bill_min_due, minDueDisplay.visualText),
                spokenText = stringResource(R.string.passbook_card_bill_min_due, minDueDisplay.spokenText),
                isMasked = hideBalances,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = countdownText,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = if (isUrgent) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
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

private data class WalletBalancePresentation(
    val dateDisclosure: String,
    val balanceVisualLabel: String,
    val balanceSpokenText: String,
    val balanceColor: Color,
)

@Composable
private fun resolveWalletBalancePresentation(
    wallet: FinancialAccountRef,
    hideBalances: Boolean,
): WalletBalancePresentation {
    val isManualCash = wallet.accountId == MANUAL_CASH_ACCOUNT_ID
    val dateDisclosure =
        if (isManualCash) {
            stringResource(R.string.passbook_manual_balance_disclosure)
        } else {
            stringResource(
                R.string.passbook_as_per_last_sms,
                PassbookDateFormatters.formatDayMonth(wallet.lastSmsTimestampMillis),
            )
        }
    val balancePaise = wallet.reportedBalancePaise
    if (balancePaise == null) {
        val label =
            if (isManualCash) {
                stringResource(R.string.passbook_cash_wallet_set_opening_balance_prompt)
            } else {
                stringResource(R.string.passbook_account_balance_unavailable)
            }
        return WalletBalancePresentation(
            dateDisclosure = dateDisclosure,
            balanceVisualLabel =
                if (isManualCash) label else stringResource(R.string.passbook_account_bal_short, label),
            balanceSpokenText = label,
            balanceColor =
                if (isManualCash) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
    }
    val balanceDisplay = passbookMaskedAmountDisplay(balancePaise, hideBalances)
    val balanceColor =
        if (!hideBalances && balancePaise < 0L) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.onSurface
        }
    return WalletBalancePresentation(
        dateDisclosure = dateDisclosure,
        balanceVisualLabel = stringResource(R.string.passbook_account_bal_short, balanceDisplay.visualText),
        balanceSpokenText = balanceDisplay.spokenText,
        balanceColor = balanceColor,
    )
}

@Suppress("LongParameterList")
@Composable
private fun WalletAccountStrip(
    wallet: FinancialAccountRef,
    displayLabel: String,
    isSelected: Boolean,
    hideBalances: Boolean,
    onClick: () -> Unit,
    onOpenCashOpeningBalanceSetup: (() -> Unit)? = null,
) {
    val presentation = resolveWalletBalancePresentation(wallet = wallet, hideBalances = hideBalances)
    val dateDisclosure = presentation.dateDisclosure
    val balanceVisualLabel = presentation.balanceVisualLabel
    val balanceSpokenText = presentation.balanceSpokenText
    val balanceColor = presentation.balanceColor
    val isUnconfiguredManualCash =
        wallet.accountId == MANUAL_CASH_ACCOUNT_ID && wallet.reportedBalancePaise == null
    val filterActionHint =
        if (isSelected) {
            stringResource(R.string.passbook_account_selected_hint)
        } else {
            stringResource(R.string.passbook_account_unselected_hint)
        }
    val cardDescription =
        if (isUnconfiguredManualCash) {
            stringResource(
                R.string.passbook_account_cash_wallet_unset_cd,
                displayLabel,
                dateDisclosure,
                filterActionHint,
            )
        } else {
            stringResource(
                R.string.passbook_account_wallet_cd,
                displayLabel,
                balanceSpokenText,
                dateDisclosure,
                filterActionHint,
            )
        }
    val surfaceColor = passbookAccountSurfaceColor(isSelected)
    val surfaceBorder = passbookAccountSurfaceBorder(isSelected)

    if (isUnconfiguredManualCash && onOpenCashOpeningBalanceSetup != null) {
        SplitCashWalletAccountStrip(
            accountId = wallet.accountId,
            labelText = "$displayLabel · $dateDisclosure",
            ctaText = balanceVisualLabel,
            ctaColor = balanceColor,
            isSelected = isSelected,
            cardDescription = cardDescription,
            surfaceColor = surfaceColor,
            surfaceBorder = surfaceBorder,
            onToggleFilter = onClick,
            onOpenCashOpeningBalanceSetup = onOpenCashOpeningBalanceSetup,
        )
        return
    }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = surfaceColor,
        border = surfaceBorder,
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("account_card_${wallet.accountId}")
                .clickable(onClick = onClick)
                .passbookMaskedContainerSemantics(
                    contentDescription = cardDescription,
                    role = Role.Button,
                    selected = isSelected,
                ),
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
                text = balanceVisualLabel,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = balanceColor,
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun SplitCashWalletAccountStrip(
    accountId: String,
    labelText: String,
    ctaText: String,
    ctaColor: Color,
    isSelected: Boolean,
    cardDescription: String,
    surfaceColor: Color,
    surfaceBorder: BorderStroke,
    onToggleFilter: () -> Unit,
    onOpenCashOpeningBalanceSetup: () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = surfaceColor,
        border = surfaceBorder,
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
    ) {
        FlowRow(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                contentAlignment = Alignment.CenterStart,
                modifier =
                    Modifier
                        .widthIn(min = 48.dp)
                        .heightIn(min = 48.dp)
                        .clickable(onClick = onToggleFilter)
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            selected = isSelected
                            contentDescription = cardDescription
                        }.testTag("account_card_$accountId")
                        .padding(horizontal = 10.dp, vertical = 8.dp),
            ) {
                Text(
                    text = labelText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(
                onClick = onOpenCashOpeningBalanceSetup,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(PassbookAccountCardsTestTags.CASH_WALLET_SET_OPENING_BALANCE_CTA),
            ) {
                Text(
                    text = ctaText,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = ctaColor,
                )
            }
        }
    }
}

@Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod")
@Composable
internal fun PassbookManageAccountsSheet(
    visibleAccounts: List<FinancialAccountRef>,
    hiddenAccounts: List<FinancialAccountRef>,
    accountNicknames: Map<String, String> = emptyMap(),
    hideBalances: Boolean = false,
    onSetAccountHidden: (String, Boolean) -> Unit,
    onRestoreAllHiddenAccounts: () -> Unit,
    onSetAccountNickname: (String, String) -> Unit = { _, _ -> },
    onSetCreditCardConfig: (String, Long?, Int?) -> Unit = { _, _, _ -> },
    onDismiss: () -> Unit,
    cashWalletOpeningBalance: CashWalletOpeningBalance? = null,
    referenceTimeMillis: Long = System.currentTimeMillis(),
    onSetCashWalletOpeningBalance: (Long, Long) -> Unit = { _, _ -> },
    onClearCashWalletOpeningBalance: () -> Unit = {},
    initialEditCashOpeningBalance: Boolean = false,
    manualAccounts: List<PassbookManualAccount> = emptyList(),
    onCreateManualAccount: (String, PassbookManualAccountSide, PassbookManualAccountCategory, Long, String?) -> Unit =
        { _, _, _, _, _ -> },
    onUpdateManualAccount: (String, String, PassbookManualAccountSide, PassbookManualAccountCategory, Long, String?) -> Unit =
        { _, _, _, _, _, _ -> },
    onSetManualAccountHidden: (String, Boolean) -> Unit = { _, _ -> },
    onDeleteManualAccount: (String) -> Unit = {},
    initialAddManualAccount: Boolean = false,
    initialManualAccountSide: PassbookManualAccountSide = PassbookManualAccountSide.ASSET,
    initialEditManualAccountId: String? = null,
    onCreateManualAccountWithTerms: (
        (
            String,
            PassbookManualAccountSide,
            PassbookManualAccountCategory,
            Long,
            String?,
            Int?,
            Long?,
        ) -> Unit
    )? = null,
    onUpdateManualAccountWithTerms: (
        (
            String,
            String,
            PassbookManualAccountSide,
            PassbookManualAccountCategory,
            Long,
            String?,
            Int?,
            Long?,
        ) -> Unit
    )? = null,
    offlineFxRateCount: Int = 0,
    onOpenOfflineFxRates: (() -> Unit)? = null,
    reconciliationCheckpoints: Map<String, AccountReconciliationCheckpoint> = emptyMap(),
    onReconcileAccount: ((FinancialAccountRef) -> Unit)? = null,
) {
    val allEntries =
        remember(visibleAccounts, hiddenAccounts) {
            visibleAccounts.map { it to false } + hiddenAccounts.map { it to true }
        }
    val hasCashWalletEntry =
        remember(allEntries) { allEntries.any { (acc, _) -> acc.accountId == MANUAL_CASH_ACCOUNT_ID } }
    val accountsById = remember(allEntries) { allEntries.associate { (acc, _) -> acc.accountId to acc } }
    var editingAccountId by remember { mutableStateOf<String?>(null) }
    var nicknameDraft by remember { mutableStateOf("") }
    var editingCardConfigAccountId by remember { mutableStateOf<String?>(null) }
    var cardConfigEditSession by remember { mutableIntStateOf(0) }
    var billingCycleDayDraft by remember { mutableStateOf("") }
    var totalLimitInvalid by remember { mutableStateOf(false) }
    var billingCycleDayInvalid by remember { mutableStateOf(false) }
    var isEditingCashOpeningBalance by remember(initialEditCashOpeningBalance) {
        mutableStateOf(initialEditCashOpeningBalance)
    }
    var cashConfigEditSession by remember { mutableIntStateOf(0) }
    val scrollState = rememberScrollState()
    val cashEditorBringIntoViewRequester = remember { BringIntoViewRequester() }
    LaunchedEffect(initialEditCashOpeningBalance) {
        if (initialEditCashOpeningBalance) {
            withFrameNanos {}
            cashEditorBringIntoViewRequester.bringIntoView()
        }
    }
    val defaultCashEffectiveDateMillis =
        remember(cashWalletOpeningBalance, referenceTimeMillis) {
            cashWalletOpeningBalance?.effectiveDateEpochMillis
                ?: toCashDateStartOfDayMillis(referenceTimeMillis)
        }
    var cashEffectiveDateDraft by remember(defaultCashEffectiveDateMillis, cashConfigEditSession) {
        mutableLongStateOf(defaultCashEffectiveDateMillis)
    }
    var cashOpeningBalanceInvalid by remember { mutableStateOf(false) }
    var showCashDatePicker by remember { mutableStateOf(false) }
    var showClearCashConfirm by remember { mutableStateOf(false) }
    var pendingDiscardTarget by remember { mutableStateOf<ManageAccountsDiscardTarget?>(null) }
    var pendingClearCardConfigAccount by remember { mutableStateOf<FinancialAccountRef?>(null) }
    var isManualAccountEditorOpen by remember(initialAddManualAccount, initialEditManualAccountId) {
        mutableStateOf(initialAddManualAccount || initialEditManualAccountId != null)
    }
    var manualAccountEditSession by remember { mutableIntStateOf(0) }
    val initialEditingManualAccount =
        remember(initialEditManualAccountId, manualAccounts) {
            initialEditManualAccountId?.let { targetId ->
                manualAccounts.firstOrNull { it.accountId == targetId }
            }
        }
    val initialManualAccountCategory =
        PassbookManualAccountCategory.defaultFor(initialManualAccountSide)
    var manualAccountDraft by remember(initialEditingManualAccount?.accountId, initialManualAccountSide) {
        mutableStateOf(
            initialEditingManualAccount?.let { account ->
                ManualAccountEditorDraft(
                    editingAccountId = account.accountId,
                    side = account.side,
                    category = account.category,
                    name = account.name,
                    note = account.note.orEmpty(),
                    savedBalancePaise = account.currentBalancePaise,
                    aprInput = account.aprBps?.let(::formatAprPercentFromBps).orEmpty(),
                    savedMinMonthlyPaymentPaise = account.minimumMonthlyPaymentPaise,
                )
            } ?: ManualAccountEditorDraft(
                side = initialManualAccountSide,
                category = initialManualAccountCategory,
            ),
        )
    }
    var manualAccountBaseline by remember(initialEditingManualAccount?.accountId, initialManualAccountSide) {
        mutableStateOf(
            initialEditingManualAccount?.let { account ->
                ManualAccountEditorBaseline(
                    side = account.side,
                    category = account.category,
                    name = account.name,
                    note = account.note.orEmpty(),
                    aprInput = account.aprBps?.let(::formatAprPercentFromBps).orEmpty(),
                )
            } ?: ManualAccountEditorBaseline(
                side = initialManualAccountSide,
                category = initialManualAccountCategory,
            ),
        )
    }
    var pendingDeleteManualAccount by remember { mutableStateOf<PassbookManualAccount?>(null) }
    val manualSectionBringIntoViewRequester = remember { BringIntoViewRequester() }
    LaunchedEffect(initialAddManualAccount, initialEditManualAccountId) {
        if (initialAddManualAccount || initialEditManualAccountId != null) {
            withFrameNanos {}
            manualSectionBringIntoViewRequester.bringIntoView()
        }
    }

    val editingCardAccount = editingCardConfigAccountId?.let { accountsById[it] }
    val totalLimitState =
        rememberPassbookPrivacyAmountState(
            savedPaise = editingCardAccount?.totalCreditLimitPaise?.takeIf { it > 0L },
            hideBalances = hideBalances,
            editingCardConfigAccountId,
            cardConfigEditSession,
        )
    val cashOpeningBalanceState =
        rememberPassbookPrivacyAmountState(
            savedPaise = cashWalletOpeningBalance?.openingBalancePaise,
            hideBalances = hideBalances,
            isEditingCashOpeningBalance,
            cashConfigEditSession,
            allowZero = true,
        )
    val manualBalanceState =
        rememberPassbookPrivacyAmountState(
            savedPaise = manualAccountDraft.savedBalancePaise,
            hideBalances = hideBalances,
            isManualAccountEditorOpen,
            manualAccountDraft.editingAccountId,
            manualAccountEditSession,
            allowZero = true,
        )
    val manualMinPaymentState =
        rememberPassbookPrivacyAmountState(
            savedPaise = manualAccountDraft.savedMinMonthlyPaymentPaise,
            hideBalances = hideBalances,
            isManualAccountEditorOpen,
            manualAccountDraft.editingAccountId,
            manualAccountDraft.side,
            manualAccountEditSession,
            allowZero = true,
        )

    val hasUnsavedNicknameEdit =
        editingAccountId?.let { activeId ->
            nicknameDraft.trim() != accountNicknames[activeId].orEmpty().trim()
        } == true
    val hasUnsavedCardConfigEdit =
        editingCardConfigAccountId?.let { activeId ->
            val current = accountsById[activeId]
            val initialCycle = current?.billingCycleDay?.toString().orEmpty()
            totalLimitState.isDirty || billingCycleDayDraft.trim() != initialCycle
        } == true
    val hasUnsavedCashConfigEdit =
        isEditingCashOpeningBalance &&
            (cashOpeningBalanceState.isDirty || cashEffectiveDateDraft != defaultCashEffectiveDateMillis)
    val hasUnsavedManualAccountEdit =
        isManualAccountEditorOpen &&
            (
                manualAccountDraft.side != manualAccountBaseline.side ||
                    manualAccountDraft.category != manualAccountBaseline.category ||
                    manualAccountDraft.name.trim() != manualAccountBaseline.name.trim() ||
                    manualAccountDraft.note.trim() != manualAccountBaseline.note.trim() ||
                    manualAccountDraft.aprInput.trim() != manualAccountBaseline.aprInput.trim() ||
                    manualBalanceState.isDirty ||
                    manualMinPaymentState.isDirty
            )

    val hasUnsavedEdits =
        listOf(
            hasUnsavedNicknameEdit,
            hasUnsavedCardConfigEdit,
            hasUnsavedCashConfigEdit,
            hasUnsavedManualAccountEdit,
        ).any { it }
    val resetManualAccountEditor: () -> Unit = {
        isManualAccountEditorOpen = false
        manualAccountDraft = ManualAccountEditorDraft()
        manualAccountBaseline = ManualAccountEditorBaseline()
        manualAccountEditSession++
    }
    val requestDismiss: () -> Unit = {
        if (hasUnsavedEdits) {
            pendingDiscardTarget = ManageAccountsDiscardTarget.DismissSheet
        } else {
            onDismiss()
        }
    }

    val startEditingCashOpeningBalance: () -> Unit = {
        editingAccountId = null
        editingCardConfigAccountId = null
        isEditingCashOpeningBalance = true
        cashConfigEditSession++
        cashEffectiveDateDraft = defaultCashEffectiveDateMillis
        cashOpeningBalanceInvalid = false
    }
    val saveCashOpeningBalance: () -> Unit = {
        val paise = cashOpeningBalanceState.resolveRequiredPaise()
        if (paise != null) {
            onSetCashWalletOpeningBalance(paise, cashEffectiveDateDraft)
            isEditingCashOpeningBalance = false
            cashConfigEditSession++
            cashOpeningBalanceInvalid = false
        } else {
            cashOpeningBalanceInvalid = true
        }
    }
    val cancelCashOpeningBalanceEdit: () -> Unit = {
        isEditingCashOpeningBalance = false
        cashConfigEditSession++
        cashOpeningBalanceInvalid = false
    }

    MySmsModalBottomSheet(
        onDismissRequest = requestDismiss,
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .imePadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp)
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

            if (allEntries.isNotEmpty()) {
                SectionHeader(
                    title = stringResource(R.string.passbook_manage_sms_cash_section_title),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }

            allEntries.forEachIndexed { index, (account, isHidden) ->
                if (index > 0) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                val currentNickname = accountNicknames[account.accountId].orEmpty()
                val isEditing = editingAccountId == account.accountId
                val isEditingCardConfig = editingCardConfigAccountId == account.accountId
                val isManualCash = account.accountId == MANUAL_CASH_ACCOUNT_ID
                ManageAccountRow(
                    account = account,
                    displayLabel = resolveAccountDisplayName(account, accountNicknames),
                    hasCustomNickname = currentNickname.isNotBlank(),
                    hideBalances = hideBalances,
                    isHidden = isHidden,
                    reconciliationCheckpoint = reconciliationCheckpoints[account.accountId],
                    onReconcileAccount = onReconcileAccount?.let { callback -> { callback(account) } },
                    isEditing = isEditing,
                    nicknameDraft = if (isEditing) nicknameDraft else "",
                    isEditingCardConfig = isEditingCardConfig,
                    totalLimitState = if (isEditingCardConfig) totalLimitState else null,
                    billingCycleDayDraft = if (isEditingCardConfig) billingCycleDayDraft else "",
                    totalLimitInvalid = isEditingCardConfig && totalLimitInvalid,
                    billingCycleDayInvalid = isEditingCardConfig && billingCycleDayInvalid,
                    cashWalletOpeningBalance = if (isManualCash) cashWalletOpeningBalance else null,
                    isEditingCashOpeningBalance = isManualCash && isEditingCashOpeningBalance,
                    cashOpeningBalanceState = if (isManualCash && isEditingCashOpeningBalance) cashOpeningBalanceState else null,
                    cashEffectiveDateDraft = cashEffectiveDateDraft,
                    cashOpeningBalanceInvalid = isManualCash && isEditingCashOpeningBalance && cashOpeningBalanceInvalid,
                    cashEditorModifier =
                        if (isManualCash) {
                            Modifier.bringIntoViewRequester(cashEditorBringIntoViewRequester)
                        } else {
                            Modifier
                        },
                    onStartEdit = {
                        editingCardConfigAccountId = null
                        isEditingCashOpeningBalance = false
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
                    onStartEditCardConfig = {
                        editingAccountId = null
                        isEditingCashOpeningBalance = false
                        editingCardConfigAccountId = account.accountId
                        cardConfigEditSession++
                        billingCycleDayDraft = account.billingCycleDay?.toString().orEmpty()
                        totalLimitInvalid = false
                        billingCycleDayInvalid = false
                    },
                    onClearTotalLimitError = { totalLimitInvalid = false },
                    onBillingCycleDayDraftChange = {
                        billingCycleDayDraft = it
                        billingCycleDayInvalid = false
                    },
                    onSaveCardConfig = {
                        val resolvedLimit = totalLimitState.resolveOptionalPaise()
                        val parsedCycle = parseOptionalBillingCycleDay(billingCycleDayDraft)
                        totalLimitInvalid = resolvedLimit is PassbookOptionalAmountResolution.Invalid
                        billingCycleDayInvalid = !parsedCycle.isValid
                        if (resolvedLimit is PassbookOptionalAmountResolution.Valid && parsedCycle.isValid) {
                            onSetCreditCardConfig(account.accountId, resolvedLimit.paise, parsedCycle.value)
                            editingCardConfigAccountId = null
                            cardConfigEditSession++
                        }
                    },
                    onClearCardConfig = {
                        pendingClearCardConfigAccount = account
                    },
                    onCancelCardConfigEdit = {
                        editingCardConfigAccountId = null
                        cardConfigEditSession++
                        totalLimitInvalid = false
                        billingCycleDayInvalid = false
                    },
                    onStartEditCashOpeningBalance = startEditingCashOpeningBalance,
                    onClearCashOpeningBalanceError = { cashOpeningBalanceInvalid = false },
                    onOpenCashDatePicker = { showCashDatePicker = true },
                    onSaveCashOpeningBalance = saveCashOpeningBalance,
                    onClearCashOpeningBalance = { showClearCashConfirm = true },
                    onCancelCashOpeningBalanceEdit = cancelCashOpeningBalanceEdit,
                    onToggleHidden = { onSetAccountHidden(account.accountId, !isHidden) },
                )
            }

            if (!hasCashWalletEntry) {
                if (allEntries.isNotEmpty()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                SectionHeader(
                    title = stringResource(R.string.passbook_manage_cash_wallet_section_title),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                CashWalletSetupSection(
                    displayLabel =
                        accountNicknames[MANUAL_CASH_ACCOUNT_ID]
                            ?.trim()
                            ?.takeIf { it.isNotEmpty() }
                            ?: MANUAL_CASH_DISPLAY_NAME,
                    cashWalletOpeningBalance = cashWalletOpeningBalance,
                    hideBalances = hideBalances,
                    isEditing = isEditingCashOpeningBalance,
                    openingBalanceState = if (isEditingCashOpeningBalance) cashOpeningBalanceState else null,
                    effectiveDateDraft = cashEffectiveDateDraft,
                    openingBalanceInvalid = isEditingCashOpeningBalance && cashOpeningBalanceInvalid,
                    onStartEdit = startEditingCashOpeningBalance,
                    onClearAmountError = { cashOpeningBalanceInvalid = false },
                    onOpenDatePicker = { showCashDatePicker = true },
                    onSave = saveCashOpeningBalance,
                    onClear = { showClearCashConfirm = true },
                    onCancel = cancelCashOpeningBalanceEdit,
                    editorModifier = Modifier.bringIntoViewRequester(cashEditorBringIntoViewRequester),
                )
            }

            if (hiddenAccounts.isNotEmpty() || manualAccounts.any { it.isHidden }) {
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

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            PassbookManualAccountsSection(
                manualAccounts = manualAccounts,
                hideBalances = hideBalances,
                isEditorOpen = isManualAccountEditorOpen,
                draft = manualAccountDraft,
                balanceState = manualBalanceState,
                minPaymentState = manualMinPaymentState,
                onOpenCreateEditor = {
                    editingAccountId = null
                    editingCardConfigAccountId = null
                    isEditingCashOpeningBalance = false
                    manualAccountDraft = ManualAccountEditorDraft()
                    manualAccountBaseline = ManualAccountEditorBaseline()
                    isManualAccountEditorOpen = true
                    manualAccountEditSession++
                },
                onOpenEditEditor = { account ->
                    editingAccountId = null
                    editingCardConfigAccountId = null
                    isEditingCashOpeningBalance = false
                    manualAccountDraft =
                        ManualAccountEditorDraft(
                            editingAccountId = account.accountId,
                            side = account.side,
                            category = account.category,
                            name = account.name,
                            note = account.note.orEmpty(),
                            savedBalancePaise = account.currentBalancePaise,
                            aprInput = account.aprBps?.let(::formatAprPercentFromBps).orEmpty(),
                            savedMinMonthlyPaymentPaise = account.minimumMonthlyPaymentPaise,
                        )
                    manualAccountBaseline =
                        ManualAccountEditorBaseline(
                            side = account.side,
                            category = account.category,
                            name = account.name,
                            note = account.note.orEmpty(),
                            aprInput = account.aprBps?.let(::formatAprPercentFromBps).orEmpty(),
                        )
                    isManualAccountEditorOpen = true
                    manualAccountEditSession++
                },
                onDraftChange = { manualAccountDraft = it },
                onSaveDraft = {
                    val trimmedName = manualAccountDraft.name.trim()
                    val resolvedPaise = manualBalanceState.resolveRequiredPaise()
                    val isLiability = manualAccountDraft.side == PassbookManualAccountSide.LIABILITY
                    val trimmedApr = manualAccountDraft.aprInput.trim()
                    val aprParseResult =
                        if (!isLiability || trimmedApr.isEmpty()) {
                            OptionalAprParseResult.Valid(null)
                        } else {
                            parseOptionalAprPercentToBps(trimmedApr)
                        }
                    val parsedAprBps = (aprParseResult as? OptionalAprParseResult.Valid)?.aprBps
                    val aprInvalid = isLiability && aprParseResult is OptionalAprParseResult.Invalid
                    val minPaymentResolution =
                        if (!isLiability) {
                            PassbookOptionalAmountResolution.Valid(null)
                        } else {
                            manualMinPaymentState.resolveOptionalPaise()
                        }
                    val parsedMinPaymentPaise =
                        (minPaymentResolution as? PassbookOptionalAmountResolution.Valid)?.paise
                    val minPaymentInvalid =
                        isLiability && minPaymentResolution is PassbookOptionalAmountResolution.Invalid
                    val nameInvalid = trimmedName.isEmpty()
                    val balanceInvalid = resolvedPaise == null
                    val hasBaseError = nameInvalid || balanceInvalid
                    val hasLiabilityTermsError = aprInvalid || minPaymentInvalid
                    if (hasBaseError || hasLiabilityTermsError) {
                        manualAccountDraft =
                            manualAccountDraft.copy(
                                nameInvalid = nameInvalid,
                                balanceInvalid = balanceInvalid,
                                aprInvalid = aprInvalid,
                                minPaymentInvalid = minPaymentInvalid,
                            )
                    } else {
                        val editingId = manualAccountDraft.editingAccountId
                        val noteOrNull = manualAccountDraft.note.trim().takeIf { it.isNotEmpty() }
                        if (editingId == null) {
                            if (onCreateManualAccountWithTerms != null) {
                                onCreateManualAccountWithTerms(
                                    trimmedName,
                                    manualAccountDraft.side,
                                    manualAccountDraft.category,
                                    resolvedPaise,
                                    noteOrNull,
                                    parsedAprBps,
                                    parsedMinPaymentPaise,
                                )
                            } else {
                                onCreateManualAccount(
                                    trimmedName,
                                    manualAccountDraft.side,
                                    manualAccountDraft.category,
                                    resolvedPaise,
                                    noteOrNull,
                                )
                            }
                        } else {
                            if (onUpdateManualAccountWithTerms != null) {
                                onUpdateManualAccountWithTerms(
                                    editingId,
                                    trimmedName,
                                    manualAccountDraft.side,
                                    manualAccountDraft.category,
                                    resolvedPaise,
                                    noteOrNull,
                                    parsedAprBps,
                                    parsedMinPaymentPaise,
                                )
                            } else {
                                onUpdateManualAccount(
                                    editingId,
                                    trimmedName,
                                    manualAccountDraft.side,
                                    manualAccountDraft.category,
                                    resolvedPaise,
                                    noteOrNull,
                                )
                            }
                        }
                        resetManualAccountEditor()
                    }
                },
                onCancelEditor = {
                    if (hasUnsavedManualAccountEdit) {
                        pendingDiscardTarget = ManageAccountsDiscardTarget.CancelManualAccountEditor
                    } else {
                        resetManualAccountEditor()
                    }
                },
                onToggleHidden = onSetManualAccountHidden,
                onRequestDelete = { pendingDeleteManualAccount = it },
                modifier = Modifier.bringIntoViewRequester(manualSectionBringIntoViewRequester),
            )

            if (onOpenOfflineFxRates != null) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                FlowRow(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.padding(end = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        SectionHeader(
                            title = stringResource(R.string.passbook_manage_offline_fx_title),
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text =
                                if (offlineFxRateCount > 0) {
                                    stringResource(R.string.passbook_manage_offline_fx_count_subtitle, offlineFxRateCount)
                                } else {
                                    stringResource(R.string.passbook_manage_offline_fx_empty_subtitle)
                                },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(
                        onClick = onOpenOfflineFxRates,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(PassbookOfflineFxTestTags.MANAGE_ENTRY_BUTTON),
                    ) {
                        Text(text = stringResource(R.string.passbook_manage_offline_fx_action))
                    }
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

    if (showCashDatePicker) {
        CashDatePickerModal(
            initialEpochMillis = cashEffectiveDateDraft,
            confirmButtonTestTag = PassbookAccountCardsTestTags.CASH_EFFECTIVE_DATE_CONFIRM,
            cancelButtonTestTag = PassbookAccountCardsTestTags.CASH_EFFECTIVE_DATE_CANCEL,
            mapSelectedUtcMillis = ::fromUtcCashDatePickerStartOfDayMillis,
            onDismiss = { showCashDatePicker = false },
            onConfirmEpochMillis = { chosen ->
                cashEffectiveDateDraft = chosen
                showCashDatePicker = false
            },
        )
    }

    if (showClearCashConfirm) {
        val cashLabel =
            accountNicknames[MANUAL_CASH_ACCOUNT_ID]
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: MANUAL_CASH_DISPLAY_NAME
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.passbook_accounts_cash_opening_balance_clear_confirm_title),
            impactSummary =
                stringResource(
                    R.string.passbook_accounts_cash_opening_balance_clear_confirm_impact,
                    cashLabel,
                ),
            confirmLabel = stringResource(R.string.passbook_accounts_cash_opening_balance_clear_confirm_action),
            cancelLabel = stringResource(R.string.passbook_cancel),
            onConfirm = {
                showClearCashConfirm = false
                onClearCashWalletOpeningBalance()
                isEditingCashOpeningBalance = false
                cashOpeningBalanceInvalid = false
                cashConfigEditSession++
            },
            onDismiss = { showClearCashConfirm = false },
            dialogTestTag = PassbookAccountCardsTestTags.CASH_OPENING_BALANCE_CLEAR_CONFIRM_DIALOG,
            confirmTestTag = PassbookAccountCardsTestTags.CASH_OPENING_BALANCE_CLEAR_CONFIRM_BUTTON,
            dismissTestTag = PassbookAccountCardsTestTags.CASH_OPENING_BALANCE_CLEAR_DISMISS_BUTTON,
        )
    }

    val manualPendingDelete = pendingDeleteManualAccount
    if (manualPendingDelete != null) {
        DeleteManualAccountConfirmDialog(
            account = manualPendingDelete,
            onDismiss = { pendingDeleteManualAccount = null },
            onConfirmDelete = {
                pendingDeleteManualAccount = null
                onDeleteManualAccount(manualPendingDelete.accountId)
            },
        )
    }

    val accountPendingClear = pendingClearCardConfigAccount
    if (accountPendingClear != null) {
        val accountLabel = resolveAccountDisplayName(accountPendingClear, accountNicknames)
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.passbook_card_settings_clear_confirm_title),
            impactSummary =
                stringResource(
                    R.string.passbook_card_settings_clear_confirm_impact,
                    accountLabel,
                ),
            confirmLabel = stringResource(R.string.passbook_card_settings_clear_confirm_action),
            cancelLabel = stringResource(R.string.passbook_cancel),
            onConfirm = {
                pendingClearCardConfigAccount = null
                onSetCreditCardConfig(accountPendingClear.accountId, null, null)
                billingCycleDayDraft = ""
                totalLimitInvalid = false
                billingCycleDayInvalid = false
                editingCardConfigAccountId = null
                cardConfigEditSession++
            },
            onDismiss = { pendingClearCardConfigAccount = null },
            dialogTestTag = PassbookAccountCardsTestTags.CARD_SETTINGS_CLEAR_CONFIRM_DIALOG,
            confirmTestTag = PassbookAccountCardsTestTags.CARD_SETTINGS_CLEAR_CONFIRM_BUTTON,
            dismissTestTag = PassbookAccountCardsTestTags.CARD_SETTINGS_CLEAR_DISMISS_BUTTON,
        )
    }

    val discardTarget = pendingDiscardTarget
    if (discardTarget != null) {
        PassbookDiscardChangesDialog(
            onKeepEditing = { pendingDiscardTarget = null },
            onDiscard = {
                pendingDiscardTarget = null
                when (discardTarget) {
                    ManageAccountsDiscardTarget.CancelManualAccountEditor -> {
                        resetManualAccountEditor()
                    }
                    ManageAccountsDiscardTarget.DismissSheet -> {
                        pendingClearCardConfigAccount = null
                        showClearCashConfirm = false
                        editingAccountId = null
                        editingCardConfigAccountId = null
                        isEditingCashOpeningBalance = false
                        resetManualAccountEditor()
                        onDismiss()
                    }
                }
            },
        )
    }
}

private data class ManualAccountEditorBaseline(
    val side: PassbookManualAccountSide = PassbookManualAccountSide.ASSET,
    val category: PassbookManualAccountCategory = PassbookManualAccountCategory.FIXED_DEPOSIT,
    val name: String = "",
    val note: String = "",
    val aprInput: String = "",
)

private enum class ManageAccountsDiscardTarget {
    DismissSheet,
    CancelManualAccountEditor,
}

@Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod")
@Composable
private fun ManageAccountRow(
    account: FinancialAccountRef,
    displayLabel: String,
    hasCustomNickname: Boolean,
    hideBalances: Boolean,
    isHidden: Boolean,
    reconciliationCheckpoint: AccountReconciliationCheckpoint? = null,
    onReconcileAccount: (() -> Unit)? = null,
    isEditing: Boolean,
    nicknameDraft: String,
    isEditingCardConfig: Boolean,
    totalLimitState: PassbookPrivacyAmountState?,
    billingCycleDayDraft: String,
    totalLimitInvalid: Boolean,
    billingCycleDayInvalid: Boolean,
    cashWalletOpeningBalance: CashWalletOpeningBalance?,
    isEditingCashOpeningBalance: Boolean,
    cashOpeningBalanceState: PassbookPrivacyAmountState?,
    cashEffectiveDateDraft: Long,
    cashOpeningBalanceInvalid: Boolean,
    cashEditorModifier: Modifier = Modifier,
    onStartEdit: () -> Unit,
    onNicknameDraftChange: (String) -> Unit,
    onSaveNickname: () -> Unit,
    onClearNickname: () -> Unit,
    onCancelEdit: () -> Unit,
    onStartEditCardConfig: () -> Unit,
    onClearTotalLimitError: () -> Unit,
    onBillingCycleDayDraftChange: (String) -> Unit,
    onSaveCardConfig: () -> Unit,
    onClearCardConfig: () -> Unit,
    onCancelCardConfigEdit: () -> Unit,
    onStartEditCashOpeningBalance: () -> Unit,
    onClearCashOpeningBalanceError: () -> Unit,
    onOpenCashDatePicker: () -> Unit,
    onSaveCashOpeningBalance: () -> Unit,
    onClearCashOpeningBalance: () -> Unit,
    onCancelCashOpeningBalanceEdit: () -> Unit,
    onToggleHidden: () -> Unit,
) {
    val isManualCash = account.accountId == MANUAL_CASH_ACCOUNT_ID
    val limitDisplay =
        if (account.accountKind.isCreditCard) {
            account.totalCreditLimitPaise?.let { passbookMaskedAmountDisplay(it, hideBalances) }
        } else {
            null
        }
    val cycleDay = if (account.accountKind.isCreditCard) account.billingCycleDay else null
    val cardConfigVisualSummary =
        when {
            limitDisplay != null && cycleDay != null ->
                stringResource(R.string.passbook_accounts_card_config_summary, limitDisplay.visualText, cycleDay)
            limitDisplay != null ->
                stringResource(R.string.passbook_accounts_card_limit_only_summary, limitDisplay.visualText)
            cycleDay != null ->
                stringResource(R.string.passbook_accounts_card_cycle_only_summary, cycleDay)
            else -> null
        }
    val cardConfigSpokenSummary =
        when {
            limitDisplay != null && cycleDay != null ->
                stringResource(R.string.passbook_accounts_card_config_summary, limitDisplay.spokenText, cycleDay)
            limitDisplay != null ->
                stringResource(R.string.passbook_accounts_card_limit_only_summary, limitDisplay.spokenText)
            cycleDay != null ->
                stringResource(R.string.passbook_accounts_card_cycle_only_summary, cycleDay)
            else -> null
        }
    val cashOpeningDisplay =
        if (isManualCash) {
            cashWalletOpeningBalance?.openingBalancePaise?.let { passbookMaskedAmountDisplay(it, hideBalances) }
        } else {
            null
        }
    val cashEffectiveDateFormatted =
        if (isManualCash) {
            cashWalletOpeningBalance?.let {
                formatEpochMillisForCashDateDisplay(
                    it.effectiveDateEpochMillis,
                    LocalLocale.current.platformLocale,
                )
            }
        } else {
            null
        }
    val cashVisualSummary =
        when {
            !isManualCash -> null
            cashOpeningDisplay != null && cashEffectiveDateFormatted != null ->
                stringResource(
                    R.string.passbook_accounts_cash_opening_balance_summary,
                    cashOpeningDisplay.visualText,
                    cashEffectiveDateFormatted,
                )
            else -> stringResource(R.string.passbook_accounts_cash_opening_balance_unset)
        }
    val cashSpokenSummary =
        when {
            !isManualCash -> null
            cashOpeningDisplay != null && cashEffectiveDateFormatted != null ->
                stringResource(
                    R.string.passbook_accounts_cash_opening_balance_summary,
                    cashOpeningDisplay.spokenText,
                    cashEffectiveDateFormatted,
                )
            else -> stringResource(R.string.passbook_accounts_cash_opening_balance_unset)
        }
    val statusLabel =
        stringResource(
            if (isHidden) {
                R.string.passbook_accounts_status_hidden
            } else {
                R.string.passbook_accounts_status_visible
            },
        )
    val originalLabel =
        if (hasCustomNickname) {
            stringResource(R.string.passbook_accounts_original_label, formatAccountDisplayLabel(account))
        } else {
            null
        }
    val reconciledLabel =
        reconciliationCheckpoint?.let { checkpoint ->
            val reconciledDate = PassbookDateFormatters.formatCashDate(checkpoint.lastReconciledAtEpochMillis)
            stringResource(R.string.passbook_account_reconciled_last_caption, reconciledDate)
        }
    val secondaryVisualSummary =
        listOfNotNull(
            statusLabel,
            originalLabel,
            cardConfigVisualSummary,
            cashVisualSummary,
            reconciledLabel,
        ).joinToString(separator = " · ")
    val secondarySpokenSummary =
        listOfNotNull(
            statusLabel,
            originalLabel,
            cardConfigSpokenSummary,
            cashSpokenSummary,
            reconciledLabel,
        ).joinToString(separator = " · ")
    val isSecondaryMasked =
        (hideBalances && limitDisplay != null) ||
            (hideBalances && isManualCash && cashOpeningDisplay != null)
    val secondarySummaryTagModifier =
        when {
            isManualCash -> Modifier.testTag(PassbookAccountCardsTestTags.CASH_OPENING_BALANCE_SUMMARY)
            cardConfigVisualSummary != null ->
                Modifier.testTag(PassbookAccountCardsTestTags.accountCardConfigSummary(account.accountId))
            reconciliationCheckpoint != null ->
                Modifier.testTag(PassbookAccountCardsTestTags.accountReconciledSummary(account.accountId))
            else -> Modifier
        }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = displayLabel,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                PassbookMaskedText(
                    visualText = secondaryVisualSummary,
                    spokenText = secondarySpokenSummary,
                    isMasked = isSecondaryMasked,
                    style = MaterialTheme.typography.labelSmall,
                    color =
                        if (isHidden) {
                            MaterialTheme.colorScheme.tertiary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    modifier = secondarySummaryTagModifier,
                )
            }
            ManageAccountOverflowMenu(
                account = account,
                displayLabel = displayLabel,
                isManualCash = isManualCash,
                isHidden = isHidden,
                onReconcileAccount = onReconcileAccount,
                onStartEditCashOpeningBalance = onStartEditCashOpeningBalance,
                onStartEditCardConfig = onStartEditCardConfig,
                onStartEdit = onStartEdit,
                onToggleHidden = onToggleHidden,
            )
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
        if (isEditingCardConfig && totalLimitState != null) {
            CreditCardSettingsEditorRow(
                accountId = account.accountId,
                totalLimitState = totalLimitState,
                billingCycleDayDraft = billingCycleDayDraft,
                totalLimitInvalid = totalLimitInvalid,
                billingCycleDayInvalid = billingCycleDayInvalid,
                hasExistingConfig = account.totalCreditLimitPaise != null || account.billingCycleDay != null,
                onClearTotalLimitError = onClearTotalLimitError,
                onBillingCycleDayDraftChange = onBillingCycleDayDraftChange,
                onSaveCardConfig = onSaveCardConfig,
                onClearCardConfig = onClearCardConfig,
                onCancelEdit = onCancelCardConfigEdit,
            )
        }
        if (isEditingCashOpeningBalance && cashOpeningBalanceState != null) {
            CashWalletOpeningBalanceEditorRow(
                openingBalanceState = cashOpeningBalanceState,
                effectiveDateMillis = cashEffectiveDateDraft,
                amountInvalid = cashOpeningBalanceInvalid,
                hasExistingConfig = cashWalletOpeningBalance != null,
                onClearAmountError = onClearCashOpeningBalanceError,
                onOpenDatePicker = onOpenCashDatePicker,
                onSave = onSaveCashOpeningBalance,
                onClear = onClearCashOpeningBalance,
                onCancelEdit = onCancelCashOpeningBalanceEdit,
                modifier = cashEditorModifier,
            )
        }
    }
}

@Suppress("LongParameterList", "LongMethod")
@Composable
private fun ManageAccountOverflowMenu(
    account: FinancialAccountRef,
    displayLabel: String,
    isManualCash: Boolean,
    isHidden: Boolean,
    onReconcileAccount: (() -> Unit)?,
    onStartEditCashOpeningBalance: () -> Unit,
    onStartEditCardConfig: () -> Unit,
    onStartEdit: () -> Unit,
    onToggleHidden: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { menuExpanded = true },
            modifier =
                Modifier
                    .size(48.dp)
                    .disclosureState(menuExpanded)
                    .testTag(PassbookAccountCardsTestTags.accountOptionsButton(account.accountId)),
        ) {
            Icon(
                imageVector = Icons.Outlined.MoreVert,
                contentDescription = stringResource(R.string.passbook_accounts_options_cd, displayLabel),
                modifier = Modifier.size(20.dp),
            )
        }
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
        ) {
            if (onReconcileAccount != null) {
                val reconcileCd = stringResource(R.string.passbook_account_reconcile_action_cd, displayLabel)
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.passbook_account_reconcile_action)) },
                    onClick = {
                        menuExpanded = false
                        onReconcileAccount()
                    },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .semantics {
                                contentDescription = reconcileCd
                            }.testTag(PassbookAccountCardsTestTags.accountReconcileButton(account.accountId)),
                )
            }
            if (isManualCash) {
                val openingBalanceCd =
                    stringResource(R.string.passbook_accounts_cash_opening_balance_action_cd, displayLabel)
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.passbook_accounts_cash_opening_balance_action)) },
                    onClick = {
                        menuExpanded = false
                        onStartEditCashOpeningBalance()
                    },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .semantics {
                                contentDescription = openingBalanceCd
                            }.testTag(PassbookAccountCardsTestTags.CASH_OPENING_BALANCE_BUTTON),
                )
            }
            if (account.accountKind.isCreditCard) {
                val cardSettingsCd =
                    stringResource(R.string.passbook_accounts_card_settings_action_cd, displayLabel)
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.passbook_accounts_card_settings_action)) },
                    onClick = {
                        menuExpanded = false
                        onStartEditCardConfig()
                    },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .semantics {
                                contentDescription = cardSettingsCd
                            }.testTag(PassbookAccountCardsTestTags.accountCardSettingsButton(account.accountId)),
                )
            }
            val renameCd = stringResource(R.string.passbook_accounts_rename_action_cd, displayLabel)
            DropdownMenuItem(
                text = { Text(text = stringResource(R.string.passbook_accounts_rename_action)) },
                onClick = {
                    menuExpanded = false
                    onStartEdit()
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .semantics {
                            contentDescription = renameCd
                        }.testTag(PassbookAccountCardsTestTags.accountRenameButton(account.accountId)),
            )
            val toggleHiddenCd =
                stringResource(
                    if (isHidden) {
                        R.string.passbook_accounts_restore_action_cd
                    } else {
                        R.string.passbook_accounts_hide_action_cd
                    },
                    displayLabel,
                )
            DropdownMenuItem(
                text = {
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
                },
                onClick = {
                    menuExpanded = false
                    onToggleHidden()
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .semantics {
                            contentDescription = toggleHiddenCd
                        }.testTag(PassbookAccountCardsTestTags.accountToggle(account.accountId)),
            )
        }
    }
}

@Composable
private fun CashOpeningBalanceSummaryText(
    cashWalletOpeningBalance: CashWalletOpeningBalance?,
    hideBalances: Boolean,
) {
    val cashOpeningDisplay =
        cashWalletOpeningBalance?.openingBalancePaise?.let { passbookMaskedAmountDisplay(it, hideBalances) }
    val effectiveDateFormatted =
        cashWalletOpeningBalance?.let {
            formatEpochMillisForCashDateDisplay(
                it.effectiveDateEpochMillis,
                LocalLocale.current.platformLocale,
            )
        }
    if (cashOpeningDisplay != null && effectiveDateFormatted != null) {
        PassbookMaskedText(
            visualText =
                stringResource(
                    R.string.passbook_accounts_cash_opening_balance_summary,
                    cashOpeningDisplay.visualText,
                    effectiveDateFormatted,
                ),
            spokenText =
                stringResource(
                    R.string.passbook_accounts_cash_opening_balance_summary,
                    cashOpeningDisplay.spokenText,
                    effectiveDateFormatted,
                ),
            isMasked = hideBalances,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.testTag(PassbookAccountCardsTestTags.CASH_OPENING_BALANCE_SUMMARY),
        )
    } else {
        Text(
            text = stringResource(R.string.passbook_accounts_cash_opening_balance_unset),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag(PassbookAccountCardsTestTags.CASH_OPENING_BALANCE_SUMMARY),
        )
    }
}

@Suppress("LongParameterList")
@Composable
private fun CashWalletSetupSection(
    displayLabel: String,
    cashWalletOpeningBalance: CashWalletOpeningBalance?,
    hideBalances: Boolean,
    isEditing: Boolean,
    openingBalanceState: PassbookPrivacyAmountState?,
    effectiveDateDraft: Long,
    openingBalanceInvalid: Boolean,
    onStartEdit: () -> Unit,
    onClearAmountError: () -> Unit,
    onOpenDatePicker: () -> Unit,
    onSave: () -> Unit,
    onClear: () -> Unit,
    onCancel: () -> Unit,
    editorModifier: Modifier = Modifier,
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
                CashOpeningBalanceSummaryText(
                    cashWalletOpeningBalance = cashWalletOpeningBalance,
                    hideBalances = hideBalances,
                )
            }
            TextButton(
                onClick = onStartEdit,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(PassbookAccountCardsTestTags.CASH_OPENING_BALANCE_BUTTON),
            ) {
                Text(text = stringResource(R.string.passbook_accounts_cash_opening_balance_set_action))
            }
        }
        if (isEditing && openingBalanceState != null) {
            CashWalletOpeningBalanceEditorRow(
                openingBalanceState = openingBalanceState,
                effectiveDateMillis = effectiveDateDraft,
                amountInvalid = openingBalanceInvalid,
                hasExistingConfig = cashWalletOpeningBalance != null,
                onClearAmountError = onClearAmountError,
                onOpenDatePicker = onOpenDatePicker,
                onSave = onSave,
                onClear = onClear,
                onCancelEdit = onCancel,
                modifier = editorModifier,
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun CashWalletOpeningBalanceEditorRow(
    openingBalanceState: PassbookPrivacyAmountState,
    effectiveDateMillis: Long,
    amountInvalid: Boolean,
    hasExistingConfig: Boolean,
    onClearAmountError: () -> Unit,
    onOpenDatePicker: () -> Unit,
    onSave: () -> Unit,
    onClear: () -> Unit,
    onCancelEdit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val formattedDate =
        formatEpochMillisForCashDateDisplay(
            effectiveDateMillis,
            LocalLocale.current.platformLocale,
        )
    val effectiveDateCd = stringResource(R.string.passbook_accounts_cash_effective_date_cd, formattedDate)
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PassbookPrivacyAmountField(
            state = openingBalanceState,
            label = stringResource(R.string.passbook_accounts_cash_opening_balance_label),
            placeholder = stringResource(R.string.passbook_accounts_cash_opening_balance_placeholder),
            privacyHint = stringResource(R.string.passbook_accounts_cash_opening_balance_privacy_hint),
            revealContentDescription = stringResource(R.string.passbook_accounts_cash_opening_balance_privacy_reveal_cd),
            hideContentDescription = stringResource(R.string.passbook_accounts_cash_opening_balance_privacy_hide_cd),
            errorMessage =
                if (amountInvalid) {
                    stringResource(R.string.passbook_accounts_cash_opening_balance_error)
                } else {
                    null
                },
            onUserValueChange = onClearAmountError,
            inputTestTag = PassbookAccountCardsTestTags.CASH_OPENING_BALANCE_INPUT,
            errorTestTag = PassbookAccountCardsTestTags.CASH_OPENING_BALANCE_ERROR,
            revealButtonTestTag = PassbookAccountCardsTestTags.CASH_OPENING_BALANCE_REVEAL_BUTTON,
            hintTestTag = PassbookAccountCardsTestTags.CASH_OPENING_BALANCE_PRIVACY_HINT,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedButton(
            onClick = onOpenDatePicker,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .semantics { contentDescription = effectiveDateCd }
                    .testTag(PassbookAccountCardsTestTags.CASH_EFFECTIVE_DATE_BUTTON),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.CalendarToday,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.passbook_accounts_cash_effective_date_label, formattedDate),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = onSave,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(PassbookAccountCardsTestTags.CASH_OPENING_BALANCE_SAVE_BUTTON),
            ) {
                Text(text = stringResource(R.string.passbook_accounts_card_settings_save))
            }
            if (hasExistingConfig) {
                OutlinedButton(
                    onClick = onClear,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookAccountCardsTestTags.CASH_OPENING_BALANCE_CLEAR_BUTTON),
                ) {
                    Text(text = stringResource(R.string.passbook_accounts_card_settings_clear))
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

@Suppress("LongParameterList")
@Composable
private fun CreditCardSettingsEditorRow(
    accountId: String,
    totalLimitState: PassbookPrivacyAmountState,
    billingCycleDayDraft: String,
    totalLimitInvalid: Boolean,
    billingCycleDayInvalid: Boolean,
    hasExistingConfig: Boolean,
    onClearTotalLimitError: () -> Unit,
    onBillingCycleDayDraftChange: (String) -> Unit,
    onSaveCardConfig: () -> Unit,
    onClearCardConfig: () -> Unit,
    onCancelEdit: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PassbookPrivacyAmountField(
            state = totalLimitState,
            label = stringResource(R.string.passbook_accounts_total_limit_label),
            placeholder = stringResource(R.string.passbook_accounts_total_limit_placeholder),
            privacyHint = stringResource(R.string.passbook_accounts_total_limit_privacy_preserved_hint),
            revealContentDescription = stringResource(R.string.passbook_accounts_total_limit_privacy_reveal_cd),
            hideContentDescription = stringResource(R.string.passbook_accounts_total_limit_privacy_hide_cd),
            errorMessage =
                if (totalLimitInvalid) {
                    stringResource(R.string.passbook_accounts_total_limit_error)
                } else {
                    null
                },
            onUserValueChange = onClearTotalLimitError,
            inputTestTag = PassbookAccountCardsTestTags.accountTotalLimitInput(accountId),
            errorTestTag = PassbookAccountCardsTestTags.accountTotalLimitError(accountId),
            revealButtonTestTag = PassbookAccountCardsTestTags.accountTotalLimitRevealButton(accountId),
            hintTestTag = PassbookAccountCardsTestTags.accountTotalLimitPrivacyHint(accountId),
            modifier = Modifier.fillMaxWidth(),
        )
        PrivateSmsLabeledTextField(
            value = billingCycleDayDraft,
            onValueChange = onBillingCycleDayDraftChange,
            label = stringResource(R.string.passbook_accounts_billing_cycle_label),
            placeholder = stringResource(R.string.passbook_accounts_billing_cycle_placeholder),
            singleLine = true,
            errorMessage =
                if (billingCycleDayInvalid) {
                    stringResource(R.string.passbook_accounts_billing_cycle_error)
                } else {
                    null
                },
            errorTestTag = PassbookAccountCardsTestTags.accountBillingCycleError(accountId),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(PassbookAccountCardsTestTags.accountBillingCycleInput(accountId)),
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = onSaveCardConfig,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(PassbookAccountCardsTestTags.accountCardSettingsSaveButton(accountId)),
            ) {
                Text(text = stringResource(R.string.passbook_accounts_card_settings_save))
            }
            if (hasExistingConfig) {
                OutlinedButton(
                    onClick = onClearCardConfig,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookAccountCardsTestTags.accountCardSettingsClearButton(accountId)),
                ) {
                    Text(text = stringResource(R.string.passbook_accounts_card_settings_clear))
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

private data class ParsedOptionalField<T>(
    val isValid: Boolean,
    val value: T?,
)

private fun parseOptionalBillingCycleDay(raw: String): ParsedOptionalField<Int> {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ParsedOptionalField(isValid = true, value = null)
    val parsed = trimmed.toIntOrNull()
    return if (parsed != null && parsed in FinancialAccountRef.MIN_BILLING_CYCLE_DAY..FinancialAccountRef.MAX_BILLING_CYCLE_DAY) {
        ParsedOptionalField(isValid = true, value = parsed)
    } else {
        ParsedOptionalField(isValid = false, value = null)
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
