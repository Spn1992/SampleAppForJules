@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSearchField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsTonalButton
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.component.disclosureState
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.intelligence.extractors.IndianFinancialSmsExtractor

object PassbookRefundLinkingTestTags {
    const val SECTION = "refund_linking_section"
    const val STATUS_ANNOUNCEMENT = "refund_linking_status_announcement"
    const val DEBIT_NET_SUMMARY = "refund_debit_net_summary"
    const val MANUAL_PICKER_TOGGLE = "refund_manual_picker_button"
    const val MANUAL_PICKER_SEARCH = "refund_manual_picker_search"
    const val MANUAL_PICKER_EMPTY = "refund_manual_picker_empty"

    fun linkedRow(
        refundId: String,
        debitId: String,
    ): String = "refund_linked_row_${refundId}_$debitId"

    fun unlinkButton(
        refundId: String,
        debitId: String,
    ): String = "refund_unlink_button_${refundId}_$debitId"

    fun openPairedButton(pairedId: String): String = "refund_link_open_$pairedId"

    fun suggestionLinkButton(candidateId: String): String = "refund_suggestion_link_$candidateId"

    fun pickerLinkButton(candidateId: String): String = "refund_picker_link_$candidateId"
}

@Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod")
@Composable
internal fun PassbookRefundLinkingSection(
    transaction: FinancialTransaction,
    allTransactions: List<FinancialTransaction>,
    refundLinks: List<RefundLink>,
    annotation: TransactionAnnotation?,
    isEffectivelyMasked: Boolean,
    onLinkRefund: (refundTransactionId: String, debitTransactionId: String, appliedAmountPaise: Long) -> Unit,
    onUnlinkRefund: (refundTransactionId: String, debitTransactionId: String) -> Unit,
    onOpenPairedTransaction: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isCredit = PassbookRefundMatchRanker.isEligibleRefundCredit(transaction)
    val isDebit = PassbookRefundMatchRanker.isEligibleRefundDebit(transaction)
    val currentLinks =
        remember(transaction.id, refundLinks, isCredit) {
            if (isCredit) {
                refundLinks.filter { it.refundTransactionId == transaction.id }
            } else {
                refundLinks.filter { it.debitTransactionId == transaction.id }
            }
        }
    if (!isCredit && !isDebit && currentLinks.isEmpty()) return

    val txnsById = remember(allTransactions) { allTransactions.associateBy { it.id } }
    var statusAnnouncement by remember(transaction.id) { mutableStateOf<RefundStatusAnnouncement?>(null) }
    var showManualPicker by remember(transaction.id) { mutableStateOf(false) }
    var pickerQuery by remember(transaction.id) { mutableStateOf("") }

    val remainingDebitPaise =
        remember(transaction, refundLinks, isDebit) {
            if (isDebit) {
                PassbookRefundMatchRanker.remainingUnrefundedPaise(transaction, refundLinks)
            } else {
                0L
            }
        }
    val canAddMoreLinks = (isCredit && currentLinks.isEmpty()) || (isDebit && remainingDebitPaise > 0L)
    val suggestions =
        remember(transaction, allTransactions, refundLinks, canAddMoreLinks, isCredit) {
            if (!canAddMoreLinks) {
                emptyList()
            } else if (isCredit) {
                PassbookRefundMatchRanker.rankCandidateDebitsForRefund(
                    refund = transaction,
                    allTransactions = allTransactions,
                    existingLinks = refundLinks,
                )
            } else {
                PassbookRefundMatchRanker.rankCandidateRefundsForDebit(
                    debit = transaction,
                    allTransactions = allTransactions,
                    existingLinks = refundLinks,
                )
            }
        }
    val manualCandidates =
        remember(transaction, allTransactions, refundLinks, showManualPicker, canAddMoreLinks) {
            if (showManualPicker && canAddMoreLinks) {
                PassbookRefundMatchRanker.eligibleManualPickerCandidates(
                    target = transaction,
                    allTransactions = allTransactions,
                    existingLinks = refundLinks,
                )
            } else {
                emptyList()
            }
        }

    val handleLink: (RefundMatchCandidate) -> Unit = { candidate ->
        val refundId = if (isCredit) transaction.id else candidate.transaction.id
        val debitId = if (isCredit) candidate.transaction.id else transaction.id
        onLinkRefund(refundId, debitId, candidate.suggestedApplyAmountPaise)
        statusAnnouncement =
            RefundStatusAnnouncement.Linked(
                appliedAmountPaise = candidate.suggestedApplyAmountPaise,
                currencyCode = transaction.currencyCode,
                pairedMerchantName = candidate.transaction.merchantDisplayName,
            )
        showManualPicker = false
        pickerQuery = ""
    }

    val handleUnlink: (RefundLink, FinancialTransaction?) -> Unit = { link, pairedTxn ->
        onUnlinkRefund(link.refundTransactionId, link.debitTransactionId)
        statusAnnouncement =
            RefundStatusAnnouncement.Unlinked(
                pairedMerchantName = pairedTxn?.merchantDisplayName,
            )
    }

    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(PassbookRefundLinkingTestTags.SECTION),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.passbook_refund_section_title),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )

            if (isDebit && currentLinks.isNotEmpty()) {
                DebitRefundNetSummaryText(
                    debit = transaction,
                    currentLinks = currentLinks,
                    annotation = annotation,
                    isEffectivelyMasked = isEffectivelyMasked,
                )
            }

            statusAnnouncement?.let { announcement ->
                RefundStatusAnnouncementText(
                    announcement = announcement,
                    isEffectivelyMasked = isEffectivelyMasked,
                )
            }

            if (currentLinks.isNotEmpty()) {
                LinkedRefundItemsBlock(
                    isCredit = isCredit,
                    currentLinks = currentLinks,
                    txnsById = txnsById,
                    fallbackCurrencyCode = transaction.currencyCode,
                    isEffectivelyMasked = isEffectivelyMasked,
                    onOpenPairedTransaction = onOpenPairedTransaction,
                    onUnlink = handleUnlink,
                )
            }

            if (suggestions.isNotEmpty()) {
                SuggestedRefundMatchesBlock(
                    suggestions = suggestions,
                    isEffectivelyMasked = isEffectivelyMasked,
                    onLink = handleLink,
                )
            }

            if (canAddMoreLinks) {
                ManualRefundPickerBlock(
                    isCredit = isCredit,
                    expanded = showManualPicker,
                    query = pickerQuery,
                    candidates = manualCandidates,
                    isEffectivelyMasked = isEffectivelyMasked,
                    onToggleExpanded = { showManualPicker = !showManualPicker },
                    onQueryChange = { pickerQuery = it },
                    onLink = handleLink,
                )
            }
        }
    }
}

