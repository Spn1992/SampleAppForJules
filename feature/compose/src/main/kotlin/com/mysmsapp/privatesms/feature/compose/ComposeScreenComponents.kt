package com.mysmsapp.privatesms.feature.compose

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SimCard
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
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
        AlertDialog(
            onDismissRequest = onDismissSimPermissionRationale,
            modifier = Modifier.testTag(ComposeTestTags.SIM_PERMISSION_DIALOG),
            title = { Text("Choose which SIM sends your SMS") },
            text = {
                Text(
                    "Allow phone state access so MySMSApp can list your active SIM cards. " +
                        "If you decline, messages still send using your default SIM.",
                )
            },
            confirmButton = {
                TextButton(onClick = onConfirmSimPermissionRequest) {
                    Text("Allow")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissSimPermissionRationale) {
                    Text("Use default SIM")
                }
            },
        )
    }
    if (uiState.showContactsPermissionRationale) {
        AlertDialog(
            onDismissRequest = onDismissContactsPermissionRationale,
            modifier = Modifier.testTag(ComposeTestTags.CONTACTS_PERMISSION_DIALOG),
            title = { Text("Access contacts to find recipients") },
            text = {
                Text(
                    "Allow contacts access so MySMSApp can suggest saved contacts as you type and " +
                        "resolve names and photos in your inbox. You can still enter phone numbers manually if you decline.",
                )
            },
            confirmButton = {
                TextButton(onClick = onConfirmContactsPermissionRequest) {
                    Text("Allow")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissContactsPermissionRationale) {
                    Text("Not now")
                }
            },
        )
    }
    if (uiState.multiNumberContactChoices.isNotEmpty()) {
        val contactName = uiState.multiNumberContactChoices.first().displayName
        AlertDialog(
            onDismissRequest = onDismissMultiNumberContactDialog,
            modifier = Modifier.testTag(ComposeTestTags.MULTI_NUMBER_PICKER_DIALOG),
            title = { Text(contactName.ifBlank { "Choose phone number" }) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    uiState.multiNumberContactChoices.forEachIndexed { index, choice ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable { onSelectMultiNumberContact(choice) }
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
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
internal fun ComposeSimSelectorChip(
    uiState: ComposeUiState,
    simMenuExpanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onRequestSimPermissionRationale: () -> Unit,
    onSelectSim: (Int) -> Unit,
) {
    Box {
        Surface(
            color = MaterialTheme.colorScheme.secondaryContainer,
            shape = CircleShape,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .testTag(ComposeTestTags.SIM_CHIP)
                .clickable {
                    when {
                        !uiState.hasReadPhoneStatePermission -> onRequestSimPermissionRationale()
                        uiState.availableSims.size > 1 -> onExpandedChange(true)
                    }
                },
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.SimCard,
                    contentDescription = "Active SIM",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = uiState.selectedSimChipLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        DropdownMenu(
            expanded = simMenuExpanded,
            onDismissRequest = { onExpandedChange(false) },
        ) {
            for (sim in uiState.availableSims) {
                DropdownMenuItem(
                    text = { Text(sim.chipLabel) },
                    onClick = {
                        onExpandedChange(false)
                        onSelectSim(sim.subscriptionId)
                    },
                )
            }
        }
    }
}
