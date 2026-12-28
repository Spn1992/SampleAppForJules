package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import java.util.Locale
import java.util.UUID

object PassbookSplitBillTestTags {
    const val DETAIL_SPLIT_BILL_BUTTON = "passbook_detail_split_bill_button"
    const val DETAIL_SPLIT_SUMMARY = "passbook_detail_split_summary"
    const val SHEET = "passbook_split_bill_sheet"
    const val MODE_EQUAL = "passbook_split_mode_equal"
    const val MODE_EXACT = "passbook_split_mode_exact"
    const val MODE_PERCENTAGE = "passbook_split_mode_percentage"
    const val MODE_SHARES = "passbook_split_mode_shares"
    const val INCLUDE_SELF_CHECKBOX = "passbook_split_include_self_checkbox"
    const val SELF_ROW = "passbook_split_self_row"
    const val SELF_VALUE_INPUT = "passbook_split_self_value_input"
    const val YOUR_SHARE_SUMMARY = "passbook_split_your_share_summary"
    const val ADD_PERSON_BUTTON = "passbook_split_add_person_button"
    const val NOTE_INPUT = "passbook_split_note_input"
    const val VALIDATION_STATUS = "passbook_split_validation_status"
    const val SAVE_BUTTON = "passbook_split_save_button"
    const val CLEAR_BUTTON = "passbook_split_clear_button"
    const val CANCEL_BUTTON = "passbook_split_cancel_button"

    fun participantNameInput(index: Int): String = "passbook_split_participant_name_$index"

    fun participantValueInput(index: Int): String = "passbook_split_participant_value_$index"

    fun participantRemoveButton(index: Int): String = "passbook_split_participant_remove_$index"

    fun participantSettlementBadge(index: Int): String = "passbook_split_participant_settlement_$index"

    fun autocompleteChip(normalizedKey: String): String = "passbook_split_autocomplete_$normalizedKey"
}

private data class SplitParticipantDraft(
    val draftId: String,
    val existingIouId: String? = null,
    val name: String = "",
    val exactInput: String = "",
    val percentageInput: String = "",
    val sharesInput: String = "1",
    val settledPaise: Long = 0L,
    val hasSettlementLinks: Boolean = false,
)