@Composable
private fun DebitRefundNetSummaryText(
    debit: FinancialTransaction,
    currentLinks: List<RefundLink>,
    annotation: TransactionAnnotation?,
    isEffectivelyMasked: Boolean,
) {
    val rawRefundTotal = currentLinks.sumOf { it.appliedAmountPaise.coerceAtLeast(0L) }
    val cappedRefund = rawRefundTotal.coerceIn(0L, debit.amountPaise.coerceAtLeast(0L))
    val netSpend = effectiveSpendPaise(debit, annotation, rawRefundTotal)
    val debitAmountDisplay =
        passbookMaskedAmountDisplay(
            paise = debit.amountPaise,
            hideBalances = isEffectivelyMasked,
            currencyCode = debit.currencyCode,
        )
    val cappedRefundDisplay =
        passbookMaskedAmountDisplay(
            paise = cappedRefund,
            hideBalances = isEffectivelyMasked,
            currencyCode = debit.currencyCode,
        )
    val netSpendDisplay =
        passbookMaskedAmountDisplay(
            paise = netSpend,
            hideBalances = isEffectivelyMasked,
            currencyCode = debit.currencyCode,
        )
    PassbookMaskedText(
        visualText =
            stringResource(
                R.string.passbook_refund_debit_net_summary,
                debitAmountDisplay.visualText,
                cappedRefundDisplay.visualText,
                netSpendDisplay.visualText,
            ),
        spokenText =
            stringResource(
                R.string.passbook_refund_debit_net_summary,
                debitAmountDisplay.spokenText,
                cappedRefundDisplay.spokenText,
                netSpendDisplay.spokenText,
            ),
        isMasked = isEffectivelyMasked,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag(PassbookRefundLinkingTestTags.DEBIT_NET_SUMMARY),
    )
}

