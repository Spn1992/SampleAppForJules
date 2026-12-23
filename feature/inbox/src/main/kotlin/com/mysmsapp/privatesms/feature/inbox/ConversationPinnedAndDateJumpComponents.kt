package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.database.PinnedMessageEntity
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import java.time.LocalDate
import java.time.ZoneId

private const val PINNED_PREVIEW_MAX_LENGTH = 160
private val PINNED_PREVIEW_WHITESPACE_REGEX = Regex("\\s+")

/**
 * UI representation of the single active pinned message rendered in the sticky banner below the
 * conversation top bar.
 */
data class PinnedConversationMessageUiModel(
    val messageId: String,
    val previewText: String,
    val messageTimestampEpochMillis: Long,
    val isVerifiedProviderBacked: Boolean = false,
)

internal fun PinnedMessageEntity.toUiModel(isVerifiedProviderBacked: Boolean = false): PinnedConversationMessageUiModel =
    PinnedConversationMessageUiModel(
        messageId = messageId,
        previewText = previewText,
        messageTimestampEpochMillis = messageTimestampEpochMillis,
        isVerifiedProviderBacked = isVerifiedProviderBacked,
    )

internal fun buildPinnedMessagePreview(
    body: String,
    attachmentFallback: String,
): String {
    val collapsed =
        body
            .replace('\n', ' ')
            .replace('\r', ' ')
            .replace(PINNED_PREVIEW_WHITESPACE_REGEX, " ")
            .trim()
    val candidate = collapsed.ifEmpty { attachmentFallback }
    return if (candidate.length <= PINNED_PREVIEW_MAX_LENGTH) {
        candidate
    } else {
        candidate.take(PINNED_PREVIEW_MAX_LENGTH - 1).trimEnd() + "…"
    }
}

/**
 * Resolves the canonical message ID of the first message (in ascending chronological order) whose
 * timestamp falls on or after the start of [targetEpochDay] in [zoneId].
 *
 * Returns `null` when all supplied messages occur strictly before the selected local day.
 */
internal fun resolveMessageIdForDateJump(
    messages: List<EvaluatedSmsMessage>,
    targetEpochDay: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
): String? {
    if (messages.isEmpty()) return null
    val startOfDayEpochMillis =
        LocalDate
            .ofEpochDay(targetEpochDay)
            .atStartOfDay(zoneId)
            .toInstant()
            .toEpochMilli()
    var bestMessageId: String? = null
    var bestTimestamp = Long.MAX_VALUE
    for (message in messages) {
        val timestamp = message.sms.timestampEpochMs
        if (timestamp >= startOfDayEpochMillis && (bestMessageId == null || timestamp < bestTimestamp)) {
            bestTimestamp = timestamp
            bestMessageId = message.sms.messageId
        }
    }
    return bestMessageId
}

/**
 * Sticky pinned message banner shown directly below the conversation top bar.
 * Tapping the banner jumps to and highlights the pinned message; tapping the close icon unpins it.
 */
@Composable
internal fun ConversationPinnedMessageBanner(
    pinnedMessage: PinnedConversationMessageUiModel,
    onJumpClick: () -> Unit,
    onUnpinClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    val bannerLabel = stringResource(R.string.inbox_pinned_banner_label)
    val jumpActionLabel = stringResource(R.string.inbox_pinned_banner_jump_action)
    val bannerSummaryCd =
        stringResource(
            R.string.inbox_pinned_banner_cd,
            pinnedMessage.previewText,
        )

    Surface(
        color = colors.surfaceContainerLow,
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("conversation_pinned_banner"),
    ) {
        Column {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clickable(
                                role = Role.Button,
                                onClickLabel = jumpActionLabel,
                                onClick = onJumpClick,
                            ).semantics(mergeDescendants = true) {
                                contentDescription = bannerSummaryCd
                            }.testTag("conversation_pinned_banner_jump"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.PushPin,
                        contentDescription = null,
                        tint = colors.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(1.dp),
                    ) {
                        Text(
                            text = bannerLabel,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = pinnedMessage.previewText,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("conversation_pinned_banner_preview"),
                        )
                    }
                }
                IconButton(
                    onClick = onUnpinClick,
                    modifier =
                        Modifier
                            .size(48.dp)
                            .testTag("conversation_pinned_banner_unpin"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.inbox_pinned_banner_unpin_cd),
                        tint = colors.onSurfaceVariant,
                    )
                }
            }
            HorizontalDivider(
                thickness = 1.dp,
                color = extended.cardBorder,
            )
        }
    }
}

/**
 * Accessible status banner with polite live-region announcements for date-jump and pinned-jump
 * outcomes (e.g., no messages on/after the picked day, or pagination cap reached with a Load older
 * action).
 */
@Composable
internal fun ConversationDateJumpStatusBanner(
    message: String,
    showLoadOlderAction: Boolean,
    isLoadingOlderMessages: Boolean,
    onLoadOlderClick: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current

    Surface(
        color = colors.surfaceContainerLow,
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("conversation_date_jump_status_banner"),
    ) {
        Column {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.DateRange,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(18.dp),
                )
                FlowRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        modifier =
                            Modifier
                                .semantics { liveRegion = LiveRegionMode.Polite }
                                .testTag("conversation_date_jump_status_text"),
                    )
                    if (showLoadOlderAction) {
                        TextButton(
                            onClick = onLoadOlderClick,
                            enabled = !isLoadingOlderMessages,
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("conversation_date_jump_load_older"),
                        ) {
                            Text(
                                text =
                                    stringResource(
                                        if (isLoadingOlderMessages) {
                                            R.string.inbox_thread_search_loading_older
                                        } else {
                                            R.string.inbox_thread_search_load_older
                                        },
                                    ),
                                color = colors.primary,
                            )
                        }
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier =
                        Modifier
                            .size(48.dp)
                            .testTag("conversation_date_jump_status_dismiss"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.inbox_date_jump_status_dismiss_cd),
                        tint = colors.onSurfaceVariant,
                    )
                }
            }
            HorizontalDivider(
                thickness = 1.dp,
                color = extended.cardBorder,
            )
        }
    }
}
