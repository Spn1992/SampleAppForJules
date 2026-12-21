package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity

internal const val KEY_SMS_SEND_DELAY_SECONDS = "sms_send_delay_seconds"
private const val SEND_DELAY_THREE_SECONDS = 3
private const val SEND_DELAY_FIVE_SECONDS = 5

/**
 * Parses the `sms_send_delay_seconds` value persisted by Settings (`0`, `3`, or `5` seconds).
 */
internal fun parseSmsSendDelaySeconds(raw: String?): Int {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return 0
    return when {
        trimmed.equals("OFF", ignoreCase = true) || trimmed == "0" -> 0
        trimmed.equals("THREE_SECONDS", ignoreCase = true) || trimmed == "3" -> SEND_DELAY_THREE_SECONDS
        trimmed.equals("FIVE_SECONDS", ignoreCase = true) || trimmed == "5" -> SEND_DELAY_FIVE_SECONDS
        else -> {
            val numeric = trimmed.toIntOrNull() ?: return 0
            when {
                numeric >= SEND_DELAY_FIVE_SECONDS -> SEND_DELAY_FIVE_SECONDS
                numeric >= SEND_DELAY_THREE_SECONDS -> SEND_DELAY_THREE_SECONDS
                else -> 0
            }
        }
    }
}

/**
 * Active cancelable send-delay countdown state for a pending 1:1 SMS reply.
 */
@Immutable
data class PendingDelayedSmsSend(
    val recipient: String,
    val draft: String,
    val bodyToSend: String,
    val subscriptionId: Int,
    val totalSeconds: Int,
    val remainingSeconds: Int,
    val threadId: Long = -1L,
)

@Composable
internal fun ConversationDelayedSendBanner(
    pendingSend: PendingDelayedSmsSend,
    onCancelClick: () -> Unit,
    onSendNowClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val remaining = pendingSend.remainingSeconds.coerceAtLeast(1)
    val countdownText =
        pluralStringResource(
            id = R.plurals.inbox_send_delay_countdown,
            count = remaining,
            remaining,
        )
    val cancelCd = stringResource(R.string.inbox_send_delay_cancel_cd)
    val sendNowCd = stringResource(R.string.inbox_send_delay_send_now_cd)

    AccessibleStatusBanner(
        message = countdownText,
        severity = AccessibleStatusBannerSeverity.Info,
        modifier =
            modifier
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .testTag("conversation_delayed_send_banner"),
        actionsContent = {
            OutlinedButton(
                onClick = onCancelClick,
                shape = CircleShape,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = cancelCd }
                        .testTag("conversation_delayed_send_cancel_button"),
            ) {
                Text(stringResource(R.string.inbox_send_delay_cancel_cta))
            }
            if (onSendNowClick != null) {
                TextButton(
                    onClick = onSendNowClick,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = sendNowCd }
                            .testTag("conversation_delayed_send_now_button"),
                ) {
                    Text(stringResource(R.string.inbox_send_delay_send_now_cta))
                }
            }
        },
    )
}
