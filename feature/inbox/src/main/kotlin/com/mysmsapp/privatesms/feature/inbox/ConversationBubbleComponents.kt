@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Done
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.SimCard
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveReflowChip
import com.mysmsapp.privatesms.core.designsystem.component.PoliteStatusAnnouncement
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsBubbleActionChipDefaults
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsInteractiveTonalSurface
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.SimChipColors
import com.mysmsapp.privatesms.core.designsystem.component.SimColorResolver
import com.mysmsapp.privatesms.core.designsystem.component.accessibleLabelWithContext
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.SmsDeliveryReportStatus
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsUiErrorState
import com.mysmsapp.privatesms.intelligence.extractors.ReferenceCodeKind
import kotlinx.coroutines.delay

@Composable
private fun resolveMmsErrorTitle(error: MmsUiErrorState): String =
    if (error.titleResId != 0) {
        stringResource(error.titleResId)
    } else {
        error.title
    }

@Composable
private fun resolveMmsErrorMessage(error: MmsUiErrorState): String =
    if (error.messageResId != 0) {
        if (error.messageFormatArgs.isEmpty()) {
            stringResource(error.messageResId)
        } else {
            stringResource(error.messageResId, *error.messageFormatArgs.toTypedArray())
        }
    } else {
        error.userMessage
    }

@Composable
internal fun IncomingMmsDownloadStatusCard(
    mmsMeta: MmsMessageMeta,
    shape: Shape,
    onRetryMmsDownload: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val isDownloading = mmsMeta.downloadState == MmsDownloadState.DOWNLOADING
    val errorState = mmsMeta.errorState
    val canRetry = !isDownloading && (errorState?.canRetry ?: true)
    val sizeText = formatAttachmentSizeText(mmsMeta.messageSizeBytes)
    val simText =
        mmsMeta.simLabel
            ?.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.inbox_mms_default_sim)
    val cardTitle =
        when {
            isDownloading -> stringResource(R.string.inbox_mms_downloading_title)
            errorState != null -> resolveMmsErrorTitle(errorState)
            else -> stringResource(R.string.inbox_mms_download_incomplete_title)
        }
    val cardDescription =
        when {
            isDownloading ->
                if (sizeText != null) {
                    stringResource(R.string.inbox_mms_downloading_with_size, sizeText)
                } else {
                    stringResource(R.string.inbox_mms_downloading_generic)
                }
            errorState != null -> resolveMmsErrorMessage(errorState)
            sizeText != null -> stringResource(R.string.inbox_mms_enable_data_with_size, simText, sizeText)
            else -> stringResource(R.string.inbox_mms_enable_data_generic, simText)
        }
    val buttonLabel =
        if (isDownloading) {
            stringResource(R.string.inbox_mms_downloading_cta)
        } else {
            stringResource(R.string.inbox_retry_cta)
        }

    Surface(
        color = colors.errorContainer,
        shape = shape,
        border = BorderStroke(1.dp, colors.error),
        modifier =
            Modifier
                .widthIn(max = 315.dp)
                .testTag("mms_download_failed_bubble_${mmsMeta.mmsId}"),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier =
                    Modifier.semantics(mergeDescendants = true) {
                        liveRegion = LiveRegionMode.Polite
                    },
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    imageVector = Icons.Outlined.WarningAmber,
                    contentDescription = null,
                    tint = colors.error,
                    modifier =
                        Modifier
                            .size(22.dp)
                            .padding(top = 1.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = cardTitle,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.onErrorContainer,
                    )
                    Text(
                        text = cardDescription,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onErrorContainer.copy(alpha = 0.92f),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                PrivateSmsOutlinedButton(
                    onClick = onRetryMmsDownload,
                    enabled = canRetry,
                    isError = true,
                    shape = CircleShape,
                    colors =
                        ButtonDefaults.outlinedButtonColors(
                            containerColor = colors.surfaceContainerLowest.copy(alpha = 0.85f),
                            contentColor = colors.error,
                            disabledContentColor = colors.onErrorContainer.copy(alpha = 0.7f),
                        ),
                    modifier =
                        Modifier
                            .widthIn(min = 84.dp)
                            .testTag("retry_mms_download_${mmsMeta.mmsId}"),
                ) {
                    Text(
                        text = buttonLabel,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
            }
        }
    }
}

