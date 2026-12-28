package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsThreadSearchTopBar
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import java.util.Locale

internal fun computeThreadSearchHits(
    messages: List<EvaluatedSmsMessage>,
    query: String,
    outboundMessageIds: Set<String> = emptySet(),
    filterBounds: ThreadSearchFilterBounds = ThreadSearchFilterBounds(),
): List<ThreadSearchResultItem> {
    val trimmed = query.trim()
    if (trimmed.isEmpty() && !filterBounds.hasActiveFilters) return emptyList()
    val lowerQuery = trimmed.lowercase(Locale.ROOT)
    return messages
        .asSequence()
        .filter { message ->
            val isOutbound = message.sms.messageId in outboundMessageIds
            (
                lowerQuery.isEmpty() ||
                    message.sms.body
                        .lowercase(Locale.ROOT)
                        .contains(lowerQuery)
            ) &&
                matchesThreadSearchFilterBounds(
                    isOutbound = isOutbound,
                    senderAddress = message.sms.sender,
                    timestampEpochMs = message.sms.timestampEpochMs,
                    bounds = filterBounds,
                )
        }.map { message ->
            ThreadSearchResultItem(
                messageId = message.sms.messageId,
                timestampEpochMs = message.sms.timestampEpochMs,
                snippet = buildBoundedThreadSearchSnippet(message.sms.body, trimmed),
                senderAddress = message.sms.sender,
                isOutbound = message.sms.messageId in outboundMessageIds,
            )
        }.toList()
}

internal fun computeThreadSearchMatchIds(
    messages: List<EvaluatedSmsMessage>,
    query: String,
    outboundMessageIds: Set<String> = emptySet(),
    filterBounds: ThreadSearchFilterBounds = ThreadSearchFilterBounds(),
): List<String> =
    computeThreadSearchHits(
        messages = messages,
        query = query,
        outboundMessageIds = outboundMessageIds,
        filterBounds = filterBounds,
    ).map { it.messageId }

