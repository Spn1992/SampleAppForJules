package com.mysmsapp.privatesms.feature.compose

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.ContactPage
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.SmsSignatureResolver
import com.mysmsapp.privatesms.core.designsystem.component.DualSimSelectorChip
import com.mysmsapp.privatesms.core.designsystem.component.SignaturePreviewRow
import com.mysmsapp.privatesms.core.designsystem.component.SimSelectorOption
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
    onAttachContactClick: (() -> Unit)? = null,
    showQuickReplyTemplates: Boolean = false,
    onToggleQuickReplyTemplates: (() -> Unit)? = null,
    onToggleSimpleCharacters: ((Boolean) -> Unit)? = null,
) {
    var attachMenuExpanded by remember { mutableStateOf(false) }
    val simOptions =
        remember(uiState.availableSims) {
            uiState.availableSims.map { SimSelectorOption(it.subscriptionId, it.chipLabel) }
        }
    val combinedBodyWithSignature =
        remember(uiState.body, uiState.activeSignature) {
            SmsSignatureResolver.applySignatureToBody(
                body = uiState.body,
                activeSignature = uiState.activeSignature,
            )
        }
    val showSimpleCharsChip =
        onToggleSimpleCharacters != null &&
            !uiState.isMmsMode &&
            (
                uiState.simpleCharactersEnabled ||
                    SimpleCharacterConverter.hasConvertibleNonGsm7Chars(combinedBodyWithSignature)
            )

    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        ) {
            DualSimSelectorChip(
                selectedSimLabel = uiState.selectedSimChipLabel,
                availableSims = simOptions,
                hasReadPhoneStatePermission = uiState.hasReadPhoneStatePermission,
                onSelectSim = onSelectSim,
                onRequestSimPermissionRationale = onRequestSimPermissionRationale,
                chipTestTag = ComposeTestTags.SIM_CHIP,
                borderColor = MaterialTheme.colorScheme.outline,
                contentColor = MaterialTheme.colorScheme.primary,
                labelStyle = MaterialTheme.typography.labelMedium,
            )

            Box {
                val hasSplitPickers =
                    onAttachVisualMediaClick != null ||
                        onAttachDocumentClick != null ||
                        onAttachContactClick != null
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
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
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
                    ComposeAttachPickerMenu(
                        expanded = attachMenuExpanded,
                        onDismissRequest = { attachMenuExpanded = false },
                        onFallbackAttachClick = onAttachClick,
                        onAttachVisualMediaClick = onAttachVisualMediaClick,
                        onAttachContactClick = onAttachContactClick,
                        onAttachDocumentClick = onAttachDocumentClick,
                    )
                }
            }

            if (onToggleQuickReplyTemplates != null && uiState.quickReplyTemplates.isNotEmpty()) {
                IconButton(
                    onClick = onToggleQuickReplyTemplates,
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics {
                                toggleableState =
                                    if (showQuickReplyTemplates) ToggleableState.On else ToggleableState.Off
                            }.testTag(ComposeTestTags.QUICK_REPLY_TOGGLE_BUTTON),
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

            if (showSimpleCharsChip) {
                val simpleCharsCd = stringResource(R.string.compose_simple_chars_cd)
                val colors = MaterialTheme.colorScheme
                FilterChip(
                    selected = uiState.simpleCharactersEnabled,
                    onClick = { onToggleSimpleCharacters.invoke(!uiState.simpleCharactersEnabled) },
                    label = {
                        Text(
                            text = stringResource(R.string.compose_simple_chars_label),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    },
                    leadingIcon =
                        if (uiState.simpleCharactersEnabled) {
                            {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(FilterChipDefaults.IconSize),
                                )
                            }
                        } else {
                            null
                        },
                    border =
                        FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = uiState.simpleCharactersEnabled,
                            borderColor = colors.outline,
                            selectedBorderColor = colors.primary,
                            selectedBorderWidth = 1.5.dp,
                        ),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = simpleCharsCd }
                            .testTag("compose_simple_chars_toggle"),
                )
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
    val segmentMetrics =
        if (effectiveMmsBudget == null && !uiState.isMmsMode) {
            remember(effectiveText) {
                SmsSegmentCounter.calculate(effectiveText)
            }
        } else {
            null
        }
    val statusCounterText =
        when {
            effectiveMmsBudget != null -> effectiveMmsBudget.formatBudgetLabel()
            uiState.isMmsMode -> stringResource(R.string.compose_group_mms_label)
            else -> segmentMetrics?.formatSummary().orEmpty()
        }
    val warningLevel = segmentMetrics?.let(::resolveSmsSegmentWarningLevel) ?: SmsSegmentWarningLevel.NONE
    val (counterColor, counterFontWeight) =
        resolveComposeStatusCounterStyle(
            isOverMmsBudget = effectiveMmsBudget?.isOverBudget == true,
            warningLevel = warningLevel,
        )
    Text(
        text = statusCounterText,
        modifier = Modifier.testTag(ComposeTestTags.SEGMENT_COUNTER),
        style = MaterialTheme.typography.bodySmall.copy(fontWeight = counterFontWeight),
        color = counterColor,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun resolveComposeStatusCounterStyle(
    isOverMmsBudget: Boolean,
    warningLevel: SmsSegmentWarningLevel,
): Pair<androidx.compose.ui.graphics.Color, FontWeight> {
    val colors = MaterialTheme.colorScheme
    val color =
        when {
            isOverMmsBudget -> colors.error
            warningLevel == SmsSegmentWarningLevel.UCS2 -> colors.error
            warningLevel == SmsSegmentWarningLevel.MULTIPART -> colors.tertiary
            else -> colors.onSurfaceVariant
        }
    val weight =
        if (isOverMmsBudget || warningLevel != SmsSegmentWarningLevel.NONE) {
            FontWeight.SemiBold
        } else {
            FontWeight.Normal
        }
    return color to weight
}

@Composable
internal fun ComposeSignatureSection(
    uiState: ComposeUiState,
    onToggleSignatureEnabled: ((Boolean) -> Unit)?,
) {
    val activeSig = uiState.activeSignature
    if (activeSig != null) {
        SignaturePreviewRow(
            previewText = stringResource(R.string.compose_signature_preview_format, activeSig),
            disableActionLabel = stringResource(R.string.compose_signature_hide_cta),
            previewTestTag = ComposeTestTags.SIGNATURE_PREVIEW,
            disableButtonTestTag = ComposeTestTags.SIGNATURE_TOGGLE_BUTTON,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            onDisableSignatureClick =
                onToggleSignatureEnabled?.let { toggle ->
                    { toggle(false) }
                },
        )
    } else if (uiState.hasConfiguredSignature && !uiState.isEditingScheduledSms && onToggleSignatureEnabled != null) {
        val showCd = stringResource(R.string.compose_signature_show_cd)
        Surface(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(ComposeTestTags.SIGNATURE_HIDDEN_ROW),
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.compose_signature_hidden_label),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = { onToggleSignatureEnabled(true) },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(ComposeTestTags.SIGNATURE_SHOW_BUTTON)
                            .semantics { contentDescription = showCd },
                ) {
                    Text(stringResource(R.string.compose_signature_show_action))
                }
            }
        }
    }
}