@Composable
internal fun IncomingBubbleFooter(
    item: EvaluatedSmsMessage,
    isHighlighted: Boolean,
    isStarred: Boolean,
    isOtpMessage: Boolean,
    extractedOtpCode: String?,
    otpCopied: Boolean,
    metaColor: Color,
    onCopyOtpClick: (String) -> Unit,
    simLabel: String? = null,
    simIconTint: Int? = null,
    simSlotIndex: Int? = null,
    bubbleContainerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    resolvedSimColors: SimChipColors? = null,
) {
    val colors = MaterialTheme.colorScheme
    val isDarkTheme = colors.surface.luminance() < 0.5f
    val trimmedSimLabel = simLabel.orEmpty().trim()
    val incomingSimColors =
        if (trimmedSimLabel.isEmpty()) {
            null
        } else {
            resolvedSimColors
                ?: InboxSimColorResolver.resolveBubbleSimColors(
                    simLabel = trimmedSimLabel,
                    simIconTint = simIconTint,
                    simSlotIndex = simSlotIndex,
                    surfaceColor = bubbleContainerColor,
                    isDarkTheme = isDarkTheme,
                )
        }
    val hasTrailingMeta = item.sms.formattedTime.isNotBlank() || isStarred || incomingSimColors != null

    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement =
            if (isHighlighted && !isOtpMessage) {
                Arrangement.End
            } else {
                Arrangement.SpaceBetween
            },
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        if (isOtpMessage && extractedOtpCode != null) {
            IncomingOtpCopyChip(
                messageId = item.sms.messageId,
                otpCode = extractedOtpCode,
                otpCopied = otpCopied,
                onClick = { onCopyOtpClick(extractedOtpCode) },
                modifier = if (hasTrailingMeta) Modifier.padding(end = 12.dp) else Modifier,
            )
        } else if (!isHighlighted) {
            Surface(
                color = colors.surfaceContainerLowest.copy(alpha = 0.85f),
                shape = CircleShape,
                border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
                modifier = if (hasTrailingMeta) Modifier.padding(end = 12.dp) else Modifier,
            ) {
                Text(
                    text = item.decision.category.displayName,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            IncomingSimIndicatorBadge(
                messageId = item.sms.messageId,
                simLabel = trimmedSimLabel,
                simColors = incomingSimColors,
                bubbleContainerColor = bubbleContainerColor,
            )
            if (isStarred) {
                Icon(
                    imageVector = Icons.Filled.Star,
                    contentDescription = stringResource(R.string.inbox_starred_message_cd),
                    tint = LocalPrivateSmsExtendedColors.current.starAccent,
                    modifier =
                        Modifier
                            .size(15.dp)
                            .testTag("starred_indicator_${item.sms.messageId}"),
                )
            }
            if (item.sms.formattedTime.isNotBlank()) {
                Text(
                    text = item.sms.formattedTime,
                    style = MaterialTheme.typography.labelSmall,
                    color = metaColor,
                )
            }
        }
    }
}

@Composable
private fun IncomingSimIndicatorBadge(
    messageId: String,
    simLabel: String,
    simColors: SimChipColors?,
    bubbleContainerColor: Color,
) {
    if (simColors == null || simLabel.isEmpty()) return
    val borderColor =
        SimColorResolver.ensureContrast(
            foreground = simColors.borderColor,
            background = bubbleContainerColor,
            minContrastRatio = SimColorResolver.MIN_BORDER_CONTRAST_RATIO,
            fallback = LocalPrivateSmsExtendedColors.current.controlBorder,
        )
    Surface(
        color = simColors.containerColor,
        shape = CircleShape,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier.testTag("incoming_sim_indicator_$messageId"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.SimCard,
                contentDescription = null,
                tint = simColors.iconTintColor,
                modifier = Modifier.size(12.dp),
            )
            Text(
                text = simLabel,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = simColors.contentColor,
            )
        }
    }
}

