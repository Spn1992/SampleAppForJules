package com.mysmsapp.privatesms.feature.compose

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material3.Icon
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
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.AttachmentPickerMenu
import com.mysmsapp.privatesms.core.common.DEFAULT_SMS_SEND_DELAY_TICK_MS as SHARED_DEFAULT_SMS_SEND_DELAY_TICK_MS
import com.mysmsapp.privatesms.core.common.KEY_SMS_SEND_DELAY_SECONDS as SHARED_KEY_SMS_SEND_DELAY_SECONDS
import com.mysmsapp.privatesms.core.common.MAX_SMS_SEND_DELAY_SECONDS as SHARED_MAX_SMS_SEND_DELAY_SECONDS
import com.mysmsapp.privatesms.core.common.SEND_DELAY_EXTEND_SECONDS as SHARED_SEND_DELAY_EXTEND_SECONDS
import com.mysmsapp.privatesms.core.common.parseSmsSendDelaySeconds as parseSharedSmsSendDelaySeconds
import com.mysmsapp.privatesms.core.common.resolveAccessibleSmsSendDelaySeconds as resolveSharedAccessibleSmsSendDelaySeconds
import com.mysmsapp.privatesms.core.common.shouldAnnounceSendDelayCountdown as shouldAnnounceSharedSendDelayCountdown

/**
 * Encrypted `AppMetadataDao` key matching `SettingsExperiencePreferencesStore.KEY_SMS_SEND_DELAY_SECONDS`.
 */
const val KEY_SMS_SEND_DELAY_SECONDS: String = SHARED_KEY_SMS_SEND_DELAY_SECONDS

internal const val DEFAULT_SMS_SEND_DELAY_TICK_MS: Long = SHARED_DEFAULT_SMS_SEND_DELAY_TICK_MS
internal const val SEND_DELAY_EXTEND_SECONDS: Int = SHARED_SEND_DELAY_EXTEND_SECONDS
internal const val MAX_SMS_SEND_DELAY_SECONDS: Int = SHARED_MAX_SMS_SEND_DELAY_SECONDS

/**
 * Frozen plain-SMS payload captured when a cancelable send-delay countdown begins so that
 * the transmitted message always matches what the user reviewed before tapping Send.
 */
internal data class PendingSmsSendSnapshot(
    val recipients: List<String>,
    val body: String,
    val subId: Int,
)

/**
 * Parses persisted `sms_send_delay_seconds` values stored by Settings (`0` / `3` / `5` / `30` or
 * `OFF` / `THREE_SECONDS` / `FIVE_SECONDS` / `THIRTY_SECONDS`) into normalized countdown seconds.
 */
internal fun parseSmsSendDelaySeconds(raw: String?): Int = parseSharedSmsSendDelaySeconds(raw)

/**
 * Scales a non-zero send-delay window upward when Android's `AccessibilityManager` recommends a
 * longer interactive timeout (WCAG 2.2 SC 2.2.1), capped at [MAX_SMS_SEND_DELAY_SECONDS].
 */
internal fun resolveAccessibleSmsSendDelaySeconds(
    baseDelaySeconds: Int,
    recommendedTimeoutMillis: Long?,
): Int =
    resolveSharedAccessibleSmsSendDelaySeconds(
        baseDelaySeconds = baseDelaySeconds,
        recommendedTimeoutMillis = recommendedTimeoutMillis,
    )

/**
 * Returns `true` only on key countdown transitions (initial start, pause/resume toggle, extension,
 * or reaching the 5-second warning milestone from a longer window) so TalkBack is not spammed
 * every second during the countdown.
 */
internal fun shouldAnnounceSendDelayCountdown(
    previousRemainingSeconds: Int?,
    currentRemainingSeconds: Int,
    wasPaused: Boolean,
    isPaused: Boolean,
): Boolean =
    shouldAnnounceSharedSendDelayCountdown(
        previousRemainingSeconds = previousRemainingSeconds,
        currentRemainingSeconds = currentRemainingSeconds,
        wasPaused = wasPaused,
        isPaused = isPaused,
    )