@Composable
internal fun ComposeAttachPickerMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    onFallbackAttachClick: () -> Unit,
    onAttachVisualMediaClick: (() -> Unit)?,
    onAttachContactClick: (() -> Unit)?,
    onAttachDocumentClick: (() -> Unit)?,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
    ) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.compose_attach_menu_media)) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Outlined.PhotoLibrary,
                    contentDescription = null,
                )
            },
            onClick = {
                onDismissRequest()
                (onAttachVisualMediaClick ?: onFallbackAttachClick).invoke()
            },
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag(ComposeTestTags.ATTACH_MENU_MEDIA),
        )
        if (onAttachContactClick != null) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.compose_attach_menu_contact)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.ContactPage,
                        contentDescription = null,
                    )
                },
                onClick = {
                    onDismissRequest()
                    onAttachContactClick()
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(ComposeTestTags.ATTACH_MENU_CONTACT),
            )
        }
        DropdownMenuItem(
            text = {
                Text(
                    if (onAttachContactClick != null) {
                        stringResource(R.string.compose_attach_menu_files)
                    } else {
                        stringResource(R.string.compose_attach_menu_files_fallback)
                    },
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Outlined.Description,
                    contentDescription = null,
                )
            },
            onClick = {
                onDismissRequest()
                (onAttachDocumentClick ?: onFallbackAttachClick).invoke()
            },
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag(ComposeTestTags.ATTACH_MENU_FILES),
        )
    }
}

@Composable
internal fun ComposeScheduleAttachmentsNote() {
    Text(
        text = stringResource(R.string.compose_schedule_unavailable_with_attachments),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(ComposeTestTags.SCHEDULE_ATTACHMENTS_NOTE)
                .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
internal fun ObserveComposeCompletionEffects(
    uiState: ComposeUiState,
    defaultSentConfirmation: String,
    defaultScheduledConfirmation: String,
    onMessageSent: () -> Unit,
    onMessageSentWithConfirmation: ((String) -> Unit)?,
    onMessageScheduled: (String) -> Unit,
) {
    LaunchedEffect(uiState.sentSuccessfully) {
        if (uiState.sentSuccessfully) {
            val confirmation = uiState.sentConfirmationMessage ?: uiState.statusMessage ?: defaultSentConfirmation
            if (onMessageSentWithConfirmation != null) {
                onMessageSentWithConfirmation(confirmation)
            } else {
                onMessageSent()
            }
        }
    }

    LaunchedEffect(uiState.scheduledSuccessfully) {
        if (uiState.scheduledSuccessfully) {
            onMessageScheduled(
                uiState.scheduledConfirmationMessage ?: uiState.statusMessage ?: defaultScheduledConfirmation,
            )
        }
    }
}
