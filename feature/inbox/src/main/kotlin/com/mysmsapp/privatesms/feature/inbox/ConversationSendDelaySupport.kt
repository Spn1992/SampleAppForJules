package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.SendDelayCountdownBanner
import com.mysmsapp.privatesms.core.designsystem.component.SendDelayCountdownBannerTestTags
import com.mysmsapp.privatesms.core.common.KEY_SMS_SEND_DELAY_SECONDS as SHARED_KEY_SMS_SEND_DELAY_SECONDS
import com.mysmsapp.privatesms.core.common.parseSmsSendDelaySeconds as parseSharedSmsSendDelaySeconds

internal const val KEY_SMS_SEND_DELAY_SECONDS = SHARED_KEY_SMS_SEND_DELAY_SECONDS

private val ConversationSendDelayBannerTestTags =
    SendDelayCountdownBannerTestTags(
        banner = "conversation_delayed_send_banner",
        cancelButton = "conversation_delayed_send_cancel_button",
        pauseResumeButton = "conversation_delayed_send_pause_resume_button",
        extendButton = "conversation_delayed_send_extend_button",
        sendNowButton = "conversation_delayed_send_now_button",
    )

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
    SendDelayCountdownBanner(
        remainingSeconds = remaining,
        onCancelClick = onCancelClick,
        modifier = modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        onSendNowClick = onSendNowClick,
        isPaused = pendingSend.isPaused,
        onTogglePauseClick = onTogglePauseClick ?: pendingSend.onTogglePause,
        onExtendClick = onExtendClick ?: pendingSend.onExtend,
        testTags = ConversationSendDelayBannerTestTags,
        runningMessage =
            pluralStringResource(
                id = R.plurals.inbox_send_delay_countdown,
                count = remaining,
                remaining,
            ),
        cancelLabel = stringResource(R.string.inbox_send_delay_cancel_cta),
        cancelContentDescription = stringResource(R.string.inbox_send_delay_cancel_cd),
        sendNowLabel = stringResource(R.string.inbox_send_delay_send_now_cta),
        sendNowContentDescription = stringResource(R.string.inbox_send_delay_send_now_cd),
    )
}
