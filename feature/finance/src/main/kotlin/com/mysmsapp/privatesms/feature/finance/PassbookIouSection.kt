package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveHeaderRow
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveKeyValueRow
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsInteractiveRowSurface
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.SelectableActionCard
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

object PassbookIouTestTags {
    const val SECTION_CARD = "passbook_iou_section_card"
    const val SECTION_HEADING = "passbook_iou_heading"
    const val ADD_IOU_BUTTON = "passbook_iou_add_button"
    const val EMPTY_STATE = "passbook_iou_empty_state"
    const val OWED_TO_YOU_VALUE = "passbook_iou_owed_to_you_value"
    const val YOU_OWE_VALUE = "passbook_iou_you_owe_value"
    const val FILTER_OPEN = "passbook_iou_filter_open"
    const val FILTER_SETTLED = "passbook_iou_filter_settled"
    const val FILTER_ALL = "passbook_iou_filter_all"
    const val COUNTERPARTY_SHEET = "passbook_iou_counterparty_sheet"
    const val EDITOR_DIALOG = "passbook_iou_editor_dialog"
    const val EDITOR_DIRECTION_LENT = "passbook_iou_editor_direction_lent"
    const val EDITOR_DIRECTION_BORROWED = "passbook_iou_editor_direction_borrowed"
    const val EDITOR_COUNTERPARTY_INPUT = "passbook_iou_editor_counterparty_input"
    const val EDITOR_AMOUNT_INPUT = "passbook_iou_editor_amount_input"
    const val EDITOR_AMOUNT_REVEAL_BUTTON = "passbook_iou_editor_amount_reveal_button"
    const val EDITOR_DUE_DATE_INPUT = "passbook_iou_editor_due_date_input"
    const val EDITOR_DUE_DATE_PICKER_BUTTON = "passbook_iou_editor_due_date_picker_button"
    const val EDITOR_DUE_DATE_CLEAR_BUTTON = "passbook_iou_editor_due_date_clear_button"
    const val EDITOR_DUE_DATE_PICKER_CONFIRM = "passbook_iou_editor_due_date_picker_confirm"
    const val EDITOR_DUE_DATE_PICKER_CANCEL = "passbook_iou_editor_due_date_picker_cancel"
    const val EDITOR_NOTE_INPUT = "passbook_iou_editor_note_input"
    const val EDITOR_ERROR = "passbook_iou_editor_error"
    const val EDITOR_SAVE_BUTTON = "passbook_iou_editor_save_button"
    const val EDITOR_CANCEL_BUTTON = "passbook_iou_editor_cancel_button"
    const val EDITOR_DELETE_BUTTON = "passbook_iou_editor_delete_button"
    const val SETTLEMENT_SHEET = "passbook_iou_settlement_sheet"
    const val SETTLEMENT_MODE_CASH = "passbook_iou_settlement_mode_cash"
    const val SETTLEMENT_MODE_TX = "passbook_iou_settlement_mode_tx"
    const val SETTLEMENT_AMOUNT_INPUT = "passbook_iou_settlement_amount_input"
    const val SETTLEMENT_FILL_REMAINING_BUTTON = "passbook_iou_settlement_fill_remaining"
    const val SETTLEMENT_NOTE_INPUT = "passbook_iou_settlement_note_input"
    const val SETTLEMENT_ERROR = "passbook_iou_settlement_error"
    const val SETTLEMENT_SUBMIT_BUTTON = "passbook_iou_settlement_submit_button"
    const val SETTLEMENT_CANCEL_BUTTON = "passbook_iou_settlement_cancel_button"
    const val SETTLEMENT_SETTLED_NOTICE = "passbook_iou_settlement_settled_notice"
    const val DETAIL_MARK_IOU_BUTTON = "passbook_detail_mark_iou_button"
    const val DETAIL_IOU_SUMMARY = "passbook_detail_iou_summary"

    fun owedToYouValue(currencyCode: String): String = "${OWED_TO_YOU_VALUE}_${PassbookIouCalculator.normalizeCurrencyCode(currencyCode)}"

    fun youOweValue(currencyCode: String): String = "${YOU_OWE_VALUE}_${PassbookIouCalculator.normalizeCurrencyCode(currencyCode)}"

    fun counterpartyRow(normalizedKey: String): String = "passbook_iou_counterparty_$normalizedKey"

    fun counterpartyRow(
        normalizedKey: String,
        currencyCode: String,
    ): String = "passbook_iou_counterparty_${normalizedKey}_${PassbookIouCalculator.normalizeCurrencyCode(currencyCode)}"

    fun entryCard(iouId: String): String = "passbook_iou_entry_$iouId"

    fun settleButton(iouId: String): String = "passbook_iou_settle_$iouId"

    fun viewHistoryButton(iouId: String): String = "passbook_iou_view_history_$iouId"

    fun editButton(iouId: String): String = "passbook_iou_edit_$iouId"

    fun deleteSettlementButton(settlementId: String): String = "passbook_iou_settlement_delete_$settlementId"

    fun repaymentCandidateRow(transactionId: String): String = "passbook_iou_repayment_tx_$transactionId"
}

private val IOU_DISPLAY_DATE_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("dd MMM yyyy")
private const val MAX_REPAYMENT_CANDIDATES = 12

