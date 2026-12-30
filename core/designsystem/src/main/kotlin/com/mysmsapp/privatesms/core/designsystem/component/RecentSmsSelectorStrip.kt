package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord

private const val DEFAULT_RECENT_SMS_SNIPPET_LENGTH = 28
private val WHITESPACE_RUN_REGEX = Regex("\\s+")

/**
 * Formats a recent SMS chip label with the sender address followed by a concise normalized body
 * snippet so duplicate senders remain distinct for sighted and screen-reader users
 * (WCAG 2.2 SC 2.4.6 / Technique G131).
 */
fun formatRecentSmsChipLabel(
    sms: PassbookSmsRecord,
    maxSnippetLength: Int = DEFAULT_RECENT_SMS_SNIPPET_LENGTH,
): String {
    val sender = sms.senderAddress.trim()
    val normalizedBody = sms.body.trim().replace(WHITESPACE_RUN_REGEX, " ")
    if (normalizedBody.isEmpty() || maxSnippetLength <= 0) {
        return sender
    }
    val snippet =
        if (normalizedBody.length > maxSnippetLength) {
            normalizedBody.take(maxSnippetLength).trimEnd() + "…"
        } else {
            normalizedBody
        }
    return if (sender.isEmpty()) snippet else "$sender · $snippet"
}

/**
 * Shared accessible recent SMS selector strip built on [PrivateSmsSingleSelectChipGroup] with
 * [SingleSelectChipLayout.FlowWrap], [SingleSelectChipGroupScope.RadioChip] items,
 * [adaptiveMaxLines], and contextual sender + snippet labels (WCAG 2.2 SC 1.3.1, SC 1.4.4,
 * SC 1.4.10, SC 2.4.6, and SC 4.1.2).
 */
@Suppress("LongParameterList")
@Composable
fun RecentSmsSelectorStrip(
    messages: List<PassbookSmsRecord>,
    isSelected: (PassbookSmsRecord) -> Boolean,
    onSelect: (PassbookSmsRecord) -> Unit,
    chipTestTag: (PassbookSmsRecord) -> String,
    modifier: Modifier = Modifier,
    maxItems: Int = 15,
    maxSnippetLength: Int = DEFAULT_RECENT_SMS_SNIPPET_LENGTH,
) {
    if (messages.isEmpty()) return
    val visibleMessages = messages.take(maxItems)
    val labelMaxLines = adaptiveMaxLines(standardMaxLines = 1)
    val labelOverflow = adaptiveTextOverflow()

    PrivateSmsSingleSelectChipGroup(
        layout = SingleSelectChipLayout.FlowWrap,
        modifier = modifier,
    ) {
        visibleMessages.forEach { sms ->
            RadioChip(
                selected = isSelected(sms),
                onClick = { onSelect(sms) },
                label = {
                    Text(
                        text = formatRecentSmsChipLabel(sms = sms, maxSnippetLength = maxSnippetLength),
                        maxLines = labelMaxLines,
                        overflow = labelOverflow,
                    )
                },
                modifier = Modifier.testTag(chipTestTag(sms)),
            )
        }
    }
}
