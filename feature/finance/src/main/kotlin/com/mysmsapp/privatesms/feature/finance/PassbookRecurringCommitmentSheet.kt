package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveActionRow
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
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
    const val CADENCE_AUTO_CHIP = "passbook_recurring_cadence_chip_AUTO"
    const val REMINDER_TOGGLE_CHIP = "passbook_recurring_reminder_toggle"

    fun lifecycleChip(state: PassbookCommitmentLifecycleState): String = "passbook_recurring_lifecycle_chip_${state.name}"

    fun cadenceChip(cadence: PassbookRecurringCadence): String = "passbook_recurring_cadence_chip_${cadence.name}"

    fun reminderLeadDaysChip(days: Int): String = "passbook_recurring_reminder_lead_$days"
}

@Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod")
@Composable
internal fun PassbookRecurringCommitmentSheet(
    item: PassbookRecurringBillItem,
    hideBalances: Boolean,
    onDismiss: () -> Unit,
    onSave: (PassbookCommitmentLifecycleState, Int?) -> Unit,
    onReset: () -> Unit,
    initialCadenceOverride: PassbookRecurringCadence? = null,
    initialReminderEnabled: Boolean = item.reminderEnabled,
    initialReminderLeadDays: Int? = item.reminderLeadDays,
    hasOverride: Boolean =
        item.lifecycleState != PassbookCommitmentLifecycleState.ACTIVE ||
            item.remainingInstallments != null ||
            initialCadenceOverride != null ||
            !initialReminderEnabled ||
            initialReminderLeadDays != null,
    onSaveCadenceOverride: ((PassbookRecurringCadence?) -> Unit)? = null,
    onSaveAll: ((PassbookCommitmentLifecycleState, Int?, PassbookRecurringCadence?) -> Unit)? = null,
    onSaveReminderSettings: ((Boolean, Int?) -> Unit)? = null,
) {
    val initialLifecycle = item.lifecycleState
    val initialInstallmentsText = item.remainingInstallments?.toString().orEmpty()
    val showInstallmentsField =
        item.commitmentKind == PassbookCommitmentKind.EMI || item.remainingInstallments != null

    var selectedLifecycle by rememberSaveable(item.merchantKey, item.lifecycleState) {
        mutableStateOf(initialLifecycle)
    }
    var selectedCadenceOverride by rememberSaveable(item.merchantKey, initialCadenceOverride) {
        mutableStateOf(initialCadenceOverride)
    }
    var reminderEnabled by rememberSaveable(item.merchantKey, initialReminderEnabled) {
        mutableStateOf(initialReminderEnabled)
    }
    var selectedReminderLeadDays by rememberSaveable(item.merchantKey, initialReminderLeadDays) {
        mutableStateOf(initialReminderLeadDays)
    }
    var installmentsText by rememberSaveable(item.merchantKey, item.remainingInstallments) {
        mutableStateOf(initialInstallmentsText)
    }
    var inputError by rememberSaveable(item.merchantKey) { mutableStateOf(false) }
    var showDiscardConfirm by rememberSaveable(item.merchantKey) { mutableStateOf(false) }
    var showResetConfirm by rememberSaveable(item.merchantKey) { mutableStateOf(false) }

    val hasUnsavedChanges =
        selectedLifecycle != initialLifecycle ||
            selectedCadenceOverride != initialCadenceOverride ||
            reminderEnabled != initialReminderEnabled ||
            selectedReminderLeadDays != initialReminderLeadDays ||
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
    val effectiveCadence = selectedCadenceOverride ?: item.cadence
    val cadenceLabel = stringResource(effectiveCadence.labelResId)

    val scrollState = rememberScrollState()
    LaunchedEffect(inputError) {
        if (inputError) {
            scrollState.scrollTo(0)
        }
    }

    MySmsModalBottomSheet(
        onDismissRequest = requestDismiss,
        testTag = PassbookRecurringSheetTestTags.SHEET,
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .imePadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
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

            if (showInstallmentsField) {
                RecurringEmiInstallmentsField(
                    installmentsText = installmentsText,
                    inputError = inputError,
                    onValueChange = { updated ->
                        installmentsText = updated
                        inputError = false
                    },
                )
            }

            RecurringCadenceSection(
                selectedCadenceOverride = selectedCadenceOverride,
                onSelectCadenceOverride = { selectedCadenceOverride = it },
            )

            RecurringLifecycleStatusSection(
                selectedLifecycle = selectedLifecycle,
                onSelectLifecycle = { selectedLifecycle = it },
            )

            PassbookRenewalReminderControls(
                reminderEnabled = reminderEnabled,
                onToggleReminderEnabled = { reminderEnabled = it },
                selectedLeadDays = selectedReminderLeadDays,
                onSelectLeadDays = { selectedReminderLeadDays = it },
                toggleTestTag = PassbookRecurringSheetTestTags.REMINDER_TOGGLE_CHIP,
                leadDaysChipTestTag = PassbookRecurringSheetTestTags::reminderLeadDaysChip,
            )

            RecurringSheetActionArea(
                hasOverride = hasOverride,
                onCancel = requestDismiss,
                onSave = {
                    val resolvedRemaining =
                        resolveRemainingInstallmentsForSave(
                            showInstallmentsField = showInstallmentsField,
                            installmentsText = installmentsText,
                            fallbackInstallments = item.remainingInstallments,
                        )
                    if (resolvedRemaining.isInvalid) {
                        inputError = true
                    } else {
                        dispatchRecurringCommitmentSave(
                            lifecycleState = selectedLifecycle,
                            remainingInstallments = resolvedRemaining.value,
                            selectedCadenceOverride = selectedCadenceOverride,
                            initialCadenceOverride = initialCadenceOverride,
                            onSave = onSave,
                            onSaveCadenceOverride = onSaveCadenceOverride,
                            onSaveAll = onSaveAll,
                        )
                        if (
                            reminderEnabled != initialReminderEnabled ||
                            selectedReminderLeadDays != initialReminderLeadDays
                        ) {
                            onSaveReminderSettings?.invoke(reminderEnabled, selectedReminderLeadDays)
                        }
                        onDismiss()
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
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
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

private data class ResolvedInstallmentsSave(
    val value: Int?,
    val isInvalid: Boolean = false,
)

private fun resolveRemainingInstallmentsForSave(
    showInstallmentsField: Boolean,
    installmentsText: String,
    fallbackInstallments: Int?,
): ResolvedInstallmentsSave {
    if (!showInstallmentsField) return ResolvedInstallmentsSave(value = fallbackInstallments)
    val trimmed = installmentsText.trim()
    val parsed = parseRemainingInstallments(trimmed)
    return if (trimmed.isNotEmpty() && parsed == null) {
        ResolvedInstallmentsSave(value = null, isInvalid = true)
    } else {
        ResolvedInstallmentsSave(value = parsed)
    }
}

@Suppress("LongParameterList")
private fun dispatchRecurringCommitmentSave(
    lifecycleState: PassbookCommitmentLifecycleState,
    remainingInstallments: Int?,
    selectedCadenceOverride: PassbookRecurringCadence?,
    initialCadenceOverride: PassbookRecurringCadence?,
    onSave: (PassbookCommitmentLifecycleState, Int?) -> Unit,
    onSaveCadenceOverride: ((PassbookRecurringCadence?) -> Unit)?,
    onSaveAll: ((PassbookCommitmentLifecycleState, Int?, PassbookRecurringCadence?) -> Unit)?,
) {
    if (onSaveAll != null) {
        onSaveAll(lifecycleState, remainingInstallments, selectedCadenceOverride)
    } else {
        onSave(lifecycleState, remainingInstallments)
        if (selectedCadenceOverride != initialCadenceOverride) {
            onSaveCadenceOverride?.invoke(selectedCadenceOverride)
        }
    }
}

@Composable
private fun RecurringEmiInstallmentsField(
    installmentsText: String,
    inputError: Boolean,
    onValueChange: (String) -> Unit,
) {
    PrivateSmsLabeledTextField(
        value = installmentsText,
        onValueChange = onValueChange,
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

@Composable
private fun RecurringCadenceSection(
    selectedCadenceOverride: PassbookRecurringCadence?,
    onSelectCadenceOverride: (PassbookRecurringCadence?) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(R.string.passbook_recurring_sheet_cadence_label),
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
            PrivateSmsFilterChip(
                selected = selectedCadenceOverride == null,
                onClick = { onSelectCadenceOverride(null) },
                label = { Text(text = stringResource(R.string.passbook_recurring_cadence_auto)) },
                role = Role.RadioButton,
                modifier = Modifier.testTag(PassbookRecurringSheetTestTags.CADENCE_AUTO_CHIP),
            )
            PassbookRecurringCadence.entries.forEach { cadence ->
                val label = stringResource(cadence.labelResId)
                PrivateSmsFilterChip(
                    selected = selectedCadenceOverride == cadence,
                    onClick = { onSelectCadenceOverride(cadence) },
                    label = { Text(text = label) },
                    role = Role.RadioButton,
                    modifier = Modifier.testTag(PassbookRecurringSheetTestTags.cadenceChip(cadence)),
                )
            }
        }
    }
}

@Composable
private fun RecurringSheetActionArea(
    hasOverride: Boolean,
    onCancel: () -> Unit,
    onSave: () -> Unit,
    onRequestReset: () -> Unit,
) {
    val actionRowModifier = Modifier.padding(top = 4.dp, bottom = 8.dp)
    val cancelAndSaveActions: @Composable () -> Unit = {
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
        AdaptiveActionRow(
            leadingContent = {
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
            },
            trailingContent = cancelAndSaveActions,
            modifier = actionRowModifier,
        )
    } else {
        AdaptiveActionRow(modifier = actionRowModifier) {
            cancelAndSaveActions()
        }
    }
}

@Composable
private fun RecurringResetConfirmDialog(
    merchantName: String,
    onDismiss: () -> Unit,
    onConfirmReset: () -> Unit,
) {
    DestructiveActionConfirmDialog(
        title = stringResource(R.string.passbook_recurring_sheet_reset_confirm_title),
        impactSummary = stringResource(R.string.passbook_recurring_sheet_reset_confirm_body, merchantName),
        confirmLabel = stringResource(R.string.passbook_recurring_sheet_reset_confirm_action),
        cancelLabel = stringResource(R.string.passbook_cancel),
        onConfirm = onConfirmReset,
        onDismiss = onDismiss,
        dialogTestTag = PassbookRecurringSheetTestTags.RESET_CONFIRM_DIALOG,
        confirmTestTag = PassbookRecurringSheetTestTags.RESET_CONFIRM_BUTTON,
        dismissTestTag = PassbookRecurringSheetTestTags.RESET_CANCEL_BUTTON,
    )
}
