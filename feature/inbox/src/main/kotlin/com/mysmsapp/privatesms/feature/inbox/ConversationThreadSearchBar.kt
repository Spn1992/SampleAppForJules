package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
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
                        contentDescription = "Close search",
                        tint = colors.onSurface,
                    )
                }

                OutlinedTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    placeholder = {
                        Text(
                            text = "Search in thread",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    },
                    trailingIcon =
                        if (query.isNotEmpty()) {
                            {
                                IconButton(
                                    onClick = { onQueryChange("") },
                                    modifier =
                                        Modifier
                                            .size(48.dp)
                                            .testTag("conversation_thread_search_clear"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Clear search",
                                        tint = colors.onSurfaceVariant,
                                    )
                                }
                            }
                        } else {
                            null
                        },
                    textStyle = MaterialTheme.typography.bodyMedium,
                    shape = RoundedCornerShape(24.dp),
                    colors =
                        OutlinedTextFieldDefaults.colors(
                            focusedTextColor = colors.onSurface,
                            unfocusedTextColor = colors.onSurface,
                            focusedContainerColor = colors.surfaceContainerLowest,
                            unfocusedContainerColor = colors.surfaceContainerLowest,
                            focusedBorderColor = colors.primary,
                            unfocusedBorderColor = colors.outlineVariant.copy(alpha = 0.6f),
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
                        contentDescription = "Previous match",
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
                        contentDescription = "Next match",
                        tint = if (hasMatches) colors.onSurface else colors.onSurfaceVariant.copy(alpha = 0.4f),
                    )
                }
            }

            if (hasMoreOlderMessages) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Searching loaded messages",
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
                            text = if (isLoadingOlderMessages) "Loading older..." else "Load older",
                            color = colors.primary,
                        )
                    }
                }
            }

            HorizontalDivider(
                thickness = 1.dp,
                color = colors.outlineVariant.copy(alpha = 0.7f),
            )
        }
    }
}
