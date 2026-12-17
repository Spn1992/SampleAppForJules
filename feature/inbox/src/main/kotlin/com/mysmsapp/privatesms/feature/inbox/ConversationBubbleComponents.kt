package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material.icons.outlined.Done
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.telephony.SmsDeliveryReportStatus
import com.mysmsapp.privatesms.core.telephony.SubscriptionIdExtractor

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
            ?: SubscriptionIdExtractor.formatSimBadgeLabel(mmsMeta.subscriptionId)
            ?: "your SIM"
    val cardTitle =
        when {
            isDownloading -> "Downloading MMS…"
            errorState != null -> errorState.title
            else -> "MMS download incomplete"
        }
    val cardDescription =
        when {
            isDownloading ->
                if (sizeText != null) {
                    "Retrieving $sizeText attachment over mobile data…"
                } else {
                    "Retrieving attachment over mobile data…"
                }
            errorState != null -> errorState.userMessage
            sizeText != null -> "Enable Mobile Data on $simText to retrieve this $sizeText attachment"
            else -> "Enable Mobile Data on $simText to retrieve this MMS attachment"
        }
    val buttonLabel = if (isDownloading) "Downloading…" else "Retry"

    Surface(
        color = colors.errorContainer,
        shape = shape,
        border = BorderStroke(1.dp, colors.error.copy(alpha = 0.25f)),
        modifier =
            Modifier
                .widthIn(max = 315.dp)
                .testTag("mms_download_failed_bubble_${mmsMeta.mmsId}")
                .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    imageVector = Icons.Outlined.WarningAmber,
                    contentDescription = cardTitle,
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
                OutlinedButton(
                    onClick = onRetryMmsDownload,
                    enabled = canRetry,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, colors.error.copy(alpha = 0.45f)),
                    colors =
                        ButtonDefaults.outlinedButtonColors(
                            containerColor = colors.surfaceContainerLowest.copy(alpha = 0.85f),
                            contentColor = colors.error,
                            disabledContentColor = colors.onErrorContainer.copy(alpha = 0.7f),
                        ),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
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
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement =
            if (isHighlighted && !isOtpMessage) {
                Arrangement.End
            } else {
                Arrangement.SpaceBetween
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isOtpMessage && extractedOtpCode != null) {
            IncomingOtpCopyChip(
                messageId = item.sms.messageId,
                otpCode = extractedOtpCode,
                otpCopied = otpCopied,
                onClick = { onCopyOtpClick(extractedOtpCode) },
            )
            if (item.sms.formattedTime.isNotBlank() || isStarred) {
                Spacer(modifier = Modifier.width(12.dp))
            }
        } else if (!isHighlighted) {
            Surface(
                color = colors.surfaceContainerLowest.copy(alpha = 0.85f),
                shape = CircleShape,
                border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.6f)),
            ) {
                Text(
                    text = item.decision.category.displayName,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
            if (item.sms.formattedTime.isNotBlank() || isStarred) {
                Spacer(modifier = Modifier.width(12.dp))
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (isStarred) {
                Icon(
                    imageVector = Icons.Filled.Star,
                    contentDescription = "Starred message",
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
private fun IncomingOtpCopyChip(
    messageId: String,
    otpCode: String,
    otpCopied: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.secondaryContainer,
        shape = CircleShape,
        modifier =
            Modifier
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClick = onClick)
                .testTag("copy_otp_chip_$messageId")
                .semantics { liveRegion = LiveRegionMode.Polite },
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
                text = if (otpCopied) "Copied $otpCode" else "Copy $otpCode",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = colors.primary,
            )
        }
    }
}

@Composable
internal fun OutboundFailedFooter(
    messageId: String,
    meta: OutboundMessageMeta,
    mmsMeta: MmsMessageMeta?,
    onRetryClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val mmsError = mmsMeta?.errorState
    if (mmsError != null) {
        Text(
            text = mmsError.userMessage,
            style = MaterialTheme.typography.bodySmall,
            color = colors.onErrorContainer,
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
                contentDescription = "Failed to send",
                tint = colors.error,
                modifier = Modifier.size(18.dp),
            )
            val failedLabel =
                buildString {
                    append(mmsError?.title ?: "Failed to send")
                    if (!meta.simLabel.isNullOrBlank()) {
                        append(" · ")
                        append(meta.simLabel)
                    }
                }
            Text(
                text = failedLabel,
                style = MaterialTheme.typography.labelMedium,
                color = colors.onErrorContainer,
            )
        }

        Spacer(modifier = Modifier.width(8.dp))

        OutlinedButton(
            onClick = onRetryClick,
            enabled = mmsError?.canRetry ?: true,
            shape = CircleShape,
            border = BorderStroke(1.dp, colors.error),
            colors =
                ButtonDefaults.outlinedButtonColors(
                    containerColor = colors.surfaceContainerLowest.copy(alpha = 0.85f),
                    contentColor = colors.error,
                ),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .widthIn(min = 64.dp)
                    .testTag("retry_sms_$messageId"),
        ) {
            Text(
                text = "Retry",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            )
        }
    }
}

