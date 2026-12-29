package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsThreadSearchTopBar
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

private data class VaultDateFormatterKey(
    val pattern: String,
    val locale: Locale,
)

private val VAULT_HEADER_DATE_FORMATTERS = ConcurrentHashMap<VaultDateFormatterKey, DateTimeFormatter>()

private fun Long.toVaultLocalDateOrNull(zoneId: ZoneId): LocalDate? {
    if (this <= 0L) return null
    return runCatching {
        Instant.ofEpochMilli(this).atZone(zoneId).toLocalDate()
    }.getOrNull()
}

/**
 * Locale and calendar configuration used when formatting Private Vault conversation day headers.
 */
@Immutable
internal data class VaultTimelineDateConfig(
    val locale: Locale = Locale.getDefault(),
    val todayLabel: String = "Today",
    val yesterdayLabel: String = "Yesterday",
    val zoneId: ZoneId = ZoneId.systemDefault(),
    val today: LocalDate = LocalDate.now(zoneId),
)

/**
 * Timeline entry rendered inside the `reverseLayout = true` Private Vault conversation list.
 */
@Immutable
internal sealed interface PrivateVaultTimelineItem {
    val stableKey: Any

    @Immutable
    data class DayHeader(
        val dateKey: String,
        val label: String,
    ) : PrivateVaultTimelineItem {
        override val stableKey: Any
            get() = "vault_day_header_$dateKey"
    }

    @Immutable
    data class Message(
        val item: PrivateVaultConversationItem,
    ) : PrivateVaultTimelineItem {
        override val stableKey: Any
            get() = item.meta.messageMetaId
    }
}

/**
 * Formats a local calendar day as `Today`, `Yesterday`, a same-year day-and-month label,
 * or a full day-month-year label for earlier/other years.
 */
internal fun formatVaultDateHeaderLabel(
    date: LocalDate,
    dateConfig: VaultTimelineDateConfig = VaultTimelineDateConfig(),
): String {
    val pattern =
        when {
            date == dateConfig.today -> return dateConfig.todayLabel
            date == dateConfig.today.minusDays(1) -> return dateConfig.yesterdayLabel
            date.year == dateConfig.today.year -> "d MMM"
            else -> "d MMM yyyy"
        }
    val formatter =
        VAULT_HEADER_DATE_FORMATTERS.computeIfAbsent(VaultDateFormatterKey(pattern, dateConfig.locale)) { key ->
            DateTimeFormatter.ofPattern(key.pattern, key.locale)
        }
    return date.format(formatter)
}

/**
 * Builds the reversed timeline list for `LazyColumn(reverseLayout = true)` from chronological
 * vaulted messages.
 *
 * When messages span two or more distinct local calendar days, a [PrivateVaultTimelineItem.DayHeader]
 * is inserted immediately before the earliest message of each day chronologically so that in the
 * reversed list it sits directly after (and therefore renders visually above) that day's earliest
 * message while keeping index `0` anchored on the newest message. Single-day threads emit no
 * day headers.
 */
internal fun buildPrivateVaultReversedTimeline(
    messages: List<PrivateVaultConversationItem>,
    dateConfig: VaultTimelineDateConfig = VaultTimelineDateConfig(),
): List<PrivateVaultTimelineItem> {
    if (messages.isEmpty()) return emptyList()

    val distinctDates =
        messages
            .mapNotNull { it.timestampMillis.toVaultLocalDateOrNull(dateConfig.zoneId) }
            .distinct()
    val includeDayHeaders = distinctDates.size >= 2

    val chronological = ArrayList<PrivateVaultTimelineItem>(messages.size + if (includeDayHeaders) distinctDates.size else 0)
    var previousDate: LocalDate? = null
    for (message in messages) {
        val currentDate = message.timestampMillis.toVaultLocalDateOrNull(dateConfig.zoneId)
        if (includeDayHeaders && currentDate != null && currentDate != previousDate) {
            chronological +=
                PrivateVaultTimelineItem.DayHeader(
                    dateKey = currentDate.toString(),
                    label = formatVaultDateHeaderLabel(currentDate, dateConfig),
                )
        }
        if (currentDate != null) {
            previousDate = currentDate
        }
        chronological += PrivateVaultTimelineItem.Message(message)
    }
    return chronological.asReversed()
}

/**
 * Builds an index map from [PrivateVaultTimelineItem.Message] `messageMetaId` to its index in
 * [reversedTimeline] so search jump targets resolve in O(1) time.
 */
internal fun buildVaultTimelineIndexByMessageId(reversedTimeline: List<PrivateVaultTimelineItem>): Map<Long, Int> {
    if (reversedTimeline.isEmpty()) return emptyMap()
    val indexByMessageId = HashMap<Long, Int>(reversedTimeline.size)
    reversedTimeline.forEachIndexed { index, entry ->
        if (entry is PrivateVaultTimelineItem.Message) {
            indexByMessageId.putIfAbsent(entry.item.meta.messageMetaId, index)
        }
    }
    return indexByMessageId
}

/**
 * Filters already-hydrated in-memory vaulted messages using case-insensitive substring matching
 * across [PrivateVaultConversationItem.bodyText] and optional [PrivateVaultConversationItem.subject].
 * Returns matching message IDs in chronological order.
 */
internal fun computePrivateVaultSearchMatchIds(
    messages: List<PrivateVaultConversationItem>,
    query: String,
): List<Long> {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return emptyList()
    return messages
        .asSequence()
        .filter { item ->
            item.bodyText.contains(trimmed, ignoreCase = true) ||
                item.subject?.contains(trimmed, ignoreCase = true) == true
        }.map { it.meta.messageMetaId }
        .toList()
}

/**
 * Contrast-safe color pair used for inline Private Vault search match highlights.
 */
