package com.mysmsapp.privatesms.feature.compose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.SimSelectorChip
import com.mysmsapp.privatesms.core.telephony.SmsSegmentCounter
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftBudgetState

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
                SimSelectorChip(
                    label = uiState.selectedSimChipLabel,
                    onClickLabel =
                        if (!uiState.hasReadPhoneStatePermission) {
                            "Request SIM permission"
                        } else {
                            "Switch SIM"
                        },
                    onClick = {
                        when {
                            !uiState.hasReadPhoneStatePermission -> onRequestSimPermissionRationale()
                            uiState.availableSims.size > 1 -> simMenuExpanded = true
                        }
                    },
                    borderColor = MaterialTheme.colorScheme.outlineVariant,
                    contentColor = MaterialTheme.colorScheme.primary,
                    labelStyle = MaterialTheme.typography.labelMedium,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(ComposeTestTags.SIM_CHIP),
                )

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
                    modifier =
                        Modifier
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
                            modifier =
                                Modifier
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
                            modifier =
                                Modifier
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
    val effectiveMmsBudget =
        if (uiState.pendingAttachments.isNotEmpty()) {
            uiState.mmsBudget ?: remember(uiState.pendingAttachments, uiState.body) {
                MmsDraftBudgetState.fromFallbackSizes(
                    attachments = uiState.pendingAttachments,
                    textBody = uiState.body,
                )
            }
        } else {
            null
        }
    val statusCounterText =
        when {
            effectiveMmsBudget != null -> effectiveMmsBudget.formatBudgetLabel()
            uiState.isMmsMode -> "Group MMS"
            else -> {
                val segmentMetrics =
                    remember(uiState.body) {
                        SmsSegmentCounter.calculate(uiState.body)
                    }
                segmentMetrics.formatSummary()
            }
        }
    val counterColor =
        if (effectiveMmsBudget?.isOverBudget == true) {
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