@Composable
internal fun IncomingOtpCopyChip(
    messageId: String,
    otpCode: String,
    otpCopied: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val copiedLabel = stringResource(R.string.inbox_otp_copied_format, otpCode)
    val copyLabel = stringResource(R.string.inbox_otp_copy_format, otpCode)
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PrivateSmsInteractiveTonalSurface(
            shape = CircleShape,
            modifier =
                Modifier
                    .clickable(role = Role.Button, onClick = onClick)
                    .testTag("copy_otp_chip_$messageId"),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.ContentCopy,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = if (otpCopied) copiedLabel else copyLabel,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.primary,
                )
            }
        }
        PoliteStatusAnnouncement(
            announcement = if (otpCopied) copiedLabel else "",
            modifier = Modifier.testTag("copy_otp_chip_status_$messageId"),
        )
    }
}

@Composable
@Suppress("LongParameterList", "CyclomaticComplexMethod")
internal fun OutboundFailedFooter(
    messageId: String,
    meta: OutboundMessageMeta,
    mmsMeta: MmsMessageMeta?,
    onRetryClick: () -> Unit,
    bubbleContainerColor: Color = MaterialTheme.colorScheme.errorContainer,
    resolvedSimColors: SimChipColors? = null,
    availableSims: List<ActiveSimSlot> = emptyList(),
    onRetryWithSimClick: ((Int) -> Unit)? = null,
    onEditClick: (() -> Unit)? = null,
    onDeleteClick: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val isDarkTheme = colors.surface.luminance() < 0.5f
    val mmsError = mmsMeta?.errorState
    val smsFailureReasonText =
        meta.smsFailureDetails
            ?.takeIf { it.messageResId != 0 }
            ?.let { stringResource(it.messageResId) }
    val failureDetailText =
        when {
            mmsError != null -> resolveMmsErrorMessage(mmsError)
            smsFailureReasonText != null -> smsFailureReasonText
            else -> null
        }
    val simLabel = meta.simLabel?.takeIf { it.isNotBlank() }
    val effectiveSimColors =
        simLabel?.let { label ->
            resolvedSimColors
                ?: InboxSimColorResolver.resolveBubbleSimColors(
                    simLabel = label,
                    simIconTint = meta.simIconTint,
                    simSlotIndex = meta.simSlotIndex,
                    surfaceColor = bubbleContainerColor,
                    isDarkTheme = isDarkTheme,
                )
        }
    val simTextColor =
        InboxSimColorResolver.resolveContrastTextColor(
            simColors = effectiveSimColors,
            bubbleContainerColor = bubbleContainerColor,
            fallback = colors.onErrorContainer,
        )
    val alternateSim =
        if (availableSims.size > 1 && onRetryWithSimClick != null) {
            availableSims.firstOrNull { it.subscriptionId != meta.subscriptionId }
        } else {
            null
        }
    val effectiveEditClick = if (mmsMeta == null) onEditClick else null
    val hasExtraActions = alternateSim != null || effectiveEditClick != null || onDeleteClick != null
    val defaultFailedLabel = stringResource(R.string.inbox_failed_to_send)
    val failedTitle = mmsError?.let { resolveMmsErrorTitle(it) } ?: defaultFailedLabel
    val failedLabel =
        buildAnnotatedString {
            append(failedTitle)
            if (simLabel != null) {
                append(" · ")
                withStyle(
                    SpanStyle(
                        color = simTextColor,
                        fontWeight = FontWeight.SemiBold,
                    ),
                ) {
                    append(simLabel)
                }
            }
        }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (failureDetailText != null) {
            Text(
                text = failureDetailText,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onErrorContainer,
                modifier = Modifier.testTag("outbound_failed_reason_$messageId"),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = Icons.Outlined.ErrorOutline,
                    contentDescription = null,
                    tint = colors.error,
                    modifier = Modifier.size(18.dp),
                )
                if (simLabel != null) {
                    Icon(
                        imageVector = Icons.Outlined.SimCard,
                        contentDescription = null,
                        tint = simTextColor,
                        modifier =
                            Modifier
                                .size(13.dp)
                                .testTag("outbound_failed_sim_indicator_$messageId"),
                    )
                }
                Text(
                    text = failedLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onErrorContainer,
                )
            }

            if (!hasExtraActions) {
                Spacer(modifier = Modifier.width(8.dp))
                OutboundFailedRetryButton(
                    messageId = messageId,
                    enabled = mmsError?.canRetry ?: true,
                    onRetryClick = onRetryClick,
                )
            }
        }

        if (hasExtraActions) {
            OutboundFailedActionRow(
                messageId = messageId,
                canRetry = mmsError?.canRetry ?: true,
                alternateSim = alternateSim,
                onRetryClick = onRetryClick,
                onRetryWithSimClick = onRetryWithSimClick,
                onEditClick = effectiveEditClick,
                onDeleteClick = onDeleteClick,
            )
        }
    }
}

