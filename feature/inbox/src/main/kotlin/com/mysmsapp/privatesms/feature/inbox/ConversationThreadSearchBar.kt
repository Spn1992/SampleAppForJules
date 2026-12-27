package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSearchField
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import java.util.Locale

internal fun computeThreadSearchMatchIds(
    messages: List<EvaluatedSmsMessage>,
    query: String,
): List<String> {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return emptyList()
    val lowerQuery = trimmed.lowercase(Locale.ROOT)
    return messages
        .asSequence()
        .filter {
            it.sms.body
                .lowercase(Locale.ROOT)
                .contains(lowerQuery)
        }.map { it.sms.messageId }
        .toList()
}

internal fun formatThreadSearchCounter(
    query: String,
    matchCount: Int,
    activeMatchIndex: Int,
): String {
    if (query.isBlank()) return ""
    if (matchCount <= 0 || activeMatchIndex !in 0 until matchCount) return "0 / 0"
    return "${activeMatchIndex + 1} / $matchCount"
}

@Composable
internal fun ConversationThreadSearchTopBar(
    query: String,
    matchCount: Int,
    activeMatchIndex: Int,
    hasMoreOlderMessages: Boolean,
    isLoadingOlderMessages: Boolean,
    onQueryChange: (String) -> Unit,
    onCloseClick: () -> Unit,
    onPreviousMatchClick: () -> Unit,
    onNextMatchClick: () -> Unit,
    onLoadOlderClick: () -> Unit,
    modifier: Modifier = Modifier,
    isSearchingFullHistory: Boolean = false,
    isFullHistorySearchSupported: Boolean = false,
    isSearchTruncated: Boolean = false,
    isJumpLoadCapped: Boolean = false,
    onContinueSearchClick: (() -> Unit)? = null,
    onJumpToDateClick: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val counterLabel = formatThreadSearchCounter(query, matchCount, activeMatchIndex)
    val hasMatches = matchCount > 0

    Surface(
        color = colors.surfaceContainerLow,
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("conversation_thread_search_bar"),
    ) {
        Column(modifier = Modifier.statusBarsPadding()) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                IconButton(
                    onClick = onCloseClick,
                    modifier =
                        Modifier
                            .size(48.dp)
                            .testTag("conversation_thread_search_close"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.inbox_thread_search_close_cd),
                        tint = colors.onSurface,
                    )
                }

                val searchLabel = stringResource(R.string.inbox_thread_search_placeholder)
                PrivateSmsSearchField(
                    value = query,
                    onValueChange = onQueryChange,
                    label = searchLabel,
                    placeholder = searchLabel,
                    clearButtonContentDescription = stringResource(R.string.inbox_thread_search_clear_cd),
                    clearButtonTestTag = "conversation_thread_search_clear",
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
                            .testTag("conversation_thread_search_input"),
                )

                if (counterLabel.isNotEmpty()) {
                    Text(
                        text = counterLabel,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                        color = colors.onSurfaceVariant,
                        modifier =
                            Modifier
                                .padding(horizontal = 6.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite }
                                .testTag("conversation_thread_search_counter"),
                    )
                }

                IconButton(
                    onClick = onPreviousMatchClick,
                    enabled = hasMatches,
                    modifier =
                        Modifier
                            .size(48.dp)
                            .testTag("conversation_thread_search_prev"),
                ) {
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowUp,
                        contentDescription = stringResource(R.string.inbox_thread_search_prev_cd),
                        tint = if (hasMatches) colors.onSurface else colors.onSurfaceVariant.copy(alpha = 0.4f),
                    )
                }

                IconButton(
                    onClick = onNextMatchClick,
                    enabled = hasMatches,
                    modifier =
                        Modifier
                            .size(48.dp)
                            .testTag("conversation_thread_search_next"),
                ) {
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowDown,
                        contentDescription = stringResource(R.string.inbox_thread_search_next_cd),
                        tint = if (hasMatches) colors.onSurface else colors.onSurfaceVariant.copy(alpha = 0.4f),
                    )
                }

                if (onJumpToDateClick != null) {
                    IconButton(
                        onClick = onJumpToDateClick,
                        modifier =
                            Modifier
                                .size(48.dp)
                                .testTag("conversation_thread_search_date_jump"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DateRange,
                            contentDescription = stringResource(R.string.inbox_thread_search_jump_to_date_cd),
                            tint = colors.onSurface,
                        )
                    }
                }
            }

            if (isFullHistorySearchSupported) {
                ThreadSearchFullHistoryBanner(
                    isSearchingFullHistory = isSearchingFullHistory,
                    isLoadingOlderMessages = isLoadingOlderMessages,
                    isJumpLoadCapped = isJumpLoadCapped,
                    isSearchTruncated = isSearchTruncated,
                    onLoadOlderClick = onLoadOlderClick,
                    onContinueSearchClick = onContinueSearchClick,
                )
            } else if (hasMoreOlderMessages) {
                ThreadSearchLoadOlderHintBanner(
                    isLoadingOlderMessages = isLoadingOlderMessages,
                    onLoadOlderClick = onLoadOlderClick,
                )
            }

            HorizontalDivider(
                thickness = 1.dp,
                color = LocalPrivateSmsExtendedColors.current.cardBorder,
            )
        }
    }
}

