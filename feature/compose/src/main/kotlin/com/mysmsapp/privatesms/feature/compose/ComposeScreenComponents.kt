package com.mysmsapp.privatesms.feature.compose

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.SimCard
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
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
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.SmsSegmentCounter
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftBudgetState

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
        MultiNumberContactPickerDialog(
            choices = uiState.multiNumberContactChoices,
            onSelectContact = onSelectMultiNumberContact,
            onDismiss = onDismissMultiNumberContactDialog,
        )
    }
}

@Composable
private fun MultiNumberContactPickerDialog(
    choices: List<ContactSummary>,
    onSelectContact: (ContactSummary) -> Unit,
    onDismiss: () -> Unit,
) {
    val contactName = choices.first().displayName
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(ComposeTestTags.MULTI_NUMBER_PICKER_DIALOG),
        title = { Text(contactName.ifBlank { "Choose phone number" }) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                choices.forEachIndexed { index, choice ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable { onSelectContact(choice) }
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
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

@Composable
internal fun ComposeControlsAndCounterRow(
    uiState: ComposeUiState,
    onSelectSim: (Int) -> Unit,
    onRequestSimPermissionRationale: () -> Unit,
    onAttachClick: () -> Unit,
    onAttachVisualMediaClick: (() -> Unit)?,
    onAttachDocumentClick: (() -> Unit)?,
) {
    var simMenuExpanded by remember { mutableStateOf(false) }
    var attachMenuExpanded by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag(ComposeTestTags.SIM_CHIP)
                        .clickable {
                            when {
                                !uiState.hasReadPhoneStatePermission -> onRequestSimPermissionRationale()
                                uiState.availableSims.size > 1 -> simMenuExpanded = true
                            }
                        },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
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
                    onDismissRequest = { simMenuExpanded = false },
                ) {
                    for (sim in uiState.availableSims) {
                        DropdownMenuItem(
                            text = { Text(sim.chipLabel) },
                            onClick = {
                                simMenuExpanded = false
                                onSelectSim(sim.subscriptionId)
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }
            }

            Box {
                val hasSplitPickers = onAttachVisualMediaClick != null || onAttachDocumentClick != null
                OutlinedButton(
                    onClick = {
                        if (hasSplitPickers) {
                            attachMenuExpanded = true
                        } else {
                            onAttachClick()
                        }
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag(ComposeTestTags.ATTACH_BUTTON),
                    shape = CircleShape,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AttachFile,
                        contentDescription = "Attach media",
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.size(4.dp))
                    Text("Attach", style = MaterialTheme.typography.labelMedium)
                }

                if (hasSplitPickers) {
                    DropdownMenu(
                        expanded = attachMenuExpanded,
                        onDismissRequest = { attachMenuExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Photos & videos") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Outlined.PhotoLibrary,
                                    contentDescription = null,
                                )
                            },
                            onClick = {
                                attachMenuExpanded = false
                                (onAttachVisualMediaClick ?: onAttachClick).invoke()
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag(ComposeTestTags.ATTACH_MENU_MEDIA),
                        )
                        DropdownMenuItem(
                            text = { Text("Audio & contact card") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Outlined.Description,
                                    contentDescription = null,
                                )
                            },
                            onClick = {
                                attachMenuExpanded = false
                                (onAttachDocumentClick ?: onAttachClick).invoke()
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag(ComposeTestTags.ATTACH_MENU_FILES),
                        )
                    }
                }
            }
        }

        ComposeStatusCounter(uiState = uiState)
    }
}

@Composable
private fun ComposeStatusCounter(uiState: ComposeUiState) {
    val effectiveMmsBudget = if (uiState.pendingAttachments.isNotEmpty()) {
        uiState.mmsBudget ?: remember(uiState.pendingAttachments, uiState.body) {
            MmsDraftBudgetState.fromFallbackSizes(
                attachments = uiState.pendingAttachments,
                textBody = uiState.body,
            )
        }
    } else {
        null
    }
    val statusCounterText = when {
        effectiveMmsBudget != null -> effectiveMmsBudget.formatBudgetLabel()
        uiState.isMmsMode -> "Group MMS"
        else -> {
            val segmentMetrics = remember(uiState.body) {
                SmsSegmentCounter.calculate(uiState.body)
            }
            segmentMetrics.formatSummary()
        }
    }
    val counterColor = if (effectiveMmsBudget?.isOverBudget == true) {
        MaterialTheme.colorScheme.error
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(
        text = statusCounterText,
        modifier = Modifier.testTag(ComposeTestTags.SEGMENT_COUNTER),
        style = MaterialTheme.typography.bodySmall,
        color = counterColor,
    )
}
