package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveHeaderRow
import com.mysmsapp.privatesms.core.designsystem.component.CustomDateRangeDialog
import com.mysmsapp.privatesms.core.designsystem.component.CustomDateRangeDialogCopy
import com.mysmsapp.privatesms.core.designsystem.component.CustomDateRangeDialogTags
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

private const val MILLIS_PER_DAY = 86_400_000L
private const val SNIPPET_LEADING_CONTEXT_CHARS = 40
internal const val MAX_THREAD_SEARCH_SNIPPET_CHARS = 160
private val THREAD_SEARCH_WHITESPACE_REGEX = Regex("\\s+")

@Immutable
sealed interface ThreadSearchSenderFilter {
    data object All : ThreadSearchSenderFilter

    data object FromMe : ThreadSearchSenderFilter

    data object FromContact : ThreadSearchSenderFilter

    data class Participant(
        val address: String,
        val displayLabel: String,
    ) : ThreadSearchSenderFilter
}

enum class ThreadSearchDateRangePreset(
    val windowDays: Long?,
) {
    ANY(null),
    LAST_7_DAYS(7L),
    LAST_30_DAYS(30L),
    LAST_90_DAYS(90L),
    CUSTOM(null),
}

@Immutable
internal data class ThreadSearchFilterBounds(
    val isOutbound: Boolean? = null,
    val senderNormalizedAddress: String? = null,
    val minTimestampMillis: Long? = null,
    val maxTimestampMillis: Long? = null,
) {
    val hasActiveFilters: Boolean
        get() =
            isOutbound != null ||
                !senderNormalizedAddress.isNullOrEmpty() ||
                minTimestampMillis != null ||
                maxTimestampMillis != null
}

@Immutable
data class ThreadSearchFilterState(
    val senderFilter: ThreadSearchSenderFilter = ThreadSearchSenderFilter.All,
    val dateRangePreset: ThreadSearchDateRangePreset = ThreadSearchDateRangePreset.ANY,
    val customStartEpochMillis: Long? = null,
    val customEndEpochMillis: Long? = null,
) {
    val hasActiveFilters: Boolean
        get() =
            senderFilter != ThreadSearchSenderFilter.All ||
                dateRangePreset != ThreadSearchDateRangePreset.ANY

    internal fun toQueryBounds(nowMillis: Long = System.currentTimeMillis()): ThreadSearchFilterBounds {
        val (isOutbound, senderNormalized) =
            when (val sender = senderFilter) {
                ThreadSearchSenderFilter.All -> null to null
                ThreadSearchSenderFilter.FromMe -> true to null
                ThreadSearchSenderFilter.FromContact -> false to null
                is ThreadSearchSenderFilter.Participant ->
                    false to SenderAddressNormalizer.DEFAULT.normalize(sender.address).takeIf { it.isNotEmpty() }
            }
        val (minTs, maxTs) =
            when (dateRangePreset) {
                ThreadSearchDateRangePreset.ANY -> null to null
                ThreadSearchDateRangePreset.CUSTOM -> customStartEpochMillis to customEndEpochMillis
                ThreadSearchDateRangePreset.LAST_7_DAYS,
                ThreadSearchDateRangePreset.LAST_30_DAYS,
                ThreadSearchDateRangePreset.LAST_90_DAYS,
                -> {
                    val days = dateRangePreset.windowDays ?: 0L
                    (nowMillis - days * MILLIS_PER_DAY).coerceAtLeast(0L) to null
                }
            }
        return ThreadSearchFilterBounds(
            isOutbound = isOutbound,
            senderNormalizedAddress = senderNormalized,
            minTimestampMillis = minTs,
            maxTimestampMillis = maxTs,
        )
    }
}

@Immutable
data class ThreadSearchResultItem(
    val messageId: String,
    val timestampEpochMs: Long,
    val snippet: String,
    val senderAddress: String = "",
    val isOutbound: Boolean = false,
)

internal fun buildBoundedThreadSearchSnippet(
    body: String,
    query: String,
    maxChars: Int = MAX_THREAD_SEARCH_SNIPPET_CHARS,
): String {
    val collapsed = body.replace(THREAD_SEARCH_WHITESPACE_REGEX, " ").trim()
    if (collapsed.isEmpty()) return ""
    val effectiveMax = maxChars.coerceAtLeast(16)
    if (collapsed.length <= effectiveMax) return collapsed
    val trimmedQuery = query.trim()
    val matchIndex =
        if (trimmedQuery.isNotEmpty()) {
            collapsed.lowercase(Locale.ROOT).indexOf(trimmedQuery.lowercase(Locale.ROOT))
        } else {
            -1
        }
    val start =
        if (matchIndex > SNIPPET_LEADING_CONTEXT_CHARS) {
            (matchIndex - SNIPPET_LEADING_CONTEXT_CHARS).coerceAtMost((collapsed.length - effectiveMax).coerceAtLeast(0))
        } else {
            0
        }
    val end = (start + effectiveMax).coerceAtMost(collapsed.length)
    val prefix = if (start > 0) "…" else ""
    val suffix = if (end < collapsed.length) "…" else ""
    return prefix + collapsed.substring(start, end).trim() + suffix
}

