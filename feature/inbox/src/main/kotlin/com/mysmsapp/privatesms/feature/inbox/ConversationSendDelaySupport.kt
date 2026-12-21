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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.shouldAnnounceSendDelayCountdown
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.common.KEY_SMS_SEND_DELAY_SECONDS as SHARED_KEY_SMS_SEND_DELAY_SECONDS
import com.mysmsapp.privatesms.core.common.parseSmsSendDelaySeconds as parseSharedSmsSendDelaySeconds
import com.mysmsapp.privatesms.feature.compose.R as ComposeR

internal const val KEY_SMS_SEND_DELAY_SECONDS = SHARED_KEY_SMS_SEND_DELAY_SECONDS

/**
 * Parses the `sms_send_delay_seconds` value persisted by Settings (`0`, `3`, `5`, or `30` seconds).
 */
internal fun parseSmsSendDelaySeconds(raw: String?): Int = parseSharedSmsSendDelaySeconds(raw)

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
    val isPaused: Boolean = false,
    val onTogglePause: (() -> Unit)? = null,
    val onExtend: (() -> Unit)? = null,
)

@Composable
private fun rememberConversationSendDelayAnnouncement(
    displaySeconds: Int,
    isPaused: Boolean,
    visibleMessage: String,
): String {
    val runningMessage =
        pluralStringResource(
            id = R.plurals.inbox_send_delay_countdown,
            count = displaySeconds,
            displaySeconds,
        )
    val pausedMessage =
        pluralStringResource(
            id = ComposeR.plurals.compose_send_delay_paused_message,
            count = displaySeconds,
            displaySeconds,
        )
    val resumedAnnouncement =
        pluralStringResource(
            id = ComposeR.plurals.compose_send_delay_resumed_announcement,
            count = displaySeconds,
            displaySeconds,
        )
    val extendedAnnouncement =
        pluralStringResource(
            id = ComposeR.plurals.compose_send_delay_extended_announcement,
            count = displaySeconds,
            displaySeconds,
        )
    var previousRemaining by remember { mutableStateOf<Int?>(null) }
    var previousPaused by remember { mutableStateOf(isPaused) }
    var announcementMessage by remember { mutableStateOf(visibleMessage) }
    if (
        shouldAnnounceSendDelayCountdown(
            previousRemainingSeconds = previousRemaining,
            currentRemainingSeconds = displaySeconds,
            wasPaused = previousPaused,
            isPaused = isPaused,
        )
    ) {
        announcementMessage =
            when {
                previousRemaining == null -> visibleMessage
                !previousPaused && isPaused -> pausedMessage
                previousPaused && !isPaused -> resumedAnnouncement
                displaySeconds > (previousRemaining ?: displaySeconds) -> extendedAnnouncement
                else -> runningMessage
            }
    }
    previousRemaining = displaySeconds
    previousPaused = isPaused
    return announcementMessage
}

@Suppress("LongParameterList")
@Composable
internal fun ConversationDelayedSendBanner(
    pendingSend: PendingDelayedSmsSend,
    onCancelClick: () -> Unit,
    onSendNowClick: (() -> Unit)? = null,
    onTogglePauseClick: (() -> Unit)? = null,
    onExtendClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val remaining = pendingSend.remainingSeconds.coerceAtLeast(1)
    val isPaused = pendingSend.isPaused
    val visibleMessage =
        if (isPaused) {
            pluralStringResource(
                id = ComposeR.plurals.compose_send_delay_paused_message,
                count = remaining,
                remaining,
            )
        } else {
            pluralStringResource(
                id = R.plurals.inbox_send_delay_countdown,
                count = remaining,
                remaining,
            )
        }
    val announcementMessage =
        rememberConversationSendDelayAnnouncement(
            displaySeconds = remaining,
            isPaused = isPaused,
            visibleMessage = visibleMessage,
        )
    val cancelCd = stringResource(R.string.inbox_send_delay_cancel_cd)
    val sendNowCd = stringResource(R.string.inbox_send_delay_send_now_cd)
    val extendCd = stringResource(ComposeR.string.compose_send_delay_extend_cd)
    val effectiveTogglePause = onTogglePauseClick ?: pendingSend.onTogglePause
    val effectiveExtend = onExtendClick ?: pendingSend.onExtend

    AccessibleStatusBanner(
        message = visibleMessage,
        severity = AccessibleStatusBannerSeverity.Info,
        liveRegionMode = null,
        modifier =
            modifier
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .testTag("conversation_delayed_send_banner")
                .semantics {
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = announcementMessage
                },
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
            if (effectiveTogglePause != null) {
                OutlinedButton(
                    onClick = effectiveTogglePause,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("conversation_delayed_send_pause_resume_button"),
                ) {
                    Text(
                        stringResource(
                            if (isPaused) {
                                ComposeR.string.compose_send_delay_resume_cta
                            } else {
                                ComposeR.string.compose_send_delay_pause_cta
                            },
                        ),
                    )
                }
            }
            if (effectiveExtend != null) {
                OutlinedButton(
                    onClick = effectiveExtend,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = extendCd }
                            .testTag("conversation_delayed_send_extend_button"),
                ) {
                    Text(stringResource(ComposeR.string.compose_send_delay_extend_cta))
                }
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
