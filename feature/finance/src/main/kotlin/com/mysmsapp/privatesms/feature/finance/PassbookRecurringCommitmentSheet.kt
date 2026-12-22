package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField

internal const val MAX_REMAINING_INSTALLMENTS = 600

internal fun parseRemainingInstallments(raw: String): Int? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    return trimmed.toIntOrNull()?.takeIf { it in 0..MAX_REMAINING_INSTALLMENTS }
}

object PassbookRecurringSheetTestTags {
    const val SHEET = "passbook_recurring_commitment_sheet"
    const val EMI_INPUT = "passbook_recurring_emi_input"
    const val EMI_ERROR = "passbook_recurring_emi_error"
    const val SAVE_BUTTON = "passbook_recurring_sheet_save"
    const val CANCEL_BUTTON = "passbook_recurring_sheet_cancel"
    const val RESET_BUTTON = "passbook_recurring_sheet_reset"
    const val RESET_CONFIRM_DIALOG = "passbook_recurring_reset_confirm_dialog"
    const val RESET_CONFIRM_BUTTON = "passbook_recurring_reset_confirm_button"
    const val RESET_CANCEL_BUTTON = "passbook_recurring_reset_cancel_button"

    fun lifecycleChip(state: PassbookCommitmentLifecycleState): String = "passbook_recurring_lifecycle_chip_${state.name}"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PassbookRecurringCommitmentSheet(
    item: PassbookRecurringBillItem,
    hideBalances: Boolean,
    onDismiss: () -> Unit,
    onSave: (PassbookCommitmentLifecycleState, Int?) -> Unit,
    onReset: () -> Unit,
    hasOverride: Boolean =
        item.lifecycleState != PassbookCommitmentLifecycleState.ACTIVE ||
            item.remainingInstallments != null,
) {
    val initialLifecycle = item.lifecycleState
    val initialInstallmentsText = item.remainingInstallments?.toString().orEmpty()
    val showInstallmentsField =
        item.commitmentKind == PassbookCommitmentKind.EMI || item.remainingInstallments != null

    var selectedLifecycle by remember(item.merchantKey, item.lifecycleState) {
        mutableStateOf(initialLifecycle)
    }
    var installmentsText by remember(item.merchantKey, item.remainingInstallments) {
        mutableStateOf(initialInstallmentsText)
    }
    var inputError by remember(item.merchantKey) { mutableStateOf(false) }
    var showDiscardConfirm by remember(item.merchantKey) { mutableStateOf(false) }
    var showResetConfirm by remember(item.merchantKey) { mutableStateOf(false) }

    val hasUnsavedChanges =
        selectedLifecycle != initialLifecycle ||
            (showInstallmentsField && installmentsText.trim() != initialInstallmentsText)

    val requestDismiss: () -> Unit = {
        if (hasUnsavedChanges) {
            showDiscardConfirm = true
        } else {
            onDismiss()
        }
    }

    val merchantName =
        item.merchantDisplayName.ifBlank {
            stringResource(R.string.passbook_unknown_merchant)
        }
    val amountDisplay = passbookMaskedAmountDisplay(item.amountPaise, hideBalances)
    val cadenceLabel = stringResource(item.cadence.labelResId)

    MySmsModalBottomSheet(
        onDismissRequest = requestDismiss,
        testTag = PassbookRecurringSheetTestTags.SHEET,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.passbook_recurring_sheet_title),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            PassbookMaskedText(
                visualText = "$merchantName · ${amountDisplay.visualText} · $cadenceLabel",
                spokenText = "$merchantName · ${amountDisplay.spokenText} · $cadenceLabel",
                isMasked = hideBalances,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            RecurringLifecycleStatusSection(
                selectedLifecycle = selectedLifecycle,
                onSelectLifecycle = { selectedLifecycle = it },
            )

            if (showInstallmentsField) {
                PrivateSmsLabeledTextField(
                    value = installmentsText,
                    onValueChange = { updated ->
                        installmentsText = updated
                        inputError = false
                    },
                    label = stringResource(R.string.passbook_recurring_sheet_emi_label),
                    placeholder = stringResource(R.string.passbook_recurring_sheet_emi_placeholder),
                    supportingText = stringResource(R.string.passbook_recurring_sheet_emi_hint),
                    errorMessage =
                        if (inputError) {
                            stringResource(R.string.passbook_recurring_sheet_emi_error)
                        } else {
                            null
                        },
                    errorTestTag = PassbookRecurringSheetTestTags.EMI_ERROR,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(PassbookRecurringSheetTestTags.EMI_INPUT),
                )
            }

            RecurringSheetActionArea(
                hasOverride = hasOverride,
                onCancel = requestDismiss,
                onSave = {
                    if (!showInstallmentsField) {
                        onSave(selectedLifecycle, item.remainingInstallments)
                        onDismiss()
                    } else {
                        val trimmed = installmentsText.trim()
                        val parsed = parseRemainingInstallments(trimmed)
                        if (trimmed.isNotEmpty() && parsed == null) {
                            inputError = true
                        } else {
                            onSave(selectedLifecycle, parsed)
                            onDismiss()
                        }
                    }
                },
                onRequestReset = { showResetConfirm = true },
            )
        }
    }