internal fun buildHighlightedThreadSearchSnippet(
    snippet: String,
    query: String,
    highlightBackground: Color,
    highlightTextColor: Color,
): AnnotatedString {
    val trimmedQuery = query.trim()
    if (snippet.isEmpty() || trimmedQuery.isEmpty()) return AnnotatedString(snippet)
    val lowerSnippet = snippet.lowercase(Locale.ROOT)
    val lowerQuery = trimmedQuery.lowercase(Locale.ROOT)
    return buildAnnotatedString {
        append(snippet)
        var searchFrom = 0
        while (searchFrom < lowerSnippet.length) {
            val matchStart = lowerSnippet.indexOf(lowerQuery, startIndex = searchFrom)
            if (matchStart < 0) break
            val matchEnd = (matchStart + lowerQuery.length).coerceAtMost(snippet.length)
            addStyle(
                style =
                    SpanStyle(
                        background = highlightBackground,
                        color = highlightTextColor,
                        fontWeight = FontWeight.SemiBold,
                    ),
                start = matchStart,
                end = matchEnd,
            )
            searchFrom = matchEnd.coerceAtLeast(matchStart + 1)
        }
    }
}

internal fun resolveThreadSearchSenderLabel(
    item: ThreadSearchResultItem,
    senderDisplayNamesByAddress: Map<String, String>,
    fallbackContactName: String,
    meLabel: String,
): String {
    if (item.isOutbound) return meLabel
    val direct = senderDisplayNamesByAddress[item.senderAddress]?.takeIf { it.isNotBlank() }
    if (direct != null) return direct
    val normalizedTarget = SenderAddressNormalizer.DEFAULT.normalize(item.senderAddress)
    if (normalizedTarget.isNotEmpty()) {
        val normalizedMatch =
            senderDisplayNamesByAddress.entries
                .firstOrNull { (addr, name) ->
                    name.isNotBlank() && SenderAddressNormalizer.DEFAULT.normalize(addr) == normalizedTarget
                }?.value
        if (normalizedMatch != null) return normalizedMatch
    }
    return fallbackContactName.takeIf { it.isNotBlank() } ?: item.senderAddress
}

private fun formatThreadSearchResultTimestamp(
    timestampEpochMs: Long,
    locale: Locale,
): String {
    if (timestampEpochMs <= 0L) return ""
    val zoned = Instant.ofEpochMilli(timestampEpochMs).atZone(ZoneId.systemDefault())
    val formatter = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(locale)
    return zoned.format(formatter)
}