@Composable
private fun OutboundFailedRetryButton(
    messageId: String,
    enabled: Boolean,
    onRetryClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    PrivateSmsOutlinedButton(
        onClick = onRetryClick,
        enabled = enabled,
        isError = true,
        shape = CircleShape,
        colors =
            ButtonDefaults.outlinedButtonColors(
                containerColor = colors.surfaceContainerLowest.copy(alpha = 0.85f),
                contentColor = colors.error,
            ),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
        modifier =
            Modifier
                .widthIn(min = 64.dp)
                .testTag("retry_sms_$messageId"),
    ) {
        Text(
            text = stringResource(R.string.inbox_retry_cta),
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
        )
    }
}

@Composable
@Suppress("LongParameterList")
internal fun OutboundFailedActionRow(
    messageId: String,
    canRetry: Boolean,
    alternateSim: ActiveSimSlot?,
    onRetryClick: () -> Unit,
    onRetryWithSimClick: ((Int) -> Unit)?,
    onEditClick: (() -> Unit)?,
    onDeleteClick: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        OutboundFailedRetryButton(
            messageId = messageId,
            enabled = canRetry,
            onRetryClick = onRetryClick,
        )
        if (onEditClick != null) {
            val editCd = stringResource(R.string.inbox_edit_failed_cd)
            TextButton(
                onClick = onEditClick,
                enabled = canRetry,
                colors = ButtonDefaults.textButtonColors(contentColor = colors.error),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = editCd }
                        .testTag("edit_failed_sms_$messageId"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Edit,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.inbox_edit_failed_cta),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                )
            }
        }
        if (alternateSim != null && onRetryWithSimClick != null) {
            val altSimCd = stringResource(R.string.inbox_retry_alternate_sim_cd, alternateSim.chipLabel)
            PrivateSmsOutlinedButton(
                onClick = { onRetryWithSimClick(alternateSim.subscriptionId) },
                enabled = canRetry,
                isError = true,
                shape = CircleShape,
                colors =
                    ButtonDefaults.outlinedButtonColors(
                        containerColor = colors.surfaceContainerLowest.copy(alpha = 0.85f),
                        contentColor = colors.error,
                    ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier =
                    Modifier
                        .semantics { contentDescription = altSimCd }
                        .testTag("retry_sms_alt_sim_$messageId"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.SimCard,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.inbox_retry_alternate_sim_cta, alternateSim.chipLabel),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                )
            }
        }
        if (onDeleteClick != null) {
            val deleteCd = stringResource(R.string.inbox_delete_failed_cd)
            TextButton(
                onClick = onDeleteClick,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = deleteCd }
                        .testTag("delete_failed_sms_$messageId"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = null,
                    tint = colors.error,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.inbox_delete_failed_cta),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.error,
                )
            }
        }
    }
}

private data class OutboundDeliveryIndicatorSpec(
    val label: String,
    val icon: ImageVector,
    val contentDescription: String,
    val isError: Boolean = false,
)

