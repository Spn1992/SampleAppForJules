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
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AttachmentPickerMenu
import com.mysmsapp.privatesms.core.designsystem.component.SendDelayCountdownBanner
import com.mysmsapp.privatesms.core.designsystem.component.SendDelayCountdownBannerTestTags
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

private val ComposeSendDelayBannerTestTags =
    SendDelayCountdownBannerTestTags(
        banner = ComposeTestTags.SEND_DELAY_COUNTDOWN_BANNER,
        cancelButton = ComposeTestTags.SEND_DELAY_CANCEL_BUTTON,
        pauseResumeButton = ComposeTestTags.SEND_DELAY_PAUSE_RESUME_BUTTON,
        extendButton = ComposeTestTags.SEND_DELAY_EXTEND_BUTTON,
        sendNowButton = ComposeTestTags.SEND_DELAY_SEND_NOW_BUTTON,
    )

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
    SendDelayCountdownBanner(
        remainingSeconds = displaySeconds,
        onCancelClick = onCancelClick,
        modifier = modifier,
        onSendNowClick = onSendNowClick,
        isPaused = isPaused,
        onTogglePauseClick = onTogglePauseClick,
        onExtendClick = onExtendClick,
        testTags = ComposeSendDelayBannerTestTags,
        runningMessage =
            pluralStringResource(
                R.plurals.compose_send_delay_countdown_message,
                displaySeconds,
                displaySeconds,
            ),
        cancelLabel = stringResource(R.string.compose_send_delay_undo_cta),
        cancelContentDescription = stringResource(R.string.compose_send_delay_cancel_cd),
        sendNowLabel = stringResource(R.string.compose_send_delay_send_now_cta),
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
    onInsertContactTextClick: (() -> Unit)? = null,
) {
    Box {
        val hasSplitPickers =
            onAttachVisualMediaClick != null ||
                onAttachDocumentClick != null ||
                onAttachContactClick != null ||
                onInsertContactTextClick != null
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
                onInsertContactTextClick = onInsertContactTextClick,
            )
        }
    }
}
