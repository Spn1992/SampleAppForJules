package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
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
    const val PERSISTENCE_ERROR = "passbook_split_persistence_error"
    const val SAVE_BUTTON = "passbook_split_save_button"
    const val SHARE_SPLIT_BUTTON = "passbook_split_share_button"
    const val CLEAR_BUTTON = "passbook_split_clear_button"
    const val CANCEL_BUTTON = "passbook_split_cancel_button"
    const val UNSAVED_CHANGES_DIALOG = "passbook_split_unsaved_changes_dialog"
    const val UNSAVED_KEEP_EDITING_BUTTON = "passbook_split_unsaved_keep_editing_button"
    const val UNSAVED_DISCARD_BUTTON = "passbook_split_unsaved_discard_button"
    const val UNSAVED_SAVE_BUTTON = "passbook_split_unsaved_save_button"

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
    ) -> PassbookSplitBatchSaveResult,
    onClearSplit: (allowDeleteSettledIouIds: Set<String>) -> PassbookSplitBatchSaveResult,
    onShareSplitSummary: ((String) -> Unit)? = null,
) {
    FlagSecureScreenEffect(enabled = true)

    val currencyCode = PassbookIouCalculator.normalizeCurrencyCode(transaction.currencyCode)
    val currencyLabel = InrCurrencyFormatter.currencySymbolOrPrefix(currencyCode).trim()
    val totalAmountPaise = transaction.amountPaise.coerceAtLeast(1L)

    val initialState =
        remember(transaction.id, existingLinkedIous) {
            InitialSplitDraftState.from(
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
    var showUnsavedChangesDialog by remember(transaction.id) {
        mutableStateOf(false)
    }
    var persistenceError by remember(transaction.id, existingLinkedIous) {
        mutableStateOf<SplitPersistenceError?>(null)
    }

    val hasUnsavedChanges =
        splitMode != initialState.mode ||
            includeSelf != initialState.includeSelf ||
            selfExactInput != initialState.selfExactInput ||
            selfPercentageInput != initialState.selfPercentageInput ||
            selfSharesInput != initialState.selfSharesInput ||
            participants != initialState.participants ||
            noteInput != initialState.note ||
            confirmedDeletedSettledIouIds.isNotEmpty()

    val requestDismiss: () -> Unit = {
        if (hasUnsavedChanges) {
            showUnsavedChangesDialog = true
        } else {
            onDismiss()
        }
    }

    val participantInputs =
        remember(
            includeSelf,
            selfExactInput,
            selfPercentageInput,
            selfSharesInput,
            participants,
            currencyCode,
        ) {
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
        }

    val calculationResult =
        remember(totalAmountPaise, splitMode, participantInputs) {
            PassbookBillSplitCalculator.calculate(
                totalAmountPaise = totalAmountPaise,
                mode = splitMode,
                participants = participantInputs,
            )
        }

    val allocationById =
        remember(calculationResult) {
            (calculationResult as? PassbookSplitCalculationResult.Valid)
                ?.allocations
                ?.associateBy { it.participantId }
                .orEmpty()
        }

    val invalidResult = calculationResult as? PassbookSplitCalculationResult.Invalid
    val formattedValidationError =
        invalidResult?.let { formatValidationError(it, currencyCode, hideBalances) }

    val attemptSaveSplit: () -> Unit = {
        val valid = calculationResult as? PassbookSplitCalculationResult.Valid
        if (valid != null) {
            val batchParticipants =
                valid.counterpartyAllocations.map { alloc ->
                    PassbookSplitBatchParticipant(
                        existingIouId = alloc.existingIouId,
                        counterpartyName = alloc.counterpartyName,
                        amountPaise = alloc.amountPaise,
                    )
                }
            val result =
                onSaveSplit(
                    splitMode,
                    batchParticipants,
                    noteInput.trim().takeIf { it.isNotEmpty() },
                    confirmedDeletedSettledIouIds,
                )
            persistenceError =
                if (result is PassbookSplitBatchSaveResult.Saved) {
                    null
                } else {
                    SplitPersistenceError(action = SplitPersistenceAction.SAVE, result = result)
                }
        }
    }

    MySmsModalBottomSheet(
        onDismissRequest = requestDismiss,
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
            PassbookMaskedText(
                visualText =
                    stringResource(
                        R.string.passbook_split_sheet_subtitle,
                        transaction.merchantDisplayName,
                        totalDisplay.visualText,
                    ),
                spokenText =
                    stringResource(
                        R.string.passbook_split_sheet_subtitle,
                        transaction.merchantDisplayName,
                        totalDisplay.spokenText,
                    ),
                isMasked = hideBalances,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            SplitModeSelectorRow(
                selectedMode = splitMode,
                onSelectMode = { nextMode ->
                    if (nextMode != splitMode) {
                        val seedAmounts =
                            PassbookBillSplitCalculator.calculateAmountsIgnoringNames(
                                totalAmountPaise = totalAmountPaise,
                                mode = splitMode,
                                participants = participantInputs,
                            )
                        if (seedAmounts != null && seedAmounts.size == participantInputs.size) {
                            val byId =
                                participantInputs
                                    .mapIndexed { idx, input -> input.id to seedAmounts[idx] }
                                    .toMap()
                            when (nextMode) {
                                PassbookSplitMode.EQUAL -> Unit
                                PassbookSplitMode.EXACT -> {
                                    byId[SELF_PARTICIPANT_ID]?.let {
                                        selfExactInput =
                                            PassbookBudgetCalculator.formatNonNegativePaiseForInput(
                                                it,
                                                currencyCode,
                                            )
                                    }
                                    participants =
                                        participants.map { draft ->
                                            val amount = byId[draft.draftId] ?: return@map draft
                                            draft.copy(
                                                exactInput =
                                                    PassbookBudgetCalculator.formatPaiseForInput(amount, currencyCode),
                                            )
                                        }
                                }
                                PassbookSplitMode.PERCENTAGE -> {
                                    val bpsList =
                                        PassbookBillSplitCalculator.derivePercentagesBasisPoints(
                                            totalAmountPaise = totalAmountPaise,
                                            amountsPaise = seedAmounts,
                                        )
                                    val bpsById =
                                        participantInputs
                                            .mapIndexed { idx, input -> input.id to bpsList[idx] }
                                            .toMap()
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
                                PassbookSplitMode.SHARES -> {
                                    val shareUnitsList =
                                        PassbookBillSplitCalculator.deriveShareWeightsUnits(
                                            amountsPaise = seedAmounts,
                                        )
                                    val sharesById =
                                        participantInputs
                                            .mapIndexed { idx, input -> input.id to shareUnitsList[idx] }
                                            .toMap()
                                    sharesById[SELF_PARTICIPANT_ID]?.let {
                                        selfSharesInput =
                                            PassbookBillSplitCalculator.formatShareUnits(it)
                                    }
                                    participants =
                                        participants.map { draft ->
                                            val shareUnits = sharesById[draft.draftId] ?: return@map draft
                                            draft.copy(
                                                sharesInput =
                                                    PassbookBillSplitCalculator.formatShareUnits(shareUnits),
                                            )
                                        }
                                }
                            }
                        }
                        persistenceError = null
                        splitMode = nextMode
                    }
                },
            )

            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(
                            value = includeSelf,
                            onValueChange = {
                                persistenceError = null
                                includeSelf = it
                            },
                            role = Role.Checkbox,
                        ).testTag(PassbookSplitBillTestTags.INCLUDE_SELF_CHECKBOX),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Checkbox(
                    checked = includeSelf,
                    onCheckedChange = null,
                )
                Text(
                    text = stringResource(R.string.passbook_split_include_self_label),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }

            if (includeSelf) {
                val selfValueError =
                    SplitBillFieldErrors.valueInputError(
                        isSelf = true,
                        splitMode = splitMode,
                        currencyCode = currencyCode,
                        exactInput = selfExactInput,
                        percentageInput = selfPercentageInput,
                        sharesInput = selfSharesInput,
                        invalid = invalidResult,
                        formattedError = formattedValidationError,
                    )
                SelfParticipantCard(
                    splitMode = splitMode,
                    currencyLabel = currencyLabel,
                    currencyCode = currencyCode,
                    hideBalances = hideBalances,
                    exactInput = selfExactInput,
                    percentageInput = selfPercentageInput,
                    sharesInput = selfSharesInput,
                    computedAmountPaise = allocationById[SELF_PARTICIPANT_ID]?.amountPaise,
                    valueError = selfValueError,
                    onExactChange = {
                        persistenceError = null
                        selfExactInput = it
                    },
                    onPercentageChange = {
                        persistenceError = null
                        selfPercentageInput = it
                    },
                    onSharesChange = {
                        persistenceError = null
                        selfSharesInput = it
                    },
                )
            }

            val usedNormalizedNames =
                remember(participants) {
                    participants
                        .map { PassbookIouCalculator.normalizeCounterpartyKey(it.name) }
                        .filter { it.isNotEmpty() }
                        .toSet()
                }
            val duplicateNormalizedNames =
                remember(participants) {
                    SplitBillFieldErrors.duplicateNormalizedNames(participants)
                }

            participants.forEachIndexed { index, draft ->
                val nameError =
                    SplitBillFieldErrors.participantNameError(
                        draft = draft,
                        invalid = invalidResult,
                        duplicateKeys = duplicateNormalizedNames,
                        formattedError = formattedValidationError,
                    )
                val valueError =
                    SplitBillFieldErrors.valueInputError(
                        isSelf = false,
                        splitMode = splitMode,
                        currencyCode = currencyCode,
                        exactInput = draft.exactInput,
                        percentageInput = draft.percentageInput,
                        sharesInput = draft.sharesInput,
                        invalid = invalidResult,
                        formattedError = formattedValidationError,
                    )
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
                    nameError = nameError,
                    valueError = valueError,
                    onNameChange = { updatedName ->
                        persistenceError = null
                        participants =
                            participants.map { item ->
                                if (item.draftId == draft.draftId) item.copy(name = updatedName) else item
                            }
                    },
                    onExactChange = { updated ->
                        persistenceError = null
                        participants =
                            participants.map { item ->
                                if (item.draftId == draft.draftId) item.copy(exactInput = updated) else item
                            }
                    },
                    onPercentageChange = { updated ->
                        persistenceError = null
                        participants =
                            participants.map { item ->
                                if (item.draftId == draft.draftId) item.copy(percentageInput = updated) else item
                            }
                    },
                    onSharesChange = { updated ->
                        persistenceError = null
                        participants =
                            participants.map { item ->
                                if (item.draftId == draft.draftId) item.copy(sharesInput = updated) else item
                            }
                    },
                    onRequestRemove = {
                        persistenceError = null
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
                    persistenceError = null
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
                onValueChange = {
                    persistenceError = null
                    noteInput = it.take(PassbookIouCalculator.MAX_IOU_NOTE_LENGTH)
                },
                label = stringResource(R.string.passbook_split_note_label),
                placeholder = stringResource(R.string.passbook_split_note_placeholder),
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag(PassbookSplitBillTestTags.NOTE_INPUT),
            )

            SplitValidationAndSelfShareBanner(
                calculationResult = calculationResult,
                formattedValidationError = formattedValidationError,
                currencyCode = currencyCode,
                hideBalances = hideBalances,
            )

            persistenceError?.let { errorState ->
                AccessibleInlineStatusText(
                    text = errorState.formatMessage(),
                    color = MaterialTheme.colorScheme.error,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(PassbookSplitBillTestTags.PERSISTENCE_ERROR),
                )
            }

            if (onShareSplitSummary != null && !hideBalances && calculationResult is PassbookSplitCalculationResult.Valid) {
                PrivateSmsOutlinedButton(
                    onClick = {
                        if (!hideBalances) {
                            val summaryItems =
                                calculationResult.counterpartyAllocations.map { alloc ->
                                    PassbookSplitSummaryItem(
                                        counterpartyName = alloc.counterpartyName,
                                        amountPaise = alloc.amountPaise,
                                    )
                                }
                            val selfSharePaise =
                                (totalAmountPaise - summaryItems.sumOf { it.amountPaise }).coerceAtLeast(0L)
                            val shareText =
                                PassbookIouTextFormatter.formatBillSplitDraftSummaryText(
                                    merchantName = transaction.merchantDisplayName,
                                    totalAmountPaise = totalAmountPaise,
                                    currencyCode = currencyCode,
                                    items = summaryItems,
                                    selfSharePaise = selfSharePaise,
                                    splitMode = splitMode,
                                    note = noteInput.trim().takeIf { it.isNotEmpty() },
                                )
                            onShareSplitSummary(shareText)
                        }
                    },
                    enabled = !hideBalances,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag(PassbookSplitBillTestTags.SHARE_SPLIT_BUTTON),
                ) {
                    Text(stringResource(R.string.passbook_detail_split_share_cta))
                }
            }

            PassbookSheetActionFooter(
                primaryLabel = stringResource(R.string.passbook_split_save_cta),
                onDismiss = requestDismiss,
                onPrimaryClick = attemptSaveSplit,
                cancelButtonTestTag = PassbookSplitBillTestTags.CANCEL_BUTTON,
                primaryButtonTestTag = PassbookSplitBillTestTags.SAVE_BUTTON,
                cancelLabel = stringResource(R.string.passbook_split_cancel_cta),
                primaryEnabled = calculationResult is PassbookSplitCalculationResult.Valid,
                leadingAction =
                    if (existingLinkedIous.isNotEmpty()) {
                        {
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
                    } else {
                        null
                    },
            )
        }
    }

    pendingRemoveSettledParticipant?.let { target ->
        val settledDisplay =
            passbookMaskedAmountDisplay(
                paise = target.settledPaise,
                hideBalances = hideBalances,
                currencyCode = currencyCode,
            )
        val participantName = target.name.ifBlank { "Participant" }
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.passbook_split_remove_settled_title),
            impactSummary =
                stringResource(
                    R.string.passbook_split_remove_settled_message,
                    participantName,
                    settledDisplay.visualText,
                ),
            impactSummaryContentDescription =
                if (hideBalances) {
                    stringResource(
                        R.string.passbook_split_remove_settled_message,
                        participantName,
                        settledDisplay.spokenText,
                    )
                } else {
                    null
                },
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
                val result = onClearSplit(settledEntries.map { it.entry.iouId }.toSet())
                persistenceError =
                    if (result is PassbookSplitBatchSaveResult.Cleared) {
                        null
                    } else {
                        SplitPersistenceError(action = SplitPersistenceAction.CLEAR, result = result)
                    }
            },
        )
    }

    if (showUnsavedChangesDialog) {
        SplitBillUnsavedChangesDialog(
            canSave = calculationResult is PassbookSplitCalculationResult.Valid,
            validationError = formattedValidationError,
            hideBalances = hideBalances,
            onKeepEditing = { showUnsavedChangesDialog = false },
            onDiscard = {
                showUnsavedChangesDialog = false
                onDismiss()
            },
            onSaveAndClose = {
                showUnsavedChangesDialog = false
                attemptSaveSplit()
            },
        )
    }
}

private enum class SplitPersistenceAction {
    SAVE,
    CLEAR,
}

private data class SplitPersistenceError(
    val action: SplitPersistenceAction,
    val result: PassbookSplitBatchSaveResult,
) {
    @Composable
    fun formatMessage(): String =
        when (val saveResult = result) {
            is PassbookSplitBatchSaveResult.BlockedBySettlements -> {
                val names =
                    saveResult.entriesWithSettlements
                        .map { it.counterpartyName }
                        .distinct()
                        .joinToString(", ")
                        .ifBlank { stringResource(R.string.passbook_split_participant_fallback_name, 1) }
                val resId =
                    if (action == SplitPersistenceAction.CLEAR) {
                        R.string.passbook_split_error_clear_blocked_settlements
                    } else {
                        R.string.passbook_split_error_save_blocked_settlements
                    }
                stringResource(resId, names)
            }
            else -> {
                val resId =
                    if (action == SplitPersistenceAction.CLEAR) {
                        R.string.passbook_split_error_clear_invalid
                    } else {
                        R.string.passbook_split_error_save_invalid
                    }
                stringResource(resId)
            }
        }
}

@Suppress("LongParameterList")
@Composable
private fun SplitBillUnsavedChangesDialog(
    canSave: Boolean,
    validationError: FormattedValidationError?,
    hideBalances: Boolean,
    onKeepEditing: () -> Unit,
    onDiscard: () -> Unit,
    onSaveAndClose: () -> Unit,
) {
    PrivateSmsAlertDialog(
        modifier = Modifier.testTag(PassbookSplitBillTestTags.UNSAVED_CHANGES_DIALOG),
        onDismissRequest = onKeepEditing,
        title = stringResource(R.string.passbook_detail_unsaved_title),
        text = {
            if (canSave || validationError == null) {
                Text(
                    text = stringResource(R.string.passbook_split_unsaved_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.passbook_split_unsaved_invalid_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    PassbookMaskedText(
                        visualText = "• ${validationError.visualText}",
                        spokenText = validationError.spokenText,
                        isMasked = hideBalances && validationError.spokenText != validationError.visualText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        neutralButton = {
            TextButton(
                onClick = onKeepEditing,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(PassbookSplitBillTestTags.UNSAVED_KEEP_EDITING_BUTTON),
            ) {
                Text(stringResource(R.string.passbook_detail_unsaved_keep_editing))
            }
        },
        confirmButton = {
            TextButton(
                onClick = onSaveAndClose,
                enabled = canSave,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(PassbookSplitBillTestTags.UNSAVED_SAVE_BUTTON),
            ) {
                Text(stringResource(R.string.passbook_detail_unsaved_save))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDiscard,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(PassbookSplitBillTestTags.UNSAVED_DISCARD_BUTTON),
            ) {
                Text(
                    text = stringResource(R.string.passbook_detail_unsaved_discard),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
    )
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
        leadingAccessory = {
            Text(
                text = stringResource(R.string.passbook_split_mode_group_label),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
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
    valueError: FormattedValidationError?,
    onExactChange: (String) -> Unit,
    onPercentageChange: (String) -> Unit,
    onSharesChange: (String) -> Unit,
) {
    val selfLabel = stringResource(R.string.passbook_split_self_name)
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
                    text = selfLabel,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                if (computedAmountPaise != null) {
                    PassbookMaskedAmountText(
                        paise = computedAmountPaise,
                        hideBalances = hideBalances,
                        currencyCode = currencyCode,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            SplitModeValueInput(
                splitMode = splitMode,
                participantLabel = selfLabel,
                currencyLabel = currencyLabel,
                exactInput = exactInput,
                percentageInput = percentageInput,
                sharesInput = sharesInput,
                valueError = valueError,
                hideBalances = hideBalances,
                onExactChange = onExactChange,
                onPercentageChange = onPercentageChange,
                onSharesChange = onSharesChange,
                testTag = PassbookSplitBillTestTags.SELF_VALUE_INPUT,
            )
        }
    }
}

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
    nameError: String?,
    valueError: FormattedValidationError?,
    onNameChange: (String) -> Unit,
    onExactChange: (String) -> Unit,
    onPercentageChange: (String) -> Unit,
    onSharesChange: (String) -> Unit,
    onRequestRemove: () -> Unit,
) {
    val participantLabel =
        draft.name.trim().ifEmpty {
            stringResource(R.string.passbook_split_participant_fallback_name, index + 1)
        }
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
                    isError = nameError != null,
                    errorMessage = nameError,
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
                                    participantLabel,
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
                participantLabel = participantLabel,
                currencyLabel = currencyLabel,
                exactInput = draft.exactInput,
                percentageInput = draft.percentageInput,
                sharesInput = draft.sharesInput,
                valueError = valueError,
                hideBalances = hideBalances,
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
                PassbookMaskedText(
                    visualText = stringResource(R.string.passbook_split_computed_share, shareDisplay.visualText),
                    spokenText = stringResource(R.string.passbook_split_computed_share, shareDisplay.spokenText),
                    isMasked = hideBalances,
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
                val isFullySettled = computedAmountPaise != null && remainingPaise == 0L
                val remainingDisplay =
                    if (!isFullySettled) {
                        passbookMaskedAmountDisplay(
                            paise = remainingPaise,
                            hideBalances = hideBalances,
                            currencyCode = currencyCode,
                        )
                    } else {
                        null
                    }
                val visualSettlementText =
                    if (isFullySettled) {
                        stringResource(R.string.passbook_split_settled_full, settledDisplay.visualText)
                    } else {
                        stringResource(
                            R.string.passbook_split_settled_partial,
                            settledDisplay.visualText,
                            requireNotNull(remainingDisplay).visualText,
                        )
                    }
                val spokenSettlementText =
                    if (isFullySettled) {
                        stringResource(R.string.passbook_split_settled_full, settledDisplay.spokenText)
                    } else {
                        stringResource(
                            R.string.passbook_split_settled_partial,
                            settledDisplay.spokenText,
                            requireNotNull(remainingDisplay).spokenText,
                        )
                    }
                PassbookMaskedText(
                    visualText = visualSettlementText,
                    spokenText = spokenSettlementText,
                    isMasked = hideBalances,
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
    participantLabel: String,
    currencyLabel: String,
    exactInput: String,
    percentageInput: String,
    sharesInput: String,
    valueError: FormattedValidationError?,
    hideBalances: Boolean,
    onExactChange: (String) -> Unit,
    onPercentageChange: (String) -> Unit,
    onSharesChange: (String) -> Unit,
    testTag: String,
) {
    val isMaskedError = hideBalances && valueError != null && valueError.spokenText != valueError.visualText
    val errorContent: (@Composable (Modifier) -> Unit)? =
        if (isMaskedError) {
            { errorModifier ->
                PassbookMaskedText(
                    visualText = valueError.visualText,
                    spokenText = valueError.spokenText,
                    isMasked = true,
                    modifier = errorModifier,
                )
            }
        } else {
            null
        }
    when (splitMode) {
        PassbookSplitMode.EQUAL -> Unit
        PassbookSplitMode.EXACT -> {
            PrivateSmsLabeledTextField(
                value = exactInput,
                onValueChange = onExactChange,
                label = stringResource(R.string.passbook_split_exact_amount_label, participantLabel, currencyLabel),
                isError = valueError != null,
                errorMessage = valueError?.visualText,
                errorSpokenMessage = if (isMaskedError) valueError.spokenText else null,
                errorContent = errorContent,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth().testTag(testTag),
            )
        }
        PassbookSplitMode.PERCENTAGE -> {
            PrivateSmsLabeledTextField(
                value = percentageInput,
                onValueChange = onPercentageChange,
                label = stringResource(R.string.passbook_split_percentage_label, participantLabel),
                isError = valueError != null,
                errorMessage = valueError?.visualText,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth().testTag(testTag),
            )
        }
        PassbookSplitMode.SHARES -> {
            PrivateSmsLabeledTextField(
                value = sharesInput,
                onValueChange = onSharesChange,
                label = stringResource(R.string.passbook_split_shares_label, participantLabel),
                isError = valueError != null,
                errorMessage = valueError?.visualText,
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
    formattedValidationError: FormattedValidationError?,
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
            val shareResId =
                if (calculationResult.selfSharePaise == 0L) {
                    R.string.passbook_split_sheet_your_share_zero
                } else {
                    R.string.passbook_split_sheet_your_share
                }
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                PassbookMaskedText(
                    visualText = stringResource(shareResId, selfDisplay.visualText),
                    spokenText = stringResource(shareResId, selfDisplay.spokenText),
                    isMasked = hideBalances,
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
            val error = formattedValidationError ?: formatValidationError(calculationResult, currencyCode, hideBalances)
            val statusModifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(PassbookSplitBillTestTags.VALIDATION_STATUS)
                    .then(
                        if (hideBalances && error.spokenText != error.visualText) {
                            Modifier.semantics { contentDescription = error.spokenText }
                        } else {
                            Modifier
                        },
                    )
            AccessibleInlineStatusText(
                text = error.visualText,
                color = MaterialTheme.colorScheme.error,
                modifier = statusModifier,
            )
        }
    }
}

private data class FormattedValidationError(
    val visualText: String,
    val spokenText: String,
)

private object SplitBillFieldErrors {
    fun duplicateNormalizedNames(participants: List<SplitParticipantDraft>): Set<String> {
        val seen = HashSet<String>(participants.size)
        val duplicates = HashSet<String>()
        participants.forEach { draft ->
            val sanitized = PassbookIouCalculator.sanitizeCounterpartyName(draft.name)
            val key = PassbookIouCalculator.normalizeCounterpartyKey(sanitized).lowercase(Locale.ROOT)
            if (key.isNotEmpty() && !seen.add(key)) {
                duplicates.add(key)
            }
        }
        return duplicates
    }

    fun participantNameError(
        draft: SplitParticipantDraft,
        invalid: PassbookSplitCalculationResult.Invalid?,
        duplicateKeys: Set<String>,
        formattedError: FormattedValidationError?,
    ): String? {
        if (invalid == null || formattedError == null) return null
        val sanitized = PassbookIouCalculator.sanitizeCounterpartyName(draft.name)
        val key = PassbookIouCalculator.normalizeCounterpartyKey(sanitized).lowercase(Locale.ROOT)
        return when (invalid.error) {
            PassbookSplitValidationError.EMPTY_COUNTERPARTY_NAME ->
                if (sanitized.isEmpty() || key.isEmpty()) formattedError.visualText else null
            PassbookSplitValidationError.DUPLICATE_COUNTERPARTY ->
                if (key.isNotEmpty() && key in duplicateKeys) formattedError.visualText else null
            else -> null
        }
    }

    @Suppress("LongParameterList")
    fun valueInputError(
        isSelf: Boolean,
        splitMode: PassbookSplitMode,
        currencyCode: String,
        exactInput: String,
        percentageInput: String,
        sharesInput: String,
        invalid: PassbookSplitCalculationResult.Invalid?,
        formattedError: FormattedValidationError?,
    ): FormattedValidationError? {
        if (invalid == null || formattedError == null || splitMode == PassbookSplitMode.EQUAL) return null
        val applies =
            when (invalid.error) {
                PassbookSplitValidationError.INVALID_EXACT_AMOUNT ->
                    isInvalidExactInput(isSelf, exactInput, currencyCode)
                PassbookSplitValidationError.EXACT_SUM_MISMATCH ->
                    splitMode == PassbookSplitMode.EXACT
                PassbookSplitValidationError.INVALID_PERCENTAGE ->
                    isInvalidPercentageInput(isSelf, percentageInput)
                PassbookSplitValidationError.PERCENTAGE_SUM_MISMATCH ->
                    splitMode == PassbookSplitMode.PERCENTAGE
                PassbookSplitValidationError.INVALID_SHARES ->
                    isInvalidSharesInput(isSelf, sharesInput)
                PassbookSplitValidationError.NON_POSITIVE_COUNTERPARTY_SHARE ->
                    !isSelf
                else -> false
            }
        return if (applies) formattedError else null
    }

    private fun isInvalidExactInput(
        isSelf: Boolean,
        exactInput: String,
        currencyCode: String,
    ): Boolean {
        val parsed =
            if (isSelf) {
                PassbookBudgetCalculator.parseNonNegativeRupeeInputToPaise(exactInput, currencyCode)
            } else {
                PassbookBudgetCalculator.parseRupeeInputToPaise(exactInput, currencyCode)
            }
        return parsed == null || parsed < 0L || (!isSelf && parsed == 0L)
    }

    private fun isInvalidPercentageInput(
        isSelf: Boolean,
        percentageInput: String,
    ): Boolean {
        val bps = PassbookBillSplitCalculator.parsePercentageToBasisPoints(percentageInput)
        val outOfRange = bps == null || bps !in 0L..PassbookBillSplitCalculator.PERCENTAGE_TOTAL_BASIS_POINTS
        return outOfRange || (!isSelf && bps == 0L)
    }

    private fun isInvalidSharesInput(
        isSelf: Boolean,
        sharesInput: String,
    ): Boolean {
        val units = PassbookBillSplitCalculator.parseShareWeightToUnits(sharesInput)
        return units == null || units < 0L || (!isSelf && units == 0L)
    }
}

@Composable
private fun formatValidationError(
    invalid: PassbookSplitCalculationResult.Invalid,
    currencyCode: String,
    hideBalances: Boolean,
): FormattedValidationError =
    when (invalid.error) {
        PassbookSplitValidationError.INVALID_TOTAL_AMOUNT,
        PassbookSplitValidationError.NO_COUNTERPARTIES,
        -> {
            val text = stringResource(R.string.passbook_split_error_no_counterparties)
            FormattedValidationError(visualText = text, spokenText = text)
        }
        PassbookSplitValidationError.EMPTY_COUNTERPARTY_NAME -> {
            val text = stringResource(R.string.passbook_split_error_empty_name)
            FormattedValidationError(visualText = text, spokenText = text)
        }
        PassbookSplitValidationError.DUPLICATE_COUNTERPARTY -> {
            val text = stringResource(R.string.passbook_split_error_duplicate_name)
            FormattedValidationError(visualText = text, spokenText = text)
        }
        PassbookSplitValidationError.INVALID_EXACT_AMOUNT -> {
            val text = stringResource(R.string.passbook_split_error_invalid_exact)
            FormattedValidationError(visualText = text, spokenText = text)
        }
        PassbookSplitValidationError.EXACT_SUM_MISMATCH -> {
            val delta = kotlin.math.abs(invalid.differencePaise)
            val deltaDisplay =
                passbookMaskedAmountDisplay(
                    paise = delta,
                    hideBalances = hideBalances,
                    currencyCode = currencyCode,
                )
            val resId =
                if (invalid.differencePaise < 0L) {
                    R.string.passbook_split_error_exact_under
                } else {
                    R.string.passbook_split_error_exact_over
                }
            FormattedValidationError(
                visualText = stringResource(resId, deltaDisplay.visualText),
                spokenText = stringResource(resId, deltaDisplay.spokenText),
            )
        }
        PassbookSplitValidationError.INVALID_PERCENTAGE -> {
            val text = stringResource(R.string.passbook_split_error_invalid_percentage)
            FormattedValidationError(visualText = text, spokenText = text)
        }
        PassbookSplitValidationError.PERCENTAGE_SUM_MISMATCH -> {
            val deltaBps = kotlin.math.abs(invalid.differenceBasisPoints)
            val formatted = PassbookBillSplitCalculator.formatBasisPointsAsPercentage(deltaBps)
            val text =
                if (invalid.differenceBasisPoints < 0L) {
                    stringResource(R.string.passbook_split_error_percentage_under, formatted)
                } else {
                    stringResource(R.string.passbook_split_error_percentage_over, formatted)
                }
            FormattedValidationError(visualText = text, spokenText = text)
        }
        PassbookSplitValidationError.INVALID_SHARES -> {
            val text = stringResource(R.string.passbook_split_error_invalid_shares)
            FormattedValidationError(visualText = text, spokenText = text)
        }
        PassbookSplitValidationError.NON_POSITIVE_COUNTERPARTY_SHARE -> {
            val text = stringResource(R.string.passbook_split_error_non_positive_share)
            FormattedValidationError(visualText = text, spokenText = text)
        }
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
) {
    companion object {
        fun from(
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
            return fromExisting(
                totalPaise = totalPaise,
                existingLinkedIous = existingLinkedIous,
                currencyCode = currencyCode,
            )
        }

        private fun fromExisting(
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
    }
}

private const val SELF_PARTICIPANT_ID = "__self__"
private const val MAX_AUTOCOMPLETE_SUGGESTIONS = 5