@Composable
private fun resolveOutboundDeliveryIndicator(meta: OutboundMessageMeta): OutboundDeliveryIndicatorSpec =
    when (meta.status) {
        OutboundMessageStatus.SENDING ->
            OutboundDeliveryIndicatorSpec(
                label = stringResource(R.string.inbox_status_sending),
                icon = Icons.Outlined.Schedule,
                contentDescription = stringResource(R.string.inbox_status_sending_cd),
            )
        OutboundMessageStatus.FAILED ->
            OutboundDeliveryIndicatorSpec(
                label = stringResource(R.string.inbox_failed_to_send),
                icon = Icons.Outlined.ErrorOutline,
                contentDescription = stringResource(R.string.inbox_failed_to_send),
                isError = true,
            )
        OutboundMessageStatus.SENT ->
            when (meta.deliveryReportStatus) {
                SmsDeliveryReportStatus.DELIVERED ->
                    OutboundDeliveryIndicatorSpec(
                        label = stringResource(R.string.inbox_status_delivered),
                        icon = Icons.Outlined.DoneAll,
                        contentDescription = stringResource(R.string.inbox_status_delivered_cd),
                    )
                SmsDeliveryReportStatus.PENDING ->
                    OutboundDeliveryIndicatorSpec(
                        label = stringResource(R.string.inbox_status_sent_pending),
                        icon = Icons.Outlined.Done,
                        contentDescription = stringResource(R.string.inbox_status_sent_pending_cd),
                    )
                SmsDeliveryReportStatus.FAILED ->
                    OutboundDeliveryIndicatorSpec(
                        label = stringResource(R.string.inbox_status_delivery_failed),
                        icon = Icons.Outlined.ErrorOutline,
                        contentDescription = stringResource(R.string.inbox_status_delivery_failed),
                        isError = true,
                    )
                SmsDeliveryReportStatus.NONE ->
                    OutboundDeliveryIndicatorSpec(
                        label = stringResource(R.string.inbox_status_sent),
                        icon = Icons.Outlined.Done,
                        contentDescription = stringResource(R.string.inbox_status_sent_cd),
                    )
            }
    }

@Composable
internal fun OutboundSentFooter(
    item: EvaluatedSmsMessage,
    meta: OutboundMessageMeta,
    isStarred: Boolean,
    metaColor: Color,
    bubbleContainerColor: Color = LocalPrivateSmsExtendedColors.current.prominentContainer.container,
    resolvedSimColors: SimChipColors? = null,
) {
    val colors = MaterialTheme.colorScheme
    val isDarkTheme = colors.surface.luminance() < 0.5f
    val deliverySpec = resolveOutboundDeliveryIndicator(meta)
    val baseTextColor = if (deliverySpec.isError) colors.onErrorContainer else metaColor
    val simLabel = meta.simLabel?.takeIf { it.isNotBlank() }
    val effectiveSimColors =
        simLabel?.let { label ->
            resolvedSimColors
                ?: InboxSimColorResolver.resolveBubbleSimColors(
                    simLabel = label,
                    simIconTint = meta.simIconTint,
                    simSlotIndex = meta.simSlotIndex,
                    surfaceColor = bubbleContainerColor,
                    isDarkTheme = isDarkTheme,
                )
        }
    val simTextColor =
        if (deliverySpec.isError) {
            colors.onErrorContainer
        } else {
            InboxSimColorResolver.resolveContrastTextColor(
                simColors = effectiveSimColors,
                bubbleContainerColor = bubbleContainerColor,
                fallback = baseTextColor,
            )
        }
    val annotatedMeta =
        buildAnnotatedString {
            var hasPrefix = false
            if (item.sms.formattedTime.isNotBlank()) {
                append(item.sms.formattedTime)
                hasPrefix = true
            }
            if (simLabel != null) {
                if (hasPrefix) append(" · ")
                withStyle(
                    SpanStyle(
                        color = simTextColor,
                        fontWeight = FontWeight.SemiBold,
                    ),
                ) {
                    append(simLabel)
                }
                hasPrefix = true
            }
            if (hasPrefix) append(" · ")
            append(deliverySpec.label)
        }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isStarred) {
            Icon(
                imageVector = Icons.Filled.Star,
                contentDescription = stringResource(R.string.inbox_starred_message_cd),
                tint = colors.onPrimaryContainer,
                modifier =
                    Modifier
                        .padding(end = 4.dp)
                        .size(14.dp)
                        .testTag("starred_indicator_${item.sms.messageId}"),
            )
        }
        if (deliverySpec.isError) {
            Surface(
                color = colors.errorContainer,
                shape = CircleShape,
                border = if (isDarkTheme) BorderStroke(1.dp, colors.error) else null,
                modifier =
                    Modifier
                        .weight(1f, fill = false)
                        .testTag("delivery_error_pill_${item.sms.messageId}"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutboundSentDeliveryMetadataContent(
                        messageId = item.sms.messageId,
                        simLabel = simLabel,
                        simTextColor = simTextColor,
                        annotatedMeta = annotatedMeta,
                        baseTextColor = baseTextColor,
                        deliverySpec = deliverySpec,
                        textModifier = Modifier.weight(1f, fill = false),
                    )
                }
            }
        } else {
            OutboundSentDeliveryMetadataContent(
                messageId = item.sms.messageId,
                simLabel = simLabel,
                simTextColor = simTextColor,
                annotatedMeta = annotatedMeta,
                baseTextColor = baseTextColor,
                deliverySpec = deliverySpec,
            )
        }
    }
}