@Composable
internal fun ThreadSearchFullHistoryBanner(
    isSearchingFullHistory: Boolean,
    isLoadingOlderMessages: Boolean,
    isJumpLoadCapped: Boolean,
    isSearchTruncated: Boolean,
    onLoadOlderClick: () -> Unit,
    onContinueSearchClick: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    if (isSearchingFullHistory || isLoadingOlderMessages) {
        val statusText =
            stringResource(
                if (isLoadingOlderMessages && !isSearchingFullHistory) {
                    R.string.inbox_thread_search_jumping_to_match
                } else {
                    R.string.inbox_thread_search_scanning_history
                },
            )
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .semantics(mergeDescendants = true) {
                        liveRegion = LiveRegionMode.Polite
                    }.testTag("conversation_thread_search_scanning"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AccessibleProgressIndicator(
                contentDescription = statusText,
                variant = AccessibleProgressIndicatorVariant.Circular,
                modifier =
                    Modifier
                        .size(16.dp)
                        .clearAndSetSemantics {},
                strokeWidth = 2.dp,
                color = colors.primary,
            )
            Text(
                text = statusText,
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
            )
        }
    } else if (isJumpLoadCapped || isSearchTruncated) {
        FlowRow(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 2.dp)
                    .testTag("conversation_thread_search_truncated"),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text =
                    stringResource(
                        if (isJumpLoadCapped) {
                            R.string.inbox_thread_search_jump_capped
                        } else {
                            R.string.inbox_thread_search_scan_truncated
                        },
                    ),
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
                modifier =
                    Modifier.semantics {
                        liveRegion = LiveRegionMode.Polite
                    },
            )
            val actionClick = if (isJumpLoadCapped) onLoadOlderClick else onContinueSearchClick
            if (actionClick != null) {
                TextButton(
                    onClick = actionClick,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("conversation_thread_search_continue"),
                ) {
                    Text(
                        text =
                            stringResource(
                                if (isJumpLoadCapped) {
                                    R.string.inbox_thread_search_load_older
                                } else {
                                    R.string.inbox_thread_search_search_older
                                },
                            ),
                        color = colors.primary,
                    )
                }
            }
        }
    }
}

@Composable
private fun ThreadSearchLoadOlderHintBanner(
    isLoadingOlderMessages: Boolean,
    onLoadOlderClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    FlowRow(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.inbox_thread_search_loaded_hint),
            style = MaterialTheme.typography.labelSmall,
            color = colors.onSurfaceVariant,
        )
        TextButton(
            onClick = onLoadOlderClick,
            enabled = !isLoadingOlderMessages,
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag("conversation_thread_search_load_older"),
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
