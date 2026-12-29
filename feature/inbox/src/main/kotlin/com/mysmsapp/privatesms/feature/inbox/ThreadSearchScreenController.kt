package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage

@Suppress("LongParameterList")
internal class ThreadSearchScreenController(
    val useExternal: Boolean,
    val isOpen: Boolean,
    val query: String,
    val filter: ThreadSearchFilterState,
    val isListView: Boolean,
    val results: List<ThreadSearchResultItem>,
    val matchIds: List<String>,
    val activeMatchIndex: Int,
    val showCustomDateRangePicker: Boolean,
    val onOpen: () -> Unit,
    val onClose: () -> Unit,
    val onQueryChange: (String) -> Unit,
    val onToggleListView: () -> Unit,
    val onSelectResult: (String) -> Unit,
    val onSelectSenderFilter: (ThreadSearchSenderFilter) -> Unit,
    val onSelectDateRangePreset: (ThreadSearchDateRangePreset) -> Unit,
    val onOpenCustomDateRangePicker: () -> Unit,
    val onDismissCustomDateRangePicker: () -> Unit,
    val onApplyCustomDateRange: (Long?, Long?) -> Unit,
    val onClearFilters: () -> Unit,
    val onPreviousMatch: () -> Unit,
    val onNextMatch: () -> Unit,
)

@Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod")
@Composable
internal fun rememberThreadSearchScreenController(
    state: ConversationMoveUiState,
    onOpenThreadSearch: (() -> Unit)?,
    onCloseThreadSearch: (() -> Unit)?,
    onThreadSearchQueryChange: ((String) -> Unit)?,
    onNavigateToPreviousThreadMatch: (() -> Unit)?,
    onNavigateToNextThreadMatch: (() -> Unit)?,
    onIncrementHighlightJumpNonce: () -> Unit,
    computeHits: (
        messages: List<EvaluatedSmsMessage>,
        query: String,
        outboundMessageIds: Set<String>,
        filterBounds: ThreadSearchFilterBounds,
    ) -> List<ThreadSearchResultItem> = ::computeThreadSearchHits,
): ThreadSearchScreenController {
    val threadKey = state.threadHeader.rawSender
    var localOpen by remember(threadKey) { mutableStateOf(false) }
    var localQuery by remember(threadKey) { mutableStateOf("") }
    var localMatchIndex by remember(threadKey) { mutableIntStateOf(-1) }
    var localListView by remember(threadKey) { mutableStateOf(false) }
    var localFilter by remember(threadKey) { mutableStateOf(ThreadSearchFilterState()) }
    var showCustomDateRangePicker by remember(threadKey) { mutableStateOf(false) }

    val useExternal = onOpenThreadSearch != null || state.isThreadSearchOpen
    val effectiveOpen = if (useExternal) state.isThreadSearchOpen else localOpen
    val effectiveQuery = if (useExternal) state.threadSearchQuery else localQuery
    val effectiveFilter =
        if (useExternal && state.actionBridge?.onSelectThreadSearchSenderFilter != null) {
            state.threadSearchFilter
        } else {
            localFilter
        }
    val effectiveListView =
        if (useExternal && state.actionBridge?.onToggleThreadSearchListView != null) {
            state.isThreadSearchListView
        } else {
            localListView
        }
    val needsLegacyExternalHitsFallback =
        useExternal && state.threadSearchMatchIds.isNotEmpty() && state.threadSearchResults.isEmpty()
    val localHits =
        remember(
            useExternal,
            needsLegacyExternalHitsFallback,
            state.messages,
            state.outboundMetaByMessageId,
            effectiveQuery,
            effectiveOpen,
            effectiveFilter,
            computeHits,
        ) {
            if (effectiveOpen && (!useExternal || needsLegacyExternalHitsFallback)) {
                computeHits(
                    state.messages,
                    effectiveQuery,
                    state.outboundMetaByMessageId.keys,
                    effectiveFilter.toQueryBounds(),
                )
            } else {
                emptyList()
            }
        }
    val effectiveResults =
        if (useExternal && state.threadSearchResults.isNotEmpty()) {
            state.threadSearchResults
        } else if (useExternal && state.threadSearchMatchIds.isEmpty()) {
            emptyList()
        } else {
            localHits
        }
    val effectiveMatchIds =
        if (useExternal) {
            state.threadSearchMatchIds
        } else {
            remember(localHits) { localHits.map { it.messageId } }
        }
    val effectiveActiveIndex =
        if (useExternal) {
            state.activeThreadSearchMatchIndex
        } else {
            when {
                effectiveMatchIds.isEmpty() -> -1
                localMatchIndex in effectiveMatchIds.indices -> localMatchIndex
                else -> effectiveMatchIds.lastIndex
            }
        }

    return ThreadSearchScreenController(
        useExternal = useExternal,
        isOpen = effectiveOpen,
        query = effectiveQuery,
        filter = effectiveFilter,
        isListView = effectiveListView,
        results = effectiveResults,
        matchIds = effectiveMatchIds,
        activeMatchIndex = effectiveActiveIndex,
        showCustomDateRangePicker = showCustomDateRangePicker,
        onOpen = {
            if (onOpenThreadSearch != null) {
                onOpenThreadSearch()
            } else {
                localOpen = true
                localQuery = ""
                localMatchIndex = -1
                localListView = false
                localFilter = ThreadSearchFilterState()
            }
        },
        onClose = {
            showCustomDateRangePicker = false
            if (onCloseThreadSearch != null) {
                onCloseThreadSearch()
            } else {
                localOpen = false
                localQuery = ""
                localMatchIndex = -1
                localListView = false
                localFilter = ThreadSearchFilterState()
            }
        },
        onQueryChange = { query ->
            if (onThreadSearchQueryChange != null) {
                onThreadSearchQueryChange(query)
            } else {
                localQuery = query
                val matches =
                    computeThreadSearchMatchIds(
                        messages = state.messages,
                        query = query,
                        outboundMessageIds = state.outboundMetaByMessageId.keys,
                        filterBounds = localFilter.toQueryBounds(),
                    )
                localMatchIndex = if (matches.isNotEmpty()) matches.lastIndex else -1
            }
        },
        onToggleListView = {
            val bridgeToggle = state.actionBridge?.onToggleThreadSearchListView
            if (bridgeToggle != null) {
                bridgeToggle()
            } else {
                localListView = !localListView
            }
        },
        onSelectResult = { messageId ->
            val bridgeSelect = state.actionBridge?.onSelectThreadSearchResult
            if (bridgeSelect != null) {
                bridgeSelect(messageId)
            } else {
                val idx = effectiveMatchIds.indexOf(messageId)
                if (idx >= 0) {
                    localMatchIndex = idx
                    onIncrementHighlightJumpNonce()
                }
                localListView = false
            }
        },
        onSelectSenderFilter = { filter ->
            val bridgeSender = state.actionBridge?.onSelectThreadSearchSenderFilter
            if (bridgeSender != null) {
                bridgeSender(filter)
            } else {
                localFilter = localFilter.copy(senderFilter = filter)
            }
        },
        onSelectDateRangePreset = { preset ->
            val bridgeDate = state.actionBridge?.onSelectThreadSearchDateRangePreset
            if (bridgeDate != null) {
                bridgeDate(preset)
            } else {
                localFilter =
                    localFilter.copy(
                        dateRangePreset = preset,
                        customStartEpochMillis = null,
                        customEndEpochMillis = null,
                    )
            }
        },
        onOpenCustomDateRangePicker = { showCustomDateRangePicker = true },
        onDismissCustomDateRangePicker = { showCustomDateRangePicker = false },
        onApplyCustomDateRange = { startMs, endMs ->
            showCustomDateRangePicker = false
            val bridgeCustom = state.actionBridge?.onApplyThreadSearchCustomDateRange
            if (bridgeCustom != null) {
                bridgeCustom(startMs, endMs)
            } else {
                localFilter =
                    if (startMs == null && endMs == null) {
                        localFilter.copy(
                            dateRangePreset = ThreadSearchDateRangePreset.ANY,
                            customStartEpochMillis = null,
                            customEndEpochMillis = null,
                        )
                    } else {
                        localFilter.copy(
                            dateRangePreset = ThreadSearchDateRangePreset.CUSTOM,
                            customStartEpochMillis = startMs,
                            customEndEpochMillis = endMs,
                        )
                    }
            }
        },
        onClearFilters = {
            showCustomDateRangePicker = false
            val bridgeClear = state.actionBridge?.onClearThreadSearchFilters
            if (bridgeClear != null) {
                bridgeClear()
            } else {
                localFilter = ThreadSearchFilterState()
            }
        },
        onPreviousMatch = {
            if (onNavigateToPreviousThreadMatch != null) {
                onNavigateToPreviousThreadMatch()
            } else if (effectiveMatchIds.isNotEmpty()) {
                localMatchIndex =
                    if (effectiveActiveIndex <= 0) effectiveMatchIds.lastIndex else effectiveActiveIndex - 1
            }
        },
        onNextMatch = {
            if (onNavigateToNextThreadMatch != null) {
                onNavigateToNextThreadMatch()
            } else if (effectiveMatchIds.isNotEmpty()) {
                localMatchIndex =
                    if (effectiveActiveIndex < 0 || effectiveActiveIndex >= effectiveMatchIds.lastIndex) {
                        0
                    } else {
                        effectiveActiveIndex + 1
                    }
            }
        },
    )
}