@Suppress("LongParameterList")
@Composable
private fun LinkedRefundItemsBlock(
    isCredit: Boolean,
    currentLinks: List<RefundLink>,
    txnsById: Map<String, FinancialTransaction>,
    fallbackCurrencyCode: String,
    isEffectivelyMasked: Boolean,
    onOpenPairedTransaction: (String) -> Unit,
    onUnlink: (RefundLink, FinancialTransaction?) -> Unit,
) {
    Text(
        text =
            stringResource(
                if (isCredit) {
                    R.string.passbook_refund_linked_header_credit
                } else {
                    R.string.passbook_refund_linked_header_debit
                },
            ),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    currentLinks.forEach { link ->
        val pairedId = if (isCredit) link.debitTransactionId else link.refundTransactionId
        val pairedTxn = txnsById[pairedId]
        LinkedRefundItemCard(
            link = link,
            pairedTxn = pairedTxn,
            currencyCode = pairedTxn?.currencyCode ?: fallbackCurrencyCode,
            isEffectivelyMasked = isEffectivelyMasked,
            onOpenPaired = pairedTxn?.let { { onOpenPairedTransaction(it.id) } },
            onUnlink = { onUnlink(link, pairedTxn) },
        )
    }
}

@Suppress("LongParameterList")
@Composable
private fun LinkedRefundItemCard(
    link: RefundLink,
    pairedTxn: FinancialTransaction?,
    currencyCode: String,
    isEffectivelyMasked: Boolean,
    onOpenPaired: (() -> Unit)?,
    onUnlink: () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(PassbookRefundLinkingTestTags.linkedRow(link.refundTransactionId, link.debitTransactionId)),
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = pairedTxn?.merchantDisplayName ?: stringResource(R.string.passbook_refund_paired_fallback),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val appliedAmountDisplay =
                passbookMaskedAmountDisplay(
                    paise = link.appliedAmountPaise,
                    hideBalances = isEffectivelyMasked,
                    currencyCode = currencyCode,
                )
            val visualAppliedLabel =
                stringResource(
                    R.string.passbook_refund_applied_amount,
                    appliedAmountDisplay.visualText,
                )
            val spokenAppliedLabel =
                stringResource(
                    R.string.passbook_refund_applied_amount,
                    appliedAmountDisplay.spokenText,
                )
            val candidateMeta = pairedTxn?.let { formatRefundCandidateMeta(it) }
            val visualMetaLine =
                if (candidateMeta != null) "$candidateMeta · $visualAppliedLabel" else visualAppliedLabel
            val spokenMetaLine =
                if (candidateMeta != null) "$candidateMeta · $spokenAppliedLabel" else spokenAppliedLabel
            PassbookMaskedText(
                visualText = visualMetaLine,
                spokenText = spokenMetaLine,
                isMasked = isEffectivelyMasked,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (onOpenPaired != null && pairedTxn != null) {
                    OutlinedButton(
                        onClick = onOpenPaired,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(PassbookRefundLinkingTestTags.openPairedButton(pairedTxn.id)),
                    ) {
                        Text(stringResource(R.string.passbook_refund_view_paired_action))
                    }
                }
                TextButton(
                    onClick = onUnlink,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(
                                PassbookRefundLinkingTestTags.unlinkButton(
                                    link.refundTransactionId,
                                    link.debitTransactionId,
                                ),
                            ),
                ) {
                    Text(
                        text = stringResource(R.string.passbook_refund_unlink_action),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

@Composable
private fun SuggestedRefundMatchesBlock(
    suggestions: List<RefundMatchCandidate>,
    isEffectivelyMasked: Boolean,
    onLink: (RefundMatchCandidate) -> Unit,
) {
    Text(
        text = stringResource(R.string.passbook_refund_suggestions_header),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    suggestions.forEach { candidate ->
        RefundCandidateRowCard(
            candidate = candidate,
            isEffectivelyMasked = isEffectivelyMasked,
            linkButtonTestTag = PassbookRefundLinkingTestTags.suggestionLinkButton(candidate.transaction.id),
            onLink = { onLink(candidate) },
        )
    }
}

@Suppress("LongParameterList")
@Composable
private fun ManualRefundPickerBlock(
    isCredit: Boolean,
    expanded: Boolean,
    query: String,
    candidates: List<RefundMatchCandidate>,
    isEffectivelyMasked: Boolean,
    onToggleExpanded: () -> Unit,
    onQueryChange: (String) -> Unit,
    onLink: (RefundMatchCandidate) -> Unit,
) {
    OutlinedButton(
        onClick = onToggleExpanded,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .disclosureState(expanded)
                .testTag(PassbookRefundLinkingTestTags.MANUAL_PICKER_TOGGLE),
    ) {
        Text(
            text =
                stringResource(
                    when {
                        expanded -> R.string.passbook_refund_picker_close
                        isCredit -> R.string.passbook_refund_picker_open_credit
                        else -> R.string.passbook_refund_picker_open_debit
                    },
                ),
        )
    }
    if (!expanded) return

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    PrivateSmsSearchField(
        value = query,
        onValueChange = onQueryChange,
        label = stringResource(R.string.passbook_refund_picker_search_label),
        placeholder = stringResource(R.string.passbook_refund_picker_search_placeholder),
        clearButtonContentDescription = stringResource(R.string.passbook_refund_picker_search_clear_cd),
        clearButtonTestTag = "refund_picker_search_clear",
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(PassbookRefundLinkingTestTags.MANUAL_PICKER_SEARCH),
    )
    val trimmedQuery = query.trim()
    val filtered =
        remember(candidates, trimmedQuery) {
            if (trimmedQuery.isEmpty()) {
                candidates
            } else {
                candidates.filter { candidate ->
                    val txn = candidate.transaction
                    txn.merchantDisplayName.contains(trimmedQuery, ignoreCase = true) ||
                        txn.institution.contains(trimmedQuery, ignoreCase = true) ||
                        txn.last4.contains(trimmedQuery, ignoreCase = true) ||
                        txn.rrn?.contains(trimmedQuery, ignoreCase = true) == true
                }
            }
        }
    if (filtered.isEmpty()) {
        AccessibleInlineStatusText(
            text = stringResource(R.string.passbook_refund_picker_empty),
            modifier = Modifier.testTag(PassbookRefundLinkingTestTags.MANUAL_PICKER_EMPTY),
        )
    } else {
        filtered.forEach { candidate ->
            RefundCandidateRowCard(
                candidate = candidate,
                isEffectivelyMasked = isEffectivelyMasked,
                linkButtonTestTag = PassbookRefundLinkingTestTags.pickerLinkButton(candidate.transaction.id),
                onLink = { onLink(candidate) },
            )
        }
    }
}

@Composable
private fun RefundCandidateRowCard(
    candidate: RefundMatchCandidate,
    isEffectivelyMasked: Boolean,
    linkButtonTestTag: String,
    onLink: () -> Unit,
) {
    val txn = candidate.transaction
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier =
                    Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = txn.merchantDisplayName,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val amountDisplay =
                    passbookMaskedAmountDisplay(
                        paise = txn.amountPaise,
                        hideBalances = isEffectivelyMasked,
                        currencyCode = txn.currencyCode,
                    )
                val candidateMeta = formatRefundCandidateMeta(txn)
                PassbookMaskedText(
                    visualText = "$candidateMeta · ${amountDisplay.visualText}",
                    spokenText = "$candidateMeta · ${amountDisplay.spokenText}",
                    isMasked = isEffectivelyMasked,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val reasonLabels = refundMatchReasonLabels(candidate.reasons)
                if (reasonLabels.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        reasonLabels.forEach { label ->
                            StateBadgePill(
                                text = label,
                                backgroundColor = MaterialTheme.colorScheme.secondaryContainer,
                                textColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                    }
                }
            }
            PrivateSmsTonalButton(
                onClick = onLink,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(linkButtonTestTag),
            ) {
                Text(stringResource(R.string.passbook_refund_link_action))
            }
        }
    }
}

@Composable
private fun RefundStatusAnnouncementText(
    announcement: RefundStatusAnnouncement,
    isEffectivelyMasked: Boolean,
) {
    val visualText: String
    val spokenText: String
    val isMasked: Boolean
    when (announcement) {
        is RefundStatusAnnouncement.Linked -> {
            val amountDisplay =
                passbookMaskedAmountDisplay(
                    paise = announcement.appliedAmountPaise,
                    hideBalances = isEffectivelyMasked,
                    currencyCode = announcement.currencyCode,
                )
            visualText =
                stringResource(
                    R.string.passbook_refund_status_linked,
                    amountDisplay.visualText,
                    announcement.pairedMerchantName,
                )
            spokenText =
                stringResource(
                    R.string.passbook_refund_status_linked,
                    amountDisplay.spokenText,
                    announcement.pairedMerchantName,
                )
            isMasked = isEffectivelyMasked
        }
        is RefundStatusAnnouncement.Unlinked -> {
            val pairedLabel =
                announcement.pairedMerchantName
                    ?: stringResource(R.string.passbook_refund_paired_fallback)
            val unlinkedText = stringResource(R.string.passbook_refund_status_unlinked, pairedLabel)
            visualText = unlinkedText
            spokenText = unlinkedText
            isMasked = false
        }
    }
    PassbookMaskedText(
        visualText = visualText,
        spokenText = spokenText,
        isMasked = isMasked,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.primary,
        modifier =
            Modifier
                .semantics { liveRegion = LiveRegionMode.Polite }
                .testTag(PassbookRefundLinkingTestTags.STATUS_ANNOUNCEMENT),
    )
}

private sealed interface RefundStatusAnnouncement {
    data class Linked(
        val appliedAmountPaise: Long,
        val currencyCode: String,
        val pairedMerchantName: String,
    ) : RefundStatusAnnouncement

    data class Unlinked(
        val pairedMerchantName: String?,
    ) : RefundStatusAnnouncement
}

@Composable
private fun formatRefundCandidateMeta(txn: FinancialTransaction): String {
    val dateLabel = PassbookDateFormatters.formatDayMonth(txn.occurredAtEpochMillis)
    return when {
        isManualCashTransaction(txn) ->
            stringResource(R.string.passbook_subtitle_manual_cash, dateLabel)
        txn.last4 == IndianFinancialSmsExtractor.UNKNOWN_LAST4 ->
            "${txn.institution} · $dateLabel"
        else ->
            "${txn.institution} ··${txn.last4} · $dateLabel"
    }
}

@Composable
private fun refundMatchReasonLabels(reasons: Set<RefundMatchReason>): List<String> =
    buildList {
        if (RefundMatchReason.EXACT_RRN in reasons) {
            add(stringResource(R.string.passbook_refund_reason_rrn))
        }
        if (RefundMatchReason.MERCHANT_MATCH in reasons) {
            add(stringResource(R.string.passbook_refund_reason_merchant))
        }
        if (RefundMatchReason.SAME_ACCOUNT_LAST4 in reasons) {
            add(stringResource(R.string.passbook_refund_reason_last4))
        }
        if (RefundMatchReason.AMOUNT_MATCH in reasons) {
            add(stringResource(R.string.passbook_refund_reason_amount))
        } else if (RefundMatchReason.AMOUNT_WITHIN_REMAINING in reasons) {
            add(stringResource(R.string.passbook_refund_reason_partial_amount))
        }
    }
