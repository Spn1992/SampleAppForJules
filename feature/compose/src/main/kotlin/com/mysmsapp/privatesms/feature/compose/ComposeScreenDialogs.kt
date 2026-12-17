package com.mysmsapp.privatesms.feature.compose

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.OfflinePrivateBadge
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
) {
    if (uiState.showSimPermissionRationale) {
        SimPermissionRationaleDialog(
            onConfirm = onConfirmSimPermissionRequest,
            onDismiss = onDismissSimPermissionRationale,
            dialogTestTag = ComposeTestTags.SIM_PERMISSION_DIALOG,
        )
    }
    if (uiState.showContactsPermissionRationale) {
        AlertDialog(
            onDismissRequest = onDismissContactsPermissionRationale,
            modifier = Modifier.testTag(ComposeTestTags.CONTACTS_PERMISSION_DIALOG),
            title = { Text(stringResource(R.string.compose_contacts_rationale_title)) },
            text = {
                Text(stringResource(R.string.compose_contacts_rationale_body))
            },
            confirmButton = {
                TextButton(onClick = onConfirmContactsPermissionRequest) {
                    Text(stringResource(R.string.compose_contacts_rationale_allow))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissContactsPermissionRationale) {
                    Text(stringResource(R.string.compose_contacts_rationale_not_now))
                }
            },
        )
    }
    if (uiState.multiNumberContactChoices.isNotEmpty()) {
        val contactName = uiState.multiNumberContactChoices.first().displayName
        val fallbackTitle = stringResource(R.string.compose_choose_phone_number_title)
        AlertDialog(
            onDismissRequest = onDismissMultiNumberContactDialog,
            modifier = Modifier.testTag(ComposeTestTags.MULTI_NUMBER_PICKER_DIALOG),
            title = { Text(contactName.ifBlank { fallbackTitle }) },
            text = {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    uiState.multiNumberContactChoices.forEachIndexed { index, choice ->
                        Surface(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable(role = Role.Button) { onSelectMultiNumberContact(choice) }
                                    .testTag("compose_multi_number_option_$index"),
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = choice.phoneNumber,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                choice.phoneTypeLabel?.takeIf { it.isNotBlank() }?.let { typeLabel ->
                                    Text(
                                        text = typeLabel,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = onDismissMultiNumberContactDialog) {
                    Text(stringResource(R.string.compose_cancel_action))
                }
            },
        )
    }
}

@Composable
internal fun ComposeTopBar(
    isEditingScheduledSms: Boolean,
    onBackClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            IconButton(
                onClick = onBackClick,
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag(ComposeTestTags.BACK_BUTTON),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.compose_back_cd),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text =
                    stringResource(
                        if (isEditingScheduledSms) {
                            R.string.compose_edit_scheduled_sms_title
                        } else {
                            R.string.compose_new_message_title
                        },
                    ),
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        OfflinePrivateBadge()
    }
}