internal fun formatThreadSearchCounter(
    query: String,
    matchCount: Int,
    activeMatchIndex: Int,
    hasActiveFilters: Boolean = false,
): String {
    if (query.isBlank() && !hasActiveFilters) return ""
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
    isListView: Boolean = false,
    onToggleListView: (() -> Unit)? = null,
    filterState: ThreadSearchFilterState = ThreadSearchFilterState(),
    isGroupMmsThread: Boolean = false,
    contactDisplayName: String? = null,
    groupParticipants: List<GroupParticipantUiModel> = emptyList(),
    onSelectSenderFilter: ((ThreadSearchSenderFilter) -> Unit)? = null,
    onSelectDateRangePreset: ((ThreadSearchDateRangePreset) -> Unit)? = null,
    onOpenCustomDateRangePicker: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val searchLabel = stringResource(R.string.inbox_thread_search_placeholder)

    PrivateSmsThreadSearchTopBar(
        query = query,
        matchCount = matchCount,
        activeMatchIndex = activeMatchIndex,
        onQueryChange = onQueryChange,
        onCloseClick = onCloseClick,
        onPreviousMatchClick = onPreviousMatchClick,
        onNextMatchClick = onNextMatchClick,
        searchLabel = searchLabel,
        searchPlaceholder = searchLabel,
        closeContentDescription = stringResource(R.string.inbox_thread_search_close_cd),
        clearContentDescription = stringResource(R.string.inbox_thread_search_clear_cd),
        previousMatchContentDescription = stringResource(R.string.inbox_thread_search_prev_cd),
        nextMatchContentDescription = stringResource(R.string.inbox_thread_search_next_cd),
        barTestTag = "conversation_thread_search_bar",
        closeTestTag = "conversation_thread_search_close",
        inputTestTag = "conversation_thread_search_input",
        clearTestTag = "conversation_thread_search_clear",
        counterTestTag = "conversation_thread_search_counter",
        previousTestTag = "conversation_thread_search_prev",
        nextTestTag = "conversation_thread_search_next",
        showCounter = query.isNotBlank() || filterState.hasActiveFilters,
        modifier = modifier,
        extraTrailingActions = {
            if (onToggleListView != null) {
                IconButton(
                    onClick = onToggleListView,
                    modifier =
                        Modifier
                            .size(48.dp)
                            .testTag("conversation_thread_search_list_toggle"),
                ) {
                    Icon(
                        imageVector =
                            if (isListView) {
                                Icons.Outlined.ChatBubbleOutline
                            } else {
                                Icons.AutoMirrored.Filled.FormatListBulleted
                            },
                        contentDescription =
                            stringResource(
                                if (isListView) {
                                    R.string.inbox_thread_search_show_in_chat_cd
                                } else {
                                    R.string.inbox_thread_search_show_as_list_cd
                                },
                            ),
                        tint = if (isListView) colors.primary else colors.onSurface,
                    )
                }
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
        },
        bottomContent = {
            if (onSelectSenderFilter != null || onSelectDateRangePreset != null) {
                ThreadSearchFilterChipsBar(
                    filterState = filterState,
                    isGroupMmsThread = isGroupMmsThread,
                    contactDisplayName = contactDisplayName,
                    groupParticipants = groupParticipants,
                    onSelectSenderFilter = onSelectSenderFilter,
                    onSelectDateRangePreset = onSelectDateRangePreset,
                    onOpenCustomDateRangePicker = onOpenCustomDateRangePicker,
                )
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
        },
    )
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
        AccessibleInlineStatusText(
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

@Composable
private fun ThreadSearchFilterChipsBar(
    filterState: ThreadSearchFilterState,
    isGroupMmsThread: Boolean,
    contactDisplayName: String?,
    groupParticipants: List<GroupParticipantUiModel>,
    onSelectSenderFilter: ((ThreadSearchSenderFilter) -> Unit)?,
    onSelectDateRangePreset: ((ThreadSearchDateRangePreset) -> Unit)?,
    onOpenCustomDateRangePicker: (() -> Unit)?,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .testTag("conversation_thread_search_filters_bar"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (onSelectSenderFilter != null) {
            val allLabel = stringResource(R.string.inbox_thread_search_filter_sender_all)
            val meLabel = stringResource(R.string.inbox_thread_search_filter_sender_me)
            val contactLabel =
                contactDisplayName?.takeIf { it.isNotBlank() }
                    ?: stringResource(R.string.inbox_thread_search_filter_sender_contact)
            PrivateSmsSingleSelectChipGroup(
                layout = SingleSelectChipLayout.FlowWrap,
                horizontalSpacing = 6.dp,
                verticalSpacing = 4.dp,
                groupModifier = Modifier.testTag("conversation_thread_search_sender_chips"),
            ) {
                val allCd = stringResource(R.string.inbox_thread_search_filter_sender_cd_format, allLabel)
                RadioChip(
                    selected = filterState.senderFilter == ThreadSearchSenderFilter.All,
                    onClick = { onSelectSenderFilter(ThreadSearchSenderFilter.All) },
                    label = { Text(allLabel) },
                    modifier =
                        Modifier
                            .semantics { contentDescription = allCd }
                            .testTag("conversation_thread_search_sender_all"),
                )
                val meCd = stringResource(R.string.inbox_thread_search_filter_sender_cd_format, meLabel)
                RadioChip(
                    selected = filterState.senderFilter == ThreadSearchSenderFilter.FromMe,
                    onClick = { onSelectSenderFilter(ThreadSearchSenderFilter.FromMe) },
                    label = { Text(meLabel) },
                    modifier =
                        Modifier
                            .semantics { contentDescription = meCd }
                            .testTag("conversation_thread_search_sender_me"),
                )
                if (isGroupMmsThread) {
                    groupParticipants
                        .filter { !it.isSelf && it.address.isNotBlank() }
                        .forEachIndexed { index, participant ->
                            val label = participant.shortFirstName
                            val participantFilter =
                                ThreadSearchSenderFilter.Participant(
                                    address = participant.address,
                                    displayLabel = label,
                                )
                            val participantCd =
                                stringResource(R.string.inbox_thread_search_filter_sender_cd_format, label)
                            RadioChip(
                                selected =
                                    (filterState.senderFilter as? ThreadSearchSenderFilter.Participant)?.address ==
                                        participant.address,
                                onClick = { onSelectSenderFilter(participantFilter) },
                                label = { Text(label) },
                                modifier =
                                    Modifier
                                        .semantics { contentDescription = participantCd }
                                        .testTag("conversation_thread_search_sender_participant_$index"),
                            )
                        }
                } else {
                    val contactCd = stringResource(R.string.inbox_thread_search_filter_sender_cd_format, contactLabel)
                    RadioChip(
                        selected = filterState.senderFilter == ThreadSearchSenderFilter.FromContact,
                        onClick = { onSelectSenderFilter(ThreadSearchSenderFilter.FromContact) },
                        label = { Text(contactLabel) },
                        modifier =
                            Modifier
                                .semantics { contentDescription = contactCd }
                                .testTag("conversation_thread_search_sender_contact"),
                    )
                }
            }
        }

        if (onSelectDateRangePreset != null) {
            val datePresets =
                listOf(
                    ThreadSearchDateRangePreset.ANY to stringResource(R.string.inbox_thread_search_filter_date_any),
                    ThreadSearchDateRangePreset.LAST_7_DAYS to stringResource(R.string.inbox_thread_search_filter_date_7d),
                    ThreadSearchDateRangePreset.LAST_30_DAYS to stringResource(R.string.inbox_thread_search_filter_date_30d),
                    ThreadSearchDateRangePreset.LAST_90_DAYS to stringResource(R.string.inbox_thread_search_filter_date_90d),
                )
            PrivateSmsSingleSelectChipGroup(
                layout = SingleSelectChipLayout.FlowWrap,
                horizontalSpacing = 6.dp,
                verticalSpacing = 4.dp,
                groupModifier = Modifier.testTag("conversation_thread_search_date_chips"),
            ) {
                datePresets.forEach { (preset, label) ->
                    val dateCd = stringResource(R.string.inbox_thread_search_filter_date_cd_format, label)
                    RadioChip(
                        selected = filterState.dateRangePreset == preset,
                        onClick = { onSelectDateRangePreset(preset) },
                        label = { Text(label) },
                        modifier =
                            Modifier
                                .semantics { contentDescription = dateCd }
                                .testTag("conversation_thread_search_date_${preset.name.lowercase(Locale.ROOT)}"),
                    )
                }
                if (onOpenCustomDateRangePicker != null) {
                    val customLabel = stringResource(R.string.inbox_thread_search_filter_date_custom)
                    val customCd = stringResource(R.string.inbox_thread_search_filter_date_cd_format, customLabel)
                    RadioChip(
                        selected = filterState.dateRangePreset == ThreadSearchDateRangePreset.CUSTOM,
                        onClick = onOpenCustomDateRangePicker,
                        label = { Text(customLabel) },
                        modifier =
                            Modifier
                                .semantics { contentDescription = customCd }
                                .testTag("conversation_thread_search_date_custom"),
                    )
                }
            }
        }
    }
}