@Composable
private fun RowScope.OutboundSentDeliveryMetadataContent(
    messageId: String,
    simLabel: String?,
    simTextColor: Color,
    annotatedMeta: AnnotatedString,
    baseTextColor: Color,
    deliverySpec: OutboundDeliveryIndicatorSpec,
    textModifier: Modifier = Modifier,
) {
    if (simLabel != null) {
        Icon(
            imageVector = Icons.Outlined.SimCard,
            contentDescription = null,
            tint = simTextColor,
            modifier =
                Modifier
                    .padding(end = 3.dp)
                    .size(13.dp)
                    .testTag("outbound_sim_indicator_$messageId"),
        )
    }
    Text(
        text = annotatedMeta,
        style = MaterialTheme.typography.labelSmall,
        color = baseTextColor,
        modifier = textModifier,
    )
    Icon(
        imageVector = deliverySpec.icon,
        contentDescription = null,
        tint = baseTextColor,
        modifier =
            Modifier
                .padding(start = 4.dp)
                .size(14.dp)
                .testTag("delivery_status_indicator_$messageId"),
    )
}

internal fun outboundBubbleBorder(
    isHighlighted: Boolean,
    isFailed: Boolean,
    colors: ColorScheme,
): BorderStroke? =
    when {
        isHighlighted -> BorderStroke(2.dp, colors.primary)
        isFailed -> BorderStroke(1.dp, colors.error)
        else -> null
    }

internal fun outboundBubbleWidthModifier(
    isFailed: Boolean,
    hasMmsParts: Boolean,
): Modifier =
    when {
        isFailed -> Modifier
        hasMmsParts -> Modifier.fillMaxWidth()
        else -> Modifier.width(IntrinsicSize.Max)
    }

private const val REFERENCE_CODE_COPIED_FEEDBACK_MS = 2_500L