@Immutable
internal data class VaultSearchHighlightColors(
    val background: Color,
    val content: Color,
)

/**
 * Applies case-insensitive ([Locale.ROOT]) inline highlight [SpanStyle] spans to every
 * non-overlapping occurrence of the trimmed [searchQuery] inside [text].
 */
internal fun buildPrivateVaultSearchHighlightedText(
    text: String,
    searchQuery: String,
    highlightColors: VaultSearchHighlightColors,
): AnnotatedString =
    buildAnnotatedString {
        append(text)
        val trimmedQuery = searchQuery.trim()
        if (trimmedQuery.isEmpty() || text.isEmpty()) return@buildAnnotatedString
        val lowerText = text.lowercase(Locale.ROOT)
        val lowerQuery = trimmedQuery.lowercase(Locale.ROOT)
        var searchIndex = lowerText.indexOf(lowerQuery, startIndex = 0)
        while (searchIndex >= 0) {
            val endIndex = (searchIndex + lowerQuery.length).coerceAtMost(text.length)
            if (endIndex <= searchIndex) break
            addStyle(
                style =
                    SpanStyle(
                        background = highlightColors.background,
                        color = highlightColors.content,
                        fontWeight = FontWeight.SemiBold,
                    ),
                start = searchIndex,
                end = endIndex,
            )
            searchIndex = lowerText.indexOf(lowerQuery, startIndex = endIndex)
        }
    }

/**
 * Applies inline search highlights only to the [rawSubject] portion of [formattedSubject] so
 * localized prefixes such as `"Subject: "` are never highlighted when searching for `"subject"`.
 */
internal fun buildPrivateVaultHighlightedSubject(
    formattedSubject: String,
    rawSubject: String,
    searchQuery: String,
    highlightColors: VaultSearchHighlightColors,
): AnnotatedString =
    buildAnnotatedString {
        append(formattedSubject)
        val trimmedQuery = searchQuery.trim()
        if (trimmedQuery.isEmpty() || rawSubject.isEmpty()) return@buildAnnotatedString
        val subjectOffset = formattedSubject.lastIndexOf(rawSubject)
        if (subjectOffset < 0) return@buildAnnotatedString
        val lowerSubject = rawSubject.lowercase(Locale.ROOT)
        val lowerQuery = trimmedQuery.lowercase(Locale.ROOT)
        var searchIndex = lowerSubject.indexOf(lowerQuery, startIndex = 0)
        while (searchIndex >= 0) {
            val startIndex = subjectOffset + searchIndex
            val endIndex = (startIndex + lowerQuery.length).coerceAtMost(formattedSubject.length)
            if (endIndex <= startIndex) break
            addStyle(
                style =
                    SpanStyle(
                        background = highlightColors.background,
                        color = highlightColors.content,
                        fontWeight = FontWeight.SemiBold,
                    ),
                start = startIndex,
                end = endIndex,
            )
            searchIndex = lowerSubject.indexOf(lowerQuery, startIndex = searchIndex + lowerQuery.length)
        }
    }

/**
 * Advances or rewinds the active search match index with wrap-around.
 */
internal fun stepPrivateVaultSearchMatchIndex(
    currentIndex: Int,
    matchCount: Int,
    forward: Boolean,
): Int {
    if (matchCount <= 0) return -1
    return if (forward) {
        if (currentIndex < 0 || currentIndex >= matchCount - 1) 0 else currentIndex + 1
    } else {
        if (currentIndex <= 0 || currentIndex >= matchCount) matchCount - 1 else currentIndex - 1
    }
}

@Composable
internal fun PrivateVaultDateHeaderPill(
    label: String,
    dateKey: String,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder
    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            color = colors.surfaceContainerHigh,
            shape = CircleShape,
            border = BorderStroke(1.dp, controlBorder),
            modifier =
                Modifier
                    .semantics(mergeDescendants = true) { heading() }
                    .testTag("vault_thread_date_header_$dateKey"),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
internal fun PrivateVaultConversationSearchTopBar(
    query: String,
    matchCount: Int,
    activeMatchIndex: Int,
    onQueryChange: (String) -> Unit,
    onCloseClick: () -> Unit,
    onPreviousMatchClick: () -> Unit,
    onNextMatchClick: () -> Unit,
    modifier: Modifier = Modifier,
    isSearchPending: Boolean = false,
) {
    PrivateSmsThreadSearchTopBar(
        query = query,
        matchCount = matchCount,
        activeMatchIndex = activeMatchIndex,
        onQueryChange = onQueryChange,
        onCloseClick = onCloseClick,
        onPreviousMatchClick = onPreviousMatchClick,
        onNextMatchClick = onNextMatchClick,
        searchLabel = stringResource(R.string.private_vault_thread_search_label),
        searchPlaceholder = stringResource(R.string.private_vault_thread_search_placeholder),
        closeContentDescription = stringResource(R.string.private_vault_thread_search_close_cd),
        clearContentDescription = stringResource(R.string.private_vault_thread_search_clear_cd),
        previousMatchContentDescription = stringResource(R.string.private_vault_thread_search_prev_cd),
        nextMatchContentDescription = stringResource(R.string.private_vault_thread_search_next_cd),
        barTestTag = "vault_thread_search_bar",
        closeTestTag = "vault_thread_search_close",
        inputTestTag = "vault_thread_search_input",
        clearTestTag = "vault_thread_search_clear",
        counterTestTag = "vault_thread_search_counter",
        previousTestTag = "vault_thread_search_prev",
        nextTestTag = "vault_thread_search_next",
        showCounter = query.isNotBlank() && !isSearchPending,
        isSearching = isSearchPending,
        modifier = modifier,
    )
}
