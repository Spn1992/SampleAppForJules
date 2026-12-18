package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.designsystem.component.ScreenTopBar
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.AccountMaskValidator
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord

private fun isOrderedDescendingByTimestamp(messages: List<PassbookSmsRecord>): Boolean {
    for (index in 1 until messages.size) {
        if (messages[index - 1].timestampEpochMillis < messages[index].timestampEpochMillis) {
            return false
        }
    }
    return true
}

private fun promoteHighlightedMessages(
    messages: List<PassbookSmsRecord>,
    highlightedSmsId: String,
): List<PassbookSmsRecord> {
    var highlightedCount = 0
    var firstHighlightedIndex = -1
    for (index in messages.indices) {
        if (messages[index].smsId == highlightedSmsId) {
            if (firstHighlightedIndex == -1) {
                firstHighlightedIndex = index
            }
            highlightedCount += 1
        }
    }
    if (highlightedCount == 0 || (highlightedCount == 1 && firstHighlightedIndex == 0)) {
        return messages
    }
    val promoted = ArrayList<PassbookSmsRecord>(messages.size)
    messages.filterTo(promoted) { it.smsId == highlightedSmsId }
    messages.filterTo(promoted) { it.smsId != highlightedSmsId }
    return promoted
}

internal fun orderAllMessagesForDisplay(
    messages: List<PassbookSmsRecord>,
    highlightedSmsId: String?,
): List<PassbookSmsRecord> {
    if (messages.size <= 1) return messages
    if (!isOrderedDescendingByTimestamp(messages)) {
        return messages.sortedWith(
            compareByDescending<PassbookSmsRecord> { it.smsId == highlightedSmsId }
                .thenByDescending { it.timestampEpochMillis },
        )
    }
    return if (highlightedSmsId == null) {
        messages
    } else {
        promoteHighlightedMessages(messages, highlightedSmsId)
    }
}

/**
 * Enforces SPEC.md Section 4.1 Golden Rule:
 * Every message stays reachable in All Messages, and Passbook deep-links directly to its source SMS.
 */
@Composable
fun AllMessagesScreen(
    messages: List<PassbookSmsRecord>,
    highlightedSmsId: String?,
    modifier: Modifier = Modifier,
    resolvedDisplayNamesByAddress: Map<String, String> = emptyMap(),
    onMessageClick: (PassbookSmsRecord) -> Unit = {},
) {
    val ordered =
        remember(messages, highlightedSmsId) {
            orderAllMessagesForDisplay(messages, highlightedSmsId)
        }

    Column(
        modifier =
            modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ScreenTopBar(
            title = stringResource(R.string.all_messages_title, messages.size),
            subtitle = stringResource(R.string.all_messages_subtitle),
            titleSubtitleSpacing = 2.dp,
        )

        if (ordered.isEmpty()) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Polite },
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(R.string.all_messages_empty_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = stringResource(R.string.all_messages_empty_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(ordered, key = { it.smsId }) { sms ->
                    val isHighlighted = sms.smsId == highlightedSmsId
                    val resolvedName =
                        resolvedDisplayNamesByAddress[sms.senderAddress]
                            ?.trim()
                            ?.takeIf { it.isNotEmpty() }
                    val displayTitle = resolvedName ?: sms.senderAddress
                    val showAddressCaption =
                        resolvedName != null &&
                            !resolvedName.equals(sms.senderAddress.trim(), ignoreCase = true)
                    val formattedDate =
                        remember(sms.timestampEpochMillis) {
                            SmsDateFormatter.formatDayMonth(sms.timestampEpochMillis)
                        }
                    val redactedBody =
                        remember(sms.body) {
                            AccountMaskValidator.redactAccountRuns(sms.body)
                        }
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color =
                            if (isHighlighted) {
                                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerLowest
                            },
                        border =
                            BorderStroke(
                                width = if (isHighlighted) 1.5.dp else 1.dp,
                                color =
                                    if (isHighlighted) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        LocalPrivateSmsExtendedColors.current.controlBorder
                                    },
                            ),
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable(
                                    role = Role.Button,
                                    onClickLabel = stringResource(R.string.all_messages_open_conversation_action, displayTitle),
                                    onClick = { onMessageClick(sms) },
                                ).testTag("all_messages_card_${sms.smsId}"),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = displayTitle,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    if (isHighlighted) {
                                        Surface(
                                            shape = RoundedCornerShape(50),
                                            color = MaterialTheme.colorScheme.primary,
                                        ) {
                                            Text(
                                                text = stringResource(R.string.all_messages_linked_message_badge),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onPrimary,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = formattedDate,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (showAddressCaption) {
                                Text(
                                    text = sms.senderAddress,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.testTag("all_messages_address_${sms.smsId}"),
                                )
                            }
                            Text(
                                text = redactedBody,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}
