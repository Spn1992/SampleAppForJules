package com.mysmsapp.privatesms.feature.compose

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.MultiNumberContactPickerDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.designsystem.component.SimPermissionRationaleDialog
import com.mysmsapp.privatesms.core.telephony.ContactSummary

@Composable
internal fun ComposeScreenDialogs(
    uiState: ComposeUiState,
    onConfirmSimPermissionRequest: () -> Unit,
    onDismissSimPermissionRationale: () -> Unit,
    onConfirmContactsPermissionRequest: () -> Unit,
    onDismissContactsPermissionRationale: () -> Unit,
    onSelectMultiNumberContact: (ContactSummary) -> Unit,
    onDismissMultiNumberContactDialog: () -> Unit,
    onUseSystemContactPickerFallback: (() -> Unit)? = null,
) {
    if (uiState.showSimPermissionRationale) {
        SimPermissionRationaleDialog(
            onConfirm = onConfirmSimPermissionRequest,
            onDismiss = onDismissSimPermissionRationale,
            dialogTestTag = ComposeTestTags.SIM_PERMISSION_DIALOG,
        )
    }
    if (uiState.showContactsPermissionRationale) {
        PrivateSmsAlertDialog(
            onDismissRequest = onDismissContactsPermissionRationale,
            modifier = Modifier.testTag(ComposeTestTags.CONTACTS_PERMISSION_DIALOG),
            title = stringResource(R.string.compose_contacts_rationale_title),
            text = {
                Text(stringResource(R.string.compose_contacts_rationale_body))
            },
            confirmButton = {
                TextButton(
                    onClick = onConfirmContactsPermissionRequest,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.compose_contacts_rationale_allow))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = onDismissContactsPermissionRationale,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.compose_contacts_rationale_not_now))
                }
            },
            neutralButton =
                onUseSystemContactPickerFallback?.let { onFallback ->
                    {
                        TextButton(
                            onClick = onFallback,
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag(ComposeTestTags.CONTACTS_RATIONALE_SYSTEM_PICKER_BUTTON),
                        ) {
                            Text(stringResource(R.string.compose_contacts_rationale_system_picker))
                        }
                    }
                },
        )
    }
    if (uiState.multiNumberContactChoices.isNotEmpty()) {
        MultiNumberContactPickerDialog(
            items = uiState.multiNumberContactChoices,
            contactDisplayName = uiState.multiNumberContactChoices.first().displayName,
            fallbackTitle = stringResource(R.string.compose_choose_phone_number_title),
            cancelLabel = stringResource(R.string.compose_cancel_action),
            primaryText = { it.phoneNumber },
            secondaryText = { it.phoneTypeLabel },
            onSelect = onSelectMultiNumberContact,
            onDismiss = onDismissMultiNumberContactDialog,
            dialogTestTag = ComposeTestTags.MULTI_NUMBER_PICKER_DIALOG,
            optionTestTagPrefix = "compose_multi_number_option",
        )
    }
}
