package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.shouldAnnounceSendDelayCountdown
import com.mysmsapp.privatesms.core.designsystem.R

/**
 * Parameterized test tags for [SendDelayCountdownBanner] so feature modules can preserve
 * screen-specific test tags or adopt the shared defaults.
 */
data class SendDelayCountdownBannerTestTags(
    val banner: String = "send_delay_countdown_banner",
    val cancelButton: String = "send_delay_cancel_button",
    val pauseResumeButton: String = "send_delay_pause_resume_button",
    val extendButton: String = "send_delay_extend_button",
    val sendNowButton: String = "send_delay_send_now_button",
    val statusText: String = "send_delay_countdown_status",
) {
    companion object {
        val Default = SendDelayCountdownBannerTestTags()
    }
}

/**
 * Remembers the throttled TalkBack live-region announcement for an active send-delay countdown
 * so screen readers only speak initial start, pause/resume transitions, extensions, and the
 * 5-second warning milestone (WCAG 2.2 SC 2.2.1) instead of per-second ticks.
 */
@Composable
fun rememberSendDelayAnnouncement(
    displaySeconds: Int,
    isPaused: Boolean,
    visibleMessage: String,
    runningMessage: String =
        pluralStringResource(
            id = R.plurals.send_delay_countdown_message,
            count = displaySeconds,
            displaySeconds,
        ),
    pausedMessage: String =
        pluralStringResource(
            id = R.plurals.send_delay_paused_message,
            count = displaySeconds,
            displaySeconds,
        ),
    resumedAnnouncement: String =
        pluralStringResource(
            id = R.plurals.send_delay_resumed_announcement,
            count = displaySeconds,
            displaySeconds,
        ),
    extendedAnnouncement: String =
        pluralStringResource(
            id = R.plurals.send_delay_extended_announcement,
            count = displaySeconds,
            displaySeconds,
        ),
): String {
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

/**
 * Shared accessible send-delay countdown banner used across Compose and Conversation reply flows.
 *
 * Wraps [AccessibleStatusBanner] with [AccessibleStatusBannerSeverity.Info] and passes a polite
 * [LiveRegionMode.Polite] with throttled [contentDescription] via `statusTextModifier` so
 * announcements stay isolated from its interactive action buttons. All action controls (`Undo`,
 * optional `Pause`/`Resume`, optional `+10s`, and optional `Send now`) enforce a `48.dp` minimum
 * height.
 */
@Suppress("LongParameterList")
@Composable
fun SendDelayCountdownBanner(
    remainingSeconds: Int,
    onCancelClick: () -> Unit,
    modifier: Modifier = Modifier,
    onSendNowClick: (() -> Unit)? = null,
    isPaused: Boolean = false,
    onTogglePauseClick: (() -> Unit)? = null,
    onExtendClick: (() -> Unit)? = null,
    testTags: SendDelayCountdownBannerTestTags = SendDelayCountdownBannerTestTags.Default,
    runningMessage: String =
        pluralStringResource(
            id = R.plurals.send_delay_countdown_message,
            count = remainingSeconds.coerceAtLeast(1),
            remainingSeconds.coerceAtLeast(1),
        ),
    pausedMessage: String =
        pluralStringResource(
            id = R.plurals.send_delay_paused_message,
            count = remainingSeconds.coerceAtLeast(1),
            remainingSeconds.coerceAtLeast(1),
        ),
    resumedAnnouncement: String =
        pluralStringResource(
            id = R.plurals.send_delay_resumed_announcement,
            count = remainingSeconds.coerceAtLeast(1),
            remainingSeconds.coerceAtLeast(1),
        ),
    extendedAnnouncement: String =
        pluralStringResource(
            id = R.plurals.send_delay_extended_announcement,
            count = remainingSeconds.coerceAtLeast(1),
            remainingSeconds.coerceAtLeast(1),
        ),
    cancelLabel: String = stringResource(R.string.send_delay_undo_cta),
    cancelContentDescription: String = stringResource(R.string.send_delay_cancel_cd),
    pauseLabel: String = stringResource(R.string.send_delay_pause_cta),
    resumeLabel: String = stringResource(R.string.send_delay_resume_cta),
    extendLabel: String = stringResource(R.string.send_delay_extend_cta),
    extendContentDescription: String = stringResource(R.string.send_delay_extend_cd),
    sendNowLabel: String = stringResource(R.string.send_delay_send_now_cta),
    sendNowContentDescription: String? = null,
) {
    val displaySeconds = remainingSeconds.coerceAtLeast(1)
    val visibleMessage = if (isPaused) pausedMessage else runningMessage
    val announcementMessage =
        rememberSendDelayAnnouncement(
            displaySeconds = displaySeconds,
            isPaused = isPaused,
            visibleMessage = visibleMessage,
            runningMessage = runningMessage,
            pausedMessage = pausedMessage,
            resumedAnnouncement = resumedAnnouncement,
            extendedAnnouncement = extendedAnnouncement,
        )

    AccessibleStatusBanner(
        message = visibleMessage,
        severity = AccessibleStatusBannerSeverity.Info,
        liveRegionMode = LiveRegionMode.Polite,
        statusTextTestTag = testTags.statusText,
        statusTextModifier =
            Modifier.semantics {
                contentDescription = announcementMessage
            },
        modifier = modifier.testTag(testTags.banner),
        actionsContent = {
            OutlinedButton(
                onClick = onCancelClick,
                shape = CircleShape,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = cancelContentDescription }
                        .testTag(testTags.cancelButton),
            ) {
                Text(cancelLabel)
            }
            if (onTogglePauseClick != null) {
                OutlinedButton(
                    onClick = onTogglePauseClick,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(testTags.pauseResumeButton),
                ) {
                    Text(if (isPaused) resumeLabel else pauseLabel)
                }
            }
            if (onExtendClick != null) {
                OutlinedButton(
                    onClick = onExtendClick,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = extendContentDescription }
                            .testTag(testTags.extendButton),
                ) {
                    Text(extendLabel)
                }
            }
            if (onSendNowClick != null) {
                TextButton(
                    onClick = onSendNowClick,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .then(
                                if (sendNowContentDescription != null) {
                                    Modifier.semantics { contentDescription = sendNowContentDescription }
                                } else {
                                    Modifier
                                },
                            ).testTag(testTags.sendNowButton),
                ) {
                    Text(sendNowLabel)
                }
            }
        },
    )
}
