package com.mysmsapp.privatesms.feature.compose

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.ContactPage
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Videocam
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.SmsSignatureResolver
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.AttachmentPickerMenuTestTags
import com.mysmsapp.privatesms.core.designsystem.component.DualSimSelectorChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.SignaturePreviewRow
import com.mysmsapp.privatesms.core.designsystem.component.SimSelectorOption
import com.mysmsapp.privatesms.core.designsystem.component.StagedAttachmentKind
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.telephony.SmsSegmentCounter
import com.mysmsapp.privatesms.core.telephony.SmsSimpleCharacterTransliterator
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftBudgetState
import com.mysmsapp.privatesms.core.telephony.mms.carrier.LongSmsToMmsConversionReason
import com.mysmsapp.privatesms.core.telephony.mms.carrier.LongSmsToMmsDecision

internal val ComposeAttachPickerMenuTestTags =
    AttachmentPickerMenuTestTags(
        media = ComposeTestTags.ATTACH_MENU_MEDIA,
        contact = ComposeTestTags.ATTACH_MENU_CONTACT,
        files = ComposeTestTags.ATTACH_MENU_FILES,
    )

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
    val simChipColors = rememberComposeSimChipColors(uiState)
    val showSimpleCharsChip =
        if (onToggleSimpleCharacters == null || uiState.isMmsMode) {
            false
        } else if (uiState.simpleCharactersEnabled) {
            true
        } else {
            val combinedBodyWithSignature =
                remember(uiState.body, uiState.activeSignature) {
                    SmsSignatureResolver.applySignatureToBody(
                        body = uiState.body,
                        activeSignature = uiState.activeSignature,
                    )
                }
            remember(combinedBodyWithSignature) {
                SmsSimpleCharacterTransliterator.hasConvertibleCharacters(combinedBodyWithSignature)
            }
        }

    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        ) {
            val controlsLocked = uiState.isSendCountdownActive
            DualSimSelectorChip(
                selectedSimLabel = uiState.selectedSimChipLabel,
                availableSims = if (controlsLocked) emptyList() else simOptions,
                hasReadPhoneStatePermission = uiState.hasReadPhoneStatePermission,
                onSelectSim = { subId -> if (!controlsLocked) onSelectSim(subId) },
                onRequestSimPermissionRationale = {
                    if (!controlsLocked) onRequestSimPermissionRationale()
                },
                chipTestTag = ComposeTestTags.SIM_CHIP,
                borderColor = simChipColors.borderColor,
                contentColor = simChipColors.contentColor,
                labelStyle = MaterialTheme.typography.labelMedium,
            )

            val attachControlsLocked = controlsLocked || uiState.isEditingScheduledSms
            ComposeAttachControlButton(
                enabled = !attachControlsLocked,
                attachMenuExpanded = attachMenuExpanded && !attachControlsLocked,
                onExpandChange = { attachMenuExpanded = it },
                onAttachClick = onAttachClick,
                onAttachVisualMediaClick = onAttachVisualMediaClick,
                onAttachContactClick = onAttachContactClick,
                onAttachDocumentClick = onAttachDocumentClick,
            )

            if (onToggleQuickReplyTemplates != null && uiState.quickReplyTemplates.isNotEmpty()) {
                IconButton(
                    onClick = onToggleQuickReplyTemplates,
                    enabled = !controlsLocked,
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
                PrivateSmsFilterChip(
                    selected = uiState.simpleCharactersEnabled,
                    enabled = !controlsLocked,
                    onClick = { onToggleSimpleCharacters?.invoke(!uiState.simpleCharactersEnabled) },
                    label = {
                        Text(
                            text = stringResource(R.string.compose_simple_chars_label),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    },
                    modifier =
                        Modifier
                            .semantics { contentDescription = simpleCharsCd }
                            .testTag(ComposeTestTags.SIMPLE_CHARS_TOGGLE),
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
            uiState.hasMultipleRecipients && !uiState.isMassSmsMode ->
                stringResource(R.string.compose_group_mms_label)
            uiState.isMmsMode -> stringResource(R.string.compose_mms_mode_label)
            else -> segmentMetrics?.formatUserSummary().orEmpty()
        }
    val warningLevel = segmentMetrics?.let(::resolveSmsSegmentWarningLevel) ?: SmsSegmentWarningLevel.NONE
    val (counterColor, counterFontWeight) =
        resolveComposeStatusCounterStyle(
            isOverMmsBudget = effectiveMmsBudget?.isOverBudget == true,
            warningLevel = warningLevel,
        )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = statusCounterText,
            modifier = Modifier.testTag(ComposeTestTags.SEGMENT_COUNTER),
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = counterFontWeight),
            color = counterColor,
        )
        if (segmentMetrics != null && segmentMetrics.charCount > 0) {
            Text(
                text =
                    stringResource(
                        R.string.compose_segment_remaining_format,
                        segmentMetrics.remainingInCurrentSegment,
                    ),
                modifier = Modifier.testTag(ComposeTestTags.SEGMENT_REMAINING_COUNTER),
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = counterFontWeight),
                color = counterColor,
            )
        }
    }
}

