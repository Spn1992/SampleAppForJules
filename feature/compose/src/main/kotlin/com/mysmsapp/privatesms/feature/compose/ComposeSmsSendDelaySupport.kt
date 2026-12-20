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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.AttachmentPickerMenu

/**
 * Encrypted `AppMetadataDao` key matching `SettingsExperiencePreferencesStore.KEY_SMS_SEND_DELAY_SECONDS`.
 */
const val KEY_SMS_SEND_DELAY_SECONDS: String = "sms_send_delay_seconds"

internal const val DEFAULT_SMS_SEND_DELAY_TICK_MS: Long = 1_000L
private const val SEND_DELAY_THREE_SECONDS: Int = 3
private const val SEND_DELAY_FIVE_SECONDS: Int = 5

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
 * Parses persisted `sms_send_delay_seconds` values stored by Settings (`0` / `3` / `5` or
 * `OFF` / `THREE_SECONDS` / `FIVE_SECONDS`) into normalized countdown seconds.
 */
internal fun parseSmsSendDelaySeconds(raw: String?): Int {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return 0
    return when {
        trimmed.equals("0", ignoreCase = true) || trimmed.equals("OFF", ignoreCase = true) -> 0
        trimmed.equals("3", ignoreCase = true) || trimmed.equals("THREE_SECONDS", ignoreCase = true) ->
            SEND_DELAY_THREE_SECONDS
        trimmed.equals("5", ignoreCase = true) || trimmed.equals("FIVE_SECONDS", ignoreCase = true) ->
            SEND_DELAY_FIVE_SECONDS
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

@Composable
internal fun ComposeSendDelayCountdownBanner(
    remainingSeconds: Int,
    onCancelClick: () -> Unit,
    onSendNowClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val displaySeconds = remainingSeconds.coerceAtLeast(1)
    val cancelCd = stringResource(R.string.compose_send_delay_cancel_cd)
    AccessibleStatusBanner(
        message =
            pluralStringResource(
                R.plurals.compose_send_delay_countdown_message,
                displaySeconds,
                displaySeconds,
            ),
        severity = AccessibleStatusBannerSeverity.Info,
        modifier = modifier.testTag(ComposeTestTags.SEND_DELAY_COUNTDOWN_BANNER),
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
                contentDescription = stringResource(R.string.compose_attach_media_cd),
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