@OptIn(ExperimentalMaterial3Api::class)
@Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod")
@Composable
internal fun PassbookSplitBillSheet(
    transaction: FinancialTransaction,
    existingLinkedIous: List<PassbookIouEntrySummary>,
    existingCounterpartyNames: List<String>,
    hideBalances: Boolean,
    onDismiss: () -> Unit,
    onSaveSplit: (
        splitMode: PassbookSplitMode,
        participants: List<PassbookSplitBatchParticipant>,
        note: String?,
        allowDeleteSettledIouIds: Set<String>,
    ) -> Unit,
    onClearSplit: (allowDeleteSettledIouIds: Set<String>) -> Unit,
) {
    FlagSecureScreenEffect(enabled = true)

    val currencyCode = PassbookIouCalculator.normalizeCurrencyCode(transaction.currencyCode)
    val currencyLabel = InrCurrencyFormatter.currencySymbolOrPrefix(currencyCode).trim()
    val totalAmountPaise = transaction.amountPaise.coerceAtLeast(1L)

    val initialState =
        remember(transaction.id, existingLinkedIous) {
            buildInitialSplitDraftState(
                transaction = transaction,
                existingLinkedIous = existingLinkedIous,
                currencyCode = currencyCode,
            )
        }

    var splitMode by remember(transaction.id, existingLinkedIous) {
        mutableStateOf(initialState.mode)
    }
    var includeSelf by remember(transaction.id, existingLinkedIous) {
        mutableStateOf(initialState.includeSelf)
    }
    var selfExactInput by remember(transaction.id, existingLinkedIous) {
        mutableStateOf(initialState.selfExactInput)
    }
    var selfPercentageInput by remember(transaction.id, existingLinkedIous) {
        mutableStateOf(initialState.selfPercentageInput)
    }
    var selfSharesInput by remember(transaction.id, existingLinkedIous) {
        mutableStateOf(initialState.selfSharesInput)
    }
    var participants by remember(transaction.id, existingLinkedIous) {
        mutableStateOf(initialState.participants)
    }
    var noteInput by remember(transaction.id, existingLinkedIous) {
        mutableStateOf(initialState.note)
    }
    var confirmedDeletedSettledIouIds by remember(transaction.id, existingLinkedIous) {
        mutableStateOf(emptySet<String>())
    }
    var pendingRemoveSettledParticipant by remember(transaction.id) {
        mutableStateOf<SplitParticipantDraft?>(null)
    }
    var showClearConfirm by remember(transaction.id) {
        mutableStateOf(false)
    }

    val calculationResult =
        remember(
            totalAmountPaise,
            splitMode,
            includeSelf,
            selfExactInput,
            selfPercentageInput,
            selfSharesInput,
            participants,
            currencyCode,
        ) {
            val inputs =
                buildList {
                    if (includeSelf) {
                        add(
                            PassbookSplitParticipantInput(
                                id = SELF_PARTICIPANT_ID,
                                isSelf = true,
                                name = "You",
                                exactAmountPaise =
                                    PassbookBudgetCalculator.parseNonNegativeRupeeInputToPaise(
                                        selfExactInput,
                                        currencyCode,
                                    ),
                                percentageBasisPoints =
                                    PassbookBillSplitCalculator.parsePercentageToBasisPoints(selfPercentageInput),
                                shareWeightUnits =
                                    PassbookBillSplitCalculator.parseShareWeightToUnits(selfSharesInput),
                            ),
                        )
                    }
                    participants.forEach { draft ->
                        add(
                            PassbookSplitParticipantInput(
                                id = draft.draftId,
                                isSelf = false,
                                name = draft.name,
                                existingIouId = draft.existingIouId,
                                exactAmountPaise =
                                    PassbookBudgetCalculator.parseRupeeInputToPaise(
                                        draft.exactInput,
                                        currencyCode,
                                    ),
                                percentageBasisPoints =
                                    PassbookBillSplitCalculator.parsePercentageToBasisPoints(draft.percentageInput),
                                shareWeightUnits =
                                    PassbookBillSplitCalculator.parseShareWeightToUnits(draft.sharesInput),
                            ),
                        )
                    }
                }
            PassbookBillSplitCalculator.calculate(
                totalAmountPaise = totalAmountPaise,
                mode = splitMode,
                participants = inputs,
            )
        }

    val allocationById =
        remember(calculationResult) {
            (calculationResult as? PassbookSplitCalculationResult.Valid)
                ?.allocations
                ?.associateBy { it.participantId }
                .orEmpty()
        }

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        testTag = PassbookSplitBillTestTags.SHEET,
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
                text = stringResource(R.string.passbook_split_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )

            val totalDisplay =
                passbookMaskedAmountDisplay(
                    paise = totalAmountPaise,
                    hideBalances = hideBalances,
                    currencyCode = currencyCode,
                )
            Text(
                text =
                    stringResource(
                        R.string.passbook_split_sheet_subtitle,
                        transaction.merchantDisplayName,
                        totalDisplay.visualText,
                    ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            SplitModeSelectorRow(
                selectedMode = splitMode,
                onSelectMode = { nextMode ->
                    if (nextMode != splitMode) {
                        val validAllocations = (calculationResult as? PassbookSplitCalculationResult.Valid)?.allocations
                        if (validAllocations != null) {
                            val byId = validAllocations.associateBy { it.participantId }
                            if (nextMode == PassbookSplitMode.EXACT) {
                                byId[SELF_PARTICIPANT_ID]?.let {
                                    selfExactInput =
                                        PassbookBudgetCalculator.formatNonNegativePaiseForInput(
                                            it.amountPaise,
                                            currencyCode,
                                        )
                                }
                                participants =
                                    participants.map { draft ->
                                        val amount = byId[draft.draftId]?.amountPaise ?: return@map draft
                                        draft.copy(
                                            exactInput =
                                                PassbookBudgetCalculator.formatPaiseForInput(amount, currencyCode),
                                        )
                                    }
                            } else if (nextMode == PassbookSplitMode.PERCENTAGE) {
                                val bpsList =
                                    PassbookBillSplitCalculator.derivePercentagesBasisPoints(
                                        totalAmountPaise = totalAmountPaise,
                                        amountsPaise = validAllocations.map { it.amountPaise },
                                    )
                                val bpsById =
                                    validAllocations
                                        .mapIndexed { idx, alloc ->
                                            alloc.participantId to bpsList[idx]
                                        }.toMap()
                                bpsById[SELF_PARTICIPANT_ID]?.let {
                                    selfPercentageInput =
                                        PassbookBillSplitCalculator.formatBasisPointsAsPercentage(it)
                                }
                                participants =
                                    participants.map { draft ->
                                        val bps = bpsById[draft.draftId] ?: return@map draft
                                        draft.copy(
                                            percentageInput =
                                                PassbookBillSplitCalculator.formatBasisPointsAsPercentage(bps),
                                        )
                                    }
                            }
                        }
                        splitMode = nextMode
                    }
                },
            )

            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Checkbox(
                    checked = includeSelf,
                    onCheckedChange = { includeSelf = it },
                    modifier = Modifier.testTag(PassbookSplitBillTestTags.INCLUDE_SELF_CHECKBOX),
                )
                Text(
                    text = stringResource(R.string.passbook_split_include_self_label),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }

            if (includeSelf) {
                SelfParticipantCard(
                    splitMode = splitMode,
                    currencyLabel = currencyLabel,
                    currencyCode = currencyCode,
                    hideBalances = hideBalances,
                    exactInput = selfExactInput,
                    percentageInput = selfPercentageInput,
                    sharesInput = selfSharesInput,
                    computedAmountPaise = allocationById[SELF_PARTICIPANT_ID]?.amountPaise,
                    onExactChange = { selfExactInput = it },
                    onPercentageChange = { selfPercentageInput = it },
                    onSharesChange = { selfSharesInput = it },
                )
            }

            val usedNormalizedNames =
                remember(participants) {
                    participants
                        .map { PassbookIouCalculator.normalizeCounterpartyKey(it.name) }
                        .filter { it.isNotEmpty() }
                        .toSet()
                }

            participants.forEachIndexed { index, draft ->
                FriendParticipantCard(
                    index = index,
                    draft = draft,
                    splitMode = splitMode,
                    currencyLabel = currencyLabel,
                    currencyCode = currencyCode,
                    hideBalances = hideBalances,
                    computedAmountPaise = allocationById[draft.draftId]?.amountPaise,
                    existingCounterpartyNames = existingCounterpartyNames,
                    usedNormalizedNames = usedNormalizedNames,
                    canRemove = participants.size > 1,
                    onNameChange = { updatedName ->
                        participants =
                            participants.map { item ->
                                if (item.draftId == draft.draftId) item.copy(name = updatedName) else item
                            }
                    },
                    onExactChange = { updated ->
                        participants =
                            participants.map { item ->
                                if (item.draftId == draft.draftId) item.copy(exactInput = updated) else item
                            }
                    },
                    onPercentageChange = { updated ->
                        participants =
                            participants.map { item ->
                                if (item.draftId == draft.draftId) item.copy(percentageInput = updated) else item
                            }
                    },
                    onSharesChange = { updated ->
                        participants =
                            participants.map { item ->
                                if (item.draftId == draft.draftId) item.copy(sharesInput = updated) else item
                            }
                    },
                    onRequestRemove = {
                        if (draft.hasSettlementLinks && draft.existingIouId != null) {
                            pendingRemoveSettledParticipant = draft
                        } else {
                            participants = participants.filterNot { it.draftId == draft.draftId }
                        }
                    },
                )
            }

            PrivateSmsOutlinedButton(
                onClick = {
                    participants =
                        participants +
                        SplitParticipantDraft(
                            draftId = "draft_${UUID.randomUUID()}",
                            sharesInput = "1",
                        )
                },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(PassbookSplitBillTestTags.ADD_PERSON_BUTTON),
            ) {
                Icon(imageVector = Icons.Outlined.Add, contentDescription = null)
                Text(text = stringResource(R.string.passbook_split_add_person_cta))
            }

            PrivateSmsLabeledTextField(
                value = noteInput,
                onValueChange = { noteInput = it.take(PassbookIouCalculator.MAX_IOU_NOTE_LENGTH) },
                label = stringResource(R.string.passbook_split_note_label),
                placeholder = stringResource(R.string.passbook_split_note_placeholder),
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag(PassbookSplitBillTestTags.NOTE_INPUT),
            )

            SplitValidationAndSelfShareBanner(
                calculationResult = calculationResult,
                currencyCode = currencyCode,
                hideBalances = hideBalances,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (existingLinkedIous.isNotEmpty()) {
                    TextButton(
                        onClick = { showClearConfirm = true },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(PassbookSplitBillTestTags.CLEAR_BUTTON),
                    ) {
                        Text(
                            text = stringResource(R.string.passbook_split_clear_cta),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                TextButton(
                    onClick = onDismiss,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookSplitBillTestTags.CANCEL_BUTTON),
                ) {
                    Text(text = stringResource(R.string.passbook_split_cancel_cta))
                }
                Button(
                    onClick = {
                        val valid = calculationResult as? PassbookSplitCalculationResult.Valid ?: return@Button
                        val batchParticipants =
                            valid.counterpartyAllocations.map { alloc ->
                                PassbookSplitBatchParticipant(
                                    existingIouId = alloc.existingIouId,
                                    counterpartyName = alloc.counterpartyName,
                                    amountPaise = alloc.amountPaise,
                                )
                            }
                        onSaveSplit(
                            splitMode,
                            batchParticipants,
                            noteInput.trim().takeIf { it.isNotEmpty() },
                            confirmedDeletedSettledIouIds,
                        )
                    },
                    enabled = calculationResult is PassbookSplitCalculationResult.Valid,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookSplitBillTestTags.SAVE_BUTTON),
                ) {
                    Text(text = stringResource(R.string.passbook_split_save_cta))
                }
            }
        }
    }

    pendingRemoveSettledParticipant?.let { target ->
        val settledDisplay =
            passbookMaskedAmountDisplay(
                paise = target.settledPaise,
                hideBalances = hideBalances,
                currencyCode = currencyCode,
            )
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.passbook_split_remove_settled_title),
            impactSummary =
                stringResource(
                    R.string.passbook_split_remove_settled_message,
                    target.name.ifBlank { "Participant" },
                    settledDisplay.visualText,
                ),
            confirmLabel = stringResource(R.string.passbook_iou_delete_cta),
            cancelLabel = stringResource(R.string.passbook_split_cancel_cta),
            onDismiss = { pendingRemoveSettledParticipant = null },
            onConfirm = {
                target.existingIouId?.let { id ->
                    confirmedDeletedSettledIouIds = confirmedDeletedSettledIouIds + id
                }
                participants = participants.filterNot { it.draftId == target.draftId }
                pendingRemoveSettledParticipant = null
            },
        )
    }

    if (showClearConfirm) {
        val settledEntries = existingLinkedIous.filter { it.settlements.isNotEmpty() }
        val message =
            if (settledEntries.isNotEmpty()) {
                stringResource(
                    R.string.passbook_split_clear_settled_confirm_message,
                    settledEntries.joinToString(", ") { it.entry.counterpartyName },
                )
            } else {
                stringResource(R.string.passbook_split_clear_confirm_message)
            }
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.passbook_split_clear_confirm_title),
            impactSummary = message,
            confirmLabel = stringResource(R.string.passbook_split_clear_cta),
            cancelLabel = stringResource(R.string.passbook_split_cancel_cta),
            onDismiss = { showClearConfirm = false },
            onConfirm = {
                showClearConfirm = false
                onClearSplit(settledEntries.map { it.entry.iouId }.toSet())
            },
        )
    }
}