@Suppress("LongMethod", "LongParameterList")
@Composable
internal fun PassbookIouLedgerCard(
    summary: PassbookIouLedgerSummary,
    hideBalances: Boolean,
    onAddIouClick: () -> Unit,
    onOpenCounterparty: (PassbookIouCounterpartyBalance) -> Unit,
    modifier: Modifier = Modifier,
) {
    var selectedFilter by remember { mutableStateOf(PassbookIouFilter.OPEN) }
    val filteredCounterparties =
        remember(summary, selectedFilter) {
            summary.filterCounterparties(selectedFilter)
        }
    val multiCurrencyCounterpartyKeys =
        remember(summary.counterparties) {
            summary.counterparties
                .groupBy { it.normalizedCounterpartyKey }
                .filterValues { it.size > 1 }
                .keys
        }

    Surface(
        modifier = modifier.fillMaxWidth().testTag(PassbookIouTestTags.SECTION_CARD),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AdaptiveHeaderRow(
                titleContent = { titleModifier ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = titleModifier,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.AccountBalanceWallet,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = stringResource(R.string.passbook_iou_section_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier =
                                Modifier
                                    .semantics { heading() }
                                    .testTag(PassbookIouTestTags.SECTION_HEADING),
                        )
                    }
                },
                trailingContent = {
                    TextButton(
                        onClick = onAddIouClick,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(PassbookIouTestTags.ADD_IOU_BUTTON),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Add,
                            contentDescription = null,
                        )
                        Text(text = stringResource(R.string.passbook_iou_add_cta))
                    }
                },
            )

            if (!summary.hasAnyEntries) {
                Column(
                    modifier = Modifier.fillMaxWidth().testTag(PassbookIouTestTags.EMPTY_STATE),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(R.string.passbook_iou_empty_title),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.passbook_iou_empty_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                val effectiveCurrencyTotals =
                    summary.currencyTotals.ifEmpty {
                        listOf(
                            PassbookIouCurrencyTotals(
                                currencyCode = summary.currencyCode,
                                totalOwedToUserPaise = summary.totalOwedToUserPaise,
                                totalUserOwesPaise = summary.totalUserOwesPaise,
                                netBalancePaise = summary.netBalancePaise,
                            ),
                        )
                    }
                PassbookIouTotalsRow(
                    currencyTotals = effectiveCurrencyTotals,
                    hideBalances = hideBalances,
                )

                PrivateSmsSingleSelectChipGroup(
                    layout = SingleSelectChipLayout.FlowWrap,
                    horizontalSpacing = 8.dp,
                    verticalSpacing = 4.dp,
                ) {
                    RadioChip(
                        selected = selectedFilter == PassbookIouFilter.OPEN,
                        onClick = { selectedFilter = PassbookIouFilter.OPEN },
                        label = { Text(stringResource(R.string.passbook_iou_filter_open, summary.openCounterpartyCount)) },
                        modifier = Modifier.testTag(PassbookIouTestTags.FILTER_OPEN),
                    )
                    RadioChip(
                        selected = selectedFilter == PassbookIouFilter.SETTLED,
                        onClick = { selectedFilter = PassbookIouFilter.SETTLED },
                        label = {
                            Text(stringResource(R.string.passbook_iou_filter_settled, summary.settledCounterpartyCount))
                        },
                        modifier = Modifier.testTag(PassbookIouTestTags.FILTER_SETTLED),
                    )
                    RadioChip(
                        selected = selectedFilter == PassbookIouFilter.ALL,
                        onClick = { selectedFilter = PassbookIouFilter.ALL },
                        label = { Text(stringResource(R.string.passbook_iou_filter_all, summary.counterparties.size)) },
                        modifier = Modifier.testTag(PassbookIouTestTags.FILTER_ALL),
                    )
                }

                if (filteredCounterparties.isEmpty()) {
                    val emptyFilterText =
                        if (selectedFilter == PassbookIouFilter.SETTLED) {
                            stringResource(R.string.passbook_iou_filter_empty_settled)
                        } else {
                            stringResource(R.string.passbook_iou_filter_empty_open)
                        }
                    AccessibleInlineStatusText(
                        text = emptyFilterText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        filteredCounterparties.forEach { counterparty ->
                            val hasMultipleCurrencies = counterparty.normalizedCounterpartyKey in multiCurrencyCounterpartyKeys
                            PassbookIouCounterpartyRow(
                                counterparty = counterparty,
                                showCurrencyBadge = hasMultipleCurrencies,
                                hideBalances = hideBalances,
                                onClick = { onOpenCounterparty(counterparty) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PassbookIouTotalsRow(
    currencyTotals: List<PassbookIouCurrencyTotals>,
    hideBalances: Boolean,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(
            modifier = Modifier.weight(1f),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(R.string.passbook_iou_owed_to_you_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (currencyTotals.size <= 1) {
                    val single = currencyTotals.firstOrNull() ?: PassbookIouCurrencyTotals(currencyCode = "INR")
                    val owedDisplay =
                        passbookMaskedAmountDisplay(
                            paise = single.totalOwedToUserPaise,
                            hideBalances = hideBalances,
                            currencyCode = single.currencyCode,
                        )
                    PassbookMaskedText(
                        visualText = owedDisplay.visualText,
                        spokenText = owedDisplay.spokenText,
                        isMasked = hideBalances,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.testTag(PassbookIouTestTags.OWED_TO_YOU_VALUE),
                    )
                } else {
                    Column(
                        modifier = Modifier.testTag(PassbookIouTestTags.OWED_TO_YOU_VALUE),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        currencyTotals.forEach { totals ->
                            val owedDisplay =
                                passbookMaskedAmountDisplay(
                                    paise = totals.totalOwedToUserPaise,
                                    hideBalances = hideBalances,
                                    currencyCode = totals.currencyCode,
                                )
                            PassbookMaskedText(
                                visualText = owedDisplay.visualText,
                                spokenText = owedDisplay.spokenText,
                                isMasked = hideBalances,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.testTag(PassbookIouTestTags.owedToYouValue(totals.currencyCode)),
                            )
                        }
                    }
                }
            }
        }
        Surface(
            modifier = Modifier.weight(1f),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(R.string.passbook_iou_you_owe_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (currencyTotals.size <= 1) {
                    val single = currencyTotals.firstOrNull() ?: PassbookIouCurrencyTotals(currencyCode = "INR")
                    val owesDisplay =
                        passbookMaskedAmountDisplay(
                            paise = single.totalUserOwesPaise,
                            hideBalances = hideBalances,
                            currencyCode = single.currencyCode,
                        )
                    PassbookMaskedText(
                        visualText = owesDisplay.visualText,
                        spokenText = owesDisplay.spokenText,
                        isMasked = hideBalances,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag(PassbookIouTestTags.YOU_OWE_VALUE),
                    )
                } else {
                    Column(
                        modifier = Modifier.testTag(PassbookIouTestTags.YOU_OWE_VALUE),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        currencyTotals.forEach { totals ->
                            val owesDisplay =
                                passbookMaskedAmountDisplay(
                                    paise = totals.totalUserOwesPaise,
                                    hideBalances = hideBalances,
                                    currencyCode = totals.currencyCode,
                                )
                            PassbookMaskedText(
                                visualText = owesDisplay.visualText,
                                spokenText = owesDisplay.spokenText,
                                isMasked = hideBalances,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.testTag(PassbookIouTestTags.youOweValue(totals.currencyCode)),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PassbookIouCounterpartyRow(
    counterparty: PassbookIouCounterpartyBalance,
    showCurrencyBadge: Boolean,
    hideBalances: Boolean,
    onClick: () -> Unit,
) {
    val absNet = kotlin.math.abs(counterparty.netBalancePaise)
    val amountDisplay =
        passbookMaskedAmountDisplay(
            paise = absNet,
            hideBalances = hideBalances,
            currencyCode = counterparty.currencyCode,
        )
    val (balanceLabel, talkBackDescription, balanceColor) =
        when {
            counterparty.isSettled || counterparty.netBalancePaise == 0L ->
                Triple(
                    stringResource(R.string.passbook_iou_counterparty_even),
                    stringResource(R.string.passbook_iou_counterparty_cd_settled, counterparty.displayName),
                    MaterialTheme.colorScheme.onSurfaceVariant,
                )
            counterparty.netBalancePaise > 0L ->
                Triple(
                    stringResource(R.string.passbook_iou_counterparty_owes_you, amountDisplay.visualText),
                    stringResource(
                        R.string.passbook_iou_counterparty_cd_owes_you,
                        counterparty.displayName,
                        amountDisplay.spokenText,
                    ),
                    MaterialTheme.colorScheme.primary,
                )
            else ->
                Triple(
                    stringResource(R.string.passbook_iou_counterparty_you_owe, amountDisplay.visualText),
                    stringResource(
                        R.string.passbook_iou_counterparty_cd_you_owe,
                        counterparty.displayName,
                        amountDisplay.spokenText,
                    ),
                    MaterialTheme.colorScheme.error,
                )
        }

    val rowTestTag =
        if (showCurrencyBadge) {
            PassbookIouTestTags.counterpartyRow(counterparty.normalizedCounterpartyKey, counterparty.currencyCode)
        } else {
            PassbookIouTestTags.counterpartyRow(counterparty.normalizedCounterpartyKey)
        }

    PrivateSmsInteractiveRowSurface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    contentDescription = talkBackDescription
                }.testTag(rowTestTag),
    ) {
        AdaptiveKeyValueRow(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalSpacing = 12.dp,
            labelContent = { labelModifier ->
                Column(
                    modifier = labelModifier,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = counterparty.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text =
                            if (showCurrencyBadge) {
                                stringResource(
                                    R.string.passbook_iou_counterparty_entries_meta_with_currency,
                                    counterparty.currencyCode,
                                    counterparty.openEntryCount,
                                    counterparty.settledEntryCount,
                                )
                            } else {
                                stringResource(
                                    R.string.passbook_iou_counterparty_entries_meta,
                                    counterparty.openEntryCount,
                                    counterparty.settledEntryCount,
                                )
                            },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            valueContent = {
                Text(
                    text = balanceLabel,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = balanceColor,
                )
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Suppress("LongMethod", "LongParameterList")
@Composable
internal fun PassbookIouCounterpartySheet(
    counterparty: PassbookIouCounterpartyBalance,
    hideBalances: Boolean,
    onDismiss: () -> Unit,
    onEditEntry: (PassbookIouEntry) -> Unit,
    onOpenSettlement: (PassbookIouEntrySummary) -> Unit,
) {
    FlagSecureScreenEffect(enabled = true)
    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        testTag = PassbookIouTestTags.COUNTERPARTY_SHEET,
        securePolicy = SecureFlagPolicy.SecureOn,
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.passbook_iou_detail_sheet_title, counterparty.displayName),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            counterparty.entries.forEach { entrySummary ->
                val entry = entrySummary.entry
                val remainingDisplay =
                    passbookMaskedAmountDisplay(
                        paise = entrySummary.remainingPaise,
                        hideBalances = hideBalances,
                        currencyCode = entry.currencyCode,
                    )
                val principalDisplay =
                    passbookMaskedAmountDisplay(
                        paise = entrySummary.principalPaise,
                        hideBalances = hideBalances,
                        currencyCode = entry.currencyCode,
                    )
                val directionLabel =
                    if (entry.direction == PassbookIouDirection.LENT) {
                        stringResource(R.string.passbook_iou_direction_lent)
                    } else {
                        stringResource(R.string.passbook_iou_direction_borrowed)
                    }
                val statusLabel =
                    if (entrySummary.effectiveStatus == PassbookIouStatus.SETTLED) {
                        stringResource(R.string.passbook_iou_status_settled)
                    } else {
                        stringResource(R.string.passbook_iou_status_open)
                    }
                val isEntrySettled =
                    entrySummary.effectiveStatus == PassbookIouStatus.SETTLED ||
                        entrySummary.remainingPaise == 0L
                val entrySpokenAmount =
                    if (isEntrySettled) {
                        principalDisplay.spokenText
                    } else {
                        remainingDisplay.spokenText
                    }
                val dueDateText =
                    entry.dueDateEpochMillis?.let { dueDateMillis ->
                        Instant
                            .ofEpochMilli(dueDateMillis)
                            .atZone(ZoneId.systemDefault())
                            .toLocalDate()
                            .format(IOU_DISPLAY_DATE_FORMATTER)
                    }
                val actionDescriptions =
                    passbookIouEntryActionDescriptions(
                        directionLabel = directionLabel,
                        counterpartyName = entry.counterpartyName,
                        spokenAmount = entrySpokenAmount,
                        dueDateText = dueDateText,
                    )
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth().testTag(PassbookIouTestTags.entryCard(entry.iouId)),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "$directionLabel · $statusLabel",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color =
                                    if (entrySummary.effectiveStatus == PassbookIouStatus.SETTLED) {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    } else if (entry.direction == PassbookIouDirection.LENT) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.error
                                    },
                            )
                            IconButton(
                                onClick = { onEditEntry(entry) },
                                modifier =
                                    Modifier
                                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag(PassbookIouTestTags.editButton(entry.iouId)),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Edit,
                                    contentDescription = actionDescriptions.edit,
                                )
                            }
                        }
                        PassbookMaskedText(
                            visualText =
                                stringResource(
                                    R.string.passbook_iou_entry_remaining,
                                    remainingDisplay.visualText,
                                    principalDisplay.visualText,
                                ),
                            spokenText =
                                stringResource(
                                    R.string.passbook_iou_entry_remaining,
                                    remainingDisplay.spokenText,
                                    principalDisplay.spokenText,
                                ),
                            isMasked = hideBalances,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        if (dueDateText != null) {
                            Text(
                                text = stringResource(R.string.passbook_iou_entry_due_date, dueDateText),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (entry.sourceTransactionId != null) {
                            Text(
                                text = stringResource(R.string.passbook_iou_entry_linked_tx),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (!entry.note.isNullOrBlank()) {
                            Text(
                                text = entry.note,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (isEntrySettled) {
                            PrivateSmsOutlinedButton(
                                onClick = { onOpenSettlement(entrySummary) },
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .semantics { contentDescription = actionDescriptions.viewHistory }
                                        .testTag(PassbookIouTestTags.viewHistoryButton(entry.iouId)),
                            ) {
                                Text(stringResource(R.string.passbook_iou_view_history_cta))
                            }
                        } else {
                            PrivateSmsOutlinedButton(
                                onClick = { onOpenSettlement(entrySummary) },
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .semantics { contentDescription = actionDescriptions.settle }
                                        .testTag(PassbookIouTestTags.settleButton(entry.iouId)),
                            ) {
                                Text(stringResource(R.string.passbook_iou_settle_cta))
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class PassbookIouEntryActionDescriptions(
    val edit: String,
    val settle: String,
    val viewHistory: String,
)

@Composable
private fun passbookIouEntryActionDescriptions(
    directionLabel: String,
    counterpartyName: String,
    spokenAmount: String,
    dueDateText: String?,
): PassbookIouEntryActionDescriptions =
    if (dueDateText != null) {
        PassbookIouEntryActionDescriptions(
            edit =
                stringResource(
                    R.string.passbook_iou_edit_due_date_cd,
                    directionLabel,
                    counterpartyName,
                    spokenAmount,
                    dueDateText,
                ),
            settle =
                stringResource(
                    R.string.passbook_iou_settle_due_date_cd,
                    directionLabel,
                    counterpartyName,
                    spokenAmount,
                    dueDateText,
                ),
            viewHistory =
                stringResource(
                    R.string.passbook_iou_view_history_due_date_cd,
                    directionLabel,
                    counterpartyName,
                    spokenAmount,
                    dueDateText,
                ),
        )
    } else {
        PassbookIouEntryActionDescriptions(
            edit =
                stringResource(
                    R.string.passbook_iou_edit_cd,
                    directionLabel,
                    counterpartyName,
                    spokenAmount,
                ),
            settle =
                stringResource(
                    R.string.passbook_iou_settle_cd,
                    directionLabel,
                    counterpartyName,
                    spokenAmount,
                ),
            viewHistory =
                stringResource(
                    R.string.passbook_iou_view_history_cd,
                    directionLabel,
                    counterpartyName,
                    spokenAmount,
                ),
        )
    }

@OptIn(ExperimentalMaterial3Api::class)
@Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod")
@Composable
internal fun PassbookIouEditorDialog(
    existingEntry: PassbookIouEntry?,
    prefillCounterpartyName: String = "",
    prefillDirection: PassbookIouDirection = PassbookIouDirection.LENT,
    prefillAmountPaise: Long? = null,
    prefillCurrencyCode: String = "INR",
    hideBalances: Boolean,
    onDismiss: () -> Unit,
    onSave: (String, PassbookIouDirection, Long, Long?, String?) -> Unit,
    onDelete: ((String) -> Unit)? = null,
    referenceTimeMillis: Long = System.currentTimeMillis(),
) {
    val systemZone = ZoneId.systemDefault()
    val effectiveCurrencyCode =
        PassbookIouCalculator.normalizeCurrencyCode(existingEntry?.currencyCode ?: prefillCurrencyCode)
    val amountCurrencyLabel = InrCurrencyFormatter.currencySymbolOrPrefix(effectiveCurrencyCode).trim()
    val initialCounterparty = existingEntry?.counterpartyName ?: prefillCounterpartyName
    var counterpartyInput by remember(existingEntry?.iouId, prefillCounterpartyName) {
        mutableStateOf(initialCounterparty)
    }
    val initialDirection = existingEntry?.direction ?: prefillDirection
    var direction by remember(existingEntry?.iouId, prefillDirection) {
        mutableStateOf(initialDirection)
    }
    val initialAmountPaise = existingEntry?.principalAmountPaise ?: prefillAmountPaise
    val amountState =
        rememberPassbookPrivacyAmountState(
            savedPaise = initialAmountPaise,
            hideBalances = hideBalances,
            existingEntry?.iouId,
            prefillAmountPaise,
            currencyCode = effectiveCurrencyCode,
        )
    val initialDueDateMillis = existingEntry?.dueDateEpochMillis
    var selectedDueDateMillis by remember(existingEntry?.iouId) {
        mutableStateOf(initialDueDateMillis)
    }
    val initialNote = existingEntry?.note.orEmpty()
    var noteInput by remember(existingEntry?.iouId) { mutableStateOf(initialNote) }
    var counterpartyError by remember(existingEntry?.iouId) { mutableStateOf<String?>(null) }
    var amountError by remember(existingEntry?.iouId) { mutableStateOf<String?>(null) }
    var showDatePicker by remember(existingEntry?.iouId) { mutableStateOf(false) }
    var showDeleteConfirm by remember(existingEntry?.iouId) { mutableStateOf(false) }
    var showDiscardConfirm by remember(existingEntry?.iouId) { mutableStateOf(false) }

    val hasUnsavedChanges =
        counterpartyInput.trim() != initialCounterparty.trim() ||
            direction != initialDirection ||
            amountState.isDirty ||
            selectedDueDateMillis != initialDueDateMillis ||
            noteInput.trim() != initialNote.trim()

    val requestDismiss: () -> Unit = {
        if (hasUnsavedChanges) {
            showDiscardConfirm = true
        } else {
            onDismiss()
        }
    }

    val errorCounterparty = stringResource(R.string.passbook_iou_editor_error_counterparty)
    val errorAmount = stringResource(R.string.passbook_iou_editor_error_amount)

    FlagSecureScreenEffect(enabled = true)
    MySmsModalBottomSheet(
        onDismissRequest = requestDismiss,
        testTag = PassbookIouTestTags.EDITOR_DIALOG,
        containerColor = MaterialTheme.colorScheme.surface,
        securePolicy = SecureFlagPolicy.SecureOn,
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text =
                    stringResource(
                        if (existingEntry == null) {
                            R.string.passbook_iou_editor_create_title
                        } else {
                            R.string.passbook_iou_editor_edit_title
                        },
                    ),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )

            PrivateSmsSingleSelectChipGroup(
                layout = SingleSelectChipLayout.FlowWrap,
                horizontalSpacing = 8.dp,
                verticalSpacing = 4.dp,
            ) {
                RadioChip(
                    selected = direction == PassbookIouDirection.LENT,
                    onClick = { direction = PassbookIouDirection.LENT },
                    label = { Text(stringResource(R.string.passbook_iou_direction_lent)) },
                    modifier = Modifier.testTag(PassbookIouTestTags.EDITOR_DIRECTION_LENT),
                )
                RadioChip(
                    selected = direction == PassbookIouDirection.BORROWED,
                    onClick = { direction = PassbookIouDirection.BORROWED },
                    label = { Text(stringResource(R.string.passbook_iou_direction_borrowed)) },
                    modifier = Modifier.testTag(PassbookIouTestTags.EDITOR_DIRECTION_BORROWED),
                )
            }

            PrivateSmsLabeledTextField(
                value = counterpartyInput,
                onValueChange = {
                    counterpartyInput = it
                    counterpartyError = null
                },
                label = stringResource(R.string.passbook_iou_editor_counterparty_label),
                placeholder = stringResource(R.string.passbook_iou_editor_counterparty_placeholder),
                errorMessage = counterpartyError,
                errorTestTag = PassbookIouTestTags.EDITOR_ERROR,
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag(PassbookIouTestTags.EDITOR_COUNTERPARTY_INPUT),
            )

            PassbookPrivacyAmountField(
                state = amountState,
                label = stringResource(R.string.passbook_iou_editor_amount_label, amountCurrencyLabel),
                placeholder = stringResource(R.string.passbook_iou_editor_amount_placeholder),
                privacyHint = stringResource(R.string.passbook_iou_editor_amount_privacy_hint),
                revealContentDescription = stringResource(R.string.passbook_iou_editor_amount_reveal_cd),
                hideContentDescription = stringResource(R.string.passbook_iou_editor_amount_hide_cd),
                errorMessage = amountError,
                errorTestTag = PassbookIouTestTags.EDITOR_ERROR,
                onUserValueChange = { amountError = null },
                inputTestTag = PassbookIouTestTags.EDITOR_AMOUNT_INPUT,
                revealButtonTestTag = PassbookIouTestTags.EDITOR_AMOUNT_REVEAL_BUTTON,
                modifier = Modifier.fillMaxWidth(),
            )

            PassbookDateSelectorField(
                label = stringResource(R.string.passbook_iou_editor_due_date_label),
                selectedEpochMillis = selectedDueDateMillis,
                unsetPlaceholder = stringResource(R.string.passbook_iou_editor_due_date_unset),
                onOpenDatePicker = { showDatePicker = true },
                pickerButtonTestTag = PassbookIouTestTags.EDITOR_DUE_DATE_PICKER_BUTTON,
                valueTextTestTag = PassbookIouTestTags.EDITOR_DUE_DATE_INPUT,
                zoneId = systemZone,
                clearSupplementalContext = stringResource(R.string.passbook_iou_editor_due_date_clear_cd),
                clearButtonTestTag = PassbookIouTestTags.EDITOR_DUE_DATE_CLEAR_BUTTON,
                onClearDate = {
                    selectedDueDateMillis = null
                },
            )

            PrivateSmsLabeledTextField(
                value = noteInput,
                onValueChange = { noteInput = it },
                label = stringResource(R.string.passbook_iou_editor_note_label),
                placeholder = stringResource(R.string.passbook_iou_editor_note_placeholder),
                singleLine = false,
                modifier = Modifier.fillMaxWidth().testTag(PassbookIouTestTags.EDITOR_NOTE_INPUT),
            )

            if (existingEntry != null && onDelete != null) {
                PrivateSmsOutlinedButton(
                    onClick = { showDeleteConfirm = true },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag(PassbookIouTestTags.EDITOR_DELETE_BUTTON),
                ) {
                    Text(
                        text = stringResource(R.string.passbook_iou_delete_cta),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            PassbookSheetActionFooter(
                primaryLabel = stringResource(R.string.passbook_iou_save_cta),
                onDismiss = requestDismiss,
                onPrimaryClick = {
                    val sanitizedCounterparty = PassbookIouCalculator.sanitizeCounterpartyName(counterpartyInput)
                    if (sanitizedCounterparty.isEmpty()) {
                        counterpartyError = errorCounterparty
                        amountError = null
                        return@PassbookSheetActionFooter
                    }
                    val parsedAmountPaise = amountState.resolveRequiredPaise()
                    if (parsedAmountPaise == null || parsedAmountPaise <= 0L) {
                        counterpartyError = null
                        amountError = errorAmount
                        return@PassbookSheetActionFooter
                    }
                    counterpartyError = null
                    amountError = null
                    onSave(
                        sanitizedCounterparty,
                        direction,
                        parsedAmountPaise,
                        selectedDueDateMillis,
                        noteInput.trim().takeIf { it.isNotEmpty() },
                    )
                    onDismiss()
                },
                cancelButtonTestTag = PassbookIouTestTags.EDITOR_CANCEL_BUTTON,
                primaryButtonTestTag = PassbookIouTestTags.EDITOR_SAVE_BUTTON,
                cancelLabel = stringResource(R.string.passbook_iou_cancel_cta),
            )
        }
    }

    if (showDatePicker) {
        PassbookDatePickerModal(
            initialEpochMillis = selectedDueDateMillis ?: referenceTimeMillis,
            confirmButtonTestTag = PassbookIouTestTags.EDITOR_DUE_DATE_PICKER_CONFIRM,
            cancelButtonTestTag = PassbookIouTestTags.EDITOR_DUE_DATE_PICKER_CANCEL,
            mapSelectedUtcMillis = { utcMillis ->
                fromUtcDatePickerStartOfDayMillis(utcMillis = utcMillis, zoneId = systemZone)
            },
            onDismiss = { showDatePicker = false },
            onConfirmEpochMillis = { pickedMillis ->
                selectedDueDateMillis = pickedMillis
                showDatePicker = false
            },
            zoneId = systemZone,
        )
    }

    if (showDeleteConfirm && existingEntry != null && onDelete != null) {
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.passbook_iou_delete_confirm_title),
            impactSummary = stringResource(R.string.passbook_iou_delete_confirm_message, existingEntry.counterpartyName),
            confirmLabel = stringResource(R.string.passbook_iou_delete_cta),
            cancelLabel = stringResource(R.string.passbook_iou_cancel_cta),
            onConfirm = {
                showDeleteConfirm = false
                onDelete(existingEntry.iouId)
                onDismiss()
            },
            onDismiss = { showDeleteConfirm = false },
        )
    }

    if (showDiscardConfirm) {
        PassbookDiscardChangesDialog(
            onKeepEditing = { showDiscardConfirm = false },
            onDiscard = {
                showDiscardConfirm = false
                onDismiss()
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod")
@Composable
internal fun PassbookIouSettlementSheet(
    entrySummary: PassbookIouEntrySummary,
    candidateTransactions: List<FinancialTransaction>,
    hideBalances: Boolean,
    onDismiss: () -> Unit,
    onRecordSettlement: (String, Long, String?, String?) -> Unit,
    onDeleteSettlement: (String) -> Unit,
) {
    val entry = entrySummary.entry
    val settlementCurrencyCode = PassbookIouCalculator.normalizeCurrencyCode(entry.currencyCode)
    val isSettled =
        entrySummary.remainingPaise == 0L ||
            entrySummary.effectiveStatus == PassbookIouStatus.SETTLED
    var linkTransactionMode by remember(entry.iouId) { mutableStateOf(false) }
    var selectedTxId by remember(entry.iouId) { mutableStateOf<String?>(null) }
    val initialAmountInput =
        remember(entry.iouId, entrySummary.remainingPaise, hideBalances, settlementCurrencyCode) {
            if (!hideBalances && entrySummary.remainingPaise > 0L) {
                PassbookBudgetCalculator.formatPaiseForInput(
                    paise = entrySummary.remainingPaise,
                    currencyCode = settlementCurrencyCode,
                )
            } else {
                ""
            }
        }
    var amountInput by remember(entry.iouId, entrySummary.remainingPaise, hideBalances, settlementCurrencyCode) {
        mutableStateOf(initialAmountInput)
    }
    var noteInput by remember(entry.iouId) { mutableStateOf("") }
    var amountError by remember(entry.iouId) { mutableStateOf<String?>(null) }
    var transactionError by remember(entry.iouId) { mutableStateOf<String?>(null) }
    var pendingDeleteSettlement by remember(entry.iouId) { mutableStateOf<PassbookIouSettlementLink?>(null) }
    var showDiscardConfirm by remember(entry.iouId) { mutableStateOf(false) }

    val hasUnsavedChanges =
        !isSettled &&
            (
                linkTransactionMode ||
                    selectedTxId != null ||
                    amountInput.trim() != initialAmountInput.trim() ||
                    noteInput.trim().isNotEmpty()
            )

    val requestDismiss: () -> Unit = {
        if (hasUnsavedChanges) {
            showDiscardConfirm = true
        } else {
            onDismiss()
        }
    }

    val repaymentCandidates =
        remember(
            candidateTransactions,
            entry.iouId,
            entry.sourceTransactionId,
            entry.direction,
            entry.currencyCode,
        ) {
            PassbookIouCalculator.filterRepaymentCandidates(
                entry = entry,
                candidateTransactions = candidateTransactions,
                limit = MAX_REPAYMENT_CANDIDATES,
            )
        }
    val settlementCurrencyLabel = InrCurrencyFormatter.currencySymbolOrPrefix(entry.currencyCode).trim()

    val errorInvalidAmount = stringResource(R.string.passbook_iou_settlement_error_amount)
    val errorTxRequired = stringResource(R.string.passbook_iou_settlement_error_tx_required)
    val remainingDisplay =
        passbookMaskedAmountDisplay(
            paise = entrySummary.remainingPaise,
            hideBalances = hideBalances,
            currencyCode = entry.currencyCode,
        )
    val errorExceedsRemaining =
        if (hideBalances) {
            stringResource(R.string.passbook_iou_settlement_error_exceeds_remaining_masked)
        } else {
            stringResource(
                R.string.passbook_iou_settlement_error_exceeds_remaining,
                remainingDisplay.visualText,
            )
        }
    val principalDisplay =
        passbookMaskedAmountDisplay(
            paise = entrySummary.principalPaise,
            hideBalances = hideBalances,
            currencyCode = entry.currencyCode,
        )

    FlagSecureScreenEffect(enabled = true)
    MySmsModalBottomSheet(
        onDismissRequest = requestDismiss,
        testTag = PassbookIouTestTags.SETTLEMENT_SHEET,
        containerColor = MaterialTheme.colorScheme.surface,
        securePolicy = SecureFlagPolicy.SecureOn,
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text =
                    stringResource(
                        if (isSettled) {
                            R.string.passbook_iou_settlement_history_sheet_title
                        } else {
                            R.string.passbook_iou_settlement_sheet_title
                        },
                        entry.counterpartyName,
                    ),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            PassbookMaskedText(
                visualText =
                    stringResource(
                        R.string.passbook_iou_entry_remaining,
                        remainingDisplay.visualText,
                        principalDisplay.visualText,
                    ),
                spokenText =
                    stringResource(
                        R.string.passbook_iou_entry_remaining,
                        remainingDisplay.spokenText,
                        principalDisplay.spokenText,
                    ),
                isMasked = hideBalances,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (isSettled) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(PassbookIouTestTags.SETTLEMENT_SETTLED_NOTICE),
                ) {
                    Text(
                        text = stringResource(R.string.passbook_iou_settlement_settled_notice),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            } else {
                PrivateSmsSingleSelectChipGroup(
                    layout = SingleSelectChipLayout.FlowWrap,
                    horizontalSpacing = 8.dp,
                    verticalSpacing = 4.dp,
                ) {
                    RadioChip(
                        selected = !linkTransactionMode,
                        onClick = {
                            linkTransactionMode = false
                            selectedTxId = null
                            amountError = null
                            transactionError = null
                        },
                        label = { Text(stringResource(R.string.passbook_iou_settlement_mode_cash)) },
                        modifier = Modifier.testTag(PassbookIouTestTags.SETTLEMENT_MODE_CASH),
                    )
                    RadioChip(
                        selected = linkTransactionMode,
                        onClick = {
                            linkTransactionMode = true
                            amountError = null
                            transactionError = null
                        },
                        label = { Text(stringResource(R.string.passbook_iou_settlement_mode_tx)) },
                        modifier = Modifier.testTag(PassbookIouTestTags.SETTLEMENT_MODE_TX),
                    )
                }

                if (linkTransactionMode) {
                    Text(
                        text = stringResource(R.string.passbook_iou_settlement_tx_picker_title),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (repaymentCandidates.isEmpty()) {
                        AccessibleInlineStatusText(
                            text = stringResource(R.string.passbook_iou_settlement_tx_picker_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        Column(
                            modifier = Modifier.selectableGroup(),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            repaymentCandidates.forEach { tx ->
                                val isSelected = selectedTxId == tx.id
                                val txAmountDisplay =
                                    passbookMaskedAmountDisplay(
                                        paise = tx.amountPaise,
                                        hideBalances = hideBalances,
                                        currencyCode = tx.currencyCode,
                                    )
                                SelectableActionCard(
                                    isSelected = isSelected,
                                    isSelectionMode = true,
                                    selectionRole = Role.RadioButton,
                                    onToggleSelect = {
                                        selectedTxId = tx.id
                                        transactionError = null
                                        amountError = null
                                        if (!hideBalances) {
                                            val suggested =
                                                if (entrySummary.remainingPaise > 0L) {
                                                    minOf(tx.amountPaise, entrySummary.remainingPaise)
                                                } else {
                                                    tx.amountPaise
                                                }
                                            amountInput =
                                                PassbookBudgetCalculator.formatPaiseForInput(
                                                    paise = suggested,
                                                    currencyCode = settlementCurrencyCode,
                                                )
                                        }
                                    },
                                    shape = MaterialTheme.shapes.small,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                    contentModifier =
                                        Modifier.testTag(PassbookIouTestTags.repaymentCandidateRow(tx.id)),
                                ) {
                                    AdaptiveKeyValueRow(
                                        labelContent = { labelModifier ->
                                            Text(
                                                text = tx.merchantDisplayName,
                                                style = MaterialTheme.typography.bodyMedium,
                                                modifier = labelModifier,
                                            )
                                        },
                                        valueContent = {
                                            PassbookMaskedText(
                                                visualText = txAmountDisplay.visualText,
                                                spokenText = txAmountDisplay.spokenText,
                                                isMasked = hideBalances,
                                                style = MaterialTheme.typography.labelLarge,
                                                color = MaterialTheme.colorScheme.onSurface,
                                            )
                                        },
                                    )
                                }
                            }
                        }
                    }
                    if (transactionError != null) {
                        Text(
                            text = transactionError.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier =
                                Modifier
                                    .semantics { liveRegion = LiveRegionMode.Polite }
                                    .testTag(PassbookIouTestTags.SETTLEMENT_ERROR),
                        )
                    }
                }

                PrivateSmsLabeledTextField(
                    value = amountInput,
                    onValueChange = {
                        amountInput = it
                        amountError = null
                    },
                    label = stringResource(R.string.passbook_iou_settlement_amount_label, settlementCurrencyLabel),
                    placeholder = stringResource(R.string.passbook_iou_settlement_amount_placeholder),
                    errorMessage = amountError,
                    errorTestTag = PassbookIouTestTags.SETTLEMENT_ERROR,
                    singleLine = true,
                    keyboardOptions =
                        KeyboardOptions(
                            keyboardType =
                                if (InrCurrencyFormatter.isZeroDecimalCurrency(settlementCurrencyCode)) {
                                    KeyboardType.Number
                                } else {
                                    KeyboardType.Decimal
                                },
                        ),
                    modifier = Modifier.fillMaxWidth().testTag(PassbookIouTestTags.SETTLEMENT_AMOUNT_INPUT),
                )

                if (!hideBalances && entrySummary.remainingPaise > 0L) {
                    TextButton(
                        onClick = {
                            amountInput =
                                PassbookBudgetCalculator.formatPaiseForInput(
                                    paise = entrySummary.remainingPaise,
                                    currencyCode = settlementCurrencyCode,
                                )
                            amountError = null
                        },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(PassbookIouTestTags.SETTLEMENT_FILL_REMAINING_BUTTON),
                    ) {
                        Text(stringResource(R.string.passbook_iou_settlement_full_cta))
                    }
                }

                PrivateSmsLabeledTextField(
                    value = noteInput,
                    onValueChange = { noteInput = it },
                    label = stringResource(R.string.passbook_iou_settlement_note_label),
                    placeholder = stringResource(R.string.passbook_iou_settlement_note_placeholder),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag(PassbookIouTestTags.SETTLEMENT_NOTE_INPUT),
                )

                PassbookSheetActionFooter(
                    primaryLabel = stringResource(R.string.passbook_iou_settlement_record_cta),
                    onDismiss = requestDismiss,
                    onPrimaryClick = {
                        val parsedPaise =
                            PassbookBudgetCalculator.parseRupeeInputToPaise(
                                rawInput = amountInput,
                                currencyCode = settlementCurrencyCode,
                            )
                        if (parsedPaise == null || parsedPaise <= 0L) {
                            amountError = errorInvalidAmount
                            transactionError = null
                            return@PassbookSheetActionFooter
                        }
                        if (parsedPaise > entrySummary.remainingPaise) {
                            amountError = errorExceedsRemaining
                            transactionError = null
                            return@PassbookSheetActionFooter
                        }
                        if (linkTransactionMode &&
                            (selectedTxId.isNullOrBlank() || repaymentCandidates.none { it.id == selectedTxId })
                        ) {
                            amountError = null
                            transactionError = errorTxRequired
                            return@PassbookSheetActionFooter
                        }
                        amountError = null
                        transactionError = null
                        onRecordSettlement(
                            entry.iouId,
                            parsedPaise,
                            if (linkTransactionMode) selectedTxId else null,
                            noteInput.trim().takeIf { it.isNotEmpty() },
                        )
                        onDismiss()
                    },
                    cancelButtonTestTag = PassbookIouTestTags.SETTLEMENT_CANCEL_BUTTON,
                    primaryButtonTestTag = PassbookIouTestTags.SETTLEMENT_SUBMIT_BUTTON,
                    cancelLabel = stringResource(R.string.passbook_iou_cancel_cta),
                )
            }

            HorizontalDivider()

            Text(
                text = stringResource(R.string.passbook_iou_settlement_history_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() },
            )
            if (entrySummary.settlements.isEmpty()) {
                Text(
                    text = stringResource(R.string.passbook_iou_settlement_history_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                entrySummary.settlements.forEach { link ->
                    val linkDisplay =
                        passbookMaskedAmountDisplay(
                            paise = link.amountPaise,
                            hideBalances = hideBalances,
                            currencyCode = entry.currencyCode,
                        )
                    val methodLabel =
                        if (link.repaymentTransactionId != null) {
                            stringResource(R.string.passbook_iou_settlement_method_tx)
                        } else {
                            stringResource(R.string.passbook_iou_settlement_method_cash)
                        }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            PassbookMaskedText(
                                visualText = linkDisplay.visualText,
                                spokenText = linkDisplay.spokenText,
                                isMasked = hideBalances,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = listOfNotNull(methodLabel, link.note).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(
                            onClick = { pendingDeleteSettlement = link },
                            modifier =
                                Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag(PassbookIouTestTags.deleteSettlementButton(link.settlementId)),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.DeleteOutline,
                                contentDescription =
                                    stringResource(
                                        R.string.passbook_iou_settlement_delete_cd,
                                        linkDisplay.spokenText,
                                        methodLabel,
                                        entry.counterpartyName,
                                    ),
                            )
                        }
                    }
                }
            }
        }
    }

    val targetSettlement = pendingDeleteSettlement
    if (targetSettlement != null) {
        val targetDisplay =
            passbookMaskedAmountDisplay(
                paise = targetSettlement.amountPaise,
                hideBalances = hideBalances,
                currencyCode = entry.currencyCode,
            )
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.passbook_iou_settlement_delete_confirm_title),
            impactSummary =
                stringResource(
                    R.string.passbook_iou_settlement_delete_confirm_message,
                    targetDisplay.visualText,
                    entry.counterpartyName,
                ),
            impactSummaryContentDescription =
                if (hideBalances) {
                    stringResource(
                        R.string.passbook_iou_settlement_delete_confirm_message,
                        targetDisplay.spokenText,
                        entry.counterpartyName,
                    )
                } else {
                    null
                },
            confirmLabel = stringResource(R.string.passbook_iou_delete_cta),
            cancelLabel = stringResource(R.string.passbook_iou_cancel_cta),
            onConfirm = {
                pendingDeleteSettlement = null
                onDeleteSettlement(targetSettlement.settlementId)
            },
            onDismiss = { pendingDeleteSettlement = null },
        )
    }

    if (showDiscardConfirm) {
        PassbookDiscardChangesDialog(
            onKeepEditing = { showDiscardConfirm = false },
            onDiscard = {
                showDiscardConfirm = false
                onDismiss()
            },
        )
    }
}

@Suppress("LongMethod")
@Composable
internal fun PassbookTransactionIouSection(
    linkedIouSummaries: List<PassbookIouEntrySummary>,
    isEffectivelyMasked: Boolean,
    onMarkOrEditIou: (() -> Unit)?,
    onSplitBill: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val lentSummaries = linkedIouSummaries.filter { it.entry.direction == PassbookIouDirection.LENT }
    val borrowedSummaries = linkedIouSummaries.filter { it.entry.direction == PassbookIouDirection.BORROWED }
    val isMultiPersonSplit =
        lentSummaries.size > 1 ||
            lentSummaries.any { it.entry.splitGroupId != null }
    val hasSingleLinkedIou = !isMultiPersonSplit && linkedIouSummaries.size == 1

    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.passbook_detail_iou_section_title),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { heading() },
            )
            PassbookTransactionIouSummaryContent(
                lentSummaries = lentSummaries,
                borrowedSummaries = borrowedSummaries,
                isMultiPersonSplit = isMultiPersonSplit,
                isEffectivelyMasked = isEffectivelyMasked,
            )
            if (onSplitBill != null) {
                PrivateSmsOutlinedButton(
                    onClick = onSplitBill,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag(PassbookSplitBillTestTags.DETAIL_SPLIT_BILL_BUTTON),
                ) {
                    Text(
                        text =
                            stringResource(
                                if (isMultiPersonSplit) {
                                    R.string.passbook_detail_split_bill_edit_cta
                                } else {
                                    R.string.passbook_detail_split_bill_cta
                                },
                            ),
                    )
                }
            }
            if (onMarkOrEditIou != null && !isMultiPersonSplit) {
                PrivateSmsOutlinedButton(
                    onClick = onMarkOrEditIou,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag(PassbookIouTestTags.DETAIL_MARK_IOU_BUTTON),
                ) {
                    Text(
                        text =
                            stringResource(
                                if (!hasSingleLinkedIou) {
                                    R.string.passbook_detail_iou_mark_cta
                                } else {
                                    R.string.passbook_detail_iou_edit_cta
                                },
                            ),
                    )
                }
            }
        }
    }
}

@Suppress("LongMethod")
@Composable
private fun PassbookTransactionIouSummaryContent(
    lentSummaries: List<PassbookIouEntrySummary>,
    borrowedSummaries: List<PassbookIouEntrySummary>,
    isMultiPersonSplit: Boolean,
    isEffectivelyMasked: Boolean,
) {
    val singleLentSummary = lentSummaries.singleOrNull()?.takeIf { !isMultiPersonSplit }
    if (isMultiPersonSplit && lentSummaries.isNotEmpty()) {
        val modeText = splitModeLabel(lentSummaries.firstNotNullOfOrNull { it.entry.splitMode })
        val peopleWord =
            stringResource(
                if (lentSummaries.size == 1) {
                    R.string.passbook_detail_split_person_singular
                } else {
                    R.string.passbook_detail_split_person_plural
                },
            )
        Column(
            modifier = Modifier.fillMaxWidth().testTag(PassbookSplitBillTestTags.DETAIL_SPLIT_SUMMARY),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text =
                    stringResource(
                        R.string.passbook_detail_split_summary_header,
                        lentSummaries.size,
                        peopleWord,
                        modeText,
                    ),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            lentSummaries.forEach { summary ->
                val entry = summary.entry
                val amountDisplay =
                    passbookMaskedAmountDisplay(
                        paise = summary.principalPaise,
                        hideBalances = isEffectivelyMasked,
                        currencyCode = entry.currencyCode,
                    )
                val statusLabel =
                    if (summary.effectiveStatus == PassbookIouStatus.SETTLED) {
                        stringResource(R.string.passbook_iou_status_settled)
                    } else {
                        stringResource(R.string.passbook_iou_status_open)
                    }
                PassbookMaskedText(
                    visualText =
                        stringResource(
                            R.string.passbook_detail_split_participant_row,
                            entry.counterpartyName,
                            amountDisplay.visualText,
                            statusLabel,
                        ),
                    spokenText =
                        stringResource(
                            R.string.passbook_detail_split_participant_row,
                            entry.counterpartyName,
                            amountDisplay.spokenText,
                            statusLabel,
                        ),
                    isMasked = isEffectivelyMasked,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    } else if (singleLentSummary != null) {
        PassbookTransactionSingleIouSummary(
            summary = singleLentSummary,
            isEffectivelyMasked = isEffectivelyMasked,
        )
    }
    borrowedSummaries.forEach { borrowedSummary ->
        PassbookTransactionSingleIouSummary(
            summary = borrowedSummary,
            isEffectivelyMasked = isEffectivelyMasked,
        )
    }
}

@Composable
private fun PassbookTransactionSingleIouSummary(
    summary: PassbookIouEntrySummary,
    isEffectivelyMasked: Boolean,
) {
    val entry = summary.entry
    val amountDisplay =
        passbookMaskedAmountDisplay(
            paise = summary.principalPaise,
            hideBalances = isEffectivelyMasked,
            currencyCode = entry.currencyCode,
        )
    val statusLabel =
        if (summary.effectiveStatus == PassbookIouStatus.SETTLED) {
            stringResource(R.string.passbook_iou_status_settled)
        } else {
            stringResource(R.string.passbook_iou_status_open)
        }
    val summaryRes =
        if (entry.direction == PassbookIouDirection.LENT) {
            R.string.passbook_detail_iou_linked_summary_lent
        } else {
            R.string.passbook_detail_iou_linked_summary_borrowed
        }
    val summaryVisual = stringResource(summaryRes, amountDisplay.visualText, entry.counterpartyName, statusLabel)
    val summarySpoken = stringResource(summaryRes, amountDisplay.spokenText, entry.counterpartyName, statusLabel)
    PassbookMaskedText(
        visualText = summaryVisual,
        spokenText = summarySpoken,
        isMasked = isEffectivelyMasked,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.testTag(PassbookIouTestTags.DETAIL_IOU_SUMMARY),
    )
}
