package com.mysmsapp.privatesms.feature.scheduler

import com.mysmsapp.privatesms.core.designsystem.component.NeedsAttentionMessageCardUiModel

internal data class SearchableMetadata(
    val recipientTitle: String,
    val rawRecipientAddresses: List<String>,
    val bodyText: String,
    val mmsSubject: String?,
    val isPaused: Boolean,
    val hasRecurrence: Boolean,
)

internal data class ResolvedNeedsAttentionEntry(
    val uiModel: NeedsAttentionMessageCardUiModel,
    val metadata: SearchableMetadata,
)

internal data class ResolvedQueueEntry(
    val uiModel: ScheduledQueueItemUiModel,
    val metadata: SearchableMetadata,
)

internal data class SchedulerResolvedSnapshot(
    val isLoading: Boolean,
    val hasLoadError: Boolean,
    val canScheduleExactAlarms: Boolean,
    val needsAttentionEntries: List<ResolvedNeedsAttentionEntry>,
    val scheduledEntries: List<ResolvedQueueEntry>,
    val sentEntries: List<ResolvedQueueEntry>,
    val editableDetailsByUuid: Map<String, ScheduledMessageActionSheetTarget>,
)

internal fun applySchedulerSearchAndFilter(
    snapshot: SchedulerResolvedSnapshot,
    searchQuery: String,
    selectedStatusFilter: SchedulerStatusFilter,
): SchedulerUiState {
    val trimmedQuery = searchQuery.trim()
    val queryMatchedNeedsAttention =
        filterByQuery(snapshot.needsAttentionEntries, trimmedQuery) { it.metadata }
    val queryMatchedScheduled =
        filterByQuery(snapshot.scheduledEntries, trimmedQuery) { it.metadata }
    val queryMatchedSent =
        filterByQuery(snapshot.sentEntries, trimmedQuery) { it.metadata }

    val counts =
        computeSchedulerFilterCounts(
            needsAttention = queryMatchedNeedsAttention,
            scheduled = queryMatchedScheduled,
            sent = queryMatchedSent,
        )
    val visibleNeedsAttention = selectVisibleNeedsAttention(queryMatchedNeedsAttention, selectedStatusFilter)
    val visibleScheduled = selectVisibleScheduled(queryMatchedScheduled, selectedStatusFilter)
    val visibleSent = selectVisibleSent(queryMatchedSent, selectedStatusFilter)

    val totalQueueCount =
        snapshot.needsAttentionEntries.size +
            snapshot.scheduledEntries.size +
            snapshot.sentEntries.size
    val visibleCount = visibleNeedsAttention.size + visibleScheduled.size + visibleSent.size

    return SchedulerUiState(
        isLoading = snapshot.isLoading,
        canScheduleExactAlarms = snapshot.canScheduleExactAlarms,
        isDirectBootReady = true,
        armedDirectBootCount = 0,
        needsAttentionItems = visibleNeedsAttention,
        scheduledItems = visibleScheduled,
        sentItems = visibleSent,
        editableDetailsByUuid = snapshot.editableDetailsByUuid,
        availableSims = emptyList(),
        statusMessage = null,
        errorMessage = null,
        canRetryError = false,
        hasLoadError = snapshot.hasLoadError,
        searchQuery = searchQuery,
        selectedStatusFilter = selectedStatusFilter,
        filterCounts = counts,
        totalQueueCount = totalQueueCount,
        isFilteredEmpty = totalQueueCount > 0 && visibleCount == 0,
    )
}

private inline fun <T> filterByQuery(
    entries: List<T>,
    trimmedQuery: String,
    metadataSelector: (T) -> SearchableMetadata,
): List<T> =
    if (trimmedQuery.isEmpty()) {
        entries
    } else {
        entries.filter { metadataSelector(it).matchesQuery(trimmedQuery) }
    }

private fun computeSchedulerFilterCounts(
    needsAttention: List<ResolvedNeedsAttentionEntry>,
    scheduled: List<ResolvedQueueEntry>,
    sent: List<ResolvedQueueEntry>,
): SchedulerFilterCounts =
    SchedulerFilterCounts(
        all = needsAttention.size + scheduled.size + sent.size,
        needsAttention = needsAttention.size,
        upcoming = scheduled.count { !it.metadata.isPaused },
        paused = scheduled.count { it.metadata.isPaused },
        recurring =
            needsAttention.count { it.metadata.hasRecurrence } +
                scheduled.count { it.metadata.hasRecurrence },
        sent = sent.size,
    )

private fun selectVisibleNeedsAttention(
    entries: List<ResolvedNeedsAttentionEntry>,
    selectedStatusFilter: SchedulerStatusFilter,
): List<NeedsAttentionMessageCardUiModel> =
    when (selectedStatusFilter) {
        SchedulerStatusFilter.ALL,
        SchedulerStatusFilter.NEEDS_ATTENTION,
        -> entries.map { it.uiModel }
        SchedulerStatusFilter.RECURRING ->
            entries.filter { it.metadata.hasRecurrence }.map { it.uiModel }
        SchedulerStatusFilter.UPCOMING,
        SchedulerStatusFilter.PAUSED,
        SchedulerStatusFilter.SENT,
        -> emptyList()
    }

private fun selectVisibleScheduled(
    entries: List<ResolvedQueueEntry>,
    selectedStatusFilter: SchedulerStatusFilter,
): List<ScheduledQueueItemUiModel> =
    when (selectedStatusFilter) {
        SchedulerStatusFilter.ALL -> entries.map { it.uiModel }
        SchedulerStatusFilter.UPCOMING ->
            entries.filter { !it.metadata.isPaused }.map { it.uiModel }
        SchedulerStatusFilter.PAUSED ->
            entries.filter { it.metadata.isPaused }.map { it.uiModel }
        SchedulerStatusFilter.RECURRING ->
            entries.filter { it.metadata.hasRecurrence }.map { it.uiModel }
        SchedulerStatusFilter.NEEDS_ATTENTION,
        SchedulerStatusFilter.SENT,
        -> emptyList()
    }

private fun selectVisibleSent(
    entries: List<ResolvedQueueEntry>,
    selectedStatusFilter: SchedulerStatusFilter,
): List<ScheduledQueueItemUiModel> =
    when (selectedStatusFilter) {
        SchedulerStatusFilter.ALL,
        SchedulerStatusFilter.SENT,
        -> entries.map { it.uiModel }
        SchedulerStatusFilter.NEEDS_ATTENTION,
        SchedulerStatusFilter.UPCOMING,
        SchedulerStatusFilter.PAUSED,
        SchedulerStatusFilter.RECURRING,
        -> emptyList()
    }

private fun SearchableMetadata.matchesQuery(trimmedQuery: String): Boolean =
    recipientTitle.contains(trimmedQuery, ignoreCase = true) ||
        rawRecipientAddresses.any { it.contains(trimmedQuery, ignoreCase = true) } ||
        bodyText.contains(trimmedQuery, ignoreCase = true) ||
        (mmsSubject != null && mmsSubject.contains(trimmedQuery, ignoreCase = true))