@Composable
private fun rememberSendDelayAnnouncement(
    displaySeconds: Int,
    isPaused: Boolean,
    visibleMessage: String,
): String {
    val runningMessage =
        pluralStringResource(
            R.plurals.compose_send_delay_countdown_message,
            displaySeconds,
            displaySeconds,
        )
    val pausedMessage =
        pluralStringResource(
            R.plurals.compose_send_delay_paused_message,
            displaySeconds,
            displaySeconds,
        )
    val resumedAnnouncement =
        pluralStringResource(
            R.plurals.compose_send_delay_resumed_announcement,
            displaySeconds,
            displaySeconds,
        )
    val extendedAnnouncement =
        pluralStringResource(
            R.plurals.compose_send_delay_extended_announcement,
            displaySeconds,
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
internal fun ComposeSendDelayCountdownBanner(
    remainingSeconds: Int,
    onCancelClick: () -> Unit,
    onSendNowClick: (() -> Unit)? = null,
    isPaused: Boolean = false,
    onTogglePauseClick: (() -> Unit)? = null,
    onExtendClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val displaySeconds = remainingSeconds.coerceAtLeast(1)
    val cancelCd = stringResource(R.string.compose_send_delay_cancel_cd)
    val extendCd = stringResource(R.string.compose_send_delay_extend_cd)
    val visibleMessage =
        if (isPaused) {
            pluralStringResource(R.plurals.compose_send_delay_paused_message, displaySeconds, displaySeconds)
        } else {
            pluralStringResource(R.plurals.compose_send_delay_countdown_message, displaySeconds, displaySeconds)
        }
    val announcementMessage =
        rememberSendDelayAnnouncement(
            displaySeconds = displaySeconds,
            isPaused = isPaused,
            visibleMessage = visibleMessage,
        )

    AccessibleStatusBanner(
        message = visibleMessage,
        severity = AccessibleStatusBannerSeverity.Info,
        liveRegionMode = null,
        modifier =
            modifier
                .testTag(ComposeTestTags.SEND_DELAY_COUNTDOWN_BANNER)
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
                        .testTag(ComposeTestTags.SEND_DELAY_CANCEL_BUTTON),
            ) {
                Text(stringResource(R.string.compose_send_delay_undo_cta))
            }
            if (onTogglePauseClick != null) {
                OutlinedButton(
                    onClick = onTogglePauseClick,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(ComposeTestTags.SEND_DELAY_PAUSE_RESUME_BUTTON),
                ) {
                    Text(
                        stringResource(
                            if (isPaused) {
                                R.string.compose_send_delay_resume_cta
                            } else {
                                R.string.compose_send_delay_pause_cta
                            },
                        ),
                    )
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
                            .semantics { contentDescription = extendCd }
                            .testTag(ComposeTestTags.SEND_DELAY_EXTEND_BUTTON),
                ) {
                    Text(stringResource(R.string.compose_send_delay_extend_cta))
                }
            }
            if (onSendNowClick != null) {
                TextButton(
                    onClick = onSendNowClick,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(ComposeTestTags.SEND_DELAY_SEND_NOW_BUTTON),
                ) {
                    Text(stringResource(R.string.compose_send_delay_send_now_cta))
                }
            }
        },
    )
}

@Composable
@Suppress("LongParameterList")
internal fun ComposeAttachControlButton(
    enabled: Boolean,
    attachMenuExpanded: Boolean,
    onExpandChange: (Boolean) -> Unit,
    onAttachClick: () -> Unit,
    onAttachVisualMediaClick: (() -> Unit)?,
    onAttachContactClick: (() -> Unit)?,
    onAttachDocumentClick: (() -> Unit)?,
) {
    Box {
        val hasSplitPickers =
            onAttachVisualMediaClick != null ||
                onAttachDocumentClick != null ||
                onAttachContactClick != null
        OutlinedButton(
            onClick = {
                if (hasSplitPickers) {
                    onExpandChange(true)
                } else {
                    onAttachClick()
                }
            },
            enabled = enabled,
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag(ComposeTestTags.ATTACH_BUTTON),
            shape = CircleShape,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.AttachFile,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.size(4.dp))
            Text(
                text = stringResource(R.string.compose_attach_cta),
                style = MaterialTheme.typography.labelMedium,
            )
        }

        if (hasSplitPickers) {
            AttachmentPickerMenu(
                expanded = attachMenuExpanded,
                onDismissRequest = { onExpandChange(false) },
                onFallbackAttachClick = onAttachClick,
                onAttachVisualMediaClick = onAttachVisualMediaClick,
                onAttachContactClick = onAttachContactClick,
                onAttachDocumentClick = onAttachDocumentClick,
                testTags = ComposeAttachPickerMenuTestTags,
            )
        }
    }
}