@Composable
private fun SplitModeSelectorRow(
    selectedMode: PassbookSplitMode,
    onSelectMode: (PassbookSplitMode) -> Unit,
) {
    PrivateSmsSingleSelectChipGroup(
        layout = SingleSelectChipLayout.FlowWrap,
        horizontalSpacing = 8.dp,
        verticalSpacing = 4.dp,
    ) {
        RadioChip(
            selected = selectedMode == PassbookSplitMode.EQUAL,
            onClick = { onSelectMode(PassbookSplitMode.EQUAL) },
            label = { Text(stringResource(R.string.passbook_split_mode_equal)) },
            modifier = Modifier.testTag(PassbookSplitBillTestTags.MODE_EQUAL),
        )
        RadioChip(
            selected = selectedMode == PassbookSplitMode.EXACT,
            onClick = { onSelectMode(PassbookSplitMode.EXACT) },
            label = { Text(stringResource(R.string.passbook_split_mode_exact)) },
            modifier = Modifier.testTag(PassbookSplitBillTestTags.MODE_EXACT),
        )
        RadioChip(
            selected = selectedMode == PassbookSplitMode.PERCENTAGE,
            onClick = { onSelectMode(PassbookSplitMode.PERCENTAGE) },
            label = { Text(stringResource(R.string.passbook_split_mode_percentage)) },
            modifier = Modifier.testTag(PassbookSplitBillTestTags.MODE_PERCENTAGE),
        )
        RadioChip(
            selected = selectedMode == PassbookSplitMode.SHARES,
            onClick = { onSelectMode(PassbookSplitMode.SHARES) },
            label = { Text(stringResource(R.string.passbook_split_mode_shares)) },
            modifier = Modifier.testTag(PassbookSplitBillTestTags.MODE_SHARES),
        )
    }
}

