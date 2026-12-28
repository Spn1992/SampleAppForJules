package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveHeaderRow
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSearchField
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
 * Returns the index of [messageMetaId] in [reversedTimeline], or `-1` if absent.
 */
internal fun findVaultTimelineIndexForMessage(
    reversedTimeline: List<PrivateVaultTimelineItem>,
    messageMetaId: Long,
): Int =
    reversedTimeline.indexOfFirst { entry ->
        entry is PrivateVaultTimelineItem.Message && entry.item.meta.messageMetaId == messageMetaId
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
 * Formats the live match counter as `current / total` (or `0 / 0` when no match exists for a
 * non-blank query, or empty when [query] is blank).
 */
internal fun formatPrivateVaultSearchCounter(
    query: String,
    matchCount: Int,
    activeMatchIndex: Int,
): String {
    if (query.isBlank()) return ""
    if (matchCount <= 0 || activeMatchIndex !in 0 until matchCount) return "0 / 0"
    return "${activeMatchIndex + 1} / $matchCount"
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
            modifier = Modifier.testTag("vault_thread_date_header_$dateKey"),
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
    val colors = MaterialTheme.colorScheme
    val counterLabel =
        if (isSearchPending && matchCount == 0) {
            ""
        } else {
            formatPrivateVaultSearchCounter(
                query = query,
                matchCount = matchCount,
                activeMatchIndex = activeMatchIndex,
            )
        }
    val hasMatches = matchCount > 0

    Surface(
        color = colors.surfaceContainerLow,
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("vault_thread_search_bar"),
    ) {
        Column(modifier = Modifier.statusBarsPadding()) {
            AdaptiveHeaderRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                horizontalSpacing = 2.dp,
                verticalSpacing = 4.dp,
                minWidthForInline = 520.dp,
                titleContent = { titleModifier ->
                    Row(
                        modifier = titleModifier,
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        IconButton(
                            onClick = onCloseClick,
                            modifier =
                                Modifier
                                    .size(48.dp)
                                    .testTag("vault_thread_search_close"),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.private_vault_thread_search_close_cd),
                                tint = colors.onSurface,
                            )
                        }

                        PrivateSmsSearchField(
                            value = query,
                            onValueChange = onQueryChange,
                            label = stringResource(R.string.private_vault_thread_search_label),
                            placeholder = stringResource(R.string.private_vault_thread_search_placeholder),
                            clearButtonContentDescription = stringResource(R.string.private_vault_thread_search_clear_cd),
                            clearButtonTestTag = "vault_thread_search_clear",
                            onClear = { onQueryChange("") },
                            shape = MaterialTheme.shapes.extraLarge,
                            colors =
                                OutlinedTextFieldDefaults.colors(
                                    focusedTextColor = colors.onSurface,
                                    unfocusedTextColor = colors.onSurface,
                                    focusedContainerColor = colors.surfaceContainerLowest,
                                    unfocusedContainerColor = colors.surfaceContainerLowest,
                                    focusedBorderColor = colors.primary,
                                    unfocusedBorderColor = colors.outline,
                                ),
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("vault_thread_search_input"),
                        )
                    }
                },
                trailingContent = {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (counterLabel.isNotEmpty()) {
                            Text(
                                text = counterLabel,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                                color = colors.onSurfaceVariant,
                                modifier =
                                    Modifier
                                        .padding(horizontal = 6.dp)
                                        .semantics { liveRegion = LiveRegionMode.Polite }
                                        .testTag("vault_thread_search_counter"),
                            )
                        }

                        IconButton(
                            onClick = onPreviousMatchClick,
                            enabled = hasMatches,
                            modifier =
                                Modifier
                                    .size(48.dp)
                                    .testTag("vault_thread_search_prev"),
                        ) {
                            Icon(
                                imageVector = Icons.Default.KeyboardArrowUp,
                                contentDescription = stringResource(R.string.private_vault_thread_search_prev_cd),
                                tint = if (hasMatches) colors.onSurface else colors.onSurfaceVariant.copy(alpha = 0.4f),
                            )
                        }

                        IconButton(
                            onClick = onNextMatchClick,
                            enabled = hasMatches,
                            modifier =
                                Modifier
                                    .size(48.dp)
                                    .testTag("vault_thread_search_next"),
                        ) {
                            Icon(
                                imageVector = Icons.Default.KeyboardArrowDown,
                                contentDescription = stringResource(R.string.private_vault_thread_search_next_cd),
                                tint = if (hasMatches) colors.onSurface else colors.onSurfaceVariant.copy(alpha = 0.4f),
                            )
                        }
                    }
                },
            )

            HorizontalDivider(
                thickness = 1.dp,
                color = LocalPrivateSmsExtendedColors.current.cardBorder,
            )
        }
    }
}
