package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.component.accessibleLabelWithContext
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import java.time.LocalDate

@Composable
internal fun PassbookManualDirectionSelector(
    selectedDirection: TransactionDirection,
    onSelectDirection: (TransactionDirection) -> Unit,
    expenseChipTestTag: String,
    incomeChipTestTag: String,
    transferChipTestTag: String? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        SectionHeader(
            title = stringResource(R.string.passbook_cash_direction_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PrivateSmsFilterChip(
                selected = selectedDirection == TransactionDirection.DEBIT,
                onClick = { onSelectDirection(TransactionDirection.DEBIT) },
                label = { Text(stringResource(R.string.passbook_cash_direction_expense)) },
                role = Role.RadioButton,
                modifier = Modifier.testTag(expenseChipTestTag),
            )
            PrivateSmsFilterChip(
                selected = selectedDirection == TransactionDirection.CREDIT,
                onClick = { onSelectDirection(TransactionDirection.CREDIT) },
                label = { Text(stringResource(R.string.passbook_cash_direction_income)) },
                role = Role.RadioButton,
                modifier = Modifier.testTag(incomeChipTestTag),
            )
            if (transferChipTestTag != null) {
                PrivateSmsFilterChip(
                    selected = selectedDirection == TransactionDirection.NEUTRAL,
                    onClick = { onSelectDirection(TransactionDirection.NEUTRAL) },
                    label = { Text(stringResource(R.string.passbook_cash_direction_transfer)) },
                    role = Role.RadioButton,
                    modifier = Modifier.testTag(transferChipTestTag),
                )
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
internal fun PassbookManualEntryFormShell(
    title: String,
    sheetTestTag: String,
    onRequestDismiss: () -> Unit,
    onPrimaryActionClick: () -> Unit,
    cancelButtonTestTag: String,
    primaryButtonTestTag: String,
    showDiscardConfirm: Boolean,
    onKeepEditing: () -> Unit,
    onDiscardChanges: () -> Unit,
    showDeleteButton: Boolean = false,
    deleteButtonLabel: String? = null,
    deleteButtonTestTag: String? = null,
    onDeleteClick: (() -> Unit)? = null,
    primaryActionLabel: String = stringResource(R.string.passbook_cash_save_button),
    cancelActionLabel: String = stringResource(R.string.passbook_cancel),
    secondaryActionLabel: String? = null,
    secondaryActionTestTag: String? = null,
    onSecondaryActionClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    FlagSecureScreenEffect(enabled = true)
    MySmsModalBottomSheet(
        onDismissRequest = onRequestDismiss,
        testTag = sheetTestTag,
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
                text = title,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )

            content()

            if (showDeleteButton && onDeleteClick != null) {
                if (deleteButtonLabel != null && deleteButtonTestTag != null) {
                    PrivateSmsOutlinedButton(
                        onClick = onDeleteClick,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag(deleteButtonTestTag),
                    ) {
                        Text(
                            text = deleteButtonLabel,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }

            PassbookSheetActionFooter(
                primaryLabel = primaryActionLabel,
                onDismiss = onRequestDismiss,
                onPrimaryClick = onPrimaryActionClick,
                cancelButtonTestTag = cancelButtonTestTag,
                primaryButtonTestTag = primaryButtonTestTag,
                cancelLabel = cancelActionLabel,
                leadingAction =
                    if (secondaryActionLabel != null && secondaryActionTestTag != null && onSecondaryActionClick != null) {
                        {
                            PrivateSmsOutlinedButton(
                                onClick = onSecondaryActionClick,
                                modifier =
                                    Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag(secondaryActionTestTag),
                            ) {
                                Text(secondaryActionLabel)
                            }
                        }
                    } else {
                        null
                    },
            )
        }
    }

    if (showDiscardConfirm) {
        PassbookDiscardChangesDialog(
            onKeepEditing = onKeepEditing,
            onDiscard = onDiscardChanges,
        )
    }
}

@Suppress("LongParameterList")
@Composable
internal fun PassbookManualEntryAmountAndMerchantFields(
    amountState: PassbookPrivacyAmountState,
    showAmountError: Boolean,
    onAmountUserValueChange: () -> Unit,
    amountInputTestTag: String,
    amountErrorTestTag: String,
    amountRevealButtonTestTag: String,
    amountHintTestTag: String,
    merchantText: String,
    onMerchantChange: (String) -> Unit,
    showMerchantError: Boolean,
    merchantInputTestTag: String,
    merchantErrorTestTag: String,
    knownMerchantNames: List<String> = emptyList(),
    merchantSuggestionChipTestTag: (String) -> String = { suggestion -> "${merchantInputTestTag}_suggestion_$suggestion" },
) {
    val merchantSuggestions =
        remember(merchantText, knownMerchantNames) {
            filterKnownMerchantSuggestions(
                query = merchantText,
                knownMerchantNames = knownMerchantNames,
            )
        }
    val suggestionActionContext = stringResource(R.string.passbook_cash_merchant_suggestion_cd)

    PassbookPrivacyAmountField(
        state = amountState,
        label = stringResource(R.string.passbook_cash_amount_label),
        placeholder = stringResource(R.string.passbook_cash_amount_placeholder),
        privacyHint = stringResource(R.string.passbook_cash_privacy_preserved_hint),
        revealContentDescription = stringResource(R.string.passbook_cash_privacy_reveal_cd),
        hideContentDescription = stringResource(R.string.passbook_cash_privacy_hide_cd),
        errorMessage =
            if (showAmountError) {
                stringResource(R.string.passbook_cash_amount_error)
            } else {
                null
            },
        onUserValueChange = onAmountUserValueChange,
        inputTestTag = amountInputTestTag,
        errorTestTag = amountErrorTestTag,
        revealButtonTestTag = amountRevealButtonTestTag,
        hintTestTag = amountHintTestTag,
        modifier = Modifier.fillMaxWidth(),
    )

    PrivateSmsLabeledTextField(
        value = merchantText,
        onValueChange = onMerchantChange,
        label = stringResource(R.string.passbook_cash_merchant_label),
        placeholder = stringResource(R.string.passbook_cash_merchant_placeholder),
        errorMessage =
            if (showMerchantError) {
                stringResource(R.string.passbook_cash_merchant_error)
            } else {
                null
            },
        errorTestTag = merchantErrorTestTag,
        singleLine = true,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(merchantInputTestTag),
    )

    if (merchantSuggestions.isNotEmpty()) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            merchantSuggestions.forEach { suggestion ->
                PrivateSmsOutlinedButton(
                    onClick = { onMerchantChange(suggestion) },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .accessibleLabelWithContext(
                                visibleLabel = suggestion,
                                supplementalContext = suggestionActionContext,
                            ).testTag(merchantSuggestionChipTestTag(suggestion)),
                ) {
                    Text(suggestion, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
internal fun PassbookManualEntryNoteAndTagsFields(
    noteText: String,
    onNoteChange: (String) -> Unit,
    noteInputTestTag: String,
    tagsText: String,
    onTagsChange: (String) -> Unit,
    tagsInputTestTag: String,
) {
    PrivateSmsLabeledTextField(
        value = noteText,
        onValueChange = onNoteChange,
        label = stringResource(R.string.passbook_detail_note_label),
        placeholder = stringResource(R.string.passbook_detail_note_placeholder),
        singleLine = false,
        maxLines = 3,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(noteInputTestTag),
    )

    PrivateSmsLabeledTextField(
        value = tagsText,
        onValueChange = onTagsChange,
        label = stringResource(R.string.passbook_detail_tags_label),
        placeholder = stringResource(R.string.passbook_detail_tags_placeholder),
        singleLine = true,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(tagsInputTestTag),
    )
}

@Suppress("LongParameterList")
internal fun buildActiveManualRecurringTemplate(
    merchantName: String,
    amountPaise: Long,
    direction: TransactionDirection,
    categoryKey: PassbookCategoryKey?,
    note: String,
    tagsText: String,
    cadence: PassbookRecurringCadence,
    startDate: LocalDate,
    endDate: LocalDate?,
    remainingCount: Int?,
    postingMode: PassbookManualRecurringPostingMode,
    reminderEnabled: Boolean = true,
    reminderLeadDays: Int? = null,
): ManualRecurringTemplate =
    ManualRecurringTemplate(
        merchantName = merchantName.trim(),
        amountPaise = amountPaise,
        direction = direction,
        categoryKey = categoryKey,
        note = note.trim(),
        tags = parseTransactionTags(tagsText),
        cadence = cadence,
        startDate = startDate,
        endDate = endDate,
        remainingCount = remainingCount,
        postingMode = postingMode,
        lifecycleState = PassbookCommitmentLifecycleState.ACTIVE,
        reminderEnabled = reminderEnabled,
        reminderLeadDays = PassbookRecurringRenewalAlertKeys.sanitizeLeadDays(reminderLeadDays),
    )
