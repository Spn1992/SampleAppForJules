package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.component.SensitiveSelectionContainer
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.telephony.SmsDeliveryReportStatus
import com.mysmsapp.privatesms.feature.compose.stripDuplicatedMmsSubjectFromBody
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

internal data class MessageDetailsUiModel(
    val messageTypeLabel: String,
    val directionAddressLabel: String,
    val addressValue: String?,
    val formattedTimestamp: String?,
    val simLabel: String?,
    val deliveryStatusLabel: String?,
    val payloadSizeLabel: String?,
    val bodyText: String? = null,
    val subject: String? = null,
    @StringRes val messageTypeLabelRes: Int? = null,
    @StringRes val directionAddressLabelRes: Int? = null,
    @StringRes val deliveryStatusLabelRes: Int? = null,
    val payloadSizeBytes: Long? = null,
    val isSensitive: Boolean = false,
)

internal data class MessageDetailsMetadata(
    val outboundMeta: OutboundMessageMeta? = null,
    val mmsMeta: MmsMessageMeta? = null,
    val resolvedSimLabel: String? = null,
    val fallbackAddress: String? = null,
)

internal data class MessageDetailsFormatConfig(
    val zoneId: ZoneId = ZoneId.systemDefault(),
    val locale: Locale = Locale.getDefault(),
)

internal object MessageDetailsFormatter {
    private const val FULL_TIMESTAMP_PATTERN = "d MMM yyyy, h:mm:ss a"
    private const val BYTES_PER_KB = 1024L
    private const val BYTES_PER_MB = 1024L * 1024L

    fun build(
        item: EvaluatedSmsMessage,
        metadata: MessageDetailsMetadata = MessageDetailsMetadata(),
        formatConfig: MessageDetailsFormatConfig = MessageDetailsFormatConfig(),
        context: Context? = null,
    ): MessageDetailsUiModel {
        val isOutbound = metadata.outboundMeta != null
        val isMms = metadata.mmsMeta != null || item.sms.messageId.startsWith("mms:")
        val resolvedSubject =
            if (isMms) {
                metadata.mmsMeta
                    ?.subject
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            } else {
                null
            }
        val displayBody =
            stripDuplicatedMmsSubjectFromBody(item.sms.body, resolvedSubject)
                .takeIf { it.isNotBlank() }
        val messageTypeRes =
            if (isMms) R.string.inbox_message_details_type_mms else R.string.inbox_message_details_type_sms
        val directionRes =
            if (isOutbound) R.string.inbox_message_details_direction_to else R.string.inbox_message_details_direction_from
        val deliveryStatusRes = resolveDeliveryStatusRes(metadata.outboundMeta)
        val payloadSizeBytes = metadata.mmsMeta?.messageSizeBytes?.takeIf { isMms && it > 0L }
        val isSensitive =
            MessageLabel.OTP in item.decision.labels ||
                OtpCodeExtractor.extractOtpCode(item.sms.body) != null
        return MessageDetailsUiModel(
            messageTypeLabel =
                context?.getString(messageTypeRes) ?: if (isMms) "MMS" else "SMS",
            directionAddressLabel =
                context?.getString(directionRes) ?: if (isOutbound) "To" else "From",
            addressValue = resolveEffectiveAddress(item.sms.sender, metadata.fallbackAddress),
            formattedTimestamp = formatFullTimestamp(item.sms.timestampEpochMs, formatConfig.zoneId, formatConfig.locale),
            simLabel = resolveSimLabel(metadata.outboundMeta, metadata.mmsMeta, metadata.resolvedSimLabel),
            deliveryStatusLabel =
                deliveryStatusRes?.let { resId -> context?.getString(resId) }
                    ?: resolveDeliveryStatus(metadata.outboundMeta),
            payloadSizeLabel =
                payloadSizeBytes?.let { formatPayloadSize(it, formatConfig.locale, context) },
            bodyText = displayBody,
            subject = resolvedSubject,
            messageTypeLabelRes = messageTypeRes,
            directionAddressLabelRes = directionRes,
            deliveryStatusLabelRes = deliveryStatusRes,
            payloadSizeBytes = payloadSizeBytes,
            isSensitive = isSensitive,
        )
    }

    private fun resolveEffectiveAddress(
        sender: String,
        fallbackAddress: String?,
    ): String? =
        sender
            .trim()
            .takeIf { it.isNotEmpty() && !it.equals("You", ignoreCase = true) }
            ?: fallbackAddress?.trim()?.takeIf { it.isNotEmpty() }

    private fun resolveSimLabel(
        outboundMeta: OutboundMessageMeta?,
        mmsMeta: MmsMessageMeta?,
        resolvedSimLabel: String?,
    ): String? =
        outboundMeta?.simLabel?.takeIf { it.isNotBlank() }
            ?: mmsMeta?.simLabel?.takeIf { it.isNotBlank() }
            ?: resolvedSimLabel?.takeIf { it.isNotBlank() }

    @StringRes
    internal fun resolveDeliveryStatusRes(outboundMeta: OutboundMessageMeta?): Int? {
        val meta = outboundMeta ?: return null
        return when {
            meta.status == OutboundMessageStatus.SENDING -> R.string.inbox_message_details_status_sending
            meta.status == OutboundMessageStatus.FAILED -> R.string.inbox_message_details_status_failed
            meta.deliveryReportStatus == SmsDeliveryReportStatus.DELIVERED -> R.string.inbox_message_details_status_delivered
            meta.deliveryReportStatus == SmsDeliveryReportStatus.FAILED -> R.string.inbox_message_details_status_delivery_failed
            meta.deliveryReportStatus == SmsDeliveryReportStatus.PENDING -> R.string.inbox_message_details_status_pending
            else -> R.string.inbox_message_details_status_sent
        }
    }

