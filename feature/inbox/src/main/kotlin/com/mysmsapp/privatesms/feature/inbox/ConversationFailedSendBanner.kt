package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Thread-wide descriptor for a failed outbound SMS or MMS message exposed to the conversation
 * recovery banner, independent of the active message pagination window.
 */
data class FailedSendMessageEntryUiModel(
    val messageId: String,
    val providerUri: String,
    val timestampEpochMillis: Long,
    val isMms: Boolean = false,
)

/**
 * Thread-wide failed-send summary state for [ConversationFailedSendBanner].
 *
 * [failedMessages] is ordered newest-first so tapping **View** jumps to the newest failed message
 * first and cycles through older failed messages on repeated taps.
 */
data class FailedSendSummaryUiState(
    val failedMessages: List<FailedSendMessageEntryUiModel> = emptyList(),
    val isRetrying: Boolean = false,
    val retryAttemptedCount: Int = 0,
    val retryTotalCount: Int = 0,
    val activeViewIndex: Int = -1,
) {
    val failedCount: Int
        get() = failedMessages.size

    val hasFailedMessages: Boolean
        get() = failedMessages.isNotEmpty()
}

/**
 * Hosts [ConversationFailedSendBanner] inside [ConversationMoveRuleScreen] while keeping fallback
 * local cycling/retry state out of the main screen composable bytecode.
 */
@Composable
internal fun ConversationFailedSendBannerHost(
    state: ConversationMoveUiState,
    onRetryFailedMessage: (String) -> Unit,
    onHighlightLocalFailedMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val summary = state.failedSendSummary
    if (!summary.hasFailedMessages) return

    var localFailedViewIndex by remember(state.threadId, summary.failedMessages) {
        mutableIntStateOf(-1)
    }
    ConversationFailedSendBanner(
        summary = summary,
        onViewClick = {
            val bridgeView = state.actionBridge?.onViewFailedMessage
            if (bridgeView != null) {
                bridgeView()
            } else {
                val failedList = summary.failedMessages
                if (failedList.isNotEmpty()) {
                    val nextIndex = (localFailedViewIndex + 1) % failedList.size
                    localFailedViewIndex = nextIndex
                    onHighlightLocalFailedMessage(failedList[nextIndex].messageId)
                }
            }
        },
        onRetryClick = {
            val bridgeRetryAll = state.actionBridge?.onRetryAllFailedMessages
            if (bridgeRetryAll != null) {
                bridgeRetryAll()
            } else {
                summary.failedMessages.asReversed().forEach { entry ->
                    onRetryFailedMessage(entry.providerUri)
                }
            }
        },
        modifier = modifier,
    )
}

/**
 * Compact sticky single-row recovery banner rendered in the conversation top banner stack whenever
 * the open thread contains at least one failed SMS or MMS message.
 *
 * Uses `errorContainer` / `onErrorContainer` tokens to match `InboxThreadFailedSendBadge`, enforces
 * 48dp minimum touch targets on interactive controls, and scopes [LiveRegionMode.Polite] strictly
 * to the status text node.
 */
@Composable
internal fun ConversationFailedSendBanner(
    summary: FailedSendSummaryUiState,
    onViewClick: () -> Unit,
    onRetryClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val count = summary.failedCount
    if (count <= 0) return

    val colors = MaterialTheme.colorScheme
    val statusText = resolveFailedSendBannerStatusText(summary)
    val retryLabel =
        if (count == 1) {
            stringResource(R.string.inbox_retry_cta)
        } else {
            stringResource(R.string.inbox_failed_send_banner_retry_all_cta)
        }
    val viewCd = pluralStringResource(R.plurals.inbox_failed_send_banner_view_cd, count, count)
    val retryCd = pluralStringResource(R.plurals.inbox_failed_send_banner_retry_cd, count, count)

    Surface(
        color = colors.errorContainer,
        contentColor = colors.onErrorContainer,
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("conversation_failed_send_banner"),
    ) {
        Column {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .padding(start = 14.dp, end = 6.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.ErrorOutline,
                    contentDescription = null,
                    tint = colors.onErrorContainer,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onErrorContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier =
                        Modifier
                            .weight(1f)
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("conversation_failed_send_banner_text"),
                )
                TextButton(
                    onClick = onViewClick,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    colors =
                        ButtonDefaults.textButtonColors(
                            contentColor = colors.onErrorContainer,
                        ),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = viewCd }
                            .testTag("conversation_failed_send_view_btn"),
                ) {
                    Text(
                        text = stringResource(R.string.inbox_failed_send_banner_view_cta),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                    )
                }
                TextButton(
                    onClick = onRetryClick,
                    enabled = !summary.isRetrying,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    colors =
                        ButtonDefaults.textButtonColors(
                            contentColor = colors.onErrorContainer,
                            disabledContentColor = colors.onErrorContainer.copy(alpha = 0.45f),
                        ),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = retryCd }
                            .testTag("conversation_failed_send_retry_btn"),
                ) {
                    Text(
                        text = retryLabel,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                    )
                }
            }
            HorizontalDivider(
                thickness = 1.dp,
                color = colors.onErrorContainer.copy(alpha = 0.16f),
            )
        }
    }
}

@Composable
private fun resolveFailedSendBannerStatusText(summary: FailedSendSummaryUiState): String {
    val count = summary.failedCount.coerceAtLeast(1)
    if (summary.isRetrying) {
        val total = summary.retryTotalCount.coerceAtLeast(count)
        return if (total <= 1) {
            stringResource(R.string.inbox_failed_send_banner_retrying_single)
        } else {
            val attempted = summary.retryAttemptedCount.coerceIn(1, total)
            stringResource(R.string.inbox_failed_send_banner_retrying_progress, attempted, total)
        }
    }
    return pluralStringResource(R.plurals.inbox_failed_send_banner_count, count, count)
}