private data class OutboundDeliveryIndicatorSpec(
    val label: String,
    val icon: ImageVector,
    val contentDescription: String,
    val isError: Boolean = false,
)

private fun resolveOutboundDeliveryIndicator(meta: OutboundMessageMeta): OutboundDeliveryIndicatorSpec =
    when (meta.status) {
        OutboundMessageStatus.SENDING ->
            OutboundDeliveryIndicatorSpec(
                label = "Sending…",
                icon = Icons.Outlined.Schedule,
                contentDescription = "Sending message",
            )
        OutboundMessageStatus.FAILED ->
            OutboundDeliveryIndicatorSpec(
                label = "Failed to send",
                icon = Icons.Outlined.ErrorOutline,
                contentDescription = "Failed to send",
                isError = true,
            )
        OutboundMessageStatus.SENT ->
            when (meta.deliveryReportStatus) {
                SmsDeliveryReportStatus.DELIVERED ->
                    OutboundDeliveryIndicatorSpec(
                        label = "Delivered",
                        icon = Icons.Outlined.DoneAll,
                        contentDescription = "Message delivered",
                    )
                SmsDeliveryReportStatus.PENDING ->
                    OutboundDeliveryIndicatorSpec(
                        label = "Sent · Pending",
                        icon = Icons.Outlined.Done,
                        contentDescription = "Message sent, delivery pending",
                    )
                SmsDeliveryReportStatus.FAILED ->
                    OutboundDeliveryIndicatorSpec(
                        label = "Delivery failed",
                        icon = Icons.Outlined.ErrorOutline,
                        contentDescription = "Delivery failed",
                        isError = true,
                    )
                SmsDeliveryReportStatus.NONE ->
                    OutboundDeliveryIndicatorSpec(
                        label = "Sent",
                        icon = Icons.Outlined.Done,
                        contentDescription = "Message sent",
                    )
            }
    }

@Composable
internal fun OutboundSentFooter(
    item: EvaluatedSmsMessage,
    meta: OutboundMessageMeta,
    isStarred: Boolean,
    metaColor: Color,
) {
    val colors = MaterialTheme.colorScheme
    val deliverySpec = resolveOutboundDeliveryIndicator(meta)
    val metaParts =
        buildList {
            if (item.sms.formattedTime.isNotBlank()) add(item.sms.formattedTime)
            if (!meta.simLabel.isNullOrBlank()) add(meta.simLabel)
            add(deliverySpec.label)
        }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isStarred) {
            Icon(
                imageVector = Icons.Filled.Star,
                contentDescription = "Starred message",
                tint = colors.onPrimaryContainer,
                modifier =
                    Modifier
                        .padding(end = 4.dp)
                        .size(14.dp)
                        .testTag("starred_indicator_${item.sms.messageId}"),
            )
        }
        Text(
            text = metaParts.joinToString(separator = " · "),
            style = MaterialTheme.typography.labelSmall,
            color = if (deliverySpec.isError) colors.error else metaColor,
        )
        Icon(
            imageVector = deliverySpec.icon,
            contentDescription = deliverySpec.contentDescription,
            tint = if (deliverySpec.isError) colors.error else metaColor,
            modifier =
                Modifier
                    .padding(start = 4.dp)
                    .size(14.dp)
                    .testTag("delivery_status_indicator_${item.sms.messageId}"),
        )
    }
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