@Composable
internal fun resolveComposeStatusCounterStyle(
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
        when {
            isOverMmsBudget -> FontWeight.SemiBold
            warningLevel != SmsSegmentWarningLevel.NONE -> FontWeight.Medium
            else -> FontWeight.Normal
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
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        ) {
            FlowRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.compose_signature_hidden_label),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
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
internal fun ComposeScheduleSubjectNote() {
    Text(
        text = stringResource(R.string.compose_schedule_unavailable_with_subject),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(ComposeTestTags.SCHEDULE_SUBJECT_NOTE)
                .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
internal fun ComposeLongSmsAutoMmsRow(
    decision: LongSmsToMmsDecision? = null,
    onSendAsSmsClick: (() -> Unit)?,
) {
    val overrideCd = stringResource(R.string.compose_send_as_sms_override_cd)
    val segmentLimit = decision?.effectiveSegmentThreshold
    val lengthLimit = decision?.effectiveTextLengthThreshold
    val noteText =
        when {
            decision?.reason == LongSmsToMmsConversionReason.CUSTOM_SEGMENT_THRESHOLD && segmentLimit != null ->
                pluralStringResource(R.plurals.compose_long_sms_auto_mms_custom_segment_note, segmentLimit, segmentLimit)
            decision?.reason == LongSmsToMmsConversionReason.CARRIER_SEGMENT_THRESHOLD && segmentLimit != null ->
                pluralStringResource(R.plurals.compose_long_sms_auto_mms_carrier_segment_note, segmentLimit, segmentLimit)
            decision?.reason == LongSmsToMmsConversionReason.CARRIER_TEXT_LENGTH_THRESHOLD && lengthLimit != null ->
                pluralStringResource(R.plurals.compose_long_sms_auto_mms_carrier_length_note, lengthLimit, lengthLimit)
            else -> stringResource(R.string.compose_long_sms_auto_mms_note)
        }
    FlowRow(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(ComposeTestTags.LONG_SMS_AUTO_MMS_ROW),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = noteText,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier =
                Modifier
                    .testTag(ComposeTestTags.LONG_SMS_AUTO_MMS_NOTE)
                    .semantics { liveRegion = LiveRegionMode.Polite },
        )
        if (onSendAsSmsClick != null) {
            OutlinedButton(
                onClick = onSendAsSmsClick,
                shape = CircleShape,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(ComposeTestTags.FORCE_SMS_OVERRIDE_CHIP)
                        .semantics { contentDescription = overrideCd },
            ) {
                Text(
                    text = stringResource(R.string.compose_send_as_sms_override_cta),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

internal object ComposeReadOnlyAttachments {
    @Composable
    fun Strip(
        attachments: List<ScheduledMmsAttachmentSummary>,
        modifier: Modifier = Modifier,
    ) {
        val colors = MaterialTheme.colorScheme
        Row(
            modifier =
                modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(top = 4.dp, bottom = 2.dp)
                    .testTag(ComposeTestTags.ATTACHMENT_STRIP),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            attachments.forEachIndexed { index, attachment ->
                val chipIcon =
                    when (attachment.kind) {
                        StagedAttachmentKind.IMAGE -> Icons.Outlined.Image
                        StagedAttachmentKind.VCARD -> Icons.Outlined.ContactPage
                        StagedAttachmentKind.AUDIO -> Icons.Outlined.AudioFile
                        StagedAttachmentKind.VIDEO -> Icons.Outlined.Videocam
                        StagedAttachmentKind.FILE -> Icons.Outlined.Description
                    }
                Surface(
                    color = colors.surfaceContainerLow,
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
                    modifier =
                        Modifier
                            .heightIn(min = 56.dp)
                            .semantics(mergeDescendants = true) {}
                            .testTag(ComposeTestTags.scheduledAttachmentItem(index)),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = chipIcon,
                            contentDescription = null,
                            tint = colors.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        val fontScale = LocalDensity.current.fontScale
                        val chipTextMaxWidth = (140f * fontScale.coerceAtLeast(1f)).dp.coerceAtMost(240.dp)
                        Text(
                            text = attachment.displayName,
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurface,
                            maxLines = if (fontScale >= 1.5f) 2 else 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = chipTextMaxWidth),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ComposeMultiRecipientModeRow(
    uiState: ComposeUiState,
    onSelectMode: ((MultiRecipientSendMode) -> Unit)?,
    onSaveListClick: (() -> Unit)? = null,
) {
    if (!uiState.hasMultipleRecipients || uiState.isEditingScheduledSms) return
    val showModeChips = !uiState.hasAnyAttachments
    val showSaveList = onSaveListClick != null && uiState.canSaveRecipientList
    if (!showModeChips && !showSaveList) return
    val effectiveMode = uiState.effectiveMultiRecipientSendMode
    val massSmsEnabled = !uiState.hasSubject
    val saveListCd = stringResource(R.string.compose_save_list_cd)
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(ComposeTestTags.MULTI_RECIPIENT_MODE_ROW),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            if (showModeChips) {
                FlowRow(
                    modifier = Modifier.selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                ) {
                    PrivateSmsFilterChip(
                        selected = effectiveMode == MultiRecipientSendMode.GROUP_MMS,
                        enabled = uiState.isCarrierGroupMmsEnabled && !uiState.isSendCountdownActive,
                        onClick = { onSelectMode?.invoke(MultiRecipientSendMode.GROUP_MMS) },
                        role = Role.RadioButton,
                        label = {
                            Text(
                                text = stringResource(R.string.compose_group_mms_mode_label),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        },
                        modifier = Modifier.testTag(ComposeTestTags.GROUP_MMS_MODE_CHIP),
                    )
                    PrivateSmsFilterChip(
                        selected = effectiveMode == MultiRecipientSendMode.MASS_SMS,
                        enabled = massSmsEnabled && !uiState.isSendCountdownActive,
                        onClick = { onSelectMode?.invoke(MultiRecipientSendMode.MASS_SMS) },
                        role = Role.RadioButton,
                        label = {
                            Text(
                                text = stringResource(R.string.compose_mass_sms_mode_label),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        },
                        modifier = Modifier.testTag(ComposeTestTags.MASS_SMS_MODE_CHIP),
                    )
                }
            }
            if (showSaveList) {
                OutlinedButton(
                    onClick = onSaveListClick,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(ComposeTestTags.SAVE_LIST_BUTTON)
                            .semantics { contentDescription = saveListCd },
                ) {
                    Text(
                        text = stringResource(R.string.compose_save_list_cta),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
        if (showModeChips && uiState.hasSubject) {
            Text(
                text = stringResource(R.string.compose_subject_requires_mms_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(ComposeTestTags.SUBJECT_REQUIRES_MMS_NOTE)
                        .semantics { liveRegion = LiveRegionMode.Polite },
            )
        } else if (showModeChips && !uiState.isCarrierGroupMmsEnabled) {
            Text(
                text = stringResource(R.string.compose_group_mms_carrier_disabled_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(ComposeTestTags.GROUP_MMS_CARRIER_DISABLED_NOTE)
                        .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

@Composable
internal fun ComposeSendActionButton(
    uiState: ComposeUiState,
    onSendClick: () -> Unit,
    onScheduleLongPress: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val actionColors = LocalPrivateSmsExtendedColors.current.primaryAction
    val scheme = MaterialTheme.colorScheme
    val containerColor =
        if (uiState.canSend) {
            actionColors.container
        } else {
            scheme.onSurface.copy(alpha = 0.12f)
        }
    val contentColor =
        if (uiState.canSend) {
            actionColors.content
        } else {
            scheme.onSurface.copy(alpha = 0.38f)
        }
    val scheduleLongPressLabel = stringResource(R.string.compose_send_long_press_schedule_label)

    Surface(
        shape = CircleShape,
        color = containerColor,
        contentColor = contentColor,
        modifier =
            modifier
                .heightIn(min = 48.dp)
                .combinedClickable(
                    enabled = uiState.canSend,
                    role = Role.Button,
                    onClick = onSendClick,
                    onLongClickLabel = if (uiState.canSchedule) scheduleLongPressLabel else null,
                    onLongClick = if (uiState.canSchedule) onScheduleLongPress else null,
                ).testTag(ComposeTestTags.SEND_BUTTON),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (uiState.isSending) {
                AccessibleProgressIndicator(
                    contentDescription = stringResource(R.string.compose_sending_progress_cd),
                    variant = AccessibleProgressIndicatorVariant.Circular,
                    strokeWidth = 2.dp,
                    modifier =
                        Modifier
                            .padding(end = 8.dp)
                            .size(18.dp)
                            .testTag(ComposeTestTags.SEND_LOADING_INDICATOR),
                )
                Text(
                    text = stringResource(R.string.compose_sending_label),
                    style = MaterialTheme.typography.labelLarge,
                )
            } else if (uiState.isSendCountdownActive) {
                val remaining = (uiState.pendingSmsSendCountdownSeconds ?: 1).coerceAtLeast(1)
                Text(
                    text =
                        pluralStringResource(
                            R.plurals.compose_send_delay_button_label,
                            remaining,
                            remaining,
                        ),
                    style = MaterialTheme.typography.labelLarge,
                )
            } else {
                Text(
                    text =
                        stringResource(
                            if (uiState.isMmsMode) R.string.compose_send_mms_cta else R.string.compose_send_sms_cta,
                        ),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@Composable
internal fun ObserveComposeCompletionEffects(
    uiState: ComposeUiState,
    defaultSentConfirmation: String,
    defaultScheduledConfirmation: String,
    onMessageSent: (String) -> Unit,
    onMessageSentWithConfirmation: ((String) -> Unit)?,
    onMessageScheduled: (String) -> Unit,
) {
    val resolvedSentConfirmation =
        uiState.sentConfirmationText?.asString()
            ?: uiState.sentConfirmationMessage
            ?: uiState.statusText?.asString()
            ?: uiState.statusMessage
            ?: defaultSentConfirmation
    val resolvedScheduledConfirmation =
        uiState.scheduledConfirmationText?.asString()
            ?: uiState.scheduledConfirmationMessage
            ?: uiState.statusText?.asString()
            ?: uiState.statusMessage
            ?: defaultScheduledConfirmation

    LaunchedEffect(uiState.sentSuccessfully) {
        if (uiState.sentSuccessfully) {
            if (onMessageSentWithConfirmation != null) {
                onMessageSentWithConfirmation(resolvedSentConfirmation)
            } else {
                onMessageSent(resolvedSentConfirmation)
            }
        }
    }

    LaunchedEffect(uiState.scheduledSuccessfully) {
        if (uiState.scheduledSuccessfully) {
            onMessageScheduled(resolvedScheduledConfirmation)
        }
    }
}