    if (showResetConfirm) {
        RecurringResetConfirmDialog(
            merchantName = merchantName,
            onDismiss = { showResetConfirm = false },
            onConfirmReset = {
                showResetConfirm = false
                onReset()
                onDismiss()
            },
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

@Composable
private fun RecurringLifecycleStatusSection(
    selectedLifecycle: PassbookCommitmentLifecycleState,
    onSelectLifecycle: (PassbookCommitmentLifecycleState) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.passbook_recurring_sheet_status_label),
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onSurface,
        )
        FlowRow(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PassbookCommitmentLifecycleState.entries.forEach { state ->
                val stateLabel = stringResource(state.labelResId)
                PrivateSmsFilterChip(
                    selected = selectedLifecycle == state,
                    onClick = { onSelectLifecycle(state) },
                    label = { Text(text = stateLabel) },
                    role = Role.RadioButton,
                    modifier = Modifier.testTag(PassbookRecurringSheetTestTags.lifecycleChip(state)),
                )
            }
        }
        Text(
            text = stringResource(R.string.passbook_recurring_sheet_status_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun RecurringSheetActionArea(
    hasOverride: Boolean,
    onCancel: () -> Unit,
    onSave: () -> Unit,
    onRequestReset: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(top = 4.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(
                onClick = onCancel,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(PassbookRecurringSheetTestTags.CANCEL_BUTTON),
            ) {
                Text(text = stringResource(R.string.passbook_recurring_sheet_cancel))
            }
            Button(
                onClick = onSave,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(PassbookRecurringSheetTestTags.SAVE_BUTTON),
            ) {
                Text(text = stringResource(R.string.passbook_recurring_sheet_save))
            }
        }
        if (hasOverride) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
            ) {
                TextButton(
                    onClick = onRequestReset,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookRecurringSheetTestTags.RESET_BUTTON),
                ) {
                    Text(
                        text = stringResource(R.string.passbook_recurring_sheet_reset),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

@Composable
private fun RecurringResetConfirmDialog(
    merchantName: String,
    onDismiss: () -> Unit,
    onConfirmReset: () -> Unit,
) {
    PrivateSmsAlertDialog(
        modifier = Modifier.testTag(PassbookRecurringSheetTestTags.RESET_CONFIRM_DIALOG),
        onDismissRequest = onDismiss,
        title = stringResource(R.string.passbook_recurring_sheet_reset_confirm_title),
        text = {
            Text(
                text = stringResource(R.string.passbook_recurring_sheet_reset_confirm_body, merchantName),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirmReset,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(PassbookRecurringSheetTestTags.RESET_CONFIRM_BUTTON),
            ) {
                Text(
                    text = stringResource(R.string.passbook_recurring_sheet_reset_confirm_action),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(PassbookRecurringSheetTestTags.RESET_CANCEL_BUTTON),
            ) {
                Text(text = stringResource(R.string.passbook_cancel))
            }
        },
    )
}