@Suppress("LongParameterList")
@Composable
private fun SelfParticipantCard(
    splitMode: PassbookSplitMode,
    currencyLabel: String,
    currencyCode: String,
    hideBalances: Boolean,
    exactInput: String,
    percentageInput: String,
    sharesInput: String,
    computedAmountPaise: Long?,
    onExactChange: (String) -> Unit,
    onPercentageChange: (String) -> Unit,
    onSharesChange: (String) -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().testTag(PassbookSplitBillTestTags.SELF_ROW),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.passbook_split_self_name),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                if (computedAmountPaise != null) {
                    val shareDisplay =
                        passbookMaskedAmountDisplay(
                            paise = computedAmountPaise,
                            hideBalances = hideBalances,
                            currencyCode = currencyCode,
                        )
                    Text(
                        text = shareDisplay.visualText,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            SplitModeValueInput(
                splitMode = splitMode,
                currencyLabel = currencyLabel,
                exactInput = exactInput,
                percentageInput = percentageInput,
                sharesInput = sharesInput,
                onExactChange = onExactChange,
                onPercentageChange = onPercentageChange,
                onSharesChange = onSharesChange,
                testTag = PassbookSplitBillTestTags.SELF_VALUE_INPUT,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Suppress("LongMethod", "LongParameterList")
@Composable
private fun FriendParticipantCard(
    index: Int,
    draft: SplitParticipantDraft,
    splitMode: PassbookSplitMode,
    currencyLabel: String,
    currencyCode: String,
    hideBalances: Boolean,
    computedAmountPaise: Long?,
    existingCounterpartyNames: List<String>,
    usedNormalizedNames: Set<String>,
    canRemove: Boolean,
    onNameChange: (String) -> Unit,
    onExactChange: (String) -> Unit,
    onPercentageChange: (String) -> Unit,
    onSharesChange: (String) -> Unit,
    onRequestRemove: () -> Unit,
) {
    val normalizedTyped = PassbookIouCalculator.normalizeCounterpartyKey(draft.name)
    val autocompleteSuggestions =
        remember(draft.name, existingCounterpartyNames, usedNormalizedNames) {
            if (normalizedTyped.isEmpty()) {
                existingCounterpartyNames
                    .filter { candidate ->
                        PassbookIouCalculator.normalizeCounterpartyKey(candidate) !in usedNormalizedNames
                    }.take(MAX_AUTOCOMPLETE_SUGGESTIONS)
            } else {
                existingCounterpartyNames
                    .filter { candidate ->
                        val key = PassbookIouCalculator.normalizeCounterpartyKey(candidate)
                        key != normalizedTyped &&
                            key !in usedNormalizedNames &&
                            key.contains(normalizedTyped)
                    }.take(MAX_AUTOCOMPLETE_SUGGESTIONS)
            }
        }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PrivateSmsLabeledTextField(
                    value = draft.name,
                    onValueChange = { onNameChange(it.take(PassbookIouCalculator.MAX_COUNTERPARTY_NAME_LENGTH)) },
                    label = stringResource(R.string.passbook_split_participant_name_label, index + 1),
                    placeholder = stringResource(R.string.passbook_split_participant_name_placeholder),
                    singleLine = true,
                    modifier =
                        Modifier
                            .weight(1f)
                            .testTag(PassbookSplitBillTestTags.participantNameInput(index)),
                )
                if (canRemove) {
                    IconButton(
                        onClick = onRequestRemove,
                        modifier =
                            Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag(PassbookSplitBillTestTags.participantRemoveButton(index)),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription =
                                stringResource(
                                    R.string.passbook_split_remove_person_cd,
                                    draft.name.ifBlank { "Person ${index + 1}" },
                                ),
                        )
                    }
                }
            }

            if (autocompleteSuggestions.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    autocompleteSuggestions.forEach { suggestion ->
                        val suggestionKey = PassbookIouCalculator.normalizeCounterpartyKey(suggestion)
                        SuggestionChip(
                            onClick = { onNameChange(suggestion) },
                            label = { Text(text = suggestion) },
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag(PassbookSplitBillTestTags.autocompleteChip(suggestionKey)),
                        )
                    }
                }
            }

            SplitModeValueInput(
                splitMode = splitMode,
                currencyLabel = currencyLabel,
                exactInput = draft.exactInput,
                percentageInput = draft.percentageInput,
                sharesInput = draft.sharesInput,
                onExactChange = onExactChange,
                onPercentageChange = onPercentageChange,
                onSharesChange = onSharesChange,
                testTag = PassbookSplitBillTestTags.participantValueInput(index),
            )

            if (computedAmountPaise != null) {
                val shareDisplay =
                    passbookMaskedAmountDisplay(
                        paise = computedAmountPaise,
                        hideBalances = hideBalances,
                        currencyCode = currencyCode,
                    )
                Text(
                    text = stringResource(R.string.passbook_split_computed_share, shareDisplay.visualText),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            if (draft.hasSettlementLinks) {
                val settledDisplay =
                    passbookMaskedAmountDisplay(
                        paise = draft.settledPaise,
                        hideBalances = hideBalances,
                        currencyCode = currencyCode,
                    )
                val remainingPaise = ((computedAmountPaise ?: 0L) - draft.settledPaise).coerceAtLeast(0L)
                val settlementText =
                    if (computedAmountPaise != null && remainingPaise == 0L) {
                        stringResource(R.string.passbook_split_settled_full, settledDisplay.visualText)
                    } else {
                        val remainingDisplay =
                            passbookMaskedAmountDisplay(
                                paise = remainingPaise,
                                hideBalances = hideBalances,
                                currencyCode = currencyCode,
                            )
                        stringResource(
                            R.string.passbook_split_settled_partial,
                            settledDisplay.visualText,
                            remainingDisplay.visualText,
                        )
                    }
                Text(
                    text = settlementText,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.testTag(PassbookSplitBillTestTags.participantSettlementBadge(index)),
                )
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun SplitModeValueInput(
    splitMode: PassbookSplitMode,
    currencyLabel: String,
    exactInput: String,
    percentageInput: String,
    sharesInput: String,
    onExactChange: (String) -> Unit,
    onPercentageChange: (String) -> Unit,
    onSharesChange: (String) -> Unit,
    testTag: String,
) {
    when (splitMode) {
        PassbookSplitMode.EQUAL -> Unit
        PassbookSplitMode.EXACT -> {
            PrivateSmsLabeledTextField(
                value = exactInput,
                onValueChange = onExactChange,
                label = stringResource(R.string.passbook_split_exact_amount_label, currencyLabel),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth().testTag(testTag),
            )
        }
        PassbookSplitMode.PERCENTAGE -> {
            PrivateSmsLabeledTextField(
                value = percentageInput,
                onValueChange = onPercentageChange,
                label = stringResource(R.string.passbook_split_percentage_label),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth().testTag(testTag),
            )
        }
        PassbookSplitMode.SHARES -> {
            PrivateSmsLabeledTextField(
                value = sharesInput,
                onValueChange = onSharesChange,
                label = stringResource(R.string.passbook_split_shares_label),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth().testTag(testTag),
            )
        }
    }
}

@Composable
private fun SplitValidationAndSelfShareBanner(
    calculationResult: PassbookSplitCalculationResult,
    currencyCode: String,
    hideBalances: Boolean,
) {
    when (calculationResult) {
        is PassbookSplitCalculationResult.Valid -> {
            val selfDisplay =
                passbookMaskedAmountDisplay(
                    paise = calculationResult.selfSharePaise,
                    hideBalances = hideBalances,
                    currencyCode = currencyCode,
                )
            val selfShareText =
                if (calculationResult.selfSharePaise == 0L) {
                    stringResource(R.string.passbook_split_sheet_your_share_zero, selfDisplay.visualText)
                } else {
                    stringResource(R.string.passbook_split_sheet_your_share, selfDisplay.visualText)
                }
            Column(
                modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = selfShareText,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.testTag(PassbookSplitBillTestTags.YOUR_SHARE_SUMMARY),
                )
                AccessibleInlineStatusText(
                    text = stringResource(R.string.passbook_split_status_balanced),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag(PassbookSplitBillTestTags.VALIDATION_STATUS),
                )
            }
        }
        is PassbookSplitCalculationResult.Invalid -> {
            val errorText = formatValidationError(calculationResult, currencyCode)
            AccessibleInlineStatusText(
                text = errorText,
                color = MaterialTheme.colorScheme.error,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(PassbookSplitBillTestTags.VALIDATION_STATUS),
            )
        }
    }
}

@Composable
private fun formatValidationError(
    invalid: PassbookSplitCalculationResult.Invalid,
    currencyCode: String,
): String =
    when (invalid.error) {
        PassbookSplitValidationError.INVALID_TOTAL_AMOUNT,
        PassbookSplitValidationError.NO_COUNTERPARTIES,
        -> stringResource(R.string.passbook_split_error_no_counterparties)
        PassbookSplitValidationError.EMPTY_COUNTERPARTY_NAME ->
            stringResource(R.string.passbook_split_error_empty_name)
        PassbookSplitValidationError.DUPLICATE_COUNTERPARTY ->
            stringResource(R.string.passbook_split_error_duplicate_name)
        PassbookSplitValidationError.INVALID_EXACT_AMOUNT ->
            stringResource(R.string.passbook_split_error_invalid_exact)
        PassbookSplitValidationError.EXACT_SUM_MISMATCH -> {
            val delta = kotlin.math.abs(invalid.differencePaise)
            val formatted = InrCurrencyFormatter.formatAmount(delta, currencyCode)
            if (invalid.differencePaise < 0L) {
                stringResource(R.string.passbook_split_error_exact_under, formatted)
            } else {
                stringResource(R.string.passbook_split_error_exact_over, formatted)
            }
        }
        PassbookSplitValidationError.INVALID_PERCENTAGE ->
            stringResource(R.string.passbook_split_error_invalid_percentage)
        PassbookSplitValidationError.PERCENTAGE_SUM_MISMATCH -> {
            val deltaBps = kotlin.math.abs(invalid.differenceBasisPoints)
            val formatted = PassbookBillSplitCalculator.formatBasisPointsAsPercentage(deltaBps)
            if (invalid.differenceBasisPoints < 0L) {
                stringResource(R.string.passbook_split_error_percentage_under, formatted)
            } else {
                stringResource(R.string.passbook_split_error_percentage_over, formatted)
            }
        }
        PassbookSplitValidationError.INVALID_SHARES ->
            stringResource(R.string.passbook_split_error_invalid_shares)
        PassbookSplitValidationError.NON_POSITIVE_COUNTERPARTY_SHARE ->
            stringResource(R.string.passbook_split_error_non_positive_share)
    }

@Composable
internal fun splitModeLabel(mode: PassbookSplitMode?): String =
    when (mode) {
        PassbookSplitMode.EQUAL -> stringResource(R.string.passbook_split_mode_equal)
        PassbookSplitMode.EXACT -> stringResource(R.string.passbook_split_mode_exact)
        PassbookSplitMode.PERCENTAGE -> stringResource(R.string.passbook_split_mode_percentage)
        PassbookSplitMode.SHARES -> stringResource(R.string.passbook_split_mode_shares)
        null -> stringResource(R.string.passbook_split_mode_exact)
    }

private data class InitialSplitDraftState(
    val mode: PassbookSplitMode,
    val includeSelf: Boolean,
    val selfExactInput: String,
    val selfPercentageInput: String,
    val selfSharesInput: String,
    val participants: List<SplitParticipantDraft>,
    val note: String,
)

private fun buildInitialSplitDraftState(
    transaction: FinancialTransaction,
    existingLinkedIous: List<PassbookIouEntrySummary>,
    currencyCode: String,
): InitialSplitDraftState {
    val totalPaise = transaction.amountPaise.coerceAtLeast(1L)
    if (existingLinkedIous.isEmpty()) {
        return InitialSplitDraftState(
            mode = PassbookSplitMode.EQUAL,
            includeSelf = true,
            selfExactInput = "",
            selfPercentageInput = "50",
            selfSharesInput = "1",
            participants =
                listOf(
                    SplitParticipantDraft(
                        draftId = "draft_${UUID.randomUUID()}",
                        percentageInput = "50",
                        sharesInput = "1",
                    ),
                ),
            note = "",
        )
    }
    return buildExistingSplitDraftState(
        totalPaise = totalPaise,
        existingLinkedIous = existingLinkedIous,
        currencyCode = currencyCode,
    )
}

private fun buildExistingSplitDraftState(
    totalPaise: Long,
    existingLinkedIous: List<PassbookIouEntrySummary>,
    currencyCode: String,
): InitialSplitDraftState {
    val sortedExisting =
        existingLinkedIous.sortedWith(
            compareBy<PassbookIouEntrySummary> { it.entry.createdAtEpochMillis }
                .thenBy { it.entry.counterpartyName.lowercase(Locale.ROOT) }
                .thenBy { it.entry.iouId },
        )
    val savedMode =
        sortedExisting.firstNotNullOfOrNull { it.entry.splitMode }
            ?: PassbookSplitMode.EXACT
    val friendsTotalPaise = sortedExisting.sumOf { it.principalPaise }
    val selfSharePaise = (totalPaise - friendsTotalPaise).coerceAtLeast(0L)
    val includeSelf = selfSharePaise > 0L

    val allAmounts =
        buildList {
            if (includeSelf) add(selfSharePaise)
            sortedExisting.forEach { add(it.principalPaise) }
        }
    val derivedBps =
        PassbookBillSplitCalculator.derivePercentagesBasisPoints(
            totalAmountPaise = totalPaise,
            amountsPaise = allAmounts,
        )
    val derivedShares =
        PassbookBillSplitCalculator.deriveShareWeightsUnits(amountsPaise = allAmounts)

    val selfOffset = if (includeSelf) 1 else 0
    val selfBps = if (includeSelf) derivedBps.firstOrNull() ?: 0L else 0L
    val selfShareUnits =
        if (includeSelf) {
            derivedShares.firstOrNull() ?: PassbookBillSplitCalculator.SHARE_WEIGHT_SCALE
        } else {
            PassbookBillSplitCalculator.SHARE_WEIGHT_SCALE
        }

    val participantDrafts =
        sortedExisting.mapIndexed { idx, summary ->
            val bps = derivedBps.getOrElse(idx + selfOffset) { 0L }
            val shareUnits = derivedShares.getOrElse(idx + selfOffset) { PassbookBillSplitCalculator.SHARE_WEIGHT_SCALE }
            SplitParticipantDraft(
                draftId = summary.entry.iouId,
                existingIouId = summary.entry.iouId,
                name = summary.entry.counterpartyName,
                exactInput = PassbookBudgetCalculator.formatPaiseForInput(summary.principalPaise, currencyCode),
                percentageInput = PassbookBillSplitCalculator.formatBasisPointsAsPercentage(bps),
                sharesInput = PassbookBillSplitCalculator.formatShareUnits(shareUnits),
                settledPaise = summary.settledPaise,
                hasSettlementLinks = summary.settlements.isNotEmpty(),
            )
        }

    return InitialSplitDraftState(
        mode = savedMode,
        includeSelf = includeSelf,
        selfExactInput = PassbookBudgetCalculator.formatNonNegativePaiseForInput(selfSharePaise, currencyCode),
        selfPercentageInput = PassbookBillSplitCalculator.formatBasisPointsAsPercentage(selfBps),
        selfSharesInput = PassbookBillSplitCalculator.formatShareUnits(selfShareUnits),
        participants = participantDrafts,
        note = sortedExisting.firstNotNullOfOrNull { it.entry.note }.orEmpty(),
    )
}

private const val SELF_PARTICIPANT_ID = "__self__"
private const val MAX_AUTOCOMPLETE_SUGGESTIONS = 5