@Composable
internal fun ConversationThreadSearchResultsList(
    query: String,
    results: List<ThreadSearchResultItem>,
    senderDisplayNamesByAddress: Map<String, String>,
    fallbackContactName: String,
    hasActiveFilters: Boolean,
    isSearchingFullHistory: Boolean,
    onSelectResult: (String) -> Unit,
    modifier: Modifier = Modifier,
    onClearFilters: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val locale = LocalLocale.current.platformLocale
    val meLabel = stringResource(R.string.inbox_thread_search_sender_me)
    val orderedResults = remember(results) { results.asReversed() }

    Surface(
        color = colors.surface,
        modifier =
            modifier
                .fillMaxSize()
                .testTag("conversation_thread_search_results_list_container"),
    ) {
        if (orderedResults.isEmpty()) {
            val isFilteredEmptyState = !isSearchingFullHistory && hasActiveFilters
            val emptyMessage =
                when {
                    isSearchingFullHistory -> stringResource(R.string.inbox_thread_search_scanning_history)
                    query.isBlank() && !hasActiveFilters -> stringResource(R.string.inbox_thread_search_results_empty_query)
                    hasActiveFilters -> stringResource(R.string.inbox_thread_search_results_empty_filtered)
                    else -> stringResource(R.string.inbox_thread_search_results_empty_matches)
                }
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(24.dp)
                        .testTag("conversation_thread_search_results_empty"),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    AccessibleInlineStatusText(
                        text = emptyMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                    if (isFilteredEmptyState && onClearFilters != null) {
                        TextButton(
                            onClick = onClearFilters,
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("conversation_thread_search_clear_filters"),
                        ) {
                            Text(
                                text = stringResource(R.string.inbox_thread_search_clear_filters),
                                color = colors.primary,
                            )
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .testTag("conversation_thread_search_results_list"),
                contentPadding = PaddingValues(vertical = 4.dp),
            ) {
                items(
                    items = orderedResults,
                    key = { it.messageId },
                ) { item ->
                    val senderLabel =
                        remember(item, senderDisplayNamesByAddress, fallbackContactName, meLabel) {
                            resolveThreadSearchSenderLabel(
                                item = item,
                                senderDisplayNamesByAddress = senderDisplayNamesByAddress,
                                fallbackContactName = fallbackContactName,
                                meLabel = meLabel,
                            )
                        }
                    val formattedTime =
                        remember(item.timestampEpochMs, locale) {
                            formatThreadSearchResultTimestamp(item.timestampEpochMs, locale)
                        }
                    val highlightedSnippet =
                        remember(item.snippet, query, colors.primaryContainer, colors.onPrimaryContainer) {
                            buildHighlightedThreadSearchSnippet(
                                snippet = item.snippet,
                                query = query,
                                highlightBackground = colors.primaryContainer,
                                highlightTextColor = colors.onPrimaryContainer,
                            )
                        }
                    ThreadSearchResultRow(
                        messageId = item.messageId,
                        senderLabel = senderLabel,
                        formattedTimestamp = formattedTime,
                        highlightedSnippet = highlightedSnippet,
                        dividerColor = extendedColors.cardBorder,
                        onClick = { onSelectResult(item.messageId) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ThreadSearchResultRow(
    messageId: String,
    senderLabel: String,
    formattedTimestamp: String,
    highlightedSnippet: AnnotatedString,
    dividerColor: Color,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val jumpActionLabel = stringResource(R.string.inbox_thread_search_result_jump_action)
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(
                    role = Role.Button,
                    onClickLabel = jumpActionLabel,
                    onClick = onClick,
                ).semantics(mergeDescendants = true) {}
                .testTag("conversation_thread_search_result_$messageId"),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            AdaptiveHeaderRow(
                horizontalSpacing = 8.dp,
                verticalSpacing = 2.dp,
                titleContent = { titleModifier ->
                    Text(
                        text = senderLabel,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.onSurface,
                        modifier = titleModifier,
                    )
                },
                trailingContent = {
                    if (formattedTimestamp.isNotEmpty()) {
                        Text(
                            text = formattedTimestamp,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                },
            )
            Text(
                text = highlightedSnippet,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        HorizontalDivider(
            thickness = 1.dp,
            color = dividerColor,
        )
    }
}

@Composable
internal fun ThreadSearchCustomDateRangeDialog(
    initialStartEpochMs: Long?,
    initialEndEpochMs: Long?,
    onDismiss: () -> Unit,
    onApply: (startEpochMs: Long?, endEpochMs: Long?) -> Unit,
    onSelectAnyTime: () -> Unit,
) {
    CustomDateRangeDialog(
        initialStartEpochMs = initialStartEpochMs,
        initialEndEpochMs = initialEndEpochMs,
        onDismiss = onDismiss,
        onApply = onApply,
        onSelectAll = onSelectAnyTime,
        tags =
            CustomDateRangeDialogTags(
                dialogTag = "conversation_thread_search_custom_range_dialog",
                pickerTag = "conversation_thread_search_custom_range_picker",
                startChipTag = "conversation_thread_search_custom_range_start_chip",
                endChipTag = "conversation_thread_search_custom_range_end_chip",
                errorTextTag = "conversation_thread_search_custom_range_error",
                helperTextTag = "conversation_thread_search_custom_range_helper",
                allButtonTag = "conversation_thread_search_custom_range_all_btn",
                cancelButtonTag = "conversation_thread_search_custom_range_cancel_btn",
                applyButtonTag = "conversation_thread_search_custom_range_apply_btn",
            ),
        copy =
            CustomDateRangeDialogCopy(
                title = stringResource(R.string.inbox_thread_search_custom_range_title),
                openBoundLabel = stringResource(R.string.inbox_thread_search_custom_range_open_bound),
                startChipFormatRes = R.string.inbox_thread_search_custom_range_start_chip,
                endChipFormatRes = R.string.inbox_thread_search_custom_range_end_chip,
                clearStartContentDescription = stringResource(R.string.inbox_thread_search_custom_range_clear_start_cd),
                clearEndContentDescription = stringResource(R.string.inbox_thread_search_custom_range_clear_end_cd),
                invertedErrorText = stringResource(R.string.inbox_thread_search_custom_range_inverted_error),
                emptyHintText = stringResource(R.string.inbox_thread_search_custom_range_empty_hint),
                validHintText = stringResource(R.string.inbox_thread_search_custom_range_valid_hint),
                allButtonLabel = stringResource(R.string.inbox_thread_search_custom_range_all),
                cancelButtonLabel = stringResource(R.string.inbox_thread_search_custom_range_cancel),
                applyButtonLabel = stringResource(R.string.inbox_thread_search_custom_range_apply),
            ),
    )
}