@Composable
internal fun MessageEntityActionChipsRow(
    messageId: String,
    candidates: MessageActionChipCandidates,
    isOutbound: Boolean,
    onAddToCalendarClick: (ExtractedCalendarEvent) -> Unit,
    onOpenInMapsClick: (String) -> Unit,
    modifier: Modifier = Modifier,
    onCopyReferenceCodeClick: (ExtractedReferenceCode) -> Boolean = { false },
) {
    if (candidates.isEmpty) return
    val chipColors = PrivateSmsBubbleActionChipDefaults.colors(isOutbound = isOutbound)
    val containerColor = chipColors.containerColor
    val contentColor = chipColors.contentColor
    val borderStroke = chipColors.borderStroke()

    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        candidates.referenceCode?.let { ref ->
            var copied by remember(messageId, ref.code) { mutableStateOf(false) }
            LaunchedEffect(copied, ref.code) {
                if (copied) {
                    delay(REFERENCE_CODE_COPIED_FEEDBACK_MS)
                    copied = false
                }
            }
            val label = referenceCodeChipLabel(kind = ref.kind, code = ref.code, copied = copied)
            Row(verticalAlignment = Alignment.CenterVertically) {
                BubbleEntityActionChip(
                    label = label,
                    supplementalContext = null,
                    icon = if (copied) Icons.Outlined.Done else Icons.Outlined.ContentCopy,
                    containerColor = containerColor,
                    contentColor = contentColor,
                    border = borderStroke,
                    testTagValue = "copy_reference_code_chip_$messageId",
                    onClick = {
                        copied = onCopyReferenceCodeClick(ref)
                    },
                )
                PoliteStatusAnnouncement(
                    announcement = if (copied) label else "",
                    modifier = Modifier.testTag("copy_reference_code_chip_status_$messageId"),
                )
            }
        }
        candidates.calendarEvent?.let { event ->
            val label = stringResource(R.string.inbox_action_chip_add_to_calendar)
            val description = stringResource(R.string.inbox_action_chip_add_to_calendar_cd, event.matchedText)
            BubbleEntityActionChip(
                label = label,
                supplementalContext = null,
                contentDescriptionOverride = description,
                icon = Icons.Outlined.Event,
                containerColor = containerColor,
                contentColor = contentColor,
                border = borderStroke,
                testTagValue = "add_to_calendar_chip_$messageId",
                onClick = { onAddToCalendarClick(event) },
            )
        }
        candidates.streetAddress?.let { address ->
            val label = stringResource(R.string.inbox_action_chip_open_in_maps)
            val context = stringResource(R.string.inbox_action_chip_open_in_maps_cd, address.query)
            BubbleEntityActionChip(
                label = label,
                supplementalContext = context,
                icon = Icons.Outlined.LocationOn,
                containerColor = containerColor,
                contentColor = contentColor,
                border = borderStroke,
                testTagValue = "open_in_maps_chip_$messageId",
                onClick = { onOpenInMapsClick(address.query) },
            )
        }
    }
}

@Composable
private fun referenceCodeChipLabel(
    kind: ReferenceCodeKind,
    code: String,
    copied: Boolean,
): String =
    when (kind) {
        ReferenceCodeKind.PNR ->
            stringResource(
                if (copied) R.string.inbox_action_chip_copied_pnr else R.string.inbox_action_chip_copy_pnr,
                code,
            )
        ReferenceCodeKind.TRACKING ->
            stringResource(
                if (copied) R.string.inbox_action_chip_copied_tracking else R.string.inbox_action_chip_copy_tracking,
                code,
            )
        ReferenceCodeKind.UPI_RRN ->
            stringResource(
                if (copied) R.string.inbox_action_chip_copied_upi_ref else R.string.inbox_action_chip_copy_upi_ref,
                code,
            )
    }

@Composable
private fun BubbleEntityActionChip(
    label: String,
    supplementalContext: String?,
    icon: ImageVector,
    containerColor: Color,
    contentColor: Color,
    border: BorderStroke?,
    testTagValue: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentDescriptionOverride: String? = null,
) {
    val labelSemanticsModifier =
        if (contentDescriptionOverride != null) {
            Modifier.semantics { contentDescription = contentDescriptionOverride }
        } else {
            Modifier.accessibleLabelWithContext(
                visibleLabel = label,
                supplementalContext = supplementalContext,
            )
        }
    AdaptiveReflowChip(
        label = label,
        containerColor = containerColor,
        contentColor = contentColor,
        border = border,
        labelStyle = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        horizontalSpacing = 6.dp,
        modifier = modifier,
        interactionModifier =
            Modifier
                .clickable(role = Role.Button, onClick = onClick)
                .then(labelSemanticsModifier)
                .testTag(testTagValue),
        leadingContent = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(16.dp),
            )
        },
    )
}

@Composable
internal fun BubbleReactionsSection(
    messageId: String,
    reactions: List<MessageReactionGroup>,
    alignEnd: Boolean,
    onReactionClick: () -> Unit,
) {
    if (reactions.isEmpty()) return
    MessageReactionChipsRow(
        messageId = messageId,
        reactions = reactions,
        alignEnd = alignEnd,
        onReactionClick = onReactionClick,
    )
}