    private fun resolveDeliveryStatus(outboundMeta: OutboundMessageMeta?): String? {
        val meta = outboundMeta ?: return null
        return when {
            meta.status == OutboundMessageStatus.SENDING -> "Sending…"
            meta.status == OutboundMessageStatus.FAILED -> "Failed to send"
            meta.deliveryReportStatus == SmsDeliveryReportStatus.DELIVERED -> "Delivered"
            meta.deliveryReportStatus == SmsDeliveryReportStatus.FAILED -> "Delivery failed"
            meta.deliveryReportStatus == SmsDeliveryReportStatus.PENDING -> "Sent (delivery pending)"
            else -> "Sent"
        }
    }

    fun formatFullTimestamp(
        timestampEpochMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String? {
        if (timestampEpochMs <= 0L) return null
        return runCatching {
            Instant
                .ofEpochMilli(timestampEpochMs)
                .atZone(zoneId)
                .format(InboxFormattingCache.dateTimeFormatter(FULL_TIMESTAMP_PATTERN, locale))
        }.getOrNull()
    }

    fun formatPayloadSize(
        bytes: Long,
        locale: Locale = Locale.getDefault(),
        context: Context? = null,
    ): String? {
        if (bytes <= 0L) return null
        return when {
            bytes >= BYTES_PER_MB -> {
                val formatted = String.format(locale, "%.1f", bytes.toDouble() / BYTES_PER_MB)
                context?.getString(R.string.inbox_file_size_mb, formatted) ?: "$formatted MB"
            }

            bytes >= BYTES_PER_KB -> {
                val formatted = String.format(locale, "%.1f", bytes.toDouble() / BYTES_PER_KB)
                context?.getString(R.string.inbox_file_size_kb, formatted) ?: "$formatted KB"
            }

            else -> context?.getString(R.string.inbox_file_size_bytes, bytes) ?: "$bytes B"
        }
    }
}

@Composable
internal fun MessageDetailsBottomSheetContent(
    details: MessageDetailsUiModel,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
                .testTag("message_details_sheet_content"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.inbox_message_details_title),
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
            color = colors.onSurface,
            modifier =
                Modifier
                    .semantics { heading() }
                    .testTag("message_details_title"),
        )

        HorizontalDivider(
            thickness = 1.dp,
            color = LocalPrivateSmsExtendedColors.current.cardBorder,
        )

        MessageDetailRow(
            label = stringResource(R.string.inbox_message_details_type),
            value = resolveLabel(details.messageTypeLabelRes, details.messageTypeLabel),
            testTag = "message_details_type",
        )

        details.subject?.takeIf { it.isNotBlank() }?.let { subject ->
            MessageDetailRow(
                label = stringResource(R.string.inbox_message_details_subject),
                value = subject,
                testTag = "message_details_subject",
            )
        }

        details.addressValue?.let { address ->
            MessageDetailRow(
                label = resolveLabel(details.directionAddressLabelRes, details.directionAddressLabel),
                value = address,
                testTag = "message_details_address",
            )
        }

        details.formattedTimestamp?.let { timestamp ->
            MessageDetailRow(
                label = stringResource(R.string.inbox_message_details_timestamp),
                value = timestamp,
                testTag = "message_details_timestamp",
            )
        }

        details.simLabel?.let { sim ->
            MessageDetailRow(
                label = stringResource(R.string.inbox_message_details_sim),
                value = sim,
                testTag = "message_details_sim",
            )
        }

        resolveOptionalLabel(details.deliveryStatusLabelRes, details.deliveryStatusLabel)?.let { status ->
            MessageDetailRow(
                label = stringResource(R.string.inbox_message_details_status),
                value = status,
                testTag = "message_details_status",
            )
        }

        resolvePayloadSizeText(details)?.let { size ->
            MessageDetailRow(
                label = stringResource(R.string.inbox_message_details_size),
                value = size,
                testTag = "message_details_size",
            )
        }

        details.bodyText?.takeIf { it.isNotBlank() }?.let { body ->
            HorizontalDivider(
                thickness = 1.dp,
                color = LocalPrivateSmsExtendedColors.current.cardBorder,
            )
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("message_details_body_section"),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = stringResource(R.string.inbox_message_details_body_label),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.onSurfaceVariant,
                )
                Surface(
                    color = colors.surfaceContainerLow,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    SensitiveSelectionContainer(
                        isSensitive = details.isSensitive,
                        autoClearDelaySeconds = DEFAULT_SENSITIVE_CLIPBOARD_AUTO_CLEAR_SECONDS,
                        modifier = Modifier.testTag("message_details_selection_container"),
                    ) {
                        Text(
                            text = body,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurface,
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp)
                                    .testTag("message_details_selectable_body"),
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))
    }
}

@Composable
private fun MessageDetailRow(
    label: String,
    value: String,
    testTag: String,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(testTag),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            modifier = Modifier.padding(end = 16.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            color = colors.onSurface,
        )
    }
}

@Composable
private fun resolveLabel(
    @StringRes resId: Int?,
    fallback: String,
): String = resId?.let { stringResource(it) } ?: fallback

@Composable
private fun resolveOptionalLabel(
    @StringRes resId: Int?,
    fallback: String?,
): String? = resId?.let { stringResource(it) } ?: fallback

@Composable
private fun resolvePayloadSizeText(details: MessageDetailsUiModel): String? {
    val context = LocalContext.current
    val locale = LocalLocale.current.platformLocale
    return details.payloadSizeBytes?.let {
        MessageDetailsFormatter.formatPayloadSize(bytes = it, locale = locale, context = context)
    } ?: details.payloadSizeLabel
}
