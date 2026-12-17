package com.mysmsapp.privatesms.feature.compose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.DualSimSelectorChip
import com.mysmsapp.privatesms.core.designsystem.component.SimSelectorOption
import com.mysmsapp.privatesms.core.designsystem.component.SplitAttachPickerMenu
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
    showQuickReplyTemplates: Boolean = false,
    onToggleQuickReplyTemplates: (() -> Unit)? = null,
) {
    var attachMenuExpanded by remember { mutableStateOf(false) }
    val simOptions =
        remember(uiState.availableSims) {
            uiState.availableSims.map { SimSelectorOption(it.subscriptionId, it.chipLabel) }
        }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DualSimSelectorChip(
                selectedSimLabel = uiState.selectedSimChipLabel,
                availableSims = simOptions,
                hasReadPhoneStatePermission = uiState.hasReadPhoneStatePermission,
                onSelectSim = onSelectSim,
                onRequestSimPermissionRationale = onRequestSimPermissionRationale,
                chipTestTag = ComposeTestTags.SIM_CHIP,
                borderColor = MaterialTheme.colorScheme.outlineVariant,
                contentColor = MaterialTheme.colorScheme.primary,
                labelStyle = MaterialTheme.typography.labelMedium,
            )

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
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AttachFile,
                        contentDescription = stringResource(R.string.compose_attach_media_cd),
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.size(4.dp))
                    Text(
                        text = stringResource(R.string.compose_attach_cta),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }

                if (hasSplitPickers) {
                    SplitAttachPickerMenu(
                        expanded = attachMenuExpanded,
                        onDismissRequest = { attachMenuExpanded = false },
                        onFallbackAttachClick = onAttachClick,
                        onAttachVisualMediaClick = onAttachVisualMediaClick,
                        onAttachDocumentClick = onAttachDocumentClick,
                        mediaItemTestTag = ComposeTestTags.ATTACH_MENU_MEDIA,
                        filesItemTestTag = ComposeTestTags.ATTACH_MENU_FILES,
                    )
                }
            }

            if (onToggleQuickReplyTemplates != null && uiState.quickReplyTemplates.isNotEmpty()) {
                IconButton(
                    onClick = onToggleQuickReplyTemplates,
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag(ComposeTestTags.QUICK_REPLY_TOGGLE_BUTTON),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Bolt,
                        contentDescription = stringResource(R.string.compose_templates_toggle_cd),
                        tint =
                            if (showQuickReplyTemplates) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                    )
                }
            }
        }

        ComposeStatusCounter(uiState = uiState)
    }
}

@Composable
private fun ComposeStatusCounter(uiState: ComposeUiState) {
    val effectiveText = uiState.effectiveBodyWithSignature
    val effectiveMmsBudget =
        if (uiState.pendingAttachments.isNotEmpty()) {
            uiState.mmsBudget?.withTextBody(effectiveText) ?: remember(uiState.pendingAttachments, effectiveText) {
                MmsDraftBudgetState.fromFallbackSizes(
                    attachments = uiState.pendingAttachments,
                    textBody = effectiveText,
                )
            }
        } else {
            null
        }
    val statusCounterText =
        when {
            effectiveMmsBudget != null -> effectiveMmsBudget.formatBudgetLabel()
            uiState.isMmsMode -> stringResource(R.string.compose_group_mms_label)
            else -> {
                val segmentMetrics =
                    remember(effectiveText) {
                        SmsSegmentCounter.calculate(effectiveText)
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
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
    )
}
