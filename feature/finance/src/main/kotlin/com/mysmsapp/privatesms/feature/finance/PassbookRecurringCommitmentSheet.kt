package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField

object PassbookRecurringSheetTestTags {
    const val SHEET = "passbook_recurring_commitment_sheet"
    const val EMI_INPUT = "passbook_recurring_emi_input"
    const val SAVE_BUTTON = "passbook_recurring_sheet_save"
    const val RESET_BUTTON = "passbook_recurring_sheet_reset"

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
) {
    var selectedLifecycle by remember(item.merchantKey, item.lifecycleState) {
        mutableStateOf(item.lifecycleState)
    }
    var installmentsText by remember(item.merchantKey, item.remainingInstallments) {
        mutableStateOf(item.remainingInstallments?.toString().orEmpty())
    }
    var inputError by remember(item.merchantKey) { mutableStateOf(false) }

    val merchantName =
        item.merchantDisplayName.ifBlank {
            stringResource(R.string.passbook_unknown_merchant)
        }
    val amountDisplay = passbookMaskedAmountDisplay(item.amountPaise, hideBalances)
    val cadenceLabel = stringResource(item.cadence.labelResId)

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(PassbookRecurringSheetTestTags.SHEET),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.passbook_recurring_sheet_title),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            PassbookMaskedText(
                visualText = "$merchantName · ${amountDisplay.visualText} · $cadenceLabel",
                spokenText = "$merchantName · ${amountDisplay.spokenText} · $cadenceLabel",
                isMasked = hideBalances,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Text(
                text = stringResource(R.string.passbook_recurring_sheet_status_label),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PassbookCommitmentLifecycleState.entries.forEach { state ->
                    val stateLabel = stringResource(state.labelResId)
                    PrivateSmsFilterChip(
                        selected = selectedLifecycle == state,
                        onClick = { selectedLifecycle = state },
                        label = { Text(text = stateLabel) },
                        modifier = Modifier.testTag(PassbookRecurringSheetTestTags.lifecycleChip(state)),
                    )
                }
            }
            Text(
                text = stringResource(R.string.passbook_recurring_sheet_status_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            PrivateSmsLabeledTextField(
                value = installmentsText,
                onValueChange = { updated ->
                    installmentsText = updated
                    inputError = false
                },
                label = stringResource(R.string.passbook_recurring_sheet_emi_label),
                placeholder = stringResource(R.string.passbook_recurring_sheet_emi_placeholder),
                isError = inputError,
                supportingText =
                    if (inputError) {
                        stringResource(R.string.passbook_recurring_sheet_emi_error)
                    } else {
                        null
                    },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(PassbookRecurringSheetTestTags.EMI_INPUT),
            )

            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    onClick = {
                        onReset()
                        onDismiss()
                    },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookRecurringSheetTestTags.RESET_BUTTON),
                ) {
                    Text(text = stringResource(R.string.passbook_recurring_sheet_reset))
                }
                OutlinedButton(
                    onClick = onDismiss,
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                ) {
                    Text(text = stringResource(R.string.passbook_recurring_sheet_cancel))
                }
                Button(
                    onClick = {
                        val trimmed = installmentsText.trim()
                        val parsed =
                            if (trimmed.isEmpty()) {
                                null
                            } else {
                                trimmed.toIntOrNull()?.takeIf { it >= 0 }
                            }
                        if (trimmed.isNotEmpty() && parsed == null) {
                            inputError = true
                        } else {
                            onSave(selectedLifecycle, parsed)
                            onDismiss()
                        }
                    },
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag(PassbookRecurringSheetTestTags.SAVE_BUTTON),
                ) {
                    Text(text = stringResource(R.string.passbook_recurring_sheet_save))
                }
            }
        }
    }
}
